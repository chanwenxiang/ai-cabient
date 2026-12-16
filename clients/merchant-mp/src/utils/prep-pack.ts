/**
 * 件装换算文案（CB-072）：把「支/瓶」数量换算成仓库实际出货的「X 件 + Y 支」。
 * 整件或拆零为 0 时省略对应段；两者皆 0 时回落「0 单位」，避免空白。
 * 首页备货清单、备货单页共用同一条规则，别再各写一份。
 */
export function prepPackText(row: {
  cases?: number | null;
  remainUnits?: number | null;
  unit?: string | null;
}): string {
  const unit = String(row.unit || '支');
  const cases = Number(row.cases) || 0;
  const remain = Number(row.remainUnits) || 0;
  const parts: string[] = [];
  if (cases > 0) parts.push(`${cases} 件`);
  if (remain > 0) parts.push(`${remain} ${unit}`);
  return parts.length ? parts.join(' + ') : `0 ${unit}`;
}

/**
 * 按「数量 + 件装数」换算件装文案（CB-061）：
 * packQty<=1（无箱规）或数量未达 1 件时返回空串——由调用方只显示原数量，
 * 避免每行都挂「0 件」噪音。prepQtyText 会拼成「30罐（1 件 + 6 罐）」。
 */
export function prepPackUnitsText(
  units: number | null | undefined,
  packQty: number | null | undefined,
  unit?: string | null
): string {
  const qty = Math.max(0, Math.trunc(Number(units) || 0));
  const pack = Math.trunc(Number(packQty) || 0);
  if (pack <= 1 || qty < pack) return '';
  const cases = Math.floor(qty / pack);
  const remain = qty % pack;
  return prepPackText({ cases, remainUnits: remain, unit });
}

/** 数量展示：有整件换算时附在括号里（`30罐（1 件 + 6 罐）`），否则只显示 `30罐` */
export function prepQtyText(
  units: number | null | undefined,
  packQty: number | null | undefined,
  unit?: string | null
): string {
  const u = String(unit || '支');
  const qty = Math.max(0, Math.trunc(Number(units) || 0));
  const conv = prepPackUnitsText(qty, packQty, u);
  return conv ? `${qty}${u}（${conv}）` : `${qty}${u}`;
}
