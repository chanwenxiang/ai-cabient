package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.MerchantSettlementBill;
import com.aicabinet.trade.domain.MerchantSettlementBillAdjustment;
import com.aicabinet.trade.domain.OrderRevenueSplit;
import com.aicabinet.trade.dto.SettlementBillAdjustmentDtos.CreateRequest;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.MerchantSettlementBillAdjustmentAuditMapper;
import com.aicabinet.trade.mapper.MerchantSettlementBillAdjustmentMapper;
import com.aicabinet.trade.mapper.MerchantSettlementBillMapper;
import com.baomidou.mybatisplus.core.MybatisConfiguration;
import com.baomidou.mybatisplus.core.metadata.TableInfoHelper;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import org.apache.ibatis.builder.MapperBuilderAssistant;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** MA-487：跨月退款、幂等、审批门禁、租户归属与汇总口径。 */
@ExtendWith(MockitoExtension.class)
class MerchantSettlementBillAdjustmentServiceTest {
    static {
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                MerchantSettlementBillAdjustment.class);
        TableInfoHelper.initTableInfo(new MapperBuilderAssistant(new MybatisConfiguration(), ""),
                MerchantSettlementBill.class);
    }

    @Mock MerchantSettlementBillMapper billRepository;
    @Mock MerchantSettlementBillAdjustmentMapper adjustmentRepository;
    @Mock MerchantSettlementBillAdjustmentAuditMapper auditRepository;
    @Mock CabinetOrderMapper orderRepository;
    @Mock PermissionService permissionService;
    @Mock MerchantScopeService merchantScopeService;
    @Mock ApprovalWorkflowService approvalWorkflowService;
    @Mock AdminAuditService adminAuditService;
    @Mock DistributedLockService distributedLockService;
    private MerchantSettlementBillAdjustmentService service;

    @BeforeEach
    void setUp() {
        service = new MerchantSettlementBillAdjustmentService(billRepository, adjustmentRepository,
                auditRepository, orderRepository, permissionService, merchantScopeService,
                approvalWorkflowService, adminAuditService, distributedLockService);
        lenient().when(distributedLockService.tryLock(anyString(), anyLong(), anyLong())).thenReturn(true);
    }

    private MerchantSettlementBill confirmedBill() {
        MerchantSettlementBill bill = new MerchantSettlementBill();
        bill.setBillNo("SB202609-M1");
        bill.setMerchantId("M1");
        bill.setPeriodMonth(LocalDate.of(2026, 9, 1));
        bill.setStatus("CONFIRMED");
        bill.setGrossCents(1000);
        bill.setPlatformCents(100);
        bill.setMerchantCents(900);
        return bill;
    }

    private CreateRequest request(String key) {
        return new CreateRequest("SB202609-M1", key, "MANUAL", "ticket-1",
                -1000L, -100L, -900L, "跨月退款冲正", null);
    }

    private void givenConfirmedBill() {
        when(billRepository.selectList(any())).thenReturn(List.of(confirmedBill()));
    }

    private void captureInsert() {
        when(adjustmentRepository.insert(any())).thenAnswer(inv -> {
            inv.getArgument(0, MerchantSettlementBillAdjustment.class).setAdjustmentId(1L);
            return 1;
        });
    }

    @Test
    void recordOrderChange_confirmedSeptemberBill_octoberRefundCreatesTraceableAdjustment() {
        givenConfirmedBill();
        captureInsert();
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-1");
        order.setCreatedAt(Instant.parse("2026-09-15T00:00:00Z"));
        when(orderRepository.findById("O-1")).thenReturn(Optional.of(order));
        when(adjustmentRepository.findByMerchantAndKey("M1", "S1:full:0")).thenReturn(Optional.empty());
        OrderRevenueSplit before = new OrderRevenueSplit();
        before.setSplitId("S1");
        before.setMerchantId("M1");
        before.setGrossCents(1000);
        before.setPlatformCents(100);
        before.setMerchantCents(900);

        // 退款发生在 10 月，但账期必须仍归属订单创建月 9 月。
        var item = service.recordOrderChange("O-1", before, 0, 0, 0, true);

        assertEquals("SB202609-M1", item.billNo());
        assertEquals(LocalDate.of(2026, 9, 1), item.periodMonth());
        assertEquals(-900, item.merchantDeltaCents());
        assertEquals("REFUND", item.sourceType());
        assertEquals("PENDING", item.status());
        // 带符号登记（负数=扣减）：方向落 signed_amount_cents，分级在工作流内取绝对值
        verify(approvalWorkflowService).startBusinessRequired(eq("SETTLEMENT_BILL_ADJUSTMENT"),
                eq("1"), eq(0L), anyString(), eq(-900L));
        verify(distributedLockService).tryLock("settlement-bill:rebuild:2026-09", 120L, 5L);
        verify(billRepository, never()).update(any(MerchantSettlementBill.class), any());
    }

    @Test
    void recordOrderChange_unconfirmedBill_doesNotBlockRefundOrCreateAdjustment() {
        MerchantSettlementBill bill = confirmedBill();
        bill.setStatus("PENDING");
        when(billRepository.selectList(any())).thenReturn(List.of(bill));
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-1");
        order.setCreatedAt(Instant.parse("2026-09-15T00:00:00Z"));
        when(orderRepository.findById("O-1")).thenReturn(Optional.of(order));
        OrderRevenueSplit before = new OrderRevenueSplit();
        before.setSplitId("S1");
        before.setMerchantId("M1");
        before.setGrossCents(1000);
        before.setPlatformCents(100);
        before.setMerchantCents(900);

        assertNull(service.recordOrderChange("O-1", before, 0, 0, 0, true));

        verifyNoInteractions(adjustmentRepository, approvalWorkflowService);
    }

    @Test
    void recordOrderChange_sameRefundReplay_doesNotCreateSecondAdjustment() {
        givenConfirmedBill();
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-1");
        order.setCreatedAt(Instant.parse("2026-09-15T00:00:00Z"));
        when(orderRepository.findById("O-1")).thenReturn(Optional.of(order));
        OrderRevenueSplit before = new OrderRevenueSplit();
        before.setSplitId("S1");
        before.setMerchantId("M1");
        before.setGrossCents(1000);
        before.setPlatformCents(100);
        before.setMerchantCents(900);
        MerchantSettlementBillAdjustment existing = new MerchantSettlementBillAdjustment();
        existing.setAdjustmentId(7L);
        existing.setBillNo("SB202609-M1");
        existing.setSourceType("REFUND");
        existing.setSourceId("O-1");
        existing.setGrossDeltaCents(-1000);
        existing.setPlatformDeltaCents(-100);
        existing.setMerchantDeltaCents(-900);
        existing.setReason("订单全额退款，冲正已确认月结");
        when(adjustmentRepository.findByMerchantAndKey("M1", "S1:full:0"))
                .thenReturn(Optional.of(existing));

        assertEquals(7L, service.recordOrderChange("O-1", before, 0, 0, 0, true).adjustmentId());

        verify(adjustmentRepository, never()).insert(any());
        verifyNoInteractions(approvalWorkflowService);
    }

    @Test
    void recordOrderChange_unchangedAmounts_skipsWithoutCreatingAdjustment() {
        OrderRevenueSplit before = new OrderRevenueSplit();
        before.setSplitId("S1");
        before.setMerchantId("M1");
        before.setGrossCents(1000);
        before.setPlatformCents(100);
        before.setMerchantCents(900);

        assertNull(service.recordOrderChange("O-1", before, 1000, 100, 900, false));

        verifyNoInteractions(orderRepository, billRepository, adjustmentRepository, approvalWorkflowService);
    }

    @Test
    void recordOrderChange_returnsToHistoricalGross_usesIncrementedSeqByOrderId() {
        givenConfirmedBill();
        captureInsert();
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-1");
        order.setCreatedAt(Instant.parse("2026-09-15T00:00:00Z"));
        when(orderRepository.findById("O-1")).thenReturn(Optional.of(order));
        // 模拟已有 2 条系统调整单（先降再升），再次降回 800 时 seq=2，不与历史 S1:g800:0 碰撞
        when(adjustmentRepository.selectCount(any())).thenReturn(2L);
        when(adjustmentRepository.findByMerchantAndKey("M1", "S1:g800:2")).thenReturn(Optional.empty());
        OrderRevenueSplit before = new OrderRevenueSplit();
        before.setSplitId("S1");
        before.setMerchantId("M1");
        before.setGrossCents(1000);
        before.setPlatformCents(100);
        before.setMerchantCents(900);

        var item = service.recordOrderChange("O-1", before, 800, 80, 720, false);

        assertEquals("S1:g800:2", item.idempotencyKey());
        assertEquals("O-1", item.sourceId());
        assertEquals(-180, item.merchantDeltaCents());
    }

    @Test
    void create_reusedKeyWithDifferentAmount_isRejected() {
        givenConfirmedBill();
        MerchantSettlementBillAdjustment existing = new MerchantSettlementBillAdjustment();
        existing.setBillNo("SB202609-M1");
        existing.setSourceType("MANUAL");
        existing.setSourceId("ticket-1");
        existing.setGrossDeltaCents(-1);
        existing.setPlatformDeltaCents(0);
        existing.setMerchantDeltaCents(-1);
        existing.setReason("跨月退款冲正");
        when(adjustmentRepository.findByMerchantAndKey("M1", "key-1")).thenReturn(Optional.of(existing));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(10L, request("key-1")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(adjustmentRepository, never()).insert(any());
    }

    /**
     * 2026-12-27 月结错单：幂等键唯一域不含账期——同商户同键、金额/来源单/
     * 原因全同但换一张月结单（错月份）重放，不得静默返回旧账期调整单。
     */
    @Test
    void create_reusedKeyOnDifferentBill_isRejected() {
        MerchantSettlementBill october = confirmedBill();
        october.setBillNo("SB202610-M1");
        october.setPeriodMonth(LocalDate.of(2026, 10, 1));
        when(billRepository.selectList(any())).thenReturn(List.of(october));
        MerchantSettlementBillAdjustment existing = new MerchantSettlementBillAdjustment();
        existing.setBillNo("SB202609-M1");
        existing.setSourceType("MANUAL");
        existing.setSourceId("ticket-1");
        existing.setGrossDeltaCents(-1000);
        existing.setPlatformDeltaCents(-100);
        existing.setMerchantDeltaCents(-900);
        existing.setReason("跨月退款冲正");
        when(adjustmentRepository.findByMerchantAndKey("M1", "key-1"))
                .thenReturn(Optional.of(existing));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(10L, new CreateRequest("SB202610-M1", "key-1", "MANUAL",
                        "ticket-1", -1000L, -100L, -900L, "跨月退款冲正", null)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(adjustmentRepository, never()).insert(any());
        verifyNoInteractions(approvalWorkflowService);
    }

    /** 同键同单但来源类型不同（人工冒充退款冲正）重放 → 409，不静默串单。 */
    @Test
    void create_reusedKeyWithDifferentSourceType_isRejected() {
        givenConfirmedBill();
        MerchantSettlementBillAdjustment existing = new MerchantSettlementBillAdjustment();
        existing.setBillNo("SB202609-M1");
        existing.setSourceType("REFUND");
        existing.setSourceId("ticket-1");
        existing.setGrossDeltaCents(-1000);
        existing.setPlatformDeltaCents(-100);
        existing.setMerchantDeltaCents(-900);
        existing.setReason("跨月退款冲正");
        when(adjustmentRepository.findByMerchantAndKey("M1", "key-1"))
                .thenReturn(Optional.of(existing));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(10L, request("key-1")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(adjustmentRepository, never()).insert(any());
    }

    @Test
    void create_overflowingAmounts_isBadRequestNot500() {
        givenConfirmedBill();
        when(adjustmentRepository.findByMerchantAndKey("M1", "key-overflow"))
                .thenReturn(Optional.empty());
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(10L, new CreateRequest("SB202609-M1", "key-overflow", "MANUAL",
                        "ticket-1", Long.MAX_VALUE, Long.MAX_VALUE, 1L, "溢出", null)));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(adjustmentRepository, never()).insert(any());
    }

    @Test
    void create_merchantDeltaLongMin_isBadRequest() {
        givenConfirmedBill();
        when(adjustmentRepository.findByMerchantAndKey("M1", "key-min"))
                .thenReturn(Optional.empty());
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(10L, new CreateRequest("SB202609-M1", "key-min", "MANUAL",
                        "ticket-1", Long.MIN_VALUE, 0L, Long.MIN_VALUE, "极值", null)));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verify(adjustmentRepository, never()).insert(any());
    }

    @Test
    void create_unconfirmedBill_isRejected() {
        MerchantSettlementBill bill = confirmedBill();
        bill.setStatus("PENDING");
        when(billRepository.selectList(any())).thenReturn(List.of(bill));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.create(10L, request("key-1")));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verifyNoInteractions(adjustmentRepository, approvalWorkflowService);
    }

    @Test
    void create_crossTenant_isRejected() {
        givenConfirmedBill();
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "越权"))
                .when(merchantScopeService).requireMerchantAccess(10L, "M1");

        assertThrows(ResponseStatusException.class, () -> service.create(10L, request("key-1")));

        verify(adjustmentRepository, never()).insert(any());
    }

    @Test
    void summary_pendingDoesNotAffectNet_approvedDoes() {
        givenConfirmedBill();
        MerchantSettlementBillAdjustment pending = new MerchantSettlementBillAdjustment();
        pending.setAdjustmentId(1L);
        pending.setStatus("PENDING");
        pending.setGrossDeltaCents(-1000);
        pending.setPlatformDeltaCents(-100);
        pending.setMerchantDeltaCents(-900);
        MerchantSettlementBillAdjustment approved = new MerchantSettlementBillAdjustment();
        approved.setAdjustmentId(2L);
        approved.setStatus("APPROVED");
        approved.setGrossDeltaCents(200);
        approved.setPlatformDeltaCents(20);
        approved.setMerchantDeltaCents(180);
        when(adjustmentRepository.listByBill("SB202609-M1")).thenReturn(List.of(pending, approved));
        when(auditRepository.listByAdjustment(anyLong())).thenReturn(List.of());

        var pendingSummary = service.summary(10L, "SB202609-M1");
        assertEquals(1080, pendingSummary.netMerchantCents());
        assertEquals(1, pendingSummary.pendingCount());

        pending.setStatus("APPROVED");
        var approvedSummary = service.summary(10L, "SB202609-M1");
        assertEquals(180, approvedSummary.netMerchantCents());
        assertEquals(-720, approvedSummary.approvedMerchantDeltaCents());
    }

    @Test
    void review_notApprovedByWorkflow_doesNotAffectSummary() {
        MerchantSettlementBillAdjustment row = new MerchantSettlementBillAdjustment();
        row.setAdjustmentId(1L);
        row.setMerchantId("M1");
        row.setBillNo("SB202609-M1");
        row.setStatus("PENDING");
        row.setRequestedBy(11L);
        when(adjustmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(row));
        when(adjustmentRepository.selectById(1L)).thenReturn(row);
        when(approvalWorkflowService.instanceStatus("SETTLEMENT_BILL_ADJUSTMENT", "1"))
                .thenReturn(Optional.of("PENDING"), Optional.of("PENDING"));

        var item = service.review(12L, 1L, "SB202609-M1", true, "本节点通过，等待财务终审");

        assertEquals("PENDING", row.getStatus());
        // 返回 status 仍 PENDING：前端据此提示本节点通过、未终审，不得报已通过
        assertEquals("PENDING", item.status());
        verify(adjustmentRepository, never()).updateById(any());
    }

    @Test
    void review_finalApproval_marksApprovedAndAppendsAudit() {
        MerchantSettlementBillAdjustment row = new MerchantSettlementBillAdjustment();
        row.setAdjustmentId(1L);
        row.setMerchantId("M1");
        row.setBillNo("SB202609-M1");
        row.setStatus("PENDING");
        row.setRequestedBy(11L);
        when(adjustmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(row));
        when(approvalWorkflowService.instanceStatus("SETTLEMENT_BILL_ADJUSTMENT", "1"))
                .thenReturn(Optional.of("PENDING"), Optional.of("APPROVED"));
        when(adjustmentRepository.selectById(1L)).thenReturn(row);

        service.review(12L, 1L, "SB202609-M1", true, "财务复核通过");

        assertEquals("APPROVED", row.getStatus());
        assertEquals(12L, row.getReviewedBy());
        assertNotNull(row.getReviewedAt());
        verify(adjustmentRepository).updateById(row);
        verify(auditRepository).insert(any());
    }

    /** 审批备注后端必填：空/空白直调接口 400，且不推进审批流。 */
    @Test
    void review_blankRemark_isBadRequest() {
        MerchantSettlementBillAdjustment row = new MerchantSettlementBillAdjustment();
        row.setAdjustmentId(1L);
        row.setMerchantId("M1");
        row.setBillNo("SB202609-M1");
        row.setStatus("PENDING");
        row.setRequestedBy(11L);
        when(adjustmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(row));

        for (String blank : new String[] {null, "", "   "}) {
            ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                    () -> service.review(12L, 1L, "SB202609-M1", true, blank));
            assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        }
        ResponseStatusException rejectEx = assertThrows(ResponseStatusException.class,
                () -> service.review(12L, 1L, "SB202609-M1", false, null));
        assertEquals(HttpStatus.BAD_REQUEST, rejectEx.getStatusCode());
        verifyNoInteractions(approvalWorkflowService);
        assertEquals("PENDING", row.getStatus());
    }

    @Test
    void review_selfApproval_isRejected() {
        MerchantSettlementBillAdjustment row = new MerchantSettlementBillAdjustment();
        row.setAdjustmentId(1L);
        row.setMerchantId("M1");
        row.setBillNo("SB202609-M1");
        row.setStatus("PENDING");
        row.setRequestedBy(10L);
        when(adjustmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(row));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.review(10L, 1L, "SB202609-M1", true, null));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verifyNoInteractions(approvalWorkflowService);
    }

    @Test
    void review_crossTenant_isRejected() {
        MerchantSettlementBillAdjustment row = new MerchantSettlementBillAdjustment();
        row.setAdjustmentId(1L);
        row.setMerchantId("M1");
        row.setBillNo("SB202609-M1");
        row.setStatus("PENDING");
        when(adjustmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(row));
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN, "越权"))
                .when(merchantScopeService).requireMerchantAccess(10L, "M1");

        assertThrows(ResponseStatusException.class, () -> service.review(10L, 1L, "SB202609-M1", true, null));

        verifyNoInteractions(approvalWorkflowService);
    }

    private MerchantSettlementBillAdjustment pendingAdjustment(String sourceType, String status) {
        MerchantSettlementBillAdjustment row = new MerchantSettlementBillAdjustment();
        row.setAdjustmentId(1L);
        row.setAdjustmentNo("SBA-1");
        row.setMerchantId("M1");
        row.setBillNo("SB202609-M1");
        row.setSourceType(sourceType);
        row.setSourceId("ticket-1");
        row.setGrossDeltaCents(-1000L);
        row.setPlatformDeltaCents(-100L);
        row.setMerchantDeltaCents(-900L);
        row.setStatus(status);
        row.setRequestedBy(11L);
        when(adjustmentRepository.findByIdForUpdate(1L)).thenReturn(Optional.of(row));
        lenient().when(auditRepository.listByAdjustment(anyLong())).thenReturn(List.of());
        return row;
    }

    @Test
    void cancel_pendingManual_cancelsApprovalAndAudits() {
        MerchantSettlementBillAdjustment row = pendingAdjustment("MANUAL", "PENDING");
        when(adjustmentRepository.selectById(1L)).thenReturn(row);

        var item = service.cancel(12L, 1L, "SB202609-M1", "金额录错，作废重建");

        assertEquals("CANCELLED", item.status());
        assertEquals(12L, row.getReviewedBy());
        verify(approvalWorkflowService).cancelPending(12L, "SETTLEMENT_BILL_ADJUSTMENT", "1",
                "金额录错，作废重建");
        verify(adjustmentRepository).updateById(row);
        verify(auditRepository).insert(any());
        verify(adminAuditService).appendLog(eq(12L), eq("SETTLEMENT_BILL_ADJUSTMENT_CANCEL"),
                eq("MERCHANT_SETTLEMENT_BILL"), eq("SB202609-M1"), contains("金额录错"));
    }

    @Test
    void cancel_blankReason_isBadRequest() {
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.cancel(12L, 1L, "SB202609-M1", "  "));
        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verifyNoInteractions(approvalWorkflowService);
    }

    @Test
    void cancel_pendingRefundAdjustment_isConflict() {
        pendingAdjustment("REFUND", "PENDING");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.cancel(12L, 1L, "SB202609-M1", "想取消冲正"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verifyNoInteractions(approvalWorkflowService);
    }

    @Test
    void cancel_approved_isConflict() {
        pendingAdjustment("MANUAL", "APPROVED");
        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.cancel(12L, 1L, "SB202609-M1", "已通过还想取消"));
        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
    }

    @Test
    void cancel_alreadyCancelled_isIdempotentWithoutSecondAudit() {
        pendingAdjustment("MANUAL", "CANCELLED");
        var item = service.cancel(12L, 1L, "SB202609-M1", "重复取消");
        assertEquals("CANCELLED", item.status());
        verifyNoInteractions(approvalWorkflowService, adminAuditService);
        verify(adjustmentRepository, never()).updateById(any());
    }
}
