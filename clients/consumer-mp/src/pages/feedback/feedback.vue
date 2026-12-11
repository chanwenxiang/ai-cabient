<template>
  <view class="page">
    <app-nav-bar title="意见反馈" />
    <view class="page-body">
      <view class="tabs">
        <text
          role="button"
          class="tab"
          :class="{ active: tab === 'submit' }"
          @click="tab = 'submit'"
          >提交反馈</text
        >
        <text role="button" class="tab" :class="{ active: tab === 'mine' }" @click="onMineTab"
          >我的反馈</text
        >
      </view>

      <view v-if="tab === 'submit'">
        <view class="hero">
          <text class="hero-title">意见反馈</text>
          <text class="hero-sub">投诉、建议或表扬，我们都会认真查看</text>
        </view>

        <view class="card">
          <text class="field-label">反馈类型</text>
          <view class="issue-grid">
            <view
              v-for="item in typeOptions"
              role="button"
              :key="item.value"
              class="issue-chip"
              :class="{ active: feedbackType === item.value }"
              @click="feedbackType = item.value"
            >
              {{ item.label }}
            </view>
          </view>

          <text class="field-label">内容</text>
          <textarea
            class="textarea"
            :value="content"
            maxlength="500"
            placeholder="请描述你的问题或建议"
            @input="content = eventInputValue($event)"
          />
          <text class="counter">{{ content.length }}/500</text>

          <text class="field-label">联系方式（选填）</text>
          <input
            class="input"
            :value="contactInfo"
            :placeholder="contactPlaceholder"
            @input="contactInfo = eventInputValue($event)"
          />

          <text class="field-label">柜机编号（选填）</text>
          <input
            class="input"
            :value="deviceId"
            placeholder="请输入柜机编号（选填）"
            type="text"
            @input="deviceId = eventInputValue($event)"
          />

          <app-button
            :loading="submitting"
            :disabled="submitting"
            :label="submitting ? '提交中…' : '提交反馈'"
            @click="onSubmit"
          />
          <text v-if="err" class="err">{{ err }}</text>
        </view>
      </view>

      <view v-else>
        <view v-if="historyLoading" class="state">{{ UI_COPY.loading }}</view>
        <view v-else-if="historyError" class="state">
          <text class="err">{{ historyError }}</text>
          <app-button variant="ghost" label="重试" @click="loadHistory" />
        </view>
        <empty-state
          v-else-if="!history.length"
          icon="/static/menu/feedback.png"
          title="暂无反馈记录"
          hint="提交后可在这里查看处理进度与回复"
        />
        <view v-else class="history-list">
          <view v-for="item in history" :key="item.feedbackId" class="card history-card">
            <view class="history-head">
              <text class="history-type">{{ typeLabel(item.feedbackType) }}</text>
              <text class="history-status" :class="statusClass(item.status)">{{
                statusLabel(item.status)
              }}</text>
            </view>
            <text class="history-content">{{ item.content }}</text>
            <text v-if="item.deviceId" class="history-device">柜机 {{ item.deviceId }}</text>
            <text class="history-time">{{ formatTime(item.createdAt) }}</text>
            <view v-if="item.reply" class="reply-box">
              <text class="reply-label">运营回复</text>
              <text class="reply-body">{{ item.reply }}</text>
              <text v-if="item.handledAt" class="reply-time">{{ formatTime(item.handledAt) }}</text>
            </view>
          </view>
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onLoad, onShow } from '@dcloudio/uni-app';
import { showSuccess } from '@/utils/notify';
import { ref } from 'vue';
import { dictOptions, displayLabel } from '@aicabinet/shared-dict';
import { consumerApi, ensureConsumerAuth } from '@/utils/consumer-api';
import { eventInputValue, readDomFieldValue, readDomTextarea } from '@/utils/form-bind';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import type { UserFeedbackDto } from '@aicabinet/shared-types';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';

const tab = ref<'submit' | 'mine'>('submit');
const feedbackType = ref('SUGGESTION');
const content = ref('');
const contactInfo = ref('');
const deviceId = ref('');
const submitting = ref(false);
const err = ref('');
const historyLoading = ref(false);
const historyError = ref('');
const history = ref<UserFeedbackDto[]>([]);

const typeOptions = dictOptions('feedback_type');
let isMpAlipay = false;
// #ifdef MP-ALIPAY
isMpAlipay = true;
// #endif
const contactPlaceholder = isMpAlipay ? '手机号或支付宝账号，方便回访' : '手机号或微信，方便回访';

onLoad((opts) => {
  const fromQuery = (opts?.deviceId as string) || '';
  const fromStorage = uni.getStorageSync('last_device_id') || '';
  deviceId.value = fromQuery || fromStorage || '';
  if (String(opts?.tab || '') === 'mine') {
    tab.value = 'mine';
  }
});

onShow(() => {
  if (tab.value === 'mine') void loadHistory();
});

function typeLabel(t?: string) {
  return displayLabel('feedback_type', t, '反馈');
}

function statusLabel(s?: string) {
  // MA-146：兜底不能写「处理中」——未知/空状态会被洗成看似正常的进度
  return displayLabel('feedback_status', s, '—');
}

function statusClass(s?: string) {
  if (s === 'PENDING') return 'pending';
  if (s === 'HANDLED' || s === 'REPLIED') return 'ok';
  if (s === 'CLOSED') return 'muted';
  return 'muted';
}

function formatTime(t?: string) {
  return formatDateTimeMinute(t, '');
}

async function onMineTab() {
  tab.value = 'mine';
  await loadHistory();
}

/**
 * 2026-12-10 §18 观察 / §19 修复：`onMineTab` / `onShow` / 提交后三处都会触发本函数，
 * 快速切页时旧响应可覆盖新列表、旧请求的 `finally` 还会提前关掉新请求的 `historyLoading`
 * （与 §9 第 4 项、§10 第 5 项同族）。补代际守卫：迟到的旧响应整拍丢弃，loading 只由最新一代收口。
 */
let historySeq = 0;

async function loadHistory() {
  const seq = ++historySeq;
  historyLoading.value = true;
  historyError.value = '';
  try {
    if (!(await ensureConsumerAuth())) {
      if (seq === historySeq) {
        uni.navigateTo({
          url:
            '/pages/login/login?redirect=' + encodeURIComponent('/pages/feedback/feedback?tab=mine')
        });
      }
      return;
    }
    const list = (await consumerApi.listMyFeedback()) || [];
    if (seq !== historySeq) return;
    history.value = list;
  } catch (e) {
    if (seq !== historySeq) return;
    history.value = [];
    historyError.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    if (seq === historySeq) historyLoading.value = false;
  }
}

async function onSubmit() {
  let text = content.value.trim();
  if (!text) text = readDomTextarea();
  if (text.length < 4) {
    err.value = '请至少填写 4 个字';
    return;
  }
  if (submitting.value) return;
  // 防重必须在 ensureConsumerAuth 之前置位：未登录时它是完整网络握手（wx.login + code2session），
  // 窗口内双击会让两次调用都通过检查并发双提交（成因见 2026-10-23 第三轮审计 H1）
  submitting.value = true;
  if (!(await ensureConsumerAuth())) {
    submitting.value = false;
    uni.navigateTo({
      url: '/pages/login/login?redirect=' + encodeURIComponent('/pages/feedback/feedback')
    });
    return;
  }
  err.value = '';
  try {
    let contact = contactInfo.value.trim();
    let device = deviceId.value.trim().toUpperCase();
    if (!contact) contact = readDomFieldValue('input');
    await consumerApi.submitFeedback({
      feedbackType: feedbackType.value,
      content: text,
      contactInfo: contact || undefined,
      deviceId: device || undefined
    });
    showSuccess('已提交');
    content.value = '';
    tab.value = 'mine';
    await loadHistory();
  } catch (e) {
    err.value = e instanceof Error ? e.message : '提交失败';
  } finally {
    submitting.value = false;
  }
}
</script>

<style scoped>
.page {
  min-height: 100%;
  background: var(--card-bg);
  padding: 0;
  box-sizing: border-box;
}
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.tabs {
  display: flex;
  gap: 12rpx;
  margin-bottom: var(--gap-sm);
}
.tab {
  padding: 12rpx 28rpx;
  border-radius: var(--radius-pill);
  background: var(--card-bg);
  color: var(--text-muted);
  font-size: var(--font-size-body);
}
.tab.active {
  background: var(--brand);
  color: var(--white);
  font-weight: 650;
}
.hero {
  padding: var(--gap-xs) var(--gap-xs) var(--gap-md);
}
.hero-title {
  font-size: var(--font-size-h2);
  font-weight: 700;
  color: var(--color-text-primary);
  display: block;
}
.hero-sub {
  font-size: var(--font-size-body);
  color: var(--text-subtle);
  margin-top: var(--gap-xs);
  display: block;
}
.card {
  background: var(--card-bg);
  border-radius: var(--radius-card);
  padding: var(--gap-lg);
  margin: 0 0 var(--gap-sm);
  width: 100%;
  max-width: 100%;
  box-sizing: border-box;
}
.field-label {
  font-size: var(--font-size-body);
  color: var(--text-muted);
  display: block;
  margin-bottom: 12rpx;
  margin-top: var(--gap-xs);
}
.input {
  background: var(--page-bg);
  border-radius: var(--radius-control);
  padding: 22rpx var(--page-gutter);
  font-size: var(--font-size-lg);
  margin-bottom: var(--gap-sm);
}
.issue-grid {
  display: flex;
  flex-wrap: wrap;
  gap: 12rpx;
  margin-bottom: 20rpx;
}
.issue-chip {
  padding: 14rpx var(--page-gutter);
  border-radius: var(--radius-card);
  background: var(--page-bg);
  font-size: var(--font-size-body);
  color: var(--text-muted);
}
.issue-chip.active {
  background: var(--brand-soft);
  color: var(--brand);
  font-weight: 600;
}
.textarea {
  width: 100%;
  min-height: 180rpx;
  background: var(--page-bg);
  border-radius: var(--radius-control);
  padding: 20rpx var(--page-gutter);
  font-size: var(--font-size-md);
  box-sizing: border-box;
  margin-bottom: var(--gap-xs);
}
.counter {
  display: block;
  text-align: right;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  margin-bottom: 12rpx;
}
.app-btn[disabled] {
  opacity: 0.55;
}
.btn-hover {
  opacity: 0.85;
}
.err {
  color: var(--color-danger);
  font-size: var(--font-size-body);
  display: block;
  margin-top: var(--gap-sm);
  text-align: center;
}
.state {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--gap-sm);
  padding: 64rpx var(--page-gutter);
  color: var(--text-subtle);
  font-size: var(--font-size-md);
}
.app-btn {
  background: var(--brand);
  color: var(--white);
  border: none;
}
.history-list {
  display: flex;
  flex-direction: column;
  gap: var(--gap-sm);
}
.history-card {
  padding: 28rpx;
}
.history-head {
  display: flex;
  align-items: center;
  gap: 12rpx;
  margin-bottom: 12rpx;
}
.history-type {
  font-size: var(--font-size-md);
  font-weight: 650;
  color: var(--color-text-primary);
}
.history-status {
  margin-left: auto;
  font-size: var(--font-size-sm);
  padding: 6rpx 12rpx;
  border-radius: var(--radius-pill);
  font-weight: 600;
}
.history-status.ok {
  color: var(--brand);
  background: var(--brand-soft);
}
.history-status.pending {
  color: var(--warning);
  background: #f5e7dd;
}
.history-status.muted {
  color: var(--text-muted);
  background: var(--color-border-subtle);
}
.history-content {
  display: block;
  font-size: var(--font-size-md);
  color: var(--text-muted);
  line-height: 1.55;
}
.history-device {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.history-time {
  display: block;
  margin-top: 10rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.reply-box {
  margin-top: var(--gap-sm);
  padding: 20rpx;
  border-radius: var(--radius-panel);
  background: var(--brand-soft);
}
.reply-label {
  display: block;
  font-size: var(--font-size-sm);
  color: var(--brand);
  font-weight: 650;
  margin-bottom: var(--gap-xs);
}
.reply-body {
  display: block;
  font-size: var(--font-size-body);
  color: var(--text-muted);
  line-height: 1.55;
}
.reply-time {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
</style>
