package com.aicabinet.trade.service;

import com.aicabinet.common.dto.MerchantPayoutAccountCreateRequest;
import com.aicabinet.common.dto.MerchantPayoutAccountUpdateRequest;
import com.aicabinet.common.dto.PayoutAccountDto;
import com.aicabinet.trade.domain.OpsUserMerchant;
import com.aicabinet.trade.domain.PayoutAccount;
import com.aicabinet.trade.mapper.OpsRoleMapper;
import com.aicabinet.trade.mapper.OpsUserMerchantMapper;
import com.aicabinet.trade.mapper.OpsUserRoleMapper;
import com.aicabinet.trade.payout.PayoutConstants;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 商户小程序「提现设置」收款账户管理（⑤）。
 *
 * <p>🔴 安全边界：
 * <ol>
 *   <li><b>仅商户管理员可写</b>：控制器注解 + 本服务 {@link #requireMerchantAdmin} 双查；
 *       不能只靠前端隐藏按钮。上级商户（parent_merchant_id 祖先）可为下级商户代发起，
 *       同样必须是管理员，且审计记录 onBehalf。</li>
 *   <li><b>敏感字段只出掩码</b>：列表/新增/编辑返回 {@link PayoutAccountDto}（仅 accountNoMask），
 *       日志与审计只写 mask，明文账号只在请求体短暂出现并立即加密。</li>
 *   <li><b>在途提现不受变更影响</b>：提现单在申请时已快照 payee_*（V307），
 *       本服务改/停用账户不触碰历史提现单。</li>
 * </ol>
 */
@Service
public class MerchantPayoutAccountService {

    private static final String OWNER_TYPE = PayoutConstants.PAYEE_OWNER_MERCHANT;
    private static final Set<String> ADMIN_ROLE_KEYS = Set.of("merchant", "merchant_admin");

    private final PayoutAccountService payoutAccountService;
    private final PermissionService permissionService;
    private final MerchantScopeService merchantScopeService;
    private final OpsUserMerchantMapper userMerchantMapper;
    private final OpsUserRoleMapper userRoleMapper;
    private final OpsRoleMapper roleMapper;
    private final AdminAuditService auditService;

    public MerchantPayoutAccountService(PayoutAccountService payoutAccountService,
                                        PermissionService permissionService,
                                        MerchantScopeService merchantScopeService,
                                        OpsUserMerchantMapper userMerchantMapper,
                                        OpsUserRoleMapper userRoleMapper,
                                        OpsRoleMapper roleMapper,
                                        AdminAuditService auditService) {
        this.payoutAccountService = payoutAccountService;
        this.permissionService = permissionService;
        this.merchantScopeService = merchantScopeService;
        this.userMerchantMapper = userMerchantMapper;
        this.userRoleMapper = userRoleMapper;
        this.roleMapper = roleMapper;
        this.auditService = auditService;
    }

    public List<PayoutAccountDto> list(Long userId, String merchantIdParam) {
        permissionService.requirePermission(userId, "merchant:wallet:view");
        // 🔴 P1 审查修复：收款账户列表属敏感财务信息（含掩码账号与税号掩码），与写操作同面
        //    要求商户管理员双查——店员即使持有 wallet:view 也不得查看收款账户列表。
        requireMerchantAdmin(userId);
        Target target = resolveTarget(userId, merchantIdParam);
        return payoutAccountService.listByOwner(OWNER_TYPE, target.merchantId).stream()
                .map(MerchantPayoutAccountService::toDto)
                .toList();
    }

    public PayoutAccountDto create(Long userId, MerchantPayoutAccountCreateRequest req) {
        permissionService.requirePermission(userId, "merchant:wallet:payout-account");
        requireMerchantAdmin(userId);
        Target target = resolveTarget(userId, req.merchantId());
        PayoutAccount account;
        try {
            account = payoutAccountService.create(
                    OWNER_TYPE, target.merchantId, req.accountType(), req.channel(),
                    req.accountName(), req.accountNo(), Boolean.TRUE.equals(req.asDefault()),
                    userId, req.clientRequestNo());
        } catch (org.springframework.dao.DuplicateKeyException e) {
            org.slf4j.LoggerFactory.getLogger(MerchantPayoutAccountService.class)
                    .warn("payout account create duplicate key rejected: {}", e.getMostSpecificCause().getMessage());
            // 并发冲突必须区分两种唯一索引：① 同 clientRequestNo 行已存在 ⇒ 真同请求并发，核意图回放；
            // ② 无同 requestNo 行 ⇒ 撞的是同渠道同账号掩码等业务唯一索引，如实报已存在冲突，不误报并发回放。
            if (payoutAccountService.findByClientRequestNo(OWNER_TYPE, target.merchantId,
                    req.clientRequestNo()).isPresent()) {
                account = payoutAccountService.replayCreateByRequestNo(
                        OWNER_TYPE, target.merchantId, req.clientRequestNo(), req.accountType(),
                        req.channel(), req.accountName(), req.accountNo());
                return toDto(account);
            }
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "收款账户已存在（同一渠道同一收款账号不可重复绑定）或写入冲突，请刷新列表后确认");
        }
        audit(userId, "MERCHANT_PAYOUT_ACCOUNT_CREATE", account.getAccountId(), target,
                "channel=" + account.getChannel() + ",mask=" + account.getAccountNoMask()
                        + ",default=" + account.getIsDefault());
        return toDto(account);
    }

    public PayoutAccountDto update(Long userId, long accountId,
                                   MerchantPayoutAccountUpdateRequest req) {
        permissionService.requirePermission(userId, "merchant:wallet:payout-account");
        requireMerchantAdmin(userId);
        Target target = resolveTarget(userId, req.merchantId());
        PayoutAccount account = payoutAccountService.update(
                OWNER_TYPE, target.merchantId, accountId, req.accountType(), req.channel(),
                req.accountName(), req.accountNo(), req.expectedVersion(), userId);
        audit(userId, "MERCHANT_PAYOUT_ACCOUNT_UPDATE", accountId, target,
                "channel=" + account.getChannel() + ",mask=" + account.getAccountNoMask());
        return toDto(account);
    }

    public void setDefault(Long userId, String merchantIdParam, long accountId) {
        permissionService.requirePermission(userId, "merchant:wallet:payout-account");
        requireMerchantAdmin(userId);
        Target target = resolveTarget(userId, merchantIdParam);
        payoutAccountService.setDefault(OWNER_TYPE, target.merchantId, accountId);
        audit(userId, "MERCHANT_PAYOUT_ACCOUNT_SET_DEFAULT", accountId, target, "设为默认");
    }

    public void disable(Long userId, String merchantIdParam, long accountId,
                        Integer expectedVersion) {
        permissionService.requirePermission(userId, "merchant:wallet:payout-account");
        requireMerchantAdmin(userId);
        Target target = resolveTarget(userId, merchantIdParam);
        payoutAccountService.disableWithVersion(OWNER_TYPE, target.merchantId, accountId,
                expectedVersion, userId);
        audit(userId, "MERCHANT_PAYOUT_ACCOUNT_DISABLE", accountId, target, "停用（软删，保留历史快照）");
    }

    /**
     * 仅商户管理员：检查角色表 role_key ∈ {merchant, merchant_admin}。
     * 该判定与 PermissionService 的功能码校验正交（双查），防「误授功能码给店员」。
     */
    public void requireMerchantAdmin(Long userId) {
        if (userId == null) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权限");
        }
        boolean admin = userRoleMapper.findByIdUserId(userId).stream()
                .map(ur -> ur.getId().getRoleId())
                .filter(java.util.Objects::nonNull)
                .map(roleMapper::findById)
                .anyMatch(r -> r != null && r.map(role -> role.getRoleKey() != null
                        && ADMIN_ROLE_KEYS.contains(role.getRoleKey().trim())).orElse(false));
        if (!admin) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "仅商户管理员可管理收款账户");
        }
    }

    /**
     * 解析目标商户：本人绑定商户直接操作；上级商户（祖先）可代下级操作（须管理员），
     * 其余一律 403（不泄露商户是否存在）。写入路径返回 onBehalf 供审计。
     */
    private Target resolveTarget(Long userId, String merchantIdParam) {
        Set<String> own = new LinkedHashSet<>();
        for (OpsUserMerchant um : userMerchantMapper.findByIdUserId(userId)) {
            if (um.getId() != null && um.getId().getMerchantId() != null) {
                own.add(um.getId().getMerchantId().trim());
            }
        }
        if (own.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "未绑定商户");
        }
        String requested = merchantIdParam == null ? null : merchantIdParam.trim();
        if (requested == null || requested.isEmpty()) {
            if (own.size() > 1) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请指定商户");
            }
            requested = own.iterator().next();
        }
        if (own.contains(requested)) {
            return new Target(requested, null);
        }
        // 归属 fail-closed：必须是本人绑定商户树的子孙（allowedMerchantIds 展开绑定+后代），
        // 显式非 null 判定不降级放行；read（false）分支也必须是授权范围内子孙商户。
        Set<String> allowed = merchantScopeService.allowedMerchantIds(userId);
        if (allowed == null || !allowed.contains(requested)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权管理该商户收款账户");
        }
        // 记录操作人所属的直接绑定商户（代发起时即上级商户 actorMerchantId；多绑取字典序最小仅用于审计留痕）
        String actorMerchantId = own.stream().sorted().findFirst().orElse(null);
        return new Target(requested, own.contains(requested) ? null : actorMerchantId);
    }

    private void audit(Long userId, String action, long accountId, Target target, String detail) {
        auditService.appendLog(userId, action, "PAYOUT_ACCOUNT", String.valueOf(accountId),
                "owner=" + OWNER_TYPE + "/" + target.merchantId
                        + (target.actorMerchantId == null ? "" : ",actorMerchantId=" + target.actorMerchantId)
                        + "," + detail);
    }

    private static PayoutAccountDto toDto(PayoutAccount a) {
        return new PayoutAccountDto(
                a.getAccountId(), a.getAccountType(), a.getChannel(), a.getAccountName(),
                a.getAccountNoMask(), a.getBankName(), a.getBankBranch(), maskTaxNo(a.getTaxNo()),
                a.getIsDefault(), a.getStatus(), a.getCreatedAt(), a.getVersion());
    }

    /**
     * 🔴 P1 审查修复：税号脱敏。税号可关联纳税主体身份，商户端列表/详情一律只回掩码
     * （保留前 3 后 2，中间打星；过短不足以掩码时整体打星；空值原样）。
     * 运营后台如需完整税号走运营侧专用通道并另行审计，不从商户端泄露。
     */
    private static String maskTaxNo(String taxNo) {
        if (taxNo == null || taxNo.isBlank()) {
            return taxNo;
        }
        String t = taxNo.trim();
        if (t.length() <= 6) {
            return "*".repeat(t.length());
        }
        return t.substring(0, 3) + "*".repeat(t.length() - 5) + t.substring(t.length() - 2);
    }

    private record Target(String merchantId, String actorMerchantId) {}
}
