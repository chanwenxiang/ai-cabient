<script setup lang="ts">
import { EditPen } from '@element-plus/icons-vue';
import TableActions from '@/components/TableActions.vue';
import type { AdminDynamicRow } from '@/types/admin-dynamic-row';
import { dictLabel, dictTagType } from '@aicabinet/shared-dict';

export type WarehouseSupplierRow = AdminDynamicRow;

defineProps<{
  loading: boolean;
  hydrated: boolean;
  rows: WarehouseSupplierRow[];
  canEdit: boolean;
}>();
// 服务端分页且后端未提供 sortDir：不做本地表头排序（只排当前页是假顺序）

function licenseTag(
  row: WarehouseSupplierRow
): { type: 'danger' | 'warning'; text: string } | null {
  if (!row.licenseValidUntil) return { type: 'danger', text: '未录入证照' };
  const today = new Date();
  const todayText = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, '0')}-${String(today.getDate()).padStart(2, '0')}`;
  const until = String(row.licenseValidUntil).slice(0, 10);
  if (until < todayText) return { type: 'danger', text: `证照已过期 ${until}` };
  const soon = new Date(today.getTime() + 30 * 86400000);
  const soonText = `${soon.getFullYear()}-${String(soon.getMonth() + 1).padStart(2, '0')}-${String(soon.getDate()).padStart(2, '0')}`;
  if (until <= soonText) return { type: 'warning', text: `证照临期 ${until}` };
  return null;
}

const emit = defineEmits<{
  'selection-change': [rows: WarehouseSupplierRow[]];
  edit: [row: WarehouseSupplierRow];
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
        row-key="supplierId"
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
        <el-table-column prop="supplierId" label="供应商编号" min-width="120" class-name="col-text">
          <template #default="{ row }">
            <span class="cell-id">{{ row.supplierId }}</span>
          </template>
        </el-table-column>
        <el-table-column label="供应商" min-width="140" class-name="col-text">
          <template #default="{ row }">{{ row.supplierName || '无' }}</template>
        </el-table-column>
        <el-table-column
          prop="contactName"
          label="联系人"
          min-width="120"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        />
        <el-table-column
          prop="contactPhone"
          label="联系电话"
          min-width="150"
          class-name="col-text"
          label-class-name="col-text"
        />
        <el-table-column
          prop="paymentTermsDays"
          label="账期(天)"
          min-width="96"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        />
        <el-table-column label="证照有效期" min-width="150" align="center" class-name="col-status">
          <template #default="{ row }">
            <el-tag v-if="licenseTag(row)" :type="licenseTag(row)?.type" size="small">{{
              licenseTag(row)?.text
            }}</el-tag>
            <span v-else>{{ row.licenseValidUntil }}</span>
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
            <el-tag :type="dictTagType(row.status)" size="small">{{
              dictLabel('supplier_status', row.status)
            }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column
          v-if="canEdit"
          label="操作"
          width="88"
          class-name="col-action"
          align="center"
          fixed="right"
        >
          <template #default="{ row }">
            <TableActions
              :actions="[{ key: 'edit', label: '编辑', icon: EditPen, type: 'primary' }]"
              @action="emit('edit', row)"
            />
          </template>
        </el-table-column>
        <template #empty>
          <el-empty v-if="hydrated && !loading" description="暂无供应商" />
        </template>
      </el-table>
    </div>
  </div>
</template>
