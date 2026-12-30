<template>
  <view class="page">
    <app-nav-bar title="意见反馈" home-url="/pages/home/home" />
    <view class="page-body">
      <!-- 商户发起上报入口：此前商户端只有客服热线（未配置时整组不渲染），
           问题/建议无处提交，更看不到运营回复。复用通用反馈链，运营后台同一队列。 -->
      <view v-if="canFeedback" class="card">
        <text class="section">提交反馈</text>
        <view class="type-row">
          <text
            v-for="t in TYPES"
            :key="t.key"
            role="button"
            class="type-chip"
            :class="{ active: formType === t.key }"
            @click="formType = t.key"
            >{{ t.label }}</text
          >
        </view>
        <textarea
          class="textarea"
          maxlength="2000"
          placeholder="请描述问题或建议（柜机故障请走「维修申请」，争议订单请走「争议处理」）"
          :value="formContent"
          @input="formContent = eventInput($event)"
        />
        <input
          class="input"
          maxlength="128"
          placeholder="联系方式（选填，便于运营回访）"
          :value="formContact"
          @input="formContact = eventInput($event)"
        />
        <app-button :loading="submitting" label="提交反馈" @click="onSubmit" />
      </view>
      <view v-else class="card">
        <text class="section">提交反馈</text>
        <text class="no-perm">当前账号无反馈提交权限，可在下方查看已有反馈与运营回复</text>
      </view>

      <text class="section list-title">我的反馈</text>
      <list-skeleton v-if="loading && !list.length" :rows="3" label="反馈" />
      <error-state v-else-if="error && !list.length" :title="error" @retry="load" />
      <empty-state
        v-else-if="!list.length"
        icon="/static/menu/notice.png"
        title="暂无反馈记录"
        hint="提交后运营回复会出现在这里"
      />
      <view v-else class="list">
        <view v-if="error" class="refresh-banner">
          <text>刷新失败，当前显示的是上次数据</text>
          <text role="button" class="refresh-retry" @click="load">重试</text>
        </view>
        <text
          v-if="locateFeedbackId && !list.some((i) => String(i.feedbackId) === locateFeedbackId)"
          class="no-perm"
          >未在我的反馈中找到通知对应的该条记录</text
        >
        <view
          v-for="item in list"
          :key="item.feedbackId"
          class="card"
          :class="{ located: !!locateFeedbackId && String(item.feedbackId) === locateFeedbackId }"
        >
          <view class="head">
            <text class="tag">{{ typeLabel(item.feedbackType) }}</text>
            <text class="status" :class="statusClass(item.status)">{{
              statusLabel(item.status)
            }}</text>
            <text class="time">{{ formatDateTimeShort(item.createdAt || '') }}</text>
          </view>
          <text class="content">{{ item.content }}</text>
          <view v-if="replyBodies(item).length" class="reply-box">
            <text class="reply-title">运营回复</text>
            <text v-for="(body, i) in replyBodies(item)" :key="i" class="reply-body">
              {{ body }}
            </text>
          </view>
          <view v-if="item.status === 'PENDING' && canFeedback" class="actions">
            <app-button
              variant="ghost"
              :block="false"
              compact
              :loading="actingId === item.feedbackId"
              label="撤回反馈"
              @click="onWithdraw(item)"
            />
          </view>
          <view v-else-if="canRate(item) && canFeedback" class="rate-row">
            <text class="rate-label">处理满意度</text>
            <text
              v-for="n in 5"
              :key="n"
              role="button"
              class="rate-star"
              :class="{ active: (ratingDraft[item.feedbackId] || 0) >= n }"
              :aria-label="`${n} 分`"
              @click="ratingDraft[item.feedbackId] = n"
              >★</text
            >
            <app-button
              :block="false"
              compact
              :loading="actingId === item.feedbackId"
              label="提交评价"
              @click="onRate(item)"
            />
          </view>
          <text v-else-if="item.satisfactionRating" class="rated">
            已评价 {{ item.satisfactionRating }} 分{{
              item.satisfactionComment ? ` · ${item.satisfactionComment}` : ''
            }}
          </text>
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { useMerchantMe } from '@/composables/useMerchantMe';
import { onLoad, onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { isRetriableMpTransportError } from '@aicabinet/shared-uni/request';
import { formatDateTimeShort } from '@aicabinet/shared-uni/format';
import {
  hasPerm,
  merchantApi,
  isMerchantLoggedIn,
  type MerchantFeedbackRow
} from '@/utils/merchant-api';
import { showError, showSuccess, showLongError, showConfirm } from '@/utils/notify';

const TYPES = [
  { key: 'BUG', label: '故障问题' },
  { key: 'COMPLAINT', label: '投诉' },
  { key: 'SUGGESTION', label: '建议' },
  { key: 'PRAISE', label: '表扬' }
] as const;

// 写操作权限（复用既有门户码，与消息中心入口同口径）：提交/撤回/评价同门；
// me 未就绪时 hasPerm 恒 false，fail-closed，只读列表不受影响。
const { me } = useMerchantMe();
const canFeedback = computed(() => hasPerm(me.value, 'merchant:portal:access'));
const formType = ref<string>('BUG');
const formContent = ref('');
const formContact = ref('');
const submitting = ref(false);
// 中危 44：幂等键绑定已尝试内容指纹——同内容重试复用，改内容是新意图换键；
// 上一条结果未知时改内容换键前先明示（旧的可能已提交），不得静默复用旧键
// 让新内容被服务端当同一意图回放/冲突。
let idempotencyKey = newIdempotencyKey();
let attemptedFingerprint = '';
let attemptedUnknown = false;
const locateFeedbackId = ref('');
onLoad((opts) => {
  locateFeedbackId.value = String(opts?.feedbackId || '').trim();
});

const loading = ref(true);
const error = ref('');
const list = ref<MerchantFeedbackRow[]>([]);
const actingId = ref<number | null>(null);
const ratingDraft = reactive<Record<number, number>>({});

function newIdempotencyKey() {
  return `merchant-feedback-${Date.now()}-${Math.random().toString(36).slice(2, 10)}`;
}

function eventInput(e: unknown) {
  const ev = e as { detail?: { value?: unknown }; target?: { value?: unknown } };
  return String(ev?.detail?.value ?? ev?.target?.value ?? '');
}

function typeLabel(type?: string | null) {
  return TYPES.find((t) => t.key === String(type || '').toUpperCase())?.label || '反馈';
}

function statusLabel(status?: string | null) {
  const s = String(status || '').toUpperCase();
  if (s === 'PENDING') return '待处理';
  if (s === 'HANDLED' || s === 'REPLIED') return '已回复';
  if (s === 'CLOSED') return '已关闭';
  if (s === 'WITHDRAWN') return '已撤回';
  return '未知状态';
}

function statusClass(status?: string | null) {
  const s = String(status || '').toUpperCase();
  if (s === 'PENDING') return 'pending';
  if (s === 'HANDLED' || s === 'REPLIED') return 'done';
  return 'muted';
}

/** 追加式回复全串优先，messages 为空时回落最新一条 reply。 */
function replyBodies(item: MerchantFeedbackRow): string[] {
  const bodies = (item.messages || []).map((m) => String(m.body || '').trim()).filter(Boolean);
  if (bodies.length) return bodies;
  return item.reply ? [item.reply] : [];
}

function canRate(item: MerchantFeedbackRow) {
  const s = String(item.status || '').toUpperCase();
  return (s === 'HANDLED' || s === 'REPLIED') && !item.satisfactionRating;
}

let loadSeq = 0;
async function load() {
  const seq = ++loadSeq;
  if (!list.value.length) loading.value = true;
  error.value = '';
  try {
    const rows = await merchantApi.myFeedback();
    if (seq !== loadSeq) return;
    list.value = rows || [];
  } catch (e) {
    if (seq !== loadSeq || !isMerchantLoggedIn()) return;
    error.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

async function onSubmit() {
  if (submitting.value) return;
  if (!hasPerm(me.value, 'merchant:portal:access')) {
    showError('当前账号无反馈提交权限，请联系管理员');
    return;
  }
  const content = formContent.value.trim();
  if (!content) {
    showError('请填写反馈内容');
    return;
  }
  const fingerprint = JSON.stringify({
    feedbackType: formType.value,
    content,
    contactInfo: formContact.value.trim()
  });
  submitting.value = true;
  try {
    if (attemptedFingerprint && attemptedFingerprint !== fingerprint) {
      if (attemptedUnknown) {
        const confirmed = await showConfirm({
          title: '上一条反馈结果未确认',
          content: '上一条可能已提交。内容已修改，本次将作为一条新反馈提交，确认继续？',
          confirmText: '作为新反馈提交'
        });
        if (!confirmed) return;
      }
      idempotencyKey = newIdempotencyKey();
      attemptedUnknown = false;
    }
    attemptedFingerprint = fingerprint;
    await merchantApi.submitFeedback({
      feedbackType: formType.value,
      content,
      contactInfo: formContact.value.trim() || undefined,
      idempotencyKey
    });
    idempotencyKey = newIdempotencyKey();
    attemptedFingerprint = '';
    attemptedUnknown = false;
    formContent.value = '';
    formContact.value = '';
    showSuccess('反馈已提交，运营回复后可在下方查看');
    await load();
  } catch (e) {
    attemptedUnknown = isRetriableMpTransportError(e);
    showLongError(e, attemptedUnknown ? '提交结果未确认，请勿改内容重复提交' : '提交失败');
    if (attemptedUnknown) await load();
  } finally {
    submitting.value = false;
  }
}

async function onWithdraw(item: MerchantFeedbackRow) {
  if (actingId.value != null) return;
  if (!hasPerm(me.value, 'merchant:portal:access')) {
    showError('当前账号无反馈撤回权限，请联系管理员');
    return;
  }
  // 中危 48：确认前同步占位，确认期间连点不得叠开
  actingId.value = item.feedbackId;
  try {
    const confirmed = await showConfirm({
      title: '撤回该反馈？',
      content: '撤回后运营将不再处理这条反馈。',
      confirmText: '确认撤回'
    });
    if (!confirmed) return;
    await merchantApi.withdrawFeedback(item.feedbackId);
    showSuccess('反馈已撤回');
    await load();
  } catch (e) {
    showLongError(e, '撤回失败');
  } finally {
    actingId.value = null;
  }
}

async function onRate(item: MerchantFeedbackRow) {
  if (actingId.value != null) return;
  if (!hasPerm(me.value, 'merchant:portal:access')) {
    showError('当前账号无反馈评价权限，请联系管理员');
    return;
  }
  const rating = ratingDraft[item.feedbackId] || 0;
  if (!rating) {
    showError('请先选择满意度星级');
    return;
  }
  actingId.value = item.feedbackId;
  try {
    await merchantApi.rateFeedback(item.feedbackId, rating);
    showSuccess('评价已提交');
    await load();
  } catch (e) {
    showLongError(e, '评价失败');
  } finally {
    actingId.value = null;
  }
}

onShow(() => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  void load();
});

onPullDownRefresh(async () => {
  try {
    await load();
  } finally {
    uni.stopPullDownRefresh();
  }
});
</script>

<style scoped>
.page {
  min-height: 100vh;
  box-sizing: border-box;
}
.page-body {
  padding: var(--gap-sm) var(--gap-md) calc(var(--gap-md) + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.card {
  background: var(--card-bg);
  border-radius: var(--radius-card);
  padding: var(--gap-md);
  margin-bottom: var(--gap-sm);
  box-sizing: border-box;
}
.card.located {
  outline: 2rpx solid var(--color-primary);
}
.section {
  display: block;
  font-size: var(--font-size-xl);
  font-weight: 650;
  color: var(--brand-deep);
  margin-bottom: var(--gap-sm);
}
.list-title {
  margin-top: var(--gap-md);
}
.type-row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--gap-xs);
  margin-bottom: var(--gap-sm);
}
.type-chip {
  padding: var(--spacing-sm) var(--gap-md);
  border-radius: var(--radius-pill);
  border: 1rpx solid var(--color-border);
  font-size: var(--font-size-body);
  color: var(--text-muted);
  /* 触控热区两轴 ≥88rpx（touch-target 门禁） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: center;
}
.no-perm {
  display: block;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  line-height: 1.6;
}
.type-chip.active {
  color: var(--white);
  background: var(--brand);
  border-color: var(--brand);
}
.textarea {
  display: block;
  width: 100%;
  min-height: 200rpx;
  box-sizing: border-box;
  background: var(--color-border-subtle);
  border: 1rpx solid var(--color-border);
  border-radius: var(--radius-control);
  padding: var(--gap-sm) var(--gap-md);
  margin-bottom: var(--gap-sm);
  font-size: var(--font-size-md);
  color: var(--text-primary);
}
.input {
  display: block;
  width: 100%;
  height: 88rpx;
  min-height: 88rpx;
  line-height: 88rpx;
  box-sizing: border-box;
  background: var(--color-border-subtle);
  border: 1rpx solid var(--color-border);
  border-radius: var(--radius-control);
  padding: 0 var(--gap-md);
  margin-bottom: var(--gap-sm);
  font-size: var(--font-size-md);
  color: var(--text-primary);
}
.head {
  display: flex;
  align-items: center;
  gap: var(--spacing-sm);
  margin-bottom: var(--spacing-sm);
}
.tag {
  font-size: var(--font-size-sm);
  padding: var(--gap-xs) var(--spacing-sm);
  border-radius: var(--radius-pill);
  background: var(--color-border-subtle);
  color: var(--text-muted);
}
.status {
  font-size: var(--font-size-sm);
  font-weight: 600;
}
.status.pending {
  color: var(--warning);
}
.status.done {
  color: var(--brand);
}
.status.muted {
  color: var(--text-subtle);
}
.time {
  margin-left: auto;
  color: var(--text-subtle);
  font-size: var(--font-size-sm);
}
.content {
  display: block;
  font-size: var(--font-size-body);
  color: var(--text-primary);
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-all;
}
.reply-box {
  margin-top: var(--gap-sm);
  padding: var(--gap-sm) var(--gap-md);
  border-radius: var(--radius-control);
  background: var(--color-border-subtle);
}
.reply-title {
  display: block;
  font-size: var(--font-size-caption);
  font-weight: 600;
  color: var(--brand);
  margin-bottom: var(--gap-xs);
}
.reply-body {
  display: block;
  font-size: var(--font-size-body);
  color: var(--text-primary);
  line-height: 1.55;
  white-space: pre-wrap;
  word-break: break-all;
}
.actions {
  margin-top: var(--gap-sm);
  display: flex;
  justify-content: flex-end;
}
.rate-row {
  margin-top: var(--gap-sm);
  display: flex;
  align-items: center;
  gap: var(--gap-xs);
}
.rate-label {
  font-size: var(--font-size-body);
  color: var(--text-muted);
  margin-right: var(--gap-xs);
}
.rate-star {
  font-size: 44rpx;
  line-height: 1;
  color: var(--color-border);
  min-width: 88rpx;
  min-height: 88rpx;
  display: flex;
  align-items: center;
  justify-content: center;
}
.rate-star.active {
  color: var(--warning);
}
.rated {
  display: block;
  margin-top: var(--gap-sm);
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}
.refresh-banner {
  margin: var(--gap-xs) 0;
  padding: var(--spacing-sm) var(--gap-sm);
  border-radius: var(--radius-tag);
  background: var(--warning-soft);
  color: var(--color-warning);
  font-size: 24rpx;
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.refresh-retry {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  font-weight: 600;
  /* 触控热区两轴 ≥88rpx（touch-target 门禁） */
  min-width: 88rpx;
  min-height: 88rpx;
  text-align: right;
  box-sizing: border-box;
}
</style>
