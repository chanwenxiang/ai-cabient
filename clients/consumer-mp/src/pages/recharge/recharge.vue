<template>
  <view class="page-root">
    <app-nav-bar title="余额充值" />
    <view class="page-body">
      <view class="balance-card">
        <text class="bal-label">当前余额</text>
        <text class="bal-amount">{{ balanceYuan }}</text>
      </view>

      <view class="amount-grid">
        <view
          v-for="item in amounts"
          role="button"
          :key="item.value"
          class="amount-card"
          :class="{ selected: selectedAmountCents === item.value }"
          @click="selectAmount(item.value)"
        >
          <text class="amount-value">{{ fmtMoney(item.value) }}</text>
        </view>
      </view>

      <view class="custom-row">
        <text class="custom-label">自定义金额（元）</text>
        <input
          class="custom-input"
          type="digit"
          :value="customAmountYuan"
          placeholder="如 33.5"
          maxlength="8"
          @input="onCustomAmount"
        />
        <text v-if="customAmountError" class="custom-error">{{ customAmountError }}</text>
      </view>

      <!--
      「返回我的」上移到充值按钮**之前**（2026-10-08 用户指位置不对）：
      原先夹在「支付按钮组」与「充值记录」之间，读起来像**第三个支付操作**；
      位置维持「金额选择 → 返回我的 → 支付按钮」的约定。
      2026-12-05 UI 审查：ghost 描边形态仍比支付按钮抢眼，降为文字按钮 `variant="text"`。
    -->
      <view class="btn-slot btn-slot--back">
        <app-button variant="text" label="返回我的" @click="goBack" />
      </view>

      <!--
        🔴 相邻按钮必须各自包一层块级 view：小程序自定义组件默认 inline 级，
        而 .app-btn--block 宽度 100% ⇒ 两个 app-button 会各自独占一行且**零间距贴死**
        （真机实测 top/bottom 相接）。间距不能靠组件自身 margin —— 组件的内部节点
        选不中，兄弟选择器也跨不过组件边界。
      -->
      <!-- #ifndef MP-ALIPAY -->
      <view v-if="wechatPayLive || wechatRechargeEnabled" class="btn-slot">
        <app-button
          variant="wechat"
          :disabled="!selectedAmountCents || loading"
          :loading="loading"
          :label="
            loading
              ? '处理中…'
              : selectedAmountCents
                ? `${wechatPayLive ? '微信支付' : '微信充值'} ${fmtMoney(selectedAmountCents)}`
                : '微信充值'
          "
          @click="onWeChatRecharge"
        />
      </view>
      <!-- #endif -->
      <!--
        🔴 「体验充值」按钮的文案必须与「微信支付」明确区分（2026-10-08 用户反馈两个按钮看不明白）。
        成因：本按钮仅 `devTools && mockEnabled`（开发构建 + 后端 mock）才渲染，
        但它与上面真实「微信支付」按钮**视觉形态完全一致**、且原文案「确认充值 X 元」
        与「微信支付 X 元」句式几乎相同 ⇒ 在 dev 构建的页面上并排出现时，
        用户分不清哪个是真付款、哪个是联调模拟。
        改法：文案加「体验」前缀（`mock-recharge` 类名同步），并让 label 显式带上「联调」二字。
        ⚠️ 生产构建下本按钮**不渲染**（`isDevBuild=false` ⇒ `devTools=false`），
           不是漏删入口 —— 见 packages/shared-uni/src/runtime-flags.ts:10-16。
      -->
      <view v-if="devTools && mockEnabled" class="btn-slot">
        <app-button
          class="mock-recharge"
          :disabled="!selectedAmountCents || loading"
          :loading="loading"
          :label="
            loading
              ? '体验充值中…'
              : selectedAmountCents
                ? `体验充值 ${fmtMoney(selectedAmountCents)}`
                : '请选择金额'
          "
          @click="onRecharge"
        />
      </view>
      <!-- 支付宝充值仅保留在支付宝小程序；网页应用与 H5 充值已退役。 -->
      <!-- #ifdef MP-ALIPAY -->
      <view v-if="alipayPayLive || (devTools && alipayRechargeEnabled)" class="btn-slot">
        <app-button
          variant="alipay"
          :disabled="!selectedAmountCents || loading"
          :loading="loading"
          :label="
            loading
              ? '处理中…'
              : selectedAmountCents
                ? `${alipayPayLive ? '支付宝支付' : '支付宝充值'} ${fmtMoney(selectedAmountCents)}`
                : alipayPayLive
                  ? '支付宝支付'
                  : '支付宝充值'
          "
          @click="onAlipayRecharge"
        />
      </view>
      <!-- #endif -->

      <view
        v-if="
          !wechatPayLive && !wechatRechargeEnabled && !alipayPayLive && !(devTools && mockEnabled)
        "
        class="channel-hint"
      >
        <!-- #ifdef MP-ALIPAY -->
        <text>暂未开通在线充值，请联系现场运营或开通支付宝免密后免密开门。</text>
        <!-- #endif -->
        <!-- #ifndef MP-ALIPAY -->
        <text>暂未开通在线充值，请联系现场运营或开通微信支付分后免密开门。</text>
        <!-- #endif -->
      </view>
      <view v-else-if="devTools" class="channel-hint">
        <text v-if="paymentModeHint">{{ paymentModeHint }}</text>
        <!-- #ifdef MP-ALIPAY -->
        <text v-else-if="alipayPayLive">已配置支付宝支付商户。</text>
        <!-- #endif -->
        <!-- #ifndef MP-ALIPAY -->
        <text v-else-if="wechatPayLive">已配置微信支付商户。</text>
        <text v-else-if="wechatRechargeEnabled">微信通道为体验到账。</text>
        <!-- #endif -->
        <text v-if="mockEnabled"> 体验充值仅用于联调验证。</text>
      </view>
      <view v-else class="channel-hint">
        <!-- #ifdef MP-ALIPAY -->
        <text>余额可用于未开通免密时的开门兜底；推荐优先开通支付宝免密。</text>
        <!-- #endif -->
        <!-- #ifndef MP-ALIPAY -->
        <text>余额可用于未开通免密时的开门兜底；推荐优先开通微信支付分。</text>
        <!-- #endif -->
      </view>

      <view class="recharge-list">
        <view class="section-head">
          <text class="section-title">充值记录</text>
          <text v-if="pendingCount" role="button" class="cleanup" @click="cancelPendings"
            >清理 {{ pendingCount }} 笔待支付</text
          >
        </view>
        <view v-if="recordsLoading" class="empty">{{ UI_COPY.loading }}</view>
        <empty-state
          v-else-if="!visibleRecords.length"
          compact
          title="暂无充值记录"
          hint="充值成功后，到账明细会出现在这里"
        />
        <view v-for="r in visibleRecords" :key="r.orderId" class="record-row">
          <view>
            <text class="record-amount">{{ fmtMoney(r.amountCents ?? 0) }}</text>
            <view class="record-meta">
              <text class="record-channel">{{ channelText(r.channel) }}</text>
              <text class="record-id">{{ displayBizNo(r.orderId) }}</text>
              <text class="record-time">{{ formatTime(r.createdAt) }}</text>
              <text v-if="r.paidAt && r.status === 'PAID'" class="record-time"
                >到账 {{ formatTime(r.paidAt) }}</text
              >
            </view>
          </view>
          <view class="record-right">
            <text class="record-status" :class="r.status">{{ statusText(r.status) }}</text>
            <text
              v-if="r.status === 'PENDING'"
              role="button"
              aria-label="取消"
              class="cancel-link"
              @click="cancelOne(r.orderId)"
              >取消</text
            >
          </view>
        </view>
        <!-- G 静默截断提示（2026-10-24 缺陷类门禁）：visibleRecords 只取最近 20 条，
             与销售明细/消息中心同口径明示，避免用户以为看到全量 -->
        <view v-if="visibleRecords.length" class="list-caption">仅展示最近 20 条充值记录</view>
      </view>

      <!--
        2026-12-05 UI 审查：本页主题是充值，「申请退余额」从首屏主区块整体挪到页面底部，
        降为次要入口（提交按钮 danger → outline）；微信/支付宝支付按钮仍是本页唯一实心主动作。
      -->
      <view class="refund-entry">
        <text class="refund-title">申请退余额</text>
        <!-- #ifdef MP-ALIPAY -->
        <text class="refund-hint"
          >仅可退回仍对应支付宝充值的可用余额；审核通过后原路退回，一般 1–7 个工作日到账。</text
        >
        <!-- #endif -->
        <!-- #ifndef MP-ALIPAY -->
        <text class="refund-hint"
          >仅可退回仍对应微信/支付宝充值的可用余额；审核通过后原路退回，一般 1–7
          个工作日到账。</text
        >
        <!-- #endif -->
        <view class="refund-row">
          <input
            class="refund-input"
            type="digit"
            :value="refundYuan"
            placeholder="退款金额（元）"
            maxlength="8"
            @input="onRefundYuan"
          />
          <app-button
            variant="outline"
            compact
            :block="false"
            :disabled="refundBusy || !refundAmountCents"
            :loading="refundBusy"
            :label="refundBusy ? '提交中…' : '提交申请'"
            @click="onApplyRefund"
          />
        </view>
        <text v-if="refundError" class="custom-error">{{ refundError }}</text>
        <text v-if="refundLimitHint" class="refund-hint">{{ refundLimitHint }}</text>
        <view v-if="refundRequests.length" class="refund-list">
          <view v-for="r in refundRequests" :key="r.requestId" class="refund-item">
            <view>
              <text class="refund-amt">{{ fmtMoney(r.amountCents) }}</text>
              <text class="refund-meta"
                >{{ refundStatusLabel(r.status)
                }}{{ r.requestNo ? ` · ${displayBizNo(r.requestNo)}` : '' }}</text
              >
              <text v-if="r.reviewRemark || r.failReason" class="refund-remark">{{
                r.reviewRemark || r.failReason
              }}</text>
            </view>
            <view class="refund-right">
              <text class="refund-time">{{ formatRefundTime(r.createdAt) }}</text>
              <text v-if="r.refundedAt" class="refund-time done"
                >到账 {{ formatRefundTime(r.refundedAt) }}</text
              >
            </view>
          </view>
        </view>
      </view>

      <view v-if="devTools" class="note">体验充值不会产生真实扣款。</view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import {
  showError,
  showSuccess,
  showLongError,
  showConfirm,
  requestOrderSubscribe,
  subscribeFeedbackText,
  type SubscribeRequestResult
} from '@/utils/notify';
import { onShow } from '@dcloudio/uni-app';
import { consumerApi, ensureConsumerAuth } from '@/utils/consumer-api';
import { resumePendingRechargeIfAny, runAlipayRecharge, runWeChatRecharge } from '@/utils/recharge';
import { secureRandomToken } from '@/utils/secure-id';
import {
  displayBizNo,
  formatDateTimeMinute,
  fmtMoney,
  yuanToCents
} from '@aicabinet/shared-uni/format';
import { displayLabel } from '@aicabinet/shared-dict';
import type { RechargeOrderDto, BalanceRefundRequestDto } from '@aicabinet/shared-types';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import { buildBalanceRefundBody } from '@/utils/money-ui-contracts';
import {
  resolveMockEnabled,
  resolveSandboxRecharge,
  resolveWechatRechargeVisible,
  showDevTools
} from '@/utils/runtime-flags';

const devTools = showDevTools();

const amounts = [
  { value: 1000, text: '10' },
  { value: 2000, text: '20' },
  { value: 5000, text: '50' },
  { value: 10000, text: '100' },
  { value: 20000, text: '200' }
];

const balanceYuan = ref('0.00');
const selectedAmountCents = ref(2000);
const customAmountYuan = ref('');
const customAmountError = ref('');
const loading = ref(false);
const recordsLoading = ref(false);
const cancelling = ref(false);
const records = ref<RechargeOrderDto[]>([]);
const alipayRechargeEnabled = ref(false);
const wechatRechargeEnabled = ref(false);
const wechatPayLive = ref(false);
const alipayPayLive = ref(false);
const paymentModeHint = ref('');
const subscribeTmplId = ref('');
const mockEnabled = ref(false);
const refundYuan = ref('');
const refundAmountCents = ref(0);
const refundError = ref('');
const refundBusy = ref(false);
// 退款下限由后端公开配置下发；null=未取到，客户端不预检，交服务端裁决。
const refundMinCents = ref<number | null>(null);
// V343 幂等键：金额变化即视为新意图 ⇒ 重新生成；提交失败保留原键（重试=同一意图，服务端按
// (userId, idemKey) 重放去重），提交成功后金额清零触发 watch 自然换新键
const refundIdemKey = ref<string | null>(null);
watch(refundAmountCents, () => {
  refundIdemKey.value = secureRandomToken();
});
const refundRequests = ref<BalanceRefundRequestDto[]>([]);
// 上限由后端下发；0/非法值由后端回落默认，前端使用同一正数上限口径。
const rechargeMaxCents = ref(500_000);
const refundMaxCents = ref(500_000);
const refundLimitHint = computed(() => {
  const min = refundMinCents.value;
  if (min == null) return `单次申请不超过 ${fmtMoney(refundMaxCents.value)}`;
  return `单次申请 ${fmtMoney(min)}–${fmtMoney(refundMaxCents.value)}`;
});

const pendingCount = computed(() => records.value.filter((r) => r.status === 'PENDING').length);
const visibleRecords = computed(() =>
  records.value.filter((r) => r.status !== 'CANCELLED').slice(0, 20)
);

onShow(async () => {
  // 登录守卫（2026-10-23 审计 B1）：此前丢弃 ensureConsumerAuth 返回值，
  // 主动退出过的用户进本页余额显示「--」、点支付才 401；若 loadConfig 也失败
  // 会误显「暂未开通在线充值」——把「未登录」报成「渠道未开通」。
  if (!(await ensureConsumerAuth())) {
    uni.navigateTo({
      url: '/pages/login/login?redirect=' + encodeURIComponent('/pages/recharge/recharge')
    });
    return;
  }
  await loadConfig();
  await Promise.all([loadBalance(), loadRecords(), loadRefundRequests()]);
  const paid = await resumePendingRechargeIfAny();
  if (paid) {
    await Promise.all([loadBalance(), loadRecords()]);
  }
});

function refundStatusLabel(status?: string) {
  switch (String(status || '').toUpperCase()) {
    case 'PENDING_REVIEW':
      return '待审核';
    case 'REFUNDED':
      return '已退款';
    case 'REJECTED':
      return '已驳回';
    case 'FAILED':
      return '失败';
    default:
      return status ? '处理中' : '暂无';
  }
}

function formatRefundTime(v?: string) {
  return formatDateTimeMinute(v, '');
}

function onRefundYuan(e: unknown) {
  const raw = String(
    (e as { detail?: { value?: unknown }; target?: { value?: unknown } })?.detail?.value ??
      (e as { target?: { value?: unknown } })?.target?.value ??
      ''
  ).trim();
  refundYuan.value = raw;
  refundError.value = '';
  if (!raw) {
    refundAmountCents.value = 0;
    return;
  }
  const yuan = Number(raw);
  if (!Number.isFinite(yuan) || yuan <= 0) {
    refundAmountCents.value = 0;
    refundError.value = '请输入大于 0 的金额';
    return;
  }
  const cents = Math.round(yuan * 100);
  if (refundMinCents.value != null && cents < refundMinCents.value) {
    refundAmountCents.value = 0;
    refundError.value = `单次申请不低于 ${fmtMoney(refundMinCents.value)}`;
    return;
  }
  if (cents > refundMaxCents.value) {
    refundAmountCents.value = 0;
    refundError.value = `单次申请不超过 ${fmtMoney(refundMaxCents.value)}`;
    return;
  }
  const normalized = yuanToCents(raw);
  if (normalized == null || normalized <= 0) {
    refundAmountCents.value = 0;
    refundError.value = '请输入有效金额';
    return;
  }
  refundAmountCents.value = normalized;
}

async function loadRefundRequests() {
  try {
    refundRequests.value = (await consumerApi.listBalanceRefunds()) || [];
  } catch {
    refundRequests.value = [];
  }
}

async function onApplyRefund() {
  if (!refundAmountCents.value || refundBusy.value) return;
  const confirmed = await showConfirm({
    title: '提交退余额申请',
    content: `申请退回 ${fmtMoney(refundAmountCents.value)}。审核通过后原路退回微信/支付宝充值，申请中金额将冻结。`,
    confirmText: '提交'
  });
  if (!confirmed) return;
  refundBusy.value = true;
  refundError.value = '';
  try {
    const body = buildBalanceRefundBody({
      amountCents: refundAmountCents.value,
      idemKey: refundIdemKey.value ?? secureRandomToken()
    });
    refundIdemKey.value = body.idemKey ?? null;
    await consumerApi.applyBalanceRefund(body.amountCents, body.reason, body.idemKey);
    showSuccess('已提交审核');
    refundYuan.value = '';
    refundAmountCents.value = 0;
    await Promise.all([loadBalance(), loadRefundRequests()]);
  } catch (e) {
    refundError.value = e instanceof Error ? e.message : '提交失败';
    showError(refundError.value);
  } finally {
    refundBusy.value = false;
  }
}

function goBack() {
  const pages = getCurrentPages();
  if (pages.length > 1) {
    uni.navigateBack({
      fail: () => uni.switchTab({ url: '/pages/mine/mine' })
    });
    return;
  }
  uni.switchTab({ url: '/pages/mine/mine' });
}

function selectAmount(value: number) {
  customAmountYuan.value = '';
  customAmountError.value = '';
  selectedAmountCents.value = value;
}

function onCustomAmount(e: unknown) {
  const raw = String(
    (e as { detail?: { value?: unknown }; target?: { value?: unknown } })?.detail?.value ??
      (e as { target?: { value?: unknown } })?.target?.value ??
      ''
  ).trim();
  customAmountYuan.value = raw;
  customAmountError.value = '';
  if (!raw) {
    selectedAmountCents.value = 0;
    return;
  }
  const yuan = Number(raw);
  if (!Number.isFinite(yuan) || yuan <= 0) {
    selectedAmountCents.value = 0;
    customAmountError.value = '请输入大于 0 的金额';
    return;
  }
  if (Math.round(yuan * 100) > rechargeMaxCents.value) {
    selectedAmountCents.value = 0;
    customAmountError.value = `单次充值不超过 ${fmtMoney(rechargeMaxCents.value)}`;
    return;
  }
  const cents = yuanToCents(raw);
  if (cents == null || cents <= 0) {
    selectedAmountCents.value = 0;
    customAmountError.value = '请输入有效金额';
    return;
  }
  selectedAmountCents.value = cents;
}

function resolveLimitCents(raw: string | undefined, fallback: number): number {
  const n = Number(raw);
  return Number.isSafeInteger(n) && n > 0 ? n : fallback;
}

function resolveRefundMinCents(raw: string | undefined): number | null {
  const n = Number(raw);
  return Number.isSafeInteger(n) && n > 0 ? n : null;
}

async function loadConfig() {
  try {
    const cfg = await consumerApi.consumerPublicConfig();
    mockEnabled.value = resolveMockEnabled(cfg?.mockEnabled);
    rechargeMaxCents.value = resolveLimitCents(cfg?.rechargeMaxCents, 500_000);
    refundMaxCents.value = resolveLimitCents(cfg?.balanceRefundMaxCents, 500_000);
    refundMinCents.value = resolveRefundMinCents(cfg?.balanceRefundMinCents);
    alipayRechargeEnabled.value = resolveSandboxRecharge(cfg?.alipayRechargeEnabled);
    wechatPayLive.value = cfg?.wechatPayLive === 'true';
    alipayPayLive.value = cfg?.alipayPayLive === 'true';
    // #ifndef MP-ALIPAY
    alipayRechargeEnabled.value = false;
    alipayPayLive.value = false;
    // #endif
    paymentModeHint.value = cfg?.paymentModeHint || '';
    subscribeTmplId.value = String(cfg?.wechatSubscribeTemplateId || '').trim();
    wechatRechargeEnabled.value = resolveWechatRechargeVisible({
      wechatRechargeEnabled: cfg?.wechatRechargeEnabled,
      wechatPayLive: cfg?.wechatPayLive
    });
    // #ifdef MP-ALIPAY
    // R21-支付宝：对称清零微信变量（对齐上方 #ifndef MP-ALIPAY 清支付宝变量的写法）。
    // 支付宝端微信支付按钮已被 #ifndef MP-ALIPAY 编掉，wechatPayLive 留着只会污染
    // 「暂未开通在线充值」提示的跨端判断（!wechatPayLive 恒 false ⇒ 有金额却无按钮）。
    wechatPayLive.value = false;
    wechatRechargeEnabled.value = false;
    // #endif
  } catch {
    mockEnabled.value = false;
    rechargeMaxCents.value = 500_000;
    refundMaxCents.value = 500_000;
    refundMinCents.value = null;
    alipayRechargeEnabled.value = false;
    wechatRechargeEnabled.value = false;
    wechatPayLive.value = false;
    alipayPayLive.value = false;
    paymentModeHint.value = '';
  }
}

async function loadBalance() {
  try {
    const acc = await consumerApi.account();
    balanceYuan.value = fmtMoney(acc.balanceCents ?? 0);
  } catch {
    balanceYuan.value = '--';
  }
}

async function loadRecords() {
  recordsLoading.value = true;
  try {
    const data = await consumerApi.listRecharges(0, 20);
    records.value = data?.items ?? [];
  } catch {
    records.value = [];
  } finally {
    recordsLoading.value = false;
  }
}

function formatTime(t?: string) {
  return formatDateTimeMinute(t, '');
}

function statusText(s: string) {
  return displayLabel('recharge_status', s, '未知状态');
}

function channelText(channel?: string) {
  return displayLabel('pay_channel', channel, '未知渠道');
}

async function cancelOne(orderId: string) {
  if (cancelling.value) return;
  const confirmed = await showConfirm({
    title: '取消充值',
    content: '确定取消这笔待支付充值单吗？',
    confirmText: '取消订单',
    cancelText: '保留'
  });
  if (!confirmed) return;
  cancelling.value = true;
  try {
    await consumerApi.cancelRecharge(orderId);
    showSuccess('已取消');
    await loadRecords();
  } catch (e) {
    showError(e instanceof Error ? e.message : '取消失败');
  } finally {
    cancelling.value = false;
  }
}

async function cancelPendings() {
  if (cancelling.value || !pendingCount.value) return;
  const confirmed = await showConfirm({
    title: '清理待支付',
    content: `将取消 ${pendingCount.value} 笔未完成的充值单`
  });
  if (!confirmed) return;
  cancelling.value = true;
  try {
    const pendings = records.value.filter((r) => r.status === 'PENDING');
    for (const r of pendings) {
      try {
        await consumerApi.cancelRecharge(r.orderId);
      } catch {
        /* 单笔失败继续 */
      }
    }
    showSuccess('已清理');
    await loadRecords();
  } finally {
    cancelling.value = false;
  }
}

async function onRecharge() {
  if (!selectedAmountCents.value || loading.value) return;
  if (!mockEnabled.value) {
    showError('模拟充值未开启');
    return;
  }
  loading.value = true;
  try {
    const key = `recharge-${Date.now()}-${secureRandomToken(6)}`;
    const prepay = await consumerApi.createMockRecharge(selectedAmountCents.value, key);
    await consumerApi.confirmMockRecharge(prepay.orderId);
    showSuccess('充值成功');
    await loadBalance();
    await loadRecords();
  } catch (e) {
    showError(e instanceof Error ? e.message : '充值失败');
  } finally {
    loading.value = false;
  }
}

async function onWeChatRecharge() {
  if (!selectedAmountCents.value || loading.value) return;
  loading.value = true;
  let subscribe: SubscribeRequestResult | null = null;
  try {
    subscribe = await requestOrderSubscribe(
      subscribeTmplId.value ? [subscribeTmplId.value] : undefined
    );
    const key = `wechat-recharge-${Date.now()}-${secureRandomToken(6)}`;
    const { mode } = await runWeChatRecharge(selectedAmountCents.value, key);
    const rechargeText = mode === 'live' ? '充值已到账' : '充值成功';
    if (subscribe.status === 'ok') showSuccess(`${rechargeText}，提醒已开启`);
    else {
      uni.showModal({
        title: rechargeText,
        content: subscribeFeedbackText(subscribe),
        showCancel: false,
        confirmText: '我知道了'
      });
    }
    await loadBalance();
    await loadRecords();
  } catch (e) {
    const reason = e instanceof Error ? e.message : '微信充值失败';
    if (subscribe) showLongError(`${subscribeFeedbackText(subscribe)}；${reason}`, '微信充值失败');
    else showError(reason);
  } finally {
    loading.value = false;
  }
}

async function onAlipayRecharge() {
  if (!selectedAmountCents.value || loading.value) return;
  loading.value = true;
  try {
    const key = `alipay-recharge-${Date.now()}-${secureRandomToken(6)}`;
    const { mode } = await runAlipayRecharge(selectedAmountCents.value, key);
    if (mode === 'live') {
      // live 跳收银台是正常流程（到账靠异步通知），不是错误——中性提示即可
      showSuccess('已跳转支付宝，完成支付后自动到账');
      return;
    }
    showSuccess('支付宝模拟充值成功');
    await loadBalance();
    await loadRecords();
  } catch (e) {
    showError(e instanceof Error ? e.message : '支付宝下单失败');
  } finally {
    loading.value = false;
  }
}
</script>

<style scoped src="./recharge.page.css"></style>
