<script setup lang="ts">
import { centsToYuanCsv, yuanText as yuan } from '@/utils/display';
import { sumKnown } from '@/utils/report-metrics';
import { computed, onActivated, reactive, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { CircleCheck, CircleClose } from '@element-plus/icons-vue';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { useAuthStore } from '@/stores/auth';
import { useNavAccess } from '@/composables/useNavAccess';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import type { BalanceRefundRequestDto, PageResult } from '@aicabinet/shared-types';
import { displayLabel } from '@aicabinet/shared-dict';
import { displayBizNo, formatDateTime } from '@aicabinet/shared-uni/format';
import { runFundReviewBatch } from '@/utils/money-ui-contracts';

const auth = useAuthStore();
const { goPath } = useNavAccess();
const route = useRoute();
// 审批待办深链 ?keyword=<requestId>&status=ALL：此前不读 query，且状态 tab 记在
// localStorage，目标单可能被旧状态 tab 挡住、关键词也不回填。
const REFUND_STATUSES = [
  'PENDING_REVIEW',
  'REFUNDED',
  'REJECTED',
  'FAILED',
  'PARTIAL',
  'PROCESSING',
  'WITHDRAWN',
  'ALL'
] as const;
function statusFromRoute(): string {
  const q = typeof route.query.status === 'string' ? route.query.status.toUpperCase() : '';
  return (REFUND_STATUSES as readonly string[]).includes(q) ? q : '';
}
// localStorage 旧值/脏值须校验：非法状态直传后端只会查出空列表，运营误判无申请。
const storedStatusTab = localStorage.getItem('ops_balance_refund_status_tab') || '';
const statusTab = ref(
  statusFromRoute() ||
    ((REFUND_STATUSES as readonly string[]).includes(storedStatusTab)
      ? storedStatusTab
      : 'PENDING_REVIEW')
);
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
function applyRouteQuery() {
  let changed = false;
  const nextKeyword = typeof route.query.keyword === 'string' ? route.query.keyword : '';
  if (nextKeyword !== keyword.value) {
    keyword.value = nextKeyword;
    changed = true;
  }
  const nextStatus = statusFromRoute();
  if (nextStatus && nextStatus !== statusTab.value) {
    statusTab.value = nextStatus;
    changed = true;
  }
  return changed;
}
/**
 * R2-A18③：输入框里的是**草稿**，只有点「查询」真正取过一次数才算生效。
 * 提示条的「本页命中」必须按生效口径算——原实现直接读 displayItems，
 * 边打字边变数字（看起来像实时搜索），而列表其实还是上次过滤的结果。
 */
const appliedKeyword = ref('');
const batchLoading = ref<'approve' | 'reject' | ''>('');

const canReview = computed(() => auth.hasPerm('ops:balance-refund:review'));

/** 关键词为纯前端过滤（后端无该参数）：原 displayRows 计算属性前移到取数处，total 仍取服务端值 */
function filterByKeyword(
  rows: BalanceRefundRequestDto[],
  kwRaw: string
): BalanceRefundRequestDto[] {
  const kw = kwRaw.trim().toLowerCase();
  if (!kw) return rows;
  return rows.filter(
    (row) =>
      String(row.requestId).includes(kw) ||
      String(row.requestNo || '')
        .toLowerCase()
        .includes(kw) ||
      displayBizNo(row.requestNo).toLowerCase().includes(kw) ||
      String(row.userId || '').includes(kw)
  );
}

function createdAtMs(createdAt?: string) {
  if (!createdAt) return 0;
  const t = new Date(createdAt).getTime();
  return Number.isFinite(t) ? t : 0;
}

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 全部内建；
// 固定「申请时间倒序」（原 displayRows 排序前移到取数处，本表无表头排序配置）
const crud = useCrudTable<BalanceRefundRequestDto>({
  rowKey: (r) => r.requestId,
  fetchPage: async (params) => {
    // 取数这一瞬间的口径就是「生效关键词」；输入框后续的改动不影响本次结果
    const kw = keyword.value;
    const q = new URLSearchParams({
      page: String(params.page), // 0 起（useCrudTable 已换算）
      size: String(params.size)
    });
    if (statusTab.value && statusTab.value !== 'ALL') q.set('status', statusTab.value);
    const res = await api.request<PageResult<BalanceRefundRequestDto>>(
      AdminEndpoints.balanceRefundsList(q)
    );
    // 只有「仍是用户当前意图」时才认（旧响应不得改写提示条口径）
    if (kw.trim() === keyword.value.trim()) appliedKeyword.value = kw;
    const list = filterByKeyword(res?.items || [], kw);
    list.sort((a, b) => createdAtMs(b.createdAt) - createdAtMs(a.createdAt));
    return { items: list, total: Number(res?.total || 0) };
  }
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '余额退款申请',
  exportPerm: 'ops:balance-refund:export',
  headers: ['申请号', '用户ID', '金额(元)', '状态', '申请原因', '审核备注', '失败原因', '申请时间'],
  toRows: (rows) =>
    rows.map((row) => [
      displayBizNo(row.requestNo),
      row.userId ?? '',
      centsToYuanCsv(row.amountCents),
      statusLabel(row.status),
      row.reason || '',
      row.reviewRemark || '',
      row.failReason || '',
      formatDateTime(row.createdAt)
    ])
};

function statusLabel(s?: string) {
  return displayLabel('balance_refund_status', s, '未知状态');
}

function statusTagType(s?: string): 'success' | 'warning' | 'danger' | 'info' {
  switch (String(s || '').toUpperCase()) {
    case 'PENDING_REVIEW':
      return 'warning';
    case 'REFUNDED':
      return 'success';
    case 'REJECTED':
      return 'info';
    case 'FAILED':
      return 'danger';
    case 'PARTIAL':
      return 'warning';
    default:
      return 'info';
  }
}

/** §12 #91：行级在途守卫——审核中的行按钮置灰（成败/取消弹窗都复位），其他行不受影响 */
const reviewBusyIds = reactive(new Set<number>());

function rowActions(row: BalanceRefundRequestDto): CrudRowAction[] {
  // H63：PARTIAL = 渠道已有成功切片，驳回会与渠道资金不一致（后端 409）⇒ 只给「续退」。
  // 此前 PARTIAL 既无 tab 也无行操作，部分成功的单在后台根本无法续退。
  if (row.status === 'PARTIAL') {
    return [
      {
        key: 'approve',
        label: '续退',
        icon: CircleCheck,
        type: 'success',
        perm: 'ops:balance-refund:review',
        disabled: reviewBusyIds.has(row.requestId)
      }
    ];
  }
  if (row.status !== 'PENDING_REVIEW') return [];
  return [
    {
      key: 'approve',
      label: '通过',
      icon: CircleCheck,
      type: 'success',
      perm: 'ops:balance-refund:review',
      disabled: reviewBusyIds.has(row.requestId)
    },
    {
      key: 'reject',
      label: '驳回',
      icon: CircleClose,
      type: 'danger',
      perm: 'ops:balance-refund:review',
      disabled: reviewBusyIds.has(row.requestId)
    }
  ];
}

/** 过滤后无可审核项（含无 ops:balance-refund:review 权限）时隐藏操作列（避免终态页整列「暂无」） */
const showActionColumn = computed(
  () => canReview.value && crud.displayItems.some((row) => rowActions(row).length > 0)
);

function onAction({ key, row }: { key: string; row: BalanceRefundRequestDto }) {
  if (key === 'approve') void review(row, true);
  if (key === 'reject') void review(row, false);
}

function onStatusTab(name: string | number) {
  statusTab.value = String(name);
  localStorage.setItem('ops_balance_refund_status_tab', statusTab.value);
  void crud.search();
}

function search() {
  void crud.search();
}

function reset() {
  keyword.value = '';
  void crud.search();
}

watch(
  () => [route.query.keyword, route.query.status] as const,
  () => {
    if (applyRouteQuery()) void crud.search();
  }
);
onActivated(() => {
  if (applyRouteQuery()) void crud.search();
});

async function review(row: BalanceRefundRequestDto, approve: boolean) {
  // §12 #91：行级在途守卫（成败都复位）
  if (reviewBusyIds.has(row.requestId)) return;
  reviewBusyIds.add(row.requestId);
  const isResume = row.status === 'PARTIAL';
  const action = isResume ? '续退剩余' : approve ? '通过并原路退款' : '驳回';
  try {
    const { value } = await ElMessageBox.prompt(
      isResume
        ? `确认续退申请 ${displayBizNo(row.requestNo)}？只重跑此前未成功的切片（已成功部分不会重复退），申请总额 ${yuan(row.amountCents)}。`
        : approve
          ? `确认通过申请 ${displayBizNo(row.requestNo)}？将按充值单 FIFO 原路退回微信/支付宝 ${yuan(row.amountCents)}，并扣减用户余额。退款后不可撤销。`
          : `确认驳回申请 ${displayBizNo(row.requestNo)}（金额 ${yuan(row.amountCents)}）？将释放冻结金额，用户可重新申请。`,
      action,
      {
        type: 'warning',
        confirmButtonText: action,
        cancelButtonText: '取消，不执行',
        inputPlaceholder: '审核备注（可选）',
        inputValue: ''
      }
    );
    const updated = await api.request<BalanceRefundRequestDto>(
      AdminEndpoints.balanceRefundReview(row.requestId),
      'POST',
      {
        approve,
        remark: value || undefined
      }
    );
    // 续退可能仍是 PARTIAL（还有切片失败）⇒ 按服务端回的状态说，不预设「已退款」
    ElMessage.success(
      updated?.status
        ? displayLabel('balance_refund_status', updated.status)
        : isResume
          ? '已提交续退'
          : displayLabel('balance_refund_status', approve ? 'REFUNDED' : 'REJECTED')
    );
    await crud.load();
  } catch (e) {
    if (e === 'cancel' || e === 'close') return;
    ElMessage.error(e instanceof Error ? e.message : '操作失败，请重试');
  } finally {
    reviewBusyIds.delete(row.requestId);
  }
}

async function batchReviewAll(approve: boolean) {
  // 占位须在弹窗前：原先确认后才置 batchLoading，弹窗期间连点可开多个批量确认重复提交。
  if (batchLoading.value) return;
  const targets = crud.pickSelected(crud.displayItems).filter((r) => r.status === 'PENDING_REVIEW');
  if (!targets.length) {
    ElMessage.warning('请先勾选待审核申请');
    return;
  }
  batchLoading.value = approve ? 'approve' : 'reject';
  const action = approve ? '通过并原路退款' : '驳回';
  // P1-34（2026-12-04）：这条批量动作会**扣减用户余额**，确认框必须给出合计金额。
  // 只报条数时运营无法核对「这次一共退多少」，而错退的代价是真实资金。
  const totalCents = sumKnown(targets.map((r) => r.amountCents)); // 任一缺失合计未知，不低估
  try {
    const { value } = await ElMessageBox.prompt(
      approve
        ? `确认批量通过 ${targets.length} 条申请？合计 ${yuan(totalCents)}，将按充值单 FIFO 原路退款并扣减用户余额。退款后不可撤销。`
        : `确认批量驳回 ${targets.length} 条申请（合计 ${yuan(totalCents)}）？将释放冻结金额，用户可重新申请。`,
      `批量${action}`,
      {
        type: 'warning',
        confirmButtonText: action,
        cancelButtonText: '取消，不执行',
        inputPlaceholder: '审核备注（可选）',
        inputValue: ''
      }
    );
    // 🔴 串行，不许改回 Promise.allSettled（2026-10-20 决策 C）：本域「通过」会按充值单
    // FIFO 原路退款并扣减用户余额，同一用户的兄弟请求互抢钱包锁 ⇒ 撞出的 409/412
    // 不是业务失败、无法归因。判据与理由见 runFundReviewBatch。
    const remark = value || undefined;
    const { ok, failures } = await runFundReviewBatch(
      targets,
      (row) => displayBizNo(row.requestNo),
      (row) =>
        api.request(AdminEndpoints.balanceRefundReview(row.requestId), 'POST', {
          approve,
          remark
        })
    );
    if (!failures.length) {
      ElMessage.success(`已${approve ? '通过' : '驳回'} ${ok} 条`);
    } else {
      const head = failures.slice(0, 3).join('；');
      ElMessage.warning(
        `批量${action}完成：成功 ${ok}，失败 ${failures.length}：${head}` +
          (failures.length > 3 ? ` 等 ${failures.length} 条` : '')
      );
    }
    crud.clearSelection();
    await crud.load();
  } catch (e) {
    if (e === 'cancel' || e === 'close') return;
    ElMessage.error(e instanceof Error ? e.message : '操作失败，请重试');
  } finally {
    batchLoading.value = '';
  }
}
</script>

<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >余额退款申请<HelpTip
                content="用户在充值页提交 · 审核通过后按充值单原路退微信/支付宝。提交即冻结对应余额；只有「可原路退回的充值」部分能退微信/支付宝——运营赠送或已消费对应的部分不可原路退。审核通过后按充值单切片退款，部分成功会保留进度，复审可续退剩余；驳回释放冻结。金额在自动审批阈值（系统参数）内可自动审批（默认 0=全人工）。"
                aria-label="余额退款口径"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <template v-if="canReview">
            <el-button
              type="success"
              plain
              :disabled="!crud.hasSelection || batchLoading !== ''"
              :loading="batchLoading === 'approve'"
              @click="batchReviewAll(true)"
              >批量通过</el-button
            >
            <el-button
              type="danger"
              plain
              :disabled="!crud.hasSelection || batchLoading !== ''"
              :loading="batchLoading === 'reject'"
              @click="batchReviewAll(false)"
              >批量驳回</el-button
            >
          </template>
        </div>
      </div>
    </template>

    <el-tabs v-model="statusTab" class="status-tabs" @tab-change="onStatusTab">
      <el-tab-pane
        :label="displayLabel('balance_refund_status', 'PENDING_REVIEW')"
        name="PENDING_REVIEW"
      />
      <el-tab-pane :label="displayLabel('balance_refund_status', 'REFUNDED')" name="REFUNDED" />
      <el-tab-pane :label="displayLabel('balance_refund_status', 'REJECTED')" name="REJECTED" />
      <el-tab-pane label="失败" name="FAILED" />
      <!-- 部分成功/处理中此前没有入口：运营只能在「全部」里看到一行，且无法续退 -->
      <el-tab-pane :label="displayLabel('balance_refund_status', 'PARTIAL')" name="PARTIAL" />
      <el-tab-pane :label="displayLabel('balance_refund_status', 'PROCESSING')" name="PROCESSING" />
      <el-tab-pane :label="displayLabel('balance_refund_status', 'WITHDRAWN')" name="WITHDRAWN" />
      <el-tab-pane label="全部" name="ALL" />
    </el-tabs>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="申请号 / 单号 / 用户ID"
          @keyup.enter="search"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <!-- 关键词是纯前端过滤：必须点破范围，否则「共 N 条」会让人以为搜索是跨页的（P2-5） -->
    <el-alert
      v-if="appliedKeyword.trim()"
      type="info"
      :closable="false"
      show-icon
      class="keyword-scope-hint"
      :title="`关键词仅过滤当前页：本页命中 ${crud.displayItems.length} 条，服务端共 ${crud.total} 条。要查更早的申请请逐页翻或导出后检索。`"
    />
    <!-- R2-A18③：只打了字还没查询 —— 提示条不能提前出现，也不能拿上次的命中数冒充 -->
    <p v-else-if="keyword.trim()" class="muted keyword-scope-hint">
      关键词尚未生效：点「查询」后才会过滤当前页。
    </p>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="requestId"
          selectable
          :actions="showActionColumn ? rowActions : undefined"
          :csv="csvOptions"
          empty-text="暂无申请"
          @action="onAction"
        >
          <el-table-column prop="requestNo" label="申请号" min-width="160" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-id">{{ displayBizNo(row.requestNo) }}</span>
            </template>
          </el-table-column>
          <el-table-column label="用户" width="100" class-name="col-text">
            <template #default="{ row }">
              <button
                v-if="row.userId"
                type="button"
                class="link-cell"
                @click="goPath('/users', { keyword: String(row.userId) })"
              >
                {{ row.userName || `用户${row.userId}` }}
              </button>
              <span v-else class="muted">无</span>
            </template>
          </el-table-column>
          <el-table-column label="金额" width="110" align="center" class-name="col-money">
            <template #default="{ row }">{{ yuan(row.amountCents) }}</template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="statusTagType(row.status)" size="small">
                {{ statusLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="申请原因" min-width="140" class-name="col-text">
            <template #default="{ row }">{{ row.reason || '暂无' }}</template>
          </el-table-column>
          <el-table-column label="审核备注" min-width="120" class-name="col-text">
            <template #default="{ row }">{{ row.reviewRemark || '暂无' }}</template>
          </el-table-column>
          <el-table-column
            align="center"
            label="操作人"
            width="120"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span v-if="row.reviewerName">{{ row.reviewerName }}</span>
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column label="失败原因" min-width="140" class-name="col-text">
            <template #default="{ row }">{{ row.failReason || '暂无' }}</template>
          </el-table-column>
          <el-table-column
            align="center"
            label="申请时间"
            width="168"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-datetime">{{ formatDateTime(row.createdAt) }}</span>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>
  </el-card>
</template>

<style scoped>
.muted {
  color: var(--el-text-color-placeholder);
}
.keyword-scope-hint {
  margin-bottom: var(--space-2);
}
</style>
