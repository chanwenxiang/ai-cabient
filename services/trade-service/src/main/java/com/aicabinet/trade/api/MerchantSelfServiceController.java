package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.LinePromoTaskDto;
import com.aicabinet.common.dto.LineWithdrawRequestDto;
import com.aicabinet.common.dto.MerchantPaymentOnboardingDto;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.common.dto.UpsertMerchantOnboardingRequest;
import com.aicabinet.common.dto.WarehouseTransferDto;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.service.DeviceRentalService;
import com.aicabinet.trade.service.InventoryAdjustmentService;
import com.aicabinet.trade.service.LinePromoTaskService;
import com.aicabinet.trade.service.LineWithdrawService;
import com.aicabinet.trade.service.MerchantGovernanceService;
import com.aicabinet.trade.service.MerchantOnboardingService;
import com.aicabinet.trade.service.WarehouseTransferService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 商户/线长自助面补齐（此前只有运营后台入口）：线长提现撤回/确认收款、租赁押金可见、
 * 报损/临期发起、调拨收货、线长推广任务、资质提交/重提、进件自助建单。
 * 范围一律在服务层按绑定商户/线长身份/柜机范围 fail-closed，权限码复用既有商户码。
 */
@RestController
@RequestMapping("/api/v2/merchant")
public class MerchantSelfServiceController {

    private final LineWithdrawService lineWithdrawService;
    private final DeviceRentalService deviceRentalService;
    private final InventoryAdjustmentService inventoryAdjustmentService;
    private final WarehouseTransferService warehouseTransferService;
    private final LinePromoTaskService linePromoTaskService;
    private final MerchantGovernanceService governanceService;
    private final MerchantOnboardingService onboardingService;
    private final WeChatPayProperties wxPayProperties;

    /** 商户门户闸（中危17：此前自助面无 MerchantPortalGuard，超管/未绑商户账号可直达商户入口）。 */
    private com.aicabinet.trade.support.MerchantPortalGuard merchantPortalGuard;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    public void setMerchantPortalGuard(
            com.aicabinet.trade.support.MerchantPortalGuard merchantPortalGuard) {
        this.merchantPortalGuard = merchantPortalGuard;
    }

    /** 商户入口统一过门户闸；线长提现/推广为线长身份面，不在此闸内（服务层按线长身份收口）。 */
    private void requireMerchantPortal(HttpServletRequest request) {
        if (merchantPortalGuard == null) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "商户门户校验未装配");
        }
        merchantPortalGuard.requireAccess(userId(request));
    }

    public MerchantSelfServiceController(LineWithdrawService lineWithdrawService,
                                         DeviceRentalService deviceRentalService,
                                         InventoryAdjustmentService inventoryAdjustmentService,
                                         WarehouseTransferService warehouseTransferService,
                                         LinePromoTaskService linePromoTaskService,
                                         MerchantGovernanceService governanceService,
                                         MerchantOnboardingService onboardingService,
                                         WeChatPayProperties wxPayProperties) {
        this.lineWithdrawService = lineWithdrawService;
        this.deviceRentalService = deviceRentalService;
        this.inventoryAdjustmentService = inventoryAdjustmentService;
        this.warehouseTransferService = warehouseTransferService;
        this.linePromoTaskService = linePromoTaskService;
        this.governanceService = governanceService;
        this.onboardingService = onboardingService;
        this.wxPayProperties = wxPayProperties;
    }

    // ── 线长提现撤回 / 确认收款 ──

    @RequiresPermissions("merchant:line-wallet:withdraw")
    @PostMapping("/line-wallet/withdraws/{requestId}/withdraw")
    public ApiResponse<LineWithdrawRequestDto> lineWithdrawWithdraw(
            HttpServletRequest request, @PathVariable long requestId) {
        return ApiResponse.ok(lineWithdrawService.withdrawMine(userId(request), requestId));
    }

    public record WithdrawConfirmTicketDto(Long requestId, String packageInfo, Instant expireAt,
                                           Long amountCents, String payChannel,
                                           String mchId, String appId) {}

    @RequiresPermissions("merchant:line-wallet:view")
    @GetMapping("/line-wallet/withdraws/{requestId}/confirm-ticket")
    public ApiResponse<WithdrawConfirmTicketDto> lineWithdrawConfirmTicket(
            HttpServletRequest request, @PathVariable long requestId) {
        LineWithdrawService.PayoutConfirmTicket ticket =
                lineWithdrawService.confirmTicket(userId(request), requestId);
        return ApiResponse.ok(new WithdrawConfirmTicketDto(ticket.requestId(), ticket.packageInfo(),
                ticket.expireAt(), ticket.amountCents(), ticket.payChannel(),
                wxPayProperties.mchId(), wxPayProperties.appId()));
    }

    // ── 租赁押金（商户只读） ──

    @RequiresPermissions("merchant:settlements:view")
    @GetMapping("/rental-deposits")
    public ApiResponse<List<DeviceRentalService.MerchantDepositView>> rentalDeposits(
            HttpServletRequest request) {
        requireMerchantPortal(request);
        return ApiResponse.ok(deviceRentalService.myDeposits(userId(request))); 
    }

    @RequiresPermissions("merchant:settlements:view")
    @GetMapping("/rental-deposits/{depositId}/events")
    public ApiResponse<List<DeviceRentalService.MerchantDepositEventView>> rentalDepositEvents(
            HttpServletRequest request, @PathVariable long depositId) {
        requireMerchantPortal(request);
        return ApiResponse.ok(deviceRentalService.myDepositEvents(userId(request), depositId));
    }

    // ── 报损 / 临期下架发起 ──

    public record WriteOffRequest(@NotBlank @Size(max = 64) String skuId,
                                  @Positive int quantity,
                                  @Size(max = 64) String batchNo,
                                  @NotBlank @Size(max = 16) String reasonCode,
                                  @Size(max = 200) String note,
                                  @Size(max = 64) String idempotencyKey) {}

    @RequiresPermissions("merchant:slots:edit")
    @PostMapping("/devices/{deviceId}/write-off")
    public ApiResponse<Map<String, Object>> writeOff(
            HttpServletRequest request, @PathVariable String deviceId,
            @Valid @RequestBody WriteOffRequest body) {
        requireMerchantPortal(request);
        InventoryAdjustmentService.LossRequestResult result =
                inventoryAdjustmentService.requestLossQuantityMine(userId(request), deviceId,
                        body.skuId(), body.quantity(), body.batchNo(), body.reasonCode(), body.note(),
                        body.idempotencyKey());
        return ApiResponse.ok(Map.of(
                "docNo", result.docNo(),
                "pendingApproval", result.pendingApproval(),
                "totalCostCents", result.totalCostCents(),
                "lines", result.lines()));
    }

    // ── 调拨收货 ──

    @RequiresPermissions("merchant:replenishment:view")
    @GetMapping("/warehouse/transfers")
    public ApiResponse<List<WarehouseTransferDto>> transfers(
            HttpServletRequest request,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "100") int size) {
        requireMerchantPortal(request);
        return ApiResponse.ok(warehouseTransferService.myTransfers(userId(request), status, page, size));
    }

    @RequiresPermissions("merchant:replenishment:request")
    @PostMapping("/warehouse/transfers/{transferId}/receive")
    public ApiResponse<WarehouseTransferDto> transferReceive(
            HttpServletRequest request, @PathVariable long transferId,
            @RequestBody(required = false) WarehouseTransferService.ReceiveCommand command) {
        requireMerchantPortal(request);
        return ApiResponse.ok(warehouseTransferService.receiveMine(userId(request), transferId, command));
    }

    // ── 线长推广任务 ──

    @RequiresPermissions("merchant:line-wallet:view")
    @GetMapping("/line-promo-tasks")
    public ApiResponse<PageResult<LinePromoTaskDto>> linePromoTasks(
            HttpServletRequest request,
            @RequestParam(required = false) String status,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(linePromoTaskService.myTasks(userId(request), status, page, size));
    }

    // ── 资质提交 / 重提 ──

    public record QualificationSubmitRequest(@NotBlank @Size(max = 64) String merchantId,
                                             @NotBlank @Size(max = 64) String legalPerson,
                                             @NotBlank @Size(max = 1024) String businessLicenseUrl) {}

    /** 营业执照照片上传（资质提交前置）：返回站内私有媒体 url，回填提交接口。 */
    @RequiresPermissions("merchant:profile:edit")
    @PostMapping("/qualification/business-license")
    public ApiResponse<com.aicabinet.common.dto.FileAttachmentDto> qualificationLicenseUpload(
            HttpServletRequest request,
            @RequestParam String merchantId,
            @RequestParam("file") org.springframework.web.multipart.MultipartFile file) {
        requireMerchantPortal(request);
        return ApiResponse.ok(governanceService.uploadQualificationLicense(
                userId(request), merchantId, file));
    }

    @RequiresPermissions("merchant:profile:edit")
    @PostMapping("/qualification/submit")
    public ApiResponse<MerchantGovernanceService.MerchantAccountStatusView> qualificationSubmit(
            HttpServletRequest request, @Valid @RequestBody QualificationSubmitRequest body) {
        requireMerchantPortal(request);
        return ApiResponse.ok(governanceService.submitQualification(userId(request),
                body.merchantId(), body.legalPerson(), body.businessLicenseUrl()));
    }

    // ── 进件自助建单 / 重提 ──

    @RequiresPermissions("merchant:profile:edit")
    @PostMapping("/onboarding/submit")
    public ApiResponse<MerchantPaymentOnboardingDto> onboardingSubmit(
            HttpServletRequest request, @Valid @RequestBody UpsertMerchantOnboardingRequest body) {
        requireMerchantPortal(request);
        return ApiResponse.ok(onboardingService.submitMine(userId(request), body));
    }

    private static Long userId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}
