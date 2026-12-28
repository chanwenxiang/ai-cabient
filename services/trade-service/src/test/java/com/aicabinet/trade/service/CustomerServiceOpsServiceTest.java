package com.aicabinet.trade.service;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DisputeMessageMapper;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.UserFeedbackMapper;
import com.aicabinet.trade.mapper.UserFeedbackMessageMapper;
import com.aicabinet.trade.storage.MinioVideoService;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.server.ResponseStatusException;

/** 第六轮售后客服：回复校验、驳回理由校验、满意度评分幂等。 */
class CustomerServiceOpsServiceTest {

    private DisputeTicketMapper disputeMapper;
    private ShoppingSessionMapper sessionMapper;
    private CustomerServiceOpsService service;
    private DisputeTicket ticket;

    @BeforeEach
    void setUp() {
        disputeMapper = mock(DisputeTicketMapper.class);
        sessionMapper = mock(ShoppingSessionMapper.class);
        service = new CustomerServiceOpsService(
                disputeMapper,
                mock(DisputeMessageMapper.class),
                sessionMapper,
                mock(CabinetOrderMapper.class),
                mock(CabinetOrderLineMapper.class),
                mock(PaymentOperationMapper.class),
                mock(UserFeedbackMapper.class),
                mock(UserFeedbackMessageMapper.class),
                mock(FileAttachmentService.class),
                mock(MinioVideoService.class),
                mock(JiangyiOrderVideoService.class),
                mock(PermissionService.class),
                mock(MerchantScopeService.class),
                mock(NotificationService.class),
                mock(OpsExceptionService.class),
                mock(SystemConfigService.class),
                mock(AdminAuditService.class),
                mock(JdbcTemplate.class));
        ticket = new DisputeTicket();
        ticket.setTicketId("T1");
        ticket.setSessionId("S1");
        ticket.setStatus("RESOLVED");
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S1");
        session.setUserId(2001L);
        session.setDeviceId("D1");
        when(disputeMapper.findById("T1")).thenReturn(Optional.of(ticket));
        when(sessionMapper.findById("S1")).thenReturn(Optional.of(session));
    }

    @Test
    void replyRejectsBlankBody() {
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.replyToConsumer(100000010L, "T1", "  "));
        assertEquals(400, e.getStatusCode().value());
    }

    /**
     * 话术模板预填 → 发送契约（前端 buildDisputeReplyPayload 发 {body}）：
     * ReplyRequest 正式字段是 body，content 仅旧包兼容别名，两者都给以 body 为准。
     */
    @Test
    void replyRequestBodyFieldWinsOverContentAlias() {
        var request = new com.aicabinet.trade.api.AdminCustomerServiceController.ReplyRequest(
                "您好，经核对差额将原路退回。", "旧字段内容");
        assertEquals("您好，经核对差额将原路退回。", request.effectiveBody());
        var legacyOnly = new com.aicabinet.trade.api.AdminCustomerServiceController.ReplyRequest(
                null, "旧包内容");
        assertEquals("旧包内容", legacyOnly.effectiveBody());
    }

    /** 回复端点权限码钉死 ops:dispute:reply（非 resolve），与前端入口显隐同源。 */
    @Test
    void replyEndpointRequiresDisputeReplyPermission() throws Exception {
        var method = com.aicabinet.trade.api.AdminCustomerServiceController.class.getMethod(
                "reply", jakarta.servlet.http.HttpServletRequest.class, String.class,
                com.aicabinet.trade.api.AdminCustomerServiceController.ReplyRequest.class);
        var gate = method.getAnnotation(com.aicabinet.trade.auth.RequiresPermissions.class);
        assertArrayEquals(new String[] {"ops:dispute:reply"}, gate.value());
        assertEquals("ops:dispute:reply", CustomerServiceOpsService.PERM_REPLY);
    }

    /** 长度上限 1024 与前端 DISPUTE_REPLY_MAX_LENGTH 同源：1025 必拒。 */
    @Test
    void replyRejectsOver1024Chars() {
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.replyToConsumer(100000010L, "T1", "字".repeat(1025)));
        assertEquals(400, e.getStatusCode().value());
    }

    @Test
    void keepResolutionRequiresRejectReason() {
        var body = new com.aicabinet.common.dto.ResolveDisputeRequest(
                java.util.List.of(), "KEEP");
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> DisputeService.requireRejectReasonIfKeep("KEEP", body));
        assertEquals(400, e.getStatusCode().value());
        // 非驳回类不要求
        DisputeService.requireRejectReasonIfKeep("WAIVE", body);
    }

    @Test
    void ratingIsIdempotentFirstWins() {
        doAnswer(invocation -> {
            ticket.setSatisfactionRating(5);
            ticket.setSatisfactionComment("很好");
            ticket.setSatisfactionRatedAt(java.time.Instant.now());
            return 1;
        }).when(disputeMapper).update(any(), any());
        var first = service.rateDispute(2001L, "T1", 5, "很好");
        assertEquals(5, first.rating());
        // 重复评分（不同分）返回首次结果，不覆盖
        var second = service.rateDispute(2001L, "T1", 1, "改主意");
        assertEquals(5, second.rating());
        assertEquals("很好", second.comment());
    }

    @Test
    void ratingRejectsInvalidAndUnresolvedAndStranger() {
        assertThrows(ResponseStatusException.class,
                () -> service.rateDispute(2001L, "T1", 6, null));
        assertThrows(ResponseStatusException.class,
                () -> service.rateDispute(9999L, "T1", 5, null));
        ticket.setStatus("OPEN");
        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.rateDispute(2001L, "T1", 5, null));
        assertEquals(409, e.getStatusCode().value());
    }
}
