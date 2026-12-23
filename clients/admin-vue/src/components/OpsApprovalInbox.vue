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
      <el-badge :value="badgeCount" :hidden="badgeCount <= 0" :max="99" class="inbox-badge">
        <el-button text title="审批待办" aria-label="审批待办">
          <el-icon><Bell /></el-icon>
        </el-button>
      </el-badge>
    </template>

    <div class="inbox-panel">
      <div class="inbox-head">
        <span class="inbox-title">待办与消息</span>
        <el-button text size="small" :loading="loading" @click="loadInbox">刷新</el-button>
      </div>

      <section v-if="tasks.length" class="inbox-section">
        <div class="section-label">待审批 ({{ pendingTaskCount }})</div>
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
              </div>
            </button>
            <!-- 无业务页权限时仍可在待办内办结（如财务批采购却进不了仓库页） -->
            <div v-if="canInlineReview(task)" class="inbox-actions">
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
        description="暂无待办"
      />
    </div>
  </el-popover>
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
import { useNavAccess } from '@/composables/useNavAccess';
import {
  emitPurchaseOrderReviewed,
  onPurchaseOrderReviewed,
  showPurchaseReviewToast,
  formatPurchaseReviewError,
  type PurchaseOrderPatch
} from '@/utils/purchase-order-sync';

type ApprovalTask = {
  taskId: number;
  bizType: string;
  bizId: string;
  title: string;
  nodeName: string;
  actionPath?: string;
  createdAt?: string;
  readAt?: string | null;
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
  skuId: string;
  quantityBefore: number;
  countedQuantity: number;
  delta: number;
  reason?: string | null;
  evidenceUrl?: string | null;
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
const popoverVisible = ref(false);
const reviewingTaskId = ref<number | null>(null);
const pendingTaskCount = ref(0);
const unreadMessageCount = ref(0);
const tasks = ref<ApprovalTask[]>([]);
const messages = ref<InboxMessage[]>([]);
const history = ref<ApprovalHistoryItem[]>([]);
let pollTimer: ReturnType<typeof setInterval> | undefined;
let offPurchaseReviewed: (() => void) | undefined;

const visible = computed(
  () => auth.hasPerm('ops:approval:list') || auth.hasPerm('ops:replenishment:list')
);

/** 角标：待审批任务数 + 未读消息（审批办结后 pending 立刻下降，避免「办完角标还在」） */
const badgeCount = computed(() => pendingTaskCount.value + unreadMessageCount.value);

async function loadInbox() {
  if (!visible.value || !isLoggedIn()) return;
  loading.value = true;
  try {
    const data = await api.request<InboxDto>(AdminEndpoints.approvalsInbox(15), 'GET');
    pendingTaskCount.value = Number(data?.pendingTaskCount ?? 0);
    unreadMessageCount.value = Number(data?.unreadMessageCount ?? 0);
    tasks.value = data?.pendingTasks ?? [];
    messages.value = data?.recentMessages ?? [];
    history.value = data?.historyItems ?? [];
  } catch {
    // ignore transient errors; badge keeps last value
  } finally {
    loading.value = false;
  }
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
  const taskJobs: Promise<void>[] = [];
  const messageJobs: Promise<void>[] = [];
  for (const task of tasks.value) {
    if (task.readAt) continue;
    taskJobs.push(
      (async () => {
        try {
          await api.request(AdminEndpoints.approvalsTaskRead(task.taskId), 'POST');
          task.readAt = new Date().toISOString();
        } catch {
          /* 忽略单条失败，仍继续 */
        }
      })()
    );
  }
  for (const msg of messages.value) {
    if (msg.read) continue;
    messageJobs.push(
      (async () => {
        try {
          await api.request(AdminEndpoints.approvalsMessageRead(msg.id), 'POST');
          msg.read = true;
        } catch {
          /* 忽略单条失败，仍继续 */
        }
      })()
    );
  }
  if (!taskJobs.length && !messageJobs.length) return;
  const results = await Promise.allSettled([...taskJobs, ...messageJobs]);
  const messageOk = results.slice(taskJobs.length).filter((r) => r.status === 'fulfilled').length;
  // 🔴 面板只拉 15 条：原实现无条件清零 ⇒ 未读超过 15 条时剩余未读在下次轮询前不可见、角标却显示 0。
  // 改为按「本次成功标已读的消息条数」扣减。
  unreadMessageCount.value = Math.max(0, unreadMessageCount.value - messageOk);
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
    // R3-A-R3-6：orderId 参在采购单列表页无人消费（定位不到单据），只留 tab
    return '/warehouse/procurement?tab=purchase';
  }
  if (item.bizType === 'MERCHANT_WITHDRAW' || item.bizType === 'MERCHANT_WALLET_ADJUST') {
    return '/merchant-withdraw';
  }
  if (item.bizType === 'LINE_WITHDRAW') return '/line-managers?tab=withdraws';
  if (item.bizType === 'BALANCE_REFUND') return '/balance-refunds';
  if (item.bizType === 'MERCHANT_ONBOARD') {
    return item.bizId
      ? `/merchant-onboarding?onboardingId=${encodeURIComponent(item.bizId)}`
      : '/merchant-onboarding';
  }
  if (item.bizType === 'INVENTORY_ADJUSTMENT') return '/approvals';
  if (item.bizType === 'WAREHOUSE_INBOUND') return '/warehouse/stock';
  return '/replenishment?tab=requests';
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
  if (
    task.bizType === 'PURCHASE_ORDER' ||
    task.bizType === 'INVENTORY_ADJUSTMENT' ||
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
  const isInventoryAdjustment = task.bizType === 'INVENTORY_ADJUSTMENT';
  const isWarehouseInbound = task.bizType === 'WAREHOUSE_INBOUND';
  if (
    (!isInventoryAdjustment && !isWarehouseInbound && task.bizType !== 'PURCHASE_ORDER') ||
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
  let adjustmentLines: string[] = [];
  if (isInventoryAdjustment) {
    // 审批前加载明细：前后值/原因/凭证，加载失败则取消审批，避免盲批
    try {
      const rows = await api.request<InventoryAdjustmentRow[]>(
        AdminEndpoints.inventoryAdjustmentDetail(task.bizId),
        'GET'
      );
      adjustmentLines = (rows || []).map((r) => {
        const parts = [
          `${r.skuId}：台账 ${r.quantityBefore} → 目标 ${r.countedQuantity}（+${r.delta}）`
        ];
        if (r.reason) parts.push(`原因：${r.reason}`);
        if (r.evidenceUrl) parts.push('凭证：有');
        return parts.join('，');
      });
    } catch (e) {
      ElMessage.error(errorMessage(e, '加载盘盈明细失败，已取消审批'));
      return;
    }
  }
  const subject = isInventoryAdjustment
    ? `库存盘盈调整单 ${task.bizId}`
    : isWarehouseInbound
      ? sanitizeNotifyTitle(task.title || `仓库入库审批单 ${task.bizId}`)
      : purchaseConfirmSubject(task);
  const confirmTitle = approve
    ? `确认通过 ${subject}（${task.nodeName || '当前节点'}）？`
    : `确认驳回 ${subject}？`;
  const confirmMessage = adjustmentLines.length
    ? h('div', { style: 'line-height: 1.6' }, [
        h('div', confirmTitle),
        h('div', { style: 'margin-top: 8px; font-weight: 600' }, '调整明细：'),
        ...adjustmentLines.map((line) =>
          h('div', { style: 'font-size: 13px; margin-top: 2px' }, line)
        )
      ])
    : confirmTitle;
  try {
    await ElMessageBox.confirm(confirmMessage, approve ? '审批通过' : '审批驳回', {
      type: approve ? 'info' : 'warning',
      appendTo: 'body',
      confirmButtonText: approve ? '通过' : '驳回'
    });
  } catch {
    return;
  }
  reviewingTaskId.value = task.taskId;
  try {
    if (isInventoryAdjustment) {
      const rows = await api.request<{ status?: string }[]>(
        AdminEndpoints.inventoryAdjustmentReview(task.bizId),
        'POST',
        {
          approve,
          remark: approve ? '审批通过' : '审批驳回'
        }
      );
      const allApproved =
        Array.isArray(rows) && rows.length > 0 && rows.every((r) => r.status === 'APPROVED');
      ElMessage.success(
        approve
          ? allApproved
            ? '已通过，盘盈凭据已入可售库存'
            : '已通过当前节点，待后续审批'
          : '已驳回，库存未变化'
      );
    } else if (isWarehouseInbound) {
      const row = await api.request<{ status?: string }>(
        AdminEndpoints.warehouseInboundApprovalReview(task.bizId),
        'POST',
        {
          approve,
          remark: approve ? '审批通过' : '审批驳回'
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
          remark: approve ? '审批通过' : '审批驳回'
        }
      );
      emitPurchaseOrderReviewed(updated || { purchaseOrderId: task.bizId });
      showPurchaseReviewToast(updated, approve);
    }
    await loadInbox();
  } catch (e) {
    if (isInventoryAdjustment || isWarehouseInbound) {
      ElMessage.error(errorMessage(e, approve ? '审批失败' : '驳回失败'));
    } else {
      ElMessage.error(formatPurchaseReviewError(e));
    }
  } finally {
    reviewingTaskId.value = null;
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
.inbox-badge :deep(.el-badge__content) {
  top: 6px;
  right: 10px;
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
