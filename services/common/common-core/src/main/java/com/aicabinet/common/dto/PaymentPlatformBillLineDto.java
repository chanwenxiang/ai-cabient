package com.aicabinet.common.dto;

import java.time.Instant;

/**
 * 平台账单明细行（运营台对账详情页）。
 *
 * <p>WA-035：{@code rawDetail} 为账单 CSV <b>原文</b>——服务端已按
 * {@code PlatformBillLine.unwrapRawDetail} 把 JSONB 里的 JSON 字符串字面量反解回
 * 原始行，前端拿到的就是可直接肉眼比对的原文，不再带引号转义。</p>
 */
public record PaymentPlatformBillLineDto(
        Long lineId,
        String platformTradeNo,
        String merchantOrderNo,
        long amountCents,
        Instant tradeTime,
        String tradeType,
        boolean matched,
        String rawDetail
) {}
