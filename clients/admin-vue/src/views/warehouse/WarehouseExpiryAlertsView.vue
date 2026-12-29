<script setup lang="ts">
// V320：**仓库侧**近效期预警（仓储补货域缺口 #6）。
//
// 🔴 与系统原有的 `expiryAlerts`（运营台 → 补货预警）**不是同一份数据**：
//   那个走 `PullOffTask`，字段是 `deviceId`/`lotId` ⇒ **只覆盖设备侧批次**。
//   仓库里的货到期了，此前**完全没有提示** —— 而临期货在仓库里比在柜机里更致命
//   （柜机里过期是「一柜的损失」，仓库里过期是「整批的损失」）。
import { computed, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { useAuthStore } from '@/stores/auth';
import CrudTable, { type CrudCsvOptions } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { displayLabel } from '@aicabinet/shared-dict';
import { EMPTY_TEXT, yuanText } from '@/utils/display';
import { enrichedNameText, enrichedSkuDisplay } from '@/utils/display-enrichment';

interface WarehouseOption {
  warehouseId: string;
  warehouseName: string;
}

interface ExpiryAlertRow {
  inventoryId: number;
  warehouseId?: string | null;
  skuId: string;
  /** 后端 WarehouseExpiryEnriched 展示字段 */
  warehouseName?: string;
  skuName?: string;
  skuImageUrl?: string;
  unit?: string;
  spec?: string;
  /** L-02：SKU 主数据缺失时后端为 null（显「未统计」），不是假 ¥0.00 */
  stockAmountCents?: number | null;
  batchNo?: string | null;
  expiryDate?: string | null;
  quantity: number;
  daysRemaining: number;
  expired: boolean;
  urgency: 'EXPIRED' | 'URGENT' | 'SOON' | 'NORMAL';
}

const auth = useAuthStore();
const canList = computed(
  () => auth.hasPerm('ops:warehouse:list') || auth.hasPerm('ops:replenishment:list')
);

/** 提前多少天算「近效期」。默认 30，与后端 `WarehouseExpiryAlert.DEFAULT_DAYS_AHEAD` 一致。 */
const daysAhead = ref(30);
/** 空 = 全部仓库。 */
const warehouseId = ref('');
/** 关键词：商品编号 / 批次 / 仓库编号（后端 q，与仓库/天数取交集）。 */
const keyword = ref('');
function onKeywordClear() {
  keyword.value = '';
  void crud.search();
}

// 🔴 仓库候选来自 `warehouse` 表（warehouseListAll），**不是 sys_dict**：
//    字典只有 warehouse_status 之类的枚举，没有仓库主数据。此前这里是自由文本框，
//    逼运营手敲仓库 id ⇒ 既敲不对，也和列表里那列的 id 对不上眼。
const warehouses = ref<WarehouseOption[]>([]);
const warehousesLoading = ref(false);
async function loadWarehouses() {
  warehousesLoading.value = true;
  try {
    const data = await api.request<{ items: WarehouseOption[] }>(
      AdminEndpoints.warehouseListAll,
      'GET'
    );
    warehouses.value = data.items || [];
  } catch (e) {
    ElMessage.error(e instanceof Error ? `仓库列表加载失败：${e.message}` : '仓库列表加载失败');
  } finally {
    warehousesLoading.value = false;
  }
}
// 无仓库权限时不拉：否则进页面先吃一个 403 红条，而页面本来就会显示「没有仓库查看权限」
if (canList.value) void loadWarehouses();

const warehouseNameById = computed(() => {
  const map = new Map<string, string>();
  for (const w of warehouses.value) map.set(w.warehouseId, w.warehouseName);
  return map;
});

/** 仓库列：优先后端回填 warehouseName，再 id→目录名称；都查不到退回原 id，不显示「暂无」掩盖问题。 */
function warehouseLabel(id?: string | null, enrichedName?: string): string {
  if (enrichedName?.trim()) return enrichedName.trim();
  if (!id) return EMPTY_TEXT;
  return warehouseNameById.value.get(id) ?? id;
}

const crud = useCrudTable<ExpiryAlertRow>({
  rowKey: (r) => r.inventoryId,
  fetchPage: async (params) => {
    const q = new URLSearchParams({
      page: String(params.page), // 0 起（useCrudTable 已换算）
      size: String(params.size)
    });
    // 下拉选择（clearable 可能置空）；不再 .trim()——值不是自由文本了
    if (warehouseId.value) q.set('warehouseId', warehouseId.value);
    if (keyword.value.trim()) q.set('q', keyword.value.trim());
    // 后端会夹取到 1..365；这里也夹一次，避免用户输 99999 时界面与实际不符
    q.set('daysAhead', String(Math.min(Math.max(Number(daysAhead.value) || 30, 1), 365)));
    const data = await api.request<{ items: ExpiryAlertRow[]; total: number }>(
      AdminEndpoints.warehouseExpiryAlerts(q)
    );
    return { items: data.items || [], total: Number(data.total) || 0 };
  }
});

// 近效期预警导出：列序对齐界面；剩余天数/紧急度走展示口径（与表格同源函数）。
const csvOptions: CrudCsvOptions = {
  filePrefix: '仓库近效期预警',
  exportPerm: 'ops:warehouse:export',
  headers: ['商品', '商品ID', '批次', '到期日', '剩余', '紧急度', '数量', '库存金额', '仓库'],
  toRows: (rows) =>
    rows.map((r) => [
      enrichedSkuDisplay(r).primary,
      r.skuId,
      r.batchNo || '',
      r.expiryDate || '',
      daysText(r),
      URGENCY_LABEL[r.urgency] || r.urgency,
      r.quantity,
      r.stockAmountCents == null ? '' : yuanText(r.stockAmountCents),
      warehouseLabel(r.warehouseId, r.warehouseName)
    ])
};

/**
 * 剩余天数的展示。
 *
 * 🔴 已过期（负数）必须显式说「已过期 N 天」而不是显示「-N天」——
 * 负号在运营眼里是「数据不对」而不是「已经过期了」。
 */
function daysText(row: ExpiryAlertRow): string {
  const d = Number(row.daysRemaining);
  if (!Number.isFinite(d)) return '—';
  if (d < 0) return `已过期 ${Math.abs(d)} 天`;
  if (d === 0) return '今天到期';
  return `剩 ${d} 天`;
}

// 🔴 文案统一走 shared-dict（expiry_urgency），与后端 WarehouseExpiryAlert.urgency 一一对应。
//    此前在此硬编码 4 个中文标签，触犯 local/no-hardcoded-status-label（CI lint 会红）。
const URGENCY_LABEL: Record<string, string> = {
  EXPIRED: displayLabel('expiry_urgency', 'EXPIRED'),
  URGENT: displayLabel('expiry_urgency', 'URGENT'),
  SOON: displayLabel('expiry_urgency', 'SOON'),
  NORMAL: displayLabel('expiry_urgency', 'NORMAL')
};

/**
 * §05 P3#35：筛选变化必须回第 1 页。
 *
 * 存在理由：此前两个 handler 都调 `crud.load()`（保留当前页码）——在第 3 页把仓库切到一个
 * 只有 1 页数据的仓库，会先渲染一屏空表、再被后端页码裁到空页，
 * 运营看到的是「没有数据」而不是「筛选后没有数据」。改走 `crud.search()`（重置页码）。
 */
function onFilterChange() {
  void crud.search();
}

function onDaysChange() {
  const n = Number(daysAhead.value);
  if (!Number.isFinite(n) || n < 1) {
    ElMessage.warning('提前天数须至少为 1，已恢复为 30');
    daysAhead.value = 30;
  } else if (n > 365) {
    daysAhead.value = 365;
  }
  void crud.search();
}
</script>

<template>
  <!-- 🔴 标准页壳 page-card：统一外层。本页此前用裸 div.page（该类无任何样式定义）⇒
       内容铺灰底、`.page-card .el-table` 表格规范样式接不上，与待索赔台账同类问题。 -->
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >仓库近效期预警<HelpTip
                content="这里只看仓库里的批次；柜机批次的到期预警在「补货预警」页（数据源不同）。本页含已过期批次——已过期的往往比临期更需要立刻处理。"
                aria-label="仓库近效期预警说明"
            /></span>
          </div>
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="onFilterChange">
      <el-form-item label="仓库" class="filter-item-grow">
        <el-select
          v-model="warehouseId"
          placeholder="全部仓库"
          clearable
          filterable
          :loading="warehousesLoading"
          data-testid="wea-warehouse-select"
          @change="onFilterChange"
        >
          <el-option
            v-for="w in warehouses"
            :key="w.warehouseId"
            :label="w.warehouseName"
            :value="w.warehouseId"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="提前天数" class="filter-item-sm">
        <!-- 🔴 上限 365：与后端夹取一致，避免界面显示 99999 但实际只查 365 天 -->
        <el-input-number
          v-model="daysAhead"
          :min="1"
          :max="365"
          controls-position="right"
          @change="onDaysChange"
        />
      </el-form-item>
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          placeholder="商品编号 / 批次 / 仓库编号"
          clearable
          data-testid="wea-keyword-filter"
          @keyup.enter="onFilterChange"
          @clear="onKeywordClear"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="onFilterChange">查询</el-button>
        <el-button @click="crud.load()">刷新</el-button>
      </el-form-item>
    </el-form>

    <CrudTable
      v-if="canList"
      :table="crud"
      row-key="inventoryId"
      selectable
      :csv="csvOptions"
      :empty-text="
        keyword.trim()
          ? `没有匹配「${keyword.trim()}」的近效期批次`
          : `没有 ${daysAhead} 天内到期的批次`
      "
      data-testid="warehouse-expiry-alerts"
    >
      <el-table-column prop="skuId" label="商品" min-width="200">
        <template #default="{ row }">
          <div class="sku-cell">
            <img
              v-if="row.skuImageUrl"
              :src="row.skuImageUrl"
              :alt="enrichedSkuDisplay(row).primary"
              class="sku-thumb"
              loading="lazy"
            />
            <div v-else class="sku-thumb sku-thumb--empty">无图</div>
            <div>
              <div>{{ enrichedSkuDisplay(row).primary }}</div>
              <div v-if="enrichedSkuDisplay(row).secondary" class="muted">
                {{ enrichedSkuDisplay(row).secondary }}
              </div>
            </div>
          </div>
        </template>
      </el-table-column>
      <el-table-column prop="batchNo" label="批次" min-width="140">
        <template #default="{ row }">{{ row.batchNo || '无批次号' }}</template>
      </el-table-column>
      <!-- 🔴 中心对齐必须配 `class-name`（门禁 check:admin-table-align 的「裸 center」规则） -->
      <el-table-column
        prop="expiryDate"
        label="到期日"
        width="120"
        align="center"
        class-name="col-text"
        label-class-name="col-text"
      >
        <template #default="{ row }">{{ row.expiryDate || '未登记到期日' }}</template>
      </el-table-column>
      <el-table-column
        prop="daysRemaining"
        label="剩余"
        width="130"
        align="center"
        class-name="col-text"
        label-class-name="col-text"
      >
        <template #default="{ row }">{{ daysText(row) }}</template>
      </el-table-column>
      <el-table-column
        prop="urgency"
        label="紧急度"
        width="130"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">
          <el-tag
            :type="row.expired ? 'danger' : row.urgency === 'URGENT' ? 'warning' : 'info'"
            size="small"
          >
            {{ URGENCY_LABEL[row.urgency] || row.urgency }}
          </el-tag>
        </template>
      </el-table-column>
      <!-- 数量用右对齐 + col-money（复用全局金额/数值列样式约定） -->
      <el-table-column
        prop="quantity"
        label="数量"
        width="100"
        align="right"
        class-name="col-money"
        label-class-name="col-money"
      >
        <template #default="{ row }">{{ row.quantity }}{{ row.unit || '' }}</template>
      </el-table-column>
      <el-table-column
        prop="stockAmountCents"
        label="库存金额"
        width="110"
        align="right"
        class-name="col-money"
        label-class-name="col-money"
      >
        <template #default="{ row }">
          <span v-if="row.stockAmountCents != null">{{ yuanText(row.stockAmountCents) }}</span>
          <span v-else class="muted">未统计</span>
        </template>
      </el-table-column>
      <el-table-column
        prop="warehouseId"
        label="仓库"
        min-width="130"
        class-name="col-text"
        label-class-name="col-text"
      >
        <template #default="{ row }">
          <div>{{ warehouseLabel(row.warehouseId, row.warehouseName) }}</div>
          <div
            v-if="
              row.warehouseId &&
              warehouseLabel(row.warehouseId, row.warehouseName) !== row.warehouseId
            "
            class="muted"
          >
            {{ enrichedNameText(row.warehouseId) }}
          </div>
        </template>
      </el-table-column>
    </CrudTable>
    <el-alert v-else type="warning" :closable="false" show-icon title="没有仓库查看权限" />
  </el-card>
</template>

<style scoped>
.sku-cell {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
.sku-thumb {
  width: 40px;
  height: 40px;
  flex: none;
  object-fit: cover;
  border-radius: 6px;
  border: 1px solid var(--el-border-color-lighter);
}
.sku-thumb--empty {
  display: grid;
  place-items: center;
  font-size: var(--admin-font-size-xs);
  color: var(--el-text-color-secondary);
  background: var(--el-fill-color-lighter);
}
.muted {
  color: var(--el-text-color-secondary);
}
</style>
