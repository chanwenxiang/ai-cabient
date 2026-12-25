<template>
  <view>
    <view v-if="showDock && !completed" class="action-dock">
      <app-button
        class="dock-btn"
        v-if="!linesConfirmed"
        variant="outline"
        data-testid="replenish-confirm-lines"
        :disabled="submitting || !hasLines || offline"
        :label="pullOff ? '确认清单并完成下架' : '确认清单并完成上架'"
        @click="$emit('confirm-lines')"
      />
      <app-button
        class="dock-btn"
        v-else
        data-testid="replenish-complete"
        :disabled="submitting || !hasLines || !linesConfirmed || offline"
        :label="pullOff ? '确认全部下架' : '确认全部上架'"
        @click="$emit('complete')"
      />
      <!-- 禁用原因常驻（2026-12-24 体验审查）：离线/无明细不能只置灰不说明 -->
      <text v-if="disabledHint" class="dock-hint">{{ disabledHint }}</text>
    </view>
    <view v-if="completed" class="complete-banner">
      {{ pullOff ? '下架流程已全部完成' : '补货流程已全部完成' }}
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted } from 'vue';
import { useNetworkStatus } from '@aicabinet/shared-uni/use-network-status';

const props = defineProps<{
  showDock: boolean;
  completed: boolean;
  linesConfirmed: boolean;
  hasLines: boolean;
  submitting: boolean;
  pullOff: boolean;
}>();

defineEmits<{
  'confirm-lines': [];
  complete: [];
}>();

// 离线禁用确认并说明（现场断网点了才报错、还可能误以为已提交）
const { offline, startNetworkWatch, stopNetworkWatch } = useNetworkStatus();
onMounted(startNetworkWatch);
onUnmounted(stopNetworkWatch);

const disabledHint = computed(() => {
  if (offline.value) return '当前离线，确认已暂停；恢复网络后再确认，清单不会丢失';
  if (!props.hasLines) return '暂无补货明细，无法确认';
  return '';
});
</script>

<style scoped>
/* 非 sticky：避免滚动选择货道时底栏遮挡操作区（P0-27） */
.action-dock {
  position: relative;
  z-index: 1;
  margin-top: 22rpx;
  padding: var(--gap-sm) 0 calc(var(--gap-xs) + env(safe-area-inset-bottom));
  background: var(--color-bg-card);
  border-top: 1rpx solid var(--color-border);
  display: flex;
  flex-direction: column;
  gap: var(--gap-sm);
}
/* 🔴 原 `.action-dock :deep(.app-btn)` 在小程序端永不命中（组件样式隔离，lessons #288）。 */
.dock-btn {
  margin-top: 0;
  /* 2026-12-14 热区可证：按钮宿主补显式两轴 */
  min-width: 88rpx;
  min-height: 88rpx;
}
.dock-hint {
  text-align: center;
  font-size: var(--font-size-sm);
  line-height: 1.4;
  color: var(--warning);
}
.complete-banner {
  margin-top: var(--gap-xs);
  padding: 18rpx var(--gap-sm);
  border-radius: var(--radius-panel);
  color: var(--brand-deep);
  background: var(--brand-soft);
  text-align: center;
  font-size: var(--font-size-sm);
  font-weight: 650;
}
</style>
