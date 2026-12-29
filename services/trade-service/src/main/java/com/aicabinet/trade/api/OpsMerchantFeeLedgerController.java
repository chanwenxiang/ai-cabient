package com.aicabinet.trade.api;

import com.aicabinet.trade.auth.AuthInterceptor;
import jakarta.servlet.http.HttpServletRequest;
import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.domain.MerchantFeeLedger;
import com.aicabinet.trade.service.MerchantDailyIncomeNotifyScheduler;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.MerchantFeeLedgerService;
import com.aicabinet.trade.support.ScheduleZones;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.List;
import java.util.Map;

/**
 * 商户费用台账（V355）：列表 / 标记结清 / 按日期重跑日扣。
 * 审计 🔴1 修复：此前台账只写不查、无结清入口（PENDING 永久堆积、运营无法对账）。
 * 权限沿用商户资金域口径 ops:merchant-withdraw（list 查看 / adjust 资金处置——
 * 结清=资金台账处置，2026-10-14 由 edit 改 adjust：edit 未种入 ops_permission，adjust 已种子）。
 * 2026-10-16 F-2/F-4 拍板：扣款成功即写 SETTLED 行，漏扣**不自动回补**，由此处的
 * 「按日期重跑日扣」人工补（幂等只补「那天没扣成」的商户，不重扣、不追平当天改过的费率）。
 */
@Tag(name = "Ops 商户费用台账")
@RestController
@RequestMapping("/api/v2/ops/admin/merchant-fee-ledgers")
public class OpsMerchantFeeLedgerController {

    /** 重跑回溯上限（天）：补扣是「补昨天/上周漏的那一天」，不是随便往历史里扣钱。 */
    static final int RERUN_LOOKBACK_DAYS = 92;

    private final MerchantFeeLedgerService feeLedgerService;
    private final AdminAuditService auditService;
    private final MerchantDailyIncomeNotifyScheduler feeScheduler;
    private final com.aicabinet.trade.service.MerchantScopeService merchantScopeService;

    public OpsMerchantFeeLedgerController(MerchantFeeLedgerService feeLedgerService, AdminAuditService auditService,
                                          MerchantDailyIncomeNotifyScheduler feeScheduler,
                                          com.aicabinet.trade.service.MerchantScopeService merchantScopeService) {
        this.feeLedgerService = feeLedgerService;
        this.auditService = auditService;
        this.feeScheduler = feeScheduler;
        this.merchantScopeService = merchantScopeService;
    }

    @Operation(summary = "台账列表（按商户/状态/费用类型过滤）")
    @GetMapping
    @RequiresPermissions("ops:merchant-withdraw:list")
    public ApiResponse<com.aicabinet.common.dto.PageResult<MerchantFeeLedger>> list(
            HttpServletRequest request,
            @RequestParam(required = false) String merchantId,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String feeType,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String sortDir) {
        return ApiResponse.ok(feeLedgerService.listPage(
                operatorId(request), merchantId, status, feeType, page, size, sortDir, keyword));
    }

    @Operation(summary = "标记结清（线下收款后；幂等：已结清直接返回）")
    @PostMapping("/{ledgerId}/settle")
    @RequiresPermissions("ops:merchant-withdraw:adjust")
    public ApiResponse<MerchantFeeLedger> settle(HttpServletRequest request,@PathVariable Long ledgerId,
                                                 @RequestParam(required = false) String remark) {
        return ApiResponse.ok(feeLedgerService.settle(operatorId(request), ledgerId, remark));
    }

    @Operation(summary = "撤销费用台账（仅待结清，理由必填）")
    @PostMapping("/{ledgerId}/void")
    @RequiresPermissions("ops:merchant-withdraw:adjust")
    public ApiResponse<MerchantFeeLedger> voidLedger(HttpServletRequest request,
                                                     @PathVariable Long ledgerId,
                                                     @RequestBody(required = false) Map<String, String> body) {
        String reason = body == null ? null : body.get("reason");
        return ApiResponse.ok(feeLedgerService.voidLedger(operatorId(request), ledgerId, reason));
    }

    @Operation(summary = "按日期重跑周期费用日扣（F-4 拍板：漏扣不自动补，人工带日期补跑）")
    @PostMapping("/rerun-daily-fees")
    @RequiresPermissions("ops:merchant-withdraw:adjust")
    public ApiResponse<Map<String, Object>> rerunDailyFees(HttpServletRequest request, @RequestParam String feeDate,
                                                           @RequestParam(required = false) Boolean confirmAll) {
        LocalDate date = parseFeeDate(feeDate);
        LocalDate today = LocalDate.now(ScheduleZones.ZONE);
        if (date.isAfter(today.minusDays(1))) {
            // 只允许重跑「已过去的一天」：跑今天/未来等于提前扣商户的钱
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "feeDate 只能是不晚于昨天的日期（避免提前扣费），当前允许到 " + today.minusDays(1));
        }
        if (date.isBefore(today.minusDays(RERUN_LOOKBACK_DAYS))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "feeDate 回溯不得超过 " + RERUN_LOOKBACK_DAYS + " 天（久历史请走线下对账）");
        }
        // 审计 §10#73：本接口是**全平台真扣**（逐商户 debitIfAbsentAllowNegative），原来只校验权限码，
        // 任何持 ops:merchant-withdraw:adjust 的域受限账号点一下就能对全平台商户实扣费用。
        // 两道闸（放在扣款前）：① 仅全域账号可执行；② 必须显式二次确认 confirmAll=true。
        Long operatorId = operatorId(request);
        if (!merchantScopeService.isGlobalScope(operatorId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN,
                    "按日期重跑日扣是全平台动作，仅全域账号可执行；片区账请走线下对账");
        }
        if (!Boolean.TRUE.equals(confirmAll)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "该操作会对全平台商户实扣当日周期费用，请带 confirmAll=true 二次确认");
        }
        long charged = feeScheduler.rerunDailyFees(date);
        // MA-091：这条分支会经 debitIfAbsentAllowNegative **真扣商户钱包**，此前零归因
        auditService.appendLog(operatorId, "MERCHANT_FEE_RERUN_DAILY", "MERCHANT_FEE_LEDGER",
                date.toString(), "chargedCents=" + charged + ";confirmAll=" + confirmAll);
        return ApiResponse.ok(Map.of(
                "feeDate", date.toString(),
                "chargedCents", charged,
                "note", "只补「该日没扣成」的商户：已扣过的不重扣，当天改过费率的也不会追平差额"));
    }

    private static LocalDate parseFeeDate(String feeDate) {
        try {
            return LocalDate.parse(feeDate.trim());
        } catch (DateTimeParseException | NullPointerException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "feeDate 须为 YYYY-MM-DD");
        }
    }
    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }

}
