package com.aicabinet.common.dto;

/**
 * 备货单保存/加品/移除的单行入参（CB-104）。
 *
 * <p>保存是全量语义：请求里的 skuId 集合即最终明细——未出现的老行删除、新 skuId 由服务端
 * 从 SKU 目录与柜内台账补齐快照；{@code confirmQty} 缺省沿用原值。
 */
public record MerchantPrepOrderItemUpdate(
        String skuId,
        Integer confirmQty,
        Boolean checked
) {}
