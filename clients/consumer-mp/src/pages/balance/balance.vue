<template>
  <view class="page-root">
    <app-nav-bar title="余额明细" />
    <view class="page-body">
      <view role="button" class="summary" @click="goRecharge">
        <view class="summary-main">
          <text class="summary-label">可用余额</text>
          <text class="summary-value">{{ balanceYuan }}</text>
          <text v-if="frozenYuan !== '¥0.00'" class="summary-sub">冻结 {{ frozenYuan }}</text>
        </view>
        <text class="summary-link app-link-chevron">去充值</text>
      </view>

      <view class="card">
        <view class="card-head">
          <text class="card-title">流水记录</text>
        </view>
        <list-skeleton v-if="loading && !transactions.length" :rows="4" label="流水" />
        <error-state
          v-else-if="loadError && !transactions.length"
          :title="loadError"
          hint="请检查网络后重试"
          @retry="loadTransactions(true)"
        />
        <view v-else-if="!transactions.length" class="empty">
          <text class="empty-title">暂无余额流水</text>
          <text class="empty-hint">购物扣款、退款与充值会出现在这里</text>
        </view>
        <view v-else class="log-list">
          <view v-for="item in transactions" :key="item.transactionId" class="log-row">
            <view class="log-main">
              <text class="log-title">{{ transactionLabel(item.businessType) }}</text>
              <text class="log-time">{{ formatTransactionTime(item.createdAt) }}</text>
              <text v-if="item.businessId" class="log-meta"
                >单号 {{ displayBizNo(item.businessId) }}</text
              >
              <text v-if="item.balanceAfterCents != null" class="log-meta"
                >余额 {{ fmtMoney(item.balanceAfterCents) }}</text
              >
            </view>
            <text
              class="log-amount"
              :class="{ income: !isHoldType(item.businessType) && item.amountCents > 0 }"
              >{{ formatTransactionAmount(item.businessType, item.amountCents) }}</text
            >
          </view>
          <view v-if="hasMore" class="more" role="button" @click="loadTransactions(false)">
            {{ loading ? UI_COPY.loading : `加载更多（已显示 ${transactions.length} 条）` }}
          </view>
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { showError } from '@/utils/notify';
import { onShow, onPullDownRefresh, onReachBottom } from '@dcloudio/uni-app';
import { useAutoRefresh } from '@/composables/use-auto-refresh';
import type { AccountDto, BalanceTransactionDto } from '@aicabinet/shared-types';
import { formatDateTimeShort, fmtMoney, displayBizNo } from '@aicabinet/shared-uni/format';
import { consumerApi, ensureConsumerAuth, isConsumerLoggedIn } from '@/utils/consumer-api';
import { availableCents } from '@/utils/account';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';

const PAGE_SIZE = 20;
const loading = ref(false);
const balanceYuan = ref('--');
const frozenYuan = ref('¥0.00');
const account = ref<AccountDto | null>(null);
const transactions = ref<BalanceTransactionDto[]>([]);
const loadError = ref('');
const page = ref(0);
const hasMore = ref(false);

async function refreshAll() {
  await loadAccount();
  await loadTransactions(true);
}

onShow(async () => {
  if (!(await ensureConsumerAuth()) || !isConsumerLoggedIn()) {
    uni.navigateTo({
      url: '/pages/login/login?redirect=' + encodeURIComponent('/pages/balance/balance')
    });
    return;
  }
  await refreshAll();
});

/**
 * 充值到账 / 扣款落账都是后端异步回调（微信支付回调通常几秒内到账）：进页面后 60 秒内
 * 每 8 秒静默跟进一次，之后自动停表 —— 不必手动下拉才看得到余额变化。
 *
 * 已「加载更多」时不轮询：refreshAll 会把列表重置回第一页，会吞掉用户的翻页结果。
 */
useAutoRefresh({
  intervalMs: 8000,
  load: refreshAll,
  maxDurationMs: 60_000,
  canRefresh: () => !loading.value && page.value === 0
});

onPullDownRefresh(() => refreshAll().finally(() => uni.stopPullDownRefresh()));

// 触底自动加载：与 orders 页口径一致（接口层审计 中-2；loadTransactions 内有 hasMore/loading 守卫）
onReachBottom(() => {
  if (hasMore.value) void loadTransactions(false);
});

async function loadAccount() {
  try {
    account.value = await consumerApi.account();
    balanceYuan.value = fmtMoney(availableCents(account.value));
    const frozen = Number(account.value?.frozenCents ?? 0);
    frozenYuan.value = fmtMoney(Number.isFinite(frozen) ? frozen : 0);
  } catch {
    balanceYuan.value = '--';
    frozenYuan.value = '¥0.00';
  }
}

function loadTransactions(reset = true): Promise<void> {
  if (loading.value) return Promise.resolve();
  if (!reset && !hasMore.value) return Promise.resolve();
  loading.value = true;
  if (reset) loadError.value = '';
  const nextPage = reset ? 0 : page.value + 1;
  return consumerApi
    .balanceTransactions(nextPage, PAGE_SIZE)
    .then((data) => {
      const items = data.items || [];
      const total = Number(data.total ?? items.length);
      if (reset) {
        transactions.value = items;
      } else {
        const seen = new Set(transactions.value.map((t) => t.transactionId));
        transactions.value = transactions.value.concat(
          items.filter((t) => t.transactionId && !seen.has(t.transactionId))
        );
      }
      page.value = nextPage;
      hasMore.value =
        items.length >= PAGE_SIZE &&
        transactions.value.length < Math.max(total, transactions.value.length);
    })
    .catch((e) => {
      // 初次加载（reset）失败时页面渲染持久 error-state，同一错误不重复弹 toast；
      // 翻页/下拉追加失败无 error-state，才需要 toast（2026-10-23 审计 B2）。
      const msg = e instanceof Error ? e.message : '加载失败';
      if (reset) loadError.value = msg;
      else showError(msg);
    })
    .finally(() => {
      loading.value = false;
    });
}

/**
 * 纯冻结/释放类流水：只调整账户冻结额，可用余额前后不变。
 * 这类流水不带正负号展示（方向由标题表达），否则会出现
 * 「开门预授权冻结 -¥50.00」与并列的「余额 ¥500.00」互相矛盾的观感。
 * 需与后端 BalanceLedgerService#holdSignedAmount 的类型集合保持一致。
 */
function isHoldType(type?: string) {
  return (
    type === 'PREAUTH_FREEZE' ||
    type === 'PREAUTH_RELEASE' ||
    type === 'BALANCE_REFUND_FREEZE' ||
    type === 'BALANCE_REFUND_RELEASE'
  );
}

function transactionLabel(type?: string) {
  if (type === 'CHARGE') return '购物扣款';
  if (type === 'REFUND') return '订单退款';
  if (type === 'ADMIN_ADJUST') return '运营调整';
  if (type === 'ADJUST_CHARGE') return '订单补扣';
  if (type === 'RECHARGE') return '余额充值';
  if (type === 'PREAUTH_FREEZE') return '开门预授权冻结';
  if (type === 'PREAUTH_RELEASE') return '开门预授权释放';
  if (type === 'PREAUTH_CAPTURE') return '开门预授权冲抵';
  if (type === 'BALANCE_REFUND_FREEZE') return '退款申请冻结';
  if (type === 'BALANCE_REFUND_RELEASE') return '退款冻结释放';
  if (type === 'BALANCE_REFUND') return '余额退款';
  return '余额变动';
}

function formatTransactionTime(value?: string) {
  return formatDateTimeShort(value);
}

function formatTransactionAmount(type?: string, cents?: number) {
  const amount = cents || 0;
  const signed = fmtMoney(Math.abs(amount));
  if (isHoldType(type)) return signed;
  if (amount > 0) return `+${signed}`;
  if (amount < 0) return `-${signed}`;
  return signed;
}

function goRecharge() {
  uni.navigateTo({ url: '/pages/recharge/recharge' });
}
</script>

<style scoped>
.page-root {
  min-height: 100%;
  padding: 0;
  background: var(--page-bg, #ededed);
  box-sizing: border-box;
}
.page-body {
  padding: var(--gap-md) var(--page-gutter, var(--gap-md)) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.summary {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 20rpx;
  padding: var(--gap-lg);
  border-radius: var(--radius-card);
  background: #ffffff;
  border: none;
  width: 100%;
  max-width: 100%;
  box-sizing: border-box;
  margin: 0 0 var(--gap-md);
}
.summary-main {
  flex: 1;
  min-width: 0;
}
.summary-label {
  display: block;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}
.summary-value {
  display: block;
  margin-top: var(--gap-xs);
  font-size: 56rpx;
  font-weight: 800;
  line-height: 1;
  /* 余额是中性金额：层级靠字号字重，不占用品牌色（与订单金额同一口径，MA-503） */
  color: var(--text-primary);
  font-variant-numeric: tabular-nums;
}
.summary-sub {
  display: block;
  margin-top: 10rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted, #849087);
}
.summary-link {
  flex-shrink: 0;
  font-size: var(--font-size-body);
  color: var(--brand);
  font-weight: 600;
}
.card {
  margin: 0;
  padding: 28rpx var(--page-gutter, var(--gap-md));
  border-radius: var(--radius-card);
  background: var(--card-bg, #ffffff);
  width: 100%;
  max-width: 100%;
  box-sizing: border-box;
  box-shadow: 0 6rpx 18rpx rgba(15, 23, 42, 0.04);
}
.card-head {
  margin-bottom: var(--gap-xs);
}
.card-title {
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--text-primary, #1b3027);
}
.empty {
  padding: 48rpx 0 var(--gap-lg);
  text-align: center;
  color: var(--text-muted, #8a968e);
  font-size: var(--font-size-body);
}
.empty-title {
  display: block;
  font-size: var(--font-size-body);
  color: var(--text-muted, #4b5563);
}
.empty-hint {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-sm);
  color: var(--text-subtle, #9aa4a0);
}
.log-row {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  padding: 22rpx 0;
  border-bottom: 1rpx solid var(--color-border-subtle, #f0f2f1);
}
.log-row:last-child {
  border-bottom: none;
}
.log-main {
  flex: 1;
  min-width: 0;
  padding-right: var(--gap-sm);
}
.log-title {
  display: block;
  font-size: var(--font-size-md);
  color: var(--text-primary, #1f2a24);
}
.log-time,
.log-meta {
  display: block;
  word-break: break-all;
  margin-top: 6rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle, #9aa4a0);
}
.log-amount {
  font-size: var(--font-size-lg);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  color: var(--text-primary, #1f2a24);
}
.log-amount.income {
  /* 收入/退款入账用正向色；支出保持上面的中性深色，两者按符号区分（2026-12-05 UI 审查） */
  color: var(--color-pos);
}
.more {
  padding: var(--gap-md) 0 var(--gap-xs);
  text-align: center;
  font-size: var(--font-size-caption);
  color: var(--brand);
}
</style>
