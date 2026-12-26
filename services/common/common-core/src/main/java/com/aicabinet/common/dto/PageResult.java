package com.aicabinet.common.dto;

import com.fasterxml.jackson.annotation.JsonView;

import java.util.List;

/**
 * 分页结果。{@code page} 回显请求页码、基数随端点契约，不在本类统一。
 *
 * <p><b>全仓分页基数约定（第18轮审查登记，标注而非改语义）</b>：主流端点
 * <b>0-based</b>（{@code page} 从 0 开始、{@code defaultValue = "0"}，如
 * {@code GET /api/v2/orders}）。仅以下 4 处历史端点是 <b>1-based</b>
 * （{@code page} 从 1 开始、{@code defaultValue = "1"}，传 {@code page<=0}
 * 按第 1 页），改语义会破坏存量客户端，禁止顺手统一：
 * <ul>
 *   <li>{@code GET /api/v2/ops/admin/site-rent-bills}（SiteRentBillController）</li>
 *   <li>{@code GET /api/v2/ops/admin/device-data-fee-bills}（DeviceDataFeeBillController）</li>
 *   <li>{@code GET /api/v2/ops/admin/finance/cabinet-monthly-pnl}（CabinetMonthlyPnlController）</li>
 *   <li>{@code GET /api/v2/ops/admin/device-rental/bills}（OpsDeviceRentalController，L-01 补登记）</li>
 * </ul>
 * 新增分页端点一律 0-based；确需 1-based 必须先登记到本清单与
 * {@code docs/API_DOCUMENTATION.md}「分页格式」，并在端点注释明示。
 */
public record PageResult<T>(
        @JsonView(OrderViews.Public.class) List<T> items,
        @JsonView(OrderViews.Public.class) int page,
        @JsonView(OrderViews.Public.class) int size,
        @JsonView(OrderViews.Public.class) long total
) {}
