package com.aicabinet.common.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.util.List;

/** 商户批量调价逐条结果（第四轮 B2；V677 起已下架行跳过并计入 skippedCount）。顺序与请求 items 一致。 */
public record BatchMerchantSkuPriceResultDto(
        List<ItemResult> results,
        int successCount,
        int failureCount,
        /** V677：因已下架被跳过的条数（不计入 failureCount；成功+失败+跳过=results.size()）。 */
        int skippedCount
) {
    /** 兼容构造（V677 之前的三参调用方）：跳过数按 0 处理。 */
    public BatchMerchantSkuPriceResultDto(List<ItemResult> results, int successCount, int failureCount) {
        this(results, successCount, failureCount, 0);
    }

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
            MerchantSkuPricingDto pricing,
            /** V677：该行已下架被跳过改价（success=false、statusCode=null）；否则 false。 */
            boolean skipped
    ) {
        public static ItemResult ok(String deviceId, String skuId, MerchantSkuPricingDto pricing) {
            return new ItemResult(deviceId, skuId, true, null, null, pricing, false);
        }

        public static ItemResult fail(String deviceId, String skuId, int statusCode, String message) {
            return new ItemResult(deviceId, skuId, false, statusCode, message, null, false);
        }

        /** V677：已下架行跳过改价（不是失败：未提交、未改价、未写审计）。 */
        public static ItemResult skippedOffShelf(String deviceId, String skuId) {
            return new ItemResult(deviceId, skuId, false, null, "商品已下架，已跳过改价", null, true);
        }

        /** 兼容构造（V677 之前的六参调用方）：skipped=false。 */
        public ItemResult(String deviceId, String skuId, boolean success, Integer statusCode,
                          String message, MerchantSkuPricingDto pricing) {
            this(deviceId, skuId, success, statusCode, message, pricing, false);
        }
    }
}
