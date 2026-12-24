<template>
  <div class="page-fill">
    <el-card class="page-card report-page" shadow="never">
      <template #header>
        <div class="page-card-head">
          <div class="page-card-head__meta">
            <div class="page-card-head__title">
              <span class="title">审批待办</span>
              <span class="hint">勾选跨页保留；涉钱批量通过须二次确认</span>
            </div>
          </div>
          <div class="page-card-head__actions">
            <el-button
              v-hasPermi="['ops:approval:list']"
              type="primary"
              :disabled="!selectedSupported.length"
              @click="openBatchReview(true)"
            >
              批量通过{{ selectedSupported.length ? ` (${selectedSupported.length})` : '' }}
            </el-button>
            <el-button
              v-hasPermi="['ops:approval:list']"
              type="danger"
              plain
              :disabled="!selectedSupported.length"
              @click="openBatchReview(false)"
            >
              批量驳回
            </el-button>
          </div>
        </div>
      </template>

      <CrudTable :table="crud" row-key="taskId" selectable empty-text="暂无待审批事项">
        <el-table-column label="审批事项" min-width="260">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">{{ row.title }}</el-button>
            <div class="muted">{{ bizLabel(row.bizType) }} · 单号 {{ row.bizId }}</div>
          </template>
        </el-table-column>
        <el-table-column prop="nodeName" label="当前节点" min-width="130" />
        <el-table-column label="金额" width="150" align="right" class-name="col-money">
          <template #default="{ row }">
            <span v-if="row.amountCents != null">{{ yuanText(row.amountCents) }}</span>
            <span v-else class="muted">{{ row.amountText || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="关键字段" min-width="220">
          <template #default="{ row }">{{ row.keyFields || '点击标题查看详情' }}</template>
        </el-table-column>
        <el-table-column label="提交时间" width="170">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <el-table-column label="操作" width="170" align="center" class-name="col-action">
          <template #default="{ row }">
            <template v-if="isSupported(row)">
              <el-button
                v-hasPermi="['ops:approval:list']"
                size="small"
                type="primary"
                @click="openSingleReview(row, true)"
              >
                通过
              </el-button>
              <el-button
                v-hasPermi="['ops:approval:list']"
                size="small"
                type="danger"
                plain
                @click="openSingleReview(row, false)"
              >
                驳回
              </el-button>
            </template>
            <span v-else class="muted">业务页处理</span>
          </template>
        </el-table-column>
      </CrudTable>
    </el-card>

    <el-drawer v-model="detailVisible" title="审批详情" size="560px">
      <div v-loading="detailLoading">
        <template v-if="detailTask">
          <h3 class="detail-title">{{ detailTask.title }}</h3>
          <p class="muted">
            {{ bizLabel(detailTask.bizType) }} · 单号 {{ detailTask.bizId }} ·
            {{ detailTask.nodeName }}
          </p>
          <p v-if="detailTask.amountCents != null" class="detail-amount">
            金额 {{ yuanText(detailTask.amountCents) }}
          </p>
          <ul class="detail-lines">
            <li v-for="(line, i) in detailLines" :key="i">{{ line }}</li>
          </ul>
          <div v-if="isSupported(detailTask)" class="detail-actions">
            <el-button
              v-hasPermi="['ops:approval:list']"
              type="primary"
              @click="openSingleReview(detailTask, true)"
              >通过</el-button
            >
            <el-button
              v-hasPermi="['ops:approval:list']"
              type="danger"
              plain
              @click="openSingleReview(detailTask, false)"
            >
              驳回
            </el-button>
          </div>
        </template>
      </div>
    </el-drawer>

    <el-dialog
      v-model="reviewVisible"
      :title="reviewApprove ? '确认审批通过' : '确认审批驳回'"
      width="520px"
      destroy-on-close
    >
      <p>
        共 {{ reviewItems.length }} 单<template v-if="reviewMoneyCents > 0">
          ，涉钱合计 <strong>{{ yuanText(reviewMoneyCents) }}</strong></template
        >。
      </p>
      <ul class="detail-lines">
        <li v-for="item in reviewItems" :key="item.taskId">
          {{ item.title
          }}<template v-if="item.amountCents != null"> · {{ yuanText(item.amountCents) }}</template>
        </li>
      </ul>
      <el-form label-width="auto">
        <el-form-item :label="reviewApprove ? '审批备注（选填）' : '驳回备注（必填）'" required>
          <el-input
            v-model="reviewRemark"
            type="textarea"
            :rows="3"
            maxlength="500"
            show-word-limit
            :placeholder="reviewApprove ? '可填写通过说明' : '请填写驳回原因，提交人可见'"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="reviewVisible = false">取消</el-button>
        <el-button
          :type="reviewApprove ? 'primary' : 'danger'"
          :loading="reviewing"
          @click="submitReview"
        >
          {{ reviewApprove ? '确认通过' : '确认驳回' }}
        </el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import { displayLabel } from '@aicabinet/shared-dict';
import CrudTable from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';
import { yuanText } from '@/utils/display';
import type { AdminDynamicRow } from '@/types/admin-dynamic-row';

type ApprovalTask = {
  taskId: number;
  bizType: string;
  bizId: string;
  title: string;
  nodeName: string;
  createdAt?: string;
  /** 涉钱单据金额（整数分）；非涉钱或未知为 null */
  amountCents?: number | null;
  amountText?: string;
  keyFields?: string;
  detailLoaded?: boolean;
};

const SUPPORTED = new Set(['PURCHASE_ORDER', 'INVENTORY_ADJUSTMENT', 'WAREHOUSE_INBOUND']);
const isSupported = (row: ApprovalTask) => SUPPORTED.has(row.bizType) && !!row.bizId;
const bizLabel = (bizType?: string) => displayLabel('approval_biz_type', bizType, '审批事项');

/** 拉一单明细并回填金额/关键字段；失败抛错（盲批闭合：金额未知不许批量通过涉钱单） */
async function enrichTask(task: ApprovalTask): Promise<string[]> {
  if (task.bizType === 'PURCHASE_ORDER') {
    const detail = await api.request<AdminDynamicRow>(
      AdminEndpoints.purchaseOrder(task.bizId),
      'GET'
    );
    const lines = detail?.lines || [];
    if (!detail || !lines.length) throw new Error('采购单明细为空');
    const totalCents = lines.reduce(
      (sum: number, l: AdminDynamicRow) =>
        sum + Number(l.orderedQty || 0) * Number(l.unitCostCents || 0),
      0
    );
    const totalQty = lines.reduce(
      (sum: number, l: AdminDynamicRow) => sum + Number(l.orderedQty || 0),
      0
    );
    task.amountCents = totalCents;
    task.keyFields = `${detail.supplierName || detail.supplierId || '-'} · ${
      detail.warehouseName || detail.warehouseId || '-'
    } · ${lines.length} 行/${totalQty} 件`;
    task.detailLoaded = true;
    return [
      `供应商：${detail.supplierName || detail.supplierId || '-'}`,
      `仓库：${detail.warehouseName || detail.warehouseId || '-'}`,
      ...(detail.refNo ? [`参考单号：${detail.refNo}`] : []),
      ...lines.map(
        (l: AdminDynamicRow) =>
          `${l.skuId}：${l.orderedQty} × ${yuanText(l.unitCostCents)}${l.batchNo ? ` · 批次 ${l.batchNo}` : ''}`
      ),
      ...(detail.notes ? [`备注：${detail.notes}`] : [])
    ];
  }
  if (task.bizType === 'INVENTORY_ADJUSTMENT') {
    const rows = await api.request<AdminDynamicRow[]>(
      AdminEndpoints.inventoryAdjustmentDetail(task.bizId),
      'GET'
    );
    if (!rows?.length) throw new Error('盘盈调整明细为空');
    const delta = rows.reduce((sum, r) => sum + Number(r.delta || 0), 0);
    task.amountCents = null;
    task.amountText = `盘盈 ${delta} 件`;
    task.keyFields = `${rows.length} 个 SKU · 合计盘盈 ${delta} 件`;
    task.detailLoaded = true;
    return rows.map(
      (r) =>
        `${r.skuId}：台账 ${r.quantityBefore} → 目标 ${r.countedQuantity}（+${r.delta}）${
          r.reason ? `，原因：${r.reason}` : ''
        }`
    );
  }
  if (task.bizType === 'WAREHOUSE_INBOUND') {
    const detail = await api.request<AdminDynamicRow>(
      AdminEndpoints.warehouseInboundApprovalDetail(task.bizId),
      'GET'
    );
    if (!detail) throw new Error('入库审批明细为空');
    const lines = detail.lines || [];
    const totalQty =
      detail.kind === 'BIN_INBOUND'
        ? Number(detail.quantity || 0)
        : lines.reduce((sum: number, l: AdminDynamicRow) => sum + Number(l.quantity || 0), 0);
    task.amountCents = null;
    task.amountText = `入库 ${totalQty} 件`;
    task.keyFields = `仓库 ${detail.warehouseId}${detail.binCode ? ` · 货位 ${detail.binCode}` : ''} · ${totalQty} 件`;
    task.detailLoaded = true;
    return [
      `仓库：${detail.warehouseId}${detail.binCode ? ` · 货位：${detail.binCode}` : ''} · 状态：${detail.status}`,
      ...(detail.refNo ? [`来源/参考单号：${detail.refNo}`] : []),
      ...(detail.kind === 'BIN_INBOUND'
        ? [
            `${detail.skuId || '-'}：数量 ${detail.quantity ?? '-'}${detail.batchNo ? ` · 批次 ${detail.batchNo}` : ''}${detail.expiryDate ? ` · 到期 ${detail.expiryDate}` : ''}`
          ]
        : lines.map(
            (l: AdminDynamicRow) =>
              `${l.skuId}：数量 ${l.quantity}${l.batchNo ? ` · 批次 ${l.batchNo}` : ''}${l.expiryDate ? ` · 到期 ${l.expiryDate}` : ''}`
          )),
      ...(detail.notes ? [`备注：${detail.notes}`] : [])
    ];
  }
  task.detailLoaded = true;
  return ['该类型请到对应业务页查看详情并处理。'];
}

const crud = useCrudTable<ApprovalTask>({
  rowKey: (r) => r.taskId,
  // B11 底座：审批批量跨页保留勾选
  reserveSelection: true,
  errorMessage: '加载审批待办失败',
  fetchPage: async (params) => {
    const data = await api.request<AdminDynamicRow>(AdminEndpoints.approvalsInbox(100), 'GET');
    const all: ApprovalTask[] = data?.pendingTasks ?? [];
    const start = params.page * params.size;
    const items = all.slice(start, start + params.size);
    // 当前页金额/关键字段并发回填（失败不挡列表，批量通过时再拦截盲批）
    await Promise.all(
      items.filter(isSupported).map((task) =>
        enrichTask(task).catch(() => {
          task.keyFields = '明细加载失败，点击标题重试';
        })
      )
    );
    return { items, total: Number(data?.pendingTaskCount ?? all.length) };
  }
});

const selectedSupported = computed(() =>
  crud
    .pickSelected(crud.displayItems)
    .filter((r) => crud.selectedKeys.includes(r.taskId) && isSupported(r))
);

const detailVisible = ref(false);
const detailLoading = ref(false);
const detailTask = ref<ApprovalTask | null>(null);
const detailLines = ref<string[]>([]);

async function openDetail(row: ApprovalTask) {
  detailTask.value = row;
  detailLines.value = [];
  detailVisible.value = true;
  detailLoading.value = true;
  try {
    detailLines.value = await enrichTask(row);
  } catch (e) {
    detailLines.value = [errorMessage(e, '加载审批明细失败')];
  } finally {
    detailLoading.value = false;
  }
}

const reviewVisible = ref(false);
const reviewApprove = ref(true);
const reviewItems = ref<ApprovalTask[]>([]);
const reviewRemark = ref('');
const reviewing = ref(false);
const reviewMoneyCents = computed(() =>
  reviewItems.value.reduce((sum, r) => sum + (r.amountCents || 0), 0)
);

async function prepareReview(items: ApprovalTask[], approve: boolean) {
  const supported = items.filter(isSupported);
  if (!supported.length) {
    ElMessage.warning('所选事项不支持在此批量审批，请到业务页处理');
    return;
  }
  if (supported.length < items.length) {
    ElMessage.warning(`已排除 ${items.length - supported.length} 条不支持批量审批的事项`);
  }
  // 盲批闭合：涉钱（采购）金额未加载成功不许通过，先补拉明细
  for (const item of supported) {
    if (approve && item.bizType === 'PURCHASE_ORDER' && item.amountCents == null) {
      try {
        await enrichTask(item);
      } catch {
        ElMessage.error(`采购单 ${item.bizId} 明细加载失败，已取消审批（防盲批）`);
        return;
      }
    }
  }
  reviewItems.value = supported;
  reviewApprove.value = approve;
  reviewRemark.value = '';
  reviewVisible.value = true;
}

function openBatchReview(approve: boolean) {
  void prepareReview(selectedSupported.value, approve);
}

function openSingleReview(row: ApprovalTask, approve: boolean) {
  detailVisible.value = false;
  void prepareReview([row], approve);
}

async function submitReview() {
  const remark = reviewRemark.value.trim();
  if (!reviewApprove.value && !remark) {
    ElMessage.warning('驳回备注必填');
    return;
  }
  // 涉钱批量二次确认：核对单数与合计金额（整数分展示）
  if (reviewApprove.value && reviewMoneyCents.value > 0 && reviewItems.value.length > 1) {
    try {
      await ElMessageBox.confirm(
        `确认批量通过 ${reviewItems.value.length} 单，涉钱合计 ${yuanText(reviewMoneyCents.value)}？通过后按各单审批流继续流转/落账。`,
        '涉钱批量审批二次确认',
        { type: 'warning', confirmButtonText: '确认通过', cancelButtonText: '再检查一下' }
      );
    } catch {
      return;
    }
  }
  reviewing.value = true;
  try {
    const result = await api.request<AdminDynamicRow>(AdminEndpoints.approvalsBatchReview, 'POST', {
      approve: reviewApprove.value,
      remark: remark || undefined,
      items: reviewItems.value.map((r) => ({ bizType: r.bizType, bizId: r.bizId }))
    });
    const succeeded = Number(result?.succeeded ?? 0);
    const failed = Number(result?.failed ?? 0);
    if (failed > 0) {
      const firstFailure = (result?.results || []).find((r: AdminDynamicRow) => !r.ok);
      ElMessage.warning(
        `已处理 ${succeeded} 单，失败 ${failed} 单${firstFailure?.message ? `：${firstFailure.message}` : ''}`
      );
    } else {
      ElMessage.success(reviewApprove.value ? `已通过 ${succeeded} 单` : `已驳回 ${succeeded} 单`);
    }
    reviewVisible.value = false;
    crud.clearSelection();
    await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '审批失败'));
  } finally {
    reviewing.value = false;
  }
}
</script>

<style scoped>
.muted {
  color: var(--layout-muted, #64748b);
  font-size: 12px;
}
.detail-title {
  margin: 0 0 var(--space-2);
}
.detail-amount {
  font-weight: 700;
  font-size: 16px;
}
.detail-lines {
  margin: var(--space-3) 0;
  padding-left: 18px;
  line-height: 1.7;
}
.detail-actions {
  display: flex;
  gap: var(--space-2);
  margin-top: var(--space-4);
}
</style>
