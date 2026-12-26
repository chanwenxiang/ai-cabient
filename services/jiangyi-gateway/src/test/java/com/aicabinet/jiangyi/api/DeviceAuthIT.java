package com.aicabinet.jiangyi.api;

import com.aicabinet.jiangyi.client.TradeInternalClient;
import com.aicabinet.jiangyi.client.TradeInternalClient.JiangyiDeviceView;
import com.aicabinet.jiangyi.auth.DeviceTokenService;
import com.aicabinet.jiangyi.tracker.CommandTracker;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 将邑鉴权与透传 IT（CB-022，方案 §12：401 负向 + 回执透传）。
 * <p>Spring 上下文 + MockMvc；trade 与 tracker 依赖均以 {@code @MockBean} 短路。
 * tracker 必须短路而非连真 Redis：lock-state success 会走
 * {@code CommandTracker.complete}（AU-060/061 面），而 dev 栈 Redis 带 requirepass、
 * IT 侧 {@code REDIS_PASSWORD} 为空 ⇒ 依赖真连接会让本类随环境凭据漂移（假红）。
 * tracker 自身的键安全由 {@code CommandTrackerTest} 覆盖。</p>
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "aicabinet.jiangyi.jwt-secret=jiangyi-it-secret-0123456789abcdef!!",
        "aicabinet.jiangyi.token-ttl-seconds=3600",
        "aicabinet.trade-service.url=http://localhost:59999",
        // MockMvc 上下文没有 jakarta.websocket ServerContainer 属性，WS 容器工厂 bean 在本类不可构造（见 WebSocketConfig 属性闸注释）
        "aicabinet.jiangyi.ws-container.enabled=false",
        // 🔴 MA-436 单实例锁在本类必须关掉：Redis 被 @MockBean 短路成 mock，但 @Scheduled 调度器
        // 仍启用，SingleInstanceGuard.renew() 每 10s 在**调度线程**上调用 redis.opsForValue()
        // （mock 返回 null ⇒ NPE），与测试线程 resetMocks() 里的 when(redis.execute(...)) 并发，
        // 会污染 Mockito 的 stubbing 状态并抛
        // WrongTypeOfReturnValue「Long cannot be returned by opsForValue()」——
        // 表现为 DeviceAuthIT 偶发红（2026-12-04 CI run 1587 实锤：errors=1 正落在此）。
        // 守卫自身逻辑由 SingleInstanceGuardTest 6 例直接覆盖，此处关闭不损失保护。
        "aicabinet.jiangyi.single-instance-lock-enabled=false"
})
class DeviceAuthIT {

    private static final SecretKey TEST_KEY =
            Keys.hmacShaKeyFor("jiangyi-it-secret-0123456789abcdef!!".getBytes(StandardCharsets.UTF_8));

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private DeviceTokenService deviceTokenService;

    @MockBean
    private TradeInternalClient tradeInternalClient;

    @MockBean
    private com.aicabinet.jiangyi.tracker.CommandTracker commandTracker;

    /**
     * 🔴 本类必须把两个「@Scheduled 每 10s 碰 Redis」的后台组件挡掉，否则会偶发红。
     *
     * <p>2026-12-04 CI run 1587 实锤：{@code DeviceAuthIT} 报
     * {@code WrongTypeOfReturnValue: Long cannot be returned by opsForValue()}，
     * 落点 {@code resetMocks()} 的 {@code when(redis.execute(...))}。原因是调度线程与测试线程
     * 并发调用同一个 mock（Redis 被本类 {@code @MockBean} 短路）：Context 启动后 10s 起，
     * {@code SingleInstanceGuard.renew()} 与 {@code SessionWatchdog.sweep()} 分别在调度线程上
     * 调 {@code redis.opsForValue()}（mock 返回 null ⇒ NPE，日志留「renew failed」/
     * 「sweep skipped」），与测试线程的 stubbing 相撞，污染 Mockito 的 invocation 记录。
     * 该类 17 例中随机 1 例中招（本次 {@code lockFailIsForwardedToTradeOpenFailed}）。</p>
     *
     * <p>处置：① guard 用产品自带开关 {@code single-instance-lock-enabled=false} 关掉
     * （其 {@code renew()} 首行即 return，不碰 Redis；守卫自身逻辑由 SingleInstanceGuardTest
     * 6 例覆盖）；② watchdog 无开关且无人注入，直接 mock 掉，其 {@code sweep()} 变 no-op。
     * 两个调度源都归零后，测试线程的 stubbing 不再有并发干扰。</p>
     */
    @MockBean
    private com.aicabinet.jiangyi.tracker.SessionWatchdog sessionWatchdog;

    @MockBean
    private StringRedisTemplate redis;

    // 批次B新增 DeviceEventOutboxClient.flushStaging()（@Scheduled 每 30s）在调度线程调
    // redis.opsForZSet()：若不在本类 mock 掉，它与 resetMocks() 的 when(redis.execute(...)) 并发
    // 会把 stubbing 绑到 opsForZSet() 上，报 WrongTypeOfReturnValue「Long cannot be returned by opsForZSet()」
    // （2026-12-25 CI run 51696882744 实锤）。与 SessionWatchdog 同理短路成 no-op。
    @MockBean
    private com.aicabinet.jiangyi.outbox.DeviceEventOutboxClient deviceEventOutboxClient;

    @BeforeEach
    void resetMocks() {
        Mockito.reset(tradeInternalClient, redis, commandTracker);
        // DeviceTokenIssueGuard.ACQUIRE 用 4 个 vararg 参数、返回 5 元 List；
        // AliyunOssController.ISSUE_WINDOW 用 1 个 vararg 参数、返回 Long。
        // 按 varargs 实参长度分流桩返回值，避免用 1 参桩误盖 4 参调用导致签发 503。
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class))).thenAnswer(inv -> {
            Object[] all = inv.getArguments();
            // Mockito 会把 varargs 摊平进 getArguments()（也可能保留为 Object[] 末参），两种形态都兼容
            int varCount = all.length == 3 && all[2] instanceof Object[] oa ? oa.length : all.length - 2;
            if (varCount == 4) {
                return List.of(1L, 1L, 0L, 1L, -1L);
            }
            return 1L;
        });
    }

    private static JiangyiDeviceView boundDevice() {
        return new JiangyiDeviceView("D1", "sn-abc", "CQYB11253", "model76", null,
                "BOUND", 1L, Instant.now(), null, true);
    }

    // ---------- token 签发（免鉴权入口） ----------

    @Test
    void tokenIssueReturnsEnvelopeWithTokenAndReceipts() throws Exception {
        when(tradeInternalClient.deviceBySn("sn-abc")).thenReturn(Optional.of(boundDevice()));

        mockMvc.perform(post("/jiangyi/api/token/openDoorDeviceStatus")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceSn\":\"sn-abc\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(200))
                .andExpect(jsonPath("$.data.token").isNotEmpty())
                .andExpect(jsonPath("$.data.identifier").value("CQYB11253"));

        // 回执透传：签发后必须通知 trade 记 token_issued_at（方案 §3）
        verify(tradeInternalClient).tokenIssued("D1");
    }

    @Test
    void tokenIssueRejectsUnknownSnAs404() throws Exception {
        when(tradeInternalClient.deviceBySn("sn-ghost")).thenReturn(Optional.empty());
        mockMvc.perform(post("/jiangyi/api/token/openDoorDeviceStatus")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceSn\":\"sn-ghost\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void tokenIssueRejectsUnboundDeviceAs403() throws Exception {
        JiangyiDeviceView unbound = new JiangyiDeviceView("D1", "sn-abc", "CQYB11253", null, null,
                "UNBOUND", 0L, null, null, false);
        when(tradeInternalClient.deviceBySn("sn-abc")).thenReturn(Optional.of(unbound));
        mockMvc.perform(post("/jiangyi/api/token/openDoorDeviceStatus")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceSn\":\"sn-abc\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    void tokenIssueRejectsUnactivatedDeviceAs403AndAlerts() throws Exception {
        // 审计 A1/P0-3 激活制：BOUND 但未激活（auth_enabled=false）→ 拒发 + HIGH 告警
        JiangyiDeviceView cold = new JiangyiDeviceView("D2", "sn-cold", "CQYB20001", null, null,
                "BOUND", 0L, null, null, false);
        when(tradeInternalClient.deviceBySn("sn-cold")).thenReturn(Optional.of(cold));

        mockMvc.perform(post("/jiangyi/api/token/openDoorDeviceStatus")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceSn\":\"sn-cold\"}"))
                .andExpect(status().isForbidden());

        verify(tradeInternalClient).postOpsAlert(
                org.mockito.ArgumentMatchers.eq("JIANGYI_TOKEN_UNACTIVATED"),
                org.mockito.ArgumentMatchers.eq("D2"), anyString());
    }

    @Test
    void tokenIssueBurstTriggersAlertAndRejectsThirdIssue() throws Exception {
        // 令牌限频：10 分钟窗口第 3 次签发告警并 429，前两次正常发放。
        // 设备行 SN 必须与请求一致（绑定一致性校验），不能复用 boundDevice() 的 SN。
        when(tradeInternalClient.deviceBySn("sn-burst")).thenReturn(Optional.of(
                new JiangyiDeviceView("D1", "sn-burst", "identifier-burst", "model76", null,
                        "BOUND", 1L, Instant.now(), null, true)));
        when(redis.execute(any(RedisScript.class), anyList(), any(Object[].class)))
                .thenReturn(List.of(1L, 1L, 0L, 1L, -1L),
                        List.of(1L, 1L, 0L, 2L, -1L),
                        List.of(0L, 1L, 0L, 3L, -1L));

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/jiangyi/api/token/openDoorDeviceStatus")
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"deviceSn\":\"sn-burst\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value(200));
        }
        mockMvc.perform(post("/jiangyi/api/token/openDoorDeviceStatus")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"deviceSn\":\"sn-burst\"}"))
                .andExpect(status().isTooManyRequests());
        verify(tradeInternalClient).postOpsAlert(
                org.mockito.ArgumentMatchers.eq("JIANGYI_TOKEN_ISSUE_BURST"),
                org.mockito.ArgumentMatchers.eq("D1"), anyString());
    }

    // ---------- 设备面 401 负向 ----------

    @Test
    void reportWithoutTokenIs401() throws Exception {
        mockMvc.perform(post("/jiangyi/api/device/uploadLockState")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"S1\",\"lockStatus\":\"success\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void reportWithRawTokenWithoutBearerPrefixIsAccepted() throws Exception {
        // 2026-10-19 真机实证（CQYB10720）：将邑设备按文档 V16 §4.2.4 把裸 token 原样放进
        // Authorization 头（"商户服务器返回的token"，无 Bearer 前缀），必须放行
        String token = deviceTokenService.issue(boundDevice());
        when(tradeInternalClient.device("D1")).thenReturn(Optional.of(boundDevice()));
        mockMvc.perform(post("/jiangyi/api/device/uploadLockState")
                        .header("Authorization", token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"S1\",\"lockStatus\":\"success\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(200));
    }

    @Test
    void reportWithForgedTokenIs401() throws Exception {
        // 用不同密钥签发 = 伪造
        String forged = Jwts.builder().subject("D1").compact();
        mockMvc.perform(post("/jiangyi/api/device/uploadLockState")
                        .header("Authorization", "Bearer " + forged)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"S1\",\"lockStatus\":\"success\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void reportForUnknownDeviceIs401() throws Exception {
        String token = deviceTokenService.issue(boundDevice());
        when(tradeInternalClient.device("D1")).thenReturn(Optional.empty());
        mockMvc.perform(post("/jiangyi/api/device/uploadLockState")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"S1\",\"lockStatus\":\"success\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void reportWithRevokedTokenIs401() throws Exception {
        // claims.ver=0 < 表 ver=1 → 已吊销（方案 §3 吊销语义）
        JiangyiDeviceView revoked = new JiangyiDeviceView("D1", "sn-abc", "CQYB11253", null, null,
                "BOUND", 2L, Instant.now(), null, true);
        String token = deviceTokenService.issue(boundDevice());
        when(tradeInternalClient.device("D1")).thenReturn(Optional.of(revoked));
        mockMvc.perform(post("/jiangyi/api/device/uploadLockState")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"S1\",\"lockStatus\":\"success\"}"))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void reportWithRetiredDeviceIs401() throws Exception {
        String token = deviceTokenService.issue(boundDevice());
        JiangyiDeviceView retired = new JiangyiDeviceView("D1", "sn-abc", "CQYB11253", null, null,
                "RETIRED", 1L, Instant.now(), null, true);
        when(tradeInternalClient.device("D1")).thenReturn(Optional.of(retired));
        mockMvc.perform(post("/jiangyi/api/device/uploadLockState")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"S1\",\"lockStatus\":\"success\"}"))
                .andExpect(status().isUnauthorized());
    }

    // ---------- 鉴权通过后的透传 ----------

    @Test
    void lockFailIsForwardedToTradeOpenFailed() throws Exception {
        String token = deviceTokenService.issue(boundDevice());
        when(tradeInternalClient.device("D1")).thenReturn(Optional.of(boundDevice()));

        mockMvc.perform(post("/jiangyi/api/device/uploadLockState")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"S1\",\"lockStatus\":\"fail\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(200));

        // 透传：开锁失败必须通知 trade open-failed（markOpenDoorFailed 幂等侧）
        verify(tradeInternalClient).postOpenFailed(
                org.mockito.ArgumentMatchers.eq("S1"), anyString(),
                org.mockito.ArgumentMatchers.eq("D1"),
                org.mockito.ArgumentMatchers.eq(false));
    }

    @Test
    void pullFailIsForwardedWithExplicitPullFailedFlag() throws Exception {
        String token = deviceTokenService.issue(boundDevice());
        when(tradeInternalClient.device("D1")).thenReturn(Optional.of(boundDevice()));

        mockMvc.perform(post("/jiangyi/api/device/uploadDoorState")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":\"S1\",\"doorStatus\":\"fail\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(200));

        verify(tradeInternalClient).postOpenFailed(
                org.mockito.ArgumentMatchers.eq("S1"), anyString(),
                org.mockito.ArgumentMatchers.eq("D1"),
                org.mockito.ArgumentMatchers.eq(true));
    }

    @Test
    void doubleDoorErrorWithoutOrderNoFailsRecentUnlockOnlySession() throws Exception {
        String token = deviceTokenService.issue(boundDevice());
        when(tradeInternalClient.device("D1")).thenReturn(Optional.of(boundDevice()));
        when(commandTracker.recentOpen("D1", 15_000L))
                .thenReturn(Optional.of(new CommandTracker.RecentOpen("S1", Instant.now().toEpochMilli())));

        mockMvc.perform(post("/jiangyi/api/order/openDoubleDoorError")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":null,\"doorPosition\":\"D\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(200));

        verify(tradeInternalClient).postOpenFailed(
                org.mockito.ArgumentMatchers.eq("S1"), anyString(),
                org.mockito.ArgumentMatchers.eq("D1"),
                org.mockito.ArgumentMatchers.eq(true));
        verify(commandTracker).evict(CommandTracker.Kind.OPEN, "S1", "D1");
    }

    @Test
    void doubleDoorErrorCallbackFailure_marksExplicitPullFailureForWatchdog() throws Exception {
        String token = deviceTokenService.issue(boundDevice());
        when(tradeInternalClient.device("D1")).thenReturn(Optional.of(boundDevice()));
        when(commandTracker.recentOpen("D1", 15_000L))
                .thenReturn(Optional.of(new CommandTracker.RecentOpen("S1", Instant.now().toEpochMilli())));
        org.mockito.Mockito.doThrow(new IllegalStateException("trade down"))
                .when(tradeInternalClient).postOpenFailed(
                        org.mockito.ArgumentMatchers.eq("S1"), anyString(),
                        org.mockito.ArgumentMatchers.eq("D1"),
                        org.mockito.ArgumentMatchers.eq(true));

        mockMvc.perform(post("/jiangyi/api/order/openDoubleDoorError")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":null,\"doorPosition\":\"D\"}"))
                .andExpect(status().isOk());

        verify(commandTracker).markPullFailed(CommandTracker.Kind.OPEN, "S1", "D1");
        verify(commandTracker, org.mockito.Mockito.never())
                .evict(CommandTracker.Kind.OPEN, "S1", "D1");
    }

    @Test
    void doubleDoorErrorWithoutRecentOpenIsAuditOnly() throws Exception {
        String token = deviceTokenService.issue(boundDevice());
        when(tradeInternalClient.device("D1")).thenReturn(Optional.of(boundDevice()));
        when(commandTracker.recentOpen("D1", 15_000L)).thenReturn(Optional.empty());

        mockMvc.perform(post("/jiangyi/api/order/openDoubleDoorError")
                        .header("Authorization", "Bearer " + token)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orderNo\":null,\"doorPosition\":\"D\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value(200));

        verify(tradeInternalClient, org.mockito.Mockito.never()).postOpenFailed(
                anyString(), anyString(), anyString(), org.mockito.ArgumentMatchers.anyBoolean());
    }

    @Test
    void idempotentDoubleLockReportStill200() throws Exception {
        // 同一 token 连续两次上报（模拟设备重发）：第二次鉴权仍通过（token 未吊销）
        String token = deviceTokenService.issue(boundDevice());
        when(tradeInternalClient.device("D1")).thenReturn(Optional.of(boundDevice()));

        for (int i = 0; i < 2; i++) {
            mockMvc.perform(post("/jiangyi/api/device/uploadLockState")
                            .header("Authorization", "Bearer " + token)
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"orderNo\":\"S1\",\"lockStatus\":\"success\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.status").value(200));
        }
        assertFalse(token.isBlank());
    }
}
