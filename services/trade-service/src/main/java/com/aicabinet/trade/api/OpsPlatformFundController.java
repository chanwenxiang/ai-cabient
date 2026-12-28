package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.domain.PlatformFundAccount;
import com.aicabinet.trade.domain.PlatformFundFlow;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.PlatformFundService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 平台资金池台账（CB-033）：渠道账户余额登记（充值/归集/调整）与流水查询。
 *
 * <p>查看沿用「资金账单」菜单既有权限 {@code ops:fund:list}；
 * 写动作（登记充值/归集/调整）为新增按钮权限 {@code ops:fund:manage}（V341 种子）。</p>
 *
 * <p>S9 归因（MA-082/115 家族）：四个写动作全部 appendLog——资金池操作虽已有
 * platform_fund_flow 台账流水，但那不是 operator 归因；审计补「谁在何时动了资金池」。</p>
 */
@RestController
@RequestMapping("/api/v2/ops/admin")
public class OpsPlatformFundController {

    private static final String BIZ_PLATFORM_FUND = "PLATFORM_FUND_ACCOUNT";
    /** 手动资金动作幂等键（2026-12-15 审查 P1-1，CB-089）。 */
    private static final String REQUESTNO = "requestNo";

    private final PlatformFundService platformFundService;
    private final AdminAuditService auditService;

    public OpsPlatformFundController(PlatformFundService platformFundService,
                                     AdminAuditService auditService) {
        this.platformFundService = platformFundService;
        this.auditService = auditService;
    }

    @RequiresPermissions("ops:fund:list")
    @GetMapping("/platform-fund/accounts")
    public ApiResponse<List<PlatformFundAccount>> accounts() {
        return ApiResponse.ok(platformFundService.listAccounts());
    }

    @RequiresPermissions("ops:fund:list")
    @GetMapping("/platform-fund/accounts/{accountId}/flows")
    public ApiResponse<List<PlatformFundFlow>> flows(@PathVariable long accountId,
                                                     @RequestParam(defaultValue = "50") int limit) {
        return ApiResponse.ok(platformFundService.listFlows(accountId, limit));
    }

    @RequiresPermissions("ops:fund:manage")
    @PostMapping("/platform-fund/accounts")
    public ApiResponse<PlatformFundAccount> create(@RequestBody Map<String, Object> body,
                                                   HttpServletRequest request) {
        long initial = body == null ? 0L : integralCents(body.get("initialBalanceCents"));
        Long operatorId = operatorId(request);
        PlatformFundAccount created = platformFundService.createAccount(
                str(body.get("channel")), str(body.get("accountName")), initial,
                operatorId, str(body.get("remark")));
        auditService.appendLog(operatorId, "PLATFORM_FUND_CREATE", BIZ_PLATFORM_FUND,
                String.valueOf(created.getAccountId()),
                "渠道=" + created.getChannel() + " 账户=" + created.getAccountName()
                        + " 初始=" + initial + "分");
        return ApiResponse.ok(created);
    }

    @RequiresPermissions("ops:fund:manage")
    @PostMapping("/platform-fund/accounts/{accountId}/recharge")
    public ApiResponse<PlatformFundAccount> recharge(@PathVariable long accountId,
                                                     @RequestBody Map<String, Object> body,
                                                     HttpServletRequest request) {
        long amt = amount(body);
        Long operatorId = operatorId(request);
        String requestNo = str(body.get(REQUESTNO));
        PlatformFundAccount after = platformFundService.recharge(
                accountId, amt, operatorId, str(body.get("remark")), requestNo);
        auditService.appendLog(operatorId, "PLATFORM_FUND_RECHARGE", BIZ_PLATFORM_FUND,
                String.valueOf(accountId),
                "金额=" + amt + "分 余额=" + after.getBalanceCents() + "分 requestNo=" + requestNo);
        return ApiResponse.ok(after);
    }

    @RequiresPermissions("ops:fund:manage")
    @PostMapping("/platform-fund/accounts/{accountId}/sweep")
    public ApiResponse<PlatformFundAccount> sweep(@PathVariable long accountId,
                                                  @RequestBody Map<String, Object> body,
                                                  HttpServletRequest request) {
        long amt = amount(body);
        Long operatorId = operatorId(request);
        String requestNo = str(body.get(REQUESTNO));
        PlatformFundAccount after = platformFundService.sweep(
                accountId, amt, operatorId, str(body.get("remark")), requestNo);
        auditService.appendLog(operatorId, "PLATFORM_FUND_SWEEP", BIZ_PLATFORM_FUND,
                String.valueOf(accountId),
                "归集=" + amt + "分 余额=" + after.getBalanceCents() + "分 requestNo=" + requestNo);
        return ApiResponse.ok(after);
    }

    @RequiresPermissions("ops:fund:manage")
    @PostMapping("/platform-fund/accounts/{accountId}/adjust")
    public ApiResponse<PlatformFundAccount> adjust(@PathVariable long accountId,
                                                   @RequestBody Map<String, Object> body,
                                                   HttpServletRequest request) {
        long amt = signedAmount(body);
        Long operatorId = operatorId(request);
        String requestNo = str(body.get(REQUESTNO));
        PlatformFundAccount after = platformFundService.adjust(
                accountId, amt, operatorId, str(body.get("remark")), requestNo);
        auditService.appendLog(operatorId, "PLATFORM_FUND_ADJUST", BIZ_PLATFORM_FUND,
                String.valueOf(accountId),
                "调整=" + amt + "分 余额=" + after.getBalanceCents() + "分 requestNo=" + requestNo);
        return ApiResponse.ok(after);
    }

    /** 停用账户（余额须为 0）；body {reason} 必填，审计在服务层按真实状态迁移写。 */
    @RequiresPermissions("ops:fund:manage")
    @PostMapping("/platform-fund/accounts/{accountId}/disable")
    public ApiResponse<PlatformFundAccount> disable(@PathVariable long accountId,
                                                     @RequestBody(required = false) Map<String, Object> body,
                                                     HttpServletRequest request) {
        String reason = body == null ? null : str(body.get("reason"));
        if (reason == null || reason.isBlank()) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "停用理由不能为空");
        }
        return ApiResponse.ok(platformFundService.disableAccount(accountId, operatorId(request), reason));
    }

    /** 启用已停用账户；审计在服务层按真实状态迁移写。 */
    @RequiresPermissions("ops:fund:manage")
    @PostMapping("/platform-fund/accounts/{accountId}/enable")
    public ApiResponse<PlatformFundAccount> enable(@PathVariable long accountId,
                                                    HttpServletRequest request) {
        return ApiResponse.ok(platformFundService.enableAccount(accountId, operatorId(request)));
    }

    private static long amount(Map<String, Object> body) {
        return body == null ? 0L : integralCents(body.get("amountCents"));
    }

    /**
     * 金额必须是整数分：此前强转 Number + longValue()，字符串金额直接 ClassCast 500，
     * 小数金额（如 100.9）被静默截断成 100 分入账——资金入口不许截断。
     */
    private static long integralCents(Object value) {
        if (value == null) {
            return 0L;
        }
        if (!(value instanceof Number number)) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "金额必须为整数分");
        }
        try {
            return new java.math.BigDecimal(number.toString()).longValueExact();
        } catch (ArithmeticException | NumberFormatException e) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "金额必须为整数分");
        }
    }

    private static long signedAmount(Map<String, Object> body) {
        return amount(body);
    }

    private static String str(Object o) {
        return o == null ? null : String.valueOf(o);
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}
