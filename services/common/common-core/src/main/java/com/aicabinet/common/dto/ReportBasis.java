package com.aicabinet.common.dto;

/**
 * 报表口径标识单源（批次3 去重假值，2026-12-26）。
 *
 * <p>同一笔钱在不同报表里有不同算法是设计，但此前只有 javadoc/页面 tooltip 说明，
 * 接口与导出文件本身不带标识，运营拿两份数对不上时无从判断是口径差还是数据错。
 * 本类把口径钉成机器可读常量，随 DTO 的 {@code basis} + {@code asOf} 一起下发；
 * 前端按常量映射中文标签，导出 CSV 尾列原样带出。
 *
 * <p>资金口径推荐值（本批拍板口径，不改既有金额公式，只把差异显式化）：
 * <ul>
 *   <li>财务毛利/销售报表维持净额对账口径（可计状态、冻结毛额 paid&gt;0 优先回落成交额、
 *       减实际退款、毛利=净营收−可计成本），与发佣/分账基数同源；</li>
 *   <li>运营销售汇总导出改实付口径（paid=0 即 0，不回落成交额虚增已收），
 *       与报表差额即「已成交未实付/历史缺实付」部分，靠 basis 标识区分；</li>
 *   <li>商户月账单=剩余行销售利润口径，月度结算单=分账发生额口径，两者并存不互替；</li>
 *   <li>无样本的率/均值一律 null（前端显「未统计/—」），禁止假 0 冒充实测值。</li>
 * </ul>
 */
public final class ReportBasis {

    /** 财务毛利/销售报表：净额对账（冻结毛额 paid>0 优先、回落成交额，减退款）。 */
    public static final String NET_PAID_FALLBACK_TOTAL_MINUS_REFUND =
            "NET_PAID_FALLBACK_TOTAL_MINUS_REFUND";

    /** 运营销售汇总导出：实付口径（paid=0 不回落成交额）。 */
    public static final String PAID_ONLY_MINUS_REFUND = "PAID_ONLY_MINUS_REFUND";

    /** 商户月账单：剩余行销售额 − 成本 − 流量费 − 商户承担券成本（利润口径）。 */
    public static final String REMAINING_LINES_SALES_PROFIT = "REMAINING_LINES_SALES_PROFIT";

    /** 商户月度结算单：分账发生额（毛额/平台/商户/已结算/待结算）。 */
    public static final String REVENUE_SPLIT_SETTLEMENT = "REVENUE_SPLIT_SETTLEMENT";

    /** SLA：投放柜时点在线率（非时长加权可用率；时长口径见柜机×日在线率快照）。 */
    public static final String DEPLOYED_POINT_IN_TIME_ONLINE = "DEPLOYED_POINT_IN_TIME_ONLINE";

    private ReportBasis() {}
}
