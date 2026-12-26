import { fmtMoney, shanghaiDateKey } from '@aicabinet/shared-uni/format';

export function satellitePurchaseStatusLabel(status: string): string {
  const key = String(status || '')
    .trim()
    .toUpperCase();
  if (key === 'PENDING_APPROVAL') return '待审核';
  if (key === 'CREATED') return '待收货';
  if (key === 'PARTIAL_RECEIVED') return '部分收货';
  if (key === 'RECEIVED') return '已收货';
  if (key === 'REJECTED') return '已驳回';
  if (key === 'CANCELLED') return '已取消';
  return '处理中';
}

export function canSubmitSatellitePurchase(input: {
  warehouseId: string;
  supplierId: string;
  lines: { selected: boolean; qty: number }[];
}): boolean {
  if (!input.warehouseId || !input.supplierId) return false;
  return input.lines.some((line) => line.selected && line.qty > 0);
}

/**
 * 提交按钮禁用原因（2026-12-24 体验审查：禁用须给缺项原因，不能只置灰）。
 * 与 canSubmitSatellitePurchase 同口径；可提交时返回 ''。
 */
export function satellitePurchaseSubmitHint(input: {
  warehouseId: string;
  supplierId: string;
  lines: { selected: boolean; qty: number }[];
}): string {
  const missing: string[] = [];
  if (!input.warehouseId) missing.push('选择仓库');
  if (!input.supplierId) missing.push('选择供应商');
  if (!input.lines.some((line) => line.selected && line.qty > 0)) {
    missing.push('至少选一种商品并填写件数');
  }
  return missing.length ? `还需：${missing.join('、')}` : '';
}

/** 确认收货按钮禁用原因：指出缺批次/效期/实收数的行数；可确认时返回 ''。 */
export function satelliteReceiveHint(
  lines: { batchNo?: string; expiryDate?: string; receivedQty?: number }[]
): string {
  if (!lines.length) return '暂无可收货明细';
  const missing: string[] = [];
  if (lines.some((l) => !String(l.batchNo || '').trim())) missing.push('补齐批次');
  if (lines.some((l) => !String(l.expiryDate || '').trim())) missing.push('选择到期日');
  if (lines.some((l) => !(Number(l.receivedQty) > 0))) missing.push('填写实收件数');
  return missing.length ? `还需：${missing.join('、')}` : '';
}

/**
 * 批次2 采购撤回可见性：仅待审核/待收货，且全行未收货未退货（与后端守卫同口径）。
 * 本人提交由后端校验（列表本就是本仓单据，他人单点了会 403 提示）。
 */
export function canWithdrawSatellitePurchase(order: {
  status?: string;
  lines?: { alreadyReceived?: number; returnedQty?: number }[];
}): boolean {
  const key = String(order?.status || '')
    .trim()
    .toUpperCase();
  if (key !== 'PENDING_APPROVAL' && key !== 'CREATED') return false;
  return (order.lines || []).every(
    (line) => !(Number(line.alreadyReceived) > 0) && !(Number(line.returnedQty) > 0)
  );
}

export function canReceiveSatellitePurchase(status: string): boolean {
  const key = String(status || '')
    .trim()
    .toUpperCase();
  return key === 'CREATED' || key === 'PARTIAL_RECEIVED';
}

export function defaultSatelliteReceiveBatch(now = new Date()): string {
  // MA-579：批次号日期取东八区（设备非 +8 时区时本地日会差一天）
  return shanghaiDateKey(now).replace(/-/g, '');
}

export function defaultSatelliteReceiveExpiry(now = new Date()): string {
  // 中国无夏令时：+90 天等价于 +90×24h
  return shanghaiDateKey(new Date(now.getTime() + 90 * 86400000));
}

/**
 * 采购数量直输解析（第四轮 B8）：只认非负整数，钳到 [min, max]。
 * 空/非法回 null（调用方恢复原值），避免手输把数量写成 NaN/小数污染提交。
 */
export function parsePurchaseQtyInput(
  raw: string,
  opts: { min?: number; max?: number } = {}
): number | null {
  const text = String(raw ?? '').trim();
  if (!/^\d+$/.test(text)) return null;
  const value = Number(text);
  if (!Number.isSafeInteger(value)) return null;
  const min = opts.min ?? 0;
  const max = opts.max ?? 9999;
  return Math.min(max, Math.max(min, value));
}

/** 申请页目录采购价行（金额一律整数分；展示时才转元）。 */
export interface PurchaseCatalogLine {
  /** 目录每件采购价（分），提交价与合计唯一口径，不再带入上次采购价。 */
  catalogUnitCostCents: number;
  /** 单个计量单位售价（分/罐等）；缺失或 <=0 时不展示售价、不做疑似判定。 */
  basePriceCents?: number;
  unit?: string;
  packQty?: number;
}

function purchaseUnitLabel(line: PurchaseCatalogLine): string {
  const unit = String(line.unit || '').trim();
  // 件装商品的计量单位应为罐/瓶等；目录 unit 缺失或误填「件」时按任务口径回落「罐」。
  if (!unit || unit === '件') return '罐';
  return unit;
}

function normalizedPackQty(packQty?: number): number {
  const n = Math.trunc(Number(packQty));
  return Number.isSafeInteger(n) && n > 0 ? n : 1;
}

/**
 * 申请页价格标签：每件采购价¥X（折合¥Y/罐）· 售价¥Z/罐。
 * 折合单价 = 每件采购价 ÷ 件装数，仅展示，四舍五入到分后转元；不参与提交与合计。
 * packQty<=1 时折合价与每件价相同，省略折合段；无售价时省略售价段。
 */
export function purchaseCatalogPriceLabel(line: PurchaseCatalogLine): string {
  const unit = purchaseUnitLabel(line);
  const packQty = normalizedPackQty(line.packQty);
  const catalogCents = Math.trunc(Number(line.catalogUnitCostCents) || 0);
  let label = `每件采购价${fmtMoney(catalogCents)}`;
  if (packQty > 1) {
    label += `（折合${fmtMoney(Math.round(catalogCents / packQty))}/${unit}）`;
  }
  const baseCents = Math.trunc(Number(line.basePriceCents) || 0);
  if (baseCents > 0) label += ` · 售价${fmtMoney(baseCents)}/${unit}`;
  return label;
}

/**
 * 疑似把单罐价录成每件采购价：件装数 >1 且每件采购价 <= 单罐售价。
 * 无售价（<=0）时无从判断，不误报。
 */
export function isSuspectSingleUnitPurchaseCost(line: PurchaseCatalogLine): boolean {
  const baseCents = Math.trunc(Number(line.basePriceCents) || 0);
  if (normalizedPackQty(line.packQty) <= 1 || baseCents <= 0) return false;
  return Math.trunc(Number(line.catalogUnitCostCents) || 0) <= baseCents;
}

/** 疑似录入提示文案（单位随目录 unit，缺失回落罐）。 */
export function suspectSingleUnitPurchaseCostHint(line: PurchaseCatalogLine): string {
  const unit = purchaseUnitLabel(line);
  return `每件采购价不高于单${unit}售价，疑似按单${unit}录入，请在后台核对目录采购价`;
}

/** 申请页合计（分）：只按目录每件采购价 × 件数，不带入上次价。 */
export function purchaseSelectedTotalCents(
  lines: (PurchaseCatalogLine & { selected: boolean; qty: number })[]
): number {
  return (lines || []).reduce((sum, line) => {
    if (!line.selected || !(line.qty > 0)) return sum;
    return sum + Math.trunc(Number(line.catalogUnitCostCents) || 0) * Math.trunc(line.qty);
  }, 0);
}

/** 单据行（金额整数分）。 */
export interface PurchaseOrderLineAmount {
  orderedQty: number;
  unitCostCents?: number;
  packQty?: number;
  returnedQty?: number;
}

/** 单据行金额（分）= 采购件数 × 每件单价；退货数只展示，不冲减单据总额。 */
export function purchaseLineAmountCents(line: PurchaseOrderLineAmount): number {
  const qty = Math.trunc(Number(line.orderedQty) || 0);
  const unitCostCents = Math.trunc(Number(line.unitCostCents) || 0);
  return qty > 0 && unitCostCents > 0 ? qty * unitCostCents : 0;
}

/** 单据总额（分）= 各行金额之和。 */
export function purchaseOrderTotalCents(lines?: PurchaseOrderLineAmount[] | null): number {
  return (lines || []).reduce((sum, line) => sum + purchaseLineAmountCents(line), 0);
}

/** 行金额文案：单价缺失/非正显示「暂无」，不冒充 ¥0.00（与后台 purchase-cost-display 同口径）。 */
export function purchaseLineAmountText(line: PurchaseOrderLineAmount): string {
  if (!(Number(line.unitCostCents) > 0)) return '暂无';
  return fmtMoney(purchaseLineAmountCents(line));
}

/** 整单合计文案：有行单价未填全时标注，不把不完整合计冒充整单金额；无行「暂无」。 */
export function purchaseOrderTotalText(lines?: PurchaseOrderLineAmount[] | null): string {
  if (!lines?.length) return '暂无';
  const incomplete = lines.some((line) => !(Number(line.unitCostCents) > 0));
  const total = fmtMoney(purchaseOrderTotalCents(lines));
  return incomplete ? `${total}（单价未填全）` : total;
}

/** 单据行总瓶数（总计量单位数）= 采购件数 × 件装数。 */
export function purchaseLineTotalUnits(line: PurchaseOrderLineAmount): number {
  const qty = Math.trunc(Number(line.orderedQty) || 0);
  return qty > 0 ? qty * normalizedPackQty(line.packQty) : 0;
}

export function canConfirmSatelliteReceive(
  lines: { batchNo?: string; expiryDate?: string; receivedQty?: number }[]
): boolean {
  // 审计 P2-19：门闩改 every——提交发全量行，用 some 时清空单行批次仍可整单提交（空批次照发）。
  // 行字段由 hydrateReceiveLines 预填，正常整单全收恒通过；人工清掉某行批次/效期即应拦下。
  // 空行数组保持不可提交（原 some() 对空数组为 false）。
  return (
    lines.length > 0 &&
    lines.every(
      (line) =>
        String(line.batchNo || '').trim() &&
        String(line.expiryDate || '').trim() &&
        Number(line.receivedQty) > 0
    )
  );
}
