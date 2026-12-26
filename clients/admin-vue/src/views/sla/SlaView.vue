<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title">服务时限监控</span>
            <span class="hint"
              >开门成功率、开门时长与投放柜时点在线率（非时长加权可用率）；无样本显未统计</span
            >
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
        </div>
      </div>
    </template>

    <el-empty v-if="listHydrated && !data" description="暂无服务时限数据" />
    <template v-else>
      <el-row :gutter="12" class="stat-row">
        <el-col v-for="tile in statTiles" :key="tile.label" :xs="12" :sm="8" :md="6">
          <button
            type="button"
            class="stat-tile"
            :aria-label="
              listHydrated ? `${tile.label} ${tile.value}` : `${tile.label} ${UI_COPY.loading}`
            "
            tabindex="-1"
          >
            <div class="stat-label">{{ tile.label }}</div>
            <div class="stat-value">{{ listHydrated ? tile.value : '…' }}</div>
            <div v-if="!listHydrated" class="stat-hint">{{ UI_COPY.loading }}</div>
          </button>
        </el-col>
      </el-row>

      <el-descriptions
        v-if="listHydrated && data?.realtime"
        title="实时指标"
        :column="2"
        border
        class="rt-block"
      >
        <el-descriptions-item label="24h 开门成功率">
          {{ pct(data.realtime.doorSuccessRate24h) }}
        </el-descriptions-item>
        <el-descriptions-item label="当前在线率">
          {{ pct(data.realtime.deviceOnlineRateNow) }}
        </el-descriptions-item>
        <el-descriptions-item label="24h 开门均时长">
          {{ formatDoorDurationMs(data.realtime.avgRecognizeMs24h) }}
        </el-descriptions-item>
        <el-descriptions-item label="争议时限达标率">
          {{ pct(data.realtime.disputeSlaCompliance24h) }}
        </el-descriptions-item>
        <el-descriptions-item label="开放争议">
          {{ data.realtime.disputeOpen ?? 0 }}
        </el-descriptions-item>
        <el-descriptions-item label="逾期争议">
          {{ data.realtime.disputeOverdue ?? 0 }}
        </el-descriptions-item>
      </el-descriptions>
    </template>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { Refresh } from '@element-plus/icons-vue';
import { ElMessage } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';

interface SlaRealtime {
  doorSuccessRate24h?: number | null;
  avgRecognizeMs24h?: number | null;
  deviceOnlineRateNow?: number | null;
  disputeOpen?: number;
  disputeOverdue?: number;
  disputeResolved24h?: number;
  disputeSlaCompliance24h?: number | null;
}

interface SlaMetrics {
  snapshotDate?: string | null;
  doorOpenAttempts?: number;
  doorOpenSuccess?: number;
  doorSuccessRate?: number | null;
  avgRecognizeMs?: number | null;
  p95RecognizeMs?: number | null;
  deviceTotal?: number;
  deviceOnlinePeak?: number;
  deviceOnlineRate?: number | null;
  realtime?: SlaRealtime;
  basis?: string;
  asOf?: string;
}

const loading = ref(false);
const listHydrated = ref(false);
const data = ref<SlaMetrics | null>(null);
let loadSeq = 0;

function pct(v?: number | null) {
  if (v == null || Number.isNaN(v)) return '未统计';
  return `${(v * 100).toFixed(1)}%`;
}

/** 开门时长常含超时关门样本，禁止只丢裸毫秒让运营误读成「识别慢」。 */
function formatDoorDurationMs(ms?: number | null) {
  if (ms == null) return '未统计';
  const n = Number(ms);
  if (!Number.isFinite(n) || n <= 0) return '未统计';
  if (n < 1000) return `${Math.round(n)} ms`;
  const sec = Math.round(n / 1000);
  if (sec < 60) return `${sec} 秒`;
  const m = Math.floor(sec / 60);
  const s = sec % 60;
  return s ? `${m} 分 ${s} 秒` : `${m} 分`;
}

const statTiles = computed(() => {
  const d = data.value;
  return [
    { label: '快照日期', value: d?.snapshotDate || '未统计' },
    {
      label: '开门成功率',
      value: pct(d?.doorSuccessRate)
    },
    {
      label: '开门成功/尝试',
      value: `${d?.doorOpenSuccess ?? 0}/${d?.doorOpenAttempts ?? 0}`
    },
    {
      // 与同排「快照日期」区分：这三个是**当前**口径（服务端 #194/#198 刻意对齐工作台）
      label: '设备在线率（当前时点）',
      value: pct(d?.deviceOnlineRate)
    },
    { label: '开门均时长', value: formatDoorDurationMs(d?.avgRecognizeMs) },
    { label: '开门时长 P95', value: formatDoorDurationMs(d?.p95RecognizeMs) },
    { label: '设备总数（当前）', value: String(d?.deviceTotal ?? 0) },
    { label: '在线峰值（含当前）', value: String(d?.deviceOnlinePeak ?? 0) }
  ];
});

async function load() {
  const seq = ++loadSeq;
  loading.value = true;
  try {
    const next = await api.request<SlaMetrics>(AdminEndpoints.sla, 'GET');
    if (seq !== loadSeq) return;
    data.value = next;
  } catch (e) {
    if (seq !== loadSeq) return;
    // 首屏失败才清空；软刷新失败保留上次 KPI，避免闪「暂无」
    if (!listHydrated.value) data.value = null;
    ElMessage.error(e instanceof Error ? e.message : '加载失败');
  } finally {
    if (seq !== loadSeq) return;
    listHydrated.value = true;
    loading.value = false;
  }
}

onMounted(load);
</script>

<style scoped>
.stat-row {
  margin-bottom: var(--space-4);
}
.stat-tile {
  display: block;
  width: 100%;
  text-align: center;
  background: var(--el-fill-color-light);
  border: 1px solid var(--layout-border, #ebeef5);
  border-radius: 10px;
  padding: var(--space-3) 14px;
  margin-bottom: var(--space-3);
  cursor: default;
  color: inherit;
  font: inherit;
}
.stat-label {
  color: var(--layout-muted);
  font-size: var(--admin-font-size-hint);
  margin-bottom: 6px;
}
.stat-value {
  font-size: var(--admin-font-size-display-lg);
  font-weight: 700;
}
.stat-hint {
  margin-top: var(--space-1);
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.rt-block {
  margin-top: var(--space-2);
}
</style>
