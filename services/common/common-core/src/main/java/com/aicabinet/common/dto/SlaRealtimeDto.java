package com.aicabinet.common.dto;

/**
 * SLA 实时指标（24h 窗口 + 当前时点）。
 *
 * <p>批次3 去假值：无开门尝试/无投放柜/无已解决争议时对应率与均值为 {@code null}
 * （未知/未统计），禁止回假 0 让运营误读为 0% 成功率或 0% 达标率。</p>
 */
public record SlaRealtimeDto(
        Double doorSuccessRate24h,
        Long avgRecognizeMs24h,
        Double deviceOnlineRateNow,
        long disputeOpen,
        long disputeOverdue,
        long disputeResolved24h,
        Double disputeSlaCompliance24h
) {
    /** 兼容旧原始类型构造（存量调用/测试桩）。 */
    public SlaRealtimeDto(Double doorSuccessRate24h, long avgRecognizeMs24h,
                          double deviceOnlineRateNow, long disputeOpen, long disputeOverdue,
                          long disputeResolved24h, double disputeSlaCompliance24h) {
        this(doorSuccessRate24h, Long.valueOf(avgRecognizeMs24h),
                Double.valueOf(deviceOnlineRateNow), disputeOpen,
                disputeOverdue, disputeResolved24h, Double.valueOf(disputeSlaCompliance24h));
    }
}
