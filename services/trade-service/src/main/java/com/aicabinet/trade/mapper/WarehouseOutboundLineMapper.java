package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.WarehouseOutboundLine;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.LinkedHashMap;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

@Mapper
public interface WarehouseOutboundLineMapper extends BaseTradeMapper<WarehouseOutboundLine> {

    default List<WarehouseOutboundLine> findByOutboundIdOrderByLineIdAsc(Long outboundId) {
    return selectList(Wrappers.<WarehouseOutboundLine>lambdaQuery().eq(WarehouseOutboundLine::getOutboundId, outboundId).orderByAsc(WarehouseOutboundLine::getLineId));
    }

    default List<WarehouseOutboundLine> findByOutboundIdAndDeviceIdOrderByLineIdAsc(Long outboundId, String deviceId) {
    return selectList(Wrappers.<WarehouseOutboundLine>lambdaQuery().eq(WarehouseOutboundLine::getOutboundId, outboundId).eq(WarehouseOutboundLine::getDeviceId, deviceId).orderByAsc(WarehouseOutboundLine::getLineId));
    }

        int sumAllocatedQty(@Param("warehouseId") String warehouseId, @Param("skuId") String skuId, @Param("batchNo") String batchNo);

        int sumAllocatedQtyByBin(@Param("binId") Long binId, @Param("skuId") String skuId, @Param("batchNo") String batchNo);

    /**
     * 某仓按 SKU+批次汇总已分配量（C-01 临时补货分仓库存预检；口径同 {@link #sumAllocatedQty}，
     * 一次查询取全仓，避免逐 SKU/批次 N+1）。返回 c0=skuId、c1=batchNo、c2=allocatedQty。
     */
    List<LinkedHashMap<String, Object>> selectAllocatedBySkuBatch(@Param("warehouseId") String warehouseId);

    default List<Object[]> allocatedBySkuBatch(String warehouseId) {
        return ColumnMapRows.toObjectRows(selectAllocatedBySkuBatch(warehouseId), 3);
    }

}
