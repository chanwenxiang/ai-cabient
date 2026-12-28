package com.aicabinet.common.dto;

import java.time.Instant;

public record NotificationDto(
        Long id,
        String title,
        String body,
        String templateCode,
        String channel,
        String audience,
        String bizType,
        String bizId,
        boolean read,
        Instant readAt,
        Instant createdAt,
        /** 收件人（运营消息列表回填；消费者/商户自查时为本人标识） */
        Long recipientUserId,
        String recipientMerchantId,
        /** 收件人显示名（运营列表批量回填；自查面可为空） */
        String recipientName,
        /** 投递状态（SENT/FAILED…）；运营列表须与渠道一并展示，否则失败行与站内信混排误判重复/已送达 */
        String status
) {
    /** 兼容旧构造点：无收件人信息。 */
    public NotificationDto(Long id, String title, String body, String templateCode,
                           String channel, String audience, String bizType, String bizId,
                           boolean read, Instant readAt, Instant createdAt) {
        this(id, title, body, templateCode, channel, audience, bizType, bizId,
                read, readAt, createdAt, null, null, null, null);
    }

    /** 兼容收件人回填构造点：无 status。 */
    public NotificationDto(Long id, String title, String body, String templateCode,
                           String channel, String audience, String bizType, String bizId,
                           boolean read, Instant readAt, Instant createdAt,
                           Long recipientUserId, String recipientMerchantId, String recipientName) {
        this(id, title, body, templateCode, channel, audience, bizType, bizId,
                read, readAt, createdAt, recipientUserId, recipientMerchantId, recipientName, null);
    }
}
