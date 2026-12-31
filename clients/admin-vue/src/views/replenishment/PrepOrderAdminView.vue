<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >备货单管理<HelpTip
                content="商户备货单运营视图：待确认=待锁定（DRAFT），已生成=已锁定（LOCKED）；可查看详情、批量修改待确认单商品、按当前筛选导出。"
                aria-label="备货单管理说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-hasPermi="['ops:prep-order:edit']"
            type="primary"
            plain
            :disabled="!crud.hasSelection"
            @click="openBatchDialog"
          >
            批量修改商品
          </el-button>
          <el-button
            v-hasPermi="['ops:prep-order:export']"
            title="按当前状态页签 + 关键词导出全部筛选结果（不受勾选影响）"
            @click="onExport"
          >
            导出当前筛选结果
          </el-button>
        </div>
      </div>
    </template>

    <el-tabs v-model="status" class="status-tabs" @tab-change="onStatusChange">
      <el-tab-pane label="待确认" name="DRAFT" />
      <el-tab-pane label="已生成" name="LOCKED" />
      <el-tab-pane label="已完成" name="COMPLETED" />
      <el-tab-pane label="已撤销" name="CANCELLED" />
    </el-tabs>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="备货单号 / 柜机编号·名称 / 商户编号·名称 / 任务号 / 备注"
          @keyup.enter="search"
          @clear="search"
        />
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
          row-key="prepOrderId"
          selectable
          :actions="rowActions"
          :action-width="80"
          actions-testid="prep-order"
          :empty-text="keyword.trim() ? '无匹配备货单，请调整关键词' : '暂无备货单'"
          @action="onAction"
        >
          <el-table-column prop="prepOrderId" label="备货单号" width="100" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-id">{{ row.prepOrderId }}</span>
            </template>
          </el-table-column>
          <el-table-column label="柜机" min-width="180" class-name="col-text">
            <template #default="{ row }">
              <div>{{ row.deviceName || row.deviceId }}</div>
              <small class="muted">{{ row.deviceId }}</small>
            </template>
          </el-table-column>
          <el-table-column label="商户" min-width="150" class-name="col-text">
            <template #default="{ row }">
              <div>{{ row.merchantName || row.merchantId || '未关联' }}</div>
              <small v-if="row.merchantId" class="muted">{{ row.merchantId }}</small>
            </template>
          </el-table-column>
          <el-table-column label="状态" width="100" align="center" class-name="col-status">
            <template #default="{ row }">
              <el-tag :type="statusTagType(row.status)" size="small">
                {{ statusLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="商品" width="90" align="center" class-name="col-status">
            <template #default="{ row }">{{ row.itemCount }} 种</template>
          </el-table-column>
          <el-table-column label="建议 / 确认" width="120" align="center" class-name="col-status">
            <template #default="{ row }">{{ row.suggestUnits }} / {{ row.confirmUnits }}</template>
          </el-table-column>
          <el-table-column label="生成时间" width="170" align="center" class-name="col-status">
            <template #default="{ row }">{{
              formatDateTimeMinute(row.generatedAt) || '—'
            }}</template>
          </el-table-column>
          <el-table-column label="锁定 / 撤销 / 完成" width="190" class-name="col-text">
            <template #default="{ row }">
              <div v-if="row.lockedAt">锁定：{{ formatDateTimeMinute(row.lockedAt) }}</div>
              <div v-if="row.cancelledAt">撤销：{{ formatDateTimeMinute(row.cancelledAt) }}</div>
              <div v-if="row.completedAt">完成：{{ formatDateTimeMinute(row.completedAt) }}</div>
              <span v-if="!row.lockedAt && !row.cancelledAt && !row.completedAt" class="muted"
                >—</span
              >
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog v-model="detailVisible" title="备货单详情" destroy-on-close width="980px">
      <div v-loading="detailLoading">
        <InlineNotice
          v-if="detailError"
          type="error"
          :closable="false"
          show-icon
          :title="detailError"
        />
        <template v-else-if="detail">
          <el-descriptions :column="3" border size="small">
            <el-descriptions-item label="备货单号">{{ detail.prepOrderId }}</el-descriptions-item>
            <el-descriptions-item label="状态">
              <el-tag :type="statusTagType(detail.status)" size="small">{{
                statusLabel(detail.status)
              }}</el-tag>
            </el-descriptions-item>
            <el-descriptions-item label="生成时间">{{
              formatDateTimeMinute(detail.generatedAt) || '—'
            }}</el-descriptions-item>
            <el-descriptions-item label="柜机"
              >{{ detail.deviceName }}（{{ detail.deviceId }}）</el-descriptions-item
            >
            <el-descriptions-item label="商户">{{
              detail.merchantName || detail.merchantId || '未关联'
            }}</el-descriptions-item>
            <el-descriptions-item label="地址">{{
              detail.deviceAddress || '—'
            }}</el-descriptions-item>
            <el-descriptions-item label="补货任务">{{ detail.taskId || '—' }}</el-descriptions-item>
            <el-descriptions-item label="出库单">{{
              detail.outboundId || '—'
            }}</el-descriptions-item>
            <el-descriptions-item label="备注">{{ detail.remark || '—' }}</el-descriptions-item>
          </el-descriptions>
          <div class="table-scroll detail-table">
            <div class="table-scroll-inner">
              <CrudTable :table="detailItemCrud" empty-text="暂无商品明细">
                <el-table-column prop="skuId" label="SKU" width="120" class-name="col-text" />
                <el-table-column label="商品" min-width="150" class-name="col-text">
                  <template #default="{ row }">
                    <div>{{ row.skuName }}</div>
                    <small v-if="row.barcode" class="muted">条码 {{ row.barcode }}</small>
                  </template>
                </el-table-column>
                <el-table-column
                  label="当前 / 上次"
                  width="110"
                  align="center"
                  class-name="col-status"
                >
                  <template #default="{ row }"
                    >{{ row.currentQty }} / {{ row.lastRestockQty ?? '—' }}</template
                  >
                </el-table-column>
                <el-table-column
                  prop="capacity"
                  label="容量"
                  width="80"
                  align="center"
                  class-name="col-status"
                />
                <el-table-column
                  prop="suggestQty"
                  label="建议"
                  width="80"
                  align="center"
                  class-name="col-status"
                />
                <el-table-column
                  prop="confirmQty"
                  label="确认"
                  width="80"
                  align="center"
                  class-name="col-status"
                />
                <el-table-column label="核对" width="80" align="center" class-name="col-status">
                  <template #default="{ row }">
                    <el-tag :type="row.checked ? 'success' : 'info'" size="small">
                      {{ row.checked ? '已核对' : '未核对' }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="包装" width="100" align="center" class-name="col-status">
                  <template #default="{ row }">{{ row.packQty }} {{ row.unit || '件' }}</template>
                </el-table-column>
              </CrudTable>
            </div>
          </div>
        </template>
      </div>
      <template #footer>
        <el-button @click="closeDetail">关闭</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="batchVisible" title="批量修改备货单商品" destroy-on-close width="560px">
      <InlineNotice
        type="warning"
        :closable="false"
        show-icon
        :title="`仅修改待确认（DRAFT）备货单；已选 ${batchOrderIds.length} 张。锁定/完成/撤销单据会逐单返回失败原因。`"
        class="batch-notice"
      />
      <el-form label-position="top">
        <el-form-item label="操作">
          <el-radio-group v-model="batchAction">
            <el-radio-button value="SET_CONFIRM_QTY">设置确认数量</el-radio-button>
            <el-radio-button value="REMOVE">移除商品</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item label="商品 SKU（多个用逗号分隔）">
          <el-input
            v-model="batchSkuIds"
            type="textarea"
            :rows="3"
            placeholder="例如：SKU001,SKU002"
          />
        </el-form-item>
        <el-form-item v-if="batchAction === 'SET_CONFIRM_QTY'" label="确认数量（0~1000）">
          <el-input-number v-model="batchConfirmQty" :min="0" :max="1000" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="batchVisible = false">取消</el-button>
        <el-button type="primary" :loading="batchSaving" @click="submitBatch">提交</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { View } from '@element-plus/icons-vue';
import { ElMessage } from 'element-plus';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import { api, downloadAuthFile } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import InlineNotice from '@/components/InlineNotice.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useAuthStore } from '@/stores/auth';
import { notifyExportResult } from '@/utils/export-result';
import { csvFileName } from '@/utils/csv';
import { errorMessage } from '@/utils/error-message';

interface PrepOrderRow {
  prepOrderId: number;
  deviceId: string;
  deviceName?: string;
  merchantId?: string;
  merchantName?: string;
  status: string;
  generatedAt?: string;
  lockedAt?: string | null;
  cancelledAt?: string | null;
  completedAt?: string | null;
  taskId?: number | null;
  outboundId?: number | null;
  itemCount: number;
  suggestUnits: number;
  confirmUnits: number;
  remark?: string;
}

interface PrepOrderItem {
  itemId: number;
  skuId: string;
  skuName: string;
  barcode?: string;
  currentQty: number;
  lastRestockQty?: number | null;
  capacity: number;
  suggestQty: number;
  confirmQty: number;
  checked: boolean;
  packQty: number;
  unit?: string;
}

interface PrepOrderDetail extends PrepOrderRow {
  deviceAddress?: string;
  items: PrepOrderItem[];
}

interface BatchResult {
  updatedOrders: number;
  updatedItems: number;
  results: Array<{ prepOrderId: number; ok: boolean; message: string; affectedItems: number }>;
}

const STATUS_LABELS: Record<string, string> = {
  DRAFT: '待确认',
  LOCKED: '已生成',
  COMPLETED: '已完成',
  CANCELLED: '已撤销'
};

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const status = ref('DRAFT');
const keyword = ref('');

function statusLabel(value: string) {
  return STATUS_LABELS[value] || value;
}

function statusTagType(value: string): 'warning' | 'success' | 'info' | 'danger' {
  if (value === 'DRAFT') return 'warning';
  if (value === 'LOCKED') return 'success';
  if (value === 'CANCELLED') return 'danger';
  return 'info';
}

function listQuery(page?: number, size?: number) {
  const q = new URLSearchParams();
  q.set('status', status.value);
  if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
  if (page != null) q.set('page', String(page));
  if (size != null) q.set('size', String(size));
  return q;
}

const crud = useCrudTable<PrepOrderRow>({
  rowKey: (row) => row.prepOrderId,
  autoLoad: false,
  errorMessage: '备货单加载失败',
  fetchPage: async (params) => {
    const data = await api.request<{ items: PrepOrderRow[]; total: number }>(
      AdminEndpoints.prepOrdersList(listQuery(params.page, params.size)),
      'GET'
    );
    return { items: data.items || [], total: data.total };
  }
});

function rowActions(): CrudRowAction[] {
  return [{ key: 'detail', label: '详情', icon: View, type: 'primary' }];
}

function onAction({ key, row }: { key: string; row: PrepOrderRow }) {
  if (key === 'detail') void openDetail(row.prepOrderId);
}

function search() {
  void crud.load({ resetPage: true });
}

function reset() {
  keyword.value = '';
  void crud.load({ resetPage: true });
}

function onStatusChange() {
  void crud.load({ resetPage: true });
}

async function onExport() {
  const file = csvFileName(`备货单-${statusLabel(status.value)}`);
  notifyExportResult(await downloadAuthFile(AdminEndpoints.prepOrdersExport(listQuery()), file));
}

const detailVisible = ref(false);
const detailLoading = ref(false);
const detailError = ref('');
const detail = ref<PrepOrderDetail | null>(null);
const detailItemCrud = useCrudTable<PrepOrderItem>({
  rowKey: (row) => row.itemId,
  autoLoad: false,
  errorMessage: '备货单明细加载失败',
  fetchPage: async () => ({
    items: detail.value?.items || [],
    total: detail.value?.items.length || 0
  })
});
let loadingDetailId = 0;

async function loadDetail(id: number, syncQuery = true) {
  detailVisible.value = true;
  detailLoading.value = true;
  detailError.value = '';
  const seq = ++loadingDetailId;
  try {
    detail.value = await api.request<PrepOrderDetail>(AdminEndpoints.prepOrder(id), 'GET');
    await detailItemCrud.load({ resetPage: true });
    if (syncQuery && String(route.query.prepOrderId || '') !== String(id)) {
      router.replace({ query: { ...route.query, prepOrderId: String(id) } });
    }
  } catch (e) {
    if (seq === loadingDetailId) detailError.value = errorMessage(e, '备货单详情加载失败');
  } finally {
    if (seq === loadingDetailId) detailLoading.value = false;
  }
}

async function openDetail(id: number) {
  await loadDetail(id);
}

function closeDetail() {
  detailVisible.value = false;
  detail.value = null;
  if (route.query.prepOrderId) {
    const query = { ...route.query };
    delete query.prepOrderId;
    router.replace({ query });
  }
}

watch(
  () => route.query.prepOrderId,
  (value) => {
    const id = Number(value);
    if (Number.isFinite(id) && id > 0 && detail.value?.prepOrderId !== id) {
      void loadDetail(id, false);
    }
  }
);

const batchVisible = ref(false);
const batchSaving = ref(false);
const batchAction = ref('SET_CONFIRM_QTY');
const batchSkuIds = ref('');
const batchConfirmQty = ref(1);
const batchOrderIds = ref<number[]>([]);

function openBatchDialog() {
  batchOrderIds.value = crud.selectedRows.map((row) => row.prepOrderId);
  if (!batchOrderIds.value.length) return;
  batchVisible.value = true;
}

async function submitBatch() {
  const skuIds = batchSkuIds.value
    .split(/[,，\n]/)
    .map((s) => s.trim())
    .filter(Boolean);
  if (!skuIds.length) {
    ElMessage.warning('请填写商品 SKU');
    return;
  }
  batchSaving.value = true;
  try {
    const result = await api.request<BatchResult>(
      AdminEndpoints.prepOrdersBatchUpdateItems,
      'POST',
      {
        prepOrderIds: batchOrderIds.value,
        action: batchAction.value,
        skuIds,
        confirmQty: batchAction.value === 'SET_CONFIRM_QTY' ? batchConfirmQty.value : null
      }
    );
    const failed = result.results.filter((r) => !r.ok);
    ElMessage.success(
      `已更新 ${result.updatedOrders} 张、${result.updatedItems} 项${failed.length ? `，${failed.length} 张未修改（状态非待确认）` : ''}`
    );
    batchVisible.value = false;
    await crud.refresh();
  } finally {
    batchSaving.value = false;
  }
}

onMounted(async () => {
  const qStatus = String(route.query.status || '').toUpperCase();
  if (qStatus && STATUS_LABELS[qStatus]) status.value = qStatus;
  keyword.value = String(route.query.keyword || '');
  const focusId = Number(route.query.prepOrderId);
  if (Number.isFinite(focusId) && focusId > 0) await loadDetail(focusId, false);
  await crud.load({ resetPage: true });
});
</script>

<style scoped>
.detail-table {
  margin-top: var(--space-3);
}
.batch-notice {
  margin-bottom: var(--space-3);
}
</style>
