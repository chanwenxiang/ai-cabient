package com.aicabinet.trade.service.support;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 补货紧急度（第六轮路C）：任务/拣货清单的唯一排序口径。
 *
 * <p>排序序：售空 &gt; 临界库存/覆盖天数低 &gt; 逾期 &gt; 优先级(HIGH) &gt; 截止早 &gt; 创建早。
 * 终态（COMPLETED/CANCELLED）恒排最后。覆盖天数 = 账面 / 日均销量（动销口径同
 * SalesVelocityService：活跃天分母）；无动销时覆盖天数为 null，不冒充「能卖很久」。
 *
 * <p>建议量：有动销时按目标覆盖天数 {@link #TARGET_COVER_DAYS} 天算目标库存，
 * 再被容量缺口钳制（慢销品不再一律补满容量、快销品不顶穿容量）；无动销回落容量缺口。
 */
public final class ReplenishmentUrgency {

    /** 建议量目标覆盖天数：与 soldQty7d 动销窗口对齐，一周一补的规划口径。 */
    public static final int TARGET_COVER_DAYS = 7;
    /** 覆盖天数低于此值视为临界（不足两天就要断货）。 */
    public static final double CRITICAL_COVER_DAYS = 2.0;

    public static final int RANK_SOLD_OUT = 0;
    public static final int RANK_CRITICAL = 1;
    public static final int RANK_OVERDUE = 2;
    public static final int RANK_HIGH = 3;
    public static final int RANK_NORMAL = 4;
    public static final int RANK_DONE = 9;

    private ReplenishmentUrgency() {
    }

    public record Assessment(int rank, String label, Double coverageDays, boolean overdue) {
    }

    /** 覆盖天数（保留 1 位小数）；无动销/日均≤0 返回 null。 */
    public static Double coverageDays(int currentQty, double avgDailySales) {
        if (avgDailySales <= 0) {
            return null;
        }
        double days = Math.max(0, currentQty) / avgDailySales;
        return Math.round(days * 10.0) / 10.0;
    }

    /**
     * 单行（柜×SKU）紧急度。currentQty≤0=售空；账面≤低库存阈值或覆盖&lt;2天=临界。
     */
    public static Assessment assessLine(int currentQty, int lowThreshold, double avgDailySales,
                                        Instant dueAt, String priority, String status, Instant now) {
        Double cover = coverageDays(currentQty, avgDailySales);
        boolean overdue = isOverdue(dueAt, status, now);
        if (isDone(status)) {
            return new Assessment(RANK_DONE, "已结束", cover, false);
        }
        if (currentQty <= 0) {
            return new Assessment(RANK_SOLD_OUT, overdue ? "售空·已逾期" : "售空", cover, overdue);
        }
        boolean critical = (lowThreshold > 0 && currentQty <= lowThreshold)
                || (cover != null && cover < CRITICAL_COVER_DAYS);
        if (critical) {
            return new Assessment(RANK_CRITICAL, overdue ? "临界·已逾期" : "临界库存", cover, overdue);
        }
        if (overdue) {
            return new Assessment(RANK_OVERDUE, "已逾期", cover, true);
        }
        if ("HIGH".equalsIgnoreCase(priority == null ? "" : priority.trim())) {
            return new Assessment(RANK_HIGH, "高优先级", cover, false);
        }
        return new Assessment(RANK_NORMAL, "常规", cover, false);
    }

    /** 任务级紧急度：无逐 SKU 账面时用 priority（HIGH=售空触发，V604）+ dueAt 判读。 */
    public static Assessment assessTask(String priority, Instant dueAt, String status, Instant now) {
        boolean overdue = isOverdue(dueAt, status, now);
        if (isDone(status)) {
            return new Assessment(RANK_DONE, "已结束", null, false);
        }
        boolean high = "HIGH".equalsIgnoreCase(priority == null ? "" : priority.trim());
        if (high) {
            // V604：HIGH 只由售空触发，故任务级 HIGH 即售空档，不与行级临界混排。
            return new Assessment(RANK_SOLD_OUT, overdue ? "售空·已逾期" : "售空", null, overdue);
        }
        if (overdue) {
            return new Assessment(RANK_OVERDUE, "已逾期", null, true);
        }
        return new Assessment(RANK_NORMAL, "常规", null, false);
    }

    public static boolean isOverdue(Instant dueAt, String status, Instant now) {
        return dueAt != null && now != null && dueAt.isBefore(now) && !isDone(status);
    }

    public static boolean isDone(String status) {
        return "COMPLETED".equals(status) || "CANCELLED".equals(status);
    }

    /** 任务排序：紧急度档 → 截止早（无截止最后）→ 创建早（先建先补）。 */
    public static Comparator<TaskKey> taskComparator() {
        return Comparator.comparingInt(TaskKey::rank)
                .thenComparing(TaskKey::dueAt, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(TaskKey::createdAt, Comparator.nullsLast(Comparator.naturalOrder()))
                .thenComparing(TaskKey::taskId, Comparator.nullsLast(Comparator.naturalOrder()));
    }

    public record TaskKey(int rank, Instant dueAt, Instant createdAt, Long taskId) {
    }

    /**
     * 结合动销的建议量：目标库存=ceil(日均×目标覆盖天数)，建议=max(0,目标−账面−在途)，
     * 且不超过容量缺口 capacitySuggest（容量未设时 capacitySuggest 传 Integer.MAX_VALUE 语义由调用方处理：
     * 传负数表示不钳制）。无动销（日均≤0）回落 capacitySuggest 本身。
     */
    public static int suggestQtyByCoverage(int currentQty, int inTransitQty, double avgDailySales,
                                           int targetCoverDays, int capacitySuggest) {
        int cap = capacitySuggest < 0 ? Integer.MAX_VALUE : capacitySuggest;
        if (avgDailySales <= 0) {
            return Math.max(0, Math.min(cap, capacitySuggest < 0 ? 0 : capacitySuggest));
        }
        int target = (int) Math.ceil(avgDailySales * Math.max(1, targetCoverDays));
        int byVelocity = Math.max(0, target - Math.max(0, currentQty) - Math.max(0, inTransitQty));
        return Math.min(cap, byVelocity);
    }

    /** 一条待分配需求（已按紧急度排好序传入）。 */
    public record Demand(String key, String skuId, int needQty) {
    }

    /** 分配结果：key → 实际可分量；shortfall=需求−可分（>0 即分配不足）。 */
    public record Allocation(String key, String skuId, int needQty, int allocatedQty, int shortfallQty) {
    }

    /**
     * 仓储短缺分配：按传入顺序（紧急度序）逐条扣减可用量，售空/临界先分到货，
     * 后面的常规需求拿到短缺提示而不是整批失败。availableBySku 不被修改。
     */
    public static List<Allocation> allocateInOrder(List<Demand> demandsInUrgencyOrder,
                                                   Map<String, Integer> availableBySku) {
        Map<String, Integer> remaining = new HashMap<>();
        if (availableBySku != null) {
            availableBySku.forEach((k, v) -> remaining.put(k, Math.max(0, v == null ? 0 : v)));
        }
        List<Allocation> out = new ArrayList<>();
        for (Demand d : demandsInUrgencyOrder == null ? List.<Demand>of() : demandsInUrgencyOrder) {
            int need = Math.max(0, d.needQty());
            int avail = remaining.getOrDefault(d.skuId(), 0);
            int allocated = Math.min(need, avail);
            remaining.put(d.skuId(), avail - allocated);
            out.add(new Allocation(d.key(), d.skuId(), need, allocated, need - allocated));
        }
        return out;
    }
}
