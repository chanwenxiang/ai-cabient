package com.aicabinet.trade.service;

import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.PaymentOperation;
import com.aicabinet.trade.mapper.PaymentOperationMapper;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 批次C拆分第一刀：OrderPaymentLedgerService 自 OrderPaymentService 纯搬移后的口径钉测。
 * 金额全用非零数字挣（lessons #money-proof）。
 */
class OrderPaymentLedgerServiceTest {

    private static PaymentOperation op(String orderId, String type, int cents, String idemKey, Instant at) {
        PaymentOperation op = new PaymentOperation();
        op.setOrderId(orderId);
        op.setOperationType(type);
        op.setAmountCents(cents);
        op.setIdempotencyKey(idemKey);
        op.setStatus("COMPLETED");
        op.setCreatedAt(at);
        return op;
    }

    private static OrderPaymentLedgerService serviceReturning(List<PaymentOperation> ops) {
        PaymentOperationMapper mapper = (PaymentOperationMapper) Proxy.newProxyInstance(
                OrderPaymentLedgerServiceTest.class.getClassLoader(),
                new Class<?>[]{PaymentOperationMapper.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("findCompletedPaymentOpsByOrderIds".equals(name) || "selectList".equals(name)) {
                        return ops;
                    }
                    // 净额/毛额/已退等 default 方法走真实现（再回到本 proxy 的 selectList）
                    if (method.isDefault()) {
                        return java.lang.reflect.InvocationHandler.invokeDefault(proxy, method, args);
                    }
                    throw new UnsupportedOperationException(name);
                });
        return new OrderPaymentLedgerService(mapper);
    }

    @Test
    void completedLedger_aggregatesWithPerRowClamp() {
        var svc = serviceReturning(List.of(
                op("o1", "CHARGE", 1000, "CHARGE:o1", Instant.now()),
                op("o1", "PREAUTH_CAPTURE", -50, "PREAUTH:o1", Instant.now()),
                op("o1", "REFUND", 300, "REFUND:o1:300", Instant.now()),
                op(" ", "CHARGE", 999, "CHARGE:blank", Instant.now()),
                op("o2", "ADJUST_CHARGE", 200, "ADJUST:o2", Instant.now())));

        Map<String, OrderPaymentService.LedgerTotals> out =
                svc.completedLedgerByOrderIds(List.of("o1", "o2"));

        assertEquals(1000, out.get("o1").chargedCents(), "负入账行逐行 clamp 为 0，不抵扣");
        assertEquals(300, out.get("o1").refundedCents());
        assertEquals(200, out.get("o2").chargedCents());
        assertEquals(2, out.size(), "空白 orderId 行跳过");
    }

    /**
     * P1-2（2026-12-31 复审）：有效实收单源 = max(流水净额, max(独立来源毛额, 冻结实收) − 已退)，
     * **取 max 不取 sum**（同一笔钱既落流水又冻结时不得算两遍）。
     */
    @Test
    void effectivePaidNetCents_takesMaxOfLedgerNetAndFrozenNet_neverSum() {
        var ledger = serviceReturning(List.of(op("o1", "CHARGE", 1000, "CHARGE:o1", Instant.now())));
        CabinetOrder both = new CabinetOrder();
        both.setOrderId("o1");
        both.setPaidAmountCents(1000);
        assertEquals(1000, ledger.effectivePaidNetCents(both),
                "流水净额 1000 与冻结实收 1000 是同一笔钱：取 max=1000，不是 sum=2000");

        // 历史无流水：只有冻结实收（80 项验收里的历史已付/部分已付单）
        var noLedger = serviceReturning(List.of());
        CabinetOrder hist = new CabinetOrder();
        hist.setOrderId("o2");
        hist.setPaidAmountCents(400);
        assertEquals(400, noLedger.effectivePaidNetCents(hist), "无流水时冻结实收兜底");

        hist.setRefundedCents(100);
        assertEquals(300, noLedger.effectivePaidNetCents(hist), "冻结实收要扣已退");

        // 流水净额更大时以流水为准
        var bigLedger = serviceReturning(List.of(op("o3", "CHARGE", 900, "CHARGE:o3", Instant.now())));
        CabinetOrder o3 = new CabinetOrder();
        o3.setOrderId("o3");
        o3.setPaidAmountCents(400);
        assertEquals(900, bigLedger.effectivePaidNetCents(o3), "流水 900 > 冻结 400 ⇒ 900");

        // 流水已退完但冻结还在：取 max（冻结扣已退）
        var refundedLedger = serviceReturning(List.of(
                op("o4", "CHARGE", 500, "CHARGE:o4", Instant.now()),
                op("o4", "REFUND", 500, "REFUND:o4:500", Instant.now())));
        CabinetOrder o4 = new CabinetOrder();
        o4.setOrderId("o4");
        o4.setPaidAmountCents(500);
        o4.setRefundedCents(500);
        assertEquals(0, refundedLedger.effectivePaidNetCents(o4), "全额退后有效实收 0");

        assertEquals(0, ledger.effectivePaidNetCents(null), "null 订单返回 0");
    }

    /**
     * A（2026-12-31 第三轮复审）负向：订单列已退（excess refund）不在流水里时，有效实收必须扣它。
     *
     * <p>旧实现 {@code max(流水净额, 毛额基准 − 已退)} 里「流水净额」不扣订单列 excess 已退：
     * 流水 CHARGE 1000、{@code refunded_cents=300}、流水无 REFUND 行 ⇒ 流水净额 1000 ⇒ max 取 1000
     * ⇒ 报价少收 / 催缴少报 / 免单 waived 虚高。现单源 {@code max(0, 毛额基准 − 已退总额)}。</p>
     */
    @Test
    void effectivePaidNetCents_deductsExcessRefundColumn_evenWhenLedgerHasNoRefundRow() {
        var svc = serviceReturning(List.of(op("e1", "CHARGE", 1000, "CHARGE:e1", Instant.now())));
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("e1");
        order.setTotalAmountCents(1000);
        order.setPaidAmountCents(1000);
        order.setRefundedCents(300); // 订单列已退 300，流水没有 REFUND 行（历史/异常数据）

        assertEquals(1000, svc.netCompletedCents("e1"), "流水净额口径本身仍是 1000（没变）");
        assertEquals(300, svc.refundedTotalCents(order), "已退总额取 max(流水退款 0, 订单列 300) = 300");
        assertEquals(700, svc.effectivePaidNetCents(order),
                "有效实收必须扣订单列 excess 已退 ⇒ 700（旧口径误算 1000）");
        assertEquals(700, svc.refundableCents(order), "可退 = 流水毛额 1000 − 已退 300 = 700");
        assertEquals(0, svc.unmaterializedBaseCents(order), "冻结实收 1000 = 独立来源毛额 1000，无未物化基数");

        order.setRefundedCents(1200);
        assertEquals(0, svc.effectivePaidNetCents(order), "excess 已退超过毛额 ⇒ 0，不为负");
        assertEquals(0, svc.refundableCents(order), "可退同样不为负");
    }

    /**
     * P1-2（2026-12-31 复审）：历史冻结基数必须**显式物化**（HISTORICAL_BASE 标记行）才计入
     * 独立来源；未物化时独立来源只认流水毛额（finalize 不得自证足额）。
     */
    @Test
    void independentSource_onlyCountsLedgerAndExplicitHistoricalBase() {
        List<PaymentOperation> ops = new ArrayList<>();
        ops.add(op("o-hist", "CHARGE", 600, "CHARGE:o-hist:600", Instant.now()));
        var svc = serviceReturning(ops);
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("o-hist");
        order.setTotalAmountCents(1000);
        order.setPaidAmountCents(1000); // 旧版冻结实收 1000（含 400 历史基数未物化）

        assertEquals(600, svc.independentGrossReceivedCents("o-hist"), "未物化基数不进独立来源");
        assertEquals(600, svc.independentNetReceivedCents(order), "独立净实收 600 < 应付 1000");
        assertEquals(400, svc.unmaterializedBaseCents(order), "未物化基数 400 要能被识别出来");
        assertEquals(1000, svc.effectivePaidNetCents(order), "状态对齐口径仍认冻结实收（1000）");

        // 人工核验后物化基数（幂等键 HISTORICAL_BASE:<orderId>）
        ops.add(op("o-hist", "HISTORICAL_BASE", 400, "HISTORICAL_BASE:o-hist", Instant.now()));
        assertEquals(400, svc.historicalBaseCents("o-hist"), "显式基数 400");
        assertEquals(1000, svc.independentGrossReceivedCents("o-hist"), "600 流水 + 400 显式基数");
        assertEquals(1000, svc.independentNetReceivedCents(order), "独立净实收覆盖应付");
        assertEquals(0, svc.unmaterializedBaseCents(order), "已物化，不再有未物化基数");
        // 显式基数行不计入流水口径（不会被当成第二次扣款）
        assertEquals(600, svc.chargedCompletedCents("o-hist"), "HISTORICAL_BASE 不进流水毛额");
        assertEquals(600, svc.netCompletedCents("o-hist"), "HISTORICAL_BASE 不进流水净额");
    }

    /** 冻结推进：只认显式来源（流水毛额 + 显式基数），只增不减，不做推断式叠加。 */
    @Test
    void frozenPaidAfter_rules() {
        assertEquals(1000, OrderPaymentLedgerService.frozenPaidAfter(0, 1000, 0),
                "无历史基数：取流水毛额");
        assertEquals(1000, OrderPaymentLedgerService.frozenPaidAfter(1000, 1000, 0),
                "已冻结 = 流水毛额：幂等不变");
        assertEquals(1000, OrderPaymentLedgerService.frozenPaidAfter(1000, 600, 400),
                "流水 600 + 显式基数 400 = 1000");
        assertEquals(1200, OrderPaymentLedgerService.frozenPaidAfter(1000, 1200, 0),
                "争议改单加价：毛额 1200 推上去");
        assertEquals(1000, OrderPaymentLedgerService.frozenPaidAfter(1000, 600, 0),
                "只增不减：显式来源更小也不回退（历史基数未物化时保持原值）");
        assertEquals(400, OrderPaymentLedgerService.frozenPaidAfter(400, 0, 0),
                "无流水无基数：保持既有冻结值，不推断叠加");
    }

    /** 已全额退款判定：毛额收过钱且已退 ≥ 毛额。 */
    @Test
    void fullyRefunded_requiresGrossAndRefundCoverage() {
        var svc = serviceReturning(List.of(
                op("f1", "CHARGE", 1000, "CHARGE:f1", Instant.now()),
                op("f1", "REFUND", 1000, "REFUND:f1:1000", Instant.now())));
        CabinetOrder full = new CabinetOrder();
        full.setOrderId("f1");
        full.setPaidAmountCents(1000);
        full.setRefundedCents(1000);
        assertTrue(svc.fullyRefunded(full), "毛额 1000 已退 1000 ⇒ 已全额退款");

        var partialSvc = serviceReturning(List.of(
                op("f1", "CHARGE", 1000, "CHARGE:f1", Instant.now()),
                op("f1", "REFUND", 300, "REFUND:f1:300", Instant.now())));
        CabinetOrder partial = new CabinetOrder();
        partial.setOrderId("f1");
        partial.setPaidAmountCents(1000);
        partial.setRefundedCents(300);
        assertFalse(partialSvc.fullyRefunded(partial), "部分退 300 不算全额退");

        var empty = serviceReturning(List.of());
        CabinetOrder neverPaid = new CabinetOrder();
        neverPaid.setOrderId("f2");
        assertFalse(empty.fullyRefunded(neverPaid), "从未付过不算全额退（不得据此跳过扣款）");
    }

    @Test
    void completedLedger_emptyInputReturnsEmpty() {
        var svc = serviceReturning(List.of());
        assertTrue(svc.completedLedgerByOrderIds(List.of()).isEmpty());
        assertTrue(svc.completedLedgerByOrderIds(null).isEmpty());
    }

    @Test
    void completedRefundCents_sumsLatestRequestLegsOnly() {
        Instant older = Instant.parse("2026-12-20T00:00:00Z");
        Instant newer = Instant.parse("2026-12-21T00:00:00Z");
        var svc = serviceReturning(List.of(
                op("o1", "REFUND", 400, "REFUND:o1:1000:L:fp1:WECHAT", newer),
                op("o1", "REFUND", 600, "REFUND:o1:1000:L:fp1:BALANCE", newer),
                op("o1", "REFUND", 250, "REFUND:o1:250:L:fp1", older)));

        assertEquals(1000, svc.findCompletedRefundCentsByFingerprint("o1", "fp1"),
                "组合支付按最新一次请求的各腿汇总，不混入历史请求");
    }

    @Test
    void blankFingerprint_shortCircuits() {
        var svc = serviceReturning(List.of(
                op("o1", "REFUND", 400, "REFUND:o1:400:L:fp1", Instant.now())));
        assertEquals(0, svc.findCompletedRefundCentsByFingerprint("o1", " "));
        assertTrue(svc.findCompletedRefundByFingerprint("", "fp1").isEmpty());
    }
}
