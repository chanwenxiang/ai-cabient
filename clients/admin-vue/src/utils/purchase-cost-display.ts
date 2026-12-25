/**
 * 采购成本口径展示（CB-061 配套）：
 * - SKU `purchaseCostCents` 与采购行 `unitCostCents` 都是「每件」成本（整数分）；
 * - 售价 `priceCents` 是「每最小单位（罐/支/瓶）」售价；
 * - 件装数 `packQty` = 1 件含多少最小单位。
 * 三者混填（把每罐成本填进每件成本）会把成本低估 packQty 倍，故展示必须标明口径，
 * 保存时对「每件成本不高于单支售价」做强提醒确认（见 needsPerCaseCostConfirm）。
 */
import { yuanText } from '@/utils/display';

function normalizePackQty(packQty: unknown): number {
  const pack = Math.trunc(Number(packQty) || 0);
  return pack > 0 ? pack : 1;
}

/**
 * 每件成本折合每最小单位的展示文案，如 `折合 ¥2.00/罐`。
 * 成本为空/非法返回空串（调用方不渲染）。
 * 精度：元保留至万分位（整数运算四舍五入）再去尾零、至少两位，
 * 避免 ¥50/件÷24 罐 显示成 ¥2.08 后被当成精确单罐成本对账。
 */
export function perUnitCostText(
  purchaseCostCents: unknown,
  packQty: unknown,
  unit?: string | null
): string {
  if (purchaseCostCents == null || purchaseCostCents === '') return '';
  const cents = Number(purchaseCostCents);
  if (!Number.isFinite(cents) || cents < 0) return '';
  const pack = normalizePackQty(packQty);
  // 万分之一元 = cents * 100 / pack（整数分子，避免浮点除法漂移）
  const tenThousandths = Math.round((Math.trunc(cents) * 100) / pack);
  const whole = Math.floor(tenThousandths / 10000);
  const frac = String(tenThousandths % 10000)
    .padStart(4, '0')
    .replace(/0+$/, '')
    .padEnd(2, '0');
  const u = String(unit || '').trim() || '件';
  return `折合 ¥${whole}.${frac}/${u}`;
}

/**
 * 保存强提醒判据：件装数 >1 且每件采购成本 <= 单支售价。
 * 正常整件成本应约为单支成本 × 件装数，远高于单支售价；落入此区间
 * 通常是把「每罐成本」误填成了「每件成本」。成本未填不提醒（可选字段）。
 */
export function needsPerCaseCostConfirm(input: {
  packQty: unknown;
  purchaseCostCents: unknown;
  priceCents: unknown;
}): boolean {
  const pack = Math.trunc(Number(input.packQty) || 0);
  if (pack <= 1) return false;
  if (input.purchaseCostCents == null || input.purchaseCostCents === '') return false;
  const cost = Number(input.purchaseCostCents);
  const price = Number(input.priceCents);
  if (!Number.isFinite(cost) || cost < 0) return false;
  if (!Number.isFinite(price) || price <= 0) return false;
  return cost <= price;
}

/** 最小单位文案：SKU unit 缺失时用通用「支」（与后端件→支换算口径一致）；unit 本身为「件」时不重复。 */
function minimalUnitText(unit?: string | null): string {
  const u = String(unit || '').trim();
  return u && u !== '件' ? u : '支';
}

/**
 * 采购行数量文案：orderedQty/receivedQty/returnedQty 均为「件」，
 * 件装数 >1 且数量 >0 时附最小单位换算，如 `1 件（24 罐）`、`2 件（24 瓶）`；
 * 0 件不附换算避免满屏「0 件（0 罐）」。数量缺失/非法显示「暂无」，不冒充 0。
 */
export function purchaseQtyText(qty: unknown, packQty: unknown, unit?: string | null): string {
  if (qty == null || qty === '') return '暂无';
  const n = Number(qty);
  if (!Number.isFinite(n) || n < 0) return '暂无';
  const cases = Math.trunc(n);
  const pack = normalizePackQty(packQty);
  if (cases > 0 && pack > 1) return `${cases} 件（${cases * pack} ${minimalUnitText(unit)}）`;
  return `${cases} 件`;
}

/**
 * 采购行单价文案：unitCostCents 为每件成本，如 `¥48.00/件（折合 ¥2.00/罐）`；
 * 无箱规只标元/件。单价缺失/非正（后端校验 >0，0 即未填）显示「暂无」。
 */
export function purchaseUnitCostText(
  unitCostCents: unknown,
  packQty: unknown,
  unit?: string | null
): string {
  if (unitCostCents == null || unitCostCents === '') return '暂无';
  const cents = Number(unitCostCents);
  if (!Number.isFinite(cents) || cents <= 0) return '暂无';
  const pack = normalizePackQty(packQty);
  const perCase = `${yuanText(Math.trunc(cents))}/件`;
  if (pack <= 1) return perCase;
  return `${perCase}（${perUnitCostText(cents, pack, minimalUnitText(unit))}）`;
}

/** 采购行小计（整数分）：采购数（件）× 单价（分/件）；单价/数量缺失或非正返回 null。 */
export function purchaseLineSubtotalCents(line: {
  orderedQty?: unknown;
  unitCostCents?: unknown;
}): number | null {
  const qty = Number(line?.orderedQty);
  const unitCost = Number(line?.unitCostCents);
  if (!Number.isFinite(qty) || qty <= 0) return null;
  if (line?.unitCostCents == null || line?.unitCostCents === '') return null;
  if (!Number.isFinite(unitCost) || unitCost <= 0) return null;
  return Math.trunc(qty) * Math.trunc(unitCost);
}

/**
 * 整单合计文案：各行小计累加（整数分）。
 * 与新建采购弹窗 purchaseTotalText 同口径：有行单价未填全时只累加已填行并标注，
 * 不把不完整合计冒充整单金额；无行返回「暂无」。
 */
export function purchaseOrderTotalText(
  lines: Array<{ orderedQty?: unknown; unitCostCents?: unknown }> | null | undefined
): string {
  if (!lines?.length) return '暂无';
  let totalCents = 0;
  let incomplete = false;
  for (const line of lines) {
    const subtotal = purchaseLineSubtotalCents(line);
    if (subtotal == null) {
      incomplete = true;
      continue;
    }
    totalCents += subtotal;
  }
  return incomplete ? `${yuanText(totalCents)}（单价未填全）` : yuanText(totalCents);
}
