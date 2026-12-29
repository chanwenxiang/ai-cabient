<script setup lang="ts">
// V311 配套：**待索赔台账**（仓储补货域缺口 #4 方案 C）。
//
//   🔴 这个页面**不是**「冲减供应商应付」的入口 —— 它只回答「谁该赔、赔多少」。
//   为什么不自动冲减：盘亏 ≠ 供应商赔（过期报损 / 搬运破损 / 用户拿走，责任方各不相同），
//   且同 SKU 可能来自多个供应商 ⇒ 一个批次横跨多张采购单，无法确定冲减谁。
//   ⇒ 先把归因与金额记清楚，**等追偿实际发生再走支付流程**。
import { computed, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { useAuthStore } from '@/stores/auth';
import CrudTable, { type CrudCsvOptions } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { yuanText, centsToYuanDigits, bpsText } from '@/utils/display';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import { maskFreeTextDisplay } from '@/utils/phone-mask';

interface ClaimRow {
  writeOffId: number;
  deviceId?: string | null;
  warehouseId?: string | null;
  skuId: string;
  batchNo?: string | null;
  quantity: number;
  reason?: string | null;
  reasonCategory?: string | null;
  responsibleParty?: string | null;
  claimNo?: string | null;
  claimAmountCents?: number | null;
  costCents?: number | null;
  createdAt?: string;
}

interface SummaryRow {
  responsible_party: string;
  claim_cents: number;
  claim_count: number;
}

const auth = useAuthStore();
/**
 * D28-B9：本页两个 GET（`/inventory/write-off/claims` 与 `.../claims/summary`）后端都要
 * `ops:replenishment:edit`（`OpsReplenishmentController:230/245`）——此前按 `:list` 判，
 * 有「查看」没「编辑」的人照样看到表格，但每个请求都 403（页面像坏了）。按后端码配对。
 */
const canView = computed(() => auth.hasPerm('ops:replenishment:edit'));

interface LossRateRow {
  month?: string;
  deviceId?: string | null;
  deviceName?: string | null;
  operatorId?: number | null;
  writeOffQty: number;
  writeOffCostCents: number;
  missingCostCount: number;
  outboundCostCents: number;
  outboundLineCount?: number;
  costedLineCount?: number;
  lossRateBps?: number | null;
  outboundBasis: string;
}

const route = useRoute();
const router = useRouter();
/** 月结单 CLAIM 行跳转定位：?writeOffId= 只看该笔（仍走台账口径）。 */
const locateWriteOffId = computed(() => {
  const raw = route.query.writeOffId;
  const v = Array.isArray(raw) ? raw[0] : raw;
  return v && /^\d+$/.test(v) ? v : '';
});
const dateRange = ref<[string, string] | null>(null);
const lossMonth = ref<string>('');
const lossGroupBy = ref<string>('DEVICE');
const lossRows = ref<LossRateRow[]>([]);
const lossLoading = ref(false);
const partyFilter = ref<string>('');
/** 关键词：报损单号 / 商品编号 / 批次 / 理赔单号 / 设备 / 仓库（后端 keyword，与责任方/日期取交集）。 */
const keyword = ref<string>(typeof route.query.keyword === 'string' ? route.query.keyword : '');
const summary = ref<SummaryRow[]>([]);
const summaryLoading = ref(false);
const summaryLoaded = ref(false);
const summaryFailed = ref(false);
const lossLoaded = ref(false);
const lossFailed = ref(false);
const lossQueryLabel = ref('');
let lossSeq = 0;

const PARTY_LABELS: Record<string, string> = {
  SUPPLIER: '供应商',
  LOGISTICS: '物流',
  MERCHANT: '商户',
  NONE: '无责任方（自然损耗）',
  UNDETERMINED: '待判定'
};

/** 与后端 `WriteOffReasonCategory` 同语义（枚举定义在 common-core）。 */
const CATEGORY_LABELS: Record<string, string> = {
  EXPIRED: '过期/临期',
  DAMAGED: '外力损坏',
  LOST: '运输丢失',
  SHRINKAGE: '盘亏（待查）',
  SAMPLING: '样品/试吃',
  OTHER: '其他'
};

const crud = useCrudTable<ClaimRow>({
  rowKey: (r) => r.writeOffId,
  autoLoad: false,
  fetchPage: async (params) => {
    const q = new URLSearchParams({
      page: String(params.page), // 0 起（useCrudTable 已换算）
      size: String(params.size)
    });
    if (partyFilter.value) q.set('party', partyFilter.value);
    if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
    if (locateWriteOffId.value) q.set('writeOffId', locateWriteOffId.value);
    if (dateRange.value?.[0]) q.set('from', dateRange.value[0]);
    if (dateRange.value?.[1]) q.set('to', dateRange.value[1]);
    const data = await api.request<{ items: ClaimRow[]; total: number }>(
      AdminEndpoints.inventoryWriteOffClaims(q)
    );
    return { items: data.items || [], total: Number(data.total) || 0 };
  }
});

if (canView.value) void crud.load();

// 待索赔台账导出：列序对齐界面；金额列为空时留空（不写 0.00，避免把未定金额写成零索赔）。
const csvOptions: CrudCsvOptions = {
  filePrefix: '待索赔台账',
  exportPerm: 'ops:replenishment:export',
  headers: [
    'ID',
    '商品',
    '位置',
    '批次',
    '数量',
    '原因分类',
    '报损原因',
    '责任方',
    '理赔单号',
    '索赔额（元）',
    '账面损失（元）',
    '报损时间'
  ],
  toRows: (rows) =>
    rows.map((r) => [
      r.writeOffId,
      r.skuId,
      locationLabel(r),
      r.batchNo || '',
      r.quantity,
      categoryLabel(r.reasonCategory),
      r.reason ? maskFreeTextDisplay(r.reason) : '',
      partyLabel(r.responsibleParty),
      r.claimNo || '',
      r.claimAmountCents == null ? '' : centsToYuanDigits(r.claimAmountCents),
      r.costCents == null ? '' : centsToYuanDigits(r.costCents),
      formatDateTime(r.createdAt)
    ])
};

/** U-F7：汇总与台账同口径——选了责任方时只显该方汇总，不再全量汇总对筛选台账 */
const displayedSummary = computed(() =>
  partyFilter.value
    ? summary.value.filter((r) => r.responsible_party === partyFilter.value)
    : summary.value
);

/**
 * 拉「按责任方汇总」（谁该赔多少钱）。
 *
 * 🔴 失败时**只提示、不清空** `summary`：清空会让「接口挂了」看起来像
 * 「没人欠钱了」——这两者的处置完全不同（前者要查，后者可以放一放）。
 */
let summarySeq = 0;
async function loadSummary() {
  const seq = ++summarySeq;
  summaryLoading.value = true;
  try {
    const q = new URLSearchParams();
    if (dateRange.value?.[0]) q.set('from', dateRange.value[0]);
    if (dateRange.value?.[1]) q.set('to', dateRange.value[1]);
    const data = await api.request<SummaryRow[]>(AdminEndpoints.inventoryWriteOffClaimsSummary(q));
    if (seq !== summarySeq) return;
    summary.value = data;
    summaryLoaded.value = true;
    summaryFailed.value = false;
  } catch (e) {
    if (seq !== summarySeq) return;
    summaryFailed.value = true;
    ElMessage.error(e instanceof Error ? e.message : '加载汇总失败');
  } finally {
    if (seq === summarySeq) summaryLoading.value = false;
  }
}
if (canView.value) void loadSummary();

async function loadLossRate() {
  const seq = ++lossSeq;
  const reqMonth = lossMonth.value;
  const reqGroupBy = lossGroupBy.value;
  lossLoading.value = true;
  try {
    const q = new URLSearchParams({ groupBy: reqGroupBy });
    if (reqMonth) q.set('month', reqMonth);
    const rows = await api.request<LossRateRow[]>(AdminEndpoints.inventoryLossRate(q));
    if (seq !== lossSeq) return;
    lossRows.value = rows;
    lossLoaded.value = true;
    lossFailed.value = false;
    lossQueryLabel.value = `${rows[0]?.month || reqMonth || '当月'} · ${reqGroupBy === 'OPERATOR' ? '按报损操作人' : '按柜机'}`;
  } catch (e) {
    if (seq !== lossSeq) return;
    lossFailed.value = true;
    ElMessage.error(e instanceof Error ? e.message : '加载货损率失败');
  } finally {
    if (seq === lossSeq) lossLoading.value = false;
  }
}
if (canView.value) void loadLossRate();

function lossRateText(row: LossRateRow) {
  return row.lossRateBps == null ? '—（无出库成本）' : bpsText(row.lossRateBps);
}

function onPartyFilter() {
  // U-F7：筛选变更走 search()（重置页码 + 清勾选），此前 load() 停在旧页码可能看空页
  void crud.search();
  void loadSummary();
}

function onDateFilter() {
  void crud.search();
  void loadSummary();
}

function onKeywordSearch() {
  void crud.search();
}

function onKeywordClear() {
  keyword.value = '';
  void crud.search();
}

function clearLocate() {
  void router.replace({ name: 'warehouse-claims', query: {} }).then(() => crud.search());
}

function partyLabel(p?: string | null) {
  if (!p) return '—';
  // 月结 CLAIM 的责任方是自由文本（如具体搬运工/供应商简称），不是枚举：
  // 原回退「未知责任方」把「谁该赔」直接抹掉，汇总/导出同病。原文脱敏后显示。
  return PARTY_LABELS[p] || maskFreeTextDisplay(p);
}
function categoryLabel(c?: string | null) {
  if (!c) return '未分类';
  return CATEGORY_LABELS[c] || '未知分类';
}

/** 位置：设备侧 or 仓库侧（V313 起两者皆可报损）。 */
function locationLabel(r: ClaimRow) {
  return r.warehouseId ? `仓库 ${r.warehouseId}` : `柜机 ${r.deviceId || '—'}`;
}
</script>

<template>
  <!-- 🔴 标准页壳 page-card：全站 50+ 页的统一外层（标题/说明/表格规范样式全挂在它下面）。
       本页此前用裸 div.claim-ledger（无任何样式定义）⇒ 内容直接铺在灰底上、
       `.page-card .el-table` 一整套表格规范样式也接不上（外观「少一层样式」）。 -->
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >待索赔台账<HelpTip
                content="只列「责任方已认定 且 索赔额 &gt; 0」的记录；追偿实际发生再走支付流程。"
                aria-label="待索赔台账说明"
            /></span>
            <span class="hint">不自动冲减供应商应付</span>
          </div>
        </div>
      </div>
    </template>

    <el-card v-if="canView" shadow="never" style="margin-bottom: 12px">
      <template #header>
        <div class="card-header">
          <span
            >按责任方汇总（谁该赔多少钱）{{
              partyFilter ? ` · 已按「${partyLabel(partyFilter)}」筛选` : ''
            }}</span
          >
          <el-button
            v-if="canView"
            :loading="summaryLoading"
            data-testid="claim-summary-refresh"
            @click="loadSummary"
            >刷新</el-button
          >
        </div>
      </template>
      <!-- 🔴 本汇总表**刻意不用 CrudTable**：它是只读聚合（按责任方，来自独立聚合接口、无分页），
           而 CrudTable 是「服务端分页表格」的收敛形态 —— 套过来会引入假的分页/排序，是错误抽象。
           责任方枚举仅 5 种（见 PARTY_LABELS），用项目既有的 el-descriptions 只读范式更贴切。
           （直接写原生表格标签会触犯 check-admin-table-gate「裸表只减不增」，故此处不用表格形态。）-->
      <div v-if="summaryFailed && summaryLoaded" class="hint" style="margin-bottom: 8px">
        最近一次汇总刷新失败，下方为旧数据。
      </div>
      <el-descriptions
        v-loading="summaryLoading"
        :column="1"
        border
        data-testid="claim-summary-table"
      >
        <el-descriptions-item
          v-for="row in displayedSummary"
          :key="row.responsible_party"
          :label="partyLabel(row.responsible_party)"
        >
          {{ row.claim_count }} 笔 ·
          <b>{{ yuanText(row.claim_cents) }}</b>
        </el-descriptions-item>
        <el-descriptions-item v-if="!displayedSummary.length" label="待索赔">
          <span class="muted">{{
            summaryLoaded && !summaryFailed
              ? '暂无待索赔记录'
              : '汇总未加载（加载失败或无数据未知）'
          }}</span>
        </el-descriptions-item>
      </el-descriptions>
    </el-card>

    <el-card v-if="canView" shadow="never" style="margin-bottom: 12px">
      <template #header>
        <div class="card-header">
          <span>货损率报表（只读基线：报损成本 / 销售出库成本）</span>
          <span>
            <el-date-picker
              v-model="lossMonth"
              type="month"
              value-format="YYYY-MM"
              placeholder="当月"
              style="width: 130px; margin-right: var(--space-2)"
              data-testid="loss-rate-month"
            />
            <el-select
              v-model="lossGroupBy"
              style="width: 150px; margin-right: var(--space-2)"
              data-testid="loss-rate-group"
            >
              <el-option label="按柜机" value="DEVICE" />
              <el-option label="按报损操作人" value="OPERATOR" />
            </el-select>
            <el-button :loading="lossLoading" data-testid="loss-rate-refresh" @click="loadLossRate">
              查询
            </el-button>
          </span>
        </div>
      </template>
      <div class="hint" style="margin-bottom: 8px">
        按人维度分母为当月全柜出库成本（贡献率，非个人考核率）；报损成本为空的记录单独计数，不按 0
        吞掉。{{
          lossQueryLabel ? `当前表格为已查口径：${lossQueryLabel}，改月份/维度后需点查询。` : ''
        }}{{ lossFailed ? '最近一次查询失败，表格可能为旧数据。' : '' }}
      </div>
      <el-table
        :data="lossRows"
        v-loading="lossLoading"
        data-testid="loss-rate-table"
        :empty-text="lossLoaded && !lossFailed ? '该口径暂无货损数据' : '货损率未加载'"
      >
        <el-table-column
          label="柜机 / 操作人"
          min-width="180"
          class-name="col-text"
          label-class-name="col-text"
        >
          <template #default="{ row }">
            {{
              row.deviceId
                ? row.deviceName || row.deviceId
                : '操作人 ' + (row.operatorId ?? '未归属')
            }}
          </template>
        </el-table-column>
        <el-table-column prop="writeOffQty" label="报损件数" width="100" align="right" />
        <el-table-column label="报损成本" width="130" align="right" class-name="col-money">
          <template #default="{ row }">{{ yuanText(row.writeOffCostCents) }}</template>
        </el-table-column>
        <el-table-column
          prop="missingCostCount"
          label="成本缺失笔数"
          width="120"
          align="right"
          class-name="col-money"
        />
        <el-table-column label="出库成本" width="170" align="right" class-name="col-money">
          <template #default="{ row }">
            {{ yuanText(row.outboundCostCents) }}
            <span
              v-if="(row.outboundLineCount ?? 0) > (row.costedLineCount ?? 0)"
              class="hint"
              :title="`出库行 ${row.outboundLineCount}，有成本 ${row.costedLineCount}，货损率分母不完整`"
            >
              （成本缺 {{ (row.outboundLineCount ?? 0) - (row.costedLineCount ?? 0) }} 行）
            </span>
          </template>
        </el-table-column>
        <el-table-column label="货损率" width="150" align="right">
          <template #default="{ row }"
            ><b>{{ lossRateText(row) }}</b></template
          >
        </el-table-column>
      </el-table>
    </el-card>

    <el-form
      v-if="canView"
      :inline="true"
      :model="{}"
      class="filter-bar filter-bar--responsive"
      @submit.prevent
    >
      <el-form-item label="责任方" class="filter-item-grow">
        <el-select
          v-model="partyFilter"
          clearable
          placeholder="全部"
          data-testid="claim-party-filter"
          @change="onPartyFilter"
        >
          <!-- NONE/UNDETERMINED 不是可追偿主张，后端台账口径已排除，筛选里不再给假选项 -->
          <el-option label="供应商" value="SUPPLIER" />
          <el-option label="物流" value="LOGISTICS" />
          <el-option label="商户" value="MERCHANT" />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          placeholder="单号 / 商品编号 / 批次 / 理赔单号 / 设备"
          clearable
          data-testid="claim-keyword-filter"
          @keyup.enter="onKeywordSearch"
          @clear="onKeywordClear"
        />
      </el-form-item>
      <el-form-item label="报损日期">
        <el-date-picker
          v-model="dateRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          start-placeholder="开始日期"
          end-placeholder="结束日期"
          clearable
          data-testid="claim-date-range"
          @change="onDateFilter"
        />
      </el-form-item>
      <el-form-item v-if="locateWriteOffId">
        <el-tag type="warning">定位索赔 #{{ locateWriteOffId }}</el-tag>
        <el-button link type="primary" data-testid="claim-clear-locate" @click="clearLocate">
          查看全部
        </el-button>
      </el-form-item>
    </el-form>

    <!--🔴 本页**只读** —— 归因与索赔金额的修改走「报损」入口。
         改索赔额 = 改一笔「要向人追的钱」，属资金相关动作必须留痕（走���端审计），
         表格内联编辑做不到。 -->
    <CrudTable
      v-if="canView"
      :table="crud"
      row-key="writeOffId"
      selectable
      :csv="csvOptions"
      :empty-text="
        keyword.trim()
          ? `没有匹配「${keyword.trim()}」的待索赔记录`
          : '暂无待索赔记录（责任方未认定 或 索赔额为 0 的记录不列入）'
      "
      data-testid="claim-ledger-table"
    >
      <!--🔴 中心对齐必须配 `class-name`（门禁 check:admin-table-align 的「裸 center」规则）：
           居中是**全表约定**而非逐列随手写，class-name 才是它与全局样式表的接点。
           ID 列是文本类⇒ `col-text`。 -->
      <el-table-column
        prop="writeOffId"
        label="ID"
        width="90"
        align="center"
        class-name="col-text"
        label-class-name="col-text"
      />
      <el-table-column label="商品 / 位置" min-width="180">
        <template #default="{ row }">
          <div>{{ row.skuId }}</div>
          <div class="hint">{{ locationLabel(row) }}</div>
        </template>
      </el-table-column>
      <el-table-column prop="batchNo" label="批次" min-width="120">
        <template #default="{ row }">{{ row.batchNo || '无批次' }}</template>
      </el-table-column>
      <el-table-column prop="quantity" label="数量" width="80" align="right" />
      <el-table-column label="原因分类 / 报损原因" min-width="170">
        <template #default="{ row }">
          <el-tag size="small" :type="row.reasonCategory ? 'warning' : 'info'">
            {{ categoryLabel(row.reasonCategory) }}
          </el-tag>
          <!-- reason 原文后端一直下发，此前只显分类，追偿时看不到具体事由 -->
          <div v-if="row.reason" class="hint" :title="maskFreeTextDisplay(row.reason)">
            {{ maskFreeTextDisplay(row.reason) }}
          </div>
          <div v-else class="hint">未填报损原因</div>
        </template>
      </el-table-column>
      <el-table-column label="责任方" width="160">
        <template #default="{ row }">{{ partyLabel(row.responsibleParty) }}</template>
      </el-table-column>
      <el-table-column label="理赔单号" min-width="140">
        <template #default="{ row }">{{ row.claimNo || '未建理赔单' }}</template>
      </el-table-column>
      <el-table-column label="索赔额" width="130" align="right">
        <template #default="{ row }">
          <b>{{ yuanText(row.claimAmountCents) }}</b>
          <el-tooltip
            v-if="row.costCents != null"
            :content="`账面损失 ${yuanText(row.costCents)}（与索赔额不同：协商折价时会不等）`"
            placement="top"
          >
            <span class="hint">?</span>
          </el-tooltip>
        </template>
      </el-table-column>
      <el-table-column label="账面损失" width="120" align="right">
        <template #default="{ row }">{{ yuanText(row.costCents) }}</template>
      </el-table-column>
      <el-table-column label="报损时间" min-width="160">
        <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
      </el-table-column>
    </CrudTable>
    <el-empty v-else description="无「仓储补货编辑」权限" />
  </el-card>
</template>

<style scoped>
.card-header {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
.hint {
  margin-left: var(--space-1);
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.muted {
  color: var(--el-text-color-secondary);
}
</style>
