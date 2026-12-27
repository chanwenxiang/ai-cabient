package com.aicabinet.device.service;

import com.aicabinet.device.client.TradeServiceClient;
import com.aicabinet.device.metrics.DeviceMqttMetrics;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.timeout;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DeviceCommandTrackerTest {

    /** U-D7：终态吸收——重复 ACK 不覆写 ACKED 结论。 */
    @Test
    void recordAck_duplicateAckDoesNotOverwriteTerminal() {
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()));

        tracker.recordPublished("cmd-1", "CAB-001", "sess-1");
        tracker.recordAck("cmd-1", true);
        tracker.recordAck("cmd-1", false);

        DeviceCommandTracker.CommandStatus status = tracker.getStatus("cmd-1");
        assertNotNull(status);
        assertEquals("ACKED", status.status());
        assertEquals(Boolean.TRUE, status.success());
        assertEquals("CAB-001", status.deviceId());
        assertEquals("sess-1", status.sessionId());

        tracker.stop();
    }

    @Test
    void claimOpenDoor_sameSessionSecondClaim_returnsExisting() {
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()));

        DeviceCommandTracker.OpenDoorClaim first =
                tracker.claimOpenDoor("sess-claim", "CAB-001", "cmd-a");
        tracker.markOpenDoorPublished("sess-claim", "cmd-a");
        DeviceCommandTracker.OpenDoorClaim retry =
                tracker.claimOpenDoor("sess-claim", "CAB-001", "cmd-b");
        DeviceCommandTracker.OpenDoorClaim otherDevice =
                tracker.claimOpenDoor("sess-claim", "CAB-999", "cmd-c");

        assertTrue(first.claimed());
        assertFalse(retry.claimed());
        assertEquals("cmd-a", retry.commandId());
        assertFalse(otherDevice.claimed());
        assertEquals(null, otherDevice.commandId());

        // 发布前失败释放后可重新 claim（真重试下发）
        tracker.claimOpenDoor("sess-release", "CAB-001", "cmd-d");
        tracker.releaseOpenDoorClaim("sess-release", "cmd-d");
        assertTrue(tracker.claimOpenDoor("sess-release", "CAB-001", "cmd-e").claimed());
        // 已 PUBLISHED 的 claim 不可释放（防响应丢失重试双发）
        tracker.markOpenDoorPublished("sess-release", "cmd-e");
        tracker.releaseOpenDoorClaim("sess-release", "cmd-e");
        assertFalse(tracker.claimOpenDoor("sess-release", "CAB-001", "cmd-f").claimed());

        tracker.stop();
    }

    @Test
    void forceExpire_marksTimeout() {
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()));

        tracker.recordPublished("cmd-3", "CAB-003", "sess-3");
        tracker.forceExpireForTest("cmd-3");

        DeviceCommandTracker.CommandStatus status = tracker.getStatus("cmd-3");
        assertNotNull(status);
        assertEquals("TIMEOUT", status.status());
        assertEquals("CAB-003", status.deviceId());
        assertEquals("sess-3", status.sessionId());

        tracker.stop();
    }

    /** H55：ACK 来源 deviceId 与命令登记的不一致 → 拒绝，命令保持 PENDING。 */
    @Test
    void recordAck_deviceMismatch_rejected() {
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()));

        tracker.recordPublished("cmd-55", "CAB-001", "sess-55");
        assertFalse(tracker.recordAck("cmd-55", true, "CAB-999"), "伪造来源的 ACK 应被拒");
        assertEquals("PENDING", tracker.getStatus("cmd-55").status());

        assertTrue(tracker.recordAck("cmd-55", true, "CAB-001"), "正确来源的 ACK 应被接受");
        assertEquals("ACKED", tracker.getStatus("cmd-55").status());

        tracker.stop();
    }

    /** H55：topic 无法解析出 deviceId（unknown）时不做校验，避免误杀合法 ACK。 */
    @Test
    void recordAck_unknownSourceDeviceId_skipsDeviceCheck() {
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()));

        tracker.recordPublished("cmd-56", "CAB-001", "sess-56");
        assertTrue(tracker.recordAck("cmd-56", true, "unknown"));
        assertEquals("ACKED", tracker.getStatus("cmd-56").status());

        tracker.stop();
    }

    /** H54：OPEN_DOOR 命令 ACK 超时 → 异步回调 trade openDoorFailed。 */
    @Test
    void openDoorTimeout_notifiesTradeOpenDoorFailed() {
        TradeServiceClient tradeClient = mock(TradeServiceClient.class);
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), null, tradeClient);

        tracker.recordPublished("cmd-54", "CAB-004", "sess-54");
        tracker.forceExpireForTest("cmd-54");

        verify(tradeClient, timeout(2000)).openDoorFailed(eq("sess-54"), anyString());
        assertEquals("TIMEOUT", tracker.getStatus("cmd-54").status());

        tracker.stop();
    }

    /** H54：回调 HTTP 失败仅记 warn，不影响 tracker 状态。 */
    @Test
    void openDoorTimeout_httpFailure_doesNotAffectTrackerStatus() {
        TradeServiceClient tradeClient = mock(TradeServiceClient.class);
        doThrow(new RuntimeException("trade down")).when(tradeClient).openDoorFailed(anyString(), anyString());
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), null, tradeClient);

        tracker.recordPublished("cmd-57", "CAB-005", "sess-57");
        tracker.forceExpireForTest("cmd-57");

        verify(tradeClient, timeout(2000)).openDoorFailed(eq("sess-57"), anyString());
        assertEquals("TIMEOUT", tracker.getStatus("cmd-57").status());

        tracker.stop();
    }

    @Test
    void productionRedisFailure_doesNotFallbackLocally() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForZSet()).thenThrow(new IllegalStateException("redis down"));
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), redis, null, false);
        try {
            assertThrows(IllegalStateException.class,
                    () -> tracker.recordPublished("cmd-prod", "CAB-001", "sess-1"));
            assertThrows(IllegalStateException.class,
                    () -> tracker.recordAck("cmd-prod", true, "CAB-001"));
        } finally {
            tracker.stop();
        }
    }

    /**
     * WA-062 回归钉：JDK {@code scheduleWithFixedDelay} 契约是「任务体抛异常 ⇒ 周期执行被
     * 永久取消」。严格模式（prod/staging）Redis 瞬断时旧实现在扫描任务体里抛
     * {@code IllegalStateException} ⇒ 一次抖动后命令永不过期、超时不回调 trade，无恢复路径。
     * 现在任务体顶层兜底吞掉失败只记 error——任务体不向外抛，调度就永远不会被取消。
     */
    @Test
    void expireCommands_strictModeRedisFailure_taskBodyMustNotThrow() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        when(redis.opsForZSet()).thenThrow(new IllegalStateException("redis down"));
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), redis, null, false);
        try {
            // Redis 异常一轮失败：吞掉不抛（抛出去 = 调度线程自杀 = WA-062 复发）
            assertDoesNotThrow(() -> tracker.expireCommands());
        } finally {
            tracker.stop();
        }

        // 「未配置 Redis」的严格模式同样不得抛（旧形态同样会杀死调度线程）
        DeviceCommandTracker unconfigured = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), null, null, false);
        try {
            assertDoesNotThrow(() -> unconfigured.expireCommands());
        } finally {
            unconfigured.stop();
        }
    }

    /**
     * P3：commandId 是设备可控串且会被原样拼进 Redis key（未知 commandId 的 ACK 也会 HSET+EXPIRE），
     * 不合白名单的 ACK 必须丢弃且不碰 Redis。
     */
    @Test
    void recordAck_unsafeCommandId_droppedWithoutTouchingRedis() {
        StringRedisTemplate redis = mock(StringRedisTemplate.class);
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), redis, null, false);
        try {
            assertFalse(tracker.recordAck("c".repeat(65), true, "CAB-001"), "超长 commandId 应被丢弃");
            assertFalse(tracker.recordAck("cmd:bad/../x", true, "CAB-001"), "含非法字符应被丢弃");
            org.mockito.Mockito.verifyNoInteractions(redis);
        } finally {
            tracker.stop();
        }
    }

    /** 批次B：未知 commandId 不落状态（防洪泛建键），返回 false。 */
    @Test
    void recordAck_unknownCommandId_doesNotCreateStatus() {
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()));
        assertFalse(tracker.recordAck("cmd-unknown", true, "CAB-001"));
        assertEquals(null, tracker.getStatus("cmd-unknown"));
        tracker.stop();
    }

    /** 批次B：显式 ACK 失败即时通知 trade，不等超时。 */
    @Test
    void explicitAckFailure_notifiesTradeImmediately() {
        TradeServiceClient tradeClient = mock(TradeServiceClient.class);
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), null, tradeClient);
        tracker.recordPublished("cmd-fail", "CAB-007", "sess-fail");
        tracker.recordAck("cmd-fail", false, "CAB-007");
        verify(tradeClient, timeout(2000)).openDoorFailed(eq("sess-fail"), anyString());
        tracker.stop();
    }

    /** 2026-12-24 拍板：超时后迟到成功 ACK 优先转 trade 争议单人工处置（不直接落告警）。 */
    @Test
    void lateAckAfterTimeout_createsDispute() {
        TradeServiceClient tradeClient = mock(TradeServiceClient.class);
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), null, tradeClient);
        tracker.recordPublished("cmd-late", "CAB-008", "sess-late");
        tracker.forceExpireForTest("cmd-late");
        tracker.recordAck("cmd-late", true, "CAB-008");
        assertEquals("LATE_ACK", tracker.getStatus("cmd-late").status());
        verify(tradeClient, timeout(2000)).lateAck("sess-late", "cmd-late", "CAB-008");
        tracker.stop();
    }

    /** 2026-12-24 拍板兜底：转争议调用失败时回落运营告警，信号不丢。 */
    @Test
    void lateAckAfterTimeout_disputeFails_fallsBackToOpsAlert() {
        TradeServiceClient tradeClient = mock(TradeServiceClient.class);
        org.mockito.Mockito.doThrow(new RuntimeException("trade unavailable"))
                .when(tradeClient).lateAck("sess-late", "cmd-late", "CAB-008");
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), null, tradeClient);
        tracker.recordPublished("cmd-late", "CAB-008", "sess-late");
        tracker.forceExpireForTest("cmd-late");
        tracker.recordAck("cmd-late", true, "CAB-008");
        verify(tradeClient, timeout(5000)).notifyOpsAlert(eq("DEVICE_LATE_ACK"), anyString(), eq("CAB-008"));
        tracker.stop();
    }

    /** H54：无 sessionId 的命令（SET_TARGET_TEMP 等）超时不回调 trade。 */
    @Test
    void nonSessionCommandTimeout_doesNotNotifyTrade() throws Exception {
        TradeServiceClient tradeClient = mock(TradeServiceClient.class);
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), null, tradeClient);

        tracker.recordPublished("cmd-58", "CAB-006", null);
        tracker.forceExpireForTest("cmd-58");
        Thread.sleep(200);  // 给异步回调一个窗口，确认未发生

        verify(tradeClient, never()).openDoorFailed(anyString(), anyString());
        assertEquals("TIMEOUT", tracker.getStatus("cmd-58").status());

        tracker.stop();
    }

    /** U-D4：无 session 命令迟到成功 ACK 不转争议、不发虚假告警。 */
    @Test
    void lateAckWithoutSession_doesNotNotifyDispute() throws Exception {
        TradeServiceClient tradeClient = mock(TradeServiceClient.class);
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), null, tradeClient);
        tracker.recordPublished("cmd-nosess", "CAB-009", null);
        tracker.forceExpireForTest("cmd-nosess");
        tracker.recordAck("cmd-nosess", true, "CAB-009");
        Thread.sleep(300);
        verify(tradeClient, never()).lateAck(anyString(), anyString(), anyString());
        verify(tradeClient, never()).notifyOpsAlert(anyString(), anyString(), anyString());
        tracker.stop();
    }

    /** U-D4：ACK 自带 sessionId 与登记不符时不通知争议。 */
    @Test
    void lateAckSessionMismatch_doesNotNotifyDispute() throws Exception {
        TradeServiceClient tradeClient = mock(TradeServiceClient.class);
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), null, tradeClient);
        tracker.recordPublished("cmd-mismatch", "CAB-010", "sess-real");
        tracker.forceExpireForTest("cmd-mismatch");
        tracker.recordAck("cmd-mismatch", true, "CAB-010", "sess-other");
        Thread.sleep(300);
        verify(tradeClient, never()).lateAck(anyString(), anyString(), anyString());
        tracker.stop();
    }

    /** U-D5：显式 ACK 失败通知 trade 抖动时退避重试，恢复后送达。 */
    @Test
    void explicitAckFailure_notifyRetriesUntilSuccess() {
        TradeServiceClient tradeClient = mock(TradeServiceClient.class);
        java.util.concurrent.atomic.AtomicInteger calls =
                new java.util.concurrent.atomic.AtomicInteger();
        org.mockito.Mockito.doAnswer(inv -> {
            if (calls.incrementAndGet() < 3) {
                throw new RuntimeException("trade down");
            }
            return null;
        }).when(tradeClient).openDoorFailed(anyString(), anyString());
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()), null, tradeClient);
        tracker.recordPublished("cmd-retry", "CAB-011", "sess-retry");
        tracker.recordAck("cmd-retry", false, "CAB-011");
        verify(tradeClient, timeout(5000).times(3)).openDoorFailed(eq("sess-retry"), anyString());
        tracker.stop();
    }

    /** U-D11：发布抛错解封后 claim 仍未发布；补发抢权互斥；成功封后不再补发。 */
    @Test
    void openDoorClaim_publishFailureRevertsForRepublish() {
        DeviceCommandTracker tracker = new DeviceCommandTracker(
                new DeviceMqttMetrics(new SimpleMeterRegistry()));
        assertTrue(tracker.claimOpenDoor("sess-pub", "CAB-012", "cmd-pub").claimed());
        assertTrue(tracker.tryBeginOpenDoorPublish("sess-pub", "cmd-pub"));
        assertFalse(tracker.tryBeginOpenDoorPublish("sess-pub", "cmd-pub"),
                "发布在途时并发重试不得双发");
        tracker.revertOpenDoorPublish("sess-pub", "cmd-pub");
        DeviceCommandTracker.OpenDoorClaim retry =
                tracker.claimOpenDoor("sess-pub", "CAB-012", "cmd-other");
        assertFalse(retry.claimed());
        assertEquals("cmd-pub", retry.commandId());
        assertFalse(retry.publishStarted(), "发布失败未封，重试须补发");
        assertTrue(tracker.tryBeginOpenDoorPublish("sess-pub", "cmd-pub"));
        tracker.markOpenDoorPublished("sess-pub", "cmd-pub");
        assertTrue(tracker.claimOpenDoor("sess-pub", "CAB-012", "cmd-x").publishStarted());
        tracker.stop();
    }
}
