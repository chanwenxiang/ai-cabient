<template>
  <el-dialog
    :model-value="stocktakeDialog"
    title="新建盘点"
    destroy-on-close
    @update:model-value="emit('update:stocktakeDialog', $event)"
  >
    <el-form label-width="auto">
      <el-form-item label="仓库" required>
        <el-select v-model="stocktakeForm.warehouseId" filterable style="width: 100%">
          <el-option
            v-for="w in activeWarehouses"
            :key="w.warehouseId"
            :label="w.warehouseName"
            :value="w.warehouseId"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="盘点模式">
        <el-radio-group v-model="stocktakeForm.mode">
          <el-radio value="OPEN">明盘（预填账面数）</el-radio>
          <el-radio value="BLIND">盲盘（实盘留空）</el-radio>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="备注"
        ><el-input v-model="stocktakeForm.notes" maxlength="200"
      /></el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="emit('update:stocktakeDialog', false)">取消</el-button>
      <el-button type="primary" :loading="saving" @click="emit('saveStocktake')">创建</el-button>
    </template>
  </el-dialog>

  <el-dialog
    :model-value="stocktakeDetailDialog"
    :title="`盘点单 ${stocktakeDetail.stocktakeNo || ''}`"
    class="dialog-wide"
    destroy-on-close
    @update:model-value="emit('update:stocktakeDetailDialog', $event)"
  >
    <el-form inline class="filter-bar filter-bar--compact" @submit.prevent>
      <el-form-item label="仓库">{{
        stocktakeDetail.warehouseName || stocktakeDetail.warehouseId || '未登记仓库'
      }}</el-form-item>
      <el-form-item label="模式">{{ stocktakeModeText(stocktakeDetail.mode) }}</el-form-item>
      <el-form-item label="状态">
        <el-tag :type="stocktakeStatusType(stocktakeDetail.status)" size="small">
          {{ stocktakeStatusText(stocktakeDetail.status) }}
        </el-tag>
      </el-form-item>
      <el-form-item label="账面件数">{{ stocktakeDetail.bookQty ?? '未统计' }}</el-form-item>
      <el-form-item label="实盘件数">{{ countedHeaderText }}</el-form-item>
      <el-form-item label="剩余差异件数">
        <b>{{ stocktakeDetail.diffQty ?? '未统计' }}</b>
      </el-form-item>
      <el-form-item label="剩余差异行数">{{
        stocktakeDetail.diffLineCount ?? '未统计'
      }}</el-form-item>
      <el-form-item v-if="stocktakeDetail.notes" label="备注">{{
        stocktakeDetail.notes
      }}</el-form-item>
    </el-form>
    <el-table
      :data="stocktakeDetail.lines || []"
      size="small"
      border
      max-height="420"
      class="line-table"
    >
      <el-table-column label="商品" min-width="170">
        <template #default="{ row }">{{ row.skuName || row.skuId || '未登记商品' }}</template>
      </el-table-column>
      <el-table-column prop="binCode" label="货位" min-width="100">
        <template #default="{ row }">{{ row.binCode || '无货位历史库存' }}</template>
      </el-table-column>
      <el-table-column label="批次" min-width="130">
        <template #default="{ row }">{{ row.batchNo || '未登记批次' }}</template>
      </el-table-column>
      <el-table-column label="生产日期" min-width="110">
        <template #default="{ row }">{{ row.productionDate || '未登记' }}</template>
      </el-table-column>
      <el-table-column label="到期日" min-width="110">
        <template #default="{ row }">{{ row.expiryDate || '未登记' }}</template>
      </el-table-column>
      <el-table-column
        prop="bookQty"
        label="账面"
        min-width="70"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      />
      <el-table-column
        label="实盘"
        min-width="130"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">
          <el-input-number
            v-if="canEdit && ['DRAFT', 'IN_PROGRESS'].includes(stocktakeDetail.status)"
            v-model="row.countedQty"
            :min="0"
            :precision="0"
            :step="1"
            size="small"
            controls-position="right"
          />
          <span v-else>{{ row.countedQty ?? '未录入' }}</span>
        </template>
      </el-table-column>
      <el-table-column
        label="差异"
        min-width="80"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">{{
          row.countedQty == null ? '未录入' : row.diffQty
        }}</template>
      </el-table-column>
      <el-table-column label="差异原因" min-width="150">
        <template #default="{ row }">
          <el-select
            v-if="
              canEdit &&
              ['DRAFT', 'IN_PROGRESS'].includes(stocktakeDetail.status) &&
              row.countedQty != null &&
              row.countedQty !== row.bookQty
            "
            v-model="row.diffReason"
            clearable
            placeholder="未分类"
            size="small"
            style="width: 100%"
          >
            <el-option
              v-for="o in diffReasonOptions(row)"
              :key="o.value"
              :label="o.label"
              :value="o.value"
            />
          </el-select>
          <span v-else>{{ diffReasonText(row.diffReason) }}</span>
        </template>
      </el-table-column>
      <el-table-column label="备注" min-width="140">
        <template #default="{ row }">
          <el-input
            v-if="canEdit && ['DRAFT', 'IN_PROGRESS'].includes(stocktakeDetail.status)"
            v-model="row.notes"
            size="small"
            maxlength="200"
            placeholder="备注"
          />
          <span v-else>{{ row.notes || '—' }}</span>
        </template>
      </el-table-column>
      <el-table-column
        label="状态"
        min-width="100"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">
          <el-tag :type="stocktakeLineStatusType(row.status)" size="small">
            {{ stocktakeLineStatusText(row.status) }}
          </el-tag>
        </template>
      </el-table-column>
    </el-table>
    <template #footer>
      <el-button @click="emit('update:stocktakeDetailDialog', false)">关闭</el-button>
      <template v-if="canEdit && ['DRAFT', 'IN_PROGRESS'].includes(stocktakeDetail.status)">
        <el-button type="primary" :loading="saving" @click="emit('saveStocktakeLines')"
          >保存实盘</el-button
        >
        <el-button type="success" :loading="saving" @click="emit('completeStocktake')"
          >完成盘点</el-button
        >
        <el-button :loading="saving" @click="emit('cancelStocktake')">取消盘点</el-button>
      </template>
      <el-select
        v-if="canEdit && stocktakeDetail.status === 'COMPLETED' && hasLossLines"
        v-model="responsibleParty"
        placeholder="盘亏责任方（必填）"
        style="width: 200px"
      >
        <el-option
          v-for="p in RESPONSIBLE_PARTIES"
          :key="p.value"
          :label="p.label"
          :value="p.value"
        />
      </el-select>
      <el-button
        v-if="
          canEdit &&
          stocktakeDetail.status === 'COMPLETED' &&
          (stocktakeDetail.diffLineCount ?? 0) > 0
        "
        type="warning"
        :loading="saving"
        @click="onAdjust"
        >复盘调整</el-button
      >
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import type { WarehouseStocktakeRow } from '@/composables/warehouse/useWarehouseStocktakes';

const RESPONSIBLE_PARTIES = [
  { value: 'MERCHANT', label: '商户' },
  { value: 'SUPPLIER', label: '供应商' },
  { value: 'LOGISTICS', label: '物流' },
  { value: 'NONE', label: '无责任方（自然损耗）' },
  { value: 'UNDETERMINED', label: '待认定' }
];
const responsibleParty = ref('');
const props = defineProps<{
  stocktakeDialog: boolean;
  stocktakeDetailDialog: boolean;
  saving: boolean;
  stocktakeDetail: WarehouseStocktakeRow;
  activeWarehouses: WarehouseStocktakeRow[];
  stocktakeModeText: (mode: string) => string;
  stocktakeStatusText: (code: string) => string;
  stocktakeStatusType: (code: string) => string;
  stocktakeLineStatusText: (code: string) => string;
  stocktakeLineStatusType: (code: string) => string;
  /** 只读账号可看详情但不可写；未传时按可编辑（兼容旧调用方，后端仍判权）。 */
  canWarehouseEdit?: boolean;
}>();
const canEdit = computed(() => props.canWarehouseEdit !== false);
// 责任方选择不跨单残留
watch(
  () => props.stocktakeDetail.stocktakeId,
  () => {
    responsibleParty.value = '';
  }
);
const LOSS_REASONS = [
  { value: 'NORMAL_SHRINKAGE', label: '正常损耗' },
  { value: 'MISENTRY', label: '错记' },
  { value: 'HANDLING_DAMAGE', label: '搬运破损' },
  { value: 'SUSPECTED_THEFT', label: '疑似丢失/失窃' },
  { value: 'OTHER', label: '其他' }
];
const GAIN_REASONS = [
  { value: 'MISENTRY_GAIN', label: '错记（少记）' },
  { value: 'UNRECORDED_RETURN', label: '退货未登记' },
  { value: 'SKU_MIXUP', label: '串货' },
  { value: 'OTHER', label: '其他' }
];
function diffReasonOptions(row: WarehouseStocktakeRow) {
  return Number(row.countedQty ?? 0) < Number(row.bookQty ?? 0) ? LOSS_REASONS : GAIN_REASONS;
}
function diffReasonText(code?: string | null) {
  if (!code) return '未分类';
  return [...LOSS_REASONS, ...GAIN_REASONS].find((o) => o.value === code)?.label || code;
}
const countedHeaderText = computed(() => {
  const d = props.stocktakeDetail;
  if (['DRAFT', 'IN_PROGRESS'].includes(String(d.status || ''))) {
    const lines = (d.lines || []) as Array<{ countedQty?: number | null }>;
    const done = lines.filter((l) => l.countedQty != null).length;
    return `已录 ${done}/${lines.length} 行`;
  }
  return d.countedQty ?? '未统计';
});

const stocktakeForm = defineModel<WarehouseStocktakeRow>('stocktakeForm', { required: true });
const emit = defineEmits<{
  'update:stocktakeDialog': [value: boolean];
  'update:stocktakeDetailDialog': [value: boolean];
  saveStocktake: [];
  saveStocktakeLines: [];
  completeStocktake: [];
  cancelStocktake: [];
  adjustStocktake: [responsibleParty?: string];
}>();
const hasLossLines = computed(() =>
  ((props.stocktakeDetail.lines || []) as Array<{ diffQty?: number }>).some(
    (l) => Number(l.diffQty ?? 0) < 0
  )
);
function onAdjust() {
  if (hasLossLines.value && !responsibleParty.value) {
    ElMessage.warning('存在盘亏行，必须选择责任方（可填待认定）');
    return;
  }
  emit('adjustStocktake', responsibleParty.value || undefined);
}
</script>

<style scoped>
.hidden-input {
  display: none;
}
.filter-bar--compact {
  margin-bottom: var(--space-3);
}
.line-table {
  width: 100%;
}
</style>
