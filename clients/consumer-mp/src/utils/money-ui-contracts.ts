/**
 * 消费端金钱相关 UI 契约（可单测）：状态门闩 + 写请求体形状。
 * View 必须复用本模块，禁止再手写退款/充值/余额退申请体（debt-tracker C4）。
 */
import {
  CONSUMER_ORDER_REFUNDABLE_STATUSES,
  RESULT_PAGE_REFUNDABLE_STATUSES as SHARED_RESULT_PAGE_REFUNDABLE_STATUSES,
  isRefundableOrderStatus
} from '@aicabinet/shared-uni/order-refund-policy';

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
  if (Number(input.totalAmountCents ?? 0) <= 0) return false;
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

export function refundConfirmContent(input: {
  isPartial: boolean;
  restoreInventory: boolean | undefined;
  lineCount: number;
}): string {
  const { isPartial, restoreInventory, lineCount } = input;
  if (restoreInventory == null) {
    return isPartial
      ? `将退款所选 ${lineCount} 行商品；是否回库由平台规则判定。是否继续？`
      : '将立即全额退款；是否回库由平台规则判定。是否继续？';
  }
  if (isPartial) {
    if (restoreInventory) {
      return `将退款所选 ${lineCount} 行商品并回库。是否继续？`;
    }
    return `将退款所选 ${lineCount} 行商品（不回库）。是否继续？`;
  }
  if (restoreInventory) {
    return '将立即全额退款，并把本单商品回库（适用于没拿/误识别）。是否继续？';
  }
  return '将立即全额退款，但库存不回库（货已拿走/仅退款）。是否继续？';
}

/** 结果页无行退：文案略简（历史行为） */
export function resultRefundConfirmContent(restoreInventory: boolean | undefined): string {
  if (restoreInventory == null) {
    return '将立即退款；是否回库由平台规则判定。是否继续？';
  }
  if (restoreInventory) {
    return '将立即退款，并把本单商品回库（适用于没拿/误识别）。是否继续？';
  }
  return '将立即退款，但库存不回库（货已拿走/仅退款）。是否继续？';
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
  if (input.amountCents == null || !Number.isFinite(input.amountCents) || input.amountCents <= 0) {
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
