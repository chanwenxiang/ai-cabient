<template>
  <view class="page">
    <app-nav-bar title="意见反馈" />
    <!-- 2026-12-14 用户拍板：页签改与「我的订单」同款（等分占满一行 + 选中态浅青胶囊），
         原先两个自绘胶囊挤在左侧、右边半行空白。放 page-body 之外 ⇒ 与订单页一样通栏贴边。 -->
    <app-underline-tabs layout="equal" :items="tabItems" :value="tab" @change="onTabChange" />
    <view class="page-body">
      <view v-if="tab === 'submit'">
        <!-- 标题去重：顶栏已有「意见反馈」，hero 只留说明 -->
        <view class="hero">
          <text class="hero-sub">投诉、建议或表扬，我们都会认真查看，回复会同步到「我的反馈」</text>
          <!-- 客服电话/工作时间只认配置下发，无配置不渲染号码（支付宝端以本页反馈为出路） -->
          <view
            v-if="servicePhone"
            class="hero-support"
            role="button"
            aria-label="拨打客服电话"
            @click="callSupport"
          >
            <text class="app-link-chevron">
              急需帮助可拨打客服电话 {{ servicePhone }}
              <text v-if="serviceHours">（{{ serviceHours }}）</text>
            </text>
          </view>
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
          <!-- 后端 SubmitFeedbackRequest contactInfo @Size(max=128) -->
          <input
            class="input"
            :value="contactInfo"
            maxlength="128"
            :placeholder="contactPlaceholder"
            @input="contactInfo = eventInputValue($event)"
          />

          <text class="field-label">柜机编号（选填）</text>
          <!-- 2026-12-14 用户「总不能让消费者全部手输」：进页已自动带入最近使用的柜机（见 onLoad），
               还留着扫码入口，改柜机只需扫柜门上的专用码，不必背编号。 -->
          <view class="device-pick">
            <!-- 后端 SubmitFeedbackRequest deviceId @Size(max=64)；扫码带入同样受此上限 -->
            <input
              class="input device-input"
              :value="deviceId"
              maxlength="64"
              :placeholder="deviceHint"
              type="text"
              @input="deviceId = eventInputValue($event)"
            />
            <view
              class="device-scan"
              role="button"
              aria-label="扫码识别柜机编号"
              @click="onScanDevice"
              >扫码</view
            >
          </view>
          <text v-if="deviceId && deviceId === recentDeviceId" class="device-note"
            >已自动带入最近使用的柜机，扫柜门上的码可更换</text
          >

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
        <view v-if="historyLoading && !history.length" class="state">{{ UI_COPY.loading }}</view>
        <view v-else-if="historyError && !history.length" class="state">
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
          <view v-if="historyError" class="state">
            <text class="err">刷新失败，当前显示的是上次数据</text>
            <app-button variant="ghost" label="重试" @click="loadHistory" />
          </view>
          <text v-if="locateFeedbackId && !locateFound && !historyLoading" class="locate-miss"
            >未在反馈记录中找到该条，可能已超出显示范围</text
          >
          <view
            v-for="item in history"
            :key="item.feedbackId"
            :id="String(item.feedbackId) === locateFeedbackId ? 'locate-feedback' : undefined"
            class="card history-card"
            :class="{ located: String(item.feedbackId) === locateFeedbackId }"
          >
            <view class="history-head">
              <text class="history-type">{{ typeLabel(item.feedbackType) }}</text>
              <text v-if="isUnread(item)" class="unread-badge">未读回复</text>
              <text class="history-status" :class="statusClass(item.status)">{{
                statusLabel(item.status)
              }}</text>
            </view>
            <text class="history-content">{{ item.content }}</text>
            <text v-if="item.deviceId" class="history-device">{{ feedbackDeviceLabel(item) }}</text>
            <text class="history-time">提交于 {{ formatTime(item.createdAt) }}</text>
            <text v-if="item.handledAt" class="history-time"
              >处理于 {{ formatTime(item.handledAt) }}</text
            >
            <!-- 第六轮售后：回复追加式消息串（旧单条 reply 由归一化合成一条） -->
            <view v-if="feedbackMessages(item).length" class="reply-thread">
              <view
                v-for="msg in feedbackMessages(item)"
                :key="msg.key"
                class="reply-box"
                :class="'reply-box--' + msg.kind"
              >
                <view class="reply-head">
                  <text class="reply-label">{{ msg.senderLabel }}</text>
                  <text v-if="msg.unread" class="unread-badge">未读</text>
                </view>
                <text class="reply-body">{{ msg.content }}</text>
                <text v-if="msg.createdAt" class="reply-time">{{ formatTime(msg.createdAt) }}</text>
              </view>
            </view>
            <!-- 批次2 反馈撤回：仅待处理 -->
            <app-button
              v-if="canWithdrawFeedback(item.status)"
              :loading="withdrawingId === feedbackKey(item)"
              label="撤回反馈"
              @click="onWithdraw(item)"
            />
            <!-- 追问：已回复后可继续问，提交后回待处理重新排队 -->
            <view v-if="canFollowUp(item)" class="follow-up-wrap">
              <textarea
                class="follow-up-input"
                maxlength="1000"
                placeholder="问题还没解决？补充说明继续追问客服"
                :value="followUpDrafts[feedbackKey(item)] || ''"
                @input="onFollowUpInput(item, $event)"
              />
              <app-button
                label="提交追问"
                :loading="followUpSubmittingId === feedbackKey(item)"
                :disabled="!(followUpDrafts[feedbackKey(item)] || '').trim()"
                @click="submitFollowUp(item)"
              />
            </view>
            <!-- 已回复/已处理后满意度评价，一次提交后只读 -->
            <view v-if="canRateItem(item)" class="rating-wrap">
              <satisfaction-rating
                :submitted-rating="existingRating(item)?.rating || 0"
                :submitted-comment="existingRating(item)?.comment || ''"
                :submitting="ratingSubmittingId === feedbackKey(item)"
                @submit="submitRating(item, $event)"
              />
            </view>
          </view>
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onLoad, onShow } from '@dcloudio/uni-app';
import { showConfirm, showError, showLongError, showSuccess } from '@/utils/notify';
import { ref, computed, watch } from 'vue';
import { dictOptions, displayLabel } from '@aicabinet/shared-dict';
import { consumerApi, ensureConsumerAuth, getConsumerUserId } from '@/utils/consumer-api';
import { secureRandomToken } from '@/utils/secure-id';
import {
  feedbackDraftKey,
  feedbackFingerprint,
  parseFeedbackDraft,
  canFollowUpFeedback,
  resolveFeedbackIdempotencyKey,
  type FeedbackDraft
} from '@/utils/feedback-draft';
import { canWithdrawFeedback } from '@/utils/withdraw-entries';
import { eventInputValue, readDomFieldValue, readDomTextarea } from '@/utils/form-bind';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import type { UserFeedbackDto } from '@aicabinet/shared-types';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import {
  safeMakePhoneCall,
  safeScanCodeWithReason,
  scanCodeErrorMessage
} from '@aicabinet/shared-uni/safe-uni-call';
import SatisfactionRating from '@/components/satisfaction-rating.vue';
import { loadConsumerFlags } from '@/utils/feature-flags';
import {
  canRateFeedback,
  extractSatisfactionRating,
  extractSupportMessages,
  feedbackUnreadState,
  supportContactFromConfig,
  type SatisfactionRating as SatisfactionRatingValue
} from '@/utils/support-service';
import { parseCabinetScan } from '@aicabinet/shared-uni/qrcode';
import { scrollToLocateAnchor } from '@/utils/locate-record';

const tab = ref<'submit' | 'mine'>('submit');
const unreadIds = ref<Record<string, boolean>>({});
const unreadCount = computed(() => Object.values(unreadIds.value).filter(Boolean).length);
const tabItems = computed(() => [
  { key: 'submit', label: '提交反馈' },
  { key: 'mine', label: unreadCount.value ? `我的反馈（${unreadCount.value}条未读）` : '我的反馈' }
]);
const servicePhone = ref('');
const servicePhoneDial = ref('');
const serviceHours = ref('');
const ratingSubmittingId = ref('');
const localRatings = ref<Record<string, SatisfactionRatingValue>>({});
const feedbackType = ref('SUGGESTION');
const content = ref('');
const contactInfo = ref('');
const deviceId = ref('');
/** 最近使用的柜机（storage 里由扫码/开门流程写入），用于自动带入与「已带入」提示 */
const recentDeviceId = ref('');
const deviceHint = computed(() =>
  deviceId.value ? '可修改，或点「扫码」重扫' : '扫码识别，或手动输入'
);
const submitting = ref(false);
const err = ref('');
const historyLoading = ref(false);
const historyError = ref('');
const history = ref<UserFeedbackDto[]>([]);
/** 消息中心定位的反馈（?feedbackId=）：高亮+滚动到该条。 */
const locateFeedbackId = ref('');
const locateFound = ref(false);

// 草稿按账号落盘：切页/杀进程回来不丢；换账号读不到上一账号草稿
const draft = ref<FeedbackDraft | null>(null);
let draftAccount = '';
function newDraftKey() {
  return `fb-${secureRandomToken(12)}`;
}
function persistDraft() {
  const key = feedbackDraftKey(getConsumerUserId());
  if (!key) return;
  if (!content.value.trim() && !contactInfo.value.trim()) {
    try {
      uni.removeStorageSync(key);
    } catch {
      /* ignore */
    }
    draft.value = null;
    return;
  }
  const next: FeedbackDraft = {
    feedbackType: feedbackType.value,
    content: content.value,
    contactInfo: contactInfo.value,
    deviceId: deviceId.value,
    idempotencyKey: draft.value?.idempotencyKey || newDraftKey(),
    attemptedFingerprint: draft.value?.attemptedFingerprint,
    updatedAt: Date.now()
  };
  draft.value = next;
  try {
    uni.setStorageSync(key, JSON.stringify(next));
  } catch {
    /* 落盘失败只丢草稿恢复，不阻断填写 */
  }
}
function restoreDraft() {
  const uid = getConsumerUserId();
  if (!uid || uid === draftAccount) return;
  const previousAccount = draftAccount;
  draftAccount = uid;
  const key = feedbackDraftKey(uid);
  let parsed: FeedbackDraft | null = null;
  try {
    parsed = parseFeedbackDraft(uni.getStorageSync(key));
  } catch {
    parsed = null;
  }
  draft.value = parsed;
  if (parsed) {
    feedbackType.value = parsed.feedbackType;
    content.value = parsed.content;
    contactInfo.value = parsed.contactInfo;
    if (parsed.deviceId) deviceId.value = parsed.deviceId;
  } else if (previousAccount && (content.value || contactInfo.value)) {
    // 换到无草稿账号：清掉上一账号留在页面上的输入。
    // 游客（previousAccount 为空）刚填写后静默登录的输入不是上一账号草稿，必须保留并落盘。
    content.value = '';
    contactInfo.value = '';
  } else if (!previousAccount && (content.value || contactInfo.value)) {
    persistDraft();
  }
}
watch([feedbackType, content, contactInfo, deviceId], () => persistDraft());

const typeOptions = dictOptions('feedback_type');
let isMpAlipay = false;
// #ifdef MP-ALIPAY
isMpAlipay = true;
// #endif
const contactPlaceholder = isMpAlipay ? '手机号或支付宝账号，方便回访' : '手机号或微信，方便回访';

onLoad((opts) => {
  const fromQuery = (opts?.deviceId as string) || '';
  const fromStorage = String(uni.getStorageSync('last_device_id') || '');
  recentDeviceId.value = fromStorage;
  deviceId.value = fromQuery || fromStorage || '';
  locateFeedbackId.value = String(opts?.feedbackId || '').trim();
  if (
    locateFeedbackId.value ||
    String(opts?.tab || '')
      .trim()
      .toLowerCase() === 'mine'
  ) {
    tab.value = 'mine';
  }
});

onShow(() => {
  restoreDraft();
  void loadSupportContact();
  if (tab.value === 'mine') void loadHistory();
});

async function loadSupportContact() {
  try {
    const contact = supportContactFromConfig(await loadConsumerFlags());
    servicePhone.value = contact.phone;
    servicePhoneDial.value = contact.dial;
    serviceHours.value = contact.hours;
  } catch {
    /* 无配置不渲染号码，反馈页本身即出路 */
  }
}

function callSupport() {
  if (!servicePhone.value) return;
  if (!safeMakePhoneCall(servicePhoneDial.value || servicePhone.value)) {
    showError(`请拨打 ${servicePhone.value}`);
  }
}

function feedbackKey(item: UserFeedbackDto): string {
  const raw = item as unknown as Record<string, unknown>;
  return String(raw.feedbackId ?? raw.id ?? '');
}

function feedbackMessages(item: UserFeedbackDto) {
  return extractSupportMessages(item);
}

const withdrawingId = ref('');

async function onWithdraw(item: UserFeedbackDto) {
  const id = feedbackKey(item);
  if (!id || withdrawingId.value || !canWithdrawFeedback(item.status)) return;
  const confirmed = await showConfirm({
    title: '撤回反馈',
    content: '确认撤回这条反馈？撤回后客服将不再处理，如需帮助可重新提交。',
    confirmText: '确认撤回'
  });
  if (!confirmed) return;
  withdrawingId.value = id;
  try {
    await consumerApi.withdrawFeedback(id);
    showSuccess('反馈已撤回');
    await loadHistory();
  } catch (e) {
    showLongError(e, '撤回失败');
    await loadHistory();
  } finally {
    withdrawingId.value = '';
  }
}

const followUpDrafts = ref<Record<string, string>>({});
const followUpSubmittingId = ref('');

function canFollowUp(item: UserFeedbackDto): boolean {
  return canFollowUpFeedback(item.status);
}

function onFollowUpInput(item: UserFeedbackDto, e: unknown) {
  followUpDrafts.value = {
    ...followUpDrafts.value,
    [feedbackKey(item)]: eventInputValue(e)
  };
}

async function submitFollowUp(item: UserFeedbackDto) {
  const id = feedbackKey(item);
  const content = (followUpDrafts.value[id] || '').trim();
  if (!id || !content || followUpSubmittingId.value || !canFollowUp(item)) return;
  followUpSubmittingId.value = id;
  try {
    await consumerApi.followUpFeedback(id, content);
    followUpDrafts.value = { ...followUpDrafts.value, [id]: '' };
    showSuccess('追问已提交，客服会继续跟进');
    await loadHistory();
  } catch (e) {
    showLongError(e, '追问提交失败，请稍后重试');
    await loadHistory();
  } finally {
    followUpSubmittingId.value = '';
  }
}

function canRateItem(item: UserFeedbackDto): boolean {
  return canRateFeedback(item);
}

function existingRating(item: UserFeedbackDto) {
  return localRatings.value[feedbackKey(item)] || extractSatisfactionRating(item);
}

function isUnread(item: UserFeedbackDto): boolean {
  return !!unreadIds.value[feedbackKey(item)];
}

async function submitRating(item: UserFeedbackDto, payload: { rating: number; comment: string }) {
  const id = feedbackKey(item);
  if (!id || ratingSubmittingId.value || existingRating(item)) return;
  ratingSubmittingId.value = id;
  try {
    await consumerApi.rateFeedback(id, {
      rating: payload.rating,
      comment: payload.comment || undefined
    });
    localRatings.value = { ...localRatings.value, [id]: payload };
    showSuccess('评价已提交');
  } catch (e) {
    // 评价失败先对账：请求可能已落库只是响应丢了，重拉列表确认再报错
    await loadHistory();
    const fresh = history.value.find((x) => feedbackKey(x) === id);
    if (fresh && extractSatisfactionRating(fresh)) {
      showSuccess('评价已提交');
    } else {
      showLongError(e, '评价提交失败，请稍后重试');
    }
  } finally {
    ratingSubmittingId.value = '';
  }
}

/**
 * 反馈柜机展示：UserFeedbackDto 无 deviceName（后端只下发 deviceId），
 * 仅当与本地最近柜机一致时用已存柜名配对，其余明示为编号，不把编码冒充柜名。
 */
function feedbackDeviceLabel(item: UserFeedbackDto) {
  const id = String(item.deviceId || '');
  if (!id) return '';
  const lastId = String(uni.getStorageSync('last_device_id') || '');
  const lastName = String(uni.getStorageSync('last_device_name') || '');
  return lastId === id && lastName ? `柜机 ${lastName}` : `柜机编号 ${id}`;
}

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

/** 页签切换（app-underline-tabs 只发 key）：进「我的反馈」要顺带拉列表 */
function onTabChange(key: string) {
  if (key === 'mine') {
    void onMineTab();
    return;
  }
  tab.value = 'submit';
}

/**
 * 2026-12-10 §18 观察 / §19 修复：`onMineTab` / `onShow` / 提交后三处都会触发本函数，
 * 快速切页时旧响应可覆盖新列表、旧请求的 `finally` 还会提前关掉新请求的 `historyLoading`
 * （与 §9 第 4 项、§10 第 5 项同族）。补代际守卫：迟到的旧响应整拍丢弃，loading 只由最新一代收口。
 */
let historySeq = 0;

/**
 * 未读标记：本次列表先按后端 unread / 本地已读时间亮徽标，随后把最新回复时间
 * 落本地已读——下次进入不再亮，除非又有新回复（后端暂无已读上报口时的收口）。
 */
function markUnreadReplies(list: UserFeedbackDto[]) {
  const storageKey = 'feedback_reply_seen_v1';
  let seen: Record<string, string> = {};
  try {
    const raw = uni.getStorageSync(storageKey);
    if (raw && typeof raw === 'object') seen = raw as Record<string, string>;
    else if (typeof raw === 'string' && raw) seen = JSON.parse(raw) as Record<string, string>;
  } catch {
    seen = {};
  }
  const nextUnread: Record<string, boolean> = {};
  for (const item of list) {
    const id = feedbackKey(item);
    if (!id) continue;
    const state = feedbackUnreadState(item, seen[id] || '');
    nextUnread[id] = state.unread;
    if (state.latestReplyAt) seen[id] = state.latestReplyAt;
  }
  unreadIds.value = nextUnread;
  try {
    uni.setStorageSync(storageKey, seen);
  } catch {
    /* 本地已读落盘失败只影响徽标，不阻断列表 */
  }
}

async function loadHistory() {
  const seq = ++historySeq;
  historyLoading.value = true;
  historyError.value = '';
  try {
    if (!(await ensureConsumerAuth())) {
      if (seq === historySeq) {
        uni.navigateTo({
          url:
            '/pages/login/login?redirect=' +
            encodeURIComponent(
              '/pages/feedback/feedback?tab=mine' +
                (locateFeedbackId.value
                  ? `&feedbackId=${encodeURIComponent(locateFeedbackId.value)}`
                  : '')
            )
        });
      }
      return;
    }
    const list = (await consumerApi.listMyFeedback()) || [];
    if (seq !== historySeq) return;
    history.value = list;
    locateFound.value =
      !!locateFeedbackId.value &&
      list.some((item) => String(item.feedbackId) === locateFeedbackId.value);
    if (locateFound.value) scrollToLocateAnchor('locate-feedback');
    markUnreadReplies(list);
  } catch (e) {
    if (seq !== historySeq) return;
    // 有旧列表时保留并横幅提示，不整页打回错误态
    if (!history.value.length) history.value = [];
    historyError.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    if (seq === historySeq) historyLoading.value = false;
  }
}

/**
 * 扫码识别柜机编号（2026-12-14）：消费者不该背 20 位编号。
 * 与首页开门扫码同一条链路（safeScanCodeWithReason + parseCabinetScan），
 * 失败按「取消 / 拒权 / 不支持 / 非柜机码」分别给文案，仍可手动输入兜底。
 */
async function onScanDevice() {
  const outcome = await safeScanCodeWithReason();
  const raw = String(outcome.result || '').trim();
  if (!raw) {
    showError(scanCodeErrorMessage(outcome));
    return;
  }
  const parsed = parseCabinetScan(raw);
  if (!parsed.deviceId) {
    showError('无法识别柜机二维码，请对准柜门上的专用码，或手动输入柜机编号');
    return;
  }
  deviceId.value = parsed.deviceId;
  showSuccess('已识别柜机编号');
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
      url:
        '/pages/login/login?redirect=' +
        encodeURIComponent(
          '/pages/feedback/feedback' +
            (deviceId.value ? `?deviceId=${encodeURIComponent(deviceId.value)}` : '')
        )
    });
    return;
  }
  err.value = '';
  try {
    let contact = contactInfo.value.trim();
    let device = deviceId.value.trim().toUpperCase();
    if (!contact) contact = readDomFieldValue('input');
    // 草稿恢复/扫码带入可绕过 input maxlength：提交前与后端 @Size 同口径先拦
    if (contact.length > 128) {
      err.value = '联系方式不能超过 128 个字符';
      submitting.value = false;
      return;
    }
    if (device.length > 64) {
      err.value = '柜机编号不能超过 64 个字符';
      submitting.value = false;
      return;
    }
    persistDraft();
    const fingerprint = feedbackFingerprint({
      feedbackType: feedbackType.value,
      content: text,
      contactInfo: contact,
      deviceId: device
    });
    const baseDraft: FeedbackDraft = draft.value || {
      feedbackType: feedbackType.value,
      content: text,
      contactInfo: contact,
      deviceId: device,
      idempotencyKey: newDraftKey(),
      updatedAt: Date.now()
    };
    const idempotencyKey = resolveFeedbackIdempotencyKey(baseDraft, fingerprint, newDraftKey);
    draft.value = { ...baseDraft, idempotencyKey, attemptedFingerprint: fingerprint };
    persistDraft();
    await consumerApi.submitFeedback({
      feedbackType: feedbackType.value,
      content: text,
      contactInfo: contact || undefined,
      deviceId: device || undefined,
      idempotencyKey
    });
    showSuccess('已提交');
    // 提交成功清草稿（含幂等键），下一条反馈是新草稿新键
    draft.value = null;
    try {
      const key = feedbackDraftKey(getConsumerUserId());
      if (key) uni.removeStorageSync(key);
    } catch {
      /* ignore */
    }
    content.value = '';
    contactInfo.value = '';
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
/* 柜机编号：输入框 + 扫码按钮一行（按钮 88rpx 见方，满足热区阈值） */
.device-pick {
  display: flex;
  align-items: center;
  gap: var(--gap-xs);
  margin-bottom: var(--gap-xs);
}
.device-input {
  flex: 1;
  min-width: 0;
  margin-bottom: 0;
}
.device-scan {
  flex-shrink: 0;
  min-width: 88rpx;
  min-height: 88rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 0 var(--gap-sm);
  border-radius: var(--radius-control);
  background: var(--brand-soft);
  color: var(--brand);
  font-size: var(--font-size-body);
  font-weight: 600;
}
.device-note {
  display: block;
  margin-bottom: var(--gap-sm);
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.issue-grid {
  display: flex;
  flex-wrap: wrap;
  /* 2026-12-14 用户拍板：筛选胶囊也等分——4 个类型各占 1/4，不再按文字长短挤在左侧 */
  gap: var(--gap-xs);
  margin-bottom: 20rpx;
}
.issue-chip {
  flex: 1 1 calc(25% - 6rpx);
  min-width: 88rpx;
  /* 2026-12-14 热区可证：四等分类型胶囊补最小高度 */
  min-height: 88rpx;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  box-sizing: border-box;
  text-align: center;
  padding: 14rpx 0;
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
/* 最后一行只剩一个时不要被 flex-grow 拉成整行（同故障报修页） */
.issue-chip:last-child:nth-child(4n + 1) {
  flex-grow: 0;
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
.history-card.located {
  outline: 3rpx solid var(--brand);
  outline-offset: -3rpx;
}
.locate-miss {
  display: block;
  padding: var(--gap-sm) 0;
  color: var(--text-muted);
  font-size: var(--font-size-sm);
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
.hero-support {
  display: flex;
  align-items: center;
  min-height: 88rpx;
  min-width: 88rpx;
  font-size: var(--font-size-body);
  color: var(--color-link);
}
.unread-badge {
  font-size: var(--font-size-sm);
  font-weight: 650;
  color: var(--white);
  background: var(--color-danger);
  padding: 4rpx 12rpx;
  border-radius: var(--radius-pill);
}
.reply-thread {
  display: flex;
  flex-direction: column;
}
.reply-head {
  display: flex;
  align-items: center;
  gap: 12rpx;
  margin-bottom: var(--gap-xs);
}
.reply-head .reply-label {
  margin-bottom: 0;
}
.reply-box--merchant {
  background: var(--warning-soft);
}
.reply-box--merchant .reply-label {
  color: var(--warning);
}
.reply-box--mine {
  background: var(--page-bg);
}
.reply-box--mine .reply-label {
  color: var(--text-muted);
}
.follow-up-wrap {
  margin-top: var(--gap-sm);
  padding-top: var(--gap-sm);
  border-top: 1rpx solid var(--color-border-subtle);
}
.follow-up-input {
  width: 100%;
  min-height: 120rpx;
  background: var(--page-bg);
  border-radius: var(--radius-control);
  padding: var(--gap-sm) var(--page-gutter);
  font-size: var(--font-size-md);
  box-sizing: border-box;
  margin-bottom: var(--gap-xs);
}
.rating-wrap {
  margin-top: var(--gap-sm);
  padding-top: var(--gap-sm);
  border-top: 1rpx solid var(--color-border-subtle);
}
</style>
