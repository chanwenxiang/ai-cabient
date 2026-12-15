package com.aicabinet.common.dto;

import java.util.List;

/**
 * 备货单跨单汇总（CB-104「汇总」，2026-12-15 用户拍板「跨单按商品汇总 + 覆盖全部未撤销单」）。
 *
 * <p>口径：数据范围内全部未撤销（DRAFT + LOCKED）备货单的明细按 skuId 合并——
 * 同一商品在多台柜 / 多张单上的确认量相加，供一次拣货跑多柜。
 * {@code suggestUnits} / {@code confirmUnits} 为合计，列表与清单图片直接用，不再回查明细。</p>
 *
 * <p>🔴 命名不带 {@code Order}：{@code TradeArchitectureTest#legacyOrderSummaryDtosMustNotExist}
 * 禁止 {@code com.aicabinet.common.dto} 下任何以 {@code OrderSummaryDto} 结尾的类（旧订单汇总
 * DTO 已删除、订单契约统一 OrderReadModel）。本类是**备货汇总**，与订单读模型无关。</p>
 */
public record MerchantPrepSummaryDto(
        int orderCount,
        int deviceCount,
        int skuCount,
        int suggestUnits,
        int confirmUnits,
        List<MerchantPrepSummaryItemDto> items,
        /** 是否被单次窗口截断：true 表示上面的合计只是前 N 张单的，页面必须提示「还有更多」。 */
        boolean truncated
) {}
