<template>
  <el-dialog
    :model-value="transferDialog"
    title="新建仓间调拨（多 SKU 一单）"
    class="dialog-wide"
    destroy-on-close
    @update:model-value="emit('update:transferDialog', $event)"
  >
    <el-form label-width="auto">
      <div class="form-grid">
        <el-form-item label="调出仓" required>
          <el-select
            v-model="transferForm.fromWarehouseId"
            filterable
            style="width: 100%"
            @change="emit('fromWarehouseChange')"
          >
            <el-option
              v-for="w in warehouses"
              :key="w.warehouseId"
              :label="w.warehouseName || w.warehouseId"
              :value="w.warehouseId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="调入仓" required>
          <el-select
            v-model="transferForm.toWarehouseId"
            filterable
            style="width: 100%"
            placeholder="请选择调入仓"
          >
            <el-option
              v-for="w in warehouses"
              :key="'to-' + w.warehouseId"
              :label="w.warehouseName || w.warehouseId"
              :value="w.warehouseId"
              :disabled="w.warehouseId === transferForm.fromWarehouseId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="备注" class="span-2">
          <el-input v-model="transferForm.notes" type="textarea" :rows="2" />
        </el-form-item>
      </div>

      <div class="section-head">
        <strong>从调出仓库存勾选带入</strong>
        <span class="hint">SKU / 批次 / 效期 / 货位由库存带出，不再手输</span>
        <el-button
          size="small"
          type="primary"
          plain
          :disabled="!pickedStock.length"
          @click="onBringIn"
        >
          带入已选（{{ pickedStock.length }}）
        </el-button>
      </div>
      <el-table
        v-loading="fromStockLoading"
        :data="fromStockRows"
        max-height="220"
        stripe
        border
        :row-key="stockRowKey"
        @selection-change="pickedStock = $event"
      >
        <el-table-column type="selection" width="48" align="center" class-name="col-text" />
        <el-table-column label="商品" min-width="170">
          <template #default="{ row }">{{ skuName ? skuName(row.skuId) : row.skuId }}</template>
        </el-table-column>
        <el-table-column prop="batchNo" label="批次" min-width="130" />
        <el-table-column label="有效期" min-width="110" align="center" class-name="col-text">
          <template #default="{ row }">{{ String(row.expiryDate || '').slice(0, 10) }}</template>
        </el-table-column>
        <el-table-column label="货位" min-width="110">
          <template #default="{ row }">{{ row.binCode || row.binId }}</template>
        </el-table-column>
        <el-table-column
          prop="quantity"
          label="可用量"
          width="90"
          align="center"
          class-name="col-text"
        />
        <template #empty>
          <el-empty description="调出仓暂无货位库存" :image-size="56" />
        </template>
      </el-table>

      <div class="section-head">
        <strong>调拨明细（{{ transferForm.lines.length }} 行）</strong>
        <el-button size="small" link type="primary" @click="emit('addLine')">添加一行</el-button>
      </div>
      <el-table :data="transferForm.lines" stripe border>
        <el-table-column label="货位库存（选择带出 SKU/批次/效期）" min-width="300">
          <template #default="{ row }">
            <el-select
              :model-value="lineStockKey(row)"
              filterable
              style="width: 100%"
              placeholder="选择货位库存"
              @change="(key: string) => onLineStockChange(row, key)"
            >
              <el-option
                v-for="stock in fromStockRows"
                :key="stockRowKey(stock)"
                :label="stockLabel(stock)"
                :value="stockRowKey(stock)"
              />
            </el-select>
          </template>
        </el-table-column>
        <el-table-column label="SKU" min-width="120">
          <template #default="{ row }">{{ row.skuId || '—' }}</template>
        </el-table-column>
        <el-table-column label="批次" min-width="120">
          <template #default="{ row }">{{ row.batchNo || '—' }}</template>
        </el-table-column>
        <el-table-column label="有效期" width="120" align="center" class-name="col-text">
          <template #default="{ row }">{{ row.expiryDate || '—' }}</template>
        </el-table-column>
        <el-table-column label="数量" width="150">
          <template #default="{ row }">
            <el-input-number
              v-model="row.quantity"
              :min="1"
              :max="row.availableQty || undefined"
              controls-position="right"
            />
            <div v-if="row.availableQty" class="hint">可用 {{ row.availableQty }}</div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="72" align="center" class-name="col-action">
          <template #default="{ $index }">
            <el-button link type="danger" @click="emit('removeLine', $index)">删除</el-button>
          </template>
        </el-table-column>
      </el-table>
    </el-form>
    <template #footer>
      <el-button @click="emit('update:transferDialog', false)">取消</el-button>
      <el-button type="primary" :loading="saving" @click="emit('saveTransfer')">
        创建调拨单（{{ transferForm.lines.filter((l) => l.skuId).length }} 行）
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import type {
  TransferLineInput,
  WarehouseTransferRow
} from '@/composables/warehouse/useWarehouseTransfers';

const props = defineProps<{
  transferDialog: boolean;
  saving: boolean;
  warehouses: WarehouseTransferRow[];
  fromStockRows: WarehouseTransferRow[];
  fromStockLoading?: boolean;
  skuName?: (skuId?: string) => string;
}>();

const transferForm = defineModel<{
  fromWarehouseId: string;
  toWarehouseId: string;
  notes: string;
  lines: TransferLineInput[];
}>('transferForm', { required: true });

const emit = defineEmits<{
  'update:transferDialog': [value: boolean];
  fromWarehouseChange: [];
  addLine: [];
  removeLine: [index: number];
  bringInStock: [rows: WarehouseTransferRow[]];
  saveTransfer: [];
}>();

const pickedStock = ref<WarehouseTransferRow[]>([]);

function stockRowKey(row: WarehouseTransferRow): string {
  return `${row.binId ?? ''}|${row.skuId ?? ''}|${row.batchNo ?? ''}`;
}

function stockLabel(row: WarehouseTransferRow): string {
  const name = props.skuName ? props.skuName(String(row.skuId || '')) : row.skuId;
  return `${name} · 批次 ${row.batchNo || '-'} · 货位 ${row.binCode || row.binId} · 可用 ${row.quantity}`;
}

function lineStockKey(line: TransferLineInput): string {
  return line.fromBinId && line.skuId ? `${line.fromBinId}|${line.skuId}|${line.batchNo}` : '';
}

function onLineStockChange(line: TransferLineInput, key: string) {
  const stock = props.fromStockRows.find((r) => stockRowKey(r) === key);
  if (!stock) return;
  line.skuId = String(stock.skuId || '');
  line.batchNo = String(stock.batchNo || '');
  line.expiryDate = String(stock.expiryDate || '').slice(0, 10);
  line.fromBinId = (stock.binId as string | number | undefined) ?? null;
  line.availableQty = Number(stock.quantity) || null;
  if (!line.quantity || line.quantity > (line.availableQty || line.quantity)) {
    line.quantity = line.availableQty || 1;
  }
}

function onBringIn() {
  emit('bringInStock', pickedStock.value);
  pickedStock.value = [];
}
</script>

<style scoped>
.form-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 var(--space-4);
}
.span-2 {
  grid-column: 1 / -1;
}
.section-head {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  margin: var(--space-4) 0 var(--space-2);
}
.hint {
  color: var(--layout-muted, #64748b);
  font-size: 12px;
}
@media (max-width: 900px) {
  .form-grid {
    grid-template-columns: 1fr;
  }
}
</style>
