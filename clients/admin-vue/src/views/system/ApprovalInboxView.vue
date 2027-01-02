<template>
  <div class="page-fill">
    <el-card class="page-card report-page" shadow="never">
      <template #header>
        <div class="page-card-head">
          <div class="page-card-head__meta">
            <div class="page-card-head__title">
              <span class="title">审批待办</span>
              <span class="hint">勾选跨页保留；涉钱批量通过须二次确认</span>
            </div>
          </div>
          <div class="page-card-head__actions">
            <el-button
              v-hasPermi="['ops:approval:list']"
              type="primary"
              :disabled="!selectedSupported.length"
              @click="openBatchReview(true)"
            >
              批量通过{{ selectedSupported.length ? ` (${selectedSupported.length})` : '' }}
            </el-button>
            <el-button
              v-hasPermi="['ops:approval:list']"
              type="danger"
              plain
              :disabled="!selectedSupported.length"
              @click="openBatchReview(false)"
            >
              批量驳回
            </el-button>
          </div>
        </div>
      </template>

      <!-- U-F9：固定拉取上限 100 条做内存分页；全量 >100 时必须明示截断，
           且分页 total 只报已加载条数，避免翻到尾页空表无提示。 -->
      <div v-if="inboxTruncated" class="review-self-hint">
        待办共 {{ inboxPendingTotal }} 条，本页仅加载最近 {{ INBOX_FETCH_LIMIT }}
        条，超出部分暂未显示；处理完当前批次后刷新即可继续。
      </div>
      <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
        <el-form-item label="关键词" class="filter-item-grow">
          <el-input
            v-model="keyword"
            clearable
            placeholder="标题 / 单号 / 业务类型 / 节点 / 提交人"
            @keyup.enter="search"
            @clear="search"
          />
        </el-form-item>
        <el-form-item class="filter-item-actions">
          <el-button type="primary" @click="search">查询</el-button>
          <el-button @click="reset">重置</el-button>
        </el-form-item>
      </el-form>
      <CrudTable
        :table="crud"
        pref-key="approval-inbox"
        row-key="taskId"
        selectable
        :empty-text="
          keyword.trim()
            ? `未在已加载待办中找到与「${keyword.trim()}」匹配的事项，可清空关键词看全部`
            : '暂无待审批事项'
        "
      >
        <el-table-column label="审批事项" min-width="260">
          <template #default="{ row }">
            <el-button link type="primary" @click="openDetail(row)">{{ row.title }}</el-button>
            <div class="muted">{{ bizLabel(row.bizType) }} · 单号 {{ row.bizId }}</div>
          </template>
        </el-table-column>
        <el-table-column label="当前节点" min-width="160">
          <template #default="{ row }">
            <div>{{ row.nodeName }}</div>
            <div v-if="assigneeText(row)" class="muted">{{ assigneeText(row) }}</div>
            <div v-if="row.submitterName" class="muted">提交人 {{ row.submitterName }}</div>
            <div v-if="row.selfSubmitted" class="muted">本人提交</div>
          </template>
        </el-table-column>
        <el-table-column label="金额" width="150" align="right" class-name="col-money">
          <template #default="{ row }">
            <span v-if="row.amountCents != null">{{ yuanText(row.amountCents) }}</span>
            <span v-else class="muted">{{ row.amountText || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="关键字段" min-width="220">
          <template #default="{ row }">{{ row.keyFields || '点击标题查看详情' }}</template>
        </el-table-column>
        <!-- createdAt 是本节点待办生成时间（推进到下一节点会新建任务），不是单据提交时间 -->
        <el-table-column label="待办生成" width="190">
          <template #default="{ row }">
            <div>{{ formatDateTime(row.createdAt) }}</div>
            <div v-if="overdueText(row)" class="overdue">{{ overdueText(row) }}</div>
          </template>
        </el-table-column>
        <el-table-column label="操作" width="230" align="center" class-name="col-action">
          <template #default="{ row }">
            <template v-if="isSupported(row) && row.assignedToMe !== false">
              <el-button
                v-hasPermi="['ops:approval:list']"
                size="small"
                type="primary"
                @click="openSingleReview(row, true)"
              >
                通过
              </el-button>
              <el-button
                v-hasPermi="['ops:approval:list']"
                size="small"
                type="danger"
                plain
                @click="openSingleReview(row, false)"
              >
                驳回
              </el-button>
            </template>
            <span v-else-if="row.assignedToMe === false" class="muted">待他人处理</span>
            <span v-else class="muted">业务页处理</span>
            <!-- 批次2 库存调整撤回：仅提交人本人（selfSubmitted），与是否当前处理人无关 -->
            <el-button
              v-if="canWithdrawInventoryAdjustment(row.bizType, row.selfSubmitted)"
              v-hasPermi="['ops:replenishment:edit', 'ops:approval:list']"
              size="small"
              type="warning"
              plain
              :loading="withdrawingTaskId === row.taskId"
              :disabled="withdrawingTaskId != null"
              @click="withdrawInventoryAdjustment(row)"
            >
              撤回调整单
            </el-button>
            <el-button v-if="isSuperAdmin" size="small" plain @click="openReassign(row)">
              转派
            </el-button>
          </template>
        </el-table-column>
      </CrudTable>

      <!-- C9 闭环：已批盘盈但实际效期未录入的批次入 BLOCKED 待核、不进可售库存，
           审批通过后待办即消失，此前无任何入口录效期放行，批次永久卡死。 -->
      <div v-if="canVerifyGainExpiry" class="gain-expiry-block">
        <div class="gain-expiry-head">
          <strong
            >已批盘盈待核效期（{{
              gainExpiryError ? '未统计' : `${gainExpiryDocs.length} 单`
            }}）</strong
          >
          <span class="muted">录入实物实际生产/到期日期后放行入可售库存；未核批次不可售</span>
          <el-button size="small" :loading="gainExpiryLoading" @click="loadGainExpiryDocs">
            刷新
          </el-button>
        </div>
        <div v-if="gainExpiryError" class="overdue">
          加载失败（待核单数未统计，不代表 0 单）：{{ gainExpiryError }}
        </div>
        <div v-else-if="gainExpiryTruncated" class="overdue">
          已批盘盈行数达到单次扫描上限 {{ GAIN_EXPIRY_SCAN_LIMIT }}
          行，可能还有更靠后的待核单未显示；处理完当前批次后点刷新继续核。
        </div>
        <CrudTable
          v-else
          :table="gainCrud"
          pref-key="approval-gain-expiry"
          row-key="docNo"
          empty-text="暂无待核效期的已批盘盈单"
        >
          <el-table-column label="调整单号" min-width="180" class-name="col-text">
            <template #default="{ row }">{{ row.docNo }}</template>
          </el-table-column>
          <el-table-column label="位置 / SKU" min-width="260" class-name="col-text">
            <template #default="{ row }">{{ row.summary }}</template>
          </el-table-column>
          <el-table-column label="盘盈件数" width="110" align="right" class-name="col-status">
            <template #default="{ row }">{{ row.totalDelta }}</template>
          </el-table-column>
          <el-table-column label="操作" width="140" align="center" class-name="col-action">
            <template #default="{ row }">
              <el-button size="small" type="primary" @click="openVerifyGainExpiry(row)">
                录入效期放行
              </el-button>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </el-card>

    <el-dialog v-model="gainExpiryVisible" title="录入盘盈实际效期" width="460px">
      <p class="muted">
        调整单 {{ gainExpiryDoc?.docNo }}：{{ gainExpiryDoc?.summary }}。请按实物包装录入，
        到期日期必填且须晚于今天，放行后批次入可售库存。
      </p>
      <el-form label-width="110px">
        <el-form-item label="生产日期">
          <el-date-picker
            v-model="gainExpiryForm.productionDate"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="可选"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="到期日期" required>
          <el-date-picker
            v-model="gainExpiryForm.expiryDate"
            type="date"
            value-format="YYYY-MM-DD"
            placeholder="实物实际到期日期"
            style="width: 100%"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="gainExpiryVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="gainExpirySubmitting"
          :disabled="!gainExpiryDateValid"
          @click="submitVerifyGainExpiry"
        >
          确认放行
        </el-button>
      </template>
    </el-dialog>

    <el-drawer v-model="detailVisible" title="审批详情" size="560px">
      <div v-loading="detailLoading">
        <template v-if="detailTask">
          <h3 class="detail-title">{{ detailTask.title }}</h3>
          <p class="muted">
            {{ bizLabel(detailTask.bizType) }} · 单号 {{ detailTask.bizId }} ·
            {{ detailTask.nodeName }}
            <template v-if="assigneeText(detailTask)"> · {{ assigneeText(detailTask) }}</template>
            <template v-if="detailTask.submitterName">
              · 提交人 {{ detailTask.submitterName }}</template
            >
            <template v-if="detailTask.selfSubmitted"> · 本人提交</template>
            <template v-if="overdueText(detailTask)"> · {{ overdueText(detailTask) }}</template>
          </p>
          <p v-if="detailTask.amountCents != null" class="detail-amount">
            金额 {{ yuanText(detailTask.amountCents) }}
          </p>
          <ul class="detail-lines">
            <li v-for="(line, i) in detailLines" :key="i">{{ line }}</li>
          </ul>
          <div
            v-if="isSupported(detailTask) && detailTask.assignedToMe !== false"
            class="detail-actions"
          >
            <el-button
              v-hasPermi="['ops:approval:list']"
              type="primary"
              @click="openSingleReview(detailTask, true)"
              >通过</el-button
            >
            <el-button
              v-hasPermi="['ops:approval:list']"
              type="danger"
              plain
              @click="openSingleReview(detailTask, false)"
            >
              驳回
            </el-button>
          </div>
          <div
            v-if="canWithdrawInventoryAdjustment(detailTask.bizType, detailTask.selfSubmitted)"
            class="detail-actions"
          >
            <el-button
              v-hasPermi="['ops:replenishment:edit', 'ops:approval:list']"
              type="warning"
              plain
              :loading="withdrawingTaskId === detailTask.taskId"
              :disabled="withdrawingTaskId != null"
              @click="withdrawInventoryAdjustment(detailTask)"
              >撤回调整单</el-button
            >
          </div>
          <div v-if="isSuperAdmin" class="detail-actions">
            <el-button plain @click="openReassign(detailTask)">转派</el-button>
          </div>
        </template>
      </div>
    </el-drawer>

    <el-dialog
      v-model="reviewVisible"
      :title="reviewApprove ? '确认审批通过' : '确认审批驳回'"
      width="520px"
      destroy-on-close
    >
      <p>
        共 {{ reviewItems.length }} 单<template v-if="reviewMoneyCents > 0">
          ，已知金额合计 <strong>{{ yuanText(reviewMoneyCents) }}</strong></template
        ><template v-if="reviewUnknownAmountCount > 0">
          （另 {{ reviewUnknownAmountCount }} 单金额未知，未计入合计）</template
        ><template v-if="reviewItems.length > BATCH_REVIEW_MAX">
          ；超过单批上限 {{ BATCH_REVIEW_MAX }} 单，将自动分批提交</template
        >。
      </p>
      <!-- 即时行动提示：用行内警告块替代常驻 el-alert（横幅棘轮只降不升，2026-12-25） -->
      <div v-if="reviewSelfItems.length" class="review-self-hint">
        其中 {{ reviewSelfItems.length }} 单由你本人提交，提交时将再次确认自审并留痕
      </div>
      <ul class="detail-lines">
        <li v-for="item in reviewItems" :key="item.taskId">
          {{ item.title
          }}<template v-if="item.amountCents != null"> · {{ yuanText(item.amountCents) }}</template>
        </li>
      </ul>
      <el-form label-width="auto">
        <el-form-item :label="reviewApprove ? '审批备注（选填）' : '驳回备注（必填）'" required>
          <el-input
            v-model="reviewRemark"
            type="textarea"
            :rows="3"
            maxlength="500"
            show-word-limit
            :placeholder="reviewApprove ? '可填写通过说明' : '请填写驳回原因，提交人可见'"
          />
        </el-form-item>
        <el-form-item v-if="reviewSelfItems.length" label="自审理由（必填）" required>
          <el-input
            v-model="reviewSelfReviewReason"
            type="textarea"
            :rows="2"
            maxlength="500"
            show-word-limit
            placeholder="本人提交本人审批的理由，将记入审计"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="reviewVisible = false">取消</el-button>
        <el-button
          :type="reviewApprove ? 'primary' : 'danger'"
          :loading="reviewing"
          @click="submitReview"
        >
          {{ reviewApprove ? '确认通过' : '确认驳回' }}
        </el-button>
      </template>
    </el-dialog>

    <ApprovalReassignDialog
      v-model="reassignVisible"
      :task-id="reassignTask?.taskId ?? null"
      :task-title="reassignTask?.title"
      @done="onReassigned"
    />
  </div>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import { displayLabel } from '@aicabinet/shared-dict';
import CrudTable from '@/components/CrudTable.vue';
import ApprovalReassignDialog from '@/components/ApprovalReassignDialog.vue';
import { useAuthStore } from '@/stores/auth';
import {
  approvalAssigneeText,
  isSelfSubmitted,
  isSuperAdminRoleNames,
  selfReviewConfirmText
} from '@/utils/approval-assignee';
import { useCrudTable } from '@/composables/useCrudTable';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';
import { yuanText } from '@/utils/display';
import type { AdminDynamicRow } from '@/types/admin-dynamic-row';
import { canWithdrawInventoryAdjustment } from '@/utils/void-entries';

type ApprovalTask = {
  taskId: number;
  bizType: string;
  bizId: string;
  title: string;
  nodeName: string;
  createdAt?: string;
  /** 涉钱单据金额（整数分）；非涉钱或未知为 null */
  amountCents?: number | null;
  amountText?: string;
  keyFields?: string;
  detailLoaded?: boolean;
  /** 当前节点处理人姓名（超管可见全部待办时据此区分归属） */
  assigneeNames?: string[];
  submitterId?: number | string;
  submitterName?: string;
  actionPath?: string;
  assignedToMe?: boolean;
  /** 本人提交、本人审批（自审须二次确认并留痕） */
  selfSubmitted?: boolean;
};

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
/** 节点 SLA 24h（ApprovalTimeoutScheduler）：超期明示，不让超时待办与新单无区别。 */
function overdueText(row: ApprovalTask): string {
  if (!row.createdAt) return '';
  const waitedMs = Date.now() - new Date(row.createdAt).getTime();
  if (!Number.isFinite(waitedMs) || waitedMs < 24 * 3600_000) return '';
  return `已等待约 ${Math.floor(waitedMs / 3600_000)} 小时（超 24h SLA）`;
}
const isSuperAdmin = computed(
  () => auth.isSuperAdmin || isSuperAdminRoleNames(auth.profile?.roleNames)
);
const assigneeText = (row: ApprovalTask) =>
  approvalAssigneeText(row.assigneeNames, row.assignedToMe);

const SUPPORTED = new Set([
  'PURCHASE_ORDER',
  'INVENTORY_ADJUSTMENT',
  'INVENTORY_LOSS_ADJUSTMENT',
  'WAREHOUSE_STOCKTAKE_DIFF',
  'WAREHOUSE_INBOUND'
]);
const isSupported = (row: ApprovalTask) => SUPPORTED.has(row.bizType) && !!row.bizId;
const bizLabel = (bizType?: string) => displayLabel('approval_biz_type', bizType, '审批事项');

/** U-F9：待办一次拉取上限（内存分页）；全量超出时明示截断，不假装全量。 */
const INBOX_FETCH_LIMIT = 100;
/** U-F2：后端批量审批单批上限 50；前端勾选可达 100，提交时按此分批，避免整批 400。 */
const BATCH_REVIEW_MAX = 50;
const inboxPendingTotal = ref(0);
const inboxFetchedCount = ref(0);
const inboxTruncated = computed(
  () => inboxPendingTotal.value > inboxFetchedCount.value && inboxFetchedCount.value > 0
);

/** 拉一单明细并回填金额/关键字段；失败抛错（盲批闭合：金额未知不许批量通过涉钱单） */
async function enrichTask(task: ApprovalTask): Promise<string[]> {
  if (task.bizType === 'PURCHASE_ORDER') {
    const detail = await api.request<AdminDynamicRow>(
      AdminEndpoints.purchaseOrder(task.bizId),
      'GET'
    );
    const lines = detail?.lines || [];
    if (!detail || !lines.length) throw new Error('采购单明细为空');
    // 任一行数量/单价缺失 ⇒ 合计未知，抛错阻断盲批，不把未知当 0 低估涉钱合计
    if (
      lines.some(
        (l: AdminDynamicRow) =>
          l.orderedQty == null ||
          l.unitCostCents == null ||
          !Number.isFinite(Number(l.orderedQty)) ||
          !Number.isFinite(Number(l.unitCostCents))
      )
    ) {
      throw new Error('采购单明细金额未统计');
    }
    const totalCents = lines.reduce(
      (sum: number, l: AdminDynamicRow) => sum + Number(l.orderedQty) * Number(l.unitCostCents),
      0
    );
    const totalQty = lines.reduce(
      (sum: number, l: AdminDynamicRow) => sum + Number(l.orderedQty),
      0
    );
    task.amountCents = totalCents;
    task.keyFields = `${detail.supplierName || detail.supplierId || '-'} · ${
      detail.warehouseName || detail.warehouseId || '-'
    } · ${lines.length} 行/${totalQty} 件`;
    task.detailLoaded = true;
    return [
      `供应商：${detail.supplierName || detail.supplierId || '-'}`,
      `仓库：${detail.warehouseName || detail.warehouseId || '-'}`,
      ...(detail.refNo ? [`参考单号：${detail.refNo}`] : []),
      ...lines.map(
        (l: AdminDynamicRow) =>
          `${l.skuId}：${l.orderedQty} × ${yuanText(l.unitCostCents)}${l.batchNo ? ` · 批次 ${l.batchNo}` : ''}`
      ),
      ...(detail.notes ? [`备注：${detail.notes}`] : [])
    ];
  }
  if (task.bizType === 'INVENTORY_ADJUSTMENT' || task.bizType === 'INVENTORY_LOSS_ADJUSTMENT') {
    const rows = await api.request<AdminDynamicRow[]>(
      AdminEndpoints.inventoryAdjustmentDetail(task.bizId),
      'GET'
    );
    if (!rows?.length) throw new Error('库存调整明细为空');
    const deltaKnown = rows.every((r) => r.delta != null && Number.isFinite(Number(r.delta)));
    const delta = deltaKnown ? rows.reduce((sum, r) => sum + Number(r.delta), 0) : null;
    const costKnown =
      deltaKnown && rows.every((r) => r.costCents != null && Number.isFinite(Number(r.costCents)));
    const totalCostCents = costKnown
      ? rows.reduce((sum, r) => sum + Math.abs(Number(r.delta)) * Number(r.costCents), 0)
      : null;
    // 成本/差异任一缺失 ⇒ 金额未知保持 null，不以部分合计冒充涉钱金额
    if (task.amountCents == null && totalCostCents != null && totalCostCents > 0) {
      task.amountCents = totalCostCents;
    }
    const location = rows[0].warehouseId
      ? `仓库 ${rows[0].warehouseId}${rows[0].binId != null ? ` · 货位 ${rows[0].binId}` : ''}`
      : `设备 ${rows[0].deviceId || '-'}`;
    task.amountText =
      delta == null ? '差异未统计' : `${delta >= 0 ? '盘盈' : '盘亏'} ${Math.abs(delta)} 件`;
    task.keyFields = `${location} · ${rows.length} 个 SKU · 合计${task.amountText}`;
    task.detailLoaded = true;
    return rows.map(
      (r) =>
        `${r.warehouseId ? `仓库 ${r.warehouseId}` : `设备 ${r.deviceId || '-'}`} · ${r.skuId}：台账 ${r.quantityBefore} → 目标 ${r.countedQuantity}（${Number(r.delta) > 0 ? '+' : ''}${r.delta}）${
          r.responsibleParty ? `，责任方：${r.responsibleParty}` : ''
        }${r.reason ? `，原因：${r.reason}` : ''}`
    );
  }
  if (task.bizType === 'WAREHOUSE_STOCKTAKE_DIFF') {
    const detail = await api.request<AdminDynamicRow>(
      AdminEndpoints.warehouseStocktake(task.bizId),
      'GET'
    );
    if (!detail) throw new Error('盘点单明细为空');
    const diffLines = (detail.lines || []).filter(
      (l: AdminDynamicRow) => Number(l.diffQty || 0) !== 0
    );
    task.amountText = `差异 ${diffLines.length} 行`;
    task.keyFields = `仓库 ${detail.warehouseName || detail.warehouseId || '-'} · 盘点单 ${detail.stocktakeNo || task.bizId} · ${task.amountText}`;
    task.detailLoaded = true;
    return [
      `仓库：${detail.warehouseName || detail.warehouseId || '-'} · 状态：${detail.status || '-'}`,
      ...diffLines.map(
        (l: AdminDynamicRow) =>
          `${l.skuName || l.skuId}：账面 ${l.bookQty} → 实盘 ${l.countedQty ?? '-'}（${Number(l.diffQty) > 0 ? '+' : ''}${l.diffQty}）${l.diffReason ? `，原因：${l.diffReason}` : ''}`
      ),
      '批准后由过账人再次执行「复盘调整」落库存，本次审批不直接改库存'
    ];
  }
  if (task.bizType === 'WAREHOUSE_INBOUND') {
    const detail = await api.request<AdminDynamicRow>(
      AdminEndpoints.warehouseInboundApprovalDetail(task.bizId),
      'GET'
    );
    if (!detail) throw new Error('入库审批明细为空');
    const lines = detail.lines || [];
    const totalQty =
      detail.kind === 'BIN_INBOUND'
        ? Number(detail.quantity || 0)
        : lines.reduce((sum: number, l: AdminDynamicRow) => sum + Number(l.quantity || 0), 0);
    task.amountCents = null;
    task.amountText = `入库 ${totalQty} 件`;
    task.keyFields = `仓库 ${detail.warehouseId}${detail.binCode ? ` · 货位 ${detail.binCode}` : ''} · ${totalQty} 件`;
    task.detailLoaded = true;
    return [
      `仓库：${detail.warehouseId}${detail.binCode ? ` · 货位：${detail.binCode}` : ''} · 状态：${detail.status}`,
      ...(detail.refNo ? [`来源/参考单号：${detail.refNo}`] : []),
      ...(detail.kind === 'BIN_INBOUND'
        ? [
            `${detail.skuId || '-'}：数量 ${detail.quantity ?? '-'}${detail.batchNo ? ` · 批次 ${detail.batchNo}` : ''}${detail.expiryDate ? ` · 到期 ${detail.expiryDate}` : ''}`
          ]
        : lines.map(
            (l: AdminDynamicRow) =>
              `${l.skuId}：数量 ${l.quantity}${l.batchNo ? ` · 批次 ${l.batchNo}` : ''}${l.expiryDate ? ` · 到期 ${l.expiryDate}` : ''}`
          )),
      ...(detail.notes ? [`备注：${detail.notes}`] : [])
    ];
  }
  task.detailLoaded = true;
  return ['该类型请到对应业务页查看详情并处理。'];
}

let deepLinkHandledKey = '';
const crud = useCrudTable<ApprovalTask>({
  rowKey: (r) => r.taskId,
  // B11 底座：审批批量跨页保留勾选
  reserveSelection: true,
  errorMessage: '加载审批待办失败',
  fetchPage: async (params) => {
    const data = await api.request<AdminDynamicRow>(
      AdminEndpoints.approvalsInbox(INBOX_FETCH_LIMIT),
      'GET'
    );
    const all: ApprovalTask[] = data?.pendingTasks ?? [];
    inboxFetchedCount.value = all.length;
    inboxPendingTotal.value = Number(data?.pendingTaskCount ?? all.length);
    const deepBizType = String(route.query.bizType || '');
    const deepBizId = String(route.query.bizId || '');
    const deepKey = deepBizId ? deepBizType + '|' + deepBizId : '';
    if (deepKey && deepKey !== deepLinkHandledKey) {
      deepLinkHandledKey = deepKey;
      const target = all.find(
        (t) => t.bizId === deepBizId && (!deepBizType || t.bizType === deepBizType)
      );
      if (target) {
        void openDetail(target);
      } else {
        ElMessage.warning(
          '未在当前待办中找到单号 ' +
            deepBizId +
            '（可能已办结、不在最近 ' +
            INBOX_FETCH_LIMIT +
            ' 条内，或非本人待办）'
        );
      }
    }
    // 关键词只在已加载的最近 INBOX_FETCH_LIMIT 条内过滤（截断提示已明示上限）
    const kw = keyword.value.trim().toLowerCase();
    const filtered = kw
      ? all.filter((t) =>
          [
            t.taskId,
            t.title,
            t.bizId,
            t.bizType,
            bizLabel(t.bizType),
            t.nodeName,
            t.submitterName
          ].some((x) =>
            String(x || '')
              .toLowerCase()
              .includes(kw)
          )
        )
      : all;
    const start = params.page * params.size;
    const items = filtered.slice(start, start + params.size);
    // 当前页金额/关键字段并发回填（失败不挡列表，批量通过时再拦截盲批）
    await Promise.all(
      items.filter(isSupported).map((task) =>
        enrichTask(task).catch(() => {
          task.keyFields = '明细加载失败，点击标题重试';
        })
      )
    );
    // U-F9：分页 total 只报已加载（关键词过滤后）条数，尾页不再是无提示空表
    return { items, total: filtered.length };
  }
});

function search() {
  void router.replace({
    query: {
      ...route.query,
      keyword: keyword.value.trim() ? keyword.value.trim() : undefined
    }
  });
  void crud.search();
}

function reset() {
  keyword.value = '';
  search();
}

watch(
  () => route.query.keyword,
  () => {
    const next = typeof route.query.keyword === 'string' ? route.query.keyword : '';
    if (next === keyword.value) return;
    keyword.value = next;
    void crud.search();
  }
);

const selectedSupported = computed(() =>
  crud
    .pickSelected(crud.displayItems)
    .filter(
      (r) => crud.selectedKeys.includes(r.taskId) && isSupported(r) && r.assignedToMe !== false
    )
);

const detailVisible = ref(false);
const detailLoading = ref(false);
const detailTask = ref<ApprovalTask | null>(null);
const detailLines = ref<string[]>([]);

async function openDetail(row: ApprovalTask) {
  detailTask.value = row;
  detailLines.value = [];
  detailVisible.value = true;
  detailLoading.value = true;
  try {
    detailLines.value = await enrichTask(row);
  } catch (e) {
    detailLines.value = [errorMessage(e, '加载审批明细失败')];
  } finally {
    detailLoading.value = false;
  }
}

const reviewVisible = ref(false);
const reviewApprove = ref(true);
const reviewItems = ref<ApprovalTask[]>([]);
const reviewRemark = ref('');
const reviewSelfReviewReason = ref('');
const reviewing = ref(false);
const reviewMoneyCents = computed(() =>
  reviewItems.value.reduce((sum, r) => sum + Math.abs(r.amountCents || 0), 0)
);
const reviewUnknownAmountCount = computed(
  () => reviewItems.value.filter((r) => r.amountCents == null).length
);
const reviewSelfItems = computed(() =>
  reviewItems.value.filter((r) => isSelfSubmitted(r, auth.userId))
);

async function prepareReview(items: ApprovalTask[], approve: boolean) {
  const supported = items.filter(isSupported);
  if (!supported.length) {
    ElMessage.warning('所选事项不支持在此批量审批，请到业务页处理');
    return;
  }
  if (supported.length < items.length) {
    ElMessage.warning(`已排除 ${items.length - supported.length} 条不支持批量审批的事项`);
  }
  // 盲批闭合：涉钱（采购）金额未加载成功不许通过，先补拉明细
  for (const item of supported) {
    if (approve && item.bizType === 'PURCHASE_ORDER' && item.amountCents == null) {
      try {
        await enrichTask(item);
      } catch {
        ElMessage.error(`采购单 ${item.bizId} 明细加载失败，已取消审批（防盲批）`);
        return;
      }
    }
  }
  reviewItems.value = supported;
  reviewApprove.value = approve;
  reviewRemark.value = '';
  reviewSelfReviewReason.value = '';
  reviewVisible.value = true;
}

function openBatchReview(approve: boolean) {
  void prepareReview(selectedSupported.value, approve);
}

function openSingleReview(row: ApprovalTask, approve: boolean) {
  detailVisible.value = false;
  void prepareReview([row], approve);
}

async function submitReview() {
  const remark = reviewRemark.value.trim();
  if (!reviewApprove.value && !remark) {
    ElMessage.warning('驳回备注必填');
    return;
  }
  const selfReviewReason = reviewSelfReviewReason.value.trim();
  if (reviewSelfItems.value.length && !selfReviewReason) {
    ElMessage.warning('自审理由必填');
    return;
  }
  if (selfReviewReason.length > 500) {
    ElMessage.warning('自审理由不超过 500 字');
    return;
  }
  // 自审二次确认：本人提交本人审批须明示留痕，确认后才带 selfReviewConfirmed=true
  if (reviewSelfItems.value.length) {
    try {
      await ElMessageBox.confirm(
        selfReviewConfirmText(
          reviewSelfItems.value.map((r) => r.title),
          reviewApprove.value
        ),
        '自审确认',
        {
          type: 'warning',
          confirmButtonText: '确认自审并继续',
          cancelButtonText: '取消'
        }
      );
    } catch {
      return;
    }
  }
  // 涉钱批量二次确认：核对单数与合计金额（整数分展示）
  if (reviewApprove.value && reviewMoneyCents.value > 0 && reviewItems.value.length > 1) {
    try {
      await ElMessageBox.confirm(
        `确认批量通过 ${reviewItems.value.length} 单，涉钱合计 ${yuanText(reviewMoneyCents.value)}？通过后按各单审批流继续流转/落账。`,
        '涉钱批量审批二次确认',
        { type: 'warning', confirmButtonText: '确认通过', cancelButtonText: '再检查一下' }
      );
    } catch {
      return;
    }
  }
  reviewing.value = true;
  // U-F2：后端单批上限 50，前端勾选可达 100——按 50 分批顺序提交并汇总，
  // 不再整批撞 400。中途整批请求失败时，已提交批次不重提，弹窗只留未提交部分供重试。
  const selfReviewConfirmed = reviewSelfItems.value.length > 0;
  let succeeded = 0;
  let failed = 0;
  let firstFailureMessage = '';
  const failedItems = [] as typeof reviewItems.value;
  try {
    while (reviewItems.value.length) {
      const chunk = reviewItems.value.slice(0, BATCH_REVIEW_MAX);
      const result = await api.request<AdminDynamicRow>(
        AdminEndpoints.approvalsBatchReview,
        'POST',
        {
          approve: reviewApprove.value,
          remark: remark || undefined,
          ...(selfReviewConfirmed ? { selfReviewConfirmed: true, selfReviewReason } : {}),
          items: chunk.map((r) => ({ bizType: r.bizType, bizId: r.bizId }))
        }
      );
      const chunkSucceeded = Number(result?.succeeded ?? 0);
      const chunkFailed = Number(result?.failed ?? 0);
      if (chunkSucceeded + chunkFailed !== chunk.length) {
        throw new Error('批量审批结果与提交条数不一致，请刷新待办核对后再重试');
      }
      succeeded += chunkSucceeded;
      failed += chunkFailed;
      for (const r of result?.results || []) {
        if (!r.ok) {
          const item = chunk.find((c) => c.bizType === r.bizType && c.bizId === r.bizId);
          if (item) failedItems.push(item);
        }
      }
      if (!firstFailureMessage) {
        const firstFailure = (result?.results || []).find((r: AdminDynamicRow) => !r.ok);
        if (firstFailure?.message) firstFailureMessage = String(firstFailure.message);
      }
      reviewItems.value = reviewItems.value.slice(chunk.length);
    }
    if (failed > 0) {
      ElMessage.warning(
        '已处理 ' +
          succeeded +
          ' 单，失败 ' +
          failed +
          ' 单' +
          (firstFailureMessage ? '：' + firstFailureMessage : '') +
          '；弹窗中仅保留失败单，可修正后重试'
      );
      reviewItems.value = failedItems;
      await crud.load();
      return;
    }
    ElMessage.success(
      reviewApprove.value ? '已通过 ' + succeeded + ' 单' : '已驳回 ' + succeeded + ' 单'
    );
    reviewVisible.value = false;
    crud.clearSelection();
    await crud.load();
  } catch (e) {
    if (succeeded > 0 || failed > 0) {
      ElMessage.warning(
        `已处理 ${succeeded} 单、失败 ${failed} 单后中断：${errorMessage(e, '审批失败')}；弹窗中剩余 ${reviewItems.value.length} 单未提交，可重试`
      );
      await crud.load();
    } else {
      ElMessage.error(errorMessage(e, '审批失败'));
    }
  } finally {
    reviewing.value = false;
  }
}

/** L-10：撤回防重（与 withdrawingRefundId 同模式）——确认框期间即占闩，防连点叠框/重复 POST。 */
const withdrawingTaskId = ref<number | null>(null);

async function withdrawInventoryAdjustment(row: ApprovalTask) {
  if (withdrawingTaskId.value != null) return;
  withdrawingTaskId.value = row.taskId;
  try {
    try {
      await ElMessageBox.confirm(
        `确认撤回库存调整单 ${row.bizId}？仅待审批（全行 PENDING）可撤回，撤回后审批待办同步取消，库存不变。`,
        '撤回库存调整单',
        { type: 'warning', confirmButtonText: '确认撤回', cancelButtonText: '取消' }
      );
    } catch {
      return;
    }
    try {
      await api.request(AdminEndpoints.inventoryAdjustmentWithdraw(row.bizId), 'POST');
      ElMessage.success('库存调整单已撤回');
      detailVisible.value = false;
      crud.clearSelection();
      await crud.load();
    } catch (e) {
      ElMessage.error(errorMessage(e, '撤回失败'));
    }
  } finally {
    withdrawingTaskId.value = null;
  }
}

const reassignVisible = ref(false);
const reassignTask = ref<ApprovalTask | null>(null);

function openReassign(row: ApprovalTask) {
  reassignTask.value = row;
  detailVisible.value = false;
  reassignVisible.value = true;
}

async function onReassigned() {
  // 转派后归属已变：清勾选防拿旧归属批量审批，再刷新列表
  crud.clearSelection();
  await crud.load();
}

// ── C9 已批盘盈待核效期（后端 verify-expiry 此前无前端入口） ──
type GainExpiryDoc = { docNo: string; summary: string; totalDelta: number };
// 录效期放行是库存写动作，只认补货编辑权；approval:list 仅看待办不得提交放行
const canVerifyGainExpiry = computed(() => auth.hasPerm('ops:replenishment:edit'));
const gainExpiryDocs = ref<GainExpiryDoc[]>([]);
const gainExpiryLoading = ref(false);
const gainExpiryError = ref('');
const GAIN_EXPIRY_SCAN_LIMIT = 100;
const gainExpiryTruncated = ref(false);
// 盘盈待核表走 CrudTable（裸 el-table 门禁）；接口一次返回全量行，本地聚合后交控制器分页
const gainCrud = useCrudTable<GainExpiryDoc>({
  rowKey: (r) => r.docNo,
  autoLoad: false,
  fetchPage: async () => {
    if (!canVerifyGainExpiry.value) return [];
    gainExpiryLoading.value = true;
    try {
      const rows = await api.request<AdminDynamicRow[]>(
        AdminEndpoints.inventoryAdjustments(`status=APPROVED&limit=${GAIN_EXPIRY_SCAN_LIMIT}`),
        'GET'
      );
      const byDoc = new Map<string, GainExpiryDoc>();
      for (const r of rows || []) {
        if (Number(r.delta) <= 0 || r.expiryVerifiedAt || !r.docNo) continue;
        // V690：显式待核标记 false=已可售（含小额免审已入可售），不得混进待核效期列表
        if (r.expiryPendingVerify === false) continue;
        const doc = byDoc.get(String(r.docNo)) || {
          docNo: String(r.docNo),
          summary: '',
          totalDelta: 0
        };
        const place = r.warehouseId ? `仓库 ${r.warehouseId}` : `设备 ${r.deviceId || '-'}`;
        doc.summary = doc.summary
          ? `${doc.summary}；${place} · ${r.skuId}`
          : `${place} · ${r.skuId}`;
        doc.totalDelta += Number(r.delta) || 0;
        byDoc.set(doc.docNo, doc);
      }
      gainExpiryDocs.value = [...byDoc.values()];
      // 恰好打满上限 ⇒ 可能截断漏检，必须披露，不假装已全量核完
      gainExpiryTruncated.value = (rows || []).length >= GAIN_EXPIRY_SCAN_LIMIT;
      gainExpiryError.value = '';
      return gainExpiryDocs.value;
    } catch (e) {
      gainExpiryError.value = errorMessage(e, '加载待核效期盘盈单失败');
      gainExpiryTruncated.value = false;
      gainExpiryDocs.value = [];
      return [];
    } finally {
      gainExpiryLoading.value = false;
    }
  }
});
const gainExpiryVisible = ref(false);
const gainExpiryDoc = ref<GainExpiryDoc | null>(null);
const gainExpirySubmitting = ref(false);
const gainExpiryForm = ref<{ productionDate: string; expiryDate: string }>({
  productionDate: '',
  expiryDate: ''
});

async function loadGainExpiryDocs() {
  if (!canVerifyGainExpiry.value) return;
  await gainCrud.search();
}

function openVerifyGainExpiry(row: GainExpiryDoc) {
  gainExpiryDoc.value = row;
  gainExpiryForm.value = { productionDate: '', expiryDate: '' };
  gainExpiryVisible.value = true;
}

const gainExpiryDateValid = computed(() => {
  const { productionDate, expiryDate } = gainExpiryForm.value;
  if (!expiryDate) return false;
  const today = new Date();
  const todayText = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, '0')}-${String(
    today.getDate()
  ).padStart(2, '0')}`;
  if (expiryDate <= todayText) return false;
  if (productionDate && (productionDate > todayText || productionDate >= expiryDate)) return false;
  return true;
});

async function submitVerifyGainExpiry() {
  const doc = gainExpiryDoc.value;
  if (!doc || gainExpirySubmitting.value) return;
  if (!gainExpiryDateValid.value) {
    ElMessage.warning('效期不合法：到期日期须晚于今天，生产日期不得晚于今天且须早于到期日期');
    return;
  }
  gainExpirySubmitting.value = true;
  try {
    await api.request(AdminEndpoints.inventoryAdjustmentVerifyExpiry(doc.docNo), 'POST', {
      productionDate: gainExpiryForm.value.productionDate || null,
      expiryDate: gainExpiryForm.value.expiryDate
    });
    ElMessage.success('效期已核实，盘盈批次已放行入可售库存');
    gainExpiryVisible.value = false;
    await loadGainExpiryDocs();
  } catch (e) {
    ElMessage.error(errorMessage(e, '效期放行失败'));
  } finally {
    gainExpirySubmitting.value = false;
  }
}

void loadGainExpiryDocs();
</script>

<style scoped>
.gain-expiry-block {
  margin-top: var(--space-4);
  border-top: 1px solid var(--el-border-color-lighter);
  padding-top: var(--space-3);
}
.gain-expiry-head {
  display: flex;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin-bottom: var(--space-2);
}
.muted {
  color: var(--layout-muted, #64748b);
  font-size: 12px;
}
.overdue {
  color: var(--el-color-danger);
  font-size: 12px;
  font-weight: 600;
}
.detail-title {
  margin: 0 0 var(--space-2);
}
.detail-amount {
  font-weight: 700;
  font-size: 16px;
}
.detail-lines {
  margin: var(--space-3) 0;
  padding-left: 18px;
  line-height: 1.7;
}
.detail-actions {
  display: flex;
  gap: var(--space-2);
  margin-top: var(--space-4);
}
/* 自审提示行内警告块（替代常驻 el-alert；2026-12-25 横幅棘轮） */
.review-self-hint {
  margin: 0 0 var(--space-2);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--el-color-warning-light-5);
  border-radius: var(--el-border-radius-base);
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning-dark-2);
  font-size: 12px;
  line-height: 1.6;
}
</style>
