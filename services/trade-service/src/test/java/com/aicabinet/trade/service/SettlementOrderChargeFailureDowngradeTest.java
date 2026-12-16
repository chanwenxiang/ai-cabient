package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.mapper.CabinetOrderMapper;
import com.baomidou.mybatisplus.core.conditions.Wrapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * P1-22 回归钉：渠道**硬失败**后订单不得停在「PAID 但无流水」。
 *
 * <p>缺陷链：{@code prepareSettlement} 在扣款**之前**就把 status 置 PAID 并 save（REQUIRES_NEW
 * 已提交，并发幂等需要），而 {@code chargeOrder} 抛非余额不足异常时原实现直接 throw ⇒
 * 订单留 PAID、payment_operation 零流水；重试时 {@code prepareSettlement} 的 existing 分支
 * 直接返回这个 PAID 单 ⇒ 「钱没扣、单已付」被永久固化。
 *
 * <p>修法：硬失败即回退 PENDING（独立事务提交）+ 风控事件。**不动金额与券** ——
 * 订单金额是按券算好的，清券会与优惠券明细对不上。
 */
class SettlementOrderChargeFailureDowngradeTest {

    private CabinetOrderMapper orderRepository;
    private RiskControlService riskControlService;
    private SettlementOrderFinalizeService service;

    @BeforeEach
    void setUp() {
        orderRepository = mock(CabinetOrderMapper.class);
        riskControlService = mock(RiskControlService.class);
        service = new SettlementOrderFinalizeService(
                null, orderRepository, null, null, null, null, null, null, null, null,
                null, null, null, null, riskControlService, org.mockito.Mockito.mock(ConsumerPreauthService.class),
                org.mockito.Mockito.mock(PlatformCouponCostLedgerService.class), null);
    }

    private static CabinetOrder order(String status) {
        CabinetOrder o = new CabinetOrder();
        o.setOrderId("O-P122");
        o.setUserId(10001L);
        o.setDeviceId("DEV-1");
        o.setTotalAmountCents(1500);
        o.setStatus(status);
        return o;
    }

    private static ResponseStatusException cause() {
        return new ResponseStatusException(HttpStatus.BAD_GATEWAY, "渠道拒付");
    }

    /** 🔴 主判据：PAID 且扣款硬失败 ⇒ 必须回退 PENDING，且回退必须是 CAS（WHERE 带 status）。 */
    @Test
    void paidOrder_hardChargeFailure_isDowngradedToPending() {
        CabinetOrder inMemory = order("PAID");
        CabinetOrder fresh = order("PAID");
        when(orderRepository.findById("O-P122")).thenReturn(Optional.of(fresh));
        when(orderRepository.update(any(), any())).thenReturn(1);

        service.downgradePaidAfterChargeFailure(inMemory, cause());

        assertEquals("PENDING", inMemory.getStatus(), "内存对象也要同步，调用方可能用它组响应");
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Wrapper<CabinetOrder>> cap = ArgumentCaptor.forClass(Wrapper.class);
        verify(orderRepository).update(isNull(), cap.capture());
        assertTrue(cap.getValue().getSqlSegment().contains("status"),
                "降级必须是 CAS：WHERE 必须带 status 条件，实际=" + cap.getValue().getSqlSegment());
        verify(riskControlService).onUnpaidOrderCreated(
                eq(10001L), eq("DEV-1"), eq("O-P122"), eq("CHARGE_HARD_FAILED"), eq(1500L));
    }

    /**
     * 🔴 二轮反假绿：读到 PAID、但写入时已被并发补缴推进（CAS 0 行）⇒ 必须放弃，
     * 不得覆盖、不得报风控。旧实现是「读-判-写 + updateById 全字段覆盖」，这个窗口挡不住。
     */
    @Test
    void paidOrder_concurrentAdvance_casZeroRows_isLeftAlone() {
        CabinetOrder inMemory = order("PAID");
        CabinetOrder fresh = order("PAID");
        when(orderRepository.findById("O-P122")).thenReturn(Optional.of(fresh));
        when(orderRepository.update(any(), any())).thenReturn(0);

        service.downgradePaidAfterChargeFailure(inMemory, cause());

        assertEquals("PAID", inMemory.getStatus(), "CAS 0 行 = 已被并发推进，不得回退");
        verify(riskControlService, never()).onUnpaidOrderCreated(
                anyLong(), anyString(), anyString(), anyString(), anyLong());
    }

    /**
     * 反向：并发补缴已把订单推进成 COMPLETED ⇒ **不得**打回 PENDING。
     *
     * <p>这条比主判据更重要：盲目回退会把「实际已收款」的订单说成未付，
     * 造成另一种账实不符（且用户已付、系统催缴）。
     */
    @Test
    void completedOrder_hardChargeFailure_isLeftAlone() {
        CabinetOrder inMemory = order("PAID");
        CabinetOrder fresh = order("COMPLETED");
        when(orderRepository.findById("O-P122")).thenReturn(Optional.of(fresh));

        service.downgradePaidAfterChargeFailure(inMemory, cause());

        assertEquals("COMPLETED", fresh.getStatus(), "已收款的订单绝不能被回退（P1-22）");
        verify(orderRepository, never()).update(any(), any());
        verify(riskControlService, never()).onUnpaidOrderCreated(
                anyLong(), anyString(), anyString(), anyString(), anyLong());
    }
}
