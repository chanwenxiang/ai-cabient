<script setup lang="ts">
import { yuanText as yuan } from '@/utils/display';
import { maskEmailDisplay, maskTaxNoDisplay } from '@/utils/phone-mask';
import { computed, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { CircleCheck, CircleClose, RefreshLeft } from '@element-plus/icons-vue';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { useAuthStore } from '@/stores/auth';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { errorMessage } from '@/utils/error-message';
import { displayBizNo, formatDateTime } from '@aicabinet/shared-uni/format';
import { enrichedUserDisplay } from '@/utils/display-enrichment';

interface InvoiceRow {
  invoiceId: number;
  orderId: string;
  userId: number;
  /** 后端 UserEnriched 展示字段 */
  userName?: string;
  userPhone?: string;
  title: string;
  taxNo?: string;
  email?: string;
  amountCents: number;
  status: string;
  rejectReason?: string;
  createdAt?: string;
  issuedAt?: string;
  titleType?: string;
  promisedDeliverAt?: string;
  promiseWorkingDays?: number;
  deliveredAt?: string;
  statusLabel?: string;
  redFlushRefundCents?: number;
}

const auth = useAuthStore();
const route = useRoute();
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
/**
 * R2-A18③：输入框里的是**草稿**，只有点「查询」真正取过一次数才算生效。
 * 提示条的「本页命中」必须按生效口径算——原实现直接读 displayItems，
 * 边打字边变数字（看起来像实时搜索），而列表其实还是上次过滤的结果。
 */
const appliedKeyword = ref('');
// localStorage 旧值/脏值须校验：非法状态直传后端只会查出空列表，运营误判无申请。
const INVOICE_STATUSES = [
  '',
  'PENDING',
  'ISSUED',
  'DELIVERED',
  'RED_FLUSH_PENDING',
  'RED_FLUSHED',
  'WITHDRAWN',
  'REJECTED'
];
const storedInvoiceStatus = localStorage.getItem('ops_invoice_status_tab') ?? '';
const routeStatus = typeof route.query.status === 'string' ? route.query.status.toUpperCase() : '';
const statusTab = ref(
  INVOICE_STATUSES.includes(routeStatus) && routeStatus
    ? routeStatus
    : INVOICE_STATUSES.includes(storedInvoiceStatus)
      ? storedInvoiceStatus
      : ''
);
/** 行级动作在途守卫（受理/交付/驳回）：弹窗前占位防连点重复提交。 */
const rowBusyId = ref<number | null>(null);
const batchLoading = ref<'issue' | 'reject' | ''>('');
/** 红冲确认进行中的申请号：防双击重复提交（后端终态后重复确认返回 409）。 */
const redFlushingId = ref<number | null>(null);

const canEdit = computed(() => auth.hasPerm('ops:invoice:edit'));

// 关键词走后端 keyword（申请号/订单/用户ID/抬头；税号/邮箱/手机号不参与，防 oracle）
// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 全部内建（本表无排序、无 CSV 导出）
const crud = useCrudTable<InvoiceRow>({
  rowKey: (r) => r.invoiceId,
  fetchPage: async (params) => {
    // 取数这一瞬间的口径就是「生效关键词」；输入框后续的改动不影响本次结果
    const kw = keyword.value;
    const q = new URLSearchParams({
      page: String(params.page), // 0 起（useCrudTable 已换算）
      size: String(params.size)
    });
    if (statusTab.value) q.set('status', statusTab.value);
    if (kw.trim()) q.set('keyword', kw.trim());
    const data = await api.request<{ items: InvoiceRow[]; total: number }>(
      AdminEndpoints.invoicesList(q)
    );
    if (kw.trim() === keyword.value.trim()) appliedKeyword.value = kw;
    return { items: data.items || [], total: Number(data.total) || 0 };
  }
});

// 工作台「待开票/待红冲发票」下钻 ?status=…：页面 keep-alive 缓存时初始 routeStatus
// 不再重读，旧状态 tab 会挡住下钻目标，故监听 query 变化重新落位并查询。
watch(
  () => [route.query.status, route.query.keyword] as const,
  ([status, kw]) => {
    let changed = false;
    const nextStatus = typeof status === 'string' ? status.toUpperCase() : '';
    if (nextStatus && INVOICE_STATUSES.includes(nextStatus) && nextStatus !== statusTab.value) {
      statusTab.value = nextStatus;
      changed = true;
    }
    const nextKeyword = typeof kw === 'string' ? kw : '';
    if (nextKeyword !== keyword.value) {
      keyword.value = nextKeyword;
      changed = true;
    }
    if (changed) void crud.search();
  }
);

const statusOptions = [
  { value: '', label: '全部' },
  { value: 'PENDING', label: '已受理待开具' },
  { value: 'ISSUED', label: '开具已受理交付中' },
  { value: 'DELIVERED', label: '已交付' },
  { value: 'RED_FLUSH_PENDING', label: '待红冲' },
  { value: 'RED_FLUSHED', label: '已红冲' },
  { value: 'WITHDRAWN', label: '已撤回' },
  { value: 'REJECTED', label: '已驳回' }
];

function statusLabel(s?: string) {
  switch (String(s || '').toUpperCase()) {
    case 'PENDING':
      return '已受理待开具';
    case 'ISSUED':
      return '开具已受理交付中';
    case 'DELIVERED':
      return '已交付';
    case 'RED_FLUSH_PENDING':
      return '待红冲';
    case 'RED_FLUSHED':
      return '已红冲';
    case 'WITHDRAWN':
      return '已撤回';
    case 'REJECTED':
      return '已驳回';
    default:
      return s ? '未知状态' : '暂无';
  }
}

/** titleType 后端一直下发此前未展示；未知枚举不裸显英文码 */
function titleTypeLabel(t?: string) {
  switch (String(t || '').toUpperCase()) {
    case 'PERSONAL':
    case 'INDIVIDUAL':
      return '个人抬头';
    case 'COMPANY':
    case 'ENTERPRISE':
      return '企业抬头';
    default:
      return t ? '抬头类型未知' : '';
  }
}

function statusTag(s?: string): 'success' | 'warning' | 'info' | 'danger' {
  switch (String(s || '').toUpperCase()) {
    case 'PENDING':
    case 'ISSUED':
      return 'warning';
    case 'DELIVERED':
      return 'success';
    case 'RED_FLUSH_PENDING':
      return 'danger';
    default:
      return 'info';
  }
}

function emptyHint() {
  if (appliedKeyword.value.trim()) return '无匹配开票申请，请调整关键词';
  if (!statusTab.value) return '暂无开票申请';
  const label = statusOptions.find((o) => o.value === statusTab.value)?.label || statusTab.value;
  return `当前「${label}」无数据，可切换状态查看`;
}

function rowActions(row: InvoiceRow): CrudRowAction[] {
  if (row.status === 'ISSUED') {
    return [
      {
        key: 'deliver',
        label: '确认交付',
        icon: CircleCheck,
        type: 'success',
        perm: 'ops:invoice:edit',
        disabled: rowBusyId.value === row.invoiceId
      }
    ];
  }
  if (row.status === 'RED_FLUSH_PENDING') {
    return [
      {
        key: 'redFlush',
        label: '确认红冲完成',
        icon: RefreshLeft,
        type: 'danger',
        perm: 'ops:invoice:edit',
        disabled: redFlushingId.value === row.invoiceId
      }
    ];
  }
  if (row.status !== 'PENDING') return [];
  return [
    {
      key: 'issue',
      label: '受理开具',
      icon: CircleCheck,
      type: 'success',
      perm: 'ops:invoice:edit',
      disabled: rowBusyId.value === row.invoiceId
    },
    {
      key: 'reject',
      label: '驳回',
      icon: CircleClose,
      type: 'danger',
      perm: 'ops:invoice:edit',
      disabled: rowBusyId.value === row.invoiceId
    }
  ];
}

/** 过滤后无可审核项（含无 ops:invoice:edit 权限）时隐藏操作列 */
const showActionColumn = computed(
  () => canEdit.value && crud.displayItems.some((row) => rowActions(row).length > 0)
);

async function onRowAction(key: string, row: InvoiceRow) {
  if (key === 'issue') {
    try {
      await ElMessageBox.confirm(
        `确认受理订单 ${displayBizNo(row.orderId)} 的开具？\n（受理≠交付：不生成税控 PDF / 不发邮件，票面交付后另点「确认交付」）`,
        '受理开具（仅状态）'
      );
    } catch {
      return;
    }
    try {
      await api.request(AdminEndpoints.invoiceIssue(row.invoiceId), 'POST');
      ElMessage.success('开具已受理，请在承诺时限内交付');
      await crud.load();
    } catch (e) {
      ElMessage.error(errorMessage(e, '受理开具失败'));
    }
    return;
  }
  if (key === 'deliver') {
    try {
      await ElMessageBox.confirm(
        `确认订单 ${displayBizNo(row.orderId)} 的发票票面已交付用户？`,
        '确认交付'
      );
    } catch {
      return;
    }
    try {
      await api.request(AdminEndpoints.invoiceDeliver(row.invoiceId), 'POST');
      ElMessage.success('已确认交付');
      await crud.load();
    } catch (e) {
      ElMessage.error(errorMessage(e, '确认交付失败'));
    }
    return;
  }
  if (key === 'redFlush') {
    if (redFlushingId.value != null) return;
    redFlushingId.value = row.invoiceId;
    try {
      const refundText =
        row.redFlushRefundCents != null ? `，红冲退款 ${yuan(row.redFlushRefundCents)}` : '';
      try {
        await ElMessageBox.confirm(
          `确认订单 ${displayBizNo(row.orderId)} 的发票（金额 ${yuan(row.amountCents)}${refundText}）已在税控侧红冲/作废完成？\n` +
            '（税控通道未接入：本操作只登记红冲终态，不自动向税控发起红冲、不动资金；确认后不可撤销，用户可按剩余金额重新申请开票）',
          '确认红冲完成',
          { type: 'warning', confirmButtonText: '确认红冲完成' }
        );
      } catch {
        return;
      }
      try {
        await api.request(AdminEndpoints.invoiceRedFlush(row.invoiceId), 'POST');
        ElMessage.success('已确认红冲完成，用户可按剩余金额重新申请开票');
        await crud.load();
      } catch (e) {
        ElMessage.error(errorMessage(e, '确认红冲失败'));
        // 状态可能已被他人推进（如重复确认 409），刷新与服务端对齐
        await crud.load();
      }
    } finally {
      redFlushingId.value = null;
    }
    return;
  }
  if (key === 'reject') {
    let value = '';
    try {
      ({ value } = await ElMessageBox.prompt('驳回原因', '驳回开票', {
        inputPlaceholder: '不符合开票条件（不超过 256 字）',
        confirmButtonText: '驳回',
        inputValidator: (v: string) => !v || v.trim().length <= 256 || '驳回原因不超过 256 字'
      }));
    } catch {
      return;
    }
    try {
      await api.request(AdminEndpoints.invoiceReject(row.invoiceId), 'POST', {
        reason: value || '不符合开票条件'
      });
      ElMessage.success('已驳回');
      await crud.load();
    } catch (e) {
      ElMessage.error(errorMessage(e, '驳回开票失败'));
    }
  }
}

function onAction({ key, row }: { key: string; row: InvoiceRow }) {
  // 弹窗前占位：原先受理/交付/驳回无守卫，确认框期间连点可重复提交（后端 409 兜底但体验误报）。
  if (rowBusyId.value != null) return;
  rowBusyId.value = row.invoiceId;
  void onRowAction(key, row).finally(() => {
    rowBusyId.value = null;
  });
}

async function batchIssue() {
  if (batchLoading.value) return;
  const targets = crud.pickSelected(crud.displayItems).filter((r) => r.status === 'PENDING');
  if (!targets.length) {
    ElMessage.warning('请先勾选待开具申请');
    return;
  }
  batchLoading.value = 'issue';
  try {
    await ElMessageBox.confirm(
      `确认批量受理开具 ${targets.length} 张？\n（受理≠交付，不生成税控 PDF / 不发邮件）`,
      '批量受理开具（仅状态）',
      {
        type: 'warning'
      }
    );
  } catch {
    batchLoading.value = '';
    return;
  }
  try {
    const results = await Promise.allSettled(
      targets.map((row) => api.request(AdminEndpoints.invoiceIssue(row.invoiceId), 'POST'))
    );
    const ok = results.filter((r) => r.status === 'fulfilled').length;
    const fail = results.length - ok;
    if (fail === 0) ElMessage.success(`已受理开具 ${ok} 张`);
    else ElMessage.warning(`批量受理完成：成功 ${ok}，失败 ${fail}`);
    crud.clearSelection();
    await crud.load();
  } finally {
    batchLoading.value = '';
  }
}

async function batchReject() {
  if (batchLoading.value) return;
  const targets = crud.pickSelected(crud.displayItems).filter((r) => r.status === 'PENDING');
  if (!targets.length) {
    ElMessage.warning('请先勾选待开具申请');
    return;
  }
  batchLoading.value = 'reject';
  let reason = '不符合开票条件';
  try {
    const { value } = await ElMessageBox.prompt(
      `确认批量驳回 ${targets.length} 张开票申请？`,
      '批量驳回',
      {
        inputPlaceholder: '驳回原因（不超过 256 字）',
        confirmButtonText: '驳回',
        inputValue: reason,
        inputValidator: (v: string) => !v || v.trim().length <= 256 || '驳回原因不超过 256 字'
      }
    );
    reason = value || reason;
  } catch {
    batchLoading.value = '';
    return;
  }
  try {
    const results = await Promise.allSettled(
      targets.map((row) =>
        api.request(AdminEndpoints.invoiceReject(row.invoiceId), 'POST', { reason })
      )
    );
    const ok = results.filter((r) => r.status === 'fulfilled').length;
    const fail = results.length - ok;
    if (fail === 0) ElMessage.success(`已驳回 ${ok} 张`);
    else ElMessage.warning(`批量驳回完成：成功 ${ok}，失败 ${fail}`);
    crud.clearSelection();
    await crud.load();
  } finally {
    batchLoading.value = '';
  }
}

function search() {
  void crud.search();
}

function resetFilters() {
  keyword.value = '';
  statusTab.value = '';
  localStorage.setItem('ops_invoice_status_tab', '');
  void crud.search();
}

function onStatusChange() {
  localStorage.setItem('ops_invoice_status_tab', statusTab.value);
  void crud.search();
}
</script>

<template>
  <el-card class="page-card" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >开票申请<HelpTip
                content="受理语义：PENDING=已受理待开具，受理开具→ISSUED=交付处理中（不生成税控 PDF、不发邮件），票面交付后点「确认交付」→DELIVERED；承诺受理后 5 个工作日内交付，超期自动建运营异常卡。已开具后订单退款自动标记待红冲并建卡，税控侧红冲/作废完成后在待红冲行点「确认红冲完成」登记终态（税控未接入，本页不自动发起红冲），之后用户可按剩余金额重新申请。企业抬头强制税号。仅已支付/已完成/部分退款订单可申请；同一订单同时只允许一张有效申请，驳回后可重新申请。"
                aria-label="开票申请口径"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <template v-if="canEdit">
            <el-button
              type="success"
              plain
              :disabled="!crud.hasSelection || batchLoading !== ''"
              :loading="batchLoading === 'issue'"
              @click="batchIssue"
              >批量开具</el-button
            >
            <el-button
              type="danger"
              plain
              :disabled="!crud.hasSelection || batchLoading !== ''"
              :loading="batchLoading === 'reject'"
              @click="batchReject"
              >批量驳回</el-button
            >
          </template>
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="状态" class="filter-item-sm">
        <el-select v-model="statusTab" @change="onStatusChange">
          <el-option
            v-for="o in statusOptions"
            :key="o.value || 'all'"
            :label="o.label"
            :value="o.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="申请号 / 订单号 / 用户ID / 抬头"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
      </el-form-item>
    </el-form>

    <el-alert
      v-if="appliedKeyword.trim()"
      type="info"
      :closable="false"
      show-icon
      class="keyword-scope-hint"
      :title="`已按关键词筛选：共命中 ${crud.total} 条（服务端跨页筛选）。`"
    />
    <p v-else-if="keyword.trim()" class="keyword-scope-hint muted">
      关键词尚未生效：点「查询」后才会筛选。
    </p>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="invoiceId"
          selectable
          :actions="showActionColumn ? rowActions : undefined"
          :action-width="140"
          :empty-text="emptyHint()"
          @action="onAction"
        >
          <el-table-column
            label="申请号"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ displayBizNo(row.invoiceId) }}</template>
          </el-table-column>
          <el-table-column label="订单" min-width="140">
            <template #default="{ row }">{{ displayBizNo(row.orderId) }}</template>
          </el-table-column>
          <el-table-column
            label="用户"
            min-width="130"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              <div>{{ enrichedUserDisplay(row).primary }}</div>
              <div v-if="enrichedUserDisplay(row).secondary" class="muted">
                {{ enrichedUserDisplay(row).secondary }}
              </div>
            </template>
          </el-table-column>
          <el-table-column label="抬头" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="row.title || ''">{{ row.title || '暂无' }}</span>
              <div v-if="titleTypeLabel(row.titleType)" class="muted">
                {{ titleTypeLabel(row.titleType) }}
              </div>
            </template>
          </el-table-column>
          <el-table-column label="税号" width="140">
            <template #default="{ row }">{{ maskTaxNoDisplay(row.taxNo) || '未填' }}</template>
          </el-table-column>
          <el-table-column label="邮箱" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis">{{ maskEmailDisplay(row.email) || '未填' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="金额"
            width="100"
            align="right"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">
              <div>{{ yuan(row.amountCents) }}</div>
              <div v-if="row.redFlushRefundCents != null" class="muted">
                红冲退款 {{ yuan(row.redFlushRefundCents) }}
              </div>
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
              <el-tag :type="statusTag(row.status)" size="small">{{
                statusLabel(row.status)
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="驳回原因" min-width="120" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="row.rejectReason || ''">{{
                row.rejectReason || '暂无'
              }}</span>
            </template>
          </el-table-column>
          <el-table-column label="申请时间" width="150">
            <template #default="{ row }">{{ formatDateTime(row.createdAt) || '暂无' }}</template>
          </el-table-column>
          <el-table-column label="开票时间" width="150">
            <template #default="{ row }">{{
              row.issuedAt ? formatDateTime(row.issuedAt) : '未开具'
            }}</template>
          </el-table-column>
          <!-- promisedDeliverAt/deliveredAt 后端一直下发，此前运营看不到承诺时限与实际交付 -->
          <el-table-column label="承诺交付" width="170">
            <template #default="{ row }">
              <template v-if="row.promisedDeliverAt">
                <div>{{ formatDateTime(row.promisedDeliverAt) }}</div>
                <div v-if="row.promiseWorkingDays" class="muted">
                  {{ row.promiseWorkingDays }} 个工作日内
                </div>
              </template>
              <span v-else class="muted">未承诺</span>
            </template>
          </el-table-column>
          <el-table-column label="交付时间" width="150">
            <template #default="{ row }">{{
              row.deliveredAt ? formatDateTime(row.deliveredAt) : '未交付'
            }}</template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>
  </el-card>
</template>

<style scoped>
.mb {
  margin-bottom: var(--space-3);
}
.muted {
  color: var(--el-text-color-placeholder);
}
.keyword-scope-hint {
  margin-bottom: var(--space-2);
}
</style>
