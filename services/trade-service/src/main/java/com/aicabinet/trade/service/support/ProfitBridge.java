package com.aicabinet.trade.service.support;

import java.util.List;

/**
 * 三页利润勾稽桥（第六轮路C）：经营分析 / 月账单 / 结算对账为什么数字不一样。
 *
 * <p><b>不新造口径</b>：每一行都引用既有定义——经营分析毛利见 {@link MetricsDictionary}
 * （营收净额−同状态集 COGS，退款按订单日归期、已在净额内冲减）；月账单利润见
 * MerchantFinanceService C3 修正（销售额为剩余行口径已净退款，退款展示额<b>不</b>再减，
 * 再减流量费与商户承担券成本）；结算对账是分账到账口径（商户份额，扣平台抽成，
 * 与利润不是同一个数）。桥的作用是把差异项逐项列出，而不是把三页硬凑成一个数。
 * 金额一律整数分。
 */
public final class ProfitBridge {

    private ProfitBridge() {
    }

    /** 桥的一行：label 展示名，cents 金额（分，减项为负），note 口径说明。 */
    public record Line(String label, long cents, String note) {
    }

    /** 经营分析毛利（MetricsDictionary.margin）：营收净额 − COGS。 */
    public static long marginCents(long revenueNetCents, long cogsCents) {
        return revenueNetCents - cogsCents;
    }

    /** 月账单利润（C3）：剩余行销售额 − 成本 − 流量费 − 商户承担券成本；退款不重复减。 */
    public static long monthlyProfitCents(long salesCents, long cogsCents, long dataFeeCents,
                                          long merchantCouponCostCents) {
        return salesCents - cogsCents - dataFeeCents - Math.max(0L, merchantCouponCostCents);
    }

    /** 经营分析桥：销售额（净额）→ 成本 → 毛利。退款已在净额内，不单列减项。 */
    public static List<Line> businessBridge(long revenueNetCents, long cogsCents) {
        return List.of(
                new Line("营收净额", revenueNetCents, "可计订单实付−退款，退款按订单日归期（已冲减）"),
                new Line("商品成本", -cogsCents, "同状态集行成本 COGS"),
                new Line("毛利", marginCents(revenueNetCents, cogsCents), "未扣流量费/券成本/平台抽成"));
    }

    /**
     * 月账单桥：销售额（剩余行，已净退款）→ 成本 → 流量费 → 商户券成本 → 利润额。
     * refundDisplayCents 仅展示当期退款发生额（按退款日），不进公式——单列一行说明防双减误读。
     */
    public static List<Line> monthlyBillBridge(long salesCents, long cogsCents, long dataFeeCents,
                                               long merchantCouponCostCents, long refundDisplayCents,
                                               boolean dataFeeMerchantLevel) {
        return List.of(
                new Line("销售额", salesCents, "剩余行口径，部分退款已在行金额内净掉"),
                new Line("商品成本", -cogsCents, ""),
                new Line("流量费", -dataFeeCents,
                        dataFeeMerchantLevel ? "商户级日扣台账，不按柜机分摊" : "真扣台账 merchant_fee_ledger"),
                new Line("商户承担券成本", -Math.max(0L, merchantCouponCostCents), "平台承担部分不扣商户"),
                new Line("利润额", monthlyProfitCents(salesCents, cogsCents, dataFeeCents,
                        merchantCouponCostCents), ""),
                new Line("（展示）当期退款发生额", refundDisplayCents,
                        "按退款日统计，仅展示；已在销售额内净掉，不再减一次"));
    }

    /** 三页差异一句话说明（前端三页共用同一文案源，防各页各写一套）。 */
    public static List<String> pageDifferenceNotes() {
        return List.of(
                "经营分析看近 N 天毛利：营收净额（退款按订单日冲减）−商品成本，未扣流量费与券成本。",
                "月账单看自然月利润额：销售额为剩余行口径（退款已净掉，不再减退款展示额），再扣成本、流量费、商户承担券成本。",
                "结算对账看分账到账：商户份额已扣平台抽成，是到账口径，不是利润；待结算/已结与利润额不可直接相减对账。",
                "窗口不同（近 N 天 vs 自然月 vs 分账发生日）时数字必然不同，先对齐窗口再比。");
    }
}
