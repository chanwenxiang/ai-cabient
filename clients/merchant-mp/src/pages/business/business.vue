<template>
  <view class="page">
    <app-nav-bar title="经营分析" home-url="/pages/home/home" />
    <app-underline-tabs
      layout="auto"
      :items="periodTabs"
      :value="String(days)"
      @change="onPeriodTab"
    />
    <view class="page-body">
      <view v-if="cabinetPickerLabels.length" class="card period-card">
        <picker
          v-if="cabinetPickerLabels.length"
          mode="selector"
          :range="cabinetPickerLabels"
          :value="cabinetPickerIndex"
          @change="onCabinetPick"
        >
          <view class="cabinet-pick">
            <text class="cabinet-pick-label">当前货柜</text>
            <view class="cabinet-pick-val">
              <text class="cabinet-pick-name">{{ selectedCabinetName }}</text>
              <view class="cabinet-pick-chevron app-icon app-icon--chevron" aria-hidden="true" />
            </view>
          </view>
        </picker>
      </view>
      <!-- 第六轮路B：AI洞察从帮助弹窗提到经营页顶部显眼入口（摘要直出，点开看依据全文）；柜间对比同排入口 -->
      <view class="card insight-entry">
        <view
          class="insight-entry-main"
          role="button"
          aria-label="AI经营洞察"
          @click="explainInsight"
        >
          <text class="insight-entry-title">AI 经营洞察</text>
          <text class="insight-entry-desc">{{ insightSummary }}</text>
        </view>
        <view class="insight-entry-actions">
          <text class="aux-link" role="button" aria-label="查看洞察依据" @click="explainInsight"
            >看依据</text
          >
          <text class="aux-link" role="button" aria-label="柜间对比" @click="goCabinetCompare"
            >柜间对比</text
          >
        </view>
      </view>
      <view v-if="loading && !analytics.topSkus?.length" class="state">正在汇总经营数据…</view>
      <error-state
        v-else-if="error && !analytics.topSkus?.length"
        :title="error"
        @retry="() => load()"
      />
      <template v-else>
        <view v-if="partialNote" class="card"
          ><text class="section-sub">{{ partialNote }}</text></view
        >
        <view class="card">
          <!--
            主数字是毛利（不是营收）：改前卡面只写「近30天」，商户看到 ¥9.50 无从判断口径，
            要靠下面那行「营收 − 成本」反推。改成「近 N 天毛利」+ 左对齐 + 四格指标，
            主数字与口径同处一屏第一眼。
          -->
          <view class="hero">
            <text class="hero-kicker">近{{ days }}天毛利</text>
            <text class="hero-range">{{ periodRangeLabel }}</text>
            <text class="hero-amount">{{
              analyticsKnown ? money(analytics.grossMarginCents) : '未统计'
            }}</text>
            <view class="hero-metrics">
              <view class="hero-metric">
                <text class="hero-metric-l">营收</text>
                <text class="hero-metric-v">{{
                  analyticsKnown ? money(analytics.revenueCents) : '未统计'
                }}</text>
              </view>
              <view class="hero-metric">
                <text class="hero-metric-l">成本</text>
                <text class="hero-metric-v">{{
                  analyticsKnown ? money(analytics.cogsCents) : '未统计'
                }}</text>
              </view>
              <view class="hero-metric">
                <view class="kpi-label-row">
                  <text class="hero-metric-l">毛利率</text>
                  <help-tip label="毛利口径说明" @tap="explainMargin" />
                </view>
                <text class="hero-metric-v">{{ marginRate }}</text>
              </view>
              <view class="hero-metric">
                <text class="hero-metric-l">成交</text>
                <text class="hero-metric-v">{{
                  analyticsKnown
                    ? `${analytics.orderCount ?? '未统计'} 单 · ${analytics.itemQtySold ?? '未统计'} 件`
                    : '未统计'
                }}</text>
              </view>
            </view>
            <view class="hero-meta">
              <!-- MA-034：两个数的分子本来就不同（客单取实付合计、件均取行原价），
                   不标注会让商户拿「营收 ÷ 单数」去核客单而算不平。 -->
              <text
                >客单(实付)
                {{ avgOrderMoneyText(analytics.avgOrderValueCents, analytics.orderCount) }}</text
              >
              <text
                >件均(原价)
                {{ analytics.itemQtySold ? money(analytics.avgUnitPriceCents) : '未统计' }}</text
              >
            </view>
            <view v-if="hasRevenueChange || hasMarginChange" class="hero-meta">
              <text v-if="hasRevenueChange" :class="changeClass(analytics.revenueChangePct)"
                >营收环比 {{ formatChange(analytics.revenueChangePct) }}</text
              >
              <text v-if="hasMarginChange" :class="changeClass(analytics.marginChangePct)"
                >毛利环比 {{ formatChange(analytics.marginChangePct) }}</text
              >
            </view>
          </view>
          <view class="kpi-grid">
            <view class="kpi-cell">
              <view class="kpi-label-row">
                <text class="kpi-label">全店待结算</text>
                <help-tip label="待结算说明" @tap="explainSettlement" />
              </view>
              <text class="kpi-value warn">{{
                settlementKnown ? money(settlement.pendingAmountCents) : '未统计'
              }}</text>
            </view>
            <view class="kpi-cell">
              <view class="kpi-label-row">
                <text class="kpi-label">全店本月已结</text>
                <help-tip label="已结说明" @tap="explainSettlement" />
              </view>
              <text class="kpi-value">{{
                settlementKnown ? money(settlement.settledMonthCents) : '未统计'
              }}</text>
            </view>
          </view>
          <view v-if="(analytics.stockoutSkuCount || 0) > 0" class="warn-strip">
            <text
              >缺货 {{ analytics.stockoutSkuCount }} 种 · 估损
              {{ money(analytics.stockoutLossEstimateCents) }}</text
            >
          </view>
        </view>
        <!-- 第六轮路C 勾稽桥：毛利怎么来、与月账单/结算为什么不一样 -->
        <view class="card">
          <view class="section-head">
            <view class="title-with-help">
              <text class="section-title">利润勾稽</text>
              <text class="section-sub">近{{ days }}天 · 与月账单/结算对账口径差异</text>
            </view>
          </view>
          <view v-for="line in bridgeLines" :key="line.label" class="bridge-row">
            <view class="bridge-main">
              <text class="bridge-label" :class="{ total: line.total }">{{ line.label }}</text>
              <text v-if="line.note" class="bridge-note">{{ line.note }}</text>
            </view>
            <text class="bridge-amount" :class="{ total: line.total }">{{
              money(line.cents)
            }}</text>
          </view>
          <text v-for="note in profitNotes" :key="note" class="bridge-foot">{{ note }}</text>
        </view>
        <view class="card">
          <!-- 导出是低频动作：改前是卡片底部的整行实心主按钮，和「看数据」抢主次；改为标题行右侧文字按钮 -->
          <view class="sku-head">
            <view class="sku-head-main">
              <text class="section-title">商品经营表现</text>
              <text class="section-sub">{{ rankSubText }}</text>
            </view>
            <app-button
              v-if="canExport"
              variant="text"
              size="sm"
              :block="false"
              label="导出报表"
              :loading="exporting"
              :disabled="exporting"
              @click="onExport"
            />
          </view>
          <!-- 2026-12-09：销售报表并入本页——构成图（≥2 项才出图，高度按条数自适应） -->
          <text v-if="chartsEnabled && chartRows.length > chartRowCount" class="section-sub"
            >构成图仅显示该指标 Top{{ chartRowCount }}（共 {{ chartRows.length }} 个商品）</text
          >
          <view v-if="chartsEnabled && chartRowCount >= 2" class="chart-block">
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
          <!-- 第六轮路B：畅销/慢销榜 + 毛利维度排序（毛利额/毛利率）；慢销源=AI洞察全量在架商品（含0销量） -->
          <view class="chart-metrics rank-metrics">
            <text
              class="aux-link"
              :class="{ active: rankMode === 'hot' }"
              role="button"
              aria-label="畅销榜"
              @click="rankMode = 'hot'"
              >畅销榜</text
            >
            <text
              class="aux-link"
              :class="{ active: rankMode === 'slow' }"
              role="button"
              aria-label="慢销榜"
              @click="rankMode = 'slow'"
              >慢销榜</text
            >
          </view>
          <view v-if="rankMode === 'hot'" class="chart-metrics rank-metrics">
            <text
              v-for="o in rankSortOptions"
              :key="o.value"
              class="aux-link"
              :class="{ active: rankSort === o.value }"
              role="button"
              :aria-label="o.label"
              @click="rankSort = o.value"
              >{{ o.label }}</text
            >
          </view>
          <view v-for="sku in rankRows" :key="sku.skuId" class="sku-row">
            <view class="sku-main">
              <text class="sku-name"
                >{{ skuTitleWithQty(sku.skuName, sku.qtySold)
                }}<text v-if="rankTag(sku)" class="rank-tag" :class="rankTagClass(sku)">{{
                  rankTag(sku)
                }}</text></text
              >
              <text class="sku-rec"
                >毛利 {{ money(sku.grossMarginCents) }} · 毛利率 {{ skuMarginRate(sku) }} · 件均
                {{ skuUnitPriceText(sku) }}{{ sku.coverText ? ` · ${sku.coverText}` : '' }}</text
              >
            </view>
            <view class="sku-data">
              <text class="sku-money">{{ money(sku.revenueCents) }}</text>
            </view>
          </view>
          <empty-state
            v-if="!rankRows.length"
            compact
            :title="rankMode === 'slow' ? '暂无慢销数据（AI洞察未返回）' : '本柜该区间暂无成交记录'"
          />
        </view>
        <view v-if="insightRows.length" class="card">
          <view class="section-head">
            <view class="title-with-help">
              <text class="section-title">AI 经营洞察</text>
              <help-tip label="洞察说明" @tap="explainInsight" />
            </view>
            <text class="section-sub">{{ formatInsightTime(aiInsight?.generatedAt) }}</text>
          </view>
          <view v-for="p in insightRows" :key="p.skuId" class="insight-sku">
            <text class="sku-name">{{ p.skuName }}</text>
            <text class="meta"
              >{{ performanceLabel(p.performanceLevel) }} · 卖 {{ p.qtySold }} 件 · 毛利
              {{ money(p.grossMarginCents) }} · 库存 {{ p.currentStock
              }}{{ p.daysOfCover != null ? ` · 覆盖 ${Math.round(p.daysOfCover)} 天` : '' }}</text
            >
            <text v-if="p.recommendation" class="meta">{{ p.recommendation }}</text>
          </view>
        </view>
        <view
          v-if="
            expirySummary &&
            (expirySummary.openPullOffTasks > 0 || expirySummary.writeOffQty30d > 0)
          "
          class="card"
        >
          <view class="section-head"
            ><text class="section-title">临期摘要</text
            ><text class="section-sub">近 30 天</text></view
          >
          <view class="expiry-grid">
            <view class="expiry-cell"
              ><text class="expiry-n">{{ expirySummary.openPullOffTasks }}</text
              ><text class="expiry-l">待下架任务</text></view
            >
            <view class="expiry-cell"
              ><text class="expiry-n">{{ expirySummary.writeOffQty30d }}</text
              ><text class="expiry-l">报损件数</text></view
            >
            <view class="expiry-cell"
              ><text class="expiry-n">{{ fmtMoney(expirySummary.writeOffCostCents30d) }}</text
              ><text class="expiry-l">报损成本</text></view
            >
          </view>
        </view>
        <view
          v-if="settlement.failedSplitCount"
          role="button"
          class="risk-card"
          @click="goFailedSplits"
        >
          <text class="risk-title">有 {{ settlement.failedSplitCount }} 笔分账异常</text>
          <text class="risk-desc app-link-chevron">点此查看失败原因与订单明细</text>
        </view>
      </template>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { fmtMoney } from '@aicabinet/shared-uni/format';
import { showError, showLongError } from '@/utils/notify';
import HelpTip from '@aicabinet/shared-uni/components/help-tip.vue';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { onLoad, onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import {
  changeClass,
  formatChange,
  formatInsightTime,
  insightHelpText,
  marginRatePercent,
  performanceLabel,
  formatPeriodRangeLabel,
  settlementHelpText,
  skuMarginRate,
  skuTitleWithQty,
  skuUnitPriceText,
  avgOrderMoneyText
} from '@/utils/business-display';
import {
  BUSINESS_BUNDLE_HARD_FAIL_MESSAGE,
  businessLoadErrorMessage,
  coalesceBusinessBundle,
  isStaleBusinessLoad,
  shouldShowBusinessFullLoading
} from '@/utils/business-load';
import {
  downloadAuthedFile,
  isMerchantLoggedIn,
  hasPerm,
  merchantApi,
  openExportedFile,
  softFallback
} from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
// 2026-12-09：销售报表并入本页——构成图与导出沿用原页实现
import UniEcharts from 'uni-echarts';
import { provideEcharts } from 'uni-echarts/shared';
import { echarts } from '@/utils/echarts-setup';
import { loadMerchantFlags, merchantChartsEnabled } from '@/utils/merchant-config';
import {
  SALES_CHART_METRICS,
  SALES_CHART_MAX_ROWS,
  buildSalesChartOption,
  salesChartHeightRpx,
  type SalesChartMetric
} from '@/utils/sales-chart';
import { showSuccess } from '@/utils/notify';
import { sortRankRows, sortSlowRows, type RankSortKey } from '@/utils/pricing-insight';
import { reportDateRange } from '@/utils/business-display';
import { businessBridge, PROFIT_PAGE_DIFFERENCE_NOTES } from '@/utils/profit-bridge';
import { isMerchantMeFromServer } from '@/composables/useMerchantMe';
import type {
  MerchantAnalyticsOverview,
  MerchantSettlementOverview,
  MerchantAiInsight,
  MerchantExpirySummary,
  OpenApiMerchantDeviceReportDto
} from '@aicabinet/shared-types';

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const canViewBusiness = computed(
  () => hasPerm(me.value, 'merchant:reports:view') || hasPerm(me.value, 'merchant:analytics:view')
);

// ── 销售报表并入（2026-12-09）──────────────────────────────────────────────
provideEcharts(echarts);
const chartsEnabled = ref(false);
const chartMetric = ref<SalesChartMetric>('revenue');
// topSkus（MerchantSkuSales）无 orderCount 字段，「订单」指标恒为假 0，故本页不提供该指标；
// SALES_CHART_METRICS 本身保留给带 orderCount 的销售报表行复用。
const chartMetricOptions = SALES_CHART_METRICS.filter((m) => m.value !== 'orders');
const canExport = computed(() => hasPerm(me.value, 'merchant:reports:export'));
const exporting = ref(false);

/** topSkus → 构成图行（字段名不同，做一次结构适配）。 */
const chartRows = computed(() =>
  (analytics.value.topSkus || []).map((sku) => ({
    dimKey: String(sku.skuId ?? ''),
    dimLabel: sku.skuName || '',
    // 缺失保留 null：图表层已按未知过滤，不以 0 顶替进图
    revenueCents: sku.revenueCents ?? null,
    marginCents: sku.grossMarginCents ?? null,
    qty: sku.qtySold ?? null
    // topSkus 无 orderCount（商品维度不拆单数），图表「订单」指标在商品上恒 0
  }))
);
const chartRowCount = computed(() => Math.min(chartRows.value.length, SALES_CHART_MAX_ROWS));
const chartOption = computed(() => buildSalesChartOption(chartRows.value, chartMetric.value));
const chartCustomStyle = computed(
  () => `width: 100%; height: ${salesChartHeightRpx(chartRowCount.value)}rpx`
);

function onExport() {
  if (exporting.value) return;
  if (!canExport.value) {
    showError(isMerchantMeFromServer() ? '无导出权限' : '网络异常，暂时无法确认权限，请重试');
    return;
  }
  exporting.value = true;
  const { fromDate, toDate } = reportDateRange(days.value);
  // 导出跟随当前货柜（未选=全部柜）
  downloadAuthedFile(
    merchantApi.exportSalesReportsUrl(
      'PRODUCT',
      fromDate,
      toDate,
      selectedDeviceId.value || undefined
    )
  )
    .then(async (tempFilePath) => {
      await openExportedFile(tempFilePath, `sales-reports-${days.value}d.csv`);
      showSuccess('导出成功');
    })
    .catch((e) => {
      showLongError(e, '导出失败');
    })
    .finally(() => {
      exporting.value = false;
    });
}

const periods = [7, 30, 90];
const periodTabs = periods.map((d) => ({ key: String(d), label: `近${d}天` }));
const days = ref(30);
const loading = ref(true);
const error = ref('');
let loadSeq = 0;
const analytics = ref<MerchantAnalyticsOverview>({
  days: 30,
  revenueCents: 0,
  cogsCents: 0,
  grossMarginCents: 0,
  writeOffCostCents: 0,
  topSkus: [],
  orderCount: 0,
  avgOrderValueCents: 0,
  itemQtySold: 0,
  avgUnitPriceCents: 0,
  prevRevenueCents: 0,
  prevGrossMarginCents: 0,
  revenueChangePct: null,
  marginChangePct: null,
  stockoutSkuCount: 0,
  stockoutLossEstimateCents: 0
});
const settlement = ref<MerchantSettlementOverview>({
  pendingAmountCents: 0,
  pendingSplitCount: 0,
  settledMonthCents: 0,
  failedSplitCount: 0
});
/** MA-540：切周期/货柜时作废旧数据用的空态（否则请求失败会回落上一口径渲染在新标签下）。 */
function emptyAnalytics(): MerchantAnalyticsOverview {
  return {
    days: 30,
    revenueCents: 0,
    cogsCents: 0,
    grossMarginCents: 0,
    writeOffCostCents: 0,
    topSkus: [],
    orderCount: 0,
    avgOrderValueCents: 0,
    itemQtySold: 0,
    avgUnitPriceCents: 0,
    prevRevenueCents: 0,
    prevGrossMarginCents: 0,
    revenueChangePct: null,
    marginChangePct: null,
    stockoutSkuCount: 0,
    stockoutLossEstimateCents: 0
  };
}
function emptySettlement(): MerchantSettlementOverview {
  return { pendingAmountCents: 0, pendingSplitCount: 0, settledMonthCents: 0, failedSplitCount: 0 };
}
const aiInsight = ref<MerchantAiInsight | null>(null);
/** 部分失败标记：从未成功 ⇒ 未统计；成功后刷新失败 ⇒ 旧值 + 过期提示，不假 0 */
const analyticsKnown = ref(false);
const settlementKnown = ref(false);
const analyticsStale = ref(false);
const settlementStale = ref(false);
const insightFailed = ref(false);
const partialNote = computed(() => {
  const notes: string[] = [];
  if (!analyticsKnown.value) notes.push('经营分析未统计（加载失败）');
  else if (analyticsStale.value) notes.push('经营分析刷新失败，显示上次数据');
  if (!settlementKnown.value) notes.push('结算金额未统计（加载失败）');
  else if (settlementStale.value) notes.push('结算金额刷新失败，显示上次数据');
  return notes.join(' · ');
});
const expirySummary = ref<MerchantExpirySummary | null>(null);
const deviceReports = ref<OpenApiMerchantDeviceReportDto[]>([]);
const selectedDeviceId = ref('');
const marginRate = computed(() =>
  marginRatePercent(analytics.value.revenueCents, analytics.value.grossMarginCents)
);
const hasRevenueChange = computed(() => formatChange(analytics.value.revenueChangePct) !== '暂无');
const hasMarginChange = computed(() => formatChange(analytics.value.marginChangePct) !== '暂无');
const periodRangeLabel = computed(() => formatPeriodRangeLabel(days.value));
const bridgeLines = computed(() =>
  businessBridge({
    revenueCents: analytics.value.revenueCents,
    cogsCents: analytics.value.cogsCents,
    grossMarginCents: analytics.value.grossMarginCents
  })
);
const profitNotes = PROFIT_PAGE_DIFFERENCE_NOTES;
const insightRows = computed(() => aiInsight.value?.skuPerformance || []);
/** 第六轮路B：AI洞察摘要直出顶部入口（全文仍在「看依据」弹窗）；无数据时如实提示不编造。 */
const insightSummary = computed(() => {
  const text = (aiInsight.value?.insight || '').trim();
  if (text) return text.length > 60 ? `${text.slice(0, 60)}…` : text;
  if (insightRows.value.length) {
    const slow = insightRows.value.filter((p) => p.qtySold === 0).length; // 缺失≠无销量
    return `已分析 ${insightRows.value.length} 个在架商品${slow ? `，其中 ${slow} 个近${days.value}天无销量` : ''}，点开看依据`;
  }
  return insightFailed.value
    ? '洞察数据加载失败，未统计'
    : '暂无洞察数据，产生销售后自动生成畅销/慢销建议';
});
const rankMode = ref<'hot' | 'slow'>('hot');
const rankSort = ref<RankSortKey>('revenue');
const rankSortOptions: { value: RankSortKey; label: string }[] = [
  { value: 'revenue', label: '按销售额' },
  { value: 'margin', label: '按毛利额' },
  { value: 'marginRate', label: '按毛利率' },
  { value: 'qty', label: '按销量' }
];
const rankSubText = computed(() =>
  rankMode.value === 'slow'
    ? '在架商品按销量升序 · 含0销量（AI洞察口径）'
    : `本柜成交商品 · ${rankSortOptions.find((o) => o.value === rankSort.value)?.label || ''}`
);
type RankDisplayRow = {
  skuId: string;
  skuName: string;
  qtySold: number | null;
  revenueCents: number | null;
  grossMarginCents: number | null;
  coverText?: string;
};
const rankRows = computed<RankDisplayRow[]>(() => {
  if (rankMode.value === 'slow') {
    return sortSlowRows(
      insightRows.value.map((p) => ({
        skuId: p.skuId,
        skuName: p.skuName,
        qtySold: p.qtySold ?? null,
        revenueCents: p.revenueCents ?? null,
        grossMarginCents: p.grossMarginCents ?? null,
        coverText:
          p.daysOfCover != null
            ? `库存 ${p.currentStock} · 覆盖 ${Math.round(p.daysOfCover)} 天`
            : `库存 ${p.currentStock}`
      }))
    );
  }
  return sortRankRows(
    (analytics.value.topSkus || []).map((s) => ({
      skuId: s.skuId,
      skuName: s.skuName,
      qtySold: s.qtySold ?? null,
      revenueCents: s.revenueCents ?? null,
      grossMarginCents: s.grossMarginCents ?? null
    })),
    rankSort.value
  );
});
/** 毛利标签：亏本/低毛利(<15%)/高毛利(≥30%)，与定价页同一条线。 */
function rankTag(sku: RankDisplayRow) {
  if (sku.revenueCents == null || sku.grossMarginCents == null) return '';
  if (!sku.revenueCents) return rankMode.value === 'slow' && sku.qtySold === 0 ? '无销量' : '';
  const rate = sku.grossMarginCents / sku.revenueCents;
  if (rate <= 0) return '亏本';
  if (rate < 0.15) return '低毛利';
  if (rate >= 0.3) return '高毛利';
  return '';
}
function rankTagClass(sku: RankDisplayRow) {
  const tag = rankTag(sku);
  return tag === '亏本' || tag === '无销量'
    ? 'tag-danger'
    : tag === '低毛利'
      ? 'tag-warn'
      : 'tag-good';
}
function goCabinetCompare() {
  uni.navigateTo({ url: `/pages/cabinet-compare/cabinet-compare?days=${days.value}` });
}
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
const money = (cents?: number | null) => fmtMoney(cents);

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

function onCabinetPick(e: { detail?: { value?: string | number } }) {
  const i = Number(e.detail?.value);
  const next = cabinetOptions.value[i]?.id || '';
  if (!next || next === selectedDeviceId.value) return;
  selectedDeviceId.value = next;
  // MA-540：切货柜同样作废旧数据，避免上一货柜口径渲染在新货柜名下。
  analytics.value = emptyAnalytics();
  settlement.value = emptySettlement();
  analyticsKnown.value = false;
  settlementKnown.value = false;
  analyticsStale.value = false;
  settlementStale.value = false;
  void load(true);
}

async function ensureAccess() {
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
  // R3-B-R3-4/R4-B-新3：弱网不可知 ≠「无经营分析权限」
  if (!meFromServer.value) {
    loading.value = false;
    // R5-B3：只 toast 会落「¥0.00 营收」零值假渲染 —— 必须写 error 位让 error-state 接管
    error.value = '网络异常，暂时无法确认权限，请重试';
    showError(error.value);
    return false;
  }
  if (!canViewBusiness.value) {
    loading.value = false;
    showError('无经营分析权限');
    uni.navigateBack({ fail: () => uni.switchTab({ url: '/pages/home/home' }) });
    return false;
  }
  return true;
}

async function load(soft = false) {
  const seq = ++loadSeq;
  if (!(await ensureAccess())) {
    if (!isStaleBusinessLoad(seq, loadSeq)) loading.value = false;
    return;
  }
  if (isStaleBusinessLoad(seq, loadSeq)) return;
  if (shouldShowBusinessFullLoading(soft, analytics.value.topSkus?.length || 0)) {
    loading.value = true;
  }
  error.value = '';
  try {
    const reports = await softFallback(
      merchantApi.deviceReports(),
      null as OpenApiMerchantDeviceReportDto[] | null,
      '货柜列表'
    );
    if (isStaleBusinessLoad(seq, loadSeq)) return;
    // MA-544：列表失败（null）时保留原 deviceReports 与 selectedDeviceId——否则 pickDefaultCabinet
    // 会把已选货柜清成 ''，口径从单柜静默变全店。
    if (reports !== null) {
      deviceReports.value = reports;
      pickDefaultCabinet();
    }
    const deviceId = selectedDeviceId.value || undefined;
    const [a, s, ai, ex] = await Promise.all([
      softFallback(merchantApi.analytics(days.value, deviceId), null, '经营分析'),
      softFallback(merchantApi.settlements(), null, '结算'),
      softFallback(merchantApi.aiInsight(days.value, deviceId), null, 'AI洞察'),
      softFallback(merchantApi.expirySummary(), null, '效期汇总')
    ]);
    if (isStaleBusinessLoad(seq, loadSeq)) return;
    const merged = coalesceBusinessBundle({
      analytics: a,
      settlement: s,
      prevAnalytics: analytics.value,
      prevSettlement: settlement.value
    });
    if (merged.hardFail) {
      error.value = BUSINESS_BUNDLE_HARD_FAIL_MESSAGE;
      return;
    }
    analyticsStale.value = !a && analyticsKnown.value;
    settlementStale.value = !s && settlementKnown.value;
    if (a) analyticsKnown.value = true;
    if (s) settlementKnown.value = true;
    analytics.value = merged.analytics;
    settlement.value = merged.settlement;
    aiInsight.value = ai;
    insightFailed.value = !ai;
    expirySummary.value = ex;
  } catch (e) {
    if (isStaleBusinessLoad(seq, loadSeq)) return;
    error.value = businessLoadErrorMessage(e);
  } finally {
    if (!isStaleBusinessLoad(seq, loadSeq)) loading.value = false;
  }
}

function changeDays(value: number) {
  if (days.value === value) return;
  days.value = value;
  // MA-540：切周期即作废旧数据——否则请求失败时 coalesceBusinessBundle 回落 prevAnalytics，
  // 把上一周期的营收毛利渲染在新标签下。
  analytics.value = emptyAnalytics();
  settlement.value = emptySettlement();
  analyticsKnown.value = false;
  settlementKnown.value = false;
  analyticsStale.value = false;
  settlementStale.value = false;
  void load(true);
}

function onPeriodTab(key: string) {
  changeDays(Number(key));
}

/** 2026-12-09：与「账单」口径区分——两页都显示销售额/单数但算法不同。 */
function explainMargin() {
  uni.showModal({
    title: '毛利口径',
    content:
      '本页毛利 = 营收 − 商品成本，不含退款与流量费，按近 N 天滑动窗口统计。\n月度净利（扣退款、扣流量费）请看「账单」页——两页数字不同是口径差异，不是错账。',
    showCancel: false,
    confirmText: '知道了'
  });
}

function explainSettlement() {
  uni.showModal({
    title: '全店金额',
    content: settlementHelpText(),
    showCancel: false,
    confirmText: '知道了'
  });
}

function explainInsight() {
  uni.showModal({
    title: '洞察依据',
    content: insightHelpText(days.value, aiInsight.value?.insight),
    showCancel: false,
    confirmText: '知道了'
  });
}

function goFailedSplits() {
  if (!hasPerm(me.value, 'merchant:splits:list')) {
    showError('无分账明细权限');
    return;
  }
  uni.navigateTo({ url: '/pages/splits/splits?status=FAILED' });
}

onLoad(() => {
  void load(false);
  // 构成图受经营开关控制（与原销售报表页一致）
  void loadMerchantFlags()
    .then(() => {
      chartsEnabled.value = merchantChartsEnabled();
    })
    .catch(() => {
      chartsEnabled.value = false;
    });
});
onShow(() => {
  if (!loading.value) void load(true);
});
onPullDownRefresh(() => load(false).finally(() => uni.stopPullDownRefresh()));
</script>

<style scoped src="./business.page.css"></style>
