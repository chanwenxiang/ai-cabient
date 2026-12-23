package com.aicabinet.common.dto;

import java.time.Instant;
import java.util.List;

public record DisputeTicketDto(
        String ticketId,
        String sessionId,
        String deviceId,
        String reason,
        String status,
        List<OrderLineDto> suggestedItems,
        List<OrderLineDto> resolutionItems,
        Instant createdAt,
        Instant resolvedAt,
        String videoUri,
        String videoPreviewUrl,
        String sessionState,
        String orderId,
        Integer billedAmountCents,
        Instant slaDueAt,
        boolean slaOverdue,
        Long slaHoursRemaining,
        String category,
        String priority,
        String operatorNote,
        Instant closedAt,
        Instant reopenedAt,
        List<DisputeMessageDto> messages,
        List<FileAttachmentDto> evidence,
        String reviewCode,
        List<String> detectedClasses,
        /** 关联订单累计已退（分） */
        Integer refundedAmountCents,
        /** 识别/建议行金额合计（分），对账用「申请侧」参考 */
        Integer claimedAmountCents,
        String deviceName,
        /** 处理人展示名（结案写入） */
        String assignee,
        /** 消费者端状态行（含金额），前端勿再拼装 */
        String consumerStatusLabel,
        String consumerReviewTitle,
        String consumerReviewDetail,
        /** 识别参考 vs 实扣差额说明；无差额时为空 */
        String amountDiffNote,
        /** 可播地址全集（2026-10-27 双摄）：将邑柜每单左/右两段录像；单元素或空。
         *  {@code videoPreviewUrl} 恒为第一个，旧读面零改动。 */
        java.util.List<String> videoPreviewUrls,
        /** 2026-12-24：录像核验判据（与后端 validateVideoReviewGate 同源：旧边缘 video_uri 非空，
         *  或将邑视频台账 jiangyi_order_video 该订单有非空 video_urls）；null=未知 fail-closed。 */
        Boolean videoReviewRequired
) {
    public DisputeTicketDto(
            String ticketId,
            String sessionId,
            String deviceId,
            String reason,
            String status,
            List<OrderLineDto> suggestedItems,
            List<OrderLineDto> resolutionItems,
            Instant createdAt,
            Instant resolvedAt,
            String videoUri,
            String videoPreviewUrl,
            String sessionState,
            String orderId,
            Integer billedAmountCents,
            Instant slaDueAt,
            boolean slaOverdue,
            Long slaHoursRemaining,
            String category,
            String priority,
            String operatorNote,
            Instant closedAt,
            Instant reopenedAt,
            List<DisputeMessageDto> messages,
            List<FileAttachmentDto> evidence,
            String reviewCode,
            List<String> detectedClasses
    ) {
        this(ticketId, sessionId, deviceId, reason, status, suggestedItems, resolutionItems,
                createdAt, resolvedAt, videoUri, videoPreviewUrl, sessionState, orderId,
                billedAmountCents, slaDueAt, slaOverdue, slaHoursRemaining, category, priority,
                operatorNote, closedAt, reopenedAt, messages, evidence, reviewCode, detectedClasses,
                null, null, null, null, null, null, null, null, null, null);
    }

    public DisputeTicketDto(
            String ticketId,
            String sessionId,
            String deviceId,
            String reason,
            String status,
            List<OrderLineDto> suggestedItems,
            List<OrderLineDto> resolutionItems,
            Instant createdAt,
            Instant resolvedAt,
            String videoUri,
            String videoPreviewUrl,
            String sessionState,
            String orderId,
            Integer billedAmountCents,
            Instant slaDueAt,
            boolean slaOverdue,
            Long slaHoursRemaining,
            String category,
            String priority,
            String operatorNote,
            Instant closedAt,
            Instant reopenedAt,
            List<DisputeMessageDto> messages,
            List<FileAttachmentDto> evidence,
            String reviewCode,
            List<String> detectedClasses,
            Integer refundedAmountCents
    ) {
        this(ticketId, sessionId, deviceId, reason, status, suggestedItems, resolutionItems,
                createdAt, resolvedAt, videoUri, videoPreviewUrl, sessionState, orderId,
                billedAmountCents, slaDueAt, slaOverdue, slaHoursRemaining, category, priority,
                operatorNote, closedAt, reopenedAt, messages, evidence, reviewCode, detectedClasses,
                refundedAmountCents, null, null, null, null, null, null, null, null, null);
    }

    public DisputeTicketDto(
            String ticketId,
            String sessionId,
            String deviceId,
            String reason,
            String status,
            List<OrderLineDto> suggestedItems,
            List<OrderLineDto> resolutionItems,
            Instant createdAt,
            Instant resolvedAt,
            String videoUri,
            String videoPreviewUrl,
            String sessionState,
            String orderId,
            Integer billedAmountCents,
            Instant slaDueAt,
            boolean slaOverdue,
            Long slaHoursRemaining,
            String category,
            String priority,
            String operatorNote,
            Instant closedAt,
            Instant reopenedAt,
            List<DisputeMessageDto> messages,
            List<FileAttachmentDto> evidence,
            String reviewCode,
            List<String> detectedClasses,
            Integer refundedAmountCents,
            String deviceName
    ) {
        this(ticketId, sessionId, deviceId, reason, status, suggestedItems, resolutionItems,
                createdAt, resolvedAt, videoUri, videoPreviewUrl, sessionState, orderId,
                billedAmountCents, slaDueAt, slaOverdue, slaHoursRemaining, category, priority,
                operatorNote, closedAt, reopenedAt, messages, evidence, reviewCode, detectedClasses,
                refundedAmountCents, null, deviceName, null, null, null, null, null, null, null);
    }

    public DisputeTicketDto(
            String ticketId,
            String sessionId,
            String deviceId,
            String reason,
            String status,
            List<OrderLineDto> suggestedItems,
            List<OrderLineDto> resolutionItems,
            Instant createdAt,
            Instant resolvedAt,
            String videoUri,
            String videoPreviewUrl,
            String sessionState,
            String orderId,
            Integer billedAmountCents,
            Instant slaDueAt,
            boolean slaOverdue,
            Long slaHoursRemaining,
            String category,
            String priority,
            String operatorNote,
            Instant closedAt,
            Instant reopenedAt,
            List<DisputeMessageDto> messages,
            List<FileAttachmentDto> evidence,
            String reviewCode,
            List<String> detectedClasses,
            Integer refundedAmountCents,
            Integer claimedAmountCents,
            String deviceName
    ) {
        this(ticketId, sessionId, deviceId, reason, status, suggestedItems, resolutionItems,
                createdAt, resolvedAt, videoUri, videoPreviewUrl, sessionState, orderId,
                billedAmountCents, slaDueAt, slaOverdue, slaHoursRemaining, category, priority,
                operatorNote, closedAt, reopenedAt, messages, evidence, reviewCode, detectedClasses,
                refundedAmountCents, claimedAmountCents, deviceName, null, null, null, null, null, null, null);
    }

    /** 含 assignee，消费者文案字段为空（兼容旧装配）。 */
    public DisputeTicketDto(
            String ticketId,
            String sessionId,
            String deviceId,
            String reason,
            String status,
            List<OrderLineDto> suggestedItems,
            List<OrderLineDto> resolutionItems,
            Instant createdAt,
            Instant resolvedAt,
            String videoUri,
            String videoPreviewUrl,
            String sessionState,
            String orderId,
            Integer billedAmountCents,
            Instant slaDueAt,
            boolean slaOverdue,
            Long slaHoursRemaining,
            String category,
            String priority,
            String operatorNote,
            Instant closedAt,
            Instant reopenedAt,
            List<DisputeMessageDto> messages,
            List<FileAttachmentDto> evidence,
            String reviewCode,
            List<String> detectedClasses,
            Integer refundedAmountCents,
            Integer claimedAmountCents,
            String deviceName,
            String assignee
    ) {
        this(ticketId, sessionId, deviceId, reason, status, suggestedItems, resolutionItems,
                createdAt, resolvedAt, videoUri, videoPreviewUrl, sessionState, orderId,
                billedAmountCents, slaDueAt, slaOverdue, slaHoursRemaining, category, priority,
                operatorNote, closedAt, reopenedAt, messages, evidence, reviewCode, detectedClasses,
                refundedAmountCents, claimedAmountCents, deviceName, assignee,
                null, null, null, null, null, null);
    }
}
