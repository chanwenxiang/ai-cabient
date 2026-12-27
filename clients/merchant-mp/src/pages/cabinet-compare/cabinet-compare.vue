<template>
  <view class="page">
    <app-nav-bar title="柜间对比" home-url="/pages/home/home" />
    <app-underline-tabs
      layout="auto"
      :items="periodTabs"
      :value="String(days)"
      @change="onPeriodTab"
    />
    <view class="page-body">
      <view class="card">
        <text class="section-title">多柜收入 / 毛利 / 订单 / 动销 / 覆盖对比</text>
        <text class="section-sub"
          >近{{ dataDays }}天 · {{ periodRangeLabel }} · 无成交的柜也列出（记 0）{{
            days !== dataDays ? '（所选周期加载失败，仍显示上次周期数据）' : ''
          }}</text
        >
        <view class="sort-row">
          <text
            v-for="o in sortOptions"
            :key="o.value"
            class="aux-link"
            :class="{ active: sortKey === o.value }"
            role="button"
            :aria-label="o.label"
            @click="sortKey = o.value"
            >{{ o.label }}</text
          >
        </view>
        <text v-if="!degraded" class="meta note"
          >口径：柜间对比专用接口，与经营分析主数字同源（营收净额、退款按订单日归期，毛利=营收净额−同口径成本）；动销率=窗口内有销量在架
          SKU/在架 SKU，覆盖天数=当前库存/窗口日均件数，零销量时覆盖无法估算显示「—」。</text
        >
        <text class="meta note">条长按最高柜营收归一（非收入占比）。</text>
        <text v-if="degraded" class="meta note danger" role="alert"
          >对比接口暂不可用，已降级为销售报表 CABINET
          维度聚合（口径与经营分析主数字不同）；动销率/覆盖天数无此指标，显示「—」不记 0。{{
            degradedReason
          }}</text
        >
      </view>
      <view v-if="loading && !rows.length" class="state">正在汇总各柜数据…</view>
      <error-state v-else-if="error && !rows.length" :title="error" @retry="() => load()" />
      <view v-else class="card">
        <text v-if="error" class="meta danger" role="alert"
          >刷新失败，仍显示上次数据：{{ error }}</text
        >
        <view
          v-for="(r, i) in sortedRows"
          :key="r.dimKey"
          class="cab-row"
          role="button"
          :aria-label="r.dimLabel"
          @click="goDevice(r.dimKey)"
        >
          <text class="rank">{{ i + 1 }}</text>
          <view class="cab-main">
            <text class="cab-name">{{ r.dimLabel || r.dimKey }}{{ statusSuffix(r) }}</text>
            <text class="meta"
              >订单 {{ r.orderCount ?? '未统计' }} 单 · {{ r.qty ?? '未统计' }} 件 · 客单
              {{ r.orderCount ? money(r.avgOrderCents) : '未统计' }}</text
            >
            <text class="meta"
              >{{ sellThroughText(r) }} ·
              {{ degraded ? '覆盖 —（降级口径）' : cabinetCoverText(r) }}</text
            >
            <view class="bar-track"><view class="bar-fill" :style="barStyle(r)" /></view>
          </view>
          <view class="cab-data">
            <text class="cab-money">{{ money(r.revenueCents) }}</text>
            <text class="meta" :class="{ danger: (r.marginCents || 0) < 0 }"
              >毛利 {{ money(r.marginCents) }} ·
              {{ marginRatePercent(r.revenueCents, r.marginCents) }}</text
            >
          </view>
        </view>
        <empty-state
          v-if="!sortedRows.length"
          compact
          title="暂无柜机"
          hint="名下有柜机后这里会按收入/毛利/订单/动销/覆盖排名"
        />
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { onLoad, onPullDownRefresh } from '@dcloudio/uni-app';
import { fmtMoney } from '@aicabinet/shared-uni/format';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import {
  hasPerm,
  isMerchantLoggedIn,
  merchantApi,
  softFallback,
  type MerchantDeviceCompareRow
} from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import {
  formatPeriodRangeLabel,
  marginRatePercent,
  mergeCabinetSalesWithDevices,
  reportDateRange,
  rowAov
} from '@/utils/business-display';
import {
  cabinetCoverText,
  sellThroughText,
  sortCabinetRows,
  type CabinetSortKey
} from '@/utils/pricing-insight';
import { showError } from '@/utils/notify';

/**
 * 第六轮收口柜间对比：主接 GET /merchant/analytics/device-compare（收入/毛利/订单/
 * 动销/覆盖同口径）；接口失败降级旧销售报表 CABINET 维度聚合 + 柜列表补零柜，
 * 并明示降级、动销/覆盖显示「—」不假 0。双失败走 error-state，不落假空态。
 */
interface CompareViewRow {
  dimKey: string;
  dimLabel: string;
  orderCount: number | null;
  qty: number | null;
  revenueCents: number | null;
  marginCents: number | null;
  avgOrderCents: number | null;
  sellThroughRate: number | null;
  soldSkuCount?: number | null;
  onShelfSkuCount?: number | null;
  coverDays: number | null;
  stockQty?: number | null;
  onlineStatus?: string;
  salesLocked?: boolean;
}

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const periods = [7, 30, 90];
const periodTabs = periods.map((d) => ({ key: String(d), label: `近${d}天` }));
const days = ref(30);
/** 当前 rows 实际对应的周期；切周期失败时标题不得把旧数据标成新周期。 */
const dataDays = ref(30);
const loading = ref(true);
const error = ref('');
const degraded = ref(false);
const degradedReason = ref('');
const legacyDevicesFailed = ref(false);
const rows = ref<CompareViewRow[]>([]);
const sortKey = ref<CabinetSortKey>('revenue');
const sortOptions: { value: CabinetSortKey; label: string }[] = [
  { value: 'revenue', label: '按收入' },
  { value: 'margin', label: '按毛利' },
  { value: 'marginRate', label: '按毛利率' },
  { value: 'orders', label: '按订单' },
  { value: 'sellThrough', label: '按动销' },
  { value: 'cover', label: '按覆盖' }
];
const periodRangeLabel = computed(() => formatPeriodRangeLabel(dataDays.value));
const sortedRows = computed(() => sortCabinetRows(rows.value, sortKey.value));
const maxRevenue = computed(() => Math.max(1, ...rows.value.map((r) => r.revenueCents || 0)));
const money = (cents?: number | null) => fmtMoney(cents);
let loadSeq = 0;

function barStyle(r: CompareViewRow) {
  const pct = Math.max(0, Math.min(100, ((r.revenueCents || 0) / maxRevenue.value) * 100));
  return `width: ${pct}%`;
}
function statusSuffix(r: CompareViewRow) {
  const tags: string[] = [];
  if (r.salesLocked) tags.push('停售');
  if (r.onlineStatus && r.onlineStatus.toUpperCase() === 'OFFLINE') tags.push('离线');
  return tags.length ? `（${tags.join(' · ')}）` : '';
}
function goDevice(deviceId?: string) {
  if (!deviceId) return;
  uni.navigateTo({ url: `/pages/device-detail/device-detail?id=${encodeURIComponent(deviceId)}` });
}
function onPeriodTab(key: string) {
  const next = Number(key);
  if (!periods.includes(next) || next === days.value) return;
  days.value = next;
  void load();
}
/** 后端 sort 只支持 revenue|margin|orders|sellThrough|cover；marginRate 本地排，请求按 revenue。 */
function backendSort(key: CabinetSortKey): string {
  return key === 'marginRate' ? 'revenue' : key;
}
function fromDeviceCompare(list: MerchantDeviceCompareRow[]): CompareViewRow[] {
  return (list || []).map((r) => ({
    dimKey: r.deviceId,
    dimLabel: r.deviceName || r.deviceId,
    orderCount: r.orderCount ?? null,
    qty: r.itemQty ?? null,
    revenueCents: r.revenueCents ?? null,
    marginCents: r.grossMarginCents ?? null,
    avgOrderCents: r.avgOrderCents ?? (r.revenueCents != null && r.orderCount ? rowAov(r) : null),
    sellThroughRate: r.sellThroughRate ?? null,
    soldSkuCount: r.soldSkuCount ?? null,
    onShelfSkuCount: r.onShelfSkuCount ?? null,
    coverDays: r.coverDays ?? null,
    stockQty: r.stockQty ?? null,
    onlineStatus: r.onlineStatus,
    salesLocked: r.salesLocked
  }));
}
async function loadLegacyFallback(): Promise<CompareViewRow[]> {
  legacyDevicesFailed.value = false;
  const { fromDate, toDate } = reportDateRange(days.value);
  const [sales, devices] = await Promise.all([
    merchantApi.salesReports('CABINET', fromDate, toDate),
    // 柜列表失败 ≠ 无柜：null 时降级行只含有成交柜，须明示无成交柜可能未列出
    softFallback(merchantApi.devices(), null, '柜机列表')
  ]);
  if (devices === null) {
    legacyDevicesFailed.value = true;
  }
  return mergeCabinetSalesWithDevices(sales || [], devices || []).map((r) => ({
    dimKey: r.dimKey || '',
    dimLabel: r.dimLabel || r.dimKey || '',
    orderCount: r.orderCount || 0,
    qty: r.qty || 0,
    revenueCents: r.revenueCents || 0,
    marginCents: r.marginCents || 0,
    avgOrderCents: rowAov(r),
    sellThroughRate: null,
    coverDays: null
  }));
}
async function load() {
  const seq = ++loadSeq;
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  loading.value = true;
  error.value = '';
  try {
    try {
      await refreshMe();
    } catch {
      if (!isMerchantLoggedIn()) return;
      seedMerchantMeDisplayCache(me);
    }
    if (seq !== loadSeq) return;
    if (!meFromServer.value) {
      error.value = '网络异常，暂时无法确认权限，请重试';
      return;
    }
    if (
      !hasPerm(me.value, 'merchant:analytics:view') &&
      !hasPerm(me.value, 'merchant:reports:view')
    ) {
      showError('无经营分析权限');
      uni.navigateBack({ fail: () => uni.switchTab({ url: '/pages/home/home' }) });
      return;
    }
    const requestedDays = days.value;
    try {
      const list = await merchantApi.deviceCompare(requestedDays, backendSort(sortKey.value));
      if (seq !== loadSeq) return;
      rows.value = fromDeviceCompare(list || []);
      dataDays.value = requestedDays;
      degraded.value = false;
      degradedReason.value = '';
    } catch (primary) {
      // 主接口失败：降级旧聚合并明示；降级也失败则向上抛走 error-state，不假 0/假空
      const reason = primary instanceof Error ? primary.message : '对比接口加载失败';
      const fallbackRows = await loadLegacyFallback();
      if (seq !== loadSeq) return;
      rows.value = fallbackRows;
      dataDays.value = requestedDays;
      degraded.value = true;
      degradedReason.value =
        `（${reason}）` +
        (legacyDevicesFailed.value ? '（柜机列表加载失败，无成交的柜可能未列出）' : '');
    }
  } catch (e) {
    if (seq === loadSeq) error.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}
onLoad((opts) => {
  const d = Number(opts?.days);
  if (periods.includes(d)) {
    days.value = d;
    dataDays.value = d;
  }
  void load();
});
onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));
</script>

<style scoped>
.page-body {
  padding: var(--gap-sm) 0 calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.card {
  margin: 0 var(--page-gutter) var(--gap-sm);
  padding: var(--gap-sm) var(--gap-lg);
  box-sizing: border-box;
}
.section-title {
  display: block;
  font-size: var(--font-size-lg);
  font-weight: 700;
}
.section-sub {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.sort-row {
  display: flex;
  gap: 12rpx;
  flex-wrap: wrap;
  margin-top: var(--gap-sm);
}
.aux-link {
  position: relative;
  padding: var(--gap-xs) 20rpx;
  min-width: 88rpx;
  min-height: 32rpx;
  box-sizing: border-box;
  text-align: center;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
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
.meta {
  display: block;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
  margin-top: 4rpx;
  line-height: 1.5;
}
.note {
  margin-top: var(--gap-sm);
}
.danger {
  color: var(--color-danger);
  font-weight: 700;
}
.cab-row {
  min-width: 88rpx;

  display: flex;
  align-items: flex-start;
  gap: var(--gap-sm);
  padding: var(--gap-sm) 0;
  border-top: 1rpx solid var(--color-border-subtle);
  min-height: 88rpx;
  box-sizing: border-box;
}
.cab-row:first-child {
  border-top: none;
}
.rank {
  flex-shrink: 0;
  width: 44rpx;
  height: 44rpx;
  line-height: 44rpx;
  text-align: center;
  border-radius: 50%;
  background: var(--brand-soft);
  color: var(--brand);
  font-weight: 700;
}
.cab-main {
  flex: 1;
  min-width: 0;
}
.cab-name {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 600;
  word-break: break-word;
}
.bar-track {
  margin-top: 10rpx;
  height: 12rpx;
  border-radius: var(--radius-pill);
  background: var(--page-bg);
  overflow: hidden;
}
.bar-fill {
  height: 100%;
  border-radius: var(--radius-pill);
  background: var(--brand);
}
.cab-data {
  flex-shrink: 0;
  text-align: right;
}
.cab-money {
  display: block;
  font-size: var(--font-size-body);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.state {
  margin: var(--gap-md);
  padding: 80rpx var(--page-gutter);
  text-align: center;
  background: var(--card-bg);
  border-radius: var(--radius-card);
  color: var(--text-muted);
}
</style>
