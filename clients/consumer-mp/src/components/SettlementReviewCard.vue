<template>
  <!--
    首页上帝文件增量拆分：结算复核卡（从 pages/index/index.vue 逐字搬移）。
    纯展示：文案由父级 consumerDisputeReviewCopy 单源派生后经 copy 传入
    （金额已在该派生函数内用 fmtMoney 格式化，本组件不碰金额）；
    显隐条件（reviewSessionId && !sessionActive）与三个动作的编排仍归首页。
  -->
  <view class="settlement-review-card" :class="'tone-' + copy.tone">
    <view class="review-icon" :class="'tone-' + copy.tone">{{ copy.icon }}</view>
    <view class="review-copy">
      <text class="review-title">{{ copy.title }}</text>
      <text class="review-detail">{{ copy.detail }}</text>
      <view class="review-actions">
        <text role="button" class="review-link primary" @click="$emit('detail')">查看详情</text>
        <text role="button" class="review-link" @click="$emit('orders')">我的订单</text>
        <text role="button" class="review-link subtle" @click="$emit('dismiss')">知道了</text>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import type { ConsumerDisputeReviewCopy } from '@/utils/dispute-copy';

defineProps<{
  copy: ConsumerDisputeReviewCopy;
}>();

defineEmits<{
  detail: [];
  orders: [];
  dismiss: [];
}>();
</script>

<script lang="ts">
export default {
  name: 'SettlementReviewCard',
  options: { virtualHost: true, styleIsolation: 'apply-shared' }
};
</script>

<style scoped>
.settlement-review-card {
  display: flex;
  gap: 18rpx;
  margin: 14rpx 20rpx 0;
  padding: 22rpx;
  border: 1rpx solid var(--border-color);
  border-radius: var(--radius-card);
  background: linear-gradient(135deg, var(--warning-soft), var(--warning-soft));
  box-shadow: 0 9rpx 26rpx var(--shadow-card);
}
.settlement-review-card.tone-success {
  border-color: var(--brand-mist);
  background: linear-gradient(135deg, var(--brand-soft), var(--brand-soft));
}
.settlement-review-card.tone-wait {
  border-color: var(--border-color);
  background: linear-gradient(135deg, var(--warning-soft), var(--warning-soft));
}
.settlement-review-card.tone-warn {
  border-color: var(--border-color);
  background: linear-gradient(135deg, var(--danger-soft), var(--danger-soft));
}
.review-icon {
  display: flex;
  flex: 0 0 42rpx;
  height: 42rpx;
  align-items: center;
  justify-content: center;
  border-radius: 50%;
  color: var(--white);
  background: var(--accent-orange);
  font-weight: 800;
  font-size: var(--font-size-caption);
}
.review-icon.tone-wait {
  background: var(--brand);
}
.review-icon.tone-success {
  background: var(--brand);
}
.review-icon.tone-warn {
  background: var(--color-danger);
}
.review-copy {
  min-width: 0;
  flex: 1;
}
.review-title,
.review-detail {
  display: block;
}
.review-title {
  color: var(--accent-orange);
  font-size: var(--font-size-body);
  font-weight: 750;
}
.review-detail {
  margin-top: 7rpx;
  color: var(--accent-orange);
  font-size: var(--font-size-sm);
  line-height: 1.55;
}
.review-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 12rpx 28rpx;
  margin-top: 15rpx;
}
.review-link {
  color: var(--accent-orange);
  font-size: var(--font-size-caption);
  font-weight: 600;
  line-height: 1.3;
  /* 2026-12-14 热区可证：视觉不变，基础尺寸 + ::after(36/24) 合计 ≥88rpx */
  min-width: 64rpx;
  min-height: 52rpx;
  box-sizing: border-box;
  /* 热区扩展：视觉不变，触控 ≥88rpx（横向外扩 12rpx < 行间 gap 一半，不压相邻链接） */
  position: relative;
}
.review-link::after {
  content: '';
  position: absolute;
  inset: -18rpx -12rpx;
}
.review-link.primary {
  color: var(--brand);
}
.review-link.subtle {
  color: var(--text-subtle);
}
</style>
