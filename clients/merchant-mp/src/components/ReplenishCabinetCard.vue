<template>
  <view v-if="deviceId" class="cabinet-card" :class="{ centered }">
    <text class="cabinet-addr">{{ addressLine || '暂无点位地址，请对照编号或扫码核对柜机' }}</text>
    <view class="cabinet-actions">
      <view
        class="cabinet-chip"
        role="button"
        data-testid="copy-device-id"
        @click.stop="$emit('copy')"
        >复制编号</view
      >
      <view
        class="cabinet-chip"
        role="button"
        data-testid="navigate-device"
        @click.stop="$emit('navigate')"
        >导航</view
      >
      <view
        v-if="!hideVerify"
        class="cabinet-chip primary"
        role="button"
        data-testid="verify-cabinet-scan"
        @click.stop="$emit('verify-scan')"
        >扫码核对</view
      >
    </view>
  </view>
</template>

<script setup lang="ts">
defineProps<{
  deviceId?: string | null;
  addressLine?: string;
  hideVerify?: boolean;
  centered?: boolean;
}>();
defineEmits<{
  copy: [];
  navigate: [];
  'verify-scan': [];
}>();
</script>

<style scoped>
.cabinet-card {
  margin: 0 0 20rpx;
  padding: 20rpx 22rpx;
  border-radius: var(--radius-panel);
  background: var(--brand-soft);
  border: 1rpx solid var(--brand-mist);
}
.cabinet-addr {
  display: block;
  color: var(--brand-deep);
  font-size: var(--font-size-caption);
  line-height: 1.5;
}
.cabinet-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 12rpx;
  margin-top: var(--gap-sm);
}
.cabinet-chip {
  padding: 10rpx 20rpx;
  /* 2026-12-14 热区可证：胶囊补最小两轴 */
  min-width: 88rpx;
  min-height: 88rpx;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  box-sizing: border-box;
  border-radius: var(--radius-pill);
  background: var(--card-bg);
  border: 1rpx solid var(--text-subtle);
  color: var(--text-muted);
  font-size: var(--font-size-sm);
  font-weight: 600;
}
.cabinet-chip.primary {
  background: var(--brand-soft);
  border-color: var(--brand);
  color: var(--brand);
}
.cabinet-card.centered {
  text-align: center;
}
.cabinet-card.centered .cabinet-actions {
  justify-content: center;
}
</style>
