package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.BatchRefundItem;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.List;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface BatchRefundItemMapper extends BaseTradeMapper<BatchRefundItem> {
    default List<BatchRefundItem> findByBatchId(String batchId) {
        return selectList(Wrappers.<BatchRefundItem>lambdaQuery()
                .eq(BatchRefundItem::getBatchId, batchId)
                .orderByAsc(BatchRefundItem::getItemId));
    }
}
