<template>
  <view class="page-root">
    <app-nav-bar title="余额明细" />
    <offline-pill />
    <view class="page-body">
      <view role="button" class="summary" @click="goRecharge">
        <view class="summary-main">
          <text class="summary-label">可用余额</text>
          <text class="summary-value">{{ balanceYuan }}</text>
          <text v-if="frozenYuan !== '¥0.00'" class="summary-sub"
            >冻结 {{ frozenYuan }}
            <template v-if="totalCents != null">
              · 总余额 {{ fmtMoney(totalCents) }}</template
            ></text
          >
          <text v-if="accountLoadFailed" class="summary-sub warn">余额刷新失败，请下拉重试</text>
        </view>
        <text class="summary-link app-link-chevron">{{
          rechargeUnavailable ? '充值暂未开通' : '去充值'
        }}</text>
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
        <empty-state
          v-else-if="!transactions.length"
          compact
          title="暂无余额流水"
          hint="购物扣款、退款与充值会出现在这里"
        >
          <app-button
            :label="rechargeUnavailable ? '充值暂未开通' : '去充值'"
            @click="goRecharge"
          />
        </empty-state>
        <view v-else class="log-list">
          <view v-if="loadError" class="refresh-banner">
            <text>流水刷新失败，当前显示的是上次数据</text>
            <text role="button" class="refresh-retry" @click="loadTransactions(true)">重试</text>
          </view>
          <view v-for="item in transactions" :key="item.transactionId" class="log-row">
            <view class="log-main">
              <text class="log-title">{{ transactionLabel(item.businessType) }}</text>
              <text v-if="item.reason" class="log-meta">{{ item.reason }}</text>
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
import { computed, ref } from 'vue';
import { loadConsumerFlags } from '@/utils/feature-flags';
import { isRechargeAvailable } from '@/utils/recharge-availability';
import { showError } from '@/utils/notify';
import { onShow, onPullDownRefresh, onReachBottom } from '@dcloudio/uni-app';
import { useAutoRefresh } from '@/composables/use-auto-refresh';
import type { AccountDto, BalanceTransactionDto } from '@aicabinet/shared-types';
import { formatDateTimeMinute, fmtMoney, displayBizNo } from '@aicabinet/shared-uni/format';
import OfflinePill from '@/components/offline-pill.vue';
import { consumerApi, ensureConsumerAuth, isConsumerLoggedIn } from '@/utils/consumer-api';
import { availableCents, hasKnownAccountBalance } from '@/utils/account';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';

const PAGE_SIZE = 20;
const loading = ref(false);
const balanceYuan = ref('—');
const frozenYuan = ref('暂无'); // 加载前/失败未知，不假 ¥0.00
const account = ref<AccountDto | null>(null);
/** 账面总额（可用+冻结）：门禁 R1 禁页面直读账面字段，用唯一可用口径入口派生还原。 */
const totalCents = computed<number | null>(() => {
  const acc = account.value;
  // 可用与冻结任一未知 ⇒ 总余额未知，不把未知当 0 低估
  if (!acc || acc.frozenCents == null) return null;
  if (!hasKnownAccountBalance(acc)) return null;
  const frozen = Number(acc.frozenCents);
  if (!Number.isFinite(frozen) || frozen < 0) return null;
  return availableCents(acc) + frozen;
});
const transactions = ref<BalanceTransactionDto[]>([]);
const loadError = ref('');
const page = ref(0);
const hasMore = ref(false);
/** 账户请求在途（2026-12-10 §21 P3）：纳入 `canRefresh`，避免轮询 tick 与在途的 `refreshAll` 叠请求 */
const accountLoading = ref(false);
/** 账户取不到（2026-12-10 §21 P3）：原先只静默显示「--」，用户不知道余额没刷新 */
const accountLoadFailed = ref(false);
/** 2026-12-24 支付宝审查：支付未开通时不引导「去充值」死路。 */
const alipayPayLive = ref(false);
const configLoaded = ref(false);
let isMpAlipay = false;
// #ifdef MP-ALIPAY
isMpAlipay = true;
// #endif
const rechargeUnavailable = computed(
  () =>
    isMpAlipay &&
    configLoaded.value &&
    !isRechargeAvailable({ alipayPayLive: String(alipayPayLive.value) }, 'alipay')
);
/** 账户请求的代际计数：迟到的旧响应不得覆盖新余额（列表侧已有 `txSeq`，账户侧原先没有） */
let accountSeq = 0;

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
  void loadConsumerFlags().then((cfg) => {
    alipayPayLive.value = cfg?.alipayPayLive === 'true';
    configLoaded.value = true;
  });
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
  canRefresh: () => !loading.value && !accountLoading.value && page.value === 0
});

onPullDownRefresh(() => refreshAll().finally(() => uni.stopPullDownRefresh()));

// 触底自动加载：与 orders 页口径一致（接口层审计 中-2；loadTransactions 内有 hasMore/loading 守卫）
onReachBottom(() => {
  if (hasMore.value) void loadTransactions(false);
});

async function loadAccount() {
  const seq = ++accountSeq;
  accountLoading.value = true;
  try {
    const acc = await consumerApi.account();
    if (seq !== accountSeq) return;
    account.value = acc;
    balanceYuan.value = !hasKnownAccountBalance(acc) ? '暂无' : fmtMoney(availableCents(acc));
    frozenYuan.value = fmtMoney(acc?.frozenCents); // 缺失显暂无，不假 ¥0.00
    accountLoadFailed.value = false;
  } catch {
    if (seq !== accountSeq) return;
    if (account.value) {
      accountLoadFailed.value = true;
      return;
    }
    balanceYuan.value = '—';
    frozenYuan.value = '暂无';
    // 2026-12-10 §21 P3：失败不再静默 —— 余额区给一行提示（不用 toast，避免 8s 轮询刷屏）
    accountLoadFailed.value = true;
  } finally {
    if (seq === accountSeq) accountLoading.value = false;
  }
}

/**
 * 流水请求的代际计数。
 *
 * 🔴 2026-12-10 审查 §7 P3：原先入口是**无条件** `if (loading.value) return`，
 * 于是「翻页在途时 onShow 的 reset」被整条丢弃：列表停在旧数据，且此时 `page !== 0`
 * 自动轮询又被 `canRefresh` 关掉 ⇒ 用户只能手动下拉才看得到新流水。
 *
 * 现改为：reset（onShow / 下拉 / 轮询）**可以抢占**在途的追加请求，迟到的旧响应按代际丢弃；
 * 只有「追加（翻页）」才继续受 loading 闩约束（避免触底连发两页）。
 */
let txSeq = 0;

function loadTransactions(reset = true): Promise<void> {
  if (!reset && !hasMore.value) return Promise.resolve();
  if (!reset && loading.value) return Promise.resolve();
  const seq = ++txSeq;
  loading.value = true;
  if (reset) loadError.value = '';
  const nextPage = reset ? 0 : page.value + 1;
  return consumerApi
    .balanceTransactions(nextPage, PAGE_SIZE)
    .then((data) => {
      // 已被更新的请求（onShow / 下拉 的 reset）取代 ⇒ 整拍丢弃，不改列表也不改页码
      if (seq !== txSeq) return;
      const items = data.items || [];
      const totalKnown =
        data.total != null && Number.isFinite(Number(data.total)) && Number(data.total) >= 0;
      const total = totalKnown ? Number(data.total) : null;
      if (reset) {
        transactions.value = items;
      } else {
        const seen = new Set(transactions.value.map((t) => t.transactionId));
        transactions.value = transactions.value.concat(
          items.filter((t) => t.transactionId && !seen.has(t.transactionId))
        );
      }
      page.value = nextPage;
      // total 未知时满页只能推断可能还有下一页（原按 items.length 当 total，满页也判无更多=翻页死路）
      hasMore.value =
        items.length >= PAGE_SIZE && (total == null || transactions.value.length < total);
    })
    .catch((e) => {
      if (seq !== txSeq) return;
      // 初次加载（reset）失败时页面渲染持久 error-state，同一错误不重复弹 toast；
      // 翻页/下拉追加失败无 error-state，才需要 toast（2026-10-23 审计 B2）。
      const msg = e instanceof Error ? e.message : '加载失败';
      if (reset) loadError.value = msg;
      else showError(msg);
    })
    .finally(() => {
      // 迟到的旧请求不得把新请求的 loading 提前关掉
      if (seq === txSeq) loading.value = false;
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
  // 带年份，避免跨年歧义（2026-12-24 体验审查时间格式收敛）
  return formatDateTimeMinute(value, '暂无');
}

function formatTransactionAmount(type?: string, cents?: number | null) {
  if (cents == null || !Number.isFinite(Number(cents))) return '暂无';
  const amount = Number(cents);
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
  background: var(--page-bg);
  box-sizing: border-box;
}
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.summary {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: 20rpx;
  padding: var(--gap-lg);
  border-radius: var(--radius-card);
  background: var(--card-bg);
  border: none;
  width: 100%;
  /* 2026-12-14 热区可证（宽度已有，补最小高度） */
  min-height: 88rpx;
  box-sizing: border-box;
  max-width: 100%;
  box-sizing: border-box;
  margin: 0 0 var(--gap-md);
}
.summary-main {
  flex: 1;
  min-width: 0;
  /* 2026-12-13 用户要求：数字 + 标签块一律居中（与积分/充值/会员页同口径） */
  text-align: center;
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
  color: var(--text-muted);
}
.summary-sub.warn {
  color: var(--warning);
}
.summary-link {
  flex-shrink: 0;
  font-size: var(--font-size-body);
  color: var(--brand);
  font-weight: 600;
}
.card {
  margin: 0;
  padding: 28rpx var(--page-gutter);
  border-radius: var(--radius-card);
  background: var(--card-bg);
  width: 100%;
  max-width: 100%;
  box-sizing: border-box;
}
.card-head {
  margin-bottom: var(--gap-xs);
}
.refresh-banner {
  display: flex;
  justify-content: space-between;
  gap: var(--gap-sm);
  margin-bottom: var(--gap-sm);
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
  box-sizing: border-box;
}
.card-title {
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--text-primary);
}
.empty {
  padding: 48rpx 0 var(--gap-lg);
  text-align: center;
  color: var(--text-muted);
  font-size: var(--font-size-body);
}
.empty-title {
  display: block;
  font-size: var(--font-size-body);
  color: var(--text-muted);
}
.empty-hint {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.log-row {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  padding: 22rpx 0;
  border-bottom: 1rpx solid var(--color-border-subtle);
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
  color: var(--text-primary);
}
.log-time,
.log-meta {
  display: block;
  word-break: break-all;
  margin-top: 6rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.log-amount {
  font-size: var(--font-size-lg);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  color: var(--text-primary);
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
  /* 2026-12-14 热区可证（整行可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
</style>
