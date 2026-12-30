package com.aicabinet.common.dto;

import java.time.Instant;
import java.time.LocalDate;

public record PaymentReconciliationDto(
        Long reconId,
        LocalDate reconDate,
        String channel,
        long platformTotal,
        long ledgerTotal,
        long diffCents,
        int matchedCount,
        int unmatchedCount,
        String status,
        Instant createdAt,
        Instant completedAt,
        /** 最近一次失败原因（detail.error，出口已脱敏）；成功批次为 null。运营台详情直接展示。 */
        String errorMessage
) {
    /** 兼容旧构造点（无失败原因）。 */
    public PaymentReconciliationDto(Long reconId, LocalDate reconDate, String channel,
                                    long platformTotal, long ledgerTotal, long diffCents,
                                    int matchedCount, int unmatchedCount, String status,
                                    Instant createdAt, Instant completedAt) {
        this(reconId, reconDate, channel, platformTotal, ledgerTotal, diffCents,
                matchedCount, unmatchedCount, status, createdAt, completedAt, null);
    }
}
