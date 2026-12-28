package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ConfirmLedgerSplitRequest;
import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.FileAttachmentDto;
import com.aicabinet.common.dto.MerchantDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.ProfitSharingStatusDto;
import com.aicabinet.common.dto.RevenueSplitDto;
import com.aicabinet.common.dto.SubmitProfitSharingRequest;
import com.aicabinet.common.dto.UpsertMerchantRequest;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RateLimited;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.ApiRateLimitService;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.FileAttachmentService;
import com.aicabinet.trade.service.MerchantService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/api/v2/ops/admin/merchants")
public class MerchantAdminController {

    private final MerchantService merchantService;
    private final FileAttachmentService fileAttachmentService;
    private final AdminAuditService auditService;

    public MerchantAdminController(MerchantService merchantService,
                                   FileAttachmentService fileAttachmentService,
                                   AdminAuditService auditService) {
        this.merchantService = merchantService;
        this.fileAttachmentService = fileAttachmentService;
        this.auditService = auditService;
    }

    @RequiresPermissions("ops:merchant:list")
    @RateLimited(ApiRateLimitService.ACTION_SEARCH)
    @GetMapping
    public ApiResponse<PageResult<MerchantDto>> list(
            HttpServletRequest request,
            @RequestParam(name = "q", required = false) String q,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size) {
        return ApiResponse.ok(merchantService.listMerchantsPage(operatorId(request), page, size, q));
    }

    /** 商户详情（全量未脱敏）：列表已脱敏，编辑页打开时按编辑权限拉详情。 */
    @RequiresPermissions("ops:merchant:edit")
    @GetMapping("/{merchantId}")
    public ApiResponse<MerchantDto> detail(
            HttpServletRequest request,
            @PathVariable String merchantId) {
        return ApiResponse.ok(merchantService.getMerchantDetail(operatorId(request), merchantId));
    }

    @RequiresPermissions("ops:merchant:edit")
    @PostMapping
    public ApiResponse<MerchantDto> upsert(
            HttpServletRequest request,
            @Valid @RequestBody UpsertMerchantRequest body) {
        return ApiResponse.ok(merchantService.upsertMerchant(operatorId(request), body));
    }

    /** MA-404：商户营业执照图上传（提现资质）。资质字段此前是手贴 URL 文本框，运营无图床 ⇒ 恒空 ⇒ 提现资质门禁恒拦。 */
    @RequiresPermissions("ops:merchant:edit")
    @RateLimited(ApiRateLimitService.ACTION_UPLOAD)
    @PostMapping(value = "/license-upload", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ApiResponse<FileAttachmentDto> uploadBusinessLicense(
            HttpServletRequest request,
            @RequestPart("file") MultipartFile file) {
        FileAttachmentDto dto = fileAttachmentService.uploadBusinessLicense(operatorId(request), file);
        // 提现资质材料属于「谁能代商户提现」的依据，上传必须留痕（sha 去重命中时也记，便于查明谁先传的）。
        auditService.appendLog(operatorId(request), "MERCHANT_LICENSE_UPLOAD", "MERCHANT_LICENSE",
                dto.fileId() == null ? null : String.valueOf(dto.fileId()),
                "上传营业执照图片 " + (dto.fileName() == null ? "" : dto.fileName())
                        + " size=" + dto.fileSize());
        return ApiResponse.ok(dto);
    }

    @RequiresPermissions("ops:merchant:split")
    @GetMapping("/profit-sharing/status")
    public ApiResponse<ProfitSharingStatusDto> profitSharingStatus(HttpServletRequest request) {
        return ApiResponse.ok(merchantService.profitSharingStatus(operatorId(request)));
    }

    @RequiresPermissions("ops:merchant:split")
    @GetMapping("/revenue-splits")
    public ApiResponse<PageResult<RevenueSplitDto>> revenueSplits(
            HttpServletRequest request,
            @RequestParam(name = "page", defaultValue = "0") int page,
            @RequestParam(name = "size", defaultValue = "20") int size,
            @RequestParam(name = "merchantKeyword", required = false) String merchantKeyword,
            @RequestParam(name = "merchantId", required = false) String merchantId,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "deviceId", required = false) String deviceId,
            @RequestParam(name = "keyword", required = false) String keyword) {
        // merchantKeyword 支持商户名称/编号；merchantId 为旧深链兼容别名
        String merchantFilter = merchantKeyword != null && !merchantKeyword.isBlank()
                ? merchantKeyword : merchantId;
        return ApiResponse.ok(merchantService.listSplits(
                operatorId(request), page, size, merchantFilter, status, deviceId, keyword));
    }

    @RequiresPermissions(value = {"ops:merchant:export", "ops:merchant:split"},
            logical = RequiresPermissions.Logical.AND)
    @GetMapping(value = "/revenue-splits/export", produces = "text/csv")
    public ResponseEntity<byte[]> exportRevenueSplits(
            HttpServletRequest request,
            @RequestParam(name = "merchantKeyword", required = false) String merchantKeyword,
            @RequestParam(name = "merchantId", required = false) String merchantId,
            @RequestParam(name = "status", required = false) String status,
            @RequestParam(name = "deviceId", required = false) String deviceId,
            @RequestParam(name = "keyword", required = false) String keyword) {
        String merchantFilter = merchantKeyword != null && !merchantKeyword.isBlank()
                ? merchantKeyword : merchantId;
        byte[] csv = merchantService.exportSplitsCsv(
                operatorId(request), merchantFilter, status, deviceId, keyword);
        return ResponseEntity.ok()
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"revenue-splits.csv\"")
                .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
                .body(csv);
    }

    @RequiresPermissions("ops:merchant:split")
    @PostMapping("/revenue-splits/{splitId}/wechat-submit")
    public ApiResponse<RevenueSplitDto> submitWeChatProfitSharing(
            HttpServletRequest request,
            @PathVariable String splitId,
            @Valid @RequestBody(required = false) SubmitProfitSharingRequest body) {
        return ApiResponse.ok(merchantService.submitWeChatProfitSharing(operatorId(request), splitId, body));
    }

    @RequiresPermissions("ops:merchant:split")
    @PostMapping("/revenue-splits/{splitId}/wechat-refresh")
    public ApiResponse<RevenueSplitDto> refreshWeChatProfitSharing(
            HttpServletRequest request,
            @PathVariable String splitId) {
        return ApiResponse.ok(merchantService.refreshWeChatProfitSharing(operatorId(request), splitId));
    }

    @RequiresPermissions("ops:merchant:split")
    @PostMapping("/revenue-splits/{splitId}/confirm-ledger")
    public ApiResponse<RevenueSplitDto> confirmLedgerOnly(
            HttpServletRequest request,
            @PathVariable String splitId,
            @Valid @RequestBody ConfirmLedgerSplitRequest body) {
        return ApiResponse.ok(merchantService.confirmLedgerOnly(operatorId(request), splitId, body.reason()));
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}
