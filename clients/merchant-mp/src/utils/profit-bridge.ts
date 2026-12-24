/**
 * 三页利润勾稽桥（第六轮路C）：经营分析 / 月账单 / 结算对账。
 * 口径与后端 ProfitBridge / MetricsDictionary 单源，不新造：
 * - 经营分析毛利 = 营收净额（退款按订单日已冲减）− 商品成本，未扣流量费/券成本/抽成；
 * - 月账单利润额 = 销售额（剩余行，已净退款，退款展示额不再减）− 成本 − 流量费 − 商户承担券成本；
 * - 结算对账 = 分账到账（商户份额已扣平台抽成），不是利润。
 * 金额一律整数分，展示层再转元。
 */

export interface BridgeLine {
  label: string;
  cents: number;
  note?: string;
  /** 合计/结果行（加粗展示） */
  total?: boolean;
  /** 仅展示、不进公式的行（如退款发生额） */
  displayOnly?: boolean;
}

function n(v?: number | null): number {
  const x = Number(v);
  return Number.isFinite(x) ? Math.trunc(x) : 0;
}

export function businessBridge(input: {
  revenueCents?: number | null;
  cogsCents?: number | null;
  grossMarginCents?: number | null;
}): BridgeLine[] {
  const revenue = n(input.revenueCents);
  const cogs = n(input.cogsCents);
  const margin = input.grossMarginCents == null ? revenue - cogs : n(input.grossMarginCents);
  return [
    { label: '营收净额', cents: revenue, note: '可计订单实付−退款，退款按订单日归期（已冲减）' },
    { label: '商品成本', cents: -cogs, note: '同状态集行成本' },
    { label: '毛利', cents: margin, note: '未扣流量费/券成本/平台抽成', total: true }
  ];
}

export function monthlyBillBridge(input: {
  salesCents?: number | null;
  cogsCents?: number | null;
  dataFeeCents?: number | null;
  dataFeeBasis?: string | null;
  merchantCouponCostCents?: number | null;
  profitCents?: number | null;
  instantRefundCents?: number | null;
  balanceRefundCents?: number | null;
}): BridgeLine[] {
  const sales = n(input.salesCents);
  const cogs = n(input.cogsCents);
  const dataFee = n(input.dataFeeCents);
  const coupon = Math.max(0, n(input.merchantCouponCostCents));
  const profit =
    input.profitCents == null ? sales - cogs - dataFee - coupon : n(input.profitCents);
  const refundDisplay = n(input.instantRefundCents) + n(input.balanceRefundCents);
  const merchantLevel = input.dataFeeBasis === 'MERCHANT';
  return [
    { label: '销售额', cents: sales, note: '剩余行口径，部分退款已在行金额内净掉' },
    { label: '商品成本', cents: -cogs },
    {
      label: '流量费',
      // 全量视图商户级流量费已扣（dataFee>0）；单柜视图后端 dataFee=0、basis=MERCHANT 表示未分摊
      cents: -dataFee,
      note: merchantLevel ? '商户级日扣台账，不按柜机分摊' : '真扣台账'
    },
    { label: '商户承担券成本', cents: -coupon, note: '平台承担部分不扣商户' },
    { label: '利润额', cents: profit, total: true },
    {
      label: '（展示）当期退款发生额',
      cents: refundDisplay,
      note: '按退款日统计，仅展示；已在销售额内净掉，不再减一次',
      displayOnly: true
    }
  ];
}

/** 三页差异说明（与后端 ProfitBridge.pageDifferenceNotes 同文案）。 */
export const PROFIT_PAGE_DIFFERENCE_NOTES: string[] = [
  '经营分析看近 N 天毛利：营收净额（退款按订单日冲减）−商品成本，未扣流量费与券成本。',
  '月账单看自然月利润额：销售额为剩余行口径（退款已净掉，不再减退款展示额），再扣成本、流量费、商户承担券成本。',
  '结算对账看分账到账：商户份额已扣平台抽成，是到账口径，不是利润；待结算/已结与利润额不可直接相减对账。',
  '窗口不同（近 N 天 vs 自然月 vs 分账发生日）时数字必然不同，先对齐窗口再比。'
];
