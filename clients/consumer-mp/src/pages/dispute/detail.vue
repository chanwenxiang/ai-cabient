<template>
  <view class="page-root">
    <app-nav-bar title="账单审核" />
    <view v-if="loading && !ticket" class="state"
      ><text class="meta">{{ UI_COPY.loading }}</text></view
    >
    <view v-else-if="error && !ticket" class="state">
      <!-- 与订单详情/公告详情同一套错误态（共享 error-state）：缺参数/未登录是入口问题，
           重试读的还是同一个空参数 ⇒ 不给「重试」，给能走通的动作（MA-501 同族判据）。 -->
      <error-state
        :title="error"
        :hint="errorHint"
        :show-retry="!missingParam"
        :retry-text="needLogin ? '去登录' : '重试'"
        :retrying="loading"
        @retry="bootstrap"
      >
        <app-button v-if="missingParam" variant="outline" label="返回订单列表" @click="goOrders" />
      </error-state>
    </view>
    <empty-state
      v-else-if="!ticket"
      icon="/static/menu/disputes.png"
      title="未找到审核单"
      hint="可能已归档或尚未生成"
    />
    <view v-else-if="ticket">
      <view v-if="refreshError" class="refresh-banner" role="status">
        <text>刷新失败，当前显示的是上次数据</text>
        <text role="button" class="refresh-retry" @click="reload">重试</text>
      </view>
      <view class="status-header" :class="'tone-' + copy.tone">
        <text class="status-icon">{{ copy.icon }}</text>
        <view class="status-copy">
          <text class="status-title">{{ copy.title }}</text>
          <text class="status-detail">{{ statusText }}</text>
        </view>
      </view>

      <view class="card">
        <text class="section-title">审核说明</text>
        <text class="reason">{{ copy.detail }}</text>
        <view class="info-row">
          <text class="info-label">柜机</text>
          <text class="info-value">{{
            emptyDisplay(ticket.deviceName || ticket.deviceId, 'device')
          }}</text>
        </view>
        <view v-if="ticket.orderId" class="info-row">
          <text class="info-label">关联订单</text>
          <text class="info-value">{{ idDisplay(ticket.orderId) }}</text>
        </view>
        <view v-if="ticket.claimedAmountCents != null" class="info-row">
          <text class="info-label">识别参考金额</text>
          <text class="info-value">{{ fmtMoney(ticket.claimedAmountCents) }}</text>
        </view>
        <view v-if="Number(ticket.refundedAmountCents ?? 0) > 0" class="info-row">
          <text class="info-label">已退款</text>
          <text class="info-value">{{ fmtMoney(ticket.refundedAmountCents) }}</text>
        </view>
        <view v-if="ticket.slaDueAt && !isResolved" class="info-row">
          <text class="info-label">预计处理完成</text>
          <text class="info-value">{{ formatTime(ticket.slaDueAt) }}</text>
        </view>
        <view class="info-row">
          <text class="info-label">购物单号</text>
          <text class="info-value" data-testid="dispute-session-no">{{
            idDisplay(ticket.sessionId)
          }}</text>
        </view>
        <view v-if="ticket.createdAt" class="info-row">
          <text class="info-label">提交时间</text>
          <text class="info-value">{{ formatTime(ticket.createdAt) }}</text>
        </view>
        <view v-if="ticket.resolvedAt" class="info-row">
          <text class="info-label">处理时间</text>
          <text class="info-value">{{ formatTime(ticket.resolvedAt) }}</text>
        </view>
        <view v-if="refundChannelText" class="info-row">
          <text class="info-label">退款渠道</text>
          <text class="info-value">{{ refundChannelText }}</text>
        </view>
      </view>

      <view class="card">
        <text class="section-title">处理进度</text>
        <view v-for="(step, i) in timeline" :key="i" class="tl-row">
          <view
            class="tl-dot"
            :class="{ done: step.done, current: step.current, overdue: step.overdue }"
          />
          <view class="tl-copy">
            <text class="tl-title">{{ step.title }}</text>
            <text v-if="step.time" class="tl-time">{{ step.time }}</text>
            <text v-if="step.detail" class="tl-detail" :class="{ overdue: step.overdue }">{{
              step.detail
            }}</text>
          </view>
        </view>
      </view>

      <!-- 第六轮售后：驳回理由必须单独可见，不能只藏在时间线副文案里 -->
      <view v-if="rejectReason" class="card reject-card">
        <text class="section-title">驳回理由</text>
        <text class="reject-body">{{ rejectReason }}</text>
        <text class="section-sub">如对结果有疑问，可通过下方客服电话或意见反馈联系我们</text>
      </view>

      <!-- 第六轮售后：平台/商户/我的消息串，样式区分发送方 -->
      <view v-if="disputeMessages.length" class="card">
        <text class="section-title">沟通记录</text>
        <view
          v-for="msg in disputeMessages"
          :key="msg.key"
          class="msg-row"
          :class="'msg-row--' + msg.kind"
        >
          <view class="msg-bubble" :class="'msg-bubble--' + msg.kind">
            <view class="msg-head">
              <text class="msg-sender">{{ msg.senderLabel }}</text>
              <text v-if="msg.unread" class="msg-unread">未读</text>
            </view>
            <text class="msg-content">{{ msg.content }}</text>
            <text v-if="msg.createdAt" class="msg-time">{{ formatTime(msg.createdAt) }}</text>
          </view>
        </view>
      </view>

      <view v-if="ticket.evidence?.length" class="card">
        <text class="section-title">申诉附图</text>
        <!-- 🔴 2026-12-10 审查 P3：本地路径未就绪时 evidenceSrc 返回 ''，原先仍渲染
             role="button" 的空 <image>（点击静默无反应）；现只渲染已就绪的图，未就绪给占位文案。
             key 改用 evidenceKey（fileId 缺失时回退 url，避免重复 key）。 -->
        <text v-if="!visibleEvidence.length" class="section-sub">{{
          evidenceFailedCount ? '图片加载失败，可下拉刷新重试' : '图片加载中…'
        }}</text>
        <text v-else-if="evidenceFailedCount" class="section-sub"
          >有 {{ evidenceFailedCount }} 张图片加载失败，可下拉刷新重试</text
        >
        <view v-else class="evidence-row">
          <image
            v-for="img in visibleEvidence"
            :key="evidenceKey(img)"
            class="evidence-img"
            :src="evidenceSrc(img)"
            mode="aspectFill"
            lazy-load
            role="button"
            aria-label="预览申诉附图"
            @click="previewEvidence(img)"
          />
        </view>
      </view>

      <!-- 补充证据：审核中可追加附图/说明（总量含已有附图最多 5 张） -->
      <view v-if="canSupplement" class="card">
        <text class="section-title">补充证据</text>
        <text class="section-sub">审核完成前可追加附图或说明，帮助客服更快核实</text>
        <view v-if="supplementEvidence.length" class="evidence-row">
          <image
            v-for="(img, idx) in supplementEvidence"
            :key="img.localPath"
            class="evidence-img"
            :src="img.localPath"
            mode="aspectFill"
            role="button"
            aria-label="删除待补充附图"
            @click="removeSupplementEvidence(idx)"
          />
        </view>
        <textarea
          class="supplement-input"
          maxlength="1024"
          placeholder="补充说明（选填）"
          :value="supplementNote"
          @input="supplementNote = eventInputValue($event)"
        />
        <app-button
          v-if="supplementRemain > 0"
          variant="ghost"
          :label="`添加附图（还可加 ${supplementRemain} 张）`"
          @click="onAddSupplementEvidence"
        />
        <app-button
          label="提交补充"
          :loading="supplementSubmitting"
          :disabled="!supplementEvidence.length && !supplementNote.trim()"
          @click="submitSupplement"
        />
      </view>

      <!-- 撤回争议：已付不动钱；未付撤回即确认账单扣款，二次确认明示金额（文案 disputeWithdrawCopy） -->
      <view v-if="withdrawCopy" class="card">
        <text class="section-title">撤回争议</text>
        <text v-if="withdrawCopy.canWithdraw && withdrawCopy.paid" class="section-sub">
          本单已付款，撤回后维持原账单，不会再扣款或退款
        </text>
        <text v-else-if="withdrawCopy.canWithdraw" class="section-sub">
          本单尚未付款，撤回即确认账单，将扣款 {{ fmtMoney(withdrawCopy.chargeAmountCents) }}
          （如有会员/优惠抵扣，实扣以账单为准）
        </text>
        <text v-else class="section-sub">{{ withdrawCopy.hint }}</text>
        <app-button
          v-if="withdrawCopy.canWithdraw"
          variant="ghost"
          :label="withdrawCopy.paid ? '撤回争议' : '撤回争议并确认账单'"
          :loading="withdrawSubmitting"
          :disabled="withdrawSubmitting"
          @click="submitWithdraw"
        />
      </view>

      <view v-if="suggestedLines.length" class="card">
        <text class="section-title">识别参考明细</text>
        <text class="section-sub">以下为系统识别结果，最终以人工审核为准</text>
        <view v-for="(line, i) in suggestedLines" :key="'s-' + i" class="line">
          <image
            v-if="line.imageUrl"
            class="line-thumb"
            :src="absoluteImageUrl(line.imageUrl)"
            mode="aspectFill"
            aria-hidden="true"
          />
          <view v-else class="line-thumb line-mark" aria-hidden="true">{{
            (line.skuName || '商').slice(0, 1)
          }}</view>
          <text class="line-name"
            >{{ line.skuName || '商品' }} × {{ line.quantity }}{{ line.unit ? ` ${line.unit}` : ''
            }}{{
              line.unitPriceCents != null ? ` · 单价 ${fmtMoney(line.unitPriceCents)}` : ''
            }}</text
          >
          <text class="line-amt">{{ fmtLine(line) }}</text>
        </view>
      </view>

      <view v-if="isResolved" class="card">
        <text class="section-title">审核结果</text>
        <view v-if="resolutionLines.length">
          <view v-for="(line, i) in resolutionLines" :key="'r-' + i" class="line">
            <image
              v-if="line.imageUrl"
              class="line-thumb"
              :src="absoluteImageUrl(line.imageUrl)"
              mode="aspectFill"
              aria-hidden="true"
            />
            <view v-else class="line-thumb line-mark" aria-hidden="true">{{
              (line.skuName || '商').slice(0, 1)
            }}</view>
            <text class="line-name"
              >{{ line.skuName || '商品' }} × {{ line.quantity
              }}{{ line.unit ? ` ${line.unit}` : ''
              }}{{
                line.unitPriceCents != null ? ` · 单价 ${fmtMoney(line.unitPriceCents)}` : ''
              }}</text
            >
            <text class="line-amt">{{ fmtLine(line) }}</text>
          </view>
        </view>
        <!-- resolutionItems 为空时给一句完整说明：原文案「本次未计费商品」像小标题下面漏了内容，
             读者会以为商品列表没渲染出来（2026-12-05 UI 审查）。不替用户推断金额，指向下方「最终扣款」。 -->
        <text v-else class="empty-lines">本次审核结果没有商品明细，最终扣款以下方金额为准</text>
        <view class="bill-row">
          <text class="bill-label">最终扣款</text>
          <text class="bill-amount">{{
            ticket.billedAmountCents != null ? fmtMoney(ticket.billedAmountCents) : '—'
          }}</text>
        </view>
        <text v-if="amountDiffNote" class="amount-diff">{{ amountDiffNote }}</text>
      </view>

      <!-- 第六轮售后：结案（RESOLVED/CLOSED）后满意度评价，一次提交后只读 -->
      <view v-if="canRate" class="card">
        <satisfaction-rating
          :submitted-rating="existingRating?.rating || 0"
          :submitted-comment="existingRating?.comment || ''"
          :submitting="ratingSubmitting"
          @submit="submitRating"
        />
      </view>

      <view class="actions">
        <app-button v-if="ticket.orderId" label="查看账单订单" @click="goOrder" />
        <app-button
          :variant="ticket.orderId ? 'ghost' : 'primary'"
          label="返回订单列表"
          @click="goOrders"
        />
        <!-- 微信原生客服（CB-039）：open-type=contact 唤起微信客服会话（用户已在微信后台开通客服）。
             session-from 只带争议单号（无单号时购物会话号），不带手机号/金额/身份信息；
             消息卡片回跳本争议详情。支付宝/H5 无此能力，条件编译隐藏，仍走下方电话/反馈。 -->
        <!-- #ifdef MP-WEIXIN -->
        <button
          v-if="isMpWeixin"
          class="kf-contact-btn"
          hover-class="kf-contact-btn-hover"
          open-type="contact"
          :session-from="kfSessionFrom"
          send-message-title="AI开门柜 · 售后咨询"
          :send-message-path="kfCardPath"
          show-message-card
        >
          在线客服（微信）
        </button>
        <!-- #endif -->
        <!-- 与订单详情「客服电话 ›」同一形态：可点行带箭头 + 链接色（原来是无任何点击标识的灰字）。
             箭头类挂内层 text：热区门禁按「可点元素的每个类」计数，外层只留能量出 88rpx 的 .contact-link。 -->
        <view
          v-if="servicePhone"
          role="button"
          aria-label="联系客服"
          class="contact-link"
          @click="contactOps"
        >
          <text class="app-link-chevron">联系客服 {{ servicePhone }}</text>
        </view>
        <text v-if="servicePhone && serviceHours" class="service-hours">
          客服工作时间：{{ serviceHours }}
        </text>
        <!-- 无配置电话时不编造号码，给意见反馈出路（支付宝端无在线客服入口时同此口径，严禁跨端引导） -->
        <view
          v-if="!servicePhone"
          role="button"
          aria-label="意见反馈"
          class="contact-link"
          @click="goFeedback"
        >
          <text class="app-link-chevron">联系客服（意见反馈）</text>
        </view>
        <!-- 2026-12-09 用户拍板：只留客服电话，去掉邮箱入口。 -->
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { showConfirm, showError, showLongError, showSuccess } from '@/utils/notify';
import { isRetriableMpTransportError } from '@aicabinet/shared-uni/request';
import SatisfactionRating from '@/components/satisfaction-rating.vue';
import {
  canRateDispute,
  extractRejectReason,
  extractSatisfactionRating,
  extractSupportMessages,
  supportContactFromConfig,
  wechatKfSessionFrom,
  type SatisfactionRating as SatisfactionRatingValue
} from '@/utils/support-service';
import { onLoad, onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { useAutoRefresh } from '@/composables/use-auto-refresh';
import { consumerApi, isConsumerLoggedIn, requireConsumerAuth } from '@/utils/consumer-api';
import { loadConsumerFlags } from '@/utils/feature-flags';
import { clearPendingSubmitAttempt, resolvePendingSubmitKey } from '@/utils/pending-submit';
import {
  consumerDisputeReviewCopy,
  consumerDisputeStatusLabel,
  shouldShowConsumerRefundChannel,
  disputeAmountDiffNote,
  canSupplementDispute,
  disputeWithdrawCopy,
  supplementEvidenceRemain
} from '@/utils/dispute-copy';
import {
  fetchEvidenceLocalPath,
  pickAndUploadEvidence,
  evidenceFileIds,
  removeEvidenceAt,
  type LocalEvidence
} from '@/utils/dispute-evidence';
import { eventInputValue } from '@/utils/form-bind';

import { displayLabel } from '@aicabinet/shared-dict';
import { payChannelLabel } from '@/utils/pay-channel-label';
import {
  emptyDisplay,
  displayBizNo,
  formatDateTimeMinute,
  fmtMoney
} from '@aicabinet/shared-uni/format';
import { parseQuery } from '@aicabinet/shared-uni/query';
import { safeMakePhoneCall } from '@aicabinet/shared-uni/safe-uni-call';
import type { DisputeTicketDto, FileAttachmentDto, OrderLineDto } from '@aicabinet/shared-types';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
// 明细行商品图：OrderLineDto.imageUrl 已由后端下发（相对路径，补域名口径与订单详情一致）
import { absoluteImageUrl } from '@aicabinet/shared-uni/product-image';

const loading = ref(true);
const error = ref('');
/** 已有工单快照时刷新失败的横幅 */
const refreshError = ref('');
/**
 * 入口问题分型（决定错误态给不给「重试」，MA-501 同族判据）：
 * - missingParam：入口没带审核单编号，重试读的还是空参数 ⇒ 不给重试，给「返回订单列表」；
 * - needLogin：未登录，重试即重新走登录确认，按钮文案写「去登录」。
 */
const missingParam = ref(false);
const needLogin = ref(false);
const errorHint = computed(() => {
  if (missingParam.value) return '入口没有带审核单编号，请从订单详情或消息中心重新进入';
  if (needLogin.value) return '登录后即可查看审核进度';
  return '请检查网络后重试';
});
const ticket = ref<DisputeTicketDto | null>(null);
const sessionId = ref('');
const ticketId = ref('');
/**
 * 本次进入已确定「这张单取不到」（缺参数 / 未登录 / 404 且列表回退也找不到）。
 *
 * 🔴 2026-12-10 审查 P3：轮询的 `shouldContinue` 原先只看 status，`ticket` 为 null 时
 * status 为空 ⇒ 被判成「未终态」继续轮询到 300s 上限，且每拍 detail 失败后还会回退
 * `listMyDisputes()` ⇒ 约 37 拍 × 2 请求的无效流量。确定不可恢复时直接停表。
 */
const unresolvable = ref(false);
// 2026-10-27 用户拍板：客服电话不写死，consumer.service_phone 配置下发；未配置不渲染入口
const servicePhone = ref('');
const servicePhoneDial = ref('');
const serviceHours = ref('');
const ratingSubmitting = ref(false);
/** 本次提交成功的评价（后端详情未回带 rating 时靠它切只读，不等刷新） */
const localRating = ref<SatisfactionRatingValue | null>(null);
// 2026-12-09：邮箱入口已按用户拍板移除。
/** fileId/url -> 本地临时路径，避免 image src 带 token */
const evidenceLocalSrc = ref<Record<string, string>>({});
/** 附图本地化失败的 key：失败要明示，不能永远「图片加载中…」 */
const evidenceFailed = ref<Record<string, boolean>>({});
// 声明先于 onLoad/onShow 注册：applyQuery 切单清理会引用，防 H5 同步 onShow 撞 TDZ
let orderContextOrderId = '';
let orderContextLoaded = false;
let orderContextInFlight = false;
let orderContextSeq = 0;
let orderContextPayChannel: string | undefined;

const copy = computed(() => consumerDisputeReviewCopy(ticket.value));
// V625 起 RESOLVED 超期（cs.dispute.auto_close_days 默认 7 天）会自动归档为 CLOSED；
// CLOSED 与 RESOLVED 同属结案态（与本页 timeline / canRate / shouldShowConsumerRefundChannel 同源），
// 只认 RESOLVED 会把归档工单的「审核结果 / 最终扣款」整块藏掉，只剩时间线里的一句金额。
const isResolved = computed(() => {
  const s = String(ticket.value?.status || '').toUpperCase();
  return s === 'RESOLVED' || s === 'CLOSED';
});
const suggestedLines = computed<OrderLineDto[]>(() => ticket.value?.suggestedItems || []);
const resolutionLines = computed<OrderLineDto[]>(() => ticket.value?.resolutionItems || []);
const refundChannelText = ref('');
const orderDiscount = ref<{ memberDiscountCents?: number; couponDiscountCents?: number }>({});
const amountDiffNote = computed(() => disputeAmountDiffNote(ticket.value, orderDiscount.value));
const statusText = computed(() => consumerDisputeStatusLabel(ticket.value));
const disputeMessages = computed(() => extractSupportMessages(ticket.value));
/** 仅微信小程序展示在线客服入口（open-type=contact 为微信特有，编译期判定同 help 页）。 */
let isMpWeixin = false;
// #ifdef MP-WEIXIN
isMpWeixin = true;
// #endif
const kfSessionFrom = computed(() =>
  ticket.value?.ticketId || ticketId.value
    ? wechatKfSessionFrom('dispute', ticket.value?.ticketId || ticketId.value)
    : wechatKfSessionFrom('dispute-session', ticket.value?.sessionId || sessionId.value)
);
const kfCardPath = computed(() => {
  const tid = ticket.value?.ticketId || ticketId.value;
  const sid = ticket.value?.sessionId || sessionId.value;
  const q = tid
    ? `ticketId=${encodeURIComponent(tid)}`
    : `sessionId=${encodeURIComponent(sid || '')}`;
  return `/pages/dispute/detail?${q}`;
});
const rejectReason = computed(() => extractRejectReason(ticket.value));
const canRate = computed(() => canRateDispute(ticket.value?.status));
const existingRating = computed(() => localRating.value || extractSatisfactionRating(ticket.value));

function slaOverdueNow(t: NonNullable<typeof ticket.value>): boolean {
  if ((t as { slaOverdue?: boolean }).slaOverdue) return true;
  const due = t.slaDueAt ? new Date(t.slaDueAt).getTime() : NaN;
  return Number.isFinite(due) && due < Date.now();
}
function reviewStepDetail(t: NonNullable<typeof ticket.value>, resolved: boolean): string {
  const note = (t as { operatorNote?: string }).operatorNote;
  if (note) return note;
  if (resolved) return '审核结论已生成';
  if (slaOverdueNow(t)) return '已超时，加急处理中';
  return '请耐心等待';
}

/** SLA 已超时且仍未见审核结论：时间线节点要给出警示色，不能只在副文案里写「已超时」三个字 */
function reviewStepOverdue(t: NonNullable<typeof ticket.value>, resolved: boolean): boolean {
  if (resolved) return false;
  if ((t as { operatorNote?: string }).operatorNote) return false;
  return slaOverdueNow(t);
}

function closeStepTitle(status: string): string {
  const s = String(status || '').toUpperCase();
  if (s === 'RESOLVED' || s === 'CLOSED') {
    return displayLabel('dispute_status', s);
  }
  return '待结案';
}

const timeline = computed(() => {
  const t = ticket.value;
  if (!t) return [];
  const status = String(t.status || '').toUpperCase();
  const resolved = status === 'RESOLVED' || status === 'CLOSED';
  const steps = [
    {
      title: '已提交申诉',
      time: t.createdAt ? formatTime(t.createdAt) : '',
      detail: t.reason || '',
      done: true,
      current: false,
      overdue: false
    },
    {
      title:
        t.consumerReviewTitle ||
        (status === 'OPEN' || status === 'PENDING'
          ? displayLabel('dispute_status', 'OPEN')
          : displayLabel('dispute_status', 'RESOLVED')),
      time: t.resolvedAt ? formatTime(t.resolvedAt) : '',
      detail: reviewStepDetail(t, resolved),
      done: resolved,
      current: !resolved,
      overdue: reviewStepOverdue(t, resolved)
    },
    {
      title: closeStepTitle(status),
      // CLOSED 节点时间以 closedAt 为准（归档时间），不用 resolvedAt 冒充
      time: (() => {
        const at =
          status === 'CLOSED'
            ? (t as { closedAt?: string }).closedAt || t.resolvedAt
            : t.resolvedAt || (t as { closedAt?: string }).closedAt;
        return at ? formatTime(at) : '';
      })(),
      // 括号不可省：|| 优先级高于 ?:，无括号时后端下发的 consumerStatusLabel/
      // consumerReviewDetail 会被吞成布尔条件，有标签但 billed 为 null 时显「最终扣款 —」
      detail: resolved
        ? t.consumerStatusLabel ||
          t.consumerReviewDetail ||
          (t.billedAmountCents != null ? `最终扣款 ${fmtMoney(t.billedAmountCents)}` : '审核已完成')
        : '结案后可在订单详情查看退款到账',
      done: resolved,
      current: false,
      overdue: false
    }
  ];
  return steps;
});

// R11-C-N4：onShow bootstrap / 8s 轮询 / 下拉三路并发同函数——补代际守卫
//（与 order-detail 同口径），旧响应不得回退新审核状态。声明先于 onLoad 注册。
let reloadSeq = 0;

onLoad((opts) => {
  applyQuery(opts as Record<string, string>);
  void bootstrap();
});

let pageShowCount = 0;
onShow(() => {
  // 同页不同 query 跳转时 onLoad 不一定重跑；空 query 不得冲掉已有单号
  applyQuery({ ...readHashQuery(), ...currentPageOptions() });
  if (!ticketId.value && !sessionId.value) return;
  loadServicePhone();
  // 首屏由 onLoad 的 bootstrap 负责（含登录态确认）；此处再跑一次 bootstrap，
  // 未登录用户会紧邻连弹两次「需要授权」确认框（onLoad 与 onShow 首屏背靠背触发）。
  pageShowCount += 1;
  if (pageShowCount > 1) void bootstrap();
});

/**
 * 争议结案是运营侧异步处理的：只要还没到 RESOLVED / CLOSED 就每 8 秒静默跟进一次，
 * 结案后自动停表（用户不必反复退出重进才知道结果）。
 * reload() 已可静默重入（已有单时不闪 loading）。
 */
useAutoRefresh({
  intervalMs: 8000,
  load: reload,
  shouldContinue: () => {
    if (unresolvable.value) return false;
    const s = String(ticket.value?.status || '').toUpperCase();
    return s !== 'RESOLVED' && s !== 'CLOSED';
  },
  maxDurationMs: 300_000,
  canRefresh: () => !!ticketId.value || !!sessionId.value
});

onPullDownRefresh(() => reload().finally(() => uni.stopPullDownRefresh()));

function currentPageOptions(): Record<string, string> {
  const pages = getCurrentPages();
  const cur = pages[pages.length - 1] as { options?: Record<string, string> } | undefined;
  return cur?.options || {};
}

function readHashQuery(): Record<string, string> {
  // #ifdef H5
  try {
    const hash = globalThis.location.hash || '';
    const q = hash.includes('?') ? hash.slice(hash.indexOf('?') + 1) : '';
    const params = parseQuery(q);
    return {
      ticketId: params.ticketId || '',
      sessionId: params.sessionId || ''
    };
  } catch {
    return {};
  }
  // #endif
  // #ifndef H5
  return {};
  // #endif
}

function applyQuery(opts?: Record<string, string>) {
  if (!opts) return;
  const nextTicket = String(opts.ticketId || '').trim();
  const nextSession = String(opts.sessionId || '').trim();
  if (!nextTicket && !nextSession) return;
  // 切单判定：入参指向另一张单（与当前 ticket/session 都对不上）时，
  // 旧单快照/评价/附图/订单上下文必须清掉，否则新单号配旧单内容、评价串单。
  // 入参只带一侧且与当前同单（applyFoundTicket 已补齐另一侧）时不清。
  const sameTicket = !!nextTicket && nextTicket === ticketId.value;
  const sameSession = !!nextSession && nextSession === sessionId.value;
  // 双参冲突（ticket 指向新单、session 还是旧单，或反之）：以 ticketId 为准整单切换，
  // 旧 session 不得保留，否则详情查询/客服上下文会串到另一张单。
  const conflict = !!nextTicket && !!ticketId.value && nextTicket !== ticketId.value && sameSession;
  const switched =
    conflict ||
    ((!!ticketId.value || !!sessionId.value) &&
      !sameTicket &&
      !sameSession &&
      ((!!nextTicket && nextTicket !== ticketId.value) ||
        (!!nextSession && nextSession !== sessionId.value)));
  if (switched) {
    ticket.value = null;
    localRating.value = null;
    evidenceLocalSrc.value = {};
    evidenceFailed.value = {};
    refreshError.value = '';
    orderDiscount.value = {};
    refundChannelText.value = '';
    orderContextOrderId = '';
    orderContextLoaded = false;
    orderContextInFlight = false;
    orderContextSeq += 1;
    orderContextPayChannel = undefined;
    unresolvable.value = false;
    error.value = '';
    // 只带一侧入参时另一侧是旧单的，必须清；两侧都带则下面整组覆盖
    if (!nextTicket) ticketId.value = '';
    if (!nextSession || conflict) sessionId.value = '';
  }
  if (nextTicket) ticketId.value = nextTicket;
  // ticket 与当前单一致但 session 冲突时以 ticket 为准，忽略冲突的 session
  if (
    nextSession &&
    !conflict &&
    !(sameTicket && sessionId.value && nextSession !== sessionId.value)
  )
    sessionId.value = nextSession;
}

function disputeRedirectPath() {
  const q = [
    ticketId.value ? `ticketId=${encodeURIComponent(ticketId.value)}` : '',
    sessionId.value ? `sessionId=${encodeURIComponent(sessionId.value)}` : ''
  ]
    .filter(Boolean)
    .join('&');
  return q ? `/pages/dispute/detail?${q}` : '/pages/dispute/detail';
}

async function bootstrap() {
  if (!(await requireConsumerAuth('查看审核详情需先完成登录', disputeRedirectPath()))) {
    abortReload('请先登录后查看审核详情', 'auth');
    return;
  }
  await reload();
}

async function loadServicePhone() {
  try {
    // 🔴 2026-12-10 审查 P3：原先每次 onShow 直打 consumerPublicConfig()；
    // 改走 flags 缓存（模块级缓存 + 失败重试窗口），与其它页同口径。
    const cfg = await loadConsumerFlags();
    const contact = supportContactFromConfig(cfg);
    servicePhone.value = contact.phone;
    servicePhoneDial.value = contact.dial;
    serviceHours.value = contact.hours;
  } catch {
    /* keep default */
  }
}

function applyFoundTicket(found: DisputeTicketDto) {
  unresolvable.value = false;
  refreshError.value = '';
  ticket.value = found;
  sessionId.value = found.sessionId || sessionId.value;
  ticketId.value = found.ticketId || ticketId.value;
  void hydrateEvidencePreviews();
  // 🔴 2026-12-10 审查 P3：原先 loadOrderDiscount 与 loadRefundChannel 对同一 orderId
  // 各发一次 getOrder（每拍轮询多一倍订单请求）⇒ 合并成一次拉取后分发给两个展示口径。
  void loadOrderContext(found);
}

/**
 * C-14：订单优惠/渠道在争议期间不会变，同一 orderId 只拉一次，避免轮询每 8s 重复请求。
 * 但「是否展示退款渠道」随工单状态变（结案后才出现）——原先只拉一次且按首次状态判展示，
 * OPEN 时拉过、结案后同 orderId 直接 return，退款渠道行永远不出现。
 * 现缓存 payChannel，每次 applyFoundTicket 都按当前工单状态重判展示，不重复请求。
 */
function refreshRefundChannelText(found: DisputeTicketDto) {
  if (!shouldShowConsumerRefundChannel(found)) {
    refundChannelText.value = '';
    return;
  }
  const ch = payChannelLabel(orderContextPayChannel, '');
  refundChannelText.value = ch ? `原路退回 · ${ch}` : '原支付渠道 / 账户余额';
}

/** 一次 getOrder 同时喂「优惠拆解」与「退款渠道」两个口径（原先是两次请求）。 */
async function loadOrderContext(found: DisputeTicketDto) {
  const orderId = found.orderId;
  if (!orderId) {
    refundChannelText.value = '';
    return;
  }
  if (orderId === orderContextOrderId && orderContextLoaded) {
    // 已拉过订单：只按当前（可能刚结案的）工单状态重判退款渠道展示
    refreshRefundChannelText(found);
    return;
  }
  if (orderId === orderContextOrderId && orderContextInFlight) {
    // 在途请求完成时按 ticket.value 的最新状态判展示，这里不重复发请求
    return;
  }
  const seq = ++orderContextSeq;
  orderContextOrderId = orderId;
  orderContextLoaded = false;
  orderContextInFlight = true;
  orderContextPayChannel = undefined;
  orderDiscount.value = {};
  refundChannelText.value = '';
  try {
    const order = await consumerApi.getOrder(orderId);
    if (seq !== orderContextSeq) return;
    orderDiscount.value = {
      memberDiscountCents:
        order?.memberDiscountCents == null ? undefined : Number(order.memberDiscountCents),
      couponDiscountCents:
        order?.couponDiscountCents == null ? undefined : Number(order.couponDiscountCents)
    };
    orderContextPayChannel = order?.payChannel;
    orderContextLoaded = true;
    // 用最新工单状态判展示：在途期间结案时 found 已过期，ticket.value 才是当前态
    refreshRefundChannelText(
      ticket.value && ticket.value.orderId === orderId ? ticket.value : found
    );
  } catch {
    if (seq !== orderContextSeq) return;
    orderContextOrderId = '';
    orderContextLoaded = false;
    orderDiscount.value = {};
    const latest = ticket.value && ticket.value.orderId === orderId ? ticket.value : found;
    if (shouldShowConsumerRefundChannel(latest)) {
      refundChannelText.value = '原支付渠道 / 账户余额';
    }
  } finally {
    if (seq === orderContextSeq) orderContextInFlight = false;
  }
}

function findTicketInList(list: DisputeTicketDto[]): DisputeTicketDto | null {
  if (ticketId.value) {
    // 深链指定了 ticket 时只认该单：按 session 回退可能命中另一张工单（串单）
    return list.find((d) => d.ticketId === ticketId.value) || null;
  }
  if (sessionId.value) {
    return list.find((d) => d.sessionId === sessionId.value) || null;
  }
  return null;
}

function abortReload(message: string, kind?: 'param' | 'auth') {
  error.value = message;
  ticket.value = null;
  loading.value = false;
  missingParam.value = kind === 'param';
  needLogin.value = kind === 'auth';
  // 缺参数 / 未登录都不可靠重试恢复（重试读的还是同一个空参数 / 还是未登录）⇒ 停表
  unresolvable.value = true;
}

function canReloadDispute(): boolean {
  if (!isConsumerLoggedIn()) {
    abortReload('请先登录后查看审核详情', 'auth');
    return false;
  }
  if (!ticketId.value && !sessionId.value) {
    abortReload('找不到这张审核单', 'param');
    return false;
  }
  return true;
}

async function reload() {
  if (!canReloadDispute()) return;
  const seq = ++reloadSeq;
  if (!ticket.value) loading.value = true;
  error.value = '';
  missingParam.value = false;
  needLogin.value = false;
  try {
    const found = await consumerApi.getMyDispute({
      ticketId: ticketId.value || undefined,
      sessionId: sessionId.value || undefined
    });
    if (seq !== reloadSeq) return;
    applyFoundTicket(found);
  } catch (e) {
    // 旧后端无 detail 接口时回退列表查找
    try {
      const list = await consumerApi.listMyDisputes();
      if (seq !== reloadSeq) return;
      const found = findTicketInList(list);
      if (!found) {
        if (ticket.value) {
          // 已有快照时列表回退未命中（分页/抖动）不得清掉正在看的工单
          refreshError.value = e instanceof Error ? e.message : '刷新失败';
          return;
        }
        ticket.value = null;
        // detail 404 + 列表里也没有 ⇒ 这张单取不到，继续轮询只会重复打同样的两个请求
        unresolvable.value = true;
        error.value = e instanceof Error ? e.message : '未找到该审核单，可能已归档或尚未生成';
        return;
      }
      applyFoundTicket(found);
    } catch (error_) {
      if (seq !== reloadSeq) return;
      if (ticket.value) refreshError.value = error_ instanceof Error ? error_.message : '刷新失败';
      else error.value = error_ instanceof Error ? error_.message : '加载失败';
    }
  } finally {
    if (seq === reloadSeq) loading.value = false;
  }
}

function evidenceKey(img: FileAttachmentDto) {
  return String(img.fileId || img.url || '');
}

function evidenceSrc(img: FileAttachmentDto) {
  const key = evidenceKey(img);
  return (key && evidenceLocalSrc.value[key]) || '';
}

/** 本地临时路径已就绪的附图（未就绪的不渲染，避免空 src 的可点图片）。 */
const visibleEvidence = computed(() =>
  (ticket.value?.evidence || []).filter((img) => !!evidenceSrc(img))
);
const evidenceFailedCount = computed(
  () =>
    (ticket.value?.evidence || []).filter((img) => evidenceFailed.value[evidenceKey(img)]).length
);

async function hydrateEvidencePreviews() {
  const owner = ticket.value?.ticketId || ticket.value?.sessionId || '';
  const list = ticket.value?.evidence || [];
  if (!list.length) {
    evidenceLocalSrc.value = {};
    evidenceFailed.value = {};
    return;
  }
  const next: Record<string, string> = { ...evidenceLocalSrc.value };
  const failed: Record<string, boolean> = { ...evidenceFailed.value };
  await Promise.all(
    list.map(async (img) => {
      const key = evidenceKey(img);
      if (!key || next[key]) return;
      const local = await fetchEvidenceLocalPath(img.url);
      if (local) {
        next[key] = local;
        delete failed[key];
      } else failed[key] = true;
    })
  );
  // 切单后旧单附图结果不得覆盖新单
  if ((ticket.value?.ticketId || ticket.value?.sessionId || '') !== owner) return;
  evidenceLocalSrc.value = next;
  evidenceFailed.value = failed;
}

function fmtLine(line: OrderLineDto) {
  // 行金额缺失/非法显未统计，不假 ¥0.00（fmtMoney 缺失口径为「暂无」，此处明示未统计）
  const cents = line.lineAmountCents;
  if (cents == null || !Number.isFinite(Number(cents))) return '金额未统计';
  return fmtMoney(Number(cents));
}

function idDisplay(id?: string) {
  return displayBizNo(id, '暂无');
}

function formatTime(v?: string) {
  return formatDateTimeMinute(v, '暂无');
}

function goOrder() {
  const oid = ticket.value?.orderId;
  if (!oid) return;
  uni.navigateTo({
    url: `/pages/order-detail/order-detail?orderId=${encodeURIComponent(oid)}`
  });
}

function goOrders() {
  uni.switchTab({ url: '/pages/orders/orders' });
}

function contactOps() {
  // C9：H5 无拨号实现，降级提示
  if (!servicePhone.value) return;
  if (!safeMakePhoneCall(servicePhoneDial.value || servicePhone.value)) {
    showError(`请拨打 ${servicePhone.value}`);
  }
}

function goFeedback() {
  uni.navigateTo({ url: '/pages/feedback/feedback' });
}

async function submitRating(payload: { rating: number; comment: string }) {
  const id = ticket.value?.ticketId || ticketId.value;
  if (!id || ratingSubmitting.value || existingRating.value) return;
  ratingSubmitting.value = true;
  try {
    await consumerApi.rateDispute(id, {
      rating: payload.rating,
      comment: payload.comment || undefined
    });
    if ((ticket.value?.ticketId || ticketId.value) !== id) return;
    localRating.value = payload;
    showSuccess('评价已提交');
    void reload();
  } catch (e) {
    if ((ticket.value?.ticketId || ticketId.value) !== id) return;
    // 结果未知先对账：服务端已收则按已评价收口，不诱导重复提交
    await reload();
    // 对账期间切到另一张单时，existingRating 是新单的，不得拿来报本单已评价
    if ((ticket.value?.ticketId || ticketId.value) !== id) return;
    if (existingRating.value) showSuccess('评价已提交');
    else showLongError(e, '评价提交失败，请稍后重试');
  } finally {
    ratingSubmitting.value = false;
  }
}

const supplementEvidence = ref<LocalEvidence[]>([]);
const supplementNote = ref('');
const supplementSubmitting = ref(false);
const canSupplement = computed(() => canSupplementDispute(ticket.value?.status));
const supplementRemain = computed(() =>
  supplementEvidenceRemain(ticket.value?.evidence?.length || 0, supplementEvidence.value.length)
);

async function onAddSupplementEvidence() {
  const maxLocal = Math.max(0, 5 - (ticket.value?.evidence?.length || 0));
  supplementEvidence.value = await pickAndUploadEvidence(
    supplementEvidence.value,
    maxLocal,
    (items) => {
      supplementEvidence.value = items;
    }
  );
}

async function removeSupplementEvidence(idx: number) {
  const confirmed = await showConfirm({
    title: '删除图片',
    content: '确定删除这张待补充附图吗？',
    confirmText: '删除',
    cancelText: '保留'
  });
  if (!confirmed) return;
  supplementEvidence.value = removeEvidenceAt(supplementEvidence.value, idx);
}

async function submitSupplement() {
  const id = ticket.value?.ticketId || ticketId.value;
  if (!id || supplementSubmitting.value || !canSupplement.value) return;
  if (supplementEvidence.value.some((i) => i.uploading)) {
    showError('附图上传中，请稍候再提交');
    return;
  }
  const fileIds = evidenceFileIds(supplementEvidence.value);
  const note = supplementNote.value.trim();
  if (!fileIds.length && !note) {
    showError('请至少补充一张附图或一段说明');
    return;
  }
  // V672 后端幂等键：键+指纹落盘，传输未知同指纹重试复用同键走后端回放
  // 不重复追加；成功/业务拒绝清键。落盘失败 fail-closed 不提交。
  const fingerprint = JSON.stringify({ ticketId: String(id), fileIds, note });
  const pendingKey = 'consumer_pending_dispute_supplement:' + String(id);
  const idempotencyKey = resolvePendingSubmitKey(pendingKey, fingerprint, 'dispute-supplement');
  if (!idempotencyKey) {
    showError('本地保存失败，无法安全提交补充，请清理存储空间后重试');
    return;
  }
  supplementSubmitting.value = true;
  try {
    await consumerApi.supplementDisputeEvidence(String(id), {
      evidenceFileIds: fileIds.length ? fileIds : undefined,
      note: note || undefined,
      idempotencyKey
    });
    clearPendingSubmitAttempt(pendingKey, idempotencyKey);
    supplementEvidence.value = [];
    supplementNote.value = '';
    showSuccess('补充已提交');
    await reload();
  } catch (e) {
    const unknown = isRetriableMpTransportError(e);
    if (!unknown) {
      clearPendingSubmitAttempt(pendingKey, idempotencyKey);
    }
    showLongError(
      e,
      unknown
        ? '补充结果尚未确认，请勿改内容直接重试，系统会核对原补充'
        : '补充提交失败，请稍后重试'
    );
    await reload();
  } finally {
    supplementSubmitting.value = false;
  }
}

const withdrawCopy = computed(() => disputeWithdrawCopy(ticket.value));
const withdrawSubmitting = ref(false);

async function submitWithdraw() {
  const id = ticket.value?.ticketId || ticketId.value;
  const copy = withdrawCopy.value;
  if (!id || !copy?.canWithdraw || withdrawSubmitting.value) return;
  // 中危 47/48：确认前同步占位并捕获快照；确认后逐项复核付款状态/扣款金额/文案，
  // 任一变化中止并要求重新确认，不得按旧确认文案扣款。
  withdrawSubmitting.value = true;
  try {
    const confirmed = await showConfirm({
      title: copy.title,
      content: copy.content,
      confirmText: copy.confirmText,
      cancelText: '再想想'
    });
    if (!confirmed) return;
    const latest = withdrawCopy.value;
    if (
      !latest?.canWithdraw ||
      latest.paid !== copy.paid ||
      latest.chargeAmountCents !== copy.chargeAmountCents ||
      latest.title !== copy.title ||
      latest.content !== copy.content
    ) {
      showError('争议金额或付款状态已变化，请刷新后重新确认');
      await reload();
      return;
    }
    await consumerApi.withdrawDispute(String(id));
    showSuccess(copy.paid ? '争议已撤回' : '争议已撤回，账单已确认扣款');
    await reload();
  } catch (e) {
    showLongError(e, '撤回失败，请稍后重试');
    await reload();
  } finally {
    withdrawSubmitting.value = false;
  }
}

function previewEvidence(img: FileAttachmentDto) {
  const src = evidenceSrc(img);
  if (!src) return;
  const list = visibleEvidence.value.map((e) => evidenceSrc(e)).filter(Boolean);
  uni.previewImage({ urls: list.length ? list : [src], current: src });
}
</script>

<style scoped>
.page-root {
  min-height: 100vh;
  background: var(--card-bg);
  padding-bottom: 48rpx;
}
.state {
  padding: 120rpx 48rpx;
  text-align: center;
}
.meta {
  color: var(--text-subtle);
}
.refresh-banner {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--gap-sm);
  margin: var(--gap-md) var(--page-gutter) 0;
  padding: 12rpx var(--gap-sm);
  border-radius: var(--radius-tag);
  background: var(--warning-soft);
  color: var(--color-warning);
  font-size: 24rpx;
}
.refresh-retry {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  font-weight: 600;
  min-width: 88rpx;
  min-height: 88rpx;
}
.status-header {
  display: flex;
  align-items: center;
  gap: 20rpx;
  margin: var(--gap-md) var(--page-gutter) 0;
  padding: 30rpx;
  border-radius: var(--radius-card);
  background: linear-gradient(135deg, var(--brand-soft), var(--white));
  box-sizing: border-box;
}
.status-header.tone-wait {
  background: linear-gradient(135deg, var(--brand-soft), var(--white));
}
.status-header.tone-warn {
  background: linear-gradient(135deg, #f9f1eb, var(--white));
}
.status-header.tone-success {
  background: linear-gradient(135deg, var(--brand-soft), var(--white));
}
.status-icon {
  width: 64rpx;
  height: 64rpx;
  border-radius: var(--radius-card);
  background: linear-gradient(135deg, var(--brand), var(--brand));
  color: var(--white);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: var(--font-size-xl);
  font-weight: 700;
  flex-shrink: 0;
}
.status-header.tone-warn .status-icon {
  background: linear-gradient(135deg, var(--warning), var(--warning));
}
.status-copy {
  flex: 1;
  min-width: 0;
}
.status-title {
  display: block;
  font-size: var(--font-size-xl);
  font-weight: 700;
  color: var(--color-text-primary);
}
.status-detail {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.card {
  margin: 20rpx var(--page-gutter) 0;
  padding: 28rpx;
  background: var(--card-bg);
  border-radius: var(--radius-card);
}
.tl-row {
  display: flex;
  gap: var(--gap-sm);
  margin-top: 18rpx;
}
.tl-dot {
  width: 16rpx;
  height: 16rpx;
  border-radius: 50%;
  margin-top: 10rpx;
  background: var(--text-subtle);
  flex-shrink: 0;
}
.tl-dot.done {
  background: var(--brand);
}
.tl-dot.current {
  background: var(--brand);
  box-shadow: 0 0 0 6rpx rgba(13, 148, 136, 0.15);
}
/* SLA 超时：节点与副文案一起转警示色，正常节点与超时节点一眼可分（不能只靠「已超时」三个字） */
.tl-dot.overdue {
  background: var(--warning);
  box-shadow: 0 0 0 6rpx var(--warning-soft);
}
.tl-copy {
  flex: 1;
  min-width: 0;
}
.tl-title {
  display: block;
  font-size: var(--font-size-body);
  font-weight: 600;
  color: var(--text-primary);
}
.tl-time,
.tl-detail {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
  line-height: 1.4;
}
.tl-detail.overdue {
  color: var(--warning);
  font-weight: 600;
}
.section-title {
  display: block;
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--text-primary);
  margin-bottom: 12rpx;
}
.section-sub {
  display: block;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  margin-bottom: 12rpx;
}
.evidence-row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--gap-sm);
}
.evidence-img {
  width: 160rpx;
  height: 160rpx;
  border-radius: var(--radius-control);
  background: var(--color-border-subtle);
}
.supplement-input {
  width: 100%;
  min-height: 120rpx;
  background: var(--page-bg);
  border-radius: var(--radius-control);
  padding: var(--gap-sm) var(--page-gutter);
  font-size: var(--font-size-md);
  box-sizing: border-box;
  margin: var(--gap-sm) 0;
}
.reason {
  display: block;
  font-size: var(--font-size-body);
  color: var(--text-muted);
  line-height: 1.4;
  margin-bottom: var(--gap-sm);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.info-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--gap-md);
  padding: 10rpx 0;
}
.info-label {
  font-size: var(--font-size-body);
  color: var(--text-subtle);
  flex-shrink: 0;
}
.info-value {
  flex: 1;
  min-width: 0;
  font-size: var(--font-size-body);
  font-family: var(--app-font);
  font-weight: 400;
  letter-spacing: 0;
  color: var(--text-primary);
  text-align: right;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.line {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
  padding: 14rpx 0;
  border-bottom: 1rpx solid var(--color-border-subtle);
}
.line-thumb {
  width: 72rpx;
  height: 72rpx;
  border-radius: 12rpx;
  flex-shrink: 0;
  background: var(--color-bg-page);
}
.line-mark {
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--text-muted);
  font-size: var(--font-size-md);
  font-weight: 600;
}
.line-name {
  flex: 1;
  min-width: 0;
  color: var(--text-primary);
  font-size: var(--font-size-md);
}
.line-amt {
  color: var(--brand);
  font-weight: 600;
}
.empty-lines {
  font-size: var(--font-size-body);
  color: var(--text-subtle);
  padding: var(--gap-xs) 0;
}
.bill-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-top: var(--gap-sm);
  padding-top: var(--gap-sm);
  border-top: 1rpx solid var(--color-border);
}
.bill-label {
  font-size: var(--font-size-md);
  color: var(--text-muted);
}
.bill-amount {
  font-size: var(--font-size-h2);
  font-weight: 800;
  color: var(--brand);
}
.amount-diff {
  display: block;
  margin-top: 12rpx;
  font-size: var(--font-size-caption);
  line-height: 1.5;
  color: var(--text-muted);
}
.actions {
  padding: 28rpx var(--page-gutter) var(--gap-xs);
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: var(--gap-sm);
}
.app-btn,
.btn-ghost {
  margin: 0;
  min-height: 88rpx;
  height: 88rpx;
  line-height: 1.2;
  border-radius: var(--radius-pill);
  font-size: var(--font-size-lg);
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  width: 100%;
  box-sizing: border-box;
}
.app-btn::after,
.btn-ghost::after {
  border: none;
}
.btn-ghost {
  background: var(--card-bg);
  color: var(--text-muted);
  border: 1rpx solid var(--color-border);
}
.btn-hover {
  opacity: 0.88;
}
/* 微信原生客服 button（open-type=contact）：去默认边框，与次要按钮同形、热区 88rpx */
.kf-contact-btn {
  width: 100%;
  min-height: 88rpx;
  margin: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  box-sizing: border-box;
  background: var(--card-bg);
  color: var(--text-muted);
  border: 1rpx solid var(--color-border);
  border-radius: var(--radius-pill);
  font-size: var(--font-size-lg);
  line-height: 1.2;
}
.kf-contact-btn::after {
  border: none;
}
.kf-contact-btn-hover {
  opacity: 0.88;
}
.contact-link {
  /* 可点行：链接色 + 箭头（app-link-chevron），热区纵向凑满 88rpx */
  display: flex;
  align-items: center;
  justify-content: center;
  min-height: 88rpx;
  /* 2026-12-14 热区可证：补最小宽度 */
  min-width: 88rpx;
  /*
   * 🔴 2026-12-15 回归修正：不要加 box-sizing:border-box——本行有 12rpx + gap-xs 的纵向内边距，
   * border-box 会让 min-height 把内边距算进去，整行从 108rpx 缩到 88rpx（视觉变挤）。
   * content-box 下 min-height 仍可证（88rpx），实际高度 108rpx，热区只大不小。
   */
  padding: 12rpx 0 var(--gap-xs);
  font-size: var(--font-size-body);
  color: var(--color-link);
}
.service-hours {
  display: block;
  text-align: center;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.reject-card {
  border: 1rpx solid var(--warning-soft);
}
.reject-body {
  display: block;
  font-size: var(--font-size-body);
  color: var(--text-primary);
  line-height: 1.55;
  margin-bottom: var(--gap-xs);
}
.msg-row {
  display: flex;
  margin-top: var(--gap-sm);
}
.msg-row--mine {
  justify-content: flex-end;
}
.msg-bubble {
  max-width: 86%;
  padding: 18rpx 20rpx;
  border-radius: var(--radius-panel);
  background: var(--page-bg);
  box-sizing: border-box;
}
.msg-bubble--platform {
  background: var(--brand-soft);
}
.msg-bubble--merchant {
  background: var(--warning-soft);
}
.msg-bubble--mine {
  background: var(--brand);
}
.msg-head {
  display: flex;
  align-items: center;
  gap: 12rpx;
  margin-bottom: 6rpx;
}
.msg-sender {
  font-size: var(--font-size-sm);
  font-weight: 650;
  color: var(--brand);
}
.msg-bubble--merchant .msg-sender {
  color: var(--warning);
}
.msg-bubble--mine .msg-sender {
  color: var(--white);
}
.msg-unread {
  font-size: var(--font-size-sm);
  font-weight: 650;
  color: var(--color-danger);
}
.msg-content {
  display: block;
  font-size: var(--font-size-body);
  color: var(--text-primary);
  line-height: 1.55;
  word-break: break-all;
}
.msg-bubble--mine .msg-content {
  color: var(--white);
}
.msg-time {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.msg-bubble--mine .msg-time {
  color: var(--white);
  opacity: 0.85;
}
</style>
