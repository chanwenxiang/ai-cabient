package com.aicabinet.trade.service;

import com.aicabinet.common.dto.ReplyFeedbackRequest;
import com.aicabinet.trade.mapper.UserFeedbackMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class UserFeedbackConcurrencyTest {

    @Mock private UserFeedbackMapper repository;
    @Mock private PermissionService permissionService;
    @Mock private DistributedLockService distributedLockService;
    @Mock private AdminAuditService auditService;

    private UserFeedbackService service;

    @BeforeEach
    void setUp() {
        doNothing().when(permissionService).requirePermission(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyString());
        service = new UserFeedbackService(repository, permissionService, distributedLockService, auditService);
    }

    @Test
    void reply_whenLockBusy_rejectsWithConflict() {
        when(distributedLockService.tryLock(
                UserFeedbackService.feedbackLockKey(5L), 60L, 5L))
                .thenReturn(false);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.reply(1L, 5L, new ReplyFeedbackRequest("thanks")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void delete_whenNotFound_unlocksLock() {
        when(distributedLockService.tryLock(
                UserFeedbackService.feedbackLockKey(6L), 60L, 5L))
                .thenReturn(true);
        doNothing().when(permissionService).requireAnyPermission(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());
        when(repository.findByIdForUpdate(6L)).thenReturn(java.util.Optional.empty());

        assertThrows(ResponseStatusException.class, () -> service.delete(1L, 6L));

        verify(distributedLockService).unlock(UserFeedbackService.feedbackLockKey(6L));
    }

    /**
     * MA-111 钉测：硬删用户原文必须①只认回复码（不能被漂回查看码 {@code ops:feedback}）、
     * ②留下非 PII 摘要审计。原来「持查看码即可物理删且全类零留痕」。
     */
    @Test
    void delete_requiresReplyPerm_andWritesPiiFreeAudit() {
        com.aicabinet.trade.domain.UserFeedback feedback = new com.aicabinet.trade.domain.UserFeedback();
        feedback.setFeedbackId(9L);
        feedback.setFeedbackType("COMPLAINT");
        feedback.setStatus("PENDING");
        feedback.setContent("缺货联系电话13800000000");
        when(distributedLockService.tryLock(
                UserFeedbackService.feedbackLockKey(9L), 60L, 5L)).thenReturn(true);
        when(repository.findByIdForUpdate(9L)).thenReturn(java.util.Optional.of(feedback));

        service.delete(1L, 9L);

        verify(permissionService).requirePermission(1L, "ops:feedback:reply");
        verify(repository).deleteById(9L);
        org.mockito.ArgumentCaptor<String> detail = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("USER_FEEDBACK_DELETE"),
                org.mockito.ArgumentMatchers.eq("USER_FEEDBACK"),
                org.mockito.ArgumentMatchers.eq("9"), detail.capture());
        String written = detail.getValue();
        org.junit.jupiter.api.Assertions.assertTrue(
                written.contains("type=COMPLAINT") && written.contains("status=PENDING"), written);
        org.junit.jupiter.api.Assertions.assertEquals(
                "type=COMPLAINT,status=PENDING,replied=false,contentLength=17", written);
        // 审计表全员可读 ⇒ 正文与联系方式一律不落
        org.junit.jupiter.api.Assertions.assertFalse(written.contains("13800000000"), written);
    }

    /**
     * 同上第二半：权限收口发生在控制器注解上（403 由切面抛），注解字面量漂回查看码
     * {@code ops:feedback} 就等于把「持查看权即可物理删用户原文」放回来，所以直接钉注解。
     */
    @Test
    void deleteEndpoint_annotationRequiresReplyCodeOnly() throws Exception {
        var method = com.aicabinet.trade.api.UserFeedbackController.class
                .getMethod("delete", jakarta.servlet.http.HttpServletRequest.class, Long.class);
        var ann = org.springframework.core.annotation.AnnotatedElementUtils
                .findMergedAnnotation(method, com.aicabinet.trade.auth.RequiresPermissions.class);
        org.junit.jupiter.api.Assertions.assertNotNull(ann, "delete 端点丢了权限注解");
        org.junit.jupiter.api.Assertions.assertArrayEquals(new String[]{"ops:feedback:reply"}, ann.value());
    }

    /** 已处理反馈有用户可见回复，物理删必须拒绝（此前各状态都可删）。 */
    @Test
    void delete_handledFeedback_rejectedAndNotDeleted() {
        com.aicabinet.trade.domain.UserFeedback feedback = new com.aicabinet.trade.domain.UserFeedback();
        feedback.setFeedbackId(11L);
        feedback.setStatus("HANDLED");
        feedback.setReply("已回复用户");
        when(distributedLockService.tryLock(
                UserFeedbackService.feedbackLockKey(11L), 60L, 5L)).thenReturn(true);
        when(repository.findByIdForUpdate(11L)).thenReturn(java.util.Optional.of(feedback));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.delete(1L, 11L));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(repository, org.mockito.Mockito.never()).deleteById(11L);
        verify(distributedLockService).unlock(UserFeedbackService.feedbackLockKey(11L));
    }

    /**
     * 回复真相钉测：已处理可追加回复；运营视图 DTO 联系方式脱敏、sessionId 不下发
     * （此前联系方式恒 null 致运营页恒显未留、sessionId 原文进回复弹窗）。
     */
    @Test
    void reply_handledFeedback_appendsAndOpsDtoMasksContact() {
        com.aicabinet.trade.domain.UserFeedback feedback = new com.aicabinet.trade.domain.UserFeedback();
        feedback.setFeedbackId(12L);
        feedback.setUserId(7L);
        feedback.setStatus("HANDLED");
        feedback.setReply("第一条回复");
        feedback.setContactInfo("13800138000");
        feedback.setSessionId("session-raw-id");
        when(distributedLockService.tryLock(
                UserFeedbackService.feedbackLockKey(12L), 60L, 5L)).thenReturn(true);
        when(repository.findByIdForUpdate(12L)).thenReturn(java.util.Optional.of(feedback));
        when(repository.save(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> inv.getArgument(0));

        var dto = service.reply(1L, 12L, new ReplyFeedbackRequest("追加回复"));

        assertEquals("追加回复", dto.reply());
        assertEquals("HANDLED", dto.status());
        assertEquals("138****8000", dto.contactInfo());
        org.junit.jupiter.api.Assertions.assertNull(dto.sessionId());
    }

    /** 已关闭/未知状态不可回复（此前只拒 WITHDRAWN，未知状态被洗成 HANDLED）。 */
    @Test
    void reply_closedFeedback_rejected() {
        com.aicabinet.trade.domain.UserFeedback feedback = new com.aicabinet.trade.domain.UserFeedback();
        feedback.setFeedbackId(13L);
        feedback.setStatus("CLOSED");
        when(distributedLockService.tryLock(
                UserFeedbackService.feedbackLockKey(13L), 60L, 5L)).thenReturn(true);
        when(repository.findByIdForUpdate(13L)).thenReturn(java.util.Optional.of(feedback));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.reply(1L, 13L, new ReplyFeedbackRequest("回复")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(repository, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
    }

    /** 满意度评价：仅本人已回复、只评一次，同分重放幂等、改分拒绝。 */
    @Test
    void rateMine_handledOnce_replayIdempotentAndChangeRejected() {
        com.aicabinet.trade.domain.UserFeedback feedback = new com.aicabinet.trade.domain.UserFeedback();
        feedback.setFeedbackId(14L);
        feedback.setUserId(7L);
        feedback.setStatus("HANDLED");
        when(distributedLockService.tryLock(
                UserFeedbackService.feedbackLockKey(14L), 60L, 5L)).thenReturn(true);
        when(repository.findByIdForUpdate(14L)).thenReturn(java.util.Optional.of(feedback));
        when(repository.save(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> inv.getArgument(0));

        var dto = service.rateMine(7L, 14L, 5, "处理很快");
        assertEquals(5, dto.satisfactionRating());
        assertEquals("处理很快", dto.satisfactionComment());

        var replay = service.rateMine(7L, 14L, 5, "处理很快");
        assertEquals(5, replay.satisfactionRating());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.rateMine(7L, 14L, 1, "改分"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertThrows(ResponseStatusException.class, () -> service.rateMine(8L, 14L, 5, null));
    }

    @Test
    void maskContactInfo_phoneEmailAccountAndScriptSample() {
        assertEquals("138****8000", UserFeedbackService.maskContactInfo("13800138000"));
        assertEquals("138****8000", UserFeedbackService.maskContactInfo("138****8000"));
        // 自带星号的原文不得绕过脱敏整串下发运营视图
        assertEquals("138****8000", UserFeedbackService.maskContactInfo("13800138000*"));
        assertEquals("z****@example.com",
                UserFeedbackService.maskContactInfo("zhangsan*@example.com"));
        assertEquals("w****3", UserFeedbackService.maskContactInfo("wx_user_123*"));
        assertEquals("z****@example.com",
                UserFeedbackService.maskContactInfo("zhangsan@example.com"));
        assertEquals("w****3", UserFeedbackService.maskContactInfo("wx_user_123"));
        assertEquals("****", UserFeedbackService.maskContactInfo("abc"));
        org.junit.jupiter.api.Assertions.assertNull(
                UserFeedbackService.maskContactInfo("<script>alert(1)</script>"));
        org.junit.jupiter.api.Assertions.assertNull(UserFeedbackService.maskContactInfo("  "));
    }

    @Test
    void listPage_invalidFeedbackType_rejectedBeforeQuery() {
        doNothing().when(permissionService).requireAnyPermission(org.mockito.ArgumentMatchers.anyLong(),
                org.mockito.ArgumentMatchers.anyString(), org.mockito.ArgumentMatchers.anyString());

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.listPage(1L, null, null, "NOPE", null, null, false, 0, 20));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        ResponseStatusException statusEx = assertThrows(ResponseStatusException.class,
                () -> service.listPage(1L, "NOPE", null, null, null, null, false, 0, 20));
        assertEquals(HttpStatus.BAD_REQUEST, statusEx.getStatusCode());
    }

    @Test
    void parseDateBound_dateOnlyUsesShanghaiDayAndEndIsExclusive() {
        assertEquals(java.time.Instant.parse("2026-12-26T16:00:00Z"),
                UserFeedbackService.parseDateBound("2026-12-27", false));
        assertEquals(java.time.Instant.parse("2026-12-27T16:00:00Z"),
                UserFeedbackService.parseDateBound("2026-12-27", true));
        org.junit.jupiter.api.Assertions.assertNull(UserFeedbackService.parseDateBound(" ", false));
        assertThrows(ResponseStatusException.class,
                () -> UserFeedbackService.parseDateBound("2026/12/27", false));
    }

    /**
     * 同事务回读钉测：带幂等键并发冲突走 insertIgnoreReturningId
     * （ON CONFLICT DO NOTHING 返回 null）后回读既有记录，不得再走普通
     * save 抛 DuplicateKey 后同事务回读（PostgreSQL 25P02 毒化事务）。
     */
    @Test
    void submit_idempotentConflict_rereadsExistingWithoutPlainSave() {
        com.aicabinet.trade.domain.UserFeedback existing =
                new com.aicabinet.trade.domain.UserFeedback();
        existing.setFeedbackId(21L);
        existing.setUserId(7L);
        existing.setFeedbackType("BUG");
        existing.setContent("原提交");
        existing.setStatus("PENDING");
        when(repository.findByUserIdAndIdempotencyKey(7L, "key-1"))
                .thenReturn(java.util.Optional.empty(), java.util.Optional.of(existing));
        when(repository.insertIgnoreReturningId(org.mockito.ArgumentMatchers.any()))
                .thenReturn(null);

        var dto = service.submit(7L, new com.aicabinet.common.dto.SubmitFeedbackRequest(
                "BUG", "原提交", null, null, null, null, "key-1"));

        assertEquals(21L, dto.feedbackId());
        verify(repository, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
    }

    /** 带键首次提交：insertIgnoreReturningId 回填新 id 进 DTO，不重复落库。 */
    @Test
    void submit_idempotentFirstInsert_returnsNewId() {
        when(repository.findByUserIdAndIdempotencyKey(7L, "key-2"))
                .thenReturn(java.util.Optional.empty());
        when(repository.insertIgnoreReturningId(org.mockito.ArgumentMatchers.any()))
                .thenReturn(42L);

        var dto = service.submit(7L, new com.aicabinet.common.dto.SubmitFeedbackRequest(
                "SUGGESTION", "建议", null, null, null, null, "key-2"));

        assertEquals(42L, dto.feedbackId());
        assertEquals("PENDING", dto.status());
        verify(repository, org.mockito.Mockito.never()).save(org.mockito.ArgumentMatchers.any());
    }

    /**
     * 通知失败不阻断回复：通知改 afterCommit 发送（无事务同步时直发吞异常），
     * 不得再在本事务内 REQUIRED 调用后吞异常毒化事务连带回滚回复。
     */
    @Test
    void reply_notificationFailure_doesNotBlockReply() {
        com.aicabinet.trade.domain.UserFeedback feedback =
                new com.aicabinet.trade.domain.UserFeedback();
        feedback.setFeedbackId(22L);
        feedback.setUserId(7L);
        feedback.setStatus("PENDING");
        when(distributedLockService.tryLock(
                UserFeedbackService.feedbackLockKey(22L), 60L, 5L)).thenReturn(true);
        when(repository.findByIdForUpdate(22L)).thenReturn(java.util.Optional.of(feedback));
        when(repository.save(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> inv.getArgument(0));
        NotificationService failing = org.mockito.Mockito.mock(NotificationService.class);
        org.mockito.Mockito.doThrow(new RuntimeException("notify down"))
                .when(failing).notifyConsumerDirectInApp(
                        org.mockito.ArgumentMatchers.anyLong(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString(),
                        org.mockito.ArgumentMatchers.anyString());
        org.springframework.test.util.ReflectionTestUtils.setField(
                service, "notificationService", failing);

        var dto = service.reply(1L, 22L, new ReplyFeedbackRequest("已处理"));

        assertEquals("已处理", dto.reply());
        assertEquals("HANDLED", dto.status());
    }

    /**
     * 回复审计钉测：此前回复成功、用户端可见却无审计。回复（含状态迁移
     * PENDING→HANDLED）必须落 USER_FEEDBACK_REPLY，且只记长度不落全文。
     */
    @Test
    void reply_pendingFeedback_writesAuditWithoutReplyText() {
        com.aicabinet.trade.domain.UserFeedback feedback =
                new com.aicabinet.trade.domain.UserFeedback();
        feedback.setFeedbackId(23L);
        feedback.setUserId(7L);
        feedback.setFeedbackType("COMPLAINT");
        feedback.setStatus("PENDING");
        when(distributedLockService.tryLock(
                UserFeedbackService.feedbackLockKey(23L), 60L, 5L)).thenReturn(true);
        when(repository.findByIdForUpdate(23L)).thenReturn(java.util.Optional.of(feedback));
        when(repository.save(org.mockito.ArgumentMatchers.any()))
                .thenAnswer(inv -> inv.getArgument(0));

        var dto = service.reply(1L, 23L, new ReplyFeedbackRequest("已为您处理，请查收"));

        assertEquals("HANDLED", dto.status());
        org.mockito.ArgumentCaptor<String> detail = org.mockito.ArgumentCaptor.forClass(String.class);
        verify(auditService).appendLog(org.mockito.ArgumentMatchers.eq(1L),
                org.mockito.ArgumentMatchers.eq("USER_FEEDBACK_REPLY"),
                org.mockito.ArgumentMatchers.eq("USER_FEEDBACK"),
                org.mockito.ArgumentMatchers.eq("23"), detail.capture());
        String written = detail.getValue();
        org.junit.jupiter.api.Assertions.assertTrue(
                written.contains("type=COMPLAINT")
                        && written.contains("from=PENDING")
                        && written.contains("to=HANDLED")
                        && written.contains("replyLength=9"), written);
        org.junit.jupiter.api.Assertions.assertFalse(written.contains("已为您处理"), written);
    }
}
