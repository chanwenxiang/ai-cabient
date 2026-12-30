<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title">库存健康</span>
            <span class="hint">投放柜缺货 / 低库存 / 临期批次</span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-if="canAccessPath('/replenishment') && crud.hydrated && planDeviceIds.length"
            v-hasPermi="['ops:replenishment:edit']"
            type="primary"
            @click="goPlanReplenishment()"
          >
            一键补货规划（{{ planDeviceIds.length }} 台）
          </el-button>
          <el-button v-hasPermi="['ops:stock-health:export']" @click="onExport">{{
            crud.exportButtonLabel
          }}</el-button>
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="维度">
        <el-radio-group v-model="dimension" @change="search">
          <el-radio-button value="ALL">全部</el-radio-button>
          <el-radio-button value="SHORTAGE">缺货/低库存</el-radio-button>
          <el-radio-button value="STOCKOUT">断货</el-radio-button>
          <el-radio-button value="LOW">低库存</el-radio-button>
          <el-radio-button value="NEAR_EXPIRY">临期</el-radio-button>
        </el-radio-group>
      </el-form-item>
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="设备 / 商户 / 路线 / SKU 名称或编号…"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="柜机" class="filter-item-grow">
        <el-select v-model="deviceId" clearable filterable placeholder="全部柜机" @change="search">
          <el-option
            v-for="d in deviceOptions"
            :key="d.deviceId"
            :label="`${d.deviceName || d.deviceId}（${d.deviceId}）`"
            :value="d.deviceId"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="商户" class="filter-item-sm">
        <el-input v-model="merchantId" clearable placeholder="商户编号" @keyup.enter="search" />
      </el-form-item>
      <el-form-item label="路线" class="filter-item-sm">
        <el-input v-model="routeCode" clearable placeholder="路线编码" @keyup.enter="search" />
      </el-form-item>
      <el-form-item label="生命周期" class="filter-item-sm">
        <el-select v-model="lifecycleStatus" clearable placeholder="默认投放" @change="search">
          <el-option
            v-for="item in dictOptions('device_lifecycle')"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
          <el-option label="全部状态" value="ALL" />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <InlineNotice
      v-if="focusSkuId"
      type="info"
      show-icon
      style="margin-bottom: 12px"
      data-testid="stock-health-sku-focus"
      :title="
        focusScanTruncated
          ? `定位 SKU ${focusSkuId}：结果超过扫描上限，仅扫描前 ${FOCUS_SCAN_MAX} 行、命中 ${focusMatchedCount} 行（分页只含已扫描命中），更靠后的命中可能漏掉，请加柜机/关键词缩小范围`
          : `定位 SKU ${focusSkuId}：已按该 SKU 筛选并高亮，点右侧关闭恢复全部行`
      "
    >
      <el-button link type="primary" @click="clearFocusSku">恢复全部</el-button>
    </InlineNotice>

    <div class="kpi-row">
      <button
        type="button"
        class="kpi-tile warn"
        :aria-label="kpiReady ? `断货行 ${countBy('STOCKOUT')}` : `断货行 ${UI_COPY.loading}`"
        @click="
          dimension = 'STOCKOUT';
          search();
        "
      >
        <div class="kpi-label">断货行</div>
        <div class="kpi-value">{{ kpiReady ? countBy('STOCKOUT') : kpiFallback }}</div>
        <div v-if="!kpiReady" class="kpi-hint">
          {{ crud.loadFailed ? '加载失败' : UI_COPY.loading }}
        </div>
      </button>
      <button
        type="button"
        class="kpi-tile"
        :aria-label="kpiReady ? `低库存行 ${countBy('LOW')}` : `低库存行 ${UI_COPY.loading}`"
        @click="
          dimension = 'LOW';
          search();
        "
      >
        <div class="kpi-label">低库存行</div>
        <div class="kpi-value">{{ kpiReady ? countBy('LOW') : kpiFallback }}</div>
        <div v-if="!kpiReady" class="kpi-hint">
          {{ crud.loadFailed ? '加载失败' : UI_COPY.loading }}
        </div>
      </button>
      <button
        type="button"
        class="kpi-tile warn"
        :aria-label="kpiReady ? `临期行 ${countBy('NEAR_EXPIRY')}` : `临期行 ${UI_COPY.loading}`"
        @click="
          dimension = 'NEAR_EXPIRY';
          search();
        "
      >
        <div class="kpi-label">临期行</div>
        <div class="kpi-value">{{ kpiReady ? countBy('NEAR_EXPIRY') : kpiFallback }}</div>
        <div v-if="!kpiReady" class="kpi-hint">
          {{ crud.loadFailed ? '加载失败' : UI_COPY.loading }}
        </div>
      </button>
      <button
        type="button"
        class="kpi-tile"
        :aria-label="
          kpiReady ? `涉及柜机 ${reportCountText(deviceCount)}` : `涉及柜机 ${UI_COPY.loading}`
        "
      >
        <div class="kpi-label">涉及柜机</div>
        <div class="kpi-value">{{ kpiReady ? reportCountText(deviceCount) : kpiFallback }}</div>
        <div v-if="!kpiReady" class="kpi-hint">
          {{ crud.loadFailed ? '加载失败' : UI_COPY.loading }}
        </div>
      </button>
    </div>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          selectable
          :actions="rowActions"
          :action-width="220"
          :empty-text="
            keyword.trim()
              ? `未找到与「${keyword.trim()}」相关的异常库存，可清空关键词查看全部`
              : '暂无异常库存'
          "
          @action="onAction"
        >
          <el-table-column
            label="维度"
            width="96"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="dimTag(row.dimension)" size="small">{{
                dimLabel(row.dimension)
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="设备" min-width="120" class-name="col-text">
            <template #default="{ row }">{{ row.deviceName || row.deviceId || '无' }}</template>
          </el-table-column>
          <el-table-column label="设备ID" min-width="120" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-id">{{ row.deviceId || '无' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="商户" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <div>{{ stockHealthMerchantDisplay(row).name }}</div>
              <small v-if="stockHealthMerchantDisplay(row).id" class="muted">{{
                stockHealthMerchantDisplay(row).id
              }}</small>
            </template>
          </el-table-column>
          <el-table-column label="路线" width="90" class-name="col-text">
            <template #default="{ row }">{{ row.routeCode || '无' }}</template>
          </el-table-column>
          <el-table-column label="SKU" min-width="120" class-name="col-text">
            <template #default="{ row }">{{ row.skuName || row.skuId || '无' }}</template>
          </el-table-column>
          <el-table-column label="SKU ID" min-width="120" class-name="col-text">
            <template #default="{ row }">
              <el-tag
                v-if="focusSkuId && row.skuId === focusSkuId"
                type="warning"
                size="small"
                data-testid="stock-health-sku-focus-row"
                >{{ row.skuId }}</el-tag
              >
              <span v-else class="cell-id">{{ row.skuId || '无' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="库存"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.quantity ?? '未统计' }}</template>
          </el-table-column>
          <el-table-column
            label="容量"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.capacity ?? '未统计' }}</template>
          </el-table-column>
          <el-table-column
            label="阈值"
            width="72"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.lowThreshold ?? '无' }}</template>
          </el-table-column>
          <el-table-column
            label="缺货率（/容量）"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ stockoutRateText(row) }}</template>
          </el-table-column>
          <el-table-column
            label="断货天"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.daysOutOfStock ?? '无' }}</template>
          </el-table-column>
          <el-table-column label="到期日" width="120" class-name="col-text">
            <template #default="{ row }">
              {{ row.expiryDate || '未填' }}
              <el-tag v-if="isExpired(row.expiryDate)" type="danger" size="small">已过期</el-tag>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { Box, Delete, Remove, View } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { dictOptions, displayLabel } from '@aicabinet/shared-dict';
import { api, downloadAuthFile } from '@/api/client';
import { notifyExportResult } from '@/utils/export-result';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useDeviceOptions } from '@/composables/useDeviceOptions';
import { useListCsv } from '@/composables/useListCsv';
import { useNavAccess } from '@/composables/useNavAccess';
import { useAuthStore } from '@/stores/auth';
import { csvFileName } from '@/utils/csv';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import { finiteOrNull, reportCountText } from '@/utils/report-metrics';
import { stockHealthMerchantDisplay } from '@/utils/stock-health-display';

import InlineNotice from '@/components/InlineNotice.vue';
interface StockHealthRow {
  dimension: string;
  deviceId: string;
  deviceName?: string;
  merchantId?: string;
  merchantName?: string | null;
  routeCode?: string;
  lifecycleStatus?: string;
  skuId?: string;
  skuName?: string;
  quantity?: number;
  capacity?: number;
  lowThreshold?: number | null;
  stockoutRatePct?: number;
  daysOutOfStock?: number | null;
  expiryDate?: string | null;
  updatedAt?: string;
  lotId?: string;
  batchNo?: string;
}

interface StockHealthPage {
  items: StockHealthRow[];
  total: number;
  stockoutCount: number;
  lowCount: number;
  nearExpiryCount: number;
  deviceCount: number;
  planDeviceIds: string[];
}

function stockRowKey(row: StockHealthRow) {
  return [row.dimension, row.deviceId, row.skuId || '', row.lotId || row.batchNo || ''].join('|');
}

const route = useRoute();
const auth = useAuthStore();
const { canAccessPath, goPath } = useNavAccess();
const dimension = ref('ALL');
const keyword = ref('');
const deviceId = ref('');
const merchantId = ref('');
const routeCode = ref('');
const lifecycleStatus = ref('DEPLOYED');
/** 工作台低库存告警深链定位的 SKU（dimension=SHORTAGE&deviceId&skuId）；提示条可清除 */
const focusSkuId = ref('');
/** 后端未按 skuId 过滤时的前端全量扫描上限（行）：超限必须明示可能漏检，不冒充全量定位 */
const FOCUS_SCAN_MAX = 2000;
const focusScanTruncated = ref(false);
const focusMatchedCount = ref(0);
const appliedExportQuery = ref('');
const stockoutCount = ref<number | null>(null);
const lowCount = ref<number | null>(null);
const nearExpiryCount = ref<number | null>(null);
const deviceCount = ref<number | null>(null);
const planDeviceIds = ref<string[]>([]);
const { deviceOptions, loadDeviceOptions } = useDeviceOptions();

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 / 刷新 全部内建（本页无表头排序）。
// KPI 计数与一键补货柜机取自响应旁路字段，在 fetchPage 内同步落位。
const crud = useCrudTable<StockHealthRow>({
  rowKey: stockRowKey,
  // 首查前需先应用路由查询参数并加载柜机选项（onMounted），故关闭 autoLoad 显式首查
  autoLoad: false,
  errorMessage: '加载失败',
  fetchPage: async (params) => {
    // R3-A-R3-2（A13 同族）：KPI 计数与 planDeviceIds 是响应旁路字段，必须带请求时点守卫 ——
    // 快速切筛选后旧响应晚到会把 KPI/「一键补货规划（N 台）」盖成旧筛选口径。
    const filterSnapshot = () =>
      [
        dimension.value,
        deviceId.value,
        merchantId.value,
        routeCode.value,
        lifecycleStatus.value,
        focusSkuId.value,
        keyword.value
      ].join('|');
    const requested = filterSnapshot();
    appliedExportQuery.value = queryString();
    const focusAtFetch = focusSkuId.value;
    const data = await api.request<StockHealthPage>(
      AdminEndpoints.reportsStockHealthList(queryString(true, params.page, params.size)),
      'GET'
    );
    // 高危15：skuId 已透传接口；若响应里混有非目标 SKU，说明后端未按 skuId 过滤。
    // 此前只过滤当前页冒充全量定位——目标在第 2 页以后就永远找不到，total 还报本页命中数。
    // 现在改全量扫描（50/页，上限 FOCUS_SCAN_MAX 行，超限明示），命中集再分页。
    const allItems = data.items || [];
    let items = allItems;
    let total = Number(data.total) || 0;
    focusScanTruncated.value = false;
    // 本页全是目标 SKU 也不能证明后端已过滤（可能只是巧合排在前面、后面还有命中/非命中），
    // 只要还有下一页就全量扫描核实；单页装得下时本页即全集。
    if (focusAtFetch && total > allItems.length) {
      const matched: StockHealthRow[] = [];
      const scanSize = 50;
      let scanned = 0;
      for (let p = 0; scanned < Math.min(total, FOCUS_SCAN_MAX); p += 1) {
        const pageData =
          p === params.page && params.size === scanSize
            ? data
            : await api.request<StockHealthPage>(
                AdminEndpoints.reportsStockHealthList(queryString(true, p, scanSize)),
                'GET'
              );
        const rows = pageData.items || [];
        if (!rows.length) break;
        scanned += rows.length;
        matched.push(...rows.filter((r) => r.skuId === focusAtFetch));
        if (rows.length < scanSize) break;
      }
      focusScanTruncated.value = total > FOCUS_SCAN_MAX;
      focusMatchedCount.value = matched.length;
      const start = params.page * params.size;
      items = matched.slice(start, start + params.size);
      // 分页 total 只报已扫描命中；截断时横幅明示不完整，不冒充全量命中数
      total = matched.length;
    } else if (focusAtFetch) {
      items = allItems.filter((r) => r.skuId === focusAtFetch);
      focusMatchedCount.value = items.length;
      total = items.length;
    } else {
      focusMatchedCount.value = 0;
    }
    if (requested !== filterSnapshot()) {
      // 列表仍交给 useCrudTable 的 isCurrent 丢过期；旁路 ref 不写旧值
      return { items, total };
    }
    // 旁路计数字段缺失 ⇒ 未统计，不假 0
    stockoutCount.value = finiteOrNull(data.stockoutCount);
    lowCount.value = finiteOrNull(data.lowCount);
    nearExpiryCount.value = finiteOrNull(data.nearExpiryCount);
    deviceCount.value = finiteOrNull(data.deviceCount);
    planDeviceIds.value = data.planDeviceIds || [];
    return { items, total };
  }
});

const { onExport: exportSelectedCsv } = useListCsv({
  filePrefix: '库存健康',
  scope: () => ({ total: crud.total, selected: crud.hasSelection }),
  // 列序兼容：既有按下标解析的下游依赖原列序与「商户」=merchantId 语义，
  // 新增的商户名称只能追加到末列，不得插入中间或占用「商户」列。
  headers: [
    '维度',
    '设备',
    '设备ID',
    '商户',
    '路线',
    'SKU',
    'SKU ID',
    '库存',
    '容量',
    '阈值',
    '缺货率%（分母=容量）',
    '断货天',
    '到期日',
    '商户名称'
  ],
  toRows: () =>
    crud
      .pickSelected(crud.displayItems)
      .map((r) => [
        dimLabel(r.dimension),
        r.deviceName || '',
        r.deviceId || '',
        r.merchantId || '',
        r.routeCode || '',
        r.skuName || '',
        r.skuId || '',
        r.quantity ?? '',
        r.capacity ?? '',
        r.lowThreshold ?? '',
        stockoutRateCsv(r),
        r.daysOutOfStock ?? '',
        r.expiryDate || '',
        r.merchantName || ''
      ])
});

function rowActions(row: StockHealthRow): CrudRowAction[] {
  const actions: CrudRowAction[] = [];
  if (canAccessPath('/devices')) {
    actions.push({ key: 'device', label: '设备', icon: View, type: 'primary' });
  }
  if (
    canAccessPath('/replenishment') &&
    auth.hasPerm('ops:replenishment:edit') &&
    (row.dimension === 'STOCKOUT' || row.dimension === 'LOW')
  ) {
    actions.push({ key: 'plan', label: '补货', icon: Box });
  }
  if (
    row.dimension === 'NEAR_EXPIRY' &&
    row.lotId &&
    // 2026-12-15 审查 P2：下架/报损两个写端点都要求 ops:replenishment:edit
    // （/expiry/alerts/ensure、/{taskId}/create-replenishment、/inventory/write-off）。
    // 原先 OR canAccessPath('/replenishment') 让只有菜单权限的角色看到按钮、点了只吃裸 403。
    auth.hasPerm('ops:replenishment:edit')
  ) {
    actions.push(
      { key: 'pull-off', label: '下架', icon: Remove, type: 'warning' },
      { key: 'write-off', label: '报损', icon: Delete, type: 'danger' }
    );
  }
  return actions;
}

function onAction({ key, row }: { key: string; row: StockHealthRow }) {
  if (key === 'device') {
    goPath(`/devices/${encodeURIComponent(row.deviceId)}`);
    return;
  }
  if (key === 'plan') {
    goPlanReplenishment([row.deviceId]);
    return;
  }
  if (key === 'pull-off') {
    void createPullOff(row);
    return;
  }
  if (key === 'write-off') {
    void writeOffLot(row);
  }
}

const pullOffInFlight = ref(false);
async function createPullOff(row: StockHealthRow) {
  if (!row.lotId) {
    ElMessage.warning('缺少批次信息');
    return;
  }
  if (pullOffInFlight.value) return;
  try {
    await ElMessageBox.confirm(
      `确认生成临期下架任务？${row.deviceName || row.deviceId} · ${row.skuName || row.skuId} × ${row.quantity ?? '—'}（到期 ${row.expiryDate || '未填'}）`,
      '临期下架',
      { type: 'warning', confirmButtonText: '生成任务', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  pullOffInFlight.value = true;
  try {
    const task = await api.request<{ taskId: number }>(AdminEndpoints.expiryAlertsEnsure, 'POST', {
      lotId: row.lotId
    });
    await api.request(AdminEndpoints.expiryAlertCreateReplenishment(task.taskId), 'POST', {
      lineType: 'PULL_OFF'
    });
    ElMessage.success('已生成临期下架补货任务');
    goPath('/replenishment', { tab: 'expiry', deviceId: row.deviceId });
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建下架任务失败');
  } finally {
    pullOffInFlight.value = false;
  }
}

async function writeOffLot(row: StockHealthRow) {
  const qty = Number(row.quantity);
  if (!Number.isFinite(qty) || qty <= 0) {
    ElMessage.warning('报损数量须大于 0');
    return;
  }
  // V311：先问「责任方」—— 这决定这笔损失找谁赔，是货损链路最关键的一环。
  // ⚠️ 刻意**允许留空**（点取消即跳过）：「尚未认定责任方」是合法状态
  // （null ≠ NONE=认定无责任方），强制填写反而会让人随便选一个污染数据。
  let responsibleParty: string | null = null;
  try {
    const { value } = await ElMessageBox.prompt(
      '请选择责任方（留空表示尚未认定，后续可在对账时补）',
      `报损 ${row.skuName || row.skuId} × ${qty}`,
      {
        confirmButtonText: '提交报损',
        cancelButtonText: '取消',
        inputType: 'text',
        inputPlaceholder: '如 SUPPLIER / LOGISTICS / MERCHANT',
        inputValue: '',
        inputValidator: (v: string) => {
          const t = (v || '').trim();
          if (!t) return true; // 留空允许
          return (
            ['MERCHANT', 'SUPPLIER', 'LOGISTICS', 'NONE', 'UNDETERMINED'].includes(
              t.toUpperCase()
            ) || '仅支持 MERCHANT / SUPPLIER / LOGISTICS / NONE / UNDETERMINED（可留空）'
          );
        }
      }
    );
    responsibleParty = (value || '').trim().toUpperCase() || null;
  } catch (e) {
    // 🔴 这里只有「用户点了取消/关闭」会进来。
    //   `inputValidator` 校验失败时对话框**保持打开**、不会 reject，
    //   所以不存在「校验失败被误判成取消」的情形。
    //   点取消即视为放弃本次报损 —— 与用户「不填了、算了」的意图一致。
    if (e === 'cancel' || e === 'close') return;
    ElMessage.error(e instanceof Error ? e.message : '打开责任方输入失败');
    return;
  }

  try {
    await ElMessageBox.confirm(
      `确认报损 ${row.skuName || row.skuId} × ${qty}？将直接扣减柜内批次库存。` +
        (responsibleParty ? `\n责任方：${responsibleParty}` : '\n责任方：尚未认定'),
      '临期报损',
      { type: 'warning' }
    );
    await api.request(AdminEndpoints.inventoryWriteOff, 'POST', {
      deviceId: row.deviceId,
      skuId: row.skuId,
      batchNo: row.batchNo || undefined,
      quantity: qty,
      reason: 'EXPIRED',
      reasonCategory: 'EXPIRED', // 与 reason 一致；这个入口只做临期报损
      responsibleParty: responsibleParty || undefined
    });
    ElMessage.success(responsibleParty ? '已报损（责任方已记录）' : '已报损（责任方待认定）');
    await crud.load();
  } catch (e) {
    if (e === 'cancel' || e === 'close') return;
    ElMessage.error(e instanceof Error ? e.message : '报损失败');
  }
}

function goPlanReplenishment(ids?: string[]) {
  const deviceIds = (ids?.length ? ids : planDeviceIds.value).filter(Boolean);
  if (!deviceIds.length) {
    ElMessage.warning('当前列表无断货/低库存柜机');
    return;
  }
  goPath('/replenishment', {
    plan: '1',
    deviceIds: deviceIds.join(',')
  });
}

/** 🔴 失败也置 hydrated ⇒ 原来首查失败时 KPI 显示 0，与「真实为 0」不可区分 */
const kpiReady = computed(() => crud.hydrated && !crud.loadFailed);
const kpiFallback = computed(() => (crud.loadFailed ? '加载失败' : '…'));

function countBy(dim: string) {
  if (dim === 'STOCKOUT') return reportCountText(stockoutCount.value);
  if (dim === 'LOW') return reportCountText(lowCount.value);
  if (dim === 'NEAR_EXPIRY') return reportCountText(nearExpiryCount.value);
  return '未统计';
}

/** 缺货率：后端未下发或容量为 0/缺失（分母不存在）⇒ 未统计，不显假 0.0%。 */
function stockoutRateText(row: StockHealthRow) {
  const rate = finiteOrNull(row.stockoutRatePct);
  const capacity = finiteOrNull(row.capacity);
  if (rate == null || capacity == null || capacity <= 0) return '未统计';
  return `${rate.toFixed(1)}%`;
}
function stockoutRateCsv(row: StockHealthRow) {
  const t = stockoutRateText(row);
  return t === '未统计' ? '' : t.replace('%', '');
}

/** 临期维度含已过期批次（daysLeft<0）：必须与真临期区分，否则过期品按临期节奏处理。 */
function isExpired(expiryDate?: string | null) {
  if (!expiryDate) return false;
  const today = new Date();
  const todayText = `${today.getFullYear()}-${String(today.getMonth() + 1).padStart(2, '0')}-${String(today.getDate()).padStart(2, '0')}`;
  return String(expiryDate).slice(0, 10) < todayText;
}

function dimLabel(dim?: string) {
  // SHORTAGE 是工作台下钻的组合维度（断货+低库存），行维度仍为 STOCKOUT/LOW
  if (dim === 'SHORTAGE') return '缺货/低库存';
  return displayLabel('stock_health_dim', dim, '未知');
}

function dimTag(dim?: string): 'danger' | 'warning' | 'info' {
  if (dim === 'STOCKOUT' || dim === 'SHORTAGE') return 'danger';
  if (dim === 'LOW' || dim === 'NEAR_EXPIRY') return 'warning';
  return 'info';
}

function queryString(includePage = false, pageNo?: number, sizeNo?: number) {
  const q = new URLSearchParams();
  q.set('dimension', dimension.value || 'ALL');
  if ((deviceId.value ?? '').trim()) q.set('deviceId', (deviceId.value ?? '').trim());
  if (merchantId.value.trim()) q.set('merchantId', merchantId.value.trim());
  if (routeCode.value.trim()) q.set('routeCode', routeCode.value.trim());
  if (focusSkuId.value.trim()) q.set('skuId', focusSkuId.value.trim());
  if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
  if (lifecycleStatus.value && lifecycleStatus.value !== 'ALL') {
    q.set('lifecycleStatus', lifecycleStatus.value);
  } else if (lifecycleStatus.value === 'ALL') {
    q.set('lifecycleStatus', '');
  }
  if (includePage) {
    q.set('page', String(pageNo ?? 0));
    q.set('size', String(sizeNo ?? crud.size));
  }
  return q.toString();
}

function search() {
  void crud.search();
}

function reset() {
  keyword.value = '';
  dimension.value = 'ALL';
  deviceId.value = '';
  merchantId.value = '';
  routeCode.value = '';
  lifecycleStatus.value = 'DEPLOYED';
  focusSkuId.value = '';
  void crud.search();
}

async function onExport() {
  // 有勾选时导出勾选项 CSV；否则走服务端导出（当前筛选条件）
  if (crud.selectedKeys.length) {
    exportSelectedCsv();
    return;
  }
  try {
    notifyExportResult(
      await downloadAuthFile(
        AdminEndpoints.reportsStockHealthExport(appliedExportQuery.value || queryString()),
        csvFileName('库存健康')
      )
    );
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '导出失败');
  }
}

const VALID_DIMS = new Set(['ALL', 'SHORTAGE', 'STOCKOUT', 'LOW', 'NEAR_EXPIRY']);

function syncStockHealthQueryField(
  key: 'deviceId' | 'merchantId' | 'routeCode' | 'keyword',
  refValue: { value: string },
  changed: boolean
): boolean {
  if (!(key in route.query)) return changed;
  const next = typeof route.query[key] === 'string' ? route.query[key] : '';
  if (next === refValue.value) return changed;
  refValue.value = next;
  return true;
}

function syncStockHealthLifecycle(changed: boolean): boolean {
  if (!('lifecycleStatus' in route.query)) return changed;
  const next =
    typeof route.query.lifecycleStatus === 'string' ? route.query.lifecycleStatus : 'DEPLOYED';
  if (next === lifecycleStatus.value) return changed;
  lifecycleStatus.value = next || 'DEPLOYED';
  return true;
}

function syncStockHealthDimension(changed: boolean): boolean {
  const dim =
    typeof route.query.dimension === 'string' ? route.query.dimension.trim().toUpperCase() : '';
  if (!VALID_DIMS.has(dim) || dim === dimension.value) return changed;
  dimension.value = dim;
  return true;
}

function clearFocusSku() {
  focusSkuId.value = '';
  void crud.search();
}

/**
 * 工作台深链带 dimension 进入（如 dimension=SHORTAGE&lifecycleStatus=DEPLOYED、
 * 告警行再带 deviceId&skuId）：本次链接没带上的 deviceId/merchantId/routeCode/skuId
 * 必须清零，否则上次残留筛选会把下钻结果滤空/滤偏；lifecycleStatus 缺席回默认投放。
 * 无 dimension（菜单直达）则保留用户上次选择，仅同步链接里显式带的参数。
 */
function applyRouteQuery() {
  let changed = false;
  const dimRaw =
    typeof route.query.dimension === 'string' ? route.query.dimension.trim().toUpperCase() : '';
  const hasDimension = VALID_DIMS.has(dimRaw);
  changed = syncStockHealthDimension(changed);
  if (hasDimension) {
    for (const [key, refValue] of [
      ['deviceId', deviceId],
      ['merchantId', merchantId],
      ['routeCode', routeCode],
      ['keyword', keyword]
    ] as const) {
      const next = typeof route.query[key] === 'string' ? route.query[key] : '';
      if (next !== refValue.value) {
        refValue.value = next;
        changed = true;
      }
    }
    const nextSku = typeof route.query.skuId === 'string' ? route.query.skuId.trim() : '';
    if (nextSku !== focusSkuId.value) {
      focusSkuId.value = nextSku;
      changed = true;
    }
    if (!('lifecycleStatus' in route.query) && lifecycleStatus.value !== 'DEPLOYED') {
      lifecycleStatus.value = 'DEPLOYED';
      changed = true;
    }
  } else {
    changed = syncStockHealthQueryField('deviceId', deviceId, changed);
    changed = syncStockHealthQueryField('merchantId', merchantId, changed);
    changed = syncStockHealthQueryField('routeCode', routeCode, changed);
    changed = syncStockHealthQueryField('keyword', keyword, changed);
    if ('skuId' in route.query) {
      const nextSku = typeof route.query.skuId === 'string' ? route.query.skuId.trim() : '';
      if (nextSku !== focusSkuId.value) {
        focusSkuId.value = nextSku;
        changed = true;
      }
    }
  }
  changed = syncStockHealthLifecycle(changed);
  return changed;
}

// 首查前需先应用路由查询参数并加载柜机选项，故关闭 autoLoad 由这里显式首查
onMounted(async () => {
  applyRouteQuery();
  await loadDeviceOptions();
  await crud.load();
});

onActivated(() => {
  // keep-alive 复用时 onMounted 不重跑；须按本次路由 query 同步维度
  applyRouteQuery();
  void crud.search();
});

watch(
  () =>
    [
      route.query.dimension,
      route.query.deviceId,
      route.query.merchantId,
      route.query.routeCode,
      route.query.lifecycleStatus,
      route.query.skuId,
      route.query.keyword
    ] as const,
  () => {
    if (applyRouteQuery()) {
      void crud.search();
    }
  }
);
</script>

<style scoped>
.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.page-card-head__title {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}
.title {
  font-weight: 600;
  font-size: var(--admin-font-size-title);
}
.hint {
  font-size: var(--admin-font-size-hint);
  color: var(--layout-muted);
}
.kpi-row {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 10px;
  margin-bottom: 14px;
}
@media (max-width: 900px) {
  .kpi-row {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
.kpi-tile {
  display: block;
  width: 100%;
  text-align: center;
  font: inherit;
  color: inherit;
  cursor: default;
  background: var(--el-fill-color-light);
  border: 1px solid var(--layout-border, #ebeef5);
  border-radius: 10px;
  padding: var(--space-3) 14px;
  position: relative;
  overflow: hidden;
}
/* 与财务/设备报表同口径：白卡 + 左侧 3px 色条，警示只用色条不改底色 */
.kpi-tile::before {
  content: '';
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 3px;
  background: #2dd4bf;
}
.kpi-tile:not(:last-child) {
  cursor: pointer;
}
.kpi-tile.warn::before {
  background: var(--el-color-warning, #e6a23c);
}
.kpi-label {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.kpi-value {
  margin-top: var(--space-1);
  font-size: var(--admin-font-size-display-lg);
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.kpi-hint {
  margin-top: 2px;
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.muted {
  color: var(--el-text-color-placeholder);
}
</style>
