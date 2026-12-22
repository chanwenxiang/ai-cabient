import { computed, ref } from 'vue';
import type { AccountDto } from '@aicabinet/shared-types';
import { consumerApi } from '@/utils/consumer-api';
import { loadConsumerFlags, payChannelSelectEnabled } from '@/utils/feature-flags';
import {
  payChannelOptions as buildPayChannelOptions,
  shouldAskPayChannel
} from '@/utils/pay-channel';
import { showSuccess, showLongError } from '@/utils/notify';

/**
 * 待支付单「去支付」的共享实现（2026-12-10 P2）。
 *
 * 🔴 成因：订单详情页早就有完整的补缴链路，而**结果页与订单列表**只有「返回本柜 / 查看订单 /
 * 帮助」——toast 已经提示「待支付 ¥x」，用户却找不到付款入口。
 *
 * 行为与订单详情页 `payNow` 逐字同源（资金入口不允许各写一份）：
 * - 开关 `consumer.pay_channel_select.enabled` 关闭（默认，fail-closed），或可用渠道 < 2
 *   ⇒ 直接 `payOrder(orderId)`，渠道由服务端按既有规则自动决策；
 * - 开关开且 ≥2 个可用渠道 ⇒ **不替用户决定用哪个渠道扣钱**，交给 {@link OrderPayOptions.onNeedChannel}
 *   （默认跳订单详情页，渠道选择弹层只保留在那里，避免两套 UI 漂移）。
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

/** 补缴重试命中 409「订单状态不是待支付」时，按已支付处理（响应丢失后服务端可能已成功）。 */
export function isOrderAlreadyPaidError(e: unknown): boolean {
  const err = e as { status?: number; message?: string } | null;
  if (err?.status !== 409) return false;
  return /待支付|已支付|PAID/i.test(String(err?.message || ''));
}

export interface OrderPayOptions {
  /** 支付成功后的收口（刷新本页数据）。 */
  onPaid?: () => void | Promise<void>;
  /** 需要用户显式选渠道时的出口；默认跳订单详情页。 */
  onNeedChannel?: (orderId: string) => void;
}

export function useOrderPay() {
  const paying = ref(false);
  const account = ref<AccountDto | null>(null);
  const payChannelSelectOn = ref(false);

  const payChannelOptions = computed(() =>
    buildPayChannelOptions(account.value, isMpWeixin ? 'weixin' : isMpAlipay ? 'alipay' : 'other')
  );

  async function payNow(orderId: string, options: OrderPayOptions = {}) {
    const id = String(orderId || '');
    if (!id || paying.value) return;
    paying.value = true;
    try {
      // 开关 fail-closed：配置取不到 ⇒ false ⇒ 直接补缴（与接入前一致）
      await loadConsumerFlags();
      payChannelSelectOn.value = payChannelSelectEnabled();
      if (payChannelSelectOn.value) {
        try {
          account.value = await consumerApi.account();
        } catch {
          // 取不到账号 ⇒ 选项为空 ⇒ 退回「直接补缴」
          account.value = null;
        }
        if (shouldAskPayChannel(payChannelSelectOn.value, payChannelOptions.value)) {
          (options.onNeedChannel || goOrderDetail)(id);
          return;
        }
      }
      await consumerApi.payOrder(id);
      showSuccess('支付成功');
      await options.onPaid?.();
    } catch (e) {
      if (isOrderAlreadyPaidError(e)) {
        showSuccess('本单已支付');
        await options.onPaid?.();
        return;
      }
      showLongError(e, '支付失败');
    } finally {
      paying.value = false;
    }
  }

  return { paying, payChannelSelectOn, payChannelOptions, payNow };
}

function goOrderDetail(orderId: string) {
  uni.navigateTo({
    url: `/pages/order-detail/order-detail?orderId=${encodeURIComponent(orderId)}`
  });
}
