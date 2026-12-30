<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >设备可用性<HelpTip
                content="单日口径：当日离线台数=离线区间与该日相交的设备去重（含跨日持续未恢复，当日另并入当前离线台账）；新增离线事件只数该日新建异常，持续离线次日不会重复计数，不能用它判断现在是否离线。设备总数为全部台账（含未投放/已退役，与工作台投放柜数不可直接比）；历史日无快照时重算，设备总数取当前台账。自动锁机实为故障异常数，平均时长为已处置异常的处置时长（未恢复不计，后端未下发样本数）。人工介入率=人工解锁/(自动+人工解锁)。"
                aria-label="设备可用性统计口径"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-date-picker
            v-model="date"
            type="date"
            value-format="YYYY-MM-DD"
            :clearable="false"
            :disabled-date="(d: Date) => d.getTime() > Date.now()"
            @change="load"
          />
          <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
        </div>
      </div>
    </template>

    <el-empty
      v-if="loadFailed"
      :image-size="64"
      description="KPI 加载失败：未取到该日数据（不是「统计为 0」）"
    >
      <el-button size="small" @click="load">重试</el-button>
    </el-empty>

    <div v-else v-loading="loading" class="kpi-grid">
      <div class="kpi-card">
        <div class="kpi-label">统计日期</div>
        <div class="kpi-value">{{ row?.kpiDate || date || '暂无' }}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">设备总数（全部台账）</div>
        <div class="kpi-value">{{ reportCountText(row?.deviceTotal) }}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">当日离线台数（含跨日持续）</div>
        <div class="kpi-value">{{ reportCountText(row?.offlineDevices) }}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">当日新增离线事件</div>
        <div class="kpi-value">{{ reportCountText(row?.offlineEvents) }}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">故障异常（原自动锁机）</div>
        <div class="kpi-value">{{ reportCountText(row?.autoLockCount) }}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">自动解锁</div>
        <div class="kpi-value">{{ reportCountText(row?.autoUnlockCount) }}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">人工解锁</div>
        <div class="kpi-value">{{ reportCountText(row?.manualUnlockCount) }}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">故障异常平均处置时长</div>
        <div class="kpi-value">{{ avgHoursText(row?.avgLockHours) }}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">离线异常平均处置时长</div>
        <div class="kpi-value">{{ avgHoursText(row?.avgRecoverHours) }}</div>
      </div>
      <div class="kpi-card">
        <div class="kpi-label">人工介入率（人工/全部解锁）</div>
        <div class="kpi-value">{{ interventionRateText }}</div>
      </div>
    </div>

    <!-- 趋势档位只作用于图表：顶部日期选择器与上方单日卡片口径不变 -->
    <div v-if="!loadFailed" class="trend-card">
      <div class="trend-head">
        <span class="trend-title">离线台数 / 新增离线事件 / 故障异常趋势（每日计数）</span>
        <el-radio-group v-model="trendRange" size="small" @change="loadTrend">
          <el-radio-button value="current">当前</el-radio-button>
          <el-radio-button value="7d">7 天</el-radio-button>
          <el-radio-button value="30d">30 天</el-radio-button>
        </el-radio-group>
      </div>
      <EChart
        :option="trendOption"
        :loading="trendLoading"
        empty-text="暂无趋势数据"
        :height="280"
      />
      <div class="trend-hint">
        趋势以所选日期为末日向前取 7 / 30
        天；离线台数含跨日持续离线，新增事件只数当日新建。缺日或请求失败显示断点，不会补 0（0
        表示当天确实无离线/无事件）。
      </div>
    </div>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { Refresh } from '@element-plus/icons-vue';
import { ElMessage } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import EChart from '@/components/EChart.vue';
import HelpTip from '@/components/HelpTip.vue';
import { DEVICE_KPI_EVENT_COLORS, seriesOption, type EChartsOption } from '@/utils/echarts';
import { hoursText, rateText } from '@/utils/display';
import { trendDates, trendSeriesValues, type TrendRange } from '@/utils/device-kpi-trend';

import { reportCountText } from '@/utils/report-metrics';

interface DeviceKpiRow {
  kpiDate: string;
  deviceTotal: number;
  offlineEvents: number;
  offlineDevices: number;
  autoLockCount: number;
  autoUnlockCount: number;
  manualUnlockCount: number;
  avgLockHours?: number | null;
  avgRecoverHours?: number | null;
  manualInterventionRate?: number | null;
}

function todayStr() {
  const d = new Date();
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

const loading = ref(false);
const date = ref(todayStr());
const row = ref<DeviceKpiRow | null>(null);

/** 无解锁样本时展示「无解锁」；有样本则百分比；接口缺省则按计数推算 */
const interventionRateText = computed(() => {
  const r = row.value;
  if (!r) return '…';
  // 计数缺失/非有限 ⇒ 未统计，不能兜 0 后报「无解锁」
  if (!Number.isFinite(r.autoUnlockCount) || !Number.isFinite(r.manualUnlockCount)) {
    return '未统计';
  }
  const auto = Number(r.autoUnlockCount);
  const manual = Number(r.manualUnlockCount);
  if (auto + manual <= 0) return '无解锁样本';
  if (
    r.manualInterventionRate != null &&
    Number.isFinite(r.manualInterventionRate) &&
    r.manualInterventionRate >= 0 &&
    r.manualInterventionRate <= 1
  ) {
    return rateText(r.manualInterventionRate, { unit: 'ratio', digits: 1 });
  }
  // 后端比率越界（>1 / 负数）是脏数据：按计数重算，不把 >100% 当真值展示
  return rateText(manual / (auto + manual), { unit: 'ratio', digits: 1 });
});

/** 平均处置时长：负数只能来自 resolved_at < created_at 的脏数据，显式标异常而非负小时 */
function avgHoursText(v?: number | null) {
  if (v != null && Number.isFinite(v) && v < 0) return '数据异常';
  return hoursText(v, '暂无样本');
}

/** 🔴 失败态：KPI 用 countText 把 null 兜成 0，失败时「设备总数 0」与真实为 0 不可区分 */
const loadFailed = ref(false);

/** 趋势：档位只影响图表；日期轴与 series 投影交给可单测纯函数 */
const trendRange = ref<TrendRange>('current');
const trendLoading = ref(false);
const trendRows = ref<Map<string, DeviceKpiRow>>(new Map());
const trendDatesRef = ref<string[]>([]);

const trendOption = computed<EChartsOption | null>(() => {
  const labels = trendDatesRef.value;
  if (!labels.length) return null;
  const rows = trendRows.value;
  return seriesOption({
    labels,
    series: [
      {
        name: '离线台数（含跨日持续）',
        values: trendSeriesValues(labels, rows, 'offlineDevices'),
        color: DEVICE_KPI_EVENT_COLORS.offlineDevices
      },
      {
        name: '新增离线事件',
        values: trendSeriesValues(labels, rows, 'offlineEvents'),
        color: DEVICE_KPI_EVENT_COLORS.offlineEvents
      },
      {
        name: '故障异常',
        values: trendSeriesValues(labels, rows, 'autoLockCount'),
        color: DEVICE_KPI_EVENT_COLORS.autoLockCount
      }
    ],
    kind: 'line',
    // 日事件计数是离散值：smooth 会把 0/1 画成连续拱形，误导成「渐变过程」，故直连折线
    smooth: false,
    formatY: (v) => String(Math.round(v))
  });
});

let trendSeq = 0;
const trendCache = new Map<string, DeviceKpiRow>();

async function loadTrend() {
  // 档位切得快时旧请求可能晚于新档返回：按序号丢弃过期结果，避免图表被前一档覆盖
  const seq = ++trendSeq;
  trendLoading.value = true;
  try {
    let labels: string[];
    let rows: Map<string, DeviceKpiRow>;
    if (trendRange.value === 'current') {
      // 当前档：复用已加载的单日 KPI，不再发请求；标签取该行的实际统计日（可能是选中的历史日期）
      labels = trendDates('current', row.value?.kpiDate || todayStr());
      rows = new Map<string, DeviceKpiRow>();
      if (row.value) rows.set(labels[0], row.value);
    } else {
      // 锚点与单日卡片一致：以所选日期为末日（此前恒锚今天，看历史日时趋势与卡片不是同一窗）
      labels = trendDates(trendRange.value, date.value || todayStr());
      // 7/30 天档：无区间接口时限并发（最多 5）+ 按日缓存，避免 30 请求齐发；
      // 单日失败只置缺键 → series 投影为 null 断线，不拖垮整图。区间接口待后端补。
      rows = new Map<string, DeviceKpiRow>();
      const pending = labels.filter((d) => !trendCache.has(d));
      let cursor = 0;
      async function worker() {
        while (cursor < pending.length) {
          const d = pending[cursor];
          cursor += 1;
          try {
            const r = await api.request<DeviceKpiRow>(
              AdminEndpoints.deviceAvailabilityKpiOn(d),
              'GET'
            );
            trendCache.set(d, r);
          } catch {
            // 失败不缓存，下次可重试
          }
        }
      }
      await Promise.all(Array.from({ length: Math.min(5, pending.length) }, () => worker()));
      for (const d of labels) {
        const cached = trendCache.get(d);
        if (cached) rows.set(d, cached);
      }
    }
    if (seq !== trendSeq) return;
    trendRows.value = rows;
    trendDatesRef.value = labels;
  } finally {
    if (seq === trendSeq) trendLoading.value = false;
  }
}

let loadSeq = 0;

async function load() {
  // 快速切日期时旧请求可能晚到并覆盖新日期的卡片（选择器与统计日期对不上）：按序号丢弃过期结果
  const seq = ++loadSeq;
  loading.value = true;
  try {
    const data = await api.request<DeviceKpiRow>(
      AdminEndpoints.deviceAvailabilityKpiOn(date.value || undefined),
      'GET'
    );
    if (seq !== loadSeq) return;
    row.value = data;
    loadFailed.value = false;
  } catch (e: unknown) {
    if (seq !== loadSeq) return;
    loadFailed.value = true;
    ElMessage.error(e instanceof Error ? e.message : '加载失败，请重试');
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
  // 刷新按钮要同时刷新趋势图（任何档位）；加载失败时趋势卡隐藏，不再发一堆无谓请求
  if (seq === loadSeq && !loadFailed.value) void loadTrend();
}

onMounted(load);
</script>

<style scoped>
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fill, minmax(180px, 1fr));
  gap: 14px;
}
.kpi-card {
  border: 1px solid var(--layout-border, #ebeef5);
  border-radius: 10px;
  padding: var(--space-3) 14px;
  background: var(--el-fill-color-light);
  text-align: center;
}
.kpi-label {
  font-size: var(--admin-font-size-hint);
  color: var(--layout-muted);
  margin-bottom: var(--space-2);
}
.kpi-value {
  font-size: var(--admin-font-size-display-lg);
  font-weight: 700;
  color: var(--layout-text);
}

.trend-card {
  margin-top: var(--space-4);
  border: 1px solid var(--layout-border, #ebeef5);
  border-radius: 10px;
  padding: var(--space-3) 14px;
}
.trend-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-3);
  margin-bottom: var(--space-2);
}
.trend-title {
  font-weight: 600;
  font-size: 14px;
  color: var(--layout-text);
}
.trend-hint {
  margin-top: 6px;
  font-size: var(--admin-font-size-hint);
  color: var(--layout-muted);
}
</style>
