<template>
  <view class="page-root">
    <app-nav-bar title="结算对账" home-url="/pages/home/home" />
    <app-underline-tabs
      layout="auto"
      :items="rangeTabs"
      :value="rangePreset"
      @change="onRangeTab"
    />
    <view class="page-body">
      <view class="period-card">
        <view v-if="hasZeroRows" class="filter-aux">
          <view
            v-if="hasZeroRows"
            role="button"
            class="aux-link"
            :class="{ active: showZeroOrders }"
            :aria-label="showZeroOrders ? '隐藏零元单' : '显示零元单'"
            @click="showZeroOrders = !showZeroOrders"
          >
            <text>{{ showZeroOrders ? '隐藏零元单' : '零元单' }}</text>
          </view>
        </view>
        <view class="date-bar">
          <picker
            mode="date"
            :value="startDate"
            start="2020-01-01"
            :end="endDate"
            @change="onStartDate"
          >
            <view class="date-chip">
              <text class="date-text">{{ startDate }}</text>
            </view>
          </picker>
          <text class="date-sep">至</text>
          <picker
            mode="date"
            :value="endDate"
            :start="startDate"
            end="2035-12-31"
            @change="onEndDate"
          >
            <view class="date-chip">
              <text class="date-text">{{ endDate }}</text>
            </view>
          </picker>
        </view>
      </view>

      <view v-if="loadError" class="banner-err">
        <text>{{ loadError }}</text>
        <text role="button" aria-label="重试" class="banner-retry" @click="load">重试</text>
      </view>

      <view class="summary-card">
        <view class="hero">
          <text class="hero-kicker">所选区间 · 商户所得</text>
          <text class="hero-amount">{{ summary.merchantIncome }}</text>
          <view class="hero-eq">
            <text>区间营收 {{ summary.gross }}</text>
            <text class="hero-eq-op">−</text>
            <text>平台抽成 {{ summary.platformFee }}</text>
          </view>
        </view>
        <view class="kpi-grid">
          <view class="kpi-cell">
            <text class="kpi-label">待分账</text>
            <text class="kpi-value">{{ summary.pending }}</text>
          </view>
          <view class="kpi-cell">
            <text class="kpi-label">已结算</text>
            <text class="kpi-value">{{ summary.settled }}</text>
          </view>
          <view class="kpi-cell">
            <text class="kpi-label">已冲正</text>
            <text class="kpi-value">{{ summary.voided }}</text>
          </view>
          <view class="kpi-cell">
            <text class="kpi-label">分账失败</text>
            <text class="kpi-value">{{ summary.failedCents }}</text>
          </view>
          <view class="kpi-cell">
            <text class="kpi-label">客单价</text>
            <text class="kpi-value">{{ summary.avgOrder }}</text>
          </view>
        </view>
        <view v-if="Number(summary.failedOrders) > 0" class="fail-strip">
          <text>分账失败 {{ summary.failedOrders }} 笔，请到分账明细核对</text>
        </view>
        <!-- 2026-12-09：月结调整单会改变结算金额，此前商户端完全看不到，金额对不上无从核对 -->
        <view
          class="detail-entry"
          role="button"
          aria-label="查看月结调整记录"
          @click="goSettlementDetail('adjust')"
        >
          <text>月结调整记录</text>
          <view class="detail-chevron app-icon app-icon--chevron" aria-hidden="true" />
        </view>
      </view>

      <view class="section">
        <text class="section-title">按日汇总</text>
        <view v-if="loading && !daily.length" class="loading-inline">{{
          loadingLabel('结算数据')
        }}</view>
        <template v-else>
          <view v-for="d in visibleDaily" :key="d.date" class="ledger-row">
            <view class="ledger-head">
              <view class="ledger-title-wrap">
                <text class="ledger-title">{{ dayTitle(d.date) }}</text>
                <text class="ledger-sub">{{ d.orderCount }} 笔 · 客单 {{ dayAvgOrder(d) }}</text>
              </view>
              <text class="ledger-amount">{{ money(d.merchantCents) }}</text>
            </view>
            <view class="meta-row">
              <text class="meta-pill">抽成 {{ money(d.platformCents) }}</text>
              <text class="meta-pill">待分 {{ money(d.pendingCents) }}</text>
              <text class="meta-pill">已结 {{ money(d.settledCents) }}</text>
              <text v-if="d.voidedCents" class="meta-pill">已冲正 {{ money(d.voidedCents) }}</text>
              <text v-if="d.failedCents" class="meta-pill">失败 {{ money(d.failedCents) }}</text>
            </view>
            <text v-if="d.failedCount" class="device-fail">失败 {{ d.failedCount }} 笔</text>
          </view>
          <!-- 加载失败时不显假空：失败原因已在顶部 banner 明示 -->
          <empty-state
            v-if="!visibleDaily.length && !loadError"
            compact
            icon="/static/menu/settlements.png"
            title="所选日期暂无结算数据"
            hint="本月从当月 1 号算到今天。有金额的单若在上月底，请点「近7天」或改日期；要看 0 元订单点「零元单」"
          />
        </template>
      </view>

      <view class="section">
        <text class="section-title">结算批次</text>
        <view v-if="batchWarn" class="section-warn">{{ batchWarn }}</view>
        <view
          v-if="loading && !visibleBatches.length && !visibleDaily.length"
          class="loading-inline"
          >{{ loadingLabel('批次') }}</view
        >
        <template v-else>
          <view v-for="b in visibleBatches" :key="b.batchNo" class="ledger-row">
            <view class="ledger-head">
              <view class="ledger-title-wrap">
                <text class="ledger-title">{{ b.batchNo }}</text>
                <text
                  style="font-size: 22rpx; color: var(--brand); margin-top: 2rpx"
                  @click.stop="copyBatchNo(b.batchNo)"
                  >⧉ 复制批次号</text
                >
                <text class="ledger-sub"
                  >{{ batchStatusLabel(b.batchStatus) }} · {{ b.orderCount }} 笔</text
                >
              </view>
              <text class="ledger-amount">{{ money(b.merchantCents) }}</text>
            </view>
            <view class="meta-row">
              <text class="meta-pill">已结 {{ money(b.settledCents) }}</text>
              <text class="meta-pill">待分 {{ money(b.pendingCents) }}</text>
              <text v-if="b.voidedCents" class="meta-pill">已冲正 {{ money(b.voidedCents) }}</text>
              <text v-if="b.failedCents" class="meta-pill">失败 {{ money(b.failedCents) }}</text>
            </view>
            <text v-if="b.failedCount" class="device-fail">失败 {{ b.failedCount }} 笔</text>
            <text v-if="b.settleAfter || b.settledAt" class="ledger-time">{{
              b.settledAt
                ? `入账 ${formatBatchTime(b.settledAt)}`
                : `计划 ${formatDateShort(b.settleAfter)}`
            }}</text>
          </view>
          <!-- 批次加载失败时只显上方失败提示，不叠加「暂无结算批次」假空 -->
          <empty-state
            v-if="!visibleBatches.length && !batchWarn"
            compact
            icon="/static/menu/orders.png"
            title="暂无结算批次"
            hint="平台定期提交分账后，批次会显示在这里"
          />
        </template>
      </view>

      <view class="section">
        <text class="section-title"
          >月度结算单 · 分账发生额口径（按上方日期区间，最多 24 个月）</text
        >
        <text class="section-sub"
          >与「月账单」的剩余行销售利润口径并存不互替，金额不可直接互减。</text
        >
        <view v-if="billsWarn" class="section-warn">{{ billsWarn }}</view>
        <view v-if="loading && !bills.length" class="loading-inline">{{
          loadingLabel('月度结算单')
        }}</view>
        <template v-else>
          <view v-for="b in bills" :key="b.billNo" class="ledger-row">
            <view class="ledger-head">
              <view class="ledger-title-wrap">
                <text class="ledger-title">{{ billPeriodLabel(b.periodMonth) }}</text>
                <text class="ledger-sub"
                  >{{ billStatusLabel(b.status) }} · {{ b.orderCount }} 笔 · 账单
                  {{ b.billNo }}</text
                >
              </view>
              <text class="ledger-amount">{{ money(b.merchantCents) }}</text>
            </view>
            <view class="meta-row">
              <text class="meta-pill">营收 {{ money(b.grossCents) }}</text>
              <text class="meta-pill">已结 {{ money(b.settledCents) }}</text>
              <text class="meta-pill">待分 {{ money(b.pendingCents) }}</text>
            </view>
            <text v-if="b.failedCount" class="device-fail">失败 {{ b.failedCount }} 笔</text>
            <text v-if="b.confirmedAt" class="ledger-time"
              >确认于 {{ formatBatchTime(b.confirmedAt) }}</text
            >
            <!-- 商户管理员确认/异议：账期结束后才可操作；异议进争议队列不自动改账 -->
            <view v-if="canReviewBills && billPeriodEnded(b)" class="bill-actions">
              <app-button
                v-if="b.status === 'PENDING'"
                label="确认结算单"
                :loading="busyBillNo === b.billNo"
                :disabled="!!busyBillNo"
                @click="onConfirmBill(b)"
              />
              <app-button
                v-if="b.status === 'PENDING' || b.status === 'CONFIRMED'"
                variant="outline"
                label="提出异议"
                :loading="busyBillNo === b.billNo"
                :disabled="!!busyBillNo"
                @click="onObjectBill(b)"
              />
            </view>
          </view>
          <!-- 月度结算单加载失败时只显上方失败提示，不叠加假空 -->
          <empty-state
            v-if="!bills.length && !billsWarn"
            compact
            icon="/static/menu/orders.png"
            title="暂无月度结算单"
            hint="每月结算完成后，月度结算单会显示在这里"
          />
        </template>
      </view>

      <view v-if="canExport" class="actions">
        <app-button
          variant="outline"
          label="导出对账单"
          :loading="exporting"
          :disabled="exporting"
          @click="onExport"
        />
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { showError, showSuccess, showLongError } from '@/utils/notify';
import { computed, ref } from 'vue';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { displayLabel } from '@aicabinet/shared-dict';
import {
  fmtMoney,
  formatDateTimeShort,
  formatDateShort,
  shanghaiDateKey,
  shanghaiParts
} from '@aicabinet/shared-uni/format';
import { loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import {
  hasPerm,
  merchantApi,
  downloadAuthedFile,
  openExportedFile,
  isMerchantLoggedIn
} from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import { isSettlementBatchTerminal, useAutoRefresh } from '@/composables/use-auto-refresh';
import type {
  MerchantDailySettlement,
  MerchantSettlementBatch,
  MerchantSettlementBillDto
} from '@aicabinet/shared-types';

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const canViewSettlements = computed(() => hasPerm(me.value, 'merchant:settlements:view'));
const canExport = computed(() => hasPerm(me.value, 'merchant:settlements:export'));
const exporting = ref(false);
/**
 * 确认/异议仅商户管理员：前端以团队管理权限作显隐代理，
 * 后端按 merchant/merchant_admin 角色复核为准（不符返回明确 403 文案）。
 */
const canReviewBills = computed(() => hasPerm(me.value, 'merchant:users:edit'));
const busyBillNo = ref('');

/** 账期已结束（东八区当前月之前）才可确认/异议，本月滚动快照不操作。 */
function billPeriodEnded(b: MerchantSettlementBillDto) {
  const m = /^(\d{4}-\d{2})/.exec(String(b.periodMonth || '').trim());
  if (!m) return false;
  return m[1] < dateISO(new Date()).slice(0, 7);
}

function onConfirmBill(b: MerchantSettlementBillDto) {
  if (busyBillNo.value) return;
  uni.showModal({
    title: '确认结算单',
    content: `确认 ${billPeriodLabel(b.periodMonth)} 商户所得 ${money(b.merchantCents)}？确认后金额冻结，差异需走调整单。`,
    confirmText: '确认',
    success: (res) => {
      if (!res.confirm) return;
      busyBillNo.value = b.billNo;
      merchantApi
        .confirmSettlementBill(b.billNo, Number(b.merchantCents))
        .then(() => {
          showSuccess('结算单已确认');
          return load();
        })
        .catch((e) => showLongError(e, '确认失败'))
        .finally(() => {
          busyBillNo.value = '';
        });
    }
  });
}

function onObjectBill(b: MerchantSettlementBillDto) {
  if (busyBillNo.value) return;
  uni.showModal({
    title: '提出异议',
    editable: true,
    placeholderText: '请说明异议（如金额/笔数对不上）',
    confirmText: '提交异议',
    success: (res) => {
      if (!res.confirm) return;
      const reason = String(res.content || '').trim();
      if (!reason) {
        showError('异议理由不能为空');
        return;
      }
      busyBillNo.value = b.billNo;
      merchantApi
        .objectSettlementBill(b.billNo, reason)
        .then((r) => {
          showSuccess(r.alreadyOpen ? '异议已在处理中' : '异议已提交，平台核对后处理');
        })
        .catch((e) => showLongError(e, '异议提交失败'))
        .finally(() => {
          busyBillNo.value = '';
        });
    }
  });
}

// MA-579：原实现取设备本地时区，与列表/导出展示的东八区口径不同源；顺带更名
// （旧名 localDateISO 会让人以为「本地」是期望行为）
function dateISO(d: Date) {
  return shanghaiDateKey(d);
}

function batchStatusLabel(status?: string) {
  return displayLabel('settlement_batch_status', status, '未知状态');
}
/** 复制结算批次号（长号不便手抄，轻触即复制；不改数据逻辑） */
function copyBatchNo(no: string) {
  if (!no) return;
  uni.setClipboardData({
    data: String(no),
    success: () => uni.showToast({ title: '批次号已复制', icon: 'none' })
  });
}

/** 月度结算单状态（V330 PENDING/CONFIRMED），与批次状态是两套枚举 */
function billStatusLabel(status?: string) {
  return displayLabel('merchant_settlement_bill_status', status, '未知状态');
}

/** 后端 periodMonth 是 LocalDate（yyyy-MM-dd），账期月只展示 yyyy-MM */
function billPeriodLabel(periodMonth?: string) {
  const m = /^(\d{4}-\d{2})/.exec(String(periodMonth || '').trim());
  return m ? `${m[1]} 账期` : '账期未知';
}

function isZeroMoneyRow(row: { grossCents?: number | null; merchantCents?: number | null }) {
  // 金额缺失≠零元行：未知行不得被「隐藏零元」默认过滤藏掉
  return row.grossCents === 0 && row.merchantCents === 0;
}

/** 分金额展示；缺省/非法显示「暂无」，不冒充 ¥0.00 */
function money(cents?: number | null) {
  return fmtMoney(cents);
}

/** YYYY-MM-DD → 本地日起点时间戳，避免字符串字典序比较（M-26） */
function settlementDayMs(isoDate: string): number {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(String(isoDate || '').trim());
  if (!m) return Number.NaN;
  return new Date(Number(m[1]), Number(m[2]) - 1, Number(m[3])).getTime();
}

function isSettlementRangeInvalid(start: string, end: string): boolean {
  const a = settlementDayMs(start);
  const b = settlementDayMs(end);
  if (!Number.isFinite(a) || !Number.isFinite(b)) return true;
  return a > b;
}

// 2026-10-23 审计 L2：手写 MM-DD HH:mm 与共享 formatDateTimeShort（MM/DD HH:mm，东八区）
// 语义等价，收敛到共享版防格式漂移（与钱包/争议页时间格式统一）。
const formatBatchTime = (iso?: string) => formatDateTimeShort(iso, '');

const WEEKDAY = ['日', '一', '二', '三', '四', '五', '六'] as const;

function dayTitle(iso?: string) {
  const ms = settlementDayMs(String(iso || ''));
  if (!Number.isFinite(ms)) return iso || '';
  // MA-579：年月日与星期都取东八区（原先 getDay/getMonth 用设备本地时区，跨午夜会错一天/错星期）
  const p = shanghaiParts(new Date(ms));
  if (!p) return iso || '';
  const week = WEEKDAY[p.weekday] ?? '';
  const thisYear = shanghaiParts(new Date())?.year ?? '';
  const prefix =
    p.year === thisYear
      ? `${Number(p.month)}月${Number(p.day)}日`
      : `${p.year}年${Number(p.month)}月${Number(p.day)}日`;
  return week ? `${prefix} 周${week}` : prefix;
}

function dayAvgOrder(d: MerchantDailySettlement) {
  const count = Number(d.orderCount || 0);
  if (count <= 0 || d.grossCents == null) return money(null);
  return money(Math.round(Number(d.grossCents) / count));
}

function monthStartISO(d = new Date()) {
  // MA-579：本月 1 号按东八区取，不用本地 Date(y, m, 1) 构造
  const p = shanghaiParts(d);
  return p ? `${p.year}-${p.month}-01` : '';
}

const today = dateISO(new Date());
// R2-B12：「近 7 天」= 今天 + 往前 6 天（后端日期区间含当天）。原 `-7 天` 实际是 8 个自然日，
// 与订单页 `dateStr(6)` 差一天。
const sevenDaysAgo = dateISO(new Date(Date.now() - 6 * 86400000));

const startDate = ref(sevenDaysAgo);
const endDate = ref(today);
const daily = ref<MerchantDailySettlement[]>([]);
const batches = ref<MerchantSettlementBatch[]>([]);
const bills = ref<MerchantSettlementBillDto[]>([]);
const showZeroOrders = ref(false);
const hasZeroRows = computed(
  () => daily.value.some(isZeroMoneyRow) || batches.value.some(isZeroMoneyRow)
);
const visibleDaily = computed(() =>
  showZeroOrders.value ? daily.value : daily.value.filter((d) => !isZeroMoneyRow(d))
);
const visibleBatches = computed(() =>
  showZeroOrders.value ? batches.value : batches.value.filter((b) => !isZeroMoneyRow(b))
);

/** 求和：任一天字段缺失 ⇒ 合计未知（null 显暂无），不把未知当 0 低估区间合计。 */
function sumKnownDays(
  days: MerchantDailySettlement[],
  pick: (d: MerchantDailySettlement) => number | null | undefined
): number | null {
  if (!days.length) return null;
  let sum = 0;
  for (const d of days) {
    const v = pick(d);
    if (v == null || !Number.isFinite(Number(v))) return null;
    sum += Number(v);
  }
  return sum;
}

function summarizeDays(days: MerchantDailySettlement[]) {
  const gross = sumKnownDays(days, (d) => d.grossCents);
  const platform = sumKnownDays(days, (d) => d.platformCents);
  const merchant = sumKnownDays(days, (d) => d.merchantCents);
  const pending = sumKnownDays(days, (d) => d.pendingCents);
  const settled = sumKnownDays(days, (d) => d.settledCents);
  const voided = sumKnownDays(days, (d) => d.voidedCents);
  const failedCents = sumKnownDays(days, (d) => d.failedCents);
  const orders = sumKnownDays(days, (d) => d.orderCount);
  const failed = sumKnownDays(days, (d) => d.failedCount);
  return {
    gross: money(gross),
    platformFee: money(platform),
    merchantIncome: money(merchant),
    pending: money(pending),
    settled: money(settled),
    voided: money(voided),
    failedCents: money(failedCents),
    // 客单：订单为 0/缺失或营收缺失 ⇒ 未统计，不假 ¥0.00
    avgOrder:
      orders != null && orders > 0 && gross != null ? money(Math.round(gross / orders)) : '未统计',
    failedOrders: failed == null ? '未统计' : String(failed)
  };
}

// 🔴 汇总按全集算，不随「零元单」显示开关漂移（2026-11-10 审计 §7#3）：
// 零元行金额贡献为 0 但占 orderCount，若按 visibleDaily 汇总，隐藏零元单会把客单价抬高。
// 列表展示仍用 visibleDaily，汇总口径与显示过滤解耦。
const summary = computed(() => summarizeDays(daily.value));
const loading = ref(false);
const loadError = ref('');
const batchWarn = ref('');
const billsWarn = ref('');
let loadSeq = 0;

/** 整组清空三块数据：区间已变/日汇总失败时，旧 batches/bills 不得顶新区间展示。 */
function clearSettlementData() {
  daily.value = [];
  batches.value = [];
  bills.value = [];
  batchWarn.value = '';
  billsWarn.value = '';
}

function onStartDate(e: unknown) {
  const ev = e as { detail?: { value?: string }; target?: { value?: string } };
  const v = String(ev?.detail?.value ?? ev?.target?.value ?? '').trim();
  if (v && v !== startDate.value) {
    startDate.value = v;
    clearSettlementData();
  }
  void load();
}

function onEndDate(e: unknown) {
  const ev = e as { detail?: { value?: string }; target?: { value?: string } };
  const v = String(ev?.detail?.value ?? ev?.target?.value ?? '').trim();
  if (v && v !== endDate.value) {
    endDate.value = v;
    clearSettlementData();
  }
  void load();
}

function applyRangePreset(kind: '7d' | 'month') {
  const nextEnd = dateISO(new Date());
  const nextStart =
    kind === 'month' ? monthStartISO() : dateISO(new Date(Date.now() - 6 * 86400000));
  if (nextStart !== startDate.value || nextEnd !== endDate.value) {
    startDate.value = nextStart;
    endDate.value = nextEnd;
    clearSettlementData();
  }
  void load();
}

const rangeTabs = [
  { key: '7d', label: '近7天' },
  { key: 'month', label: '本月' }
];

/** 2026-12-09：进入结算明细页（费用 / 调整记录两个 tab）。 */
function goSettlementDetail(tab: 'fee' | 'adjust') {
  uni.navigateTo({ url: `/pages/settlement-detail/settlement-detail?tab=${tab}` });
}

function onRangeTab(key: string) {
  if (key === '7d' || key === 'month') applyRangePreset(key);
}

const rangePreset = computed(() => {
  const todayIso = dateISO(new Date());
  if (endDate.value !== todayIso) return '';
  if (startDate.value === dateISO(new Date(Date.now() - 6 * 86400000))) return '7d';
  if (startDate.value === monthStartISO()) return 'month';
  return '';
});

onShow(() => load());
onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));

/**
 * 批次未到终态时每 15 秒静默跟进一次（结算按天聚合，比订单慢，不必 3 秒）。
 * 终态集合放在共享原语里，并由单测断言「与 shared-dict 的 settlement_batch_status 双向全覆盖」——
 * 字典新增状态时测试会红，逼人显式判断它算不算终态，而不是静默漏轮询。
 * 日期非法时 load() 会短路，这里也一并挡住，避免空转。
 */
useAutoRefresh({
  intervalMs: 15_000,
  load,
  shouldContinue: () => batches.value.some((b) => !isSettlementBatchTerminal(b.batchStatus)),
  maxDurationMs: 300_000,
  canRefresh: () => !loading.value && !isSettlementRangeInvalid(startDate.value, endDate.value)
});

function applyInvalidSettlementRange() {
  loadError.value = '开始日期不能晚于结束日期';
  clearSettlementData();
  loading.value = false;
}

function applySettlementResponses(
  daysRes: PromiseSettledResult<MerchantDailySettlement[]>,
  batchRes: PromiseSettledResult<MerchantSettlementBatch[]>,
  billsRes: PromiseSettledResult<MerchantSettlementBillDto[]>
) {
  if (daysRes.status === 'rejected') {
    // 日汇总失败整组清空：只清 daily 会让旧 batches/bills 顶在新区间标题下冒充新数据
    clearSettlementData();
    throw daysRes.reason instanceof Error ? daysRes.reason : new Error('结算数据加载失败');
  }

  const days = daysRes.value || [];
  daily.value = days;

  if (batchRes.status === 'fulfilled') {
    batches.value = batchRes.value || [];
  } else {
    batches.value = [];
    batchWarn.value = `结算批次加载失败${
      batchRes.reason instanceof Error && batchRes.reason.message
        ? `：${batchRes.reason.message}`
        : ''
    }，请重试`;
  }

  if (billsRes.status === 'fulfilled') {
    bills.value = billsRes.value || [];
  } else {
    bills.value = [];
    billsWarn.value = `月度结算单加载失败${
      billsRes.reason instanceof Error && billsRes.reason.message
        ? `：${billsRes.reason.message}`
        : ''
    }，请重试`;
  }
}

async function load() {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  // 日期非法时先短路，避免无意义的 refreshMe / 接口等待
  if (isSettlementRangeInvalid(startDate.value, endDate.value)) {
    applyInvalidSettlementRange();
    return;
  }
  const seq = ++loadSeq;
  // R2-B9：refreshMe 失败会走去权缓存（permissions 清空）——那是「权限不知道」，
  // 不是「没有权限」。原来直接落到下面的 !canViewSettlements 分支，把弱网报成
  // 「无结算权限」并把人退回首页。只有压根没有内存态（me 为 null）时才算不可知。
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
    loadError.value = '网络异常，暂时无法确认结算权限，请重试';
    loading.value = false;
    showError(loadError.value);
    return;
  }
  if (!canViewSettlements.value) {
    showError('无结算权限');
    uni.navigateBack({ fail: () => uni.switchTab({ url: '/pages/home/home' }) });
    return;
  }
  // 已有日汇总时静默刷新，避免日期区/摘要先空再撑开
  if (!daily.value.length) loading.value = true;
  loadError.value = '';
  batchWarn.value = '';
  billsWarn.value = '';
  try {
    const [daysRes, batchRes, billsRes] = await Promise.allSettled([
      merchantApi.dailySettlements(startDate.value, endDate.value),
      merchantApi.settlementBatches(startDate.value, endDate.value),
      // M-05：月度结算单跟随上方日期区间覆盖的月份（yyyy-MM-dd → yyyy-MM，后端按区间过滤且最长 24 个月）
      merchantApi.monthlySettlementBills(startDate.value.slice(0, 7), endDate.value.slice(0, 7))
    ]);
    if (seq !== loadSeq) return;
    applySettlementResponses(daysRes, batchRes, billsRes);
  } catch (e: unknown) {
    if (seq !== loadSeq) return;
    loadError.value = e instanceof Error ? e.message : '加载失败';
    showError(loadError.value);
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

function onExport() {
  if (exporting.value) return; // 防重复导出（连续点击触发多次文件下载）
  if (!canExport.value) {
    showError('无导出权限');
    return;
  }
  if (isSettlementRangeInvalid(startDate.value, endDate.value)) {
    showError('开始日期不能晚于结束日期');
    return;
  }
  exporting.value = true;
  const url = merchantApi.exportSettlementsUrl(startDate.value, endDate.value);
  downloadAuthedFile(url)
    .then(async (tempFilePath) => {
      // 2026-12-15 审查 P2：服务端 `/settlements/export` 返回的是 text/csv（merchant-settlements.csv），
      // 原先命名 .xlsx 会让微信按 Excel 打开而失败（与销售报表导出同款 .csv 口径）。
      await openExportedFile(tempFilePath, `settlements-${startDate.value}-${endDate.value}.csv`);
      showSuccess('导出成功');
    })
    .catch((e) => {
      showLongError(e, '导出失败');
    })
    .finally(() => {
      exporting.value = false;
    });
}
</script>

<style scoped>
.page-root {
  padding: 0;
  background: var(--page-bg);
  min-height: 100vh;
}
.period-card {
  background: var(--card-bg);
  border-radius: var(--radius-panel);
  padding: var(--gap-sm) 20rpx 18rpx;
  margin-bottom: 20rpx;
}
.date-bar {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: var(--gap-sm);
  overflow: hidden;
  max-height: 96rpx;
  position: relative;
  z-index: 2;
}
.date-chip {
  min-width: 220rpx;
  height: 56rpx;
  padding: 0 var(--gap-sm);
  box-sizing: border-box;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--card-bg);
  border: 1rpx solid var(--color-border);
  border-radius: var(--radius-control);
}
.date-text {
  font-size: var(--font-size-md);
  color: var(--brand);
  font-weight: 500;
}
.date-sep {
  color: var(--text-subtle);
  flex-shrink: 0;
}
.filter-aux {
  display: flex;
  justify-content: flex-end;
  margin-bottom: 12rpx;
}
/* 2026-12-17 统一（Type B 选择类 chip，不收敛到 app-button）：与 orders / business /
   settlement-detail 的同名 .aux-link 收敛成同一份定义（白底 + 1rpx 描边 + 胶囊 + 浅绿选中态）。 */
.aux-link {
  position: relative;
  padding: var(--gap-xs) 20rpx;
  min-width: 88rpx;
  min-height: 32rpx;
  box-sizing: border-box;
  text-align: center;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
  flex-shrink: 0;
  border-radius: var(--radius-pill);
  background: var(--card-bg);
  border: 1rpx solid var(--color-border);
}
.aux-link::after {
  content: '';
  position: absolute;
  inset: -28rpx 0;
}
.aux-link.active {
  color: var(--brand);
  font-weight: 600;
  background: var(--brand-soft);
  border-color: var(--brand-mist);
}
.summary-card {
  background: var(--card-bg);
  border: none;
  border-radius: var(--radius-panel);
  padding: 28rpx 30rpx var(--gap-md);
  margin-bottom: 20rpx;
}
.hero {
  text-align: center;
  padding-bottom: var(--gap-md);
  margin-bottom: 20rpx;
  border-bottom: 1rpx solid var(--color-border);
}
.hero-kicker {
  display: block;
  color: var(--text-muted);
  font-size: var(--font-size-caption);
}
.hero-amount {
  display: block;
  /* 主数字中性深色（2026-12-05 UI 审查 §9.2）：金额一套口径（钱包/账单/订单详情同色），层级靠字号字重 */
  color: var(--text-primary);
  font-size: 56rpx;
  font-weight: 700;
  line-height: 1.2;
  margin: 6rpx 0 10rpx;
  font-variant-numeric: tabular-nums;
}
.hero-eq {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: var(--gap-xs);
  color: var(--text-muted);
  font-size: var(--font-size-sm);
}
.hero-eq-op {
  color: var(--text-subtle);
}
.kpi-grid {
  display: flex;
  gap: 12rpx;
}
.kpi-cell {
  flex: 1;
  min-width: 0;
  /* 2026-12-13 CB-103 打磨：原为「白底 + 描边」小卡，与外层阴影卡是两套语言；
     改为卡内浅底块（与首页 hero 次级指标同口径），不再描边。 */
  background: var(--surface-muted);
  border-radius: var(--radius-panel);
  padding: 14rpx 12rpx;
  box-sizing: border-box;
  /* 2026-12-13 用户要求：全端「数字 + 标签」指标块一律居中 */
  text-align: center;
}
.kpi-label {
  display: block;
  color: var(--text-muted);
  font-size: var(--font-size-xs);
}
.kpi-value {
  display: block;
  color: var(--text-primary);
  font-size: var(--font-size-md);
  font-weight: 650;
  margin-top: 4rpx;
  font-variant-numeric: tabular-nums;
}
.fail-strip {
  margin-top: var(--gap-sm);
  padding: 12rpx 14rpx;
  border-radius: var(--radius-tag);
  background: var(--danger-soft);
  color: var(--color-danger);
  font-size: var(--font-size-sm);
}
.banner-err {
  margin-bottom: var(--gap-sm);
  padding: var(--gap-sm) 20rpx;
  border-radius: var(--radius-control);
  background: var(--danger-soft);
  color: var(--color-danger);
  font-size: var(--font-size-caption);
  display: flex;
  justify-content: space-between;
  gap: 12rpx;
}
.banner-retry {
  color: var(--brand);
  font-weight: 600;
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
.section-warn {
  margin-bottom: 12rpx;
  padding: 12rpx var(--gap-sm);
  border-radius: var(--radius-tag);
  background: var(--warning-soft);
  color: var(--accent-orange);
  font-size: var(--font-size-sm);
}
.section {
  background: var(--card-bg);
  border-radius: var(--radius-panel);
  padding: var(--gap-md);
  margin-bottom: 20rpx;
}
.section-title {
  font-size: var(--font-size-md);
  font-weight: 600;
  margin-bottom: var(--gap-xs);
  display: block;
}
.section-sub {
  font-size: var(--font-size-sm);
  color: var(--text-secondary);
  margin-bottom: var(--gap-xs);
  display: block;
}
.ledger-row {
  padding: 18rpx 0;
  border-bottom: 1rpx solid var(--color-border);
}
.ledger-row:last-child {
  border-bottom: none;
  padding-bottom: 4rpx;
}
.ledger-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--gap-sm);
}
.ledger-title-wrap {
  min-width: 0;
  flex: 1;
}
.ledger-title {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
}
.ledger-sub {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.ledger-amount {
  flex-shrink: 0;
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--text-primary);
  font-variant-numeric: tabular-nums;
  margin-left: auto;
}
.ledger-time {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.meta-row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--gap-xs);
  margin-top: 12rpx;
}
.meta-pill {
  font-size: var(--font-size-xs);
  color: var(--text-muted);
  background: #f7f7f7;
  border-radius: var(--radius-pill);
  padding: 4rpx 12rpx;
}
.device-fail {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-sm);
  color: var(--color-danger);
  font-weight: 600;
}
.loading-inline {
  font-size: var(--font-size-caption);
  color: var(--text-subtle);
  padding: var(--gap-md) 0;
  text-align: center;
}
.actions {
  padding: 20rpx 0;
  display: flex;
  flex-direction: column;
  align-items: stretch;
}
.bill-actions {
  display: flex;
  gap: var(--gap-sm);
  margin-top: var(--gap-sm);
}
.bill-actions > * {
  flex: 1;
}
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}

.detail-entry {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: var(--gap-sm);
  padding: var(--gap-sm) 0;
  font-size: var(--font-size-sm);
  color: var(--brand);
  /* 2026-12-14 热区可证（整行可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
  border-top: 1rpx solid var(--color-border-subtle);
}
.detail-chevron {
  font-size: var(--font-size-lg);
  color: var(--text-subtle);
}
</style>
