package com.aicabinet.trade.service;

import com.aicabinet.trade.auth.AccessDeniedAudit;
import com.aicabinet.trade.domain.FileAttachment;
import com.aicabinet.trade.domain.Merchant;
import com.aicabinet.trade.mapper.MerchantMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;

/**
 * 私有媒体（营业执照图 / 运营头像）的归属校验（安全修复路1，2026-12-24）。
 *
 * <p>🔴 此前两条路径只验「是运营会话」：任意运营账号（乃至被盗的低权限运营号）
 * 按自增 fileId 逐个枚举即可看遍全部商户营业执照（法人/统一信用代码/地址）
 * 与全部运营头像。现收口为归属判定，无权与不存在**同回 404 同文案**，
 * 枚举者无法区分「文件不存在」与「存在但无权」：</p>
 * <ul>
 *   <li><b>营业执照</b>：① 平台侧 = 权限码 {@code ops:merchant:license:view}
 *       （V624 seed）**且**商户范围覆盖执照所属商户（admin 全局范围天然覆盖）；
 *       ② 所属商户本人 = {@code ops_user_merchant} 绑定范围（含下级商户）覆盖
 *       所属商户，不要求运营权限码；③ 上传者本人（上传后尚未挂到商户档案时
 *       编辑表单要预览，此时所属商户尚不存在）。所属商户由
 *       {@code merchant.business_license_url} 以本图 URL 结尾反查；
 *       sha 去重下同一 fileId 可被多家商户引用，任一命中即算所属。
 *       每次放行/拒绝都落 {@code admin_audit_log}（MERCHANT_LICENSE_VIEW）。</li>
 *   <li><b>运营头像</b>：本人（uploaded_by / ref_id = 查看者）或平台管理员
 *       （{@code ops:admin}，含 {@code ops:*} 通配）。拒绝走
 *       {@link AccessDeniedAudit}（指标+限频日志）；头像是高频低敏资源，
 *       成功查看不落 DB 审计，避免审计账被头像加载刷满。</li>
 * </ul>
 */
@Service
public class PrivateMediaAccessService {

    /** 营业执照查看权限码（V624 seed，挂 ops:merchant:list 下）。 */
    public static final String LICENSE_VIEW_PERM = "ops:merchant:license:view";

    private final FileAttachmentService fileAttachmentService;
    private final MerchantMapper merchantMapper;
    private final MerchantScopeService merchantScopeService;
    private final PermissionService permissionService;
    private final AdminAuditService auditService;
    private final AccessDeniedAudit accessDeniedAudit;

    public PrivateMediaAccessService(FileAttachmentService fileAttachmentService,
                                     MerchantMapper merchantMapper,
                                     MerchantScopeService merchantScopeService,
                                     PermissionService permissionService,
                                     AdminAuditService auditService,
                                     AccessDeniedAudit accessDeniedAudit) {
        this.fileAttachmentService = fileAttachmentService;
        this.merchantMapper = merchantMapper;
        this.merchantScopeService = merchantScopeService;
        this.permissionService = permissionService;
        this.auditService = auditService;
        this.accessDeniedAudit = accessDeniedAudit;
    }

    /**
     * 营业执照图归属校验：放行返回附件行；无权抛与「不存在」同文案的 404。
     * 查看者为空（未登录）时拦截器层已 401，这里仍 fail-closed 回 404。
     */
    public FileAttachment requireBusinessLicenseForViewer(Long viewerId, Long fileId) {
        FileAttachment row = fileAttachmentService.requireBusinessLicense(fileId);
        List<String> ownerMerchantIds = ownerMerchantIds(fileId);
        String grant = licenseGrant(viewerId, row, ownerMerchantIds);
        auditService.appendLogIndependent(viewerId, "MERCHANT_LICENSE_VIEW", "MERCHANT_LICENSE",
                String.valueOf(fileId),
                "result=" + (grant == null ? "DENIED" : "GRANTED")
                        + "; via=" + (grant == null ? "-" : grant)
                        + "; merchants=" + (ownerMerchantIds.isEmpty() ? "-" : String.join(",", ownerMerchantIds)));
        if (grant == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "营业执照照片不存在");
        }
        return row;
    }

    /** 运营头像归属校验：本人或平台管理员；无权 404（与不存在同文案）。 */
    public FileAttachment requireOpsAvatarForViewer(Long viewerId, Long fileId) {
        FileAttachment row = fileAttachmentService.requireOpsAvatar(fileId);
        boolean self = viewerId != null
                && (viewerId.equals(row.getUploadedBy())
                || String.valueOf(viewerId).equals(row.getRefId()));
        if (self || permissionService.hasPermission(viewerId, "ops:admin")) {
            return row;
        }
        accessDeniedAudit.denied(viewerId, "ops:admin", "运营头像仅本人或平台管理员可查看");
        throw new ResponseStatusException(HttpStatus.NOT_FOUND, "头像不存在");
    }

    /** 放行依据（审计 via）：UPLOADER / MERCHANT_SELF / PLATFORM；null = 拒绝。 */
    private String licenseGrant(Long viewerId, FileAttachment row, List<String> ownerMerchantIds) {
        if (viewerId == null) {
            return null;
        }
        boolean uploader = viewerId.equals(row.getUploadedBy());
        boolean hasViewPerm = permissionService.hasPermission(viewerId, LICENSE_VIEW_PERM);
        boolean inScope = !ownerMerchantIds.isEmpty()
                && merchantScopeService.allowedMerchantIds(viewerId).stream()
                        .anyMatch(ownerMerchantIds::contains);
        boolean globalScope = ownerMerchantIds.isEmpty()
                && merchantScopeService.isGlobalScope(viewerId);
        if (!licenseAllowed(uploader, hasViewPerm, inScope, globalScope, !ownerMerchantIds.isEmpty())) {
            return null;
        }
        if (uploader) {
            return "UPLOADER";
        }
        return hasViewPerm ? "PLATFORM" : "MERCHANT_SELF";
    }

    /** 执照所属商户：business_license_url 以本图媒体 URL 结尾（存相对路径或完整 URL 均命中）。 */
    private List<String> ownerMerchantIds(Long fileId) {
        String suffix = "/api/v2/media/business-licenses/" + fileId;
        return merchantMapper.selectList(Wrappers.<Merchant>lambdaQuery()
                        .likeLeft(Merchant::getBusinessLicenseUrl, suffix)
                        .select(Merchant::getMerchantId))
                .stream()
                .map(Merchant::getMerchantId)
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
    }

    /**
     * 纯判定（包级可见供单测钉住口径）：上传者恒放行；平台侧须权限码 + 商户范围
     * （执照未挂商户时仅全局范围）；无权限码时仅所属商户本人（绑定范围覆盖）放行。
     */
    static boolean licenseAllowed(boolean uploader, boolean hasViewPerm,
                                  boolean inMerchantScope, boolean globalScope,
                                  boolean ownerKnown) {
        if (uploader) {
            return true;
        }
        if (hasViewPerm) {
            return inMerchantScope || (!ownerKnown && globalScope);
        }
        return inMerchantScope;
    }
}
