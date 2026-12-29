<template>
  <div v-loading="crud.loading" class="finance-page">
    <el-result
      v-if="loadError"
      icon="warning"
      :title="loadError"
      sub-title="如需查看财务数据，请联系管理员开通权限后重试"
    >
      <template #extra>
        <el-button type="primary" :loading="crud.loading" @click="crud.refresh()">重试</el-button>
        <!-- R11-A-N4：'/' 只是 redirect 不在 menu.ts，canAccessPath 会 fail-closed 拦死（恒弹「无访问权限」）；goHome 走 resolveHomePath -->
        <el-button @click="goHome()">返回工作台</el-button>
      </template>
    </el-result>

    <template v-else>
      <el-card class="page-card" shadow="never">
        <template #header>
          <div class="page-card-head">
            <div class="page-card-head__meta">
              <div class="page-card-head__title">
                <span class="title"
                  >财务毛利<HelpTip
                    content="今日数据实时计算；历史日在日切后固化，固化后即使修改采购成本也不回溯。可手动「固化昨日毛利」。日资金账单见「资金账单」菜单。口径：本页为净额对账口径（仅计可计状态 PAID/COMPLETED/PARTIAL_REFUNDED，营收=实付/应收−退款，商品毛利 TOP 同口径）；设备经营报表的今日/累计营收与近 N 日趋势为毛额趋势口径（不滤状态、不减退款），两者差异为设计口径。上方为今日快照；趋势与商品 TOP 受下方天数范围影响。"
                    aria-label="毛利固化规则"
                /></span>
              </div>
            </div>
            <div class="page-card-head__actions">
              <!-- 后端固化要 ops:fund:manage（全局日键写入），只挂 finance:view 会让能看不能固化的人点了才吃 403 -->
              <el-button
                v-hasPermi="['ops:fund:manage']"
                type="primary"
                plain
                :loading="solidifying"
                @click="solidifyYesterday"
                >固化昨日毛利</el-button
              >
              <!-- 页头刷新是整页刷新（KPI/图表/榜单共用一次报告请求），故 CrudTable 关闭壳内刷新 -->
              <el-button :icon="Refresh" :loading="crud.loading" @click="crud.refresh()"
                >刷新</el-button
              >
            </div>
          </div>
        </template>

        <el-row :gutter="12" class="kpi-row">
          <el-col v-for="item in kpiTiles" :key="item.label" :xs="12" :sm="8" :md="4">
            <div
              class="kpi-tile"
              :class="[item.accent, { 'is-clickable': !!item.path && canAccessPath(item.path) }]"
              :role="item.path && canAccessPath(item.path) ? 'button' : undefined"
              :tabindex="item.path && canAccessPath(item.path) ? 0 : undefined"
              @click="item.path && goPath(item.path)"
              @keydown.enter="item.path && goPath(item.path)"
            >
              <div class="kpi-label">{{ item.label }}</div>
              <div class="kpi-value" :class="{ warn: crud.hydrated && item.warn }">
                {{ item.value }}
              </div>
              <div v-if="item.hint" class="kpi-hint">{{ item.hint }}</div>
            </div>
          </el-col>
        </el-row>
      </el-card>

      <div class="trend-toolbar">
        <div>
          <span class="trend-title"
            >趋势与商品<HelpTip :content="`趋势覆盖：${trendCoverage}`" aria-label="趋势覆盖说明"
          /></span>
          <span class="header-hint">近 {{ days }} 天 · {{ financeBasisLabel }}</span>
          <span class="header-asof"
            >· 数据时点
            {{ reportAsOf ? formatDateTimeMinute(reportAsOf) : '未标注（后端未下发 asOf）' }}</span
          >
        </div>
        <el-radio-group v-model="days" size="default" @change="onDaysChange">
          <el-radio-button :value="1">今天</el-radio-button>
          <el-radio-button :value="7">近 7 天</el-radio-button>
          <el-radio-button :value="30">近 30 天</el-radio-button>
          <el-radio-button :value="90">近 90 天</el-radio-button>
        </el-radio-group>
      </div>

      <div class="chart-grid chart-grid--split">
        <ChartPanel
          title="毛利趋势（净额对账）"
          :hint="`近 ${days} 天 · 净额对账口径 · 营收 / 成本 / 毛利`"
        >
          <template #actions>
            <fieldset class="chart-type-switch" aria-label="图表类型">
              <button
                type="button"
                :class="{ active: chartKind === 'line' }"
                @click="chartKind = 'line'"
              >
                折线
              </button>
              <button
                type="button"
                :class="{ active: chartKind === 'area' }"
                @click="chartKind = 'area'"
              >
                面积
              </button>
              <button
                type="button"
                :class="{ active: chartKind === 'bar' }"
                @click="chartKind = 'bar'"
              >
                柱状
              </button>
            </fieldset>
          </template>
          <Transition name="chart-fade" mode="out-in">
            <EChart
              :key="chartKind"
              :option="chartOption"
              :height="260"
              :loading="crud.loading && !crud.hydrated"
              :error="loadError ? '毛利趋势加载失败' : ''"
              empty-text="暂无趋势数据"
              @retry="crud.refresh()"
            />
          </Transition>
          <template #footer>
            <span class="chart-legend-item"><i style="background: var(--chart-1)" />营收</span>
            <span class="chart-legend-item"><i style="background: var(--chart-2)" />成本</span>
            <span class="chart-legend-item"><i style="background: var(--chart-4)" />毛利</span>
          </template>
        </ChartPanel>

        <ChartPanel title="累计快照" fill compact>
          <div class="snapshot-grid">
            <div
              v-for="item in snapshotTiles"
              :key="item.label"
              class="kpi-tile snapshot-tile"
              :class="item.accent"
            >
              <div class="kpi-label">{{ item.label }}</div>
              <div class="kpi-value">{{ item.value }}</div>
            </div>
          </div>
        </ChartPanel>
      </div>

      <ChartPanel
        :title="`商品毛利排行 Top20 · 近 ${days} 天（净额对账，仅前 20 条）`"
        compact
        class="sku-panel"
      >
        <template #actions>
          <el-input
            v-model="keyword"
            clearable
            placeholder="商品编号 / 名称（仅 Top20 内）"
            style="width: 240px"
            @keyup.enter="searchKeyword"
            @clear="searchKeyword"
          />
          <el-button @click="resetKeyword">重置</el-button>
          <el-button v-if="canAccessPath('/skus')" link type="primary" @click="goPath('/skus')"
            >商品管理</el-button
          >
        </template>
        <div class="table-scroll">
          <div class="table-scroll-inner">
            <!-- 商品毛利榜单接入统一表格壳；报告接口无服务端分页（后端榜单上限 20 条），整表一页 -->
            <CrudTable
              :table="crud"
              row-key="skuId"
              selectable
              :show-refresh="false"
              :empty-text="
                keyword.trim()
                  ? `Top20 内未找到与「${keyword.trim()}」匹配的商品，可清空关键词看全部`
                  : '暂无商品毛利数据'
              "
              :csv="csvOptions"
            >
              <el-table-column prop="skuId" label="商品编号" min-width="120" class-name="col-text">
                <template #default="{ row }">
                  <span class="cell-id">{{ row.skuId }}</span>
                </template>
              </el-table-column>
              <el-table-column label="商品" min-width="140" class-name="col-text">
                <template #default="{ row }">{{ row.skuName || '无' }}</template>
              </el-table-column>
              <el-table-column
                prop="qtySold"
                label="销量"
                min-width="88"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              />
              <el-table-column label="净营收" min-width="110" align="center" class-name="col-money">
                <template #default="{ row }">{{ yuanText(row.revenueCents) }}</template>
              </el-table-column>
              <el-table-column label="成本" min-width="110" align="center" class-name="col-money">
                <template #default="{ row }">{{ yuanText(row.cogsCents) }}</template>
              </el-table-column>
              <el-table-column label="毛利" min-width="110" align="center" class-name="col-money">
                <template #default="{ row }">
                  <span :class="{ warn: row.grossMarginCents < 0 }">{{
                    yuanText(row.grossMarginCents)
                  }}</span>
                </template>
              </el-table-column>
              <el-table-column
                label="毛利率"
                min-width="96"
                align="center"
                class-name="col-money"
                label-class-name="col-money"
              >
                <template #default="{ row }">
                  <span
                    :class="{
                      warn:
                        row.revenueCents > 0 &&
                        Number(((row.grossMarginCents / row.revenueCents) * 100).toFixed(1)) < 0
                    }"
                    >{{ skuMarginRateDisplay(row) }}</span
                  >
                </template>
              </el-table-column>
              <el-table-column
                label="件均价"
                min-width="100"
                align="center"
                class-name="col-money"
                label-class-name="col-money"
              >
                <template #default="{ row }">
                  {{ avgYuanText(row.revenueCents, row.qtySold) }}
                </template>
              </el-table-column>
              <el-table-column
                label="件均成本"
                min-width="100"
                align="center"
                class-name="col-money"
                label-class-name="col-money"
              >
                <template #default="{ row }">
                  {{ avgYuanText(row.cogsCents, row.qtySold) }}
                </template>
              </el-table-column>
            </CrudTable>
          </div>
        </div>
      </ChartPanel>
    </template>
  </div>
</template>

<script setup lang="ts">
import { yuanText, centsToYuanFixed, centsToYuanNumber } from '@/utils/display';
import { computed, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { Refresh } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import ChartPanel from '@/components/ChartPanel.vue';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions } from '@/components/CrudTable.vue';
import EChart from '@/components/EChart.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useNavAccess } from '@/composables/useNavAccess';
import { DONUT_PALETTE, seriesOption, type ChartKind, type EChartsOption } from '@/utils/echarts';
import { formatYuan, shortDate } from '@/utils/charts';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import {
  avgCents,
  basisLabel,
  finiteOrNull,
  reportCountText,
  trendCoverageText
} from '@/utils/report-metrics';

interface FinanceStats {
  revenueTodayCents?: number;
  cogsTodayCents?: number;
  grossMarginTodayCents?: number;
  writeOffTodayCents?: number;
  writeOffTodayQty?: number;
  orderToday?: number;
  averageOrderValueTodayCents?: number | null;
  grossMarginRateToday?: number | null;
  basis?: string;
  asOf?: string;
  revenueTotalCents?: number;
  cogsTotalCents?: number;
  grossMarginTotalCents?: number;
}

interface FinanceDaily {
  date: string;
  revenueCents: number;
  cogsCents: number;
  grossMarginCents: number;
  writeOffCents: number;
}

interface FinanceSku {
  skuId: string;
  skuName: string;
  qtySold: number;
  revenueCents: number;
  cogsCents: number;
  grossMarginCents: number;
}

interface FinanceReport {
  summary: FinanceStats;
  daily: FinanceDaily[];
  topSkus: FinanceSku[];
  basis?: string;
  asOf?: string;
}

const { router, canAccessPath, goPath, goHome } = useNavAccess();
const route = useRoute();
const solidifying = ref(false);
const loadError = ref('');
const days = ref(parseDays(route.query.days));
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
const appliedKeyword = ref(keyword.value);
const chartKind = ref<ChartKind>('area');
const stats = ref<FinanceStats>({});
const daily = ref<FinanceDaily[]>([]);
/** 报告级 basis/asOf（summary 内缺失时兜底，不硬编码冒充后端标注） */
const reportBasis = ref<string | undefined>(undefined);
const reportAsOf = ref<string | undefined>(undefined);
const summaryKnown = ref(false);

// 列表状态机统一交给 CrudTable：分页/排序/多选/竞态/空态全部内建。
// 报告接口一次带回 KPI/趋势/榜单：fetchPage 内顺带分发 stats/daily；
// crud.hydrated 首查完成后置真（首屏未拉完前勿展示 ¥0 / 0%，避免与真实快照闪错）。
// KPI/趋势与榜单同接口返回，在 fetchPage 内就地捕获；仅采纳最新一次请求，
// 防快速切天数时慢的旧请求后到覆盖新数据（useCrudTable 只丢弃榜单行，
// stats/daily/loadError 是页面副作用，不守卫会出现 KPI 旧、榜单新，或新数据已到却整页报错）。
let fetchSeq = 0;

const crud = useCrudTable<FinanceSku>({
  rowKey: (r) => r.skuId,
  fetchPage: async () => {
    const seq = ++fetchSeq;
    loadError.value = '';
    try {
      const data = await api.request<FinanceReport>(
        AdminEndpoints.financeReport(days.value),
        'GET'
      );
      if (seq === fetchSeq) {
        stats.value = data.summary || {};
        summaryKnown.value = !!data.summary;
        reportBasis.value = data.basis || data.summary?.basis;
        reportAsOf.value = data.asOf || data.summary?.asOf;
        daily.value = data.daily || [];
      }
      // 榜单无服务端分页（后端上限 20 条），整表一页返回；关键词只在 Top20 内过滤（占位已明示）。
      // 不配本地排序：后端已按毛利降序下发 Top20，本地按 skuId 重排会打乱毛利名次。
      const kw = appliedKeyword.value.trim().toLowerCase();
      const rows = data.topSkus || [];
      return kw
        ? rows.filter((r) =>
            [r.skuId, r.skuName].some((x) =>
              String(x || '')
                .toLowerCase()
                .includes(kw)
            )
          )
        : rows;
    } catch (e) {
      // 整页错误态（el-result）由页面维护；错误提示交给 useCrudTable 统一弹出
      if (seq === fetchSeq) {
        loadError.value = e instanceof Error ? e.message : '加载失败，请重试';
      }
      throw e;
    }
  }
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '商品毛利TOP',
  exportPerm: 'ops:finance:export',
  headers: [
    '商品编号',
    '商品',
    '销量',
    '净营收',
    '成本',
    '毛利',
    '毛利率',
    '统计天数',
    '口径',
    '数据时点',
    '榜单范围'
  ],
  toRows: (rows) =>
    rows.map((row) => [
      row.skuId,
      row.skuName,
      finiteOrNull(row.qtySold) ?? '',
      finiteOrNull(row.revenueCents) == null ? '' : centsToYuanFixed(row.revenueCents),
      finiteOrNull(row.cogsCents) == null ? '' : centsToYuanFixed(row.cogsCents),
      finiteOrNull(row.grossMarginCents) == null ? '' : centsToYuanFixed(row.grossMarginCents),
      skuMarginRate(row) === '暂无' ? '' : `${skuMarginRate(row)}%`,
      days.value,
      basisLabel(reportBasis.value, '净额对账口径'),
      reportAsOf.value || '',
      'Top20'
    ])
};

function parseDays(raw: unknown): number {
  const n = Number(raw);
  if (n === 1 || n === 7 || n === 30 || n === 90) return n;
  if (raw != null && String(raw).trim() !== '' && Number.isFinite(n)) {
    ElMessage.warning('天数仅支持 1 / 7 / 30 / 90，已回退为近 1 天');
  }
  return 1;
}

function searchKeyword() {
  appliedKeyword.value = keyword.value;
  void router.replace({
    query: {
      ...route.query,
      keyword: keyword.value.trim() ? keyword.value.trim() : undefined
    }
  });
  void crud.search();
}

function resetKeyword() {
  keyword.value = '';
  searchKeyword();
}

function onDaysChange() {
  router.replace({ query: { ...route.query, days: String(days.value) } });
  // 切天数时清空趋势系列，避免旧区间叠新图；榜单由 crud.search() 回第一页重查
  daily.value = [];
  void crud.search();
}

/** 无营收时不展示假 0% 毛利率 */
function skuMarginRate(row: FinanceSku): string {
  // 分母（净营收）≤0/缺失或毛利缺失 ⇒ 毛利率不存在，不显假 0%/负分母比率
  const revenue = finiteOrNull(row.revenueCents);
  const margin = finiteOrNull(row.grossMarginCents);
  if (revenue == null || margin == null || revenue <= 0) return '暂无';
  return ((margin / revenue) * 100).toFixed(1);
}

function avgYuanText(totalCents?: number | null, qty?: number | null) {
  const v = avgCents(totalCents, qty);
  return v == null ? '未统计' : `¥${(v / 100).toFixed(2)}`;
}

const financeBasisLabel = computed(() => basisLabel(reportBasis.value, '净额对账口径'));

const trendCoverage = computed(() =>
  trendCoverageText(
    daily.value.map((d) => d.date),
    days.value
  )
);

function skuMarginRateDisplay(row: FinanceSku): string {
  const rate = skuMarginRate(row);
  return rate === '暂无' ? '暂无' : `${rate}%`;
}

function kpiNavHint(ready: boolean, canNavigate: boolean, navigateLabel: string) {
  if (!ready) return UI_COPY.loading;
  return canNavigate ? navigateLabel : '今日快照';
}

function financeKpiMoney(ready: boolean, cents?: number | null) {
  return ready ? yuanText(summaryKnown.value ? cents : null) : '…';
}

type FinanceKpiTile = {
  label: string;
  value: string;
  accent: string;
  path?: string;
  hint?: string;
  warn?: boolean;
};

function buildFinanceKpiTiles(
  ready: boolean,
  canAnalytics: boolean,
  canOrders: boolean,
  marginRate: number | null,
  marginCents: number
): FinanceKpiTile[] {
  const loadingHint = ready ? undefined : UI_COPY.loading;
  const revenueHint = kpiNavHint(ready, canAnalytics, '查看数据分析');
  const ordersHint = kpiNavHint(ready, canOrders, '查看订单');
  return [
    {
      label: '今日净营收',
      value: financeKpiMoney(ready, stats.value.revenueTodayCents),
      accent: 'accent-revenue',
      path: canAnalytics ? '/analytics' : undefined,
      hint: revenueHint
    },
    {
      label: '今日成本',
      value: financeKpiMoney(ready, stats.value.cogsTodayCents),
      accent: 'accent-cost',
      hint: loadingHint
    },
    {
      label: '今日毛利',
      value: financeKpiMoney(ready, marginCents),
      accent: 'accent-profit',
      warn: ready && marginCents < 0,
      hint: loadingHint
    },
    {
      label: '今日毛利率',
      value: !ready ? '…' : marginRate == null ? '未统计' : marginRate.toFixed(1) + '%',
      accent: 'accent-rate',
      warn: ready && marginRate != null && marginRate < 0,
      hint: loadingHint
    },
    {
      // 后端 orderToday 已与营收同源（只计可计状态：已付/已完成/部分退款），叫「订单」会被
      // 当成「今天创建的全部单」，与订单列表对不上 ⇒ 标注为成交单。
      label: '今日成交单',
      value: ready ? reportCountText(summaryKnown.value ? stats.value.orderToday : null) : '…',
      accent: 'accent-orders',
      path: canOrders ? '/orders' : undefined,
      hint: ordersHint
    },
    {
      label: '今日客单',
      value:
        ready && stats.value.averageOrderValueTodayCents == null
          ? '未统计'
          : financeKpiMoney(ready, stats.value.averageOrderValueTodayCents),
      accent: 'accent-aov',
      hint: loadingHint
    }
  ];
}

const kpiTiles = computed(() => {
  const marginRate =
    stats.value.grossMarginRateToday == null ? null : stats.value.grossMarginRateToday * 100;
  const marginCents = finiteOrNull(stats.value.grossMarginTodayCents) ?? Number.NaN;
  return buildFinanceKpiTiles(
    crud.hydrated,
    canAccessPath('/analytics'),
    canAccessPath('/orders'),
    marginRate,
    marginCents
  );
});

/** 累计快照：与上方 KPI 卡同款视觉（左侧语义色条 + 标签/数值） */
const snapshotTiles = computed(() => {
  const ready = crud.hydrated;
  return [
    {
      label: '累计净营收',
      value: financeKpiMoney(ready, stats.value.revenueTotalCents),
      accent: 'accent-revenue'
    },
    {
      label: '累计成本',
      value: financeKpiMoney(ready, stats.value.cogsTotalCents),
      accent: 'accent-cost'
    },
    {
      label: '累计毛利',
      value: financeKpiMoney(ready, stats.value.grossMarginTotalCents),
      accent: 'accent-profit'
    },
    {
      label: '今日报废金额',
      value: financeKpiMoney(ready, stats.value.writeOffTodayCents),
      accent: 'accent-warn'
    },
    {
      label: '今日报废件数',
      value: ready
        ? reportCountText(summaryKnown.value ? stats.value.writeOffTodayQty : null)
        : '…',
      accent: 'accent-warn'
    }
  ];
});

const chartOption = computed<EChartsOption | null>(() => {
  if (!daily.value.length) return null;
  return seriesOption({
    labels: daily.value.map((d) => shortDate(d.date)),
    series: [
      {
        name: '营收',
        values: daily.value.map((d) => centsToYuanNumber(d.revenueCents)),
        color: DONUT_PALETTE[0]
      },
      {
        name: '成本',
        values: daily.value.map((d) => centsToYuanNumber(d.cogsCents)),
        color: DONUT_PALETTE[1]
      },
      {
        name: '毛利',
        values: daily.value.map((d) => centsToYuanNumber(d.grossMarginCents)),
        color: DONUT_PALETTE[3]
      }
    ],
    kind: chartKind.value,
    formatY: (v) => formatYuan(v * 100),
    formatValue: (v) => formatYuan(v * 100)
  });
});

async function solidifyYesterday() {
  try {
    // H06：固化会按昨日快照落库、不可回溯重算，必须二次确认
    await ElMessageBox.confirm(
      '将把昨日毛利按快照固化入账，固化后不可回溯重算，确认执行？',
      '固化昨日毛利',
      {
        type: 'warning',
        confirmButtonText: '确认固化',
        cancelButtonText: '取消'
      }
    );
  } catch {
    return;
  }
  solidifying.value = true;
  try {
    await api.request(AdminEndpoints.financeMarginLocksSolidify, 'POST');
    ElMessage.success('昨日毛利已固化');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '固化失败');
  } finally {
    solidifying.value = false;
  }
}

watch(
  () => route.query.keyword,
  () => {
    const next = typeof route.query.keyword === 'string' ? route.query.keyword : '';
    if (next === keyword.value) return;
    keyword.value = next;
    appliedKeyword.value = next;
    void crud.search();
  }
);

watch(
  () => route.query.days,
  (raw) => {
    const next = parseDays(raw);
    if (next !== days.value) {
      days.value = next;
      daily.value = [];
      void crud.search();
    }
  }
);
</script>

<style scoped>
.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.page-card-head__meta {
  min-width: 0;
}
.page-card-head__title {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}
.page-card-head__actions {
  display: flex;
  gap: var(--space-2);
}
.title {
  font-weight: 600;
  font-size: var(--admin-font-size-title);
}
.hint {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
}
.header-hint {
  display: block;
  margin-top: var(--space-1);
  font-size: var(--admin-font-size-sm);
  color: var(--layout-muted);
}
.trend-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin-top: var(--space-4);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--layout-border);
  border-radius: 12px;
  background: var(--layout-card);
}
.trend-title {
  font-weight: 600;
  margin-right: var(--space-2);
}
.kpi-row {
  margin-bottom: var(--space-1);
}
.kpi-tile {
  background: var(--el-fill-color-light);
  border: 1px solid var(--layout-border);
  border-radius: 10px;
  padding: var(--space-3) 14px;
  margin-bottom: var(--space-2);
  height: 100%;
  box-sizing: border-box;
  position: relative;
  overflow: hidden;
  text-align: center;
}
.kpi-tile::before {
  content: '';
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 3px;
}
.kpi-tile.accent-revenue::before {
  background: var(--kpi-accent-revenue);
}
.kpi-tile.accent-cost::before {
  background: var(--kpi-accent-cost);
}
.kpi-tile.accent-profit::before {
  background: var(--kpi-accent-profit);
}
.kpi-tile.accent-rate::before {
  background: var(--kpi-accent-rate);
}
.kpi-tile.accent-orders::before {
  background: var(--kpi-accent-orders);
}
.kpi-tile.accent-aov::before {
  background: var(--kpi-accent-aov);
}
.kpi-tile.accent-warn::before {
  background: var(--color-warning);
}
.kpi-tile.is-clickable {
  cursor: pointer;
  transition:
    border-color 0.15s ease,
    box-shadow 0.15s ease;
}
.kpi-tile.is-clickable:hover,
.kpi-tile.is-clickable:focus-visible {
  border-color: color-mix(in srgb, var(--app-primary) 40%, var(--layout-border));
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--app-primary) 16%, transparent);
  outline: none;
}
.kpi-label {
  font-size: var(--admin-font-size-hint);
  color: var(--layout-muted);
}
.kpi-value {
  font-size: var(--admin-font-size-display-lg);
  font-weight: 700;
  margin-top: var(--space-1);
  color: var(--layout-text);
}
.kpi-hint {
  font-size: var(--admin-font-size-sm);
  color: var(--layout-muted);
  margin-top: 6px;
}
.warn {
  color: var(--color-danger);
}
.sku-panel {
  margin-top: var(--space-4);
}
.snapshot-grid {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--space-2);
  align-content: start;
}
.snapshot-tile {
  margin-bottom: 0;
  height: auto;
}
</style>
