<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >补货员效率<HelpTip
                content="任务量 / 完成率 / 平均耗时 / 日均任务，用于排班与考核。"
                aria-label="补货员效率说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-radio-group v-if="activeTab === 'staff'" v-model="days" @change="search">
            <el-radio-button :value="1">今天</el-radio-button>
            <el-radio-button :value="7">近 7 天</el-radio-button>
            <el-radio-button :value="30">近 30 天</el-radio-button>
          </el-radio-group>
        </div>
      </div>
    </template>

    <!-- 🔴 必须带 class="status-tabs"：pane 是空的、真正内容（筛选栏 + 表格）是下面的兄弟节点。
         缺这个 class 会被 main.css 当成「内容包裹型 tabs」，给空的 .el-tabs__content 套上
         min-height:480px —— 于是 tab 头和筛选栏之间凭空多出一条大块白（本页实测）。 -->
    <el-tabs v-model="activeTab" class="status-tabs">
      <el-tab-pane label="补货员效率" name="staff" />
      <el-tab-pane label="理货记录" name="tally" />
      <el-tab-pane label="采购对比" name="purchase" />
    </el-tabs>

    <!-- 服务端整表导出（与下方各 tab 的页内 CSV 不同：按系统实际字段出全量明细/汇总，不受分页与勾选影响） -->
    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent>
      <el-form-item label="导出区间">
        <el-date-picker
          v-model="exportRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          start-placeholder="开始日期"
          end-placeholder="结束日期"
          clearable
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <!-- 后端双码 AND：ops:replenishment:export + ops:replenishment:list
             （OpsReportExportController），.all 须双码齐全；只挂导出码时
             无 list 码者能看到按钮、点击必 403 -->
        <el-button
          v-hasPermi.all="['ops:replenishment:export', 'ops:replenishment:list']"
          :loading="exportingReplenishment"
          :disabled="exportingSales"
          @click="exportReplenishmentDetail"
          >导出补货记录明细</el-button
        >
        <!-- 销售汇总后端双码 AND 为 ops:report:export + ops:sales-report:list，
             本页页码是 ops:replenishment:list、兜不住 sales-report:list，
             必须 .all 双码齐全才显示，不能沿用补货的 ops:replenishment:export -->
        <el-button
          v-hasPermi.all="['ops:report:export', 'ops:sales-report:list']"
          :loading="exportingSales"
          :disabled="exportingReplenishment"
          @click="exportSalesSummary"
          >导出销售汇总</el-button
        >
      </el-form-item>
    </el-form>

    <template v-if="activeTab === 'staff'">
      <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
        <el-form-item label="关键词" class="filter-item-grow">
          <el-input
            v-model="keyword"
            clearable
            placeholder="姓名 / 工号 / 手机（脱敏值）"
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
        pref-key="staff"
        row-key="userId"
        selectable
        :csv="csvOptions"
        :empty-text="keyword.trim() ? `没有匹配「${keyword.trim()}」的补货员` : '暂无补货任务数据'"
      >
        <el-table-column prop="userId" label="工号" width="110" class-name="col-text" />
        <el-table-column
          label="姓名"
          min-width="110"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">{{ row.name || '暂无' }}</template>
        </el-table-column>
        <el-table-column
          label="手机"
          min-width="130"
          class-name="col-text"
          label-class-name="col-text"
        >
          <template #default="{ row }">{{ maskPhone(row.phone) || '暂无' }}</template>
        </el-table-column>
        <el-table-column
          prop="totalTasks"
          label="任务数"
          width="90"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        />
        <el-table-column
          prop="completedTasks"
          :label="displayLabel('order_status', 'COMPLETED')"
          width="90"
          class-name="col-text"
          label-class-name="col-text"
        />
        <el-table-column
          label="完成率"
          width="90"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">{{ pct(row.completionRate) }}</template>
        </el-table-column>
        <el-table-column
          label="平均耗时(分)"
          width="120"
          class-name="col-text"
          label-class-name="col-text"
        >
          <template #default="{ row }">{{ formatAvgDuration(row.avgDurationMinutes) }}</template>
        </el-table-column>
        <el-table-column
          prop="openTasks"
          label="待办"
          width="80"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">
            <span :class="{ 'cell-warn': row.openTasks > 0 }">{{ row.openTasks }}</span>
          </template>
        </el-table-column>
        <el-table-column
          prop="avgDailyTasks"
          label="日均任务"
          width="100"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        />
      </CrudTable>
    </template>

    <template v-else-if="activeTab === 'tally'">
      <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="searchTally">
        <el-form-item label="设备" class="filter-item-grow">
          <el-input
            v-model="tallyDeviceId"
            clearable
            placeholder="设备号"
            @keyup.enter="searchTally"
            @clear="searchTally"
          />
        </el-form-item>
        <el-form-item label="操作员工号" class="filter-item-sm">
          <el-input
            v-model="tallyOperator"
            clearable
            placeholder="数字工号，留空=全部"
            @keyup.enter="searchTally"
            @clear="searchTally"
          />
        </el-form-item>
        <el-form-item label="关键词" class="filter-item-grow">
          <el-input
            v-model="tallyKeyword"
            clearable
            placeholder="操作员 / 商品 / 任务号"
            data-testid="tally-keyword-filter"
            @keyup.enter="searchTally"
            @clear="searchTally"
          />
        </el-form-item>
        <el-form-item label="动作" class="filter-item-sm">
          <el-select
            v-model="tallyLineType"
            clearable
            placeholder="全部"
            @change="searchTally"
            @clear="searchTally"
          >
            <el-option label="上架" value="RESTOCK" />
            <el-option label="下架" value="PULL_OFF" />
          </el-select>
        </el-form-item>
        <el-form-item label="时间窗">
          <el-radio-group v-model="tallyDays" @change="searchTally">
            <el-radio-button :value="1">今天</el-radio-button>
            <el-radio-button :value="7">近 7 天</el-radio-button>
            <el-radio-button :value="30">近 30 天</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item class="filter-item-actions">
          <el-button type="primary" @click="searchTally">查询</el-button>
          <el-button @click="resetTally">重置</el-button>
        </el-form-item>
      </el-form>

      <CrudTable
        :table="tallyCrud"
        pref-key="tally"
        row-key="lineId"
        selectable
        :csv="tallyCsvOptions"
        :empty-text="
          tallyKeyword.trim()
            ? `没有匹配「${tallyKeyword.trim()}」的理货记录`
            : '时间窗内无理货记录'
        "
      >
        <el-table-column label="时间" width="168" align="center" class-name="col-status">
          <template #default="{ row }">
            <span class="cell-datetime">{{ formatTallyTime(row.completedAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column prop="deviceId" label="设备" min-width="130" class-name="col-text" />
        <el-table-column label="操作员" min-width="150" class-name="col-text">
          <template #default="{ row }">{{ operatorLabel(row) }}</template>
        </el-table-column>
        <el-table-column label="动作" width="100" align="center" class-name="col-status">
          <template #default="{ row }">
            <el-tag
              size="small"
              :type="row.lineType === 'RESTOCK' ? 'success' : 'warning'"
              effect="plain"
            >
              {{ row.lineType === 'RESTOCK' ? '上架' : '下架' }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="商品" min-width="150" class-name="col-text">
          <template #default="{ row }">{{ row.skuName || row.skuId }}</template>
        </el-table-column>
        <el-table-column label="数量" width="80" align="center" class-name="col-status">
          <template #default="{ row }">
            <span :class="{ 'qty-pull-off': row.lineType !== 'RESTOCK' }">{{
              signedQuantity(row)
            }}</span>
          </template>
        </el-table-column>
        <!-- 🔴 无「货道」列：开门柜（将邑 BOUND）没有货道概念，补货行 slot_id 恒为 null，
             这一列对绝大多数柜机只会显示空白，还会误导运营以为按货道核对过。 -->
        <el-table-column label="已应用" width="90" align="center" class-name="col-status">
          <template #default="{ row }">
            <span :class="{ 'cell-warn': !row.applied }">{{ row.applied ? '是' : '否' }}</span>
          </template>
        </el-table-column>
        <el-table-column label="任务" width="90" align="center" class-name="col-text">
          <template #default="{ row }"
            ><span class="cell-id">#{{ row.taskId }}</span></template
          >
        </el-table-column>
      </CrudTable>
    </template>

    <template v-else>
      <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="searchCompare">
        <el-form-item label="关键词" class="filter-item-grow">
          <el-input
            v-model="compareKeyword"
            clearable
            placeholder="补货员 / 工号 / SKU"
            data-testid="compare-keyword-filter"
            @keyup.enter="searchCompare"
            @clear="searchCompare"
          />
        </el-form-item>
        <el-form-item label="时间窗">
          <el-radio-group v-model="compareDays" @change="searchCompare">
            <el-radio-button :value="1">今天</el-radio-button>
            <el-radio-button :value="7">近 7 天</el-radio-button>
            <el-radio-button :value="30">近 30 天</el-radio-button>
          </el-radio-group>
        </el-form-item>
        <el-form-item class="filter-item-actions">
          <el-button type="primary" @click="searchCompare">查询</el-button>
          <el-button @click="resetCompare">重置</el-button>
        </el-form-item>
      </el-form>

      <p class="compare-note">
        口径：采购收货为窗口内收货净支数（收货−退货），按收货仓主责人归属，仓无负责人落「未归属」；
        上架/下架为已完成且已应用的补货支数。差额 = 采购收货 − 上架 + 下架；
        负数多为消耗窗口前库存，不直接等同损耗。
      </p>

      <!-- row-key 由 useCrudTable 的 rowKey 函数提供（补货员×SKU 复合键，prop 只收字符串字段名） -->
      <CrudTable
        :table="compareCrud"
        pref-key="compare"
        selectable
        :csv="compareCsvOptions"
        :empty-text="
          compareKeyword.trim()
            ? `没有匹配「${compareKeyword.trim()}」的采购对比`
            : '时间窗内无采购或补货数据'
        "
      >
        <el-table-column label="补货员" min-width="120" class-name="col-text">
          <template #default="{ row }">{{ row.userName || '暂无' }}</template>
        </el-table-column>
        <el-table-column label="工号" width="110" class-name="col-text">
          <template #default="{ row }">{{ row.userId != null ? row.userId : '—' }}</template>
        </el-table-column>
        <el-table-column label="SKU" min-width="180" class-name="col-text">
          <template #default="{ row }">{{ skuLabel(row) }}</template>
        </el-table-column>
        <el-table-column
          prop="purchaseReceivedQty"
          label="采购收货"
          width="100"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        />
        <el-table-column
          prop="restockQty"
          label="补货上架"
          width="100"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        />
        <el-table-column
          prop="pullOffQty"
          label="下架"
          width="80"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        />
        <el-table-column label="差额" width="90" align="center" class-name="col-status">
          <template #default="{ row }">
            <span :class="{ 'cell-warn': row.differenceQty < 0 }">{{ row.differenceQty }}</span>
          </template>
        </el-table-column>
      </CrudTable>
    </template>
  </el-card>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';
import { ElMessage } from 'element-plus';
import { api, downloadAuthFile } from '@/api/client';
import { notifyExportResult } from '@/utils/export-result';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { displayLabel } from '@aicabinet/shared-dict';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import { csvFileName } from '@/utils/csv';

type StaffRow = {
  userId: number;
  name?: string;
  phone?: string;
  totalTasks: number;
  completedTasks: number;
  completionRate: number;
  avgDurationMinutes?: number | null;
  openTasks: number;
  avgDailyTasks: number;
};

const days = ref(30);
const keyword = ref('');
const activeTab = ref<'staff' | 'tally' | 'purchase'>('staff');

// ── 服务端导出：补货记录明细 / 销售汇总 ─────────────────────────
// 时间筛选独立于各 tab 的 days 时间窗：导出是整表口径，用明确起止日期避免「近 N 天」边界歧义。
// 路径与参数对齐后端实际：replenishment-records/export、sales-summary/export，query 为 fromDate/toDate。
function localDateStr(offsetDays: number) {
  const d = new Date();
  d.setDate(d.getDate() + offsetDays);
  const pad = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}`;
}

// 默认近 30 天（含今天，与销售报表 30d 预设口径一致）
const exportRange = ref<[string, string] | null>([localDateStr(-29), localDateStr(0)]);
const exportingReplenishment = ref(false);
const exportingSales = ref(false);

function exportQuery(): URLSearchParams | null {
  // 日期控件 value-format 已是 YYYY-MM-DD；再截断防御带时间部分的值触发后端校验失败
  const [fromDate, toDate] = (exportRange.value ?? []).map((v) => String(v).slice(0, 10));
  if (!fromDate || !toDate) {
    ElMessage.warning('请先选择导出时间区间');
    return null;
  }
  if (fromDate > toDate) {
    ElMessage.warning('开始日期不能晚于结束日期');
    return null;
  }
  return new URLSearchParams({ fromDate, toDate });
}

async function exportReplenishmentDetail() {
  const q = exportQuery();
  if (!q || exportingReplenishment.value) return;
  exportingReplenishment.value = true;
  try {
    notifyExportResult(
      await downloadAuthFile(
        AdminEndpoints.replenishmentRecordsExport(q),
        csvFileName('补货记录明细')
      ),
      '已导出补货记录明细'
    );
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '导出失败');
  } finally {
    exportingReplenishment.value = false;
  }
}

async function exportSalesSummary() {
  const q = exportQuery();
  if (!q || exportingSales.value) return;
  exportingSales.value = true;
  try {
    notifyExportResult(
      await downloadAuthFile(AdminEndpoints.salesSummaryExport(q), csvFileName('销售汇总')),
      '已导出销售汇总'
    );
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '导出失败');
  } finally {
    exportingSales.value = false;
  }
}

// ── C2 理货记录台账 ────────────────────────────────────────────
type TallyRow = {
  lineId: number;
  taskId: number;
  deviceId: string;
  operatorUserId?: number;
  operatorName?: string;
  lineType: string;
  skuId: string;
  skuName?: string;
  quantity: number;
  applied: boolean;
  completedAt?: string;
};
const tallyDays = ref(30);
const tallyDeviceId = ref('');
const tallyOperator = ref('');
const tallyLineType = ref('');
/** 理货关键词：操作员姓名 / 商品名或编号 / 设备 / 任务号（后端 keyword）。 */
const tallyKeyword = ref('');

const tallyCrud = useCrudTable<TallyRow>({
  // 行主键=后端 line_id（replenishment_task_line 主键）。
  // 🔴 此前用 taskId:skuId:slotId 拼：开门柜 slot_id 恒 null ⇒ 同任务同 SKU 的两行撞 key，
  //    Vue 复用节点后勾选/展开会错行。
  rowKey: (r) => r.lineId,
  autoLoad: false, // 首次切到台账 tab 时再拉（避免进页即多一次查询）
  fetchPage: (params) => {
    const q = new URLSearchParams({
      page: String(params.page),
      size: String(params.size),
      days: String(tallyDays.value)
    });
    if (tallyDeviceId.value.trim()) q.set('deviceId', tallyDeviceId.value.trim());
    if (tallyOperator.value.trim()) q.set('operatorUserId', tallyOperator.value.trim());
    if (tallyLineType.value) q.set('lineType', tallyLineType.value);
    if (tallyKeyword.value.trim()) q.set('keyword', tallyKeyword.value.trim());
    return api.request<{ items: TallyRow[]; total: number }>(
      AdminEndpoints.replenishmentTallyRecords(q),
      'GET'
    );
  }
});

function searchTally() {
  const operator = tallyOperator.value.trim();
  if (operator && !/^\d+$/.test(operator)) {
    ElMessage.warning('操作员工号须为数字');
    return;
  }
  void tallyCrud.search();
}

function resetTally() {
  tallyDeviceId.value = '';
  tallyOperator.value = '';
  tallyLineType.value = '';
  tallyKeyword.value = '';
  tallyDays.value = 30;
  searchTally();
}

/** 上架记正数、下架记负数：数量列直接相加即为该柜机的净补货数量。 */
function signedQuantity(row: TallyRow) {
  const qty = Math.abs(Number(row.quantity) || 0);
  return row.lineType === 'RESTOCK' ? qty : -qty;
}

function formatTallyTime(v?: string) {
  if (!v) return '未完成';
  // 🔴 completedAt 是后端 Instant(UTC)：直接 `replace('T',' ').slice(0,16)` 会把 UTC 当北京时间展示，慢 8 小时
  // （同 PlatformFundView 2026-10-14 巡检结论）。统一走 shared-uni 的分钟级格式化。
  return formatDateTimeMinute(v);
}

/** 操作员展示：姓名（工号userId）；无姓名只显工号，两者皆无显 empty（表格「暂无」/ CSV 空）。 */
function operatorLabel(row: TallyRow, empty = '暂无') {
  if (row.operatorName && row.operatorUserId != null)
    return `${row.operatorName}（工号${row.operatorUserId}）`;
  if (row.operatorName) return row.operatorName;
  if (row.operatorUserId != null) return `工号${row.operatorUserId}`;
  return empty;
}

// ── 采购对比 ───────────────────────────────────────────────────
type PurchaseCompareRow = {
  userId?: number | null;
  userName?: string;
  skuId: string;
  skuName?: string;
  purchaseReceivedQty: number;
  restockQty: number;
  pullOffQty: number;
  differenceQty: number;
};
const compareDays = ref(30);
/** 采购对比关键词：补货员姓名 / 工号 / SKU 名或编号（全量列表前端过滤后切片）。 */
const compareKeyword = ref('');

const compareCrud = useCrudTable<PurchaseCompareRow>({
  // 行主键=补货员×SKU；未归属桶 userId 为 null，用固定占位避免与真实工号撞 key
  rowKey: (r) => `${r.userId ?? 'unassigned'}:${r.skuId}`,
  autoLoad: false, // 首次切到对比 tab 时再拉
  fetchPage: async (params) => {
    const all = await api.request<PurchaseCompareRow[]>(
      AdminEndpoints.replenishmentPurchaseCompare(compareDays.value)
    );
    const kw = compareKeyword.value.trim().toLowerCase();
    const list = kw
      ? all.filter(
          (r) =>
            (r.userName || '').toLowerCase().includes(kw) ||
            String(r.userId ?? '').includes(kw) ||
            r.skuId.toLowerCase().includes(kw) ||
            (r.skuName || '').toLowerCase().includes(kw)
        )
      : all;
    const start = params.page * params.size;
    return { items: list.slice(start, start + params.size), total: list.length };
  }
});

function searchCompare() {
  void compareCrud.search();
}

function resetCompare() {
  compareDays.value = 30;
  compareKeyword.value = '';
  searchCompare();
}

function skuLabel(row: PurchaseCompareRow) {
  return row.skuName && row.skuName !== row.skuId ? `${row.skuName}（${row.skuId}）` : row.skuId;
}

// 首次切到台账/对比 tab 时拉取（避免进页即多一次查询）
watch(activeTab, (tab) => {
  if (tab === 'tally' && !tallyCrud.hydrated) void tallyCrud.load();
  if (tab === 'purchase' && !compareCrud.hydrated) void compareCrud.load();
});

/** 关键词为纯前端过滤（接口无该参数）：原 displayList 计算属性前移到取数处，切片前先过滤保证分页计数一致 */
function filterByKeyword(rows: StaffRow[]): StaffRow[] {
  const kw = keyword.value.trim().toLowerCase();
  if (!kw) return rows;
  // 只按脱敏展示值匹配：按完整手机号匹配是脱敏 oracle（逐位试探可还原号码），
  // 与 UserAnalysis 同口径。完整手机号搜不到，placeholder 已明示。
  return rows.filter(
    (row) =>
      (row.name || '').toLowerCase().includes(kw) ||
      String(row.userId).includes(kw) ||
      maskPhone(row.phone).toLowerCase().includes(kw)
  );
}

// 列表状态机统一交给 CrudTable：分页（接口无分页，前端切片）/ 多选 / 竞态 / 空态 全部内建
const crud = useCrudTable<StaffRow>({
  rowKey: (r) => r.userId,
  fetchPage: async (params) => {
    const list = filterByKeyword(
      await api.request<StaffRow[]>(AdminEndpoints.replenishmentReportStaff(days.value))
    );
    const start = params.page * params.size;
    return { items: list.slice(start, start + params.size), total: list.length };
  }
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '补货员效率',
  exportPerm: 'ops:replenishment:export',
  headers: [
    '工号',
    '姓名',
    '手机',
    '任务数',
    displayLabel('order_status', 'COMPLETED'),
    '完成率',
    '平均耗时(分)',
    '待办',
    '日均任务'
  ],
  toRows: (rows) =>
    rows.map((r) => [
      r.userId,
      r.name || '',
      maskPhone(r.phone),
      r.totalTasks,
      r.completedTasks,
      pct(r.completionRate),
      r.avgDurationMinutes == null ? '' : formatAvgDuration(r.avgDurationMinutes),
      r.openTasks,
      r.avgDailyTasks
    ])
};

/** 理货记录导出：列顺序与表头一致，数量沿用界面带符号口径（上架正 / 下架负） */
const tallyCsvOptions: CrudCsvOptions = {
  filePrefix: '理货记录',
  exportPerm: 'ops:replenishment:export',
  headers: ['时间', '设备', '操作员', '动作', '商品', '数量', '已应用', '任务'],
  toRows: (rows) =>
    rows.map((r) => [
      formatTallyTime(r.completedAt),
      r.deviceId,
      operatorLabel(r, ''),
      r.lineType === 'RESTOCK' ? '上架' : '下架',
      r.skuName || r.skuId,
      signedQuantity(r),
      r.applied ? '是' : '否',
      String(r.taskId)
    ])
};

/** 采购对比导出：列顺序与表头一致，未归属桶工号留空 */
const compareCsvOptions: CrudCsvOptions = {
  filePrefix: '采购对比',
  exportPerm: 'ops:replenishment:export',
  headers: ['补货员', '工号', 'SKU', '采购收货', '补货上架', '下架', '差额'],
  toRows: (rows) =>
    rows.map((r) => [
      r.userName || '',
      r.userId != null ? r.userId : '',
      skuLabel(r),
      r.purchaseReceivedQty,
      r.restockQty,
      r.pullOffQty,
      r.differenceQty
    ])
};

function search() {
  void crud.search();
}
function reset() {
  keyword.value = '';
  void crud.search();
}

/**
 * 手机号脱敏（与异常中心/后端 PhoneMask 同口径 138****1234，超管也不明文）。
 * 后端已脱敏下发，此处兜底防旧接口/缓存回明文；已脱敏值原样保留。
 */
function maskPhone(phone?: string | null) {
  const v = String(phone ?? '').trim();
  if (!v || v.includes('*')) return v;
  if (v.length < 7) return '***';
  return `${v.slice(0, 3)}****${v.slice(-4)}`;
}

/** 平均耗时：无样本显暂无；不足 1 分钟显 <1 不假报 0；其余保留一位小数去尾零。 */
function formatAvgDuration(minutes?: number | null) {
  if (minutes == null || !Number.isFinite(minutes)) return '暂无';
  if (minutes > 0 && minutes < 1) return '<1';
  return String(Math.round(minutes * 10) / 10);
}

function pct(v?: number) {
  if (v == null || !Number.isFinite(v)) return '暂无';
  return `${(v * 100).toFixed(1)}%`;
}
</script>

<style scoped>
.cell-warn {
  color: #b45309;
  font-weight: 700;
}
.qty-pull-off {
  color: var(--el-color-danger);
}
.compare-note {
  margin: 0 0 var(--space-3);
  color: var(--el-text-color-secondary);
  font-size: 13px;
  line-height: 1.6;
}
</style>
