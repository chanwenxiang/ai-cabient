package com.aicabinet.trade.service;

import com.aicabinet.trade.client.JiangyiGatewayClient;
import com.aicabinet.trade.domain.JiangyiOrderVideo;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.dto.OrderVideoPlaylistDto;
import com.aicabinet.trade.mapper.JiangyiOrderVideoMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;

import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * CB-029 视频复核读路径：逐片地址必须如实反映三种状态（已签名 / 非本桶原样 / 不可播放），
 * 不能把「签名失败」静默成空串—— 复核页要看得见失败片。
 */
class JiangyiOrderVideoServiceTest {

    private static final long OPERATOR_ID = 90000000001L;

    private JiangyiOrderVideoMapper mapper;
    private JiangyiGatewayClient gatewayClient;
    private ShoppingSessionMapper sessionMapper;
    private MerchantScopeService merchantScopeService;
    private JiangyiOrderVideoService service;

    @BeforeEach
    void setUp() {
        mapper = Mockito.mock(JiangyiOrderVideoMapper.class);
        gatewayClient = Mockito.mock(JiangyiGatewayClient.class);
        sessionMapper = Mockito.mock(ShoppingSessionMapper.class);
        merchantScopeService = Mockito.mock(MerchantScopeService.class);
        service = new JiangyiOrderVideoService(mapper, gatewayClient, sessionMapper, merchantScopeService);
    }

    private JiangyiOrderVideo row(String videoUrls) {
        JiangyiOrderVideo row = new JiangyiOrderVideo();
        row.setId(7L);
        row.setOrderNo("ORD1");
        row.setDeviceId("100000000001");
        row.setSerialNum(1);
        row.setVideoQuantity(1);
        row.setVideoUrls(videoUrls);
        row.setReportedAt(Instant.parse("2026-10-10T12:00:00Z"));
        return row;
    }

    @Test
    void ownBucketRefIsSigned() {
        Mockito.when(mapper.selectById(7L)).thenReturn(row(
                "https://ai-cabinet-by.oss-cn-shenzhen.aliyuncs.com/jiangyi-video/a.mp4"));
        Mockito.when(gatewayClient.presignGet("https://ai-cabinet-by.oss-cn-shenzhen.aliyuncs.com/jiangyi-video/a.mp4"))
                .thenReturn(Optional.of(JiangyiGatewayClient.PresignTarget.signed("https://signed-a", "2026-10-10T13:20:00Z")));

        JiangyiOrderVideoService.PlayUrlView view = service.playUrls(7L, OPERATOR_ID);

        assertEquals("ORD1", view.orderNo());
        assertEquals(1, view.items().size());
        JiangyiOrderVideoService.PlayUrlItem item = view.items().get(0);
        assertEquals(1, item.index());
        assertEquals("https://signed-a", item.url());
        assertTrue(item.signed());
        assertTrue(item.playable());
        assertNull(item.reason());
    }

    @Test
    void externalRefIsPassedThroughUnsigned() {
        String external = "https://cdn.example.com/x.mp4";
        Mockito.when(mapper.selectById(7L)).thenReturn(row(external));
        Mockito.when(gatewayClient.presignGet(external))
                .thenReturn(Optional.of(JiangyiGatewayClient.PresignTarget.externalRef()));

        JiangyiOrderVideoService.PlayUrlItem item = service.playUrls(7L, OPERATOR_ID).items().get(0);

        assertFalse(item.signed());
        assertTrue(item.playable());
        assertEquals(external, item.url());
    }

    @Test
    void signedFailureIsReportedNotSilentlyDropped() {
        Mockito.when(mapper.selectById(7L)).thenReturn(row("jiangyi-video/a.mp4"));
        Mockito.when(gatewayClient.presignGet("jiangyi-video/a.mp4")).thenReturn(Optional.empty());

        JiangyiOrderVideoService.PlayUrlItem item = service.playUrls(7L, OPERATOR_ID).items().get(0);

        assertFalse(item.playable());
        assertNull(item.url());
        assertEquals("播放地址签发失败", item.reason());
    }

    @Test
    void emptyVideoUrlsMeansFailedShard() {
        // 协议 §4.2.14：[] = 该片生成或上传失败；不能返回「零片」让复核页看不出异常
        Mockito.when(mapper.selectById(7L)).thenReturn(row(""));

        JiangyiOrderVideoService.PlayUrlItem item = service.playUrls(7L, OPERATOR_ID).items().get(0);

        assertEquals(1, item.index());
        assertFalse(item.playable());
        assertEquals("该片生成或上传失败", item.reason());
        Mockito.verify(gatewayClient, Mockito.never()).presignGet(Mockito.anyString());
    }

    @Test
    void middleFailedShardKeepsItsPosition() {
        Mockito.when(mapper.selectById(7L)).thenReturn(row("jiangyi-video/a.mp4,,https://cdn.example.com/c.mp4"));
        Mockito.when(gatewayClient.presignGet("jiangyi-video/a.mp4"))
                .thenReturn(Optional.of(JiangyiGatewayClient.PresignTarget.signed("https://signed-a", "e")));
        Mockito.when(gatewayClient.presignGet("https://cdn.example.com/c.mp4"))
                .thenReturn(Optional.of(JiangyiGatewayClient.PresignTarget.externalRef()));

        var items = service.playUrls(7L, OPERATOR_ID).items();

        assertEquals(3, items.size());
        assertTrue(items.get(0).playable());
        assertFalse(items.get(1).playable());
        assertEquals("该片生成或上传失败", items.get(1).reason());
        assertTrue(items.get(2).playable());
        assertEquals("https://cdn.example.com/c.mp4", items.get(2).url());
    }

    @Test
    void trailingFailedShardIsNotSilentlyDropped() {
        // 🔴 回归：写侧是 String.join(",", videoUrls)，末尾失败片会留下**尾随逗号**；
        // 若读侧用 String.split(",")（不带 limit），Java 会丢掉末尾空串 →
        // 「最后一路摄像头/最后一片失败」在复核清单里凭空消失。必须用 split(",", -1) 往返对称。
        String joined = String.join(",", List.of("jiangyi-video/a.mp4", ""));
        assertEquals("jiangyi-video/a.mp4,", joined, "写侧 join 必须原样保留末尾空项（前置契约）");
        Mockito.when(mapper.selectById(7L)).thenReturn(row(joined));
        Mockito.when(gatewayClient.presignGet("jiangyi-video/a.mp4"))
                .thenReturn(Optional.of(JiangyiGatewayClient.PresignTarget.signed("https://signed-a", "e")));

        var items = service.playUrls(7L, OPERATOR_ID).items();

        assertEquals(2, items.size(), "末尾失败片不能消失");
        assertTrue(items.get(0).playable());
        assertFalse(items.get(1).playable());
        assertEquals(2, items.get(1).index());
        assertEquals("该片生成或上传失败", items.get(1).reason());
    }

    @Test
    void missingRecordIsRejected() {
        Mockito.when(mapper.selectById(404L)).thenReturn(null);
        assertThrows(IllegalArgumentException.class, () -> service.playUrls(404L, OPERATOR_ID));
    }

    @Test
    void playByOrderNoReturnsAllShards() {
        // CB-030：商户端按订单号取全片并逐片签名，片序沿用 mapper 的 serial 升序
        JiangyiOrderVideo second = row("jiangyi-video/b.mp4");
        second.setId(8L);
        second.setSerialNum(2);
        second.setVideoQuantity(2);
        Mockito.when(mapper.findByOrderNo("ORD1")).thenReturn(List.of(row("jiangyi-video/a.mp4"), second));
        Mockito.when(gatewayClient.presignGet("jiangyi-video/a.mp4"))
                .thenReturn(Optional.of(JiangyiGatewayClient.PresignTarget.signed("https://signed-a", "e")));
        Mockito.when(gatewayClient.presignGet("jiangyi-video/b.mp4"))
                .thenReturn(Optional.of(JiangyiGatewayClient.PresignTarget.signed("https://signed-b", "e")));

        var views = service.playByOrderNo("ORD1");

        assertEquals(2, views.size());
        assertEquals(1, views.get(0).serialNum());
        assertEquals("https://signed-a", views.get(0).items().get(0).url());
        assertEquals(2, views.get(1).serialNum());
        assertEquals("https://signed-b", views.get(1).items().get(0).url());
    }

    @Test
    void playByOrderNoBlankSkipsQuery() {
        assertTrue(service.playByOrderNo("  ").isEmpty());
        assertTrue(service.playByOrderNo(null).isEmpty());
        Mockito.verify(mapper, Mockito.never()).findByOrderNo(Mockito.anyString());
    }

    @Test
    void findByTask_flattensSessionsAcrossRestockOpens() {
        ShoppingSession s1 = new ShoppingSession();
        s1.setSessionId("STK-A");
        ShoppingSession s2 = new ShoppingSession();
        s2.setSessionId("STK-B");
        Mockito.when(sessionMapper.findByReplenishmentTaskId(9L))
                .thenReturn(java.util.List.of(s1, s2));
        JiangyiOrderVideo older = row("http://x/1.mp4");
        older.setOrderNo("STK-A");
        older.setReportedAt(Instant.parse("2026-10-11T08:00:00Z"));
        JiangyiOrderVideo newer = row("http://x/2.mp4");
        newer.setOrderNo("STK-B");
        newer.setReportedAt(Instant.parse("2026-10-11T09:00:00Z"));
        Mockito.when(mapper.findByOrderNo("STK-A")).thenReturn(List.of(older));
        Mockito.when(mapper.findByOrderNo("STK-B")).thenReturn(List.of(newer));

        List<JiangyiOrderVideo> rows = service.findByTask(9L);

        assertEquals(2, rows.size());
        // 最近上报在前
        assertEquals("STK-B", rows.get(0).getOrderNo());
        assertEquals("STK-A", rows.get(1).getOrderNo());
    }

    @Test
    void findByTask_noSessions_returnsEmpty() {
        Mockito.when(sessionMapper.findByReplenishmentTaskId(9L))
                .thenReturn(java.util.List.of());

        assertTrue(service.findByTask(9L).isEmpty());
    }

    // ---------- 商户端回放清单（CB-078 补货作业录像 / CB-030 订单录像共用）----------

    @Test
    void playByTask_signsEveryShardAcrossRestockOpens() {
        ShoppingSession restock = new ShoppingSession();
        restock.setSessionId("STK-A");
        Mockito.when(sessionMapper.findByReplenishmentTaskId(9L)).thenReturn(List.of(restock));
        // 协议 §4.2.14：一次上报的 videoUrls 是数组（左右两路摄像头同片上报）
        JiangyiOrderVideo twoCameras = row("jiangyi-video/left.mp4,jiangyi-video/right.mp4");
        Mockito.when(mapper.findByOrderNo("STK-A")).thenReturn(List.of(twoCameras));
        Mockito.when(gatewayClient.presignGet("jiangyi-video/left.mp4"))
                .thenReturn(Optional.of(JiangyiGatewayClient.PresignTarget.signed("https://signed-left", "e")));
        Mockito.when(gatewayClient.presignGet("jiangyi-video/right.mp4"))
                .thenReturn(Optional.of(JiangyiGatewayClient.PresignTarget.signed("https://signed-right", "e")));

        OrderVideoPlaylistDto dto = JiangyiOrderVideoService.playlist(service.playByTask(9L));

        assertEquals(OrderVideoPlaylistDto.SOURCE_JIANGYI, dto.source());
        assertEquals(2, dto.clips().size());
        assertEquals("https://signed-left", dto.clips().get(0).url());
        assertEquals("https://signed-right", dto.clips().get(1).url());
    }

    @Test
    void playlist_keepsChannelPerCameraWithinSameShard() {
        // 🔴 钉住那条踩过的坑：同一 serialNum 的多路摄像头必须靠 channel（上报数组内位置）区分，
        // 展平时丢掉位置，前端就会渲染出两个同名「第 N 段」而无法分辨。
        OrderVideoPlaylistDto dto = JiangyiOrderVideoService.playlist(List.of(viewOfTwoCameras()));

        assertEquals(2, dto.clips().size());
        assertEquals(1, dto.clips().get(0).serialNum());
        assertEquals(1, dto.clips().get(0).channel());
        assertEquals("https://u/1", dto.clips().get(0).url());
        assertEquals(2, dto.clips().get(1).channel());
        assertFalse(dto.clips().get(1).playable());
        assertEquals("该片生成或上传失败", dto.clips().get(1).reason());
    }

    private JiangyiOrderVideoService.PlayUrlView viewOfTwoCameras() {
        return new JiangyiOrderVideoService.PlayUrlView(7L, "STK-A", "100000000001", 1, 1,
                Instant.parse("2026-10-31T02:00:00Z"),
                List.of(new JiangyiOrderVideoService.PlayUrlItem(1, "https://u/1", true, true, null),
                        new JiangyiOrderVideoService.PlayUrlItem(2, null, false, false, "该片生成或上传失败")));
    }

    @Test
    void playlist_ofNoRows_isNoneSourceNotAnError() {
        // 商户端语义：这次补货没录像＝空清单（NONE），不是 404、不是异常
        assertEquals(OrderVideoPlaylistDto.SOURCE_NONE,
                JiangyiOrderVideoService.playlist(List.of()).source());
        assertEquals(OrderVideoPlaylistDto.SOURCE_NONE,
                JiangyiOrderVideoService.playlist(null).source());
        assertTrue(JiangyiOrderVideoService.playlist(List.of()).clips().isEmpty());
    }

    // ---------- 上报归属（审计 AU-040）----------

    private ShoppingSession sessionOf(String sessionId, String deviceId) {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId(sessionId);
        session.setDeviceId(deviceId);
        return session;
    }

    @Test
    void upsertReport_fromDeviceNotOwningOrder_isRejected() {
        // 将邑转发链的 deviceId 来自上报设备自身 token：他人设备拿受害者 orderNo 上报
        // 会命中 uk(order_no, serial_num) 整行覆盖 ⇒ 复核证据被偷换/抹除（AU-040）
        Mockito.when(sessionMapper.findById("ORD1"))
                .thenReturn(Optional.of(sessionOf("ORD1", "100000000001")));

        org.springframework.web.server.ResponseStatusException ex = assertThrows(
                org.springframework.web.server.ResponseStatusException.class,
                () -> service.upsertReport("ORD1", "999999999999", 1, 2, List.of("a.mp4", "")));

        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, ex.getStatusCode());
        Mockito.verify(mapper, Mockito.never())
                .upsertReport(Mockito.anyString(), Mockito.anyString(), Mockito.any(),
                        Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void upsertReport_fromOwningDevice_isRecorded() {
        Mockito.when(sessionMapper.findById("ORD1"))
                .thenReturn(Optional.of(sessionOf("ORD1", "100000000001")));
        Mockito.when(mapper.upsertReport(Mockito.eq("ORD1"), Mockito.eq("100000000001"),
                Mockito.eq(1), Mockito.eq(2), Mockito.any(), Mockito.any()))
                .thenReturn(true);

        assertTrue(service.upsertReport("ORD1", "100000000001", 1, 2, List.of("a.mp4", "b.mp4")));
    }

    @Test
    void upsertReport_unknownOrder_stillRecorded() {
        // 会话不存在 ⇒ 无从证明归属冲突，且没有受害者行可被覆盖（脏行不会被按订单/按设备的复核命中）；
        // 保持既有落库语义，不把「上报先到、会话查不到」变成录像丢失
        Mockito.when(sessionMapper.findById("ORD-GONE")).thenReturn(Optional.empty());
        Mockito.when(mapper.upsertReport(Mockito.eq("ORD-GONE"), Mockito.anyString(),
                Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any()))
                .thenReturn(true);

        assertTrue(service.upsertReport("ORD-GONE", "100000000001", 1, 1, List.of("a.mp4")));
    }

    @Test
    void upsertReport_noSessionButExistingRowOwnedByOtherDevice_isRejected() {
        // 补货/无会话：存量行归属即判据，他柜不得覆盖
        Mockito.when(sessionMapper.findById("ORD1")).thenReturn(Optional.empty());
        Mockito.when(mapper.findByOrderNo("ORD1")).thenReturn(List.of(row("a.mp4")));

        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.upsertReport("ORD1", "999999999999", 1, 1, List.of("evil.mp4")));
        Mockito.verify(mapper, Mockito.never()).upsertReport(Mockito.anyString(),
                Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());
    }

    @Test
    void upsertReport_missingSerial_dedupesByContentAndAllocatesNextSerial() {
        Mockito.when(sessionMapper.findById("ORD1"))
                .thenReturn(Optional.of(sessionOf("ORD1", "100000000001")));
        Mockito.when(mapper.findByOrderNo("ORD1")).thenReturn(List.of(row("a.mp4")));

        // 同内容重报吸收，不默认片号 1 覆盖
        assertFalse(service.upsertReport("ORD1", "100000000001", null, null, List.of("a.mp4")));
        Mockito.verify(mapper, Mockito.never()).upsertReport(Mockito.anyString(),
                Mockito.anyString(), Mockito.any(), Mockito.any(), Mockito.any(), Mockito.any());

        // 新内容分配下一片号
        Mockito.when(mapper.upsertReport(Mockito.eq("ORD1"), Mockito.eq("100000000001"),
                Mockito.eq(2), Mockito.isNull(), Mockito.any(), Mockito.any())).thenReturn(true);
        assertTrue(service.upsertReport("ORD1", "100000000001", null, null, List.of("b.mp4")));
    }

    @Test
    void upsertReport_blankDevice_isRejected() {
        assertThrows(org.springframework.web.server.ResponseStatusException.class,
                () -> service.upsertReport("ORD1", "unknown", 1, 1, List.of("a.mp4")));
    }
}
