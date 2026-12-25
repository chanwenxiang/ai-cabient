package com.aicabinet.trade.service;

import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.client.JiangyiGatewayClient;
import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.domain.JiangyiOrderVideo;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import com.aicabinet.trade.mapper.JiangyiOrderVideoMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.storage.MinioVideoService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** V611 录像 90 天到期删除：对象先删、失败保留 DB、争议豁免至结案后 90 天。 */
@ExtendWith(MockitoExtension.class)
class VideoRetentionServiceTest {

    static {
        // 纯 Mockito 环境需手动初始化 ShoppingSession 的 TableInfo：purgeExpired 里用
        // Wrappers.<ShoppingSession>lambdaQuery()/lambdaUpdate() 解析列名，不依赖同 JVM 其他测试先跑。
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                ShoppingSession.class);
    }

    private static final Instant NOW = Instant.parse("2026-12-24T00:00:00Z");

    @Mock private JiangyiOrderVideoMapper videoMapper;
    @Mock private ShoppingSessionMapper sessionMapper;
    @Mock private DisputeTicketMapper disputeTicketMapper;
    @Mock private JiangyiGatewayClient gatewayClient;
    @Mock private MinioVideoService minioVideoService;
    @Mock private OpsExceptionService opsExceptionService;

    private VideoRetentionService service;

    @BeforeEach
    void setUp() {
        service = new VideoRetentionService(videoMapper, sessionMapper, disputeTicketMapper,
                gatewayClient, minioVideoService, opsExceptionService, 90, 200);
        when(sessionMapper.selectList(any())).thenReturn(List.of());
    }

    private JiangyiOrderVideo row(long id, String orderNo, String urls) {
        JiangyiOrderVideo row = new JiangyiOrderVideo();
        row.setId(id);
        row.setOrderNo(orderNo);
        row.setVideoUrls(urls);
        row.setReportedAt(NOW.minus(91, ChronoUnit.DAYS));
        return row;
    }

    private void noDispute(String sessionId) {
        when(sessionMapper.findById(sessionId)).thenReturn(Optional.empty());
        when(disputeTicketMapper.findBySessionId(sessionId)).thenReturn(Optional.empty());
    }

    @Test
    void expiredJiangyiVideo_objectsDeletedThenRowDeleted() {
        when(videoMapper.findReportedBefore(any(), anyInt()))
                .thenReturn(List.of(row(1L, "S1", "jiangyi-video/a.mp4,jiangyi-video/b.mp4")));
        noDispute("S1");
        when(gatewayClient.deleteObject(anyString()))
                .thenReturn(JiangyiGatewayClient.DeleteObjectResult.DELETED);

        VideoRetentionService.PurgeResult result = service.purgeExpired(NOW);

        assertEquals(1, result.jiangyiDeleted());
        assertEquals(0, result.failed());
        verify(videoMapper).deleteById(1L);
    }

    @Test
    void objectDeleteFails_rowRetainedAndCardReported() {
        when(videoMapper.findReportedBefore(any(), anyInt()))
                .thenReturn(List.of(row(2L, "S2", "jiangyi-video/a.mp4")));
        noDispute("S2");
        when(gatewayClient.deleteObject(anyString()))
                .thenReturn(JiangyiGatewayClient.DeleteObjectResult.FAILED);

        VideoRetentionService.PurgeResult result = service.purgeExpired(NOW);

        assertEquals(0, result.jiangyiDeleted());
        assertEquals(1, result.failed());
        verify(videoMapper, never()).deleteById((java.io.Serializable) any());
        verify(opsExceptionService).reportIndependent(eq(VideoRetentionService.EXCEPTION_TYPE),
                eq("HIGH"), any(), eq("jiangyi-video:2"), anyString(), anyString());
    }

    @Test
    void externalRef_rowRetained() {
        when(videoMapper.findReportedBefore(any(), anyInt()))
                .thenReturn(List.of(row(3L, "S3", "https://cdn.example.com/a.mp4")));
        noDispute("S3");
        when(gatewayClient.deleteObject(anyString()))
                .thenReturn(JiangyiGatewayClient.DeleteObjectResult.EXTERNAL);

        assertEquals(1, service.purgeExpired(NOW).failed());
        verify(videoMapper, never()).deleteById((java.io.Serializable) any());
    }

    @Test
    void openDispute_held() {
        when(videoMapper.findReportedBefore(any(), anyInt()))
                .thenReturn(List.of(row(4L, "S4", "jiangyi-video/a.mp4")));
        when(sessionMapper.findById("S4")).thenReturn(Optional.empty());
        DisputeTicket ticket = new DisputeTicket();
        ticket.setStatus("OPEN");
        when(disputeTicketMapper.findBySessionId("S4")).thenReturn(Optional.of(ticket));

        VideoRetentionService.PurgeResult result = service.purgeExpired(NOW);

        assertEquals(1, result.heldForDispute());
        verify(gatewayClient, never()).deleteObject(anyString());
        verify(videoMapper, never()).deleteById((java.io.Serializable) any());
    }

    @Test
    void closedRecently_heldUntilNinetyDaysAfterClose() {
        when(videoMapper.findReportedBefore(any(), anyInt()))
                .thenReturn(List.of(row(5L, "S5", "jiangyi-video/a.mp4")));
        when(sessionMapper.findById("S5")).thenReturn(Optional.empty());
        DisputeTicket ticket = new DisputeTicket();
        ticket.setStatus("CLOSED");
        ticket.setClosedAt(NOW.minus(10, ChronoUnit.DAYS));
        when(disputeTicketMapper.findBySessionId("S5")).thenReturn(Optional.of(ticket));

        assertEquals(1, service.purgeExpired(NOW).heldForDispute());
        verify(videoMapper, never()).deleteById((java.io.Serializable) any());
    }

    @Test
    void closedLongAgo_deleted() {
        when(videoMapper.findReportedBefore(any(), anyInt()))
                .thenReturn(List.of(row(6L, "S6", "jiangyi-video/a.mp4")));
        when(sessionMapper.findById("S6")).thenReturn(Optional.empty());
        DisputeTicket ticket = new DisputeTicket();
        ticket.setStatus("CLOSED");
        ticket.setClosedAt(NOW.minus(91, ChronoUnit.DAYS));
        when(disputeTicketMapper.findBySessionId("S6")).thenReturn(Optional.of(ticket));
        when(gatewayClient.deleteObject(anyString()))
                .thenReturn(JiangyiGatewayClient.DeleteObjectResult.DELETED);

        assertEquals(1, service.purgeExpired(NOW).jiangyiDeleted());
        verify(videoMapper).deleteById(6L);
    }

    @Test
    void disputedSession_held() {
        when(videoMapper.findReportedBefore(any(), anyInt()))
                .thenReturn(List.of(row(7L, "S7", "jiangyi-video/a.mp4")));
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S7");
        session.setState(SessionState.DISPUTED);
        when(sessionMapper.findById("S7")).thenReturn(Optional.of(session));

        assertEquals(1, service.purgeExpired(NOW).heldForDispute());
        verify(gatewayClient, never()).deleteObject(anyString());
    }

    @Test
    void expiredSessionVideo_minioDeletedThenFieldsCleared() {
        when(videoMapper.findReportedBefore(any(), anyInt())).thenReturn(List.of());
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S8");
        session.setState(SessionState.COMPLETED);
        session.setCreatedAt(NOW.minus(91, ChronoUnit.DAYS));
        session.setVideoUri("minio://videos/S8.mp4");
        session.setVideoClips("[\"minio://videos/S8-1.mp4\"]");
        when(sessionMapper.selectList(any())).thenReturn(List.of(session));
        noDispute("S8");
        when(minioVideoService.removeObject(anyString())).thenReturn(true);

        VideoRetentionService.PurgeResult result = service.purgeExpired(NOW);

        assertEquals(1, result.sessionCleared());
        verify(minioVideoService).removeObject("minio://videos/S8.mp4");
        verify(minioVideoService).removeObject("minio://videos/S8-1.mp4");
        verify(sessionMapper).update(eq(null), any());
    }

    @Test
    void sessionVideoDeleteFails_fieldsRetained() {
        when(videoMapper.findReportedBefore(any(), anyInt())).thenReturn(List.of());
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S9");
        session.setState(SessionState.COMPLETED);
        session.setCreatedAt(NOW.minus(91, ChronoUnit.DAYS));
        session.setVideoUri("minio://videos/S9.mp4");
        when(sessionMapper.selectList(any())).thenReturn(List.of(session));
        noDispute("S9");
        when(minioVideoService.removeObject(anyString())).thenReturn(false);

        assertEquals(1, service.purgeExpired(NOW).failed());
        verify(sessionMapper, never()).update(eq(null), any());
    }
}
