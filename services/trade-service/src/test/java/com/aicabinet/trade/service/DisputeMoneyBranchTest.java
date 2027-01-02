package com.aicabinet.trade.service;

import com.aicabinet.common.constants.CabinetConstants;
import com.aicabinet.common.dto.OrderLineDto;
import com.aicabinet.common.dto.OrderRefundRequest;
import com.aicabinet.common.dto.ReopenDisputeRequest;
import com.aicabinet.common.enums.SessionState;
import com.aicabinet.trade.config.DisputeSlaProperties;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.DisputeTicket;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.DisputeMessageMapper;
import com.aicabinet.trade.mapper.DisputeTicketMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.mapper.SkuCatalogMapper;
import com.aicabinet.trade.mapper.UserInfoMapper;
import com.aicabinet.trade.metrics.CabinetMetrics;
import com.aicabinet.trade.storage.MinioVideoService;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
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

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 第三批聚焦补测（只补测试不改生产）：钉住 DisputeService 退款金额解析优先级/封顶、
 * 结案后订单状态对齐、重开争议防重复退款守卫、按行退款守卫与回库策略透传。
 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class DisputeMoneyBranchTest {

    static {
        TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                DisputeTicket.class);
        // 批次B 锁心跳续租用 LambdaUpdateWrapper<CabinetOrder>
        TableInfoHelper.initTableInfo(
                new org.apache.ibatis.builder.MapperBuilderAssistant(
                        new com.baomidou.mybatisplus.core.MybatisConfiguration(), ""),
                CabinetOrder.class);
    }

    @Mock DisputeTicketMapper disputeRepository;
    @Mock DisputeMessageMapper disputeMessageRepository;
    @Mock ShoppingSessionMapper sessionRepository;
    @Mock CabinetOrderMapper orderRepository;
    @Mock SettlementService settlementService;
    @Mock MinioVideoService minioVideoService;
    @Mock JiangyiOrderVideoService jiangyiOrderVideoService;
    @Mock AdminAuditService auditService;
    @Mock RiskControlService riskControlService;
    @Mock PermissionService permissionService;
    @Mock MerchantScopeService merchantScopeService;
    @Mock MerchantFeaturePackService merchantFeaturePackService;
    @Mock MerchantPortalGuard merchantPortalGuard;
    @Mock SkuCatalogMapper skuCatalogRepository;
    @Mock UserInfoMapper userInfoRepository;
    @Mock OpsExceptionService opsExceptionService;
    @Mock FileAttachmentService fileAttachmentService;
    @Mock OrderPaymentService orderPaymentService;
    @Mock DistributedLockService distributedLockService;
    @Mock SessionService sessionService;
    @Mock CabinetMetrics metrics;
    @Mock NotificationService notificationService;
    @Mock SystemConfigService systemConfigService;

    private DisputeService service;

    @BeforeEach
    void setUp() {
        lenient().doAnswer(inv -> {
            ShoppingSession s = inv.getArgument(0);
            SessionState target = inv.getArgument(1);
            s.setState(target);
            return null;
        }).when(sessionService).transition(any(), any());
        service = new DisputeService(disputeRepository, disputeMessageRepository, sessionRepository, orderRepository,
                settlementService, new ObjectMapper(), minioVideoService, jiangyiOrderVideoService, auditService,
                riskControlService, permissionService, merchantScopeService, merchantFeaturePackService,
                merchantPortalGuard, skuCatalogRepository, new DisputeSlaProperties(48, 12, null, false),
                userInfoRepository, opsExceptionService, fileAttachmentService, mock(RefundPolicyService.class),
                orderPaymentService, distributedLockService, systemConfigService, null,
                sessionService, metrics, null);
        ReflectionTestUtils.setField(service, "self", service);
        ReflectionTestUtils.setField(service, "notificationService", notificationService);
        // V625 客服动钱守卫可选注入：fail-closed 要求单测装配
        CsMoneyGuardService guard = mock(CsMoneyGuardService.class);
        lenient().when(guard.reserve(any())).thenReturn(CsMoneyGuardService.Permit.none());
        ReflectionTestUtils.setField(service, "csMoneyGuardService", guard);
        lenient().when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(true);
        lenient().when(settlementService.runWithSessionSettleLock(anyString(), any()))
                .thenAnswer(inv -> ((java.util.function.Supplier<?>) inv.getArgument(1)).get());
        lenient().when(fileAttachmentService.listDisputeEvidence(anyString())).thenReturn(List.of());
        lenient().when(systemConfigService.getInt(anyString(), anyInt())).thenReturn(48);
        // P1-2（2026-12-31）：有效实收单源在 mock 下按同式实现 max(流水净额, 冻结实收−已退)，
        // 避免单测口径与 OrderPaymentLedgerService.effectivePaidNetCents 漂移。
        lenient().when(orderPaymentService.effectivePaidNetCents(any())).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            if (o == null) {
                return 0;
            }
            // A（2026-12-31 第三轮复审）：单源 = max(0, max(流水毛额, 冻结实收) − max(流水退款, 订单列已退))
            // —— 必须扣「订单列已退」的 excess（流水无 REFUND 行时旧口径会多算）。
            int charged = orderPaymentService.chargedCompletedCents(o.getOrderId());
            int ledgerRefunded = orderPaymentService.refundedCompletedCents(o.getOrderId());
            int ledgerNet = orderPaymentService.netCompletedCents(o.getOrderId());
            int ledgerGross = charged > 0 ? charged : Math.max(0, ledgerNet + ledgerRefunded);
            int gross = Math.max(Math.max(0, ledgerGross), Math.max(0, o.getPaidAmountCents()));
            int refunded = Math.max(Math.max(0, ledgerRefunded), Math.max(0, o.getRefundedCents()));
            return Math.max(0, gross - refunded);
        });

        // P1-4（2026-12-31 复审）：全额退款判定委托桩（同式实现：毛额收过钱且已退 ≥ 毛额）
        lenient().when(orderPaymentService.fullyRefunded(any())).thenAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            if (o == null) {
                return false;
            }
            int gross = Math.max(o.getPaidAmountCents(),
                    Math.max(0, orderPaymentService.chargedCompletedCents(o.getOrderId())));
            int refunded = Math.max(o.getRefundedCents(),
                    Math.max(0, orderPaymentService.refundedCompletedCents(o.getOrderId())));
            return gross > 0 && refunded >= gross;
        });
        lenient().when(orderPaymentService.historicalBaseCents(anyString())).thenReturn(0);

    }

    private static CabinetOrder order(String id, String sessionId, String status, int total) {
        CabinetOrder o = new CabinetOrder();
        o.setOrderId(id);
        o.setSessionId(sessionId);
        o.setUserId(90001L);
        o.setDeviceId("CAB-BR-1");
        o.setStatus(status);
        o.setTotalAmountCents(total);
        return o;
    }

    @Test
    void resolveBilledAmountCents_chargedOriginalTotalFallbackChain() {
        assertNull(service.resolveBilledAmountCents(null));

        CabinetOrder o = order("O-B1", "S-B1", "PAID", 300);
        o.setOriginalAmountCents(500);
        when(orderPaymentService.chargedCompletedCents("O-B1")).thenReturn(450);
        assertEquals(450, service.resolveBilledAmountCents(o), "流水实收优先");

        when(orderPaymentService.chargedCompletedCents("O-B1")).thenReturn(0);
        assertEquals(500, service.resolveBilledAmountCents(o), "无流水回落 originalAmount");

        o.setOriginalAmountCents(0);
        assertEquals(300, service.resolveBilledAmountCents(o), "原价为 0 回落 total");

        o.setTotalAmountCents(-10);
        assertNull(service.resolveBilledAmountCents(o), "全 0 或负数返回 null 而非 0");
    }

    @Test
    void resolveRefundedAmountCents_capsByChargedAndFallsBackForRefundedStatus() {
        assertNull(service.resolveRefundedAmountCents(null));

        CabinetOrder o = order("O-R1", "S-R1", "PAID", 1000);
        o.setRefundedCents(800);
        when(orderPaymentService.refundedCompletedCents("O-R1")).thenReturn(600);
        assertEquals(600, service.resolveRefundedAmountCents(o), "退款流水汇总优先于订单列");

        when(orderPaymentService.refundedCompletedCents("O-R1")).thenReturn(0);
        when(orderPaymentService.chargedCompletedCents("O-R1")).thenReturn(500);
        assertEquals(500, service.resolveRefundedAmountCents(o),
                "流水汇总为 0 回落订单 refundedCents，但不得超实收（min(800,500)=500）");

        when(orderPaymentService.chargedCompletedCents("O-R1")).thenReturn(0);
        assertEquals(800, service.resolveRefundedAmountCents(o), "无实收记录时按订单已退值");

        o.setRefundedCents(0);
        assertNull(service.resolveRefundedAmountCents(o), "非 REFUNDED 且无退款金额 → null");

        o.setStatus("REFUNDED");
        o.setOriginalAmountCents(900);
        o.setTotalAmountCents(1000);
        assertEquals(900, service.resolveRefundedAmountCents(o), "REFUNDED 无退款列时按原价兜底");

        o.setOriginalAmountCents(0);
        assertEquals(1000, service.resolveRefundedAmountCents(o), "原价 0 用 total 兜底");

        o.setTotalAmountCents(0);
        assertNull(service.resolveRefundedAmountCents(o));
    }

    @Test
    void sumLineAmountCents_ignoresNullAndNegativeAndReturnsNullForZero() {
        Integer zero = ReflectionTestUtils.invokeMethod(service, "sumLineAmountCents",
                (Object) List.of(new OrderLineDto("A", "a", 1, 0, 0, null)));
        assertNull(zero, "合计为 0 返回 null 而非 0");

        Integer negative = ReflectionTestUtils.invokeMethod(service, "sumLineAmountCents",
                (Object) List.of(new OrderLineDto("A", "a", 1, -5, -50, null)));
        assertNull(negative);

        Integer sum = ReflectionTestUtils.invokeMethod(service, "sumLineAmountCents",
                (Object) Arrays.asList(
                        new OrderLineDto("A", "a", 1, 100, 100, null),
                        null,
                        new OrderLineDto("B", "b", 1, 200, 250, null)));
        assertEquals(350, sum);

        assertNull(ReflectionTestUtils.invokeMethod(service, "sumLineAmountCents", (Object) null));
        assertNull(ReflectionTestUtils.invokeMethod(service, "sumLineAmountCents", (Object) List.of()));
    }

    private void invokeAlign(CabinetOrder o, String type) {
        ReflectionTestUtils.invokeMethod(service, "alignOrderStatusAfterDisputeResolve", o, type);
    }

    @Test
    void alignOrderStatusAfterResolve_nonDisputedIgnoredAndWaiveMarksRefunded() {
        CabinetOrder paid = order("O-A1", "S-A1", "PAID", 500);
        invokeAlign(paid, "WAIVE");
        assertEquals("PAID", paid.getStatus(), "非 DISPUTED 不动");
        verify(orderRepository, never()).save(any());

        CabinetOrder disputed = order("O-A2", "S-A2", "DISPUTED", 500);
        Instant existingRefundAt = Instant.parse("2026-12-20T08:00:00Z");
        disputed.setRefundedAt(existingRefundAt);
        invokeAlign(disputed, "WAIVE");
        assertEquals("REFUNDED", disputed.getStatus());
        assertEquals(existingRefundAt, disputed.getRefundedAt(), "已有退款时间不得被覆盖");
        verify(orderRepository).save(disputed);
    }

    @Test
    void alignOrderStatusAfterResolve_netPaidBranches() {
        CabinetOrder unpaidPending = order("O-U1", "S-U1", "DISPUTED", 500);
        when(orderPaymentService.netCompletedCents("O-U1")).thenReturn(0);
        invokeAlign(unpaidPending, "ADJUST");
        assertEquals("PENDING", unpaidPending.getStatus(), "结案时净入账≤0且应收>0 ⇒ PENDING（不得标已付）");

        CabinetOrder zeroDue = order("O-U2", "S-U2", "DISPUTED", 0);
        when(orderPaymentService.netCompletedCents("O-U2")).thenReturn(0);
        invokeAlign(zeroDue, "KEEP");
        assertEquals("PAID", zeroDue.getStatus(), "应收已被调整为 0 ⇒ 结清 PAID");

        // P1-3（2026-12-31）：部分支付（毛额 300 < 应付 500）+ 部分退款落 PARTIAL_REFUNDED 会把
        // 差额锁死（该状态不能补缴）⇒ 毛额没付足一律保持 PENDING 保留补缴入口。
        CabinetOrder partialPaidPartialRefund = order("O-P1", "S-P1", "DISPUTED", 500);
        partialPaidPartialRefund.setRefundedCents(200);
        when(orderPaymentService.netCompletedCents("O-P1")).thenReturn(300);
        when(orderPaymentService.chargedCompletedCents("O-P1")).thenReturn(300);
        invokeAlign(partialPaidPartialRefund, "ADJUST");
        assertEquals("PENDING", partialPaidPartialRefund.getStatus(),
                "毛额未付足（300<500）时不得落 PARTIAL_REFUNDED，差额要能继续补缴");

        // 对照：毛额付足过（500）再退 200 ⇒ 净 300 < 500 ⇒ PARTIAL_REFUNDED
        CabinetOrder partialRefundedGrossCovered = order("O-P2", "S-P2", "DISPUTED", 500);
        partialRefundedGrossCovered.setRefundedCents(200);
        when(orderPaymentService.netCompletedCents("O-P2")).thenReturn(300);
        when(orderPaymentService.chargedCompletedCents("O-P2")).thenReturn(500);
        invokeAlign(partialRefundedGrossCovered, "ADJUST");
        assertEquals("PARTIAL_REFUNDED", partialRefundedGrossCovered.getStatus(),
                "毛额付足后退一部分 ⇒ PARTIAL_REFUNDED");

        CabinetOrder fullPaid = order("O-F1", "S-F1", "DISPUTED", 500);
        fullPaid.setRefundedCents(0);
        when(orderPaymentService.netCompletedCents("O-F1")).thenReturn(500);
        invokeAlign(fullPaid, "KEEP");
        assertEquals("PAID", fullPaid.getStatus());
    }

    /**
     * P1-4（2026-12-31 复审）：已全额退款（净实收 0）的争议单结案后必须落 REFUNDED，
     * 不得落 PENDING（落 PENDING 会让 /pay 再扣一次）。
     */
    @Test
    void alignOrderStatusAfterResolve_fullyRefunded_setsRefundedNotPending() {
        CabinetOrder fullyRefunded = order("O-FR1", "S-FR1", "DISPUTED", 300);
        fullyRefunded.setPaidAmountCents(300);
        fullyRefunded.setRefundedCents(300);
        when(orderPaymentService.netCompletedCents("O-FR1")).thenReturn(0);
        when(orderPaymentService.chargedCompletedCents("O-FR1")).thenReturn(300);
        when(orderPaymentService.refundedCompletedCents("O-FR1")).thenReturn(300);
        invokeAlign(fullyRefunded, "KEEP");
        assertEquals("REFUNDED", fullyRefunded.getStatus(),
                "全额退款单不得落 PENDING（否则可再次扣款）");
    }

    /**
     * P0-2（2026-12-31）：无 payment_operation 流水的历史已付单（paid_amount_cents=300 已冻结实收）
     * 撤回/结案对齐必须以实际支付事实为准恢复 PAID，不得错置回 PENDING（否则 pending-count+1
     * 且 /pay 可再扣一次）；真未付单仍 PENDING；部分支付（0<已付<应付）仍待补 PENDING。
     */
    @Test
    void alignOrderStatusAfterResolve_historicalPaidWithoutLedger_restoresPaid() {
        CabinetOrder historicalPaid = order("O-H1", "S-H1", "DISPUTED", 300);
        historicalPaid.setPaidAmountCents(300);
        when(orderPaymentService.netCompletedCents("O-H1")).thenReturn(0);
        invokeAlign(historicalPaid, "KEEP");
        assertEquals("PAID", historicalPaid.getStatus(),
                "unlocked historical paid order must restore PAID via paid_amount_cents fallback");

        CabinetOrder trulyUnpaid = order("O-H2", "S-H2", "DISPUTED", 300);
        when(orderPaymentService.netCompletedCents("O-H2")).thenReturn(0);
        invokeAlign(trulyUnpaid, "KEEP");
        assertEquals("PENDING", trulyUnpaid.getStatus(), "true unpaid stays PENDING");

        CabinetOrder partialHistorical = order("O-H3", "S-H3", "DISPUTED", 1000);
        partialHistorical.setPaidAmountCents(400);
        when(orderPaymentService.netCompletedCents("O-H3")).thenReturn(0);
        invokeAlign(partialHistorical, "KEEP");
        assertEquals("PENDING", partialHistorical.getStatus(), "partial paid still owes remainder");

        CabinetOrder partialLedger = order("O-H4", "S-H4", "DISPUTED", 1000);
        when(orderPaymentService.netCompletedCents("O-H4")).thenReturn(400);
        invokeAlign(partialLedger, "KEEP");
        assertEquals("PENDING", partialLedger.getStatus(), "partial ledger net stays PENDING");

        CabinetOrder partialRefundedHistorical = order("O-H5", "S-H5", "DISPUTED", 300);
        partialRefundedHistorical.setPaidAmountCents(300);
        partialRefundedHistorical.setRefundedCents(100);
        when(orderPaymentService.netCompletedCents("O-H5")).thenReturn(0);
        invokeAlign(partialRefundedHistorical, "KEEP");
        assertEquals("PARTIAL_REFUNDED", partialRefundedHistorical.getStatus());
    }

    private DisputeTicket resolvedTicket(String id, String sessionId, String status) {
        DisputeTicket t = new DisputeTicket();
        t.setTicketId(id);
        t.setSessionId(sessionId);
        t.setStatus(status);
        t.setCategory("RECOGNITION");
        t.setPriority("MEDIUM");
        t.setItems("[]");
        t.setResolutionItems("[]");
        t.setCreatedAt(Instant.now().minus(2, ChronoUnit.HOURS));
        return t;
    }

    private void stubReopenTicketContext(DisputeTicket t, ShoppingSession s) {
        when(disputeRepository.findById(t.getTicketId())).thenReturn(Optional.of(t));
        when(disputeRepository.findByIdForUpdate(t.getTicketId())).thenReturn(Optional.of(t));
        when(sessionRepository.findById(s.getSessionId())).thenReturn(Optional.of(s));
    }

    @Test
    void reopenTicket_openTicketIsIdempotentAndUnknownStatusRejected() {
        DisputeTicket open = resolvedTicket("D-RO1", "S-RO1", "OPEN");
        ShoppingSession s1 = new ShoppingSession();
        s1.setSessionId("S-RO1");
        s1.setDeviceId("CAB-BR-1");
        s1.setState(SessionState.DISPUTED);
        stubReopenTicketContext(open, s1);

        var dto = service.reopenTicket(1L, "D-RO1", null);
        assertNotNull(dto);
        verify(sessionService, never()).transition(any(), any());
        verify(disputeRepository, never()).update(isNull(), any());

        DisputeTicket weird = resolvedTicket("D-RO2", "S-RO2", "ARCHIVED");
        ShoppingSession s2 = new ShoppingSession();
        s2.setSessionId("S-RO2");
        s2.setDeviceId("CAB-BR-1");
        s2.setState(SessionState.COMPLETED);
        stubReopenTicketContext(weird, s2);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.reopenTicket(1L, "D-RO2", null));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void reopenTicket_alreadyRefundedOrderIsHardBlockedToPreventDoubleRefund() {
        DisputeTicket t = resolvedTicket("D-RO3", "S-RO3", "RESOLVED");
        ShoppingSession s = new ShoppingSession();
        s.setSessionId("S-RO3");
        s.setDeviceId("CAB-BR-1");
        s.setState(SessionState.COMPLETED);
        stubReopenTicketContext(t, s);
        CabinetOrder refunded = order("O-RO3", "S-RO3", "REFUNDED", 500);
        when(orderRepository.findBySessionId("S-RO3")).thenReturn(Optional.of(refunded));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.reopenTicket(1L, "D-RO3", new ReopenDisputeRequest("复查", null)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("已退款订单不可重新打开争议"));
        assertEquals("RESOLVED", t.getStatus(), "拒绝后工单状态不得被改成 OPEN");
        verify(disputeRepository, never()).update(isNull(), any());
        verify(sessionService, never()).transition(any(), any());
    }

    @Test
    void reopenTicket_reopensClosedTicketAlignsOrderAndRefreshesExpiredSla() {
        DisputeTicket t = resolvedTicket("D-RO4", "S-RO4", "CLOSED");
        t.setClosedAt(Instant.now().minus(1, ChronoUnit.HOURS));
        t.setSlaDueAt(Instant.now().minus(30, ChronoUnit.MINUTES));
        ShoppingSession s = new ShoppingSession();
        s.setSessionId("S-RO4");
        s.setDeviceId("CAB-BR-1");
        s.setState(SessionState.COMPLETED);
        stubReopenTicketContext(t, s);
        CabinetOrder paidOrder = order("O-RO4", "S-RO4", "COMPLETED", 500);
        when(orderRepository.findBySessionId("S-RO4")).thenReturn(Optional.of(paidOrder));

        var dto = service.reopenTicket(1L, "D-RO4", new ReopenDisputeRequest("  复核新证据  ", "high"));

        assertNotNull(dto);
        assertEquals("OPEN", t.getStatus());
        assertNull(t.getClosedAt(), "重开后 closedAt 必须清空");
        assertNotNull(t.getReopenedAt());
        assertTrue(t.getSlaDueAt().isAfter(Instant.now()), "过期 SLA 必须刷新到未来");
        assertEquals("DISPUTED", paidOrder.getStatus(), "PAID/COMPLETED 订单重开争议后回到 DISPUTED");
        verify(orderRepository).save(paidOrder);
        verify(sessionService).transition(s, SessionState.DISPUTED);
        verify(disputeRepository).update(isNull(), any());
        verify(auditService).appendLog(eq(1L), eq("DISPUTE_REOPEN"), anyString(), eq("D-RO4"), anyString());
    }

    @Test
    void reopenTicket_preservesFutureSlaAndLeavesPartialRefundedOrderStatusUntouched() {
        DisputeTicket t = resolvedTicket("D-RO5", "S-RO5", "RESOLVED");
        Instant futureSla = Instant.now().plus(5, ChronoUnit.HOURS);
        t.setSlaDueAt(futureSla);
        ShoppingSession s = new ShoppingSession();
        s.setSessionId("S-RO5");
        s.setDeviceId("CAB-BR-1");
        s.setState(SessionState.COMPLETED);
        stubReopenTicketContext(t, s);
        CabinetOrder partial = order("O-RO5", "S-RO5", "PARTIAL_REFUNDED", 300);
        when(orderRepository.findBySessionId("S-RO5")).thenReturn(Optional.of(partial));

        service.reopenTicket(1L, "D-RO5", new ReopenDisputeRequest("重审", null));

        assertEquals(futureSla, t.getSlaDueAt(), "未过期的 SLA 不重置");
        assertEquals("PARTIAL_REFUNDED", partial.getStatus(),
                "PARTIAL_REFUNDED 不在 PAID/COMPLETED 分支内，不能被重开硬改状态");
        verify(orderRepository, never()).save(any());
    }

    private CabinetOrder partialOrderContext(String status) {
        CabinetOrder o = order("O-PR-1", "S-PR-1", status, 1000);
        o.setPayChannel("WECHAT");
        ShoppingSession s = new ShoppingSession();
        s.setSessionId("S-PR-1");
        s.setOrderId(o.getOrderId());
        s.setDeviceId("CAB-BR-1");
        s.setUserId(90001L);
        s.setState(SessionState.DISPUTED);
        when(orderRepository.findById(o.getOrderId())).thenReturn(Optional.of(o));
        when(orderRepository.findByIdForUpdate(o.getOrderId())).thenReturn(Optional.of(o));
        when(sessionRepository.findById("S-PR-1")).thenReturn(Optional.of(s));
        return o;
    }

    private static OrderRefundRequest partialReq(String reason, String clientRefundId, Boolean restore) {
        return new OrderRefundRequest(reason, null, restore,
                List.of(new OrderRefundRequest.PartialRefundLine("SKU-A", 1, null)), clientRefundId);
    }

    @Test
    void executePartialRefund_rejectsStatusShortReasonAndBadClientRefundId() {
        CabinetOrder alreadyRefunded = partialOrderContext("REFUNDED");
        ResponseStatusException e1 = assertThrows(ResponseStatusException.class, () -> service.refundByOperator(
                1L, alreadyRefunded.getOrderId(), partialReq("质量问题退货", "CR-12345678", null)));
        assertEquals(HttpStatus.CONFLICT, e1.getStatusCode());
        assertEquals("订单已退款", e1.getReason());

        CabinetOrder pending = partialOrderContext("PENDING");
        ResponseStatusException e2 = assertThrows(ResponseStatusException.class, () -> service.refundByOperator(
                1L, pending.getOrderId(), partialReq("质量问题退货", "CR-12345678", null)));
        assertEquals(HttpStatus.CONFLICT, e2.getStatusCode());
        assertEquals("当前订单状态不可退款", e2.getReason());

        CabinetOrder paid = partialOrderContext("PAID");
        ResponseStatusException e3 = assertThrows(ResponseStatusException.class, () -> service.refundByOperator(
                1L, paid.getOrderId(), partialReq("短", "CR-12345678", null)));
        assertEquals(HttpStatus.BAD_REQUEST, e3.getStatusCode());
        assertTrue(e3.getReason().contains("至少 4 字"));

        ResponseStatusException e4 = assertThrows(ResponseStatusException.class, () -> service.refundByOperator(
                1L, paid.getOrderId(), partialReq("商品质量问题", "bad id!", null)));
        assertEquals(HttpStatus.BAD_REQUEST, e4.getStatusCode());
        assertTrue(e4.getReason().contains("请求标识"));

        verify(settlementService, never()).partialRefund(
                any(), anyList(), eq(true), anyString(), anyString(), any(), any());
        verify(settlementService, never()).partialRefund(
                any(), anyList(), eq(false), anyString(), anyString(), any(), any());
    }

    @Test
    void executePartialRefund_lockBusy_returnsConflictWithoutTouchingSettlement() {
        partialOrderContext("PAID");
        when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L))).thenReturn(false);
        ResponseStatusException ex = assertThrows(ResponseStatusException.class, () -> service.refundByOperator(
                1L, "O-PR-1", partialReq("商品质量问题", "CR-12345678", null)));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        assertTrue(ex.getReason().contains("订单支付处理中"));
        verify(settlementService, never()).partialRefund(
                any(), anyList(), eq(true), anyString(), anyString(), any(), any());
        verify(settlementService, never()).partialRefund(
                any(), anyList(), eq(false), anyString(), anyString(), any(), any());
    }

    @Test
    void executePartialRefund_policyInfersNoRestoreForQuality_andFullOutcomeClosesSession() {
        CabinetOrder o = partialOrderContext(CabinetConstants.ORDER_STATUS_DISPUTED);
        var outcome = new SettlementService.PartialRefundResult(600, "REFUNDED", true);
        when(settlementService.partialRefund(eq(o), anyList(), eq(false), eq("商品质量有问题"),
                eq("CR-12345678"), any(), any()))
                .thenReturn(outcome);

        var result = service.refundByOperator(1L, o.getOrderId(), partialReq(" 商品质量有问题 ", "CR-12345678", null));

        assertEquals("REFUNDED", result.status());
        assertEquals(600, result.refundedCents());
        assertTrue(result.inventoryRestored());
        assertTrue(result.message().contains("退款成功") && result.message().contains("含回库行"), result.message());
        assertTrue(result.message().contains("6.00"), "金额展示必须为元（分/100）: " + result.message());
        verify(sessionService).transition(any(ShoppingSession.class), eq(SessionState.COMPLETED));
        verify(notificationService).notifyRefundAfterCommit(eq(90001L), eq(o.getOrderId()), eq(600), eq(true),
                anyString());
    }

    @Test
    void executePartialRefund_c15NoKeywordInference_keepsSessionOpenWhenPartial() {
        CabinetOrder o = partialOrderContext("PAID");
        var outcome = new SettlementService.PartialRefundResult(500, "PARTIAL_REFUNDED", false);
        // C15：文案不参与回库判定，未传 reasonCode/restoreInventory 时运营侧默认 false
        when(settlementService.partialRefund(eq(o), anyList(), eq(false), eq("没拿这个商品"),
                eq("CR-87654321"), any(), any()))
                .thenReturn(outcome);

        var result = service.refundByOperator(1L, o.getOrderId(), partialReq("没拿这个商品", "CR-87654321", null));

        assertEquals("PARTIAL_REFUNDED", result.status());
        assertEquals(500, result.refundedCents());
        assertTrue(result.message().contains("部分退款成功") && result.message().contains("未回库/仅退款"),
                result.message());
        verify(sessionService, never()).transition(any(), eq(SessionState.COMPLETED));
        verify(notificationService).notifyRefundAfterCommit(eq(90001L), eq(o.getOrderId()), eq(500), eq(true),
                anyString());
    }
}
