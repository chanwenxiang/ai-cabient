<template>
  <!--
    支付渠道选择 / 支付失败恢复弹层（主漏斗 A4）。
    首页欠款补缴、订单列表、结果页共用：选渠道与失败重试都在本页直达，
    不再绕道订单详情页。渠道选项由 useOrderPay 按 utils/pay-channel 判据下发。
  -->
  <view
    v-if="visible"
    class="sheet-mask"
    role="button"
    aria-label="关闭支付方式选择"
    @click="$emit('close')"
  >
    <view class="sheet-panel" role="dialog" aria-label="支付方式" @click.stop>
      <text class="sheet-title">{{ failureMessage ? '支付失败' : '选择支付方式' }}</text>
      <text v-if="failureMessage" class="sheet-failure">{{ failureMessage }}</text>
      <text class="sheet-sub">
        {{
          failureMessage
            ? '可直接重试，或换一个支付方式继续付款。'
            : '仅对本单生效。选「账户余额」先花掉余额；选免密则按所选渠道扣款。'
        }}
      </text>
      <view v-if="failureMessage" class="sheet-actions">
        <app-button
          :loading="paying"
          :disabled="paying"
          :label="paying ? '支付中…' : '重试支付'"
          @click="$emit('retry')"
        />
      </view>
      <view v-if="options.length" class="chip-row">
        <view
          v-for="opt in options"
          :key="opt.key"
          role="button"
          class="channel-chip"
          :class="{ busy: paying }"
          :aria-label="`用${opt.label}支付`"
          @click="onSelect(opt.key)"
          >{{ opt.label }}</view
        >
      </view>
      <!-- 支付宝在线充值未开通时不给「去充值」死路（orders/result 调用方未做此守卫，收敛到弹层） -->
      <view v-if="showRecharge && !rechargeUnavailable" class="sheet-actions">
        <app-button variant="ghost" label="去充值" @click="$emit('recharge')" />
      </view>
      <text v-else-if="showRecharge && rechargeUnavailable" class="sheet-sub"
        >在线充值暂未开通，敬请期待；如需协助请联系客服。</text
      >
      <text role="button" class="sheet-cancel" aria-label="取消支付方式选择" @click="$emit('close')"
        >取消</text
      >
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import type { PayChannelKey, PayChannelOption } from '@/utils/pay-channel';
import { loadConsumerFlags } from '@/utils/feature-flags';
import { isRechargeAvailable } from '@/utils/recharge-availability';

// 支付宝支付未开通时「去充值」是死路：弹层打开时按公开配置判定（与 index/balance 同口径）。
const alipayPayLive = ref(false);
const configLoaded = ref(false);
let isMpAlipay = false;
// #ifdef MP-ALIPAY
isMpAlipay = true;
// #endif
const rechargeUnavailable = computed(
  () =>
    isMpAlipay &&
    configLoaded.value &&
    !isRechargeAvailable({ alipayPayLive: String(alipayPayLive.value) }, 'alipay')
);

const props = defineProps<{
  visible: boolean;
  options: PayChannelOption[];
  paying: boolean;
  /** 非空 = 失败恢复态（展示原因 + 重试）；空 = 首次选渠道 */
  failureMessage?: string;
  showRecharge?: boolean;
}>();

const emit = defineEmits<{
  select: [channel: PayChannelKey];
  retry: [];
  recharge: [];
  close: [];
}>();

watch(
  () => props.visible,
  (visible) => {
    if (!visible || !isMpAlipay) return;
    void loadConsumerFlags().then((cfg) => {
      alipayPayLive.value = cfg?.alipayPayLive === 'true';
      configLoaded.value = true;
    });
  },
  { immediate: true }
);

function onSelect(channel: PayChannelKey) {
  if (props.paying) return;
  emit('select', channel);
}
</script>

<script lang="ts">
export default {
  name: 'PayChannelSheet',
  options: { virtualHost: true, styleIsolation: 'apply-shared' }
};
</script>

<style scoped>
.sheet-mask {
  position: fixed;
  inset: 0;
  width: 100%;
  min-height: 88rpx;
  background: var(--on-deep-mask-bg);
  z-index: 120;
  display: flex;
  align-items: flex-end;
}
.sheet-panel {
  width: 100%;
  min-height: 88rpx;
  max-height: 90vh;
  overflow-y: auto;
  background: var(--card-bg);
  border-radius: var(--radius-card) var(--radius-card) 0 0;
  padding: var(--gap-lg) 28rpx calc(var(--gap-lg) + env(safe-area-inset-bottom));
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  gap: var(--gap-sm);
}
.sheet-title {
  font-size: var(--font-size-lg);
  font-weight: 650;
  color: var(--color-text-primary);
}
.sheet-failure {
  font-size: var(--font-size-body);
  color: var(--color-danger);
}
.sheet-sub {
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.sheet-actions {
  margin-top: var(--gap-xs);
}
.chip-row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--gap-sm);
  margin-top: var(--gap-xs);
}
.channel-chip {
  min-width: 88rpx;
  flex: 1 1 40%;
  min-height: 88rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 0 20rpx;
  border: 1rpx solid var(--card-border);
  border-radius: var(--radius-pill);
  font-size: var(--font-size-body);
  color: var(--color-text-primary);
  box-sizing: border-box;
  text-align: center;
}
.channel-chip.busy {
  opacity: 0.5;
}
.sheet-cancel {
  min-width: 88rpx;
  align-self: center;
  min-height: 88rpx;
  display: flex;
  align-items: center;
  padding: 0 var(--gap-lg);
  font-size: var(--font-size-body);
  color: var(--text-muted);
}
</style>
