package com.aicabinet.common.dto;

import java.time.Instant;
import java.time.LocalDate;

/**
 * SLA 快照 + 实时指标。
 *
 * <p>批次3 去假值：无开门尝试时 {@code doorSuccessRate=null}、无投放柜时
 * {@code deviceOnlineRate=null}、无时长样本时均值/P95 为 {@code null}、无快照时
 * {@code snapshotDate=null}——前端一律显「未统计/—」，禁止假 0/假日期冒充实测。
 * {@code basis} 标识在线率为投放柜<b>时点</b>在线率（非时长加权可用率，
 * 时长口径见柜机×日在线率快照），{@code asOf} 为本次读取时点。</p>
 */
public record SlaMetricsDto(
        LocalDate snapshotDate,
        /** 无快照时为 null（未统计），与「快照日确实 0 次尝试」区分，禁止假 0/0。 */
        Integer doorOpenAttempts,
        Integer doorOpenSuccess,
        Double doorSuccessRate,
        Long avgRecognizeMs,
        Long p95RecognizeMs,
        int deviceTotal,
        int deviceOnlinePeak,
        Double deviceOnlineRate,
        SlaRealtimeDto realtime,
        String basis,
        Instant asOf
) {
    /** 兼容旧原始类型构造（存量调用/测试桩）。 */
    public SlaMetricsDto(LocalDate snapshotDate, int doorOpenAttempts, int doorOpenSuccess,
                         double doorSuccessRate, long avgRecognizeMs, long p95RecognizeMs,
                         int deviceTotal, int deviceOnlinePeak, double deviceOnlineRate,
                         SlaRealtimeDto realtime) {
        this(snapshotDate, doorOpenAttempts, doorOpenSuccess, doorSuccessRate, avgRecognizeMs,
                p95RecognizeMs, deviceTotal, deviceOnlinePeak, deviceOnlineRate, realtime,
                ReportBasis.DEPLOYED_POINT_IN_TIME_ONLINE, Instant.now());
    }

    public SlaMetricsDto(LocalDate snapshotDate, int doorOpenAttempts, int doorOpenSuccess,
                         Double doorSuccessRate, Long avgRecognizeMs, Long p95RecognizeMs,
                         int deviceTotal, int deviceOnlinePeak, Double deviceOnlineRate,
                         SlaRealtimeDto realtime) {
        this(snapshotDate, doorOpenAttempts, doorOpenSuccess, doorSuccessRate, avgRecognizeMs,
                p95RecognizeMs, deviceTotal, deviceOnlinePeak, deviceOnlineRate, realtime,
                ReportBasis.DEPLOYED_POINT_IN_TIME_ONLINE, Instant.now());
    }
}
