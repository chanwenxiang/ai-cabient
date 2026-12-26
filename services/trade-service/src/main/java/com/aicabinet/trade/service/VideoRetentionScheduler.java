package com.aicabinet.trade.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;

/**
 * V611 录像 90 天到期删除调度：每日 03:40（Asia/Shanghai，避开 02:30 P&amp;L 与 04:30 清理）。
 * 多实例互斥走既有 {@link ScheduledTaskService} 任务锁；种子行随 V611 落库（默认启用——
 * 隐私政策已承诺自动删除，默认停用等于继续违约）。
 * 单轮有删除失败时任务结果记 FAILED（异常卡已逐行落，运营台可见），下轮自动重试。
 */
@Service
public class VideoRetentionScheduler {

    private static final Logger log = LoggerFactory.getLogger(VideoRetentionScheduler.class);
    private static final String TASK_KEY = "video-retention-purge";

    private final VideoRetentionService retentionService;
    private final ScheduledTaskService taskService;

    public VideoRetentionScheduler(VideoRetentionService retentionService,
                                   ScheduledTaskService taskService) {
        this.retentionService = retentionService;
        this.taskService = taskService;
    }

    /** 第五轮路A：同轮落存储占用快照 + 识别图保留清理骨架；setter 注入免改构造器。 */
    private VideoStorageSnapshotService snapshotService;
    private RecognitionImageRetentionService recognitionImageService;

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setSnapshotService(VideoStorageSnapshotService snapshotService) {
        this.snapshotService = snapshotService;
    }

    @org.springframework.beans.factory.annotation.Autowired(required = false)
    void setRecognitionImageService(RecognitionImageRetentionService recognitionImageService) {
        this.recognitionImageService = recognitionImageService;
    }

    @Scheduled(cron = "${aicabinet.video.retention-cron:0 40 3 * * *}",
            zone = "${aicabinet.schedule.zone:Asia/Shanghai}")
    public void purge() {
        long start = System.nanoTime();
        if (!taskService.tryBegin(TASK_KEY, 1800)) {
            return;
        }
        try {
            Instant now = Instant.now();
            VideoRetentionService.PurgeResult result = retentionService.purgeExpired(now);
            CompanionOutcome companion = runCompanionJobs(now);
            String summary = "录像保留期清理：" + result.summary() + companion.summary();
            log.info(summary);
            // R19-B：伴随任务（快照/识别图清理）失败同样记 FAILED——此前只进 summary，
            // 识别图删不掉时台账恒绿，隐私保留承诺的缺口无人看得见。
            taskService.finish(TASK_KEY,
                    result.failed() > 0 || companion.failed()
                            ? ScheduledTaskService.RESULT_FAILED
                            : ScheduledTaskService.RESULT_SUCCESS,
                    summary, start);
        } catch (Exception e) {
            taskService.finish(TASK_KEY, ScheduledTaskService.RESULT_FAILED, e.getMessage(), start);
            log.error("video retention purge failed", e);
        }
    }

    private record CompanionOutcome(String summary, boolean failed) {}

    /** 快照/识别图清理失败隔离执行，但失败冒泡到任务结果（R19-B）。 */
    private CompanionOutcome runCompanionJobs(Instant now) {
        StringBuilder extra = new StringBuilder();
        boolean failed = false;
        if (snapshotService != null) {
            try {
                VideoStorageSnapshotService.SnapshotResult snap =
                        snapshotService.snapshotAndEvaluate(now);
                extra.append("；存储快照 MinIO ").append(snap.minioBytes())
                        .append(" 字节").append(snap.alerted() ? "（增速/满盘已告警）" : "");
            } catch (Exception e) {
                failed = true;
                log.error("video storage snapshot failed", e);
                extra.append("；存储快照失败：").append(e.getMessage());
            }
        }
        if (recognitionImageService != null) {
            try {
                RecognitionImageRetentionService.PurgeResult img =
                        recognitionImageService.purgeExpired(now);
                if (img.enabled()) {
                    extra.append("；识别图删 ").append(img.deleted())
                            .append(" 失败 ").append(img.failed());
                    if (img.failed() > 0) {
                        failed = true;
                    }
                }
            } catch (Exception e) {
                failed = true;
                log.error("recognition image purge failed", e);
                extra.append("；识别图清理失败：").append(e.getMessage());
            }
        }
        return new CompanionOutcome(extra.toString(), failed);
    }
}
