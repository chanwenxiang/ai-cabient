package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

/**
 * 用户反馈视图。category/slaDueAt/overdue 供运营页分类与 SLA 列（此前实体有值、DTO 丢弃，
 * 运营页分类恒等于类型、SLA 恒显「—」）；messages 为追加式回复全串（此前只下发最新一条
 * reply，运营追加后消费者「我的反馈」里上一条回复直接消失）；satisfaction* 为处理满意度
 * （与提交时 rating 分开，消费者评价入口回读靠它）。
 */
public record UserFeedbackDto(
        Long feedbackId,
        Long userId,
        String feedbackType,
        String content,
        String contactInfo,
        String deviceId,
        String sessionId,
        Integer rating,
        String status,
        Long handlerId,
        String reply,
        Instant handledAt,
        Instant createdAt,
        String category,
        Instant slaDueAt,
        boolean overdue,
        List<FeedbackMessageDto> messages,
        Integer satisfactionRating,
        String satisfactionComment
) {
    /** 追加式回复消息（不下发 authorId：运营账号 id 对消费者无必要）。 */
    public record FeedbackMessageDto(
            Long messageId,
            String authorType,
            String body,
            Instant createdAt
    ) {}

    /** 旧 13 参构造兼容：存量调用方/测试桩不改签名，新字段取空值。 */
    public UserFeedbackDto(Long feedbackId, Long userId, String feedbackType, String content,
                           String contactInfo, String deviceId, String sessionId, Integer rating,
                           String status, Long handlerId, String reply, Instant handledAt,
                           Instant createdAt) {
        this(feedbackId, userId, feedbackType, content, contactInfo, deviceId, sessionId, rating,
                status, handlerId, reply, handledAt, createdAt,
                null, null, false, List.of(), null, null);
    }
}
