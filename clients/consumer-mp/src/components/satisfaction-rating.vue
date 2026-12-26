<template>
  <view class="rating-box">
    <text class="rating-title">服务满意度评价</text>
    <view v-if="submittedRating" class="rating-readonly">
      <view class="rating-stars" role="text" :aria-label="`已评价 ${submittedRating} 星`">
        <text
          v-for="n in 5"
          :key="n"
          class="rating-star rating-star--readonly"
          :class="{ on: n <= submittedRating }"
          >{{ n <= submittedRating ? '★' : '☆' }}</text
        >
      </view>
      <text v-if="submittedComment" class="rating-comment">{{ submittedComment }}</text>
      <text class="rating-done">已评价，感谢你的反馈</text>
    </view>
    <view v-else>
      <text class="rating-sub">这次处理让你满意吗？评价一次后不可修改</text>
      <view class="rating-stars">
        <view
          v-for="n in 5"
          :key="n"
          role="button"
          class="rating-star"
          :class="{ on: n <= selected }"
          :aria-label="`${n} 星${n === selected ? '，已选' : ''}`"
          @click="selected = n"
          >{{ n <= selected ? '★' : '☆' }}</view
        >
      </view>
      <textarea
        class="rating-input"
        :value="comment"
        maxlength="200"
        placeholder="评语（选填）"
        aria-label="评价评语"
        @input="onCommentInput"
      />
      <text class="rating-counter">{{ comment.length }}/200</text>
      <app-button
        :loading="submitting"
        :disabled="submitting || !selected"
        :label="submitting ? '提交中…' : '提交评价'"
        @click="onSubmit"
      />
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';

const props = withDefaults(
  defineProps<{
    /** 已提交星级（1-5）；0/未传 = 未评价，可填写 */
    submittedRating?: number;
    submittedComment?: string;
    submitting?: boolean;
  }>(),
  { submittedRating: 0, submittedComment: '', submitting: false }
);

interface RatingSubmitPayload {
  rating: number;
  comment: string;
}

const emit = defineEmits<{
  submit: [payload: RatingSubmitPayload];
}>();

const selected = ref(0);
const comment = ref('');

// 父页刷新后若后端已带回评价，切只读展示（props 变化即生效，无需本地状态同步）。
watch(
  () => props.submittedRating,
  (v) => {
    if (v) selected.value = v;
  }
);

function onCommentInput(e: unknown) {
  const detail = (e as { detail?: { value?: string } } | null)?.detail;
  comment.value = detail?.value ?? '';
}

function onSubmit() {
  if (!selected.value || props.submitting) return;
  emit('submit', { rating: selected.value, comment: comment.value.trim() });
}
</script>

<style scoped>
.rating-box {
  /* 分隔线由宿主卡片决定（争议详情独立成卡、反馈列表内嵌），组件本身不画线 */
  width: 100%;
  box-sizing: border-box;
}
.rating-title {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 700;
  color: var(--text-primary);
  margin-bottom: var(--gap-xs);
}
.rating-sub {
  display: block;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  margin-bottom: var(--gap-xs);
}
.rating-stars {
  display: flex;
  align-items: center;
}
.rating-star {
  min-width: 88rpx;
  min-height: 88rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: 52rpx;
  line-height: 1;
  color: var(--text-subtle);
}
.rating-star.on {
  color: var(--warning);
}
.rating-star--readonly {
  min-width: 56rpx;
  min-height: 64rpx;
  font-size: 44rpx;
}
.rating-input {
  width: 100%;
  min-height: 120rpx;
  background: var(--page-bg);
  border-radius: var(--radius-control);
  padding: 20rpx var(--page-gutter);
  font-size: var(--font-size-md);
  box-sizing: border-box;
}
.rating-counter {
  display: block;
  text-align: right;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  margin: var(--gap-xs) 0 12rpx;
}
.rating-comment {
  display: block;
  font-size: var(--font-size-body);
  color: var(--text-muted);
  line-height: 1.55;
  margin-top: var(--gap-xs);
}
.rating-done {
  display: block;
  font-size: var(--font-size-sm);
  color: var(--brand);
  margin-top: var(--gap-xs);
}
</style>
