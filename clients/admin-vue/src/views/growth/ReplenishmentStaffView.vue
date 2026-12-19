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
    </el-tabs>

    <template v-if="activeTab === 'staff'">
      <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
        <el-form-item label="关键词" class="filter-item-grow">
          <el-input
            v-model="keyword"
            clearable
            placeholder="姓名"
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
        row-key="userId"
        selectable
        :csv="csvOptions"
        empty-text="暂无补货任务数据"
      >
        <el-table-column
          prop="userId"
          label="工号"
          width="110"
          class-name="col-text"
          show-overflow-tooltip
        />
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
          show-overflow-tooltip
        >
          <template #default="{ row }">{{ row.phone || '暂无' }}</template>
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
          show-overflow-tooltip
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
          show-overflow-tooltip
        >
          <template #default="{ row }">{{
            row.avgDurationMinutes != null ? row.avgDurationMinutes.toFixed(0) : '暂无'
          }}</template>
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

    <template v-else>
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
            placeholder="留空=全部"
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
        row-key="lineId"
        selectable
        :csv="tallyCsvOptions"
        empty-text="时间窗内无理货记录"
      >
        <el-table-column label="时间" width="168" align="center" class-name="col-status">
          <template #default="{ row }">
            <span class="cell-datetime">{{ formatTallyTime(row.completedAt) }}</span>
          </template>
        </el-table-column>
        <el-table-column
          prop="deviceId"
          label="设备"
          min-width="130"
          class-name="col-text"
          show-overflow-tooltip
        />
        <el-table-column label="操作员" min-width="110" class-name="col-text" show-overflow-tooltip>
          <template #default="{ row }">{{
            row.operatorName || row.operatorUserId || '暂无'
          }}</template>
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
        <el-table-column label="商品" min-width="150" class-name="col-text" show-overflow-tooltip>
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
        <el-table-column
          label="任务"
          width="90"
          align="center"
          class-name="col-text"
          show-overflow-tooltip
        >
          <template #default="{ row }"
            ><span class="cell-id">#{{ row.taskId }}</span></template
          >
        </el-table-column>
      </CrudTable>
    </template>
  </el-card>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { displayLabel } from '@aicabinet/shared-dict';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';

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
const activeTab = ref<'staff' | 'tally'>('staff');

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
    return api.request<{ items: TallyRow[]; total: number }>(
      AdminEndpoints.replenishmentTallyRecords(q),
      'GET'
    );
  }
});

function searchTally() {
  void tallyCrud.search();
}

function resetTally() {
  tallyDeviceId.value = '';
  tallyOperator.value = '';
  tallyLineType.value = '';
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

// 首次切到台账 tab 时拉取（避免进页即多一次查询）
watch(activeTab, (tab) => {
  if (tab === 'tally' && !tallyCrud.hydrated) void tallyCrud.load();
});

/** 关键词为纯前端过滤（接口无该参数）：原 displayList 计算属性前移到取数处，切片前先过滤保证分页计数一致 */
function filterByKeyword(rows: StaffRow[]): StaffRow[] {
  const kw = keyword.value.trim().toLowerCase();
  if (!kw) return rows;
  return rows.filter((row) => (row.name || '').toLowerCase().includes(kw));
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
      r.phone || '',
      r.totalTasks,
      r.completedTasks,
      pct(r.completionRate),
      r.avgDurationMinutes == null ? '' : r.avgDurationMinutes.toFixed(0),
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
      r.operatorName || (r.operatorUserId != null ? String(r.operatorUserId) : ''),
      r.lineType === 'RESTOCK' ? '上架' : '下架',
      r.skuName || r.skuId,
      signedQuantity(r),
      r.applied ? '是' : '否',
      String(r.taskId)
    ])
};

function search() {
  void crud.search();
}
function reset() {
  keyword.value = '';
  void crud.search();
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
</style>
