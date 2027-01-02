/**
 * ④ 订单纠错面纯函数：类型/状态文案、原因与金额严格校验、幂等键复用决策。
 * 页面与 vitest 共用，不在页面散落裸规则；金额全程整数分。
 */
import { yuanToCents } from '@aicabinet/shared-uni/format';

export interface OrderCorrectionRow {
  correctionId: number;
  correctionNo: string;
  clientRequestNo: string;
  correctionType: string;
  correctionState: string;
  orderId: string;
  sessionId?: string | null;
  merchantId?: string | null;
  deviceId?: string | null;
  amountCents: number;
  reasonCode?: string | null;
  reason: string;
  refundNo?: string | null;
  resultMessage?: string | null;
  operatorId: number;
  errorMessage?: string | null;
  createdAt: string;
  updatedAt?: string | null;
}

export interface CorrectionPageResult {
  items: OrderCorrectionRow[];
  total: number;
}

export type CorrectionActionKey = 'refund' | 'close' | 'remind' | 'blacklist';

const TYPE_LABELS: Record<string, string> = {
  EXTRA_REFUND: '额外退款',
  ORDER_CLOSE: '关单',
  BLACKLIST: '拉黑用户',
  UNPAID_REMIND: '未付催缴'
};

const STATE_LABELS: Record<string, string> = {
  PENDING: '处理中',
  SUCCEEDED: '已成功',
  FAILED: '失败'
};

export function correctionTypeLabel(type?: string | null): string {
  const k = String(type || '').trim();
  return TYPE_LABELS[k] || k || '未知类型';
}

export function correctionStateLabel(state?: string | null): string {
  const k = String(state || '').trim();
  return STATE_LABELS[k] || k || '未知状态';
}

export function correctionStateTagType(
  state?: string | null
): 'success' | 'warning' | 'danger' | 'info' {
  const k = String(state || '').trim();
  if (k === 'SUCCEEDED') return 'success';
  if (k === 'PENDING') return 'warning';
  if (k === 'FAILED') return 'danger';
  return 'info';
}

export function validateCorrectionReason(reason?: string | null): string {
  const v = String(reason ?? '').trim();
  if (v.length < 4) return '请填写至少 4 字纠错原因';
  if (v.length > 200) return '纠错原因不能超过 200 字';
  return '';
}

/**
 * 额外退款金额严格解析：只收正整数分或最多两位小数的正金额文本（拒绝负数/0/科学计数法/三位小数静默进位）。
 * 返回整数分，不做浮点乘法。
 */
export function parseExtraRefundCents(yuan?: string | null): {
  cents: number | null;
  error: string;
} {
  const text = String(yuan ?? '').trim();
  if (!text) return { cents: null, error: '请填写退款金额（元）' };
  if (!/^\d+(\.\d{1,2})?$/.test(text)) {
    return { cents: null, error: '退款金额格式不正确（只填正数，最多两位小数）' };
  }
  const cents = yuanToCents(text);
  if (cents == null || !Number.isInteger(cents) || cents <= 0) {
    return { cents: null, error: '退款金额必须大于 0' };
  }
  if (cents > 2147483647) {
    return { cents: null, error: '单笔退款金额超出系统上限' };
  }
  return { cents, error: '' };
}

export interface AttemptKeyCache {
  signature: string;
  clientRequestNo: string;
}

/** 动作参数指纹：同动作+订单+金额+原因（+拉黑天数）视为同一笔重试。 */
export function correctionSignature(
  action: CorrectionActionKey,
  orderId: string,
  amountCents: number,
  reason: string,
  blacklistDays: number
): string {
  return [
    action,
    orderId.trim(),
    String(amountCents),
    reason.trim(),
    action === 'blacklist' ? String(blacklistDays) : ''
  ].join('|');
}

/**
 * 幂等键复用决策：
 * - 同一指纹且上次未拿到成功（未传 succeeded=true）⇒ 复用原 clientRequestNo（原退款单号重试，防双退）；
 * - 参数变了，或上次已成功（主动再发起一笔同额退款）⇒ 生成新 clientRequestNo。
 */
export function resolveClientRequestNo(
  last: AttemptKeyCache | null,
  signature: string,
  generate: () => string
): string {
  if (last && last.signature === signature && last.clientRequestNo) {
    return last.clientRequestNo;
  }
  return generate();
}
