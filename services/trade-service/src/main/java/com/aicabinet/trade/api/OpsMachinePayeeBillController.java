package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.OfflineSettlementRequest;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.domain.MachinePayeeBill;
import com.aicabinet.trade.domain.MachinePositionConfig;
import com.aicabinet.trade.service.MachinePayeeBillService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.YearMonth;
import java.util.List;

/**
 * 机器账单（付场地方，V356）：列表 / 手动出账 / 标记结清 / 点位费用配置。
 * 权限沿用设备域口径（ops:device:list 查看 / ops:device:edit 操作），费用项随时可改。
 * 查询/处置逻辑在 {@link MachinePayeeBillService}
 * （架构门禁：Controller 禁直调 Mapper）。
 */
@Tag(name = "Ops 机器账单（付场地方）")
@RestController
@RequestMapping("/api/v2/ops/admin/machine-payee-bills")
public class OpsMachinePayeeBillController {

    private final MachinePayeeBillService billService;

    public OpsMachinePayeeBillController(MachinePayeeBillService billService) {
        this.billService = billService;
    }

    @Operation(summary = "账单列表（按账期/状态）")
    @GetMapping
    @RequiresPermissions("ops:device:list")
    public ApiResponse<com.aicabinet.common.dto.PageResult<MachinePayeeBill>> list(
            HttpServletRequest request,
            @RequestParam(required = false) String billMonth,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size) {
        return ApiResponse.ok(billService.listBillsPage(operatorId(request), billMonth, status, keyword, page, size)); 
    }

    @Operation(summary = "手动出账（指定账期，幂等）")
    @PostMapping("/generate")
    @RequiresPermissions("ops:device:edit")
    public ApiResponse<Integer> generate(@RequestParam("billMonth") String billMonth) {
        // S9 P2 审计取操作者：不改签名（避免 openapi 形状门禁），从请求上下文读登录属性
        Long operatorId = null;
        var attrs = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attrs instanceof org.springframework.web.context.request.ServletRequestAttributes sra) {
            operatorId = (Long) sra.getRequest().getAttribute(
                    com.aicabinet.trade.auth.AuthInterceptor.ATTR_USER_ID);
        }
        // MA-094：裸 YearMonth.parse 非法账期 DateTimeParseException→500；顺带拦未来账期
        YearMonth month;
        try {
            month = YearMonth.parse(billMonth.trim());
        } catch (Exception e) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "billMonth 须为 YYYY-MM");
        }
        YearMonth currentMonth = YearMonth.now(com.aicabinet.trade.support.ScheduleZones.ZONE);
        if (!month.isBefore(currentMonth)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "billMonth 须为已结束的历史账期（早于 " + currentMonth + "）");
        }
        return ApiResponse.ok(billService.generateMonthly(operatorId, month));
    }

    @Operation(summary = "登记线下付款并结清")
    @PostMapping("/{billId}/settle")
    @RequiresPermissions("ops:device:edit")
    public ApiResponse<Void> settle(HttpServletRequest request, @PathVariable Long billId,
                                    @Valid @RequestBody OfflineSettlementRequest body) {
        billService.settle(operatorId(request), billId, body);
        return ApiResponse.ok(null);
    }

    @Operation(summary = "作废账单（PENDING→VOID；作废后重新出账会按当前配置重算并复活同一行）")
    @PostMapping("/{billId}/void")
    @RequiresPermissions("ops:device:edit")
    public ApiResponse<Void> voidBill(HttpServletRequest request, @PathVariable Long billId,
                                      @RequestParam(required = false) String reason) {
        // 审计 §10#71：此前全仓无作废/重算入口，出账规则配错只能改库
        billService.voidBill(operatorId(request), billId, reason);
        return ApiResponse.ok(null);
    }

    @Operation(summary = "点位费用配置（按柜）")
    @GetMapping("/config/{deviceId}")
    @RequiresPermissions("ops:device:list")
    public ApiResponse<MachinePositionConfig> config(HttpServletRequest request, @PathVariable String deviceId) {
        return ApiResponse.ok(billService.config(operatorId(request), deviceId));
    }

    @Operation(summary = "保存点位费用配置（费用项随时可改，只影响后续账期）")
    @PutMapping("/config/{deviceId}")
    @RequiresPermissions("ops:device:edit")
    public ApiResponse<Void> saveConfig(HttpServletRequest request, @PathVariable String deviceId,
                                        @RequestBody MachinePositionConfig cfg) {
        billService.saveConfig(operatorId(request), deviceId, cfg);
        return ApiResponse.ok(null);
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(com.aicabinet.trade.auth.AuthInterceptor.ATTR_USER_ID);
    }
}
