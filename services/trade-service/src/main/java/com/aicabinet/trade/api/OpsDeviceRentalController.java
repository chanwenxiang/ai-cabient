package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.PageResult;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.domain.DeviceRentalBill;
import com.aicabinet.trade.domain.DeviceRentalDeposit;
import com.aicabinet.trade.domain.DeviceRentalDepositEvent;
import com.aicabinet.trade.service.DeviceRentalService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/**
 * 设备租赁闭环（CB-034）：押金收据化（登记/扣款/结算）+ 月租应收账单（出账/标记已付/作废）。
 *
 * <p>查看沿用「资金账单」菜单既有权限 {@code ops:fund:list}；
 * 写动作为新增按钮权限 {@code ops:rental:manage}（V342 种子）。</p>
 */
@RestController
@RequestMapping("/api/v2/ops/admin/device-rental")
public class OpsDeviceRentalController {

    private final DeviceRentalService rentalService;

    public OpsDeviceRentalController(DeviceRentalService rentalService) {
        this.rentalService = rentalService;
    }

    // ── 押金 ──────────────────────────────────────────────────────────────

    /**
     * MA-316（2026-11-17）：读侧同样要带操作者——押金金额/事件是商户级敏感数据，
     * 服务层按 {@code pushdownDeviceIds} 下推数据范围（全局账号不限，域受限账号只见范围内柜机）。
     */
    @RequiresPermissions("ops:fund:list")
    @GetMapping("/deposits")
    public ApiResponse<List<DeviceRentalDeposit>> deposits(HttpServletRequest request) {
        return ApiResponse.ok(rentalService.listDeposits(operatorId(request)));
    }

    @RequiresPermissions("ops:fund:list")
    @GetMapping("/deposits/{depositId}/events")
    public ApiResponse<List<DeviceRentalDepositEvent>> depositEvents(HttpServletRequest request,
                                                                     @PathVariable long depositId) {
        return ApiResponse.ok(rentalService.listDepositEvents(operatorId(request), depositId));
    }

    @RequiresPermissions("ops:rental:manage")
    @PostMapping("/deposits")
    public ApiResponse<DeviceRentalDeposit> registerDeposit(@RequestBody Map<String, Object> body,
                                                            HttpServletRequest request) {
        return ApiResponse.ok(rentalService.registerDeposit(operatorId(request), str(body.get("deviceId")),
                amount(body), str(body.get("remark")),
                longOrNull("monthlyRefundCents", body.get("monthlyRefundCents")),
                intOrNull("refundStartMonth", body.get("refundStartMonth")),
                longOrNull("expireRewardCents", body.get("expireRewardCents")),
                longOrNull("installFeeDeductCents", body.get("installFeeDeductCents")),
                boolOrNull(body.get("installFeeClawbackEnabled")),
                intOrNull("contractYears", body.get("contractYears"))));
    }

    @RequiresPermissions("ops:rental:manage")
    @PostMapping("/deposits/{depositId}/deduct")
    public ApiResponse<DeviceRentalDeposit> deduct(@PathVariable long depositId,
                                                   @RequestBody Map<String, Object> body,
                                                   HttpServletRequest request) {
        return ApiResponse.ok(rentalService.deduct(operatorId(request), depositId,
                amount(body), str(body.get("reason"))));
    }

    @RequiresPermissions("ops:rental:manage")
    @PostMapping("/deposits/{depositId}/settle")
    public ApiResponse<DeviceRentalDeposit> settle(@PathVariable long depositId,
                                                   @RequestBody(required = false) Map<String, Object> body,
                                                   HttpServletRequest request) {
        return ApiResponse.ok(rentalService.settle(operatorId(request), depositId,
                body == null ? null : str(body.get("remark"))));
    }

    @RequiresPermissions("ops:rental:manage")
    @PostMapping("/deposits/{depositId}/void")
    public ApiResponse<DeviceRentalDeposit> voidDeposit(@PathVariable long depositId,
                                                        @RequestBody(required = false) Map<String, Object> body,
                                                        HttpServletRequest request) {
        return ApiResponse.ok(rentalService.voidDeposit(operatorId(request), depositId,
                body == null ? null : str(body.get("reason"))));
    }

    // ── 月租账单 ──────────────────────────────────────────────────────────

    // 分页 1-based 历史例外（page 从 1 开始、默认 1）：例外清单见 PageResult 类注释，勿改 0-based
    @RequiresPermissions("ops:fund:list")
    @GetMapping("/bills")
    public ApiResponse<PageResult<DeviceRentalBill>> bills(@RequestParam(required = false) String billMonth,
                                                           @RequestParam(required = false) String status,
                                                           @RequestParam(required = false) String deviceId,
                                                           @RequestParam(required = false) String keyword,
                                                           @RequestParam(required = false) String overdue,
                                                           @RequestParam(defaultValue = "1") int page,
                                                           @RequestParam(defaultValue = "20") int size,
                                                           HttpServletRequest request) {
        boolean overdueOnly = "1".equals(overdue) || "true".equalsIgnoreCase(overdue);
        return ApiResponse.ok(rentalService.listBills(operatorId(request), billMonth, status, deviceId, keyword, overdueOnly, page, size));  
    }

    @RequiresPermissions("ops:rental:manage")
    @PostMapping("/bills/generate")
    public ApiResponse<Object> generate(@RequestBody Map<String, Object> body,
                                        HttpServletRequest request) {
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        String deviceId = str(body.get("deviceId"));
        String billMonth = str(body.get("billMonth"));
        if (deviceId != null && !deviceId.isBlank()) {
            return ApiResponse.ok(rentalService.generateBill(operatorId(request), deviceId, billMonth));
        }
        return ApiResponse.ok(rentalService.generateAll(operatorId(request), billMonth));
    }

    @RequiresPermissions("ops:rental:manage")
    @PostMapping("/bills/{billId}/mark-paid")
    public ApiResponse<DeviceRentalBill> markPaid(@PathVariable long billId, HttpServletRequest request) {
        return ApiResponse.ok(rentalService.markPaid(operatorId(request), billId));
    }

    @RequiresPermissions("ops:rental:manage")
    @PostMapping("/bills/{billId}/void")
    public ApiResponse<DeviceRentalBill> voidBill(@PathVariable long billId, HttpServletRequest request) {
        return ApiResponse.ok(rentalService.voidBill(operatorId(request), billId));
    }

    /** 金额整数分严格解析：字符串/小数/缺失一律 400（原强转 Number 遇字符串 500、小数静默截断）。 */
    private static long amount(Map<String, Object> body) {
        Object raw = body == null ? null : body.get("amountCents");
        if (raw == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amountCents 必填（分）");
        }
        try {
            return new java.math.BigDecimal(String.valueOf(raw).trim()).longValueExact();
        } catch (RuntimeException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amountCents 须为整数（分）");
        }
    }

    private static Long longOrNull(String field, Object v) {
        if (v == null || String.valueOf(v).isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(String.valueOf(v).trim());
        } catch (NumberFormatException e) {
            // MA-118：原来吞掉 NumberFormatException 返回 null ⇒ 「填了但填错」和「没填」不可区分，
            // 月退额静默丢失、contractYears 静默落到默认 5 年（而押金已经真扣了商户余额）
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 必须是整数");
        }
    }

    private static Integer intOrNull(String field, Object v) {
        Long parsed = longOrNull(field, v);
        if (parsed == null) {
            return null;
        }
        if (parsed > Integer.MAX_VALUE || parsed < Integer.MIN_VALUE) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, field + " 超出可接受范围");
        }
        return parsed.intValue();
    }

    private static Boolean boolOrNull(Object v) {
        if (v == null) return null;
        if (v instanceof Boolean b) return b;
        String s = String.valueOf(v).trim();
        if ("true".equalsIgnoreCase(s)) return Boolean.TRUE;
        if ("false".equalsIgnoreCase(s)) return Boolean.FALSE;
        // 垃圾值不得静默落 false（倒扣开关填错与没开不可区分）
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "installFeeClawbackEnabled 必须是布尔值");
    }


    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}
