<template>
  <view class="page">
    <app-nav-bar title="结算明细" home-url="/pages/home/home" />
    <app-underline-tabs layout="auto" :items="tabs" :value="tab" @change="switchTab" />
    <view class="page-body">
      <!-- 2026-12-09：账单只给流量费汇总、结算页看不到调整单——商户被扣钱无从核对。
           本页承载两处明细：费用逐条（租金/流量费）与月结调整记录（只读）。 -->
      <view v-if="tab === 'fee'" class="filter-row">
        <text
          v-for="f in feeFilters"
          :key="f.value"
          role="button"
          class="aux-link"
          :class="{ active: feeStatus === f.value }"
          :aria-label="'筛选' + f.label"
          @click="setFeeStatus(f.value)"
          >{{ f.label }}</text
        >
      </view>

      <list-skeleton
        v-if="loading && !rows.length"
        :rows="4"
        :label="tab === 'fee' ? '费用' : '调整'"
      />
      <error-state v-else-if="error && !rows.length" :title="error" @retry="() => load()" />
      <empty-state
        v-else-if="!rows.length"
        :title="tab === 'fee' ? '暂无费用记录' : '暂无调整记录'"
        :hint="
          tab === 'fee'
            ? '租金、流量费按日扣记，结算后标记为已结清'
            : '月结金额有调整时会出现在这里'
        "
      />

      <view v-else>
        <!-- 2026-12-09 复审 P2：服务端 listFeeLedgers 硬截断 200 条（.last("limit 200")），
             不说明就是静默截断——商户会把「最近 200 条」当成全部费用。 -->
        <!-- 2026-12-09 复审 #29：两个 tab 都以「后端 total > 已返回条数」判定截断，文案带总数 -->
        <text v-if="truncated" class="meta"
          >共 {{ totalCount }} 条，仅显示最近
          {{ rows.length }} 条（按时间倒序）；更早记录请在运营后台导出</text
        >
        <!-- 费用明细 -->
        <template v-if="tab === 'fee'">
          <view v-for="row in fees" :key="'fee-' + row.ledgerId" class="card item">
            <view class="head">
              <text class="tag" :class="row.status === 'SETTLED' ? 'done' : 'pending'">{{
                feeStatusLabel(row.status)
              }}</text>
              <text class="time">{{ row.feeDate || '' }}</text>
            </view>
            <view class="amount-row">
              <text class="type">{{ feeTypeLabel(row.feeType) }}</text>
              <text class="amount">{{ money(row.amountCents) }}</text>
            </view>
            <text v-if="feeMeta(row)" class="meta">{{ feeMeta(row) }}</text>
            <text v-if="row.remark" class="meta">{{ row.remark }}</text>
          </view>
        </template>

        <!-- 月结调整 -->
        <template v-else>
          <view v-for="row in adjustments" :key="'adj-' + row.adjustmentNo" class="card item">
            <view class="head">
              <text class="tag" :class="adjStatusClass(row.status)">{{
                adjStatusLabel(row.status)
              }}</text>
              <text class="time">{{ row.periodMonth || '' }}</text>
            </view>
            <view class="amount-row">
              <text class="type">{{ row.adjustmentNo || '' }}</text>
              <text class="amount" :class="{ neg: Number(row.merchantDeltaCents || 0) < 0 }">{{
                signedMoney(row.merchantDeltaCents)
              }}</text>
            </view>
            <text v-if="adjMeta(row)" class="meta">{{ adjMeta(row) }}</text>
            <text v-if="row.reason" class="meta">原因：{{ row.reason }}</text>
            <text v-if="row.reviewRemark" class="meta">审批意见：{{ row.reviewRemark }}</text>
          </view>
        </template>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { onLoad, onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { fmtMoney, formatDateTimeShort } from '@aicabinet/shared-uni/format';
import { adjustmentMeta, feeSettledLabel } from '@/utils/list-meta-display';
import { loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import ErrorState from '@aicabinet/shared-uni/components/error-state.vue';
import ListSkeleton from '@aicabinet/shared-uni/components/list-skeleton.vue';
import { hasPerm, isMerchantLoggedIn, merchantApi } from '@/utils/merchant-api';
import { seedMerchantMeDisplayCache, useMerchantMe } from '@/composables/useMerchantMe';
import { isRetriableMpTransportError } from '@aicabinet/shared-uni/request';

// 2026-12-09 复审 #29：后端改为 PageResult（items + total），行类型要从 items 取。
type FeeRow = Awaited<ReturnType<typeof merchantApi.settlementFeeLedgers>>['items'][number];
type AdjustRow = Awaited<ReturnType<typeof merchantApi.settlementAdjustments>>['items'][number];

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const tabs = [
  { key: 'fee', label: '费用明细' },
  { key: 'adjust', label: '调整记录' }
];
const feeFilters = [
  { value: '', label: '全部' },
  { value: 'PENDING', label: '待结清' },
  { value: 'SETTLED', label: '已结清' }
];

const tab = ref<'fee' | 'adjust'>('fee');
const feeStatus = ref('');
const loading = ref(true);
const error = ref('');
const fees = ref<FeeRow[]>([]);
const adjustments = ref<AdjustRow[]>([]);
const feeTotal = ref(0);
const adjustTotal = ref(0);
const rows = computed<Array<FeeRow | AdjustRow>>(() =>
  tab.value === 'fee' ? fees.value : adjustments.value
);
// 2026-12-09 复审 #29：用后端 total 判定是否截断——原先靠 length >= 200 猜，
// 恰好 200 条时会误报「更早记录请导出」。
const totalCount = computed(() => (tab.value === 'fee' ? feeTotal.value : adjustTotal.value));
const truncated = computed(() => totalCount.value > rows.value.length);

const formatTime = (t?: string | null) => formatDateTimeShort(t, '');
const feeMeta = (row: { settledAt?: string }) => feeSettledLabel(row, formatTime);
const adjMeta = (row: { billNo?: string; createdAt?: string; reviewedAt?: string }) =>
  adjustmentMeta(row, formatTime);
const money = (cents?: number | null) => fmtMoney(cents);
const signedMoney = (cents?: number | null) => {
  if (cents == null || !Number.isFinite(Number(cents))) return fmtMoney(null);
  const v = Number(cents);
  return `${v >= 0 ? '+' : ''}${fmtMoney(v)}`;
};
// lane B：未知状态/类型不得冒充「待结清/待审批」，英文码不得直接露出。
const feeStatusLabel = (status?: string) =>
  status === 'SETTLED' ? '已结清' : status === 'PENDING' ? '待结清' : '未知状态';
const feeTypeLabel = (type?: string) =>
  type === 'REN' ? '租金' : type === 'DATA' ? '流量费' : '费用';
const adjStatusLabel = (status?: string) =>
  status === 'APPROVED'
    ? '已通过'
    : status === 'REJECTED'
      ? '已驳回'
      : status === 'PENDING'
        ? '待审批'
        : '未知状态';
const adjStatusClass = (status?: string) =>
  status === 'APPROVED' ? 'done' : status === 'REJECTED' ? 'rejected' : 'pending';

function switchTab(key: string) {
  if (tab.value === key) return;
  tab.value = key === 'adjust' ? 'adjust' : 'fee';
  void load();
}

function setFeeStatus(value: string) {
  if (feeStatus.value === value) return;
  feeStatus.value = value;
  void load();
}

let loadSeq = 0;

async function load() {
  const seq = ++loadSeq;
  // MA-525：冷启动 me 为 null，先 refreshMe 再判权限——否则 hasPerm(null) 恒假，
  // 首次进入会误报「无结算查看权限」（与 settlements.vue 同源范式）。
  let permUnknown = false;
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return;
    permUnknown = !meFromServer.value;
    seedMerchantMeDisplayCache(me);
  }
  if (seq !== loadSeq) return;
  if (permUnknown) {
    error.value = '网络异常，暂时无法确认结算权限，请重试';
    loading.value = false;
    return;
  }
  if (!hasPerm(me.value, 'merchant:settlements:view')) {
    error.value = '当前账号无结算查看权限';
    loading.value = false;
    return;
  }
  const requestedTab = tab.value;
  loading.value = true;
  error.value = '';
  try {
    if (requestedTab === 'fee') {
      const res = await merchantApi.settlementFeeLedgers(
        feeStatus.value ? { status: feeStatus.value } : undefined
      );
      if (seq !== loadSeq) return;
      fees.value = res.items;
      feeTotal.value = Number(res.total || res.items.length);
    } else {
      const res = await merchantApi.settlementAdjustments();
      if (seq !== loadSeq) return;
      adjustments.value = res.items;
      adjustTotal.value = Number(res.total || res.items.length);
    }
  } catch (e) {
    if (seq !== loadSeq) return;
    // MA-525：失败时清空当前 tab 旧数据，避免错误态下仍展示上一次的明细/汇总
    if (requestedTab === 'fee') {
      fees.value = [];
      feeTotal.value = 0;
    } else {
      adjustments.value = [];
      adjustTotal.value = 0;
    }
    error.value = isRetriableMpTransportError(e)
      ? '网络异常，请稍后重试'
      : e instanceof Error
        ? e.message
        : loadingLabel('明细') + '失败';
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

let shownOnce = false;
onLoad((query) => {
  if (query?.tab === 'adjust') tab.value = 'adjust';
  void load();
});
onShow(() => {
  // 首次 onShow 与 onLoad 同拍不重复拉；从其它页返回时刷新状态
  if (!shownOnce) {
    shownOnce = true;
    return;
  }
  void load();
});
onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));
</script>

<style scoped src="./settlement-detail.page.css"></style>
