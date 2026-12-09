<template>
  <view class="page">
    <app-nav-bar title="销售报表" home-url="/pages/home/home" />
    <app-underline-tabs
      layout="auto"
      :items="periodTabs"
      :value="String(days)"
      @change="onPeriodTab"
    />
    <view class="page-body">
      <view class="intro">
        <text class="intro-desc"
          >按货柜看近一段日子卖了哪些商品、毛利多少。对账或报税需要时可以导出。</text
        >
      </view>
      <view class="period-card">
        <picker
          v-if="cabinetPickerLabels.length"
          mode="selector"
          :range="cabinetPickerLabels"
          :value="cabinetPickerIndex"
          @change="onCabinetPick"
        >
          <view class="cabinet-pick">
            <text class="cabinet-pick-label">当前货柜</text>
            <text class="cabinet-pick-name">{{ selectedCabinetName }}</text>
          </view>
        </picker>
        <text class="period-hint">{{ periodRangeLabel }}</text>
      </view>
      <view v-if="loading" class="empty">正在加载销售报表…</view>
      <error-state v-else-if="pageError" :title="pageError" hint="请检查网络后重试" @retry="load" />
      <view v-else class="card">
        <view class="section-head">
          <text class="section-title">销售明细</text>
        </view>
        <view class="report-dims">
          <text
            v-for="d in reportDims"
            role="button"
            :key="d.value"
            class="aux-link"
            :class="{ active: reportDim === d.value }"
            @click="changeReportDim(d.value)"
            >{{ d.label }}</text
          >
        </view>
        <!-- 2026-12-09：图表只在 ≥2 个维度时出现——单条横条占满整块且中间大片留白，
             信息量为零（金额明细里已有）。高度按条数自适应，不再写死 420rpx。 -->
        <view v-if="chartsEnabled && chartRowCount >= 2" class="chart-block">
          <text class="chart-title">{{ chartTitle }}</text>
          <view class="chart-metrics">
            <text
              v-for="m in chartMetricOptions"
              :key="'metric-' + m.value"
              class="aux-link"
              :class="{ active: chartMetric === m.value }"
              role="button"
              :aria-label="m.label"
              @click="chartMetric = m.value"
              >{{ m.label }}</text
            >
          </view>
          <uni-echarts :custom-style="chartCustomStyle" :option="chartOption" />
        </view>
        <view v-if="reportLoading" class="empty">{{ loadingLabel('报表') }}</view>
        <error-state
          v-else-if="salesError && !listedSalesRows.length"
          compact
          :title="salesError"
          @retry="loadSalesReports"
        />
        <empty-state v-else-if="!listedSalesRows.length" compact title="该区间暂无销售明细" />
        <template v-else>
          <view v-for="r in listedSalesRows" :key="r.dimKey" class="sku-row">
            <view class="sku-main">
              <text class="sku-name">{{ skuTitleWithQty(r.dimLabel || r.dimKey, r.qty) }}</text>
              <text class="sku-rec"
                >{{ r.orderCount || 0 }}单 · 单均原价 {{ money(rowAov(r)) }} · 毛利
                {{ money(r.marginCents) }}</text
              >
            </view>
            <view class="sku-data">
              <text class="sku-money">{{ money(r.revenueCents) }}</text>
            </view>
          </view>
          <!-- 2026-10-23 审计 M5：slice(0,12) 静默截断，加提示防「列表没有=没卖」误判 -->
          <text v-if="salesRows.length > listedSalesRows.length" class="list-cap">
            仅展示前 {{ listedSalesRows.length }} 项 · 共
            {{ salesRows.length }} 项，完整数据请导出报表
          </text>
        </template>
      </view>
      <view v-if="canExport" class="actions">
        <app-button
          variant="primary"
          block
          label="导出报表"
          :loading="exporting"
          :disabled="exporting"
          @click="onExport"
        />
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { onShow, onPullDownRefresh } from '@dcloudio/uni-app';
import { loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import { fmtMoney } from '@aicabinet/shared-uni/format';
import UniEcharts from 'uni-echarts';
import { provideEcharts } from 'uni-echarts/shared';
import { echarts } from '@/utils/echarts-setup';
import { loadMerchantFlags, merchantChartsEnabled } from '@/utils/merchant-config';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import {
  SALES_CHART_METRICS,
  SALES_CHART_MAX_ROWS,
  buildSalesChartOption,
  salesChartHeightRpx,
  type SalesChartMetric
} from '@/utils/sales-chart';
import { showError, showSuccess } from '@/utils/notify';
import {
  formatPeriodRangeLabel,
  reportDateRange,
  rowAov,
  skuTitleWithQty
} from '@/utils/business-display';
import {
  downloadAuthedFile,
  hasPerm,
  isMerchantLoggedIn,
  merchantApi,
  openExportedFile,
  softFallback
} from '@/utils/merchant-api';
import {
  isMerchantMeFromServer,
  seedMerchantMeDisplayCache,
  useMerchantMe
} from '@/composables/useMerchantMe';
import type {
  OpenApiMerchantDeviceReportDto,
  OpenApiSalesReportRowDto
} from '@aicabinet/shared-types';

provideEcharts(echarts);

const { me, refresh: refreshMe } = useMerchantMe();
const periods = [7, 30, 90];
const periodTabs = periods.map((d) => ({ key: String(d), label: `近${d}天` }));
const days = ref(30);
const loading = ref(true);
const pageError = ref('');
const salesError = ref('');
const exporting = ref(false);
const reportLoading = ref(false);
const deviceReports = ref<OpenApiMerchantDeviceReportDto[]>([]);
const selectedDeviceId = ref('');
const reportDims = [
  { value: 'PRODUCT', label: '商品' },
  { value: 'MARGIN', label: '毛利' }
];
const reportDim = ref('PRODUCT');
const salesRows = ref<OpenApiSalesReportRowDto[]>([]);
const chartsEnabled = ref(false);
const chartMetric = ref<SalesChartMetric>('revenue');
const chartMetricOptions = SALES_CHART_METRICS;
const canExport = computed(() => hasPerm(me.value, 'merchant:reports:export'));
const periodRangeLabel = computed(() => formatPeriodRangeLabel(days.value));
const listedSalesRows = computed(() => (salesRows.value || []).slice(0, 12));
const chartTitle = computed(
  () => `构成（${chartMetricOptions.find((m) => m.value === chartMetric.value)?.label ?? ''}）`
);
const chartOption = computed(() => buildSalesChartOption(salesRows.value || [], chartMetric.value));
/** 参与绘制的维度数（与 buildSalesChartOption 的 slice 上限一致）。 */
const chartRowCount = computed(() =>
  Math.min((salesRows.value || []).length, SALES_CHART_MAX_ROWS)
);
/**
 * 图表高度自适应：每条 56rpx + 上下留白 24rpx，下限 120rpx（2 条可读）、上限 420rpx。
 * 单条/少量数据时不再撑出半屏空白（2026-12-09 真机截图反馈）。
 */
const chartCustomStyle = computed(
  () => `width: 100%; height: ${salesChartHeightRpx(chartRowCount.value)}rpx`
);
const cabinetOptions = computed(() =>
  (deviceReports.value || [])
    .filter((d) => d.deviceId)
    .map((d) => ({ id: String(d.deviceId), name: d.deviceName || d.deviceId || '' }))
);
const cabinetPickerLabels = computed(() => cabinetOptions.value.map((c) => c.name));
const cabinetPickerIndex = computed(() => {
  const i = cabinetOptions.value.findIndex((c) => c.id === selectedDeviceId.value);
  return i < 0 ? 0 : i;
});
const selectedCabinetName = computed(() => {
  const hit = cabinetOptions.value.find((c) => c.id === selectedDeviceId.value);
  return hit?.name || '请选择货柜';
});
const money = (cents = 0) => fmtMoney(cents);

function pickDefaultCabinet() {
  if (selectedDeviceId.value && cabinetOptions.value.some((c) => c.id === selectedDeviceId.value)) {
    return;
  }
  const ranked = [...(deviceReports.value || [])]
    .filter((d) => d.deviceId)
    .sort((a, b) => {
      const rev = Number(b.revenueTodayCents || 0) - Number(a.revenueTodayCents || 0);
      if (rev) return rev;
      return Number(b.orderToday || 0) - Number(a.orderToday || 0);
    });
  selectedDeviceId.value = ranked[0]?.deviceId || '';
}

async function ensureLogin() {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return false;
  }
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return false;
    seedMerchantMeDisplayCache(me);
  }
  return true;
}

async function loadSalesReports() {
  reportLoading.value = true;
  salesError.value = '';
  try {
    const { fromDate, toDate } = reportDateRange(days.value);
    const rows = await merchantApi.salesReports(
      reportDim.value,
      fromDate,
      toDate,
      selectedDeviceId.value || undefined
    );
    salesRows.value = rows || [];
  } catch (e) {
    salesRows.value = [];
    salesError.value = e instanceof Error ? e.message : '报表加载失败';
  } finally {
    reportLoading.value = false;
  }
}

async function load() {
  // F3 门闩前置（2026-10-24 缺陷类门禁）：ensureLogin 握手窗口内按钮未置灰可二次提交，
  // 与 feedback.vue 修后形态一致——先置位，鉴权失败分支复位。
  loading.value = true;
  if (!(await ensureLogin())) {
    loading.value = false;
    return;
  }
  pageError.value = '';
  try {
    const reports = await softFallback(
      merchantApi.deviceReports(),
      [] as OpenApiMerchantDeviceReportDto[],
      '货柜列表'
    );
    deviceReports.value = reports || [];
    pickDefaultCabinet();
    await loadSalesReports();
  } catch (e) {
    pageError.value = e instanceof Error ? e.message : '加载失败';
    showError(pageError.value);
    salesRows.value = [];
  } finally {
    loading.value = false;
  }
}

function onCabinetPick(e: { detail?: { value?: string | number } }) {
  const next = cabinetOptions.value[Number(e.detail?.value)]?.id || '';
  if (!next || next === selectedDeviceId.value) return;
  selectedDeviceId.value = next;
  void loadSalesReports();
}

function changeReportDim(value: string) {
  if (reportDim.value === value) return;
  reportDim.value = value;
  void loadSalesReports();
}

function changeDays(value: number) {
  if (days.value === value) return;
  days.value = value;
  void loadSalesReports();
}

function onPeriodTab(key: string) {
  changeDays(Number(key));
}

function onExport() {
  if (exporting.value) return; // 防重复导出（连续点击触发多次文件下载）
  if (!canExport.value) {
    // R7：me 为去权展示缓存（弱网 seed）时，canExport=false 是「不可知」而非「无权限」
    showError(isMerchantMeFromServer() ? '无导出权限' : '网络异常，暂时无法确认权限，请重试');
    return;
  }
  exporting.value = true;
  const { fromDate, toDate } = reportDateRange(days.value);
  downloadAuthedFile(merchantApi.exportSalesReportsUrl(reportDim.value, fromDate, toDate))
    .then(async (tempFilePath) => {
      await openExportedFile(tempFilePath, `sales-reports-${days.value}d.csv`);
      showSuccess('导出成功');
    })
    .catch((e) => {
      showError(e instanceof Error ? e.message : '导出失败');
    })
    .finally(() => {
      exporting.value = false;
    });
}

onShow(() => {
  void load();
  void loadMerchantFlags().then(() => {
    chartsEnabled.value = merchantChartsEnabled();
  });
});
onPullDownRefresh(() => {
  void load().finally(() => uni.stopPullDownRefresh());
});
</script>

<style scoped src="./cabinet-reports.page.css"></style>
