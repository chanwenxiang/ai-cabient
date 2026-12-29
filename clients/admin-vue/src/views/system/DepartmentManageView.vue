<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >部门管理<HelpTip
                content="组织树 + 成员；审批可按部门指派。交易数据范围仍在「运营账号」里配商户/货柜。"
                aria-label="部门管理说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-hasPermi="['ops:dept:edit']"
            :disabled="!crud.hasSelection || crud.loading || crud.loadFailed || batchSaving"
            @click="batchSetStatus('ACTIVE')"
            >批量启用</el-button
          >
          <el-button
            v-hasPermi="['ops:dept:edit']"
            :disabled="!crud.hasSelection || crud.loading || crud.loadFailed || batchSaving"
            @click="batchSetStatus('INACTIVE')"
            >批量停用</el-button
          >
          <el-button
            v-hasPermi="['ops:dept:edit']"
            type="primary"
            :disabled="crud.loading || crud.loadFailed"
            @click="openDept()"
            >新增部门</el-button
          >
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="部门编码 / 名称 / 上级 / 备注"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="deptId"
          selectable
          :actions="rowActions"
          :action-width="200"
          actions-testid="dept"
          :empty-text="
            keyword.trim()
              ? `未找到与「${keyword.trim()}」匹配的部门，可清空关键词看全部`
              : '暂无部门'
          "
          @action="onAction"
        >
          <el-table-column
            prop="deptKey"
            label="编码"
            width="120"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column
            prop="deptName"
            label="名称"
            min-width="120"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column
            label="上级"
            min-width="120"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ parentName(row.parentId) }}</template>
          </el-table-column>
          <el-table-column
            prop="memberCount"
            label="成员数"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            prop="sortOrder"
            label="排序"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            label="状态"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" size="small">
                {{ displayLabel('enable_status', row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            prop="remark"
            label="备注"
            min-width="160"
            class-name="col-text"
            label-class-name="col-text"
          />
        </CrudTable>
      </div>
    </div>
  </el-card>

  <el-dialog v-model="deptDlg" :title="deptForm.deptId ? '编辑部门' : '新增部门'" destroy-on-close>
    <InlineNotice
      v-if="crud.loading || crud.loadFailed"
      type="warning"
      :closable="false"
      show-icon
      title="部门列表尚未加载完成或加载失败，上级部门选项可能不全；请关闭后刷新列表再保存。"
      style="margin-bottom: 12px"
    />
    <el-form label-width="auto">
      <el-form-item label="编码" required>
        <el-input
          v-model="deptForm.deptKey"
          :disabled="!!deptForm.deptId"
          placeholder="如 FINANCE"
        />
      </el-form-item>
      <el-form-item label="名称" required>
        <el-input v-model="deptForm.deptName" placeholder="如 财务部" />
      </el-form-item>
      <el-form-item label="上级部门">
        <el-select
          v-model="deptForm.parentId"
          clearable
          placeholder="无（根部门）"
          style="width: 100%"
        >
          <el-option
            v-for="d in parentOptions"
            :key="d.deptId"
            :label="`${d.deptName} (${d.deptKey})`"
            :value="d.deptId"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="排序">
        <el-input-number v-model="deptForm.sortOrder" :min="0" :max="9999" />
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="deptForm.status" style="width: 100%">
          <el-option value="ACTIVE" :label="displayLabel('enable_status', 'ACTIVE')" />
          <el-option value="INACTIVE" :label="displayLabel('enable_status', 'INACTIVE')" />
        </el-select>
      </el-form-item>
      <el-form-item label="备注">
        <el-input v-model="deptForm.remark" type="textarea" :rows="2" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="deptDlg = false">取消</el-button>
      <el-button
        type="primary"
        :loading="savingDept"
        :disabled="crud.loading || crud.loadFailed"
        @click="saveDept"
        >保存</el-button
      >
    </template>
  </el-dialog>

  <el-dialog
    v-model="memberDlg"
    :title="`部门成员 · ${memberDept?.deptName || ''}`"
    class="dialog-wide"
    destroy-on-close
  >
    <div class="cell-hint" style="margin-bottom: 12px">
      左侧勾选运营账号，点中间箭头加入右侧部门成员（可多选）
    </div>
    <InlineNotice
      v-if="memberLoadState === 'failed'"
      type="error"
      :closable="false"
      show-icon
      :title="`部门成员加载失败：${memberLoadError || '请重试'}。为防误清空成员，加载成功前不可保存。`"
      style="margin-bottom: 12px"
    >
      <el-button
        link
        type="primary"
        :disabled="!memberDept"
        @click="memberDept && openMembers(memberDept)"
      >
        重新加载
      </el-button>
    </InlineNotice>
    <div v-loading="memberLoadState === 'loading'" class="member-transfer-wrap">
      <el-transfer
        v-model="memberUserIds"
        :disabled="memberLoadState !== 'ready'"
        filterable
        :data="transferData"
        :titles="['可选账号', '部门成员']"
        :button-texts="['移除', '加入']"
        :props="{ key: 'key', label: 'label' }"
        filter-placeholder="搜索姓名 / 手机号"
      />
    </div>
    <template #footer>
      <el-button @click="memberDlg = false">取消</el-button>
      <el-button
        type="primary"
        :loading="savingMembers"
        :disabled="memberLoadState !== 'ready'"
        @click="saveMembers"
        >保存</el-button
      >
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import InlineNotice from '@/components/InlineNotice.vue';
import { computed, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Delete, Edit, User } from '@element-plus/icons-vue';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import { displayLabel } from '@aicabinet/shared-dict';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable, type CrudPageParams } from '@/composables/useCrudTable';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { useAuthStore } from '@/stores/auth';

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');

interface DeptRow {
  deptId: number;
  deptKey: string;
  deptName: string;
  parentId?: number | null;
  sortOrder: number;
  status: string;
  remark?: string;
  memberCount: number;
}

interface OperatorRow {
  userId: number;
  name?: string;
  phoneNumber?: string;
  status?: string;
  /** OPERATOR / CONSUMER；勿用 userId 区间猜测 */
  accountType?: string;
}

interface TransferItem {
  key: number;
  label: string;
  disabled?: boolean;
}

const deptDlg = ref(false);
const savingDept = ref(false);
const deptForm = reactive({
  deptId: null as number | null,
  deptKey: '',
  deptName: '',
  parentId: null as number | null,
  sortOrder: 0,
  status: 'ACTIVE',
  remark: ''
});

// 全量部门列表（接口一次返回整棵部门表，无服务端分页）；
// 「上级」名称与上级选项须跨页查找，故单独留存，分页只影响表格展示切片。
const allDepts = ref<DeptRow[]>([]);

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 / 刷新 全部内建
const crud = useCrudTable<DeptRow>({
  rowKey: (r) => r.deptId,
  fetchPage: fetchDeptPage,
  // 部门量级小，默认 50（一页上限）尽量一页展示完，最接近原「整表一次渲染」
  pageSize: 50
});

// 本页无服务端分页：fetchPage 拉全量部门 → 前端切片成一页；全量另存 allDepts 供上级名称/选项跨页取用
async function fetchDeptPage(params: CrudPageParams) {
  const list = (await api.request<DeptRow[]>(AdminEndpoints.departments, 'GET')) || [];
  allDepts.value = list;
  const kw = keyword.value.trim().toLowerCase();
  const filtered = kw
    ? list.filter((row) =>
        [row.deptId, row.deptKey, row.deptName, row.remark, parentNameOf(list, row.parentId)].some(
          (x) =>
            String(x || '')
              .toLowerCase()
              .includes(kw)
        )
      )
    : list;
  const start = params.page * params.size;
  return { items: filtered.slice(start, start + params.size), total: filtered.length };
}

function parentNameOf(list: DeptRow[], parentId?: number | null) {
  if (parentId == null) return '';
  return list.find((d) => d.deptId === parentId)?.deptName || String(parentId);
}

function search() {
  void router.replace({
    query: keyword.value.trim() ? { keyword: keyword.value.trim() } : {}
  });
  void crud.search();
}

function reset() {
  keyword.value = '';
  search();
}

watch(
  () => route.query.keyword,
  () => {
    const next = typeof route.query.keyword === 'string' ? route.query.keyword : '';
    if (next === keyword.value) return;
    keyword.value = next;
    void crud.search();
  }
);

const parentOptions = computed(() => {
  const excluded = new Set<number>();
  if (deptForm.deptId != null) {
    excluded.add(deptForm.deptId);
    let grew = true;
    while (grew) {
      grew = false;
      for (const d of allDepts.value) {
        if (d.parentId != null && excluded.has(d.parentId) && !excluded.has(d.deptId)) {
          excluded.add(d.deptId);
          grew = true;
        }
      }
    }
  }
  return allDepts.value.filter(
    (d) => !excluded.has(d.deptId) && (d.status === 'ACTIVE' || d.deptId === deptForm.parentId)
  );
});

function parentName(parentId?: number | null) {
  if (parentId == null) return '—';
  const p = allDepts.value.find((d) => d.deptId === parentId);
  return p ? p.deptName : String(parentId);
}

const memberDlg = ref(false);
const memberDept = ref<DeptRow | null>(null);
const memberUserIds = ref<number[]>([]);
const allOperators = ref<OperatorRow[]>([]);
const savingMembers = ref(false);
const batchSaving = ref(false);
/**
 * 部门成员四态：此前加载标记只覆盖运营账号那一路，
 * 成员请求未回/失败时 memberUserIds=[]、保存可点 ⇒ PUT [] 整表清空成员。
 */
const memberLoadState = ref<'idle' | 'loading' | 'ready' | 'failed'>('idle');
const memberLoadError = ref('');
const memberLoadSeq = createLoadSeq();

const transferData = computed<TransferItem[]>(() =>
  allOperators.value.map((op) => ({
    key: op.userId,
    label: `${op.name || '未命名'} · ${op.phoneNumber || op.userId}`,
    disabled: op.status === 'INACTIVE' && !memberUserIds.value.includes(op.userId)
  }))
);

function rowActions(_row: DeptRow): CrudRowAction[] {
  return [
    { key: 'edit', label: '编辑', icon: Edit, type: 'primary', perm: 'ops:dept:edit' },
    { key: 'members', label: '成员', icon: User, type: 'primary', perm: 'ops:dept:edit' },
    { key: 'delete', label: '删除', icon: Delete, type: 'danger', perm: 'ops:dept:edit' }
  ];
}

function onAction({ key, row }: { key: string; row: DeptRow }) {
  if (key === 'edit') openDept(row);
  else if (key === 'members') void openMembers(row);
  else if (key === 'delete') void deleteDept(row);
}

async function deleteDept(row: DeptRow) {
  if (!auth.hasPerm('ops:dept:edit')) return ElMessage.warning('当前账号无编辑部门的权限');
  try {
    const { value } = await ElMessageBox.prompt(
      `删除部门「${row.deptName}」（${row.deptKey}，成员 ${row.memberCount} 人）？软删后列表不再展示，编码不释放；有成员/子部门时后端会拒绝。请输入删除理由`,
      '删除部门',
      {
        inputValidator: (v: string) => v.trim().length > 0 || '删除理由不能为空',
        inputErrorMessage: '删除理由不能为空',
        confirmButtonText: '确认删除',
        cancelButtonText: '取消'
      }
    );
    await api.request(AdminEndpoints.departmentDelete(row.deptId), 'POST', {
      reason: value.trim()
    });
    ElMessage.success('已删除');
    await crud.load();
  } catch (e) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '删除失败'));
  }
}

function openDept(row?: DeptRow) {
  Object.assign(deptForm, {
    deptId: row?.deptId ?? null,
    deptKey: row?.deptKey ?? '',
    deptName: row?.deptName ?? '',
    parentId: row?.parentId ?? null,
    sortOrder: row?.sortOrder ?? 0,
    status: row?.status ?? 'ACTIVE',
    remark: row?.remark ?? ''
  });
  deptDlg.value = true;
}

async function saveDept() {
  if (!auth.hasPerm('ops:dept:edit')) return ElMessage.warning('当前账号无编辑部门的权限');
  // 上级选项来自全量列表：列表未就绪/失败时保存可能把上级误清或选错，fail-closed
  if (crud.loading || crud.loadFailed) {
    return ElMessage.warning('部门列表尚未加载完成或加载失败，请刷新列表后再保存');
  }
  if (!deptForm.deptId && !deptForm.deptKey.trim()) {
    ElMessage.warning('请填写部门编码');
    return;
  }
  if (!deptForm.deptName.trim()) {
    ElMessage.warning('请填写部门名称');
    return;
  }
  savingDept.value = true;
  try {
    const body = {
      deptKey: deptForm.deptKey,
      deptName: deptForm.deptName,
      parentId: deptForm.parentId,
      sortOrder: deptForm.sortOrder,
      status: deptForm.status,
      remark: deptForm.remark
    };
    if (deptForm.deptId) {
      await api.request(AdminEndpoints.department(deptForm.deptId), 'PUT', body);
    } else {
      await api.request(AdminEndpoints.departments, 'POST', body);
    }
    ElMessage.success('已保存');
    deptDlg.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    savingDept.value = false;
  }
}

async function batchSetStatus(status: 'ACTIVE' | 'INACTIVE') {
  if (!auth.hasPerm('ops:dept:edit')) return ElMessage.warning('当前账号无编辑部门的权限');
  if (!crud.hasSelection || crud.loading || crud.loadFailed || batchSaving.value) return;
  const targets = crud.pickSelected(crud.items);
  const label = displayLabel('enable_status', status);
  try {
    await ElMessageBox.confirm(
      `确认将选中的 ${targets.length} 个部门设为「${label}」？`,
      '批量操作'
    );
  } catch {
    return;
  }
  batchSaving.value = true;
  // 🔴 原实现串行 for…await，首个失败即抛错：已成功的条数不报、列表也不刷新（界面停在旧状态）
  const results = await Promise.allSettled(
    targets.map((row) =>
      api.request(AdminEndpoints.department(row.deptId), 'PUT', {
        deptKey: row.deptKey,
        deptName: row.deptName,
        parentId: row.parentId ?? null,
        sortOrder: row.sortOrder,
        status,
        remark: row.remark
      })
    )
  );
  const failures = results.flatMap((r, i) =>
    r.status === 'rejected'
      ? [`${targets[i].deptName}：${r.reason instanceof Error ? r.reason.message : '操作失败'}`]
      : []
  );
  const ok = results.length - failures.length;
  if (failures.length) {
    ElMessage.warning(
      `批量${label}完成：成功 ${ok}，失败 ${failures.length}（${failures.slice(0, 3).join('；')}${
        failures.length > 3 ? ' 等' : ''
      }）`
    );
  } else {
    ElMessage.success(`已批量${label}（${ok} 个部门）`);
  }
  batchSaving.value = false;
  await crud.load();
}

async function loadAllOperators(): Promise<OperatorRow[]> {
  const list: OperatorRow[] = [];
  for (let p = 0; ; p++) {
    const page = await api.request<{
      items?: OperatorRow[];
      content?: OperatorRow[];
      total?: number;
    }>(AdminEndpoints.rbacOperatorsPage(p, 100), 'GET');
    const items = page?.items || page?.content || [];
    list.push(...items);
    if (!items.length || (page?.total != null && list.length >= page.total) || items.length < 100)
      break;
  }
  // 以后端 accountType 为准，勿硬编码 userId >= 100000001
  // 失败必须上抛：此前 catch 后置 []，穿梭框把「加载失败」伪装成「无可选账号」
  return list.filter((op) => {
    const t = String(op.accountType || 'OPERATOR').toUpperCase();
    return t === 'OPERATOR';
  });
}

async function openMembers(row: DeptRow) {
  const seq = memberLoadSeq.begin('openMembers');
  memberDept.value = row;
  memberDlg.value = true;
  memberUserIds.value = [];
  memberLoadState.value = 'loading';
  memberLoadError.value = '';
  try {
    const [data, operators] = await Promise.all([
      api.request<{ userIds: number[]; userNames: string[] }>(
        AdminEndpoints.departmentMembers(row.deptId),
        'GET'
      ),
      loadAllOperators()
    ]);
    if (!memberLoadSeq.isCurrent(seq, 'openMembers')) return;
    allOperators.value = operators;
    memberUserIds.value = [...(data?.userIds || [])];
    // ensure current members appear even if not in operators page
    const known = new Set(allOperators.value.map((o) => o.userId));
    (data?.userIds || []).forEach((id, i) => {
      if (!known.has(id)) {
        allOperators.value.push({
          userId: id,
          name: data?.userNames?.[i] || String(id),
          phoneNumber: ''
        });
      }
    });
    memberLoadState.value = 'ready';
  } catch (e) {
    if (!memberLoadSeq.isCurrent(seq, 'openMembers')) return;
    memberLoadState.value = 'failed';
    memberLoadError.value = e instanceof Error ? e.message : '加载成员失败';
    ElMessage.error(memberLoadError.value);
  }
}

async function saveMembers() {
  if (!memberDept.value) return;
  if (!auth.hasPerm('ops:dept:edit')) return ElMessage.warning('当前账号无编辑部门的权限');
  // fail-closed：成员/可选账号未加载成功前保存 = 把空勾选当全量覆盖写回
  if (memberLoadState.value !== 'ready') {
    return ElMessage.warning('部门成员尚未加载完成或加载失败，请重新加载后再保存');
  }
  savingMembers.value = true;
  try {
    await api.request(AdminEndpoints.departmentMembers(memberDept.value.deptId), 'PUT', {
      userIds: memberUserIds.value
    });
    ElMessage.success('成员已更新');
    memberDlg.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    savingMembers.value = false;
  }
}
</script>

<style scoped>
.cell-hint {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
.member-transfer-wrap {
  display: flex;
  justify-content: center;
  min-height: 320px;
}
.member-transfer-wrap :deep(.el-transfer) {
  --el-transfer-panel-width: 260px;
  --el-transfer-panel-body-height: 280px;
}
</style>
