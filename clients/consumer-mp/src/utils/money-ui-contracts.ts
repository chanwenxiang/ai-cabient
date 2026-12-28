/**
 * 消费端金钱相关 UI 契约（可单测）：状态门闩 + 写请求体形状。
 * View 必须复用本模块，禁止再手写退款/充值/余额退申请体（debt-tracker C4）。
 */
import {
  CONSUMER_ORDER_REFUNDABLE_STATUSES,
  RESULT_PAGE_REFUNDABLE_STATUSES as SHARED_RESULT_PAGE_REFUNDABLE_STATUSES,
  isRefundableOrderStatus
} from '@aicabinet/shared-uni/order-refund-policy';
import { fmtMoney } from '@aicabinet/shared-uni/format';

// 状态白名单的唯一源在 shared-uni（P2-7）：三端曾各写一套，同一张单在不同页能做的操作不同
export const ORDER_DETAIL_REFUNDABLE_STATUSES = CONSUMER_ORDER_REFUNDABLE_STATUSES;

/** 结算结果页立即退款：不含 PARTIAL_REFUNDED（结果页没有行级选择能力，二次退款去订单详情） */
export const RESULT_PAGE_REFUNDABLE_STATUSES = SHARED_RESULT_PAGE_REFUNDABLE_STATUSES;

export type OrderDetailRefundableStatus = (typeof ORDER_DETAIL_REFUNDABLE_STATUSES)[number];

export function canRefundOnOrderDetail(input: {
  status?: string | null;
  orderId?: string | null;
  refundDone: boolean;
  refundPolicy?: string | null;
}): boolean {
  if (!input.orderId || input.refundDone) return false;
  if (input.refundPolicy === 'DISPUTE_ONLY') return false;
  return isRefundableOrderStatus(input.status, 'consumer');
}

export function canRefundOnResultPage(input: {
  status?: string | null;
  orderId?: string | null;
  refundDone: boolean;
  disputeFiled: boolean;
  totalAmountCents?: number | null;
  refundPolicy?: string | null;
}): boolean {
  if (!input.orderId || input.refundDone || input.disputeFiled) return false;
  // NaN/非法金额不得放行退款入口（Number(NaN) <= 0 为 false 会漏过）
  if (!Number.isFinite(Number(input.totalAmountCents)) || Number(input.totalAmountCents) <= 0)
    return false;
  if (input.refundPolicy === 'DISPUTE_ONLY') return false;
  return isRefundableOrderStatus(input.status, 'result-page');
}

export type OrderRefundLine = {
  skuId: string;
  quantity: number;
  restoreInventory?: boolean;
};

export type OrderRefundRow = {
  skuId: string;
  skuName: string;
  maxQty: number;
  qty: number;
};

export function buildOrderRefundRows(
  lines: { skuId?: string | null; skuName?: string | null; quantity?: number | null }[],
  partial: boolean
): OrderRefundRow[] {
  return lines
    .filter((line) => line?.skuId && Number(line.quantity || 0) > 0)
    .map((line) => {
      const maxQty = Number(line.quantity || 0);
      return {
        skuId: String(line.skuId),
        skuName: String(line.skuName || line.skuId),
        maxQty,
        qty: partial ? maxQty : 0
      };
    });
}

export function buildOrderRefundBody(input: {
  reason: string;
  evidenceFileIds: number[];
  restoreInventory?: boolean;
  lines?: OrderRefundLine[];
  clientRefundId?: string;
}): {
  reason: string;
  evidenceFileIds: number[];
  restoreInventory?: boolean;
  lines?: OrderRefundLine[];
  clientRefundId?: string;
} {
  const body: {
    reason: string;
    evidenceFileIds: number[];
    restoreInventory?: boolean;
    lines?: OrderRefundLine[];
    clientRefundId?: string;
  } = {
    reason: input.reason,
    evidenceFileIds: input.evidenceFileIds
  };
  if (input.restoreInventory != null) {
    body.restoreInventory = input.restoreInventory;
  }
  if (input.lines && input.lines.length > 0) {
    body.lines = input.lines;
  }
  if (input.clientRefundId) {
    body.clientRefundId = input.clientRefundId;
  }
  return body;
}

export function buildOrderRefundLines(input: {
  rows: { skuId: string; qty: number }[];
  restoreInventory?: boolean;
}): OrderRefundLine[] {
  return input.rows
    .filter((r) => r.qty > 0)
    .map((r) => ({
      skuId: r.skuId,
      quantity: r.qty,
      ...(input.restoreInventory != null ? { restoreInventory: input.restoreInventory } : {})
    }));
}

/**
 * 退款去向说明。
 *
 * 🔴 只陈述「按本单支付方式原路退回」，**不在前端推断具体到账账户**：服务端按每笔入账流水的渠道
 * 拆腿退款（渠道腿凭原交易号退回微信/支付宝，余额腿退回钱包，MA-161），而订单读模型只有一个
 * `payChannel`——组合单（预授权冲抵 + 余额补扣）在前端分不出来，写成「退回至微信」会与实际到账不符。
 * 渠道名只是复述页面「支付方式」一栏，拿不到字典标签就不带括号。
 */
export function refundRouteText(payChannelLabel?: string | null): string {
  const label = String(payChannelLabel ?? '').trim();
  return label ? `按本单支付方式（${label}）原路退回` : '按本单支付方式原路退回';
}

/** 金额是否可作为「退款金额」写进文案：服务端没给或非数 ⇒ 不写（不拿 0 或占位去凑） */
function refundAmountClause(refundAmountCents: number | null | undefined): string {
  if (refundAmountCents == null || !Number.isFinite(Number(refundAmountCents))) {
    return '';
  }
  return `退款金额 ${fmtMoney(refundAmountCents)}，`;
}

/**
 * 退款确认文案：订单详情与结算结果页共用（同族入口文案对齐，CB-096）。
 *
 * - **全额**带退款金额。金额必须是服务端下发的**当前净实付**（`OrderPaymentLedger`：已完成扣款 −
 *   已完成退款），与服务端全额退款额 `netCompletedCents` 同源同公式；前端不自算。
 * - **按行**带预估金额（MA-512）：金额来自服务端只读预估接口（与写侧同口径，前端不自算），
 *   接口失败/未给时降级为「不写金额」文案——宁可少说，不可说错。
 */
export function refundConfirmContent(input: {
  isPartial: boolean;
  restoreInventory: boolean | undefined;
  lineCount: number;
  /** 退款金额（分）：全额=服务端净实付；按行=服务端预估（MA-512）；缺省则不写金额 */
  refundAmountCents?: number | null;
  /** 页面「支付方式」一栏的字典标签；缺省则不带括号 */
  payChannelLabel?: string | null;
}): string {
  const { isPartial, restoreInventory, lineCount } = input;
  const route = refundRouteText(input.payChannelLabel);
  if (isPartial) {
    // MA-512：预估金额由服务端给，前端不自己按比例算；没有则维持旧文案（不写金额）
    const head = `${refundAmountClause(input.refundAmountCents)}将退款所选 ${lineCount} 行商品`;
    if (restoreInventory == null) {
      return `${head}，款项${route}；是否回库由平台规则判定。是否继续？`;
    }
    if (restoreInventory) {
      return `${head}并回库，款项${route}。是否继续？`;
    }
    return `${head}（不回库），款项${route}。是否继续？`;
  }
  const head = `${refundAmountClause(input.refundAmountCents)}将${route}`;
  if (restoreInventory == null) {
    return `${head}；是否回库由平台规则判定。是否继续？`;
  }
  if (restoreInventory) {
    return `${head}，并把本单商品回库（适用于没拿/误识别）。是否继续？`;
  }
  return `${head}，但库存不回库（货已拿走/仅退款）。是否继续？`;
}

/** 结果页无行退，只有全额：与订单详情同一份文案（同族入口对齐） */
export function resultRefundConfirmContent(
  restoreInventory: boolean | undefined,
  extra?: { refundAmountCents?: number | null; payChannelLabel?: string | null }
): string {
  return refundConfirmContent({
    isPartial: false,
    restoreInventory,
    lineCount: 0,
    refundAmountCents: extra?.refundAmountCents,
    payChannelLabel: extra?.payChannelLabel
  });
}

export const DEFAULT_BALANCE_REFUND_REASON = '用户申请退可用余额';

export function buildBalanceRefundBody(input: {
  amountCents: number;
  reason?: string;
  /** 可选幂等键（V343）：同一提交意图保持不变，服务端按 (userId, idemKey) 重放去重 */
  idemKey?: string;
}): {
  amountCents: number;
  reason: string;
  idemKey?: string;
} {
  return {
    amountCents: input.amountCents,
    reason: input.reason?.trim() || DEFAULT_BALANCE_REFUND_REASON,
    ...(input.idemKey ? { idemKey: input.idemKey } : {})
  };
}

export type RechargeChannel = 'WECHAT' | 'ALIPAY';

/**
 * 支付场景：`MINI_APP` = 支付宝小程序内支付（服务端走 alipay.trade.create，
 * 客户端用 my.tradePay 拉起）。缺省 = H5/浏览器口径（wap 表单）。
 * 只对支付宝生效；微信端不传。
 */
export type RechargePayScene = 'MINI_APP';

export function buildRechargePrepayBody(input: {
  channel: RechargeChannel;
  amountCents: number;
  idempotencyKey: string;
  payScene?: RechargePayScene;
}): {
  channel: RechargeChannel;
  amountCents: number;
  idempotencyKey: string;
  payScene?: RechargePayScene;
} {
  const body: {
    channel: RechargeChannel;
    amountCents: number;
    idempotencyKey: string;
    payScene?: RechargePayScene;
  } = {
    channel: input.channel,
    amountCents: input.amountCents,
    idempotencyKey: input.idempotencyKey
  };
  // 不写 undefined：服务端按「缺省 = H5」判定，显式 null 会多一条无意义分支
  if (input.payScene) body.payScene = input.payScene;
  return body;
}

export type MoneyAmountValidationError = 'INVALID_AMOUNT' | 'EXCEEDS_MAX';

export function validatePositiveCents(input: {
  amountCents: number | null | undefined;
  maxCents?: number;
}): MoneyAmountValidationError | null {
  // 金额契约是整数分：小数分（如元误传 10.5）必须拦下，不得放行到写请求。
  if (
    input.amountCents == null ||
    !Number.isSafeInteger(input.amountCents) ||
    input.amountCents <= 0
  ) {
    return 'INVALID_AMOUNT';
  }
  if (
    input.maxCents != null &&
    Number.isFinite(input.maxCents) &&
    input.maxCents !== Number.POSITIVE_INFINITY &&
    input.amountCents > input.maxCents
  ) {
    return 'EXCEEDS_MAX';
  }
  return null;
}

/**
 * 退款意图指纹：订单/范围/行/数量/原因（+回库口径）任一变化 = 新意图、必须换幂等键；
 * 同一意图响应丢失后重试指纹不变、复用原键，服务端按 clientRefundId 去重。
 */
export function refundIntentFingerprint(input: {
  orderId: string;
  scope: 'FULL' | 'PARTIAL';
  lines?: { skuId: string; quantity: number }[];
  reason: string;
  restoreInventory?: boolean;
}): string {
  const lines = [...(input.lines || [])]
    .filter((l) => l.skuId && Number(l.quantity) > 0)
    .map((l) => [String(l.skuId), Math.trunc(Number(l.quantity))])
    .sort((a, b) => String(a[0]).localeCompare(String(b[0])));
  return JSON.stringify([
    String(input.orderId || ''),
    input.scope,
    lines,
    String(input.reason || '').trim(),
    input.restoreInventory == null ? null : input.restoreInventory
  ]);
}

export type SavedRefundIntent = { fingerprint: string; clientRefundId: string } | null;

/** 同指纹复用已保存键；指纹变化（或旧格式无指纹）一律新建，禁止跨意图复用。 */
export function resolveRefundClientId(
  saved: SavedRefundIntent,
  fingerprint: string,
  create: () => string
): { clientRefundId: string; reused: boolean } {
  if (saved?.clientRefundId && saved.fingerprint === fingerprint) {
    return { clientRefundId: saved.clientRefundId, reused: true };
  }
  return { clientRefundId: create(), reused: false };
}

/**
 * 结果页页头：只有已知成功态才包装成购物完成；未知状态明示待确认，
 * 不得默认 ✓/购物完成（新状态上线或脏数据时误导用户以为已扣款成功）。
 */
export function resultOrderHeader(
  status: string | null | undefined,
  totalAmountCents?: number | null
): {
  tone: 'ok' | 'warn' | 'refund' | 'muted' | 'pending' | 'unknown';
  icon: string;
  title: string;
} {
  const s = String(status || '').toUpperCase();
  if (s === 'DISPUTED') return { tone: 'warn', icon: '!', title: '账单审核中' };
  if (s === 'REFUNDED' || s === 'PARTIAL_REFUNDED')
    return { tone: 'refund', icon: '↩', title: '退款已处理' };
  if (s === 'PENDING' || s === 'PROCESSING' || s === 'UNPAID')
    return { tone: 'pending', icon: '…', title: '待支付' };
  if (s === 'FAILED' || s === 'CANCELLED')
    return { tone: 'muted', icon: '无', title: '本次未完成' };
  if (s === 'PAID' || s === 'COMPLETED')
    return {
      tone: 'ok',
      icon: '✓',
      title: Number(totalAmountCents ?? 0) > 0 ? '购物完成' : '感谢使用'
    };
  return { tone: 'unknown', icon: '?', title: '订单状态待确认' };
}
