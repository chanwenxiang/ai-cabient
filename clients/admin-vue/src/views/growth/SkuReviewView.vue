<template>
  <el-card class="page-card" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >选品诊断<HelpTip
                content="动销诊断快照：天数选择只在点「运行诊断」时生效，表格为上次诊断结果（改天数不自动重算）。销量/原价营收为诊断窗口内值，原价营收=明细原价合计（未扣券/优惠/退款），与财务实收不同。库存天数=当前库存/(窗口销量/窗口自然日数，含今日)，无销量有库存显无法估算。下架会停售 SKU，替换 SKU 仅备注。"
                aria-label="选品诊断说明"
            /></span>
            <span class="hint">上次诊断快照 · 下架会停售 SKU</span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-hasPermi="['ops:sku-review:edit']"
            type="warning"
            plain
            :disabled="!crud.hasSelection"
            :loading="batchLoading === 'delist'"
            @click="batchDecide('DELIST')"
            >批量下架</el-button
          >
          <el-button
            v-hasPermi="['ops:sku-review:edit']"
            type="success"
            plain
            :disabled="!crud.hasSelection"
            :loading="batchLoading === 'keep'"
            @click="batchDecide('KEEP')"
            >批量保留</el-button
          >
          <el-select v-model="days" style="width: 110px">
            <el-option label="近 7 天" :value="7" />
            <el-option label="近 30 天" :value="30" />
            <el-option label="近 90 天" :value="90" />
          </el-select>
          <!-- 运行诊断整批写评审行，后端要求 ops:sku-review:edit；只读 list 不给必 403 的按钮 -->
          <el-button
            v-hasPermi="['ops:sku-review:edit']"
            type="primary"
            :loading="running"
            @click="run"
            >运行诊断</el-button
          >
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="SKU / 商品名 / 分类…"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="评审状态">
        <el-select
          v-model="statusFilter"
          clearable
          placeholder="全部"
          style="width: 140px"
          @change="search"
        >
          <el-option label="待评审" value="PENDING" />
          <el-option label="建议下架" value="RECOMMEND_DELIST" />
          <el-option label="已下架" value="DELISTED" />
          <el-option label="已保留" value="KEPT" />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="skuId"
          selectable
          :actions="rowActions"
          :action-width="220"
          actions-testid="sku-review"
          empty-text="暂无诊断数据，点击「运行诊断」生成"
          :csv="csvOptions"
          @action="onAction"
        >
          <el-table-column prop="skuId" label="SKU" width="110" class-name="col-text">
            <template #default="{ row }">
              <el-button v-if="canViewSku" link type="primary" @click="goSku(row)">
                {{ row.skuId }}
              </el-button>
              <span v-else>{{ row.skuId }}</span>
            </template>
          </el-table-column>
          <el-table-column
            prop="skuName"
            label="商品"
            min-width="140"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column
            label="分类"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ categoryLabel(row.category) }}</template>
          </el-table-column>
          <el-table-column
            label="动销表现"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="perfTag(row.performanceLevel)">{{
                perfLabel(row.performanceLevel)
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column
            prop="salesQty"
            label="销量(诊断窗口)"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            label="原价营收·窗口(元)"
            width="110"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ centsToYuanFixed(row.revenueCents) }}</template>
          </el-table-column>
          <el-table-column
            prop="stockDays"
            label="库存天数(库存/日均)"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ stockDaysText(row) }}</template>
          </el-table-column>
          <el-table-column
            label="评审状态"
            width="130"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="reviewTag(row.reviewStatus)">{{
                reviewLabel(row.reviewStatus)
              }}</el-tag>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>
  </el-card>
</template>

<script setup lang="ts">
import { centsToYuanFixed } from '@/utils/display';
import { computed, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { CircleCheck, CircleClose, Warning } from '@element-plus/icons-vue';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { displayLabel } from '@aicabinet/shared-dict';
import { useAuthStore } from '@/stores/auth';

type ReviewRow = {
  id: number;
  skuId: string;
  skuName: string;
  category?: string;
  reviewStatus: string;
  performanceLevel?: string;
  salesQty: number;
  revenueCents: number;
  stockDays?: number | null;
  actionType?: string;
  reason?: string;
  replaceSkuId?: string;
  updatedAt?: string | null;
};

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const canViewSku = computed(() => auth.hasPerm('ops:sku:list'));
const running = ref(false);
const batchLoading = ref<'delist' | 'keep' | ''>('');
const days = ref(30);
// 商品管理「选品诊断」行动作深链 ?keyword=SKU：首查前生效，定位到该 SKU 的诊断行
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
// 工作台下钻 ?status=PENDING：服务端 status 真筛选，计数与列表同口径
const statusFilter = ref(
  ['PENDING', 'RECOMMEND_DELIST', 'DELISTED', 'KEPT'].includes(
    typeof route.query.status === 'string' ? route.query.status.trim().toUpperCase() : ''
  )
    ? (route.query.status as string).trim().toUpperCase()
    : ''
);

/** 跳商品管理定位该 SKU：带 sale=ALL，否则已下架/禁售商品在默认「在售」页签里找不到 */
function goSku(row: ReviewRow) {
  void router.push({ path: '/skus', query: { keyword: row.skuId, sale: 'ALL' } });
}

function categoryLabel(code?: string | null) {
  if (!code) return '暂无';
  return displayLabel('category_code', code, code);
}

/** 关键词为纯前端过滤（接口无该参数）：过滤前移到取数处，与原 displayList 行为一致 */
function filterByKeyword(rows: ReviewRow[]): ReviewRow[] {
  const kw = keyword.value.trim().toLowerCase();
  if (!kw) return rows;
  return rows.filter(
    (row) =>
      String(row.skuId || '')
        .toLowerCase()
        .includes(kw) ||
      String(row.skuName || '')
        .toLowerCase()
        .includes(kw) ||
      String(row.category || '')
        .toLowerCase()
        .includes(kw) ||
      // 表格展示分类中文名：只搜编码时输中文分类名必落空
      categoryLabel(row.category).toLowerCase().includes(kw)
  );
}

/** 拉全量诊断行（后端无 q 参数）：按页循环到取满 total，带安全上限防死循环。 */
async function fetchAllReviewPages(): Promise<ReviewRow[]> {
  // 后端 listPage 把 size 钳到 100：这里按 100 请求，页数上限与之对齐；
  // 超上限必须明示失败，不能静默截断后拿不全的数据过滤/导出冒充全量。
  const size = 100;
  const maxPages = 100;
  const all: ReviewRow[] = [];
  for (let page = 0; page < maxPages; page += 1) {
    const q = new URLSearchParams({ page: String(page), size: String(size) });
    if (statusFilter.value) q.set('status', statusFilter.value);
    const data = await api.request<{ items: ReviewRow[]; total: number }>(
      AdminEndpoints.growthSkuReviewList(q)
    );
    const items = data.items || [];
    all.push(...items);
    const total = Number(data.total) || 0;
    if (!items.length || all.length >= total) return all;
    if (page === maxPages - 1) {
      throw new Error(
        `诊断行共 ${total} 条，超过前端全量拉取上限 ${size * maxPages} 条，请联系管理员缩小诊断范围`
      );
    }
  }
  return all;
}

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 / 刷新 / 导出 全部内建
const crud = useCrudTable<ReviewRow>({
  rowKey: (r) => r.skuId,
  fetchPage: async (params) => {
    // 🔴 后端 /sku-review 无 q 参数：原实现只过滤当前页 ⇒ 其它页的命中项永久不可达，
    // 且 total 会变成「本页过滤后条数」。改为拉全量 → 过滤 → 按页切片。
    const all = await fetchAllReviewPages();
    const filtered = filterByKeyword(all);
    const start = params.page * params.size;
    return { items: filtered.slice(start, start + params.size), total: filtered.length };
  }
});

watch(
  () => [route.query.keyword, route.query.status] as const,
  ([kw, st]) => {
    const next = typeof kw === 'string' ? kw : '';
    const nextStatus = ['PENDING', 'RECOMMEND_DELIST', 'DELISTED', 'KEPT'].includes(
      typeof st === 'string' ? st.trim().toUpperCase() : ''
    )
      ? (st as string).trim().toUpperCase()
      : '';
    if (next !== keyword.value || nextStatus !== statusFilter.value) {
      keyword.value = next;
      statusFilter.value = nextStatus;
      void crud.search();
    }
  }
);

const csvOptions: CrudCsvOptions = {
  filePrefix: '选品诊断',
  exportPerm: 'ops:sku-review:list',
  headers: [
    'SKU',
    '商品',
    '分类',
    '动销表现',
    '销量',
    '原价营收(元)',
    '库存天数',
    '评审状态',
    '建议',
    '原因',
    '替换SKU',
    '口径说明'
  ],
  toRows: (rows) =>
    rows.map((r) => [
      r.skuId,
      r.skuName,
      categoryLabel(r.category) === '暂无' ? '' : categoryLabel(r.category),
      perfLabel(r.performanceLevel),
      r.salesQty,
      centsToYuanFixed(r.revenueCents),
      r.stockDays ?? '无法估算（无销量）',
      reviewLabel(r.reviewStatus),
      actionLabel(r.actionType),
      r.reason || '',
      r.replaceSkuId || '',
      `诊断快照更新 ${r.updatedAt ? String(r.updatedAt).slice(0, 19).replace('T', ' ') : '未标注'}；销量/原价营收为诊断窗口值，库存天数=库存/(窗口销量/窗口自然日数)`
    ])
};

function rowActions(_row: ReviewRow): CrudRowAction[] {
  // 三个决策动作都会写库（下架即停售 SKU），后端要求 ops:sku-review:edit；
  // 只有 list 码的角色不该看到必 403 的按钮。
  const perm = 'ops:sku-review:edit';
  return [
    { key: 'recommend', label: '建议下架', icon: Warning, type: 'warning', perm },
    { key: 'keep', label: '保留', icon: CircleCheck, type: 'success', perm },
    { key: 'delist', label: '确认下架', icon: CircleClose, type: 'danger', perm }
  ];
}

function onAction({ key, row }: { key: string; row: ReviewRow }) {
  if (key === 'recommend') void decide(row, 'RECOMMEND_DELIST');
  else if (key === 'keep') void decide(row, 'KEEP');
  else if (key === 'delist') void confirmDelist(row);
}

function search() {
  void crud.search();
}

function resetFilters() {
  keyword.value = '';
  statusFilter.value = '';
  void crud.search();
}

async function run() {
  running.value = true;
  try {
    await api.request<ReviewRow[]>(AdminEndpoints.growthSkuReviewRun(days.value), 'POST');
    await crud.search();
    ElMessage.success(`诊断完成（近 ${days.value} 天窗口）`);
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '诊断失败');
  } finally {
    running.value = false;
  }
}

async function decide(row: ReviewRow, action: string) {
  if (action === 'RECOMMEND_DELIST') {
    // 建议下架会让采购建议排除该商品，不是无副作用的标记，须确认
    try {
      await ElMessageBox.confirm(
        `将「${row.skuName}」标为建议下架？采购建议将排除该商品，商品本身暂不停售。`,
        '建议下架',
        { type: 'warning', confirmButtonText: '确认建议下架' }
      );
    } catch {
      return;
    }
  }
  try {
    await api.request<ReviewRow>(AdminEndpoints.growthSkuReviewDecide(row.skuId), 'POST', {
      action
    });
    ElMessage.success(action === 'KEEP' ? '已保留' : '已建议下架');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败');
  }
}

async function confirmDelist(row: ReviewRow) {
  const { value } = await ElMessageBox.prompt(
    `确认下架「${row.skuName}」？商品将停止销售。可填建议替换 SKU（仅备注，不改柜内在售商品）。`,
    '确认下架',
    {
      confirmButtonText: '确认下架',
      cancelButtonText: '取消',
      inputPlaceholder: '建议替换 SKU（仅备注，不改在售商品）'
    }
  ).catch(() => ({ value: undefined as string | undefined }));
  if (value === undefined) return;
  try {
    await api.request<ReviewRow>(AdminEndpoints.growthSkuReviewDecide(row.skuId), 'POST', {
      action: 'DELIST',
      reason: '选品诊断确认下架',
      replaceSkuId: value.trim() || undefined
    });
    ElMessage.success('已下架');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败');
  }
}

async function batchDecide(action: 'DELIST' | 'KEEP') {
  const targets = crud.pickSelected(crud.items);
  if (!targets.length) {
    ElMessage.warning('请先勾选 SKU');
    return;
  }
  const label = action === 'KEEP' ? '保留' : '下架';
  let replaceSkuId: string | undefined;
  let reason = action === 'KEEP' ? '选品诊断批量保留' : '选品诊断批量下架';
  try {
    if (action === 'DELIST') {
      const { value } = await ElMessageBox.prompt(
        `确认批量下架 ${targets.length} 个 SKU？商品将停止销售。可填统一「建议替换」SKU（仅备注，不改柜内在售商品）。`,
        '批量下架',
        {
          confirmButtonText: '确认下架',
          cancelButtonText: '取消',
          inputPlaceholder: '建议替换 SKU（仅备注，不改在售商品）'
        }
      );
      replaceSkuId = value?.trim() || undefined;
    } else {
      await ElMessageBox.confirm(`确认批量保留 ${targets.length} 个 SKU？`, '批量保留', {
        type: 'warning'
      });
    }
  } catch {
    return;
  }
  batchLoading.value = action === 'KEEP' ? 'keep' : 'delist';
  try {
    const results = await Promise.allSettled(
      targets.map((row) =>
        api.request<ReviewRow>(AdminEndpoints.growthSkuReviewDecide(row.skuId), 'POST', {
          action,
          reason,
          replaceSkuId: action === 'DELIST' ? replaceSkuId : undefined
        })
      )
    );
    const ok = results.filter((r) => r.status === 'fulfilled').length;
    const fail = results.length - ok;
    const failedIds = targets
      .filter((_, idx) => results[idx].status === 'rejected')
      .map((r) => r.skuId);
    if (fail === 0) {
      ElMessage.success(`已批量${label} ${ok} 个`);
      crud.clearSelection();
    } else {
      const firstError = results.find((r) => r.status === 'rejected') as
        PromiseRejectedResult | undefined;
      const reasonText =
        firstError?.reason instanceof Error ? firstError.reason.message : '未知错误';
      // 失败时保留勾选供重试（成功行重跑会被后端状态机拒绝并计入失败明细）
      ElMessage.warning(
        `批量${label}完成：成功 ${ok}，失败 ${fail}（首个失败：${reasonText}）。勾选已保留，可重试`
      );
    }
    await crud.load();
    // load 会清选：把失败行勾选恢复回来供重试（成功行不再勾）
    if (failedIds.length) crud.selectedKeys = failedIds;
  } finally {
    batchLoading.value = '';
  }
}

/** 库存天数：null=有库存无销量无法估算（非暂无数据）；0=无库存且无销量。 */
function stockDaysText(row: ReviewRow) {
  if (row.stockDays == null) return '无法估算（无销量）';
  return String(row.stockDays);
}
function actionLabel(action?: string) {
  return (
    { RECOMMEND_DELIST: '建议下架', DELIST: '已下架', KEEP: '保留' }[action || ''] ||
    (action ? '未知建议' : '')
  );
}
function perfLabel(level?: string) {
  return displayLabel('sku_perf_level', level, '暂无');
}
function perfTag(level?: string) {
  return (
    {
      BEST_SELLER: 'success',
      NORMAL: 'primary',
      SLOW_MOVER: 'warning',
      NO_SALES: 'danger'
    }[level || ''] || 'info'
  );
}
function reviewLabel(status: string) {
  return displayLabel('sku_review_status', status, '暂无');
}
function reviewTag(status: string) {
  return (
    {
      PENDING: 'info',
      RECOMMEND_DELIST: 'warning',
      DELISTED: 'danger',
      KEPT: 'success'
    }[status] || 'info'
  );
}
</script>

<style scoped>
.link-cell {
  appearance: none;
  border: 0;
  padding: 0;
  margin: 0;
  background: transparent;
  color: var(--el-color-primary);
  cursor: pointer;
  font: inherit;
  font-weight: 650;
}
.link-cell:hover {
  text-decoration: underline;
}
</style>
