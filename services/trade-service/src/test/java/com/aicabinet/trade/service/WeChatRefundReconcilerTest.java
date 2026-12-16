package com.aicabinet.trade.service;

import com.aicabinet.trade.config.WeChatPayProperties;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import com.aicabinet.trade.payment.WeChatPayClient;
import com.aicabinet.trade.payment.WeChatPayV3Client;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class WeChatRefundReconcilerTest {

    @Mock PaymentOperationMapper paymentOperationMapper;
    @Mock WeChatPayClient weChatPayClient;
    @Mock WeChatPayV3Client weChatPayV3Client;
    @Mock OpsAlertDispatcher opsAlertDispatcher;
    @Mock OrderPaymentService orderPaymentService;
    @Mock PaymentService paymentService;
    @Mock BalanceRefundService balanceRefundService;
    @Mock RefundResumeService refundResumeService;

    private WeChatRefundReconciler reconciler;

    @BeforeEach
    void setUp() {
        reconciler = new WeChatRefundReconciler(
                paymentOperationMapper, weChatPayClient, opsAlertDispatcher, orderPaymentService);
        when(weChatPayClient.v3()).thenReturn(weChatPayV3Client);
        when(weChatPayV3Client.properties()).thenReturn(new WeChatPayProperties(
                true, "app", "mch", "https://example.invalid/notify", "key", "serial", "private", "cert", false));
    }

    private PaymentOperation pending(String status) {
        PaymentOperation op = new PaymentOperation();
        op.setOperationId("OP-1");
        op.setOrderId("ORDER-1");
        op.setUserId(1L);
        op.setOperationType("REFUND");
        op.setAmountCents(200);
        op.setChannel("WECHAT");
        op.setStatus(status);
        op.setIdempotencyKey("REFUND:ORDER-1:200");
        op.setGatewayTradeNo("12345678901234567890");
        op.setReason("退款 [refund:PROCESSING]");
        return op;
    }

    @Test
    void processingThenAbnormal_marksFailedWithoutLocalRefund() {
        PaymentOperation op = pending("REFUND_PROCESSING");
        when(paymentOperationMapper.findWechatRefundsAwaitingConfirmation()).thenReturn(List.of(op));
        when(weChatPayV3Client.queryRefund("ORDER-1", op.getGatewayTradeNo()))
                .thenReturn(new ObjectMapper().valueToTree(Map.of("status", "ABNORMAL")));
        when(paymentOperationMapper.finishProcessingRefund(
                op.getOperationId(), op.getReason(), "退款 [refund:ABNORMAL]", "REFUND_FAILED"))
                .thenReturn(1);

        assertEquals(1, reconciler.advanceProcessingRefunds());

        verify(orderPaymentService, never()).confirmProcessingOrderRefund(any());
        verify(opsAlertDispatcher).send(eq("WECHAT_REFUND_ABNORMAL"), anyString(),
                eq("opId=OP-1 outRefundNo=12345678901234567890 本地未记已退"));
    }

    @Test
    void processingThenSuccess_confirmsLocalRefund() {
        PaymentOperation op = pending("REFUND_PROCESSING");
        when(paymentOperationMapper.findWechatRefundsAwaitingConfirmation()).thenReturn(List.of(op));
        when(weChatPayV3Client.queryRefund("ORDER-1", op.getGatewayTradeNo()))
                .thenReturn(new ObjectMapper().valueToTree(Map.of("status", "SUCCESS")));
        when(orderPaymentService.confirmProcessingOrderRefund(op)).thenReturn(true);

        assertEquals(1, reconciler.advanceProcessingRefunds());

        verify(orderPaymentService).confirmProcessingOrderRefund(op);
        verify(opsAlertDispatcher, never()).send(anyString(), anyString(), anyString());
    }

    @Test
    void rechargeProcessingThenSuccess_finalizesRechargeAndBalanceSlice() {
        PaymentOperation op = pending("REFUND_PROCESSING");
        op.setOrderId(null);
        op.setOperationType("RECHARGE_REFUND");
        op.setReason("充值退款 [refund:PROCESSING] #RC-1");
        WeChatRefundReconciler service = new WeChatRefundReconciler(
                paymentOperationMapper, weChatPayClient, opsAlertDispatcher, orderPaymentService,
                paymentService, balanceRefundService, refundResumeService);
        when(paymentOperationMapper.findWechatRefundsAwaitingConfirmation()).thenReturn(List.of(op));
        when(weChatPayV3Client.queryRefund("RC-1", op.getGatewayTradeNo()))
                .thenReturn(new ObjectMapper().valueToTree(Map.of("status", "SUCCESS")));
        when(paymentService.confirmRechargeChannelRefundWithoutLocalCompensation(
                "RC-1", op, "SUCCESS", "充值退款 [refund:SUCCESS] #RC-1")).thenReturn(true);
        when(balanceRefundService.hasChannelSlice(op.getGatewayTradeNo())).thenReturn(true);

        assertEquals(1, service.advanceProcessingRefunds());

        verify(paymentService).confirmRechargeChannelRefundWithoutLocalCompensation(
                "RC-1", op, "SUCCESS", "充值退款 [refund:SUCCESS] #RC-1");
        verify(balanceRefundService).confirmChannelSliceSuccess(op.getGatewayTradeNo());
        verify(paymentService).markRechargeRefundContextDone(op);
    }

    @Test
    void rechargeProcessingThenAbnormal_marksSliceFailedWithoutFinalizingRecharge() {
        PaymentOperation op = pending("REFUND_PROCESSING");
        op.setOrderId(null);
        op.setOperationType("RECHARGE_REFUND");
        op.setReason("充值退款 [refund:PROCESSING] #RC-1");
        WeChatRefundReconciler service = new WeChatRefundReconciler(
                paymentOperationMapper, weChatPayClient, opsAlertDispatcher, orderPaymentService,
                paymentService, balanceRefundService, refundResumeService);
        when(paymentOperationMapper.findWechatRefundsAwaitingConfirmation()).thenReturn(List.of(op));
        when(weChatPayV3Client.queryRefund("RC-1", op.getGatewayTradeNo()))
                .thenReturn(new ObjectMapper().valueToTree(Map.of("status", "ABNORMAL")));
        when(paymentService.confirmRechargeChannelRefundWithoutLocalCompensation(
                "RC-1", op, "ABNORMAL", "充值退款 [refund:ABNORMAL] #RC-1")).thenReturn(true);
        when(balanceRefundService.hasChannelSlice(op.getGatewayTradeNo())).thenReturn(true);

        assertEquals(1, service.advanceProcessingRefunds());

        verify(paymentService).confirmRechargeChannelRefundWithoutLocalCompensation(
                "RC-1", op, "ABNORMAL", "充值退款 [refund:ABNORMAL] #RC-1");
        verify(balanceRefundService).failChannelSlice(op.getGatewayTradeNo(), "充值退款 [refund:ABNORMAL] #RC-1");
        verify(paymentService).markRechargeRefundContextDone(op);
        verify(paymentService, never()).finalizeChannelPartialRefund(anyString(), anyInt(), anyString());
    }

    @Test
    void rechargeProcessingThenNotFound_marksSliceFailedAndCompensates() {
        PaymentOperation op = pending("REFUND_PROCESSING");
        op.setOrderId(null);
        op.setOperationType("RECHARGE_REFUND");
        op.setReason("充值退款 [refund:PENDING] #RC-1");
        WeChatRefundReconciler service = new WeChatRefundReconciler(
                paymentOperationMapper, weChatPayClient, opsAlertDispatcher, orderPaymentService,
                paymentService, balanceRefundService, refundResumeService);
        when(paymentOperationMapper.findWechatRefundsAwaitingConfirmation()).thenReturn(List.of(op));
        when(weChatPayV3Client.queryRefund("RC-1", op.getGatewayTradeNo()))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_EXISTS"));
        when(paymentService.confirmRechargeChannelRefundWithoutLocalCompensation(
                "RC-1", op, "NOT_FOUND", "充值退款 [refund:NOT_FOUND] #RC-1")).thenReturn(true);
        when(balanceRefundService.hasChannelSlice(op.getGatewayTradeNo())).thenReturn(true);

        assertEquals(1, service.advanceProcessingRefunds());

        verify(paymentService).confirmRechargeChannelRefundWithoutLocalCompensation(
                "RC-1", op, "NOT_FOUND", "充值退款 [refund:NOT_FOUND] #RC-1");
        verify(balanceRefundService).failChannelSlice(
                op.getGatewayTradeNo(), "充值退款 [refund:NOT_FOUND] #RC-1");
        verify(paymentService).markRechargeRefundContextDone(op);
    }

    @Test
    void orderProcessingThenNotFound_marksFailedWithoutLocalRefund() {
        PaymentOperation op = pending("REFUND_PROCESSING");
        when(paymentOperationMapper.findWechatRefundsAwaitingConfirmation()).thenReturn(List.of(op));
        when(weChatPayV3Client.queryRefund("ORDER-1", op.getGatewayTradeNo()))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_EXISTS"));
        when(paymentOperationMapper.finishProcessingRefund(
                op.getOperationId(), op.getReason(), "退款 [refund:NOT_FOUND]", "REFUND_FAILED"))
                .thenReturn(1);

        assertEquals(1, reconciler.advanceProcessingRefunds());

        verify(paymentOperationMapper).finishProcessingRefund(
                op.getOperationId(), op.getReason(), "退款 [refund:NOT_FOUND]", "REFUND_FAILED");
        verify(orderPaymentService, never()).confirmProcessingOrderRefund(any());
        verify(opsAlertDispatcher).send(eq("WECHAT_REFUND_NOT_FOUND"), anyString(),
                eq("opId=OP-1 outRefundNo=12345678901234567890 渠道未受理，本地未记已退"));
    }

    @Test
    void legacyCompletedThenNotFound_marksReasonAndContextDoneToLeaveScanSet() {
        PaymentOperation op = pending("COMPLETED");
        op.setOrderId(null);
        op.setOperationType("RECHARGE_REFUND");
        op.setReason("充值退款 [refund:PROCESSING] #RC-1");
        when(paymentOperationMapper.findWechatRefundsAwaitingConfirmation()).thenReturn(List.of(op));
        when(weChatPayV3Client.queryRefund("RC-1", op.getGatewayTradeNo()))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_EXISTS"));
        // WA-064 分支有 paymentService != null 守卫：默认 setUp 用 4 参旧构造（paymentService=null），
        // 本用例须用带 paymentService 的构造才能命中收尾路径。
        WeChatRefundReconciler service = new WeChatRefundReconciler(
                paymentOperationMapper, weChatPayClient, opsAlertDispatcher, orderPaymentService,
                paymentService, balanceRefundService, refundResumeService);

        assertEquals(1, service.advanceProcessingRefunds());

        verify(paymentOperationMapper).updateById(op);
        // WA-064：localStatus=CHANNEL_FINALIZED 的行不在 reason 扫描臂上，必须再走既有收尾
        // 把 refund_context.localStatus CAS 成 DONE 移出扫描集，否则每轮重命中重复告警。
        verify(paymentService).markRechargeRefundContextDone(op);
        assertEquals("充值退款 [refund:NOT_FOUND] #RC-1", op.getReason());
        verify(opsAlertDispatcher).send(eq("WECHAT_REFUND_NOT_FOUND_LEGACY_LOCAL_REVIEW"), anyString(),
                eq("opId=OP-1 outRefundNo=12345678901234567890 须人工核对本地退款冲正"));
    }

    @Test
    void legacyCompletedThenAbnormal_requiresManualDownstreamReview() {
        PaymentOperation op = pending("COMPLETED");
        when(paymentOperationMapper.findWechatRefundsAwaitingConfirmation()).thenReturn(List.of(op));
        when(weChatPayV3Client.queryRefund("ORDER-1", op.getGatewayTradeNo()))
                .thenReturn(new ObjectMapper().valueToTree(Map.of("status", "ABNORMAL")));

        assertEquals(1, reconciler.advanceProcessingRefunds());

        verify(paymentOperationMapper).updateById(op);
        verify(opsAlertDispatcher).send(eq("WECHAT_REFUND_ABNORMAL_LEGACY_LOCAL_REVIEW"), anyString(),
                eq("opId=OP-1 outRefundNo=12345678901234567890 存量本地已退，须人工核对券/分账/订单冲正"));
    }

    @Test
    void processingThenClosed_marksFailedAndAlerts() {
        // 2026-12-12：CLOSED（退款单已关闭，钱没退）此前落兜底 else，只改 reason、永不落终态、
        // 每分钟重扫还计数「查单推进 1 笔」⇒ 退款永久悬挂且看起来在推进。
        PaymentOperation op = pending("REFUND_PROCESSING");
        when(paymentOperationMapper.findWechatRefundsAwaitingConfirmation()).thenReturn(List.of(op));
        when(weChatPayV3Client.queryRefund("ORDER-1", op.getGatewayTradeNo()))
                .thenReturn(new ObjectMapper().valueToTree(Map.of("status", "CLOSED")));
        when(paymentOperationMapper.finishProcessingRefund(
                op.getOperationId(), op.getReason(), "退款 [refund:CLOSED]", "REFUND_FAILED"))
                .thenReturn(1);

        assertEquals(1, reconciler.advanceProcessingRefunds());

        verify(orderPaymentService, never()).confirmProcessingOrderRefund(any());
        verify(opsAlertDispatcher).send(eq("WECHAT_REFUND_CLOSED"), anyString(),
                eq("opId=OP-1 outRefundNo=12345678901234567890 渠道已关闭该退款单，不会再退； 本地未记已退"));
    }

    @Test
    void processingThenAbnormal_reportsRefundFailedManualException() {
        // N-003：查询确认 ABNORMAL 落 REFUND_FAILED 时，复用 ops_exception 挂单笔台账（带对账指引）
        PaymentOperation op = pending("REFUND_PROCESSING");
        when(paymentOperationMapper.findWechatRefundsAwaitingConfirmation()).thenReturn(List.of(op));
        when(weChatPayV3Client.queryRefund("ORDER-1", op.getGatewayTradeNo()))
                .thenReturn(new ObjectMapper().valueToTree(Map.of("status", "ABNORMAL")));
        when(paymentOperationMapper.finishProcessingRefund(
                op.getOperationId(), op.getReason(), "退款 [refund:ABNORMAL]", "REFUND_FAILED"))
                .thenReturn(1);
        OpsExceptionService opsExceptionService = org.mockito.Mockito.mock(OpsExceptionService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(
                reconciler, "opsExceptionService", opsExceptionService);

        assertEquals(1, reconciler.advanceProcessingRefunds());

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(opsExceptionService).report(eq("REFUND_FAILED_MANUAL"), eq("HIGH"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class), eq("OP-1"),
                eq("渠道退款失败待人工处置"), detail.capture());
        assertTrue(detail.getValue().contains("opId=OP-1"));
        assertTrue(detail.getValue().contains("orderId=ORDER-1"));
        assertTrue(detail.getValue().contains("channel=WECHAT"));
        assertTrue(detail.getValue().contains("amountCents=200"));
        assertTrue(detail.getValue().contains("渠道状态=ABNORMAL"));
        assertTrue(detail.getValue().contains("payment_reconciliation"));
    }

    @Test
    void processingThenAbnormal_conditionalUpdateMiss_doesNotReport() {
        // N-003 幂等：条件 UPDATE 返回 0（被别的实例推进）⇒ 不建卡、不重复报
        PaymentOperation op = pending("REFUND_PROCESSING");
        when(paymentOperationMapper.findWechatRefundsAwaitingConfirmation()).thenReturn(List.of(op));
        when(weChatPayV3Client.queryRefund("ORDER-1", op.getGatewayTradeNo()))
                .thenReturn(new ObjectMapper().valueToTree(Map.of("status", "ABNORMAL")));
        when(paymentOperationMapper.finishProcessingRefund(
                op.getOperationId(), op.getReason(), "退款 [refund:ABNORMAL]", "REFUND_FAILED"))
                .thenReturn(0);
        OpsExceptionService opsExceptionService = org.mockito.Mockito.mock(OpsExceptionService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(
                reconciler, "opsExceptionService", opsExceptionService);

        assertEquals(0, reconciler.advanceProcessingRefunds());

        verify(opsExceptionService, never()).report(anyString(), anyString(), any(),
                anyString(), anyString(), anyString());
    }

    @Test
    void processingThenNotFound_reportsRefundFailedManualException() {
        // N-003：查无退款单（NOT_FOUND）同样落 REFUND_FAILED ⇒ 也要挂账
        PaymentOperation op = pending("REFUND_PROCESSING");
        when(paymentOperationMapper.findWechatRefundsAwaitingConfirmation()).thenReturn(List.of(op));
        when(weChatPayV3Client.queryRefund("ORDER-1", op.getGatewayTradeNo()))
                .thenThrow(new ResponseStatusException(HttpStatus.NOT_FOUND, "RESOURCE_NOT_EXISTS"));
        when(paymentOperationMapper.finishProcessingRefund(
                op.getOperationId(), op.getReason(), "退款 [refund:NOT_FOUND]", "REFUND_FAILED"))
                .thenReturn(1);
        OpsExceptionService opsExceptionService = org.mockito.Mockito.mock(OpsExceptionService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(
                reconciler, "opsExceptionService", opsExceptionService);

        assertEquals(1, reconciler.advanceProcessingRefunds());

        ArgumentCaptor<String> detail = ArgumentCaptor.forClass(String.class);
        verify(opsExceptionService).report(eq("REFUND_FAILED_MANUAL"), eq("HIGH"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class), eq("OP-1"),
                eq("渠道退款失败待人工处置"), detail.capture());
        assertTrue(detail.getValue().contains("渠道状态=NOT_FOUND"));
        assertTrue(detail.getValue().contains("payment_reconciliation"));
    }

    @Test
    void unhandledChannelStatus_doesNotFakeProgressAndReportsException() {
        // 未覆盖组合：不得再「每分钟假装推进」，只报去重异常卡点，绝不动资金状态。
        PaymentOperation op = pending("REFUND_PROCESSING");
        op.setReason("退款 [refund:CLOSED]");   // 已标记过 ⇒ nextReason 不变 ⇒ 不写库、不计数
        when(paymentOperationMapper.findWechatRefundsAwaitingConfirmation()).thenReturn(List.of(op));
        when(weChatPayV3Client.queryRefund("ORDER-1", op.getGatewayTradeNo()))
                .thenReturn(new ObjectMapper().valueToTree(Map.of("status", "WEIRD_NEW_STATUS")));
        OpsExceptionService opsExceptionService = org.mockito.Mockito.mock(OpsExceptionService.class);
        org.springframework.test.util.ReflectionTestUtils.setField(
                reconciler, "opsExceptionService", opsExceptionService);

        assertEquals(0, reconciler.advanceProcessingRefunds());

        verify(paymentOperationMapper, never()).updateById(any());
        verify(paymentOperationMapper, never()).finishProcessingRefund(anyString(), anyString(), anyString(), anyString());
        verify(opsAlertDispatcher, never()).send(anyString(), anyString(), anyString());
        verify(opsExceptionService).report(eq("WECHAT_REFUND_STATUS_UNHANDLED"), eq("HIGH"),
                any(OpsExceptionService.ExceptionReport.ExceptionRefs.class),
                eq("OP-1"), anyString(), anyString());
    }
}
