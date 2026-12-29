package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.domain.StaffWalletAccount;
import com.aicabinet.trade.domain.StaffWalletLedger;
import com.aicabinet.trade.service.AdminAuditService;
import com.aicabinet.trade.service.StaffWalletService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;

/**
 * 补货员钱包（V359，对齐老系统 CommissionAccount）：佣金入钱包（资金视角），
 * 提现=线下打款后运营标记出账（余额不足即失败——「没存钱就会提现失败」）。
 * 权限沿用线长钱包域口径 ops:line-manager:list / ops:line-manager:edit。
 */
@Tag(name = "Ops 补货员钱包")
@RestController
@RequestMapping("/api/v2/ops/admin/staff-wallets")
public class OpsStaffWalletController {

    private final StaffWalletService staffWalletService;
    private final AdminAuditService auditService;

    public OpsStaffWalletController(StaffWalletService staffWalletService, AdminAuditService auditService) {
        this.staffWalletService = staffWalletService;
        this.auditService = auditService;
    }

    private static Long operator(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }

    @Operation(summary = "补货员钱包余额列表（分页，批次B 对齐商户钱包 PageResult）")
    @GetMapping
    @RequiresPermissions("ops:line-manager:list")
    public ApiResponse<com.aicabinet.common.dto.PageResult<StaffWalletAccount>> list(
            @RequestParam(name = "keyword", required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(staffWalletService.listWalletsPaged(keyword, page, size)); 
    }

    @Operation(summary = "某补货员钱包流水")
    @GetMapping("/{staffUserId}/ledger")
    @RequiresPermissions("ops:line-manager:list")
    public ApiResponse<List<StaffWalletLedger>> ledger(@PathVariable long staffUserId) {
        return ApiResponse.ok(staffWalletService.listLedger(staffUserId));
    }

    @Operation(summary = "标记线下打款出账（余额不足即失败；每次标记=一笔独立出账流水）")
    @PostMapping("/{staffUserId}/payout")
    @RequiresPermissions("ops:line-manager:edit")
    public ApiResponse<Boolean> payout(@PathVariable long staffUserId,
                                       @RequestBody Map<String, Object> body,
                                       HttpServletRequest request) {
        if (body == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请求体不能为空");
        }
        long amountCents = parseAmountCents(body.get("amountCents"));
        String remark = body.get("remark") == null ? null : String.valueOf(body.get("remark"));
        if (remark != null && remark.length() > 200) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "remark 过长（上限 200 字）");
        }
        // 🔴 幂等键（审计 🔴5）：前端每次打开打款弹窗生成一个 requestNo，重复提交/网络重试
        // 只扣一次。AU-192（批次 8）：未传/空 ⇒ 400 拒绝——旧退化「请求内唯一键」等价于
        // 无幂等（重复点击可重复出款，真金出账面）。前端必传（打款弹窗生成）。
        String requestNo = body.get("requestNo") == null ? "" : String.valueOf(body.get("requestNo")).trim();
        if (requestNo.isBlank() || requestNo.length() > 64) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "缺少有效 requestNo（≤64 位），拒绝打款以防重复出账");
        }
        boolean applied = staffWalletService.payoutIfAbsent(staffUserId, amountCents,
                "WITHDRAW_PAYOUT", "STAFF_WITHDRAW", requestNo,
                remark == null || remark.isBlank() ? "线下打款出账" : remark.trim());
        // MA-074：这是**真金出账**的销账动作，此前全类零留痕、也没取操作者
        // （同族 ADJUST/PAYOUT 都有台账）。幂等命中（applied=false）刻意不留痕——
        // 那笔出账在首次标记时已记过，重放再记会让审计里出现两笔不存在的出款。
        if (applied) {
            auditService.appendLog(operator(request), "STAFF_WALLET_PAYOUT", "STAFF_WALLET",
                    String.valueOf(staffUserId),
                    "amountCents=" + amountCents + ",requestNo=" + requestNo);
        }
        return ApiResponse.ok(applied);
    }

    /** 金额整数分：缺失/小数/非数字一律 400，不让 NumberFormatException 变 500。 */
    private static long parseAmountCents(Object raw) {
        if (raw instanceof Number number) {
            try {
                long value = new java.math.BigDecimal(number.toString()).longValueExact();
                if (value <= 0) {
                    throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                            "amountCents 须为正整数（分）");
                }
                return value;
            } catch (ArithmeticException | NumberFormatException e) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "amountCents 须为正整数（分）");
            }
        }
        if (raw == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "amountCents 必填（分）");
        }
        try {
            long value = Long.parseLong(String.valueOf(raw).trim());
            if (value <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "amountCents 须为正整数（分）");
            }
            return value;
        } catch (NumberFormatException e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "amountCents 须为正整数（分）");
        }
    }
}
