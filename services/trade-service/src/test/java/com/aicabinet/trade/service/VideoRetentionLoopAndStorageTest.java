package com.aicabinet.trade.service;

import com.aicabinet.trade.client.JiangyiGatewayClient;
import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.domain.JiangyiOrderVideo;
import com.aicabinet.trade.domain.VideoStorageSnapshot;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import com.aicabinet.trade.mapper.JiangyiOrderVideoMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.VideoStorageSnapshotMapper;
import com.aicabinet.trade.storage.MinioVideoService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 第五轮路A：录像清理循环清积压（分批直至无积压/达上限、争议行不空转）、
 * 存储快照增速告警、识别图清理骨架双闸。
 */
@ExtendWith(MockitoExtension.class)
class VideoRetentionLoopAndStorageTest {

    private static final Instant NOW = Instant.parse("2026-12-24T00:00:00Z");

    @Mock private JiangyiOrderVideoMapper videoMapper;
    @Mock private ShoppingSessionMapper sessionMapper;
    @Mock private DisputeTicketMapper disputeTicketMapper;
    @Mock private JiangyiGatewayClient gatewayClient;
    @Mock private MinioVideoService minioVideoService;
    @Mock private OpsExceptionService opsExceptionService;
    @Mock private VideoStorageSnapshotMapper snapshotMapper;
    @Mock private SystemConfigService systemConfigService;

    private JiangyiOrderVideo row(long id) {
        JiangyiOrderVideo row = new JiangyiOrderVideo();
        row.setId(id);
        row.setOrderNo("S" + id);
        row.setVideoUrls("jiangyi-video/" + id + ".mp4");
        row.setReportedAt(NOW.minus(91, ChronoUnit.DAYS));
        return row;
    }

    private VideoRetentionService retention(int batchSize, int maxRounds, int maxItems) {
        lenient().when(sessionMapper.selectList(any())).thenReturn(List.of());
        lenient().when(sessionMapper.findById(anyString())).thenReturn(Optional.empty());
        lenient().when(disputeTicketMapper.findBySessionId(anyString()))
                .thenReturn(Optional.empty());
        return new VideoRetentionService(videoMapper, sessionMapper, disputeTicketMapper,
                gatewayClient, minioVideoService, opsExceptionService,
                90, batchSize, maxRounds, maxItems);
    }

    @Test
    void loopPurgesBacklogAcrossBatches() {
        // batchSize=2：第一批满批、第二批 1 条后停
        when(videoMapper.findReportedBefore(any(), anyInt()))
                .thenReturn(List.of(row(1), row(2)))
                .thenReturn(List.of(row(3)));
        when(gatewayClient.deleteObject(anyString()))
                .thenReturn(JiangyiGatewayClient.DeleteObjectResult.DELETED);

        VideoRetentionService.PurgeResult result = retention(2, 50, 10_000).purgeExpired(NOW);

        assertEquals(3, result.jiangyiDeleted());
        assertEquals(2, result.rounds());
        assertFalse(result.backlogRemaining());
    }

    @Test
    void loopStopsAtMaxItemsWithBacklogFlag() {
        when(videoMapper.findReportedBefore(any(), anyInt()))
                .thenReturn(List.of(row(1), row(2)))
                .thenReturn(List.of(row(3), row(4)));
        when(gatewayClient.deleteObject(anyString()))
                .thenReturn(JiangyiGatewayClient.DeleteObjectResult.DELETED);

        VideoRetentionService.PurgeResult result = retention(2, 50, 2).purgeExpired(NOW);

        assertEquals(2, result.jiangyiDeleted());
        assertTrue(result.backlogRemaining());
    }

    @Test
    void heldRowsDoNotSpinLoop() {
        // 整批争议豁免：第二批返回同两行（seen 去重）后无进展停，不死循环、不重复计数
        var service = retention(2, 50, 10_000);
        DisputeTicket ticket = new DisputeTicket();
        ticket.setStatus("OPEN");
        when(disputeTicketMapper.findBySessionId(anyString())).thenReturn(Optional.of(ticket));
        when(videoMapper.findReportedBefore(any(), anyInt()))
                .thenReturn(List.of(row(1), row(2)));

        VideoRetentionService.PurgeResult result = service.purgeExpired(NOW);

        assertEquals(0, result.jiangyiDeleted());
        assertEquals(2, result.heldForDispute());
        assertTrue(result.backlogRemaining());
        verify(gatewayClient, never()).deleteObject(anyString());
    }

    @Test
    void storageSnapshot_growthOverThreshold_alerts() {
        VideoStorageSnapshotService service = new VideoStorageSnapshotService(
                snapshotMapper, videoMapper, sessionMapper, minioVideoService,
                opsExceptionService, 0, 20, 30, 100_000);
        when(minioVideoService.bucketUsage(anyInt()))
                .thenReturn(new MinioVideoService.BucketUsage(10, 2_000_000L, false));
        when(snapshotMapper.findBySnapshotDate(any())).thenReturn(Optional.empty());
        VideoStorageSnapshot previous = new VideoStorageSnapshot();
        previous.setSnapshotDate(LocalDate.ofInstant(NOW, com.aicabinet.trade.support.ScheduleZones.ZONE)
                .minusDays(1));
        previous.setMinioBytes(1_000_000L);
        previous.setJiangyiRowCount(5);
        when(snapshotMapper.findLatestBefore(any())).thenReturn(Optional.of(previous));
        lenient().when(videoMapper.selectCount(any())).thenReturn(6L);
        lenient().when(sessionMapper.selectCount(any())).thenReturn(3L);

        VideoStorageSnapshotService.SnapshotResult result = service.snapshotAndEvaluate(NOW);

        assertTrue(result.alerted());
        verify(snapshotMapper).save(any(VideoStorageSnapshot.class));
        verify(opsExceptionService).reportIndependent(
                eq(VideoStorageSnapshotService.EXCEPTION_GROWTH), eq("MEDIUM"),
                any(), anyString(), anyString(), anyString());
    }

    @Test
    void recognitionPurge_disabledByDefault_deletesNothing() {
        RecognitionImageRetentionService service = new RecognitionImageRetentionService(
                minioVideoService, systemConfigService, opsExceptionService);
        when(systemConfigService.getBoolean(
                SystemConfigService.RECOGNITION_IMAGE_PURGE_ENABLED, false)).thenReturn(false);

        RecognitionImageRetentionService.PurgeResult result = service.purgeExpired(NOW);

        assertFalse(result.enabled());
        verify(minioVideoService, never()).removeObject(anyString());
    }

    @Test
    void recognitionPurge_unsafePrefix_refused() {
        RecognitionImageRetentionService service = new RecognitionImageRetentionService(
                minioVideoService, systemConfigService, opsExceptionService);
        when(systemConfigService.getBoolean(
                SystemConfigService.RECOGNITION_IMAGE_PURGE_ENABLED, false)).thenReturn(true);
        when(systemConfigService.getValue(
                SystemConfigService.RECOGNITION_IMAGE_PREFIX, "recognition/")).thenReturn("/");

        RecognitionImageRetentionService.PurgeResult result = service.purgeExpired(NOW);

        assertEquals(1, result.failed());
        verify(minioVideoService, never()).removeObject(anyString());
    }

    @Test
    void recognitionPurge_enabled_deletesExpiredUnderPrefix() {
        RecognitionImageRetentionService service = new RecognitionImageRetentionService(
                minioVideoService, systemConfigService, opsExceptionService);
        when(systemConfigService.getBoolean(
                SystemConfigService.RECOGNITION_IMAGE_PURGE_ENABLED, false)).thenReturn(true);
        when(systemConfigService.getValue(
                SystemConfigService.RECOGNITION_IMAGE_PREFIX, "recognition/"))
                .thenReturn("recognition/");
        when(systemConfigService.getInt(
                eq(SystemConfigService.RECOGNITION_IMAGE_RETENTION_DAYS), anyInt())).thenReturn(90);
        when(minioVideoService.listObjectUrisModifiedBefore(eq("recognition/"), any(), anyInt()))
                .thenReturn(List.of("minio://videos/recognition/a.jpg"));
        when(minioVideoService.removeObject(anyString())).thenReturn(true);

        assertEquals(1, service.purgeExpired(NOW).deleted());
    }
}
