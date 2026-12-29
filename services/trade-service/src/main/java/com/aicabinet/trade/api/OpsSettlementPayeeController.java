package com.aicabinet.trade.api;

import com.aicabinet.common.dto.ApiResponse;
import com.aicabinet.common.dto.SettlementPayeeAccountDto;
import com.aicabinet.common.dto.SettlementPayeeAccountUpsertRequest;
import com.aicabinet.common.dto.SettlementPayeeDto;
import com.aicabinet.common.dto.SettlementPayeeUpsertRequest;
import com.aicabinet.trade.auth.AuthInterceptor;
import com.aicabinet.trade.auth.RequiresPermissions;
import com.aicabinet.trade.service.SettlementPayeeService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@Tag(name = "Ops 第三方收款方")
@RestController
@RequestMapping("/api/v2/ops/admin/settlement-payees")
public class OpsSettlementPayeeController {
    private final SettlementPayeeService service;

    public OpsSettlementPayeeController(SettlementPayeeService service) {
        this.service = service;
    }

    @Operation(summary = "收款方列表（含掩码账户）")
    @GetMapping
    @RequiresPermissions("ops:settlement:view")
    public ApiResponse<?> list(HttpServletRequest request,
                               @RequestParam(required = false) String category,
                               @RequestParam(required = false) String status,
                               @RequestParam(required = false) String keyword,
                               @RequestParam(required = false) String supplierId,
                               @RequestParam(required = false) Long siteContractId,
                               @RequestParam(required = false) String deviceId,
                               @RequestParam(required = false) Integer page,
                               @RequestParam(required = false) Integer size,
                               @RequestParam(required = false) String sortDir) {
        // 带 page 走服务端分页（管理页）；不带保持数组（收款方选择器按主体过滤取全量）
        if (page != null) {
            return ApiResponse.ok(service.listPage(operatorId(request), category, status, keyword,
                    supplierId, siteContractId, deviceId, page, size == null ? 20 : size, sortDir));
        }
        return ApiResponse.ok(service.list(operatorId(request), category, status, keyword,
                supplierId, siteContractId, deviceId));
    }

    @Operation(summary = "新增收款方")
    @PostMapping
    @RequiresPermissions("ops:settlement:edit")
    public ApiResponse<SettlementPayeeDto> create(HttpServletRequest request,
                                                  @Valid @RequestBody SettlementPayeeUpsertRequest body) {
        return ApiResponse.ok(service.create(operatorId(request), body));
    }

    @Operation(summary = "修改收款方")
    @PutMapping("/{payeeId}")
    @RequiresPermissions("ops:settlement:edit")
    public ApiResponse<SettlementPayeeDto> update(HttpServletRequest request,
                                                  @PathVariable Long payeeId,
                                                  @Valid @RequestBody SettlementPayeeUpsertRequest body) {
        return ApiResponse.ok(service.update(operatorId(request), payeeId, body));
    }

    @Operation(summary = "新增收款账户（账号加密存储）")
    @PostMapping("/{payeeId}/accounts")
    @RequiresPermissions("ops:settlement:edit")
    public ApiResponse<SettlementPayeeAccountDto> createAccount(HttpServletRequest request,
                                                                @PathVariable Long payeeId,
                                                                @Valid @RequestBody SettlementPayeeAccountUpsertRequest body) {
        // 路径与 body 的 payeeId 不一致绝不静默改写：账号可能被加到另一个收款方名下。
        if (body.payeeId() == null || !payeeId.equals(body.payeeId())) {
            throw new org.springframework.web.server.ResponseStatusException(
                    org.springframework.http.HttpStatus.BAD_REQUEST, "路径收款方与请求体收款方不一致");
        }
        SettlementPayeeAccountUpsertRequest fixed = new SettlementPayeeAccountUpsertRequest(
                payeeId, body.channel(), body.accountType(), body.accountName(), body.accountNo(),
                body.bankName(), body.bankProvince(), body.bankCity(), body.bankBranch(),
                body.bankCode(), body.asDefault());
        return ApiResponse.ok(service.createAccount(operatorId(request), fixed));
    }

    @Operation(summary = "设默认收款账户")
    @PostMapping("/{payeeId}/accounts/{accountId}/default")
    @RequiresPermissions("ops:settlement:edit")
    public ApiResponse<SettlementPayeeAccountDto> setDefault(HttpServletRequest request,
                                                             @PathVariable Long payeeId,
                                                             @PathVariable Long accountId) {
        return ApiResponse.ok(service.setDefault(operatorId(request), payeeId, accountId));
    }

    @Operation(summary = "停用收款账户")
    @PostMapping("/{payeeId}/accounts/{accountId}/disable")
    @RequiresPermissions("ops:settlement:edit")
    public ApiResponse<Void> disableAccount(HttpServletRequest request,
                                            @PathVariable Long payeeId,
                                            @PathVariable Long accountId) {
        service.disableAccount(operatorId(request), payeeId, accountId);
        return ApiResponse.ok(null);
    }

    private static Long operatorId(HttpServletRequest request) {
        return (Long) request.getAttribute(AuthInterceptor.ATTR_USER_ID);
    }
}
