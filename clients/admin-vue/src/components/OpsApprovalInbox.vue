<template>
  <el-popover
    v-if="visible"
    v-model:visible="popoverVisible"
    placement="bottom-end"
    :width="380"
    trigger="click"
    popper-class="ops-inbox-popper"
    @show="onOpen"
  >
    <template #reference>
      <!-- 未办结与未读分开（审查 §三.7/跨端红点语义）：红=未办结待审批，灰蓝=未读消息，
           不再混成一个数——办完/读完各自下降，互不冒充 -->
      <span class="inbox-bell" :title="bellLabel">
        <el-badge
          :value="pendingTaskCount"
          :hidden="pendingTaskCount <= 0"
          :max="99"
          class="inbox-badge inbox-badge--pending"
        >
          <el-button text :title="bellLabel" :aria-label="bellLabel">
            <el-icon><Bell /></el-icon>
          </el-button>
        </el-badge>
        <span
          v-if="unreadMessageCount > 0"
          class="inbox-unread-badge"
          aria-hidden="true"
          :title="`未读消息 ${unreadMessageCount}`"
          >{{ unreadMessageCount > 99 ? '99+' : unreadMessageCount }}</span
        >
      </span>
    </template>

    <div class="inbox-panel">
      <div class="inbox-head">
        <span class="inbox-title">
          待办与消息
          <span class="inbox-summary" role="status">
            未办结 {{ pendingTaskCount }} · 未读 {{ unreadMessageCount }}
            <template v-if="loadFailed"> · 加载失败，显示上次数据</template>
          </span>
        </span>
        <el-button text size="small" @click="openApprovalPage">审批页</el-button>
        <el-button text size="small" :loading="loading" @click="loadInbox">刷新</el-button>
      </div>

      <section v-if="tasks.length" class="inbox-section">
        <div class="section-label">
          待审批 ({{ pendingTaskCount }})
          <template v-if="pendingTaskCount > tasks.length">
            · 仅显示最近 {{ tasks.length }} 条，全部见审批页</template
          >
        </div>
        <ul class="inbox-list">
          <li v-for="task in tasks" :key="'t-' + task.taskId" class="inbox-item-wrap">
            <button
              type="button"
              class="inbox-item"
              :class="{ unread: !task.readAt }"
              @click="openTask(task)"
            >
              <div class="item-title">{{ displayTaskTitle(task) }}</div>
              <div class="item-meta">
                {{ task.nodeName }} · {{ formatDateTime(task.createdAt) }}
                <template v-if="assigneeText(task)"> · {{ assigneeText(task) }}</template>
                <template v-if="task.submitterName"> · 提交人 {{ task.submitterName }}</template>
                <template v-if="task.selfSubmitted"> · 本人提交</template>
                <template v-if="overdueText(task)"> · {{ overdueText(task) }}</template>
              </div>
            </button>
            <!-- 无业务页权限时仍可在待办内办结（如财务批采购却进不了仓库页） -->
            <div
              v-if="
                canInlineReview(task) ||
                isSuperAdmin ||
                canWithdrawInventoryAdjustment(task.bizType, task.selfSubmitted)
              "
              class="inbox-actions"
            >
              <template v-if="canInlineReview(task)">
                <el-button
                  size="small"
                  type="primary"
                  :loading="reviewingTaskId === task.taskId"
                  @click.stop="inlineReview(task, true)"
                  >通过</el-button
                >
                <el-button
                  size="small"
                  type="danger"
                  plain
                  :loading="reviewingTaskId === task.taskId"
                  @click.stop="inlineReview(task, false)"
                  >驳回</el-button
                >
              </template>
              <!-- 批次2 库存调整撤回：仅提交人本人；权限门与 ApprovalInboxView 同款
                   （铃铛仅 ops:replenishment:list 可见时不给注定 403 的按钮） -->
              <el-button
                v-if="canWithdrawInventoryAdjustment(task.bizType, task.selfSubmitted)"
                v-hasPermi="['ops:replenishment:edit', 'ops:approval:list']"
                size="small"
                type="warning"
                plain
                :loading="withdrawingTaskId === task.taskId"
                :disabled="withdrawingTaskId != null"
                @click.stop="withdrawInventoryAdjustment(task)"
                >撤回调整单</el-button
              >
              <el-button v-if="isSuperAdmin" size="small" plain @click.stop="openReassign(task)"
                >转派</el-button
              >
            </div>
          </li>
        </ul>
      </section>

      <section v-if="messages.length" class="inbox-section">
        <div class="section-label">站内消息 ({{ unreadMessageCount }} 未读)</div>
        <ul class="inbox-list">
          <li v-for="msg in messages" :key="'m-' + msg.id" class="inbox-item-wrap">
            <button
              type="button"
              class="inbox-item"
              :class="{ unread: !msg.read }"
              @click="openMessage(msg)"
            >
              <div class="item-title">{{ displayMessageTitle(msg.title) }}</div>
              <div class="item-meta">{{ msg.body }} · {{ formatDateTime(msg.createdAt) }}</div>
            </button>
          </li>
        </ul>
      </section>

      <section v-if="history.length" class="inbox-section">
        <div class="section-label">审批历史 ({{ history.length }})</div>
        <ul class="inbox-list">
          <li v-for="item in history" :key="'h-' + item.taskId" class="inbox-item-wrap">
            <button type="button" class="inbox-item history" @click="openHistory(item)">
              <div class="item-title">
                <span class="status-chip" :class="historyChipClass(item)">{{
                  historyChipLabel(item)
                }}</span>
                {{ displayTaskTitle(item) }}
              </div>
              <div class="item-meta">
                {{ item.progressText }} · {{ formatDateTime(item.actedAt) }}
              </div>
            </button>
          </li>
        </ul>
      </section>

      <el-empty
        v-if="!loading && !tasks.length && !messages.length && !history.length"
        :description="loadFailed ? '待办加载失败，请点刷新重试' : '暂无待办'"
      />
    </div>
  </el-popover>
  <ApprovalReassignDialog
    v-model="reassignVisible"
    :task-id="reassignTask?.taskId ?? null"
    :task-title="reassignTask ? displayTaskTitle(reassignTask) : undefined"
    @done="loadInbox"
  />
</template>

<script setup lang="ts">
import { computed, h, nextTick, onMounted, onUnmounted, ref } from 'vue';
import { useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Bell } from '@element-plus/icons-vue';
import { formatDateTime, sanitizeNotifyTitle } from '@aicabinet/shared-uni/format';
import { displayLabel } from '@aicabinet/shared-dict';
import { api, isLoggedIn } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { useAuthStore } from '@/stores/auth';
import { errorMessage } from '@/utils/error-message';
import { yuanText } from '@/utils/display';
import { useNavAccess } from '@/composables/useNavAccess';
import ApprovalReassignDialog from '@/components/ApprovalReassignDialog.vue';
import {
  approvalAssigneeText,
  isSelfSubmitted,
  isSuperAdminRoleNames,
  selfReviewConfirmText
} from '@/utils/approval-assignee';
import {
  emitPurchaseOrderReviewed,
  onPurchaseOrderReviewed,
  showPurchaseReviewToast,
  formatPurchaseReviewError,
  type PurchaseOrderPatch
} from '@/utils/purchase-order-sync';
import { canWithdrawInventoryAdjustment } from '@/utils/void-entries';

type ApprovalTask = {
  taskId: number;
  bizType: string;
  bizId: string;
  title: string;
  nodeName: string;
  actionPath?: string;
  createdAt?: string;
  readAt?: string | null;
  /** 当前节点处理人姓名（超管可见全部待办时据此区分归属） */
  assigneeNames?: string[];
  submitterId?: number | string;
  submitterName?: string;
  assignedToMe?: boolean;
  /** 本人提交、本人审批（自审须二次确认并留痕） */
  selfSubmitted?: boolean;
};

type InboxMessage = {
  id: number;
  title: string;
  body: string;
  bizType?: string;
  bizId?: string;
  read?: boolean;
  createdAt?: string;
};

/** 本人已处理节点 + 整单流程进度。 */
type ApprovalHistoryItem = {
  taskId: number;
  instanceId?: number;
  bizType: string;
  bizId: string;
  title: string;
  myNodeName?: string;
  myStatus?: string;
  instanceStatus?: string;
  currentNodeName?: string | null;
  progressText?: string;
  actionPath?: string;
  actedAt?: string;
};

type InventoryAdjustmentRow = {
  deviceId?: string | null;
  warehouseId?: string | null;
  binId?: number | null;
  costCents?: number | null;
  responsibleParty?: string | null;
  skuId: string;
  quantityBefore: number;
  countedQuantity: number;
  delta: number;
  reason?: string | null;
  evidenceUrl?: string | null;
};

type WarehouseInboundDetail = {
  docNo: string;
  kind: string;
  warehouseId: string;
  binCode?: string | null;
  status: string;
  summary?: string;
  refNo?: string | null;
  notes?: string | null;
  lines?: {
    skuId: string;
    batchNo?: string;
    productionDate?: string;
    expiryDate?: string;
    quantity: number;
  }[];
  skuId?: string | null;
  batchNo?: string | null;
  productionDate?: string | null;
  expiryDate?: string | null;
  quantity?: number | null;
};

type PurchaseOrderDetail = {
  purchaseOrderId: number;
  supplierName?: string;
  supplierId?: string;
  warehouseName?: string;
  warehouseId?: string;
  status?: string;
  refNo?: string;
  notes?: string;
  lines?: {
    skuId: string;
    batchNo?: string;
    orderedQty: number;
    unitCostCents: number;
  }[];
};

type InboxDto = {
  pendingTaskCount: number;
  unreadMessageCount: number;
  pendingTasks: ApprovalTask[];
  recentMessages: InboxMessage[];
  historyItems?: ApprovalHistoryItem[];
};

const POLL_MS = 60_000;
const router = useRouter();
const auth = useAuthStore();
const { canAccessPath } = useNavAccess();

const loading = ref(false);
const loadFailed = ref(false);
function overdueText(task: ApprovalTask): string {
  if (!task.createdAt) return '';
  const waitedMs = Date.now() - new Date(task.createdAt).getTime();
  if (!Number.isFinite(waitedMs) || waitedMs < 24 * 3600_000) return '';
  return '已等待约 ' + Math.floor(waitedMs / 3600_000) + ' 小时（超 24h SLA）';
}
const popoverVisible = ref(false);
const reviewingTaskId = ref<number | null>(null);
const pendingTaskCount = ref(0);
const unreadMessageCount = ref(0);
const tasks = ref<ApprovalTask[]>([]);
const messages = ref<InboxMessage[]>([]);
const history = ref<ApprovalHistoryItem[]>([]);
let pollTimer: ReturnType<typeof setInterval> | undefined;
let offPurchaseReviewed: (() => void) | undefined;
// 批次B：轮询/聚焦/手动刷新单飞 + 代际守卫，慢响应不覆盖新数据、不叠发请求
let loadInFlight: Promise<void> | null = null;
let loadGeneration = 0;
let markReadInFlight = false;

const visible = computed(
  () => auth.hasPerm('ops:approval:list') || auth.hasPerm('ops:replenishment:list')
);

const isSuperAdmin = computed(
  () => auth.isSuperAdmin || isSuperAdminRoleNames(auth.profile?.roleNames)
);
const assigneeText = (task: ApprovalTask) =>
  approvalAssigneeText(task.assigneeNames, task.assignedToMe);

const reassignVisible = ref(false);
const reassignTask = ref<ApprovalTask | null>(null);

function openReassign(task: ApprovalTask) {
  reassignTask.value = task;
  // 先关 Popover 再开弹窗，避免弹窗被 Popover 焦点回收立刻关掉（同 inlineReview）
  popoverVisible.value = false;
  reassignVisible.value = true;
}

/**
 * 角标分开计（审查 §三.7）：红角标=未办结待审批（办结才降），灰蓝角标=未读消息（读完才降）。
 * 原先两数相加混成一个，读完消息角标还在、办完审批也看不出还剩多少未读。
 */
const bellLabel = computed(
  () => `待办与消息：未办结 ${pendingTaskCount.value}，未读消息 ${unreadMessageCount.value}`
);

function loadInbox(): Promise<void> {
  if (!visible.value || !isLoggedIn()) return Promise.resolve();
  if (loadInFlight) return loadInFlight;
  const generation = ++loadGeneration;
  loading.value = true;
  loadInFlight = (async () => {
    try {
      const data = await api.request<InboxDto>(AdminEndpoints.approvalsInbox(15), 'GET');
      if (generation !== loadGeneration) return;
      pendingTaskCount.value = Number(data?.pendingTaskCount ?? 0);
      unreadMessageCount.value = Number(data?.unreadMessageCount ?? 0);
      tasks.value = data?.pendingTasks ?? [];
      messages.value = data?.recentMessages ?? [];
      history.value = data?.historyItems ?? [];
      loadFailed.value = false;
    } catch {
      if (generation === loadGeneration) loadFailed.value = true;
    } finally {
      if (generation === loadGeneration) {
        loading.value = false;
        loadInFlight = null;
      }
    }
  })();
  return loadInFlight;
}

/**
 * 打开面板即视为已读：红点消失；「待审批 (N)」仍表示未办结任务数。
 */
async function onOpen() {
  await loadInbox();
  await markVisibleAsRead();
}

/** 将面板内未读待办/消息批量标记已读。 */
async function markVisibleAsRead() {
  if (markReadInFlight) return;
  const unreadTasks = tasks.value.filter((t) => !t.readAt && t.assignedToMe !== false);
  const unreadMessages = messages.value.filter((m) => !m.read);
  if (!unreadTasks.length && !unreadMessages.length) return;
  markReadInFlight = true;
  try {
    // 批次B：一次批量请求替代逐条 POST 的 N+1（后端 best-effort，返回实际新标条数）
    const result = await api.request<{ tasksMarked?: number; messagesMarked?: number }>(
      AdminEndpoints.approvalsInboxRead,
      'POST',
      {
        taskIds: unreadTasks.map((t) => t.taskId),
        messageIds: unreadMessages.map((m) => m.id)
      }
    );
    const now = new Date().toISOString();
    for (const task of unreadTasks) task.readAt = now;
    for (const msg of unreadMessages) msg.read = true;
    // 🔴 面板只拉 15 条：按后端实际新标已读条数扣减角标，不无条件清零
    const messageOk = Number(result?.messagesMarked ?? unreadMessages.length);
    unreadMessageCount.value = Math.max(0, unreadMessageCount.value - messageOk);
  } catch {
    // 批量失败保留未读状态，下次打开/轮询再试，不假装已读
  } finally {
    markReadInFlight = false;
  }
}

function approvalBizLabel(bizType?: string) {
  return displayLabel('approval_biz_type', bizType, '审批事项');
}

function resolvePath(item: { actionPath?: string; bizType?: string; bizId?: string }): string {
  if (item.actionPath) return item.actionPath;
  if (item.bizType === 'MERCHANT_REPLEN_REQUEST') {
    return item.bizId
      ? `/replenishment?tab=requests&requestId=${encodeURIComponent(item.bizId)}`
      : '/replenishment?tab=requests';
  }
  if (item.bizType === 'PURCHASE_ORDER') {
    // 🔴 必须给拆分后的子页路径，不能给旧入口 `/warehouse?tab=purchase`：navPathOf() 会砍掉
    //   query 得到 `/warehouse`，而 config/menu.ts 只登记了 8 个仓储子页、没有 `/warehouse` 本身
    //   ⇒ findNavByPath 精确匹配落空 ⇒ canAccessPath fail-closed ⇒ 任何人（含超管）点待办都弹
    //   「当前账号无业务页权限」。旧入口只在 router 里留了 redirect 兼容手输地址。
    // 仓库页已消费 keyword（后端 q 纯数字精确匹配 purchaseOrderId），带单号定位该单
    return item.bizId
      ? `/warehouse/procurement?tab=purchase&keyword=${encodeURIComponent(item.bizId)}`
      : '/warehouse/procurement?tab=purchase';
  }
  if (item.bizType === 'MERCHANT_WITHDRAW') {
    return item.bizId
      ? `/merchant-withdraw?tab=withdraws&requestId=${encodeURIComponent(item.bizId)}`
      : '/merchant-withdraw?tab=withdraws';
  }
  if (item.bizType === 'MERCHANT_WALLET_ADJUST') {
    return '/merchant-withdraw?tab=adjust';
  }
  if (item.bizType === 'LINE_WITHDRAW') {
    return item.bizId
      ? `/line-managers?tab=withdraws&requestId=${encodeURIComponent(item.bizId)}`
      : '/line-managers?tab=withdraws';
  }
  if (item.bizType === 'BALANCE_REFUND') {
    return item.bizId
      ? `/balance-refunds?status=ALL&keyword=${encodeURIComponent(item.bizId)}`
      : '/balance-refunds';
  }
  if (item.bizType === 'MERCHANT_ONBOARD') {
    return item.bizId
      ? `/merchant-onboarding?onboardingId=${encodeURIComponent(item.bizId)}`
      : '/merchant-onboarding';
  }
  if (item.bizType === 'WAREHOUSE_INBOUND') {
    return item.bizId
      ? '/warehouse/stock?bizId=' + encodeURIComponent(item.bizId)
      : '/warehouse/stock';
  }
  if (item.bizId && item.bizType) {
    return (
      '/approval-inbox?bizType=' +
      encodeURIComponent(item.bizType) +
      '&bizId=' +
      encodeURIComponent(item.bizId)
    );
  }
  return '/approval-inbox';
}

function displayTaskTitle(task: { title?: string; bizType?: string }): string {
  return sanitizeNotifyTitle(task.title || approvalBizLabel(task.bizType));
}

/**
 * 历史数据可能仍为「待审批：」前缀，展示时统一成「审批提醒：」以免与上方待办混淆。
 * @param {string | undefined} title
 */
function displayMessageTitle(title?: string): string {
  if (!title) return '';
  const normalized = title.startsWith('待审批：')
    ? `审批提醒：${title.slice('待审批：'.length)}`
    : title;
  return sanitizeNotifyTitle(normalized);
}

/**
 * @param {ApprovalHistoryItem} item
 */
function historyChipLabel(item: ApprovalHistoryItem): string {
  if (item.myStatus === 'REJECTED') return '已驳回';
  if (item.myStatus === 'APPROVED') return '已通过';
  return '已处理';
}

/**
 * @param {ApprovalHistoryItem} item
 */
function historyChipClass(item: ApprovalHistoryItem): string {
  if (item.myStatus === 'REJECTED') return 'is-rejected';
  if (item.instanceStatus === 'PENDING') return 'is-ongoing';
  return 'is-done';
}

/**
 * 待办可内联审批的业务：避免「有节点权限、无菜单权限」时点进无权页。
 */
function canInlineReview(task: ApprovalTask): boolean {
  if (!task.bizId) return false;
  // 超管可见全部待办，但只能审批派给自己的；他人的走转派，不给注定 403 的按钮
  if (task.assignedToMe === false) return false;
  if (
    task.bizType === 'PURCHASE_ORDER' ||
    task.bizType === 'INVENTORY_ADJUSTMENT' ||
    task.bizType === 'INVENTORY_LOSS_ADJUSTMENT' ||
    task.bizType === 'WAREHOUSE_STOCKTAKE_DIFF' ||
    task.bizType === 'WAREHOUSE_INBOUND'
  )
    return true;
  return false;
}

/** 无对应业务菜单权限时，点标题不要跳无权页。 */
function navPathOf(item: { actionPath?: string; bizType?: string; bizId?: string }): string {
  return resolvePath(item).split('?')[0] || '/';
}

function canNavigateTask(task: ApprovalTask): boolean {
  return canAccessPath(navPathOf(task));
}

function canNavigateItem(item: { actionPath?: string; bizType?: string; bizId?: string }): boolean {
  return canAccessPath(navPathOf(item));
}

function navigateFromInbox(path: string) {
  popoverVisible.value = false;
  router.push(path);
}

function purchaseConfirmSubject(task: ApprovalTask): string {
  const title = String(task.title || '').trim();
  if (title) {
    if (/采购单/.test(title)) return title;
    return title;
  }
  const id = String(task.bizId || '').trim();
  return id ? `采购单 ${id}` : '该采购单';
}

async function inlineReview(task: ApprovalTask, approve: boolean) {
  const isInventoryAdjustment =
    task.bizType === 'INVENTORY_ADJUSTMENT' || task.bizType === 'INVENTORY_LOSS_ADJUSTMENT';
  const isStocktakeDiff = task.bizType === 'WAREHOUSE_STOCKTAKE_DIFF';
  const isWarehouseInbound = task.bizType === 'WAREHOUSE_INBOUND';
  if (
    (!isInventoryAdjustment &&
      !isStocktakeDiff &&
      !isWarehouseInbound &&
      task.bizType !== 'PURCHASE_ORDER') ||
    !task.bizId
  )
    return;
  // IMP-019：先关 Popover，再等焦点/动画释放，避免 MessageBox 被立刻关掉
  popoverVisible.value = false;
  await nextTick();
  await new Promise<void>((resolve) => {
    requestAnimationFrame(() => {
      window.setTimeout(resolve, 80);
    });
  });
  let detailLines: string[] = [];
  let evidenceUrls: string[] = [];
  // 批次B 盲批闭合：三类内联审批都先拉明细，加载失败一律取消审批
  try {
    if (isInventoryAdjustment) {
      const rows = await api.request<InventoryAdjustmentRow[]>(
        AdminEndpoints.inventoryAdjustmentDetail(task.bizId),
        'GET'
      );
      if (!rows?.length) throw new Error('明细为空');
      detailLines = rows.map((r) => {
        const location = r.warehouseId
          ? `仓库 ${r.warehouseId}${r.binId != null ? ` · 货位 ${r.binId}` : ''}`
          : `设备 ${r.deviceId || '-'}`;
        const parts = [
          `${location} · ${r.skuId}：台账 ${r.quantityBefore} → 目标 ${r.countedQuantity}（${r.delta > 0 ? '+' : ''}${r.delta}）`
        ];
        if (r.costCents != null) parts.push(`单位成本 ${yuanText(r.costCents)}`);
        if (r.responsibleParty) parts.push(`责任方：${r.responsibleParty}`);
        if (r.reason) parts.push(`原因：${r.reason}`);
        if (r.evidenceUrl) parts.push('凭证：有（见下方链接）');
        return parts.join('，');
      });
      evidenceUrls = rows
        .map((r) => r.evidenceUrl || '')
        .filter((u) => /^https?:\/\//.test(u) || u.startsWith('/'));
    } else if (isStocktakeDiff) {
      const detail = await api.request<{
        stocktakeNo?: string;
        warehouseId?: string;
        warehouseName?: string;
        status?: string;
        lines?: {
          skuId: string;
          skuName?: string;
          bookQty: number;
          countedQty?: number | null;
          diffQty: number;
          diffReason?: string | null;
        }[];
      }>(AdminEndpoints.warehouseStocktake(task.bizId), 'GET');
      if (!detail) throw new Error('明细为空');
      detailLines.push(
        `盘点单 ${detail.stocktakeNo || task.bizId} · 仓库 ${detail.warehouseName || detail.warehouseId || '-'} · 状态：${detail.status || '-'}`
      );
      const diffLines = (detail.lines || []).filter((l) => l.diffQty !== 0);
      if (!diffLines.length) throw new Error('差异明细为空');
      for (const l of diffLines) {
        detailLines.push(
          `${l.skuName || l.skuId}：账面 ${l.bookQty} → 实盘 ${l.countedQty ?? '-'}（${l.diffQty > 0 ? '+' : ''}${l.diffQty}）${l.diffReason ? `，原因：${l.diffReason}` : ''}`
        );
      }
      detailLines.push('批准后由过账人再次执行「复盘调整」落库存，本次审批不直接改库存');
    } else if (isWarehouseInbound) {
      const detail = await api.request<WarehouseInboundDetail>(
        AdminEndpoints.warehouseInboundApprovalDetail(task.bizId),
        'GET'
      );
      if (!detail) throw new Error('明细为空');
      detailLines.push(
        `仓库：${detail.warehouseId}${detail.binCode ? ` · 货位：${detail.binCode}` : ''} · 状态：${detail.status}`
      );
      if (detail.refNo) detailLines.push(`来源/参考单号：${detail.refNo}`);
      if (detail.notes) detailLines.push(`备注：${detail.notes}`);
      if (detail.kind === 'BIN_INBOUND') {
        detailLines.push(
          `${detail.skuId || '-'}：数量 ${detail.quantity ?? '-'}${detail.batchNo ? ` · 批次 ${detail.batchNo}` : ''}${detail.expiryDate ? ` · 到期 ${detail.expiryDate}` : ''}`
        );
      } else {
        const lines = detail.lines || [];
        if (!lines.length) throw new Error('明细为空');
        const totalQty = lines.reduce((sum, l) => sum + Number(l.quantity || 0), 0);
        detailLines.push(`共 ${lines.length} 行，合计数量 ${totalQty}`);
        for (const l of lines) {
          detailLines.push(
            `${l.skuId}：数量 ${l.quantity}${l.batchNo ? ` · 批次 ${l.batchNo}` : ''}${l.expiryDate ? ` · 到期 ${l.expiryDate}` : ''}`
          );
        }
      }
    } else {
      const detail = await api.request<PurchaseOrderDetail>(
        AdminEndpoints.purchaseOrder(task.bizId),
        'GET'
      );
      const lines = detail?.lines || [];
      if (!detail || !lines.length) throw new Error('明细为空');
      // 任一行数量/单价缺失 ⇒ 合计未知，抛错不低估采购金额
      if (
        lines.some(
          (l) =>
            l.orderedQty == null ||
            l.unitCostCents == null ||
            !Number.isFinite(Number(l.orderedQty)) ||
            !Number.isFinite(Number(l.unitCostCents))
        )
      ) {
        throw new Error('采购单明细金额未统计');
      }
      const totalCents = lines.reduce(
        (sum, l) => sum + Number(l.orderedQty) * Number(l.unitCostCents),
        0
      );
      const totalQty = lines.reduce((sum, l) => sum + Number(l.orderedQty), 0);
      detailLines.push(
        `供应商：${detail.supplierName || detail.supplierId || '-'} · 仓库：${detail.warehouseName || detail.warehouseId || '-'}`
      );
      if (detail.refNo) detailLines.push(`参考单号：${detail.refNo}`);
      detailLines.push(
        `共 ${lines.length} 行，合计数量 ${totalQty}，采购金额 ${yuanText(totalCents)}`
      );
      for (const l of lines) {
        detailLines.push(
          `${l.skuId}：${l.orderedQty} × ${yuanText(l.unitCostCents)}${l.batchNo ? ` · 批次 ${l.batchNo}` : ''}`
        );
      }
      if (detail.notes) detailLines.push(`备注：${detail.notes}`);
    }
  } catch (e) {
    ElMessage.error(errorMessage(e, '加载审批明细失败，已取消审批'));
    return;
  }
  const subject = isStocktakeDiff
    ? `仓库盘点差异单 ${task.bizId}`
    : isInventoryAdjustment
      ? `${task.bizType === 'INVENTORY_LOSS_ADJUSTMENT' ? '库存盘亏报损单' : '库存盘盈调整单'} ${task.bizId}`
      : isWarehouseInbound
        ? sanitizeNotifyTitle(task.title || `仓库入库审批单 ${task.bizId}`)
        : purchaseConfirmSubject(task);
  const confirmTitle = approve
    ? `确认通过 ${subject}（${task.nodeName || '当前节点'}）？`
    : `确认驳回 ${subject}？`;
  const confirmMessage = detailLines.length
    ? h('div', { style: 'line-height: 1.6; max-height: 50vh; overflow: auto' }, [
        h('div', confirmTitle),
        h('div', { style: 'margin-top: 8px; font-weight: 600' }, '审批明细：'),
        ...detailLines.map((line) => h('div', { style: 'font-size: 13px; margin-top: 2px' }, line)),
        ...evidenceUrls.map((url, i) =>
          h('div', { style: 'font-size: 13px; margin-top: 4px' }, [
            h('a', { href: url, target: '_blank', rel: 'noopener noreferrer' }, `查看凭证 ${i + 1}`)
          ])
        )
      ])
    : confirmTitle;
  // B6：备注可填（驳回必填），不再写死「审批通过/审批驳回」
  let remark = '';
  try {
    const result = await ElMessageBox.prompt(confirmMessage, approve ? '审批通过' : '审批驳回', {
      type: approve ? 'info' : 'warning',
      appendTo: 'body',
      confirmButtonText: approve ? '通过' : '驳回',
      inputType: 'textarea',
      inputPlaceholder: approve
        ? '审批备注（选填，不超过 500 字）'
        : '驳回备注（必填，提交人可见，不超过 500 字）',
      // 后端 ApprovalController remark 上限 500 字（独立审批页已限，收件箱此前漏限）
      inputValidator: (value: string) => {
        const text = (value || '').trim();
        if (!approve && !text) return '驳回备注必填';
        return text.length <= 500 || '审批备注不能超过 500 字';
      }
    });
    remark = (result.value || '').trim();
  } catch {
    return;
  }
  // 自审二次确认：本人提交本人审批须明示留痕，确认后才带 selfReviewConfirmed=true
  const selfReview = isSelfSubmitted(task, auth.userId);
  let selfReviewReason = '';
  if (selfReview) {
    try {
      const result = await ElMessageBox.prompt(
        selfReviewConfirmText([subject], approve),
        '自审确认',
        {
          type: 'warning',
          appendTo: 'body',
          confirmButtonText: '确认自审并继续',
          cancelButtonText: '取消',
          inputType: 'textarea',
          inputValue: remark,
          inputPlaceholder: '自审理由（必填，将记入审计）',
          inputValidator: (value: string) =>
            (value || '').trim() && (value || '').trim().length <= 500
              ? true
              : '自审理由必填且不超过 500 字'
        }
      );
      selfReviewReason = (result.value || '').trim();
    } catch {
      return;
    }
  }
  const selfReviewPayload = selfReview ? { selfReviewConfirmed: true, selfReviewReason } : {};
  reviewingTaskId.value = task.taskId;
  try {
    if (isInventoryAdjustment) {
      const rows = await api.request<{ status?: string }[]>(
        AdminEndpoints.inventoryAdjustmentReview(task.bizId),
        'POST',
        {
          approve,
          remark: remark || undefined,
          ...selfReviewPayload
        }
      );
      const allApproved =
        Array.isArray(rows) && rows.length > 0 && rows.every((r) => r.status === 'APPROVED');
      ElMessage.success(
        approve
          ? allApproved
            ? task.bizType === 'INVENTORY_LOSS_ADJUSTMENT'
              ? '已通过，报损已落账'
              : '已通过，盘盈凭据已入可售库存'
            : '已通过当前节点，待后续审批'
          : '已驳回，库存未变化'
      );
    } else if (isStocktakeDiff) {
      const batch = await api.request<{ results?: { ok?: boolean; message?: string }[] }>(
        AdminEndpoints.approvalsBatchReview,
        'POST',
        {
          approve,
          remark: remark || undefined,
          ...selfReviewPayload,
          items: [{ bizType: task.bizType, bizId: task.bizId }]
        }
      );
      const first = batch?.results?.[0];
      if (!first?.ok) {
        throw new Error(first?.message || '审批失败');
      }
      ElMessage.success(
        approve ? '已通过，请过账人再次执行「复盘调整」落库存' : '已驳回，库存未变化'
      );
    } else if (isWarehouseInbound) {
      const row = await api.request<{ status?: string }>(
        AdminEndpoints.warehouseInboundApprovalReview(task.bizId),
        'POST',
        {
          approve,
          remark: remark || undefined,
          ...selfReviewPayload
        }
      );
      ElMessage.success(
        approve
          ? row?.status === 'APPROVED'
            ? '已通过，仓库库存已入账'
            : '已通过当前节点，待后续审批'
          : '已驳回，库存未变化'
      );
    } else {
      const updated = await api.request<PurchaseOrderPatch>(
        AdminEndpoints.purchaseOrderReview(task.bizId),
        'POST',
        {
          approve,
          remark: remark || undefined,
          ...selfReviewPayload
        }
      );
      emitPurchaseOrderReviewed(updated || { purchaseOrderId: task.bizId });
      showPurchaseReviewToast(updated, approve);
    }
    await loadInbox();
  } catch (e) {
    if (isInventoryAdjustment || isStocktakeDiff || isWarehouseInbound) {
      ElMessage.error(errorMessage(e, approve ? '审批失败' : '驳回失败'));
    } else {
      ElMessage.error(formatPurchaseReviewError(e));
    }
  } finally {
    reviewingTaskId.value = null;
  }
}

const withdrawingTaskId = ref<number | null>(null);

async function withdrawInventoryAdjustment(task: ApprovalTask) {
  if (withdrawingTaskId.value != null || !task.bizId) return;
  // 确认框期间即占闩（与 ApprovalInboxView L-10 同口径），防连点叠框/重复 POST
  withdrawingTaskId.value = task.taskId;
  popoverVisible.value = false;
  try {
    try {
      await ElMessageBox.confirm(
        `确认撤回库存调整单 ${task.bizId}？仅待审批（全行 PENDING）可撤回，撤回后审批待办同步取消，库存不变。`,
        '撤回库存调整单',
        { type: 'warning', confirmButtonText: '确认撤回', cancelButtonText: '取消' }
      );
    } catch {
      return;
    }
    await api.request(AdminEndpoints.inventoryAdjustmentWithdraw(task.bizId), 'POST');
    ElMessage.success('库存调整单已撤回');
    await loadInbox();
  } catch (e) {
    ElMessage.error(errorMessage(e, '撤回失败'));
  } finally {
    withdrawingTaskId.value = null;
  }
}

async function openTask(task: ApprovalTask) {
  try {
    await api.request(AdminEndpoints.approvalsTaskRead(task.taskId), 'POST');
    // 仅标记已读样式；待审批数量仍按 PENDING 任务计，不因点开而减少
    task.readAt = new Date().toISOString();
  } catch {
    // still navigate when allowed
  }
  if (!canNavigateTask(task)) {
    ElMessage.info(
      canInlineReview(task)
        ? '当前账号无业务页权限，请使用下方「通过 / 驳回」完成审批'
        : '当前账号无该业务页权限'
    );
    return;
  }
  navigateFromInbox(resolvePath(task));
}

async function openMessage(msg: InboxMessage) {
  try {
    await api.request(AdminEndpoints.approvalsMessageRead(msg.id), 'POST');
    if (!msg.read) unreadMessageCount.value = Math.max(0, unreadMessageCount.value - 1);
    msg.read = true;
  } catch {
    // still navigate when allowed
  }
  if (!canNavigateItem(msg)) {
    ElMessage.info('当前账号无该业务页权限');
    return;
  }
  navigateFromInbox(resolvePath(msg));
}

/**
 * @param {ApprovalHistoryItem} item
 */
function openHistory(item: ApprovalHistoryItem) {
  if (!canNavigateItem(item)) {
    ElMessage.info('当前账号无该业务页权限');
    return;
  }
  navigateFromInbox(resolvePath(item));
}

function openApprovalPage() {
  popoverVisible.value = false;
  router.push('/approval-inbox');
}

function onWindowFocus() {
  void loadInbox();
}

onMounted(() => {
  void loadInbox();
  pollTimer = setInterval(() => void loadInbox(), POLL_MS);
  window.addEventListener('focus', onWindowFocus);
  offPurchaseReviewed = onPurchaseOrderReviewed(() => {
    void loadInbox();
  });
});

onUnmounted(() => {
  if (pollTimer) clearInterval(pollTimer);
  window.removeEventListener('focus', onWindowFocus);
  offPurchaseReviewed?.();
});
</script>

<style scoped>
.inbox-bell {
  position: relative;
  display: inline-flex;
}
.inbox-badge :deep(.el-badge__content) {
  top: 6px;
  right: 10px;
}
/* 未读消息角标：灰蓝小 pill，贴在铃铛左下，与右上红色未办结角标分开 */
.inbox-unread-badge {
  position: absolute;
  left: -2px;
  bottom: 0;
  min-width: 16px;
  height: 16px;
  padding: 0 var(--space-1);
  border-radius: 999px;
  background: var(--layout-muted, #64748b);
  color: var(--el-color-white);
  font-size: 11px;
  line-height: 16px;
  text-align: center;
  pointer-events: none;
}
.inbox-summary {
  margin-left: 6px;
  font-size: 12px;
  font-weight: 400;
  color: var(--layout-muted, #64748b);
}
.inbox-panel {
  max-height: 420px;
  overflow: auto;
}
.inbox-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--space-2);
}
.inbox-title {
  font-weight: 600;
  font-size: 14px;
}
.inbox-section + .inbox-section {
  margin-top: var(--space-3);
  padding-top: var(--space-2);
  border-top: 1px solid var(--layout-border, #e2e8f0);
}
.section-label {
  font-size: 12px;
  color: var(--layout-muted, #64748b);
  margin-bottom: 6px;
}
.inbox-list {
  list-style: none;
  margin: 0;
  padding: 0;
}
.inbox-item-wrap {
  margin: 0;
}
.inbox-actions {
  display: flex;
  gap: var(--space-2);
  padding: 0 10px var(--space-2);
}
.inbox-item {
  display: block;
  width: 100%;
  padding: var(--space-2) 10px;
  border: none;
  border-radius: 8px;
  background: transparent;
  color: inherit;
  font: inherit;
  text-align: left;
  cursor: pointer;
}
.inbox-item:hover {
  background: var(--layout-hover, rgba(148, 163, 184, 0.12));
}
.inbox-item.unread .item-title {
  font-weight: 600;
}
.inbox-item.history .item-title {
  font-weight: 500;
}
.item-title {
  font-size: 13px;
  line-height: 1.35;
  word-break: break-word;
}
.item-meta {
  margin-top: 2px;
  font-size: 11px;
  color: var(--layout-muted, #64748b);
  line-height: 1.35;
  word-break: break-word;
}
.status-chip {
  display: inline-block;
  margin-right: 6px;
  padding: 0 6px;
  border-radius: 4px;
  font-size: 11px;
  font-weight: 600;
  line-height: 18px;
  vertical-align: 1px;
}
.status-chip.is-done {
  color: #15803d;
  background: rgba(34, 197, 94, 0.12);
}
.status-chip.is-ongoing {
  color: #b45309;
  background: rgba(245, 158, 11, 0.14);
}
.status-chip.is-rejected {
  color: #b91c1c;
  background: rgba(239, 68, 68, 0.12);
}
</style>
