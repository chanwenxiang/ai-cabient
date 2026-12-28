package com.aicabinet.common.dto;

import java.time.Instant;

/**
 * 运营工作台告警行。尾部四字段为深链可选字段（无对应业务键时为 null）：
 * {@code orderId} 分账异常下钻 keyword、{@code reconDate}/{@code channel} 对账差异下钻、
 * {@code outboundId} 在途超时下钻（此前借 taskId 承载出库单号，语义易混）。
 */
public record OpsActionItemDto(
        String type,
        String severity,
        String title,
        String detail,
        String deviceId,
        String sessionId,
        String ticketId,
        String skuId,
        Long taskId,
        Instant createdAt,
        Instant dueAt,
        String orderId,
        String reconDate,
        String channel,
        Long outboundId
) {
    /** 兼容既有组装点：无深链字段时尾部四字段为 null。 */
    public OpsActionItemDto(String type, String severity, String title, String detail,
                            String deviceId, String sessionId, String ticketId, String skuId,
                            Long taskId, Instant createdAt, Instant dueAt) {
        this(type, severity, title, detail, deviceId, sessionId, ticketId, skuId,
                taskId, createdAt, dueAt, null, null, null, null);
    }
}
