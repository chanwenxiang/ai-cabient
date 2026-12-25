package com.aicabinet.common.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 商户批量调价逐条结果（第四轮 B2）。顺序与请求 items 一致。 */
public record BatchMerchantSkuPriceResultDto(
        List<ItemResult> results,
        int successCount,
        int failureCount
) {
    /** 🔴 显式命名防通用名 ItemResult 后续碰撞（同 BatchUpdateMerchantSkuPriceRequest.Item 注记）；改名后须重跑 gen:api-types。 */
    @Schema(name = "BatchMerchantSkuPriceItemResult")
    public record ItemResult(
            String deviceId,
            String skuId,
            boolean success,
            /** 失败时的 HTTP 状态码（如 400 越界 / 403 无柜机权限 / 409 版本冲突）；成功为 null。 */
            Integer statusCode,
            /** 失败原因（可直接展示）；成功为 null。 */
            String message,
            /** 成功后的现行定价行（含新 priceVersion）；失败为 null。 */
            MerchantSkuPricingDto pricing
    ) {
        public static ItemResult ok(String deviceId, String skuId, MerchantSkuPricingDto pricing) {
            return new ItemResult(deviceId, skuId, true, null, null, pricing);
        }

        public static ItemResult fail(String deviceId, String skuId, int statusCode, String message) {
            return new ItemResult(deviceId, skuId, false, statusCode, message, null);
        }
    }
}
