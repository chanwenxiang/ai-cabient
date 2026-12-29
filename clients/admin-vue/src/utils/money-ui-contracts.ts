/**
 * 金钱相关 UI 契约（可单测）：状态门闩 + 写请求体形状。
 * View 必须复用本模块，禁止再手写一套可退款状态 / 提现审核体（debt-tracker D5）。
 */
import { errorMessage } from './error-message';
import {
  ORDER_REFUNDABLE_STATUSES,
  isRefundableOrderStatus
} from '@aicabinet/shared-uni/order-refund-policy';

// 状态白名单的唯一源在 shared-uni（P2-7：三端曾各写一套且互不相等），此处仅作别名导出
export const REFUNDABLE_ORDER_STATUSES = ORDER_REFUNDABLE_STATUSES;

export type RefundableOrderStatus = (typeof REFUNDABLE_ORDER_STATUSES)[number];

export function canRefundOrderStatus(status?: string | null): boolean {
  return isRefundableOrderStatus(status, 'admin');
}

/**
 * 充值单可退款状态（充值域独立状态集，与订单域不同）——
 * RechargeListView 必须复用本判定，禁止再手写（A1 复审发现）。
 */
export const REFUNDABLE_RECHARGE_STATUSES = ['PAID', 'SUCCESS'] as const;

export function canRefundRechargeStatus(status?: string | null): boolean {
  return status === 'PAID' || status === 'SUCCESS';
}

/** 退款责任方（后端 RefundResponsibility）：PLATFORM/VENDOR 不冲商户钱包，进平台成本台账。 */
export const REFUND_RESPONSIBILITY_OPTIONS = [
  { label: '商户', value: 'MERCHANT' },
  { label: '平台', value: 'PLATFORM' },
  { label: '识别厂商', value: 'VENDOR' },
  { label: '消费者', value: 'CONSUMER' }
] as const;
export type RefundResponsibilityParty = (typeof REFUND_RESPONSIBILITY_OPTIONS)[number]['value'];

/** 退款原因代码（后端 RefundReasonCode）：是否回库以代码映射为准，破损/过期等强制不回库。 */
export const REFUND_REASON_CODE_OPTIONS = [
  { label: '其他（按回库开关）', value: 'OTHER', neverRestore: false, restoreInventory: null },
  { label: '未拿走/空拿（回库）', value: 'NOT_TAKEN', neverRestore: false, restoreInventory: true },
  {
    label: '识别有误（回库）',
    value: 'MISRECOGNITION',
    neverRestore: false,
    restoreInventory: true
  },
  {
    label: '多扣/重复扣款（回库）',
    value: 'OVERCHARGE',
    neverRestore: false,
    restoreInventory: true
  },
  {
    label: '已拿走仅退款（不回库）',
    value: 'KEPT_GOODS',
    neverRestore: false,
    restoreInventory: false
  },
  {
    label: '破损/损坏（强制不回库）',
    value: 'DAMAGED',
    neverRestore: true,
    restoreInventory: false
  },
  {
    label: '过期/临期不可售（强制不回库）',
    value: 'EXPIRED',
    neverRestore: true,
    restoreInventory: false
  },
  {
    label: '变质/质量问题（强制不回库）',
    value: 'SPOILED',
    neverRestore: true,
    restoreInventory: false
  },
  {
    label: '异物（强制不回库）',
    value: 'FOREIGN_OBJECT',
    neverRestore: true,
    restoreInventory: false
  }
] as const;
export type RefundReasonCode = (typeof REFUND_REASON_CODE_OPTIONS)[number]['value'];

export function refundReasonNeverRestore(code?: string | null): boolean {
  return REFUND_REASON_CODE_OPTIONS.some((o) => o.value === code && o.neverRestore);
}

/**
 * 原因代码的回库映射结论：true=回库 / false=不回库 / null=无结论（OTHER，未知代码同 null）。
 * 订单侧单笔/按行/批量与争议侧共用：映射有结论时回库开关必须禁用并以映射为准，
 * 不能出现「标注破损不回库、开关却勾回库」的双口径（后端 RefundInventoryPolicy 同序）。
 */
export function refundReasonMappedRestore(code?: string | null): boolean | null {
  const hit = REFUND_REASON_CODE_OPTIONS.find((o) => o.value === code);
  return hit ? hit.restoreInventory : null;
}

export function refundResponsibilityLabel(party?: string | null): string {
  return REFUND_RESPONSIBILITY_OPTIONS.find((o) => o.value === party)?.label ?? party ?? '商户';
}

export function refundReasonCodeLabel(code?: string | null): string {
  return REFUND_REASON_CODE_OPTIONS.find((o) => o.value === code)?.label ?? code ?? '其他';
}

export function buildOrderRefundBody(input: {
  reason: string;
  restoreInventory: boolean;
  responsibilityParty: RefundResponsibilityParty;
  reasonCode: RefundReasonCode;
}): {
  reason: string;
  restoreInventory: boolean;
  responsibilityParty: RefundResponsibilityParty;
  reasonCode: RefundReasonCode;
} {
  const mapped = refundReasonMappedRestore(input.reasonCode);
  return {
    reason: input.reason,
    // 原因代码映射有结论（含破损/过期强制不回库）时以映射为准，与后端 RefundInventoryPolicy 同序；
    // OTHER 无结论才用运营显式开关。前端先归一化，确认面看到的回库结论与实际下发一致。
    restoreInventory: mapped ?? input.restoreInventory,
    responsibilityParty: input.responsibilityParty,
    reasonCode: input.reasonCode
  };
}

export type DisputeResolutionType = 'KEEP' | 'WAIVE' | 'CONFIRM' | 'ADJUST';

export function buildDisputeResolveBody<TItem>(input: {
  resolutionType: DisputeResolutionType;
  restoreInventory?: boolean;
  items?: TItem[];
  /** C 方案录像闸：有录像会话必须 true */
  videoReviewed?: boolean;
  /** C 方案录像闸：无录像会话必须 true（运营确认无录像仍结案） */
  noVideoAck?: boolean;
  /**
   * 裁决理由：字段名对齐后端 `ResolveDisputeRequest.rejectReason`（V625，KEEP 必填至少 4 字，
   * 后端 `DisputeService.requireRejectReasonIfKeep` 校验）；必填由 View 前端拦截；
   * 填了才下发，避免空串覆盖后端默认文案。勿改回 `reason`——后端 DTO 无此字段，会被忽略致 KEEP 必 400。
   */
  rejectReason?: string;
  /** V605 责任方：不下发则后端默认 MERCHANT，平台责任会误冲商户钱包，必须显式下发。 */
  responsibilityParty: RefundResponsibilityParty;
  /** C15 原因代码：破损/过期强制不回库，不下发则回库开关可把问题货回库。 */
  reasonCode: RefundReasonCode;
}): {
  resolutionType: DisputeResolutionType;
  restoreInventory?: boolean;
  items: TItem[];
  videoReviewed?: boolean;
  noVideoAck?: boolean;
  rejectReason?: string;
  responsibilityParty: RefundResponsibilityParty;
  reasonCode: RefundReasonCode;
} {
  const needsItems = input.resolutionType === 'ADJUST' || input.resolutionType === 'CONFIRM';
  return {
    resolutionType: input.resolutionType,
    restoreInventory: refundReasonMappedRestore(input.reasonCode) ?? input.restoreInventory,
    items: needsItems ? (input.items ?? []) : [],
    videoReviewed: input.videoReviewed,
    noVideoAck: input.noVideoAck,
    responsibilityParty: input.responsibilityParty,
    reasonCode: input.reasonCode,
    ...(input.rejectReason?.trim() ? { rejectReason: input.rejectReason.trim() } : {})
  };
}

/**
 * C 方案录像核验闸（与后端 `DisputeService.validateVideoReviewGate` 同口径）：
 * 有录像（会话 video_uri 非空）⇒ 只允许 `videoReviewed=true`；
 * 无录像 ⇒ 只允许 `noVideoAck=true`；两者互斥。
 * 未按要求勾选返回 `null`（调用方 fail-closed，禁止提交）。
 */
export function buildDisputeVideoAck(input: {
  hasVideo: boolean;
  videoReviewed: boolean;
  noVideoAck: boolean;
}): { videoReviewed?: boolean; noVideoAck?: boolean } | null {
  if (input.hasVideo) {
    return input.videoReviewed === true ? { videoReviewed: true } : null;
  }
  return input.noVideoAck === true ? { noVideoAck: true } : null;
}

export function canReviewMerchantWithdraw(
  status: string | undefined | null,
  hasReviewPerm: boolean
): boolean {
  return status === 'PENDING_REVIEW' && hasReviewPerm;
}

export function canRetryMerchantWithdrawPayout(
  status: string | undefined | null,
  hasReviewPerm: boolean
): boolean {
  return (status === 'APPROVED' || status === 'FAILED') && hasReviewPerm;
}

export function canCancelFailedMerchantWithdraw(
  status: string | undefined | null,
  hasReviewPerm: boolean
): boolean {
  return status === 'FAILED' && hasReviewPerm;
}

export function buildMerchantWithdrawReviewBody(
  approve: boolean,
  options?: { batch?: boolean }
): {
  approve: boolean;
  remark: string;
} {
  const batch = options?.batch === true;
  return {
    approve,
    remark: batch ? (approve ? '批量审核通过' : '批量审核驳回') : approve ? '审核通过' : '审核驳回'
  };
}

// 审计 P2-15：线长提现与商户提现同族——状态机一致（PENDING_REVIEW/APPROVED/FAILED），
// 审核体形状一致。契约单点化后，新增提现状态（如 PAYOUT_IN_PROGRESS）只改这里。
export function canReviewLineWithdraw(
  status: string | undefined | null,
  hasReviewPerm: boolean
): boolean {
  return canReviewMerchantWithdraw(status, hasReviewPerm);
}

export function canRetryLineWithdrawPayout(
  status: string | undefined | null,
  hasReviewPerm: boolean
): boolean {
  return canRetryMerchantWithdrawPayout(status, hasReviewPerm);
}

export function canCancelFailedLineWithdraw(
  status: string | undefined | null,
  hasReviewPerm: boolean
): boolean {
  return canCancelFailedMerchantWithdraw(status, hasReviewPerm);
}

export function buildLineWithdrawReviewBody(approve: boolean, options?: { batch?: boolean }) {
  return buildMerchantWithdrawReviewBody(approve, options);
}

/**
 * 资金审核「批量执行」的唯一实现：**串行逐条**，失败记名后继续。
 *
 * 为什么必须串行（2026-10-20 决策 C）：一次「批量通过」= N 条独立 POST，每条都会抢
 * 按钱包粒度的 Redisson 锁（`aicabinet:lock:merchant:wallet:<merchantId>`，见
 * `MerchantWithdrawService`）。`Promise.allSettled` 并发 fan-out 时，同一商户的兄弟请求
 * 必然互相撞锁 ⇒ 409「该提现单已有出款在进行中」，而这类失败**不是**业务失败，是自家
 * 并发造出来的；运营看到「成功 3，失败 2」无法归因，重试又可能撞上真在途的出款。
 * 串行后每条读到的都是前一条**已提交**的状态，失败清单能指认到具体单据。
 *
 * `rowLabel` 由调用方给（申请单号/商户名），用于失败归因。
 */
export async function runFundReviewBatch<R>(
  targets: R[],
  rowLabel: (row: R) => string,
  request: (row: R) => Promise<unknown>
): Promise<{ total: number; ok: number; failures: string[] }> {
  let ok = 0;
  const failures: string[] = [];
  for (const row of targets) {
    try {
      await request(row);
      ok += 1;
    } catch (e) {
      failures.push(`${rowLabel(row)}：${errorMessage(e, '审核请求失败')}`);
    }
  }
  return { total: targets.length, ok, failures };
}
