package com.aicabinet.trade.service;

import com.aicabinet.trade.storage.MinioVideoService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * 识别图保留策略清理骨架（第五轮路A）。
 *
 * <p>现状：识别图无独立台账表，对象落在 MinIO 桶内（与录像同桶不同前缀）。
 * 本骨架按「配置前缀 + 对象最后修改时间」清理超保留期对象，双闸默认关：
 * {@code recognition.image.purge_enabled=false}（默认）时只记日志不删；
 * 运营确认识别图实际前缀与保留天数（{@code recognition.image.retention_days}，
 * 默认 90；{@code recognition.image.prefix}，默认 {@code recognition/}）后再开启。</p>
 *
 * <p>安全边界：前缀为空/根路径直接拒绝执行（防误配清桶）；单轮删除上限防打爆
 * 存储；删除失败落异常卡。争议豁免暂无法按对象键反查会话——开启前须确认
 * 识别图键名含 sessionId 并补豁免判定，或确认保留天数已覆盖争议窗口，
 * 此为骨架已知缺口，开启即承担该风险（配置描述与异常卡文案均已标注）。</p>
 */
@Service
public class RecognitionImageRetentionService {

    private static final Logger log = LoggerFactory.getLogger(RecognitionImageRetentionService.class);

    public static final String EXCEPTION_TYPE = "RECOGNITION_IMAGE_DELETE_FAILED";
    static final int MAX_DELETE_PER_ROUND = 1000;

    private final MinioVideoService minioVideoService;
    private final SystemConfigService systemConfigService;
    private final OpsExceptionService opsExceptionService;

    public RecognitionImageRetentionService(MinioVideoService minioVideoService,
                                            SystemConfigService systemConfigService,
                                            OpsExceptionService opsExceptionService) {
        this.minioVideoService = minioVideoService;
        this.systemConfigService = systemConfigService;
        this.opsExceptionService = opsExceptionService;
    }

    public record PurgeResult(boolean enabled, int deleted, int failed) {}

    /** 单轮清理（随录像清理任务同轮调用；now 注入便于单测）。 */
    public PurgeResult purgeExpired(Instant now) {
        boolean enabled = systemConfigService.getBoolean(
                SystemConfigService.RECOGNITION_IMAGE_PURGE_ENABLED, false);
        if (!enabled) {
            log.debug("recognition image purge disabled (recognition.image.purge_enabled=false)");
            return new PurgeResult(false, 0, 0);
        }
        String prefix = systemConfigService.getValue(
                SystemConfigService.RECOGNITION_IMAGE_PREFIX, "recognition/");
        if (prefix == null || prefix.isBlank() || "/".equals(prefix.trim())) {
            log.error("recognition image purge refused: unsafe prefix={}", prefix);
            reportCard("unsafe-prefix", "识别图清理前缀配置不安全",
                    "recognition.image.prefix=" + prefix + "，为空/根路径会误清整桶，已拒绝执行");
            return new PurgeResult(true, 0, 1);
        }
        int retentionDays = Math.max(1, systemConfigService.getInt(
                SystemConfigService.RECOGNITION_IMAGE_RETENTION_DAYS, 90));
        Instant cutoff = now.minus(Duration.ofDays(retentionDays));
        List<String> expired = minioVideoService
                .listObjectUrisModifiedBefore(prefix.trim(), cutoff, MAX_DELETE_PER_ROUND);
        int deleted = 0;
        int failed = 0;
        for (String uri : expired) {
            if (minioVideoService.removeObject(uri)) {
                deleted++;
            } else {
                failed++;
            }
        }
        if (failed > 0) {
            reportCard("purge:" + cutoff, "识别图到期删除失败",
                    "prefix=" + prefix.trim() + " retentionDays=" + retentionDays
                            + " deleted=" + deleted + " failed=" + failed + "，失败对象下轮重试");
        }
        log.info("recognition image purge prefix={} retentionDays={} deleted={} failed={}",
                prefix.trim(), retentionDays, deleted, failed);
        return new PurgeResult(true, deleted, failed);
    }

    private void reportCard(String dedupScope, String title, String detail) {
        try {
            opsExceptionService.reportIndependent(EXCEPTION_TYPE, "HIGH",
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                    dedupScope, title, detail);
        } catch (Exception e) {
            log.error("recognition image exception card failed scope={}", dedupScope, e);
        }
    }
}
