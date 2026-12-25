/**
 * 列表/详情关键元信息拼装（2026-12-25 页面缺失信息审查）。
 * 后端 DTO 已返回但页面此前未展示的字段（完成时间、结算批次、结清时间等）
 * 统一在这里拼成一行文案，页面只负责渲染；时间格式化由调用方注入，
 * 保持本模块纯逻辑可单测、且与各页既有时间口径一致。
 */

type TimeFormatter = (iso?: string | null) => string;

function clean(value?: string | null): string {
  return String(value || '').trim();
}

/** 理货记录时间：配货行 completedAt / 盘点事件 createdAt，缺失不占行。 */
export function tallyTimeLabel(
  kind: 'restock' | 'stocktake',
  iso: string | null | undefined,
  formatTime: TimeFormatter
): string {
  const t = clean(iso);
  if (!t) return '';
  const label = kind === 'restock' ? '完成' : '盘点';
  return `${label} ${formatTime(t)}`;
}

/** 分账行结算信息：批次号 + 已结算/预计结算时间，任一缺失只拼有的。 */
export function splitSettleMeta(
  row: {
    settlementBatchNo?: string | null;
    settledAt?: string | null;
    settleAfter?: string | null;
  },
  formatTime: TimeFormatter
): string {
  const parts: string[] = [];
  const batch = clean(row.settlementBatchNo);
  if (batch) parts.push(`批次 ${batch}`);
  if (clean(row.settledAt)) parts.push(`已结算 ${formatTime(row.settledAt)}`);
  else if (clean(row.settleAfter)) parts.push(`预计结算 ${formatTime(row.settleAfter)}`);
  return parts.join(' · ');
}

/** 费用行结清时间（feeDate 只有日期，settledAt 才是结清时刻）。 */
export function feeSettledLabel(
  row: { settledAt?: string | null },
  formatTime: TimeFormatter
): string {
  return clean(row.settledAt) ? `结清于 ${formatTime(row.settledAt)}` : '';
}

/** 月结调整行：关联账单号 + 发起/审批时间，商户核对变动来源用。 */
export function adjustmentMeta(
  row: {
    billNo?: string | null;
    createdAt?: string | null;
    reviewedAt?: string | null;
  },
  formatTime: TimeFormatter
): string {
  const parts: string[] = [];
  const bill = clean(row.billNo);
  if (bill) parts.push(`账单 ${bill}`);
  if (clean(row.createdAt)) parts.push(`发起 ${formatTime(row.createdAt)}`);
  if (clean(row.reviewedAt)) parts.push(`审批 ${formatTime(row.reviewedAt)}`);
  return parts.join(' · ');
}
