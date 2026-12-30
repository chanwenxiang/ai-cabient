<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >销售报表<HelpTip
                content="支持商品 / 货柜 / 商户 / 渠道 / 毛利维度；含退款与净营收，可按柜机筛选。口径：营收=订单实付/应收（优惠后），退款=实际退款，净营收=营收−退款；成本与毛利只计可计状态（PAID/COMPLETED/PARTIAL_REFUNDED），毛利=净营收−成本，与财务毛利页净额对账口径同源。"
                aria-label="销售报表范围与口径"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <!-- 后端有整单导出端点：页头导出按钮保留页面内实现（选中行走页内 CSV，无选中走后端导出）。
               门禁对齐后端实际：GET /sales-reports/export 只有单码 ops:sales-report:list
               （OpsGapFeaturesController，service 层 OR analytics/finance 亦不含导出码），
               不是 report:export 双码 AND——挂 .all 会把后端放行的合法用户挡在门外；
               页码同为 sales-report:list，挂单码是防跨页复用/守卫失效时裸露。 -->
          <el-button v-hasPermi="['ops:sales-report:list']" @click="onExport">{{
            crud.exportButtonLabel
          }}</el-button>
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="维度">
        <el-radio-group v-model="dim" @change="search">
          <el-radio-button value="PRODUCT">商品</el-radio-button>
          <el-radio-button value="CABINET">货柜</el-radio-button>
          <el-radio-button value="MERCHANT">商户</el-radio-button>
          <el-radio-button value="CHANNEL">渠道</el-radio-button>
          <el-radio-button value="MARGIN">毛利</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="柜机" class="filter-item-grow">
        <el-select v-model="deviceId" clearable filterable placeholder="全部柜机" @change="search">
          <el-option
            v-for="d in deviceOptions"
            :key="d.deviceId"
            :label="`${d.deviceName || d.deviceId}（${d.deviceId}）`"
            :value="d.deviceId"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="编码 / 名称（商品、货柜、商户、渠道）"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="快捷">
        <el-radio-group v-model="rangePreset" size="small" @change="onPresetChange">
          <el-radio-button value="today">今日</el-radio-button>
          <el-radio-button value="7d">近7天</el-radio-button>
          <el-radio-button value="30d">近30天</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="区间">
        <el-date-picker
          v-model="range"
          type="daterange"
          value-format="YYYY-MM-DD"
          @change="onRangePicked"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <div v-if="kpiReady" class="kpi-hint">
      {{ basisLabel(reportMeta.basis, '净额对账口径') }} · 数据时点
      {{
        reportMeta.asOf ? formatDateTimeMinute(reportMeta.asOf) : '未标注（后端未下发 asOf）'
      }}（运营销售汇总导出为实付口径，差额先按口径解释）
    </div>
    <div class="kpi-grid">
      <div
        v-for="tile in kpiTiles"
        :key="tile.label"
        class="kpi-tile"
        :class="tile.accent"
        :aria-label="`${tile.label} ${tile.value}`"
      >
        <div class="kpi-label">{{ tile.label }}</div>
        <div class="kpi-value">{{ kpiReady ? tile.value : kpiFallback }}</div>
        <div v-if="tile.hint" class="kpi-hint">{{ tile.hint }}</div>
      </div>
    </div>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <!-- 排序为三列服务端表头排序（营收/退款/毛利），壳内单字段排序无法表达，
             故 @sort-change / :default-sort 经 $attrs 透传给内建 el-table，保留页面级实现 -->
        <CrudTable
          :table="crud"
          selectable
          :empty-text="
            keyword.trim()
              ? `未找到与「${keyword.trim()}」匹配的报表行，可清空关键词看全部`
              : '暂无数据'
          "
          :default-sort="tableDefaultSort"
          @sort-change="onSortChange"
        >
          <el-table-column
            prop="dimKey"
            label="编码"
            min-width="140"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              <button
                v-if="canNavigateRow(row)"
                type="button"
                class="dim-link"
                @click.stop="navigateRow(row)"
              >
                {{ row.dimKey || '—' }}
              </button>
              <span v-else>{{ row.dimKey || '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            prop="dimLabel"
            label="名称"
            min-width="160"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              <button
                v-if="canNavigateRow(row)"
                type="button"
                class="dim-link"
                @click.stop="navigateRow(row)"
              >
                {{ row.dimLabel || '—' }}
              </button>
              <span v-else>{{ row.dimLabel || '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            prop="orderCount"
            label="订单数"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            prop="qty"
            label="销量"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            prop="revenueCents"
            label="营收（退款前）"
            width="110"
            align="center"
            sortable="custom"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ yuanText(row.revenueCents) }}</template>
          </el-table-column>
          <el-table-column
            prop="refundedCents"
            label="退款"
            width="110"
            align="center"
            sortable="custom"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">
              <span :class="{ 'is-refund': Number(row.refundedCents || 0) > 0 }">{{
                yuanText(row.refundedCents)
              }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="退款单"
            width="80"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ reportCountText(row.refundOrderCount) }}</template>
          </el-table-column>
          <el-table-column
            label="退款率"
            width="88"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ refundRateText(row) }}</template>
          </el-table-column>
          <el-table-column
            label="净营收"
            width="110"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ yuanText(netRevenue(row)) }}</template>
          </el-table-column>
          <el-table-column
            label="成本"
            width="110"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ yuanText(row.cogsCents) }}</template>
          </el-table-column>
          <el-table-column
            prop="marginCents"
            label="毛利"
            width="110"
            align="center"
            sortable="custom"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ yuanText(row.marginCents) }}</template>
          </el-table-column>
          <el-table-column
            label="毛利率"
            width="90"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">
              {{ reportRateText(row.marginCents, netRevenue(row)) }}
            </template>
          </el-table-column>
          <el-table-column
            label="客单价（营收/订单）"
            width="100"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">
              {{ yuanText(avgCents(row.revenueCents, row.orderCount)) }}
            </template>
          </el-table-column>
          <el-table-column
            label="件均价（营收/销量）"
            width="100"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">
              {{ yuanText(avgCents(row.revenueCents, row.qty)) }}
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>
  </el-card>
</template>

<script setup lang="ts">
import { yuanText, centsToYuanFixed } from '@/utils/display';
import {
  avgCents,
  basisLabel,
  finiteOrNull,
  netRevenueCents,
  reportCountText,
  reportRateText
} from '@/utils/report-metrics';
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { ElMessage } from 'element-plus';
import type { TableColumnCtx } from 'element-plus';
import { api, downloadAuthFile } from '@/api/client';
import { notifyExportResult } from '@/utils/export-result';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable, type CrudPageParams } from '@/composables/useCrudTable';
import { useDeviceOptions } from '@/composables/useDeviceOptions';
import { useListCsv } from '@/composables/useListCsv';
import { useNavAccess } from '@/composables/useNavAccess';
import { csvFileName } from '@/utils/csv';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';

interface SalesRow {
  dimKey?: string;
  dimLabel?: string;
  orderCount?: number;
  qty?: number;
  revenueCents?: number;
  cogsCents?: number;
  marginCents?: number;
  refundedCents?: number;
  refundOrderCount?: number;
  netRevenueCents?: number;
}

interface SalesSummary {
  rowCount?: number;
  orderCount?: number;
  qty?: number;
  revenueCents?: number;
  refundedCents?: number;
  refundOrderCount?: number;
  netRevenueCents?: number;
  cogsCents?: number;
  marginCents?: number;
}

type RangePreset = 'today' | '7d' | '30d' | 'custom';
type SortProp = 'revenueCents' | 'refundedCents' | 'marginCents' | '';

const { deviceOptions, loadDeviceOptions } = useDeviceOptions();
const { router, canAccessPath, goPath } = useNavAccess();
const route = useRoute();

const DIM_VALUES = ['PRODUCT', 'CABINET', 'MERCHANT', 'CHANNEL', 'MARGIN'];
const dim = ref(
  DIM_VALUES.includes(String(route.query.dim || '').toUpperCase())
    ? String(route.query.dim).toUpperCase()
    : 'PRODUCT'
);
const deviceId = ref(typeof route.query.deviceId === 'string' ? route.query.deviceId : '');
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
const rangePreset = ref<RangePreset>('7d');
const summary = ref<SalesSummary | null>(null);
const reportMeta = ref<{ basis?: string; asOf?: string }>({});
// 服务端多列排序（营收/退款/毛利三列表头点击）：useCrudTable 单字段排序无法表达，保留页面级实现
const sortBy = ref<SortProp>('');
const sortDir = ref<'asc' | 'desc' | ''>('');

function todayStr() {
  const d = new Date();
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

function shiftDateStr(days: number) {
  const d = new Date();
  d.setDate(d.getDate() + days);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

function rangeForPreset(preset: RangePreset): [string, string] {
  const today = todayStr();
  if (preset === '7d') return [shiftDateStr(-6), today];
  if (preset === '30d') return [shiftDateStr(-29), today];
  return [today, today];
}

// 默认近 7 天：今日无单时默认「今日」整页空态，易被当成坏了（与设备报表累计营收矛盾）
const range = ref<[string, string] | null>(rangeForPreset('7d'));

function queryParams(params?: CrudPageParams) {
  const q = new URLSearchParams({ dim: dim.value });
  if (range.value?.[0]) q.set('fromDate', range.value[0]);
  if (range.value?.[1]) q.set('toDate', range.value[1]);
  if (deviceId.value) q.set('deviceId', deviceId.value);
  if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
  if (sortBy.value) {
    q.set('sortBy', sortBy.value);
    if (sortDir.value) q.set('sortDir', sortDir.value);
  }
  if (params) {
    q.set('page', String(params.page)); // 0 起（useCrudTable 已换算）
    q.set('size', String(params.size));
  }
  return q;
}

// KPI 汇总与列表同接口返回，在 fetchPage 内就地捕获；仅采纳最新一次请求，防止快速切维后串数据
let fetchSeq = 0;
// 已生效筛选快照：导出/CSV 区间只认它，不读未点查询的输入活值
const appliedQuery = ref('');
const appliedDim = ref(dim.value);
const appliedRange = ref<[string, string] | null>(range.value);

/** 拉取一页销售报表；查询拼装保持原样（page 已是 0 起） */
async function fetchPage(params: CrudPageParams) {
  const seq = ++fetchSeq;
  appliedQuery.value = queryParams().toString();
  appliedDim.value = dim.value;
  appliedRange.value = range.value ? [range.value[0], range.value[1]] : null;
  const data = await api.request<{
    items: SalesRow[];
    total: number;
    summary?: SalesSummary;
    basis?: string;
    asOf?: string;
  }>(AdminEndpoints.salesReportsList(queryParams(params)), 'GET');
  if (seq === fetchSeq) {
    summary.value = data.summary || null;
    reportMeta.value = { basis: data.basis, asOf: data.asOf };
  }
  return data;
}

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 / 刷新 全部内建
const crud = useCrudTable<SalesRow>({
  rowKey: (r) => r.dimKey || r.dimLabel || '',
  fetchPage,
  errorMessage: '加载失败',
  // 首查依赖柜机下拉选项初始化完成（原 onMounted 串行行为），故关闭自动首查、挂载后显式查询
  autoLoad: false
});

const tableDefaultSort = computed(() => {
  if (sortBy.value && sortDir.value) {
    return { prop: sortBy.value, order: sortDir.value === 'asc' ? 'ascending' : 'descending' };
  }
  return undefined;
});

/** 净营收：优先后端字段，否则营收−退款（不钳 0，跨期退款可为负）；字段缺失 ⇒ 未知。 */
function netRevenue(row: SalesRow) {
  return netRevenueCents(row);
}

function refundRateText(row: SalesRow) {
  // 分母（营收）为 0/缺失时退款率不存在，显 — 而非假 0.0%
  return reportRateText(row.refundedCents, row.revenueCents);
}

function canNavigateRow(row: SalesRow) {
  const key = (row.dimKey || '').trim();
  if (!key) return false;
  if (dim.value === 'PRODUCT' || dim.value === 'MARGIN') return canAccessPath('/skus');
  if (dim.value === 'CABINET') return canAccessPath(`/devices/${encodeURIComponent(key)}`);
  if (dim.value === 'MERCHANT') return canAccessPath('/merchants');
  return false;
}

function navigateRow(row: SalesRow) {
  const key = (row.dimKey || '').trim();
  if (!key) return;
  if (dim.value === 'PRODUCT' || dim.value === 'MARGIN') {
    goPath('/skus', { keyword: key });
    return;
  }
  if (dim.value === 'CABINET') {
    goPath(`/devices/${encodeURIComponent(key)}`);
    return;
  }
  if (dim.value === 'MERCHANT') {
    goPath('/merchants', { tab: 'splits', merchantId: key });
  }
}

// 不挂整行点击导航：勾选行做选中导出时点击复选框会冒泡成 row-click 直接跳走，
// 选中导出在可导航维度（商品/货柜/商户）实际不可用；下钻保留编码/名称链接按钮。

function onSortChange(payload: {
  prop: string;
  order: string | null;
  column: TableColumnCtx<SalesRow>;
}) {
  const prop = payload.prop as SortProp;
  if (
    !payload.order ||
    (prop !== 'revenueCents' && prop !== 'refundedCents' && prop !== 'marginCents')
  ) {
    sortBy.value = '';
    sortDir.value = '';
  } else {
    sortBy.value = prop;
    sortDir.value = payload.order === 'ascending' ? 'asc' : 'desc';
  }
  crud.page = 1;
  void crud.load();
}

/** 🔴 失败也置 hydrated ⇒ 原来首查失败时 KPI 显示 0 / ¥0.00（表格却同时显示「加载失败」） */
const kpiReady = computed(() => crud.hydrated && !crud.loadFailed);
const kpiFallback = computed(() => (crud.loadFailed ? '加载失败' : '…'));

const kpiTiles = computed(() => {
  const s = summary.value;
  // summary 缺失/字段缺失 ⇒ 未统计，绝不回落 0（与真实为 0 区分）
  const refunded = finiteOrNull(s?.refundedCents);
  const net = s ? netRevenueCents(s) : null;
  const refundRate = reportRateText(s?.refundedCents, s?.revenueCents);
  const marginRate = reportRateText(s?.marginCents, net);
  const ready = kpiReady.value;
  return [
    {
      label: '订单数',
      value: reportCountText(s?.orderCount),
      hint: ready ? `共 ${reportCountText(s?.rowCount)} 行` : '',
      accent: ''
    },
    {
      label: '营收（退款前）',
      value: yuanText(s?.revenueCents),
      hint: ready ? `销量 ${reportCountText(s?.qty)}` : '',
      accent: ''
    },
    {
      label: '退款',
      value: yuanText(s?.refundedCents),
      hint: ready ? `${reportCountText(s?.refundOrderCount)} 单 · 退款率 ${refundRate}` : '',
      accent: refunded != null && refunded > 0 ? 'warn' : ''
    },
    {
      label: '净营收',
      value: yuanText(net),
      hint: '',
      accent: ''
    },
    {
      label: '毛利',
      value: yuanText(s?.marginCents),
      hint: ready ? `毛利率 ${marginRate}（毛利/净营收）` : '',
      accent: ''
    }
  ];
});

// 页内 CSV（选中优先）保留在页面：页头导出按钮共用，无选中时走后端整单导出
const { onExport: exportSelectedCsv } = useListCsv({
  filePrefix: '销售报表',
  scope: () => ({ total: crud.total, selected: crud.hasSelection }),
  headers: [
    '编码',
    '名称',
    '订单数',
    '销量',
    '营收（退款前）',
    '退款',
    '退款单',
    '退款率%',
    '净营收',
    '成本',
    '毛利',
    '毛利率%',
    '客单价（营收/订单）',
    '件均价（营收/销量）',
    '统计区间',
    '口径',
    '数据时点'
  ],
  toRows: () =>
    crud.pickSelected(crud.displayItems).map((r) => {
      // CSV 同样不假 0：未知字段留空，分母为 0 的比率留空
      const net = netRevenue(r);
      const money = (v?: number | null) => (finiteOrNull(v) == null ? '' : centsToYuanFixed(v));
      const rate = (num?: number | null, den?: number | null) => {
        const t = reportRateText(num, den);
        return t === '—' ? '' : t.replace('%', '');
      };
      const avg = (total?: number | null, n?: number | null) => {
        const v = avgCents(total, n);
        return v == null ? '' : centsToYuanFixed(v);
      };
      return [
        r.dimKey || '',
        r.dimLabel || '',
        finiteOrNull(r.orderCount) ?? '',
        finiteOrNull(r.qty) ?? '',
        money(r.revenueCents),
        money(r.refundedCents),
        finiteOrNull(r.refundOrderCount) ?? '',
        rate(r.refundedCents, r.revenueCents),
        money(net),
        money(r.cogsCents),
        money(r.marginCents),
        rate(r.marginCents, net),
        avg(r.revenueCents, r.orderCount),
        avg(r.revenueCents, r.qty),
        appliedRange.value ? `${appliedRange.value[0]}~${appliedRange.value[1]}` : '',
        basisLabel(reportMeta.value.basis, '净额对账口径'),
        reportMeta.value.asOf || ''
      ];
    })
});

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (dim.value !== 'PRODUCT') query.dim = dim.value;
  if (deviceId.value) query.deviceId = deviceId.value;
  if (keyword.value.trim()) query.keyword = keyword.value.trim();
  void router.replace({ query });
}

function search() {
  syncRouteQuery();
  void crud.search();
}

watch(
  () => [route.query.keyword, route.query.dim, route.query.deviceId] as const,
  () => {
    const nextKeyword = typeof route.query.keyword === 'string' ? route.query.keyword : '';
    const nextDimRaw = String(route.query.dim || '').toUpperCase();
    const nextDim = DIM_VALUES.includes(nextDimRaw) ? nextDimRaw : 'PRODUCT';
    const nextDeviceId = typeof route.query.deviceId === 'string' ? route.query.deviceId : '';
    if (nextKeyword === keyword.value && nextDim === dim.value && nextDeviceId === deviceId.value)
      return;
    keyword.value = nextKeyword;
    dim.value = nextDim;
    deviceId.value = nextDeviceId;
    void crud.search();
  }
);

function onPresetChange(preset: RangePreset | string) {
  const p = (preset || 'today') as RangePreset;
  if (p === 'custom') return;
  rangePreset.value = p;
  range.value = rangeForPreset(p);
  search();
}

function onRangePicked() {
  // 与维度/柜机/快捷预设一致自动查询：原只改 range 不查，页面停留在旧区间数据，
  // 此时点导出却按新区间出文件，页面与导出静默不一致。
  if (!range.value?.[0] || !range.value?.[1]) {
    // 清空区间恢复近 7 天明示窗口，不让后端缺省窗口与页面空白区间对不上
    rangePreset.value = '7d';
    range.value = rangeForPreset('7d');
  } else {
    rangePreset.value = 'custom';
  }
  search();
}

function reset() {
  dim.value = 'PRODUCT';
  deviceId.value = '';
  keyword.value = '';
  syncRouteQuery();
  rangePreset.value = '7d';
  range.value = rangeForPreset('7d');
  sortBy.value = '';
  sortDir.value = '';
  void crud.search();
}

async function onExport() {
  if (crud.selectedKeys.length) {
    exportSelectedCsv();
    return;
  }
  try {
    notifyExportResult(
      await downloadAuthFile(
        AdminEndpoints.salesReportsExport(appliedQuery.value || queryParams()),
        csvFileName(`销售报表-${appliedDim.value}`)
      )
    );
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '导出失败');
  }
}

// 首查依赖柜机下拉选项初始化完成（原串行行为），autoLoad:false 后在挂载时显式首查
onMounted(async () => {
  await loadDeviceOptions();
  await crud.load();
});
</script>

<style scoped>
.is-refund {
  color: var(--el-color-danger);
  font-variant-numeric: tabular-nums;
}
.dim-link {
  appearance: none;
  border: 0;
  background: transparent;
  padding: 0;
  margin: 0;
  color: var(--el-color-primary);
  cursor: pointer;
  font: inherit;
  text-decoration: underline;
  text-underline-offset: 2px;
}
.dim-link:hover {
  opacity: 0.85;
}
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(5, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: var(--space-3);
}
.kpi-tile {
  background: var(--el-fill-color-light);
  border: 1px solid var(--layout-border, #ebeef5);
  border-radius: 10px;
  padding: var(--space-3) 14px;
  text-align: center;
}
.kpi-tile.warn .kpi-value {
  color: var(--el-color-danger);
}
.kpi-label {
  font-size: var(--admin-font-size-hint, 12px);
  color: var(--layout-muted, #64748b);
}
.kpi-value {
  margin-top: var(--space-1);
  font-size: var(--admin-font-size-display-lg);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
  color: var(--layout-text, #1e293b);
}
.kpi-hint {
  margin-top: 2px;
  font-size: var(--admin-font-size-sm);
  color: var(--layout-muted, #64748b);
}
@media (max-width: 1100px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
