package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.NotificationDispatchOutbox;
import com.aicabinet.trade.mapper.NotificationDispatchOutboxMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * DEAD 通知兜底（2026-12-14）：重试到上限的通知此前只 {@code log.error} 一行就沉底。
 *
 * <p>生产实证：outbox id=25、userId=20、`unpaid_order_dunning`、¥3，9 次重试后 DEAD，
 * 原因「用户无手机号，短信渠道不可达」。整笔欠款催收静默失败、无人知晓；且支付宝新号
 * 常无手机号 ⇒ 机制上会复现。本类钉住「DEAD 必须变成运营可见的待办」。
 */
@ExtendWith(MockitoExtension.class)
class NotificationDispatchOutboxDeadAlertTest {

    private static final String TASK_KEY = "notification-outbox-retry";

    @Mock private NotificationDispatchOutboxService outboxService;
    @Mock private ScheduledTaskService taskService;
    @Mock private NotificationDispatchOutboxMapper outboxRepository;
    @Mock private OpsExceptionService opsExceptionService;

    private NotificationDispatchOutboxScheduler scheduler;

    @BeforeEach
    void setUp() {
        scheduler = new NotificationDispatchOutboxScheduler(outboxService, taskService,
                outboxRepository, new ObjectMapper(), opsExceptionService);
    }

    private static NotificationDispatchOutbox deadRow(long id, Long userId, String templateCode,
                                                      String bizType, String bizId) {
        NotificationDispatchOutbox row = new NotificationDispatchOutbox();
        row.setId(id);
        row.setStatus("DEAD");
        row.setRetryCount(9);
        row.setLastError("用户无手机号，短信渠道不可达");
        row.setUpdatedAt(Instant.now());
        row.setPayloadJson(String.format(
                "{\"templateCode\":\"%s\",\"userId\":%s,\"title\":\"待支付订单提醒\","
                        + "\"body\":\"您的订单尚未支付\",\"bizType\":\"%s\",\"bizId\":\"%s\","
                        + "\"audience\":\"CONSUMER\"}",
                templateCode, userId, bizType, bizId));
        return row;
    }

    /** 🔴 主判据：刚转 DEAD 的行必须落成运营待办（按 outbox id 去重、带 userId、HIGH）。 */
    @Test
    @DisplayName("DEAD 行 ⇒ 落 NOTIFICATION_DEAD 运营待办，scope 按 outbox id 去重")
    void deadRow_isReportedAsOpsException() {
        when(taskService.tryBegin(anyString(), anyLong())).thenReturn(true);
        when(outboxService.dispatchDue()).thenReturn(0);
        when(outboxRepository.findUnalertedDead())
                .thenReturn(List.of(deadRow(25L, 20L, "unpaid_order_dunning", "ORDER",
                        "1796702067410215761351")));

        scheduler.retry();

        ArgumentCaptor<OpsExceptionService.ExceptionReport.ExceptionRefs> refs =
                ArgumentCaptor.forClass(OpsExceptionService.ExceptionReport.ExceptionRefs.class);
        verify(opsExceptionService).report(eq("NOTIFICATION_DEAD"), eq("HIGH"), refs.capture(),
                eq("notification-outbox:25"), anyString(), anyString());
        assertTrue(refs.getValue().userId().equals(20L), "userId 必须从 payload 带出，便于运营定位用户");
        // refs 其它外键列必须为空：payload 的 bizId 可能是提现单/争议单，借位会撞真实外键
        assertNull(refs.getValue().orderId(), "不得把 bizId 塞进 orderId（ops_exception 有真实外键）");
        assertNull(refs.getValue().sessionId());
        assertNull(refs.getValue().deviceId());
        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(opsExceptionService).report(anyString(), anyString(), any(), anyString(),
                anyString(), detail.capture());
        assertTrue(detail.getValue().contains("1796702067410215761351"),
                "订单号要进 detail，运营才能定位到具体欠款单");
        // V573：上报成功才 CAS 打标，下一轮不再重复处理
        verify(outboxRepository).markDeadAlerted(25L);
    }

    /** 任务摘要要让看板看得见「转了几条」，否则 DEAD 依然对运营不可见。 */
    @Test
    @DisplayName("DEAD 转办后在调度摘要里体现条数")
    void deadReported_isReflectedInTaskSummary() {
        when(taskService.tryBegin(anyString(), anyLong())).thenReturn(true);
        when(outboxService.dispatchDue()).thenReturn(0);
        when(outboxRepository.findUnalertedDead())
                .thenReturn(List.of(deadRow(25L, 20L, "unpaid_order_dunning", "ORDER", "O-1")));

        scheduler.retry();

        ArgumentCaptor<String> summary = ArgumentCaptor.forClass(String.class);
        verify(taskService).finish(eq(TASK_KEY), eq("SUCCESS"), summary.capture(), anyLong());
        assertTrue(summary.getValue().contains("DEAD 转运营待办 1 条"),
                "摘要实际=" + summary.getValue());
    }

    /** 反向对照：窗口外（无新 DEAD）不得凭空造待办——否则运营会被历史行反复点火。 */
    @Test
    @DisplayName("无新 DEAD ⇒ 不报待办")
    void noNewlyDead_reportsNothing() {
        when(taskService.tryBegin(anyString(), anyLong())).thenReturn(true);
        when(outboxService.dispatchDue()).thenReturn(0);
        when(outboxRepository.findUnalertedDead()).thenReturn(List.of());

        scheduler.retry();

        verify(opsExceptionService, never()).report(anyString(), anyString(), any(), anyString(),
                anyString(), anyString());
    }

    /** payload 损坏时仍要报（通知确实没送到），且不得因解析失败打断整批。 */
    @Test
    @DisplayName("payload 不可解析 ⇒ 仍报待办，userId 为空且不抛错")
    void unparsablePayload_stillReports() {
        when(taskService.tryBegin(anyString(), anyLong())).thenReturn(true);
        when(outboxService.dispatchDue()).thenReturn(0);
        NotificationDispatchOutbox broken = new NotificationDispatchOutbox();
        broken.setId(26L);
        broken.setStatus("DEAD");
        broken.setRetryCount(9);
        broken.setPayloadJson("{not-json");
        when(outboxRepository.findUnalertedDead()).thenReturn(List.of(broken));

        scheduler.retry();

        ArgumentCaptor<OpsExceptionService.ExceptionReport.ExceptionRefs> refs =
                ArgumentCaptor.forClass(OpsExceptionService.ExceptionReport.ExceptionRefs.class);
        verify(opsExceptionService).report(eq("NOTIFICATION_DEAD"), eq("HIGH"), refs.capture(),
                eq("notification-outbox:26"), anyString(), anyString());
        assertNull(refs.getValue().userId());
        verify(taskService).finish(eq(TASK_KEY), eq("SUCCESS"), anyString(), anyLong());
    }

    /** 单条上报失败不得中断整批：第二行仍要报出来（失败隔离）。 */
    @Test
    @DisplayName("单条上报失败不影响其余行")
    void reportFailure_isIsolatedPerRow() {
        when(taskService.tryBegin(anyString(), anyLong())).thenReturn(true);
        when(outboxService.dispatchDue()).thenReturn(0);
        when(outboxRepository.findUnalertedDead())
                .thenReturn(List.of(
                        deadRow(25L, 20L, "unpaid_order_dunning", "ORDER", "O-1"),
                        deadRow(26L, 21L, "refund_success", "REFUND", "O-2")));
        doThrow(new IllegalStateException("db down"))
                .when(opsExceptionService).report(anyString(), anyString(), any(), eq("notification-outbox:25"),
                        anyString(), anyString());

        scheduler.retry();

        verify(opsExceptionService).report(anyString(), anyString(), any(), eq("notification-outbox:26"),
                anyString(), anyString());
        // V573：失败单不打标 ⇒ 下一轮重扫重试（至少一次）；成功单打标
        verify(outboxRepository, never()).markDeadAlerted(25L);
        verify(outboxRepository).markDeadAlerted(26L);
        // R19-B：DEAD 扫报失败必须冒泡记 FAILED（否则死信漏报在任务看板恒绿无人知晓），
        // 但仍继续处理其余行（行级隔离不变）。
        ArgumentCaptor<String> summary = ArgumentCaptor.forClass(String.class);
        verify(taskService).finish(eq(TASK_KEY), eq("FAILED"), summary.capture(), anyLong());
        assertTrue(summary.getValue().contains("DEAD 扫报失败 1 条"), "摘要实际=" + summary.getValue());
    }

    /** V573 + R19-B：打标异常已报出的条数如实计入摘要，同时失败计数冒泡使任务记 FAILED。 */
    @Test
    @DisplayName("打标失败 ⇒ 记已报条数且任务记 FAILED（下轮重报由 OPEN 卡去重）")
    void markAlertedFailure_reportsFailedAndKeepsReportedCount() {
        when(taskService.tryBegin(anyString(), anyLong())).thenReturn(true);
        when(outboxService.dispatchDue()).thenReturn(0);
        when(outboxRepository.findUnalertedDead())
                .thenReturn(List.of(deadRow(25L, 20L, "unpaid_order_dunning", "ORDER", "O-1")));
        doThrow(new IllegalStateException("db down")).when(outboxRepository).markDeadAlerted(25L);

        scheduler.retry();

        verify(opsExceptionService).report(eq("NOTIFICATION_DEAD"), eq("HIGH"), any(),
                eq("notification-outbox:25"), anyString(), anyString());
        ArgumentCaptor<String> summary = ArgumentCaptor.forClass(String.class);
        verify(taskService).finish(eq(TASK_KEY), eq("FAILED"), summary.capture(), anyLong());
        assertTrue(summary.getValue().contains("DEAD 转运营待办 1 条"), "摘要实际=" + summary.getValue());
        assertTrue(summary.getValue().contains("DEAD 扫报失败 1 条"), "摘要实际=" + summary.getValue());
    }

    /** R19-B：扫描查询本身失败记 FAILED 并如实保留已发送条数，但不向外抛异常（不中断调度器）。 */
    @Test
    @DisplayName("DEAD 扫描查询失败 ⇒ 任务记 FAILED 且不向外抛")
    void sweepQueryFailure_marksTaskFailedWithoutThrowing() {
        when(taskService.tryBegin(anyString(), anyLong())).thenReturn(true);
        when(outboxService.dispatchDue()).thenReturn(3);
        when(outboxRepository.findUnalertedDead())
                .thenThrow(new IllegalStateException("connection reset"));

        scheduler.retry();

        verify(opsExceptionService, never()).report(anyString(), anyString(), any(), anyString(),
                anyString(), anyString());
        ArgumentCaptor<String> summary = ArgumentCaptor.forClass(String.class);
        verify(taskService).finish(eq(TASK_KEY), eq("FAILED"), summary.capture(), anyLong());
        assertTrue(summary.getValue().contains("3 条"), "已发送条数仍要如实上报：" + summary.getValue());
        assertTrue(summary.getValue().contains("DEAD 扫报失败"), "摘要实际=" + summary.getValue());
    }

    /** 多副本并发：两轮扫描都会命中同一行，去重交给 OpsExceptionService 的 OPEN 卡（本类只钉调用次数）。 */
    @Test
    @DisplayName("同一行被重复扫描时仍按同一 dedupScope 上报，由异常服务去重")
    void repeatedScan_usesSameDedupScope() {
        when(taskService.tryBegin(anyString(), anyLong())).thenReturn(true);
        when(outboxService.dispatchDue()).thenReturn(0);
        when(outboxRepository.findUnalertedDead())
                .thenReturn(List.of(deadRow(25L, 20L, "unpaid_order_dunning", "ORDER", "O-1")));

        scheduler.retry();
        scheduler.retry();

        verify(opsExceptionService, times(2)).report(anyString(), anyString(), any(),
                eq("notification-outbox:25"), anyString(), anyString());
    }
}
