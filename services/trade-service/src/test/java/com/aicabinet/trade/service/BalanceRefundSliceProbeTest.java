package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.BalanceRefundAllocation;
import com.aicabinet.trade.domain.BalanceRefundRequest;
import com.aicabinet.trade.mapper.BalanceRefundAllocationMapper;
import com.aicabinet.trade.mapper.BalanceRefundRequestMapper;
import com.aicabinet.trade.mapper.RechargeOrderMapper;
import com.aicabinet.trade.mapper.UserAccountMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AU-140（2026-10-18 批次 3）回归钉：余额退款切片渠道异常后的三态查单确认。
 * <p>旧实现「渠道异常=失败」⇒ 冲回 + 续退换 outRefundNo 重退 ⇒ HTTP 超时但渠道已受理时
 * 双退，且 WeChatRefundReconciler 不覆盖余额切片号（无对账兜底）。修复后：
 * ACCEPTED（SUCCESS）按成功推进并补渠道 finalize；PROCESSING/UNKNOWN 保持在途不冲回；
 * NOT_FOUND（404/ABNORMAL/CLOSED）走原失败冲回。</p>
 */
@ExtendWith(MockitoExtension.class)
class BalanceRefundSliceProbeTest {

    @Mock BalanceRefundRequestMapper requestMapper;
    @Mock BalanceRefundAllocationMapper allocationMapper;
    @Mock UserAccountMapper accountMapper;
    @Mock RechargeOrderMapper rechargeOrderMapper;
    @Mock PaymentService paymentService;
    @Mock BalanceLedgerService balanceLedgerService;
    @Mock PermissionService permissionService;
    @Mock AdminAuditService auditService;
    @Mock DistributedLockService distributedLockService;
    @Mock ApprovalWorkflowService approvalWorkflowService;
    @Mock SystemConfigService systemConfigService;

    BalanceRefundService service;
    BalanceRefundService spySelf;

    @BeforeEach
    void setUp() {
        service = new BalanceRefundService(requestMapper, allocationMapper, accountMapper,
                rechargeOrderMapper, paymentService, balanceLedgerService, permissionService,
                auditService, distributedLockService, approvalWorkflowService, systemConfigService,
                null);
        // runChannelSlices 经 self 调 markRefundSuccess / markRefundFailedAndReverse——
        // 用 spy 自注入隔离这两个落库面，聚焦三态分支本身
        spySelf = spy(service);
        ReflectionTestUtils.setField(service, "self", spySelf);
    }

    private BalanceRefundRequest req() {
        BalanceRefundRequest r = new BalanceRefundRequest();
        r.setRequestId(901L);
        r.setRequestNo("BR-901");
        r.setUserId(903L);
        r.setAmountCents(400);
        r.setStatus("PROCESSING");
        return r;
    }

    private BalanceRefundAllocation alloc() {
        BalanceRefundAllocation a = new BalanceRefundAllocation();
        a.setRequestId(901L);
        a.setRechargeOrderId("RC-1");
        a.setAmountCents(400);
        a.setOutRefundNo("BR901-S1");
        return a;
    }

    private void channelThrows() {
        when(paymentService.refundRechargeChannelPartial(anyString(), anyInt(), anyString(), anyString()))
                .thenThrow(new RuntimeException("channel read timeout"));
    }

    @Test
    void probeAccepted_countsSliceSucceeded_noReverse() {
        BalanceRefundRequest r = req();
        channelThrows();
        when(paymentService.probeChannelRefundAccepted("RC-1", "BR901-S1"))
                .thenReturn(PaymentService.SliceRefundProbe.ACCEPTED);
        doReturn(r).when(spySelf).markRefundSuccess(901L);

        BalanceRefundRequest out = ReflectionTestUtils.invokeMethod(service, "runChannelSlices",
                r, List.of(alloc()), List.of());

        assertEquals(r, out);
        verify(paymentService).finalizeChannelPartialRefundQuietly("RC-1", 400, "BR901-S1");
        verify(spySelf, never()).markRefundFailedAndReverse(anyLong(), anyList(), anyList(), any(RuntimeException.class));
    }

    @Test
    void probeNotFound_keepsLegacyFailAndReverse() {
        BalanceRefundRequest r = req();
        channelThrows();
        when(paymentService.probeChannelRefundAccepted("RC-1", "BR901-S1"))
                .thenReturn(PaymentService.SliceRefundProbe.NOT_FOUND);
        doReturn(r).when(spySelf).markRefundFailedAndReverse(anyLong(), anyList(), anyList(), any(RuntimeException.class));

        assertThrows(IllegalStateException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "runChannelSlices",
                        r, List.of(alloc()), List.of()));

        verify(spySelf).markRefundFailedAndReverse(anyLong(), anyList(), anyList(), any(RuntimeException.class));
        verify(paymentService, never()).finalizeChannelPartialRefundQuietly(anyString(), anyInt(), anyString());
    }

    @Test
    void probeProcessing_keepsSliceInFlightWithoutFinalizeOrReverse() {
        BalanceRefundRequest r = req();
        channelThrows();
        when(paymentService.probeChannelRefundAccepted("RC-1", "BR901-S1"))
                .thenReturn(PaymentService.SliceRefundProbe.PROCESSING);
        doReturn(r).when(spySelf).markChannelSliceProgress(anyLong(), anyList());

        BalanceRefundRequest out = ReflectionTestUtils.invokeMethod(service, "runChannelSlices",
                r, List.of(alloc()), List.of());

        assertEquals(r, out);
        verify(spySelf).markChannelSliceProgress(eq(901L), anyList());
        verify(paymentService, never()).finalizeChannelPartialRefundQuietly(anyString(), anyInt(), anyString());
        verify(spySelf, never()).markRefundFailedAndReverse(anyLong(), anyList(), anyList(), any(RuntimeException.class));
    }

    @Test
    void probeUnknown_keepsDebitAndWaitsForReconciliation() {
        BalanceRefundRequest r = req();
        channelThrows();
        when(paymentService.probeChannelRefundAccepted("RC-1", "BR901-S1"))
                .thenReturn(PaymentService.SliceRefundProbe.UNKNOWN);
        doReturn(r).when(spySelf).markChannelSliceProgress(anyLong(), anyList());

        BalanceRefundRequest out = ReflectionTestUtils.invokeMethod(service, "runChannelSlices",
                r, List.of(alloc()), List.of());

        assertEquals(r, out);
        verify(spySelf).markChannelSliceProgress(eq(901L), anyList());
        verify(paymentService, never()).finalizeChannelPartialRefundQuietly(anyString(), anyInt(), anyString());
        verify(spySelf, never()).markRefundFailedAndReverse(anyLong(), anyList(), anyList(), any(RuntimeException.class));
    }

    /** probe 无异常路径不受影响：渠道正常成功时不得触发查单。 */
    @Test
    void channelProcessing_keepsRequestProcessingWithoutReversing() {
        BalanceRefundRequest r = req();
        when(paymentService.refundRechargeChannelPartial(anyString(), anyInt(), anyString(), anyString()))
                .thenReturn(new PaymentService.ChannelRefundResult("BR901-S1", "PROCESSING"));
        doReturn(r).when(spySelf).markChannelSliceProgress(anyLong(), anyList());

        BalanceRefundRequest out = ReflectionTestUtils.invokeMethod(service, "runChannelSlices",
                r, List.of(alloc()), List.of());

        assertSame(r, out);
        verify(spySelf).markChannelSliceProgress(eq(901L), anyList());
        verify(spySelf, never()).markRefundSuccess(anyLong());
        verify(spySelf, never()).markRefundFailedAndReverse(anyLong(), anyList(), anyList(), any());
    }

    @Test
    void channelSuccess_doesNotProbe() {
        BalanceRefundRequest r = req();
        when(paymentService.refundRechargeChannelPartial(anyString(), anyInt(), anyString(), anyString()))
                .thenReturn(new PaymentService.ChannelRefundResult("BR901-S1", "SUCCESS"));
        doReturn(r).when(spySelf).markRefundSuccess(901L);

        ReflectionTestUtils.invokeMethod(service, "runChannelSlices",
                r, List.of(alloc()), List.of());

        verify(paymentService, never()).probeChannelRefundAccepted(anyString(), anyString());
    }

    @Test
    void processingSliceBeforeDefinitiveFailure_isNotReversedOrMarkedFailed() {
        BalanceRefundRequest r = req();
        r.setAmountCents(400);
        BalanceRefundAllocation inFlight = alloc(1L, "RC-1", 200, "BR901-S1");
        BalanceRefundAllocation failed = alloc(2L, "RC-2", 200, "BR901-S2");
        when(paymentService.refundRechargeChannelPartial(eq("RC-1"), eq(200), anyString(), eq("BR901-S1")))
                .thenReturn(new PaymentService.ChannelRefundResult("BR901-S1", "PROCESSING"));
        when(paymentService.refundRechargeChannelPartial(eq("RC-2"), eq(200), anyString(), eq("BR901-S2")))
                .thenThrow(new RuntimeException("channel read timeout"));
        when(paymentService.probeChannelRefundAccepted("RC-2", "BR901-S2"))
                .thenReturn(PaymentService.SliceRefundProbe.NOT_FOUND);
        when(requestMapper.selectByIdForUpdate(901L)).thenReturn(Optional.of(r));
        when(allocationMapper.findByRequestId(901L)).thenReturn(List.of(inFlight, failed));

        assertThrows(IllegalStateException.class,
                () -> ReflectionTestUtils.invokeMethod(service, "runChannelSlices",
                        r, List.of(inFlight, failed), List.of()));

        verify(balanceLedgerService).change(eq(903L), eq(200), eq("BALANCE_REFUND_REVERSAL"),
                eq("901"), anyString(), anyString());
        verify(allocationMapper, never()).updateStatus(1L, "FAILED");
        verify(allocationMapper).updateStatus(2L, "FAILED");
        assertEquals("PROCESSING", r.getStatus(), "仍有渠道在途切片时申请不得落 FAILED");
    }

    @Test
    void inFlightSuccess_withFailedSibling_becomesPartialAndCanResume() {
        BalanceRefundRequest r = req();
        BalanceRefundAllocation inFlight = alloc(1L, "RC-1", 200, "BR901-S1");
        BalanceRefundAllocation failed = alloc(2L, "RC-2", 200, "BR901-S2");
        failed.setStatus("FAILED");
        when(allocationMapper.findByOutRefundNoForUpdate("BR901-S1")).thenReturn(Optional.of(inFlight));
        when(requestMapper.selectByIdForUpdate(901L)).thenReturn(Optional.of(r));
        when(allocationMapper.updateStatusIfCurrent(1L, "PROCESSING", "SUCCEEDED"))
                .thenAnswer(inv -> {
                    inFlight.setStatus("SUCCEEDED");
                    return 1;
                });
        when(allocationMapper.findByRequestId(901L)).thenReturn(List.of(inFlight, failed));

        service.confirmChannelSliceSuccess("BR901-S1");

        assertEquals("PARTIAL", r.getStatus(), "失败兄弟片必须保留续退入口，不能卡 PROCESSING");
    }

    @Test
    void oneSliceFails_whileAnotherInFlight_keepsRequestProcessing() {
        BalanceRefundRequest r = req();
        BalanceRefundAllocation failed = alloc(1L, "RC-1", 200, "BR901-S1");
        BalanceRefundAllocation inFlight = alloc(2L, "RC-2", 200, "BR901-S2");
        when(allocationMapper.findByOutRefundNoForUpdate("BR901-S1")).thenReturn(Optional.of(failed));
        when(requestMapper.selectByIdForUpdate(901L)).thenReturn(Optional.of(r));
        when(allocationMapper.updateStatusIfCurrent(1L, "PROCESSING", "FAILED"))
                .thenAnswer(inv -> {
                    failed.setStatus("FAILED");
                    return 1;
                });
        when(allocationMapper.findByRequestId(901L)).thenReturn(List.of(failed, inFlight));
        when(requestMapper.failIfProcessing(eq(901L), eq("PROCESSING"), anyString(), any()))
                .thenReturn(1);

        service.failChannelSlice("BR901-S1", "ABNORMAL");

        assertEquals("PROCESSING", r.getStatus(), "仍有在途片时不得提前转 PARTIAL 重划切片");
    }

    /** 2026-12-03：多切片中段遇 UNKNOWN 中断时，后续从未发往渠道的切片必须标 FAILED 并冲回其扣款，绝不能留在 PROCESSING 永久悬空。 */
    @Test
    void probeUnknown_withUnattemptedTrailingSlices_reversesOnlyUnattemptedAndKeepsUnknownProcessing() {
        BalanceRefundRequest r = req();
        r.setAmountCents(900);
        BalanceRefundAllocation s1 = alloc(1L, "RC-1", 300, "BR901-S1");
        BalanceRefundAllocation s2 = alloc(2L, "RC-2", 300, "BR901-S2");
        BalanceRefundAllocation s3 = alloc(3L, "RC-3", 300, "BR901-S3");

        when(paymentService.refundRechargeChannelPartial(eq("RC-1"), eq(300), anyString(), eq("BR901-S1")))
                .thenReturn(new PaymentService.ChannelRefundResult("BR901-S1", "SUCCESS"));
        when(paymentService.refundRechargeChannelPartial(eq("RC-2"), eq(300), anyString(), eq("BR901-S2")))
                .thenThrow(new RuntimeException("timeout"));
        when(paymentService.probeChannelRefundAccepted("RC-2", "BR901-S2"))
                .thenReturn(PaymentService.SliceRefundProbe.UNKNOWN);
        when(requestMapper.selectByIdForUpdate(901L)).thenReturn(Optional.of(r));
        when(allocationMapper.updateStatusIfCurrent(1L, "PROCESSING", "SUCCEEDED")).thenAnswer(inv -> {
            s1.setStatus("SUCCEEDED");
            return 1;
        });
        when(allocationMapper.updateStatusIfCurrent(3L, "PROCESSING", "FAILED")).thenAnswer(inv -> {
            s3.setStatus("FAILED");
            return 1;
        });
        when(allocationMapper.findByRequestId(901L)).thenReturn(List.of(s1, s2, s3));

        BalanceRefundRequest out = ReflectionTestUtils.invokeMethod(service, "runChannelSlices",
                r, List.of(s1, s2, s3), List.of());

        assertEquals("PROCESSING", out.getStatus());
        assertEquals("SUCCEEDED", s1.getStatus());
        assertEquals("PROCESSING", s2.getStatus(), "UNKNOWN 切片保持在途等待核对");
        assertEquals("FAILED", s3.getStatus(), "未发起的尾部切片应标 FAILED");
        verify(balanceLedgerService).change(eq(903L), eq(300), eq("BALANCE_REFUND_REVERSAL"),
                eq("901"), eq("BALANCE_REFUND_REVERSAL:BR-901:U:BR901-S3:1"), anyString());
        verify(paymentService, never()).refundRechargeChannelPartial(eq("RC-3"), anyInt(), anyString(), anyString());
    }

    private BalanceRefundAllocation alloc(long id, String rechargeOrderId, int cents, String outRefundNo) {
        BalanceRefundAllocation a = new BalanceRefundAllocation();
        a.setAllocationId(id);
        a.setRequestId(901L);
        a.setRechargeOrderId(rechargeOrderId);
        a.setAmountCents(cents);
        a.setOutRefundNo(outRefundNo);
        a.setStatus("PROCESSING");
        return a;
    }
}
