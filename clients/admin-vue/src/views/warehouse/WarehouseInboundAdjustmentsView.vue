<template>
  <el-card class="page-card report-page" shadow="never" data-testid="inbound-adjustments-page">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >入库调整单<HelpTip
                content="手工入库 / 入库到货位的审批单据台账：待审单可在此查看明细并审批，通过后按提交快照落真实库存；历史单据按状态/类型/关键词服务端筛选，导出按已查询的筛选全量导出（上限 5000 条，超限会提示）。"
                aria-label="入库调整单说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-hasPermi="['ops:warehouse:export']" :loading="exporting" @click="exportAll">
            导出 CSV（同筛选全量）
          </el-button>
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="单号 / 摘要 / 仓库编号 / 货位"
          data-testid="wia-keyword-filter"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="状态">
        <el-select
          v-model="statusFilter"
          clearable
          placeholder="全部"
          style="width: 120px"
          @change="search"
        >
          <el-option label="待审批" value="PENDING" />
          <el-option label="已通过" value="APPROVED" />
          <el-option :label="dictLabel('approval_instance_status', 'REJECTED')" value="REJECTED" />
        </el-select>
      </el-form-item>
      <el-form-item label="类型">
        <el-select
          v-model="kindFilter"
          clearable
          placeholder="全部"
          style="width: 140px"
          @change="search"
        >
          <el-option label="手工入库" value="MANUAL_INBOUND" />
          <el-option label="入库到货位" value="BIN_INBOUND" />
        </el-select>
      </el-form-item>
      <el-form-item label="仓库编号">
        <el-input
          v-model="warehouseId"
          clearable
          placeholder="全部仓库"
          style="width: 150px"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <CrudTable
      :table="crud"
      pref-key="wia-list"
      row-key="docNo"
      :actions="rowActions"
      :action-width="190"
      actions-testid="wia"
      :empty-text="keyword.trim() ? `没有匹配「${keyword.trim()}」的入库调整单` : '暂无入库调整单'"
      @action="onAction"
    >
      <el-table-column prop="docNo" label="单号" min-width="170" class-name="col-text" />
      <el-table-column label="类型" width="120" align="center" class-name="col-status">
        <template #default="{ row }">{{ kindLabel(row.kind) }}</template>
      </el-table-column>
      <el-table-column prop="warehouseId" label="仓库" width="130" class-name="col-text" />
      <el-table-column prop="binCode" label="货位" width="110" class-name="col-text">
        <template #default="{ row }">{{ row.binCode || '—' }}</template>
      </el-table-column>
      <el-table-column prop="summary" label="摘要" min-width="220" class-name="col-text" />
      <el-table-column label="状态" width="100" align="center" class-name="col-status">
        <template #default="{ row }">
          <el-tag :type="statusTagType(row.status)" size="small">{{
            statusLabel(row.status)
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column label="提交时间" width="160" align="center" class-name="col-status">
        <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
      </el-table-column>
      <el-table-column label="处理时间" width="160" align="center" class-name="col-status">
        <template #default="{ row }">{{
          row.finishedAt ? formatTime(row.finishedAt) : '—'
        }}</template>
      </el-table-column>
      <el-table-column prop="approvalRemark" label="审批备注" min-width="140" class-name="col-text">
        <template #default="{ row }">{{ row.approvalRemark || '—' }}</template>
      </el-table-column>
    </CrudTable>

    <el-dialog v-model="detailVisible" title="入库调整单明细" width="640px">
      <div v-loading="detailLoading">
        <p v-if="detailLoading && !detail" class="muted">明细加载中…</p>
        <template v-if="detail">
          <el-descriptions :column="2" border>
            <el-descriptions-item label="单号">{{ detail.docNo }}</el-descriptions-item>
            <el-descriptions-item label="状态">{{
              statusLabel(detail.status)
            }}</el-descriptions-item>
            <el-descriptions-item label="类型">{{ kindLabel(detail.kind) }}</el-descriptions-item>
            <el-descriptions-item label="仓库 / 货位"
              >{{ detail.warehouseId }} / {{ detail.binCode || '—' }}</el-descriptions-item
            >
            <el-descriptions-item label="摘要" :span="2">{{
              detail.summary || '—'
            }}</el-descriptions-item>
            <el-descriptions-item v-if="detail.refNo" label="关联单号">{{
              detail.refNo
            }}</el-descriptions-item>
            <el-descriptions-item v-if="detail.notes" label="备注">{{
              detail.notes
            }}</el-descriptions-item>
            <el-descriptions-item v-if="detail.skuId" label="商品">{{
              detail.skuId
            }}</el-descriptions-item>
            <el-descriptions-item v-if="detail.quantity != null" label="数量">{{
              detail.quantity
            }}</el-descriptions-item>
            <el-descriptions-item v-if="detail.batchNo" label="批次">{{
              detail.batchNo
            }}</el-descriptions-item>
            <el-descriptions-item v-if="detail.expiryDate" label="效期">{{
              detail.expiryDate
            }}</el-descriptions-item>
          </el-descriptions>
          <CrudTable
            v-if="detail.lines?.length"
            :table="detailLinesCrud"
            pref-key="wia-detail-lines"
            :show-refresh="false"
            empty-text="暂无明细行"
            style="margin-top: 12px"
          >
            <el-table-column prop="skuId" label="商品编号" min-width="140" class-name="col-text" />
            <el-table-column
              prop="quantity"
              label="数量"
              width="90"
              align="center"
              class-name="col-status"
            />
            <el-table-column prop="batchNo" label="批次" min-width="120" class-name="col-text" />
            <el-table-column
              prop="expiryDate"
              label="效期"
              width="120"
              align="center"
              class-name="col-status"
            />
          </CrudTable>
        </template>
      </div>
      <template #footer>
        <el-button @click="detailVisible = false">关闭</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { CircleCheck, CircleClose, View } from '@element-plus/icons-vue';
import { dictLabel } from '@aicabinet/shared-dict';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import { downloadCsv } from '@/utils/csv';
import { useCrudTable } from '@/composables/useCrudTable';

type AdjustmentRow = {
  docNo: string;
  kind: string;
  warehouseId: string;
  binCode?: string | null;
  status: string;
  summary?: string | null;
  submitterId?: number | null;
  approverId?: number | null;
  approvalRemark?: string | null;
  createdAt?: string | null;
  finishedAt?: string | null;
};
type AdjustmentDetail = AdjustmentRow & {
  refNo?: string | null;
  notes?: string | null;
  lines?: Array<{ skuId: string; quantity: number; batchNo?: string; expiryDate?: string }>;
  skuId?: string | null;
  batchNo?: string | null;
  expiryDate?: string | null;
  quantity?: number | null;
};

const route = useRoute();
const queryText = (key: string, allowed: string[]) => {
  const raw = typeof route.query[key] === 'string' ? route.query[key].trim().toUpperCase() : '';
  return allowed.includes(raw) ? raw : '';
};
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
const statusFilter = ref(queryText('status', ['PENDING', 'APPROVED', 'REJECTED']));
const kindFilter = ref(queryText('kind', ['MANUAL_INBOUND', 'BIN_INBOUND']));
const warehouseId = ref(typeof route.query.warehouseId === 'string' ? route.query.warehouseId : '');

// 已生效筛选快照：导出只认它，不读未点查询的输入框活值
const appliedFilter = ref({ q: '', status: '', kind: '', warehouseId: '' });
function filterQuery(page: number, size: number, f = appliedFilter.value) {
  const q = new URLSearchParams({ page: String(page), size: String(size) });
  if (f.q) q.set('q', f.q);
  if (f.status) q.set('status', f.status);
  if (f.kind) q.set('kind', f.kind);
  if (f.warehouseId) q.set('warehouseId', f.warehouseId);
  return q;
}
const crud = useCrudTable<AdjustmentRow>({
  rowKey: (r) => r.docNo,
  fetchPage: (params) => {
    appliedFilter.value = {
      q: keyword.value.trim(),
      status: statusFilter.value,
      kind: kindFilter.value,
      warehouseId: warehouseId.value.trim()
    };
    return api.request<{ items: AdjustmentRow[]; total: number }>(
      AdminEndpoints.warehouseInboundAdjustments(filterQuery(params.page, params.size)),
      'GET'
    );
  },
  errorMessage: '入库调整单加载失败，请重试'
});

watch(
  () =>
    [route.query.status, route.query.kind, route.query.keyword, route.query.warehouseId] as const,
  () => {
    const nextStatus = queryText('status', ['PENDING', 'APPROVED', 'REJECTED']);
    const nextKind = queryText('kind', ['MANUAL_INBOUND', 'BIN_INBOUND']);
    const nextKeyword = typeof route.query.keyword === 'string' ? route.query.keyword : '';
    const nextWarehouse =
      typeof route.query.warehouseId === 'string' ? route.query.warehouseId : '';
    if (
      nextStatus === statusFilter.value &&
      nextKind === kindFilter.value &&
      nextKeyword === keyword.value &&
      nextWarehouse === warehouseId.value
    ) {
      return;
    }
    statusFilter.value = nextStatus;
    kindFilter.value = nextKind;
    keyword.value = nextKeyword;
    warehouseId.value = nextWarehouse;
    void crud.search();
  }
);

function search() {
  void crud.search();
}
function reset() {
  keyword.value = '';
  statusFilter.value = '';
  kindFilter.value = '';
  warehouseId.value = '';
  void crud.search();
}
function kindLabel(kind: string) {
  return kind === 'BIN_INBOUND'
    ? '入库到货位'
    : kind === 'MANUAL_INBOUND'
      ? '手工入库'
      : kind || '未知';
}
function statusLabel(status: string) {
  return status === 'PENDING'
    ? '待审批'
    : status === 'APPROVED'
      ? '已通过'
      : status === 'REJECTED'
        ? dictLabel('approval_instance_status', 'REJECTED')
        : status || '未知';
}
function statusTagType(status: string) {
  return status === 'APPROVED' ? 'success' : status === 'REJECTED' ? 'danger' : 'warning';
}
function formatTime(v?: string | null) {
  return v ? formatDateTimeMinute(v) : '—';
}

const exporting = ref(false);
async function exportAll() {
  if (exporting.value) return;
  exporting.value = true;
  const snapshot = { ...appliedFilter.value };
  try {
    const all: AdjustmentRow[] = [];
    let total = 0;
    for (let page = 0; page < 50; page += 1) {
      const data = await api.request<{ items: AdjustmentRow[]; total: number }>(
        AdminEndpoints.warehouseInboundAdjustments(filterQuery(page, 100, snapshot)),
        'GET'
      );
      total = Number(data.total) || 0;
      all.push(...(data.items || []));
      if (all.length >= total || !(data.items || []).length) break;
    }
    if (!all.length) {
      ElMessage.warning('当前筛选下暂无数据可导出');
      return;
    }
    if (all.length < total) {
      ElMessage.warning(`共 ${total} 条，仅导出前 ${all.length} 条（上限 5000）`);
    }
    downloadCsv(
      '入库调整单.csv',
      ['单号', '类型', '仓库', '货位', '摘要', '状态', '提交时间', '处理时间', '审批备注'],
      all.map((r) => [
        r.docNo,
        kindLabel(r.kind),
        r.warehouseId,
        r.binCode || '',
        r.summary || '',
        statusLabel(r.status),
        formatTime(r.createdAt),
        r.finishedAt ? formatTime(r.finishedAt) : '',
        r.approvalRemark || ''
      ])
    );
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '导出失败');
  } finally {
    exporting.value = false;
  }
}

const busyDocNo = ref('');
function rowActions(row: AdjustmentRow): CrudRowAction[] {
  const actions: CrudRowAction[] = [{ key: 'detail', label: '明细', icon: View, type: 'primary' }];
  if (row.status === 'PENDING') {
    const busy = busyDocNo.value === row.docNo;
    actions.push(
      {
        key: 'approve',
        label: '通过',
        icon: CircleCheck,
        type: 'success',
        perm: 'ops:warehouse:edit',
        disabled: busy
      },
      {
        key: 'reject',
        label: '驳回',
        icon: CircleClose,
        type: 'danger',
        perm: 'ops:warehouse:edit',
        disabled: busy
      }
    );
  }
  return actions;
}
function onAction({ key, row }: { key: string; row: AdjustmentRow }) {
  if (key === 'detail') void openDetail(row);
  else if (key === 'approve') void review(row, true);
  else if (key === 'reject') void review(row, false);
}

const detailVisible = ref(false);
const detailLoading = ref(false);
const detail = ref<AdjustmentDetail | null>(null);
// 明细行走 CrudTable（裸 el-table 门禁）；数据随详情接口一次返回，fetchPage 只读本地快照
const detailLinesCrud = useCrudTable<NonNullable<AdjustmentDetail['lines']>[number]>({
  rowKey: (r) => `${r.skuId}|${r.batchNo || ''}|${r.expiryDate || ''}`,
  autoLoad: false,
  fetchPage: () => Promise.resolve(detail.value?.lines || [])
});
let detailSeq = 0;
async function openDetail(row: AdjustmentRow) {
  const seq = ++detailSeq;
  detailVisible.value = true;
  detailLoading.value = true;
  detail.value = null;
  try {
    const data = await api.request<AdjustmentDetail>(
      AdminEndpoints.warehouseInboundApprovalDetail(row.docNo),
      'GET'
    );
    if (seq !== detailSeq) return;
    detail.value = data;
    await detailLinesCrud.search();
  } catch (e) {
    if (seq !== detailSeq) return;
    ElMessage.error(e instanceof Error ? e.message : '明细加载失败');
    detailVisible.value = false;
  } finally {
    if (seq === detailSeq) detailLoading.value = false;
  }
}

async function review(row: AdjustmentRow, approve: boolean) {
  if (busyDocNo.value) return;
  // busy 在拉明细/确认框前置位，防双击开两个确认框重复 POST
  busyDocNo.value = row.docNo;
  // 盲批闭合：先拉明细确认，拉不到取消审批（与审批待办同口径）
  let summary = row.summary || '';
  try {
    const d = await api.request<AdjustmentDetail>(
      AdminEndpoints.warehouseInboundApprovalDetail(row.docNo),
      'GET'
    );
    summary = d.summary || summary;
  } catch (e) {
    ElMessage.error(
      e instanceof Error ? `明细加载失败，已取消审批：${e.message}` : '明细加载失败，已取消审批'
    );
    busyDocNo.value = '';
    return;
  }
  let remark = '';
  try {
    const { value } = await ElMessageBox.prompt(
      `${approve ? '通过' : '驳回'}入库调整单 ${row.docNo}（${summary}）？${approve ? '通过后按提交快照落真实库存。' : ''}`,
      approve ? '审批通过' : '审批驳回',
      {
        type: approve ? 'warning' : 'error',
        inputPlaceholder: approve ? '审批备注（可选）' : '驳回原因（必填）',
        inputValidator: (v: string) => approve || !!v?.trim() || '驳回必须填写原因',
        confirmButtonText: approve ? '确认通过' : '确认驳回',
        cancelButtonText: '取消'
      }
    );
    remark = (value || '').trim();
  } catch {
    busyDocNo.value = '';
    return;
  }
  try {
    await api.request(AdminEndpoints.warehouseInboundApprovalReview(row.docNo), 'POST', {
      approve,
      remark: remark || undefined
    });
    ElMessage.success(
      approve ? '已通过并落库存' : dictLabel('approval_instance_status', 'REJECTED')
    );
    await crud.refresh();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '审批失败，请重试');
  } finally {
    busyDocNo.value = '';
  }
}
</script>

<style scoped>
.muted {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
</style>
