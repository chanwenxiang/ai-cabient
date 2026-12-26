package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.WarehouseInboundLine;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface WarehouseInboundLineMapper extends BaseTradeMapper<WarehouseInboundLine> {

    /**
     * 批次入库实价（§11#85 / 报告 P2-10，2026-12-06）：同仓 + SKU + 批次的最近一次
     * 入库行的 unit_cost_cents。
     *
     * <p>报损/货值原先取 SKU 当前目录价——目录价会调价，且采购批次的实际进价就写在
     * 入库行上，「写而不用」导致报损金额与真实成本脱钩（索赔口径失真）。
     * 无入库记录（初始导入/外部调入）返回 null，调用方回落目录价并注明口径。
     */
    @Select("""
            SELECT l.unit_cost_cents
            FROM warehouse_inbound_line l
            JOIN warehouse_inbound i ON i.inbound_id = l.inbound_id
            WHERE i.warehouse_id = #{warehouseId}
              AND l.sku_id = #{skuId}
              AND l.batch_no = #{batchNo}
              AND l.unit_cost_cents > 0
            ORDER BY i.created_at DESC, l.line_id DESC
            LIMIT 1
            """)
    Integer latestUnitCostCents(@Param("warehouseId") String warehouseId,
                                @Param("skuId") String skuId,
                                @Param("batchNo") String batchNo);

    /** V644：同仓+SKU+批次最近一次入库总成本行（total_cost_cents/quantity），供精确分摊。 */
    @Select("""
            SELECT l.line_id, l.sku_id, l.batch_no, l.quantity, l.unit_cost_cents, l.total_cost_cents
            FROM warehouse_inbound_line l
            JOIN warehouse_inbound i ON i.inbound_id = l.inbound_id
            WHERE i.warehouse_id = #{warehouseId}
              AND l.sku_id = #{skuId}
              AND l.batch_no = #{batchNo}
              AND l.total_cost_cents IS NOT NULL
              AND l.quantity > 0
            ORDER BY i.created_at DESC, l.line_id DESC
            LIMIT 1
            """)
    WarehouseInboundLine latestTotalCostLine(@Param("warehouseId") String warehouseId,
                                             @Param("skuId") String skuId,
                                             @Param("batchNo") String batchNo);
}
