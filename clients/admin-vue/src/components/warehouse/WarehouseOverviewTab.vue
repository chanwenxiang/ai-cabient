<script setup lang="ts">
import CrudTable from '@/components/CrudTable.vue';
import type { CrudRowAction } from '@/components/CrudTable.vue';
import type { AdminDynamicRow } from '@/types/admin-dynamic-row';
import { dictLabel, dictTagType } from '@aicabinet/shared-dict';

export type WarehouseOverviewRow = AdminDynamicRow;

defineProps<{
  table: object;
  actions: (row: WarehouseOverviewRow) => CrudRowAction[];
  managerLabel: (row: WarehouseOverviewRow) => string;
}>();

const emit = defineEmits<{
  action: [payload: { key: string; row: WarehouseOverviewRow }];
}>();
</script>

<template>
  <div class="table-scroll">
    <div class="table-scroll-inner">
      <CrudTable
        :table="table"
        row-key="warehouseId"
        selectable
        :actions="actions"
        :action-width="150"
        sort-field-label="仓库编号"
        empty-text="暂无仓库"
        @action="emit('action', $event)"
      >
        <el-table-column prop="warehouseId" label="仓库编号" min-width="120" class-name="col-text">
          <template #default="{ row }">
            <span class="cell-id">{{ row.warehouseId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="仓库" min-width="140" class-name="col-text">
          <template #default="{ row }">{{ row.warehouseName || '无' }}</template>
        </el-table-column>
        <el-table-column label="地址" min-width="220" class-name="col-text" prop="address" />
        <!-- V412：负责人是集合，整行交给 managerLabel 拼（多人顿号分隔） -->
        <el-table-column label="负责人" min-width="180" class-name="col-text">
          <template #default="{ row }">{{ managerLabel(row) }}</template>
        </el-table-column>
        <!-- V658 经营模式决定盘亏责任方：未配置必须在列表可见，不能只藏在编辑弹窗里 -->
        <el-table-column label="经营模式" min-width="150" class-name="col-text">
          <template #default="{ row }">
            <el-tag v-if="row.operationMode === 'DIRECT'" type="success" size="small">
              直营（线长承担盘亏）
            </el-tag>
            <el-tag v-else-if="row.operationMode === 'NON_DIRECT'" type="primary" size="small">
              非自营（商户承担盘亏）
            </el-tag>
            <el-tag v-else type="warning" size="small">未配置（盘亏须显式申报）</el-tag>
          </template>
        </el-table-column>
        <el-table-column
          label="状态"
          width="100"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">
            <el-tag :type="dictTagType(row.status)" size="small">
              {{ dictLabel('warehouse_status', row.status || 'ACTIVE') }}
            </el-tag>
          </template>
        </el-table-column>
      </CrudTable>
    </div>
  </div>
</template>
