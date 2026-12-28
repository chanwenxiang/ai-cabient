package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.PurchaseOrderLine;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.LinkedHashMap;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

@Mapper
public interface PurchaseOrderLineMapper extends BaseTradeMapper<PurchaseOrderLine> {

    default List<PurchaseOrderLine> findByPurchaseOrderIdOrderByLineIdAsc(Long purchaseOrderId) {
    return selectList(Wrappers.<PurchaseOrderLine>lambdaQuery().eq(PurchaseOrderLine::getPurchaseOrderId, purchaseOrderId).orderByAsc(PurchaseOrderLine::getLineId));
    }

    /**
     * 待收采购量（最小单位支/罐）：ordered/received 是「件」，须乘行快照 pack_qty，
     * 否则与库存/销量（支）同表相减会少扣在途量、重复建议采购。待审批单同样占在途，
     * 不计入会在审批期间重复下单；驳回/作废后自然释放。
     */
    @Select({
            "<script>",
            "SELECT l.sku_id AS c0, COALESCE(SUM((l.ordered_qty - l.received_qty) * GREATEST(COALESCE(l.pack_qty, 1), 1)), 0) AS c1",
            "FROM purchase_order_line l",
            "JOIN purchase_order o ON l.purchase_order_id = o.purchase_order_id",
            "WHERE o.status IN ('PENDING_APPROVAL', 'CREATED', 'PARTIAL_RECEIVED')",
            "<if test='warehouseId != null'>AND o.warehouse_id = #{warehouseId}</if>",
            "GROUP BY l.sku_id",
            "</script>"
    })
    List<LinkedHashMap<String, Object>> selectPendingQtyBySku(@Param("warehouseId") String warehouseId);

    default List<Object[]> pendingQtyBySku(String warehouseId) {
        return ColumnMapRows.toObjectRows(selectPendingQtyBySku(warehouseId), 2);
    }

}
