<template>
  <!-- 2026-12-24 体验审查：断网不能只有 2.4s toast。离线期间常驻一条，
       明确「看到的是旧数据、操作类按钮已禁用」，恢复后自动消失。 -->
  <view v-if="offline" class="offline-bar" role="alert">
    <text class="offline-dot" />
    <text class="offline-text"
      >当前离线，数据可能不是最新；开门/确认等操作已暂停，恢复网络后继续</text
    >
  </view>
</template>

<script setup lang="ts">
import { onMounted, onUnmounted } from 'vue';
import { useNetworkStatus } from '@aicabinet/shared-uni/use-network-status';

const { offline, startNetworkWatch, stopNetworkWatch } = useNetworkStatus();
// shared-uni 为模块级单例 + 引用计数：多页挂载只注册一份监听，App.vue 已常驻一份。
onMounted(startNetworkWatch);
onUnmounted(stopNetworkWatch);
</script>

<style scoped>
.offline-bar {
  display: flex;
  align-items: center;
  gap: 12rpx;
  margin: var(--gap-sm) var(--page-gutter) 0;
  padding: var(--gap-sm) 20rpx;
  border-radius: var(--radius-panel);
  background: var(--warning-soft);
  border: 1rpx solid var(--warning);
}
.offline-dot {
  flex-shrink: 0;
  width: 16rpx;
  height: 16rpx;
  border-radius: 50%;
  background: var(--warning);
}
.offline-text {
  flex: 1;
  min-width: 0;
  font-size: var(--font-size-sm);
  line-height: 1.4;
  color: var(--text-primary);
}
</style>
