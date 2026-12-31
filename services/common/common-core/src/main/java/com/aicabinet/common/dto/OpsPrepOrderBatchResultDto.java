package com.aicabinet.common.dto;

import java.util.List;

/** 运营后台批量修改备货单商品结果（逐单结果，失败不连坐）。 */
public record OpsPrepOrderBatchResultDto(
        int updatedOrders,
        int updatedItems,
        List<ItemResult> results
) {
    public record ItemResult(Long prepOrderId, boolean ok, String message, int affectedItems) {}
}
