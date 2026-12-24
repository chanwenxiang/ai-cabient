package com.aicabinet.trade.service.support;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 指标字典（第五轮路B 口径统一）：全仓经营指标的唯一定义处，新增/修改指标先改这里再改取数。
 *
 * <table>
 *   <caption>核心指标口径</caption>
 *   <tr><th>指标</th><th>定义</th><th>取数</th></tr>
 *   <tr><td>营收净额 revenueNet</td>
 *       <td>可计状态订单（CommissionBaseCalc.COUNTABLE_STATUSES = PAID/COMPLETED/PARTIAL_REFUNDED）
 *           的 Σ max(冻结实付 paid_amount_cents（为 0 回落 total_amount_cents） − refunded_cents, 0)。
 *           全额退款单（REFUNDED）不计、部分退款按净额计；未支付/取消/失败不计。</td>
 *       <td>CabinetOrderMapper.sumNetRevenue（状态集必须传 COUNTABLE_STATUSES，禁止本地另写）</td></tr>
 *   <tr><td>退款归期</td>
 *       <td>按订单 created_at 归期（退款发生时点不改归期）：窗口内订单的 refunded_cents 全额冲减该窗口净额，
 *           即使退款发生在窗口之后。理由：与分账/发佣冲正同源、窗口可复算；跨期退款的现金口径看财务报表，
 *           不在本字典的经营口径内混算。</td><td>同上</td></tr>
 *   <tr><td>客单价 avgOrder</td>
 *       <td>分子 = 同窗口营收净额；分母 = 同窗口可计订单数（countCountable，与分子同状态集同窗口）。
 *           分子分母必须同源，禁止「行金额分子 / 订单数分母」或「total_amount 分子 / billable 分母」混算。
 *           分母为 0 时客单价 = 0。</td><td>sumNetRevenue / countCountable</td></tr>
 *   <tr><td>毛利 margin</td><td>营收净额 − 可计状态行成本 COGS（同状态集）。</td>
 *       <td>CabinetOrderLineMapper.sumCogsCountable</td></tr>
 *   <tr><td>运营趋势 orderTrend</td>
 *       <td>逐日订单数与营收净额（逐单 CommissionBaseCalc.netCents，仅可计状态），Asia/Shanghai 分桶；
 *           与商户分析/财务净额同源。此前为 total_amount 毛额且不过滤状态，已对齐。</td><td>OpsAnalyticsQueryService</td></tr>
 *   <tr><td>动销窗口 soldQty7d/14d</td>
 *       <td>真 7/14 个自然日（含今日，Asia/Shanghai）：起点 = 今日 −(N−1) 天 00:00。
 *           此前 minusDays(7) 实为 8 天，已修正。</td><td>SalesVelocityService</td></tr>
 *   <tr><td>时区</td><td>一切自然日/月窗口统一 Asia/Shanghai，禁止 ZoneId.systemDefault()。</td><td>{@link #ZONE}</td></tr>
 * </table>
 *
 * <p>仍保留的毛额展示面（工作台「营业额」等）必须在各自 javadoc 声明「毛额、不对账」，
 * 不得冒充本字典的营收净额。</p>
 */
public final class MetricsDictionary {

    /** 全仓经营窗口时区。 */
    public static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");

    public static final String REVENUE_NET = "revenue_net";
    public static final String AVG_ORDER = "avg_order";
    public static final String MARGIN = "margin";

    private MetricsDictionary() {
    }

    /** 真 N 自然日窗口起点（含今日）：今日 −(N−1) 天的 Asia/Shanghai 零点。 */
    public static Instant windowStart(int days, LocalDate today) {
        int n = Math.max(1, days);
        return today.minusDays(n - 1L).atStartOfDay(ZONE).toInstant();
    }

    public static Instant windowStart(int days) {
        return windowStart(days, LocalDate.now(ZONE));
    }

    /** 客单价：分子营收净额 / 分母可计订单数（同源，见类注释）；分母 ≤0 返回 0。 */
    public static long avgOrderCents(long revenueNetCents, long countableOrderCount) {
        return countableOrderCount > 0 ? revenueNetCents / countableOrderCount : 0L;
    }
}
