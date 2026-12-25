import { shanghaiDateKey } from '@aicabinet/shared-uni/format';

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

export interface PurchaseHistoryOrder {
  purchaseOrderId: number;
  supplierId?: string;
  status?: string;
  lines?: { skuId: string; unitCostCents?: number }[];
}

/**
 * 上次采购单价（分）提取（第四轮 B8 单价带出上次价）：
 * 以 purchaseOrderId 最大（最新）一单为准；同供应商优先，无同供应商记录时回退任意供应商最新价。
 * 驳回/取消单不算「上次价」；单价 <=0 视为无记录。
 */
export function lastPurchaseUnitCostCents(
  orders: PurchaseHistoryOrder[],
  skuId: string,
  supplierId?: string
): number | null {
  let bestSameSupplier: { orderId: number; cents: number } | null = null;
  let bestAny: { orderId: number; cents: number } | null = null;
  for (const order of orders || []) {
    const status = String(order.status || '').toUpperCase();
    if (status === 'REJECTED' || status === 'CANCELLED') continue;
    for (const line of order.lines || []) {
      if (line.skuId !== skuId) continue;
      const cents = Number(line.unitCostCents);
      if (!Number.isSafeInteger(cents) || cents <= 0) continue;
      const hit = { orderId: Number(order.purchaseOrderId) || 0, cents };
      if (!bestAny || hit.orderId > bestAny.orderId) bestAny = hit;
      if (supplierId && order.supplierId === supplierId) {
        if (!bestSameSupplier || hit.orderId > bestSameSupplier.orderId) bestSameSupplier = hit;
      }
    }
  }
  return (bestSameSupplier || bestAny)?.cents ?? null;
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
