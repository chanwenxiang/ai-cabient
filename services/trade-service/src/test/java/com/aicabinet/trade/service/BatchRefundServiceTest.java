package com.aicabinet.trade.service;

import com.aicabinet.common.dto.BatchRefundRequest;
import com.aicabinet.common.dto.BatchRefundResultDto;
import com.aicabinet.common.dto.OrderRefundRequest;
import com.aicabinet.common.dto.OrderRefundResultDto;
import com.aicabinet.trade.domain.BatchRefund;
import com.aicabinet.trade.domain.BatchRefundItem;
import com.aicabinet.trade.mapper.BatchRefundItemMapper;
import com.aicabinet.trade.mapper.BatchRefundMapper;
import com.aicabinet.trade.mapper.DriftMonitorMapper;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** V613 批量退款：二次确认/金额上限门禁、逐单幂等键、失败清单、责任方透传。 */
@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BatchRefundServiceTest {

    static {
        // 纯 Mockito 环境不启动 MyBatis，BatchRefundService 的 lambdaUpdate 需要 TableInfo 列缓存；
        // 同 fork 若没有其他测试预先初始化就会抛 can not find lambda cache（按顺序偶发）。
        // BatchRefund（认领批次）与 BatchRefundItem（回写明细）两条路径都要覆盖。
        var assistant = new org.apache.ibatis.builder.MapperBuilderAssistant(
                new com.baomidou.mybatisplus.core.MybatisConfiguration(), "");
        for (Class<?> entity : new Class<?>[]{BatchRefund.class, BatchRefundItem.class}) {
            com.baomidou.mybatisplus.core.metadata.TableInfoHelper.initTableInfo(assistant, entity);
        }
    }

    @Mock private DriftMonitorMapper driftMonitorMapper;
    @Mock private BatchRefundMapper batchMapper;
    @Mock private BatchRefundItemMapper itemMapper;
    @Mock private DisputeService disputeService;
    @Mock private PermissionService permissionService;
    @Mock private MerchantScopeService merchantScopeService;
    @Mock private ApprovalWorkflowService approvalWorkflowService;

    private BatchRefundService service;
    private final Instant from = Instant.parse("2026-12-23T00:00:00Z");
    private final Instant to = Instant.parse("2026-12-24T00:00:00Z");

    @BeforeEach
    void setUp() {
        service = new BatchRefundService(driftMonitorMapper, batchMapper, itemMapper,
                disputeService, permissionService, merchantScopeService, approvalWorkflowService);
    }

    private BatchRefundRequest request(Boolean confirm) {
        return new BatchRefundRequest("D1", from, to, "识别故障批量退款", false,
                "VENDOR", "client-batch-1", confirm);
    }

    private static LinkedHashMap<String, Object> candidate(String orderId, long amountCents) {
        LinkedHashMap<String, Object> row = new LinkedHashMap<>();
        row.put("order_id", orderId);
        row.put("amount_cents", amountCents);
        row.put("status", "PAID");
        return row;
    }

    @Test
    void create_withoutConfirm_rejected() {
        assertThrows(ResponseStatusException.class, () -> service.create(1L, request(false)));
    }

    @Test
    void create_overAmountCap_rejected() {
        when(batchMapper.findByClientBatchId("client-batch-1")).thenReturn(Optional.empty());
        when(driftMonitorMapper.selectBatchRefundCandidates(eq("D1"), eq(from), eq(to), eq(201)))
                .thenReturn(List.of(candidate("O1", 500_001L)));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.create(1L, request(true)));
        assertTrue(e.getReason().contains("超上限"));
    }

    @Test
    void preview_reportsTotalsAndCapFlag() {
        when(driftMonitorMapper.selectBatchRefundCandidates(eq("D1"), eq(from), eq(to), eq(201)))
                .thenReturn(List.of(candidate("O1", 1200L), candidate("O2", 800L)));

        BatchRefundResultDto preview = service.preview(1L, request(null));

        assertEquals(2, preview.totalOrders());
        assertEquals(2000L, preview.totalAmountCents());
        assertEquals("VENDOR", preview.responsibilityParty());
    }

    @Test
    void execute_partialFailure_keepsFailureListAndPassesResponsibility() {
        BatchRefund batch = new BatchRefund();
        batch.setBatchId("B1");
        batch.setDeviceId("D1");
        batch.setReason("识别故障批量退款");
        batch.setRestoreInventory(false);
        batch.setResponsibilityParty("VENDOR");
        batch.setReasonCode("DAMAGED");
        batch.setStatus("APPROVED");
        batch.setTotalOrders(2);
        batch.setTotalAmountCents(2000L);
        BatchRefundItem ok = item(1L, "O1", 1200L);
        BatchRefundItem bad = item(2L, "O2", 800L);
        when(batchMapper.findById("B1")).thenReturn(Optional.of(batch));
        when(batchMapper.update(any(), any())).thenReturn(1);
        when(itemMapper.findByBatchId("B1")).thenReturn(List.of(ok, bad));
        when(disputeService.refundByOperator(eq(1L), eq("O1"), any()))
                .thenReturn(new OrderRefundResultDto("O1", "S1", null, "REFUNDED", 1200,
                        "BALANCE", "ok", false, false));
        when(disputeService.refundByOperator(eq(1L), eq("O2"), any()))
                .thenThrow(new ResponseStatusException(
                        org.springframework.http.HttpStatus.CONFLICT, "订单已退款"));

        BatchRefundResultDto result = service.execute(1L, "B1");

        assertEquals("PARTIAL_FAILED", result.status());
        assertEquals(1, result.successCount());
        assertEquals(1, result.failureCount());
        assertEquals(1200L, result.refundedCents());
        assertEquals("FAILED", result.items().get(1).status());
        assertTrue(result.items().get(1).errorMessage().contains("已退款"));
        ArgumentCaptor<OrderRefundRequest> captor = ArgumentCaptor.forClass(OrderRefundRequest.class);
        verify(disputeService).refundByOperator(eq(1L), eq("O1"), captor.capture());
        assertEquals("VENDOR", captor.getValue().responsibilityParty());
        assertEquals("DAMAGED", captor.getValue().reasonCode());
        assertEquals("DAMAGED", result.reasonCode());
        assertEquals(Boolean.FALSE, captor.getValue().restoreInventory());
        assertEquals("batch-B1-O1", captor.getValue().clientRefundId());
    }

    @Test
    void execute_pendingApprovalNotApproved_blocked() {
        BatchRefund batch = new BatchRefund();
        batch.setBatchId("B2");
        batch.setDeviceId("D1");
        batch.setStatus("PENDING_APPROVAL");
        when(batchMapper.findById("B2")).thenReturn(Optional.of(batch));
        when(approvalWorkflowService.isInstanceApproved("BATCH_ORDER_REFUND", "B2"))
                .thenReturn(false);

        assertThrows(ResponseStatusException.class, () -> service.execute(1L, "B2"));
    }

    /**
     * H-01 回归：审批已通过的 PENDING_APPROVAL 批次必须先 CAS 落库 APPROVED 再认领执行，
     * 只改内存状态会让认领 CAS 永不匹配、永久 409。
     */
    @Test
    void execute_pendingApprovalApproved_persistsApprovedThenExecutes() {
        BatchRefund batch = new BatchRefund();
        batch.setBatchId("B3");
        batch.setDeviceId("D1");
        batch.setReason("识别故障批量退款");
        batch.setRestoreInventory(false);
        batch.setResponsibilityParty("VENDOR");
        batch.setStatus("PENDING_APPROVAL");
        batch.setTotalOrders(1);
        batch.setTotalAmountCents(1200L);
        BatchRefundItem ok = item(3L, "O1", 1200L);
        ok.setBatchId("B3");
        when(batchMapper.findById("B3")).thenReturn(Optional.of(batch));
        when(approvalWorkflowService.isInstanceApproved("BATCH_ORDER_REFUND", "B3"))
                .thenReturn(true);
        when(batchMapper.update(any(), any())).thenReturn(1);
        when(itemMapper.findByBatchId("B3")).thenReturn(List.of(ok));
        when(disputeService.refundByOperator(eq(1L), eq("O1"), any()))
                .thenReturn(new OrderRefundResultDto("O1", "S1", null, "REFUNDED", 1200,
                        "BALANCE", "ok", false, false));

        BatchRefundResultDto result = service.execute(1L, "B3");

        assertEquals("COMPLETED", result.status());
        assertEquals(1, result.successCount());
        // 落库序：PENDING_APPROVAL→APPROVED、认领 EXECUTING、逐单心跳、终态 CAS。
        ArgumentCaptor<com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper>
                wrapperCaptor = ArgumentCaptor.forClass(
                        com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper.class);
        verify(batchMapper, org.mockito.Mockito.times(4)).update(any(), wrapperCaptor.capture());
        // MP 3.5.5 参数惰性 format：须先触发 SQL 渲染 pairs 才有值（SET 与 WHERE 分开渲染）。
        wrapperCaptor.getAllValues().forEach(w -> {
            w.getSqlSet();
            w.getSqlSegment();
        });
        assertTrue(wrapperCaptor.getAllValues().get(0).getParamNameValuePairs().values()
                .containsAll(List.of("PENDING_APPROVAL", "APPROVED")));
        assertTrue(wrapperCaptor.getAllValues().get(1).getParamNameValuePairs().values()
                .contains("EXECUTING"));
    }

    @Test
    void create_clientBatchIdReusedWithDifferentDevice_rejected() {
        BatchRefund existing = new BatchRefund();
        existing.setBatchId("B9");
        existing.setDeviceId("D2");
        existing.setWindowFrom(from);
        existing.setWindowTo(to);
        existing.setReason("识别故障批量退款");
        existing.setResponsibilityParty("VENDOR");
        existing.setRestoreInventory(false);
        when(batchMapper.findByClientBatchId("client-batch-1"))
                .thenReturn(Optional.of(existing));

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.create(1L, request(true)));
        assertTrue(e.getReason().contains("已被其它"));
    }

    @Test
    void execute_staleExecuting_reclaimedAndCompletes() {
        BatchRefund batch = new BatchRefund();
        batch.setBatchId("B4");
        batch.setDeviceId("D1");
        batch.setReason("识别故障批量退款");
        batch.setRestoreInventory(false);
        batch.setResponsibilityParty("VENDOR");
        batch.setStatus("EXECUTING");
        batch.setUpdatedAt(Instant.now().minus(java.time.Duration.ofMinutes(30)));
        batch.setTotalOrders(1);
        batch.setTotalAmountCents(1200L);
        BatchRefundItem ok = item(4L, "O1", 1200L);
        ok.setBatchId("B4");
        when(batchMapper.findById("B4")).thenReturn(Optional.of(batch));
        when(batchMapper.update(any(), any())).thenReturn(1);
        when(itemMapper.findByBatchId("B4")).thenReturn(List.of(ok));
        when(disputeService.refundByOperator(eq(1L), eq("O1"), any()))
                .thenReturn(new OrderRefundResultDto("O1", "S1", null, "REFUNDED", 1200,
                        "BALANCE", "ok", false, false));

        BatchRefundResultDto result = service.execute(1L, "B4");

        assertEquals("COMPLETED", result.status());
        assertEquals(1200L, result.refundedCents());
    }

    /** V661：破损代码强制不回库，显式 restoreInventory=true 不能覆盖（与单笔同口径）。 */
    @Test
    void preview_damagedReasonCode_forcesNoRestoreAndNormalizesCase() {
        when(driftMonitorMapper.selectBatchRefundCandidates(eq("D1"), eq(from), eq(to), eq(201)))
                .thenReturn(List.of(candidate("O1", 1200L)));
        BatchRefundRequest req = new BatchRefundRequest("D1", from, to, "破损商品批量退款",
                true, "MERCHANT", "client-batch-1", null, "damaged");

        BatchRefundResultDto preview = service.preview(1L, req);

        assertEquals("DAMAGED", preview.reasonCode());
        assertEquals(Boolean.FALSE, preview.restoreInventory());
    }

    /** V661：过期同为强制不回库；未知代码 400 fail-closed，不静默丢弃。 */
    @Test
    void preview_expiredForcesNoRestore_unknownReasonCodeRejected() {
        when(driftMonitorMapper.selectBatchRefundCandidates(eq("D1"), eq(from), eq(to), eq(201)))
                .thenReturn(List.of(candidate("O1", 1200L)));
        BatchRefundResultDto preview = service.preview(1L, new BatchRefundRequest(
                "D1", from, to, "过期商品批量退款", true, "MERCHANT", "client-batch-1", null,
                "EXPIRED"));
        assertEquals(Boolean.FALSE, preview.restoreInventory());

        ResponseStatusException e = assertThrows(ResponseStatusException.class,
                () -> service.preview(1L, new BatchRefundRequest(
                        "D1", from, to, "未知代码批量退款", false, "MERCHANT",
                        "client-batch-1", null, "BROKEN")));
        assertEquals(org.springframework.http.HttpStatus.BAD_REQUEST, e.getStatusCode());
        assertTrue(e.getReason().contains("未知退款原因代码"));
    }

    /** V661：建批落 reasonCode 与映射后有效回库结论，金额仍为整数分。 */
    @Test
    void create_persistsReasonCodeAndEffectiveRestore() {
        when(batchMapper.findByClientBatchId("client-batch-1")).thenReturn(Optional.empty());
        when(driftMonitorMapper.selectBatchRefundCandidates(eq("D1"), eq(from), eq(to), eq(201)))
                .thenReturn(List.of(candidate("O1", 1200L)));
        when(itemMapper.findByBatchId(any())).thenReturn(List.of());

        BatchRefundResultDto result = service.create(1L, new BatchRefundRequest(
                "D1", from, to, "破损商品批量退款", true, "VENDOR", "client-batch-1", true,
                "DAMAGED"));

        ArgumentCaptor<BatchRefund> captor = ArgumentCaptor.forClass(BatchRefund.class);
        verify(batchMapper).insert(captor.capture());
        assertEquals("DAMAGED", captor.getValue().getReasonCode());
        assertEquals(Boolean.FALSE, captor.getValue().getRestoreInventory());
        assertEquals("VENDOR", captor.getValue().getResponsibilityParty());
        assertEquals(1200L, captor.getValue().getTotalAmountCents());
        assertEquals("DAMAGED", result.reasonCode());
    }

    /** V661：clientBatchId 同键改 reasonCode（或责任方）重放 409，不静默吞新参数。 */
    @Test
    void create_clientBatchIdReusedWithDifferentReasonCodeOrParty_rejected() {
        BatchRefund existing = new BatchRefund();
        existing.setBatchId("B9");
        existing.setDeviceId("D1");
        existing.setWindowFrom(from);
        existing.setWindowTo(to);
        existing.setReason("破损商品批量退款");
        existing.setResponsibilityParty("VENDOR");
        existing.setReasonCode("DAMAGED");
        existing.setRestoreInventory(false);
        when(batchMapper.findByClientBatchId("client-batch-1"))
                .thenReturn(Optional.of(existing));

        ResponseStatusException byCode = assertThrows(ResponseStatusException.class,
                () -> service.create(1L, new BatchRefundRequest(
                        "D1", from, to, "破损商品批量退款", true, "VENDOR",
                        "client-batch-1", true, "EXPIRED")));
        assertEquals(org.springframework.http.HttpStatus.CONFLICT, byCode.getStatusCode());

        ResponseStatusException byParty = assertThrows(ResponseStatusException.class,
                () -> service.create(1L, new BatchRefundRequest(
                        "D1", from, to, "破损商品批量退款", true, "PLATFORM",
                        "client-batch-1", true, "DAMAGED")));
        assertEquals(org.springframework.http.HttpStatus.CONFLICT, byParty.getStatusCode());
    }

    private static BatchRefundItem item(Long id, String orderId, long amountCents) {
        BatchRefundItem item = new BatchRefundItem();
        item.setItemId(id);
        item.setBatchId("B1");
        item.setOrderId(orderId);
        item.setAmountCents(amountCents);
        item.setStatus("PENDING");
        return item;
    }
}
