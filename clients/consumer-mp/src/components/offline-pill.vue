<template>
  <!-- 2026-12-24 体验审查 M24：离线常驻感知全局化。uni-app App.vue 无模板可挂，
       改共享组件挂主要页面（订单/我的/券包/积分/会员/消息等）；首页落地态保留原 pill。 -->
  <view v-if="offline" class="offline-pill" role="alert">
    <view class="offline-dot" />
    <text class="offline-text">网络已断开，页面数据可能不是最新</text>
  </view>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted } from 'vue';
import { useNetworkStatus } from '@aicabinet/shared-uni/use-network-status';

const { offline, startNetworkWatch, stopNetworkWatch } = useNetworkStatus();
onMounted(() => startNetworkWatch());
onUnmounted(() => stopNetworkWatch());
</script>

<style scoped>
.offline-pill {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 10rpx;
  margin: var(--gap-sm) var(--page-gutter) 0;
  padding: 12rpx var(--page-gutter);
  border-radius: var(--radius-pill);
  background: var(--on-deep-glass-bg);
}
.offline-dot {
  flex-shrink: 0;
  width: 12rpx;
  height: 12rpx;
  border-radius: 50%;
  background: var(--warning);
}
.offline-text {
  color: var(--white);
  font-size: var(--font-size-caption);
}
</style>
