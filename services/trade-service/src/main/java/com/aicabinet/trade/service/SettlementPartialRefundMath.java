package com.aicabinet.trade.service;

import com.aicabinet.common.dto.OrderRefundRequest;
import com.aicabinet.trade.domain.CabinetOrder;
import com.aicabinet.trade.domain.CabinetOrderLine;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 结算按行退款纯计算：从 {@link SettlementService} 拆出，降低上帝类体积与回归面。
 */
public final class SettlementPartialRefundMath {

    private SettlementPartialRefundMath() {}

    public static CabinetOrder copyOrderForPartialRefundEstimate(CabinetOrder order) {
        CabinetOrder copy = new CabinetOrder();
        copy.setOrderId(order.getOrderId());
        copy.setTotalAmountCents(order.getTotalAmountCents());
        copy.setOriginalAmountCents(order.getOriginalAmountCents());
        copy.setCouponId(order.getCouponId());
        copy.setCouponDiscountCents(order.getCouponDiscountCents());
        copy.setMemberDiscountCents(order.getMemberDiscountCents());
        if (order.getLines() != null) {
            List<CabinetOrderLine> lines = new ArrayList<>();
            for (CabinetOrderLine line : order.getLines()) {
                CabinetOrderLine l = new CabinetOrderLine();
                l.setSkuId(line.getSkuId());
                l.setSkuName(line.getSkuName());
                l.setQuantity(line.getQuantity());
                l.setUnitPriceCents(line.getUnitPriceCents());
                l.setLineAmountCents(line.getLineAmountCents());
                l.setBatchNo(line.getBatchNo());
                l.setSlotId(line.getSlotId());
                l.setUnitCostCents(line.getUnitCostCents());
                l.setConfidence(line.getConfidence());
                lines.add(l);
            }
            copy.setLines(lines);
        }
        return copy;
    }

/**
     * 按 SKU 合并在同一 SKU 上的多行（同一订单可能因货道/批次不同产出两行）。
     *
     * <p>🔴 2026-12-10 #10：返回的合并行必须是**副本**。原实现直接把入参 list 里的对象
     * {@code setQuantity/setLineAmountCents}（merge lambda 的 {@code a} 就是首个源行），于是
     * {@code order.getLines()} 被就地污染 —— 之后任何对源列表的求和都会把首个同 SKU 行算成
     * 合并后的总量、后续行照原样，合计偏大（同 SKU 两行 100/200 求和成 500 而非 300）。
     * 写侧 {@code SettlementPartialRefundService} 的 oldSubtotal 曾只因为「求和早于 merge」
     * 而侥幸正确，任何顺序调整即静默错。</p>
     *
     * <p>合并时同步累加 {@code activityDiscountCents}：行级活动留档必须跟着数量走，
     * {@link #buildRemainingLines} 的缩放基数就是合并后的行，漏累加会让剩余行留档偏小。</p>
     */
    public static Map<String, CabinetOrderLine> mergeLinesBySku(List<CabinetOrderLine> lines) {
        Map<String, CabinetOrderLine> bySku = new LinkedHashMap<>();
        for (CabinetOrderLine line : lines) {
            if (line.getSkuId() == null) {
                continue;
            }
            bySku.merge(line.getSkuId(), copyLine(line), SettlementPartialRefundMath::mergeInto);
        }
        return bySku;
    }

    private static CabinetOrderLine mergeInto(CabinetOrderLine a, CabinetOrderLine b) {
        a.setQuantity(a.getQuantity() + b.getQuantity());
        a.setLineAmountCents(a.getLineAmountCents() + b.getLineAmountCents());
        a.setActivityDiscountCents(a.getActivityDiscountCents() + b.getActivityDiscountCents());
        return a;
    }

    /** 行级浅拷贝：合并与预估都不得改写持久化实体上挂着的对象。 */
    static CabinetOrderLine copyLine(CabinetOrderLine line) {
        CabinetOrderLine l = new CabinetOrderLine();
        l.setSkuId(line.getSkuId());
        l.setSkuName(line.getSkuName());
        l.setQuantity(line.getQuantity());
        l.setUnitPriceCents(line.getUnitPriceCents());
        l.setLineAmountCents(line.getLineAmountCents());
        l.setBatchNo(line.getBatchNo());
        l.setSlotId(line.getSlotId());
        l.setUnitCostCents(line.getUnitCostCents());
        l.setConfidence(line.getConfidence());
        l.setActivityId(line.getActivityId());
        l.setActivityDiscountCents(line.getActivityDiscountCents());
        return l;
    }

    public static Map<String, Integer> validatePartialRefundQuantities(
            Map<String, CabinetOrderLine> bySku,
            List<OrderRefundRequest.PartialRefundLine> refundLines) {
        Map<String, Integer> refundQtyBySku = new LinkedHashMap<>();
        for (OrderRefundRequest.PartialRefundLine req : refundLines) {
            if (req == null || req.skuId() == null || req.skuId().isBlank() || req.quantity() <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "退款行 SKU/数量无效");
            }
            String sku = req.skuId().trim();
            CabinetOrderLine line = bySku.get(sku);
            if (line == null) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "订单不含商品：" + sku);
            }
            int already = refundQtyBySku.getOrDefault(sku, 0);
            int need = already + req.quantity();
            if (need > line.getQuantity()) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                        "退款数量超过订单行：" + sku + " 可退 " + (line.getQuantity() - already));
            }
            refundQtyBySku.put(sku, need);
        }
        return refundQtyBySku;
    }

    public static List<CabinetOrderLine> buildRemainingLines(
            Map<String, CabinetOrderLine> bySku,
            Map<String, Integer> refundQtyBySku) {
        List<CabinetOrderLine> remaining = new ArrayList<>();
        for (Map.Entry<String, CabinetOrderLine> e : bySku.entrySet()) {
            CabinetOrderLine src = e.getValue();
            int cut = refundQtyBySku.getOrDefault(e.getKey(), 0);
            int left = src.getQuantity() - cut;
            if (left > 0) {
                CabinetOrderLine copy = new CabinetOrderLine();
                copy.setSkuId(src.getSkuId());
                copy.setSkuName(src.getSkuName());
                copy.setQuantity(left);
                copy.setUnitPriceCents(src.getUnitPriceCents());
                copy.setLineAmountCents(src.getUnitPriceCents() * left);
                copy.setConfidence(src.getConfidence());
                copy.setBatchNo(src.getBatchNo());
                copy.setSlotId(src.getSlotId());
                copy.setUnitCostCents(src.getUnitCostCents());
                // 审计 §10#64：剩余行丢了 activityId/行级活动折扣。后续争议改单按
                // SettlementOrderSupport.preservedActivityFromLines 读**行上留档**来冻结活动价，
                // 行上没留档 ⇒ 改单按「当前活动」重定价（活动结束/改价即变金额）。
                // 按剩余数量等比复制（与行金额同为「单位价×数量」口径，整除取整不丢分给平台）。
                copy.setActivityId(src.getActivityId());
                copy.setActivityDiscountCents(scaleByQuantity(
                        src.getActivityDiscountCents(), left, Math.max(1, src.getQuantity())));
                remaining.add(copy);
            }
        }
        return remaining;
    }

    /**
     * 行级优惠额按剩余数量等比缩放（分单位整数运算，HALF_UP，不引入浮点）。
     * 审计 §10#64：与 {@code CouponService.proportionalCouponDiscount} 同为「比例摊」，
     * 但基数是数量而非小计（行优惠额本就按件摊在行上）。
     */
    static int scaleByQuantity(int amountCents, int leftQty, int totalQty) {
        if (amountCents <= 0 || leftQty <= 0 || totalQty <= 0) {
            return 0;
        }
        long scaled = (long) amountCents * leftQty;
        // 先加半个除数再整除 = 四舍五入，避免 .5 分被截断成少记优惠（订单侧应扣更多）
        long rounded = (scaled + totalQty / 2) / totalQty;
        return (int) Math.min(Integer.MAX_VALUE, rounded);
    }
}
