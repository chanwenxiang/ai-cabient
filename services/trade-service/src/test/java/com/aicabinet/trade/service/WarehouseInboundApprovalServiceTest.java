package com.aicabinet.trade.service;

import com.aicabinet.common.dto.BinInboundRequest;
import com.aicabinet.common.dto.WarehouseInboundApprovalDto;
import com.aicabinet.common.dto.WarehouseInboundLineDto;
import com.aicabinet.common.dto.WarehouseInboundRequest;
import com.aicabinet.trade.domain.WarehouseInboundAdjustment;
import com.aicabinet.trade.mapper.WarehouseInboundAdjustmentMapper;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/**
 * 仓库手工入库审批（2026-12-23）：其他入库 / 入库到货位提交只落 PENDING 审批单、不增加库存；
 * 审批通过才按快照落账，驳回或多节点未走完前库存不变。
 */
@ExtendWith(MockitoExtension.class)
class WarehouseInboundApprovalServiceTest {

    private static final Long SUBMITTER = 1L;
    private static final Long APPROVER = 2L;

    @Mock private WarehouseInboundAdjustmentMapper adjustmentRepository;
    @Mock private WarehouseService warehouseService;
    @Mock private WarehouseBinService warehouseBinService;
    @Mock private ApprovalWorkflowService approvalWorkflowService;
    @Mock private AdminAuditService auditService;

    private ObjectMapper objectMapper;
    private WarehouseInboundApprovalService service;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper().findAndRegisterModules();
        service = new WarehouseInboundApprovalService(adjustmentRepository, warehouseService,
                warehouseBinService, approvalWorkflowService, auditService, objectMapper);
        org.mockito.Mockito.lenient()
                .when(approvalWorkflowService.instanceStatus(
                        org.mockito.ArgumentMatchers.any(),
                        org.mockito.ArgumentMatchers.any()))
                .thenReturn(java.util.Optional.of("REJECTED"));
    }

    private static WarehouseInboundRequest manualRequest(String requestId, int qty) {
        return new WarehouseInboundRequest("WH-1", "REF-1", "盘盈补录",
                List.of(new WarehouseInboundLineDto("SKU-1", "B-1", LocalDate.of(2026, 12, 1),
                        LocalDate.of(2027, 6, 1), qty)),
                requestId, null);
    }

    private WarehouseInboundAdjustment row(String docNo, String kind, String payload) {
        WarehouseInboundAdjustment row = new WarehouseInboundAdjustment();
        row.setAdjustmentId(10L);
        row.setDocNo(docNo);
        row.setKind(kind);
        row.setWarehouseId("WH-1");
        row.setBinCode("A-01");
        row.setRequestId("REQ-1");
        row.setPayload(payload);
        row.setSummary("摘要");
        row.setStatus(WarehouseInboundApprovalService.STATUS_PENDING);
        row.setSubmitterId(SUBMITTER);
        row.setCreatedAt(Instant.now());
        return row;
    }

    @Test
    void submitManualInbound_createsPendingApprovalWithoutWritingStock() {
        when(warehouseService.validateManualInboundWarehouse(SUBMITTER, "WH-1")).thenReturn("WH-1");
        when(adjustmentRepository.findBySubmitterIdAndRequestId(SUBMITTER, "REQ-1"))
                .thenReturn(Optional.empty());
        when(adjustmentRepository.insert(any(WarehouseInboundAdjustment.class))).thenAnswer(inv -> {
            WarehouseInboundAdjustment saved = inv.getArgument(0);
            saved.setAdjustmentId(10L);
            return 1;
        });

        WarehouseInboundApprovalDto dto = service.submitManualInbound(SUBMITTER, manualRequest("REQ-1", 3));

        assertTrue(dto.docNo().startsWith("WIA"));
        assertEquals(WarehouseInboundApprovalService.STATUS_PENDING, dto.status());
        assertEquals("WH-1", dto.warehouseId());
        verify(warehouseService).validateManualInboundLines(any());
        verify(warehouseService, never()).inbound(anyLong(), any());
        verify(approvalWorkflowService).startRequired(
                eq(WarehouseInboundApprovalService.BIZ_TYPE), eq(dto.docNo()), eq(SUBMITTER), anyString(),
                any());
        verify(auditService).appendLog(eq(SUBMITTER), eq("WAREHOUSE_INBOUND_REQUEST"),
                eq(WarehouseInboundApprovalService.BIZ_TYPE), eq(dto.docNo()), anyString());
    }

    private void wireSkuCost(int unitCostCents) {
        var skuRepository = org.mockito.Mockito.mock(
                com.aicabinet.trade.mapper.SkuCatalogMapper.class);
        var sku = new com.aicabinet.trade.domain.SkuCatalog();
        sku.setSkuId("SKU-1");
        sku.setPurchaseCostCents(unitCostCents);
        sku.setPackQty(1);
        when(skuRepository.findById("SKU-1")).thenReturn(Optional.of(sku));
        service.setSkuCatalogRepository(skuRepository);
    }

    @Test
    void submitManualInbound_smallCost_autoApprovedSelfReviewWithTrace() {
        // 总成本 1000×3=3000 分 ≤¥200：免审自审留痕即时入库，不发起审批流
        wireSkuCost(1_000);
        when(warehouseService.validateManualInboundWarehouse(SUBMITTER, "WH-1")).thenReturn("WH-1");
        when(adjustmentRepository.findBySubmitterIdAndRequestId(SUBMITTER, "REQ-1"))
                .thenReturn(Optional.empty());
        when(adjustmentRepository.insert(any(WarehouseInboundAdjustment.class))).thenAnswer(inv -> {
            WarehouseInboundAdjustment saved = inv.getArgument(0);
            saved.setAdjustmentId(10L);
            return 1;
        });
        when(adjustmentRepository.markReviewed(eq(10L),
                eq(WarehouseInboundApprovalService.STATUS_APPROVED), eq(SUBMITTER),
                anyString(), any(Instant.class))).thenReturn(1);

        WarehouseInboundApprovalDto dto = service.submitManualInbound(SUBMITTER, manualRequest("REQ-1", 3));

        assertEquals(WarehouseInboundApprovalService.STATUS_APPROVED, dto.status());
        assertEquals(SUBMITTER, dto.approverId());
        verify(approvalWorkflowService, never()).startRequired(anyString(), anyString(), anyLong(), anyString(), any());
        verify(warehouseService).inboundOnApproved(eq(SUBMITTER), any());
        verify(auditService).appendLog(eq(SUBMITTER), eq("WAREHOUSE_INBOUND_AUTO_APPROVED"),
                eq(WarehouseInboundApprovalService.BIZ_TYPE), eq(dto.docNo()), anyString());
    }

    @Test
    void submitManualInbound_smallCostButDailyCapExceeded_goesToApproval() {
        // 当日已批入库 48000 分 + 本次 3000 分 > ¥500 日累计上限：防拆单，走审批
        wireSkuCost(1_000);
        when(adjustmentRepository.sumApprovedInboundCostCents(anyLong(), any(), any()))
                .thenReturn(48_000L);
        when(warehouseService.validateManualInboundWarehouse(SUBMITTER, "WH-1")).thenReturn("WH-1");
        when(adjustmentRepository.findBySubmitterIdAndRequestId(SUBMITTER, "REQ-1"))
                .thenReturn(Optional.empty());
        when(adjustmentRepository.insert(any(WarehouseInboundAdjustment.class))).thenAnswer(inv -> {
            WarehouseInboundAdjustment saved = inv.getArgument(0);
            saved.setAdjustmentId(10L);
            return 1;
        });

        WarehouseInboundApprovalDto dto = service.submitManualInbound(SUBMITTER, manualRequest("REQ-1", 3));

        assertEquals(WarehouseInboundApprovalService.STATUS_PENDING, dto.status());
        verify(approvalWorkflowService).startRequired(
                eq(WarehouseInboundApprovalService.BIZ_TYPE), eq(dto.docNo()), eq(SUBMITTER), anyString(),
                any());
        verify(warehouseService, never()).inboundOnApproved(anyLong(), any());
    }

    @Test
    void submitManualInbound_sameRequestIdReplaysExistingDoc() {
        when(warehouseService.validateManualInboundWarehouse(SUBMITTER, "WH-1")).thenReturn("WH-1");
        AtomicReference<WarehouseInboundAdjustment> saved = new AtomicReference<>();
        when(adjustmentRepository.insert(any(WarehouseInboundAdjustment.class))).thenAnswer(inv -> {
            WarehouseInboundAdjustment row = inv.getArgument(0);
            row.setAdjustmentId(10L);
            saved.set(row);
            return 1;
        });
        when(adjustmentRepository.findBySubmitterIdAndRequestId(SUBMITTER, "REQ-1"))
                .thenAnswer(inv -> Optional.ofNullable(saved.get()));

        WarehouseInboundApprovalDto first = service.submitManualInbound(SUBMITTER, manualRequest("REQ-1", 3));
        WarehouseInboundApprovalDto second = service.submitManualInbound(SUBMITTER, manualRequest("REQ-1", 3));

        assertEquals(first.docNo(), second.docNo());
        verify(adjustmentRepository, times(1)).insert(any(WarehouseInboundAdjustment.class));
        verify(approvalWorkflowService, times(1)).startRequired(anyString(), anyString(), anyLong(), anyString(), any());
        // 幂等重放直接返回原单，不再重复校验明细
        verify(warehouseService, times(1)).validateManualInboundLines(any());
    }

    @Test
    void submitManualInbound_sameRequestIdDifferentContentIsConflict() {
        when(warehouseService.validateManualInboundWarehouse(SUBMITTER, "WH-1")).thenReturn("WH-1");
        WarehouseInboundAdjustment existing = row("WIA-OLD", WarehouseInboundApprovalService.KIND_MANUAL_INBOUND,
                "{\"other\":true}");
        when(adjustmentRepository.findBySubmitterIdAndRequestId(SUBMITTER, "REQ-1"))
                .thenReturn(Optional.of(existing));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.submitManualInbound(SUBMITTER, manualRequest("REQ-1", 3)));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(adjustmentRepository, never()).insert(any(WarehouseInboundAdjustment.class));
    }

    @Test
    void reviewApproveManual_appliesInboundAndMarksApproved() throws Exception {
        WarehouseInboundRequest request = manualRequest("REQ-1", 3);
        WarehouseInboundAdjustment row = row("WIA-1", WarehouseInboundApprovalService.KIND_MANUAL_INBOUND,
                objectMapper.writeValueAsString(request));
        when(adjustmentRepository.findByDocNo("WIA-1")).thenReturn(Optional.of(row));
        when(approvalWorkflowService.isInstanceApproved(WarehouseInboundApprovalService.BIZ_TYPE, "WIA-1"))
                .thenReturn(true);
        when(adjustmentRepository.markReviewed(eq(10L), eq(WarehouseInboundApprovalService.STATUS_APPROVED),
                eq(APPROVER), eq("同意"), any(Instant.class))).thenReturn(1);

        WarehouseInboundApprovalDto dto = service.review(APPROVER, "WIA-1", true, "同意");

        assertEquals(WarehouseInboundApprovalService.STATUS_APPROVED, dto.status());
        verify(approvalWorkflowService).completeApproved(
                APPROVER, WarehouseInboundApprovalService.BIZ_TYPE, "WIA-1", "同意", false);
        verify(warehouseService).inboundOnApproved(eq(SUBMITTER), eq(new WarehouseInboundRequest(
                "WH-1", "REF-1", "盘盈补录", request.lines(), "REQ-1", null)));
        verify(warehouseService, never()).inbound(anyLong(), any());
        verify(auditService).appendLog(eq(APPROVER), eq("WAREHOUSE_INBOUND_APPROVE"),
                eq(WarehouseInboundApprovalService.BIZ_TYPE), eq("WIA-1"), anyString());
    }

    @Test
    void reviewApproveManual_multiNodeStillPendingDoesNotApplyStock() throws Exception {
        WarehouseInboundAdjustment row = row("WIA-1", WarehouseInboundApprovalService.KIND_MANUAL_INBOUND,
                objectMapper.writeValueAsString(manualRequest("REQ-1", 3)));
        when(adjustmentRepository.findByDocNo("WIA-1")).thenReturn(Optional.of(row));
        when(approvalWorkflowService.isInstanceApproved(WarehouseInboundApprovalService.BIZ_TYPE, "WIA-1"))
                .thenReturn(false);

        WarehouseInboundApprovalDto dto = service.review(APPROVER, "WIA-1", true, "同意");

        assertEquals(WarehouseInboundApprovalService.STATUS_PENDING, dto.status());
        verify(adjustmentRepository, never()).markReviewed(anyLong(), anyString(), anyLong(), any(), any());
        verify(warehouseService, never()).inbound(anyLong(), any());
    }

    @Test
    void reviewReject_doesNotWriteStock() {
        WarehouseInboundAdjustment row = row("WIA-2", WarehouseInboundApprovalService.KIND_MANUAL_INBOUND,
                "{}");
        when(adjustmentRepository.findByDocNo("WIA-2")).thenReturn(Optional.of(row));
        when(adjustmentRepository.markReviewed(eq(10L), eq(WarehouseInboundApprovalService.STATUS_REJECTED),
                eq(APPROVER), eq("资料不全"), any(Instant.class))).thenReturn(1);

        WarehouseInboundApprovalDto dto = service.review(APPROVER, "WIA-2", false, "资料不全");

        assertEquals(WarehouseInboundApprovalService.STATUS_REJECTED, dto.status());
        verify(approvalWorkflowService).completeRejected(
                APPROVER, WarehouseInboundApprovalService.BIZ_TYPE, "WIA-2", "资料不全", false);
        verify(warehouseService, never()).inbound(anyLong(), any());
        verify(warehouseService, never()).inboundOnApproved(anyLong(), any());
        verify(warehouseBinService, never()).inboundToBin(anyLong(), any());
        verify(warehouseBinService, never()).inboundToBinOnApproved(anyLong(), any());
        verify(auditService).appendLog(eq(APPROVER), eq("WAREHOUSE_INBOUND_REJECT"),
                eq(WarehouseInboundApprovalService.BIZ_TYPE), eq("WIA-2"), anyString());
    }

    @Test
    void review_selfReviewConfirmed_passesThroughToCompleteOverloads() throws Exception {
        WarehouseInboundAdjustment row = row("WIA-1", WarehouseInboundApprovalService.KIND_MANUAL_INBOUND,
                objectMapper.writeValueAsString(manualRequest("REQ-1", 3)));
        when(adjustmentRepository.findByDocNo("WIA-1")).thenReturn(Optional.of(row));
        when(approvalWorkflowService.isInstanceApproved(WarehouseInboundApprovalService.BIZ_TYPE, "WIA-1"))
                .thenReturn(false);

        service.review(SUBMITTER, "WIA-1", true, "自审通过", true);

        verify(approvalWorkflowService).completeApproved(
                SUBMITTER, WarehouseInboundApprovalService.BIZ_TYPE, "WIA-1", "自审通过", true);

        when(adjustmentRepository.markReviewed(eq(10L), eq(WarehouseInboundApprovalService.STATUS_REJECTED),
                eq(SUBMITTER), eq("自审驳回"), any(Instant.class))).thenReturn(1);
        service.review(SUBMITTER, "WIA-1", false, "自审驳回", true);

        verify(approvalWorkflowService).completeRejected(
                SUBMITTER, WarehouseInboundApprovalService.BIZ_TYPE, "WIA-1", "自审驳回", true);
    }

    @Test
    void reviewAlreadyProcessed_isConflict() {
        WarehouseInboundAdjustment row = row("WIA-3", WarehouseInboundApprovalService.KIND_MANUAL_INBOUND, "{}");
        row.setStatus(WarehouseInboundApprovalService.STATUS_APPROVED);
        when(adjustmentRepository.findByDocNo("WIA-3")).thenReturn(Optional.of(row));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.review(APPROVER, "WIA-3", true, null));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verifyNoInteractions(approvalWorkflowService);
    }

    @Test
    void submitBinInbound_createsPendingApprovalWithoutWritingStock() {
        BinInboundRequest request = new BinInboundRequest("WH-1", "A-01", "SKU-1", "B-1",
                LocalDate.of(2026, 12, 1), LocalDate.of(2027, 6, 1), 5, "REQ-BIN-1");
        when(adjustmentRepository.insertBinPendingIgnoreConflict(any(WarehouseInboundAdjustment.class)))
                .thenAnswer(inv -> {
                    WarehouseInboundAdjustment saved = inv.getArgument(0);
                    saved.setAdjustmentId(11L);
                    return 1;
                });

        WarehouseInboundApprovalDto dto = service.submitBinInbound(SUBMITTER, request);

        assertEquals(WarehouseInboundApprovalService.KIND_BIN_INBOUND, dto.kind());
        assertEquals("A-01", dto.binCode());
        assertEquals(WarehouseInboundApprovalService.STATUS_PENDING, dto.status());
        ArgumentCaptor<WarehouseInboundAdjustment> captor =
                ArgumentCaptor.forClass(WarehouseInboundAdjustment.class);
        verify(adjustmentRepository).insertBinPendingIgnoreConflict(captor.capture());
        assertEquals(64, captor.getValue().getPayloadHash().length());
        assertEquals("REQ-BIN-1", captor.getValue().getRequestId(), "S-06：requestId 落库");
        verify(warehouseBinService).validateBinInbound(request);
        verify(warehouseBinService, never()).inboundToBin(anyLong(), any());
        verify(approvalWorkflowService).startRequired(
                eq(WarehouseInboundApprovalService.BIZ_TYPE), eq(dto.docNo()), eq(SUBMITTER), anyString(),
                any());
    }

    @Test
    void submitBinInbound_concurrentDuplicate_returnsExistingPending() {
        BinInboundRequest request = new BinInboundRequest("WH-1", "A-01", "SKU-1", "B-1",
                LocalDate.of(2026, 12, 1), LocalDate.of(2027, 6, 1), 5, "REQ-BIN-1");
        WarehouseInboundAdjustment existing = row("WIA-EXIST", WarehouseInboundApprovalService.KIND_BIN_INBOUND,
                "{}");
        when(adjustmentRepository.insertBinPendingIgnoreConflict(any(WarehouseInboundAdjustment.class)))
                .thenReturn(0);
        when(adjustmentRepository.findPendingByKindAndWarehouseIdAndPayload(
                eq(WarehouseInboundApprovalService.KIND_BIN_INBOUND), eq("WH-1"), anyString()))
                .thenReturn(Optional.of(existing));

        WarehouseInboundApprovalDto dto = service.submitBinInbound(SUBMITTER, request);

        assertEquals("WIA-EXIST", dto.docNo());
        verify(approvalWorkflowService, never()).startRequired(anyString(), anyString(), any(), anyString(), any());
    }

    @Test
    void reviewApproveBin_appliesBinInbound() throws Exception {
        BinInboundRequest request = new BinInboundRequest("WH-1", "A-01", "SKU-1", "B-1",
                LocalDate.of(2026, 12, 1), LocalDate.of(2027, 6, 1), 5, "REQ-BIN-1");
        WarehouseInboundAdjustment row = row("WIA-BIN", WarehouseInboundApprovalService.KIND_BIN_INBOUND,
                objectMapper.writeValueAsString(request));
        when(adjustmentRepository.findByDocNo("WIA-BIN")).thenReturn(Optional.of(row));
        when(approvalWorkflowService.isInstanceApproved(WarehouseInboundApprovalService.BIZ_TYPE, "WIA-BIN"))
                .thenReturn(true);
        when(adjustmentRepository.markReviewed(eq(10L), eq(WarehouseInboundApprovalService.STATUS_APPROVED),
                eq(APPROVER), any(), any(Instant.class))).thenReturn(1);

        WarehouseInboundApprovalDto dto = service.review(APPROVER, "WIA-BIN", true, null);

        assertEquals(WarehouseInboundApprovalService.STATUS_APPROVED, dto.status());
        verify(warehouseBinService).inboundToBinOnApproved(SUBMITTER, request);
        verify(warehouseBinService, never()).inboundToBin(anyLong(), any());
        verify(warehouseService, never()).inbound(anyLong(), any());
    }

    @Test
    void reviewApprove_casLostIsConflict() throws Exception {        WarehouseInboundAdjustment row = row("WIA-4", WarehouseInboundApprovalService.KIND_MANUAL_INBOUND,
                objectMapper.writeValueAsString(manualRequest("REQ-1", 3)));
        when(adjustmentRepository.findByDocNo("WIA-4")).thenReturn(Optional.of(row));
        when(approvalWorkflowService.isInstanceApproved(WarehouseInboundApprovalService.BIZ_TYPE, "WIA-4"))
                .thenReturn(true);
        when(adjustmentRepository.markReviewed(eq(10L), eq(WarehouseInboundApprovalService.STATUS_APPROVED),
                eq(APPROVER), any(), any(Instant.class))).thenReturn(0);

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.review(APPROVER, "WIA-4", true, null));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(warehouseService, never()).inbound(anyLong(), any());
    }

    // ── S-06：货位入库 requestId 全生命周期幂等 ──────────────────────────────

    private String contentPayload(int qty) throws Exception {
        return objectMapper.writeValueAsString(new BinInboundRequest(
                "WH-1", "A-01", "SKU-1", "B-1",
                LocalDate.of(2026, 12, 1), LocalDate.of(2027, 6, 1), qty, null));
    }

    @Test
    void submitBinInbound_sameRequestIdReplaysApprovedDoc() throws Exception {
        BinInboundRequest request = new BinInboundRequest("WH-1", "A-01", "SKU-1", "B-1",
                LocalDate.of(2026, 12, 1), LocalDate.of(2027, 6, 1), 5, "REQ-REPLAY");
        WarehouseInboundAdjustment existing = row("WIA-DONE",
                WarehouseInboundApprovalService.KIND_BIN_INBOUND, contentPayload(5));
        existing.setStatus(WarehouseInboundApprovalService.STATUS_APPROVED);
        when(adjustmentRepository.findBySubmitterIdAndRequestId(SUBMITTER, "REQ-REPLAY"))
                .thenReturn(Optional.of(existing));

        WarehouseInboundApprovalDto dto = service.submitBinInbound(SUBMITTER, request);

        assertEquals("WIA-DONE", dto.docNo());
        verify(adjustmentRepository, never()).insertBinPendingIgnoreConflict(any());
        verifyNoInteractions(approvalWorkflowService);
    }

    @Test
    void submitBinInbound_sameRequestIdDifferentPayload_isConflict() {
        BinInboundRequest request = new BinInboundRequest("WH-1", "A-01", "SKU-1", "B-1",
                LocalDate.of(2026, 12, 1), LocalDate.of(2027, 6, 1), 5, "REQ-DIFF");
        WarehouseInboundAdjustment existing = row("WIA-OLD",
                WarehouseInboundApprovalService.KIND_BIN_INBOUND, "{\"other\":true}");
        when(adjustmentRepository.findBySubmitterIdAndRequestId(SUBMITTER, "REQ-DIFF"))
                .thenReturn(Optional.of(existing));

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.submitBinInbound(SUBMITTER, request));

        assertEquals(HttpStatus.CONFLICT, ex.getStatusCode());
        verify(adjustmentRepository, never()).insertBinPendingIgnoreConflict(any());
    }

    @Test
    void submitBinInbound_missingRequestId_rejected() {
        BinInboundRequest request = new BinInboundRequest("WH-1", "A-01", "SKU-1", "B-1",
                LocalDate.of(2026, 12, 1), LocalDate.of(2027, 6, 1), 5, "   ");

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> service.submitBinInbound(SUBMITTER, request));

        assertEquals(HttpStatus.BAD_REQUEST, ex.getStatusCode());
        verifyNoInteractions(warehouseBinService);
    }

    @Test
    void submitBinInbound_sameContentDifferentRequestId_stillDedupsPendingByContent() throws Exception {
        BinInboundRequest request = new BinInboundRequest("WH-1", "A-01", "SKU-1", "B-1",
                LocalDate.of(2026, 12, 1), LocalDate.of(2027, 6, 1), 5, "REQ-NEW");
        WarehouseInboundAdjustment existing = row("WIA-PENDING",
                WarehouseInboundApprovalService.KIND_BIN_INBOUND, contentPayload(5));
        when(adjustmentRepository.findBySubmitterIdAndRequestId(SUBMITTER, "REQ-NEW"))
                .thenReturn(Optional.empty());
        when(adjustmentRepository.insertBinPendingIgnoreConflict(any())).thenReturn(0);
        when(adjustmentRepository.findPendingByKindAndWarehouseIdAndPayload(
                WarehouseInboundApprovalService.KIND_BIN_INBOUND, "WH-1", contentPayload(5)))
                .thenReturn(Optional.of(existing));

        WarehouseInboundApprovalDto dto = service.submitBinInbound(SUBMITTER, request);

        assertEquals("WIA-PENDING", dto.docNo(), "同内容不同 requestId 仍按 payload_hash 复用 PENDING 原单");
        verify(approvalWorkflowService, never()).startRequired(anyString(), anyString(), any(), anyString(), any());
    }

    @Test
    void detail_manualInbound_returnsSnapshotLinesRefNoAndNotes() throws Exception {
        String payload = objectMapper.writeValueAsString(manualRequest("REQ-1", 3));
        WarehouseInboundAdjustment existing = row("WIA-DETAIL",
                WarehouseInboundApprovalService.KIND_MANUAL_INBOUND, payload);
        when(adjustmentRepository.findByDocNo("WIA-DETAIL")).thenReturn(Optional.of(existing));

        var detail = service.detail("WIA-DETAIL");

        assertEquals("WH-1", detail.warehouseId());
        assertEquals("REF-1", detail.refNo());
        assertEquals("盘盈补录", detail.notes());
        assertEquals(1, detail.lines().size());
        assertEquals("SKU-1", detail.lines().get(0).skuId());
        assertEquals(3, detail.lines().get(0).quantity());
    }

    @Test
    void detail_binInbound_returnsSkuBinAndQuantity() throws Exception {
        WarehouseInboundAdjustment existing = row("WIA-BIN",
                WarehouseInboundApprovalService.KIND_BIN_INBOUND, contentPayload(5));
        when(adjustmentRepository.findByDocNo("WIA-BIN")).thenReturn(Optional.of(existing));

        var detail = service.detail("WIA-BIN");

        assertEquals("A-01", detail.binCode());
        assertEquals("SKU-1", detail.skuId());
        assertEquals("B-1", detail.batchNo());
        assertEquals(5, detail.quantity());
        assertTrue(detail.lines().isEmpty());
    }
}
