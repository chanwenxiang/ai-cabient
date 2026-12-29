<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >设备经营报表<HelpTip
                content="按设备汇总累计 / 今日订单、营收与会话；设备台账口径含未投放/已退役柜，运营工作台同名 KPI 只算投放柜。口径：本页累计/今日营收与近 N 日营收趋势为毛额趋势口径（按订单应收/实付汇总，不滤状态、不减退款），用于趋势展示；财务毛利页/商户账单为净额对账口径（可计状态，实付/应收−退款），两者差异是设计口径。"
                aria-label="设备经营报表口径"
            /></span>
          </div>
        </div>
      </div>
    </template>

    <div class="kpi-grid">
      <button
        type="button"
        v-for="tile in kpiTiles"
        :key="tile.label"
        class="kpi-tile"
        :class="[tile.accent, { 'is-clickable': !!tile.action }]"
        :aria-label="`${tile.label} ${tile.value}${tile.hint ? ` ${tile.hint}` : ''}`"
        @click="tile.action?.()"
      >
        <div class="kpi-label">{{ tile.label }}</div>
        <div class="kpi-value">{{ tile.value }}</div>
        <div v-if="tile.hint" class="kpi-hint">{{ tile.hint }}</div>
      </button>
    </div>

    <!-- CB-018①：柜机×日营收趋势（口径与累计/今日营收一致；选中柜机=该柜机序列，否则全站合计） -->
    <div class="trend-card">
      <div class="trend-head">
        <span class="trend-title">
          {{ deviceId ? '该柜机' : '全部柜机' }}近 {{ dailyRevenueDays }} 日营收（毛额趋势）
        </span>
        <el-select v-model="dailyRevenueDays" style="width: 110px" @change="fetchDailyRevenue">
          <el-option :value="7" label="近 7 日" />
          <el-option :value="30" label="近 30 日" />
          <el-option :value="90" label="近 90 日" />
        </el-select>
      </div>
      <EChart
        :option="dailyRevenueOption"
        :loading="dailyRevenueLoading"
        :error="dailyRevenueFailed || dailyRevenueInvalid ? '营收趋势加载失败' : ''"
        empty-text="暂无营收数据"
        :height="280"
        @retry="fetchDailyRevenue"
      />
      <div class="trend-coverage">{{ dailyRevenueCoverage }}</div>
    </div>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="柜机" class="filter-item-grow">
        <el-select v-model="deviceId" clearable filterable placeholder="全部柜机" @change="search">
          <el-option
            v-for="d in deviceOptions"
            :key="d.deviceId"
            :label="`${d.deviceName || d.deviceId}（${d.deviceId}）`"
            :value="d.deviceId"
          />
        </el-select>
        <span v-if="deviceOptionsFailed" class="filter-hint">柜机下拉加载失败，可用关键词筛选</span>
        <span v-else-if="deviceOptions.length >= 500" class="filter-hint"
          >下拉仅前 500 台，其余用关键词筛选</span
        >
      </el-form-item>
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="设备编号 / 名称"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="状态" class="filter-item-sm">
        <el-select v-model="onlineFilter" clearable placeholder="全部" @change="search">
          <el-option
            v-for="item in dictOptions('online_status').filter((o) => o.value !== 'UNKNOWN')"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="deviceId"
          selectable
          :actions="canAccessPath('/devices') ? rowActions : undefined"
          :action-width="96"
          empty-text="暂无设备报表数据"
          sort-field-label="设备编号"
          :csv="csvOptions"
          @action="onAction"
        >
          <el-table-column prop="deviceId" label="设备编号" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-id">{{ row.deviceId }}</span>
            </template>
          </el-table-column>
          <el-table-column label="设备" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <button
                v-if="canAccessPath('/devices')"
                type="button"
                class="link-cell"
                @click="goDevice(row.deviceId)"
              >
                {{ row.deviceName || '无' }}
              </button>
              <span v-else>{{ row.deviceName || '无' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="row.onlineStatus === 'ONLINE' ? 'success' : 'info'" size="small">
                {{ dictLabel('online_status', row.onlineStatus) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="近7日在线率"
            width="112"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <!-- CB-018 ②：device_daily_online_rate 近 7 日均值；无快照数据显示 — -->
            <template #default="{ row }">{{ onlineRate7dText(row) }}</template>
          </el-table-column>
          <el-table-column
            label="商户"
            min-width="120"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">{{ row.merchantName || '—' }}</template>
          </el-table-column>
          <el-table-column
            label="线路"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.routeCode || '—' }}</template>
          </el-table-column>
          <el-table-column label="地址" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="row.address || ''">{{ row.address || '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="停售"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag v-if="row.salesLocked" type="danger" size="small" effect="plain">停售</el-tag>
              <span v-else class="muted">否</span>
            </template>
          </el-table-column>
          <el-table-column
            label="温度"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span v-if="row.currentTempC != null">{{ row.currentTempC }}°C</span>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column
            label="固件"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.firmwareVersion || '—' }}</template>
          </el-table-column>
          <el-table-column
            prop="orderTotal"
            label="累计订单（全部状态）"
            min-width="96"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            label="累计营收（毛额）"
            min-width="108"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ yuanText(row.revenueTotalCents) }}</template>
          </el-table-column>
          <el-table-column
            label="累计客单"
            min-width="96"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{
              avgOrderText(row.avgOrderValueTotalCents, row.orderTotal)
            }}</template>
          </el-table-column>
          <el-table-column
            prop="orderToday"
            label="今日订单（全部状态）"
            min-width="96"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            label="今日营收（毛额）"
            min-width="108"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ yuanText(row.revenueTodayCents) }}</template>
          </el-table-column>
          <el-table-column
            label="今日客单"
            min-width="96"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{
              avgOrderText(row.avgOrderValueTodayCents, row.orderToday)
            }}</template>
          </el-table-column>
          <el-table-column
            prop="sessionTotal"
            label="累计会话"
            min-width="96"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            prop="sessionActive"
            label="进行中"
            min-width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
        </CrudTable>
      </div>
    </div>
  </el-card>
</template>

<script setup lang="ts">
import { yuanText, centsToYuanNumber, salesLockReasonText } from '@/utils/display';
import { finiteOrNull, sampleRateText, sumKnown, trendCoverageText } from '@/utils/report-metrics';
import { computed, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { View } from '@element-plus/icons-vue';
import { dictLabel, dictOptions } from '@aicabinet/shared-dict';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import EChart from '@/components/EChart.vue';
import { seriesOption, type EChartsOption } from '@/utils/echarts';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable, type CrudPageParams } from '@/composables/useCrudTable';
import { useNavAccess } from '@/composables/useNavAccess';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';

interface DeviceReportRow {
  deviceId: string;
  deviceName?: string;
  onlineStatus?: string;
  orderTotal: number;
  revenueTotalCents: number;
  orderToday: number;
  revenueTodayCents: number;
  sessionTotal: number;
  sessionActive: number;
  merchantId?: string;
  merchantName?: string;
  routeCode?: string;
  address?: string;
  salesLocked?: boolean;
  salesLockReason?: string;
  currentTempC?: number | null;
  firmwareVersion?: string | null;
  avgOrderValueTodayCents?: number;
  avgOrderValueTotalCents?: number;
  onlineRate7d?: number | null;
}

const route = useRoute();
const { router, canAccessPath, goPath } = useNavAccess();
const offlineTotal = ref<number | null>(null);
const offlineFailed = ref(false);
const keyword = ref('');
const deviceId = ref('');
const onlineFilter = ref('');

const deviceOptions = ref<{ deviceId: string; deviceName?: string }[]>([]);
const deviceOptionsFailed = ref(false);

// 首屏先把路由 query 同步进筛选状态，再交给 useCrudTable 挂载后自动加载（原 onMounted 前置逻辑）
applyRouteQuery();

/** 拉取一页设备报表；查询拼装保持原样（page 已是 0 起） */
async function fetchPage(params: CrudPageParams) {
  const q = new URLSearchParams({
    page: String(params.page),
    size: String(params.size)
  });
  if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
  if (onlineFilter.value) q.set('online', onlineFilter.value);
  if (deviceId.value) q.set('deviceId', deviceId.value);
  if (params.sortDir) q.set('sortDir', params.sortDir);
  return api.request<{ items: DeviceReportRow[]; total: number }>(
    AdminEndpoints.reportsDevicesList(q),
    'GET'
  );
}

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 / 刷新 全部内建
const crud = useCrudTable<DeviceReportRow>({
  rowKey: (r) => r.deviceId,
  fetchPage,
  // 服务端全量排序：本地排序只排当前页，跨页升降序是假的
  sort: { prop: 'deviceId', mode: 'server' },
  errorMessage: '加载失败'
});

// 本页合计：任一行字段缺失 ⇒ 合计未统计，不以 0 顶替把合计报低
const sum = computed(() => ({
  orderTotal: sumKnown(crud.items.map((r) => r.orderTotal)),
  revenueTotal: sumKnown(crud.items.map((r) => r.revenueTotalCents)),
  revenueToday: sumKnown(crud.items.map((r) => r.revenueTodayCents))
}));

const pagePartial = computed(() => crud.total > crud.items.length);

// CB-018①：柜机×日营收序列。毛额趋势口径，与报表累计/今日营收一致（后端 SUM(total_amount_cents)，
// 不减退款）；净额对账口径见财务毛利页（MA-658 声明差异是设计，已在页头 HelpTip 标注）。
// deviceId 深链=单台设备序列，否则全站合计（前端按日求和）。
interface DailyRevenueRow {
  deviceId: string;
  date: string;
  revenueCents: number;
  orderCount: number;
}
const dailyRevenueRows = ref<DailyRevenueRow[]>([]);
const dailyRevenueDays = ref<7 | 30 | 90>(7);
const dailyRevenueLoading = ref(false);
const dailyRevenueFailed = ref(false);
let dailyRevenueSeq = 0;

async function fetchDailyRevenue() {
  const seq = ++dailyRevenueSeq;
  dailyRevenueLoading.value = true;
  try {
    const rows = await api.request<DailyRevenueRow[]>(
      AdminEndpoints.reportsDevicesDailyRevenue(
        deviceId.value || undefined,
        dailyRevenueDays.value
      ),
      'GET'
    );
    if (seq !== dailyRevenueSeq) return;
    dailyRevenueRows.value = rows || [];
    dailyRevenueFailed.value = false;
  } catch {
    if (seq !== dailyRevenueSeq) return;
    // 失败 ≠ 暂无营收：保留错误态，不落假空
    dailyRevenueRows.value = [];
    dailyRevenueFailed.value = true;
  } finally {
    if (seq === dailyRevenueSeq) dailyRevenueLoading.value = false;
  }
}

const dailyRevenueInvalid = computed(() =>
  dailyRevenueRows.value.some((r) => !r.date || finiteOrNull(r.revenueCents) == null)
);

const dailyRevenueCoverage = computed(() => {
  if (dailyRevenueFailed.value || dailyRevenueInvalid.value) return '趋势数据加载失败，未统计';
  const base = trendCoverageText(
    dailyRevenueRows.value.map((r) => r.date),
    dailyRevenueDays.value
  );
  return dailyRevenueRows.value.length ? `${base}（图中缺日按 0 补齐）` : base;
});

const dailyRevenueOption = computed<EChartsOption | null>(() => {
  const rows = dailyRevenueRows.value;
  if (!rows.length || dailyRevenueInvalid.value) return null;
  const byDate = new Map<string, number>();
  for (const r of rows) {
    const v = finiteOrNull(r.revenueCents);
    if (v == null) continue;
    const date = String(r.date).slice(0, 10);
    byDate.set(date, (byDate.get(date) || 0) + v);
  }
  // 按 Asia/Shanghai 自然日补齐窗口：缺日是真 0（后端无截断），不补则相邻柱把
  // 相隔数日的营收画成连续趋势；窗口外行（脏数据）不进图。
  const todayShanghai = new Intl.DateTimeFormat('en-CA', {
    timeZone: 'Asia/Shanghai',
    year: 'numeric',
    month: '2-digit',
    day: '2-digit'
  }).format(new Date());
  const labels: string[] = [];
  const end = new Date(`${todayShanghai}T00:00:00Z`);
  for (let i = dailyRevenueDays.value - 1; i >= 0; i -= 1) {
    const d = new Date(end.getTime() - i * 86400000);
    labels.push(d.toISOString().slice(0, 10));
  }
  return seriesOption({
    labels,
    series: [
      {
        name: deviceId.value ? '该柜机营收' : '全站营收',
        values: labels.map((d) => centsToYuanNumber(byDate.get(d) || 0)),
        color: '#2dd4bf'
      }
    ],
    kind: 'bar',
    formatY: (v) => `¥${Math.round(v)}`,
    formatValue: (v) => `¥${v.toFixed(2)}`
  });
});

watch(deviceId, fetchDailyRevenue);

/** CB-018 ②：在线率 0-1 → 百分比文本；无快照数据（新设备/任务未跑）显示 —，越界显数据异常 */
function onlineRate7dText(row: DeviceReportRow) {
  if (row.onlineRate7d == null) return '—';
  return sampleRateText(row.onlineRate7d, 1);
}

function deviceReportDeviceCountHint(ready: boolean) {
  if (!ready) return UI_COPY.loading;
  if (onlineFilter.value || keyword.value.trim() || deviceId.value)
    return `已筛选 · 共 ${crud.total} 台`;
  return undefined;
}

function deviceReportOfflineHint(ready: boolean) {
  if (!ready) return UI_COPY.loading;
  // 离线数是独立请求：失败/未回 ⇒ 未统计，绝不报「全部在线」
  if (offlineFailed.value) return '离线数加载失败';
  if (offlineTotal.value == null) return UI_COPY.loading;
  // MA-008：本页 KPI 跟随设备台账＝全量（含未投放/已退役柜）；运营工作台同名 KPI 只算投放柜。
  if (offlineTotal.value) return '点击筛选离线';
  return '全部在线';
}

/** 客单：订单为 0/缺失时客单不存在，显未统计而非 ¥0.00。 */
function avgOrderText(avgCents?: number | null, orders?: number | null) {
  const o = finiteOrNull(orders);
  if (o == null || o <= 0) return '未统计';
  return yuanText(avgCents);
}

function deviceReportClearOnlineFilter() {
  if (!onlineFilter.value) return;
  onlineFilter.value = '';
  search();
}

function deviceReportToggleOfflineFilter() {
  onlineFilter.value = onlineFilter.value === 'OFFLINE' ? '' : 'OFFLINE';
  search();
}

const kpiTiles = computed(() => {
  // 🔴 useCrudTable 失败也置 hydrated ⇒ 原来首查失败时 KPI 显示 0 / ¥0.00，与「真实为 0」不可区分
  const ready = crud.hydrated && !crud.loadFailed;
  const fallback = crud.loadFailed ? '加载失败' : '…';
  const pageHint = pagePartial.value ? '本页合计' : undefined;
  const deviceCountHint = deviceReportDeviceCountHint(ready);
  const offlineHint = deviceReportOfflineHint(ready);
  return [
    {
      label: '设备数',
      value: ready ? String(crud.total) : fallback,
      accent: 'accent-teal',
      hint: deviceCountHint,
      action: ready ? deviceReportClearOnlineFilter : undefined
    },
    {
      label: '离线设备',
      value: !ready ? fallback : offlineTotal.value == null ? '未统计' : String(offlineTotal.value),
      accent: 'accent-amber',
      hint: offlineHint,
      action: ready ? deviceReportToggleOfflineFilter : undefined
    },
    {
      label: '累计营收（毛额）',
      value: ready ? yuanText(sum.value.revenueTotal) : fallback,
      accent: 'accent-violet',
      hint: ready
        ? pageHint || `订单 ${sum.value.orderTotal == null ? '未统计' : sum.value.orderTotal}`
        : fallback
    },
    {
      label: '今日营收（毛额）',
      value: ready ? yuanText(sum.value.revenueToday) : fallback,
      accent: 'accent-blue',
      hint: ready ? pageHint : fallback
    }
  ];
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '设备经营报表',
  exportPerm: 'ops:report:export',
  headers: [
    '设备编号',
    '设备名称',
    '状态',
    '商户',
    '线路',
    '地址',
    '停售',
    '停售原因',
    '温度',
    '固件',
    '累计订单',
    '累计营收（毛额，元）',
    '累计客单（元）',
    '今日订单',
    '今日营收（毛额，元）',
    '今日客单（元）',
    '近7日在线率%',
    '累计会话',
    '进行中'
  ],
  // 选中优先由 CrudTable 内部处理（勾选了就只导选中行）
  toRows: (rows) =>
    rows.map((row) => [
      row.deviceId,
      row.deviceName || '',
      dictLabel('online_status', row.onlineStatus),
      row.merchantName || '',
      row.routeCode || '',
      row.address || '',
      row.salesLocked ? '是' : '否',
      row.salesLocked ? salesLockReasonText(row.salesLockReason) : '',
      row.currentTempC == null ? '' : `${row.currentTempC}°C`,
      row.firmwareVersion || '',
      row.orderTotal,
      `${yuanText(row.revenueTotalCents)}`,
      avgOrderText(row.avgOrderValueTotalCents, row.orderTotal),
      row.orderToday,
      `${yuanText(row.revenueTodayCents)}`,
      avgOrderText(row.avgOrderValueTodayCents, row.orderToday),
      // 与表头同序：在线率在会话数之前（旧版三列错位，在线率落进「进行中」列）
      row.onlineRate7d == null || sampleRateText(row.onlineRate7d, 1) === '数据异常'
        ? ''
        : (row.onlineRate7d * 100).toFixed(1),
      row.sessionTotal,
      row.sessionActive
    ])
};

function rowActions(_row: DeviceReportRow): CrudRowAction[] {
  return [{ key: 'detail', label: '详情', icon: View, type: 'primary' }];
}

function onAction({ key, row }: { key: string; row: DeviceReportRow }) {
  if (key === 'detail') goDevice(row.deviceId);
}

async function loadDeviceOptions() {
  try {
    deviceOptions.value =
      (await api.request<{ deviceId: string; deviceName?: string }[]>(
        AdminEndpoints.devicesRef,
        'GET'
      )) || [];
    deviceOptionsFailed.value = false;
  } catch {
    // 下拉拉不到（无 ref 权限/网络）要明示，不能装成「没有柜机可选」
    deviceOptions.value = [];
    deviceOptionsFailed.value = true;
  }
}

let offlineSeq = 0;

async function loadOfflineTotal() {
  const seq = ++offlineSeq;
  try {
    // 离线数跟随关键词/柜机筛选（不带 online 本身），否则与已筛选的设备数对不上
    const q = new URLSearchParams({ online: 'OFFLINE', page: '0', size: '1' });
    if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
    if (deviceId.value) q.set('deviceId', deviceId.value);
    const data = await api.request<{ total?: number }>(AdminEndpoints.reportsDevicesList(q), 'GET');
    if (seq !== offlineSeq) return;
    offlineTotal.value = finiteOrNull(data.total);
    offlineFailed.value = offlineTotal.value == null;
  } catch {
    if (seq !== offlineSeq) return;
    offlineTotal.value = null;
    offlineFailed.value = true;
  }
}

function goDevice(deviceId: string) {
  goPath(`/devices/${encodeURIComponent(deviceId)}`);
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (keyword.value.trim()) query.keyword = keyword.value.trim();
  if (onlineFilter.value) query.online = onlineFilter.value;
  // 深链 deviceId 必须回写路由，否则一次查询就把深链丢掉、刷新后筛选消失
  if (deviceId.value) query.deviceId = deviceId.value;
  router.replace({ query });
}

function search() {
  syncRouteQuery();
  void crud.search();
  void loadOfflineTotal();
}

function reset() {
  keyword.value = '';
  deviceId.value = '';
  onlineFilter.value = '';
  syncRouteQuery();
  void crud.search();
  void loadOfflineTotal();
}

function applyRouteQuery() {
  // 参数被移除（后退/外部跳转无参）也要清筛选，否则旧筛选冒充当前路由状态
  const nextOnline = typeof route.query.online === 'string' ? route.query.online : '';
  const nextKeyword = typeof route.query.keyword === 'string' ? route.query.keyword : '';
  // 深链 /reports?deviceId=xxx（设备地图等入口）：同步进柜机选择器，
  // 标题切「该柜机」+ 趋势序列/列表筛选随 watch(deviceId) 与 fetchPage 生效
  const nextDeviceId = typeof route.query.deviceId === 'string' ? route.query.deviceId : '';
  const changed =
    nextOnline !== onlineFilter.value ||
    nextKeyword !== keyword.value ||
    nextDeviceId !== deviceId.value;
  onlineFilter.value = nextOnline;
  keyword.value = nextKeyword;
  deviceId.value = nextDeviceId;
  return changed;
}

// 列表首查由 useCrudTable 挂载时自动触发；这里只补充 KPI 离线数与柜机下拉选项
onMounted(() => {
  void loadDeviceOptions();
  void loadOfflineTotal();
  void fetchDailyRevenue();
});
let firstActivation = true;
onActivated(() => {
  const changed = applyRouteQuery();
  if (changed) {
    void crud.search();
    void loadOfflineTotal();
  }
  // keep-alive 回页：离线数/趋势不刷新会把旧值冒充当前（首激活与 onMounted 重叠，跳过）
  if (firstActivation) {
    firstActivation = false;
    return;
  }
  if (!changed) {
    void loadOfflineTotal();
    void fetchDailyRevenue();
  }
});
watch(
  () => [route.query.online, route.query.keyword, route.query.deviceId] as const,
  () => {
    if (applyRouteQuery()) {
      void crud.search();
      void loadOfflineTotal();
    }
  }
);
</script>

<style scoped>
.filter-hint {
  margin-left: var(--space-2);
  font-size: var(--admin-font-size-sm);
  color: var(--layout-muted);
}
.trend-card {
  margin-bottom: 14px;
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 8px;
  padding: var(--space-3) 14px;
}

.trend-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-3);
  margin-bottom: var(--space-2);
}

.trend-coverage {
  margin-top: var(--space-2);
  font-size: var(--admin-font-size-sm);
  color: var(--layout-muted);
}
.trend-title {
  font-weight: 600;
  font-size: 14px;
}

.report-page :deep(.el-card__body) {
  min-width: 0;
}

.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-3);
  flex-wrap: wrap;
}

.page-card-head__meta {
  min-width: 0;
  flex: 1 1 240px;
}

.page-card-head__title {
  display: flex;
  flex-wrap: wrap;
  align-items: baseline;
  gap: var(--space-2);
}

.title {
  font-weight: 600;
  font-size: var(--admin-font-size-title);
}

.hint {
  color: var(--layout-muted);
  font-size: var(--admin-font-size-sm);
  font-weight: 400;
}

.kpi-grid {
  display: grid;
  gap: var(--space-3);
  grid-template-columns: repeat(2, minmax(0, 1fr));
  margin-bottom: var(--space-3);
}

@media (min-width: 900px) {
  .kpi-grid {
    grid-template-columns: repeat(4, minmax(0, 1fr));
  }
}

.kpi-tile {
  /* 覆盖全局 button{inline-flex}，否则标签/数值/提示挤成一行 */
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 2px;
  min-width: 0;
  width: 100%;
  border-radius: 10px;
  padding: var(--space-3) 14px;
  border: 1px solid var(--layout-border);
  background: var(--el-fill-color-light);
  position: relative;
  overflow: hidden;
  text-align: center;
  color: inherit;
  font: inherit;
  appearance: none;
  cursor: default;
}
.kpi-tile.is-clickable {
  cursor: pointer;
  transition: border-color 0.15s ease;
}
.kpi-tile.is-clickable:hover,
.kpi-tile.is-clickable:focus-visible {
  border-color: color-mix(in srgb, var(--app-primary, #0f766e) 40%, var(--layout-border));
  outline: none;
}

.kpi-tile::before {
  content: '';
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 3px;
}

.kpi-tile.accent-teal::before {
  background: #2dd4bf;
}
.kpi-tile.accent-blue::before {
  background: #60a5fa;
}
.kpi-tile.accent-violet::before {
  background: #a78bfa;
}
.kpi-tile.accent-amber::before {
  background: #fbbf24;
}

.kpi-label {
  font-size: var(--admin-font-size-hint);
  color: var(--layout-muted);
  line-height: 1.3;
}

.kpi-value {
  font-size: var(--admin-font-size-display-lg);
  font-weight: 700;
  margin-top: 0;
  line-height: 1.2;
  word-break: break-word;
  color: var(--layout-text);
  font-variant-numeric: tabular-nums;
}
.kpi-hint {
  margin-top: 2px;
  font-size: var(--admin-font-size-sm);
  line-height: 1.3;
  color: var(--layout-muted);
}
.link-cell {
  appearance: none;
  border: 0;
  padding: 0;
  margin: 0;
  background: transparent;
  color: var(--el-color-primary);
  cursor: pointer;
  font: inherit;
  font-weight: 650;
}
.link-cell:hover {
  text-decoration: underline;
}

@media (max-width: 640px) {
  .hint {
    width: 100%;
  }
}
</style>
