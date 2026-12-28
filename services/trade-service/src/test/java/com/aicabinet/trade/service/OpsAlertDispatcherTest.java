package com.aicabinet.trade.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class OpsAlertDispatcherTest {

    /** 同时带 code 与 errcode=0，使飞书 / 钉钉两类返回体都被判为「已接受」。 */
    private static final String ACCEPTED_BODY = "{\"code\":0,\"errcode\":0,\"msg\":\"success\"}";

    /**
     * 独立期望值：**故意不复用生产常量**。
     *
     * <p>若断言写成 {@code times(OpsAlertDispatcher.MAX_ATTEMPTS)}，把常量调成 1（= 变相取消重试）
     * 时用例照样全绿 —— 判据恒真。这里独立写死一个数字，常量一改必然红。</p>
     */
    private static final int EXPECTED_ATTEMPTS = 3;

    @Mock private SystemConfigService systemConfigService;

    private OpsAlertDispatcher dispatcher;

    @BeforeEach
    void setUp() {
        dispatcher = spy(new OpsAlertDispatcher(systemConfigService, RestClient.builder(), org.mockito.Mockito.mock(SmtpAlertMailer.class)));
        doReturn(ACCEPTED_BODY).when(dispatcher).postJson(anyString(), any());
    }

    @Test
    void sendAfterCommit_waitsForCommitAndIsolatesCallbackFailure() {
        TransactionSynchronizationManager.initSynchronization();
        TransactionSynchronizationManager.setActualTransactionActive(true);
        try {
            doThrow(new IllegalStateException("webhook down")).when(dispatcher)
                    .send("TEST", "标题", "正文", Map.of());

            dispatcher.sendAfterCommit("TEST", "标题", "正文");

            verify(dispatcher, times(0)).send("TEST", "标题", "正文", Map.of());
            org.junit.jupiter.api.Assertions.assertDoesNotThrow(() ->
                    TransactionSynchronizationManager.getSynchronizations()
                            .forEach(TransactionSynchronization::afterCommit));
            verify(dispatcher).send("TEST", "标题", "正文", Map.of());
        } finally {
            TransactionSynchronizationManager.setActualTransactionActive(false);
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void send_shouldPostDingTalkPayloadToDingTalkChannel() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_DINGTALK_WEBHOOK, ""))
                .thenReturn("https://oapi.dingtalk.com/robot/send?access_token=abc");

        dispatcher.send("DISPUTE_SLA_REMINDER", "标题", "正文", null);

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(dispatcher).postJson(eq("https://oapi.dingtalk.com/robot/send?access_token=abc"), payload.capture());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) payload.getValue();
        assertEquals("text", body.get("msgtype"));
        @SuppressWarnings("unchecked")
        Map<String, Object> text = (Map<String, Object>) body.get("text");
        assertEquals("标题\n正文", text.get("content"));
    }

    @Test
    void send_shouldPostWeComPayloadToWeComChannel() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_WECOM_WEBHOOK, ""))
                .thenReturn("https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=abc");

        dispatcher.send("DEVICE_OFFLINE", "设备离线", "CAB-001 已离线", Map.of("deviceId", "CAB-001"));

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(dispatcher).postJson(eq("https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=abc"), payload.capture());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) payload.getValue();
        assertEquals("text", body.get("msgtype"));
    }

    @Test
    void send_shouldPostGenericPayloadToGenericWebhook() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_WEBHOOK, ""))
                .thenReturn("https://ops.example.com/alert");

        dispatcher.send("DISPUTE_SLA_OVERDUE", "超时", "工单 1 超时",
                Map.of("ticketId", 1L, "sessionId", "S1"));

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(dispatcher).postJson(eq("https://ops.example.com/alert"), payload.capture());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) payload.getValue();
        assertEquals("DISPUTE_SLA_OVERDUE", body.get("type"));
        assertEquals("超时", body.get("title"));
        assertEquals(1L, body.get("ticketId"));
        assertEquals("S1", body.get("sessionId"));
    }

    @Test
    void send_shouldAlsoPostToLegacyExtraUrl() {
        dispatcher.send("DISPUTE_SLA_REMINDER", "提醒", "工单 2 即将到期",
                Map.of("ticketId", 2L), "https://legacy.example.com/sla");

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(dispatcher).postJson(eq("https://legacy.example.com/sla"), payload.capture());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) payload.getValue();
        assertEquals("DISPUTE_SLA_REMINDER", body.get("type"));
    }

    @Test
    void send_shouldSkipWhenNoChannelConfigured() {
        dispatcher.send("TEST", "标题", "正文", null);

        verify(dispatcher, times(0)).postJson(anyString(), any());
    }

    @Test
    void payloads_shouldMatchRobotMessageContract() {
        Map<String, Object> body = OpsAlertDispatcher.dingTalkPayload("test");
        assertEquals("text", body.get("msgtype"));
        @SuppressWarnings("unchecked")
        Map<String, Object> text = (Map<String, Object>) body.get("text");
        assertEquals("test", text.get("content"));
        assertEquals(body, OpsAlertDispatcher.weComPayload("test"));
        Map<String, Object> generic = OpsAlertDispatcher.genericPayload("T", "标题", "正文", Map.of("k", "v"));
        assertEquals("T", generic.get("type"));
        assertEquals("v", generic.get("k"));
        assertTrue(generic.containsKey("message"));
        assertFalse(generic.containsKey("msgtype"));
    }

    // ---------- 飞书渠道 ----------

    @Test
    void send_shouldPostFeishuPayloadToFeishuChannel() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("https://open.feishu.cn/open-apis/bot/v2/hook/abc");

        dispatcher.send("DEVICE_OFFLINE", "设备离线", "CAB-001 已离线");

        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(dispatcher).postJson(eq("https://open.feishu.cn/open-apis/bot/v2/hook/abc"),
                payload.capture());
        @SuppressWarnings("unchecked")
        Map<String, Object> body = (Map<String, Object>) payload.getValue();
        assertEquals("text", body.get("msg_type"));
        @SuppressWarnings("unchecked")
        Map<String, Object> content = (Map<String, Object>) body.get("content");
        assertEquals("设备离线\nCAB-001 已离线", content.get("text"));
    }

    /** 飞书用下划线 msg_type；照搬钉钉的 msgtype 会被飞书以 9499 Bad Request 拒收。 */
    @Test
    void feishuPayload_shouldUseUnderscoreMsgTypeAndNotDingTalkShape() {
        Map<String, Object> body = OpsAlertDispatcher.feishuPayload("测试", null);

        assertTrue(body.containsKey("msg_type"));
        assertFalse(body.containsKey("msgtype"));
        assertFalse(body.containsKey("text"));  // 钉钉是顶层 text 节点，飞书是 msg_type+content
        assertEquals("text", body.get("msg_type"));
        assertFalse(body.containsKey("timestamp"));
        assertFalse(body.containsKey("sign"));
    }

    /** 独立预言机：飞书官方文档样例（secret=demo, timestamp=1599360473）的签名值。 */
    @Test
    void feishuSign_shouldMatchOfficialSampleVector() {
        assertEquals("l1N0gAcBjdwBvGm1xMjOF0XSyaLRpR7tuO5dHfhAYc8=",
                OpsAlertDispatcher.feishuSign("demo", 1599360473L));
    }

    @Test
    void feishuPayload_shouldAttachSignWhenSecretConfigured() {
        Map<String, Object> body = OpsAlertDispatcher.feishuPayload("测试", "s3cr3t");

        String timestamp = (String) body.get("timestamp");
        assertNotNull(timestamp);
        assertEquals(OpsAlertDispatcher.feishuSign("s3cr3t", Long.parseLong(timestamp)),
                body.get("sign"));
        assertEquals("text", body.get("msg_type"));
    }

    // ---------- 返回体业务码判定 ----------

    @Test
    void trySend_shouldReturnFalseWhenFeishuRejectsWithBusinessCode() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("https://open.feishu.cn/open-apis/bot/v2/hook/abc");
        doReturn("{\"code\":19024,\"msg\":\"Key Words Not Found\"}")
                .when(dispatcher).postJson(anyString(), any());

        assertFalse(dispatcher.trySend("DEVICE_OFFLINE", "标题", "正文", Map.of()));
    }

    @Test
    void trySend_shouldReturnTrueWhenFeishuAccepts() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("https://open.feishu.cn/open-apis/bot/v2/hook/abc");

        assertTrue(dispatcher.trySend("DEVICE_OFFLINE", "标题", "正文", Map.of()));
    }

    @Test
    void trySend_shouldReturnFalseWhenDingTalkRejectsWithErrcode() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_DINGTALK_WEBHOOK, ""))
                .thenReturn("https://oapi.dingtalk.com/robot/send?access_token=abc");
        doReturn("{\"errcode\":310000,\"errmsg\":\"keywords not in content\"}")
                .when(dispatcher).postJson(anyString(), any());

        assertFalse(dispatcher.trySend("DEVICE_OFFLINE", "标题", "正文", Map.of()));
    }

    /** 反向守卫：无法核验的返回体不得被误判为失败（假红与假绿同害）。 */
    @Test
    void deliveryError_shouldNotFlagUnverifiableBodies() {
        assertNull(OpsAlertDispatcher.deliveryError("FEISHU", null));
        assertNull(OpsAlertDispatcher.deliveryError("FEISHU", ""));
        assertNull(OpsAlertDispatcher.deliveryError("FEISHU", "   "));
        assertNull(OpsAlertDispatcher.deliveryError("FEISHU", "OK"));
        assertNull(OpsAlertDispatcher.deliveryError("FEISHU", "{\"foo\":1}"));
        assertNull(OpsAlertDispatcher.deliveryError("FEISHU", "{}"));
        assertNull(OpsAlertDispatcher.deliveryError("FEISHU", "{\"code\":\"19024\"}"));
        assertNull(OpsAlertDispatcher.deliveryError("FEISHU", "{\"StatusCode\":0,\"code\":0}"));
        assertNull(OpsAlertDispatcher.deliveryError("DINGTALK", "{\"code\":19024}"));
    }

    /** 通用 Webhook 无返回体契约，即使带 errcode 也不得判失败。 */
    @Test
    void deliveryError_shouldNotInspectGenericWebhookBody() {
        assertNull(OpsAlertDispatcher.deliveryError("WEBHOOK", "{\"errcode\":123}"));
    }

    @Test
    void deliveryError_shouldReportPositiveRejectionWithDetail() {
        assertEquals("code=19024 Key Words Not Found",
                OpsAlertDispatcher.deliveryError("FEISHU",
                        "{\"code\":19024,\"msg\":\"Key Words Not Found\"}"));
        assertEquals("errcode=310000 keywords not in content",
                OpsAlertDispatcher.deliveryError("WECOM",
                        "{\"errcode\":310000,\"errmsg\":\"keywords not in content\"}"));
    }

    /** send() 维持「不影响主流程」语义：渠道被拒也不抛异常。 */
    @Test
    void send_shouldNotThrowWhenChannelRejects() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("https://open.feishu.cn/open-apis/bot/v2/hook/abc");
        doReturn("{\"code\":9499,\"msg\":\"Bad Request\"}")
                .when(dispatcher).postJson(anyString(), any());

        dispatcher.send("DEVICE_OFFLINE", "标题", "正文");
    }

    // ---------- 运营台「测试发送」 ----------

    @Test
    void probeChannels_shouldReportRejectionWithPlatformDetail() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("https://open.feishu.cn/open-apis/bot/v2/hook/abc");
        doReturn("{\"code\":19024,\"msg\":\"Key Words Not Found\"}")
                .when(dispatcher).postJson(anyString(), any());

        List<OpsAlertDispatcher.ChannelProbe> probes =
                dispatcher.probeChannels("ALERT_CHANNEL_TEST", "标题", "正文");

        assertEquals(1, probes.size());  // 只有飞书配了 URL，其余渠道不出现
        assertEquals("FEISHU", probes.get(0).channel());
        assertFalse(probes.get(0).delivered());
        assertEquals("code=19024 Key Words Not Found", probes.get(0).detail());
    }

    @Test
    void probeChannels_shouldReportDeliveredOnSuccess() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("https://open.feishu.cn/open-apis/bot/v2/hook/abc");

        List<OpsAlertDispatcher.ChannelProbe> probes =
                dispatcher.probeChannels("ALERT_CHANNEL_TEST", "标题", "正文");

        assertEquals(1, probes.size());
        assertTrue(probes.get(0).delivered());
        assertNull(probes.get(0).detail());
    }

    @Test
    void probeChannels_shouldSkipUnconfiguredChannels() {
        assertTrue(dispatcher.probeChannels("ALERT_CHANNEL_TEST", "标题", "正文").isEmpty());
    }

    @Test
    void probeChannels_shouldIncludeEmailChannelWhenEnabled() {
        when(systemConfigService.getBoolean(SystemConfigService.OPS_ALERT_EMAIL_ENABLED, false)).thenReturn(true);
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_ENABLED, "false"))
                .thenReturn("true");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_SMTP_HOST, ""))
                .thenReturn("smtp.qiye.aliyun.com");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_SMTP_PORT, "465"))
                .thenReturn("465");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_USERNAME, ""))
                .thenReturn("ops@example.com");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_PASSWORD, ""))
                .thenReturn("secret");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_TO, ""))
                .thenReturn("ops@example.com");

        List<OpsAlertDispatcher.ChannelProbe> probes =
                dispatcher.probeChannels("ALERT_CHANNEL_TEST", "标题", "正文");

        assertEquals(1, probes.size());
        assertEquals("EMAIL", probes.get(0).channel());
        assertTrue(probes.get(0).delivered());
        assertNull(probes.get(0).detail());
    }

    /** 试发遇到异常也要返回值：否则页面只看到 500，拿不到「是哪个渠道、为什么」。 */
    @Test
    void probeChannels_shouldReportFailureInsteadOfThrowing() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("https://open.feishu.cn/open-apis/bot/v2/hook/abc");
        doThrow(new IllegalStateException("connection refused"))
                .when(dispatcher).postJson(anyString(), any());

        List<OpsAlertDispatcher.ChannelProbe> probes =
                dispatcher.probeChannels("ALERT_CHANNEL_TEST", "标题", "正文");

        assertEquals(1, probes.size());
        assertFalse(probes.get(0).delivered());
        assertEquals("connection refused", probes.get(0).detail());
    }

    // ---------- 投递重试 ----------

    /**
     * 🔴 守卫：重试深度是**产品决策**而非实现细节。
     *
     * <p>把 {@code MAX_ATTEMPTS} 调成 1 等于悄悄取消重试（本文件全部行为用例都会因判据脱离实际
     * 而失去意义），所以这里用独立期望值钉住它，改动必须显式面对这条红。</p>
     */
    @Test
    void maxAttemptsGuard_shouldStayAtExpectedDepth() {
        assertEquals(
                EXPECTED_ATTEMPTS,
                OpsAlertDispatcher.MAX_ATTEMPTS,
                "单渠道重试深度被改动：若确属有意，请同步更新 EXPECTED_ATTEMPTS 并复核重试预算");
    }

    /** 瞬时传输故障应重试；重试后成功即视为送达。 */
    @Test
    void trySend_shouldRetryTransientTransportErrorThenSucceed() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("https://open.feishu.cn/open-apis/bot/v2/hook/abc");
        doThrow(new ResourceAccessException("connection reset"))
                .doReturn(ACCEPTED_BODY)
                .when(dispatcher).postJson(anyString(), any());

        assertTrue(dispatcher.trySend("DEVICE_OFFLINE", "标题", "正文", Map.of()));
        verify(dispatcher, times(2)).postJson(anyString(), any());
    }

    /** 重试必须有界：持续失败时尝试次数恰为 MAX_ATTEMPTS，不能变成打爆对方。 */
    @Test
    void trySend_shouldStopAfterMaxAttemptsWhenTransportKeepsFailing() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("https://open.feishu.cn/open-apis/bot/v2/hook/abc");
        doThrow(new ResourceAccessException("connection refused"))
                .when(dispatcher).postJson(anyString(), any());

        assertFalse(dispatcher.trySend("DEVICE_OFFLINE", "标题", "正文", Map.of()));
        verify(dispatcher, times(EXPECTED_ATTEMPTS)).postJson(anyString(), any());
    }

    /**
     * 🔴 反向守卫：业务码拒绝**不得**触发重试。
     *
     * <p>这类失败是配置问题（关键词 / 签名 / IP 白名单），重试不会自愈；
     * 若被重试，就把一次配置错误放大成 N 次无用请求。</p>
     */
    @Test
    void trySend_shouldNotRetryPlatformBusinessRejection() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("https://open.feishu.cn/open-apis/bot/v2/hook/abc");
        doReturn("{\"code\":19024,\"msg\":\"Key Words Not Found\"}")
                .when(dispatcher).postJson(anyString(), any());

        assertFalse(dispatcher.trySend("DEVICE_OFFLINE", "标题", "正文", Map.of()));
        verify(dispatcher, times(1)).postJson(anyString(), any());
    }

    /** 4xx 确定性失败（地址写错 / 鉴权失败）不重试。 */
    @Test
    void trySend_shouldNotRetryDeterministicClientError() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("https://open.feishu.cn/open-apis/bot/v2/hook/abc");
        doThrow(new HttpClientErrorException(HttpStatus.NOT_FOUND))
                .when(dispatcher).postJson(anyString(), any());

        assertFalse(dispatcher.trySend("DEVICE_OFFLINE", "标题", "正文", Map.of()));
        verify(dispatcher, times(1)).postJson(anyString(), any());
    }

    /** 5xx 属服务端瞬时故障，应重试到上限。 */
    @Test
    void trySend_shouldRetryServerError() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("https://open.feishu.cn/open-apis/bot/v2/hook/abc");
        doThrow(new HttpServerErrorException(HttpStatus.INTERNAL_SERVER_ERROR))
                .when(dispatcher).postJson(anyString(), any());

        assertFalse(dispatcher.trySend("DEVICE_OFFLINE", "标题", "正文", Map.of()));
        verify(dispatcher, times(EXPECTED_ATTEMPTS)).postJson(anyString(), any());
    }

    /** 分类真值表：瞬时 vs 确定性，逐条钉死（含 429 可重试、其余 4xx 不可重试）。 */
    @Test
    void isRetryable_shouldClassifyTransientFailuresOnly() {
        assertTrue(OpsAlertDispatcher.isRetryable(new ResourceAccessException("timeout")));
        assertTrue(OpsAlertDispatcher.isRetryable(
                new HttpServerErrorException(HttpStatus.BAD_GATEWAY)));
        assertTrue(OpsAlertDispatcher.isRetryable(
                new HttpClientErrorException(HttpStatus.TOO_MANY_REQUESTS)));

        assertFalse(OpsAlertDispatcher.isRetryable(
                new HttpClientErrorException(HttpStatus.NOT_FOUND)));
        assertFalse(OpsAlertDispatcher.isRetryable(
                new HttpClientErrorException(HttpStatus.UNAUTHORIZED)));
        assertFalse(OpsAlertDispatcher.isRetryable(new IllegalStateException("boom")));
    }

    /** send() 维持「不影响主流程」：即便走完重试也绝不抛异常。 */
    @Test
    void send_shouldRetryTransportErrorWithoutThrowing() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("https://open.feishu.cn/open-apis/bot/v2/hook/abc");
        doThrow(new ResourceAccessException("connection reset"))
                .when(dispatcher).postJson(anyString(), any());

        dispatcher.send("DEVICE_OFFLINE", "标题", "正文");

        verify(dispatcher, times(EXPECTED_ATTEMPTS)).postJson(anyString(), any());
    }

    /** 运营台试发同样享受重试：一次抖动不该让运营看到「渠道坏了」。 */
    @Test
    void probeChannels_shouldRetryTransientErrorThenReportDelivered() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("https://open.feishu.cn/open-apis/bot/v2/hook/abc");
        doThrow(new ResourceAccessException("connection reset"))
                .doReturn(ACCEPTED_BODY)
                .when(dispatcher).postJson(anyString(), any());

        List<OpsAlertDispatcher.ChannelProbe> probes =
                dispatcher.probeChannels("ALERT_CHANNEL_TEST", "标题", "正文");

        assertEquals(1, probes.size());
        assertTrue(probes.get(0).delivered());
        assertNull(probes.get(0).detail());
    }

    // ---------- 邮件正文人类可读性（2026-11-19） ----------

    /**
     * 邮件标题不得带机器告警码（SCHEDULED_TASK_STALE 之类），附加数据必须中文逐行渲染，
     * 不能把 {@code Map.toString()} 的 {@code {count=2, staleTasks=[...]}} 直接给运营看。
     */
    @Test
    void email_shouldUseChineseTitleAndRenderExtraReadably() {
        SmtpAlertMailer mailer = org.mockito.Mockito.mock(SmtpAlertMailer.class);
        OpsAlertDispatcher d = new OpsAlertDispatcher(
                systemConfigService, RestClient.builder(), mailer);
        when(systemConfigService.getBoolean(SystemConfigService.OPS_ALERT_EMAIL_ENABLED, false)).thenReturn(true);
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_ENABLED, "false"))
                .thenReturn("true");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_SMTP_HOST, ""))
                .thenReturn("smtp.example.com");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_SMTP_PORT, "465"))
                .thenReturn("465");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_USERNAME, ""))
                .thenReturn("ops@example.com");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_PASSWORD, ""))
                .thenReturn("secret");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_TO, ""))
                .thenReturn("ops@example.com");

        d.send("SCHEDULED_TASK_STALE", "定时任务未按时执行", "正文",
                Map.of("count", 2, "staleTasks", List.of("auto-replenish-task", "sms-delivery-probe")));

        ArgumentCaptor<String> subject = ArgumentCaptor.forClass(String.class);
        ArgumentCaptor<String> body = ArgumentCaptor.forClass(String.class);
        verify(mailer).send(anyString(), org.mockito.ArgumentMatchers.anyInt(),
                anyString(), anyString(), any(), subject.capture(), body.capture());
        assertEquals("【AI柜运营告警】定时任务未按时执行", subject.getValue());
        assertFalse(subject.getValue().contains("SCHEDULED_TASK_STALE"));
        assertTrue(body.getValue().contains("补充信息："));
        assertTrue(body.getValue().contains("数量：2"));
        assertTrue(body.getValue().contains("超期任务：auto-replenish-task、sms-delivery-probe"));
        assertFalse(body.getValue().contains("{count="));
    }

    @Test
    void trySend_emailEnabledButIncomplete_shouldReturnFalseNotUnconfiguredSuccess() {
        when(systemConfigService.getBoolean(SystemConfigService.OPS_ALERT_EMAIL_ENABLED, false)).thenReturn(true);
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_ENABLED, "false"))
                .thenReturn("true");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_SMTP_HOST, ""))
                .thenReturn("");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_SMTP_PORT, "465"))
                .thenReturn("465");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_USERNAME, ""))
                .thenReturn("");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_PASSWORD, ""))
                .thenReturn("");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_TO, ""))
                .thenReturn("");

        assertFalse(dispatcher.trySend("DEVICE_OFFLINE", "标题", "正文", Map.of()));
        List<OpsAlertDispatcher.ChannelProbe> probes =
                dispatcher.probeChannels("ALERT_CHANNEL_TEST", "标题", "正文");
        assertEquals(1, probes.size());
        assertFalse(probes.get(0).delivered());
        assertTrue(probes.get(0).detail().contains("配置不完整"));
    }

    @Test
    void channelStatus_invalidWebhookAndBadEmailPort_notReady() {
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_FEISHU_WEBHOOK, ""))
                .thenReturn("not-a-url");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_ENABLED, "false"))
                .thenReturn("true");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_SMTP_HOST, ""))
                .thenReturn("smtp.example.com");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_SMTP_PORT, "465"))
                .thenReturn("99999");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_USERNAME, ""))
                .thenReturn("ops@example.com");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_PASSWORD, ""))
                .thenReturn("secret");
        when(systemConfigService.getValue(SystemConfigService.OPS_ALERT_EMAIL_TO, ""))
                .thenReturn("ops@example.com");

        OpsAlertDispatcher.ChannelStatus status = dispatcher.channelStatus();
        assertFalse(status.anyConfigured());
        assertTrue(status.missing().contains("FEISHU"));
        assertTrue(status.missing().contains("EMAIL"));
    }

}
