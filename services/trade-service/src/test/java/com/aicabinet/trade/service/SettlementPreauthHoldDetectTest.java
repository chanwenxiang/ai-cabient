package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import com.aicabinet.trade.domain.ShoppingSession;
import com.aicabinet.trade.mapper.CabinetOrderLineMapper;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.aicabinet.trade.mapper.ShoppingSessionMapper;
import com.aicabinet.trade.support.ApiMessages;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * AP-02 丢失更新修复（2026-12-08）：detectUnpaidBeforeCharge 的 hold 必须读
 * consumer_preauth_hold 表（权威），不得读 session 快照——快照会被开门事务里的
 * 旧副本 transition 覆盖回 0/NONE，把「可用+冻结恰好够」的结算误落 PENDING 欠款
 * （实锤：user 20 ¥3 余额买 ¥3 雪碧，被自家 ¥0.10 预授权冻结挤成欠款）。
 */
class SettlementPreauthHoldDetectTest {

    @Test
    void detectUnpaid_usesHoldTable_notClobberedSessionSnapshot() {
        ShoppingSessionMapper sessionRepository = mock(ShoppingSessionMapper.class);
        CabinetOrderMapper orderRepository = mock(CabinetOrderMapper.class);
        CabinetOrderLineMapper orderLineRepository = mock(CabinetOrderLineMapper.class);
        DeviceValidationService deviceValidationService = mock(DeviceValidationService.class);
        InventoryService inventoryService = mock(InventoryService.class);
        OrderPaymentService orderPaymentService = mock(OrderPaymentService.class);
        UserValidationService userValidationService = mock(UserValidationService.class);
        CouponService couponService = mock(CouponService.class);
        MemberService memberService = mock(MemberService.class);
        RevenueSplitService revenueSplitService = mock(RevenueSplitService.class);
        NotificationService notificationService = mock(NotificationService.class);
        DisplaySnapshotHelper displaySnapshotHelper = mock(DisplaySnapshotHelper.class);
        SettlementOrderSupport orderSupport = mock(SettlementOrderSupport.class);
        OpsExceptionService opsExceptionService = mock(OpsExceptionService.class);
        RiskControlService riskControlService = mock(RiskControlService.class);
        ConsumerPreauthService consumerPreauthService = mock(ConsumerPreauthService.class);

        when(consumerPreauthService.frozenHoldCents("S-AP02")).thenReturn(10);
        when(userValidationService.canChargeViaPasswordFree(anyLong(), any())).thenReturn(false);

        SettlementOrderFinalizeService service = new SettlementOrderFinalizeService(
                sessionRepository, orderRepository, orderLineRepository, deviceValidationService,
                inventoryService, orderPaymentService, userValidationService, couponService, memberService,
                revenueSplitService, notificationService, displaySnapshotHelper,
                orderSupport, opsExceptionService, riskControlService, consumerPreauthService,
                org.mockito.Mockito.mock(PlatformCouponCostLedgerService.class), null);
        org.springframework.test.util.ReflectionTestUtils.setField(service, "self", service);

        // 会话快照 = 被覆盖后的 0/NONE（bug 现场）；余额 300 / 冻结 10 / 货款 300
        ShoppingSession session = new ShoppingSession();
        session.setSessionId("S-AP02");
        session.setUserId(20L);
        session.setDeviceId("DEV-AP02");
        session.setPreauthCents(0);
        session.setPreauthStatus("NONE");

        org.mockito.Mockito.doAnswer(inv -> {
            CabinetOrder o = inv.getArgument(0);
            o.setGrossAmountCents(300);
            o.setOriginalAmountCents(300);
            o.setTotalAmountCents(300);
            CabinetOrderLine line = new CabinetOrderLine();
            line.setSkuId("100013");
            line.setQuantity(1);
            line.setLineAmountCents(300);
            o.setLines(new ArrayList<>(List.of(line)));
            return null;
        }).when(orderSupport).applyItemsToOrder(any(CabinetOrder.class), anyList());

        // 模拟旧 bug：validate 收到 hold=0 时 spendable=290<300 抛不足；
        // 修复后收到 hold=10 ⇒ spendable=300 放行（void 方法，mock 默认 no-op 即放行）。
        org.mockito.Mockito.doThrow(new BalanceInsufficientException(ApiMessages.INSUFFICIENT_BALANCE))
                .when(userValidationService).validateSufficientBalanceForCharge(eq(20L), eq(300), eq(0));

        // 扣款抛「余额不足类 412」→ 走 settleAsPending；关键是 chargeOrder 必须被调到
        // （旧 bug 在 detect 阶段就 early-PENDING，根本走不到 chargeOrder）
        org.mockito.Mockito.doThrow(new ResponseStatusException(
                org.springframework.http.HttpStatus.PRECONDITION_FAILED, ApiMessages.INSUFFICIENT_BALANCE))
                .when(orderPaymentService).chargeOrder(any(CabinetOrder.class));

        var dto = service.finalizeOrder(session, List.of(new com.aicabinet.trade.recognition.RecognizedItem("100013", 1, 1f)));

        // 核心判据①：validate 必须拿到 hold=10（读 hold 表），而非快照的 0
        verify(userValidationService).validateSufficientBalanceForCharge(eq(20L), eq(300), eq(10));
        // 核心判据②：chargeOrder 被调到（未在 detect 阶段误判欠款 early-PENDING）
        verify(orderPaymentService).chargeOrder(any(CabinetOrder.class));
        // orderSupport 为 mock ⇒ dto=null 属预期，不在此断言
        org.junit.jupiter.api.Assertions.assertNull(dto);
    }
}
