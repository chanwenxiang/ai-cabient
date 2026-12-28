package com.aicabinet.common.dto;

import java.time.Instant;

public record MerchantPaymentOnboardingDto(
        Long onboardingId,
        String merchantId,
        String merchantName,
        String channel,
        String status,
        String externalMchId,
        String externalRef,
        String note,
        Instant lastSyncedAt,
        Instant createdAt,
        Instant updatedAt,
        boolean payLiveHint,
        String approvalStatus,
        String rejectReason
) {
    /** 兼容旧构造：无驳回原因时 rejectReason 为 null。lastSyncedAt 在仅登记模式恒为 null（从未同步渠道）。 */
    public MerchantPaymentOnboardingDto(Long onboardingId, String merchantId, String merchantName,
                                        String channel, String status, String externalMchId,
                                        String externalRef, String note, Instant lastSyncedAt,
                                        Instant createdAt, Instant updatedAt, boolean payLiveHint,
                                        String approvalStatus) {
        this(onboardingId, merchantId, merchantName, channel, status, externalMchId, externalRef,
                note, lastSyncedAt, createdAt, updatedAt, payLiveHint, approvalStatus, null);
    }
}
