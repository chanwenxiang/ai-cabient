<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >通知公告<HelpTip
                content="仅 CMS 上架：发布后客户端打开公告列表可见，不主动推送。"
                aria-label="通知公告说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <!-- 入口按 create 显隐：弹窗内可保存草稿（create）/直接发布（另需 publish），
               只有 create 的账号不再打开弹窗后无路可走 -->
          <el-button v-hasPermi="['ops:announcement:create']" type="primary" @click="openCreate"
            >新建公告</el-button
          >
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="标题 / 内容 / 公告编号"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="状态" class="filter-item-sm">
        <el-select v-model="statusFilter" clearable placeholder="全部" @change="search">
          <el-option
            v-for="item in dictOptions('announcement_status')"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="优先级" class="filter-item-sm">
        <el-select v-model="priorityFilter" clearable placeholder="全部" @change="search">
          <el-option
            v-for="item in dictOptions('dispute_priority')"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item>
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="announceId"
          selectable
          :actions="rowActions"
          :action-width="160"
          actions-testid="announcement"
          empty-text="暂无公告"
          sort-field-label="公告编号"
          :csv="csvOptions"
          @action="onRowAction"
        >
          <el-table-column prop="announceId" label="公告编号" width="100" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-id">{{ row.announceId ?? '无' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="公告" min-width="200" class-name="col-text">
            <template #default="{ row }">{{ row.title || '无' }}</template>
          </el-table-column>
          <el-table-column
            label="优先级"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="priorityType(row.priority) || 'info'" size="small">
                {{ announcementKnownLabel(row.priority, priorityMap, '普通') }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="目标"
            width="100"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">{{
              announcementKnownLabel(row.targetScope, scopeMap)
            }}</template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="statusType(row.status)" size="small">
                {{ announcementKnownLabel(row.status, statusMap) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="发布时间"
            width="168"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-datetime">{{ formatTime(row.publishAt) || '无' }}</span>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog v-model="showForm" :title="editingId ? '编辑公告' : '新建公告'" destroy-on-close>
      <InlineNotice
        v-if="editingId && editingStatus === 'PUBLISHED'"
        type="warning"
        :closable="false"
        show-icon
        title="该公告已发布，保存后立即对客户端可见（编辑会留审计日志）"
        style="margin-bottom: 12px"
      />
      <el-form :model="form" label-width="auto">
        <el-form-item label="标题" required>
          <el-input v-model="form.title" maxlength="100" show-word-limit />
        </el-form-item>
        <el-form-item label="内容" required>
          <el-input
            v-model="form.content"
            type="textarea"
            :rows="6"
            maxlength="2000"
            show-word-limit
          />
        </el-form-item>
        <el-form-item label="目标">
          <el-select v-model="form.targetScope">
            <el-option
              v-for="item in dictOptions('announcement_audience')"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="优先级">
          <el-select v-model="form.priority">
            <el-option
              v-for="item in dictOptions('dispute_priority')"
              :key="item.value"
              :label="item.label"
              :value="item.value"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="showForm = false">取消</el-button>
        <el-button
          v-if="editingId"
          v-hasPermi="['ops:announcement:edit']"
          type="primary"
          :loading="saving"
          @click="onSaveSubmit"
          >保存</el-button
        >
        <template v-else>
          <!-- 只有 create 无 publish 时仍可保存草稿，不再是死路；发布按钮按 publish 显隐 -->
          <el-button
            v-hasPermi="['ops:announcement:create']"
            :loading="saving"
            @click="onSaveDraftSubmit"
            >保存草稿</el-button
          >
          <el-button
            v-hasPermi="['ops:announcement:publish']"
            type="primary"
            :loading="saving"
            @click="onPublishSubmit"
            >发布</el-button
          >
        </template>
      </template>
    </el-dialog>

    <el-dialog v-model="previewVisible" title="公告详情" destroy-on-close>
      <el-descriptions v-if="previewRow" :column="2" border>
        <el-descriptions-item label="标题" :span="2">{{ previewRow.title }}</el-descriptions-item>
        <el-descriptions-item label="优先级">{{
          announcementKnownLabel(previewRow.priority, priorityMap, '普通')
        }}</el-descriptions-item>
        <el-descriptions-item label="目标">{{
          announcementKnownLabel(previewRow.targetScope, scopeMap)
        }}</el-descriptions-item>
        <el-descriptions-item label="状态">{{
          announcementKnownLabel(previewRow.status, statusMap)
        }}</el-descriptions-item>
        <el-descriptions-item label="发布时间">{{
          formatTime(previewRow.publishAt || '') || '无'
        }}</el-descriptions-item>
        <el-descriptions-item label="内容" :span="2">
          <div class="announcement-content">{{ previewRow.content || '暂无内容' }}</div>
        </el-descriptions-item>
      </el-descriptions>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import InlineNotice from '@/components/InlineNotice.vue';
import { onActivated, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import {
  Delete,
  EditPen,
  FolderOpened,
  Promotion,
  RefreshLeft,
  View
} from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { dictOptions } from '@aicabinet/shared-dict';
import { useAuthStore } from '@/stores/auth';
import { announcementKnownLabel, parseAnnouncementImportRows } from '@/utils/announcement-import';
import type { OpenApiAnnouncement, OpenApiPageResultAnnouncement } from '@aicabinet/shared-types';
import { get, post, put } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { errorMessage } from '@/utils/error-message';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import {
  canDeleteAnnouncement,
  canEditAnnouncement,
  canPublishAnnouncement,
  canRestoreAnnouncement
} from '@/utils/void-entries';

type AnnouncementForm = {
  title: string;
  content: string;
  targetScope: string;
  priority: string;
};

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();
const editingStatus = ref('');
const saving = ref(false);
const publishingId = ref<number | null>(null);
const keyword = ref('');
const statusFilter = ref('');
const priorityFilter = ref('');
const showForm = ref(false);
const editingId = ref<number | null>(null);
const previewVisible = ref(false);
const previewRow = ref<OpenApiAnnouncement | null>(null);
const form = ref<AnnouncementForm>({
  title: '',
  content: '',
  targetScope: 'ALL',
  priority: 'NORMAL'
});

function emptyForm(): AnnouncementForm {
  return { title: '', content: '', targetScope: 'ALL', priority: 'NORMAL' };
}

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建
const crud = useCrudTable<OpenApiAnnouncement>({
  rowKey: (r) => r.announceId ?? `${r.title}-${r.publishAt}`,
  // 首查前需先应用路由查询参数（applyRouteQuery），故关闭 autoLoad 由 onMounted 显式首查
  autoLoad: false,
  fetchPage: async (params) => {
    const q = new URLSearchParams({
      page: String(params.page), // 0 起（useCrudTable 已换算）
      size: String(params.size)
    });
    if (keyword.value.trim()) q.set('q', keyword.value.trim());
    if (statusFilter.value) q.set('status', statusFilter.value);
    if (priorityFilter.value) q.set('priority', priorityFilter.value);
    const res = await get<OpenApiPageResultAnnouncement>(AdminEndpoints.announcementsList(q));
    return res.data;
  },
  // 公告编号本地排序（替代原 useIdColumnSort 表头排序，改由壳内「按公告编号 升/降序」切换）
  sort: { prop: 'announceId', mode: 'local' }
});

const priorityMap: Record<string, string> = Object.fromEntries(
  dictOptions('dispute_priority').map((o) => [o.value, o.label])
);
const scopeMap: Record<string, string> = Object.fromEntries(
  dictOptions('announcement_audience').map((o) => [o.value, o.label])
);
const statusMap: Record<string, string> = Object.fromEntries(
  dictOptions('announcement_status').map((o) => [o.value, o.label])
);
const statusCodeByLabel: Record<string, string> = Object.fromEntries(
  dictOptions('announcement_status').flatMap(
    (o) =>
      [
        [o.label, o.value],
        [o.value, o.value]
      ] as [string, string][]
  )
);
const scopeCodeByLabel: Record<string, string> = Object.fromEntries(
  dictOptions('announcement_audience').flatMap(
    (o) =>
      [
        [o.label, o.value],
        [o.value, o.value],
        ...(o.value === 'ALL' ? ([['全部', 'ALL']] as [string, string][]) : [])
      ] as [string, string][]
  )
);
const priorityCodeByLabel: Record<string, string> = Object.fromEntries(
  dictOptions('dispute_priority').flatMap(
    (o) =>
      [
        [o.label, o.value],
        [o.value, o.value]
      ] as [string, string][]
  )
);

// 导出 / 下载模板 / 导入统一并入 CrudTable 工具条（选中优先导出、文件命名由组件内置）
const csvOptions: CrudCsvOptions = {
  filePrefix: '公告',
  exportPerm: 'ops:announcement:export',
  importPerm: 'ops:announcement:import',
  headers: ['标题', '内容', '目标', '优先级', '状态', '发布时间'],
  // 示例行用草稿：此前示例是已发布，原样导入模板就会把示例公告发出去
  templateSample: ['示例公告', '公告正文', '全部用户', '普通', statusMap.DRAFT, ''],
  toRows: (rows) =>
    rows.map((row) => [
      row.title,
      row.content || '',
      announcementKnownLabel(row.targetScope, scopeMap),
      announcementKnownLabel(row.priority, priorityMap, '普通'),
      announcementKnownLabel(row.status, statusMap),
      formatTime(row.publishAt || '')
    ]),
  onImportRows: async (rows, lineNos) => {
    // 1) 先全量校验：未知目标/优先级/状态整行跳过并报行号，不静默回落默认值
    const parsed = parseAnnouncementImportRows(
      rows,
      {
        scopeByLabel: scopeCodeByLabel,
        priorityByLabel: priorityCodeByLabel,
        statusByLabel: statusCodeByLabel
      },
      { canPublish: auth.hasPerm('ops:announcement:publish'), lineNos }
    );
    if (!parsed.valid.length) {
      return { ok: 0, failed: parsed.errors.length, errors: parsed.errors };
    }
    // 2) 导入前预览确认：可导入/跳过/默认值/警告一次说清，取消则零写入
    const previewLines = [
      `共 ${rows.length} 行，可导入 ${parsed.valid.length} 行（草稿 ${parsed.draftCount}、已发布 ${parsed.publishCount}）`,
      parsed.errors.length
        ? `跳过 ${parsed.errors.length} 行：\n${parsed.errors.slice(0, 5).join('\n')}`
        : '',
      parsed.defaultedRowCount
        ? `${parsed.defaultedRowCount} 行目标/优先级/状态为空，将按全部用户/普通/草稿导入`
        : '',
      ...parsed.warnings,
      '整批一个事务提交：任一行被后端拒绝则整批不写入，可修正后整文件重试。'
    ].filter(Boolean);
    try {
      await ElMessageBox.confirm(previewLines.join('\n'), '公告导入预览', {
        type: 'warning',
        confirmButtonText: '确认导入',
        cancelButtonText: '取消'
      });
    } catch {
      throw new Error('已取消导入，未写入任何公告');
    }
    // 3) 整批一次提交（后端事务），不再逐行 create+publish 中途失败留半批
    let createdCount: number;
    try {
      const res = await post<OpenApiAnnouncement[]>(AdminEndpoints.announcementImport, {
        rows: parsed.valid.map(({ rowNo, title, content, targetScope, priority, status }) => ({
          rowNo,
          title,
          content,
          targetScope,
          priority,
          status
        }))
      });
      createdCount = Array.isArray(res?.data) ? res.data.length : -1;
    } catch (e: unknown) {
      await crud.load();
      throw new Error(
        `导入失败：${errorMessage(e, '请稍后重试')}。整批事务未确认成功前请先核对列表再重试，避免重复导入`
      );
    }
    await crud.load();
    const errors = [...parsed.errors];
    if (createdCount < 0) {
      errors.push('后端未返回创建明细，导入结果未知，请核对列表后再决定是否重试');
    } else if (createdCount !== parsed.valid.length) {
      errors.push(
        `后端返回创建 ${createdCount} 条，与可导入 ${parsed.valid.length} 行不一致，请核对列表`
      );
    }
    return { ok: Math.max(createdCount, 0), failed: errors.length, errors };
  }
};

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (keyword.value.trim()) query.keyword = keyword.value.trim();
  if (statusFilter.value) query.status = statusFilter.value;
  if (priorityFilter.value) query.priority = priorityFilter.value;
  router.replace({ query });
}

function applyRouteQuery() {
  let changed = false;
  const qKeyword = typeof route.query.keyword === 'string' ? route.query.keyword : '';
  if (qKeyword !== keyword.value) {
    keyword.value = qKeyword;
    changed = true;
  }
  const rawStatus = typeof route.query.status === 'string' ? route.query.status.toUpperCase() : '';
  const qStatus = rawStatus in statusMap ? rawStatus : '';
  if (qStatus !== statusFilter.value) {
    statusFilter.value = qStatus;
    changed = true;
  }
  const rawPriority =
    typeof route.query.priority === 'string' ? route.query.priority.toUpperCase() : '';
  const qPriority = rawPriority in priorityMap ? rawPriority : '';
  if (qPriority !== priorityFilter.value) {
    priorityFilter.value = qPriority;
    changed = true;
  }
  return changed;
}

function search() {
  syncRouteQuery();
  void crud.load({ resetPage: true });
}

function reset() {
  keyword.value = '';
  statusFilter.value = '';
  priorityFilter.value = '';
  syncRouteQuery();
  void crud.load({ resetPage: true });
}

function priorityType(p: string) {
  const m: Record<string, string> = {
    LOW: 'info',
    NORMAL: 'primary',
    HIGH: 'warning',
    URGENT: 'danger'
  };
  return m[p] || 'info';
}

function statusType(s: string) {
  const m: Record<string, string> = {
    DRAFT: 'info',
    PUBLISHED: 'success',
    ARCHIVED: 'warning',
    DELETED: 'danger'
  };
  return m[s] || 'info';
}

function formatTime(t: string) {
  // Instant(UTC) → 北京时间；此前 substring 截断把 UTC 当本地展示，慢 8 小时（2026-10-14 巡检）
  return formatDateTimeMinute(t);
}

function rowActions(row: OpenApiAnnouncement): CrudRowAction[] {
  const actions: CrudRowAction[] = [{ key: 'preview', label: '查看', icon: View, type: 'primary' }];
  if (
    canEditAnnouncement(row.status) &&
    (row.status !== 'PUBLISHED' || auth.hasPerm('ops:announcement:publish'))
  ) {
    actions.push({
      key: 'edit',
      label: '编辑',
      icon: EditPen,
      type: 'primary',
      perm: 'ops:announcement:edit'
    });
  }
  if (canPublishAnnouncement(row.status)) {
    actions.push({
      key: 'publish',
      label: '发布',
      icon: Promotion,
      type: 'success',
      perm: 'ops:announcement:publish'
    });
  }
  if (row.status === 'PUBLISHED') {
    actions.push({
      key: 'archive',
      label: '归档',
      icon: FolderOpened,
      type: 'warning',
      perm: 'ops:announcement:edit'
    });
  }
  // 批次2：草稿/已归档可软删（已发布须先归档），已归档/已删除可恢复为草稿
  if (canDeleteAnnouncement(row.status)) {
    actions.push({
      key: 'delete',
      label: '删除',
      icon: Delete,
      type: 'danger',
      perm: 'ops:announcement:edit'
    });
  }
  if (canRestoreAnnouncement(row.status)) {
    actions.push({
      key: 'restore',
      label: '恢复为草稿',
      icon: RefreshLeft,
      type: 'primary',
      perm: 'ops:announcement:edit'
    });
  }
  return actions;
}

function onRowAction({ key, row }: { key: string; row: OpenApiAnnouncement }) {
  if (key === 'preview') onPreview(row);
  else if (key === 'edit') openEdit(row);
  else if (key === 'publish') onPublish(row);
  else if (key === 'archive') onArchive(row);
  else if (key === 'delete') void onDelete(row);
  else if (key === 'restore') void onRestore(row);
}

function openCreate() {
  editingId.value = null;
  editingStatus.value = '';
  form.value = emptyForm();
  showForm.value = true;
}

function openEdit(row: OpenApiAnnouncement) {
  editingId.value = row.announceId ?? null;
  editingStatus.value = row.status || '';
  form.value = {
    title: row.title || '',
    content: row.content || '',
    targetScope: row.targetScope || 'ALL',
    priority: row.priority || 'NORMAL'
  };
  showForm.value = true;
}

function formBody() {
  return {
    title: form.value.title.trim(),
    content: form.value.content.trim(),
    targetScope: form.value.targetScope || 'ALL',
    priority: form.value.priority || 'NORMAL'
  };
}

async function onSaveSubmit() {
  if (!form.value.title.trim() || !form.value.content.trim()) {
    ElMessage.warning('请填写公告标题和内容');
    return;
  }
  if (!editingId.value) return;
  saving.value = true;
  try {
    await put(AdminEndpoints.announcement(editingId.value), formBody());
    ElMessage.success('已保存');
    showForm.value = false;
    editingId.value = null;
    form.value = emptyForm();
    await crud.load();
  } catch (e: unknown) {
    ElMessage.error(errorMessage(e, '保存失败'));
  } finally {
    saving.value = false;
  }
}

/** 只有 create 无 publish 的出口：后端 create 固定落草稿，之后由有 publish 权限者发布。 */
async function onSaveDraftSubmit() {
  if (!form.value.title.trim() || !form.value.content.trim()) {
    ElMessage.warning('请填写公告标题和内容');
    return;
  }
  saving.value = true;
  try {
    await post<OpenApiAnnouncement>(AdminEndpoints.announcements, formBody());
    ElMessage.success('已保存为草稿');
    showForm.value = false;
    editingId.value = null;
    editingStatus.value = '';
    form.value = emptyForm();
    await crud.load();
  } catch (e: unknown) {
    ElMessage.error(errorMessage(e, '保存草稿失败'));
  } finally {
    saving.value = false;
  }
}

async function onPublishSubmit() {
  if (!form.value.title.trim() || !form.value.content.trim()) {
    ElMessage.warning('请填写公告标题和内容');
    return;
  }
  saving.value = true;
  try {
    const res = await post<OpenApiAnnouncement>(AdminEndpoints.announcements, formBody());
    const id = res?.data?.announceId;
    if (!id) {
      ElMessage.warning('公告已创建但未确认编号与发布状态，请刷新列表核对，不要重复新建');
      showForm.value = false;
      editingId.value = null;
      form.value = emptyForm();
      await crud.load();
      return;
    }
    if (id) {
      try {
        await post(AdminEndpoints.announcementPublish(id));
      } catch (pubErr: unknown) {
        // R11-A-N7：「创建+发布」复合操作部分成功必须如实区分——整体 catch 会弹「发布失败」
        // 让运营重试再建一条重复公告（create 无幂等键）
        ElMessage.warning(
          `公告已创建（编号 ${id}）但发布失败：${errorMessage(pubErr, '请稍后重试')}，可在列表手动发布`
        );
        showForm.value = false;
        editingId.value = null;
        form.value = emptyForm();
        await crud.load();
        return;
      }
    }
    ElMessage.success('发布成功');
    showForm.value = false;
    editingId.value = null;
    form.value = emptyForm();
    await crud.load();
  } catch (e: unknown) {
    ElMessage.error(errorMessage(e, '发布失败'));
  } finally {
    saving.value = false;
  }
}

function onPreview(row: OpenApiAnnouncement) {
  previewRow.value = row;
  previewVisible.value = true;
}

/** announceId 缺失时不得拼假 ID 0 打后端（/announcements/0/...），直接提示刷新。 */
function requireAnnounceId(row: OpenApiAnnouncement): number | null {
  if (row.announceId == null) {
    ElMessage.warning('公告编号缺失，请刷新列表后重试');
    return null;
  }
  return row.announceId;
}

async function onPublish(row: OpenApiAnnouncement) {
  const announceId = requireAnnounceId(row);
  if (announceId == null || publishingId.value != null) return;
  try {
    await ElMessageBox.confirm(
      '确认发布公告「' + row.title + '」？发布后立即对目标用户可见。',
      '发布公告',
      { type: 'warning', confirmButtonText: '确认发布', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  publishingId.value = announceId;
  try {
    await post(AdminEndpoints.announcementPublish(announceId));
    ElMessage.success('发布成功');
    void crud.load();
  } catch (e: unknown) {
    ElMessage.error(errorMessage(e, '发布失败'));
  } finally {
    publishingId.value = null;
  }
}

async function onDelete(row: OpenApiAnnouncement) {
  const announceId = requireAnnounceId(row);
  if (announceId == null) return;
  try {
    await ElMessageBox.confirm(
      `确认删除公告「${row.title}」？删除为软删（状态置已删除），之后可恢复为草稿。`,
      '删除公告',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' }
    );
    await post(AdminEndpoints.announcementDelete(announceId));
    ElMessage.success('已删除，可在已删除状态下恢复');
    await crud.load();
  } catch (e: unknown) {
    if (e === 'cancel' || e === 'close') return;
    ElMessage.error(errorMessage(e, '删除失败'));
  }
}

async function onRestore(row: OpenApiAnnouncement) {
  const announceId = requireAnnounceId(row);
  if (announceId == null) return;
  try {
    await ElMessageBox.confirm(
      `确认将公告「${row.title}」恢复为草稿？恢复后可编辑，再手动发布。`,
      '恢复公告'
    );
    await post(AdminEndpoints.announcementRestore(announceId));
    ElMessage.success('已恢复为草稿');
    await crud.load();
  } catch (e: unknown) {
    if (e === 'cancel' || e === 'close') return;
    ElMessage.error(errorMessage(e, '恢复失败'));
  }
}

async function onArchive(row: OpenApiAnnouncement) {
  const announceId = requireAnnounceId(row);
  if (announceId == null) return;
  try {
    await ElMessageBox.confirm(`确认归档公告「${row.title}」？`, '归档公告');
    await post(AdminEndpoints.announcementArchive(announceId));
    ElMessage.success('归档成功');
    await crud.load();
  } catch (e: unknown) {
    if (e === 'cancel' || e === 'close') return;
    ElMessage.error(errorMessage(e, '归档失败'));
  }
}

// 首查前需先应用路由查询参数（applyRouteQuery），故关闭 autoLoad 由这里显式首查
onMounted(() => {
  applyRouteQuery();
  void crud.load();
});

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  await crud.load({ resetPage: true });
}

watch(
  () => [route.query.keyword, route.query.status, route.query.priority] as const,
  () => {
    void reloadFromRouteQuery();
  }
);

onActivated(() => {
  void reloadFromRouteQuery();
});
</script>

<style scoped>
.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.page-card-head__meta {
  min-width: 0;
}
.page-card-head__title {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}
.title {
  font-size: var(--admin-font-size-title);
  font-weight: 600;
}
.hint {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
}
.page-card-head__actions {
  display: flex;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.announcement-content {
  white-space: pre-wrap;
  word-break: break-word;
  line-height: 1.7;
}
</style>
