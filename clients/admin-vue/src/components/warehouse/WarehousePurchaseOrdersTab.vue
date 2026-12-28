<script setup lang="ts">
import type { AdminDynamicRow } from '@/types/admin-dynamic-row';
import { dictLabel, dictTagType } from '@aicabinet/shared-dict';
import { displayBizNo } from '@aicabinet/shared-uni/format';
import { yuanText } from '@/utils/display';
import {
  purchaseLineSubtotalCents,
  purchaseOrderTotalText,
  purchaseQtyText,
  purchaseUnitCostText
} from '@/utils/purchase-cost-display';
import { canCancelPurchaseOrder } from '@/utils/purchase-order-cancel';

export type WarehousePurchaseOrderRow = AdminDynamicRow;

defineProps<{
  loading: boolean;
  hydrated: boolean;
  rows: WarehousePurchaseOrderRow[];
  canEdit: boolean;
  canProcurementList: boolean;
  skuName: (skuId?: string) => string;
  supplierName: (supplierId: string) => string;
  warehouseName: (warehouseId: string) => string;
  canReviewPurchaseRow: (row: WarehousePurchaseOrderRow) => boolean;
}>();

/** 审批节点待办归属文案：具体姓名，多人截断为「张三、李四等3人」。 */
function approvalAssigneeText(row: WarehousePurchaseOrderRow): string {
  const names = Array.isArray(row.approvalPendingAssigneeNames)
    ? row.approvalPendingAssigneeNames.filter((n: unknown) => typeof n === 'string' && n.trim())
    : [];
  if (names.length === 1) return `（待${names[0]}处理）`;
  if (names.length === 2) return `（待${names.join('、')}处理）`;
  if (names.length > 2) return `（待${names.slice(0, 2).join('、')}等${names.length}人处理）`;
  return row.approvalPendingForMe === false ? '（待他人处理）' : '';
}

const emit = defineEmits<{
  'selection-change': [rows: WarehousePurchaseOrderRow[]];
  print: [row: WarehousePurchaseOrderRow];
  'review-approve': [row: WarehousePurchaseOrderRow];
  'review-reject': [row: WarehousePurchaseOrderRow];
  receive: [row: WarehousePurchaseOrderRow];
  cancel: [row: WarehousePurchaseOrderRow];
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
        row-key="purchaseOrderId"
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
          type="expand"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">
            <div class="expand-panel">
              <el-table :data="row.lines || []" size="small" border class="line-table">
                <el-table-column
                  label="商品"
                  min-width="180"
                  class-name="col-text"
                  label-class-name="col-text"
                >
                  <template #default="scope">
                    {{ skuName(scope.row.skuId) }}
                  </template>
                </el-table-column>
                <el-table-column
                  label="批次"
                  min-width="140"
                  class-name="col-text"
                  label-class-name="col-text"
                >
                  <template #default="scope">{{ scope.row.batchNo || '暂无' }}</template>
                </el-table-column>
                <!-- 数量均为「件」，值内附最小单位换算：1 件（24 罐） -->
                <el-table-column
                  label="采购数"
                  min-width="150"
                  align="center"
                  class-name="col-status"
                  label-class-name="col-status"
                >
                  <template #default="scope">
                    {{ purchaseQtyText(scope.row.orderedQty, scope.row.packQty, scope.row.unit) }}
                  </template>
                </el-table-column>
                <el-table-column
                  label="已收数"
                  min-width="150"
                  align="center"
                  class-name="col-status"
                  label-class-name="col-status"
                >
                  <template #default="scope">
                    {{ purchaseQtyText(scope.row.receivedQty, scope.row.packQty, scope.row.unit) }}
                  </template>
                </el-table-column>
                <el-table-column
                  label="已退数"
                  min-width="150"
                  align="center"
                  class-name="col-status"
                  label-class-name="col-status"
                >
                  <template #default="scope">
                    {{ purchaseQtyText(scope.row.returnedQty, scope.row.packQty, scope.row.unit) }}
                  </template>
                </el-table-column>
                <!-- unitCostCents 是每件单价（与新建采购弹窗「单价（元/件）」同口径），附折合每罐/瓶 -->
                <el-table-column
                  label="单价（元/件）"
                  min-width="210"
                  align="center"
                  class-name="col-money"
                  label-class-name="col-money"
                >
                  <template #default="scope">
                    {{
                      purchaseUnitCostText(
                        scope.row.unitCostCents,
                        scope.row.packQty,
                        scope.row.unit
                      )
                    }}
                  </template>
                </el-table-column>
                <el-table-column
                  label="行小计（元）"
                  min-width="110"
                  align="center"
                  class-name="col-money"
                  label-class-name="col-money"
                >
                  <template #default="scope">
                    {{ yuanText(purchaseLineSubtotalCents(scope.row), '暂无') }}
                  </template>
                </el-table-column>
                <el-table-column
                  label="到期日期"
                  min-width="120"
                  align="center"
                  class-name="col-status"
                  label-class-name="col-status"
                >
                  <template #default="scope">{{ scope.row.expiryDate || '暂无' }}</template>
                </el-table-column>
              </el-table>
              <div class="expand-total">
                整单合计：{{ purchaseOrderTotalText(row.lines || []) }}
              </div>
            </div>
          </template>
        </el-table-column>
        <el-table-column
          prop="purchaseOrderId"
          label="采购单"
          min-width="96"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        />
        <el-table-column
          prop="refNo"
          label="外部单号"
          min-width="140"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">
            <span v-if="row.refNo" class="cell-id">{{ displayBizNo(row.refNo) }}</span>
            <span v-else class="muted">未填写</span>
          </template>
        </el-table-column>
        <el-table-column
          label="供应商"
          min-width="160"
          class-name="col-text"
          label-class-name="col-text"
        >
          <template #default="{ row }">
            {{ row.supplierName || supplierName(String(row.supplierId || '')) }}
          </template>
        </el-table-column>
        <el-table-column
          label="入库仓库"
          min-width="160"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">
            {{ warehouseName(String(row.warehouseId || '')) }}
          </template>
        </el-table-column>
        <el-table-column
          label="状态"
          min-width="120"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">
            <el-tag :type="dictTagType(row.status)" size="small">{{
              dictLabel('purchase_order_status', row.status)
            }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column
          v-if="canProcurementList"
          label="审批节点"
          min-width="210"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">
            <template v-if="row.status === 'PENDING_APPROVAL' && row.approvalCurrentNodeName">
              <span>{{ row.approvalCurrentNodeName }}</span>
              <span v-if="approvalAssigneeText(row)" class="muted">{{
                approvalAssigneeText(row)
              }}</span>
            </template>
            <span v-else-if="row.status === 'PENDING_APPROVAL'" class="muted">待审批</span>
            <span v-else class="muted">—</span>
          </template>
        </el-table-column>
        <el-table-column
          v-if="canEdit"
          label="操作"
          min-width="280"
          class-name="col-action"
          align="center"
          fixed="right"
        >
          <template #default="{ row }">
            <el-button
              v-if="['CREATED', 'PARTIAL_RECEIVED', 'RECEIVED'].includes(row.status)"
              link
              type="primary"
              class="print-btn"
              @click="emit('print', row)"
              >打印收货单</el-button
            >
            <el-button
              v-if="row.status === 'PENDING_APPROVAL' && canReviewPurchaseRow(row)"
              link
              type="success"
              @click="emit('review-approve', row)"
              >通过</el-button
            >
            <el-button
              v-if="row.status === 'PENDING_APPROVAL' && canReviewPurchaseRow(row)"
              link
              type="danger"
              @click="emit('review-reject', row)"
              >驳回</el-button
            >
            <el-button
              v-if="['CREATED', 'PARTIAL_RECEIVED'].includes(row.status)"
              link
              type="primary"
              @click="emit('receive', row)"
              >采购收货</el-button
            >
            <!-- 取消不依赖审批待办归属：提交人/运营可撤回待审批单，已批准未收货也可作废 -->
            <el-button
              v-if="canCancelPurchaseOrder(row.status, canEdit)"
              link
              type="danger"
              @click="emit('cancel', row)"
              >取消采购单</el-button
            >
          </template>
        </el-table-column>
        <template #empty>
          <el-empty v-if="hydrated && !loading" description="暂无采购单" />
        </template>
      </el-table>
    </div>
  </div>
</template>

<style scoped>
.expand-total {
  padding: var(--space-2) var(--space-1) 0;
  text-align: right;
  font-weight: 600;
}
</style>
