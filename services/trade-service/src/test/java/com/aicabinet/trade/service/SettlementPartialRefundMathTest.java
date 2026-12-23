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

    // ── 变异测试补强（2026-12-23）：字段复制/边界断言，改动生产逻辑外的回归保护 ──

    /**
     * 预估副本必须完整复制订单标量与行字段：漏 {@code originalAmountCents}（折扣前基数）会让
     * 部分退款预估金额错；漏 {@code memberDiscountCents} 会让预估多退；漏批次/货道/成本/置信度
     * 会丢追溯与毛利口径。
     */
    @Test
    void copyOrderForPartialRefundEstimate_copiesAllOrderAndLineFields() {
        CabinetOrder order = new CabinetOrder();
        order.setOrderId("O-COPY-1");
        order.setTotalAmountCents(880);
        order.setOriginalAmountCents(1000);
        order.setCouponId(55L);
        order.setCouponDiscountCents(60);
        order.setMemberDiscountCents(60);
        order.setLines(List.of(fullLine("SKU-FULL", 4, 250)));

        CabinetOrder copy = SettlementPartialRefundMath.copyOrderForPartialRefundEstimate(order);

        assertEquals("O-COPY-1", copy.getOrderId());
        assertEquals(880, copy.getTotalAmountCents());
        assertEquals(1000, copy.getOriginalAmountCents(), "原价（折扣前基数）丢失 → 部分退款预估错");
        assertEquals(55L, copy.getCouponId());
        assertEquals(60, copy.getCouponDiscountCents());
        assertEquals(60, copy.getMemberDiscountCents(), "会员折扣丢失 → 预估多退");
        CabinetOrderLine l = copy.getLines().get(0);
        assertEquals("SKU-FULL", l.getSkuId());
        assertEquals("招牌矿泉水", l.getSkuName(), "行名丢失 → 小票/审计文案降级");
        assertEquals(4, l.getQuantity());
        assertEquals(250, l.getUnitPriceCents());
        assertEquals(1000, l.getLineAmountCents());
        assertEquals("BATCH-20261201", l.getBatchNo(), "批次丢失 → 追溯断链");
        assertEquals("A-01", l.getSlotId(), "货道丢失 → 补货/盘点对不上");
        assertEquals(120, l.getUnitCostCents(), "成本丢失 → 毛利/亏损口径失真");
        assertEquals(0.95f, l.getConfidence().floatValue(), 0.0001f, "识别置信度丢失 → 争议取证缺证");
    }

    /**
     * 剩余行必须逐字段复制并重算金额：漏 {@code unitPriceCents} 会让剩余行按 0 元结算
     * （{@code lineAmountCents = 0 × left}），漏 {@code unitCostCents} 会让后续毛利虚高。
     */
    @Test
    void buildRemainingLines_copiesAllLineFieldsAndScalesAmountByQuantity() {
        Map<String, CabinetOrderLine> bySku = SettlementPartialRefundMath.mergeLinesBySku(
                List.of(fullLine("SKU-FULL", 4, 250)));

        List<CabinetOrderLine> remaining = SettlementPartialRefundMath.buildRemainingLines(
                bySku, Map.of("SKU-FULL", 1));

        assertEquals(1, remaining.size());
        CabinetOrderLine left = remaining.get(0);
        assertEquals("SKU-FULL", left.getSkuId());
        assertEquals("招牌矿泉水", left.getSkuName());
        assertEquals(3, left.getQuantity());
        assertEquals(250, left.getUnitPriceCents(), "剩余行单价丢失 → 后续改单/结算按 0 元计");
        assertEquals(750, left.getLineAmountCents(), "剩余行金额 = 剩余数量 × 单价");
        assertEquals("BATCH-20261201", left.getBatchNo());
        assertEquals("A-01", left.getSlotId());
        assertEquals(120, left.getUnitCostCents(), "成本丢失 → 毛利虚高");
        assertEquals(0.95f, left.getConfidence().floatValue(), 0.0001f);
    }

    /** 同 SKU 合并的副本来源 {@code copyLine} 不得丢批次/货道/成本/置信度/活动留档。 */
    @Test
    void copyLine_copiesAllFields() {
        CabinetOrderLine src = fullLine("SKU-FULL", 2, 300);
        src.setActivityId(88L);
        src.setActivityDiscountCents(40);

        CabinetOrderLine copy = SettlementPartialRefundMath.copyLine(src);

        assertEquals("SKU-FULL", copy.getSkuId());
        assertEquals("招牌矿泉水", copy.getSkuName());
        assertEquals(2, copy.getQuantity());
        assertEquals(300, copy.getUnitPriceCents());
        assertEquals(600, copy.getLineAmountCents());
        assertEquals("BATCH-20261201", copy.getBatchNo());
        assertEquals("A-01", copy.getSlotId());
        assertEquals(120, copy.getUnitCostCents());
        assertEquals(0.95f, copy.getConfidence().floatValue(), 0.0001f);
        assertEquals(88L, copy.getActivityId());
        assertEquals(40, copy.getActivityDiscountCents());
    }

    /** 数量 0 的退款行必须被拒（边界 {@code quantity <= 0} 改 {@code < 0} 会静默放行并 put 0 项）。 */
    @Test
    void validatePartialRefundQuantities_rejectsNonPositiveQuantity() {
        Map<String, CabinetOrderLine> bySku = SettlementPartialRefundMath.mergeLinesBySku(
                List.of(line("A", 2, 200)));

        assertThrows(ResponseStatusException.class, () ->
                SettlementPartialRefundMath.validatePartialRefundQuantities(
                        bySku, List.of(new OrderRefundRequest.PartialRefundLine("A", 0, null))),
                "数量 0 必须拒");
        assertThrows(ResponseStatusException.class, () ->
                SettlementPartialRefundMath.validatePartialRefundQuantities(
                        bySku, List.of(new OrderRefundRequest.PartialRefundLine("A", -1, null))));
        assertThrows(ResponseStatusException.class, () ->
                SettlementPartialRefundMath.validatePartialRefundQuantities(
                        bySku, List.of(new OrderRefundRequest.PartialRefundLine("  ", 1, null))));
        assertThrows(ResponseStatusException.class, () ->
                SettlementPartialRefundMath.validatePartialRefundQuantities(
                        bySku, java.util.Arrays.asList((OrderRefundRequest.PartialRefundLine) null)));
    }

    /** 包内静态方法：{@code totalQty=0} 不得除零（调用方当前传 Math.max(1,qty)，补守卫防未来调用方）。 */
    @Test
    void scaleByQuantity_nonPositiveTotalQty_returnsZeroWithoutDivisionByZero() {
        assertEquals(0, SettlementPartialRefundMath.scaleByQuantity(100, 2, 0), "totalQty=0 不得除零");
        assertEquals(0, SettlementPartialRefundMath.scaleByQuantity(100, 2, -1));
        assertEquals(0, SettlementPartialRefundMath.scaleByQuantity(100, 0, 3));
        assertEquals(0, SettlementPartialRefundMath.scaleByQuantity(0, 2, 3));
        assertEquals(100, SettlementPartialRefundMath.scaleByQuantity(300, 1, 3));
        assertEquals(67, SettlementPartialRefundMath.scaleByQuantity(100, 2, 3), "66.67 分 HALF_UP 进位到 67");
    }

    /** 带完整追溯字段的订单行（skuName/batchNo/slotId/unitCostCents/confidence）。 */
    private static CabinetOrderLine fullLine(String sku, int qty, int unitPriceCents) {
        CabinetOrderLine line = new CabinetOrderLine();
        line.setSkuId(sku);
        line.setSkuName("招牌矿泉水");
        line.setQuantity(qty);
        line.setUnitPriceCents(unitPriceCents);
        line.setLineAmountCents(unitPriceCents * qty);
        line.setConfidence(0.95f);
        line.setBatchNo("BATCH-20261201");
        line.setSlotId("A-01");
        line.setUnitCostCents(120);
        return line;
    }
}
