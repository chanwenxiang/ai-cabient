package com.aicabinet.common.dto;

import java.time.Instant;

/** 商户订单纠错明细（④）：可追溯到原订单 / 操作人 / 原因 / 金额 / 幂等请求号。 */
public record MerchantOrderCorrectionDto(
        Long correctionId,
        String correctionNo,
        String clientRequestNo,
        String correctionType,
        String correctionState,
        String orderId,
        String sessionId,
        String merchantId,
        String deviceId,
        Long amountCents,
        String reasonCode,
        String reason,
        String refundNo,
        String resultMessage,
        Long operatorId,
        String onBehalfMerchantId,
        String errorMessage,
        Instant createdAt,
        Instant updatedAt
) {}
