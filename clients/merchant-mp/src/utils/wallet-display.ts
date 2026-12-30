import { displayLabel } from '@aicabinet/shared-dict';
import { displayBizNo } from '@aicabinet/shared-uni/format';

const LEDGER_DICTS = ['wallet_entry_type', 'wallet_ledger_type'] as const;

const REF_TYPE_LABEL: Record<string, string> = {
  SPLIT: '分账单',
  SPLIT_REV: '分账冲正',
  SPLIT_PARTIAL: '分账增额',
  SPLIT_PARTIAL_REV: '分账增额冲正',
  ORDER: '订单',
  WITHDRAW: '提现',
  ADJUST: '调账'
};

function isUnknownLabel(label: string) {
  return !label || label === '未知' || label === '暂无' || label === '-' || label === '—';
}

/** 钱包流水标题：优先字典，禁止把 SPLIT_* 铺成「未知」。 */
export function walletLedgerTitle(entryType?: string | null, remark?: string | null): string {
  const code = String(entryType || '').trim();
  if (code) {
    for (const dict of LEDGER_DICTS) {
      const label = displayLabel(dict, code, '');
      if (!isUnknownLabel(label) && !/^[A-Z][A-Z0-9_]*$/.test(label)) return label;
    }
  }
  const remarkHead = String(remark || '')
    .replace(/[0-9].*$/, '')
    .replace(/[_:：]/g, ' ')
    .trim();
  if (remarkHead && !/^[A-Z][A-Z0-9_]*$/.test(remarkHead)) return remarkHead;
  return '钱包变动';
}

export function walletLedgerRefText(refType?: string | null, refId?: string | null): string {
  const id = String(refId || '').trim();
  if (!id) return '';
  const code = String(refType || '')
    .trim()
    .toUpperCase();
  const kind = REF_TYPE_LABEL[code] || (code && !/^[A-Z0-9_]+$/.test(code) ? code : '关联单');
  return `${kind} ${displayBizNo(id)}`;
}

/** 备注里若只是标题+单号，列表不再重复铺。 */
export function walletLedgerRemark(remark?: string | null, title?: string): string {
  const raw = String(remark || '').trim();
  if (!raw) return '';
  const stripped = raw
    .replace(/[0-9A-Z_:]{8,}/g, '')
    .replace(/\s+/g, ' ')
    .trim();
  if (!stripped) return '';
  if (title && (stripped === title || title.includes(stripped) || stripped.includes(title))) {
    return '';
  }
  return stripped;
}

/** 提现终态失败/撤回：钱未到账，列表不得再显「到账 ¥X」。 */
export function isWithdrawNoArrivalStatus(status?: string | null): boolean {
  return ['FAILED', 'REJECTED', 'CANCELLED'].includes(
    String(status || '')
      .trim()
      .toUpperCase()
  );
}

function normalizedWithdrawStatus(status?: string | null): string {
  return String(status || '')
    .trim()
    .toUpperCase();
}

/** 已知在途状态：钱还没到账，只能显「预计到账」。未知状态不在此列（显「到账 —」）。 */
export function isWithdrawInFlightStatus(status?: string | null): boolean {
  return ['PENDING_REVIEW', 'APPROVED', 'PAYING'].includes(normalizedWithdrawStatus(status));
}

function validNetCents(
  amountCents?: number | string | null,
  feeCents?: number | string | null
): number | null {
  if (amountCents == null || feeCents == null) return null;
  if (String(amountCents).trim() === '' || String(feeCents).trim() === '') return null;
  const amount = Number(amountCents);
  const fee = Number(feeCents);
  if (!Number.isFinite(amount) || !Number.isFinite(fee)) return null;
  // 金额/手续费为负、或手续费大于金额都是数据异常：显「—」待核对，禁止钳成 ¥0.00 冒充到账
  if (amount < 0 || fee < 0 || fee > amount) return null;
  return amount - fee;
}

/**
 * 提现实际到账金额（分）：仅 PAID 才算已到账。
 * 待审核/已批准/打款中/未知状态、失败单、手续费或金额未知/异常，一律 null，
 * 禁止把在途或未知状态显成「到账 ¥X」（2026-12-27 P1 残留）。
 */
export function withdrawNetCents(
  status?: string | null,
  amountCents?: number | string | null,
  feeCents?: number | string | null
): number | null {
  if (normalizedWithdrawStatus(status) !== 'PAID') return null;
  return validNetCents(amountCents, feeCents);
}

/** 提现预计到账金额（分）：仅已知在途状态；PAID/失败/未知一律 null。 */
export function withdrawExpectedNetCents(
  status?: string | null,
  amountCents?: number | string | null,
  feeCents?: number | string | null
): number | null {
  if (!isWithdrawInFlightStatus(status)) return null;
  return validNetCents(amountCents, feeCents);
}

/** 提现撤回可见性：商户/线长钱包待审核单均可撤回（后端同构校验）。 */
export function canWithdrawMerchantWithdraw(role: string, status?: string | null): boolean {
  return (
    (role === 'merchant' || role === 'line') &&
    String(status || '')
      .trim()
      .toUpperCase() === 'PENDING_REVIEW'
  );
}
