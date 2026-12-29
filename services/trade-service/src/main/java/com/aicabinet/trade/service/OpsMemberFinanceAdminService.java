package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.AdjustBalanceRequest;
import com.aicabinet.common.dto.AdminUserDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.RechargeOrderDto;
import com.aicabinet.common.dto.VerifyUserRequest;
import com.aicabinet.common.util.PhoneMask;
import com.aicabinet.trade.domain.Member;
import com.aicabinet.trade.domain.RechargeOrder;
import com.aicabinet.trade.domain.UserAccount;
import com.aicabinet.trade.domain.UserInfo;
import com.aicabinet.trade.mapper.MemberMapper;
import com.aicabinet.trade.mapper.RechargeOrderMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import com.aicabinet.trade.mapper.UserBlacklistMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 运营会员/余额/充值管理（原 AdminDashboardService member finance 簇）。
 * Pass 3F：从神类拆出；消费者余额 ≠ 商户钱包（G4）。
 */
@Service
public class OpsMemberFinanceAdminService {

    private static final String CREATEDAT = "createdAt";

    private final PermissionService permissionService;
    private final UserInfoMapper userInfoRepository;
    private final UserAccountMapper userAccountRepository;
    private final MemberMapper memberRepository;
    private final UserBlacklistMapper blacklistRepository;
    private final BalanceLedgerService balanceLedgerService;
    private final AdminAuditService auditService;
    private final PaymentService paymentService;
    private final RechargeOrderMapper rechargeOrderRepository;
    private final DistributedLockService distributedLockService;

    public OpsMemberFinanceAdminService(PermissionService permissionService,
                                        UserInfoMapper userInfoRepository,
                                        UserAccountMapper userAccountRepository,
                                        MemberMapper memberRepository,
                                        UserBlacklistMapper blacklistRepository,
                                        BalanceLedgerService balanceLedgerService,
                                        AdminAuditService auditService,
                                        PaymentService paymentService,
                                        RechargeOrderMapper rechargeOrderRepository,
                                        DistributedLockService distributedLockService) {
        this.permissionService = permissionService;
        this.userInfoRepository = userInfoRepository;
        this.userAccountRepository = userAccountRepository;
        this.memberRepository = memberRepository;
        this.blacklistRepository = blacklistRepository;
        this.balanceLedgerService = balanceLedgerService;
        this.auditService = auditService;
        this.paymentService = paymentService;
        this.rechargeOrderRepository = rechargeOrderRepository;
        this.distributedLockService = distributedLockService;
    }

    public PageResult<AdminUserDto> listUsers(Long operatorId, int page, int size, Long userId,
                                              String phone, String name, String role, Boolean verified) {
        permissionService.requirePermission(operatorId, "ops:user:list");
        // 负页/0 尺寸原先 PageRequest.of 直接抛 IllegalArgument 变 500（同 listRecharges 口径钳制）
        Pageable pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100));
        Long minUserId = null;
        Long maxUserId = null;
        if (role != null && !role.isBlank()) {
            if ("OPERATOR".equalsIgnoreCase(role.trim())) {
                minUserId = CabinetConstants.OPERATOR_USER_ID_START;
            } else if ("CONSUMER".equalsIgnoreCase(role.trim())) {
                maxUserId = CabinetConstants.OPERATOR_USER_ID_START - 1;
            } else {
                // 未知 role 原先静默忽略返回全量，筛选口径撒谎
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "角色筛选不合法");
            }
        }
        Page<UserInfo> result = userInfoRepository.searchForAdmin(
                userId,
                // LIKE 通配符不进查询：phone=%/name=% 原先可枚举全量
                stripLikeWildcards(trimToNull(phone)),
                stripLikeWildcards(trimToNull(name)),
                verified,
                minUserId,
                maxUserId,
                pageable);
        List<Long> userIds = result.getContent().stream().map(UserInfo::getUserId).toList();
        Map<Long, Member> memberByUser = memberRepository.findByUserIds(userIds).stream()
                .collect(Collectors.toMap(Member::getUserId, m -> m, (a, b) -> a, java.util.HashMap::new));
        Set<Long> blacklistedUsers = blacklistRepository.findActiveUserIds(userIds);
        Map<Long, Integer> balanceByUser = userAccountRepository.findByUserIds(userIds).stream()
                .collect(Collectors.toMap(UserAccount::getUserId, UserAccount::getBalanceCents, (a, b) -> a, java.util.HashMap::new));
        return new PageResult<>(
                result.getContent().stream()
                        .map(u -> toUserDto(u,
                                balanceByUser.getOrDefault(u.getUserId(), 0),
                                memberByUser.get(u.getUserId()),
                                blacklistedUsers.contains(u.getUserId())))
                        .toList(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements()
        );
    }

    private static String stripLikeWildcards(String value) {
        if (value == null) {
            return null;
        }
        String stripped = value.replaceAll("[%_\\\\]", "");
        // 全是通配符时返回不可能命中的哨兵，绝不能回落成无筛选全量
        return stripped.isEmpty() ? "\u0000" : stripped;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    @Transactional
    public AdminUserDto adjustBalance(Long operatorId, Long userId, AdjustBalanceRequest request) {
        permissionService.requirePermission(operatorId, "ops:user:balance");
        if (userId == null || userId <= 0 || userId >= CabinetConstants.OPERATOR_USER_ID_START) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.CANNOT_ADJUST_OPERATOR_BALANCE);
        }
        if (request.reason() == null || request.reason().trim().isEmpty()
                || request.reason().trim().length() > 100) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "调整原因必填且不能超过 100 个字符");
        }
        return runWithUserBalanceLock(userId, () -> {
            UserInfo user = userInfoRepository.findById(userId)
                    .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
            // H67：幂等键绑定 userId 与金额，同键不同用户/金额互不冲突；同键同参重放仍被去重跳过
            var tracked = balanceLedgerService.changeTracked(userId, request.deltaCents(), "ADMIN_ADJUST",
                    "ADMIN-" + userId,
                    "ADMIN:" + request.idempotencyKey().trim() + ":" + userId + ":" + request.deltaCents(),
                    request.reason().trim());
            // 幂等重放未真正调账：不得再写一条 BALANCE_ADJUST 审计冒充第二次调整
            if (tracked.applied()) {
                auditService.appendLog(operatorId, "BALANCE_ADJUST", "USER", String.valueOf(userId),
                        "delta=" + request.deltaCents() + " balance=" + tracked.operation().getBalanceAfterCents()
                                + " reason=" + request.reason().trim());
            }
            return toUserDto(user);
        });
    }

    public static String userBalanceLockKey(long userId) {
        return "user:balance:" + userId;
    }

    private <T> T runWithUserBalanceLock(long userId, java.util.function.Supplier<T> action) {
        if (!distributedLockService.tryLock(userBalanceLockKey(userId), 60, 5)) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "余额处理中，请稍后重试");
        }
        try {
            return action.get();
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, e.getMessage(), e);
        } finally {
            distributedLockService.unlock(userBalanceLockKey(userId));
        }
    }

    @Transactional
    public AdminUserDto setUserVerified(Long operatorId, Long userId, VerifyUserRequest request) {
        permissionService.requirePermission(operatorId, "ops:user:verify");
        if (userId == null || userId <= 0 || userId >= CabinetConstants.OPERATOR_USER_ID_START) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, ApiMessages.INVALID_REQUEST);
        }
        UserInfo user = userInfoRepository.findById(userId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, ApiMessages.USER_NOT_FOUND));
        user.setVerified(request.verified());
        // 仅核验通过时才落姓名；取消实名带 realName 不得顺手改名
        if (request.verified() && request.realName() != null && !request.realName().isBlank()) {
            user.setName(request.realName().trim());
        }
        userInfoRepository.save(user);
        auditService.appendLog(operatorId, request.verified() ? "USER_VERIFY" : "USER_UNVERIFY", "USER",
                String.valueOf(userId), "verified=" + request.verified());
        return toUserDto(user);
    }

    @Transactional(readOnly = true)
    public PageResult<RechargeOrderDto> listRecharges(Long operatorId, int page, int size,
                                                      String status, Long userId) {
        return listRecharges(operatorId, page, size, status, userId, null);
    }

    @Transactional(readOnly = true)
    public PageResult<RechargeOrderDto> listRecharges(Long operatorId, int page, int size,
                                                      String status, Long userId, String keyword) {
        permissionService.requirePermission(operatorId, "ops:recharge:list");
        // page/size 未钳制时 PageRequest.of 对负页/0 尺寸抛 IllegalArgument 变 500
        // （余额退款/开票列表均已钳制，本处对齐）。
        Pageable pageable = PageRequest.of(Math.max(page, 0), Math.min(Math.max(size, 1), 100),
                Sort.by(Sort.Direction.DESC, CREATEDAT));
        String st = (status == null || status.isBlank()) ? null : status.trim().toUpperCase();
        Page<RechargeOrder> result = rechargeOrderRepository.search(st, userId, keyword, pageable); 
        return new PageResult<>(
                result.getContent().stream().map(this::toRechargeDto).toList(),
                result.getNumber(),
                result.getSize(),
                result.getTotalElements()
        );
    }

    // 禁止 @Transactional 包裹：PaymentService.refundRecharge 是三段式（短事务扣款提交
    // → 事务外渠道 HTTP → 短事务结案），外层事务会让扣款与渠道同事务、审计失败整单回滚
    // 而渠道钱已退。审计 appendLog 自带事务，渠道成功后独立落痕。
    public RechargeOrderDto refundRecharge(Long operatorId, String orderId, String reason) {
        permissionService.requirePermission(operatorId, "ops:recharge:edit");
        if (reason != null && reason.trim().length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "退款原因不超过 200 字");
        }
        RechargeOrderDto result = paymentService.refundRecharge(orderId, reason);
        auditService.appendLog(operatorId, "RECHARGE_REFUND", "RECHARGE", orderId,
                "userId=" + result.userId() + " amount=" + result.amountCents()
                        + " refundedCents=" + result.refundedCents());
        return result;
    }

    private RechargeOrderDto toRechargeDto(RechargeOrder order) {
        return new RechargeOrderDto(
                order.getOrderId(),
                order.getUserId(),
                order.getAmountCents(),
                order.getChannel(),
                order.getStatus(),
                order.getWxPrepayId(),
                order.getWxTransactionId(),
                order.getAlipayTradeNo(),
                order.getCreatedAt(),
                order.getPaidAt(),
                order.getRefundedAt(),
                Math.max(0, order.getRefundedCents())
        );
    }

    private AdminUserDto toUserDto(UserInfo u) {
        int balance = userAccountRepository.findById(u.getUserId())
                .map(a -> a.getBalanceCents()).orElse(0);
        Member member = memberRepository.findByUserId(u.getUserId()).orElse(null);
        boolean blacklisted = blacklistRepository.findActiveByUserId(u.getUserId()).isPresent();
        return toUserDto(u, balance, member, blacklisted);
    }

    private AdminUserDto toUserDto(UserInfo u, int balance, Member member, boolean blacklisted) {
        String role = u.getUserId() >= CabinetConstants.OPERATOR_USER_ID_START ? "OPERATOR" : "CONSUMER";
        return new AdminUserDto(
                u.getUserId(), PhoneMask.mask(u.getPhoneNumber()), resolveUserDisplayName(u), u.getNickname(), u.isVerified(),
                balance, role, u.getCreatedAt(),
                // 无会员记录回 null 由前端显「未统计」，不冒充普通会员
                member != null ? member.getMemberLevel() : null,
                member != null && member.getAvailablePoints() != null ? member.getAvailablePoints() : 0,
                blacklisted
        );
    }

    /** 列表展示名：优先实名/昵称，空则留 null 由前端显示「暂无」。 */
    private static String resolveUserDisplayName(UserInfo u) {
        if (u.getName() != null && !u.getName().isBlank()) {
            return u.getName().trim();
        }
        return null;
    }
}
