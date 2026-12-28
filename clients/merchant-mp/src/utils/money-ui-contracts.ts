/**
 * 商户端金钱相关 UI 契约（可单测）：状态门闩 + 写请求体形状。
 * View 必须复用本模块，禁止再手写提现体 / 争议结案体（debt-tracker M2）。
 */

export type WalletWithdrawRole = 'merchant' | 'line';

export type WalletWithdrawValidationError =
  'INVALID_AMOUNT' | 'BELOW_MIN_AMOUNT' | 'EXCEEDS_AVAILABLE' | 'MERCHANT_REQUIRED';

export function validateWalletWithdrawAmount(input: {
  amountCents: number | null | undefined;
  availableCents: number;
  /** 后端公开配置下发的单笔下限；未取到时不做客户端预检，交给后端裁决。 */
  minAmountCents?: number;
}): WalletWithdrawValidationError | null {
  // 金额恒整数分：非整数/非安全整数不得靠后端兜底；可用余额未知（NaN）时
  // amount > NaN 恒 false 会假放行，必须 fail-closed 按超可用拦截。
  if (
    input.amountCents == null ||
    !Number.isSafeInteger(input.amountCents) ||
    input.amountCents <= 0
  ) {
    return 'INVALID_AMOUNT';
  }
  if (
    input.minAmountCents != null &&
    Number.isFinite(input.minAmountCents) &&
    input.amountCents < input.minAmountCents
  ) {
    return 'BELOW_MIN_AMOUNT';
  }
  if (!Number.isFinite(input.availableCents) || input.amountCents > input.availableCents) {
    return 'EXCEEDS_AVAILABLE';
  }
  return null;
}

/** 多商户绑定的商户角色必须显式带 merchantId。 */
export function shouldRequireWithdrawMerchantId(input: {
  role: WalletWithdrawRole;
  boundMerchantCount: number;
}): boolean {
  return input.role === 'merchant' && input.boundMerchantCount > 1;
}

export function validateWalletWithdrawMerchant(input: {
  role: WalletWithdrawRole;
  boundMerchantCount: number;
  merchantId?: string | null;
}): WalletWithdrawValidationError | null {
  if (!shouldRequireWithdrawMerchantId(input)) return null;
  if (!String(input.merchantId || '').trim()) return 'MERCHANT_REQUIRED';
  return null;
}

/**
 * 提现业务单号：纯数字（毫秒 + 后缀数字），与后端 BizIds.nextNumeric / 订单号口径一致。
 * `prefix` 已废弃，保留参数以免旧调用方编译失败。
 */
export function buildWalletWithdrawRequestNo(input: {
  prefix?: string;
  nowMs: number;
  randomSuffix: string;
}): string {
  const digits = String(input.randomSuffix || '').replace(/\D/g, '');
  const suffix = (digits || String(input.nowMs % 1_000_000)).padStart(6, '0').slice(-6);
  return `${input.nowMs}${suffix}`;
}

export function buildWalletWithdrawBody(input: {
  role: WalletWithdrawRole;
  amountCents: number;
  requestNo: string;
  merchantId?: string;
  boundMerchantCount: number;
  payoutAccountId?: number;
}): {
  amountCents: number;
  requestNo: string;
  merchantId?: string;
  payoutAccountId?: number;
} {
  const body: {
    amountCents: number;
    requestNo: string;
    merchantId?: string;
    payoutAccountId?: number;
  } = {
    amountCents: input.amountCents,
    requestNo: input.requestNo
  };
  if (
    shouldRequireWithdrawMerchantId({
      role: input.role,
      boundMerchantCount: input.boundMerchantCount
    }) &&
    input.merchantId
  ) {
    body.merchantId = input.merchantId;
  }
  if (typeof input.payoutAccountId === 'number' && input.payoutAccountId > 0) {
    body.payoutAccountId = input.payoutAccountId;
  }
  return body;
}

export const TERMINAL_WITHDRAW_STATUSES = ['PAID', 'REJECTED', 'FAILED', 'CANCELLED'] as const; // R5-D-新1：cancelFailedLocked 会置 CANCELLED

export function isTerminalWithdrawStatus(status?: string | null): boolean {
  const s = String(status || '').toUpperCase();
  return (TERMINAL_WITHDRAW_STATUSES as readonly string[]).includes(s);
}

/** MA-514：提现单列表里是否还有未到终态（在途）的单——在途期间禁止再次发起提现。 */
export function isWithdrawPayoutPending(rows: readonly { status?: string | null }[]): boolean {
  return (rows || []).some((row) => !isTerminalWithdrawStatus(row?.status));
}

/**
 * MA-514：提现提交失败的分类（只认状态码/传输层标记，不看文案——文案可改、语义不可变）。
 *
 * - `PAYOUT_PENDING`：202 = 后端已建单 + 已冻结 + PAYING（渠道结果在途），**必须保留幂等键**；
 * - `RETRYABLE_TRANSPORT`：5xx 或传输层结果未知（超时/断网），保留幂等键；
 * - `BUSINESS_REJECTED`：其余（服务端必然未受理，如余额不足/超限），换新键。
 *
 * `retriableTransport` 由调用方传 `isRetriableMpTransportError(e)`——传输层失败没有 status，
 * 不能只靠状态码判，否则会把「结果未知」误当业务失败清键（MA-514 的成因之一）。
 */
export type WithdrawSubmitErrorKind =
  'PAYOUT_PENDING' | 'RETRYABLE_TRANSPORT' | 'BUSINESS_REJECTED';

export function classifyWithdrawSubmitError(input: {
  status?: number | null;
  retriableTransport?: boolean;
}): WithdrawSubmitErrorKind {
  if (input?.status === 202) return 'PAYOUT_PENDING';
  if (input?.retriableTransport === true) return 'RETRYABLE_TRANSPORT';
  if (typeof input?.status === 'number' && input.status >= 500) return 'RETRYABLE_TRANSPORT';
  return 'BUSINESS_REJECTED';
}

export type MerchantDisputeResolutionType = 'KEEP' | 'WAIVE' | 'CONFIRM';

export function isTerminalDisputeStatus(status?: string | null): boolean {
  const s = String(status || '').toUpperCase();
  return s === 'RESOLVED' || s === 'CLOSED';
}

export function canReplyMerchantDispute(input: {
  status?: string | null;
  hasReplyPerm: boolean;
}): boolean {
  return input.hasReplyPerm && String(input.status || '').toUpperCase() === 'OPEN';
}

/**
 * API 若返回 canResolve 则优先；否则 OPEN + 权限。
 * 最终仍须 `hasResolvePerm`（与页面 `canResolveDetail` 一致）。
 */
export function canResolveMerchantDispute(input: {
  status?: string | null;
  hasResolvePerm: boolean;
  canResolveFromApi?: boolean | null;
}): boolean {
  if (!input.hasResolvePerm) return false;
  if (input.canResolveFromApi == null) {
    return String(input.status || '').toUpperCase() === 'OPEN';
  }
  return !!input.canResolveFromApi;
}

export type MerchantDisputeResolveBody = {
  resolutionType: MerchantDisputeResolutionType;
  restoreInventory?: boolean;
  videoReviewed?: boolean;
  noVideoAck?: boolean;
  /** M-3：按确认清单结案必须显式回传清单（后端不再用识别建议清单兜底补全） */
  items?: { skuId: string; quantity: number }[];
};

/**
 * MA-513：结案门闩——判据必须由后端下发（与录像核验闸同源），且用户必须显式勾选。
 *
 * `videoReviewRequired` 为 `null/undefined`（详情接口失败或旧后端未下发）时**一律不可提交**：
 * 猜错字段后端必 400，而漏勾等于把合规留痕变成形式。
 */
export function canSubmitMerchantDisputeResolve(input: {
  videoReviewRequired?: boolean | null;
  acknowledged?: boolean;
}): boolean {
  return typeof input?.videoReviewRequired === 'boolean' && input.acknowledged === true;
}

/**
 * MA-513：商户结案请求体。必须带录像核验字段——后端 `validateVideoReviewGate` 对商户路径同样生效：
 * 会话有录像 ⇒ `videoReviewed=true`；无录像 ⇒ `noVideoAck=true`；两者都空即 400
 * （此前商户端从不传 ⇒ KEEP/WAIVE/CONFIRM 全部 400，工单只能等超时自动免单）。
 *
 * 不可提交时返回 `null`，调用方必须 fail-closed（禁用按钮 + 提交前再判一次）。
 */
export function buildMerchantDisputeResolveBody(input: {
  resolutionType: MerchantDisputeResolutionType;
  videoReviewRequired?: boolean | null;
  acknowledged?: boolean;
  items?: { skuId?: string; quantity?: number }[];
}): MerchantDisputeResolveBody | null {
  if (!canSubmitMerchantDisputeResolve(input)) return null;
  const body: MerchantDisputeResolveBody = { resolutionType: input.resolutionType };
  if (input.resolutionType === 'CONFIRM') {
    const items = (input.items || [])
      .map((it) => ({
        skuId: String(it?.skuId ?? '').trim(),
        quantity: Math.floor(Number(it?.quantity ?? 0))
      }))
      .filter((it) => it.skuId && it.quantity > 0);
    if (items.length) {
      body.items = items;
    }
  }
  if (input.resolutionType === 'WAIVE') {
    body.restoreInventory = false;
  }
  if (input.videoReviewRequired === true) {
    body.videoReviewed = true;
  } else {
    body.noVideoAck = true;
  }
  return body;
}
