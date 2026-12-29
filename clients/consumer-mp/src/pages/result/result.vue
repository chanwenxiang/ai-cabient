<template>
  <view class="page-root">
    <app-nav-bar title="账单结果" />
    <!-- loading 只占首屏：已有订单/错误/识别中画面时不得被 loading 独占整页遮住
         （2026-12-28：静默刷新抢跑曾让 loading 永不清，整页卡死「加载中」） -->
    <view v-if="loading && !order && !error && !recognizing" class="card"
      ><text class="meta">{{ UI_COPY.loading }}</text></view
    >
    <!-- 与订单详情/审核详情同一套错误态（共享 error-state）：缺参数 / 404 不给「重试」（MA-501 同族判据） -->
    <view v-else-if="error" class="card error-card">
      <error-state
        :title="error"
        :hint="errorHint"
        :show-retry="!errorUnrecoverable && !needsLogin"
        :retrying="loading"
        @retry="retryLoad"
      >
        <app-button v-if="needsLogin" label="去登录" @click="goLogin" />
        <app-button label="回首页" @click="goHome" />
        <app-button variant="ghost" label="查看订单" @click="goOrders" />
      </error-state>
    </view>
    <view v-else-if="recognizing" class="card pending-card">
      <text class="pending-icon">…</text>
      <text class="pending-title">账单生成中</text>
      <text v-if="!pollExpired" class="pending-detail"
        >已收到您的购物记录，正在识别商品并结算。本页会自动刷新，请稍候…</text
      >
      <!-- 2026-12-15 审查 P1-7：轮询到 180s 上限会静默停表，原文案仍承诺「会自动刷新」，
           用户以为页面坏了/会自己好，极易诱发重复购物投诉。到点必须显式改口并给手动刷新。 -->
      <text v-else class="pending-detail"
        >识别比平时慢，本页已停止自动刷新。可手动刷新，或稍后在订单列表查看结果。</text
      >
      <view class="btn-slot">
        <app-button v-if="pollExpired" label="刷新" @click="manualRefresh" />
        <app-button variant="ghost" label="查看订单" @click="goOrders" />
      </view>
    </view>
    <view v-else-if="order">
      <view class="status-header" :class="'tone-' + statusTone">
        <text class="status-icon">{{ statusIcon }}</text>
        <view class="status-copy">
          <text class="status-title">{{ headerTitle }}</text>
          <text class="status-detail">{{ statusLabel }}</text>
        </view>
      </view>

      <view class="card amount-card">
        <text class="amount-label">{{ amountLabel }}</text>
        <text class="amount">{{ amountText }}</text>
        <text v-if="payChannelText" class="pay-channel">{{ payChannelText }}</text>
        <text v-if="showZeroHint" class="zero-hint">本次未取走商品，未产生扣款</text>
      </view>
      <view
        v-if="order.balanceBeforeCents != null && order.balanceAfterCents != null"
        class="card balance-card"
      >
        <view
          ><text class="balance-caption">扣款前余额</text
          ><text class="balance-number">{{ fmtMoney(order.balanceBeforeCents) }}</text></view
        >
        <text class="balance-arrow">→</text>
        <view
          ><text class="balance-caption">扣款后余额</text
          ><text class="balance-number strong">{{ fmtMoney(order.balanceAfterCents) }}</text></view
        >
        <!-- #ifdef MP-ALIPAY -->
        <text class="trial-note">账户余额仅供参考；实际扣款以支付宝账单为准</text>
        <!-- #endif -->
        <!-- #ifndef MP-ALIPAY -->
        <text class="trial-note">账户余额仅供参考；免密支付以微信/支付宝账单为准</text>
        <!-- #endif -->
      </view>

      <view class="card">
        <text class="section-title">商品明细</text>
        <view v-if="order.lines?.length">
          <view v-for="(line, i) in order.lines" :key="i" class="line">
            <image
              v-if="line.imageUrl"
              class="line-thumb"
              :src="absoluteImageUrl(line.imageUrl)"
              mode="aspectFill"
              aria-hidden="true"
            />
            <view class="line-main">
              <text class="line-name"
                >{{ line.skuName || '商品' }} × {{ lineQtyText(line.quantity)
                }}{{ line.unit ? ` ${line.unit}` : '' }}</text
              >
              <text v-if="validCents(line.unitPriceCents) != null" class="line-unit"
                >单价 {{ fmtMoney(validCents(line.unitPriceCents)) }}</text
              >
            </view>
            <text class="line-amt">{{ centsText(line.lineAmountCents) }}</text>
          </view>
        </view>
        <text v-else class="empty-lines">本次未识别到取走商品</text>
        <view
          v-if="
            baseCents > 0 &&
            validCents(order.totalAmountCents) != null &&
            baseCents !== validCents(order.totalAmountCents)
          "
          class="sum-row"
        >
          <text class="sum-label">商品合计</text>
          <text class="sum-value">{{ fmtMoney(baseCents) }}</text>
        </view>
        <view v-if="Number(order.memberDiscountCents ?? 0) > 0" class="sum-row discount">
          <text class="sum-label">会员优惠</text>
          <text class="sum-value">减{{ fmtMoney(order.memberDiscountCents) }}</text>
        </view>
        <view v-if="Number(order.activityDiscountCents ?? 0) > 0" class="sum-row discount">
          <text class="sum-label">活动优惠</text>
          <text class="sum-value">减{{ fmtMoney(order.activityDiscountCents) }}</text>
        </view>
        <view v-if="Number(order.couponDiscountCents ?? 0) > 0" class="sum-row discount">
          <text class="sum-label">优惠券抵扣</text>
          <text class="sum-value">减{{ fmtMoney(order.couponDiscountCents) }}</text>
        </view>
        <text v-if="discountUnusedText" class="coupon-hint">{{ discountUnusedText }}</text>
        <text
          v-else-if="
            Number(order.couponDiscountCents ?? 0) > 0 || Number(order.memberDiscountCents ?? 0) > 0
          "
          class="coupon-hint"
          >{{ discountHint }}</text
        >
      </view>

      <view class="card info-card">
        <view class="info-row">
          <text class="info-label">订单编号</text>
          <text class="info-value">{{ order.orderId }}</text>
        </view>
        <view v-if="order.deviceId || order.deviceName" class="info-row">
          <text class="info-label">柜机</text>
          <text class="info-value">{{ order.deviceName || order.deviceId }}</text>
        </view>
        <view v-if="order.merchantName" class="info-row">
          <text class="info-label">商户</text>
          <text class="info-value">{{ order.merchantName }}</text>
        </view>
        <view v-if="order.createdAt" class="info-row">
          <text class="info-label">下单时间</text>
          <text class="info-value">{{ formatPayTime(order.createdAt) }}</text>
        </view>
        <!-- 后端 OrderReadModel 字段是 paidAt；payTime 为旧字段名兜底（与 order-detail 一致） -->
        <view v-if="order.paidAt || order.payTime" class="info-row">
          <text class="info-label">扣款时间</text>
          <text class="info-value">{{ formatPayTime(order.paidAt || order.payTime) }}</text>
        </view>
        <view
          v-if="
            order.refundedAt ||
            order.status === 'REFUNDED' ||
            order.status === 'PARTIAL_REFUNDED' ||
            refundCents(order) > 0
          "
          class="info-row"
        >
          <text class="info-label">退款</text>
          <text class="info-value pos">{{ refundInfoText(order) }}</text>
        </view>
        <view
          v-if="
            order.refundedAt ||
            order.status === 'REFUNDED' ||
            order.status === 'PARTIAL_REFUNDED' ||
            refundCents(order) > 0
          "
          class="info-row"
        >
          <text class="info-label">退款进度</text>
          <text class="info-value">{{ refundHintText }}</text>
        </view>
      </view>

      <view class="footer-actions">
        <!-- 2026-12-13 CB-103 布局批：主行动（去支付 / 返回本柜）通栏；两个次要入口并排，
             改前三个整宽按钮竖排，占掉近半屏。 -->
        <view class="footer-main">
          <!-- 🔴 2026-12-10 P2：待支付单在本页给主按钮「去支付」（原先只有返回本柜/查看订单/帮助，
               而 toast 已提示「待支付 ¥x」⇒ 用户找不到付款入口）。补缴口径与订单详情页同源。 -->
          <app-button
            v-if="canPayNow"
            :loading="paying"
            :disabled="paying"
            :label="paying ? '支付中…' : '去支付'"
            @click="onPayNow"
          />
          <!-- A13：再次开门直达开门（reopen 自动续开），不绕道浏览价目；待支付时先付款 -->
          <app-button v-if="!canPayNow" :label="reopenLabel" @click="reopenShopDirect" />
        </view>
        <view class="footer-sub">
          <!-- 🔴 2026-12-14 CB-103 支付宝端修正：同订单详情，次要入口包一层页面级 .footer-cell
               （页面作用域样式够不到 app-button 根节点，支付宝端原先的并排规则静默失效）。 -->
          <view class="footer-cell">
            <app-button variant="ghost" label="查看订单" @click="goOrders" />
          </view>
          <view v-if="deviceId || order.deviceId" class="footer-cell">
            <app-button variant="ghost" label="浏览价目" @click="continueShop" />
          </view>
          <!-- 账单通知订阅（2026-10-24 审计留置②收口）：requestSubscribeMessage 必须在
               用户点击上下文中调用才稳定弹窗，故从 index.vue 关门结算异步链迁到这里 -->
          <view v-if="showSubscribeEntry" class="footer-cell">
            <app-button
              variant="ghost"
              :label="subscribing ? '订阅中…' : '订阅账单通知'"
              :disabled="subscribing"
              @click="onSubscribeBill"
            />
          </view>
        </view>

        <view v-if="sessionId && !disputeFiled && !refundDone" class="secondary-actions">
          <text role="button" class="secondary-link warn" @click="openDispute">账单有问题</text>
          <text v-if="canRefundNow" class="secondary-dot">·</text>
          <text v-if="canRefundNow" role="button" class="secondary-link danger" @click="openRefund"
            >申请退款</text
          >
          <text class="secondary-dot">·</text>
          <text role="button" class="secondary-link" @click="goHelp">帮助</text>
        </view>
        <text v-else-if="disputeFiled && !refundDone" class="dispute-done"
          >申诉已提交，请在「订单」查看进度</text
        >
        <text v-else-if="refundDone" class="dispute-done">退款已完成</text>
      </view>
    </view>
    <view v-else class="card btn-stack">
      <empty-state
        compact
        title="暂无结算结果"
        hint="订单尚未生成或已失效，可回首页继续购物，或到订单列表查看"
      >
        <view class="btn-slot">
          <app-button label="回首页" @click="goHome" />
        </view>
        <view class="btn-slot">
          <app-button variant="ghost" label="查看订单" @click="goOrders" />
        </view>
      </empty-state>
    </view>

    <!-- CB-082：关门后活动弹窗（运营配置，二选一位置；同活动当天只弹一次） -->
    <view
      v-if="popupVisible && afterClosePopup"
      class="promo-popup-mask"
      data-testid="promo-popup-after-close"
      role="button"
      aria-label="关闭活动弹窗"
      @click="closeAfterClosePopup"
    >
      <view class="promo-popup-card" role="presentation" @click.stop="() => {}">
        <image
          v-if="popupImageUrl"
          class="promo-popup-img"
          :src="popupImageUrl"
          mode="widthFix"
          role="button"
          aria-label="查看活动详情"
          @load="popupImageLoaded = true"
          @error="popupVisible = false"
          @click="onAfterClosePopupTap"
        />
        <text
          role="button"
          class="promo-popup-close"
          aria-label="关闭活动弹窗"
          @click="closeAfterClosePopup"
          >×</text
        >
      </view>
    </view>

    <PayChannelSheet
      :visible="showPayChannelSheet"
      :options="payChannelOptions"
      :paying="paying"
      :failure-message="payFailure?.message || ''"
      :show-recharge="!!payFailure && /余额不足/.test(payFailure.message)"
      @select="payWithChannel"
      @retry="retryPay"
      @recharge="goRechargeForPay"
      @close="closeChannelSheet"
    />

    <OrderAppealSheet
      :visible="showDispute"
      surface="result"
      :refund-mode="refundMode"
      :reason="disputeReason"
      :selected-label="selectedChip?.label ?? ''"
      :evidence="evidence"
      :dispute-loading="disputeLoading"
      :refund-loading="refundLoading"
      @close="closeDispute"
      @submit="submitAction"
      @update:reason="(v) => (disputeReason = v)"
      @clear="clearAppealText"
      @pick-chip="pickChip"
      @add-evidence="onAddEvidence"
      @remove-evidence="removeEvidence"
    />
  </view>
</template>

<script setup lang="ts">
import { onLoad, onPullDownRefresh, onShow, onUnload } from '@dcloudio/uni-app';
import {
  showError,
  showSuccess,
  showConfirm,
  requestOrderSubscribe,
  readSubscribeAck,
  markSubscribeAck,
  showSubscribeFeedback
} from '@/utils/notify';
import { computed, ref } from 'vue';
import { currentPayChannelLabelPlatform, payChannelLabel } from '@/utils/pay-channel-label';
import { consumerApi, type MarketingPopup } from '@/utils/consumer-api';
import { loadConsumerFlags } from '@/utils/feature-flags';
import { secureRandomToken } from '@/utils/secure-id';
import { absoluteImageUrl } from '@/utils/product-thumb';
import { isSafeCampaignPath, openCampaignPath } from '@/utils/campaign-path';
import { fmtMoney, formatDateTimeMinute, orderStatusLabel } from '@aicabinet/shared-uni/format';
import { parseQuery } from '@aicabinet/shared-uni/query';
import { isOrderTerminal, useAutoRefresh } from '@/composables/use-auto-refresh';
import type { OrderDetailDto } from '@aicabinet/shared-types';
import {
  applyChipToReason,
  DEFAULT_DISPUTE_CATEGORY,
  inferRestoreInventory,
  type DisputeReasonChip
} from '@/utils/dispute-form';
import {
  buildOrderRefundBody,
  canRefundOnResultPage,
  refundIntentFingerprint,
  resolveRefundClientId,
  resultOrderHeader,
  resultRefundConfirmContent
} from '@/utils/money-ui-contracts';
import {
  buildFileDisputeBody,
  seedDisputeForm,
  seedRefundForm,
  validateAppealForm
} from '@/utils/order-appeal';
import { consumerAppealErrorMessage } from '@/utils/dispute-copy';
import { createPopupSeenStore, todayKey } from '@/utils/popup-seen';
import { discountUnusedHint, refundChannelHint } from '@/utils/bill-copy';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import {
  pickAndUploadEvidence,
  evidenceFileIds,
  removeEvidenceAt,
  type LocalEvidence
} from '@/utils/dispute-evidence';
import OrderAppealSheet from '@/components/order-appeal-sheet.vue';
import { useOrderPay } from '@/composables/use-order-pay';
import PayChannelSheet from '@/components/pay-channel-sheet.vue';
import { buildRechargeUrl } from '@/utils/open-funnel';

const loading = ref(true);
const error = ref('');
/**
 * 入口问题分型（决定错误态给不给「重试」，MA-501 同族判据）：缺参数 / 服务端 404 时
 * 重试读的还是同一个参数 ⇒ 不给「重试」，只留「回首页 / 查看订单」。
 */
const errorUnrecoverable = ref(false);
const errorHint = computed(() =>
  errorUnrecoverable.value
    ? '入口没有带订单编号，或该订单已不存在，请到订单列表查看'
    : '请检查网络后重试'
);
// 后端还在识别/生成账单：不是错误，本页会自动轮询跟进（见 useAutoRefresh）
const recognizing = ref(false);
/**
 * 轮询已到 180s 上限（2026-12-15 审查 P1-7）：useAutoRefresh 到点静默停表，
 * 原页面仍写着「本页会自动刷新」⇒ 用户以为会自己好。必须显式改口并给手动刷新。
 */
const pollExpired = ref(false);
/** 401（登录态失效）：错误态改给「去登录」，不再给必然再 401 的「重试」。 */
const needsLogin = ref(false);
let pollExpiryTimer: ReturnType<typeof setTimeout> | null = null;

function startPollExpiryTimer() {
  if (pollExpiryTimer) clearTimeout(pollExpiryTimer);
  pollExpired.value = false;
  pollExpiryTimer = setTimeout(() => {
    pollExpired.value = true;
  }, 180_000);
}
const order = ref<OrderDetailDto | null>(null);
const statusLabel = ref('');

/**
 * CB-082：关门后活动弹窗。与开门前弹窗互斥（后台配置端保证）；
 * 同一活动每天最多弹一次，失败静默不影响账单页。
 */
const afterClosePopup = ref<MarketingPopup | null>(null);
const popupVisible = ref(false);
const popupImageUrl = computed(() => absoluteImageUrl(afterClosePopup.value?.imageUrl));
const POPUP_SEEN_PREFIX = 'promoPopupAfterCloseSeen:';
/**
 * R2-C6：与开门前弹窗同族 —— 原先「一个活动一个 storage 键」，只写不删。
 * 统一走 utils/popup-seen（单个有界 map + 旧前缀键迁移），两处弹窗共用一份实现。
 */
const popupSeen = createPopupSeenStore(POPUP_SEEN_PREFIX);
let popupChecked = false;

// MA-579：日期键统一由 utils/popup-seen 的 todayKey 提供（东八区，且与写入侧同一份实现）

const popupImageLoaded = ref(false);
async function maybeShowAfterClosePopup(device?: string) {
  if (popupChecked) return;
  try {
    const list = await consumerApi.marketingPopups('POPUP_AFTER_CLOSE', device || undefined);
    popupChecked = true;
    const popup = (list || [])[0];
    if (!popup?.imageUrl) return;
    if (popupSeen.seenDay(popup.activityId) === todayKey()) return;
    afterClosePopup.value = popup;
    popupImageLoaded.value = false;
    popupVisible.value = true;
    reportPopup('POPUP_AFTER_CLOSE', popup.activityId, 'IMPRESSION');
  } catch {
    // 弹窗失败静默
  }
}

function reportPopup(
  position: 'POPUP_BEFORE_OPEN' | 'POPUP_AFTER_CLOSE',
  activityId: number,
  eventType: 'IMPRESSION' | 'CLICK'
) {
  // 关门后弹窗此时通常已登录，但仍统一走队列：入口只有一条，避免将来又出现直连路径。
  consumerApi.reportPlacementEvent({ position, activityId, eventType });
}

function closeAfterClosePopup() {
  if (afterClosePopup.value && popupImageLoaded.value) {
    popupSeen.markSeen(afterClosePopup.value.activityId);
  }
  popupVisible.value = false;
}

function onAfterClosePopupTap() {
  const target = afterClosePopup.value?.ctaPath;
  const navigable = !!target && isSafeCampaignPath(target);
  if (navigable && afterClosePopup.value) {
    reportPopup('POPUP_AFTER_CLOSE', afterClosePopup.value.activityId, 'CLICK');
  }
  closeAfterClosePopup();
  if (navigable && target) openCampaignPath(target);
}
const orderHeader = computed(() =>
  resultOrderHeader(order.value?.status, order.value?.totalAmountCents)
);
const statusTone = computed(() => orderHeader.value.tone);
const statusIcon = computed(() => orderHeader.value.icon);
const headerTitle = computed(() => orderHeader.value.title);
/** 零元提示只对已知成功态成立，未知/失败状态不得宣称「未产生扣款」 */
const showZeroHint = computed(
  () => statusTone.value === 'ok' && validCents(order.value?.totalAmountCents) === 0
);
/** 金额字段校验：缺失/非法 = 未知（—），不得 fmtMoney 假 ¥0.00 */
function validCents(raw: unknown): number | null {
  if (raw == null) return null;
  const v = Number(raw);
  return Number.isSafeInteger(v) && v >= 0 ? v : null;
}
function centsText(raw: unknown): string {
  const v = validCents(raw);
  return v == null ? '—' : fmtMoney(v);
}
function lineQtyText(raw: unknown): string {
  const v = Number(raw);
  return Number.isSafeInteger(v) && v > 0 ? String(v) : '—';
}
const amountText = computed(() => centsText(order.value?.totalAmountCents));
const amountLabel = computed(() => {
  const s = String(order.value?.status || '').toUpperCase();
  if (s === 'PENDING' || s === 'UNPAID') return '应付金额';
  if (s === 'PAID' || s === 'COMPLETED' || s === 'PARTIAL_REFUNDED') return '实付金额';
  return '订单金额';
});
// 模板直接引用（v-if="sessionId && …"）：必须是 ref，普通 let 赋值不触发重渲染
const sessionId = ref('');
/** 入口参数快照：重试/刷新/登录回跳都以它为准，加载失败时订单还没落页也不丢单号 */
const entryOrderId = ref('');
const entrySessionId = ref('');
let loadedKey = '';
/** 加载序号：入口切换/刷新竞态时只有最新一轮能写页面 */
let loadSeq = 0;
/** 全额退款幂等键 + 意图指纹（声明前置，bootstrap 入口切换时要清，防 TDZ） */
const refundClientId = ref('');
const refundClientFingerprint = ref('');
const deviceId = ref('');
const showDispute = ref(false);
const refundMode = ref(false);
const disputeReason = ref('');
const disputeLoading = ref(false);
const refundLoading = ref(false);
const disputeFiled = ref(false);
const refundDone = ref(false);
const selectedCategory = ref('USER_APPEAL');
const selectedChip = ref<DisputeReasonChip | null>(null);
const evidence = ref<LocalEvidence[]>([]);

const canRefundNow = computed(() =>
  canRefundOnResultPage({
    status: order.value?.status,
    orderId: order.value?.orderId,
    refundDone: refundDone.value,
    disputeFiled: disputeFiled.value,
    totalAmountCents: order.value?.totalAmountCents,
    refundPolicy: order.value?.refundPolicy
  })
);

/**
 * 待支付单可补缴（PENDING = 结算单待支付，UNPAID = 另一类应付单；与订单详情页同判据）。
 */
const {
  paying,
  payNow,
  payChannelOptions,
  showChannelSheet: showPayChannelSheet,
  payFailure,
  payWithChannel,
  retryPay,
  closeChannelSheet
} = useOrderPay();
const reopenLabel = computed(() =>
  deviceId.value || order.value?.deviceId ? '再次开门' : '回首页'
);
function goRechargeForPay() {
  closeChannelSheet();
  uni.navigateTo({
    url: buildRechargeUrl({ deviceId: deviceId.value || order.value?.deviceId })
  });
}
const canPayNow = computed(() => {
  const s = String(order.value?.status || '').toUpperCase();
  return (s === 'PENDING' || s === 'UNPAID') && !!order.value?.orderId;
});
function onPayNow() {
  void payNow(String(order.value?.orderId || ''), { onPaid: () => refreshQuietly() });
}

const payChannelText = computed(() => {
  const ch = String(order.value?.payChannel || '').toUpperCase();
  if (!ch) return '';
  return payChannelLabel(ch, '');
});

const discountHint = computed(() => {
  // 后端 couponDiscountCents 为 primitive int（无券恒 0），必须 > 0 才算有券
  const hasCoupon = Number(order.value?.couponDiscountCents ?? 0) > 0;
  const hasMember = Number(order.value?.memberDiscountCents ?? 0) > 0;
  if (hasCoupon && hasMember) return '已自动抵扣会员价与优惠券';
  if (hasMember) return '已享受会员优惠';
  if (hasCoupon) return '已自动选用最优优惠券';
  return '';
});

/**
 * MA-029（2026-11-02）：优惠拆解的基准是「原价毛额」gross（全部优惠前），与订单详情页
 * （MA-024）同口径。会员折扣自本批起真实入账 `memberDiscountCents`，而它已经在单价里减过
 * 一次 ⇒ 若基准仍用 `originalAmountCents`（会员折后的行合计），本页会出现
 * 「3.43 − 会员 0.07 − 活动 1.00 ≠ 实付 2.43」这种用户自己算不平的行。
 * gross 缺失（老单/异常）时退回 `originalAmountCents`，不显示 0。
 */
const baseCents = computed(() => {
  const o = order.value;
  if (!o) return 0;
  const gross = Math.max(0, Number(o.grossAmountCents ?? 0));
  if (gross > 0) return gross;
  return Math.max(0, Number(o.originalAmountCents ?? 0));
});
const discountUnusedText = computed(() =>
  discountUnusedHint({
    grossCents: baseCents.value,
    totalCents: order.value?.totalAmountCents,
    memberDiscountCents: order.value?.memberDiscountCents,
    activityDiscountCents: order.value?.activityDiscountCents,
    couponDiscountCents: order.value?.couponDiscountCents
  })
);
const refundHintText = computed(() =>
  refundChannelHint(order.value?.payChannel, currentPayChannelLabelPlatform())
);

function formatPayTime(t?: string) {
  return formatDateTimeMinute(t, '暂无');
}

function refundCents(o?: OrderDetailDto | null) {
  if (!o) return 0;
  // M-6：只信服务端 refundedCents
  const n = Number(o.refundedCents ?? 0);
  return Number.isFinite(n) && n > 0 ? n : 0;
}

function refundInfoText(o?: OrderDetailDto | null) {
  if (!o) return '';
  const status =
    o.status === 'PARTIAL_REFUNDED'
      ? '部分退款'
      : o.status === 'REFUNDED'
        ? '已退款'
        : '有退款记录';
  const cents = refundCents(o);
  const amount = cents > 0 ? ` ${fmtMoney(cents)}` : '';
  const time = o.refundedAt ? ` · ${formatPayTime(o.refundedAt)}` : '';
  return `${status}${amount}${time}`;
}

function currentPageOptions(): Record<string, string> {
  const pages = getCurrentPages();
  const cur = pages[pages.length - 1] as { options?: Record<string, string> } | undefined;
  return cur?.options || {};
}

// ── 账单通知订阅（2026-10-24 审计留置②收口）──────────────────────────
// 微信 requestSubscribeMessage 要求在用户点击上下文中调用才稳定弹窗；
// 原挂在 index.vue 关门结算异步链上，部分基础库版本会静默失败。
// 平台门控沿用 messages.vue 的 M-P2-14 口径：编译期判定，H5 不展示入口。
let isMpWeixin = false;
// #ifdef MP-WEIXIN
isMpWeixin = true;
// #endif
const subscribeTmplId = ref('');
const subscribeAcked = ref(false);
const subscribing = ref(false);
const showSubscribeEntry = computed(
  () => isMpWeixin && !!subscribeTmplId.value && !subscribeAcked.value
);

async function loadSubscribeTemplateId() {
  // 2026-12-10 §22 P3：改走 loadConsumerFlags() 共享缓存（命中即零请求；失败回空表 ⇒ 无模板，
  // 订阅是增益功能、不阻断结果页主流程）
  // 2026-12-11 审阅 P2：本页与充值页同属资金面，取新鲜值（force 自带 10s 节流）
  const cfg = await loadConsumerFlags({ force: true });
  subscribeTmplId.value = String(cfg?.wechatSubscribeTemplateId || '').trim();
  subscribeAcked.value = readSubscribeAck(subscribeTmplId.value);
}

async function onSubscribeBill() {
  // F4 在途门闩：一次性弹窗入口，防双击连发
  if (!subscribeTmplId.value || subscribing.value) return;
  subscribing.value = true;
  try {
    const result = await requestOrderSubscribe([subscribeTmplId.value]);
    for (const item of result.items) {
      if (item.status === 'accept') markSubscribeAck(item.tmplId);
    }
    subscribeAcked.value = result.items.some(
      (item) => item.tmplId === subscribeTmplId.value && item.status === 'accept'
    );
    showSubscribeFeedback(result, '账单提醒已开启');
  } catch {
    showError('订阅失败，请重试');
  } finally {
    subscribing.value = false;
  }
}

onLoad((opts) => {
  startPollExpiryTimer();
  void bootstrap(opts as Record<string, string>);
  void loadSubscribeTemplateId();
});

onUnload(() => {
  if (pollExpiryTimer) clearTimeout(pollExpiryTimer);
  pollExpiryTimer = null;
});

let pageShowCount = 0;
onShow(() => {
  // H5 同页换 query 时 onLoad 不重跑；微信 onShow 无入参，空 query 不得冲掉入口单号
  const merged = { ...readHashQuery(), ...currentPageOptions() };
  const hasEntry = Boolean(String(merged.sessionId || merged.orderId || '').trim());
  if (!hasEntry && !entryOrderId.value && !entrySessionId.value) return;
  pageShowCount += 1;
  // C-04：useAutoRefresh 每次 onShow 都会重置计时起点，本页的「已停止自动刷新」计时器必须同步重置，
  // 否则切后台再回来文案会说已停止、实际仍在轮询。
  startPollExpiryTimer();
  // 首屏由 onLoad 负责（同刻再拉一次纯属重复请求）；此后每次回到本页都必须重新拉，
  // 否则会一直显示进页那一刻的快照 —— bootstrap 的 loadedKey 早退会把刷新整个挡掉。
  if (pageShowCount === 1) return;
  if (hasEntry) {
    const nextKey = `${String(merged.orderId || '').trim()}|${String(merged.sessionId || '').trim()}`;
    if (nextKey !== loadedKey) {
      void bootstrap(merged);
      return;
    }
  }
  void refreshQuietly();
});

// 后端结果是异步到达的（识别 → 落单 → 审核 → 扣款）：未到终态就每 3 秒静默跟进一次，
// 用户不必手动下拉；进入终态 / 切到后台 / 超过 3 分钟自动停表。
useAutoRefresh({
  intervalMs: 3000,
  load: refreshQuietly,
  // 缺参/404/401 已确定取不到：停表，不每 3s 重打必然失败的请求（与详情/争议页同口径）
  shouldContinue: () =>
    !errorUnrecoverable.value && !needsLogin.value && !isOrderTerminal(order.value?.status),
  maxDurationMs: 180_000,
  // loading 中（bootstrap 在途）不得轮询：refreshQuietly 会 ++loadSeq 使 bootstrap 的
  // finally 因 seq 过期不再清 loading，整页卡死「加载中」（2026-12-28）
  canRefresh: () =>
    !loading.value &&
    !showDispute.value &&
    !disputeLoading.value &&
    !refundLoading.value &&
    !paying.value
});

onPullDownRefresh(() => {
  void refreshQuietly().finally(() => uni.stopPullDownRefresh());
});

function readHashQuery(): Record<string, string> {
  // #ifdef H5
  try {
    const hash = globalThis.location.hash || '';
    const q = hash.includes('?') ? hash.slice(hash.indexOf('?') + 1) : '';
    const params = parseQuery(q);
    return {
      sessionId: params.sessionId || '',
      orderId: params.orderId || ''
    };
  } catch {
    return {};
  }
  // #endif
  // #ifndef H5
  return {};
  // #endif
}

async function bootstrap(opts?: Record<string, string>, force = false) {
  // 显式入口参数只认本次传入，绝不回落旧单/旧会话（旧实现入口变了仍加载旧 orderId）；
  // 无参调用（重试/手动刷新）用入口快照，加载失败订单未落页也不丢单号。
  const nextOrder = opts ? String(opts.orderId || '').trim() : entryOrderId.value;
  const nextSession = opts ? String(opts.sessionId || '').trim() : entrySessionId.value;
  const key = `${nextOrder}|${nextSession}`;
  if (!nextOrder && !nextSession) {
    loadSeq += 1;
    entryOrderId.value = '';
    entrySessionId.value = '';
    sessionId.value = '';
    order.value = null;
    deviceId.value = '';
    error.value = '找不到这笔账单';
    errorUnrecoverable.value = true;
    loading.value = false;
    return;
  }
  if (!force && key === loadedKey && (order.value || error.value)) {
    // 已有画面可看：清掉可能残留的 loading，否则 canRefresh 排除 loading 后轮询永不恢复
    loading.value = false;
    return;
  }
  const entryChanged = key !== loadedKey;
  loadedKey = key;
  entryOrderId.value = nextOrder;
  entrySessionId.value = nextSession;
  const seq = ++loadSeq;
  if (entryChanged) {
    // 入口变：清订单/柜机/会话/申诉与退款意图，旧柜残留不得带到新单
    order.value = null;
    deviceId.value = '';
    statusLabel.value = '';
    recognizing.value = false;
    disputeFiled.value = false;
    refundDone.value = false;
    showDispute.value = false;
    refundMode.value = false;
    disputeReason.value = '';
    selectedCategory.value = DEFAULT_DISPUTE_CATEGORY;
    selectedChip.value = null;
    evidence.value = [];
    refundClientId.value = '';
    refundClientFingerprint.value = '';
    popupChecked = false;
    afterClosePopup.value = null;
    popupVisible.value = false;
    pollExpired.value = false;
    startPollExpiryTimer();
  }
  sessionId.value = nextSession;
  error.value = '';
  errorUnrecoverable.value = false;
  needsLogin.value = false;
  loading.value = true;
  if (nextOrder) {
    await loadByOrderId(nextOrder, seq);
    return;
  }
  await loadBySession(nextSession, seq);
}

/** 把订单快照写进视图状态（唯一入口，避免三处各自维护导致状态分叉） */
function applyOrderSnapshot(next: OrderDetailDto) {
  order.value = next;
  error.value = '';
  // 拉取成功即证明登录态与订单都有效：清掉旧的 401/404 标记，否则 shouldContinue
  // 仍按 needsLogin 停表，登录回来后非终态订单再也不会自动刷新
  needsLogin.value = false;
  errorUnrecoverable.value = false;
  recognizing.value = false;
  statusLabel.value = orderStatusLabel(next?.status);
  if (next?.orderId) entryOrderId.value = String(next.orderId);
  if (next?.sessionId) {
    sessionId.value = next.sessionId;
    entrySessionId.value = next.sessionId;
  }
  // deviceId 已在入口切换时清空；快照没带柜机时保留本入口会话查到的柜机，不串旧柜
  deviceId.value = next?.deviceId || deviceId.value;
  if (next?.status === 'DISPUTED') disputeFiled.value = true;
  if (next?.status === 'REFUNDED') {
    refundDone.value = true;
    disputeFiled.value = true;
  }
  // 账单已出（终态）才弹「关门后」活动窗，避免在识别中途打断
  if (isOrderTerminal(next?.status)) {
    void maybeShowAfterClosePopup(next?.deviceId || deviceId.value);
  }
}

async function loadBySession(sid: string, seq: number) {
  try {
    // A7 快赢（2026-12-24）：会话与会话订单两查并行（原串行多等一趟 RTT）。
    // 手写 settle 而非 Promise.allSettled，避开老基础库兼容风险；错误口径不变：
    // 订单 404（ORDER_NOT_FOUND，未落单）才算识别中，401/5xx 落错误态（§22 P3）。
    const settle = <T,>(p: Promise<T>) =>
      p.then(
        (value) => ({ ok: true as const, value }),
        (e: unknown) => ({ ok: false as const, e })
      );
    const [sessResult, orderResult] = await Promise.all([
      settle(consumerApi.getSession(sid)),
      settle(consumerApi.getSessionOrder(sid))
    ]);
    if (seq !== loadSeq) return;
    if (sessResult.ok) {
      deviceId.value = sessResult.value.deviceId || '';
      const sessState = String(sessResult.value.state || '').toUpperCase();
      if (
        (sessState === 'FAILED' || sessState === 'CANCELLED') &&
        !(orderResult.ok && orderResult.value?.orderId)
      ) {
        recognizing.value = false;
        errorUnrecoverable.value = true;
        error.value = sessState === 'CANCELLED' ? '本次开门已取消' : '本次购物未完成';
        return;
      }
    }
    if (orderResult.ok && orderResult.value?.orderId) {
      // 校验响应属于当前入口会话，迟到/串单响应不得落页
      const respSession = String(orderResult.value.sessionId || '').trim();
      if (respSession && respSession !== sid) return;
      applyOrderSnapshot(orderResult.value);
      return;
    }
    if (!sessResult.ok) {
      // mp 请求层把 HTTP 状态码挂在 e.status 上；404 ⇒ 会话不存在，重试必然再 404
      const e = sessResult.e;
      errorUnrecoverable.value = (e as { status?: number } | null)?.status === 404;
      needsLogin.value = (e as { status?: number } | null)?.status === 401;
      error.value = e instanceof Error ? e.message : '加载失败';
      return;
    }
    if (!orderResult.ok) {
      const e = orderResult.e;
      if ((e as { status?: number } | null)?.status === 404) {
        recognizing.value = true;
      } else {
        errorUnrecoverable.value = false;
        needsLogin.value = (e as { status?: number } | null)?.status === 401;
        error.value = e instanceof Error ? e.message : '加载失败';
      }
      return;
    }
    // 后端识别/结算还没落单：不是错误，交给轮询跟进，别渲染成「加载失败」
    recognizing.value = true;
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

async function loadByOrderId(oid: string, seq: number) {
  try {
    const next = await consumerApi.getOrder(oid);
    if (seq !== loadSeq) return;
    if (next?.orderId && String(next.orderId) !== oid) return;
    applyOrderSnapshot(next);
  } catch (e) {
    if (seq !== loadSeq) return;
    errorUnrecoverable.value = (e as { status?: number }).status === 404;
    needsLogin.value = (e as { status?: number }).status === 401;
    error.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

/** 错误态的「重试」：用入口快照强制重走 bootstrap（订单未落页也不丢单号） */
function retryLoad() {
  void bootstrap(undefined, true);
}

/**
 * 静默重拉：不置 loading、普通失败不弹提示（401 除外，见 catch）。
 * 供「轮询」与「重新回到本页」使用 —— 后端的处理结果到了，页面自己跟上。
 */
async function refreshQuietly() {
  const seq = ++loadSeq;
  const oid = String(entryOrderId.value || order.value?.orderId || '').trim();
  const sid = String(entrySessionId.value || sessionId.value || '').trim();
  try {
    if (oid) {
      const next = await consumerApi.getOrder(oid);
      if (seq !== loadSeq) return;
      if (next?.orderId && String(next.orderId) !== oid) return;
      applyOrderSnapshot(next);
      return;
    }
    if (!sid) return;
    const found = await consumerApi.getSessionOrder(sid);
    if (seq !== loadSeq) return;
    if (found?.orderId) {
      const respSession = String(found.sessionId || '').trim();
      if (respSession && respSession !== sid) return;
      applyOrderSnapshot(found);
    }
  } catch (e) {
    if (seq !== loadSeq) return;
    const status = (e as { status?: number } | null)?.status;
    // 已有订单快照时普通刷新失败保留订单（退款后回读失败尤其不能把订单打成错误态）；
    // 入口单号仍在，下次轮询/手动刷新可继续跟进。但 401 是登录态失效，吞掉会让用户
    // 停在过期快照上、轮询每 3s 重打必然 401 的请求且永远不给登录入口（2026-12-28）：
    // 401 必须落错误态（needsLogin ⇒「去登录」且 shouldContinue 停表）。
    if (order.value && status !== 401) return;
    // C-09：仅会话单 404（订单尚未生成）视为「识别中」；401/5xx 必须落错误态，
    // 不能静默吞掉让用户长期停在「账单生成中」。
    if (!oid && status === 404) {
      // 订单未落单也可能是会话已失败/取消：查会话终态，避免永久「账单生成中」
      try {
        const sess = await consumerApi.getSession(sid);
        if (seq !== loadSeq) return;
        const sessState = String(sess?.state || '').toUpperCase();
        if (sessState === 'FAILED' || sessState === 'CANCELLED') {
          recognizing.value = false;
          errorUnrecoverable.value = true;
          error.value = sessState === 'CANCELLED' ? '本次开门已取消' : '本次购物未完成';
        }
      } catch (sessErr) {
        if (seq !== loadSeq) return;
        // 会话查询 401 同样不得吞：否则永久停在「账单生成中」且轮询一直打 401
        if ((sessErr as { status?: number } | null)?.status === 401) {
          recognizing.value = false;
          errorUnrecoverable.value = false;
          needsLogin.value = true;
          error.value = sessErr instanceof Error ? sessErr.message : '登录已过期，请重新登录';
        }
        /* 其余会话查询失败保留识别中，下次轮询再判 */
      }
      return;
    }
    recognizing.value = false;
    errorUnrecoverable.value = status === 404;
    needsLogin.value = status === 401;
    error.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    // 自愈 loading（2026-12-28）：本函数 ++loadSeq 后，bootstrap 的 finally 会因 seq
    // 过期不再清 loading；轮询已由 canRefresh 排除 loading，但 onShow 重进/下拉刷新/
    // 支付退款回读仍可抢跑。本轮仍是最新 seq 时必须清，否则整页卡死且重进页只走
    // 静默刷新、永远无法自愈；已有更新的加载在途（seq 已被顶掉）则不碰它的 loading。
    if (seq === loadSeq) loading.value = false;
  }
}

function openDispute() {
  if (disputeLoading.value || refundLoading.value || paying.value) return;
  const seed = seedDisputeForm();
  refundMode.value = seed.refundMode;
  disputeReason.value = seed.disputeReason;
  selectedCategory.value = seed.selectedCategory;
  selectedChip.value = seed.selectedChip;
  evidence.value = [];
  showDispute.value = true;
}

function openRefund() {
  if (disputeLoading.value || refundLoading.value || paying.value) return;
  const seed = seedRefundForm();
  refundMode.value = seed.refundMode;
  disputeReason.value = seed.disputeReason;
  selectedCategory.value = seed.selectedCategory;
  selectedChip.value = seed.selectedChip;
  evidence.value = [];
  showDispute.value = true;
}

function closeDispute() {
  if (refundLoading.value || disputeLoading.value) return;
  showDispute.value = false;
}

/**
 * v2（2026-10-08 用户实测否决旧交互）：快捷选项=单选快填+可点掉。
 * 旧版按 category 高亮（3 类 × 每类 2 条 ⇒ 点一条亮俩）且「；」追加永不取消。
 */
function pickChip(chip: DisputeReasonChip) {
  const wasSelected = selectedChip.value?.label === chip.label;
  if (wasSelected) {
    selectedChip.value = null;
    selectedCategory.value = DEFAULT_DISPUTE_CATEGORY;
  } else {
    selectedCategory.value = chip.category;
    selectedChip.value = chip;
  }
  disputeReason.value = applyChipToReason(disputeReason.value, chip, wasSelected);
}

/** 「清空」：仅清说明+取消选中（分类回落兜底）；证据图有独立删除流程，不在此清。 */
function clearAppealText() {
  disputeReason.value = '';
  selectedChip.value = null;
  selectedCategory.value = DEFAULT_DISPUTE_CATEGORY;
}

async function onAddEvidence() {
  evidence.value = await pickAndUploadEvidence(evidence.value, 5, (items) => {
    evidence.value = items;
  });
}

async function removeEvidence(idx: number) {
  const confirmed = await showConfirm({
    title: '删除图片',
    content: '确定删除这张申诉附图吗？',
    confirmText: '删除',
    cancelText: '保留'
  });
  if (!confirmed) return;
  evidence.value = removeEvidenceAt(evidence.value, idx);
}

async function submitAction() {
  if (refundMode.value) await submitRefund();
  else await submitDispute();
}

async function submitDispute() {
  if (disputeLoading.value || refundLoading.value) return;
  const reason = disputeReason.value.trim();
  if (!sessionId.value) {
    showError('缺少订单信息');
    return;
  }
  const formErr = validateAppealForm(reason, evidence.value, 'dispute');
  if (formErr) {
    showError(formErr);
    return;
  }
  disputeLoading.value = true;
  const sid = sessionId.value;
  try {
    await consumerApi.fileDispute(
      buildFileDisputeBody({
        sessionId: sid,
        reason,
        category: selectedCategory.value,
        evidenceFileIds: evidenceFileIds(evidence.value)
      })
    );
    if (sessionId.value !== sid) return;
    disputeFiled.value = true;
    showDispute.value = false;
    // 刷新订单状态，让页头切到「争议中」而不是仍显示购物完成；失败保留现有订单
    await refreshQuietly();
    showSuccess('申诉已提交');
  } catch (e) {
    if (sessionId.value !== sid) return;
    showError(consumerAppealErrorMessage(e, '提交失败'));
    await refreshQuietly();
  } finally {
    disputeLoading.value = false;
  }
}

/**
 * 全额退款的客户端幂等键（`clientRefundId`）。
 *
 * 2026-12-10 §22 P3：原先不带键，与订单详情页按行退款的幂等键口径不一致 ——
 * 「响应丢失 → 用户看到失败 → 再点一次」缺客户端幂等保护（服务端状态守卫兜底，但口径不统一）。
 * 语义与订单详情页一致：同一订单的同一次退款意图复用同一个键（重试=同一意图），成功才清。
 */
function ensureRefundClientId(oid: string, fingerprint: string) {
  const resolved = resolveRefundClientId(
    refundClientId.value
      ? { fingerprint: refundClientFingerprint.value, clientRefundId: refundClientId.value }
      : null,
    fingerprint,
    () => `${oid}-${Date.now()}-${secureRandomToken(6)}`
  );
  refundClientId.value = resolved.clientRefundId;
  refundClientFingerprint.value = fingerprint;
  return resolved.clientRefundId;
}

async function submitRefund() {
  // 入口第一行同步占门闩，覆盖确认弹窗/请求全程，防连点并发退款；与申诉互斥（同 submitDispute）
  if (refundLoading.value || disputeLoading.value) return;
  refundLoading.value = true;
  const oid = order.value?.orderId;
  try {
    const reason = disputeReason.value.trim();
    if (!oid) {
      showError('缺少订单编号');
      return;
    }
    const formErr = validateAppealForm(reason, evidence.value, 'refund');
    if (formErr) {
      showError(formErr);
      return;
    }
    const restoreInventory = inferRestoreInventory(reason, selectedChip.value);
    const evidenceIds = evidenceFileIds(evidence.value);
    const confirmed = await showConfirm({
      title: '确认退款',
      content: resultRefundConfirmContent(restoreInventory, {
        // 退款额 = 服务端下发的当前净实付（结果页只有首次全额退，与上方实付卡片是同一个数），前端不自算
        refundAmountCents: order.value?.totalAmountCents,
        // 字典解析不出渠道（含 UNKNOWN）就不带括号，不在弹窗里写「未知」
        payChannelLabel: order.value?.payChannel === 'UNKNOWN' ? '' : payChannelText.value
      }),
      confirmText: '确认退款'
    });
    if (!confirmed) return;
    if (order.value?.orderId !== oid) {
      showError('订单已切换，请重新确认退款');
      return;
    }
    const fingerprint = refundIntentFingerprint({
      orderId: oid,
      scope: 'FULL',
      lines: [],
      reason,
      restoreInventory
    });
    const result = await consumerApi.refundOrder(
      oid,
      buildOrderRefundBody({
        reason,
        evidenceFileIds: evidenceIds,
        restoreInventory,
        clientRefundId: ensureRefundClientId(oid, fingerprint)
      })
    );
    // 🔴 2026-11-10 审计 P1-8：原实现只置本地标记不拉快照 ⇒ 页面显示「已退款」，
    // 但 refundedCents/refundedAt 还是退款前的值。回读失败保留现有订单（refreshQuietly 口径）。
    if (order.value?.orderId !== oid) return;
    await refreshQuietly();
    if (order.value?.orderId !== oid) return;
    // 退款成功 ⇒ 清幂等键：下一次退款是新意图
    refundClientId.value = '';
    refundClientFingerprint.value = '';
    refundDone.value = true;
    disputeFiled.value = true;
    showDispute.value = false;
    const nextStatus = String(order.value?.status || '');
    statusLabel.value =
      nextStatus === 'REFUNDED' || nextStatus === 'PARTIAL_REFUNDED'
        ? orderStatusLabel(nextStatus)
        : '已退款';
    showSuccess(result.message || '退款成功');
  } catch (e) {
    if (order.value?.orderId !== oid) return;
    showError(consumerAppealErrorMessage(e, '退款失败'));
    await refreshQuietly();
  } finally {
    refundLoading.value = false;
  }
}

function continueShop() {
  const id = deviceId.value || order.value?.deviceId;
  if (id) {
    uni.setStorageSync('browse_device_id', id);
    uni.setStorageSync('last_device_id', id);
  }
  uni.switchTab({ url: '/pages/index/index' });
}

/** A13：再次开门直达开门（首页 reopen 自动续开机制），不绕道浏览价目。 */
function reopenShopDirect() {
  const id = deviceId.value || order.value?.deviceId;
  if (id) {
    uni.setStorageSync('reopen_device_id', id);
    uni.setStorageSync('last_device_id', id);
  }
  uni.switchTab({ url: '/pages/index/index' });
}

function goHome() {
  uni.switchTab({ url: '/pages/index/index' });
}

function goOrders() {
  uni.switchTab({ url: '/pages/orders/orders' });
}

/**
 * 2026-12-15 审查 P1-7：登录引导。401 时原先只有「重试」，而重试读的还是同一张过期票据 ⇒
 * 永远同一个 401，用户被困在错误态。
 */
function goLogin() {
  // A14 快赢（2026-12-24）：回跳带原参数，登录后回本页不丢 sessionId/orderId
  const sid = entrySessionId.value || sessionId.value;
  const oid = entryOrderId.value || order.value?.orderId || '';
  const qs = [
    sid ? `sessionId=${encodeURIComponent(sid)}` : '',
    oid ? `orderId=${encodeURIComponent(oid)}` : ''
  ]
    .filter(Boolean)
    .join('&');
  const target = qs ? `/pages/result/result?${qs}` : '/pages/result/result';
  uni.navigateTo({
    url: '/pages/login/login?redirect=' + encodeURIComponent(target)
  });
}

/** 轮询到点后的手动刷新：清掉已加载标记重走一遍 bootstrap（否则同键短路）。 */
function manualRefresh() {
  pollExpired.value = false;
  startPollExpiryTimer();
  void bootstrap(undefined, true);
}

function goHelp() {
  uni.navigateTo({ url: '/pages/help/help' });
}
</script>

<style scoped>
.page-root {
  min-height: 100%;
  background: var(--card-bg);
  box-sizing: border-box;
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
.status-header.tone-warn {
  background: linear-gradient(135deg, #f9f1eb, var(--white));
}
.status-header.tone-refund {
  background: linear-gradient(135deg, var(--info-soft), var(--white));
}
.status-header.tone-pending {
  background: linear-gradient(135deg, var(--warning-soft), var(--white));
}
.status-header.tone-unknown {
  background: linear-gradient(135deg, var(--warning-soft), var(--white));
}
.status-header.tone-muted {
  background: linear-gradient(135deg, var(--color-border-subtle), var(--white));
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
  background: linear-gradient(135deg, var(--accent-orange), var(--warning));
}
.status-header.tone-refund .status-icon {
  background: linear-gradient(135deg, var(--info), var(--info));
}
.status-header.tone-pending .status-icon {
  background: linear-gradient(135deg, var(--warning), var(--warning));
}
.status-header.tone-muted .status-icon {
  background: linear-gradient(135deg, var(--text-muted), var(--text-subtle));
}
.status-copy {
  flex: 1;
  min-width: 0;
}
.status-title {
  font-size: var(--font-size-xl);
  font-weight: 700;
  color: var(--color-text-primary);
  display: block;
}
.status-detail {
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  display: block;
  margin-top: 4rpx;
}
.amount-card {
  text-align: center;
  margin: 20rpx var(--page-gutter) 18rpx;
  padding: 34rpx;
  border-radius: var(--radius-card);
  box-shadow: none;
  border: 1rpx solid var(--color-border-subtle);
}
.amount-label {
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  display: block;
}
.amount {
  font-size: 66rpx;
  font-weight: 800;
  /* 实付金额中性深色（2026-12-05 用户拍板，CB-095）：与订单详情同口径，层级靠字号字重 */
  color: var(--text-primary);
  letter-spacing: -2rpx;
  display: block;
  margin-top: 4rpx;
}
.pay-channel {
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  display: block;
  margin-top: 12rpx;
}
.zero-hint {
  font-size: var(--font-size-caption);
  color: var(--text-subtle);
  display: block;
  margin-top: 12rpx;
}
.balance-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  border-radius: var(--radius-card);
}
.balance-caption {
  display: block;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.balance-number {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-lg);
  color: var(--text-muted);
}
.balance-number.strong {
  color: var(--brand-wx);
  font-weight: 700;
}
.balance-arrow {
  color: var(--text-subtle);
}
.trial-note {
  width: 100%;
  margin-top: 18rpx;
  padding-top: 14rpx;
  border-top: 1rpx solid var(--card-border);
  font-size: var(--font-size-sm);
  color: var(--warning);
}
.section-title {
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
  display: block;
  margin-bottom: 12rpx;
}
.line {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--gap-sm);
  padding: 18rpx 0;
  border-bottom: 1px solid var(--color-border-subtle);
}
.line-thumb {
  width: 72rpx;
  height: 72rpx;
  border-radius: 12rpx;
  flex-shrink: 0;
}
.line-main {
  flex: 1;
  min-width: 0;
}
.line-name {
  display: block;
  color: var(--text-primary);
  font-weight: 600;
}
.line-unit {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.line-amt {
  /* 商品行金额是支出不是入账：中性深色，与订单详情商品行同口径（CB-095） */
  color: var(--text-primary);
  font-weight: 600;
  flex-shrink: 0;
}
.info-card {
  margin-top: 20rpx;
}
.info-row {
  display: flex;
  justify-content: space-between;
  gap: var(--gap-sm);
  padding: 12rpx 0;
  border-bottom: 1px solid var(--page-bg);
}
.info-row:last-child {
  border-bottom: none;
}
.info-label {
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  flex-shrink: 0;
}
.info-value {
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  text-align: right;
  word-break: break-all;
}
.info-value.warn {
  color: var(--warning);
}
/* 回到用户手里的钱是正向金额，与订单详情页同口径（CB-095） */
.info-value.pos {
  color: var(--color-pos);
  font-weight: 600;
}
.empty-lines {
  font-size: var(--font-size-body);
  color: var(--text-subtle);
}
.sum-row {
  display: flex;
  justify-content: space-between;
  padding: 14rpx 0 0;
  margin-top: var(--gap-xs);
}
.sum-row.discount .sum-value {
  color: var(--warning);
  font-weight: 600;
}
.sum-row.points .sum-value {
  color: var(--brand);
  font-weight: 700;
}
.sum-label {
  font-size: var(--font-size-body);
  color: var(--text-muted);
}
.sum-value {
  font-size: var(--font-size-md);
  color: var(--text-primary);
  font-weight: 600;
}
.coupon-hint {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-sm);
  color: var(--warning);
}
.footer-actions {
  padding: 20rpx var(--page-gutter) 38rpx;
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: var(--gap-sm);
}
.footer-main {
  display: flex;
  flex-direction: column;
  gap: var(--gap-sm);
}
/* 两个次要入口并排；只剩一个时 flex:1 仍通栏，与改前一致 */
.footer-sub {
  display: flex;
  gap: var(--gap-sm);
}
/* 🔴 2026-12-14 二次修正（同订单详情）：包裹层不能 display:flex —— 加了之后 app-button
   宿主成 flex item、按内容收缩，宿主内 `.app-btn--block { width:100% }` 只剩内容宽度，
   两列看起来宽窄不一。去掉后宿主块级撑满格子（写法同 notify 的 .bind-action）。 */
.footer-cell {
  flex: 1 1 0;
  min-width: 88rpx;
}
.secondary-actions {
  display: flex;
  align-items: center;
  justify-content: center;
  flex-wrap: wrap;
  gap: var(--gap-xs);
  padding: 12rpx 0 var(--gap-xs);
}
.secondary-link {
  font-size: var(--font-size-body);
  color: var(--text-muted);
  padding: var(--gap-xs);
  /* 2026-12-14 热区可证：底部分支链接补最小两轴 */
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.secondary-link.warn {
  color: var(--warning);
}
.secondary-link.danger {
  color: var(--color-danger);
}
.secondary-dot {
  color: var(--text-subtle);
  font-size: var(--font-size-body);
}
.action-btn {
  margin: 0;
  min-height: 88rpx;
  height: 88rpx;
  line-height: 1.2;
  background: linear-gradient(135deg, var(--brand), var(--brand));
  color: var(--white);
  border-radius: var(--radius-pill);
  font-size: var(--font-size-xl);
  font-weight: 700;
  box-shadow: 0 10rpx 26rpx rgba(13, 148, 136, 0.22);
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  width: 100%;
  box-sizing: border-box;
}
.action-btn::after {
  border: none;
}
.ghost-btn {
  margin: 0;
  min-height: 88rpx;
  height: 88rpx;
  line-height: 1.2;
  background: var(--card-bg);
  color: var(--text-muted);
  border: 1rpx solid var(--color-border-subtle);
  border-radius: var(--radius-pill);
  font-size: var(--font-size-lg);
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  width: 100%;
  box-sizing: border-box;
}
.ghost-btn::after {
  border: none;
}
.ghost-btn.warn {
  color: var(--warning);
  border: 1rpx solid var(--warning-soft);
  background: #f9f1eb;
}
.ghost-btn.subtle {
  color: var(--text-subtle);
  font-size: var(--font-size-md);
}
.refund-btn {
  margin: 0;
  min-height: 88rpx;
  height: 88rpx;
  line-height: 1.2;
  background: var(--color-danger);
  color: var(--white);
  border-radius: var(--radius-control);
  font-size: var(--font-size-lg);
  font-weight: 600;
  border: none;
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  width: 100%;
  box-sizing: border-box;
}
.refund-btn::after {
  border: none;
}
.refund-submit {
  background: var(--color-danger);
}
.dispute-done {
  text-align: center;
  font-size: var(--font-size-body);
  color: var(--brand-wx);
  padding: var(--gap-xs) 0;
}
.btn-hover {
  opacity: 0.85;
}
.error-card {
  margin: var(--gap-md);
  padding: 40rpx 28rpx;
  text-align: center;
}
/* 后端尚未吐出账单（识别/结算中）：不是错误态，页面会自动轮询跟进 */
.pending-card {
  margin: var(--gap-md);
  padding: 64rpx var(--gap-lg);
  text-align: center;
}
.pending-icon {
  display: block;
  font-size: 56rpx;
  line-height: 1;
  color: var(--brand);
  opacity: 0.55;
}
.pending-title {
  display: block;
  margin-top: 20rpx;
  font-size: var(--font-size-lg);
  font-weight: 600;
  color: var(--text-primary);
}
.pending-detail {
  display: block;
  margin-top: 12rpx;
  font-size: var(--font-size-sm);
  line-height: 1.5;
  color: var(--text-muted);
}
/*
 * 块级按钮槽：小程序自定义组件默认 inline 级，而 .app-btn--block 宽 100%
 * ⇒ 两个相邻 app-button 会各自独占一行且零间距贴死（真机实测 gap=0）。
 * 原 `.error-card .action-btn/.ghost-btn` 想给组件内部节点定间距 —— 页面 scoped
 * 样式跨不过组件边界，是死规则，一并删除。
 */
.btn-slot {
  margin-top: 20rpx;
}

/* CB-082 关门后活动弹窗 */
.promo-popup-mask {
  position: fixed;
  inset: 0;
  z-index: 900;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(17, 24, 39, 0.55);
  padding: 60rpx 48rpx;
  box-sizing: border-box;
  /* 2026-12-14 热区可证：满屏遮罩补显式两轴 */
  width: 100%;
  min-height: 88rpx;
}
.promo-popup-card {
  position: relative;
  width: 100%;
  max-width: 640rpx;
  /* 2026-12-14 热区可证（宽度已有，补最小高度） */
  min-height: 88rpx;
  border-radius: var(--radius-card);
  overflow: hidden;
  background: var(--card-bg);
}
.promo-popup-img {
  display: block;
  width: 100%;
  /* 2026-12-14 热区可证（图片高度由宽高比撑开，补下限） */
  min-height: 88rpx;
}
.promo-popup-close {
  position: absolute;
  top: 12rpx;
  right: 16rpx;
  width: 48rpx;
  height: 48rpx;
  line-height: 44rpx;
  text-align: center;
  border-radius: 50%;
  background: rgba(17, 24, 39, 0.45);
  color: #ffffff;
  font-size: 32rpx;
}
/* 热区/视觉分离：本体 48rpx，可点范围扩到 92rpx（门禁口径 88rpx） */
.promo-popup-close::after {
  content: '';
  position: absolute;
  inset: -22rpx;
}
</style>
