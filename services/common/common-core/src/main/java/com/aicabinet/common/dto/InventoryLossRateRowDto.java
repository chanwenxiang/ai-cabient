package com.aicabinet.common.dto;

/**
 * 货损率只读报表行（2026-12-24 拍板先建基线，不改账、不考核）。
 *
 * <p>货损率 = 报损成本 / 出库成本，金额均为整数分，率以万分比 {@code lossRateBps} 返回
 * （100 = 1%），分母为 0 时为 null（无出库成本基数，率无意义，不伪造 0）。</p>
 *
 * <ul>
 *   <li>报损成本：{@code inventory_write_off.cost_cents} 合计（cost 为空的记录计入
 *       {@code missingCostCount} 暴露数据质量，不按 0 静默吞掉）。</li>
 *   <li>出库成本：销售出库成本 = {@code cabinet_order_line.quantity × unit_cost_cents}
 *       （订单状态 ≠ FAILED，与商户月账单销售口径一致）。{@code inventory_movement.cost_cents}
 *       目前仅盘盈流水有值、销售出库流水为 NULL，不能作分母，故不用。
 *       unit_cost 为空的行计入 {@code outboundLineCount} 但不进成本，
 *       {@code costedLineCount} 暴露覆盖率。</li>
 *   <li>{@code groupBy=DEVICE}：按柜，{@code outboundBasis=DEVICE}，分母为该柜当月出库成本。
 *       仓库侧报损（无 device_id）不进按柜视图。</li>
 *   <li>{@code groupBy=OPERATOR}：按报损操作人（{@code inventory_write_off.operator_id}，
 *       现有字段无「补货员归属柜」映射，销售出库也无操作人），分母为当月全柜出库成本，
 *       {@code outboundBasis=MONTH_TOTAL}——这是该操作人报损占全月出库的贡献率，
 *       不是个人货损率考核口径，界面必须标注。</li>
 * </ul>
 */
public record InventoryLossRateRowDto(
        String month,
        String groupBy,
        String deviceId,
        String deviceName,
        Long operatorId,
        long writeOffCount,
        long writeOffQty,
        long writeOffCostCents,
        long missingCostCount,
        long outboundQty,
        long outboundCostCents,
        long outboundLineCount,
        long costedLineCount,
        Integer lossRateBps,
        String outboundBasis
) {}
