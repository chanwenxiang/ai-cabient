package com.aicabinet.common.dto;

import java.util.List;

/**
 * 运营后台批量修改备货单商品请求。
 *
 * <p>{@code action}：SET_CONFIRM_QTY=把选中商品在这些待确认备货单里的确认值设为 confirmQty
 * （0..1000）；REMOVE=把选中商品从这些待确认备货单里移除（至少保留一种商品）。
 * 只允许改 DRAFT（待确认）单据；锁定/完成/撤销单据逐单回失败原因，不连坐。
 */
public record OpsPrepOrderBatchUpdateRequest(
        List<Long> prepOrderIds,
        String action,
        List<String> skuIds,
        Integer confirmQty
) {}
