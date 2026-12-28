<template>
  <view
    v-if="visible"
    class="video-consent-mask"
    role="dialog"
    aria-modal="true"
    aria-label="开门录像告知"
    data-testid="video-consent-dialog"
    @touchmove.stop.prevent
  >
    <view class="video-consent-card" @click.stop>
      <text class="video-consent-title">开门录像告知</text>
      <text class="video-consent-body">
        为核对取货商品与处理订单争议，柜机将在您开门购物期间录像。录像仅用于订单核验与争议处理，保存
        90 天后自动删除（争议未结案的，结案后再保留 90 天）。不同意将无法开门购物。
      </text>
      <view
        class="video-consent-check"
        role="checkbox"
        :aria-checked="checked"
        data-testid="video-consent-checkbox"
        @click="checked = !checked"
      >
        <text class="video-consent-box" :class="{ on: checked }">{{ checked ? '✓' : '' }}</text>
        <text class="video-consent-check-label">我已阅读并同意上述录像告知</text>
      </view>
      <view class="video-consent-actions">
        <button
          type="button"
          class="video-consent-btn secondary"
          data-testid="video-consent-decline"
          @click="onDecline"
        >
          暂不开门
        </button>
        <button
          type="button"
          class="video-consent-btn primary"
          :class="{ disabled: !checked }"
          :disabled="!checked"
          data-testid="video-consent-accept"
          @click="onAccept"
        >
          同意并开门
        </button>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';

/**
 * V611 首次开门录像单独同意弹窗：必须主动勾选后才能点「同意并开门」
 * （默认不勾选、按钮禁用态），与隐私政策总同意分开举证。
 * 每次打开重置勾选，避免上次残留状态冒充本次同意。
 */
const props = defineProps<{ visible: boolean }>();
const emit = defineEmits<{ accepted: []; declined: [] }>();

const checked = ref(false);
const submitted = ref(false);
watch(
  () => props.visible,
  (visible) => {
    if (visible) {
      checked.value = false;
      submitted.value = false;
    }
  }
);

function onAccept() {
  if (!checked.value || submitted.value) return;
  submitted.value = true;
  emit('accepted');
}

function onDecline() {
  if (submitted.value) return;
  submitted.value = true;
  emit('declined');
}
</script>

<style scoped>
.video-consent-mask {
  position: fixed;
  inset: 0;
  z-index: var(--z-modal);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 48rpx;
  background: var(--mask-bg);
  box-sizing: border-box;
}
.video-consent-card {
  width: 100%;
  max-width: 640rpx;
  min-height: 88rpx;
  padding: 40rpx var(--gap-lg) 28rpx;
  border-radius: var(--radius-card);
  background: var(--card-bg);
  box-shadow: var(--shadow-card);
  box-sizing: border-box;
}
.video-consent-title {
  display: block;
  font-size: var(--font-size-xl);
  font-weight: 700;
  color: var(--text-primary);
}
.video-consent-body {
  display: block;
  margin-top: var(--gap-sm);
  font-size: var(--font-size-body);
  line-height: 1.55;
  color: var(--text-muted);
}
.video-consent-check {
  display: flex;
  align-items: center;
  min-width: 88rpx;
  gap: var(--gap-sm);
  margin-top: 28rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.video-consent-box {
  width: 40rpx;
  height: 40rpx;
  min-width: 40rpx;
  line-height: 40rpx;
  text-align: center;
  border: 2rpx solid var(--text-muted);
  border-radius: 8rpx;
  color: var(--color-white);
  font-size: 28rpx;
  box-sizing: border-box;
}
.video-consent-box.on {
  background: var(--brand);
  border-color: var(--brand);
}
.video-consent-check-label {
  font-size: var(--font-size-body);
  color: var(--text-primary);
}
.video-consent-actions {
  display: flex;
  gap: var(--gap-sm);
  margin-top: var(--gap-lg);
}
.video-consent-btn {
  position: relative;
  min-width: 88rpx;
  flex: 1;
  height: 80rpx;
  line-height: 80rpx;
  border-radius: var(--radius-control);
  font-size: var(--font-size-md);
  border: none;
  padding: 0;
}
.video-consent-btn::after {
  content: '';
  position: absolute;
  inset: -4rpx 0;
}
.video-consent-btn.secondary {
  background: var(--page-bg);
  color: var(--text-muted);
}
.video-consent-btn.primary {
  background: var(--brand);
  color: var(--color-white);
  font-weight: 600;
}
.video-consent-btn.primary.disabled {
  opacity: 0.45;
}
</style>
