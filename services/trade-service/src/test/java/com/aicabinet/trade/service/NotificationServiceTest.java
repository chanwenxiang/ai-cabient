package com.aicabinet.trade.service;

import com.aicabinet.common.dto.NotificationDispatchMessage;
import com.aicabinet.trade.domain.NotificationLog;
import com.aicabinet.trade.domain.NotificationTemplate;
import com.aicabinet.trade.mapper.NotificationLogMapper;
import com.aicabinet.trade.mapper.NotificationTemplateMapper;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class NotificationServiceTest {

    @Mock private NotificationTemplateMapper templateRepository;
    @Mock private NotificationLogMapper logRepository;
    @Mock private ConsumerNotifyPrefService notifyPrefService;
    @Mock private NotificationDispatchOutboxService outboxService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private AdminAuditService auditService;

    private NotificationService service() {
        return service(null);
    }

    private NotificationService service(OpsExceptionService opsExceptionService) {
        when(distributedLockService.tryLock(org.mockito.ArgumentMatchers.anyString(),
                org.mockito.ArgumentMatchers.eq(60L), org.mockito.ArgumentMatchers.eq(5L)))
                .thenReturn(true);
        NotificationService svc = new NotificationService(templateRepository, logRepository,
                notifyPrefService, outboxService, distributedLockService, auditService,
                opsExceptionService, null);
        org.springframework.test.util.ReflectionTestUtils.setField(svc, "self", svc);
        return svc;
    }

    private static NotificationTemplate template(String channels, String category) {
        NotificationTemplate t = new NotificationTemplate();
        t.setTemplateCode("order_paid");
        t.setTemplateName("订单支付成功");
        t.setChannel("IN_APP");
        t.setChannels(channels);
        t.setCategory(category);
        t.setTitleTemplate("订单支付成功");
        t.setBodyTemplate("您的订单 {orderId} 已支付 {amount} 元");
        t.setAudience("CONSUMER");
        return t;
    }

    @Test
    void send_shouldPersistInAppOnlyByDefault() {
        NotificationService service = service();
        when(templateRepository.findByCode("order_paid")).thenReturn(Optional.of(template("IN_APP", "ORDER")));
        when(notifyPrefService.isEnabled(100L, "ORDER")).thenReturn(true);

        service.notifyConsumer(100L, "order_paid",
                Map.of("orderId", "O1", "amount", "12"), "ORDER", "O1");

        verify(logRepository).insertIgnore(any(NotificationLog.class));
        verify(outboxService, never()).enqueue(any());
    }

    @Test
    void send_shouldEnqueueAndDispatchExternalImmediatelyWithoutTransaction() {
        NotificationService service = service();
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(Optional.of(template("IN_APP,WECHAT_SUBSCRIBE,SMS", "ORDER")));
        when(notifyPrefService.isEnabled(100L, "ORDER")).thenReturn(true);

        service.notifyConsumer(100L, "order_paid",
                Map.of("orderId", "O1", "amount", "12"), "ORDER", "O1");

        verify(logRepository).insertIgnore(any(NotificationLog.class));
        ArgumentCaptor<NotificationDispatchMessage> captor =
                ArgumentCaptor.forClass(NotificationDispatchMessage.class);
        verify(outboxService).enqueue(captor.capture());
        assertEquals("order_paid", captor.getValue().templateCode());
        assertEquals(100L, captor.getValue().userId());
        verify(outboxService).dispatchByKey(captor.getValue().clientMsgId());
    }

    @Test
    void send_shouldUseDeterministicClientMsgId() {
        NotificationService service = service();
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(Optional.of(template("IN_APP,WECHAT_SUBSCRIBE", "ORDER")));
        when(notifyPrefService.isEnabled(100L, "ORDER")).thenReturn(true);

        service.notifyConsumer(100L, "order_paid",
                Map.of("orderId", "O1", "amount", "12"), "ORDER", "O1");
        service.notifyConsumer(100L, "order_paid",
                Map.of("orderId", "O1", "amount", "12"), "ORDER", "O1");

        ArgumentCaptor<NotificationDispatchMessage> captor =
                ArgumentCaptor.forClass(NotificationDispatchMessage.class);
        verify(outboxService, org.mockito.Mockito.times(2)).enqueue(captor.capture());
        assertEquals(captor.getAllValues().get(0).clientMsgId(), captor.getAllValues().get(1).clientMsgId());
        ArgumentCaptor<NotificationLog> inApp = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository, org.mockito.Mockito.times(2)).insertIgnore(inApp.capture());
        assertEquals("inapp:" + captor.getValue().clientMsgId(), inApp.getValue().getClientMsgId());
        assertEquals(inApp.getAllValues().get(0).getClientMsgId(), inApp.getAllValues().get(1).getClientMsgId());
    }

    @Test
    void send_externalDispatch_waitsForCommit() {
        NotificationService service = service();
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(Optional.of(template("IN_APP,WECHAT_SUBSCRIBE,SMS", "ORDER")));
        when(notifyPrefService.isEnabled(100L, "ORDER")).thenReturn(true);
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.notifyConsumer(100L, "order_paid",
                    Map.of("orderId", "O1", "amount", "12"), "ORDER", "O1");
            ArgumentCaptor<NotificationDispatchMessage> captor =
                    ArgumentCaptor.forClass(NotificationDispatchMessage.class);
            verify(outboxService).enqueue(captor.capture());
            verify(outboxService, never()).dispatchByKey(any());
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(TransactionSynchronization::afterCommit);
            verify(outboxService).dispatchByKey(captor.getValue().clientMsgId());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void send_afterCommitFailure_isIsolatedFromCommittedBusiness() {
        NotificationService service = service();
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(Optional.of(template("IN_APP,WECHAT_SUBSCRIBE", "ORDER")));
        when(notifyPrefService.isEnabled(100L, "ORDER")).thenReturn(true);
        org.mockito.Mockito.doThrow(new IllegalStateException("broker down"))
                .when(outboxService).dispatchByKey(any());
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.notifyConsumer(100L, "order_paid",
                    Map.of("orderId", "O1", "amount", "12"), "ORDER", "O1");
            org.junit.jupiter.api.Assertions.assertDoesNotThrow(() ->
                    TransactionSynchronizationManager.getSynchronizations()
                            .forEach(TransactionSynchronization::afterCommit));
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void send_outboxEnqueueFailure_fallsBackToDirectDispatch() {
        NotificationService service = service();
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(Optional.of(template("IN_APP,WECHAT_SUBSCRIBE", "ORDER")));
        when(notifyPrefService.isEnabled(100L, "ORDER")).thenReturn(true);
        org.mockito.Mockito.doThrow(new IllegalStateException("outbox down"))
                .when(outboxService).enqueue(any());

        service.notifyConsumer(100L, "order_paid",
                Map.of("orderId", "O1", "amount", "12"), "ORDER", "O1");

        verify(outboxService).dispatchDirect(any(NotificationDispatchMessage.class));
    }

    /**
     * 2026-12-15 审查 P2：入队 + 直发 + 补救入队全失败且查不到落库行 ⇒ 通知已丢，
     * 必须报异常卡点（原先只留一行 error，DEAD 兜底因没有 outbox 行而覆盖不到）。
     */
    @Test
    void send_noDurableCarrier_reportsOpsException() {
        OpsExceptionService opsExceptionService = org.mockito.Mockito.mock(OpsExceptionService.class);
        NotificationService service = service(opsExceptionService);
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(Optional.of(template("IN_APP,WECHAT_SUBSCRIBE", "ORDER")));
        when(notifyPrefService.isEnabled(100L, "ORDER")).thenReturn(true);
        org.mockito.Mockito.doThrow(new IllegalStateException("outbox down"))
                .when(outboxService).enqueue(any());
        when(outboxService.dispatchDirect(any())).thenReturn(false);
        when(outboxService.hasOutbox(anyString())).thenReturn(false);

        service.notifyConsumer(100L, "order_paid",
                Map.of("orderId", "O1", "amount", "12"), "ORDER", "O1");

        verify(opsExceptionService).report(eq("NOTIFICATION_NO_CARRIER"), eq("HIGH"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                anyString(), anyString(), anyString());
        verify(outboxService, never()).dispatchByKey(any());
    }

    /** 异常卡点自身写不进去（DB 真挂）时不得把业务调用带崩，只留 error。 */
    @Test
    void send_noDurableCarrier_reportFailure_doesNotThrow() {
        OpsExceptionService opsExceptionService = org.mockito.Mockito.mock(OpsExceptionService.class);
        NotificationService service = service(opsExceptionService);
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(Optional.of(template("IN_APP,WECHAT_SUBSCRIBE", "ORDER")));
        when(notifyPrefService.isEnabled(100L, "ORDER")).thenReturn(true);
        org.mockito.Mockito.doThrow(new IllegalStateException("outbox down"))
                .when(outboxService).enqueue(any());
        when(outboxService.dispatchDirect(any())).thenReturn(false);
        when(outboxService.hasOutbox(anyString())).thenReturn(false);
        org.mockito.Mockito.doThrow(new IllegalStateException("db down"))
                .when(opsExceptionService).report(anyString(), anyString(),
                        any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                        anyString(), anyString(), anyString());

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(() ->
                service.notifyConsumer(100L, "order_paid",
                        Map.of("orderId", "O1", "amount", "12"), "ORDER", "O1"));
    }

    @Test
    void send_prefDisabled_stillPersistsInAppButSkipsExternal() {
        NotificationService service = service();
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(Optional.of(template("IN_APP,WECHAT_SUBSCRIBE,SMS", "ORDER")));
        when(notifyPrefService.isEnabled(100L, "ORDER")).thenReturn(false);

        service.notifyConsumer(100L, "order_paid",
                Map.of("orderId", "O1", "amount", "12"), "ORDER", "O1");

        verify(logRepository).insertIgnore(any(NotificationLog.class));
        verify(outboxService, never()).enqueue(any());
    }

    @Test
    void refundNotification_withoutTransaction_enqueuesAndDispatches() {
        NotificationService service = service();
        NotificationTemplate refund = template("IN_APP,WECHAT_SUBSCRIBE", "ORDER");
        refund.setTemplateCode("refund_success");
        refund.setTitleTemplate("退款成功");
        refund.setBodyTemplate("您的订单 {orderId} 已退款 {amount} 元");
        when(templateRepository.findByCode("refund_success")).thenReturn(Optional.of(refund));
        when(notifyPrefService.isEnabled(100L, "ORDER")).thenReturn(true);

        service.notifyRefundAfterCommit(100L, "O1", 550, true);

        ArgumentCaptor<NotificationDispatchMessage> captor =
                ArgumentCaptor.forClass(NotificationDispatchMessage.class);
        verify(outboxService).enqueue(captor.capture());
        assertEquals("REFUND", captor.getValue().bizType());
        assertEquals("5.50", captor.getValue().smsParams().get("amount"));
        verify(outboxService).dispatchByKey(captor.getValue().clientMsgId());
    }

    @Test
    void refundNotification_insideTransaction_persistsInAppNowAndDefersExternal() {
        NotificationService service = service();
        NotificationTemplate refund = template("IN_APP,WECHAT_SUBSCRIBE", "ORDER");
        refund.setTemplateCode("refund_success");
        refund.setTitleTemplate("退款成功");
        refund.setBodyTemplate("您的订单 {orderId} 已退款 {amount} 元");
        when(templateRepository.findByCode("refund_success")).thenReturn(Optional.of(refund));
        when(notifyPrefService.isEnabled(100L, "ORDER")).thenReturn(true);
        TransactionSynchronizationManager.initSynchronization();
        try {
            service.notifyRefundAfterCommit(100L, "R1", 550, false);
            verify(logRepository).insertIgnore(any(NotificationLog.class));
            ArgumentCaptor<NotificationDispatchMessage> captor =
                    ArgumentCaptor.forClass(NotificationDispatchMessage.class);
            verify(outboxService).enqueue(captor.capture());
            verify(outboxService, never()).dispatchByKey(any());
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(TransactionSynchronization::afterCommit);
            verify(outboxService).dispatchByKey(captor.getValue().clientMsgId());
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }
    }

    @Test
    void refundNotification_sameSemanticKey_resumeUsesSameInAppAndOutboxKeys() {
        NotificationService service = service();
        NotificationTemplate refund = template("IN_APP,WECHAT_SUBSCRIBE", "ORDER");
        refund.setTemplateCode("refund_success");
        refund.setTitleTemplate("退款成功");
        refund.setBodyTemplate("您的订单 {orderId} 已退款 {amount} 元");
        when(templateRepository.findByCode("refund_success")).thenReturn(Optional.of(refund));
        when(notifyPrefService.isEnabled(100L, "ORDER")).thenReturn(true);

        service.notifyRefundAfterCommit(100L, "O-RESUME", 550, true, "FULL:O-RESUME");
        service.notifyRefundAfterCommit(100L, "O-RESUME", 550, true, "FULL:O-RESUME");

        ArgumentCaptor<NotificationDispatchMessage> messages =
                ArgumentCaptor.forClass(NotificationDispatchMessage.class);
        verify(outboxService, times(2)).enqueue(messages.capture());
        assertEquals(messages.getAllValues().get(0).clientMsgId(),
                messages.getAllValues().get(1).clientMsgId());
        verify(outboxService, times(2)).dispatchByKey(messages.getValue().clientMsgId());
        ArgumentCaptor<NotificationLog> logs = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository, times(2)).insertIgnore(logs.capture());
        assertEquals("inapp:" + messages.getValue().clientMsgId(), logs.getValue().getClientMsgId());
        assertEquals(logs.getAllValues().get(0).getClientMsgId(), logs.getAllValues().get(1).getClientMsgId());
    }

    @Test
    void refundNotification_differentPartialKeys_sameOrderAndAmountBothDeliver() {
        NotificationService service = service();
        NotificationTemplate refund = template("IN_APP,WECHAT_SUBSCRIBE", "ORDER");
        refund.setTemplateCode("refund_success");
        refund.setTitleTemplate("退款成功");
        refund.setBodyTemplate("您的订单 {orderId} 已退款 {amount} 元");
        when(templateRepository.findByCode("refund_success")).thenReturn(Optional.of(refund));
        when(notifyPrefService.isEnabled(100L, "ORDER")).thenReturn(true);

        service.notifyRefundAfterCommit(100L, "O-PART", 200, true, "PARTIAL:O-PART:lines-a");
        service.notifyRefundAfterCommit(100L, "O-PART", 200, true, "PARTIAL:O-PART:lines-b");

        ArgumentCaptor<NotificationDispatchMessage> messages =
                ArgumentCaptor.forClass(NotificationDispatchMessage.class);
        verify(outboxService, times(2)).enqueue(messages.capture());
        assertNotEquals(messages.getAllValues().get(0).clientMsgId(),
                messages.getAllValues().get(1).clientMsgId());
        verify(outboxService).dispatchByKey(messages.getAllValues().get(0).clientMsgId());
        verify(outboxService).dispatchByKey(messages.getAllValues().get(1).clientMsgId());
        ArgumentCaptor<NotificationLog> logs = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository, times(2)).insertIgnore(logs.capture());
        assertNotEquals(logs.getAllValues().get(0).getClientMsgId(),
                logs.getAllValues().get(1).getClientMsgId());
    }

    @Test
    void updateManual_shouldUpdateTitleAndBody() {
        NotificationService service = service();
        NotificationLog existing = new NotificationLog();
        existing.setId(9L);
        existing.setTitle("旧标题");
        existing.setBody("旧内容");
        existing.setAudience("CONSUMER");
        existing.setTemplateCode("OPS_MANUAL");
        existing.setChannel("IN_APP");
        when(logRepository.findByIdForUpdate(9L)).thenReturn(Optional.of(existing));
        when(logRepository.updateById(existing)).thenReturn(1);

        var dto = service.updateManual(1L, 9L,
                new com.aicabinet.common.dto.AdminUpdateNotificationRequest("新标题", "新内容"));

        assertEquals("新标题", dto.title());
        assertEquals("新内容", dto.body());
        verify(logRepository).updateById(existing);
        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("NOTIFY_UPDATE"),
                org.mockito.ArgumentMatchers.eq("NOTIFICATION_LOG"),
                org.mockito.ArgumentMatchers.eq("9"),
                org.mockito.ArgumentMatchers.contains("oldTitle=旧标题,title=新标题"));
    }

    @Test
    void deleteManual_shouldDeleteById() {
        NotificationService service = service();
        NotificationLog existing = new NotificationLog();
        existing.setId(11L);
        existing.setTemplateCode("OPS_MANUAL");
        existing.setChannel("IN_APP");
        existing.setAudience("MERCHANT");
        when(logRepository.findByIdForUpdate(11L)).thenReturn(Optional.of(existing));
        when(logRepository.deleteById(11L)).thenReturn(1);

        service.deleteManual(1L, 11L);

        verify(logRepository).deleteById(11L);
        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("NOTIFY_DELETE"),
                org.mockito.ArgumentMatchers.eq("NOTIFICATION_LOG"),
                org.mockito.ArgumentMatchers.eq("11"),
                org.mockito.ArgumentMatchers.anyString());
    }

    // ── MA-154：消费者「标记已读」的归属闸（第一轮核过有闸，但此前无任何用例钉住）──

    @Test
    void markConsumerRead_foreignUser_forbiddenAndNotMarked() {
        NotificationService service = service();
        NotificationLog other = new NotificationLog();
        other.setId(77L);
        other.setUserId(2002L);
        when(logRepository.findByIdForUpdate(77L)).thenReturn(Optional.of(other));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.markConsumerRead(1001L, 77L));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        assertNull(other.getReadAt(), "被拒时不得先把 readAt 写上");
        verify(logRepository, never()).save(any(NotificationLog.class));
    }

    @Test
    void markConsumerRead_owner_marksRead() {
        // 正向对照：本人必须过得去，否则上面那条「403」可能是闸写反了造成的假绿
        NotificationService service = service();
        NotificationLog mine = new NotificationLog();
        mine.setId(78L);
        mine.setUserId(1001L);
        mine.setAudience("CONSUMER");
        mine.setChannel("IN_APP");
        when(logRepository.findByIdForUpdate(78L)).thenReturn(Optional.of(mine));

        service.markConsumerRead(1001L, 78L);

        assertNotNull(mine.getReadAt());
        verify(logRepository).save(mine);
    }

    /** WA-024 终局收口：dispatchDirect false ⇒ 二次 enqueue 补救 + dispatchByKey 按（新/旧）行收口。 */
    @Test
    void syncDispatchDirectFallback_reenqueuesAndDispatchesByKey(@org.mockito.Mock org.springframework.transaction.support.TransactionSynchronizationManager ignored) {
        NotificationService svc = service();
        // 偏好放行（未打桩 isEnabled 返回 false 会在 external 前提前 return）
        org.mockito.Mockito.when(notifyPrefService.isEnabled(org.mockito.Mockito.eq(9L), org.mockito.Mockito.any()))
                .thenReturn(true);
        // 模板含外部渠道（IN_APP,WECHAT_SUBSCRIBE）⇒ hasExternal ⇒ 走 external runnable
        NotificationTemplate t = template("IN_APP,WECHAT_SUBSCRIBE", "ORDER");
        when(templateRepository.findByCode("order_paid")).thenReturn(java.util.Optional.of(t));
        // 首次 enqueue 失败（DB 抖动）⇒ dispatchDirect 路径；补救 enqueue 成功（DB 恢复）
        org.mockito.Mockito.when(outboxService.enqueue(org.mockito.Mockito.any()))
                .thenThrow(new IllegalStateException("db down"))
                .thenReturn("cmid-fallback");
        org.mockito.Mockito.when(outboxService.dispatchDirect(org.mockito.Mockito.any())).thenReturn(false);

        svc.send("CONSUMER", 9L, null, "order_paid", java.util.Map.of("orderId", "O-X"), "BIZ", "biz-x");

        org.mockito.Mockito.verify(outboxService, org.mockito.Mockito.times(2)).enqueue(org.mockito.Mockito.any());
        org.mockito.Mockito.verify(outboxService).dispatchByKey(org.mockito.Mockito.anyString());
    }

    /** WA-024：二次 enqueue 撞唯一键但行已存在时，仍按持久化行收口。 */
    @Test
    void syncDispatchDirectFallback_existingOutboxRow_isDispatched() {
        NotificationService svc = service();
        org.mockito.Mockito.when(notifyPrefService.isEnabled(org.mockito.Mockito.eq(9L), org.mockito.Mockito.any()))
                .thenReturn(true);
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(java.util.Optional.of(template("IN_APP,WECHAT_SUBSCRIBE", "ORDER")));
        org.mockito.Mockito.when(outboxService.enqueue(org.mockito.Mockito.any()))
                .thenThrow(new IllegalStateException("db down"))
                .thenThrow(new org.springframework.dao.DuplicateKeyException("row exists"));
        org.mockito.Mockito.when(outboxService.dispatchDirect(org.mockito.Mockito.any())).thenReturn(false);
        org.mockito.Mockito.when(outboxService.hasOutbox(org.mockito.Mockito.anyString())).thenReturn(true);

        svc.send("CONSUMER", 9L, null, "order_paid", java.util.Map.of("orderId", "O-X"), "BIZ", "biz-x");

        org.mockito.Mockito.verify(outboxService).hasOutbox(org.mockito.Mockito.anyString());
        org.mockito.Mockito.verify(outboxService).dispatchByKey(org.mockito.Mockito.anyString());
    }

    /** WA-024：两次 enqueue 均失败且查无持久化行时，不得假装已派发。 */
    @Test
    void syncDispatchDirectFallback_noDurableCarrier_doesNotDispatchPhantomRow() {
        NotificationService svc = service();
        org.mockito.Mockito.when(notifyPrefService.isEnabled(org.mockito.Mockito.eq(9L), org.mockito.Mockito.any()))
                .thenReturn(true);
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(java.util.Optional.of(template("IN_APP,WECHAT_SUBSCRIBE", "ORDER")));
        org.mockito.Mockito.when(outboxService.enqueue(org.mockito.Mockito.any()))
                .thenThrow(new IllegalStateException("db down"));
        org.mockito.Mockito.when(outboxService.dispatchDirect(org.mockito.Mockito.any())).thenReturn(false);
        org.mockito.Mockito.when(outboxService.hasOutbox(org.mockito.Mockito.anyString())).thenReturn(false);

        svc.send("CONSUMER", 9L, null, "order_paid", java.util.Map.of("orderId", "O-X"), "BIZ", "biz-x");

        org.mockito.Mockito.verify(outboxService, org.mockito.Mockito.times(2)).enqueue(org.mockito.Mockito.any());
        org.mockito.Mockito.verify(outboxService).hasOutbox(org.mockito.Mockito.anyString());
        org.mockito.Mockito.verify(outboxService, org.mockito.Mockito.never())
                .dispatchByKey(org.mockito.Mockito.anyString());
    }

    // ── V607 营销频控：日上限 2 条 + 22:00–08:00 免打扰 + 短信退订 ───────────

    private NotificationTemplate marketingTemplate() {
        NotificationTemplate t = template("IN_APP", "RECALL");
        t.setTemplateCode("recall_offer");
        return t;
    }

    private NotificationService marketingServiceAt(String instant) {
        NotificationService svc = service();
        svc.setClockForTest(java.time.Clock.fixed(java.time.Instant.parse(instant),
                java.time.ZoneOffset.UTC));
        when(templateRepository.findByCode("recall_offer"))
                .thenReturn(Optional.of(marketingTemplate()));
        when(distributedLockService.tryLock(eq("notify:marketing:100"), eq(30L), eq(3L)))
                .thenReturn(true);
        when(notifyPrefService.isEnabled(100L, "RECALL")).thenReturn(true);
        return svc;
    }

    @Test
    void marketing_dailyLimitReached_suppressedAndUnlocked() {
        // 2026-12-24T02:00Z = 上海 10:00，非免打扰；今日已发 2 条达上限
        NotificationService svc = marketingServiceAt("2026-12-24T02:00:00Z");
        when(logRepository.countMarketingInAppBetween(eq(100L), any(), any())).thenReturn(2L);

        svc.notifyConsumer(100L, "recall_offer", Map.of("orderId", "O1", "amount", "1"),
                "MARKETING", "M1");

        verify(logRepository, never()).insertIgnore(any(NotificationLog.class));
        verify(distributedLockService).unlock("notify:marketing:100");
    }

    @Test
    void marketing_underDailyLimit_sentWithCategorySnapshot() {
        NotificationService svc = marketingServiceAt("2026-12-24T02:00:00Z");
        when(logRepository.countMarketingInAppBetween(eq(100L), any(), any())).thenReturn(1L);

        svc.notifyConsumer(100L, "recall_offer", Map.of("orderId", "O1", "amount", "1"),
                "MARKETING", "M1");

        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository).insertIgnore(captor.capture());
        assertEquals("RECALL", captor.getValue().getCategory(), "频控计数靠 category 快照");
        verify(distributedLockService).unlock("notify:marketing:100");
    }

    @Test
    void marketing_quietHours_suppressedWithoutCounting() {
        // 2026-12-24T15:00Z = 上海 23:00，免打扰时段直接抑制、不补发
        NotificationService svc = marketingServiceAt("2026-12-24T15:00:00Z");

        svc.notifyConsumer(100L, "recall_offer", Map.of("orderId", "O1", "amount", "1"),
                "MARKETING", "M1");

        verify(logRepository, never()).insertIgnore(any(NotificationLog.class));
        verify(logRepository, never()).countMarketingInAppBetween(any(), any(), any());
    }

    @Test
    void transactionalTemplate_quietHours_stillSent() {
        NotificationService svc = service();
        svc.setClockForTest(java.time.Clock.fixed(java.time.Instant.parse("2026-12-24T15:00:00Z"),
                java.time.ZoneOffset.UTC));
        when(templateRepository.findByCode("order_paid"))
                .thenReturn(Optional.of(template("IN_APP", "ORDER")));
        when(notifyPrefService.isEnabled(100L, "ORDER")).thenReturn(true);

        svc.notifyConsumer(100L, "order_paid", Map.of("orderId", "O1", "amount", "1"),
                "ORDER", "O1");

        verify(logRepository).insertIgnore(any(NotificationLog.class));
        verify(logRepository, never()).countMarketingInAppBetween(any(), any(), any());
    }

    @Test
    void marketingGate_boundariesAndCategories() {
        assertEquals(true, NotificationService.isMarketingCategory("RECALL"));
        assertEquals(true, NotificationService.isMarketingCategory(" marketing "));
        assertEquals(false, NotificationService.isMarketingCategory("ORDER"));
        assertEquals(false, NotificationService.isMarketingCategory(null));
        // 上海 22:00 起免打扰，08:00 恢复
        assertEquals(true, NotificationService.isMarketingQuietHours(
                java.time.Instant.parse("2026-12-24T14:00:00Z")));
        assertEquals(false, NotificationService.isMarketingQuietHours(
                java.time.Instant.parse("2026-12-24T13:59:00Z")));
        assertEquals(false, NotificationService.isMarketingQuietHours(
                java.time.Instant.parse("2026-12-25T00:00:00Z")));
        assertEquals(2, NotificationService.MARKETING_DAILY_LIMIT);
    }

    @Test
    void marketingSms_unsubscribeSuffixAppendedOnce() {
        assertEquals("活动通知 回TD退订", ExternalNotificationDispatcher.appendSmsUnsubscribe("活动通知"));
        assertEquals("活动通知 回TD退订",
                ExternalNotificationDispatcher.appendSmsUnsubscribe("活动通知 回TD退订"));
        assertNull(ExternalNotificationDispatcher.appendSmsUnsubscribe(null));
    }

    @Test
    void notifyOpsInApp_repeatWithinBucket_usesSameInsertIgnoreKey() {
        // 消息重复修复（lane D）：OPS 站内信此前 clientMsgId=null 普通 save，重试即重复行；
        // 现在同桶内同文案键一致，靠 insertIgnore 唯一键只留一条。
        NotificationService service = service();
        long opsUserId = com.aicabinet.common.constants.CabinetConstants.OPERATOR_USER_ID_START + 1;

        service.notifyOpsInApp(opsUserId, "柜机离线", "D1 已离线", "DEVICE", "D1");
        service.notifyOpsInApp(opsUserId, "柜机离线", "D1 已离线", "DEVICE", "D1");

        ArgumentCaptor<NotificationLog> captor = ArgumentCaptor.forClass(NotificationLog.class);
        verify(logRepository, times(2)).insertIgnore(captor.capture());
        verify(logRepository, never()).save(any(NotificationLog.class));
        String key = captor.getAllValues().get(0).getClientMsgId();
        assertEquals(key, captor.getAllValues().get(1).getClientMsgId());
        org.junit.jupiter.api.Assertions.assertTrue(key.startsWith("inapp:ops:"));
        org.junit.jupiter.api.Assertions.assertTrue(key.length() <= 64, "键长超列宽: " + key);
    }

    @Test
    void updateAndDelete_systemOrReadMessage_rejected409() {
        NotificationService service = service();
        NotificationLog system = new NotificationLog();
        system.setId(21L);
        system.setTemplateCode("refund_success");
        system.setChannel("IN_APP");
        system.setAudience("CONSUMER");
        when(logRepository.findByIdForUpdate(21L)).thenReturn(Optional.of(system));
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> service.updateManual(1L, 21L,
                        new com.aicabinet.common.dto.AdminUpdateNotificationRequest("改", "改"))).getStatusCode());
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> service.deleteManual(1L, 21L)).getStatusCode());
        verify(logRepository, never()).updateById(any(NotificationLog.class));
        verify(logRepository, never()).deleteById(org.mockito.ArgumentMatchers.anyLong());

        NotificationLog read = new NotificationLog();
        read.setId(22L);
        read.setTemplateCode("OPS_MANUAL");
        read.setChannel("IN_APP");
        read.setAudience("CONSUMER");
        read.setReadAt(java.time.Instant.now());
        when(logRepository.findByIdForUpdate(22L)).thenReturn(Optional.of(read));
        assertEquals(HttpStatus.CONFLICT, assertThrows(ResponseStatusException.class,
                () -> service.deleteManual(1L, 22L)).getStatusCode());
    }

    @Test
    void sendManual_forgedBizTypeAndCrossFields_rejectedOrCleared() {
        NotificationService service = service();
        assertThrows(ResponseStatusException.class, () -> service.sendManual(1L,
                new com.aicabinet.common.dto.AdminManualNotificationRequest(
                        "CONSUMER", 100L, null, "标题", "正文", "REFUND", "O1")));
        verify(logRepository, never()).save(any(NotificationLog.class));
    }

    @Test
    void sendManual_duplicateWithinWindow_returnsExistingWithoutInsert() {
        // 双击/超时重试：120 秒窗口内同收件人同文案命中既有行，不重复落库。
        NotificationService service = service();
        NotificationLog existing = new NotificationLog();
        existing.setId(42L);
        existing.setTitle("维护通知");
        existing.setBody("今晚维护");
        existing.setTemplateCode("OPS_MANUAL");
        existing.setChannel("IN_APP");
        existing.setAudience("CONSUMER");
        existing.setUserId(100L);
        when(logRepository.selectList(any())).thenReturn(java.util.List.of(existing));

        var dto = service.sendManual(1L, new com.aicabinet.common.dto.AdminManualNotificationRequest(
                "CONSUMER", 100L, null, "维护通知", "今晚维护", null, null));

        assertEquals(42L, dto.id());
        verify(logRepository, never()).save(any(NotificationLog.class));
    }
}
