/**
 * 库存健康商户列：名称为主、编号小字（与分账页一致）。
 * 名称缺失（旧后端未下发/商户未填名）回退编号，不编造；两者皆无显「无」。
 */
export function stockHealthMerchantDisplay(row: {
  merchantId?: string | null;
  merchantName?: string | null;
}): { name: string; id: string } {
  const id = (row.merchantId || '').trim();
  const name = (row.merchantName || '').trim();
  return { name: name || id || '无', id: name && id ? id : '' };
}

/**
 * 补货调度临期 KPI：成功显服务端总数；失败显「—」（可点重试），不得永久「…」；
 * 仅在尚未加载且未失败时显「…」。
 */
export function expiryKpiText(total: number | null | undefined, failed: boolean): string {
  if (failed) return '—';
  if (total == null || !Number.isFinite(total)) return '…';
  return String(total);
}
