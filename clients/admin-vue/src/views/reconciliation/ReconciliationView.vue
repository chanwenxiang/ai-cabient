<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >对账<HelpTip
                content="对账按 T+1 核对渠道账单与本账流水。状态「存在差异」可能因金额轧差或单据未匹配：未匹配笔数=账单对不上单号的行数；差额=渠道合计−本账合计（可为负）。二者可独立出现。按渠道 / 状态筛选；金额差额与未匹配笔数标红，可查看明细。"
                aria-label="T+1 结算说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <!-- 导出 / 刷新由 CrudTable 内建工具条与操作行提供 -->
          <el-button v-if="canRun" type="primary" :loading="runningAll" @click="runAllYesterday"
            >一键跑全部渠道（昨天）</el-button
          >
          <el-button v-if="canRun" @click="openRunDialog">执行对账</el-button>
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="对账ID / 日期"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="日期" class="filter-item-sm">
        <el-date-picker
          v-model="dateFilter"
          type="date"
          value-format="YYYY-MM-DD"
          clearable
          placeholder="全部日期"
          data-testid="recon-date-filter"
          @change="search"
        />
      </el-form-item>
      <el-form-item label="渠道" class="filter-item-sm">
        <el-select v-model="channel" clearable placeholder="全部" @change="search">
          <el-option
            v-for="item in dictOptions('pay_channel')"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="状态" class="filter-item-sm">
        <el-select v-model="statusFilter" clearable placeholder="全部" @change="search">
          <el-option
            v-for="item in dictOptions('reconciliation_status')"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="明细">
        <el-checkbox v-model="unmatchedOnly" @change="search">只看未匹配</el-checkbox>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="kpi-tags">
      <el-tag size="small" type="info">批次总数 {{ crud.hydrated ? crud.total : '…' }}</el-tag>
      <el-tag size="small" type="danger"
        >本页差异 {{ crud.hydrated ? mismatchBatchCount : '…' }}</el-tag
      >
      <el-tag size="small" type="success"
        >本页匹配 {{ crud.hydrated ? matchedBatchCount : '…' }}</el-tag
      >
    </div>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          auto-refresh
          row-key="reconId"
          selectable
          :actions="rowActions"
          :action-width="88"
          empty-text="暂无对账记录"
          :csv="csvOptions"
          :row-class-name="rowClassName"
          @action="onAction"
        >
          <el-table-column label="对账ID" width="88" class-name="col-text">
            <template #default="{ row }">
              <span class="mono">{{ row.reconId }}</span>
            </template>
          </el-table-column>
          <el-table-column label="账期" min-width="120" class-name="col-text">
            <template #default="{ row }">
              <button type="button" class="recon-cell" @click="openDetail(row)">
                <strong>{{ row.reconDate || '—' }}</strong>
              </button>
            </template>
          </el-table-column>
          <el-table-column
            label="渠道"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" effect="plain">{{
                dictLabel('pay_channel', row.channel)
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="dictTagType(row.status)" size="small">
                {{ dictLabel('reconciliation_status', row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="差额" width="110" class-name="col-text">
            <template #default="{ row }">
              <span
                :class="{
                  'is-mismatch': finiteOrNull(row.diffCents) != null && row.diffCents !== 0
                }"
              >
                {{ formatCents(row.diffCents) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column
            label="未匹配笔数"
            width="110"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              <span :class="{ 'is-mismatch': (row.unmatchedCount ?? 0) > 0 }">
                {{ reportCountText(row.unmatchedCount) }}
              </span>
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="创建时间"
            width="168"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-datetime">{{ formatDateTime(row.createdAt) }}</span>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog v-model="runDialog" title="执行对账" destroy-on-close>
      <p class="dialog-hint">按 T+1 节奏核对渠道流水与平台订单；请选择账期日期与渠道后执行。</p>
      <el-form label-position="top">
        <el-form-item label="日期" required>
          <el-date-picker
            v-model="runForm.date"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="选择日期"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="渠道">
          <el-select v-model="runForm.channel" style="width: 100%">
            <el-option
              v-for="item in dictOptions('pay_channel')"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="runDialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="runRecon">执行</el-button>
      </template>
    </el-dialog>

    <ResizableDrawer
      v-model="detailOpen"
      title="对账详情"
      storage-key="admin.drawer.recon.detail"
      :default-width="520"
      :min-width="420"
      destroy-on-close
    >
      <div v-loading="!detailHydrated" class="recon-detail-pane">
        <template v-if="detail">
          <el-descriptions :column="1" border size="small">
            <el-descriptions-item label="对账ID">
              <span class="cell-id">{{ detail.summary?.reconId }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="日期">{{
              detail.summary?.reconDate
            }}</el-descriptions-item>
            <el-descriptions-item label="渠道">
              {{ dictLabel('pay_channel', detail.summary?.channel) }}
            </el-descriptions-item>
            <el-descriptions-item label="状态">
              <el-tag :type="dictTagType(detail.summary?.status)" size="small">
                {{ dictLabel('reconciliation_status', detail.summary?.status) }}
              </el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="渠道合计">
              {{ formatCents(detail.summary?.platformTotal) }}
            </el-descriptions-item>
            <el-descriptions-item label="本账合计">
              {{ formatCents(detail.summary?.ledgerTotal) }}
            </el-descriptions-item>
            <el-descriptions-item label="差额">
              <span
                :class="{
                  'is-mismatch':
                    finiteOrNull(detail.summary?.diffCents) != null &&
                    detail.summary?.diffCents !== 0
                }"
              >
                {{ formatCents(detail.summary?.diffCents) }}
              </span>
              <span v-if="amountOnlyMismatch" class="recon-diff-hint">
                （单据均已匹配，差额来自金额轧差）
              </span>
            </el-descriptions-item>
            <el-descriptions-item label="未匹配笔数">
              <span :class="{ 'is-mismatch': (detail.summary?.unmatchedCount ?? 0) > 0 }">
                {{ reportCountText(detail.summary?.unmatchedCount) }}
              </span>
              <span class="recon-diff-hint">（渠道账单对不上商户单号的行数）</span>
            </el-descriptions-item>
            <el-descriptions-item label="创建时间">
              {{ formatDateTime(detail.summary?.createdAt) }}
            </el-descriptions-item>
            <el-descriptions-item label="完成时间">
              {{ formatDateTime(detail.summary?.completedAt) }}
            </el-descriptions-item>
            <el-descriptions-item v-if="detail.summary?.errorMessage" label="失败原因">
              <span class="recon-error-text">{{ detail.summary.errorMessage }}</span>
            </el-descriptions-item>
          </el-descriptions>
          <el-checkbox v-model="detailUnmatchedOnly" style="margin-top: 12px"
            >明细只看未匹配</el-checkbox
          >
          <el-table
            :data="visibleDetailLines"
            stripe
            border
            style="margin-top: 16px"
            max-height="360"
            size="small"
            empty-text=" "
          >
            <el-table-column
              prop="platformTradeNo"
              label="平台流水"
              min-width="140"
              class-name="col-text"
            />
            <el-table-column
              prop="merchantOrderNo"
              label="商户单号"
              min-width="120"
              class-name="col-text"
            />
            <el-table-column
              label="金额"
              width="100"
              align="center"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }">{{ yuanText(row.amountCents) }}</template>
            </el-table-column>
            <el-table-column
              label="交易类型"
              width="100"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">{{
                row.tradeType ? dictLabel('platform_bill_trade_type', row.tradeType) : '暂无'
              }}</template>
            </el-table-column>
            <el-table-column
              align="center"
              label="交易时间"
              width="160"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">
                <span class="cell-datetime">{{
                  row.tradeTime ? formatDateTime(row.tradeTime) : '暂无'
                }}</span>
              </template>
            </el-table-column>
            <el-table-column
              label="匹配"
              width="80"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">
                <el-tag size="small" :type="row.matched ? 'success' : 'danger'">
                  {{ row.matched ? '是' : '否' }}
                </el-tag>
              </template>
            </el-table-column>
            <!-- WA-035：账单 CSV 行（服务端反解 JSONB 后按形态脱敏）供肉眼比对金额/状态；
                 原文含用户标识/对方账户/备注 PII，展示层再过 maskFreeTextDisplay 兜底，
                 表格与全局原生 title 都只见掩码，不用 EP 浮层 tooltip -->
            <el-table-column label="账单原文（已脱敏）" min-width="220" class-name="col-text">
              <template #default="{ row }">{{ maskFreeTextDisplay(row.rawDetail) }}</template>
            </el-table-column>
            <template #empty>
              <el-empty v-if="detailHydrated" description="无明细行" :image-size="48" />
            </template>
          </el-table>
        </template>
        <el-empty v-else-if="detailHydrated" description="详情加载失败" :image-size="64" />
      </div>
    </ResizableDrawer>
  </el-card>
</template>

<script setup lang="ts">
import { yuanText } from '@/utils/display';
import { finiteOrNull, reportCountText } from '@/utils/report-metrics';
import { maskFreeTextDisplay } from '@/utils/phone-mask';
import { computed, onActivated, onMounted, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { View } from '@element-plus/icons-vue';
import { ElMessage } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import ResizableDrawer from '@/components/ResizableDrawer.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useAuthStore } from '@/stores/auth';
import { dictLabel, dictOptions, dictTagType } from '@aicabinet/shared-dict';
import { formatDateTime } from '@aicabinet/shared-uni/format';

type Row = Record<string, any>;
const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const canRun = computed(() => auth.hasPerm('ops:reconciliation:run'));

const saving = ref(false);
const runningAll = ref(false);
/** B14 只看未匹配（列表：unmatchedCount>0；详情明细：matched=false） */
const unmatchedOnly = ref(false);
const detailUnmatchedOnly = ref(false);
const channel = ref('');
const statusFilter = ref('');
const keyword = ref('');
/** 工作台对账差异深链：status=MISMATCH&date=reconDate&channel，落日期筛选（YYYY-MM-DD） */
const dateFilter = ref('');
const runDialog = ref(false);
const detailOpen = ref(false);
const detailHydrated = ref(false);
const detail = ref<Row | null>(null);
const runForm = reactive({ date: '', channel: 'WECHAT' });

/**
 * 状态/关键词筛选（口径对齐后端 `ReconciliationService#list`：状态精确匹配 + 关键词命中
 * 对账ID / 日期 / 渠道）。
 *
 * 🔴 后端 `/reconciliation` 只声明 from/to/channel 且**整表返回**（无服务端分页、无 status/keyword），
 * 原实现把 status/keyword 发过去被静默忽略 ⇒ 选「存在差异」仍列出全部批次、本页差异统计也失真。
 * 这里对**完整数据集**（不是本页行）做过滤，`total` 取过滤后长度，跨页语义正确。
 */
function matchesFilters(row: Row): boolean {
  // 未匹配笔数缺失=未知，不能按 0 当已匹配过滤掉
  if (unmatchedOnly.value && finiteOrNull(row.unmatchedCount) != null && row.unmatchedCount <= 0)
    return false;
  if (statusFilter.value) {
    if (String(row.status || '').toUpperCase() !== String(statusFilter.value ?? '').toUpperCase())
      return false;
  }
  if (dateFilter.value && String(row.reconDate ?? '').slice(0, 10) !== dateFilter.value) {
    return false;
  }
  const kw = keyword.value.trim().toLowerCase();
  if (!kw) return true;
  return (
    String(row.reconId ?? '').includes(kw) ||
    String(row.reconDate ?? '')
      .toLowerCase()
      .includes(kw) ||
    String(row.channel ?? '')
      .toLowerCase()
      .includes(kw)
  );
}

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 / 刷新 / CSV 全部内建。
// 首查依赖路由筛选参数初始化（onMounted 内 applyRouteQuery 之后），故 autoLoad:false 显式首查。
const crud = useCrudTable<Row>({
  rowKey: (r) => r.reconId,
  autoLoad: false,
  fetchPage: async (params) => {
    const q = new URLSearchParams({
      page: String(params.page),
      size: String(params.size)
    });
    if (channel.value) q.set('channel', channel.value);
    // 后端声明 from/to/channel：单日筛选以 from=to=date 下推，前端 matchesFilters 再精确兜底
    if (dateFilter.value) {
      q.set('from', dateFilter.value);
      q.set('to', dateFilter.value);
    }
    const data = await api.request<Row[] | { items: Row[]; total: number }>(
      AdminEndpoints.reconciliationList(q),
      'GET'
    );
    const all = Array.isArray(data) ? data : (data.items ?? []);
    const filtered = all.filter(matchesFilters);
    // 后端整表返回（无 page/size 参数）⇒ 前端必须按页切片，否则分页器撒谎、翻页无效，
    // 且下面「本页差异 / 本页匹配」实为全量（2026-12-12 第二轮审查）。
    // 与 SettlementPayeesView / MerchantFeeLedgerView / MachinePayeeBillsView 同口径（page 为 0 起）。
    const start = Math.max(0, params.page * params.size);
    return { items: filtered.slice(start, start + params.size), total: filtered.length };
  }
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '对账',
  exportPerm: 'ops:reconciliation:export',
  headers: ['对账ID', '日期', '渠道', '状态', '差额(分)', '未匹配笔数', '创建时间'],
  toRows: (rows) =>
    rows.map((row) => [
      row.reconId,
      row.reconDate || '',
      dictLabel('pay_channel', row.channel),
      dictLabel('reconciliation_status', row.status),
      finiteOrNull(row.diffCents) ?? '',
      finiteOrNull(row.unmatchedCount) ?? '',
      formatDateTime(row.createdAt)
    ])
};

function rowActions(_row: Row): CrudRowAction[] {
  return [{ key: 'detail', label: '详情', icon: View, type: 'primary' }];
}

function onAction({ key, row }: { key: string; row: Row }) {
  if (key === 'detail') void openDetail(row);
}

const mismatchBatchCount = computed(
  () =>
    crud.items.filter((row) => (row.unmatchedCount ?? 0) > 0 || row.status === 'MISMATCH').length
);
// 匹配数只数已确认为 0 未匹配且非差异的行；笔数缺失的行两边都不算，不假报匹配。
const matchedBatchCount = computed(
  () => crud.items.filter((row) => row.unmatchedCount === 0 && row.status !== 'MISMATCH').length
);

const visibleDetailLines = computed(() => {
  const lines = detail.value?.lines || [];
  return detailUnmatchedOnly.value ? lines.filter((l: Row) => !l.matched) : lines;
});

const amountOnlyMismatch = computed(() => {
  const s = detail.value?.summary;
  if (!s || s.status !== 'MISMATCH') return false;
  return finiteOrNull(s.diffCents) != null && s.diffCents !== 0 && s.unmatchedCount === 0;
});

function formatCents(cents: unknown) {
  return yuanText(cents); // 缺失显未统计，真实 0 仍 ¥0.00
}

function localDate(offsetDays = 0) {
  const now = new Date();
  now.setDate(now.getDate() + offsetDays);
  return new Date(now.getTime() - now.getTimezoneOffset() * 60000).toISOString().slice(0, 10);
}

/** B14 对账按 T+1：默认账期为昨天（此前默认今天，当天账单未齐必然对不平）。 */
function yesterday() {
  return localDate(-1);
}

/** B14 一键跑全部渠道（昨天）：逐渠道结果，一渠道失败不连坐。 */
async function runAllYesterday() {
  if (runningAll.value) return;
  runningAll.value = true;
  try {
    const date = yesterday();
    const results = await api.request<
      { channel: string; ok: boolean; message: string; result?: Row }[]
    >(AdminEndpoints.reconciliationRunAll(date), 'POST');
    const summary = results
      .map((r) =>
        r.ok
          ? `${dictLabel('pay_channel', r.channel)}：${dictLabel('reconciliation_status', r.result?.status)}`
          : `${dictLabel('pay_channel', r.channel)}：失败（${r.message}）`
      )
      .join('；');
    if (results.every((r) => r.ok)) ElMessage.success(`已跑 ${date} 全部渠道：${summary}`);
    else ElMessage.warning(`已跑 ${date}：${summary}`);
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '执行失败');
  } finally {
    runningAll.value = false;
  }
}

function rowClassName({ row }: { row: Row }) {
  return (row.unmatchedCount ?? 0) > 0 || row.status === 'MISMATCH' ? 'is-mismatch-row' : '';
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (channel.value) query.channel = channel.value;
  if (statusFilter.value) query.status = statusFilter.value;
  if (dateFilter.value) query.date = dateFilter.value;
  // keyword 也要进 URL：否则刷新/分享丢掉了「正在查哪一家/哪一笔」，运营只能重敲
  const kw = keyword.value.trim();
  if (kw) query.keyword = kw;
  router.replace({ query });
}

function search() {
  syncRouteQuery();
  void crud.search();
}

function reset() {
  channel.value = '';
  statusFilter.value = '';
  keyword.value = '';
  dateFilter.value = '';
  unmatchedOnly.value = false;
  syncRouteQuery();
  void crud.search();
}

function openRunDialog() {
  if (!runForm.date) runForm.date = yesterday();
  runDialog.value = true;
}

async function runRecon() {
  if (!runForm.date) {
    runForm.date = yesterday();
  }
  saving.value = true;
  try {
    const q = new URLSearchParams({
      date: runForm.date,
      channel: runForm.channel || 'WECHAT'
    });
    await api.request(AdminEndpoints.reconciliationRun(q), 'POST');
    runDialog.value = false;
    ElMessage.success('对账已执行');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '执行失败');
  } finally {
    saving.value = false;
  }
}

/** 详情抽屉代际：连点两行时旧响应不得覆盖（否则抽屉显示的是上一批次的明细） */
let detailSeq = 0;
async function openDetail(row: Row) {
  const seq = ++detailSeq;
  if (detail.value?.summary?.reconId !== row.reconId) {
    detail.value = null;
    detailHydrated.value = false;
  }
  detailOpen.value = true;
  try {
    const data = await api.request<Row>(AdminEndpoints.reconciliation(row.reconId), 'GET');
    if (seq !== detailSeq) return;
    detail.value = data;
  } catch (e) {
    if (seq !== detailSeq) return;
    ElMessage.error(e instanceof Error ? e.message : '详情加载失败');
    if (!detailHydrated.value) detail.value = null;
  } finally {
    if (seq === detailSeq) detailHydrated.value = true;
  }
}

function applyRouteQuery() {
  let changed = false;
  const qStatus = typeof route.query.status === 'string' ? route.query.status : '';
  if (qStatus !== statusFilter.value) {
    statusFilter.value = qStatus;
    changed = true;
  }
  const qChannel = typeof route.query.channel === 'string' ? route.query.channel : '';
  if (qChannel !== channel.value) {
    channel.value = qChannel;
    changed = true;
  }
  const qKeyword = typeof route.query.keyword === 'string' ? route.query.keyword : '';
  if (qKeyword !== keyword.value.trim()) {
    keyword.value = qKeyword;
    changed = true;
  }
  // date 深链（status=MISMATCH&date=reconDate&channel）；带任一深链参数时 date 缺席清残留，
  // 纯菜单直达（无 query）保留上次日期筛选
  if (
    'date' in route.query ||
    'status' in route.query ||
    'channel' in route.query ||
    'keyword' in route.query
  ) {
    const qDateRaw = typeof route.query.date === 'string' ? route.query.date.trim() : '';
    const qDate = /^\d{4}-\d{2}-\d{2}$/.test(qDateRaw) ? qDateRaw : '';
    if (qDate !== dateFilter.value) {
      dateFilter.value = qDate;
      changed = true;
    }
  }
  return changed;
}

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  await crud.search();
}

watch([keyword, statusFilter], () => {
  crud.page = 1;
});

watch(
  () => [route.query.status, route.query.channel, route.query.keyword, route.query.date] as const,
  () => {
    void reloadFromRouteQuery();
  }
);

onMounted(() => {
  runForm.date = yesterday();
  applyRouteQuery();
  syncRouteQuery();
  // 首查依赖路由筛选初始化（crud 已 autoLoad:false），此处显式首查
  void crud.load();
});
onActivated(() => {
  void reloadFromRouteQuery();
});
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
.title {
  font-weight: 600;
  font-size: var(--admin-font-size-title);
}
.hint {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
}
.page-card-head__actions {
  display: flex;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.t1-alert {
  margin: 0 0 var(--space-3);
}
.kpi-tags {
  display: flex;
  gap: var(--space-2);
  flex-wrap: wrap;
  align-items: center;
  margin: 0 0 var(--space-3);
}
.recon-cell {
  appearance: none;
  border: 0;
  padding: 0;
  margin: 0;
  background: transparent;
  display: grid;
  width: 100%;
  justify-items: center;
  gap: 2px;
  text-align: center;
  cursor: pointer;
  color: inherit;
  font: inherit;
  line-height: 1.35;
}
.recon-cell strong {
  color: var(--el-color-primary);
  font-weight: 650;
}
.recon-detail-pane {
  min-height: 160px;
}
.recon-diff-hint {
  margin-left: 6px;
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
.recon-error-text {
  color: var(--el-color-danger);
  word-break: break-all;
}
.recon-cell small {
  color: var(--el-text-color-secondary);
  font-family: inherit;
}
.recon-cell:hover strong {
  text-decoration: underline;
}
.is-mismatch {
  color: var(--el-color-danger);
  font-weight: 650;
}
:deep(.el-table .is-mismatch-row > td.el-table__cell) {
  background: color-mix(
    in srgb,
    var(--el-color-danger) 6%,
    var(--el-table-bg-color, #fff)
  ) !important;
}
.dialog-hint {
  margin: 0 0 var(--space-3);
  color: var(--layout-muted);
  line-height: 1.5;
}
</style>
