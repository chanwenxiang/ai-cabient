<template>
  <view class="page-root">
    <app-nav-bar :title="cfg.title" />
    <view class="page-body">
      <view v-if="loadError" class="banner-err">
        <text>{{ loadError }}</text>
        <text role="button" aria-label="重试" class="banner-retry" @click="load">重试</text>
      </view>

      <empty-state
        v-if="!loading && overview && !overview.bound"
        :icon="cfg.emptyIcon"
        :title="cfg.emptyTitle"
        :hint="cfg.emptyHint"
      />

      <template v-else-if="overview && overview.bound">
        <view class="summary-card">
          <text class="role-tag">{{ cfg.roleTag }}</text>
          <text class="name">{{ displayName }}</text>
          <view class="bal-row">
            <text class="bal-label">可用余额</text>
            <text class="bal-value">{{ fmtMoney(overview.availableCents) }}</text>
          </view>
          <view class="bal-sub">
            <text>账面 {{ fmtMoney(overview.balanceCents) }}</text>
            <text>冻结 {{ fmtMoney(overview.frozenCents) }}</text>
            <!-- CB-035：T+1 待结算透出——与提现闸门同口径，当天销售款次日可提 -->
            <text v-if="pendingSettle > 0" class="pending-settle"
              >待结算 {{ fmtMoney(pendingSettle) }}</text
            >
          </view>
          <!-- CB-086：欠款可见。后端 availableCents 按 0 钳制，负余额只在「账面」那个数字里，
               用户看不出可提现为什么是 0——这里补一句原因与处置口径。纯展示：不新增写入口，
               结清仍走运营后台调账/线下打款后入账，抵扣由后续销售入账自动完成。 -->
          <text v-if="arrearsCents > 0" class="tip"
            >当前欠款
            {{ fmtMoney(arrearsCents) }}，后续入账自动抵扣，结清前不可提现；连续欠款满锁柜账龄（默认
            90 天）将锁柜停售，结清自动复机</text
          >
        </view>

        <view class="action-card">
          <view class="amount-field">
            <input
              class="amount-input"
              type="digit"
              maxlength="10"
              v-model="amountYuan"
              :disabled="withdrawInputsLocked"
              placeholder="提现金额（元）"
              placeholder-class="amount-ph"
            />
            <!-- 第四轮 B13：全部提现一键填满可提现余额，不再手输精确余额 -->
            <text
              v-if="Number(overview.availableCents ?? 0) > 0 && !withdrawInputsLocked"
              role="button"
              class="withdraw-all"
              @click="fillAllWithdraw"
              >全部提现</text
            >
          </view>
          <text v-if="feePreview" class="withdraw-hint">
            预估手续费 {{ fmtMoney(feePreview.feeCents) }}，预计到账
            {{ fmtMoney(feePreview.netCents) }}（以实际到账为准）
          </text>
          <text v-if="withdrawBlockedByMin" class="withdraw-hint withdraw-hint--warn">{{
            insufficientWithdrawHint
          }}</text>
          <template v-else>
            <text v-if="maxWithdrawHint" class="withdraw-hint">{{ maxWithdrawHint }}</text>
            <text v-if="minWithdrawHint" class="withdraw-hint">{{ minWithdrawHint }}</text>
          </template>
          <!-- 2026-11-20：实名采集入口归位商户端。此处只在「有提现面」时显示状态，
               未实名给可点入口，避免再让用户去消费者小程序填证件号。 -->
          <view
            v-if="identityVerified === false"
            class="identity-row"
            role="button"
            aria-label="去完成实名认证"
            @click="goRealname"
          >
            <text class="identity-warn">尚未实名 · 去实名</text>
          </view>
          <text v-else-if="identityVerified === true" class="identity-ok">已实名 · 可发起提现</text>
          <!-- 2026-10-20：实名等后端拒绝原因（约 50 字）用 banner 全文展示——
               toast 会被截断成 19 字，商户/线长看不到「去完成实名」的关键指引 -->
          <view v-if="withdrawError" class="banner-err">
            <text>{{ withdrawError }}</text>
          </view>
          <!-- MA-514：202 在途提示（后端原文，toast 截断）——不是错误，不得诱导用户再点一次 -->
          <view v-if="withdrawPendingNotice" class="banner-info">
            <text>{{ withdrawPendingNotice }}</text>
          </view>
          <!-- 结果未知锁定：金额/商户/收款账户不可改，只能原样重试（同幂等键）或刷新核对 -->
          <view v-if="withdrawUnknownLocked" class="banner-info">
            <text
              >上一笔提现结果尚未确认，金额、商户与收款账户已锁定。请下拉刷新核对到账情况，或以原金额重试（复用同一单号，不会重复扣款）；确认前请勿改金额另提一笔。</text
            >
          </view>
          <!-- H53：绑定多商户时必须显式选择提现商户（后端未指定且多绑定返回 400「请指定提现商户」） -->
          <picker
            v-if="multiMerchant"
            :range="merchantOptions"
            range-key="label"
            :disabled="withdrawInputsLocked"
            @change="onMerchantPick"
          >
            <view class="picker">提现商户：{{ selectedMerchantLabel }}</view>
          </picker>
          <picker
            v-if="payoutAccountOptions.length > 0"
            :range="payoutAccountOptions"
            range-key="label"
            :value="selectedPayoutAccountIndex"
            :disabled="withdrawInputsLocked"
            @change="onPayoutAccountPick"
          >
            <view class="picker">提现方式：{{ selectedPayoutAccountLabel }}</view>
          </picker>
          <view
            v-if="canManagePayoutAccounts"
            class="payout-settings-link"
            role="button"
            aria-label="打开提现设置"
            @click="goPayoutSettings"
          >
            <text>提现设置（收款账户管理）</text>
          </view>
          <app-button
            :disabled="submitting || payoutPending"
            :loading="submitting"
            label="申请提现"
            @click="submitWithdraw"
          />
          <text v-if="payoutPending" class="pending-hint"
            >有一笔提现在途，到账或失败后才能再次发起（可下拉刷新查看进度）</text
          >
          <text class="tip">{{ cfg.tip }}</text>
        </view>

        <view class="section">
          <text class="section-title">最近提现</text>
          <text
            v-if="
              locateRequestNo &&
              !(overview.recentWithdraws || []).some(
                (w) =>
                  String(w.requestNo || '') === locateRequestNo ||
                  String(w.requestId ?? '') === locateRequestNo
              )
            "
            class="row-sub"
            >未在最近提现记录中找到通知对应的该笔记录</text
          >
          <view
            v-for="w in overview.recentWithdraws || []"
            :key="w.requestId"
            class="row-item"
            :class="{
              located:
                !!locateRequestNo &&
                (String(w.requestNo || '') === locateRequestNo ||
                  String(w.requestId ?? '') === locateRequestNo)
            }"
          >
            <view class="row-main">
              <text>{{ fmtMoney(w.amountCents) }}</text>
              <text class="status">{{ withdrawStatus(w.status) }}</text>
            </view>
            <text class="row-sub"
              >{{ displayBizNo(w.requestNo)
              }}{{
                w.payChannel ? ` · ${displayLabel('pay_channel', w.payChannel, w.payChannel)}` : ''
              }}</text
            >
            <text class="row-sub"
              >手续费
              {{
                w.feeCents == null
                  ? '—'
                  : `${fmtMoney(w.feeCents)}${Number(w.feeCents) === 0 ? '（免收）' : ''}`
              }}
              ·
              {{
                isWithdrawNoArrivalStatus(w.status)
                  ? '未到账'
                  : withdrawNetCents(w.status, w.amountCents, w.feeCents) != null
                    ? `到账 ${fmtMoney(withdrawNetCents(w.status, w.amountCents, w.feeCents))}`
                    : withdrawExpectedNetCents(w.status, w.amountCents, w.feeCents) != null
                      ? `预计到账 ${fmtMoney(
                          withdrawExpectedNetCents(w.status, w.amountCents, w.feeCents)
                        )}`
                      : '到账 —'
              }}</text
            >
            <text v-if="w.payoutRef || w.payoutMessage" class="row-sub"
              >回执 {{ w.payoutRef ? displayBizNo(w.payoutRef) : w.payoutMessage }}</text
            >
            <text
              v-if="w.reviewRemark && w.status !== 'PAID'"
              class="row-sub"
              :class="{ fail: w.status === 'FAILED' || w.status === 'REJECTED' }"
              >备注 {{ w.reviewRemark }}</text
            >
            <text v-if="w.paidAt || w.createdAt" class="row-sub"
              >{{ w.status === 'PAID' && w.paidAt ? '到账于' : '申请于' }}
              {{
                formatTime(w.status === 'PAID' && w.paidAt ? w.paidAt : w.createdAt || w.paidAt)
              }}</text
            >
            <!-- MA-407 确认收款模式：渠道已锁资金、等用户在微信点确认。不给入口钱会吊在渠道，
                 24h 后微信自动退回（定时查单才落 FAILED 并解冻）——所以这里必须有按钮。
                 2026-12-17 按钮收敛：整块手写实心 .confirm-row → app-button primary（block 通栏）。
                 · 说明文字从「品牌底上的白字」挪到按钮下方（底色没了，白字不可读）⇒ 改 muted。
                 · 原「正在打开微信…」文案换成组件 loading（转圈 + 自动禁用），防连点语义不变。 -->
            <!-- 提现撤回：商户/线长钱包待审核均可撤，撤回释放冻结。
                 权限显隐与 handler 同码（me 未就绪时暂隐，load 后刷新） -->
            <view
              v-if="
                canWithdrawMerchantWithdraw(props.role, w.status) &&
                hasPerm(
                  me,
                  props.role === 'line' ? 'merchant:line-wallet:withdraw' : 'merchant:wallet:apply'
                )
              "
              class="confirm-row"
            >
              <app-button
                :loading="withdrawingId === Number(w.requestId)"
                aria-label="撤回提现申请"
                label="撤回提现"
                @click="withdrawRequest(w)"
              />
              <text class="confirm-hint">待审核可撤回，冻结金额将释放回可用余额</text>
            </view>
            <view v-if="canConfirmPayout(w)" class="confirm-row">
              <app-button
                :loading="confirmingId === Number(w.requestId)"
                aria-label="去微信确认收款"
                label="去确认收款"
                @click="openConfirmPage(w)"
              />
              <text class="confirm-hint">已提交微信，需你确认收款后到账（24 小时内有效）</text>
            </view>
          </view>
          <empty-state
            v-if="!(overview.recentWithdraws || []).length"
            compact
            icon="/static/menu/wallet.png"
            title="暂无提现记录"
            hint="提交提现后会出现在这里"
          />
        </view>

        <view class="section">
          <text class="section-title">最近流水</text>
          <view v-for="l in overview.recentLedgers || []" :key="l.ledgerId" class="row-item">
            <view class="row-main">
              <text>{{ ledgerTitleOf(l) }}</text>
              <text
                :class="{ credit: Number(l.amountCents) > 0, debit: Number(l.amountCents) < 0 }"
              >
                {{ formatSigned(l.amountCents) }}
              </text>
            </view>
            <text v-if="ledgerRemarkOf(l)" class="row-sub">{{ ledgerRemarkOf(l) }}</text>
            <text v-if="ledgerRefOf(l)" class="row-sub">{{ ledgerRefOf(l) }}</text>
            <text v-if="l.balanceAfter != null" class="row-sub"
              >余额后 {{ fmtMoney(l.balanceAfter) }}
              <text v-if="l.frozenAfter != null">· 冻结后 {{ fmtMoney(l.frozenAfter) }}</text></text
            >
            <text v-if="cfg.showLedgerTime && l.createdAt" class="row-sub">{{
              formatTime(l.createdAt)
            }}</text>
          </view>
          <empty-state
            v-if="!(overview.recentLedgers || []).length"
            compact
            icon="/static/menu/billing.png"
            title="暂无流水记录"
            :hint="cfg.ledgerEmptyHint"
          />
        </view>
      </template>

      <view v-if="loading" class="loading-inline">{{ UI_COPY.loading }}</view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { showError, showSuccess, showLongError } from '@/utils/notify';
// 🔴 组件里必须用 onPageShow：小程序端 uni 运行时把组件的 pageLifetimes.show 映射成
// onPageShow，组件级的 onShow 永远不会被调用（页面级 onShow 只对页面实例生效）。
import { onPageShow } from '@dcloudio/uni-app';
import { useAutoRefresh } from '@/composables/use-auto-refresh';
import { displayLabel } from '@aicabinet/shared-dict';
import {
  displayBizNo,
  emptyDisplay,
  formatDateTimeMinute,
  formatDateTimeShort,
  centsToYuanDigits,
  fmtMoney,
  yuanToCents
} from '@aicabinet/shared-uni/format';
import { withdrawFeePreview } from '@/utils/withdraw-fee';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { isRetriableMpTransportError } from '@aicabinet/shared-uni/request';
import {
  merchantApi,
  isMerchantLoggedIn,
  handleUnauthorized,
  hasPerm,
  fetchWithdrawConfirmTicket,
  fetchLineWithdrawConfirmTicket
} from '@/utils/merchant-api';
import { useMerchantMe } from '@/composables/useMerchantMe';
import type {
  OpenApiLineWalletOverviewDto,
  OpenApiMerchantWalletOverviewDto
} from '@aicabinet/shared-types';
import { secureRandomToken } from '@/utils/secure-id';
import {
  buildWalletWithdrawBody,
  buildWalletWithdrawRequestNo,
  classifyWithdrawSubmitError,
  isTerminalWithdrawStatus,
  isWithdrawPayoutPending,
  validateWalletWithdrawAmount,
  validateWalletWithdrawMerchant
} from '@/utils/money-ui-contracts';
import {
  canWithdrawMerchantWithdraw,
  isWithdrawNoArrivalStatus,
  walletLedgerRefText,
  walletLedgerRemark,
  walletLedgerTitle,
  withdrawExpectedNetCents,
  withdrawNetCents
} from '@/utils/wallet-display';
import {
  lineWithdrawFeeParams,
  lineWithdrawMinCents,
  loadMerchantFlags,
  merchantWithdrawFeeParams,
  merchantWithdrawMinCents
} from '@/utils/merchant-config';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import {
  clearPendingWithdrawAttempt,
  loadPendingWithdrawAttemptState,
  savePendingWithdrawAttempt
} from '@/utils/pending-idempotency';

export type WalletPageRole = 'merchant' | 'line';

const props = defineProps<{ role: WalletPageRole }>();

/** 通知跳转定位键（中危 52）：WITHDRAW/WALLET 通知 bizId 经 query 传入，命中行高亮、未命中明示。 */
const locateRequestNo = (() => {
  try {
    const pages = getCurrentPages();
    const opts = (pages[pages.length - 1] as { options?: Record<string, string> } | undefined)
      ?.options;
    return String(opts?.requestNo || opts?.bizId || '').trim();
  } catch {
    return '';
  }
})();

type Overview = OpenApiMerchantWalletOverviewDto | OpenApiLineWalletOverviewDto;

const cfg = computed(() =>
  props.role === 'merchant'
    ? {
        title: '商户钱包',
        emptyIcon: '/static/menu/wallet.png',
        emptyTitle: '暂无商户钱包',
        emptyHint: '当前账号未绑定开通经营工具的商户，无法查看可提现余额',
        roleTag: '商户 · 可自主提现',
        tip: '分账入账后可提现；大额需运营审核，到账以微信/支付宝回执为准。发起提现前需完成实名认证（未实名可在本页或「我的 → 实名认证」完成）。',
        withdrawStatusDict: 'merchant_withdraw_status',
        ledgerEmptyHint: '分账入账与提现变动会显示在这里',
        showLedgerTime: true,
        showRefType: true
      }
    : {
        title: '线长钱包',
        emptyIcon: '/static/menu/line-wallet.png',
        emptyTitle: '未绑定线长身份',
        emptyHint: '线长钱包仅对已绑定的线长成员开放。商户主体提现请使用「商户钱包」',
        roleTag: '线长 · 可自主提现',
        tip: '提交后由运营审核；到账以微信/支付宝回执为准。发起提现前需完成实名认证（未实名可在本页或「我的 → 实名认证」完成）。',
        withdrawStatusDict: 'line_withdraw_status',
        ledgerEmptyHint: '佣金入账与提现变动会显示在这里',
        showLedgerTime: true,
        showRefType: false
      }
);

const loading = ref(false);
const submitting = ref(false);
const loadError = ref('');
/** null = 未取到（运营号段/网络异常），不展示实名状态，避免把提现页卡住 */
const identityVerified = ref<boolean | null>(null);
/** 提现被拒的全文原因（实名未完成等）——banner 展示，toast 会截断 */
const withdrawError = ref('');
/** MA-514：202 在途提示（后端原文约 50 字，toast 会截断）——info banner，不走红色错误条 */
const withdrawPendingNotice = ref('');
const amountYuan = ref('');
const overview = ref<Overview | null>(null);
/**
 * MA-514：存在未到终态的提现单（在途）⇒ 禁止再次发起。
 * 幂等键已落盘持久化（高危 19）；在途单拦截是第二道兜底：只要在途单还在，就不能再生成新键。
 */
const payoutPending = computed(() =>
  isWithdrawPayoutPending((overview.value?.recentWithdraws || []) as { status?: string | null }[])
);
/**
 * 提现输入锁定：提交在途 / 结果未知 / 已有在途单时，金额、商户、收款账户一律不可改。
 * 否则切换商户/账户会清掉 pendingRequestNo，未知结果重试就变成第二笔（重复扣款）。
 */
const withdrawUnknownLocked = ref(false);
const withdrawInputsLocked = computed(
  () => submitting.value || withdrawUnknownLocked.value || payoutPending.value
);
/**
 * overview 只回最近 N 条提现单（后端 `MerchantWithdrawService` 硬编码 10）。
 * 「列表里没有在途单」≠「没有在途单」——被挤出窗口的未终态单看不见。
 * 清幂等键时必须区分「看全了」与「可能被截断」（见 load() 的三分支）。
 */
const RECENT_WITHDRAW_LIMIT = 10;
// CB-035：待结算 = 已入账但未到 T+1 可提现日的钱，与后端提现闸门同口径（仅商户钱包返回；线长佣金无此概念）
const pendingSettle = computed(() => {
  const o = overview.value;
  return o && 'pendingSettleCents' in o ? Number(o.pendingSettleCents ?? 0) : 0;
});
// CB-086：欠款 = 账面负余额的绝对值。提现闸门对负余额恒判「可用余额不足」，
// 而 availableCents 本身已钳到 0 ⇒ 页面上必须单独解释这个 0 是「欠款未清」。
const arrearsCents = computed(() => {
  const o = overview.value;
  const balance = o && 'balanceCents' in o ? Number(o.balanceCents ?? 0) : 0;
  return balance < 0 ? -balance : 0;
});
const maxWithdrawHint = computed(() =>
  overview.value?.availableCents == null
    ? ''
    : `最多可提现 ${fmtMoney(overview.value.availableCents)}`
);
const minWithdrawCents = computed(() =>
  props.role === 'merchant' ? merchantWithdrawMinCents() : lineWithdrawMinCents()
);
const minWithdrawHint = computed(() => {
  const min = minWithdrawCents.value;
  if (min == null) return '';
  return min > 0 ? `最低提现 ${fmtMoney(min)}` : '当前无单笔提现下限';
});
// U-mp：available<min 时合成一句清晰提示，避免并排「最多¥0.01 / 最低¥10」让人困惑（纯展示，不改校验）
const withdrawBlockedByMin = computed(() => {
  const min = minWithdrawCents.value;
  const avail = overview.value?.availableCents;
  return min != null && min > 0 && avail != null && Number(avail) > 0 && Number(avail) < min;
});
const insufficientWithdrawHint = computed(
  () => `可提现余额不足最低提现额（${fmtMoney(minWithdrawCents.value ?? 0)}），暂不可提现`
);

/** 第四轮 B13：全部提现——把可提现余额（整数分）精确填入金额框 */
function fillAllWithdraw() {
  if (withdrawInputsLocked.value) return;
  const available = Number(overview.value?.availableCents ?? 0);
  if (!Number.isSafeInteger(available) || available <= 0) return;
  amountYuan.value = centsToYuanDigits(available);
}

/**
 * 第四轮 B13 手续费预览：费率参数未下发（后端回落 properties/个别商户覆盖）时为 null 不展示，
 * 禁止前端编费率；展示时文案标预估，确认面同口径。
 */
const feePreview = computed(() => {
  const amountCents = yuanToCents(amountYuan.value);
  // 金额本身不可提（超可用/低于下限）时不给到账预览，避免假承诺；未知结果重试时
  // 可用已被冻结扣减，预览消失不影响原样重试提交。
  const available = overview.value?.availableCents;
  if (amountCents != null && available != null && amountCents > Number(available)) return null;
  const min = minWithdrawCents.value;
  if (amountCents != null && min != null && min > 0 && amountCents < min) return null;
  return withdrawFeePreview(
    amountCents,
    props.role === 'merchant' ? merchantWithdrawFeeParams() : lineWithdrawFeeParams()
  );
});

// H53：多商户绑定时的提现商户选择；单商户不渲染选择器、请求也不带 merchantId
const { me, meFromServer, refresh: refreshMerchantMe } = useMerchantMe();
const canManagePayoutAccounts = computed(
  () =>
    props.role === 'merchant' &&
    !!me.value &&
    meFromServer.value &&
    hasPerm(me.value, 'merchant:wallet:payout-account')
);

function goPayoutSettings() {
  const mid =
    selectedMerchantId.value ||
    (multiMerchant.value ? '' : boundMerchants.value[0]?.merchantId || '');
  uni.navigateTo({
    url: `/pages/wallet/wallet-settings${mid ? `?merchantId=${encodeURIComponent(mid)}` : ''}`
  });
}
const selectedMerchantId = ref('');
const boundMerchants = computed(() => (props.role === 'merchant' ? me.value?.merchants || [] : []));
const multiMerchant = computed(() => boundMerchants.value.length > 1);
const merchantOptions = computed(() =>
  boundMerchants.value.map((m) => ({
    merchantId: m.merchantId,
    label: `${emptyDisplay(m.merchantName, 'text')} · ${emptyDisplay(m.merchantId, 'text')}`
  }))
);
const selectedMerchantLabel = computed(() => {
  const hit = merchantOptions.value.find((m) => m.merchantId === selectedMerchantId.value);
  return hit?.label || '请选择';
});

function onMerchantPick(e: { detail: { value: string | number } }) {
  if (withdrawInputsLocked.value) return;
  const idx = Number(e.detail.value);
  const next = merchantOptions.value[idx]?.merchantId || '';
  if (!next || next === selectedMerchantId.value) return;
  // 中危 42：有未决意图时切换商户不得清键——清掉后切回重提就是第二笔。
  // 先刷新核对到终态（load 自动清键）再允许切换上下文。
  if (pendingRequestNo) {
    withdrawPendingNotice.value = '上一笔提现结果尚未确认，请先下拉刷新核对到终态，再切换商户';
    return;
  }
  selectedMerchantId.value = next;
  selectedPayoutAccountId.value = null;
  // 金额是针对上一商户余额填的，切换商户不得带过去误提（确认面虽明示对象，仍先清）
  amountYuan.value = '';
  withdrawError.value = '';
  withdrawPendingNotice.value = '';
  overview.value = null;
  void load();
}

interface PayoutAccountOptionItem {
  accountId: number;
  channel: string;
  accountNoMask: string;
  isDefault: boolean;
}

const selectedPayoutAccountId = ref<number | null>(null);
const payoutAccountOptions = computed(() => {
  const list =
    (overview.value as { payoutAccounts?: PayoutAccountOptionItem[] } | null)?.payoutAccounts || [];
  return list.map((a) => {
    const chLabel = displayLabel('pay_channel', a.channel, a.channel);
    const mask = a.accountNoMask ? `（${a.accountNoMask}）` : '';
    const def = a.isDefault ? ' · 默认' : '';
    return {
      accountId: a.accountId,
      label: `${chLabel}${mask}${def}`
    };
  });
});
const selectedPayoutAccountIndex = computed(() => {
  const idx = payoutAccountOptions.value.findIndex(
    (a) => a.accountId === selectedPayoutAccountId.value
  );
  return idx >= 0 ? idx : 0;
});
const selectedPayoutAccountLabel = computed(() => {
  const hit = payoutAccountOptions.value.find((a) => a.accountId === selectedPayoutAccountId.value);
  return hit?.label || payoutAccountOptions.value[0]?.label || '默认收款账户';
});

function syncDefaultPayoutAccount(data: unknown) {
  const list = ((data as { payoutAccounts?: PayoutAccountOptionItem[] } | null)?.payoutAccounts ||
    []) as PayoutAccountOptionItem[];
  if (!list.length) {
    selectedPayoutAccountId.value = null;
    return;
  }
  if (list.some((a) => a.accountId === selectedPayoutAccountId.value)) return;
  const def = list.find((a) => a.isDefault) || list[0];
  selectedPayoutAccountId.value = def?.accountId ?? null;
}

function onPayoutAccountPick(e: { detail: { value: string | number } }) {
  if (withdrawInputsLocked.value) return;
  const idx = Number(e.detail.value);
  const next = payoutAccountOptions.value[idx]?.accountId ?? null;
  if (next == null || next === selectedPayoutAccountId.value) return;
  // 中危 42：未决意图存在时改收款账户同样不得清键（见 onMerchantPick）
  if (pendingRequestNo) {
    withdrawPendingNotice.value = '上一笔提现结果尚未确认，请先下拉刷新核对到终态，再切换收款账户';
    return;
  }
  selectedPayoutAccountId.value = next;
}

const displayName = computed(() => {
  const o = overview.value;
  if (!o) return '';
  if (props.role === 'merchant') {
    const m = o as OpenApiMerchantWalletOverviewDto;
    return emptyDisplay(m.merchantName, 'text');
  }
  const l = o as OpenApiLineWalletOverviewDto;
  return `${emptyDisplay(l.managerName, 'text')} · ${emptyDisplay(l.phone, 'text')}`;
});

function formatTime(t?: string) {
  return props.role === 'merchant' ? formatDateTimeShort(t, '') : formatDateTimeMinute(t, '暂无');
}

function formatSigned(cents?: number) {
  const n = Number(cents) || 0;
  if (n > 0) return `+${fmtMoney(n)}`;
  return fmtMoney(n);
}

function withdrawStatus(status?: string) {
  return displayLabel(cfg.value.withdrawStatusDict, status, '未知状态');
}

/** 正在拉起的提现单（防连点：微信确认页是半屏页，连点会叠多张）。 */
const confirmingId = ref<number | null>(null);

/** 微信 JSAPI 最小声明（小程序全局对象，uni 无包装）。 */
interface WxMerchantTransferApi {
  canIUse?: (name: string) => boolean;
  requestMerchantTransfer?: (opts: {
    mchId: string;
    appId: string;
    package: string;
    success?: (r: { errMsg?: string }) => void;
    fail?: (r: { errMsg?: string }) => void;
  }) => void;
}

/**
 * 哪些提现单有「去确认收款」入口：微信通道 + PAYING（商户/线长同构，后端均已接确认票据）。
 * 支付宝通道无微信确认页，不展示。
 */
const withdrawingId = ref<number | null>(null);

async function withdrawRequest(w: { requestId?: number | string; status?: string }) {
  if (withdrawingId.value != null || w.requestId == null) return;
  if (!canWithdrawMerchantWithdraw(props.role, w.status)) return;
  if (
    !hasPerm(
      me.value,
      props.role === 'line' ? 'merchant:line-wallet:withdraw' : 'merchant:wallet:apply'
    )
  ) {
    showError('当前账号没有提现权限，请联系管理员');
    return;
  }
  // 确认框期间先占位：连点不得叠多个撤回确认框
  withdrawingId.value = Number(w.requestId);
  const confirmed = await new Promise<boolean>((resolve) => {
    uni.showModal({
      title: '撤回提现',
      content: '确认撤回这笔提现申请？冻结金额将释放回可用余额，之后可重新发起。',
      confirmText: '确认撤回',
      cancelText: '再想想',
      success: (res) => resolve(res.confirm === true),
      fail: () => resolve(false)
    });
  });
  if (!confirmed) {
    withdrawingId.value = null;
    return;
  }
  try {
    if (props.role === 'line') {
      await merchantApi.lineWalletWithdrawWithdraw(w.requestId);
    } else {
      await merchantApi.walletWithdrawWithdraw(w.requestId);
    }
    showSuccess('提现已撤回，冻结已释放');
    await load();
  } catch (e) {
    showLongError(e, '撤回失败');
    void load();
  } finally {
    withdrawingId.value = null;
  }
}

function canConfirmPayout(w: { status?: string; payChannel?: string }) {
  return w.status === 'PAYING' && w.payChannel === 'WECHAT';
}

/**
 * MA-407 确认收款模式：取票据 → `wx.requestMerchantTransfer` 拉起微信确认页。
 *
 * 🔴 三个纪律：
 *  ① mchId/appId 用服务端下发的（必须与建单时一致），不猜；
 *  ② `success` 只代表「用户点完了」，<b>不等于</b>已到账——到账以微信回调/查单为准，
 *    故这里刷新状态而不是直接改本地状态；
 *  ③ 票据 404（过期）或 409（已终态）都顺手 `load()` 一次，让状态与真实一致。
 */
async function openConfirmPage(w: { requestId?: number | string }) {
  if (confirmingId.value != null || w.requestId == null) return;
  const requestId = Number(w.requestId);
  confirmingId.value = requestId;
  let launched = false;
  try {
    const ticket =
      props.role === 'line'
        ? await fetchLineWithdrawConfirmTicket(w.requestId)
        : await fetchWithdrawConfirmTicket(w.requestId);
    // #ifdef MP-WEIXIN
    const wx = (globalThis as unknown as { wx?: WxMerchantTransferApi }).wx;
    if (
      !wx ||
      typeof wx.requestMerchantTransfer !== 'function' ||
      (typeof wx.canIUse === 'function' && !wx.canIUse('requestMerchantTransfer'))
    ) {
      showError('当前微信版本不支持确认收款，请升级微信后重试');
      return;
    }
    // 同步抛错时 launched 必须保持 false，否则 finally 不清门闩、按钮永久转圈锁死
    wx.requestMerchantTransfer({
      mchId: ticket.mchId,
      appId: ticket.appId,
      package: ticket.packageInfo,
      success: () => {
        confirmingId.value = null;
        showSuccess('已确认收款，到账后本页自动更新');
        // 回调/查单可能略慢于用户点击，留 2s 再刷新一次，避免「点了还显示待确认」
        setTimeout(() => void load(), 2000);
      },
      fail: (r) => {
        confirmingId.value = null;
        showError(
          r?.errMsg?.includes(':cancel')
            ? '已取消确认，24 小时内可再次确认收款'
            : '打开微信确认页失败，请稍后重试'
        );
      }
    });
    launched = true;
    // #endif
    // #ifndef MP-WEIXIN
    showError('请在微信中打开商户端完成确认收款');
    // #endif
  } catch (e) {
    showLongError(e, '获取确认信息失败');
    void load();
  } finally {
    // 已拉起微信确认页时门闩保持到 success/fail 回调，防半屏页上再叠一张
    if (!launched) confirmingId.value = null;
  }
}

function ledgerTitleOf(l: { entryType?: string; remark?: string }) {
  return walletLedgerTitle(l.entryType, l.remark);
}

function ledgerRemarkOf(l: { entryType?: string; remark?: string }) {
  return walletLedgerRemark(l.remark, walletLedgerTitle(l.entryType, l.remark));
}

function ledgerRefOf(l: { refType?: string; refId?: string }) {
  return walletLedgerRefText(l.refType, l.refId);
}

/** 请求序号守卫（2026-10-23 审计 M1）：多商户快速切换 picker 时，迟到的旧商户响应
 * 不得覆盖余额展示——「看着 B 的名字、读着 A 的余额」足以引起误判/客诉 */
let loadSeq = 0;

async function load() {
  if (!isMerchantLoggedIn()) {
    handleUnauthorized();
    return;
  }
  const seq = ++loadSeq;
  loading.value = !overview.value;
  loadError.value = '';
  try {
    if (props.role === 'merchant') {
      // H53：确保 me.merchants 已就绪，用于多商户判断与默认选中（软失败不阻断展示）
      await refreshMerchantMe().catch(() => null);
      if (
        multiMerchant.value &&
        !merchantOptions.value.some((m) => m.merchantId === selectedMerchantId.value)
      ) {
        // 默认选中第一个（与后端未指定时的旧行为一致），用户可通过 picker 切换
        selectedMerchantId.value = merchantOptions.value[0]?.merchantId || '';
      }
      const data = await merchantApi.wallet(selectedMerchantId.value || undefined);
      if (seq !== loadSeq) return;
      overview.value = data;
      syncDefaultPayoutAccount(data);
    } else {
      const data = await merchantApi.lineWallet();
      if (seq !== loadSeq) return;
      overview.value = data;
      syncDefaultPayoutAccount(data);
    }
    // MA-514：在途单已到终态（或从未受理）⇒ 清掉在途提示与内存幂等键。
    // 键必须清：后端对同 requestNo 只回放旧单（FAILED 也回放成「已提交」），不清就会让下一次
    // 真实提交被静默吞掉。放在成功路径里——load() 失败时不能清（那时 overview 是旧快照，
    // 「没有在途单」不可信，留着键让重试走幂等回放才安全）。
    // 🔴 残留窗口（2026-12-11 审阅）：overview 只回最近 10 条，在途单被挤出窗口时
    // payoutPending 会误判为 false。三分支：
    //   ① 列表里命中本键（且此时无在途）⇒ 该单已终态 ⇒ 清；
    //   ② 列表不满 10 条 ⇒ 已经看全，确实没有本键 ⇒ 清；
    //   ③ 列表满 10 条且没命中 ⇒ 可能被挤出 ⇒ **保留键**，宁可让服务端回放旧单，
    //      也不能赌一个新键造成第二笔提现。
    if (payoutPending.value) {
      // 在途单已可见 ⇒ 结果已知（单已建），未知锁定解除；输入仍由 payoutPending 锁定
      const recent = (overview.value?.recentWithdraws || []) as { requestNo?: string | null }[];
      if (pendingRequestNo && recent.some((w) => w.requestNo === pendingRequestNo)) {
        withdrawUnknownLocked.value = false;
      }
    } else {
      const recent = (overview.value?.recentWithdraws || []) as { requestNo?: string | null }[];
      const matched = !!pendingRequestNo && recent.some((w) => w.requestNo === pendingRequestNo);
      // 中危 42：「看全且没有」只在当前商户上下文与未决意图一致时成立；
      // 上下文已切到另一商户时其列表看全也不能证明旧商户那笔不存在。
      const sameContext =
        props.role !== 'merchant' ||
        !pendingMerchantId ||
        pendingMerchantId === selectedMerchantId.value;
      const seenAll = sameContext && recent.length < RECENT_WITHDRAW_LIMIT;
      if (matched || seenAll) {
        withdrawPendingNotice.value = '';
        clearPendingWithdraw();
      }
    }
  } catch (e) {
    if (seq !== loadSeq) return;
    loadError.value = e instanceof Error ? e.message : '加载失败';
  }
  try {
    // 实名状态独立取：运营号段 400 / 网络失败只隐藏状态，不阻断钱包展示。
    const account = await merchantApi.account();
    if (seq === loadSeq) identityVerified.value = !!account?.verified;
  } catch {
    if (seq === loadSeq) identityVerified.value = null;
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

/** 商户端自助实名（提现打款合规），与消费者购物无关。 */
function goRealname() {
  uni.navigateTo({ url: '/pages/realname/realname' });
}

// 提现幂等键状态（接口层审计 H1）：跨提交持久——超时重试复用同键，语义见 submitWithdraw 内注释。
// 高危 19：键 + 意图快照落本地存储（pending-idempotency），杀进程/回收后重进仍恢复
// 同一键并保持锁定；只在内存时超时后杀进程再提就是第二笔。
let pendingRequestNo = '';
let pendingWithdrawCents = 0;
/** 幂等键绑定的意图快照：金额/商户/收款账户任一变化都不是同一次重试 */
let pendingMerchantId = '';
let pendingPayoutAccountId: number | null = null;

/** 清内存键 + 落盘键 + 解锁（成功/业务拒绝/终态核对/切换意图共用，禁止只清内存）。 */
function clearPendingWithdraw() {
  // 无内存键时也清本 role 槽：损坏记录核对确认后靠这里解除（中危 41）
  clearPendingWithdrawAttempt(pendingRequestNo || undefined, props.role);
  pendingRequestNo = '';
  pendingWithdrawCents = 0;
  pendingMerchantId = '';
  pendingPayoutAccountId = null;
  withdrawUnknownLocked.value = false;
}

/**
 * 键生成后、发请求前落盘：此后杀进程重进恢复同键原样重试，后端幂等回放。
 * 返回 false=未落盘（中危 39 fail-closed），调用方必须中止提交。
 */
function persistPendingWithdraw(): boolean {
  if (!pendingRequestNo) return false;
  return savePendingWithdrawAttempt({
    requestNo: pendingRequestNo,
    role: props.role,
    amountCents: pendingWithdrawCents,
    merchantId: pendingMerchantId,
    payoutAccountId: pendingPayoutAccountId,
    createdAt: Date.now()
  });
}

// 恢复上次未决意图（结果未知/在途）：锁定输入并回填金额/商户/账户，
// 用户只能原样重试（同键回放）或等 load() 核对到终态后自动清键。
{
  const restoredState = loadPendingWithdrawAttemptState(props.role);
  const restored = restoredState.kind === 'fresh' ? restoredState.attempt : null;
  if (restoredState.kind === 'stale' || restoredState.kind === 'corrupt') {
    // 中危 40/41：过期/损坏记录不自动删、不降级恢复；锁定新提交，
    // 先下拉刷新核对最近提现（load 核到终态/看全无此单后清键解锁）。
    if (restoredState.kind === 'stale') {
      pendingRequestNo = restoredState.attempt.requestNo;
      pendingWithdrawCents = restoredState.attempt.amountCents;
      pendingMerchantId = restoredState.attempt.merchantId;
      pendingPayoutAccountId = restoredState.attempt.payoutAccountId;
      if (restoredState.attempt.merchantId) {
        selectedMerchantId.value = restoredState.attempt.merchantId;
      }
    }
    withdrawUnknownLocked.value = true;
    withdrawPendingNotice.value =
      restoredState.kind === 'stale'
        ? '有一笔较早的提现结果尚未确认，已保留原单号：请下拉刷新核对最近提现，确认到终态前勿另行提现'
        : '本地保存的提现记录已损坏，无法确认上一笔结果：请下拉刷新核对最近提现，确认无在途单前勿另行提现';
  }
  if (restored) {
    pendingRequestNo = restored.requestNo;
    pendingWithdrawCents = restored.amountCents;
    pendingMerchantId = restored.merchantId;
    pendingPayoutAccountId = restored.payoutAccountId;
    amountYuan.value = centsToYuanDigits(restored.amountCents);
    if (restored.merchantId) selectedMerchantId.value = restored.merchantId;
    if (restored.payoutAccountId != null) {
      selectedPayoutAccountId.value = restored.payoutAccountId;
    }
    withdrawUnknownLocked.value = true;
    withdrawPendingNotice.value =
      '上一笔提现结果尚未确认（可能已提交），已恢复原单号：请下拉刷新核对，或以原金额重试确认，勿改金额另提';
  }
}

async function submitWithdraw() {
  // 入口同步守卫+置位：原实现置位在 refreshMe/确认弹窗两个 await 之后，
  // 在途可连点开多个确认面、改金额/商户/账户，第二个确认面生成第二笔。
  if (submitting.value) return;
  submitting.value = true;
  try {
    await submitWithdrawInner();
  } finally {
    submitting.value = false;
  }
}

async function submitWithdrawInner() {
  // MA-543：权限判定前先确保 me 已就绪——线长钱包页不刷新 me，冷启动/弱网 me 为 null 时
  // hasPerm(null) 恒 false，有权限的线长被误拒「没有提现权限」。不可知时不放行。
  try {
    await refreshMerchantMe();
  } catch {
    showError('网络异常，暂时无法确认提现权限，请重试');
    return;
  }
  // P2：权限前置裁剪——无权用户提交前提示，而非点击后才吃后端 403
  const requiredPerm =
    props.role === 'merchant' ? 'merchant:wallet:apply' : 'merchant:line-wallet:withdraw';
  if (!hasPerm(me.value, requiredPerm)) {
    showError('当前账号没有提现权限，请联系管理员');
    return;
  }
  // MA-514：在途期间禁止再次发起（按钮已禁用，这里再挡一次深链/陈旧状态）
  if (payoutPending.value) {
    showError('有一笔提现在途，请等待到账或失败后再发起');
    return;
  }
  const amountCents = yuanToCents(amountYuan.value);
  const available = Number(overview.value?.availableCents ?? 0);
  // 结果未知原样重试：钱可能已被冻结导致可用下降，不能用可用余额把幂等回放挡在门外
  const isUnknownRetry =
    withdrawUnknownLocked.value &&
    !!pendingRequestNo &&
    pendingWithdrawCents === amountCents &&
    pendingMerchantId === (selectedMerchantId.value || '') &&
    pendingPayoutAccountId === (selectedPayoutAccountId.value ?? null);
  const amountErr = validateWalletWithdrawAmount({
    amountCents,
    availableCents: available,
    minAmountCents: minWithdrawCents.value ?? undefined
  });
  if (amountErr === 'INVALID_AMOUNT') {
    showError('请输入金额');
    return;
  }
  if (amountErr === 'BELOW_MIN_AMOUNT' && !isUnknownRetry) {
    showError(`最低提现 ${fmtMoney(minWithdrawCents.value ?? 0)}`);
    return;
  }
  if (amountErr === 'EXCEEDS_AVAILABLE' && !isUnknownRetry) {
    showError(`超出可提现余额（最多 ${fmtMoney(available)}）`);
    return;
  }
  const merchantErr = validateWalletWithdrawMerchant({
    role: props.role,
    boundMerchantCount: boundMerchants.value.length,
    merchantId: selectedMerchantId.value
  });
  if (merchantErr === 'MERCHANT_REQUIRED') {
    showError('请先选择提现商户');
    return;
  }
  // §12#97：校验通过后先出确认面（对象 + 当前可用 + 本次提现 + 提现后余额 + 收款账户），
  // 用户确认后才调接口——原实现校验通过即直接提交，误触会直接发起资金动作。
  const who = multiMerchant.value
    ? selectedMerchantLabel.value
    : props.role === 'merchant'
      ? '当前商户'
      : '当前线长账号';
  const afterCents = Math.max(0, available - (amountCents ?? 0));
  const confirmed = await new Promise<boolean>((resolve) => {
    uni.showModal({
      title: '确认提现',
      content:
        `${who}｜当前可提现 ${fmtMoney(available)}，本次提现 ${fmtMoney(amountCents ?? 0)}，` +
        (feePreview.value
          ? `预估手续费 ${fmtMoney(feePreview.value.feeCents)}，预计到账 ${fmtMoney(feePreview.value.netCents)}（以实际到账为准），`
          : '') +
        `提现后可用余额约 ${fmtMoney(afterCents)}；款项将转入 ${selectedPayoutAccountLabel.value}，` +
        (props.role === 'merchant'
          ? '待审核期间可在本页撤回，审核通过进入打款后不可撤销。'
          : '提交后不可撤销。'),
      confirmText: '确认提现',
      cancelText: '再想想',
      success: (res) => resolve(res.confirm === true),
      fail: () => resolve(false)
    });
  });
  if (!confirmed) return;
  withdrawError.value = '';
  withdrawPendingNotice.value = '';
  try {
    // H53：多商户绑定必须显式指定提现商户；单商户/未知绑定交由后端自动解析
    // 接口层审计（2026-10-20）H1：requestNo 是后端幂等键，原实现每次点击重新生成——
    // 请求超时（结果未知）后重试会变成新的一笔，穿透后端去重造成重复扣减可提余额。
    // 改为：同金额的传输类失败重试复用同一 requestNo；成功或业务性失败后才换新。
    const intentChanged =
      pendingWithdrawCents !== amountCents ||
      pendingMerchantId !== (selectedMerchantId.value || '') ||
      pendingPayoutAccountId !== (selectedPayoutAccountId.value ?? null);
    if (!pendingRequestNo || intentChanged) {
      if (pendingRequestNo && withdrawUnknownLocked.value) {
        // 未知结果下改意图 = 第二笔：拒绝生成新键，先刷新核对上一笔
        showError('上一笔提现结果尚未确认，请先下拉刷新核对，确认前不能改金额或账户另提');
        return;
      }
      pendingRequestNo = buildWalletWithdrawRequestNo({
        nowMs: Date.now(),
        randomSuffix: secureRandomToken(5)
      });
      // 此处校验已保证 amountCents 非 null（INVALID_AMOUNT 先拦）；?? 仅为类型收窄
      pendingWithdrawCents = amountCents ?? 0;
      pendingMerchantId = selectedMerchantId.value || '';
      pendingPayoutAccountId = selectedPayoutAccountId.value ?? null;
    }
    // 高危 19：每次发请求前都落盘（同键重试也补落，首落失败时重试仍能持久化）
    // 中危 39：落盘失败 fail-closed——内存键杀进程即丢，继续提交可能第二笔
    if (!persistPendingWithdraw()) {
      withdrawUnknownLocked.value = true;
      showError('本地保存失败，无法安全提交提现，请清理存储空间后重试');
      return;
    }
    const body = buildWalletWithdrawBody({
      role: props.role,
      amountCents: amountCents!,
      requestNo: pendingRequestNo,
      merchantId: selectedMerchantId.value || undefined,
      boundMerchantCount: boundMerchants.value.length,
      payoutAccountId: selectedPayoutAccountId.value ?? undefined
    });
    if (props.role === 'merchant') {
      await merchantApi.walletWithdraw(body);
    } else {
      await merchantApi.lineWalletWithdraw(body);
    }
    clearPendingWithdraw();
    showSuccess('已提交');
    amountYuan.value = '';
    await load();
  } catch (e) {
    // MA-514：按状态码分类，不看文案（文案可改、语义不可变）。
    // - 202（打款已提交、渠道结果在途）：单已建 + 已冻结 + PAYING ⇒ **必须保留幂等键**，
    //   清键后再点一次就是第二笔提现；同时立即刷新让在途单可见，并禁用再次发起。
    // - 传输类 / 5xx（结果未知）：保留键，重试复用同键由后端幂等回放。
    // - 业务性失败（如余额不足）：服务端必然未受理，换新键避免下一笔被幂等拒绝。
    const kind = classifyWithdrawSubmitError({
      status: (e as { status?: number })?.status,
      retriableTransport: isRetriableMpTransportError(e)
    });
    const msg = e instanceof Error ? e.message : '提交失败';
    if (kind === 'PAYOUT_PENDING') {
      withdrawUnknownLocked.value = true;
      withdrawError.value = '';
      withdrawPendingNotice.value = msg;
      showSuccess('已提交，打款在途');
      // 不清金额：load() 失败时在途单不可见、输入仍锁定，清掉后横幅「以原金额重试」无从执行
      // （金额为空会被 INVALID_AMOUNT 拦下）。终态后 load() 解锁，用户可改金额再提。
      await load();
      return;
    }
    if (kind === 'BUSINESS_REJECTED') {
      clearPendingWithdraw();
    } else {
      // 传输类/5xx 结果未知：锁定意图，只许原样重试或刷新核对
      withdrawUnknownLocked.value = true;
    }
    withdrawError.value = msg;
    showError(msg);
  }
}

onPageShow(async () => {
  await loadMerchantFlags({ refresh: true });
  await load();
});

/**
 * 提现审核 / 打款由运营与支付通道异步处理：还有未到终态的提现单时每 10 秒静默跟进一次，
 * 全部到终态即停表。load() 在已有快照时不闪 loading，可安全重复调用。
 */
useAutoRefresh({
  intervalMs: 10_000,
  load,
  shouldContinue: () =>
    (overview.value?.recentWithdraws || []).some((w) => !isTerminalWithdrawStatus(w.status)),
  maxDurationMs: 300_000,
  canRefresh: () => !submitting.value && isMerchantLoggedIn()
});

/**
 * 2026-11-10：页面层（wallet / line-wallet）开了 enablePullDownRefresh，但下拉回调必须写在
 * 页面实例上，组件里注册的 onPullDownRefresh 在小程序端不会触发。这里暴露 reload 给外壳页调用。
 */
defineExpose({ reload: load });
</script>

<style scoped>
.summary-card,
.action-card,
.section {
  background: var(--card-bg);
  border-radius: var(--card-radius);
  padding: 28rpx;
  margin-bottom: 20rpx;
  border: 1rpx solid var(--card-border);
}
/* 2026-12-13 用户要求：余额主数字居中（改前是「可用余额」在左、金额在右的一行） */
.summary-card {
  text-align: center;
}
.role-tag {
  font-size: var(--font-size-sm);
  color: var(--brand);
  font-weight: 600;
}
.name {
  display: block;
  margin-top: var(--gap-xs);
  color: var(--text-muted);
  font-size: var(--font-size-caption);
}
.bal-row {
  display: block;
  margin-top: var(--gap-md);
}
.bal-label {
  display: block;
  color: var(--text-muted);
}
.bal-value {
  display: block;
  font-size: var(--font-size-display);
  font-weight: 700;
  color: var(--text-primary);
}
.bal-sub {
  display: flex;
  justify-content: center;
  gap: var(--gap-md);
  margin-top: 12rpx;
  color: var(--text-subtle);
  font-size: var(--font-size-sm);
}
.amount-field {
  display: flex;
  align-items: center;
  width: 100%;
  height: 108rpx;
  min-height: 108rpx;
  margin-bottom: var(--gap-sm);
  padding: 0 28rpx;
  box-sizing: border-box;
  /* 2026-11-02：灰底+灰边看起来像禁用态；改白底 + 浅边，输入区更像可编辑控件 */
  background: #ffffff;
  border: 1rpx solid #e2e8f0;
  border-radius: var(--radius-panel);
}
.amount-input {
  flex: 1;
  width: 100%;
  height: 108rpx;
  min-height: 108rpx;
  margin: 0;
  padding: 0;
  border: none;
  background: transparent;
  font-size: var(--font-size-xl);
  color: var(--text-primary);
  line-height: normal;
}
.amount-field :deep(uni-input),
.amount-field :deep(.uni-input-wrapper),
.amount-field :deep(.uni-input-input),
.amount-field :deep(input) {
  width: 100% !important;
  height: 108rpx !important;
  min-height: 108rpx !important;
  line-height: normal !important;
  font-size: var(--font-size-xl) !important;
  color: var(--text-primary) !important;
}
.withdraw-all {
  flex-shrink: 0;
  color: var(--brand);
  font-size: var(--font-size-md);
  font-weight: 600;
  min-width: 88rpx;
  min-height: 88rpx;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}
.amount-ph {
  color: var(--text-subtle);
  font-size: var(--font-size-md);
  line-height: normal;
}
.withdraw-hint {
  display: block;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  margin: -6rpx 0 12rpx;
}
.identity-row {
  display: flex;
  align-items: center;
  min-height: 88rpx;
  /* 2026-12-14 热区可证：补最小宽度 */
  min-width: 88rpx;
  box-sizing: border-box;
  padding: 0 var(--page-gutter);
  margin-bottom: 12rpx;
  border: 1rpx solid var(--card-border);
  border-radius: var(--radius-card);
}
.identity-warn {
  font-size: var(--font-size-body);
  color: var(--color-warning);
}
.identity-ok {
  display: block;
  font-size: var(--font-size-sm);
  color: var(--color-success);
  margin-bottom: 12rpx;
}
.picker {
  margin-bottom: var(--gap-sm);
  padding: 20rpx var(--page-gutter);
  background: var(--page-bg);
  border: 1rpx solid var(--color-border);
  border-radius: var(--radius-panel);
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
}
.payout-settings-link {
  margin-bottom: var(--gap-sm);
  min-height: 88rpx;
  min-width: 88rpx;
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  box-sizing: border-box;
  color: var(--brand);
  font-size: var(--font-size-sm);
  font-weight: 600;
}
.tip {
  display: block;
  margin-top: 12rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  line-height: 1.45;
}
.section-title {
  font-weight: 600;
  margin-bottom: 12rpx;
  display: block;
}
.row-item {
  padding: var(--gap-sm) 0;
  border-bottom: 1rpx solid var(--color-border-subtle);
}
.row-item.located {
  background: var(--color-primary-soft);
  border-radius: var(--radius-tag);
  padding-left: var(--gap-xs);
  padding-right: var(--gap-xs);
}
.row-main {
  display: flex;
  justify-content: space-between;
  gap: var(--gap-sm);
  font-size: var(--font-size-md);
}
.row-sub {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  margin-top: 4rpx;
  display: block;
  /* 长回执/备注不撑破行布局，与其他列表页 ellipsis 口径一致 */
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.row-sub.fail {
  color: var(--color-danger);
}
/* MA-407 确认收款入口：只有待确认单出现。
   2026-12-17：整块实心按钮收敛到 app-button primary 后，本容器只负责「按钮 + 说明」两行的间距，
   不再自带品牌底/描边；.confirm-btn（白字标签）随之删除（模板无引用）。 */
.confirm-row {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: var(--gap-xs);
  width: 100%;
  margin-top: 14rpx;
  box-sizing: border-box;
}
.confirm-hint {
  font-size: var(--font-size-sm);
  color: var(--text-muted);
  line-height: 1.4;
  text-align: center;
}
.status {
  color: var(--brand);
  font-weight: 500;
}
.credit {
  color: var(--brand);
  font-weight: 600;
}
.debit {
  color: var(--color-danger);
  font-weight: 600;
}
.banner-err {
  background: #f9eded;
  color: var(--color-danger);
  padding: var(--gap-sm) 20rpx;
  border-radius: var(--radius-control);
  margin-bottom: var(--gap-sm);
  font-size: var(--font-size-body);
}
/* MA-514：202 在途提示——不是错误，用中性提示条（不红、不诱导重试） */
.banner-info {
  background: var(--warning-soft);
  border: 1rpx solid var(--color-border);
  color: var(--text-primary);
  padding: var(--gap-sm) 20rpx;
  border-radius: var(--radius-control);
  margin-bottom: var(--gap-sm);
  font-size: var(--font-size-body);
  line-height: 1.45;
}
.pending-hint {
  display: block;
  margin-top: 12rpx;
  font-size: var(--font-size-sm);
  color: var(--color-warning);
  line-height: 1.4;
}
.banner-retry {
  margin-left: var(--gap-sm);
  text-decoration: underline;
  /* 2026-12-14 热区可证：视觉不变，纵向用伪元素扩到 88rpx */
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 32rpx;
  box-sizing: border-box;
}
.banner-retry::after {
  content: '';
  position: absolute;
  inset: -28rpx 0;
}
.loading-inline {
  text-align: center;
  color: var(--text-subtle);
  padding: 40rpx;
}
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
</style>
