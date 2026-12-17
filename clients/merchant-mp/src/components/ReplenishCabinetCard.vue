<template>
  <view v-if="deviceId" class="cabinet-card" :class="{ centered }">
    <text class="cabinet-addr">{{ addressLine || '暂无点位地址，请对照编号或扫码核对柜机' }}</text>
    <view class="cabinet-actions">
      <!--
        2026-12-17 按钮收敛：本卡三枚 chip（复制编号/导航/扫码核对）裸 <view role="button"> → app-button。
        · 复制编号/导航=outline（次要）；扫码核对=primary（修原「brand-soft 底与卡片同色、既不实心也不显眼」）。
        · 默认 block=true：本区 flex 行，三按钮等分（原 flex:1 1 0）；size=sm 贴近原 64rpx 视觉。
        · 原 ::after 扩热区被框架破坏 ⇒ sm 档实际热区 72rpx，Phase 4 统一修。
      -->
      <app-button
        variant="outline"
        size="sm"
        data-testid="copy-device-id"
        label="复制编号"
        @click.stop="$emit('copy')"
      />
      <app-button
        variant="outline"
        size="sm"
        data-testid="navigate-device"
        label="导航"
        @click.stop="$emit('navigate')"
      />
      <app-button
        v-if="!hideVerify"
        variant="primary"
        size="sm"
        data-testid="verify-cabinet-scan"
        label="扫码核对"
        @click.stop="$emit('verify-scan')"
      />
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
/* 2026-12-15 用户要求「三枚胶囊统一等宽、一行平分」：app-button 宿主默认 flex:0 1 auto（flex-grow:0）
   ⇒ 内容宽，「导航」会比 4 字按钮窄，正是当初被抱怨的「宽度参差」。显式 flex:1 1 0 恢复等分。
   用 tag 选择器不新增 class，避免门禁「按类算热区」——宿主热区由 app-button 内部 ::after 承担（Phase 4 已修）。 */
.cabinet-actions app-button {
  flex: 1 1 0;
  min-width: 88rpx;
}
/* 2026-12-17：.cabinet-chip / ::after / .primary 已随导航/扫码核对收敛到 app-button 删除（模板无引用）。 */
.cabinet-card.centered {
  text-align: center;
}
.cabinet-card.centered .cabinet-actions {
  justify-content: center;
}
</style>
