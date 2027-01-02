package com.aicabinet.trade.service;

import com.aicabinet.common.dto.DisputeTicketDto;
import com.aicabinet.common.dto.ResolveDisputeRequest;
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
import com.aicabinet.trade.recognition.RecognitionOutcome;
import com.aicabinet.trade.recognition.RecognizedItem;
import com.aicabinet.trade.storage.MinioVideoService;
import com.aicabinet.trade.support.MerchantPortalGuard;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class DisputeTicketSyncTest {

    static {
        // 批次B 争议裁决锁心跳续租用 LambdaUpdateWrapper<CabinetOrder>
        com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(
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
    @Mock SystemConfigService systemConfigService;
    @Mock NotificationService notificationService;

    private DisputeService service;

    @BeforeEach
    void setUp() {
        org.mockito.Mockito.lenient().doAnswer(inv -> {
            ShoppingSession s = inv.getArgument(0);
            SessionState t = inv.getArgument(1);
            s.setState(t);
            return null;
        }).when(sessionService).transition(any(), any());
        service = new DisputeService(disputeRepository, disputeMessageRepository, sessionRepository, orderRepository,
                settlementService, new ObjectMapper(), minioVideoService, jiangyiOrderVideoService, auditService,
                riskControlService,
                permissionService, merchantScopeService, merchantFeaturePackService, merchantPortalGuard, skuCatalogRepository,
                new DisputeSlaProperties(48, 12, null, false), userInfoRepository, opsExceptionService,
                fileAttachmentService, null, orderPaymentService, distributedLockService, systemConfigService, null,
                sessionService, metrics, null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "notificationService", notificationService);
        // V625 客服动钱守卫可选注入：fail-closed 要求单测装配
        CsMoneyGuardService guard = org.mockito.Mockito.mock(CsMoneyGuardService.class);
        org.mockito.Mockito.lenient().when(guard.reserve(any()))
                .thenReturn(CsMoneyGuardService.Permit.none());
        org.springframework.test.util.ReflectionTestUtils.setField(service, "csMoneyGuardService", guard);
        org.mockito.Mockito.lenient().when(distributedLockService.tryLock(anyString(), eq(60L), eq(5L)))
                .thenReturn(true);
        org.mockito.Mockito.lenient().when(fileAttachmentService.listDisputeEvidence(anyString()))
                .thenReturn(List.of());
        // P1-2（2026-12-31）：有效实收单源在 mock 下按同式实现 max(流水净额, 冻结实收−已退)，
        // 否则各用例 stub 的 netCompletedCents 会变成无用桩（STRICT_STUBS 报 UnnecessaryStubbing）。
        org.mockito.Mockito.lenient().when(orderPaymentService.effectivePaidNetCents(any()))
                .thenAnswer(inv -> {
                    CabinetOrder o = inv.getArgument(0);
                    if (o == null) {
                        return 0;
                    }
                    int charged = orderPaymentService.chargedCompletedCents(o.getOrderId());
                    int ledgerRefunded = orderPaymentService.refundedCompletedCents(o.getOrderId());
                    int ledgerNet = orderPaymentService.netCompletedCents(o.getOrderId());
                    int ledgerGross = charged > 0 ? charged : Math.max(0, ledgerNet + ledgerRefunded);
                    int gross = Math.max(Math.max(0, ledgerGross), Math.max(0, o.getPaidAmountCents()));
                    int refunded = Math.max(Math.max(0, ledgerRefunded), Math.max(0, o.getRefundedCents()));
                    return Math.max(0, gross - refunded);
                });
    }

    @Test
    void resolveFlows_keepChannelHttpOutsideOuterTransaction() throws Exception {
        assertNull(DisputeService.class.getMethod("resolveTicket", Long.class, String.class,
                ResolveDisputeRequest.class).getAnnotation(Transactional.class));
        assertNull(DisputeService.class.getMethod("resolveAsMerchant", Long.class, String.class,
                ResolveDisputeRequest.class).getAnnotation(Transactional.class));
        assertNotNull(DisputeService.class.getMethod("prepareResolveTicket", Long.class, String.class,
                ResolveDisputeRequest.class).getAnnotation(Transactional.class));
        assertNotNull(DisputeService.class.getMethod("prepareResolveAsMerchant", Long.class, String.class,
                ResolveDisputeRequest.class).getAnnotation(Transactional.class));
        assertNotNull(DisputeService.class.getMethod("finalizeResolveTicket", DisputeService.DisputeResolvePlan.class,
                com.aicabinet.common.dto.ResolveDisputeResultDto.class).getAnnotation(Transactional.class));
    }

    @Test
    void fileByConsumer_restockSession_rejectedBeforeTicketCreated() {
        // R20 P2-3：补货会话不得开消费者申诉单（user_id 是当班员工，结案会扣本人余额）
        ShoppingSession restock = new ShoppingSession();
        restock.setSessionId("S-RS-1");
        restock.setUserId(100000011L);
        restock.setDeviceId("CAB-001");
        restock.setState(SessionState.COMPLETED);
        restock.setReplenishmentTaskId(77L);
        when(sessionRepository.findByIdForUpdate("S-RS-1")).thenReturn(Optional.of(restock));

        ResponseStatusException ex = org.junit.jupiter.api.Assertions.assertThrows(
                ResponseStatusException.class,
                () -> service.fileByConsumer(100000011L,
                        new com.aicabinet.common.dto.FileDisputeRequest("S-RS-1", "少找货", null, null)));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        verify(disputeRepository, never()).save(any());
        verify(sessionRepository).findByIdForUpdate("S-RS-1");
        verify(sessionService, never()).transition(any(), any());
    }

    @Test
    void closeOpenTicketForSession_waive_marksTicketResolved() {
        DisputeTicket ticket = new DisputeTicket();
        ticket.setTicketId("D-TEST-001");
        ticket.setSessionId("S-TEST-001");
        ticket.setStatus("OPEN");
        ticket.setItems("[]");

        when(disputeRepository.findBySessionId("S-TEST-001")).thenReturn(Optional.of(ticket));
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-TEST-001");
        session.setUserId(555L);
        when(sessionRepository.findById("S-TEST-001")).thenReturn(Optional.of(session));

        service.closeOpenTicketForSession(10001L, "S-TEST-001", "WAIVE", null);

        ArgumentCaptor<DisputeTicket> captor = ArgumentCaptor.forClass(DisputeTicket.class);
        verify(disputeRepository).save(captor.capture());
        assertEquals("RESOLVED", captor.getValue().getStatus());
        assertEquals("[]", captor.getValue().getResolutionItems());
        verify(notificationService).notifyConsumer(eq(555L), eq("dispute_resolved"), anyMap(),
                eq("DISPUTE"), eq("D-TEST-001"));
        // WAIVE 不是驳回，不进风控驳回计数
        verify(riskControlService, never()).onDisputeRejected(any(), any());
    }

    @Test
    void resolveTicket_waive_syncsOpenOpsExceptions() {
        DisputeTicket ticket = new DisputeTicket();
        ticket.setTicketId("D-TEST-002");
        ticket.setSessionId("S-TEST-002");
        ticket.setStatus("OPEN");
        ticket.setItems("[]");

        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-TEST-002");
        session.setDeviceId("CAB-001");
        session.setState(SessionState.DISPUTED);

        when(disputeRepository.findByIdForUpdate("D-TEST-002")).thenReturn(Optional.of(ticket));
        when(sessionRepository.findById("S-TEST-002")).thenReturn(Optional.of(session));
        when(settlementService.waiveAndRefund(eq(session), anyBoolean())).thenReturn(0);

        service.resolveTicket(10001L, "D-TEST-002",
                new ResolveDisputeRequest(List.of(), "WAIVE", null, null, null, true)); // noVideoAck=true：session 无录像

        verify(opsExceptionService).resolveOpenForSession(eq(10001L), eq("S-TEST-002"),
                eq("争议结案(WAIVE)同步关闭异常"));
    }

    /** D1: KEEP 未入账争议单 → 无 charge；订单 DISPUTED+netPaid=0 → PENDING。 */
    @Test
    void resolveTicket_keep_unpaidDisputedOrder_alignsToPending_withoutCharge() {
        DisputeTicket ticket = new DisputeTicket();
        ticket.setTicketId("D-KEEP-1");
        ticket.setSessionId("S-KEEP-1");
        ticket.setStatus("OPEN");
        ticket.setItems("[{\"skuId\":\"SKU-A\",\"quantity\":1}]");

        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-KEEP-1");
        session.setUserId(555L);
        session.setDeviceId("CAB-001");
        session.setState(SessionState.DISPUTED);

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-KEEP-1");
        order.setSessionId("S-KEEP-1");
        order.setStatus("DISPUTED");
        order.setTotalAmountCents(700);

        when(disputeRepository.findByIdForUpdate("D-KEEP-1")).thenReturn(Optional.of(ticket));
        when(sessionRepository.findById("S-KEEP-1")).thenReturn(Optional.of(session));
        when(orderRepository.findBySessionId("S-KEEP-1")).thenReturn(Optional.of(order));
        when(orderPaymentService.netCompletedCents("O-KEEP-1")).thenReturn(0);
        when(disputeRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        when(orderRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        TransactionSynchronizationManager.initSynchronization();
        final com.aicabinet.common.dto.ResolveDisputeResultDto result;
        try {
            result = service.resolveTicket(10001L, "D-KEEP-1",
                    // V625：KEEP 裁决必须带具体理由（至少 4 字）
                    new ResolveDisputeRequest(List.of(), "KEEP", null, null, null, true,
                            null, null, "监控录像核对无误，维持原账单")); // noVideoAck=true：session 无录像
            // 售后通知不注册 afterCommit（NotificationService 自行提交后执行）；
            // 唯一注册的是裁决驳回风控计数（提交后才计，失败不阻断裁决）。
            assertEquals(1, TransactionSynchronizationManager.getSynchronizations().size());
            TransactionSynchronizationManager.getSynchronizations()
                    .forEach(org.springframework.transaction.support.TransactionSynchronization::afterCommit);
        } finally {
            TransactionSynchronizationManager.clearSynchronization();
        }

        assertEquals("KEEP", result.resolutionType());
        assertEquals(0, result.adjustmentCents());
        assertEquals("RESOLVED", ticket.getStatus());
        assertEquals(SessionState.COMPLETED, session.getState());
        assertEquals("PENDING", order.getStatus());
        verify(settlementService, never()).waiveAndRefund(any(), anyBoolean());
        verify(settlementService, never()).confirmDisputedItems(any(), any());
        verify(orderPaymentService, never()).chargeOrder(any());
        verify(opsExceptionService).resolveOpenForSession(eq(10001L), eq("S-KEEP-1"),
                eq("争议结案(KEEP)同步关闭异常"));
        // KEEP=裁决驳回 ⇒ 提交后风控驳回计数一次
        verify(riskControlService).onDisputeRejected(555L, "S-KEEP-1");
    }

    /** D6: 已退款订单禁止 reopen，防重复退。 */
    @Test
    void reopenTicket_refundedOrder_conflicts() {
        DisputeTicket ticket = new DisputeTicket();
        ticket.setTicketId("D-REOPEN-1");
        ticket.setSessionId("S-REOPEN-1");
        ticket.setStatus("RESOLVED");

        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-REOPEN-1");
        session.setDeviceId("CAB-001");

        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-REOPEN-1");
        order.setSessionId("S-REOPEN-1");
        order.setStatus("REFUNDED");

        when(disputeRepository.findByIdForUpdate("D-REOPEN-1")).thenReturn(Optional.of(ticket));
        when(sessionRepository.findById("S-REOPEN-1")).thenReturn(Optional.of(session));
        when(orderRepository.findBySessionId("S-REOPEN-1")).thenReturn(Optional.of(order));

        ResponseStatusException ex = org.junit.jupiter.api.Assertions.assertThrows(
                ResponseStatusException.class,
                () -> service.reopenTicket(10001L, "D-REOPEN-1", null));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        org.junit.jupiter.api.Assertions.assertTrue(ex.getReason().contains("已退款"));
        verify(disputeRepository, never()).save(any());
    }

    /** D4: 商户不可 ADJUST。 */
    @Test
    void resolveAsMerchant_adjust_rejected() {
        DisputeTicket ticket = new DisputeTicket();
        ticket.setTicketId("D-ADJ-1");
        ticket.setSessionId("S-ADJ-1");
        ticket.setStatus("OPEN");

        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-ADJ-1");
        session.setDeviceId("CAB-001");

        when(disputeRepository.findByIdForUpdate("D-ADJ-1")).thenReturn(Optional.of(ticket));
        when(sessionRepository.findById("S-ADJ-1")).thenReturn(Optional.of(session));

        ResponseStatusException ex = org.junit.jupiter.api.Assertions.assertThrows(
                ResponseStatusException.class,
                () -> service.resolveAsMerchant(20001L, "D-ADJ-1",
                        new ResolveDisputeRequest(
                                List.of(new ResolveDisputeRequest.ManualLineItem("SKU-A", 1)),
                                "ADJUST")));

        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, ex.getStatusCode());
        org.junit.jupiter.api.Assertions.assertTrue(ex.getReason().contains("商户结案仅支持"));
        verify(settlementService, never()).confirmDisputedItems(any(), any());
    }

    /** D4 附带：商户不可强抢他人认领。 */
    @Test
    void claimAsMerchant_cannotStealAssignee() {
        DisputeTicket ticket = new DisputeTicket();
        ticket.setTicketId("D-CLAIM-M");
        ticket.setSessionId("S-CLAIM-M");
        ticket.setStatus("OPEN");
        ticket.setAssignee("运营甲");

        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-CLAIM-M");
        session.setDeviceId("CAB-001");

        when(disputeRepository.findByIdForUpdate("D-CLAIM-M")).thenReturn(Optional.of(ticket));
        when(sessionRepository.findById("S-CLAIM-M")).thenReturn(Optional.of(session));
        when(userInfoRepository.findById(20002L)).thenReturn(Optional.empty());

        ResponseStatusException ex = org.junit.jupiter.api.Assertions.assertThrows(
                ResponseStatusException.class,
                () -> service.claimAsMerchant(20002L, "D-CLAIM-M"));

        assertEquals(org.springframework.http.HttpStatus.CONFLICT, ex.getStatusCode());
        org.junit.jupiter.api.Assertions.assertTrue(ex.getReason().contains("认领"));
        verify(disputeRepository, never()).save(any());
    }

    /** D5: 运营可强抢已认领工单。 */
    @Test
    void claimTicket_opsCanOverrideAssignee() {
        DisputeTicket ticket = new DisputeTicket();
        ticket.setTicketId("D-CLAIM-O");
        ticket.setSessionId("S-CLAIM-O");
        ticket.setStatus("OPEN");
        ticket.setAssignee("商户乙");

        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-CLAIM-O");
        session.setDeviceId("CAB-001");
        session.setState(SessionState.DISPUTED);

        com.aicabinet.trade.domain.UserInfo ops = new com.aicabinet.trade.domain.UserInfo();
        ops.setUserId(10001L);
        ops.setName("运营丙");

        when(disputeRepository.findByIdForUpdate("D-CLAIM-O")).thenReturn(Optional.of(ticket));
        when(sessionRepository.findById("S-CLAIM-O")).thenReturn(Optional.of(session));
        when(userInfoRepository.findById(10001L)).thenReturn(Optional.of(ops));
        when(disputeRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));

        var dto = service.claimTicket(10001L, "D-CLAIM-O");

        assertEquals("运营丙", ticket.getAssignee());
        assertEquals("运营丙", dto.assignee());
        verify(disputeRepository).save(ticket);
    }

    // ---------- 兜账 v2：CANCELLED 会话迟到识别自动转争议单（2026-11-12 真机事故）----------

    @Test
    void rescueCancelledSessionWithLateRecognition_createsDisputedTicket() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-RESCUE-001");
        session.setUserId(7L);
        session.setDeviceId("DEV-RESCUE-001");
        session.setState(SessionState.CANCELLED);
        when(sessionRepository.findByIdForUpdate("S-RESCUE-001")).thenReturn(Optional.of(session));
        when(disputeRepository.findBySessionId("S-RESCUE-001")).thenReturn(Optional.empty());
        when(disputeRepository.save(any())).thenAnswer(inv -> inv.getArgument(0));
        RecognitionOutcome late = new RecognitionOutcome("T-1",
                List.of(new RecognizedItem("SKU-A", 1, 1.0f)), 1.0f, false,
                "QUECTEL-EDGE-1.2", List.of("cola"));

        DisputeTicketDto dto = service.rescueCancelledSessionWithLateRecognition("S-RESCUE-001", late);

        assertEquals(SessionState.DISPUTED, session.getState(), "会话必须迁移到 DISPUTED（结案链入口）");
        ArgumentCaptor<DisputeTicket> captor = ArgumentCaptor.forClass(DisputeTicket.class);
        verify(disputeRepository).save(captor.capture());
        assertEquals("OPEN", captor.getValue().getStatus());
        assertTrue(captor.getValue().getItems().contains("SKU-A"), "识别明细必须入单（结案扣款依据）");
        assertNotNull(dto);
        assertEquals("S-RESCUE-001", dto.sessionId());
    }

    @Test
    void rescueCancelledSessionWithLateRecognition_notCancelled_returnsNull() {
        // 并发重复上报：后到者看到会话已被前一个上报救援（DISPUTED）⇒ 落空返回 null，不重复建单
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-RESCUE-002");
        session.setDeviceId("DEV-RESCUE-001");
        session.setState(SessionState.DISPUTED);
        when(sessionRepository.findByIdForUpdate("S-RESCUE-002")).thenReturn(Optional.of(session));
        RecognitionOutcome late = new RecognitionOutcome("T-2",
                List.of(new RecognizedItem("SKU-A", 1, 1.0f)), 1.0f, false, "v1", List.of());

        assertNull(service.rescueCancelledSessionWithLateRecognition("S-RESCUE-002", late));

        verify(sessionService, never()).transition(any(), any());
        verify(disputeRepository, never()).save(any());
    }

    // ---------- MA-513：商户详情下发录像核验判据 + 商户结案闸必须生效 ----------

    /**
     * MA-513：商户争议详情必须下发与 {@code validateVideoReviewGate} 同源的判据
     * （会话 {@code video_uri} 非空 ⇒ true；为空 ⇒ false），客户端不得用「有无可播地址」反推。
     */
    @Test
    void getMerchantDetail_videoReviewRequired_followsSessionVideoUri() {
        DisputeTicket ticket = new DisputeTicket();
        ticket.setTicketId("D-MA513");
        ticket.setSessionId("S-MA513");
        ticket.setStatus("OPEN");
        ticket.setItems("[]");

        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-MA513");
        session.setDeviceId("CAB-MA513");
        session.setState(SessionState.DISPUTED);
        session.setVideoUri("minio://bucket/clip.mp4");

        when(disputeRepository.findById("D-MA513")).thenReturn(Optional.of(ticket));
        when(sessionRepository.findById("S-MA513")).thenReturn(Optional.of(session));
        when(disputeMessageRepository.findByTicketIdOrderByCreatedAtAsc("D-MA513")).thenReturn(List.of());
        when(orderRepository.findBySessionId("S-MA513")).thenReturn(Optional.empty());
        when(minioVideoService.presignPlaybackUrl(any())).thenReturn(Optional.empty());
        when(jiangyiOrderVideoService.playByOrderNo("S-MA513")).thenReturn(List.of());

        assertEquals(Boolean.TRUE, service.getMerchantDetail(10001L, "D-MA513").videoReviewRequired(),
                "会话有录像 ⇒ 必须要求 videoReviewed");

        session.setVideoUri(null);
        assertEquals(Boolean.FALSE, service.getMerchantDetail(10001L, "D-MA513").videoReviewRequired(),
                "会话无录像 ⇒ 必须要求 noVideoAck");
    }

    @Test
    void getMerchantDetail_videoReviewRequired_trueWhenJiangyiLedgerHasPlayableVideo() {
        DisputeTicket ticket = new DisputeTicket();
        ticket.setTicketId("D-JY-VIDEO");
        ticket.setSessionId("S-JY-VIDEO");
        ticket.setStatus("OPEN");
        ticket.setItems("[]");
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-JY-VIDEO");
        session.setDeviceId("CAB-MA513");
        session.setState(SessionState.DISPUTED);
        // 将邑柜机不写 video_uri，但视频台账有可播分片 ⇒ 也算有录像
        when(disputeRepository.findById("D-JY-VIDEO")).thenReturn(Optional.of(ticket));
        when(sessionRepository.findById("S-JY-VIDEO")).thenReturn(Optional.of(session));
        when(disputeMessageRepository.findByTicketIdOrderByCreatedAtAsc("D-JY-VIDEO")).thenReturn(List.of());
        when(orderRepository.findBySessionId("S-JY-VIDEO")).thenReturn(Optional.empty());
        when(minioVideoService.presignPlaybackUrl(any())).thenReturn(Optional.empty());
        when(jiangyiOrderVideoService.hasPlayableVideo("S-JY-VIDEO")).thenReturn(true);

        assertEquals(Boolean.TRUE, service.getMerchantDetail(10001L, "D-JY-VIDEO").videoReviewRequired(),
                "将邑台账有可播分片 ⇒ 必须要求 videoReviewed");
    }

    @Test
    void validateVideoReviewGate_jiangyiLedgerVideoCountsAsHasVideo() {
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-JY-GATE");
        session.setState(SessionState.DISPUTED);
        when(jiangyiOrderVideoService.hasPlayableVideo("S-JY-GATE")).thenReturn(true);

        ResponseStatusException ex = org.junit.jupiter.api.Assertions.assertThrows(
                ResponseStatusException.class,
                () -> service.validateVideoReviewGate(session, null, true));
        assertEquals(400, ex.getStatusCode().value());
        assertTrue(ex.getReason().contains("存在录像"), ex.getReason());

        org.junit.jupiter.api.Assertions.assertDoesNotThrow(
                () -> service.validateVideoReviewGate(session, true, null));
    }

    /**
     * MA-513：商户结案不带录像核验字段必须 400 —— 闸对商户路径同样生效，
     * 不能只靠前端自觉（此前商户端从不传这两个字段 ⇒ KEEP/WAIVE/CONFIRM 全部 400，工单等超时免单）。
     */
    @Test
    void resolveAsMerchant_withoutVideoReviewFields_rejectedByGate() {
        DisputeTicket ticket = new DisputeTicket();
        ticket.setTicketId("D-MA513-R");
        ticket.setSessionId("S-MA513-R");
        ticket.setStatus("OPEN");
        ticket.setItems("[]");

        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-MA513-R");
        session.setDeviceId("CAB-MA513-R");
        session.setState(SessionState.DISPUTED);

        when(disputeRepository.findByIdForUpdate("D-MA513-R")).thenReturn(Optional.of(ticket));
        when(sessionRepository.findById("S-MA513-R")).thenReturn(Optional.of(session));

        ResponseStatusException ex = org.junit.jupiter.api.Assertions.assertThrows(
                ResponseStatusException.class,
                () -> service.resolveAsMerchant(10001L, "D-MA513-R",
                        new ResolveDisputeRequest(List.of(), "WAIVE")));

        assertEquals(400, ex.getStatusCode().value());
        assertTrue(ex.getReason().contains("无录像"), "必须点名缺的是无录像确认");
        verify(disputeRepository, never()).save(any());
    }
}
