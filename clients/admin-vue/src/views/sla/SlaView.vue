<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title">服务时限监控</span>
            <span class="hint"
              >上方卡片为最近快照日（开门）+ 当前时点（在线）混排，标签已逐项标注；下方为近 24h
              实时。开门成功=会话完成/争议（不含进行中/失败）；在线率为投放柜时点在线率（非时长加权可用率）；无样本显未统计{{
                basisAsOfText
              }}</span
            >
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
        </div>
      </div>
    </template>

    <el-empty
      v-if="listHydrated && !data"
      :description="loadFailed ? '服务时限数据加载失败，请刷新重试' : '暂无服务时限数据'"
    />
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
        <el-descriptions-item label="投放柜在线率（当前时点）">
          {{ pct(data.realtime.deviceOnlineRateNow) }}
        </el-descriptions-item>
        <el-descriptions-item label="24h 开门均时长">
          {{ formatDoorDurationMs(data.realtime.avgRecognizeMs24h) }}
        </el-descriptions-item>
        <el-descriptions-item label="24h 争议时限达标率（全站，分母=24h 已解决）">
          {{
            sampleRateText(data.realtime.disputeSlaCompliance24h, data.realtime.disputeResolved24h)
          }}
          （已解决 {{ reportCountText(data.realtime.disputeResolved24h) }}）
        </el-descriptions-item>
        <el-descriptions-item label="开放争议（当前范围）">
          {{ reportCountText(data.realtime.disputeOpen) }}
        </el-descriptions-item>
        <el-descriptions-item label="逾期争议（当前范围）">
          {{ reportCountText(data.realtime.disputeOverdue) }}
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
import { formatDateTime } from '@aicabinet/shared-uni/format';

import { basisLabel, countPairText, reportCountText, sampleRateText } from '@/utils/report-metrics';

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
const loadFailed = ref(false);
const data = ref<SlaMetrics | null>(null);
let loadSeq = 0;

function pct(v?: number | null) {
  if (v == null || !Number.isFinite(v)) return '未统计';
  if (v < 0 || v > 1) return '数据异常（比率超出 0–100%）';
  return `${(v * 100).toFixed(1)}%`;
}

/** 后端 basis/asOf 已下发但此前未展示：明示口径与读取时点，不与快照日混淆。 */
const basisAsOfText = computed(() => {
  const d = data.value;
  if (!d) return '';
  // asOf 是 Instant(UTC)：slice 直显会差 8 小时，须按本地时区格式化
  const asOf = d.asOf ? ` · 读取时点 ${formatDateTime(d.asOf) || d.asOf}` : '';
  let stale = '';
  if (d.snapshotDate) {
    const snap = new Date(`${d.snapshotDate}T00:00:00`);
    const days = Math.floor((Date.now() - snap.getTime()) / 86400000);
    if (Number.isFinite(days) && days > 1)
      stale = ` · ⚠ 快照已过期 ${days - 1} 天（日快照任务可能未跑）`;
  }
  return ` · ${basisLabel(d.basis, '投放柜时点在线率')}${asOf}${stale}`;
});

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
    { label: '快照日期（开门指标）', value: d?.snapshotDate || '未统计（无快照）' },
    {
      label: '开门成功率（快照日）',
      value: sampleRateText(d?.doorSuccessRate, d?.doorOpenAttempts)
    },
    {
      label: '开门成功/尝试（快照日）',
      value: countPairText(d?.doorOpenSuccess, d?.doorOpenAttempts)
    },
    {
      // 与同排「快照日期」区分：这三个是**当前**口径（服务端 #194/#198 刻意对齐工作台）
      label: '投放柜在线率（当前时点）',
      value: pct(d?.deviceOnlineRate)
    },
    { label: '开门均时长（快照日）', value: formatDoorDurationMs(d?.avgRecognizeMs) },
    { label: '开门时长 P95（快照日）', value: formatDoorDurationMs(d?.p95RecognizeMs) },
    { label: '投放柜总数（当前）', value: reportCountText(d?.deviceTotal) },
    {
      label: '在线峰值（快照与当前取大）',
      value: reportCountText(d?.deviceOnlinePeak)
    }
  ];
});

async function load() {
  const seq = ++loadSeq;
  loading.value = true;
  try {
    const next = await api.request<SlaMetrics>(AdminEndpoints.sla, 'GET');
    if (seq !== loadSeq) return;
    data.value = next;
    loadFailed.value = false;
  } catch (e) {
    if (seq !== loadSeq) return;
    // 首屏失败才清空；软刷新失败保留上次 KPI，避免闪「暂无」
    loadFailed.value = true;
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
