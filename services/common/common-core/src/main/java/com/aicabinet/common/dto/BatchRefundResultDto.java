package com.aicabinet.common.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;

/**
 * 批量退款预览/批次结果（V611）。金额均为分（Cents）。预览时 batchId/status
 * 为 null/PREVIEW，items 为筛选命中的已付订单快照；执行后 items 含逐单
 * 成功/失败清单（失败单可同批重试，单笔退款自身幂等防双退）。
 */
public record BatchRefundResultDto(
        String batchId,
        String status,
        String deviceId,
        Instant fromInclusive,
        Instant toExclusive,
        String reason,
        Boolean restoreInventory,
        String responsibilityParty,
        String reasonCode,
        int totalOrders,
        long totalAmountCents,
        long refundedCents,
        int successCount,
        int failureCount,
        boolean exceedsCap,
        long maxTotalCents,
        int maxOrders,
        List<Item> items) {

    /** 存量调用兼容（V661 前无 reasonCode）。 */
    public BatchRefundResultDto(String batchId, String status, String deviceId,
                                Instant fromInclusive, Instant toExclusive, String reason,
                                Boolean restoreInventory, String responsibilityParty,
                                int totalOrders, long totalAmountCents, long refundedCents,
                                int successCount, int failureCount, boolean exceedsCap,
                                long maxTotalCents, int maxOrders, List<Item> items) {
        this(batchId, status, deviceId, fromInclusive, toExclusive, reason, restoreInventory,
                responsibilityParty, null, totalOrders, totalAmountCents, refundedCents,
                successCount, failureCount, exceedsCap, maxTotalCents, maxOrders, items);
    }

    /** 🔴 显式命名防与 VisionRecognitionResultDto.Item 等同名嵌套 record 碰撞（见 BatchUpdateMerchantSkuPriceRequest.Item 注记）；改名后须重跑 gen:api-types。 */
    @Schema(name = "BatchRefundItem")
    public record Item(
            String orderId,
            long amountCents,
            long refundedCents,
            String status,
            String errorMessage) {}
}
