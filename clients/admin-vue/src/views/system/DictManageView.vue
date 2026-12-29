<template>
  <div class="page-fill dict-page">
    <div class="dict-split" :style="{ gridTemplateColumns: `${typesWidth}px 6px minmax(0, 1fr)` }">
      <section class="dict-col dict-col--types">
        <el-card class="page-card report-page dict-card" shadow="never">
          <template #header>
            <div class="page-card-head">
              <div class="page-card-head__meta">
                <div class="page-card-head__title">
                  <span class="title">字典类型</span>
                  <span class="hint">左侧选中后编辑右侧字典项</span>
                </div>
              </div>
              <div class="page-card-head__actions">
                <el-button
                  v-hasPermi="['ops:dict:edit']"
                  type="primary"
                  size="small"
                  @click="openType()"
                  >新增类型</el-button
                >
              </div>
            </div>
          </template>
          <el-input
            v-model="typeQuery"
            clearable
            placeholder="搜索类型 / 名称"
            class="type-search"
          />
          <div class="table-scroll dict-type-scroll">
            <div class="table-scroll-inner">
              <el-table
                ref="typeTableRef"
                v-loading="loadingTypes"
                :data="filteredTypes"
                highlight-current-row
                border
                class="report-table"
                empty-text=" "
                row-key="dictType"
                :default-sort="typeDefaultSort"
                @sort-change="onTypeSortChange"
                @current-change="onSelectType"
              >
                <template #empty>
                  <el-empty
                    v-if="typesHydrated && !loadingTypes"
                    :description="
                      typesLoadFailed ? '字典类型加载失败，请点刷新重试' : '暂无字典类型'
                    "
                    :image-size="64"
                  />
                </template>
                <el-table-column label="类型" min-width="150" class-name="col-text">
                  <template #default="{ row }">
                    <div>{{ row.dictName || '无' }}</div>
                    <div class="cell-id">{{ row.dictType }}</div>
                    <el-tag v-if="row.status !== 'ACTIVE'" size="small" type="info">已停用</el-tag>
                  </template>
                </el-table-column>
                <el-table-column
                  prop="itemCount"
                  label="项数"
                  width="56"
                  align="center"
                  class-name="col-status"
                  label-class-name="col-status"
                />
                <el-table-column
                  v-if="canEdit"
                  label="操作"
                  width="110"
                  class-name="col-action"
                  align="center"
                  fixed="right"
                >
                  <template #default="{ row }">
                    <el-button link type="primary" @click.stop="openType(row)">编辑</el-button>
                    <el-button link type="danger" @click.stop="removeType(row)">删除</el-button>
                  </template>
                </el-table-column>
              </el-table>
            </div>
          </div>
        </el-card>
      </section>
      <div class="dict-splitter" title="拖动调整宽度" @mousedown="startResize" />
      <section ref="detailColRef" class="dict-col dict-col--items">
        <el-card class="page-card report-page dict-card" shadow="never">
          <template #header>
            <div class="page-card-head">
              <div class="page-card-head__meta">
                <div class="page-card-head__title">
                  <span class="title">字典数据{{ selected ? ` · ${selected.dictName}` : '' }}</span>
                  <span class="hint">{{
                    selected ? `${crud.hydrated ? crud.total : 0} 项` : '请先选择左侧类型'
                  }}</span>
                </div>
              </div>
              <div class="page-card-head__actions">
                <!-- 导出 / 下载模板 / 导入已内建到 CrudTable 工具条；刷新为整页联动（类型 + 字典项 + 运行时字典），保留页头按钮并关闭 CrudTable 内建刷新 -->
                <el-button size="small" :loading="loadingTypes || crud.loading" @click="refreshAll"
                  >刷新</el-button
                >
                <el-button
                  v-hasPermi="['ops:dict:edit']"
                  type="primary"
                  size="small"
                  :disabled="!selected"
                  @click="openItem()"
                  >新增字典项</el-button
                >
              </div>
            </div>
          </template>
          <div v-if="searchNoMatch" class="dict-search-hint">
            左侧搜索无匹配类型；右侧仍显示原选中类型「{{ selected?.dictName }}」（{{
              selected?.dictType
            }}），请清空搜索或换词。
          </div>
          <div v-if="selected && selected.status !== 'ACTIVE'" class="dict-search-hint">
            该字典类型已停用：其下字典项不再下发到各端下拉/标签运行时，历史数据标签仍保留。
          </div>
          <el-form inline class="filter-bar" @submit.prevent="searchItems">
            <el-form-item label="关键词" class="filter-item-grow">
              <el-input
                v-model="itemKeyword"
                clearable
                placeholder="字典项标签 / 值 / 数据编号 / 备注"
                @keyup.enter="searchItems"
                @clear="searchItems"
              />
            </el-form-item>
            <el-form-item class="filter-item-actions">
              <el-button type="primary" @click="searchItems">查询</el-button>
              <el-button @click="resetItems">重置</el-button>
            </el-form-item>
          </el-form>
          <div class="table-scroll dict-item-scroll">
            <div class="table-scroll-inner">
              <CrudTable
                :table="crud"
                row-key="dictDataId"
                selectable
                :actions="canEdit ? rowActions : undefined"
                :action-width="120"
                actions-testid="dict-item"
                :empty-text="
                  !selected
                    ? '请先选择左侧字典类型'
                    : itemKeyword.trim()
                      ? `未找到与「${itemKeyword.trim()}」匹配的字典项，可清空关键词看全部`
                      : '暂无字典项'
                "
                sort-field-label="数据编号"
                :csv="csvOptions"
                :show-refresh="false"
                @action="onItemAction"
              >
                <el-table-column
                  prop="dictDataId"
                  label="数据编号"
                  width="80"
                  class-name="col-text"
                >
                  <template #default="{ row }">
                    <span class="cell-id">{{ row.dictDataId }}</span>
                  </template>
                </el-table-column>
                <el-table-column label="字典项" min-width="120" class-name="col-text">
                  <template #default="{ row }">{{ row.dictLabel || '无' }}</template>
                </el-table-column>
                <el-table-column label="值" min-width="100" class-name="col-text">
                  <template #default="{ row }">
                    <span class="cell-id">{{ row.dictValue }}</span>
                  </template>
                </el-table-column>
                <el-table-column
                  prop="sortOrder"
                  label="排序"
                  width="72"
                  align="center"
                  class-name="col-status"
                  label-class-name="col-status"
                />
                <el-table-column
                  label="状态"
                  width="88"
                  align="center"
                  class-name="col-status"
                  label-class-name="col-status"
                >
                  <template #default="{ row }">
                    <el-tag size="small" :type="row.status === 'ACTIVE' ? 'success' : 'info'">
                      {{ displayLabel('enable_status', row.status) }}
                    </el-tag>
                  </template>
                </el-table-column>
                <el-table-column label="备注" min-width="120" class-name="col-text">
                  <template #default="{ row }">{{ row.remark || '—' }}</template>
                </el-table-column>
              </CrudTable>
            </div>
          </div>
        </el-card>
      </section>
    </div>

    <el-dialog
      v-model="typeDlg"
      :title="
        typeForm.dictType && types.some((t) => t.dictType === typeForm.dictType)
          ? '编辑字典类型'
          : '新增字典类型'
      "
      width="480px"
    >
      <el-form label-width="auto">
        <el-form-item label="类型编码"
          ><el-input
            v-model="typeForm.dictType"
            :disabled="!!editingType"
            placeholder="如 order_status（英文编码）"
        /></el-form-item>
        <el-form-item label="类型名称"
          ><el-input v-model="typeForm.dictName" placeholder="中文名称"
        /></el-form-item>
        <el-form-item label="排序"
          ><el-input-number v-model="typeForm.sortOrder" :min="0"
        /></el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="typeForm.status"
            ><el-radio value="ACTIVE">启用</el-radio
            ><el-radio value="INACTIVE">停用</el-radio></el-radio-group
          >
        </el-form-item>
        <el-form-item label="备注"
          ><el-input v-model="typeForm.remark" type="textarea"
        /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="typeDlg = false">取消</el-button>
        <el-button v-hasPermi="['ops:dict:edit']" type="primary" :loading="saving" @click="saveType"
          >保存</el-button
        >
      </template>
    </el-dialog>

    <el-dialog v-model="itemDlg" :title="itemForm.dictDataId ? '编辑字典项' : '新增字典项'">
      <el-form label-width="auto">
        <el-form-item label="字典值"
          ><el-input
            v-model="itemForm.dictValue"
            :disabled="!!itemForm.dictDataId"
            placeholder="如 COMPLETED（英文枚举值）"
        /></el-form-item>
        <el-form-item label="显示标签"
          ><el-input v-model="itemForm.dictLabel" placeholder="中文标签"
        /></el-form-item>
        <el-form-item label="排序"
          ><el-input-number v-model="itemForm.sortOrder" :min="0"
        /></el-form-item>
        <el-form-item label="状态">
          <el-radio-group v-model="itemForm.status"
            ><el-radio value="ACTIVE">启用</el-radio
            ><el-radio value="INACTIVE">停用</el-radio></el-radio-group
          >
        </el-form-item>
        <el-form-item label="备注"
          ><el-input v-model="itemForm.remark" type="textarea"
        /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="itemDlg = false">取消</el-button>
        <el-button
          v-if="!itemForm.dictDataId"
          v-hasPermi="['ops:dict:edit']"
          :loading="saving"
          @click="saveItem(true)"
          >保存并继续</el-button
        >
        <el-button
          v-hasPermi="['ops:dict:edit']"
          type="primary"
          :loading="saving"
          @click="saveItem(false)"
          >保存</el-button
        >
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import {
  computed,
  nextTick,
  onActivated,
  onBeforeUnmount,
  onMounted,
  reactive,
  ref,
  watch
} from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox, type TableInstance } from 'element-plus';
import { Delete, Edit } from '@element-plus/icons-vue';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable, type CrudPageParams } from '@/composables/useCrudTable';
import { useIdColumnSort } from '@/composables/useIdColumnSort';
import { sortByPrimaryKey } from '@/utils/sort-by-pk';
import { loadRuntimeDict } from '@/stores/dict-runtime';
import { useAuthStore } from '@/stores/auth';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { displayLabel } from '@aicabinet/shared-dict';

interface DictTypeRow {
  dictType: string;
  dictName: string;
  status: string;
  remark?: string;
  sortOrder: number;
  itemCount: number;
}

interface DictItemRow {
  dictDataId: number;
  dictType: string;
  dictValue: string;
  dictLabel: string;
  sortOrder: number;
  status: string;
  remark?: string;
}

const TYPES_WIDTH_KEY = 'admin_dict_types_width';
const TYPES_WIDTH_MIN = 260;
const TYPES_WIDTH_MAX = 640;

function readTypesWidth(): number {
  const n = Number(localStorage.getItem(TYPES_WIDTH_KEY) || '');
  if (Number.isFinite(n) && n >= TYPES_WIDTH_MIN && n <= TYPES_WIDTH_MAX) return Math.round(n);
  return 360;
}

const auth = useAuthStore();
const canEdit = computed(() => auth.hasPerm('ops:dict:edit'));
const {
  defaultSort: typeDefaultSort,
  onSortChange: onTypeSortChange,
  sortById: sortTypesById
} = useIdColumnSort<DictTypeRow>('dictType');
// 左侧类型表为主从联动小表（highlight-current-row + setCurrentRow 恢复选中），保留原有实现；
// 右侧字典项主列表的状态机统一交给 CrudTable（见下方 crud）。

const loadingTypes = ref(false);
const typesHydrated = ref(false);
const typesLoadFailed = ref(false);
const saving = ref(false);
const types = ref<DictTypeRow[]>([]);
const selected = ref<DictTypeRow | null>(null);
const typeTableRef = ref<TableInstance | null>(null);
const detailColRef = ref<HTMLElement | null>(null);
const route = useRoute();
const router = useRouter();
const typeQuery = ref('');
const itemKeyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
const typeDlg = ref(false);
const itemDlg = ref(false);
const editingType = ref(false);
const typesWidth = ref(readTypesWidth());
const typeForm = reactive({
  dictType: '',
  dictName: '',
  status: 'ACTIVE',
  remark: '',
  sortOrder: 0
});
const itemForm = reactive({
  dictDataId: 0,
  dictValue: '',
  dictLabel: '',
  status: 'ACTIVE',
  remark: '',
  sortOrder: 0
});
/** 刷新左侧表时忽略 current-change(null)，避免跳到别的类型 */
let suppressTypeClear = false;

const filteredTypes = computed(() => {
  const q = typeQuery.value.trim().toLowerCase();
  const list = q
    ? types.value.filter(
        (row) => row.dictType.toLowerCase().includes(q) || row.dictName.toLowerCase().includes(q)
      )
    : types.value;
  return sortTypesById(list);
});

const searchNoMatch = computed(
  () =>
    typesHydrated.value &&
    !!typeQuery.value.trim() &&
    filteredTypes.value.length === 0 &&
    !!selected.value
);

/** OBS-009：左侧搜索后若当前选中不在结果中，自动切到首项 */
watch(filteredTypes, async (list) => {
  if (!typesHydrated.value || !typeQuery.value.trim() || !list.length) return;
  const cur = selected.value?.dictType;
  if (cur && list.some((t) => t.dictType === cur)) return;
  const first = list[0];
  onSelectType(first);
  await nextTick();
  typeTableRef.value?.setCurrentRow?.(first);
});

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建。
// autoLoad 关闭原因：首查依赖左侧选中类型（含路由 type 参数恢复）后触发，onMounted 里选中类型时显式首查。
const crud = useCrudTable<DictItemRow>({
  rowKey: (r) => r.dictDataId,
  fetchPage: fetchItemsPage,
  sort: { prop: 'dictDataId', mode: 'server' },
  // 字典项量级小，默认 50（一页上限）尽量一页展示完，最接近原「整表一次渲染」
  pageSize: 50
});

// 本页无服务端分页：fetchPage 按选中类型拉全量字典项 → 按数据编号排序 → 前端切片成一页；
// 未选类型时返回空页（右侧空态提示「请先选择左侧字典类型」）。
async function fetchItemsPage(params: CrudPageParams) {
  if (!selected.value) return { items: [], total: 0 };
  const list = await api.request<DictItemRow[]>(
    AdminEndpoints.dictItems(selected.value.dictType),
    'GET'
  );
  const kw = itemKeyword.value.trim().toLowerCase();
  const filtered = kw
    ? (list || []).filter((row) =>
        [row.dictDataId, row.dictLabel, row.dictValue, row.remark].some((x) =>
          String(x || '')
            .toLowerCase()
            .includes(kw)
        )
      )
    : list || [];
  const sorted = sortByPrimaryKey(filtered, 'dictDataId', params.sortDir ?? 'asc');
  const start = params.page * params.size;
  return { items: sorted.slice(start, start + params.size), total: sorted.length };
}

const statusByLabel: Record<string, string> = {
  启用: 'ACTIVE',
  停用: 'INACTIVE',
  ACTIVE: 'ACTIVE',
  INACTIVE: 'INACTIVE'
};

const csvOptions: CrudCsvOptions = {
  filePrefix: '字典项',
  exportPerm: 'ops:dict:export',
  importPerm: 'ops:dict:import',
  headers: ['值', '标签', '排序', '状态'],
  templateSample: ['DEMO', '示例标签', '0', displayLabel('enable_status', 'ACTIVE')],
  toRows: (rows) =>
    rows.map((row) => [
      row.dictValue,
      row.dictLabel,
      row.sortOrder,
      displayLabel('enable_status', row.status || 'ACTIVE')
    ]),
  onImportRows: async (rows) => {
    if (!selected.value) throw new Error('请先选择字典类型');
    let ok = 0;
    const failures: string[] = [];
    const t = encodeURIComponent(selected.value.dictType);
    for (const row of rows) {
      const dictValue = (row['值'] || row.dictValue || '').trim();
      const dictLabel = (row['标签'] || row.dictLabel || '').trim();
      if (!dictValue || !dictLabel) {
        failures.push(`${dictValue || '(空值)'}：值或标签为空，已跳过`);
        continue;
      }
      const sortRaw = (row['排序'] || row.sortOrder || '0').trim();
      const sortOrder = Number(sortRaw);
      const statusRaw = (row['状态'] || row.status || '').trim();
      if (!Number.isInteger(sortOrder) || sortOrder < 0) {
        failures.push(`${dictValue}：排序须为非负整数（当前 ${sortRaw}）`);
        continue;
      }
      if (statusRaw && !statusByLabel[statusRaw]) {
        failures.push(`${dictValue}：状态只能是启用/停用（当前 ${statusRaw}）`);
        continue;
      }
      // 🔴 逐行隔离：原实现中途失败就整批抛错 ⇒ 已写字典项不报、列表也不刷新
      try {
        await api.request(AdminEndpoints.dictItems(t), 'POST', {
          dictValue,
          dictLabel,
          sortOrder,
          // 状态留空时不传：存量项保持原状态（已停用不被导入悄悄启用），新建后端默认启用
          ...(statusRaw ? { status: statusByLabel[statusRaw] } : {})
          // remark 不传：导入文件无备注列，不得清掉存量备注
        });
        ok++;
      } catch (e) {
        failures.push(`${dictValue}：${e instanceof Error ? e.message : '导入失败'}`);
      }
    }
    crud.clearSelection();
    await Promise.all([crud.load(), loadTypes(), loadRuntimeDict()]);
    if (failures.length) {
      ElMessage.warning(
        `已导入 ${ok} 条；${failures.length} 条失败（${failures.slice(0, 3).join('；')}${
          failures.length > 3 ? ' 等' : ''
        }）`
      );
    }
    return ok;
  }
};

function rowActions(_row: DictItemRow): CrudRowAction[] {
  return [
    { key: 'edit', label: '编辑', icon: Edit, type: 'primary', perm: 'ops:dict:edit' },
    { key: 'delete', label: '删除', icon: Delete, type: 'danger', perm: 'ops:dict:edit' }
  ];
}

function onItemAction({ key, row }: { key: string; row: DictItemRow }) {
  if (key === 'edit') openItem(row);
  else if (key === 'delete') void removeItem(row);
}

async function loadTypes() {
  loadingTypes.value = true;
  const keepType = selected.value?.dictType;
  suppressTypeClear = true;
  try {
    types.value = await api.request<DictTypeRow[]>(AdminEndpoints.dicts, 'GET');
    typesLoadFailed.value = false;
    if (keepType) {
      const hit = types.value.find((t) => t.dictType === keepType) || null;
      selected.value = hit;
      await nextTick();
      if (hit) typeTableRef.value?.setCurrentRow?.(hit);
    }
  } catch (e) {
    typesLoadFailed.value = true;
    ElMessage.error(e instanceof Error ? e.message : '加载失败');
  } finally {
    typesHydrated.value = true;
    loadingTypes.value = false;
    // 等表格 current-change(null) 冒完再解除
    await nextTick();
    suppressTypeClear = false;
  }
}

/** 列表 + 运行时字典一并刷新，使其他页下拉立即按 ACTIVE 项更新 */
async function refreshAll() {
  await Promise.all([
    loadTypes(),
    selected.value ? crud.load() : Promise.resolve(),
    loadRuntimeDict()
  ]);
  if (!typesLoadFailed.value) ElMessage.success('已刷新字典');
  else ElMessage.warning('刷新未完成：字典类型加载失败，页面仍是旧数据');
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (selected.value?.dictType) query.type = selected.value.dictType;
  if (itemKeyword.value.trim()) query.keyword = itemKeyword.value.trim();
  router.replace({ query });
}

function searchItems() {
  syncRouteQuery();
  void crud.search();
}

function resetItems() {
  itemKeyword.value = '';
  searchItems();
}

function scrollDetailIntoViewIfStacked() {
  // 仅在极窄叠栏时滚到右侧；与样式断点 720px 对齐
  if (typeof globalThis === 'undefined' || !globalThis.matchMedia('(max-width: 720px)').matches)
    return;
  void nextTick(() => {
    const el = detailColRef.value as HTMLElement | null;
    el?.scrollIntoView?.({ behavior: 'smooth', block: 'start' });
  });
}

function onSelectType(row: DictTypeRow | null, opts?: { sync?: boolean }) {
  if (!row) {
    if (suppressTypeClear) return;
    selected.value = null;
    crud.clearSelection();
    void crud.search(); // 未选类型：fetchPage 返回空页，右侧随之清空
    if (opts?.sync !== false) syncRouteQuery();
    return;
  }
  if (selected.value?.dictType === row.dictType) {
    // 刷新后 setCurrentRow 可能再次触发；勿重复滚屏
    selected.value = row;
    return;
  }
  selected.value = row;
  crud.clearSelection();
  void crud.search(); // 切换类型从第 1 页重新拉取
  if (opts?.sync !== false) syncRouteQuery();
  scrollDetailIntoViewIfStacked();
}

function applyRouteQuery() {
  const qType = typeof route.query.type === 'string' ? route.query.type : '';
  if (!qType) return false;
  if (selected.value?.dictType === qType) return false;
  const hit = types.value.find((t) => t.dictType === qType);
  if (hit) {
    onSelectType(hit, { sync: false });
    void nextTick(() => typeTableRef.value?.setCurrentRow?.(hit));
    return true;
  }
  return false;
}

async function reloadFromRouteQuery() {
  if (!types.value.length) await loadTypes();
  if (!applyRouteQuery() && !selected.value && types.value.length) {
    onSelectType(types.value[0]);
    void nextTick(() => typeTableRef.value?.setCurrentRow?.(types.value[0]));
  }
}

function openType(row?: DictTypeRow) {
  editingType.value = !!row;
  typeForm.dictType = row?.dictType || '';
  typeForm.dictName = row?.dictName || '';
  typeForm.status = row?.status || 'ACTIVE';
  typeForm.remark = row?.remark || '';
  typeForm.sortOrder = row?.sortOrder ?? types.value.length + 1;
  typeDlg.value = true;
}

function openItem(row?: DictItemRow) {
  itemForm.dictDataId = row?.dictDataId || 0;
  itemForm.dictValue = row?.dictValue || '';
  itemForm.dictLabel = row?.dictLabel || '';
  itemForm.status = row?.status || 'ACTIVE';
  itemForm.remark = row?.remark || '';
  itemForm.sortOrder = row?.sortOrder ?? crud.total + 1;
  itemDlg.value = true;
}

function resetItemFormForContinue() {
  itemForm.dictDataId = 0;
  itemForm.dictValue = '';
  itemForm.dictLabel = '';
  itemForm.status = 'ACTIVE';
  itemForm.remark = '';
  itemForm.sortOrder = crud.total + 1;
}

async function saveType() {
  saving.value = true;
  try {
    await api.request(AdminEndpoints.dictTypes, 'POST', { ...typeForm });
    ElMessage.success('已保存');
    typeDlg.value = false;
    await loadTypes();
    await loadRuntimeDict();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function saveItem(continueAdd = false) {
  if (!selected.value) return;
  saving.value = true;
  try {
    const body = {
      dictValue: itemForm.dictValue,
      dictLabel: itemForm.dictLabel,
      status: itemForm.status,
      remark: itemForm.remark,
      sortOrder: itemForm.sortOrder
    };
    const t = encodeURIComponent(selected.value.dictType);
    const isEdit = !!itemForm.dictDataId;
    if (isEdit) {
      await api.request(AdminEndpoints.dictItem(t, itemForm.dictDataId), 'PUT', body);
    } else {
      await api.request(AdminEndpoints.dictItems(t), 'POST', body);
    }
    ElMessage.success('已保存');
    await Promise.all([crud.load(), loadTypes(), loadRuntimeDict()]);
    if (!isEdit && continueAdd) {
      resetItemFormForContinue();
      itemDlg.value = true;
    } else {
      itemDlg.value = false;
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function removeItem(row: DictItemRow) {
  try {
    await ElMessageBox.confirm(
      `确认删除字典项「${row.dictLabel}」（${row.dictValue}）？代码内置项不可删除（请改停用）；自定义项删除后历史数据将失去该标签。`,
      '删除确认'
    );
    await api.request(AdminEndpoints.dictItemById(row.dictDataId), 'DELETE');
    ElMessage.success('已删除');
    await Promise.all([crud.load(), loadTypes(), loadRuntimeDict()]);
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '删除失败'));
  }
}

async function removeType(row: DictTypeRow) {
  const count = row.itemCount ?? 0;
  try {
    await ElMessageBox.confirm(
      count > 0
        ? `确认删除字典类型「${row.dictName}」？将同时删除其下 ${count} 个字典项。`
        : `确认删除字典类型「${row.dictName}」？`,
      '删除字典类型',
      { type: 'warning', confirmButtonText: '删除' }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.dictType(row.dictType), 'DELETE');
    ElMessage.success('已删除');
    if (selected.value?.dictType === row.dictType) {
      selected.value = null;
      void crud.search(); // 右侧清空为空页
    }
    await Promise.all([loadTypes(), loadRuntimeDict()]);
  } catch (e: unknown) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败');
  }
}

function startResize(ev: MouseEvent) {
  ev.preventDefault();
  const startX = ev.clientX;
  const startW = typesWidth.value;
  const onMove = (e: MouseEvent) => {
    const next = Math.min(
      TYPES_WIDTH_MAX,
      Math.max(TYPES_WIDTH_MIN, startW + (e.clientX - startX))
    );
    typesWidth.value = next;
  };
  const onUp = () => {
    localStorage.setItem(TYPES_WIDTH_KEY, String(typesWidth.value));
    globalThis.removeEventListener('mousemove', onMove);
    globalThis.removeEventListener('mouseup', onUp);
    document.body.style.cursor = '';
    document.body.style.userSelect = '';
  };
  document.body.style.cursor = 'col-resize';
  document.body.style.userSelect = 'none';
  globalThis.addEventListener('mousemove', onMove);
  globalThis.addEventListener('mouseup', onUp);
}

watch(
  () => [route.query.type, route.query.keyword] as const,
  () => {
    const next = typeof route.query.keyword === 'string' ? route.query.keyword : '';
    const kwChanged = next !== itemKeyword.value;
    if (kwChanged) itemKeyword.value = next;
    void reloadFromRouteQuery().then(() => {
      if (kwChanged && selected.value) void crud.search();
    });
  }
);

onMounted(async () => {
  // crud 关闭了 autoLoad：先等左侧类型加载并按路由参数选中后，onSelectType 内 crud.search() 完成首查
  await loadTypes();
  if (!applyRouteQuery() && types.value.length) {
    onSelectType(types.value[0]);
    await nextTick();
    typeTableRef.value?.setCurrentRow?.(types.value[0]);
  }
});
onActivated(() => {
  void reloadFromRouteQuery();
});
onBeforeUnmount(() => {
  document.body.style.cursor = '';
  document.body.style.userSelect = '';
});
</script>

<style scoped>
/* 固定双栏：不依赖 el-col md 断点，窗口缩小仍并排，避免右侧被挤到下方 */
/* 双栏独立滚动：左右各自纵向滚动，表头随栏固定（非吸顶），白底完整 */
.dict-search-hint {
  margin: 0 0 var(--space-3);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--el-color-warning-light-5);
  border-radius: var(--el-border-radius-base);
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning-dark-2);
  font-size: 12px;
  line-height: 1.6;
}
.dict-page {
  display: flex;
  flex-direction: column;
  height: 100%;
  min-height: 0;
  overflow: hidden;
}
.dict-split {
  flex: 1 1 auto;
  min-height: 0;
  height: 100%;
  display: grid;
  gap: 0 10px;
  align-items: stretch;
}
.dict-splitter {
  width: 6px;
  margin: 0 -2px;
  cursor: col-resize;
  border-radius: 4px;
  background: transparent;
  position: relative;
  z-index: 2;
  align-self: stretch;
}
.dict-splitter::after {
  content: '';
  position: absolute;
  top: 12%;
  bottom: 12%;
  left: 2px;
  width: 2px;
  border-radius: 1px;
  background: var(--layout-border, #ebeef5);
}
.dict-splitter:hover::after,
.dict-splitter:active::after {
  background: var(--el-color-primary);
}
.dict-col {
  display: flex;
  flex-direction: column;
  min-width: 0;
  min-height: 0;
  height: 100%;
}
.dict-card {
  flex: 1 1 auto;
  height: 100%;
  min-height: 0;
  display: flex;
  flex-direction: column;
  margin-bottom: 0;
}
/* 表头随栏自然固定，不做吸顶 */
.dict-card :deep(.el-card__header) {
  flex-shrink: 0;
  position: static !important;
  background: var(--layout-card);
}
.dict-card :deep(.el-card__body) {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow: hidden;
  background: var(--layout-card);
}
.type-search {
  flex-shrink: 0;
  margin-bottom: var(--space-3);
}
.dict-type-scroll,
.dict-item-scroll {
  flex: 1 1 auto;
  min-height: 0;
  display: flex;
  flex-direction: column;
  overflow-y: auto !important;
  overflow-x: hidden !important;
}
.dict-type-scroll .table-scroll-inner,
.dict-item-scroll .table-scroll-inner {
  flex: 1;
  min-height: 0;
  height: auto;
}
.dict-type-scroll :deep(.el-table),
.dict-item-scroll :deep(.el-table) {
  height: auto !important;
  max-height: none !important;
}
.dict-type-scroll :deep(.el-table__inner-wrapper),
.dict-item-scroll :deep(.el-table__inner-wrapper) {
  height: auto !important;
  display: block !important;
}
.dict-type-scroll :deep(.el-table__body-wrapper),
.dict-item-scroll :deep(.el-table__body-wrapper) {
  height: auto !important;
  max-height: none !important;
}
@media (max-width: 720px) {
  .dict-page {
    height: auto;
    overflow: auto;
  }
  .dict-split {
    grid-template-columns: 1fr !important;
    height: auto;
    gap: var(--space-4);
  }
  .dict-splitter {
    display: none;
  }
  .dict-col,
  .dict-card {
    height: auto;
  }
  .dict-col--types {
    max-height: min(42vh, 360px);
  }
  .dict-col--items {
    min-height: 360px;
  }
  .dict-type-scroll {
    min-height: 180px;
  }
  .dict-item-scroll {
    min-height: 280px;
  }
}

.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.page-card-head__meta {
  min-width: 0;
}
.page-card-head__title {
  display: flex;
  flex-direction: column;
  gap: 2px;
}
.title {
  font-weight: 600;
  font-size: var(--admin-font-size-title);
}
.hint {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.35;
}
.page-card-head__actions {
  display: flex;
  gap: var(--space-2);
  align-items: center;
  flex-wrap: wrap;
}
</style>
