<script setup lang="ts">
import type { AdminDynamicRow } from '@/types/admin-dynamic-row';
import { dictLabel } from '@aicabinet/shared-dict';
import { displayBizNo, formatDateTime } from '@aicabinet/shared-uni/format';
import {
  enrichedActorDisplay,
  enrichedNameDisplay,
  enrichedSkuDisplay
} from '@/utils/display-enrichment';

export type WarehouseMovementRow = AdminDynamicRow;

defineProps<{
  loading: boolean;
  hydrated: boolean;
  rows: WarehouseMovementRow[];
  skuName: (skuId?: string) => string;
}>();

const emit = defineEmits<{
  'selection-change': [rows: WarehouseMovementRow[]];
}>();
</script>

<template>
  <p class="muted tip">仅显示最近 100 条</p>
  <div class="table-scroll">
    <div class="table-scroll-inner">
      <el-table
        class="report-table"
        v-loading="loading"
        :data="rows"
        stripe
        border
        row-key="movementId"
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
          prop="movementId"
          label="流水"
          min-width="90"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        />
        <el-table-column
          label="类型"
          min-width="130"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">{{
            dictLabel('warehouse_movement_type', row.movementType)
          }}</template>
        </el-table-column>
        <el-table-column
          label="仓库 / 库位"
          min-width="160"
          class-name="col-text"
          label-class-name="col-text"
        >
          <template #default="{ row }">
            <div>{{ enrichedNameDisplay(row.warehouseName, null, row.warehouseId).primary }}</div>
            <div v-if="row.binCode || row.binName" class="muted">
              {{ row.binName || row.binCode }}
              <span v-if="row.binName && row.binCode && row.binName !== row.binCode">
                （{{ row.binCode }}）
              </span>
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
          prop="batchNo"
          label="批次"
          min-width="140"
          class-name="col-text"
          label-class-name="col-text"
        />
        <el-table-column
          prop="deltaQty"
          label="变动"
          min-width="88"
          align="center"
          class-name="col-money"
          label-class-name="col-money"
        >
          <template #default="{ row }">
            <span :class="row.deltaQty >= 0 ? 'positive' : 'negative'"
              >{{ row.deltaQty > 0 ? '+' : '' }}{{ row.deltaQty }}</span
            >
          </template>
        </el-table-column>
        <el-table-column
          label="关联业务"
          min-width="140"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">{{
            dictLabel('business_reference_type', row.refType)
          }}</template>
        </el-table-column>
        <el-table-column
          label="关联单号"
          min-width="120"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">{{ displayBizNo(row.refId, '无') }}</template>
        </el-table-column>
        <el-table-column
          label="操作人"
          min-width="110"
          class-name="col-text"
          label-class-name="col-text"
        >
          <template #default="{ row }">
            <div>{{ enrichedActorDisplay(row.operatorName, row.operatorId).primary }}</div>
            <div
              v-if="enrichedActorDisplay(row.operatorName, row.operatorId).secondary"
              class="muted"
            >
              {{ enrichedActorDisplay(row.operatorName, row.operatorId).secondary }}
            </div>
          </template>
        </el-table-column>
        <el-table-column
          label="时间"
          min-width="170"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
        <template #empty>
          <el-empty v-if="hydrated && !loading" description="暂无流水" />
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
