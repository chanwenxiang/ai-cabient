<script setup lang="ts">
import type { AdminDynamicRow } from '@/types/admin-dynamic-row';
import { yuanText } from '@/utils/display';
import { enrichedNameDisplay, enrichedSkuDisplay } from '@/utils/display-enrichment';

export type WarehouseInventoryRow = AdminDynamicRow;

defineProps<{
  loading: boolean;
  hydrated: boolean;
  rows: WarehouseInventoryRow[];
  rowKey: (row: WarehouseInventoryRow) => string | number;
  warehouseName: (id: string) => string;
  skuName: (skuId?: string) => string;
  expiryType: (expiryDate: string) => string;
  expiryText: (expiryDate: string) => string;
}>();

const emit = defineEmits<{
  'selection-change': [rows: WarehouseInventoryRow[]];
}>();
</script>

<template>
  <div class="table-scroll">
    <div class="table-scroll-inner">
      <el-table
        class="report-table"
        v-loading="loading"
        :data="rows"
        stripe
        border
        :row-key="rowKey"
        empty-text=" "
        @selection-change="emit('selection-change', $event)"
      >
        <el-table-column
          type="selection"
          width="48"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        />
        <el-table-column
          label="仓库"
          min-width="140"
          class-name="col-text"
          label-class-name="col-text"
        >
          <template #default="{ row }">
            <div>
              {{
                enrichedNameDisplay(
                  row.warehouseName,
                  warehouseName(String(row.warehouseId || '')),
                  row.warehouseId
                ).primary
              }}
            </div>
            <div
              v-if="
                enrichedNameDisplay(
                  row.warehouseName,
                  warehouseName(String(row.warehouseId || '')),
                  row.warehouseId
                ).secondary
              "
              class="muted"
            >
              {{
                enrichedNameDisplay(
                  row.warehouseName,
                  warehouseName(String(row.warehouseId || '')),
                  row.warehouseId
                ).secondary
              }}
            </div>
          </template>
        </el-table-column>
        <el-table-column
          label="商品"
          min-width="220"
          class-name="col-text"
          label-class-name="col-text"
        >
          <template #default="{ row }">
            <div class="sku-cell">
              <img
                v-if="row.skuImageUrl"
                :src="row.skuImageUrl"
                :alt="enrichedSkuDisplay(row, skuName(row.skuId)).primary"
                class="sku-thumb"
                loading="lazy"
              />
              <div v-else class="sku-thumb sku-thumb--empty">无图</div>
              <div>
                <div>{{ enrichedSkuDisplay(row, skuName(row.skuId)).primary }}</div>
                <div v-if="enrichedSkuDisplay(row, skuName(row.skuId)).secondary" class="muted">
                  {{ enrichedSkuDisplay(row, skuName(row.skuId)).secondary }}
                </div>
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column
          label="批次"
          min-width="150"
          class-name="col-text"
          label-class-name="col-text"
        >
          <template #default="{ row }">{{ row.batchNo || '未登记批次' }}</template>
        </el-table-column>
        <el-table-column
          label="生产日期"
          min-width="120"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">{{ row.productionDate || '未登记' }}</template>
        </el-table-column>
        <el-table-column
          label="到期日期"
          min-width="120"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">{{ row.expiryDate || '未登记' }}</template>
        </el-table-column>
        <el-table-column
          prop="quantity"
          label="库存"
          min-width="88"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">{{ row.quantity }}{{ row.unit || '' }}</template>
        </el-table-column>
        <el-table-column
          prop="stockAmountCents"
          label="库存金额"
          min-width="110"
          align="right"
          class-name="col-money"
          label-class-name="col-money"
        >
          <template #default="{ row }">
            <span v-if="row.stockAmountCents != null">{{ yuanText(row.stockAmountCents) }}</span>
            <span v-else class="muted">未统计</span>
          </template>
        </el-table-column>
        <el-table-column
          label="效期"
          min-width="100"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">
            <el-tag :type="expiryType(String(row.expiryDate || ''))" size="small">{{
              expiryText(String(row.expiryDate || ''))
            }}</el-tag>
          </template>
        </el-table-column>
        <template #empty>
          <el-empty v-if="hydrated && !loading" description="暂无库存" />
        </template>
      </el-table>
    </div>
  </div>
</template>

<style scoped>
.sku-cell {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
.sku-thumb {
  width: 40px;
  height: 40px;
  flex: none;
  object-fit: cover;
  border-radius: 6px;
  border: 1px solid var(--el-border-color-lighter);
}
.sku-thumb--empty {
  display: grid;
  place-items: center;
  font-size: var(--admin-font-size-xs);
  color: var(--el-text-color-secondary);
  background: var(--el-fill-color-lighter);
}
.muted {
  color: var(--el-text-color-secondary);
}
</style>
