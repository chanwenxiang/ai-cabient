/**
 * 经营分析展示纯函数（debt-tracker M6b）。
 * 禁止依赖 uni / merchantApi；税档保存在 pages/tax，销售报表已并入 pages/business。
 */
import { fmtMoney, shanghaiDateKey, shanghaiParts } from '@aicabinet/shared-uni/format';

export function businessNum(v?: number | null): number {
  const n = Number(v);
  return Number.isFinite(n) ? n : 0;
}

/** 「今日 / 累计」右侧的客单文案；单量为 0 时返回空串。 */
export function avgOrderText(
  revenueCents?: number | null,
  avgCents?: number | null,
  orders?: number | null
): string {
  if (orders == null || Number(orders) <= 0) return '';
  const o = Number(orders);
  // 客单与营收都缺失 ⇒ 未知，不假 ¥0.00
  const avg =
    avgCents != null && Number.isFinite(Number(avgCents))
      ? Number(avgCents)
      : revenueCents != null && Number.isFinite(Number(revenueCents))
        ? Number(revenueCents) / o
        : null;
  return avg == null ? ' · 客单 未统计' : ` · 客单 ${fmtMoney(avg)}`;
}

export function formatChange(pct?: number | null): string {
  if (pct == null || Number.isNaN(pct)) return '暂无';
  const sign = pct > 0 ? '+' : '';
  return `${sign}${pct.toFixed(1)}%`;
}

export function changeClass(pct?: number | null): string {
  if (pct == null || Number.isNaN(pct) || pct === 0) return '';
  return pct > 0 ? 'up' : 'down';
}

export function marginRatePercent(
  revenueCents?: number | null,
  grossMarginCents?: number | null
): string {
  // 分母（营收）≤0/缺失或毛利缺失 ⇒ 毛利率不存在，显暂无而非假 0%/负分母比率
  if (revenueCents == null || grossMarginCents == null) return '暂无';
  const revenue = Number(revenueCents);
  const margin = Number(grossMarginCents);
  if (!Number.isFinite(revenue) || !Number.isFinite(margin) || revenue <= 0) return '暂无';
  return `${((margin / revenue) * 100).toFixed(1)}%`;
}

/** 件均价文案：销量为 0/缺失或营收缺失 ⇒ 未统计（慢销榜 0 销量不再显 ¥0.00）。 */
export function skuUnitPriceText(sku: {
  qtySold?: number | null;
  revenueCents?: number | null;
}): string {
  if (sku.qtySold == null || sku.revenueCents == null || Number(sku.qtySold) <= 0) return '未统计';
  return fmtMoney(skuUnitPrice(sku));
}

/** 客单文案：订单为 0/缺失 ⇒ 未统计。 */
export function avgOrderMoneyText(
  avgCents?: number | null,
  orderCount?: number | null
): string {
  if (avgCents == null || orderCount == null || Number(orderCount) <= 0) return '未统计';
  return fmtMoney(avgCents);
}

export function skuTitleWithQty(name?: string | null, qty?: number | null): string {
  const n = (name || '').trim() || '商品';
  return qty == null || !Number.isFinite(Number(qty)) ? `${n} · 销量未统计` : `${n} · ${qty}件`;
}

export function settlementHelpText(): string {
  return '这两个金额是全店所有货柜合计，不随上面所选货柜变化。待结算是尚未打到商户账上的货款，本月已结是本月已结算金额。明细请到结算对账查看。';
}

export function insightHelpText(days: number, insight?: string | null): string {
  const base =
    `依据：所选货柜当前上架（在售）的商品，对照近${Math.max(1, days)}天成交。` +
    '畅销=销量不低于中位数的两倍，慢销=销量不足中位数一半，无销量=期间 0 件。' +
    '已下架商品不参与本分析，但历史成交仍会出现在上方商品表现里。';
  const extra = (insight || '').trim();
  return extra ? `${base}\n\n${extra}` : base;
}

export function skuUnitPrice(sku: {
  qtySold?: number | null;
  revenueCents?: number | null;
}): number {
  const qty = businessNum(sku.qtySold);
  return qty > 0 ? Math.round(businessNum(sku.revenueCents) / qty) : 0;
}

export function skuMarginRate(sku: {
  revenueCents?: number | null;
  grossMarginCents?: number | null;
}): string {
  return marginRatePercent(sku.revenueCents, sku.grossMarginCents);
}

export function rowAov(r: { orderCount?: number | null; revenueCents?: number | null }): number {
  const orders = businessNum(r.orderCount);
  return orders > 0 ? Math.round(businessNum(r.revenueCents) / orders) : 0;
}

export function formatInsightTime(iso?: string | null): string {
  if (!iso) return '';
  const d = new Date(iso);
  // 非法 ISO 兜底（第四轮审计）：后端若下发异常 generatedAt，
  // 旧代码会直出 "NaN-NaN NaN:NaN"
  if (!Number.isFinite(d.getTime())) return '';
  // MA-579：原实现用本地 getMonth/getHours，与共享 formatDateTime* 的东八区口径不同源
  const p = shanghaiParts(d);
  if (!p) return '';
  return `${Number(p.month)}-${p.day} ${p.hour}:${p.minute}`;
}

const PERFORMANCE_LABELS: Record<string, string> = {
  NORMAL: '正常',
  SLOW_MOVER: '滞销',
  NO_SALES: '无销量',
  BEST_SELLER: '畅销',
  HOT: '热销',
  TOP: '爆款'
};

export function performanceLabel(level?: string | null): string {
  return (level && PERFORMANCE_LABELS[level]) || '暂无';
}

/** 销售报表日期区间（含今天共 days 天）。 */
export function reportDateRange(
  days: number,
  now: Date = new Date()
): { fromDate: string; toDate: string } {
  const to = new Date(now.getTime());
  // MA-579：区间日键统一东八区（含今天共 days 天 ⇔ 往前 days-1 天）
  const from = new Date(now.getTime() - (Math.max(1, days) - 1) * 86400000);
  return { fromDate: shanghaiDateKey(from), toDate: shanghaiDateKey(to) };
}

/** 经营分析顶栏：把 YYYY-MM-DD 区间显示成「9月28日–10月4日」。 */
export function formatPeriodRangeLabel(days: number, now: Date = new Date()): string {
  const { fromDate, toDate } = reportDateRange(days, now);
  const md = (iso: string) => {
    const [, m, d] = iso.split('-');
    return `${Number(m)}月${Number(d)}日`;
  };
  return `${md(fromDate)}–${md(toDate)}`;
}

export type CabinetSalesRow = {
  dimKey?: string;
  dimLabel?: string;
  orderCount?: number;
  qty?: number;
  revenueCents?: number;
  cogsCents?: number;
  marginCents?: number;
  refundedCents?: number;
  refundOrderCount?: number;
};

/** 把「区间内有成交的柜」补全成商户名下全部货柜；没成交的柜营收为 0。 */
export function mergeCabinetSalesWithDevices(
  sales: CabinetSalesRow[] | null | undefined,
  devices: Array<{ deviceId?: string; deviceName?: string }> | null | undefined
): CabinetSalesRow[] {
  const sold = sales || [];
  const byId = new Map<string, CabinetSalesRow>();
  for (const row of sold) {
    if (row.dimKey) byId.set(row.dimKey, row);
  }
  const out: CabinetSalesRow[] = [];
  const seen = new Set<string>();
  for (const device of devices || []) {
    const id = device.deviceId;
    if (!id) continue;
    seen.add(id);
    const hit = byId.get(id);
    out.push(
      hit
        ? { ...hit, dimLabel: hit.dimLabel || device.deviceName || id }
        : {
            dimKey: id,
            dimLabel: device.deviceName || id,
            orderCount: 0,
            qty: 0,
            revenueCents: 0,
            cogsCents: 0,
            marginCents: 0,
            refundedCents: 0,
            refundOrderCount: 0
          }
    );
  }
  for (const row of sold) {
    if (row.dimKey && !seen.has(row.dimKey)) out.push(row);
  }
  return out.sort((a, b) => businessNum(b.revenueCents) - businessNum(a.revenueCents));
}
