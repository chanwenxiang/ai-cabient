package com.aicabinet.trade.mapper;

import com.aicabinet.trade.domain.ExternalImportBatch;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;

public interface ExternalImportBatchMapper extends BaseTradeMapper<ExternalImportBatch> {

    default java.util.Optional<ExternalImportBatch> findByIdForUpdate(Long batchId) {
        return java.util.Optional.ofNullable(selectOne(Wrappers.<ExternalImportBatch>lambdaQuery()
                .eq(ExternalImportBatch::getBatchId, batchId)
                .last("FOR UPDATE")));
    }
}
