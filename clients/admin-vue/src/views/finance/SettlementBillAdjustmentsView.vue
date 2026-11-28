<script setup lang="ts">
import { onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';
import { centsToYuanDigits, yuanToCents } from '@/utils/display';
import CrudTable from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';

type Adjustment = {
  adjustmentId: number;
  adjustmentNo: string;
  sourceType: string;
  sourceId: string;
  grossDeltaCents: number;
  platformDeltaCents: number;
  merchantDeltaCents: number;
  reason: string;
  status: string;
  requestedBy?: number;
  reviewedBy?: number;
  reviewRemark?: string;
  audits?: { action: string; operatorId?: number; detail: string }[];
};

type Summary = {
  billNo: string;
  merchantId: string;
  billStatus: string;
  originalGrossCents: number;
  originalPlatformCents: number;
  originalMerchantCents: number;
  approvedGrossDeltaCents: number;
  approvedPlatformDeltaCents: number;
  approvedMerchantDeltaCents: number;
  netGrossCents: number;
  netPlatformCents: number;
  netMerchantCents: number;
  pendingCount: number;
  adjustments: Adjustment[];
};

const billNo = ref('');
const summary = ref<Summary | null>(null);
const loading = ref(false);
const saving = ref(false);
const dialog = ref(false);
const form = reactive({
  sourceType: 'MANUAL',
  sourceId: '',
  gross: '',
  platform: '',
  merchant: '',
  reason: '',
  remark: ''
});
let requestKey = '';

const statusText: Record<string, string> = {
  PENDING: '待审批',
  APPROVED: '已通过',
  REJECTED: '已驳回'
};

const crud = useCrudTable<Adjustment>({
  rowKey: (row) => row.adjustmentId,
  fetchPage: async () => summary.value?.adjustments ?? [],
  autoLoad: false
});

async function load() {
  if (!billNo.value.trim()) return ElMessage.warning('请输入月结单号');
  loading.value = true;
  try {
    summary.value = await api.request<Summary>(
      AdminEndpoints.settlementBillAdjustments(billNo.value.trim()),
      'GET'
    );
    await crud.load({ silent: true });
  } catch (error) {
    ElMessage.error(errorMessage(error, '月结调整单加载失败'));
  } finally {
    loading.value = false;
  }
}

function openCreate() {
  Object.assign(form, {
    sourceType: 'MANUAL',
    sourceId: '',
    gross: '',
    platform: '',
    merchant: '',
    reason: '',
    remark: ''
  });
  requestKey = `sba-${crypto.randomUUID()}`;
  dialog.value = true;
}

async function save() {
  if (
    !form.sourceId.trim() ||
    !form.reason.trim() ||
    !form.gross ||
    !form.platform ||
    !form.merchant
  ) {
    return ElMessage.warning('请完整填写来源、三项金额和原因');
  }
  const grossDeltaCents = yuanToCents(form.gross);
  const platformDeltaCents = yuanToCents(form.platform);
  const merchantDeltaCents = yuanToCents(form.merchant);
  if (grossDeltaCents === null || platformDeltaCents === null || merchantDeltaCents === null) {
    return ElMessage.warning('金额格式不正确');
  }
  if (platformDeltaCents + merchantDeltaCents !== grossDeltaCents) {
    return ElMessage.warning('毛额调整必须等于平台调整加商户调整');
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.settlementBillAdjustments(billNo.value.trim()), 'POST', {
      billNo: billNo.value.trim(),
      idempotencyKey: requestKey,
      sourceType: form.sourceType,
      sourceId: form.sourceId.trim(),
      grossDeltaCents,
      platformDeltaCents,
      merchantDeltaCents,
      reason: form.reason.trim(),
      remark: form.remark.trim() || null
    });
    dialog.value = false;
    ElMessage.success('调整单已创建，等待审批');
    await load();
  } catch (error) {
    ElMessage.error(errorMessage(error, '调整单创建失败'));
  } finally {
    saving.value = false;
  }
}

async function review(row: Adjustment, approve: boolean) {
  try {
    const { value } = await ElMessageBox.prompt(
      '请输入审批备注',
      approve ? '通过调整单' : '驳回调整单',
      {
        inputValidator: (value: string) => value.trim().length > 0 || '审批备注不能为空',
        inputErrorMessage: '审批备注不能为空',
        confirmButtonText: approve ? '通过' : '驳回',
        cancelButtonText: '取消'
      }
    );
    await api.request(
      AdminEndpoints.settlementBillAdjustmentReview(billNo.value.trim(), row.adjustmentId),
      'POST',
      { approve, remark: value.trim() }
    );
    ElMessage.success(approve ? '已通过' : '已驳回');
    await load();
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(errorMessage(error, '审批失败'));
    }
  }
}

onMounted(load);
</script>

<template>
  <div class="page">
    <div class="toolbar">
      <el-input
        v-model="billNo"
        placeholder="已确认月结单号，如 SB202609-M1"
        style="max-width: 360px"
      />
      <el-button type="primary" :loading="loading" @click="load">查询</el-button>
      <el-button :disabled="!summary" @click="openCreate">申请调整</el-button>
    </div>

    <template v-if="summary">
      <p class="meta">
        商户 {{ summary.merchantId }} · 账单状态 {{ summary.billStatus }} · 待审批
        {{ summary.pendingCount }} 笔
      </p>
      <table class="summary-table">
        <thead>
          <tr>
            <th>口径</th>
            <th>原账单（元）</th>
            <th>已审批调整（元）</th>
            <th>净额（元）</th>
          </tr>
        </thead>
        <tbody>
          <tr>
            <td>毛额</td>
            <td>{{ centsToYuanDigits(summary.originalGrossCents) }}</td>
            <td>{{ centsToYuanDigits(summary.approvedGrossDeltaCents) }}</td>
            <td>{{ centsToYuanDigits(summary.netGrossCents) }}</td>
          </tr>
          <tr>
            <td>平台</td>
            <td>{{ centsToYuanDigits(summary.originalPlatformCents) }}</td>
            <td>{{ centsToYuanDigits(summary.approvedPlatformDeltaCents) }}</td>
            <td>{{ centsToYuanDigits(summary.netPlatformCents) }}</td>
          </tr>
          <tr>
            <td>商户</td>
            <td>{{ centsToYuanDigits(summary.originalMerchantCents) }}</td>
            <td>{{ centsToYuanDigits(summary.approvedMerchantDeltaCents) }}</td>
            <td>{{ centsToYuanDigits(summary.netMerchantCents) }}</td>
          </tr>
        </tbody>
      </table>

      <CrudTable :table="crud" row-key="adjustmentId" :show-refresh="false" empty-text="暂无调整单">
        <el-table-column prop="adjustmentNo" label="调整单号" min-width="210" />
        <el-table-column prop="sourceType" label="来源" width="110" />
        <el-table-column prop="sourceId" label="来源单号" min-width="150" />
        <el-table-column label="商户调整（元）" width="140"
          ><template #default="{ row }">{{
            centsToYuanDigits(row.merchantDeltaCents)
          }}</template></el-table-column
        >
        <el-table-column prop="reason" label="原因" min-width="180" />
        <el-table-column label="状态" width="90"
          ><template #default="{ row }">{{
            statusText[row.status] || row.status
          }}</template></el-table-column
        >
        <el-table-column label="操作" width="150" fixed="right">
          <template #default="{ row }">
            <template v-if="row.status === 'PENDING'">
              <el-button link type="success" @click="review(row, true)">通过</el-button>
              <el-button link type="danger" @click="review(row, false)">驳回</el-button>
            </template>
            <span v-else>{{ row.reviewRemark || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column type="expand">
          <template #default="{ row }">
            <p>
              毛额调整：{{ centsToYuanDigits(row.grossDeltaCents) }} 元；平台调整：{{
                centsToYuanDigits(row.platformDeltaCents)
              }}
              元
            </p>
            <p v-for="(audit, index) in row.audits" :key="index">
              {{ audit.action }} · 操作人 {{ audit.operatorId ?? '系统' }} · {{ audit.detail }}
            </p>
          </template>
        </el-table-column>
      </CrudTable>
    </template>
    <el-empty v-else description="输入已确认月结单号后查询调整单" />

    <el-dialog v-model="dialog" title="申请月结调整" width="560px">
      <el-form label-width="110px">
        <el-form-item label="来源类型">
          <el-select v-model="form.sourceType"
            ><el-option label="人工调整" value="MANUAL" /><el-option
              label="退款冲正"
              value="REFUND" /><el-option label="补差" value="SUPPLEMENT"
          /></el-select>
        </el-form-item>
        <el-form-item label="来源单号"
          ><el-input v-model="form.sourceId" maxlength="160"
        /></el-form-item>
        <el-form-item label="毛额调整（元）"
          ><el-input v-model="form.gross" inputmode="decimal"
        /></el-form-item>
        <el-form-item label="平台调整（元）"
          ><el-input v-model="form.platform" inputmode="decimal"
        /></el-form-item>
        <el-form-item label="商户调整（元）"
          ><el-input v-model="form.merchant" inputmode="decimal"
        /></el-form-item>
        <el-form-item label="原因"
          ><el-input v-model="form.reason" type="textarea" maxlength="500"
        /></el-form-item>
        <el-form-item label="备注"
          ><el-input v-model="form.remark" type="textarea" maxlength="500"
        /></el-form-item>
      </el-form>
      <template #footer
        ><el-button @click="dialog = false">取消</el-button
        ><el-button type="primary" :loading="saving" @click="save">提交审批</el-button></template
      >
    </el-dialog>
  </div>
</template>

<style scoped>
.page {
  padding: 16px;
}
.toolbar {
  display: flex;
  gap: 12px;
  margin-bottom: 16px;
}
.meta {
  color: var(--el-text-color-secondary);
}
.summary-table {
  width: 100%;
  max-width: 760px;
  margin-bottom: 16px;
  border-collapse: collapse;
}
.summary-table th,
.summary-table td {
  padding: 10px 12px;
  border-bottom: 1px solid var(--el-border-color-lighter);
  text-align: left;
}
</style>
