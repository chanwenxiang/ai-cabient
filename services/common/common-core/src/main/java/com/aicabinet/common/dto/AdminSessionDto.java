package com.aicabinet.common.dto;

import com.aicabinet.common.enums.SessionState;

import java.time.Instant;

public record AdminSessionDto(
        String sessionId,
        Long userId,
        String deviceId,
        SessionState state,
        Instant openTime,
        Instant closeTime,
        String orderId,
        String failReason,
        Instant createdAt,
        Instant updatedAt,
        /** CONSUMER / RESTOCK / OPS */
        String sessionKind,
        Long replenishmentTaskId,
        /** WECHAT / ALIPAY / … 开门入口渠道 */
        String entryChannel,
        String payChannel,
        /** 开门预授权金额（分） */
        Integer preauthCents,
        /** NONE / FROZEN / CAPTURED / RELEASED */
        String preauthStatus,
        /** 开门→关门时长（毫秒），无关门则为 null */
        Long shoppingDurationMs,
        /** 关门→识别结果落库时长（毫秒）；无识别结果/无时间戳为 null（显暂无），不得用 updatedAt 兜底 */
        Long recognitionDurationMs,
        String deviceName
) {}
