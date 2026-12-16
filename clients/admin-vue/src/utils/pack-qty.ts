/**
 * 件装数换算文案（CB-061）：把最小单位数量换算成「X 件 + Y 单位」。
 * 未达整件或 packQty<=1（无箱规）返回空串，调用方只显示原数量。
 */
export function packUnitsText(
  units: number | null | undefined,
  packQty: number | null | undefined,
  unit?: string | null
): string {
  const qty = Math.max(0, Math.trunc(Number(units) || 0));
  const pack = Math.trunc(Number(packQty) || 0);
  if (pack <= 1 || qty < pack) return '';
  const cases = Math.floor(qty / pack);
  const remain = qty % pack;
  const u = String(unit || '件');
  const parts = [`${cases} 件`];
  if (remain > 0) parts.push(`${remain} ${u}`);
  return parts.join(' + ');
}

/** 数量展示：有整件换算时 `30 罐（1 件 + 6 罐）`，否则 `30 罐` */
export function packQtyText(
  units: number | null | undefined,
  packQty: number | null | undefined,
  unit?: string | null
): string {
  const u = String(unit || '件');
  const qty = Math.max(0, Math.trunc(Number(units) || 0));
  const conv = packUnitsText(qty, packQty, u);
  return conv ? `${qty} ${u}（${conv}）` : `${qty} ${u}`;
}
