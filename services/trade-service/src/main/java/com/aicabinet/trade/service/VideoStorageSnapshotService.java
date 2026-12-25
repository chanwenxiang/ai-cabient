package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.JiangyiOrderVideo;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.domain.VideoStorageSnapshot;
import com.aicabinet.trade.mapper.JiangyiOrderVideoMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.VideoStorageSnapshotMapper;
import com.aicabinet.trade.storage.MinioVideoService;
import com.aicabinet.trade.support.ScheduleZones;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/**
 * 录像存储增速告警（第五轮路A）：每日落占用快照（随录像清理任务同轮执行），
 * 与上一份快照对比算日均增速；增速百分比或预计满盘天数超阈落异常卡。
 *
 * <p>口径诚实边界：字节增速只算本平台 MinIO 桶（可枚举）；将邑 OSS 无字节口径，
 * 只在卡片详情带台账行数变化。容量 {@code aicabinet.video.storage-capacity-bytes}
 * 未配置（0）时只判增速、不判满盘天数——没有容量分母不编造「还剩几天」。</p>
 */
@Service
public class VideoStorageSnapshotService {

    private static final Logger log = LoggerFactory.getLogger(VideoStorageSnapshotService.class);

    public static final String EXCEPTION_GROWTH = "VIDEO_STORAGE_GROWTH";
    public static final String EXCEPTION_CAPACITY = "VIDEO_STORAGE_CAPACITY";

    private final VideoStorageSnapshotMapper snapshotMapper;
    private final JiangyiOrderVideoMapper videoMapper;
    private final ShoppingSessionMapper sessionMapper;
    private final MinioVideoService minioVideoService;
    private final OpsExceptionService opsExceptionService;
    private final long capacityBytes;
    private final int growthWarnPercent;
    private final int daysToFullWarn;
    private final int scanMaxObjects;

    public VideoStorageSnapshotService(VideoStorageSnapshotMapper snapshotMapper,
                                       JiangyiOrderVideoMapper videoMapper,
                                       ShoppingSessionMapper sessionMapper,
                                       MinioVideoService minioVideoService,
                                       OpsExceptionService opsExceptionService,
                                       @Value("${aicabinet.video.storage-capacity-bytes:0}")
                                       long capacityBytes,
                                       @Value("${aicabinet.video.storage-growth-warn-percent:20}")
                                       int growthWarnPercent,
                                       @Value("${aicabinet.video.storage-days-to-full-warn:30}")
                                       int daysToFullWarn,
                                       @Value("${aicabinet.video.storage-scan-max-objects:100000}")
                                       int scanMaxObjects) {
        this.snapshotMapper = snapshotMapper;
        this.videoMapper = videoMapper;
        this.sessionMapper = sessionMapper;
        this.minioVideoService = minioVideoService;
        this.opsExceptionService = opsExceptionService;
        this.capacityBytes = Math.max(0, capacityBytes);
        this.growthWarnPercent = Math.max(1, growthWarnPercent);
        this.daysToFullWarn = Math.max(1, daysToFullWarn);
        this.scanMaxObjects = Math.max(1, scanMaxObjects);
    }

    public record SnapshotResult(LocalDate date, long minioBytes, long jiangyiRows,
                                 boolean alerted) {}

    /** 落当日快照（同日重跑覆盖更新）并做增速/满盘判定。 */
    public SnapshotResult snapshotAndEvaluate(Instant now) {
        LocalDate today = LocalDate.ofInstant(now, ScheduleZones.ZONE);
        MinioVideoService.BucketUsage usage = minioVideoService.bucketUsage(scanMaxObjects);
        VideoStorageSnapshot snapshot = snapshotMapper.findBySnapshotDate(today)
                .orElseGet(VideoStorageSnapshot::new);
        snapshot.setSnapshotDate(today);
        snapshot.setJiangyiRowCount(countJiangyiRows());
        snapshot.setSessionVideoCount(countSessionVideos());
        snapshot.setMinioObjectCount(usage.objectCount());
        snapshot.setMinioBytes(usage.totalBytes());
        snapshot.setScanTruncated(usage.truncated());
        if (snapshot.getCreatedAt() == null) {
            snapshot.setCreatedAt(now);
        }
        snapshot.setUpdatedAt(now);
        snapshotMapper.save(snapshot);

        boolean alerted = evaluateGrowth(snapshot);
        log.info("video storage snapshot date={} minioBytes={} objects={} jiangyiRows={} "
                        + "sessionVideos={} truncated={} alerted={}",
                today, snapshot.getMinioBytes(), snapshot.getMinioObjectCount(),
                snapshot.getJiangyiRowCount(), snapshot.getSessionVideoCount(),
                snapshot.isScanTruncated(), alerted);
        return new SnapshotResult(today, snapshot.getMinioBytes(),
                snapshot.getJiangyiRowCount(), alerted);
    }

    private boolean evaluateGrowth(VideoStorageSnapshot current) {
        if (current.getMinioBytes() < 0) {
            return false; // 枚举失败字节未知，不拿 -1 算增速
        }
        VideoStorageSnapshot previous = snapshotMapper
                .findLatestBefore(current.getSnapshotDate()).orElse(null);
        if (previous == null || previous.getMinioBytes() <= 0) {
            return false; // 无基准（首日/上份未知）只落快照
        }
        long intervalDays = Math.max(1,
                ChronoUnit.DAYS.between(previous.getSnapshotDate(), current.getSnapshotDate()));
        long deltaBytes = current.getMinioBytes() - previous.getMinioBytes();
        if (deltaBytes <= 0) {
            return false;
        }
        double dailyGrowthBytes = (double) deltaBytes / intervalDays;
        double growthPercentPerDay = dailyGrowthBytes * 100.0 / previous.getMinioBytes();
        boolean alerted = false;
        if (growthPercentPerDay >= growthWarnPercent) {
            alerted = true;
            reportCard(EXCEPTION_GROWTH, "MEDIUM", "growth:" + current.getSnapshotDate(),
                    "录像存储增速过快",
                    "MinIO 占用 " + previous.getMinioBytes() + "→" + current.getMinioBytes()
                            + " 字节（" + intervalDays + " 天，日均 +" + Math.round(dailyGrowthBytes)
                            + " 字节，约 " + String.format("%.1f", growthPercentPerDay)
                            + "%/日，阈值 " + growthWarnPercent + "%/日）；将邑台账行 "
                            + previous.getJiangyiRowCount() + "→" + current.getJiangyiRowCount()
                            + "。请核查录像清理是否积压/新柜批量上线");
        }
        if (capacityBytes > 0 && dailyGrowthBytes > 0) {
            long remainingBytes = capacityBytes - current.getMinioBytes();
            double daysToFull = remainingBytes <= 0 ? 0 : remainingBytes / dailyGrowthBytes;
            if (daysToFull <= daysToFullWarn) {
                alerted = true;
                reportCard(EXCEPTION_CAPACITY, "HIGH", "capacity:" + current.getSnapshotDate(),
                        "录像存储预计满盘告警",
                        "MinIO 占用 " + current.getMinioBytes() + "/" + capacityBytes
                                + " 字节，日均增速 " + Math.round(dailyGrowthBytes)
                                + " 字节，预计约 " + Math.round(daysToFull)
                                + " 天满盘（阈值 " + daysToFullWarn + " 天）。请扩容或收紧保留期");
            }
        }
        return alerted;
    }

    private long countJiangyiRows() {
        Long count = videoMapper.selectCount(Wrappers.<JiangyiOrderVideo>lambdaQuery());
        return count == null ? 0 : count;
    }

    private long countSessionVideos() {
        Long count = sessionMapper.selectCount(Wrappers.<ShoppingSession>lambdaQuery()
                .and(w -> w.isNotNull(ShoppingSession::getVideoUri)
                        .ne(ShoppingSession::getVideoUri, "")
                        .or()
                        .isNotNull(ShoppingSession::getVideoClips)
                        .ne(ShoppingSession::getVideoClips, "")
                        .ne(ShoppingSession::getVideoClips, "[]")
                        .ne(ShoppingSession::getVideoClips, "{}")));
        return count == null ? 0 : count;
    }

    private void reportCard(String type, String severity, String dedupScope,
                            String title, String detail) {
        try {
            opsExceptionService.reportIndependent(type, severity,
                    new OpsExceptionService.ExceptionReport.ExceptionRefs(null, null, null, null),
                    dedupScope, title, detail);
        } catch (Exception e) {
            log.error("video storage exception card failed type={} scope={}", type, dedupScope, e);
        }
    }
}
