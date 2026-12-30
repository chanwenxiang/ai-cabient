package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OrderReadModel;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.config.DisputeSlaProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.domain.SkuCatalog;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DisputeMessageMapper;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.storage.MinioVideoService;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 消费者撤回争议钉测（2026-12-30 口径）：已付撤回不动钱；未付撤回按确认账单扣款
 * （无订单走 confirmDisputedItems、待支付订单走 collectByUser）；仅本人、仅 OPEN、
 * 重复撤回幂等；扣款未完成保持 OPEN；部分退款后不得把已退部分重新扣回。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DisputeWithdrawByConsumerTest {

    @Mock DisputeTicketMapper disputeRepository;
    @Mock DisputeMessageMapper disputeMessageRepository;
    @Mock ShoppingSessionMapper sessionRepository;
    @Mock CabinetOrderMapper orderRepository;
    @Mock SettlementService settlementService;
    @Mock JiangyiOrderVideoService jiangyiOrderVideoService;
    @Mock FileAttachmentService fileAttachmentService;
    @Mock AdminAuditService auditService;
    @Mock OpsExceptionService opsExceptionService;
    @Mock OrderPaymentService orderPaymentService;
    @Mock DistributedLockService distributedLockService;
    @Mock SessionService sessionService;
    @Mock SkuCatalogMapper skuCatalogRepository;
    @Mock UnpaidOrderService unpaidOrderService;
    @Mock OpsAlertDispatcher opsAlertDispatcher;

    private DisputeService service;
    private ShoppingSession session;
    private DisputeTicket ticket;
    private final AtomicReference<CabinetOrder> currentOrder = new AtomicReference<>();
    private final AtomicReference<OrderPaymentService.LedgerTotals> ledger =
            new AtomicReference<>(new OrderPaymentService.LedgerTotals(0, 0));

    @BeforeEach
    void setUp() {
        service = new DisputeService(
                disputeRepository, disputeMessageRepository, sessionRepository, orderRepository,
                settlementService, new ObjectMapper(), mock(MinioVideoService.class),
                jiangyiOrderVideoService, auditService,
                mock(RiskControlService.class), mock(PermissionService.class),
                mock(MerchantScopeService.class), mock(MerchantFeaturePackService.class),
                mock(MerchantPortalGuard.class), skuCatalogRepository,
                mock(DisputeSlaProperties.class), mock(UserInfoMapper.class),
                opsExceptionService, fileAttachmentService, mock(RefundPolicyService.class),
                orderPaymentService, distributedLockService, mock(SystemConfigService.class),
                null, sessionService, mock(CabinetMetrics.class), null);
        ReflectionTestUtils.setField(service, "unpaidOrderService", unpaidOrderService);
        ReflectionTestUtils.setField(service, "opsAlertDispatcher", opsAlertDispatcher);

        session = new ShoppingSession();
        session.setSessionId("S-1");
        session.setUserId(7L);
        session.setDeviceId("EG-1");
        session.setState(SessionState.DISPUTED);

        ticket = new DisputeTicket();
        ticket.setTicketId("DT-1");
        ticket.setSessionId("S-1");
        ticket.setStatus("OPEN");
        ticket.setReason("申诉");
        ticket.setItems("[]");

        when(distributedLockService.tryLock(anyString(), anyLong(), anyLong()))
                .thenReturn(true);
        when(disputeRepository.findById("DT-1")).thenAnswer(inv -> Optional.of(ticket));
        when(disputeRepository.findByIdForUpdate("DT-1"))
                .thenAnswer(inv -> Optional.of(ticket));
        when(sessionRepository.findById("S-1")).thenReturn(Optional.of(session));
        when(orderRepository.findBySessionId("S-1"))
                .thenAnswer(inv -> Optional.ofNullable(currentOrder.get()));
        when(disputeMessageRepository.findByTicketIdOrderByCreatedAtAsc(any()))
                .thenReturn(List.of());
        when(fileAttachmentService.listDisputeEvidence(any())).thenReturn(List.of());
        when(orderPaymentService.completedLedgerByOrderIds(any()))
                .thenAnswer(inv -> Map.of("O-1", ledger.get()));
        when(orderPaymentService.chargedCompletedCents("O-1"))
                .thenAnswer(inv -> ledger.get().chargedCents());
        when(orderPaymentService.refundedCompletedCents("O-1"))
                .thenAnswer(inv -> ledger.get().refundedCents());
        when(orderPaymentService.netCompletedCents("O-1"))
                .thenAnswer(inv -> ledger.get().chargedCents()
                        - ledger.get().refundedCents());
    }

    private CabinetOrder order(String status, int totalCents) {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-1");
        order.setSessionId("S-1");
        order.setUserId(7L);
        order.setStatus(status);
        order.setTotalAmountCents(totalCents);
        currentOrder.set(order);
        return order;
    }

    @Test
    void withdraw_paidDispute_noMoneyMoves() {
        CabinetOrder order = order("DISPUTED", 1000);
        ledger.set(new OrderPaymentService.LedgerTotals(1000, 0));

        var dto = service.withdrawByConsumer(7L, "DT-1");

        assertEquals("RESOLVED", dto.status());
        assertTrue(ticket.getOperatorNote().contains("CONSUMER_WITHDRAWN:PAID"));
        assertEquals("PAID", order.getStatus());
        verify(settlementService, never()).confirmDisputedItems(any(), any());
        verify(unpaidOrderService, never()).collectByUser(any(), any(), any());
        verify(auditService).appendLog(eq(7L), eq("DISPUTE_WITHDRAW_BY_CONSUMER"),
                eq("DISPUTE"), eq("DT-1"), any());
        verify(sessionService).transition(session, SessionState.COMPLETED);
        verify(opsAlertDispatcher).send(eq("DISPUTE_WITHDRAWN"), anyString(), anyString());
    }

    @Test
    void withdraw_partiallyRefundedPaidDispute_doesNotRechargeRefundedPart() {
        CabinetOrder order = order("DISPUTED", 1000);
        order.setRefundedCents(300);
        ledger.set(new OrderPaymentService.LedgerTotals(1000, 300));

        var quote = service.withdrawQuote(ticket, order, null);
        assertEquals(Boolean.TRUE, quote.billPaid());
        assertEquals(0, quote.chargeAmountCents());

        var dto = service.withdrawByConsumer(7L, "DT-1");
        assertEquals("RESOLVED", dto.status());
        assertEquals("PARTIAL_REFUNDED", order.getStatus());
        verify(settlementService, never()).confirmDisputedItems(any(), any());
        verify(unpaidOrderService, never()).collectByUser(any(), any(), any());
    }

    @Test
    void withdraw_unpaidNoOrder_confirmsSuggestedItemsAndCharges() {
        ticket.setItems("[{\"skuId\":\"SKU1\",\"quantity\":2,\"confidence\":0.5}]");
        SkuCatalog sku = new SkuCatalog();
        sku.setSkuId("SKU1");
        sku.setSkuName("可乐");
        sku.setPriceCents(500);
        when(skuCatalogRepository.findAllById(any())).thenReturn(List.of(sku));

        var quote = service.withdrawQuote(ticket, null, 1000);
        assertEquals(Boolean.FALSE, quote.billPaid());
        assertEquals(1000, quote.chargeAmountCents());

        OrderReadModel readModel = mock(OrderReadModel.class);
        when(readModel.orderId()).thenReturn("O-1");
        when(settlementService.confirmDisputedItems(eq(session), any()))
                .thenAnswer(inv -> {
                    order("PAID", 1000);
                    ledger.set(new OrderPaymentService.LedgerTotals(1000, 0));
                    return new SettlementService.ConfirmDisputeResult(
                            readModel, 0, 1000, 1000);
                });

        var dto = service.withdrawByConsumer(7L, "DT-1");

        assertEquals("RESOLVED", dto.status());
        assertTrue(ticket.getOperatorNote().contains("CONSUMER_WITHDRAWN:CHARGED:1000"));
        assertEquals(ticket.getItems(), ticket.getResolutionItems());
        verify(unpaidOrderService, never()).collectByUser(any(), any(), any());
    }

    @Test
    void withdraw_unpaidPendingOrder_collectsRemaining() {
        CabinetOrder order = order("PENDING", 1000);
        ledger.set(new OrderPaymentService.LedgerTotals(400, 0));
        when(unpaidOrderService.collectByUser(7L, "O-1", null)).thenAnswer(inv -> {
            order.setStatus("PAID");
            ledger.set(new OrderPaymentService.LedgerTotals(1000, 0));
            return null;
        });

        var dto = service.withdrawByConsumer(7L, "DT-1");

        assertEquals("RESOLVED", dto.status());
        // 实扣增量 = 净实收 1000 - 撤回前净实收 400 = 600（分）
        assertTrue(ticket.getOperatorNote().contains("CONSUMER_WITHDRAWN:CHARGED:600"));
        verify(settlementService, never()).confirmDisputedItems(any(), any());
    }

    @Test
    void withdraw_collectStillPending_keepsTicketOpen() {
        order("PENDING", 1000);
        when(unpaidOrderService.collectByUser(7L, "O-1", null)).thenReturn(null);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.withdrawByConsumer(7L, "DT-1"));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertEquals("OPEN", ticket.getStatus());
        verify(auditService, never()).appendLog(any(), eq("DISPUTE_WITHDRAW_BY_CONSUMER"),
                any(), any(), any());
    }

    @Test
    void withdraw_repeat_isIdempotent() {
        order("PAID", 1000);
        ledger.set(new OrderPaymentService.LedgerTotals(1000, 0));
        ticket.setStatus("RESOLVED");
        ticket.setOperatorNote("CONSUMER_WITHDRAWN:PAID");

        var dto = service.withdrawByConsumer(7L, "DT-1");

        assertEquals("RESOLVED", dto.status());
        verify(auditService, never()).appendLog(any(), any(), any(), any(), any());
        verify(settlementService, never()).confirmDisputedItems(any(), any());
        verify(unpaidOrderService, never()).collectByUser(any(), any(), any());
    }

    @Test
    void withdraw_nonOwner404AndResolved409AndNoBillBlocked() {
        order("DISPUTED", 1000);
        ledger.set(new OrderPaymentService.LedgerTotals(1000, 0));
        ResponseStatusException notOwner = assertThrows(ResponseStatusException.class,
                () -> service.withdrawByConsumer(8L, "DT-1"));
        assertEquals(HttpStatus.NOT_FOUND, notOwner.getStatusCode());

        ticket.setStatus("RESOLVED");
        ResponseStatusException resolved = assertThrows(ResponseStatusException.class,
                () -> service.withdrawByConsumer(7L, "DT-1"));
        assertEquals(HttpStatus.CONFLICT, resolved.getStatusCode());

        ticket.setStatus("OPEN");
        currentOrder.set(null);
        ResponseStatusException noBill = assertThrows(ResponseStatusException.class,
                () -> service.withdrawByConsumer(7L, "DT-1"));
        assertEquals(HttpStatus.CONFLICT, noBill.getStatusCode());
        verify(settlementService, never()).confirmDisputedItems(any(), any());
    }
}
