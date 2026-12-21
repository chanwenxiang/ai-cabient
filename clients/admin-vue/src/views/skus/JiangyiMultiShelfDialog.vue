<script setup lang="ts">
import { computed, onUnmounted, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';
import { jiangyiStageText } from '@aicabinet/shared-uni/format';

/**
 * 多柜同步上架（V16 §7.11/§7.12）：商品级采集通过后，一次把该商品所在的其他柜机同步到将邑。
 * 逐柜提交该柜该层最终库存（未列出即下架），必须逐柜确认、逐柜回显；单柜失败不拖累其余柜。
 */

interface SkippedSku {
  skuId: string;
  skuName: string | null;
  reason: string | null;
}

interface DeviceCandidate {
  deviceId: string;
  deviceName: string | null;
  identifier: string | null;
  stockNum: number;
  eligible: boolean;
  skipReason: string | null;
  previewLineCount: number;
  skippedItems: SkippedSku[];
}

interface SkuShelfCandidates {
  skuId: string;
  skuName: string;
  barCode: string | null;
  devices: DeviceCandidate[];
}

interface RestockProgress {
  ready: boolean;
  stage: string;
  total: number;
  applied: number;
}

interface BatchDeviceResult {
  deviceId: string;
  deviceName: string | null;
  status: 'PENDING' | 'SHELVED' | 'SKIPPED' | 'FAILED';
  historyNo: string | null;
  progress: RestockProgress | null;
  message: string | null;
}

interface BatchShelfJob {
  jobId: string;
  skuId: string;
  skuName: string | null;
  barCode: string | null;
  floorNum: number;
  requestedDevices: number;
  status: 'RUNNING' | 'COMPLETED';
  devices: BatchDeviceResult[];
}

const visible = ref(false);
const loading = ref(false);
const submitting = ref(false);
const jobRunning = ref(false);
const skuId = ref('');
const skuName = ref('');
const barCode = ref('');
const candidates = ref<DeviceCandidate[]>([]);
const loadError = ref('');
const selectedIds = ref<string[]>([]);
const floorNum = ref(1);
const confirmDelist = ref(false);
const results = ref<BatchDeviceResult[]>([]);

let pollTimer: ReturnType<typeof setInterval> | null = null;
let pollGeneration = 0;
let pollBusy = false;
let loadSeq = 0;

const JOB_POLL_INTERVAL_MS = 1500;
let jobTimer: ReturnType<typeof setInterval> | null = null;
let jobGeneration = 0;
let jobBusy = false;
let jobFailCount = 0;
let activeJobId = '';

const eligibleCount = computed(() => candidates.value.filter((c) => c.eligible).length);
const allEligibleSelected = computed(() => {
  const eligible = candidates.value.filter((c) => c.eligible).map((c) => c.deviceId);
  return eligible.length > 0 && eligible.every((id) => selectedIds.value.includes(id));
});

function stopPoll() {
  pollGeneration += 1;
  if (pollTimer) {
    clearInterval(pollTimer);
    pollTimer = null;
  }
}

function stopJobPoll() {
  jobGeneration += 1;
  if (jobTimer) {
    clearInterval(jobTimer);
    jobTimer = null;
  }
  jobFailCount = 0;
}

function stopAllPolls() {
  stopPoll();
  stopJobPoll();
  activeJobId = '';
  jobBusy = false;
  jobRunning.value = false;
}

function finishJob(job: BatchShelfJob) {
  stopJobPoll();
  activeJobId = '';
  jobRunning.value = false;
  const devices = job.devices || [];
  const shelved = devices.filter((r) => r.status === 'SHELVED').length;
  const skipped = devices.filter((r) => r.status === 'SKIPPED').length;
  const failed = devices.filter((r) => r.status === 'FAILED').length;
  if (shelved > 0 && skipped === 0 && failed === 0) {
    ElMessage.success(`已提交 ${shelved} 台`);
  } else if (shelved > 0) {
    ElMessage.warning(`成功 ${shelved}，跳过 ${skipped}，失败 ${failed}`);
  } else {
    ElMessage.error(`全部未成功：跳过 ${skipped}，失败 ${failed}`);
  }
  startPollIfNeeded();
}

function applyJobSnapshot(job: BatchShelfJob) {
  results.value = job.devices || [];
  if (job.status === 'COMPLETED') {
    finishJob(job);
  }
}

async function pollJob(gen: number) {
  if (gen !== jobGeneration || jobBusy || !activeJobId) return;
  jobBusy = true;
  try {
    const job = await api.request<BatchShelfJob>(
      AdminEndpoints.jiangyiShelfBatchJob(skuId.value, activeJobId),
      'GET'
    );
    if (gen !== jobGeneration) return;
    jobFailCount = 0;
    applyJobSnapshot(job);
  } catch (e) {
    if (gen !== jobGeneration) return;
    jobFailCount += 1;
    if (jobFailCount >= 3) {
      stopJobPoll();
      activeJobId = '';
      jobRunning.value = false;
      ElMessage.error(errorMessage(e, '查询多柜同步进度失败'));
    }
  } finally {
    if (gen === jobGeneration) jobBusy = false;
  }
}

function startJobPolling() {
  stopJobPoll();
  jobBusy = false;
  const gen = jobGeneration;
  jobTimer = setInterval(() => {
    void pollJob(gen);
  }, JOB_POLL_INTERVAL_MS);
  void pollJob(gen);
}

function pendingResults() {
  return results.value.filter(
    (r) => r.status === 'SHELVED' && r.historyNo && (!r.progress || !r.progress.ready)
  );
}

function startPollIfNeeded() {
  stopPoll();
  if (!pendingResults().length) return;
  const gen = pollGeneration;
  pollTimer = setInterval(async () => {
    if (gen !== pollGeneration || pollBusy) return;
    const pending = pendingResults();
    if (!pending.length) {
      stopPoll();
      return;
    }
    pollBusy = true;
    let allDone = true;
    try {
      for (const row of pending) {
        if (gen !== pollGeneration) return;
        try {
          const next = await api.request<RestockProgress>(
            AdminEndpoints.jiangyiRestockProgress(row.deviceId, row.historyNo as string),
            'GET'
          );
          if (gen !== pollGeneration) return;
          row.progress = next;
          if (!next.ready) allDone = false;
        } catch {
          allDone = false;
        }
      }
    } finally {
      pollBusy = false;
    }
    if (allDone && gen === pollGeneration) stopPoll();
  }, 5000);
}

function open(payload: { skuId: string; skuName?: string | null }) {
  stopAllPolls();
  loadSeq += 1;
  skuId.value = payload.skuId;
  skuName.value = payload.skuName || payload.skuId;
  barCode.value = '';
  candidates.value = [];
  loadError.value = '';
  selectedIds.value = [];
  floorNum.value = 1;
  confirmDelist.value = false;
  results.value = [];
  submitting.value = false;
  visible.value = true;
  void loadCandidates();
}

async function loadCandidates() {
  const seq = ++loadSeq;
  loading.value = true;
  loadError.value = '';
  try {
    const res = await api.request<SkuShelfCandidates>(
      AdminEndpoints.jiangyiShelfCandidates(skuId.value),
      'GET'
    );
    if (seq !== loadSeq) return;
    candidates.value = res.devices || [];
    selectedIds.value = [];
    barCode.value = res.barCode || '';
    if (res.skuName) skuName.value = res.skuName;
  } catch (e) {
    if (seq !== loadSeq) return;
    candidates.value = [];
    loadError.value = errorMessage(e, '加载候选柜机失败');
    ElMessage.error(loadError.value);
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

function toggleRow(row: DeviceCandidate, checked: boolean | string | number) {
  if (!row.eligible) return;
  selectedIds.value = checked
    ? [...selectedIds.value, row.deviceId]
    : selectedIds.value.filter((id) => id !== row.deviceId);
}

function toggleAll(checked: boolean | string | number) {
  selectedIds.value = checked
    ? candidates.value.filter((c) => c.eligible).map((c) => c.deviceId)
    : [];
}

function escapeHtml(text: string) {
  return text.replace(/[&<>"']/g, (ch) => {
    switch (ch) {
      case '&':
        return '&amp;';
      case '<':
        return '&lt;';
      case '>':
        return '&gt;';
      case '"':
        return '&quot;';
      default:
        return '&#39;';
    }
  });
}

function skippedSummary(row: DeviceCandidate) {
  return (row.skippedItems || [])
    .map((s) => `${s.skuName || s.skuId}（${s.reason || '未就绪'}）`)
    .join('、');
}

function confirmMessageHtml(ids: string[]) {
  const rows = ids
    .map((id) => candidates.value.find((c) => c.deviceId === id))
    .filter((c): c is DeviceCandidate => Boolean(c));
  const parts = [
    `<div>将向 ${ids.length} 台柜机提交第 ${floorNum.value} 层最终库存（未列出即下架）。</div>`
  ];
  const withSkipped = rows.filter((r) => (r.skippedItems || []).length > 0);
  if (withSkipped.length) {
    parts.push(
      '<div style="margin-top:8px;color:var(--el-color-danger)">以下库存商品未纳入本次提交清单，提交后将被下架：</div>',
      '<ul style="margin:4px 0 0 18px;padding:0">'
    );
    for (const row of withSkipped) {
      parts.push(
        `<li>${escapeHtml(row.deviceName || row.deviceId)}：${escapeHtml(skippedSummary(row))}</li>`
      );
    }
    parts.push('</ul>');
  } else {
    parts.push('<div style="margin-top:8px">所选柜机该层无其他将被下架的商品。</div>');
  }
  parts.push('<div style="margin-top:8px">确认提交？</div>');
  return parts.join('');
}

async function doSubmit() {
  const ids = selectedIds.value.slice();
  if (!ids.length || !confirmDelist.value || jobRunning.value) return;
  try {
    await ElMessageBox.confirm(confirmMessageHtml(ids), '多柜同步上架确认', {
      type: 'warning',
      confirmButtonText: '提交',
      cancelButtonText: '取消',
      dangerouslyUseHTMLString: true
    });
  } catch {
    return;
  }
  submitting.value = true;
  stopPoll();
  stopJobPoll();
  activeJobId = '';
  jobRunning.value = false;
  results.value = [];
  // 异步任务：POST 只校验并入队，立即返回 jobId（逐柜 PENDING），后台单线程逐柜 preview+submit；
  // 前端每 1.5s 轮询任务快照逐台回显，避免 20 台串行外部调用撞 30s HTTP 超时丢失结果。
  try {
    const job = await api.request<BatchShelfJob>(
      AdminEndpoints.jiangyiShelfBatch(skuId.value),
      'POST',
      { deviceIds: ids, floorNum: floorNum.value, confirmDelist: true }
    );
    activeJobId = job.jobId;
    jobRunning.value = true;
    applyJobSnapshot(job);
    if (job.status !== 'COMPLETED') {
      startJobPolling();
    }
  } catch (e) {
    activeJobId = '';
    jobRunning.value = false;
    ElMessage.error(errorMessage(e, '多柜同步上架失败'));
  } finally {
    submitting.value = false;
  }
}

function statusLabel(status: string) {
  return status === 'PENDING'
    ? '等待提交'
    : status === 'SHELVED'
      ? '已提交'
      : status === 'SKIPPED'
        ? '已跳过'
        : status === 'FAILED'
          ? '失败'
          : status;
}

function statusTagType(status: string): 'success' | 'warning' | 'danger' | 'info' {
  return status === 'SHELVED'
    ? 'success'
    : status === 'SKIPPED'
      ? 'warning'
      : status === 'FAILED'
        ? 'danger'
        : 'info';
}

function progressText(row: BatchDeviceResult) {
  if (!row.progress) return '';
  return row.progress.ready
    ? '参数已就绪'
    : `${jiangyiStageText(row.progress.stage)} ${row.progress.applied}/${row.progress.total}`;
}

onUnmounted(stopAllPolls);
defineExpose({ open });
</script>

<template>
  <el-dialog
    v-model="visible"
    :title="`同步上架到其他柜机 — ${skuName || skuId}`"
    width="880px"
    append-to-body
    @closed="stopAllPolls"
  >
    <div v-loading="loading" class="jy-multi">
      <div class="jy-multi-hint">
        仅同步含该商品库存的已绑定将邑柜；提交按柜覆盖该层最终库存（未列出即下架）。手机采集一次即可。
      </div>
      <div class="jy-multi-toolbar">
        <span class="jy-multi-meta">
          {{ barCode || '无条码' }}｜可同步 {{ eligibleCount }}/{{ candidates.length }} 台
        </span>
        <div class="jy-multi-controls">
          <span class="jy-multi-floor-label">层号</span>
          <el-input-number
            v-model="floorNum"
            :min="1"
            :max="10"
            size="small"
            controls-position="right"
          />
          <el-button size="small" :loading="loading" @click="loadCandidates">刷新</el-button>
        </div>
      </div>

      <div v-if="loadError" class="jy-multi-error">{{ loadError }}</div>
      <div v-else-if="!loading && candidates.length === 0" class="jy-multi-empty">
        没有含该商品库存的已绑定将邑柜，请先补货上架。
      </div>
      <div v-else class="jy-multi-list">
        <div class="jy-multi-list-head">
          <el-checkbox
            :model-value="allEligibleSelected"
            :disabled="!eligibleCount"
            @change="toggleAll"
          >
            全选可同步（{{ eligibleCount }}）
          </el-checkbox>
        </div>
        <div v-for="row in candidates" :key="row.deviceId" class="jy-multi-row">
          <el-checkbox
            :model-value="selectedIds.includes(row.deviceId)"
            :disabled="!row.eligible"
            @change="toggleRow(row, $event)"
          />
          <div class="jy-multi-row-main">
            <div class="jy-multi-row-head">
              <span class="jy-multi-device-name">{{ row.deviceName || row.deviceId }}</span>
              <template v-if="row.eligible">
                <el-tag size="small" type="success">可同步</el-tag>
                <span class="jy-multi-count">将提交 {{ row.previewLineCount }} 行</span>
              </template>
              <template v-else>
                <el-tag size="small" type="info">不可同步</el-tag>
                <span class="jy-multi-skip">{{ row.skipReason || '该柜暂不可上架' }}</span>
              </template>
            </div>
            <div class="jy-multi-device-id">
              {{ row.deviceId
              }}<template v-if="row.identifier">｜{{ row.identifier }}</template> ｜在架
              {{ row.stockNum }}
            </div>
            <div v-if="row.eligible && row.skippedItems?.length" class="jy-multi-skipped">
              本次不提交（提交后将下架）：{{ skippedSummary(row) }}
            </div>
          </div>
        </div>
      </div>

      <div v-if="candidates.length" class="jy-multi-submit">
        <el-checkbox v-model="confirmDelist" :disabled="submitting || jobRunning">
          确认覆盖所选柜机该层清单（未列出即下架）
        </el-checkbox>
        <div class="jy-multi-submit-side">
          <el-button
            type="primary"
            :loading="submitting || jobRunning"
            :disabled="!selectedIds.length || !confirmDelist || jobRunning"
            @click="doSubmit"
          >
            同步上架到将邑（{{ selectedIds.length }}）
          </el-button>
        </div>
      </div>

      <div v-if="results.length" class="jy-multi-results">
        <div class="jy-multi-result-title">
          {{ jobRunning ? '提交进度（后台执行中，自动刷新）' : '提交结果' }}
        </div>
        <div v-for="row in results" :key="row.deviceId" class="jy-multi-result-row">
          <div class="jy-multi-result-head">
            <span class="jy-multi-device-name">{{ row.deviceName || row.deviceId }}</span>
            <el-tag size="small" :type="statusTagType(row.status)">
              {{ statusLabel(row.status) }}
            </el-tag>
            <el-tag
              v-if="row.historyNo && row.progress"
              size="small"
              :type="row.progress.ready ? 'success' : 'warning'"
            >
              {{ progressText(row) }}
            </el-tag>
          </div>
          <div class="jy-multi-result-msg">{{ row.message || '—' }}</div>
          <div v-if="row.historyNo" class="jy-multi-device-id">historyNo：{{ row.historyNo }}</div>
        </div>
      </div>
    </div>
  </el-dialog>
</template>

<style scoped>
.jy-multi-hint {
  font-size: 12px;
  color: var(--color-text-tertiary);
  margin-bottom: var(--space-2);
  line-height: 1.6;
}
.jy-multi-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
  margin-bottom: var(--space-2);
}
.jy-multi-meta {
  font-size: 13px;
  color: var(--color-text-secondary);
}
.jy-multi-controls {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
.jy-multi-floor-label {
  font-size: 12px;
  color: var(--color-text-secondary);
}
.jy-multi-error {
  font-size: 12px;
  color: var(--el-color-danger);
  padding: var(--space-2) 0;
}
.jy-multi-empty {
  font-size: 12px;
  color: var(--color-text-tertiary);
  padding: var(--space-3) 0;
}
.jy-multi-list {
  border: 1px solid var(--color-border);
  border-radius: 6px;
  margin-bottom: var(--space-2);
}
.jy-multi-list-head {
  padding: var(--space-2) var(--space-3);
  border-bottom: 1px solid var(--color-border);
}
.jy-multi-row {
  display: flex;
  align-items: flex-start;
  gap: var(--space-2);
  padding: var(--space-2) var(--space-3);
  border-bottom: 1px solid var(--color-border);
}
.jy-multi-row:last-child {
  border-bottom: none;
}
.jy-multi-row-main {
  min-width: 0;
  flex: 1;
}
.jy-multi-row-head {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.jy-multi-device-name {
  font-size: 13px;
}
.jy-multi-device-id {
  font-size: 12px;
  color: var(--color-text-tertiary);
  margin-top: 2px;
}
.jy-multi-skip {
  font-size: 12px;
  color: var(--el-color-danger);
  margin-left: var(--space-1);
}
.jy-multi-count {
  font-size: 12px;
  color: var(--color-text-tertiary);
  margin-left: var(--space-1);
}
.jy-multi-skipped {
  font-size: 12px;
  color: var(--el-color-danger);
  margin-top: var(--space-1);
  line-height: 1.5;
}
.jy-multi-submit {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
  margin-top: var(--space-2);
}
.jy-multi-submit-side {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
.jy-multi-results {
  margin-top: var(--space-4);
}
.jy-multi-result-title {
  font-size: 13px;
  color: var(--color-text-secondary);
  margin-bottom: 6px;
}
.jy-multi-result-row {
  border: 1px solid var(--color-border);
  border-radius: 6px;
  padding: var(--space-2) var(--space-3);
  margin-bottom: var(--space-2);
}
.jy-multi-result-head {
  display: flex;
  align-items: center;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.jy-multi-result-msg {
  font-size: 12px;
  color: var(--color-text-secondary);
  margin-top: var(--space-1);
}
</style>
