<template>
  <el-dialog
    v-model="warehouseDialog"
    :title="warehouseForm.editing ? '编辑仓库' : '新增仓库'"
    destroy-on-close
  >
    <el-form label-width="auto">
      <el-form-item v-if="warehouseForm.editing" label="仓库编号">
        <el-input v-model="warehouseForm.warehouseId" disabled />
      </el-form-item>
      <el-form-item v-else label="仓库编号">
        <el-input :model-value="'保存后由系统自动生成 12 位数字编号'" disabled />
      </el-form-item>
      <el-form-item label="名称" required>
        <el-input v-model="warehouseForm.warehouseName" maxlength="64" />
      </el-form-item>
      <el-form-item label="地址">
        <!-- 用省/市/区级联而不是自由文本：地址要能对齐行政区，后续才能按区县归集与解析坐标 -->
        <AddressPicker v-model="warehouseForm.address" :maxlength="255" />
      </el-form-item>
      <el-form-item label="状态">
        <el-radio-group v-model="warehouseForm.status">
          <el-radio value="ACTIVE">正常</el-radio>
          <el-radio value="INACTIVE">停用</el-radio>
        </el-radio-group>
      </el-form-item>
      <!-- V412：负责人放开成多人。🔴 顺序即主责人（列表第一位会同步进派名列），
           故不排序、不用 collapse-tags 折叠——折叠后运营看不出谁是第一责任人。 -->
      <el-form-item label="负责人">
        <el-select
          v-model="warehouseForm.managerUserIds"
          multiple
          filterable
          clearable
          placeholder="选择补货员（可多选，第一位为主责人）"
          :loading="managerLoading"
          style="width: 100%"
        >
          <el-option
            v-for="op in managerOptions"
            :key="op.userId"
            :label="managerOptionLabel(op)"
            :value="op.userId"
          />
        </el-select>
        <div v-if="warehouseForm.managerUserIds.length > 1" class="form-hint">
          主责人：{{ warehouseManagerName(warehouseForm.managerUserIds[0]) }}
        </div>
      </el-form-item>
      <!-- V658 经营模式决定盘亏责任方自动判定：直营→线长承担，非自营→商户承担 -->
      <el-form-item label="经营模式">
        <el-radio-group v-model="warehouseForm.operationMode">
          <el-radio value="">未配置</el-radio>
          <el-radio value="DIRECT">直营</el-radio>
          <el-radio value="NON_DIRECT">非自营</el-radio>
        </el-radio-group>
        <div class="form-hint">配置后仓库盘亏过账自动判定责任方；未配置须在盘点过账时显式申报</div>
      </el-form-item>
      <el-form-item v-if="warehouseForm.operationMode === 'DIRECT'" label="线长" required>
        <el-select
          v-model="warehouseForm.lineLeaderUserId"
          filterable
          clearable
          placeholder="选择线长（盘亏承担人）"
          :loading="lineLeaderLoading || managerLoading"
          style="width: 100%"
        >
          <template v-if="lineLeaderPoolFallback">
            <el-option
              v-for="op in managerOptions"
              :key="op.userId"
              :label="managerOptionLabel(op)"
              :value="op.userId"
            />
          </template>
          <template v-else>
            <el-option
              v-for="op in lineLeaderOptions"
              :key="op.userId"
              :label="op.label"
              :value="op.userId"
            />
          </template>
        </el-select>
        <div v-if="lineLeaderPoolFallback" class="form-hint">
          线长档案加载失败，暂从运营账号中选择；请确认所选确为线长
        </div>
        <div v-else-if="lineLeaderNoBindable" class="form-hint">
          暂无已绑定用户账号的线长档案，请先在线长管理里给线长绑定用户编号
        </div>
      </el-form-item>
      <el-form-item v-if="warehouseForm.operationMode === 'NON_DIRECT'" label="归属商户" required>
        <el-select
          v-if="!merchantSearchFailed"
          v-model="warehouseForm.merchantId"
          filterable
          remote
          clearable
          reserve-keyword
          placeholder="搜索商户名称 / 编号（盘亏承担商户）"
          :remote-method="searchMerchantOptions"
          :loading="merchantLoading"
          style="width: 100%"
        >
          <el-option
            v-for="m in merchantOptions"
            :key="m.merchantId"
            :label="m.label"
            :value="m.merchantId"
          />
        </el-select>
        <template v-else>
          <el-input
            v-model="warehouseForm.merchantId"
            maxlength="64"
            placeholder="商户编号（盘亏承担商户）"
          />
          <div class="form-hint">商户列表加载失败，暂手填编号；保存前请核对编号无误</div>
        </template>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button data-testid="warehouse-dialog-cancel" @click.stop="warehouseDialog = false"
        >取消</el-button
      >
      <el-button type="primary" :loading="saving" @click="emit('saveWarehouse')">保存</el-button>
    </template>
  </el-dialog>

  <el-dialog
    v-model="supplierDialog"
    :title="supplierForm.editing ? '编辑供应商' : '新增供应商'"
    destroy-on-close
  >
    <el-form label-width="auto">
      <el-form-item v-if="supplierForm.editing" label="供应商编号">
        <el-input v-model="supplierForm.supplierId" disabled />
      </el-form-item>
      <el-form-item v-else label="供应商编号">
        <el-input :model-value="'保存后由系统自动生成 12 位数字编号'" disabled />
      </el-form-item>
      <el-form-item label="供应商名称"
        ><el-input v-model="supplierForm.supplierName"
      /></el-form-item>
      <el-form-item label="联系人"><el-input v-model="supplierForm.contactName" /></el-form-item>
      <el-form-item label="联系电话"><el-input v-model="supplierForm.contactPhone" /></el-form-item>
      <el-form-item label="账期(天)"
        ><el-input-number
          v-model="supplierForm.paymentTermsDays"
          :min="0"
          :max="365"
          style="width: 100%"
      /></el-form-item>
      <el-form-item label="信用额度(元)"
        ><el-input-number
          v-model="supplierForm.creditLimitYuan"
          :min="0"
          :step="100"
          :precision="2"
          style="width: 100%"
      /></el-form-item>
      <el-form-item label="营业执照号"
        ><el-input v-model="supplierForm.businessLicenseNo" placeholder="统一社会信用代码"
      /></el-form-item>
      <el-form-item label="食品经营许可证号"
        ><el-input v-model="supplierForm.foodBusinessLicenseNo"
      /></el-form-item>
      <el-form-item label="许可证有效期至">
        <el-date-picker
          v-model="supplierForm.licenseValidUntil"
          type="date"
          value-format="YYYY-MM-DD"
          placeholder="到期前30天告警，过期禁止采购入库"
          style="width: 100%"
        />
      </el-form-item>
      <el-form-item label="证照图片URL"
        ><el-input v-model="supplierForm.licenseImageUrl" placeholder="可选"
      /></el-form-item>
      <el-form-item label="状态">
        <el-select v-model="supplierForm.status" style="width: 100%">
          <el-option
            v-for="item in dictOptions('supplier_status')"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button data-testid="supplier-dialog-cancel" @click.stop="supplierDialog = false"
        >取消</el-button
      >
      <el-button type="primary" :loading="saving" @click="emit('saveSupplier')">保存</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="paymentDialog" title="登记付款" destroy-on-close>
    <el-form label-width="auto">
      <el-form-item label="供应商">{{ payTarget.supplierName }}</el-form-item>
      <el-form-item label="关联采购单">
        <span class="cell-id">{{ payTarget.purchaseOrderId }}</span>
      </el-form-item>
      <el-form-item label="未付余额">{{ yuanText(payTarget.balanceCents) }}</el-form-item>
      <el-form-item label="付款金额(元)" required>
        <el-input-number
          v-model="paymentForm.amountYuan"
          :min="0.01"
          :max="payMaxYuan"
          :precision="2"
          :step="100"
          controls-position="right"
          style="width: 100%"
        />
      </el-form-item>
      <SettlementPayeePicker
        :model-value="{
          payeeId: paymentForm.payeeId,
          payeeAccountId: paymentForm.payeeAccountId
        }"
        :categories="['SUPPLIER']"
        :supplier-id="String(payTarget.supplierId || '')"
        @update:model-value="
          (value) => {
            paymentForm.payeeId = value.payeeId;
            paymentForm.payeeAccountId = value.payeeAccountId;
          }
        "
      />
      <el-form-item label="付款凭证号" required>
        <el-input
          v-model="paymentForm.voucherNo"
          maxlength="128"
          placeholder="银行流水号/转账凭证号"
        />
      </el-form-item>
      <el-form-item label="实际付款时间" required>
        <el-date-picker
          v-model="paymentForm.paidAt"
          type="datetime"
          value-format="YYYY-MM-DDTHH:mm"
          style="width: 100%"
        />
      </el-form-item>
      <el-form-item label="备注"
        ><el-input v-model="paymentForm.notes" maxlength="200"
      /></el-form-item>
    </el-form>
    <template #footer>
      <el-button data-testid="payment-dialog-cancel" @click.stop="paymentDialog = false"
        >取消</el-button
      >
      <el-button type="primary" :loading="saving" @click="emit('savePayment')">确认付款</el-button>
    </template>
  </el-dialog>

  <el-dialog
    v-model="inboundDialog"
    title="其他入库（需审批）"
    class="dialog-wide"
    destroy-on-close
  >
    <el-alert
      type="info"
      :closable="false"
      show-icon
      title="提交后需经审批通过才真正增加仓库库存，审批前库存不变。"
      style="margin-bottom: 12px"
    />
    <el-form v-loading="dialogBootLoading" label-width="auto">
      <div class="form-grid">
        <el-form-item label="仓库" required>
          <el-select v-model="inboundForm.warehouseId" style="width: 100%">
            <el-option
              v-for="w in activeWarehouses"
              :key="w.warehouseId"
              :label="w.warehouseName"
              :value="w.warehouseId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="参考单号"><el-input v-model="inboundForm.refNo" /></el-form-item>
      </div>
      <el-form-item label="备注"><el-input v-model="inboundForm.notes" /></el-form-item>
      <div class="section-title">
        <span>入库明细</span>
        <el-button link type="primary" @click="emit('addInboundLine')">添加一行</el-button>
      </div>
      <div v-for="(line, index) in inboundForm.lines" :key="index" class="purchase-line-card">
        <div class="line-card-head">
          <strong>明细 {{ index + 1 }}</strong>
          <el-button
            link
            type="danger"
            :disabled="inboundForm.lines.length === 1"
            @click="emit('removeInboundLine', index)"
            >删除</el-button
          >
        </div>
        <div class="line-grid">
          <div class="line-field">
            <span>商品</span>
            <el-select v-model="line.skuId" filterable>
              <el-option
                v-for="sku in skus"
                :key="sku.skuId"
                :label="sku.skuName || sku.skuId"
                :value="sku.skuId"
              />
            </el-select>
          </div>
          <div class="line-field"><span>批次</span><el-input v-model="line.batchNo" /></div>
          <div class="line-field">
            <span>数量</span
            ><el-input-number v-model="line.quantity" :min="1" controls-position="right" />
          </div>
          <label class="line-field"
            ><span>生产日期</span
            ><input v-model="line.productionDate" class="native-date" type="date"
          /></label>
          <label class="line-field"
            ><span>到期日期</span><input v-model="line.expiryDate" class="native-date" type="date"
          /></label>
        </div>
      </div>
    </el-form>
    <template #footer>
      <el-button data-testid="inbound-dialog-cancel" @click.stop="inboundDialog = false"
        >取消</el-button
      >
      <el-button
        type="primary"
        :loading="saving"
        :disabled="dialogBootLoading"
        @click="emit('saveInbound')"
        >提交审批</el-button
      >
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { dictOptions } from '@aicabinet/shared-dict';
import AddressPicker from '@/components/AddressPicker.vue';
import SettlementPayeePicker from '@/components/SettlementPayeePicker.vue';
import type { WarehouseEntityRow } from '@/composables/warehouse/useWarehouseEntityDialogs';
import { yuanText } from '@/utils/display';

/** 可见性走 defineModel，避免 props+emit 在 footer「取消」上不同步关闭 */
const warehouseDialog = defineModel<boolean>('warehouseDialog', { required: true });
const supplierDialog = defineModel<boolean>('supplierDialog', { required: true });
const paymentDialog = defineModel<boolean>('paymentDialog', { required: true });
const inboundDialog = defineModel<boolean>('inboundDialog', { required: true });

defineProps<{
  saving: boolean;
  dialogBootLoading: boolean;
  payTarget: WarehouseEntityRow;
  payMaxYuan: number;
  activeWarehouses: WarehouseEntityRow[];
  skus: WarehouseEntityRow[];
  managerOptions: { userId: number; name?: string; phoneNumber?: string }[];
  managerLoading: boolean;
  merchantOptions: { merchantId: string; label: string }[];
  merchantLoading: boolean;
  merchantSearchFailed: boolean;
  searchMerchantOptions: (keyword?: string) => Promise<void>;
  lineLeaderOptions: { userId: number; label: string }[];
  lineLeaderLoading: boolean;
  lineLeaderPoolFallback: boolean;
  lineLeaderNoBindable: boolean;
  managerOptionLabel: (op: { userId: number; name?: string; phoneNumber?: string }) => string;
  warehouseManagerName: (userId?: number | string | null) => string;
}>();

const warehouseForm = defineModel<WarehouseEntityRow>('warehouseForm', { required: true });
const supplierForm = defineModel<WarehouseEntityRow>('supplierForm', { required: true });
const paymentForm = defineModel<WarehouseEntityRow>('paymentForm', { required: true });
const inboundForm = defineModel<WarehouseEntityRow>('inboundForm', { required: true });
const emit = defineEmits<{
  saveWarehouse: [];
  saveSupplier: [];
  savePayment: [];
  saveInbound: [];
  addInboundLine: [];
  removeInboundLine: [index: number];
}>();
</script>

<style scoped>
.form-hint {
  margin-top: 6px;
  font-size: var(--admin-font-size-caption, 12px);
  color: var(--layout-muted);
}
.form-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 0 var(--space-4);
}
.section-title {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin: var(--space-2) 0 var(--space-3);
  font-weight: 700;
}
.purchase-line-card {
  padding: var(--space-4);
  margin-bottom: 14px;
  border: 1px solid var(--layout-border);
  border-radius: 12px;
  background: var(--el-fill-color-light);
}
.line-card-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: 14px;
}
.line-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 14px;
}
.line-field {
  display: grid;
  gap: 6px;
  font-size: var(--admin-font-size-table);
  color: var(--layout-muted);
}
.line-field :deep(.el-select),
.line-field :deep(.el-input),
.line-field :deep(.el-input-number) {
  width: 100%;
}
.native-date {
  width: 100%;
  height: 32px;
  padding: 0 10px;
  border: 1px solid var(--layout-border);
  border-radius: 4px;
  color: var(--layout-text);
  background: var(--layout-card);
  box-sizing: border-box;
}

@media (max-width: 900px) {
  .form-grid,
  .line-grid {
    grid-template-columns: 1fr;
  }
}
</style>
