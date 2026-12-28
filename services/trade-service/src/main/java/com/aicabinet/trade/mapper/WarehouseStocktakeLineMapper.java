package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.WarehouseStocktakeLine;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface WarehouseStocktakeLineMapper extends BaseTradeMapper<WarehouseStocktakeLine> {

    @Update("UPDATE warehouse_stocktake_line SET diff_reason = NULL WHERE line_id = #{lineId}")
    int clearDiffReason(Long lineId);

    /**
     * 显式全字段更新（含 null）：MyBatis-Plus updateById 忽略 null 字段，
     * 清空实盘/备注/原因必须走这里，否则清空不落库、旧值残留。
     */
    @Update("UPDATE warehouse_stocktake_line SET counted_qty = #{countedQty}, diff_qty = #{diffQty},"
            + " status = #{status}, notes = #{notes}, diff_reason = #{diffReason}"
            + " WHERE line_id = #{lineId}")
    int updateLineFields(Long lineId, Integer countedQty, int diffQty, String status,
                         String notes, String diffReason);

    default List<WarehouseStocktakeLine> findByStocktakeIdOrderByLineIdAsc(Long stocktakeId) {
        return selectList(Wrappers.<WarehouseStocktakeLine>lambdaQuery()
                .eq(WarehouseStocktakeLine::getStocktakeId, stocktakeId)
                .orderByAsc(WarehouseStocktakeLine::getLineId));
    }
}
