import { computed, ref } from 'vue';
import type { AccountDto } from '@aicabinet/shared-types';
import { formatError } from '@aicabinet/shared-uni/format';
import { consumerApi } from '@/utils/consumer-api';
import { loadConsumerFlags, payChannelSelectEnabled } from '@/utils/feature-flags';
import {
  payChannelOptions as buildPayChannelOptions,
  shouldAskPayChannel,
  type PayChannelKey
} from '@/utils/pay-channel';
import { showSuccess, showError } from '@/utils/notify';

/**
 * 待支付单「去支付」的共享实现（2026-12-10 P2；2026-12-24 主漏斗 A1/A4 扩展）。
 *
 * 行为：
 * - 开关 `consumer.pay_channel_select.enabled` 关闭（默认，fail-closed），或可用渠道 < 2
 *   ⇒ 直接 `payOrder(orderId)`，渠道由服务端按既有规则自动决策；
 * - 开关开且 ≥2 个可用渠道 ⇒ **不替用户决定用哪个渠道扣钱**：调用方传了
 *   {@link OrderPayOptions.onNeedChannel} 就交给它，否则在本页打开渠道选择弹层
 *   （`showChannelSheet`，由页面挂 `pay-channel-sheet`）——不再绕道订单详情页；
 * - 支付失败 ⇒ 落 `payFailure` 持久恢复态（重试 / 换渠道直达），不再只有一闪而过的
 *   toast。`onPaid` 在弹层选渠道 / 重试成功后仍会回调，调用方据此自动续开原柜（A1）。
 *
 * 渠道就绪判据只来自 `utils/pay-channel`（与后端 `PayScoreService.isChannelUsable` 同源），
 * 本文件不自己判「哪些渠道可用」。
 */

let isMpWeixin = false;
// #ifdef MP-WEIXIN
isMpWeixin = true;
// #endif
let isMpAlipay = false;
// #ifdef MP-ALIPAY
isMpAlipay = true;
// #endif

/** 已支付后状态：PAID/COMPLETED，以及已扣款后进入争议的 DISPUTED（不能因查单只认 PAID 而提示「支付失败」诱导重试）。 */
const PAID_OR_POST_PAID = new Set(['PAID', 'COMPLETED', 'DISPUTED']);

/**
 * 支付结果状态分类：成功响应与 409 查单两条路径共用同一判据
 * （原成功路径把 REFUNDED 当待确认、查单路径把 PENDING 当失败，2026-12-29 收口）。
 */
export function classifyOrderPayStatus(
  status: unknown
): 'paid' | 'pending' | 'terminal' | 'unknown' {
  const s = String(status || '')
    .trim()
    .toUpperCase();
  if (PAID_OR_POST_PAID.has(s)) return 'paid';
  if (s === 'PENDING' || s === 'PROCESSING') return 'pending';
  if (s === 'REFUNDED' || s === 'CANCELLED' || s === 'CLOSED') return 'terminal';
  return 'unknown';
}

/**
 * 补缴 409 且文案指向「非待支付」：可能是响应丢失后服务端已支付成功，也可能是已取消/已退款。
 * 不能只凭文案判已支付——必须再查单确认（2026-12-23 审查 M-5）。
 */
export function isOrderNotPendingError(e: unknown): boolean {
  const err = e as { status?: number; message?: string } | null;
  if (err?.status !== 409) return false;
  return /订单状态不是待支付|已支付|PAID/i.test(String(err?.message || ''));
}

/** 查服务端订单状态（大写）；查询失败返回空串（调用方不得把未知状态当已支付）。 */
export async function orderStatusOnServer(orderId: string): Promise<string> {
  try {
    const latest = await consumerApi.getOrder(orderId);
    return String(latest?.status || '').toUpperCase();
  } catch {
    return '';
  }
}

/** 查单确认是否已支付成功；查询失败时返回 false（不伪装成功，保留用户重试入口）。 */
export async function isOrderPaidOnServer(orderId: string): Promise<boolean> {
  return PAID_OR_POST_PAID.has(await orderStatusOnServer(orderId));
}

export interface OrderPayOptions {
  /** 支付成功后的收口（刷新本页数据 / 自动续开原柜）。弹层选渠道与失败重试成功后同样回调。 */
  onPaid?: () => void | Promise<void>;
  /** 需要用户显式选渠道时的出口；不传则在本页打开渠道选择弹层（不绕道详情页）。 */
  onNeedChannel?: (orderId: string) => void;
}

export interface OrderPayFailure {
  orderId: string;
  message: string;
  /** 上次提交的显式渠道（null = 服务端自动决策）；重试沿用，换渠道另选。 */
  channel: PayChannelKey | null;
}

export function useOrderPay() {
  const paying = ref(false);
  const account = ref<AccountDto | null>(null);
  const payChannelSelectOn = ref(false);
  /** 本页渠道选择弹层可见性（页面挂 pay-channel-sheet 消费）。 */
  const showChannelSheet = ref(false);
  /** 支付失败恢复态；非空时页面展示「重试 / 换渠道」直达动作。 */
  const payFailure = ref<OrderPayFailure | null>(null);
  let pendingOrderId = '';
  let pendingOnPaid: OrderPayOptions['onPaid'];
  /** payNow 准备阶段（拉开关/账号）的同步防重入闩：此时 paying 尚未置位，只靠 paying 守卫双击可穿透。 */
  let starting = false;

  const payChannelOptions = computed(() =>
    buildPayChannelOptions(account.value, isMpWeixin ? 'weixin' : isMpAlipay ? 'alipay' : 'other')
  );

  async function loadAccountForChannels() {
    try {
      account.value = await consumerApi.account();
    } catch {
      // 取不到账号 ⇒ 选项为空 ⇒ 退回「直接补缴 / 仅重试」
      account.value = null;
    }
  }

  async function submitPay(orderId: string, channel: PayChannelKey | null): Promise<boolean> {
    if (paying.value) return false;
    paying.value = true;
    let paid = false;
    try {
      const result = channel
        ? await consumerApi.payOrder(orderId, channel)
        : await consumerApi.payOrder(orderId);
      // W-3：2xx 不等于已支付——支付分 ASYNC 腿返回时订单仍 PENDING（等渠道
      // 异步扣款回调）。只认返回状态：PAID/COMPLETED/DISPUTED 才报成功并回调
      // onPaid；PENDING 报「已受理」且不续开柜；其它/缺失状态按未确认处理，
      // 落失败恢复态供查单/重试，绝不假成功。
      const status = String(result?.status || '').toUpperCase();
      const outcome = classifyOrderPayStatus(status);
      if (outcome !== 'paid') {
        showChannelSheet.value = false;
        if (outcome === 'pending') {
          payFailure.value = null;
          showSuccess('支付已受理，确认到账后自动更新');
          pendingOnPaid = undefined;
          pendingOrderId = '';
          return false;
        }
        if (outcome === 'terminal') {
          payFailure.value = null;
          showError(
            status === 'REFUNDED' ? '订单已退款，无需再次支付' : '订单已取消，无需再次支付'
          );
          pendingOnPaid = undefined;
          pendingOrderId = '';
          return false;
        }
        payFailure.value = {
          orderId,
          message: '支付结果待确认，请稍后在订单中查看',
          channel
        };
        showChannelSheet.value = true;
        if (!account.value) void loadAccountForChannels();
        return false;
      }
      showChannelSheet.value = false;
      payFailure.value = null;
      showSuccess('支付成功');
      paid = true;
    } catch (e) {
      if (isOrderNotPendingError(e)) {
        const status = await orderStatusOnServer(orderId);
        const outcome = classifyOrderPayStatus(status);
        if (outcome === 'paid') {
          showChannelSheet.value = false;
          payFailure.value = null;
          showSuccess('本单已支付');
          paid = true;
        } else if (outcome === 'pending') {
          // 与成功响应同口径：已受理等异步确认，不落失败恢复态诱导重试
          showChannelSheet.value = false;
          payFailure.value = null;
          showSuccess('支付已受理，确认到账后自动更新');
          pendingOnPaid = undefined;
          pendingOrderId = '';
          return false;
        } else if (outcome === 'terminal') {
          // 已退款/取消不是「支付失败」：明确告知，避免用户反复重试
          showChannelSheet.value = false;
          payFailure.value = null;
          showError(
            status === 'REFUNDED' ? '订单已退款，无需再次支付' : '订单已取消，无需再次支付'
          );
          pendingOnPaid = undefined;
          pendingOrderId = '';
          return false;
        }
      }
      if (!paid) {
        // A4：失败落持久恢复态（重试/换渠道），并补拉渠道选项供换渠道直达；
        // 渠道开关只管「首次是否先问」，失败后换渠道是恢复动作，不受开关限制，
        // 但可选渠道仍只来自 pay-channel 判据（不给扣不动款的选项）。
        payFailure.value = { orderId, message: formatError(e), channel };
        showChannelSheet.value = true;
        if (!account.value) void loadAccountForChannels();
        return false;
      }
    } finally {
      paying.value = false;
    }
    if (!paid) return false;
    // 多单补缴：paying 必须先复位再回调 onPaid——onPaid 里的续开/续缴下一单
    // （payNow）撞 paying 守卫会静默跳过，剩余待支付单永远补不上。回调前先摘下
    // pending，防止续缴覆盖后旧回调被重复触发；续缴自行置 paying，本函数之后不再碰它。
    const onPaid = pendingOnPaid;
    pendingOnPaid = undefined;
    pendingOrderId = '';
    await onPaid?.();
    return true;
  }

  /** 返回 true = 已支付（含查单确认已支付）；false = 失败/待选渠道（onPaid 仍保留待续）。 */
  async function payNow(orderId: string, options: OrderPayOptions = {}): Promise<boolean> {
    const id = String(orderId || '');
    if (!id || paying.value || starting) return false;
    starting = true;
    try {
      pendingOrderId = id;
      pendingOnPaid = options.onPaid;
      payFailure.value = null;
      // 开关 fail-closed：配置取不到 ⇒ false ⇒ 直接补缴（与接入前一致）
      await loadConsumerFlags();
      payChannelSelectOn.value = payChannelSelectEnabled();
      if (payChannelSelectOn.value) {
        await loadAccountForChannels();
        if (shouldAskPayChannel(payChannelSelectOn.value, payChannelOptions.value)) {
          if (options.onNeedChannel) {
            options.onNeedChannel(id);
          } else {
            showChannelSheet.value = true;
          }
          return false;
        }
      }
    } finally {
      // 准备阶段结束即放闩（待选渠道时 payWithChannel 才能进）；与 submitPay 置
      // paying 之间无 await，不留双击穿透窗口。
      starting = false;
    }
    return submitPay(id, null);
  }

  /** 弹层内选渠道直达付款（不绕道详情页）。 */
  async function payWithChannel(channel: PayChannelKey): Promise<boolean> {
    if (!pendingOrderId || paying.value || starting) return false;
    return submitPay(pendingOrderId, channel);
  }

  /** 失败后重试：沿用上次渠道（自动决策则仍自动）。 */
  async function retryPay(): Promise<boolean> {
    const failure = payFailure.value;
    if (!failure || paying.value || starting) return false;
    pendingOrderId = failure.orderId;
    return submitPay(failure.orderId, failure.channel);
  }

  function closeChannelSheet() {
    showChannelSheet.value = false;
    payFailure.value = null;
  }

  return {
    paying,
    payChannelSelectOn,
    payChannelOptions,
    showChannelSheet,
    payFailure,
    payNow,
    payWithChannel,
    retryPay,
    closeChannelSheet
  };
}
