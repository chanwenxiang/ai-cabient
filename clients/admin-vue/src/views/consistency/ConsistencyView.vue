<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >数据一致性<HelpTip
                content="默认只记录未通过项、不自动改数。巡检订单/支付/库存批次/积分/券/钱包/分账/仓存等；订单金额、库存、券链接、支付多收与会员累计消费可按规则点「修复」，积分/退款/分账/钱包偏差仅巡检，请人工核对后走退款或调账。"
                aria-label="一致性巡检说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-if="canRun" type="primary" :loading="running" @click="runCheck"
            >立即巡检</el-button
          >
        </div>
      </div>
    </template>

    <div class="kpi-tags">
      <el-tag size="small" type="danger">未通过 {{ crud.hydrated ? failCount : '…' }}</el-tag>
      <el-tag v-if="crud.hydrated && severityCounts.high > 0" size="small" type="danger">
        高优先级 {{ severityCounts.high }}
      </el-tag>
      <el-tag size="small" type="info">本页 {{ crud.hydrated ? crud.items.length : '…' }}</el-tag>
      <el-tag v-if="lastRunAt" size="small" type="success">上次巡检 {{ lastRunAt }}</el-tag>
    </div>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="onSearch">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="键 / 表 / 说明"
          @keyup.enter="onSearch"
          @clear="onSearch"
        />
      </el-form-item>
      <el-form-item label="类型" class="filter-item-sm">
        <el-select v-model="typeFilter" clearable placeholder="全部" @change="onSearch">
          <el-option
            v-for="item in consistencyTypeOptions"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="onSearch">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="id"
          selectable
          :csv="csvOptions"
          :actions="rowActions"
          actions-testid="consistency"
          :empty-text="emptyText"
          @action="onAction"
        >
          <el-table-column
            label="类型"
            width="160"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" :type="typeTag(row.checkType)">{{
                typeLabel(row.checkType)
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="键" min-width="200" class-name="col-text">
            <template #default="{ row }">
              <el-button
                v-if="keyLink(row)"
                type="primary"
                link
                class="key-link"
                :title="row.checkKey"
                @click="openKey(row)"
              >
                <code class="mono">{{ row.checkKey }}</code>
              </el-button>
              <code v-else class="mono" :title="row.checkKey">{{ row.checkKey }}</code>
            </template>
          </el-table-column>
          <el-table-column prop="tableName" label="表" width="140" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="row.tableName || ''">{{
                formatConsistencyTableName(row.tableName)
              }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="级别"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" :type="severityTag(row)">{{ severityLabel(row) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="基准" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="valueTitle(row, 'expected')">{{
                displayValue(row, 'expected')
              }}</span>
            </template>
          </el-table-column>
          <el-table-column label="对照" min-width="160" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis is-mismatch" :title="valueTitle(row, 'actual')">{{
                displayValue(row, 'actual')
              }}</span>
            </template>
          </el-table-column>
          <el-table-column label="说明" min-width="160" class-name="col-text">
            <template #default="{ row }">
              <!-- 勿用：横滚/右侧 sticky 操作列时会漂到操作列上 -->
              <span v-if="row.errorMessage" class="err-msg" :title="row.errorMessage">{{
                formatConsistencyMessage(row.errorMessage)
              }}</span>
              <span v-else class="muted">暂无</span>
            </template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" type="danger">{{ statusLabel(row.status) }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="检出时间"
            width="170"
            align="center"
            fixed="right"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-datetime">{{ formatDateTime(row.checkedAt) }}</span>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onActivated, ref, watch } from 'vue';
import { useRouter } from 'vue-router';
import { MagicStick, User } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { useAuthStore } from '@/stores/auth';
import CrudTable, { type CrudRowAction, type CrudCsvOptions } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import {
  dictOptions,
  displayLabel,
  formatConsistencyMessage,
  formatConsistencyTableName,
  formatConsistencyValue
} from '@aicabinet/shared-dict';

type Row = {
  id: number;
  checkType: string;
  tableName?: string;
  checkKey: string;
  expectedValue?: string;
  actualValue?: string;
  status: string;
  errorMessage?: string;
  checkedAt?: string;
  fixedAt?: string;
};

type RunResult = {
  failCount: number;
  failures?: Row[];
};

type FixResult = {
  recordId: number;
  fixed: boolean;
  message?: string;
};

const router = useRouter();
const auth = useAuthStore();
const canRun = computed(() => auth.hasPerm('ops:consistency:run'));
// 后端 fix 接口只认 ops:consistency:fix；旧口径把 order:refund 也放进来只会点出 403。
const canFix = computed(() => auth.hasPerm('ops:consistency:fix'));

const running = ref(false);
const fixingId = ref<number | null>(null);
const lastRunAt = ref('');
const keyword = ref('');
const typeFilter = ref('');
const consistencyTypeOptions = dictOptions('consistency_check_type');

// 列表状态机统一交给 CrudTable：分页 / 竞态防护 / 空态 / 刷新 全部内建。
// 接口无服务端分页：fetchPage 拉全量未通过记录后按当前筛选过滤 + 前端切片（page 已是 0 起）。
// KPI 标签（未通过 / 高优先级）按过滤后的全量列表统计，故另存 fullFiltered。
const fullFiltered = ref<Row[]>([]);
const crud = useCrudTable<Row>({
  rowKey: (r) => r.id,
  fetchPage: async (params) => {
    const list = (await api.request<Row[]>(AdminEndpoints.consistencyFailures, 'GET')) || [];
    return paginate(list, params.page, params.size);
  }
});

/** 关键词 / 类型过滤（原 computed filtered 逻辑原样搬移） */
function filterRows(list: Row[]): Row[] {
  const q = keyword.value.trim().toLowerCase();
  const type = (typeFilter.value ?? '').trim();
  return list.filter((row) => {
    if (type && row.checkType !== type) return false;
    if (!q) return true;
    return [row.checkKey, row.tableName, row.errorMessage].some((x) =>
      String(x || '')
        .toLowerCase()
        .includes(q)
    );
  });
}

/** 全量 → 过滤 → 前端切片；过滤后的全量另存给 KPI 标签统计 */
function paginate(list: Row[], page: number, size: number) {
  const filtered = filterRows(list);
  fullFiltered.value = filtered;
  const start = page * size;
  return { items: filtered.slice(start, start + size), total: filtered.length };
}

// 导出列与表格列一一对应（基准/对照走 displayValue 的展示口径，不导原始不透明串）。
// 独立导出码 ops:consistency:export（V579）；原持有 list 的角色由迁移自动获授。
const csvOptions: CrudCsvOptions = {
  filePrefix: '数据一致性',
  exportPerm: 'ops:consistency:export',
  headers: ['类型', '键', '表', '级别', '基准', '对照', '说明', '状态', '检出时间'],
  toRows: (rows) =>
    rows.map((r) => [
      typeLabel(r.checkType),
      r.checkKey,
      formatConsistencyTableName(r.tableName),
      severityLabel(r),
      displayValue(r, 'expected'),
      displayValue(r, 'actual'),
      formatConsistencyMessage(r.errorMessage),
      statusLabel(r.status),
      formatDateTime(r.checkedAt)
    ])
};

const failCount = computed(() => fullFiltered.value.length);

const severityCounts = computed(() => {
  let high = 0;
  for (const row of fullFiltered.value) {
    if (rowSeverity(row) === 'high') high++;
  }
  return { high };
});

/**
 * 三域钱包判据的类型名由后端按 `domain` 拼出（`MERCHANT_WALLET` / `LINE_WALLET_LEDGER_SUM` /
 * `WALLET_LEDGER_CHAIN` …），逐个枚举过一次就漏一个域 ⇒ 按后缀判定。
 * 此前正是这么漏掉两条 `*_WALLET_LEDGER_SUM`（自 P3-1a 就在写库，前端从没认得）。
 */
function isWalletCheckType(t: string) {
  return t === 'WALLET_LEDGER_CHAIN' || t.endsWith('_WALLET') || t.endsWith('_WALLET_LEDGER_SUM');
}

function rowSeverity(row: Row): 'high' | 'medium' | 'low' {
  if (
    row.checkType === 'PAYMENT_AMOUNT' ||
    row.checkType === 'PAID_GROSS_MISMATCH' ||
    row.checkType === 'WALLET_BALANCE' ||
    isWalletCheckType(row.checkType) ||
    row.checkType === 'REVENUE_SPLIT_SUM' ||
    row.checkType === 'REVENUE_SPLIT_MISSING' ||
    row.checkType === 'WAREHOUSE_NEGATIVE' ||
    row.checkType === 'CROSS_LINK'
  ) {
    return 'high';
  }
  const msg = String(row.errorMessage || '');
  if (msg.includes('实付') && msg.includes('均不符')) return 'high';
  if (msg.includes('券抵扣超过明细') || msg.includes('券字段未生效')) return 'medium';
  if (
    row.checkType === 'ORDER_AMOUNT' ||
    row.checkType === 'INVENTORY_MISMATCH' ||
    row.checkType === 'INVENTORY_ORPHAN_LOT' ||
    row.checkType === 'SLOT_SKU_MISMATCH' ||
    row.checkType === 'SLOT_CAPACITY' ||
    row.checkType === 'COUPON_OVER_QUOTA'
  ) {
    return 'medium';
  }
  return 'low';
}

function severityLabel(row: Row) {
  const s = rowSeverity(row);
  if (s === 'high') return '高';
  if (s === 'medium') return '中';
  return '低';
}

function severityTag(row: Row) {
  const s = rowSeverity(row);
  if (s === 'high') return 'danger';
  if (s === 'medium') return 'warning';
  return 'info';
}

function displayValue(row: Row, role: 'expected' | 'actual') {
  const raw = role === 'expected' ? row.expectedValue : row.actualValue;
  return formatConsistencyValue(row.checkType, role, raw, row.checkKey);
}

function valueTitle(row: Row, role: 'expected' | 'actual') {
  const raw = role === 'expected' ? row.expectedValue : row.actualValue;
  const label = role === 'expected' ? valueHint(row) : actualHint(row);
  const display = displayValue(row, role);
  const rawText =
    raw == null || String(raw).trim() === '' || String(raw).trim() === 'null'
      ? '暂无'
      : String(raw);
  if (display !== rawText) return `${label}：${display}（原始 ${rawText}）`;
  return `${label}：${display}`;
}

function fixPreview(row: Row): string {
  if (row.checkType === 'INVENTORY_MISMATCH') {
    return `将汇总库存改为在架批次合计 ${displayValue(row, 'actual')}`;
  }
  if (row.checkType === 'INVENTORY_ORPHAN_LOT') {
    return `按在架批次合计 ${displayValue(row, 'actual')} 补齐汇总库存行`;
  }
  if (row.checkType === 'ORDER_AMOUNT') {
    const msg = String(row.errorMessage || '');
    if (msg.includes('券字段未生效')) {
      return '实付与明细一致：清除未生效的券/折扣字段，并尝试退还券占用';
    }
    if (msg.includes('实付已与折后入账')) {
      return `将订单头同步为按明细应收 ${displayValue(row, 'actual')}`;
    }
    return '按服务端规则对齐订单头/明细（无匹配策略时将拒绝修复）';
  }
  return '按服务端规则修复';
}

const emptyText = computed(() => {
  if (keyword.value.trim() || (typeFilter.value ?? '').trim())
    return '无匹配未通过记录，可清空筛选';
  if (!canRun.value) return '当前无未通过记录';
  return '当前无未通过记录，点击「立即巡检」可再跑一轮';
});

// 原为响应式 computed 过滤 + watch 仅重置页码；迁移后过滤随 fetchPage 生效，筛选变化即重查
watch([keyword, typeFilter], () => {
  void crud.search();
});

function onSearch() {
  void crud.search();
}

function resetFilters() {
  keyword.value = '';
  typeFilter.value = '';
  void crud.search();
}

function typeLabel(t: string) {
  return displayLabel('consistency_check_type', t, '未知类型');
}

function valueHint(row: Row) {
  switch (row.checkType) {
    case 'ORDER_AMOUNT':
      return '订单头金额';
    case 'PAYMENT_AMOUNT':
      return '期望净入账';
    case 'INVENTORY_MISMATCH':
      return '汇总库存';
    case 'INVENTORY_ORPHAN_LOT':
      return '期望汇总行';
    case 'POINTS_IDENTITY':
      return '累计积分';
    case 'REVENUE_SPLIT_SUM':
      return '分账毛额';
    case 'SLOT_CAPACITY':
      return '货道容量';
    case 'SLOT_PHYSICAL':
      return '盘点数量';
    default:
      return '期望值';
  }
}

function actualHint(row: Row) {
  switch (row.checkType) {
    case 'ORDER_AMOUNT':
      return '按明细折后应收';
    case 'PAYMENT_AMOUNT':
      return '实际净入账';
    case 'INVENTORY_MISMATCH':
      return '在架批次合计';
    case 'INVENTORY_ORPHAN_LOT':
      return '在架批次合计';
    case 'POINTS_IDENTITY':
      return 'available+used+expired';
    case 'REVENUE_SPLIT_SUM':
      return '平台+商户';
    case 'SLOT_CAPACITY':
    case 'SLOT_PHYSICAL':
      return '在架批次合计';
    default:
      return '实际值';
  }
}

function statusLabel(s: string) {
  if (s === 'FAIL') return '未通过';
  if (s === 'PASS') return '通过';
  if (/^[A-Z][A-Z0-9_]*$/.test(String(s || ''))) return '未知';
  return s || '暂无';
}

function typeTag(t: string) {
  if (isWalletCheckType(t)) return 'danger';
  switch (t) {
    case 'ORDER_AMOUNT':
      return 'warning';
    case 'PAYMENT_AMOUNT':
      return 'danger';
    case 'INVENTORY_MISMATCH':
    case 'INVENTORY_ORPHAN_LOT':
      return 'info';
    case 'WALLET_BALANCE':
    case 'REFUND_AMOUNT':
    case 'REVENUE_SPLIT_SUM':
    case 'REVENUE_SPLIT_MISSING':
    case 'WAREHOUSE_NEGATIVE':
    case 'CROSS_LINK':
      return 'danger';
    case 'ORDER_LINE_SUM':
    case 'COUPON_USED_LINK':
    case 'SLOT_SKU_MISMATCH':
    case 'SLOT_CAPACITY':
    case 'COUPON_OVER_QUOTA':
      return 'warning';
    default:
      return '';
  }
}

function isFixable(t: string) {
  return (
    t === 'ORDER_AMOUNT' ||
    t === 'INVENTORY_MISMATCH' ||
    t === 'INVENTORY_ORPHAN_LOT' ||
    t === 'ORDER_LINE_SUM' ||
    t === 'COUPON_USED_LINK' ||
    t === 'PAYMENT_AMOUNT' ||
    t === 'MEMBER_TOTAL_SPENT'
  );
}

function keyLink(row: Row): 'order' | 'device' | 'member' | 'coupon' | null {
  if (!row.checkKey) return null;
  if (
    row.checkType === 'ORDER_AMOUNT' ||
    row.checkType === 'PAYMENT_AMOUNT' ||
    row.checkType === 'COUPON_USED_LINK' ||
    row.checkType === 'REVENUE_SPLIT_MISSING'
  ) {
    return 'order';
  }
  if (row.checkType === 'CROSS_LINK') {
    return row.checkKey.startsWith('DSP|') ? null : 'order';
  }
  if (row.checkType === 'REFUND_AMOUNT') {
    return row.checkKey?.startsWith('RCH|') ? null : 'order';
  }
  if (row.checkType === 'REVENUE_SPLIT_SUM' && row.checkKey.includes('|')) {
    return 'order';
  }
  if (row.checkType === 'ORDER_LINE_SUM' && row.checkKey.includes('|')) {
    return 'order';
  }
  if (
    (row.checkType === 'INVENTORY_MISMATCH' ||
      row.checkType === 'INVENTORY_ORPHAN_LOT' ||
      row.checkType === 'SLOT_SKU_MISMATCH' ||
      row.checkType === 'SLOT_CAPACITY' ||
      row.checkType === 'SLOT_PHYSICAL') &&
    row.checkKey.includes('|')
  ) {
    return 'device';
  }
  if (row.checkType === 'POINTS_BALANCE' || row.checkType === 'POINTS_IDENTITY') return 'member';
  if (row.checkType === 'COUPON_ISSUED' || row.checkType === 'COUPON_OVER_QUOTA') return 'coupon';
  return null;
}

function openKey(row: Row) {
  const kind = keyLink(row);
  if (kind === 'order') {
    const orderId =
      row.checkType === 'ORDER_LINE_SUM' || row.checkType === 'REVENUE_SPLIT_SUM'
        ? row.checkKey.split('|', 2)[0]
        : row.checkType === 'CROSS_LINK'
          ? row.checkKey.split('|', 2)[1] || row.checkKey
          : row.checkKey;
    router.push({ path: '/orders', query: { orderId } }).catch(() => {});
    return;
  }
  if (kind === 'device') {
    const deviceId = row.checkKey.split('|', 2)[0];
    if (deviceId) {
      router
        .push({
          path: `/devices/${encodeURIComponent(deviceId)}`,
          query: { id: deviceId }
        })
        .catch(() => {});
    }
    return;
  }
  if (kind === 'member') {
    router.push({ path: '/member-levels', query: { memberId: row.checkKey } }).catch(() => {});
    return;
  }
  if (kind === 'coupon') {
    router.push({ path: '/coupons', query: { defId: row.checkKey } }).catch(() => {});
  }
}

function rowActions(row: Row): CrudRowAction[] {
  // 权限沿用原 canFix（fix || order:refund），与权限码逻辑保持不变
  if (!canFix.value) return [];
  if (!isFixable(row.checkType)) {
    return [
      {
        key: 'manual',
        label: '需人工：该类仅巡检记录，需人工核对处理',
        icon: User,
        type: 'info',
        disabled: true
      }
    ];
  }
  return [
    {
      key: 'fix',
      label: '修复',
      icon: MagicStick,
      type: 'primary',
      disabled: fixingId.value === row.id
    }
  ];
}

function onAction({ key, row }: { key: string; row: Row }) {
  if (key === 'fix') void fixRow(row);
}

async function runCheck() {
  running.value = true;
  try {
    const res = await api.request<RunResult>(AdminEndpoints.consistencyRun, 'POST');
    // 巡检结果直接落表（沿用原逻辑：不回源再查 failures），手动同步表格状态机
    const failures = res?.failures || [];
    const view = paginate(failures, 0, crud.size);
    crud.items = view.items;
    crud.total = view.total;
    crud.page = 1;
    lastRunAt.value = formatDateTime(new Date().toISOString());
    const n = res?.failCount ?? failures.length;
    if (n === 0) ElMessage.success('巡检完成：全部通过');
    else ElMessage.warning(`巡检完成：仍有 ${n} 条未通过`);
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '巡检失败');
  } finally {
    crud.hydrated = true;
    running.value = false;
  }
}

async function fixRow(row: Row) {
  try {
    await ElMessageBox.confirm(
      `确认修复 ${typeLabel(row.checkType)}「${row.checkKey}」？\n${fixPreview(row)}`,
      '显式修复',
      { type: 'warning', confirmButtonText: '修复', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  fixingId.value = row.id;
  try {
    const res = await api.request<FixResult>(AdminEndpoints.consistencyFix(row.id), 'POST');
    if (res?.fixed) {
      ElMessage.success(res.message || '已修复');
      await crud.load();
    } else {
      ElMessage.warning(res?.message || '未能自动修复（可能需人工补明细）');
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '修复失败');
  } finally {
    fixingId.value = null;
  }
}

// 首查由 useCrudTable（autoLoad 默认 true）在挂载时执行；keep-alive 激活沿用原 onActivated 重查
onActivated(() => {
  void crud.load();
});
</script>

<style scoped>
.mono {
  font-family: var(--app-font-mono);
  font-size: var(--admin-font-size-sm);
}
.key-link {
  padding: 0;
  height: auto;
  vertical-align: baseline;
}
.is-mismatch {
  color: var(--el-color-danger);
  font-weight: 600;
}
.err-msg {
  display: inline-block;
  max-width: 100%;
  color: var(--el-text-color-regular);
  font-size: var(--admin-font-size-sm);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  vertical-align: bottom;
}
.muted {
  color: var(--el-text-color-placeholder);
}
.kpi-tags {
  display: flex;
  gap: var(--space-2);
  flex-wrap: wrap;
  margin: var(--space-3) 0 var(--space-4);
}
.t1-alert {
  margin-bottom: var(--space-1);
}
</style>
