package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OrderRefundRequest;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import org.junit.jupiter.api.Test;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SettlementPartialRefundMathTest {

    @Test
    void mergeLinesBySku_sumsQuantityAndAmount() {
        Map<String, CabinetOrderLine> bySku = SettlementPartialRefundMath.mergeLinesBySku(List.of(
                line("A", 1, 100),
                line("A", 2, 200),
                line("B", 1, 50)));
        assertEquals(3, bySku.get("A").getQuantity());
        assertEquals(300, bySku.get("A").getLineAmountCents());
        assertEquals(1, bySku.get("B").getQuantity());
    }

    @Test
    void validatePartialRefundQuantities_rejectsOverQty() {
        Map<String, CabinetOrderLine> bySku = SettlementPartialRefundMath.mergeLinesBySku(
                List.of(line("A", 2, 200)));
        assertThrows(ResponseStatusException.class, () ->
                SettlementPartialRefundMath.validatePartialRefundQuantities(
                        bySku,
                        List.of(new OrderRefundRequest.PartialRefundLine("A", 3, null))));
    }

    @Test
    void buildRemainingLines_dropsFullyRefundedSku() {
        Map<String, CabinetOrderLine> bySku = SettlementPartialRefundMath.mergeLinesBySku(List.of(
                line("A", 2, 200),
                line("B", 1, 100)));
        List<CabinetOrderLine> remaining = SettlementPartialRefundMath.buildRemainingLines(
                bySku, Map.of("A", 2, "B", 0));
        assertEquals(1, remaining.size());
        assertEquals("B", remaining.get(0).getSkuId());
        assertEquals(1, remaining.get(0).getQuantity());
    }

    /**
     * 审计 §10#64：剩余行必须保留行级活动留档（activityId + 等比缩放的 activityDiscountCents），
     * 否则后续争议改单按「当前活动」重定价（活动结束/改价即变金额）。
     */
    @Test
    void buildRemainingLines_keepsActivityTrailScaledByQuantity() {
        CabinetOrderLine src = line("A", 3, 900);
        src.setActivityId(77L);
        src.setActivityDiscountCents(300);   // 3 件共减 300 分（每件 100）
        Map<String, CabinetOrderLine> bySku = SettlementPartialRefundMath.mergeLinesBySku(List.of(src));

        List<CabinetOrderLine> remaining = SettlementPartialRefundMath.buildRemainingLines(
                bySku, Map.of("A", 1));

        assertEquals(1, remaining.size());
        CabinetOrderLine left = remaining.get(0);
        assertEquals(2, left.getQuantity());
        assertEquals(77L, left.getActivityId());
        // 2/3 × 300 = 200（按剩余数量等比，不丢活动留档）
        assertEquals(200, left.getActivityDiscountCents());
    }

    /** 无活动行不得凭空写入 activityId/折扣。 */
    @Test
    void buildRemainingLines_withoutActivity_keepsNullActivityId() {
        Map<String, CabinetOrderLine> bySku = SettlementPartialRefundMath.mergeLinesBySku(
                List.of(line("A", 2, 200)));

        List<CabinetOrderLine> remaining = SettlementPartialRefundMath.buildRemainingLines(
                bySku, Map.of("A", 1));

        assertEquals(null, remaining.get(0).getActivityId());
        assertEquals(0, remaining.get(0).getActivityDiscountCents());
    }

    @Test
    void copyOrderForPartialRefundEstimate_isDeepEnough() {        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-1");
        order.setTotalAmountCents(300);
        order.setLines(List.of(line("A", 1, 300)));
        CabinetOrder copy = SettlementPartialRefundMath.copyOrderForPartialRefundEstimate(order);
        copy.getLines().get(0).setQuantity(9);
        assertEquals(1, order.getLines().get(0).getQuantity());
        assertTrue(copy.getLines().get(0).getQuantity() == 9);
    }

    /**
     * #10 修（2026-12-10）：{@code mergeLinesBySku} 已改返回**副本**，不再改写入参对象。
     *
     * <p>修复前的固定行为：同 SKU 两行 100/200 时 merge 就地改写首个源行，
     * 之后对 {@code order.getLines()} 求和得 500（重复计入）。现在合并行与源行彻底分离。
     * 写侧 {@code SettlementPartialRefundService} 的基数也统一取 {@code bySku.values()}。</p>
     */
    @Test
    void mergeLinesBySku_doesNotMutateSourceLines_noDoubleCountAfterMerge() {
        CabinetOrderLine a = line("A", 1, 100);
        CabinetOrderLine b = line("A", 2, 200);
        List<CabinetOrderLine> source = new java.util.ArrayList<>(List.of(a, b));

        Map<String, CabinetOrderLine> bySku = SettlementPartialRefundMath.mergeLinesBySku(source);

        assertEquals(3, bySku.get("A").getQuantity(), "合并行数量 = 1 + 2");
        assertEquals(300, bySku.get("A").getLineAmountCents());
        assertEquals(1, a.getQuantity(), "源行不得被改写");
        assertEquals(100, a.getLineAmountCents());
        int summed = source.stream().mapToInt(CabinetOrderLine::getLineAmountCents).sum();
        assertEquals(300, summed, "merge 后源列表求和仍是真实原价合计，不再重复计入");
    }

    /** #10 修：合并时行级活动留档必须一并累加（{@code buildRemainingLines} 以合并行为缩放基数）。 */
    @Test
    void mergeLinesBySku_accumulatesActivityDiscount() {
        CabinetOrderLine a = line("A", 1, 100);
        a.setActivityDiscountCents(10);
        CabinetOrderLine b = line("A", 2, 200);
        b.setActivityDiscountCents(20);

        Map<String, CabinetOrderLine> bySku = SettlementPartialRefundMath.mergeLinesBySku(List.of(a, b));

        assertEquals(30, bySku.get("A").getActivityDiscountCents());
        assertEquals(10, a.getActivityDiscountCents(), "源行留档也不得被改写");
    }

    private static CabinetOrderLine line(String sku, int qty, int amount) {
        CabinetOrderLine line = new CabinetOrderLine();
        line.setSkuId(sku);
        line.setSkuName(sku);
        line.setQuantity(qty);
        line.setUnitPriceCents(amount / Math.max(1, qty));
        line.setLineAmountCents(amount);
        return line;
    }
}
