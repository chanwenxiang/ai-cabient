<script setup lang="ts">
// V314：跨仓调拨「收货」时的在途损耗登记。
//
//   改造前：收货直接按发运量全量入库（后端 `doReceive` 无参数），
//   「发 100、到 95」的 5 件差额**无处记录** ⇒ B 仓虚增 5 件、损耗成黑洞。
//   C10 后后端是增量登记：本次实收/损耗/退回分别填，未登记完的差额留在途
//   （PARTIALLY_RECEIVED，可再次收货）。前端曾把「发运 − 实收」全算损耗，
//   部分到货会被迫记成损耗、且二次收货按发运全量预填超剩余被拒——已改三量分离，
//   并显式展示「登记后仍在途」，差额去向始终可见、不凭空消失。

import { computed, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';

export interface TransferLine {
  lineId: string | number;
  skuId?: string;
  batchNo?: string;
  quantity: number;
  /** C10 部分收货累计量（后端 DTO 已回传）：再次收货只能登记剩余在途量 */
  receivedQty?: number;
  lossQty?: number;
  returnedQty?: number;
  remaining?: number;
}

const visible = ref(false);
const saving = ref(false);
const transferId = ref<string | number | null>(null);
const transferNo = ref('');
type ReceiveRow = TransferLine & {
  /** 本次实收（增量） */
  receivedQty: number;
  /** 本次损耗（增量，显式登记；短收未到齐部分留在途，不自动算损耗） */
  lossQtyInput: number;
  /** 本次退回调出仓（增量） */
  returnedQtyInput: number;
  lossReason?: string;
  toBinId?: string | number | null;
  bins?: Array<{ binId: string | number; binCode?: string; binName?: string }>;
};
const lines = ref<ReceiveRow[]>([]);

const LOSS_REASONS = [
  { value: 'HANDLING_DAMAGE', label: '搬运破损' },
  { value: 'LOST', label: '运输丢失' },
  { value: 'EXPIRED', label: '过期/临期' },
  { value: 'MISENTRY', label: '错记' },
  { value: 'OTHER', label: '其他' }
];

/**
 * 每行：损耗 = 发运 − 实收（自动算，只读展示）。
 *
 * 🔴 D28-B14：**不要在 computed 里先 `{...l}` 拷一份行对象**再让输入框 v-model 写它 ——
 * 拷贝是普通对象（非响应式），写进去既不触发重算，`loss` 也永远停在打开弹窗时的值
 * ⇒ 界面损耗恒 0、提交 `lossQty` 恒 0，后端 `TransferLossValidator` 直接 400，
 * 「有损耗的收货」根本存不下去。改为**就地按行算**，表格直接绑 `lines`。
 */
function lossOf(l: ReceiveRow): number {
  return Math.max(0, Number(l.lossQtyInput) || 0);
}

/** 剩余在途 = 发运 − 累计实收/损耗/退回（后端 remaining 优先，缺失时本地推导） */
function remainingOf(l: TransferLine): number {
  if (l.remaining != null) return Math.max(0, Number(l.remaining) || 0);
  return Math.max(
    0,
    (Number(l.quantity) || 0) -
      (Number(l.receivedQty) || 0) -
      (Number(l.lossQty) || 0) -
      (Number(l.returnedQty) || 0)
  );
}

/** 本次登记后仍留在途的量（部分收货：未到齐不算损耗） */
function stillInTransitOf(l: ReceiveRow): number {
  return (
    remainingOf(l) - (Number(l.receivedQty) || 0) - lossOf(l) - (Number(l.returnedQtyInput) || 0)
  );
}

const totalLoss = computed(() => lines.value.reduce((s, l) => s + lossOf(l), 0));
const hasLoss = computed(() => totalLoss.value > 0);
const totalStillInTransit = computed(() =>
  lines.value.reduce((s, l) => s + Math.max(0, stillInTransitOf(l)), 0)
);

/** 调入仓货位（全量货位可选，含空货位；后端 requireBin 校验归属仓） */
type BinRow = {
  binId: string | number;
  binCode?: string;
  binName?: string;
};

/** 打开序号：连点两行调拨单时，过期响应不得把 A 的明细配到 B 的单号上 */
let openSeq = 0;
async function open(
  id: string | number,
  no: string,
  rawLines: TransferLine[],
  toWarehouseId: string
) {
  const seq = ++openSeq;
  transferId.value = id;
  transferNo.value = no;
  // 🔴 货位选项必须是调入仓**全部货位**（含空货位）：原实现只给「已有同 SKU+批次
  // 且现存>0」的货位，调入仓没这批货时下拉为空、整单无法收货；且只拉库存第 1 页
  // 分页单页上限 100 行，超页货位永远选不到。后端 requireBin 只校验货位归属调入仓。
  let rows: BinRow[] = [];
  try {
    const response = await api.request<BinRow[] | { items?: BinRow[] }>(
      `${AdminEndpoints.warehouseBins}?warehouseId=${encodeURIComponent(toWarehouseId)}`,
      'GET'
    );
    if (seq !== openSeq) return;
    rows = Array.isArray(response) ? response : response.items || [];
  } catch (e) {
    if (seq !== openSeq) return;
    ElMessage.error(errorMessage(e, '货位加载失败，无法登记收货'));
    return;
  }
  lines.value = (rawLines || []).map((l) => {
    const remaining = remainingOf(l);
    return {
      ...l,
      remaining,
      // 本次实收默认=剩余在途（全到齐）；部分收货改小即可，差额留在途不算损耗
      receivedQty: remaining,
      lossQtyInput: 0,
      returnedQtyInput: 0,
      toBinId: null,
      bins: rows
    };
  });
  visible.value = true;
}

async function save() {
  if (transferId.value == null || saving.value) return;
  if (!lines.value.length) {
    ElMessage.warning('该调拨单没有明细行，无法登记收货');
    return;
  }
  // 🔴 前端先校验一次（后端也会拒，但当场提示比往返一轮更好）
  for (const l of lines.value) {
    const received = Number(l.receivedQty) || 0;
    const returned = Number(l.returnedQtyInput) || 0;
    if (received < 0 || lossOf(l) < 0 || returned < 0) {
      ElMessage.warning('实收/损耗/退回数量不能为负');
      return;
    }
    if (received + lossOf(l) + returned > remainingOf(l)) {
      ElMessage.warning(
        `${l.skuId || '有行'} 本次实收+损耗+退回不能超过剩余在途（${remainingOf(l)}）`
      );
      return;
    }
    if (l.receivedQty > 0 && !l.toBinId) {
      ElMessage.warning(`${l.skuId || '有行'} 请选择入库货位`);
      return;
    }
    // 占位符写着「必填」就别偷偷替人填 OTHER：宁可当场拦下（后端也要求有损必有因）
    if (lossOf(l) > 0 && !l.lossReason) {
      ElMessage.warning(`${l.skuId || '有行'} 有损耗，请选择损耗原因`);
      return;
    }
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.warehouseTransferReceive(transferId.value), 'POST', {
      lines: lines.value.map((l) => {
        const loss = lossOf(l);
        return {
          lineId: l.lineId,
          receivedQty: Number(l.receivedQty) || 0,
          // C10 增量口径：损耗/退回显式登记，未登记完的差额继续留在途
          // （PARTIALLY_RECEIVED），不再把短收全额算成损耗
          lossQty: loss,
          returnedQty: Number(l.returnedQtyInput) || 0,
          lossReason: loss > 0 ? l.lossReason : undefined,
          toBinId: Number(l.receivedQty) > 0 ? l.toBinId : undefined
        };
      })
    });
    visible.value = false;
    ElMessage.success(
      totalStillInTransit.value > 0
        ? `已部分收货，仍有 ${totalStillInTransit.value} 件在途，可再次登记收货`
        : hasLoss.value
          ? `已收货（在途损耗 ${totalLoss.value} 件）`
          : '已收货入库'
    );
    emit('done');
  } catch (e) {
    ElMessage.error(errorMessage(e, '收货失败'));
  } finally {
    saving.value = false;
  }
}

const emit = defineEmits<{ (e: 'done'): void }>();
defineExpose({ open });
</script>

<template>
  <el-dialog v-model="visible" title="收货登记" width="860px" :close-on-click-modal="false">
    <el-alert
      type="info"
      :closable="false"
      show-icon
      title="按本次到货登记：实收、损耗、退回分别填写；没到齐的部分留在途，可再次登记收货，不会自动算损耗。"
      style="margin-bottom: 12px"
    />
    <el-table :data="lines" border size="small" row-key="lineId">
      <el-table-column prop="skuId" label="SKU" min-width="130" />
      <el-table-column prop="batchNo" label="批次" min-width="100" />
      <el-table-column prop="quantity" label="发运" width="70" align="right" />
      <el-table-column label="剩余在途" width="80" align="right">
        <template #default="{ row }">{{ remainingOf(row) }}</template>
      </el-table-column>
      <el-table-column label="本次实收" width="110">
        <template #default="{ row }">
          <el-input-number
            v-model="row.receivedQty"
            :min="0"
            :max="remainingOf(row)"
            :precision="0"
            size="small"
            controls-position="right"
            style="width: 100%"
          />
        </template>
      </el-table-column>
      <el-table-column label="本次损耗" width="110">
        <template #default="{ row }">
          <el-input-number
            v-model="row.lossQtyInput"
            :min="0"
            :max="remainingOf(row)"
            :precision="0"
            size="small"
            controls-position="right"
            style="width: 100%"
          />
        </template>
      </el-table-column>
      <el-table-column label="本次退回" width="110">
        <template #default="{ row }">
          <el-input-number
            v-model="row.returnedQtyInput"
            :min="0"
            :max="remainingOf(row)"
            :precision="0"
            size="small"
            controls-position="right"
            style="width: 100%"
          />
        </template>
      </el-table-column>
      <el-table-column label="登记后仍在途" width="100" align="right">
        <template #default="{ row }">
          <span
            :style="
              stillInTransitOf(row) < 0 ? 'color: var(--el-color-danger); font-weight: 600' : ''
            "
          >
            {{ stillInTransitOf(row) }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="入库货位" min-width="150">
        <template #default="{ row }">
          <el-select
            v-if="row.receivedQty > 0"
            v-model="row.toBinId"
            size="small"
            placeholder="必须选择"
            style="width: 100%"
          >
            <el-option
              v-for="bin in row.bins || []"
              :key="bin.binId"
              :label="(bin.binCode || bin.binId) + (bin.binName ? ' ' + bin.binName : '')"
              :value="bin.binId"
            />
          </el-select>
          <span v-else style="color: var(--el-text-color-placeholder)">—</span>
        </template>
      </el-table-column>
      <el-table-column label="损耗原因" min-width="150">
        <template #default="{ row }">
          <el-select
            v-if="lossOf(row) > 0"
            v-model="row.lossReason"
            size="small"
            placeholder="必填"
            style="width: 100%"
          >
            <el-option v-for="r in LOSS_REASONS" :key="r.value" :label="r.label" :value="r.value" />
          </el-select>
          <span v-else style="color: var(--el-text-color-placeholder)">—</span>
        </template>
      </el-table-column>
    </el-table>
    <div v-if="hasLoss" class="summary">
      在途损耗合计 <b>{{ totalLoss }}</b> 件 —— 该差额<b>不入 B 仓库存</b>，仅记录在调拨行上。
    </div>
    <template #footer>
      <el-button @click="visible = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">确认收货</el-button>
    </template>
  </el-dialog>
</template>

<style scoped>
.summary {
  margin-top: 10px;
  font-size: var(--admin-font-size-sm);
  color: var(--el-color-danger);
}
</style>
