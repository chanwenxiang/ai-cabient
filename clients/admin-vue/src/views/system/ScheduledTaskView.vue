<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title">定时任务</span>
            <span class="hint"
              >启停即时生效；内置任务不可删除。自定义任务可登记元数据（无代码 runner
              时不可立即执行）</span
            >
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-if="crud.hasSelection && canEdit"
            type="success"
            :loading="batchLoading === 'enable'"
            @click="batchToggle(true)"
          >
            批量启用
          </el-button>
          <el-button
            v-if="crud.hasSelection && canEdit"
            type="warning"
            :loading="batchLoading === 'disable'"
            @click="batchToggle(false)"
          >
            批量停用
          </el-button>
          <el-button
            v-if="crud.hasSelection && canRun"
            type="primary"
            :loading="batchLoading === 'run'"
            @click="batchRun"
          >
            批量执行
          </el-button>
          <el-button v-if="canEdit" type="primary" @click="openCreate">新增</el-button>
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="任务名 / 标识 / 分组 / 调度"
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
          row-key="taskKey"
          selectable
          :actions="showActionColumn ? rowActions : undefined"
          :action-width="160"
          empty-text="暂无定时任务"
          :csv="csvOptions"
          @action="onRowAction"
        >
          <el-table-column label="任务名称" min-width="170" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-id">{{ row.taskName }}</span>
            </template>
          </el-table-column>
          <el-table-column label="任务标识" min-width="200" class-name="col-text">
            <template #default="{ row }">{{ row.taskKey }}</template>
          </el-table-column>
          <el-table-column
            label="分组"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{
              dictLabel('scheduled_task_group', row.taskGroup)
            }}</template>
          </el-table-column>
          <el-table-column
            label="调度说明"
            width="130"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">{{ row.scheduleDesc || '暂无' }}</template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-switch
                v-if="canEdit"
                :key="switchEpoch"
                :model-value="row.enabled"
                :loading="togglingKey === row.taskKey"
                @change="(v: boolean) => onToggle(row, v)"
              />
              <el-tag v-else :type="row.enabled ? 'success' : 'info'">
                {{ displayLabel('enable_status', row.enabled ? 'ACTIVE' : 'INACTIVE') }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="最近执行"
            min-width="200"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <template v-if="row.lastRunAt">
                <div>{{ formatDateTime(row.lastRunAt) }}</div>
                <el-tag size="small" :type="resultType(row.lastResult)">
                  {{ resultLabel(row.lastResult) }}
                </el-tag>
                <div v-if="row.lastDurationMs != null" class="cell-hint">
                  耗时 {{ formatDuration(row.lastDurationMs) }}
                </div>
              </template>
              <span v-else class="cell-hint">尚未执行</span>
            </template>
          </el-table-column>
          <el-table-column label="最近结果说明" min-width="200" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="row.lastMessage || ''">{{
                row.lastMessage || '暂无'
              }}</span>
            </template>
          </el-table-column>
          <el-table-column label="备注" min-width="180" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="row.remark || ''">{{
                row.remark || '暂无'
              }}</span>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog
      v-model="editVisible"
      :title="creating ? '新增定时任务' : '编辑定时任务'"
      destroy-on-close
    >
      <el-form label-width="auto">
        <el-form-item label="任务标识" required>
          <el-input
            v-model="editForm.taskKey"
            :disabled="!creating"
            placeholder="如 custom-nightly-check"
          />
        </el-form-item>
        <el-form-item label="任务名称" required>
          <el-input v-model="editForm.taskName" placeholder="展示名称" />
        </el-form-item>
        <el-form-item label="分组" required>
          <el-select v-model="editForm.taskGroup" filterable allow-create style="width: 100%">
            <el-option
              v-for="opt in groupOptions"
              :key="opt.value"
              :label="opt.label"
              :value="opt.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="调度说明">
          <el-input v-model="editForm.scheduleDesc" placeholder="如 每日 03:00" />
        </el-form-item>
        <el-form-item v-if="creating" :label="displayLabel('enable_status', 'ACTIVE')">
          <el-switch v-model="editForm.enabled" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input
            v-model="editForm.remark"
            type="textarea"
            :rows="3"
            maxlength="500"
            show-word-limit
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="editSaving" @click="saveEdit">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { computed, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { Delete, EditPen, VideoPlay } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useAuthStore } from '@/stores/auth';
import { dictLabel, dictOptions, displayLabel } from '@aicabinet/shared-dict';
import { formatDateTime } from '@aicabinet/shared-uni/format';

interface ScheduledTaskRow {
  taskKey: string;
  taskName: string;
  taskGroup: string;
  scheduleDesc?: string;
  enabled: boolean;
  lastRunAt?: string;
  lastResult?: string;
  lastMessage?: string;
  lastDurationMs?: number;
  remark?: string;
  registryBound?: boolean;
}

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
const batchLoading = ref<'enable' | 'disable' | 'run' | ''>('');
const togglingKey = ref('');
const runningKey = ref('');
const editVisible = ref(false);
const editSaving = ref(false);
const creating = ref(false);
const editForm = reactive({
  taskKey: '',
  taskName: '',
  taskGroup: 'OPS',
  scheduleDesc: '',
  enabled: true,
  remark: ''
});

const canEdit = computed(() => auth.hasPerm('ops:task:edit'));
const canRun = computed(() => auth.hasPerm('ops:task:run'));
// 无编辑 / 执行权限时隐藏整个操作列（CrudTable 收到 undefined 的 actions 即不渲染该列）
const showActionColumn = computed(() => canEdit.value || canRun.value);
const groupOptions = computed(() => dictOptions('scheduled_task_group'));

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 / 刷新 全部内建。
// 后端一次性返回全量（无服务端分页），关键词过滤 + 前端切片在 fetchPage 内完成；
// 挂载后自动首查（autoLoad 默认 true）。
const crud = useCrudTable<ScheduledTaskRow>({
  rowKey: (r) => r.taskKey,
  fetchPage: async (params) => {
    const all = await api.request<ScheduledTaskRow[]>(AdminEndpoints.scheduledTasks, 'GET');
    const kw = keyword.value.trim().toLowerCase();
    const filtered = kw
      ? all.filter((row) =>
          [
            row.taskName,
            row.taskKey,
            row.taskGroup,
            dictLabel('scheduled_task_group', row.taskGroup),
            row.scheduleDesc,
            row.remark
          ].some((x) =>
            String(x || '')
              .toLowerCase()
              .includes(kw)
          )
        )
      : all;
    const start = params.page * params.size;
    return { items: filtered.slice(start, start + params.size), total: filtered.length };
  }
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '定时任务',
  exportPerm: 'ops:task:export',
  headers: ['任务名称', '任务标识', '分组', '调度说明', '状态', '最近执行', '最近结果'],
  toRows: (rows) =>
    rows.map((r) => [
      r.taskName,
      r.taskKey,
      dictLabel('scheduled_task_group', r.taskGroup),
      r.scheduleDesc || '',
      displayLabel('enable_status', r.enabled ? 'ACTIVE' : 'INACTIVE'),
      r.lastRunAt ? formatDateTime(r.lastRunAt) : '',
      r.lastMessage || ''
    ])
};

function resultType(result?: string) {
  if (result === 'SUCCESS') return 'success';
  if (result === 'FAILED') return 'danger';
  if (result === 'SKIPPED') return 'warning';
  return 'info';
}

function resultLabel(result?: string) {
  return { SUCCESS: '成功', FAILED: '失败', SKIPPED: '跳过' }[result || ''] || '未知';
}

function formatDuration(ms: number) {
  if (ms < 1000) return `${ms} 毫秒`;
  return `${(ms / 1000).toFixed(1)} 秒`;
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

function rowActions(row: ScheduledTaskRow): CrudRowAction[] {
  const actions: CrudRowAction[] = [];
  if (canRun.value && row.registryBound) {
    actions.push({
      key: 'run',
      label: runningKey.value === row.taskKey ? '执行中' : '立即执行',
      icon: VideoPlay,
      type: 'primary',
      disabled: runningKey.value === row.taskKey
    });
  }
  if (canEdit.value) {
    actions.push({ key: 'edit', label: '编辑', icon: EditPen, type: 'primary' });
    if (!row.registryBound) {
      actions.push({ key: 'delete', label: '删除', icon: Delete, type: 'danger', overflow: true });
    }
  }
  return actions;
}

function onRowAction({ key, row }: { key: string; row: ScheduledTaskRow }) {
  if (key === 'run') void onRun(row);
  else if (key === 'edit') openEdit(row);
  else if (key === 'delete') void onDelete(row);
}

async function batchToggle(enabled: boolean) {
  if (batchLoading.value) return;
  // pickSelected 空选返回整页：不拦空选，「批量启用」无勾选会把整页全启用
  if (!crud.hasSelection) {
    ElMessage.warning('请先勾选任务');
    return;
  }
  const targets = crud.pickSelected(crud.displayItems);
  if (!targets.length) {
    ElMessage.warning('请先勾选任务');
    return;
  }
  const label = displayLabel('enable_status', enabled ? 'ACTIVE' : 'INACTIVE');
  try {
    await ElMessageBox.confirm(
      `确认批量${label}选中的 ${targets.length} 个任务？`,
      `批量${label}`,
      { type: 'warning' }
    );
  } catch {
    return;
  }
  batchLoading.value = enabled ? 'enable' : 'disable';
  const results = await Promise.allSettled(
    targets.map((row) =>
      api.request(AdminEndpoints.scheduledTaskEnabled(row.taskKey), 'PUT', { enabled })
    )
  );
  batchLoading.value = '';
  // 🔴 部分失败此前只报条数、原因全丢
  const failures = results.flatMap((r, i) =>
    r.status === 'rejected'
      ? [`${targets[i].taskName}：${r.reason instanceof Error ? r.reason.message : '操作失败'}`]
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
    ElMessage.success(`批量${label}完成：成功 ${ok}`);
  }
  await crud.load();
}

async function batchRun() {
  if (batchLoading.value) return;
  if (!crud.hasSelection) {
    ElMessage.warning('请先勾选已启用且已绑定 runner 的任务');
    return;
  }
  const selected = crud.pickSelected(crud.displayItems);
  const targets = selected.filter((r) => r.registryBound && r.enabled);
  const skippedCount = selected.length - targets.length;
  if (!targets.length) {
    ElMessage.warning('请先勾选已启用且已绑定 runner 的任务');
    return;
  }
  if (skippedCount > 0) {
    ElMessage.warning(`已跳过 ${skippedCount} 个已停用或未绑定 runner 的任务`);
  }
  try {
    await ElMessageBox.confirm(`确认立即执行选中的 ${targets.length} 个任务？`, '批量执行', {
      type: 'warning'
    });
  } catch {
    return;
  }
  batchLoading.value = 'run';
  const results: PromiseSettledResult<{ result: string; message: string }>[] = [];
  for (const row of targets) {
    try {
      const value = await api.request<{ result: string; message: string }>(
        AdminEndpoints.scheduledTaskRun(row.taskKey),
        'POST'
      );
      results.push({ status: 'fulfilled', value });
    } catch (reason) {
      results.push({ status: 'rejected', reason });
    }
  }
  batchLoading.value = '';
  // 🔴 部分失败此前只报条数、原因全丢
  const failures = results.flatMap((r, i) => {
    if (r.status === 'rejected') {
      return [
        targets[i].taskName + '：' + (r.reason instanceof Error ? r.reason.message : '执行失败')
      ];
    }
    if (r.value?.result === 'FAILED' || r.value?.result === 'SKIPPED') {
      return [targets[i].taskName + '：' + (r.value.message || r.value.result)];
    }
    return [];
  });
  const ok = results.length - failures.length;
  if (failures.length) {
    ElMessage.warning(
      `批量执行完成：成功 ${ok}，失败 ${failures.length}（${failures.slice(0, 3).join('；')}${
        failures.length > 3 ? ' 等' : ''
      }）`
    );
  } else {
    ElMessage.success(`批量执行完成：成功 ${ok}`);
  }
  await crud.load();
}

/** 取消开关时强制重渲染开关（model-value 未变，EP 内部状态不会自己回去） */
const switchEpoch = ref(0);

async function onToggle(row: ScheduledTaskRow, enabled: boolean) {
  // 🔴 定时任务启停即时生效（自动处置/对账/清扫），此前拨一下开关就提交，无二次确认
  try {
    await ElMessageBox.confirm(
      enabled
        ? `确认启用「${row.taskName}」？启用后该任务将按计划自动执行。`
        : `确认停用「${row.taskName}」？停用后该任务不再自动执行。`,
      enabled ? '启用定时任务' : '停用定时任务',
      {
        type: 'warning',
        // eslint-disable-next-line local/no-hardcoded-status-label -- button verb, not status label
        confirmButtonText: enabled ? '启用' : '停用',
        cancelButtonText: '取消'
      }
    );
  } catch {
    switchEpoch.value += 1;
    return;
  }
  togglingKey.value = row.taskKey;
  try {
    await api.request(AdminEndpoints.scheduledTaskEnabled(row.taskKey), 'PUT', { enabled });
    row.enabled = enabled;
    ElMessage.success(enabled ? `已启用「${row.taskName}」` : `已停用「${row.taskName}」`);
  } catch (e: unknown) {
    switchEpoch.value += 1;
    ElMessage.error(e instanceof Error ? e.message : '操作失败');
  } finally {
    togglingKey.value = '';
  }
}

async function onRun(row: ScheduledTaskRow) {
  try {
    await ElMessageBox.confirm(`确认立即执行「${row.taskName}」？`, '立即执行', {
      type: 'warning'
    });
  } catch {
    return;
  }
  runningKey.value = row.taskKey;
  try {
    const res = await api.request<{
      result: string;
      message: string;
      lastMessage?: string;
      lastDurationMs?: number;
    }>(AdminEndpoints.scheduledTaskRun(row.taskKey), 'POST');
    if (res?.result === 'FAILED') {
      ElMessage.error(res.message || '任务执行失败');
    } else if (res?.result === 'SKIPPED') {
      ElMessage.warning(res.message || '任务已跳过');
    } else {
      ElMessage.success(res?.message || '已执行，请看「最近执行 / 最近结果说明」列');
    }
    await crud.load();
  } catch (e: unknown) {
    ElMessage.error(e instanceof Error ? e.message : '执行失败');
  } finally {
    runningKey.value = '';
  }
}

function openCreate() {
  creating.value = true;
  editForm.taskKey = '';
  editForm.taskName = '';
  editForm.taskGroup = 'OPS';
  editForm.scheduleDesc = '';
  editForm.enabled = true;
  editForm.remark = '';
  editVisible.value = true;
}

function openEdit(row: ScheduledTaskRow) {
  creating.value = false;
  editForm.taskKey = row.taskKey;
  editForm.taskName = row.taskName;
  editForm.taskGroup = row.taskGroup;
  editForm.scheduleDesc = row.scheduleDesc || '';
  editForm.enabled = row.enabled;
  editForm.remark = row.remark || '';
  editVisible.value = true;
}

async function saveEdit() {
  if (!editForm.taskName.trim() || !editForm.taskGroup.trim()) {
    ElMessage.warning('请填写任务名称与分组');
    return;
  }
  if (creating.value && !editForm.taskKey.trim()) {
    ElMessage.warning('请填写任务标识');
    return;
  }
  editSaving.value = true;
  try {
    if (creating.value) {
      await api.request(AdminEndpoints.scheduledTasks, 'POST', {
        taskKey: editForm.taskKey.trim(),
        taskName: editForm.taskName.trim(),
        taskGroup: editForm.taskGroup.trim(),
        scheduleDesc: editForm.scheduleDesc.trim() || null,
        enabled: editForm.enabled,
        remark: editForm.remark.trim() || null
      });
      ElMessage.success('已新增');
    } else {
      await api.request(AdminEndpoints.scheduledTask(editForm.taskKey), 'PUT', {
        taskName: editForm.taskName.trim(),
        taskGroup: editForm.taskGroup.trim(),
        scheduleDesc: editForm.scheduleDesc.trim() || null,
        remark: editForm.remark.trim() || null
      });
      ElMessage.success('已保存');
    }
    editVisible.value = false;
    await crud.load();
  } catch (e: unknown) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    editSaving.value = false;
  }
}

async function onDelete(row: ScheduledTaskRow) {
  try {
    await ElMessageBox.confirm(`确认删除自定义任务「${row.taskName}」？`, '删除', {
      type: 'warning'
    });
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.scheduledTask(row.taskKey), 'DELETE');
    ElMessage.success('已删除');
    await crud.load();
  } catch (e: unknown) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败');
  }
}
</script>
