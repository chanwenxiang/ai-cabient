package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.BatchRefund;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import java.util.Optional;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface BatchRefundMapper extends BaseTradeMapper<BatchRefund> {
    default Optional<BatchRefund> findByClientBatchId(String clientBatchId) {
        return Optional.ofNullable(selectOne(Wrappers.<BatchRefund>lambdaQuery()
                .eq(BatchRefund::getClientBatchId, clientBatchId).last("LIMIT 1")));
    }
}
