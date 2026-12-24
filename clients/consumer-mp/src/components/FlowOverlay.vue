<template>
  <!--
    首页上帝文件增量拆分第二刀：全屏开门/结算状态 overlay（从 pages/index/index.vue 逐字搬移）。
    纯展示：标题/提示/按钮显隐与文案由父级既有 computed 与条件表达式派生后经 props 传入，
    显隐条件（flowOverlayVisible）与四个动作的编排仍归首页；本组件不碰金额与会话状态机。
  -->
  <view class="flow-overlay" :class="tone">
    <view class="flow-spinner" :class="{ pulse }" />
    <text class="flow-title">{{ title }}</text>
    <text class="flow-hint">{{ hint }}</text>
    <!-- 开门确认卡：突出柜名+位置标识，用户开门前/开门中先核对是不是眼前这台柜机 -->
    <view v-if="deviceLabel" class="flow-device-card">
      <text class="flow-device-caption">当前柜机</text>
      <text class="flow-device">{{ deviceLabel }}</text>
      <text v-if="deviceSubLabel" class="flow-device-sub">{{ deviceSubLabel }}</text>
    </view>
    <text v-if="pollCapped && !pollError" class="flow-err"
      >状态更新已暂停，可点「继续刷新」或到「订单」查看本单结果</text
    >
    <text v-if="pollError" class="flow-err">{{ pollError }}</text>
    <!--
      2026-12-17 按钮收敛：flow-cancel 裸 button → app-button ghost。
      · 深色 overlay 上原半透明白底（--on-deep-fill）白字对比度仅 2.5:1；ghost 浅底青绿字可读。
      · :block="false"：overlay 内居中自适应宽（原 padding 0 36rpx 非通栏）。
      · :loading 已含禁用语义（组件 disabled||loading），故去掉原并行的 :disabled。
    -->
    <view class="flow-actions">
      <app-button
        v-if="showRefresh"
        variant="ghost"
        :block="false"
        :loading="pollRefreshing"
        :label="refreshLabel"
        @click="$emit('refresh')"
      />
      <app-button
        v-if="showOrders"
        variant="ghost"
        :block="false"
        label="查看订单"
        @click="$emit('orders')"
      />
      <!-- M25：createSession 在途（openCreateInFlight 且未落号）时取消不可用，但按钮保留可见并禁用，避免毫无反馈 -->
      <app-button
        v-if="showCancel"
        variant="ghost"
        :block="false"
        :loading="cancelling"
        :disabled="cancelDisabled"
        :label="cancelLabel"
        @click="$emit('cancel')"
      />
      <app-button
        v-if="recognitionSlow"
        variant="ghost"
        :block="false"
        label="稍后再看结果"
        @click="$emit('defer')"
      />
    </view>
    <text v-if="recognitionSlow" class="flow-slow-hint"
      >识别时间较长，可先离开，账单出来后在「订单」查看</text
    >
  </view>
</template>

<script setup lang="ts">
defineProps<{
  tone: string;
  pulse: boolean;
  title: string;
  hint: string;
  deviceLabel: string;
  /** 柜机位置/编号副行（DeviceStatusDto 暂无 location 字段，父级传柜机编号兜底） */
  deviceSubLabel?: string;
  pollCapped: boolean;
  pollError: string;
  showRefresh: boolean;
  refreshLabel: string;
  pollRefreshing: boolean;
  showOrders: boolean;
  showCancel: boolean;
  cancelling: boolean;
  cancelDisabled: boolean;
  cancelLabel: string;
  recognitionSlow: boolean;
}>();

defineEmits<{
  refresh: [];
  orders: [];
  cancel: [];
  defer: [];
}>();
</script>

<script lang="ts">
export default {
  name: 'FlowOverlay',
  options: { virtualHost: true, styleIsolation: 'apply-shared' }
};
</script>

<style scoped>
.flow-overlay {
  position: fixed;
  inset: 0;
  z-index: 100;
  /* 2026-11-09 用户真机反馈「开门失败弹窗白底」：旧 wait/error 用 *-soft 近白底，
     改与落地页同系深色底，色调靠 spinner/文案accent 区分 */
  background: radial-gradient(circle at 50% 35%, var(--brand-deep), var(--brand-ink) 75%);
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  padding: 48rpx;
  box-sizing: border-box;
}
.flow-overlay.wait .flow-spinner {
  border-top-color: var(--warning);
}
.flow-overlay.error .flow-spinner {
  border-top-color: var(--danger);
}
.flow-spinner {
  width: 132rpx;
  height: 132rpx;
  border-radius: 50%;
  border: 10rpx solid var(--on-deep-track);
  border-top-color: var(--brand-mist);
  margin-bottom: 40rpx;
  box-shadow: var(--shadow-card);
}
.flow-spinner.pulse {
  animation: spin 1.2s linear infinite;
}
@keyframes spin {
  to {
    transform: rotate(360deg);
  }
}
@media (prefers-reduced-motion: reduce) {
  .flow-spinner.pulse {
    animation: none;
    border-top-color: var(--brand-mist);
    opacity: 0.85;
  }
}
.flow-title {
  font-size: var(--font-size-h1);
  font-weight: 700;
  color: var(--white);
  text-align: center;
}
.flow-hint {
  font-size: var(--font-size-md);
  color: var(--on-deep-text-78);
  margin-top: var(--gap-sm);
  text-align: center;
  line-height: 1.5;
  max-width: 560rpx;
}
.flow-device-card {
  margin-top: var(--gap-lg);
  padding: var(--gap-md) 40rpx;
  border-radius: var(--radius-card);
  background: var(--on-deep-fill-soft);
  display: flex;
  flex-direction: column;
  align-items: center;
  max-width: 600rpx;
  box-sizing: border-box;
}
.flow-device-caption {
  font-size: var(--font-size-caption);
  color: var(--on-deep-text-78);
  letter-spacing: 4rpx;
}
.flow-device {
  font-size: var(--font-size-h2);
  color: var(--brand-mist);
  margin-top: var(--gap-xs);
  font-weight: 700;
  text-align: center;
  line-height: 1.35;
}
.flow-device-sub {
  font-size: var(--font-size-sm);
  color: var(--on-deep-text-78);
  margin-top: var(--gap-xs);
  text-align: center;
}
.flow-err {
  font-size: var(--font-size-body);
  color: var(--danger-soft);
  margin-top: var(--gap-sm);
  text-align: center;
}
/*
 * 2026-12-17：flow-cancel 裸 button 已收敛到 app-button ghost（按钮本体样式由组件负责）。
 * 本容器只承接原 .flow-cancel 的 margin-top 40rpx 与居中堆叠（app-button 是 margin:0 且样式隔离，
 * 间距只能由外部容器给）。
 */
.flow-actions {
  margin-top: 40rpx;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 40rpx;
}
.flow-slow-hint {
  margin-top: var(--gap-sm);
  padding: 0 40rpx;
  font-size: var(--font-size-caption);
  color: var(--on-deep-text-78);
  text-align: center;
  line-height: 1.5;
}
</style>
