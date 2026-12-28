<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >菜单管理<HelpTip
                content="侧栏每一页挂一个权限码，但一个权限码可以被多页共用（见「侧栏页」列）：停用本行的菜单 C，共用它的全部侧栏页会一起隐藏。商户树只用于角色授权，不驱动小程序排版：定价/结算/争议/分析入口在「我的」，权限仍挂经营工具；采购入库与补货任务同一权限，勾选补货任务即可。"
                aria-label="菜单管理说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-radio-group v-model="scope" size="small" @change="applyFilters">
            <el-radio-button value="ops">运营侧栏</el-radio-button>
            <el-radio-button value="merchant">商户权限</el-radio-button>
            <el-radio-button value="all">全部</el-radio-button>
          </el-radio-group>
          <el-switch v-model="showInactive" active-text="含停用" @change="applyFilters" />
          <el-button v-hasPermi="['ops:rbac:menu:add']" type="primary" @click="openCreate()"
            >新增</el-button
          >
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent>
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="名称 / 权限标识 / 路由"
          @clear="applyFilters"
          @keyup.enter="applyFilters"
        />
      </el-form-item>
      <el-form-item label="类型" class="filter-item-sm">
        <el-select v-model="typeFilter" clearable placeholder="全部" @change="applyFilters">
          <el-option label="目录 M" value="M" />
          <el-option label="菜单 C" value="C" />
          <el-option label="按钮 F" value="F" />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="applyFilters">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="permissionId"
          selectable
          :actions="rowActions"
          empty-text="暂无菜单"
          :csv="csvOptions"
          default-expand-all
          :indent="22"
          :tree-props="{ children: 'children' }"
          class="menu-tree-table"
          @action="onMenuAction"
        >
          <el-table-column
            label="名称"
            min-width="200"
            class-name="col-tree"
            label-class-name="col-tree"
            align="left"
            header-align="left"
          >
            <template #default="{ row }">
              <strong class="name-only">{{ row.permName }}</strong>
            </template>
          </el-table-column>
          <el-table-column
            label="类型"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="typeTag(row.permType)" size="small">{{
                typeText(row.permType)
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="权限标识" min-width="200" class-name="col-text">
            <template #default="{ row }"
              ><span class="cell-id">{{ row.permCode }}</span></template
            >
          </el-table-column>
          <el-table-column label="路由" min-width="140" class-name="col-text">
            <template #default="{ row }">{{ row.path || '无' }}</template>
          </el-table-column>
          <el-table-column
            label="侧栏页"
            width="96"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                v-if="row.permType === 'C' && navCountOf(row.permCode) > 1"
                type="warning"
                size="small"
                effect="plain"
                >{{ navCountOf(row.permCode) }} 页共用</el-tag
              >
              <span v-else-if="row.permType === 'C' && navCountOf(row.permCode) === 1">1 页</span>
              <span v-else class="muted">—</span>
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
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" size="small">
                {{ displayLabel('merchant_status', row.status) }}
              </el-tag>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog
      v-model="dlg"
      :title="form.permissionId ? '编辑菜单' : '新增菜单'"
      class="dialog-wide"
      destroy-on-close
    >
      <el-form label-width="auto">
        <div class="form-group-title">基本信息</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="上级">
              <el-select
                v-model="form.parentId"
                filterable
                clearable
                placeholder="顶级"
                style="width: 100%"
              >
                <el-option :value="0" label="顶级目录" />
                <el-option
                  v-for="p in parentOptions"
                  :key="p.permissionId"
                  :value="p.permissionId"
                  :label="parentOptionLabel(p)"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="类型" required>
              <el-radio-group v-model="form.permType">
                <el-radio value="M">目录</el-radio>
                <el-radio value="C">菜单</el-radio>
                <el-radio value="F">按钮</el-radio>
              </el-radio-group>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="名称" required>
              <el-input v-model="form.permName" maxlength="64" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="权限标识" required>
              <el-input
                v-model="form.permCode"
                :disabled="!!form.permissionId"
                :placeholder="
                  scope === 'merchant'
                    ? '商户端权限标识，如 merchant:devices:list'
                    : '平台权限标识，如 ops:device:list'
                "
                maxlength="128"
              />
            </el-form-item>
          </el-col>
        </el-row>

        <div class="form-group-title">展示与顺序</div>
        <el-row :gutter="16">
          <el-col v-if="form.permType !== 'F'" :span="12">
            <el-form-item label="路由">
              <el-input v-model="form.path" placeholder="如 /devices" maxlength="128" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="排序">
              <el-input-number v-model="form.sortOrder" :min="0" :max="9999" style="width: 100%" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="状态">
              <el-radio-group v-model="form.status" :disabled="isBuiltInPerm">
                <el-radio value="ACTIVE">正常</el-radio>
                <el-radio value="INACTIVE">停用</el-radio>
              </el-radio-group>
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="dlg = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { Delete, EditPen, Plus, CircleCheck } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import { NAV_ITEMS } from '@/config/menu';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useAuthStore } from '@/stores/auth';
import { buildPermTree, flattenForParentSelect, type PermRow } from '@/utils/rbac-tree';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { displayLabel } from '@aicabinet/shared-dict';

type MenuScope = 'ops' | 'merchant' | 'all';

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const saving = ref(false);
const typeFilter = ref('');
const keyword = ref('');
/**
 * 侧栏页 → 权限码 的共用计数（MA-019）：一个 C 行可能同时驱动多个侧栏页，
 * 停用时影响面就是这里算出来的 N，运营必须能在树上看出来。
 */
const NAV_COUNT_BY_PERM = NAV_ITEMS.reduce<Record<string, number>>((acc, item) => {
  if (item.perm) acc[item.perm] = (acc[item.perm] || 0) + 1;
  return acc;
}, {});

function navCountOf(permCode?: string) {
  if (!permCode) return 0;
  return NAV_COUNT_BY_PERM[permCode] || 0;
}

const scope = ref<MenuScope>('ops');
const showInactive = ref(false);
const tree = ref<PermRow[]>([]);
const dlg = ref(false);
const form = ref({
  permissionId: null as number | null,
  parentId: 0 as number,
  permCode: '',
  permName: '',
  permType: 'C',
  path: '',
  sortOrder: 0,
  status: 'ACTIVE'
});

/**
 * 系统内置权限（后端更新/删除都有保护，不可停用）。
 * 🔴 前端同步禁用状态单选：否则运营能选「停用」并保存，点了才吃 400。
 */
const BUILT_IN_PERMS = [
  'ops:admin',
  'ops',
  'merchant',
  'ops:rbac:role',
  'ops:rbac:menu',
  'ops:rbac:assign'
];
const isBuiltInPerm = computed(() => BUILT_IN_PERMS.includes(form.value.permCode));

const depthMap = computed(() => {
  const map = new Map<number, number>();
  const walk = (nodes: PermRow[], depth: number) => {
    for (const n of nodes) {
      map.set(n.permissionId, depth);
      if (n.children?.length) walk(n.children, depth + 1);
    }
  };
  walk(tree.value, 0);
  return map;
});

const parentOptions = computed(() =>
  flattenForParentSelect(tree.value, form.value.permissionId || undefined).filter(
    (p) => p.permType === 'M' || p.permType === 'C'
  )
);

function typeText(t: string) {
  if (t === 'M') return '目录';
  if (t === 'C') return '菜单';
  if (t === 'F') return '按钮';
  return t;
}
function typeTag(t: string) {
  if (t === 'M') return 'warning';
  if (t === 'C') return 'success';
  return 'info';
}

function parentOptionLabel(p: PermRow) {
  const depth = depthMap.value.get(p.permissionId) ?? 0;
  return `${'· '.repeat(depth)}[${typeText(p.permType)}] ${p.permName} (${p.permCode})`;
}

function codeInScope(code: string, s: MenuScope): boolean {
  if (s === 'all') return true;
  if (s === 'ops') return code === 'ops' || code.startsWith('ops:');
  return code === 'merchant' || code.startsWith('merchant:');
}

function matchesKeyword(n: PermRow, q: string): boolean {
  if (!q) return true;
  return (
    n.permName.toLowerCase().includes(q) ||
    n.permCode.toLowerCase().includes(q) ||
    (n.path || '').toLowerCase().includes(q)
  );
}

function filterTree(
  nodes: PermRow[],
  type: string,
  inactive: boolean,
  s: MenuScope,
  q: string
): PermRow[] {
  const walk = (list: PermRow[]): PermRow[] =>
    list
      .map((n) => {
        if (!codeInScope(n.permCode, s)) return null;
        const children = n.children?.length ? walk(n.children) : [];
        const selfMatch = matchesKeyword(n, q);
        const typeOk = !type || n.permType === type || children.length > 0;
        const statusOk = inactive || n.status === 'ACTIVE' || children.length > 0;
        const keywordOk = !q || selfMatch || children.length > 0;
        if (typeOk && statusOk && keywordOk) {
          const keepSelf =
            (!type || n.permType === type) &&
            (inactive || n.status === 'ACTIVE') &&
            (!q || selfMatch || children.length > 0);
          // 关键词命中子孙时保留祖先作为骨架，即使祖先自身不匹配类型筛选
          if (keepSelf || children.length) {
            return { ...n, children };
          }
        }
        return null;
      })
      .filter(Boolean) as PermRow[];
  return walk(nodes);
}

const tableRows = computed(() => {
  const rows = filterTree(
    tree.value,
    typeFilter.value,
    showInactive.value,
    scope.value,
    keyword.value.trim().toLowerCase()
  );
  sortPermTreeInPlace(rows);
  return rows;
});

/** 同级按「排序」升序，相同则按 permissionId 升序 */
function sortPermTreeInPlace(nodes: PermRow[]) {
  nodes.sort(
    (a, b) =>
      (a.sortOrder ?? 0) - (b.sortOrder ?? 0) || (a.permissionId ?? 0) - (b.permissionId ?? 0)
  );
  for (const n of nodes) {
    if (n.children?.length) sortPermTreeInPlace(n.children);
  }
}

function flattenTableRows(nodes: PermRow[]): PermRow[] {
  const out: PermRow[] = [];
  const walk = (list: PermRow[]) => {
    for (const node of list) {
      out.push(node);
      if (node.children?.length) walk(node.children);
    }
  };
  walk(nodes);
  return out;
}

// 列表状态机统一交给 CrudTable：竞态 / 多选 / 空态 / 刷新 / CSV 导出全部内建（本页无表头排序）。
// 树形表全量渲染：取数后按 scope/类型/关键词/停用 客户端过滤，仅当顶层节点超过一页（50）时做
// 前端切片分页——子节点嵌套在根节点内，切片只切顶层，子树不会跨页断裂。
// 首查依赖路由 query 初始化筛选（autoLoad:false），onMounted 显式首查。
const crud = useCrudTable<PermRow>({
  rowKey: (r) => r.permissionId,
  pageSize: 50,
  autoLoad: false,
  fetchPage: async ({ page, size }) => {
    const flat = await api.request<PermRow[]>(AdminEndpoints.rbacPermissionsIncludeInactive, 'GET');
    tree.value = buildPermTree(flat);
    const roots = tableRows.value;
    return roots.length > size
      ? { items: roots.slice(page * size, page * size + size), total: roots.length }
      : { items: roots, total: roots.length };
  }
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '菜单',
  exportPerm: 'ops:rbac:menu:export',
  headers: ['名称', '类型', '权限标识', '路由', '排序', '状态'],
  toRows: () => {
    // 树形数据导出：CrudTable 只传入顶层行，这里回源整棵过滤后的树展平，
    // 勾选时按 selectedKeys 精确匹配（含子节点），未勾选导出全部（与原行为一致）
    const all = flattenTableRows(tableRows.value);
    const selected = crud.hasSelection ? new Set(crud.selectedKeys.map(String)) : null;
    const rows = selected ? all.filter((r) => selected.has(String(r.permissionId))) : all;
    return rows.map((row) => [
      row.permName,
      typeText(row.permType),
      row.permCode,
      row.path || '无',
      row.sortOrder ?? 0,
      displayLabel('merchant_status', row.status || 'ACTIVE')
    ]);
  }
};

function rowActions(row: PermRow): CrudRowAction[] {
  const acts: CrudRowAction[] = [
    { key: 'edit', label: '编辑', icon: EditPen, type: 'primary', perm: 'ops:rbac:menu:edit' }
  ];
  if (row.permType !== 'F') {
    acts.push({
      key: 'add',
      label: '新增',
      icon: Plus,
      type: 'success',
      perm: 'ops:rbac:menu:add'
    });
  }
  if (row.status === 'ACTIVE') {
    acts.push({
      key: 'remove',
      label: displayLabel('enable_status', 'INACTIVE'),
      icon: Delete,
      type: 'danger',
      overflow: true,
      perm: 'ops:rbac:menu:remove'
    });
  } else {
    acts.push({
      key: 'enable',
      label: displayLabel('enable_status', 'ACTIVE'),
      icon: CircleCheck,
      type: 'success',
      overflow: true,
      perm: 'ops:rbac:menu:edit'
    });
  }
  return acts;
}

function onMenuAction({ key, row }: { key: string; row: PermRow }) {
  if (key === 'edit') openEdit(row);
  else if (key === 'add') openCreate(row.permissionId);
  else if (key === 'remove') onRemove(row);
  else if (key === 'enable') onEnable(row);
}

function openCreate(parentId = 0) {
  let prefix = '';
  if (scope.value === 'merchant') prefix = 'merchant:';
  else if (scope.value === 'ops') prefix = 'ops:';
  form.value = {
    permissionId: null,
    parentId,
    permCode: prefix,
    permName: '',
    permType: 'C',
    path: '',
    sortOrder: 0,
    status: 'ACTIVE'
  };
  dlg.value = true;
}

function openEdit(row: PermRow) {
  form.value = {
    permissionId: row.permissionId,
    parentId: row.parentId || 0,
    permCode: row.permCode,
    permName: row.permName,
    permType: row.permType,
    path: row.path || '',
    sortOrder: row.sortOrder ?? 0,
    status: row.status || 'ACTIVE'
  };
  dlg.value = true;
}

async function save() {
  const f = form.value;
  if (!auth.hasPerm(f.permissionId ? 'ops:rbac:menu:edit' : 'ops:rbac:menu:add')) {
    return ElMessage.warning('当前账号无保存菜单的权限');
  }
  if (!f.permName.trim()) return ElMessage.warning('请填写名称');
  if (!f.permissionId && !f.permCode.trim()) return ElMessage.warning('请填写权限标识');
  saving.value = true;
  try {
    if (f.permissionId) {
      await api.request(AdminEndpoints.rbacPermission(f.permissionId), 'PUT', {
        parentId: f.parentId || 0,
        permName: f.permName.trim(),
        permType: f.permType,
        path: f.permType === 'F' ? null : f.path || null,
        sortOrder: f.sortOrder,
        status: f.status
      });
      ElMessage.success('已更新');
    } else {
      await api.request(AdminEndpoints.rbacPermissions, 'POST', {
        parentId: f.parentId || 0,
        permCode: f.permCode.trim(),
        permName: f.permName.trim(),
        permType: f.permType,
        path: f.permType === 'F' ? null : f.path || null,
        sortOrder: f.sortOrder,
        status: f.status
      });
      ElMessage.success('已创建');
    }
    dlg.value = false;
    await crud.load();
    await auth.refreshPermissions();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function onRemove(row: PermRow) {
  try {
    await ElMessageBox.confirm(
      `确认停用「${row.permName}」？停用后该权限码对用户失效（运营侧栏会隐藏对应项；商户端 API 亦不可用）。可在「含停用」中启用。`,
      '停用菜单',
      { type: 'warning' }
    );
    await api.request(AdminEndpoints.rbacPermission(row.permissionId), 'DELETE');
    ElMessage.success('已停用（勾选「含停用」可查看并启用）');
    showInactive.value = true;
    syncRouteQuery();
    await crud.load();
    await auth.refreshPermissions();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '停用失败'));
  }
}

async function onEnable(row: PermRow) {
  try {
    await ElMessageBox.confirm(`确认启用「${row.permName}」？`, '启用菜单', { type: 'info' });
    await api.request(AdminEndpoints.rbacPermission(row.permissionId), 'PUT', {
      parentId: row.parentId || 0,
      permName: row.permName,
      permType: row.permType,
      path: row.permType === 'F' ? null : row.path || null,
      sortOrder: row.sortOrder ?? 0,
      status: 'ACTIVE'
    });
    ElMessage.success('已启用');
    await crud.load();
    await auth.refreshPermissions();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '启用失败'));
  }
}

function parseScope(q: typeof route.query): MenuScope {
  const s = typeof q.scope === 'string' ? q.scope : '';
  if (s === 'merchant' || s === 'all' || s === 'ops') return s;
  // 兼容旧 query：opsOnly=0 表示全部
  if (q.opsOnly === '0') return 'all';
  return 'ops';
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (scope.value !== 'ops') query.scope = scope.value;
  if (typeFilter.value) query.type = typeFilter.value;
  if (keyword.value.trim()) query.q = keyword.value.trim();
  if (showInactive.value) query.inactive = '1';
  router.replace({ query });
}

/** 筛选条件变化：同步路由 query 并重查（page 重置到第 1 页） */
function applyFilters() {
  syncRouteQuery();
  void crud.search();
}

function resetFilters() {
  typeFilter.value = '';
  keyword.value = '';
  scope.value = 'ops';
  showInactive.value = false;
  applyFilters();
}

function applyRouteQuery() {
  let changed = false;
  const nextScope = parseScope(route.query);
  if (nextScope !== scope.value) {
    scope.value = nextScope;
    changed = true;
  }
  const qType = typeof route.query.type === 'string' ? route.query.type : '';
  if (qType !== typeFilter.value) {
    typeFilter.value = qType;
    changed = true;
  }
  const qKw = typeof route.query.q === 'string' ? route.query.q : '';
  if (qKw !== keyword.value) {
    keyword.value = qKw;
    changed = true;
  }
  const inactive = route.query.inactive === '1' || route.query.inactive === 'true';
  if (inactive !== showInactive.value) {
    showInactive.value = inactive;
    changed = true;
  }
  return changed;
}

/** 路由 query 变化（如前进/后退）→ 应用到筛选并重查；无实际变化不重复请求 */
function reloadFromRouteQuery() {
  if (applyRouteQuery()) void crud.search();
}

watch(
  () =>
    [
      route.query.scope,
      route.query.opsOnly,
      route.query.type,
      route.query.q,
      route.query.inactive
    ] as const,
  () => {
    reloadFromRouteQuery();
  }
);

onMounted(() => {
  // 首查依赖路由 query 初始化筛选（crud 为 autoLoad:false），此处显式首查
  applyRouteQuery();
  void crud.load();
});
onActivated(() => {
  reloadFromRouteQuery();
});
</script>

<style scoped>
.form-group-title {
  margin: var(--space-1) 0 var(--space-3);
  font-weight: 600;
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
.form-group-title:not(:first-child) {
  margin-top: var(--space-2);
  padding-top: var(--space-3);
  border-top: 1px solid var(--el-border-color-lighter);
}
.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.page-card-head__meta {
  min-width: 0;
  flex: 1;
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
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.45;
  max-width: 52rem;
}
.page-card-head__actions {
  display: flex;
  gap: var(--space-2);
  align-items: center;
  flex-wrap: wrap;
}
.name-only {
  font-weight: 650;
}
.cell-id {
  color: var(--el-text-color-secondary);
}
:deep(.menu-tree-table .el-table__cell) {
  vertical-align: middle;
}
:deep(.menu-tree-table .el-table__indent),
:deep(.menu-tree-table .el-table__placeholder),
:deep(.menu-tree-table .el-table__expand-icon) {
  display: inline-flex;
  align-items: center;
  vertical-align: middle;
  flex-shrink: 0;
}
:deep(.menu-tree-table .el-table__expand-icon) {
  height: 20px;
  line-height: 20px;
}
:deep(.menu-tree-table td.col-tree > .cell) {
  display: flex;
  align-items: center;
  flex-wrap: nowrap;
  gap: 0 2px;
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
  text-align: left !important;
  min-height: 24px;
}
</style>
