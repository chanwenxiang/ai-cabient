<template>
  <div
    v-if="title || $slots.title || description || $slots.default"
    class="inline-notice"
    :class="`inline-notice--${type}`"
    role="alert"
  >
    <div v-if="title || $slots.title" class="inline-notice__title">
      <span v-if="showIcon" class="inline-notice__icon" aria-hidden="true">!</span>
      <slot name="title">{{ title }}</slot>
    </div>
    <div v-if="description" class="inline-notice__desc">{{ description }}</div>
    <div v-if="$slots.default" class="inline-notice__actions"><slot /></div>
  </div>
</template>

<script setup lang="ts">
withDefaults(
  defineProps<{
    type?: 'info' | 'success' | 'warning' | 'error';
    title?: string;
    description?: string;
    closable?: boolean;
    showIcon?: boolean;
  }>(),
  { type: 'info', title: '', description: '', closable: false, showIcon: false }
);
</script>

<style scoped>
.inline-notice {
  margin-bottom: var(--space-2);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--el-color-info-light-7);
  border-radius: var(--admin-radius);
  background: var(--el-color-info-light-9);
  color: var(--el-color-info);
  font-size: var(--el-font-size-base);
  line-height: 1.5;
}
.inline-notice--warning {
  border-color: var(--el-color-warning-light-7);
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning);
}
.inline-notice--error {
  border-color: var(--el-color-danger-light-7);
  background: var(--el-color-danger-light-9);
  color: var(--el-color-danger);
}
.inline-notice--success {
  border-color: var(--el-color-success-light-7);
  background: var(--el-color-success-light-9);
  color: var(--el-color-success);
}
.inline-notice__title {
  font-weight: 600;
}
.inline-notice__icon {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  margin-right: var(--space-1);
  border-radius: 50%;
  background: currentColor;
  color: var(--el-bg-color);
  font-size: 12px;
  font-weight: 700;
}
.inline-notice__desc {
  margin-top: var(--space-1);
}
.inline-notice__actions {
  margin-top: var(--space-1);
}
</style>
