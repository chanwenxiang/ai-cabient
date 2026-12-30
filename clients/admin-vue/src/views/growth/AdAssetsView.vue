<template>
  <el-card class="page-card" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >素材库<HelpTip
                content="素材库；柜机播放与曝光统计接入前仅支持后台预览。"
                aria-label="素材库说明"
            /></span>
            <span class="hint">当前仅支持后台预览</span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-if="crud.hasSelection"
            v-hasPermi="['ops:ad:edit']"
            type="warning"
            :loading="batchLoading === 'deactivate'"
            @click="batchDeactivate"
          >
            批量停用
          </el-button>
          <el-button
            v-if="crud.hasSelection"
            v-hasPermi="['ops:ad:edit']"
            type="danger"
            :loading="batchLoading === 'delete'"
            @click="batchDelete"
          >
            批量删除
          </el-button>
          <input
            ref="fileInput"
            type="file"
            accept=".jpg,.jpeg,.png,.webp,.gif,.mp4,.webm"
            class="hidden-input"
            @change="onPickFile"
          />
          <el-button
            v-hasPermi="['ops:ad:edit']"
            type="primary"
            :loading="uploading"
            @click="openUpload"
          >
            上传素材
          </el-button>
        </div>
      </div>
    </template>

    <div v-if="uploadOpen" class="upload-box">
      <div class="upload-row">
        <el-input v-model="uploadForm.title" placeholder="素材标题" style="width: 220px" />
        <el-select v-model="uploadForm.assetType" style="width: 120px">
          <el-option label="图片" value="IMAGE" />
          <el-option label="视频" value="VIDEO" />
        </el-select>
        <el-input-number
          v-model="uploadForm.durationSeconds"
          :min="0"
          :max="3600"
          placeholder="时长(秒)"
        />
        <el-button @click="fileInput?.click()">选择文件</el-button>
        <span v-if="selectedFile" class="muted">{{ selectedFile.name }}</span>
        <el-button type="primary" :loading="uploading" @click="doUpload">上传</el-button>
        <el-button @click="cancelUpload">取消</el-button>
      </div>
      <p class="muted">
        先填标题/类型/时长，再选文件，最后点上传。图片 JPG/PNG/WEBP/GIF，视频 MP4/WEBM，不超过
        50MB；图片建议时长 10s，视频留 0 使用原始时长。不支持上传 H5 页面文件（字典中的 H5
        仅为历史数据展示）。
      </p>
    </div>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="标题 / 类型 / 状态"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="类型">
        <el-select
          v-model="assetTypeFilter"
          clearable
          placeholder="全部"
          style="width: 110px"
          @change="search"
        >
          <el-option label="图片" value="IMAGE" />
          <el-option label="视频" value="VIDEO" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-select
          v-model="statusFilter"
          clearable
          placeholder="全部"
          style="width: 110px"
          @change="search"
        >
          <el-option label="在用" value="ACTIVE" />
          <el-option label="停用" value="INACTIVE" />
        </el-select>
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
          row-key="assetId"
          selectable
          :actions="rowActions"
          :action-width="140"
          actions-testid="ad-asset"
          sort-field-label="素材编号"
          :csv="csvOptions"
          @action="onAction"
        >
          <el-table-column
            prop="assetId"
            label="素材编号"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column prop="title" label="标题" min-width="160" />
          <el-table-column
            label="类型"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ typeLabel(row.assetType) }}</template>
          </el-table-column>
          <el-table-column
            label="预览"
            width="120"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-image
                v-if="row.assetType === 'IMAGE' && row.previewUrl && row.status === 'ACTIVE'"
                :src="row.previewUrl"
                fit="cover"
                class="asset-thumb"
                :preview-src-list="[row.previewUrl]"
                preview-teleported
              />
              <video
                v-else-if="row.assetType === 'VIDEO' && row.previewUrl && row.status === 'ACTIVE'"
                :src="row.previewUrl"
                controls
                preload="metadata"
                class="asset-thumb"
              />
              <span v-else-if="row.status === 'INACTIVE'">停用不可预览</span>
              <span v-else-if="row.status !== 'ACTIVE'">状态未知不可预览</span>
              <span v-else>暂无</span>
            </template>
          </el-table-column>
          <el-table-column
            label="时长(秒)"
            width="90"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              {{
                row.durationSeconds > 0
                  ? row.durationSeconds
                  : row.assetType === 'VIDEO'
                    ? '原始时长'
                    : '未设置'
              }}
            </template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" :type="row.status === 'ACTIVE' ? 'success' : 'info'">
                {{ displayLabel('enable_status', row.status, '未知状态') }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="上传时间"
            width="170"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog v-model="editVisible" title="编辑素材">
      <el-form label-position="top">
        <el-form-item label="标题">
          <el-input v-model="editForm.title" />
        </el-form-item>
        <el-form-item label="轮播时长(秒)">
          <el-input-number v-model="editForm.durationSeconds" :min="0" :max="3600" />
        </el-form-item>
        <el-form-item label="状态">
          <el-switch
            v-model="editForm.active"
            active-text="在用"
            :inactive-text="displayLabel('enable_status', 'INACTIVE')"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveEdit">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { Delete, EditPen } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api, authFetch } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { displayLabel } from '@aicabinet/shared-dict';
import type { MediaAssetDto } from '@aicabinet/shared-types';
import { validateAdAssetFile } from '@/utils/upload-validate';

const uploading = ref(false);
const saving = ref(false);
const batchLoading = ref<'delete' | 'deactivate' | ''>('');
const keyword = ref('');
const assetTypeFilter = ref('');
const statusFilter = ref('');

// 关键词/类型/状态由后端 SQL 过滤（此前拉全量封顶 50 页再过滤，超量静默截断）
const crud = useCrudTable<MediaAssetDto>({
  rowKey: (r) => r.assetId,
  fetchPage: async (params) => {
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    const kw = keyword.value.trim();
    // 中文类型/状态标签翻成值走精确筛选，避免 q 匹配不到中文
    const typeByLabel = kw === '图片' ? 'IMAGE' : kw === '视频' ? 'VIDEO' : '';
    const statusByLabel =
      kw === '在用' ? 'ACTIVE' : kw === displayLabel('enable_status', 'INACTIVE') ? 'INACTIVE' : '';
    if (kw && !typeByLabel && !statusByLabel) q.set('q', kw);
    const assetType = assetTypeFilter.value || typeByLabel;
    const status = statusFilter.value || statusByLabel;
    if (assetType) q.set('assetType', assetType);
    if (status) q.set('status', status);
    const data = await api.request<{ items: MediaAssetDto[]; total: number }>(
      AdminEndpoints.adAssetsList(q),
      'GET'
    );
    return { items: data.items || [], total: Number(data.total) || 0 };
  }
  // 服务端分页且后端未提供 sortDir：禁用本地排序（只排当前页是假顺序），按服务端默认顺序展示
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '素材库',
  exportPerm: 'ops:ad:export',
  headers: ['ID', '标题', '类型', '时长(秒)', '状态', '上传时间'],
  toRows: (rows) =>
    rows.map((r) => [
      r.assetId,
      r.title,
      typeLabel(r.assetType),
      r.durationSeconds > 0 ? r.durationSeconds : '',
      displayLabel('enable_status', r.status),
      formatDateTime(r.createdAt)
    ])
};

const fileInput = ref<HTMLInputElement | null>(null);
const selectedFile = ref<File | null>(null);
const uploadOpen = ref(false);
const uploadForm = ref({ title: '', assetType: 'IMAGE', durationSeconds: 10 });
const editVisible = ref(false);
const editForm = ref({ assetId: 0, title: '', durationSeconds: 10, active: true });

function search() {
  void crud.search();
}

function reset() {
  keyword.value = '';
  assetTypeFilter.value = '';
  statusFilter.value = '';
  void crud.search();
}

function rowActions(_row: MediaAssetDto): CrudRowAction[] {
  return [
    { key: 'edit', label: '编辑', icon: EditPen, type: 'primary', perm: 'ops:ad:edit' },
    { key: 'delete', label: '删除', icon: Delete, type: 'danger', perm: 'ops:ad:edit' }
  ];
}

function onAction({ key, row }: { key: string; row: MediaAssetDto }) {
  if (key === 'edit') openEdit(row);
  else if (key === 'delete') void removeAsset(row);
}

function openUpload() {
  // 此前点「上传素材」立刻弹文件框、选完即传，标题/类型/时长表单根本来不及填
  // （永远以空标题+IMAGE+10s 上传，视频素材必被类型校验打回）。现只展开表单。
  uploadOpen.value = true;
  uploadForm.value = { title: '', assetType: 'IMAGE', durationSeconds: 10 };
  selectedFile.value = null;
  if (fileInput.value) fileInput.value.value = '';
}

function cancelUpload() {
  uploadOpen.value = false;
  selectedFile.value = null;
  if (fileInput.value) fileInput.value.value = '';
}

function onPickFile() {
  const file = fileInput.value?.files?.[0];
  if (!file) return;
  selectedFile.value = file;
  // 按文件自动切类型/时长，避免选了视频却以 IMAGE+10s 提交被校验打回
  const isVideo = /\.(mp4|webm)$/i.test(file.name) || file.type.startsWith('video/');
  uploadForm.value.assetType = isVideo ? 'VIDEO' : 'IMAGE';
  uploadForm.value.durationSeconds = isVideo ? 0 : 10;
  if (!uploadForm.value.title.trim()) {
    uploadForm.value.title = file.name.replace(/\.[^.]+$/, '');
  }
}

function doUpload() {
  if (uploading.value) return;
  if (!uploadForm.value.title.trim()) {
    ElMessage.warning('请填写素材标题');
    return;
  }
  if (!selectedFile.value) {
    ElMessage.warning('请先选择文件');
    return;
  }
  void doUploadFile(selectedFile.value);
}

async function doUploadFile(file: File) {
  const assetType = uploadForm.value.assetType === 'VIDEO' ? 'VIDEO' : 'IMAGE';
  const check = validateAdAssetFile(file, assetType);
  if (!check.ok) {
    ElMessage.warning(check.message);
    return;
  }
  uploading.value = true;
  try {
    const base =
      (import.meta.env.VITE_API_BASE || '').replace(/\/$/, '') || globalThis.location.origin;
    const fd = new FormData();
    fd.append('file', file);
    fd.append('title', uploadForm.value.title.trim());
    fd.append('assetType', uploadForm.value.assetType);
    fd.append('durationSeconds', String(uploadForm.value.durationSeconds || 0));
    const res = await authFetch(`${base}${AdminEndpoints.adAssets}`, {
      method: 'POST',
      body: fd
    });
    const json = await res.json().catch(() => ({}));
    if (!res.ok || json.code !== 0) {
      throw new Error(json.message || `上传失败 (${res.status})`);
    }
    ElMessage.success('上传成功');
    uploadOpen.value = false;
    selectedFile.value = null;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '上传失败');
  } finally {
    uploading.value = false;
    if (fileInput.value) fileInput.value.value = '';
  }
}

function openEdit(row: MediaAssetDto) {
  editForm.value = {
    assetId: row.assetId,
    title: row.title,
    durationSeconds: row.durationSeconds,
    active: row.status === 'ACTIVE'
  };
  editVisible.value = true;
}

async function saveEdit() {
  // 后端 safeTitle 对空标题回退旧标题：不清前端拦就会「已保存」但标题没变，运营误判生效
  if (!editForm.value.title.trim()) {
    ElMessage.warning('请填写素材标题');
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.adAsset(editForm.value.assetId), 'PUT', {
      title: editForm.value.title.trim(),
      durationSeconds: editForm.value.durationSeconds,
      status: editForm.value.active ? 'ACTIVE' : 'INACTIVE'
    });
    ElMessage.success('已保存');
    editVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function removeAsset(row: MediaAssetDto) {
  try {
    await ElMessageBox.confirm(`确认删除素材「${row.title}」？删除后不可恢复。`, '删除素材', {
      type: 'warning',
      confirmButtonText: '删除',
      cancelButtonText: '取消'
    });
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.adAsset(row.assetId), 'DELETE');
    ElMessage.success('已删除');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败');
  }
}

async function batchDelete() {
  const targets = crud.pickSelected(crud.displayItems);
  if (!targets.length) {
    ElMessage.warning('请先勾选素材');
    return;
  }
  try {
    await ElMessageBox.confirm(`确认删除选中的 ${targets.length} 个素材？`, '批量删除', {
      type: 'warning'
    });
  } catch {
    return;
  }
  batchLoading.value = 'delete';
  const results = await Promise.allSettled(
    targets.map((row) => api.request(AdminEndpoints.adAsset(row.assetId), 'DELETE'))
  );
  batchLoading.value = '';
  const ok = results.filter((r) => r.status === 'fulfilled').length;
  if (ok < targets.length)
    ElMessage.warning(`批量删除完成：成功 ${ok}，失败 ${targets.length - ok}`);
  else ElMessage.success(`批量删除完成：成功 ${ok}，失败 0`);
  await crud.load();
}

async function batchDeactivate() {
  const targets = crud.pickSelected(crud.displayItems).filter((r) => r.status === 'ACTIVE');
  if (!targets.length) {
    ElMessage.warning('请先勾选在用素材');
    return;
  }
  batchLoading.value = 'deactivate';
  const results = await Promise.allSettled(
    targets.map((row) =>
      api.request(AdminEndpoints.adAsset(row.assetId), 'PUT', {
        title: row.title,
        durationSeconds: row.durationSeconds,
        status: 'INACTIVE'
      })
    )
  );
  batchLoading.value = '';
  const ok = results.filter((r) => r.status === 'fulfilled').length;
  if (ok < targets.length)
    ElMessage.warning(`批量停用完成：成功 ${ok}，失败 ${targets.length - ok}`);
  else ElMessage.success(`批量停用完成：成功 ${ok}，失败 0`);
  await crud.load();
}

function typeLabel(type: string) {
  return displayLabel('ad_asset_type', type, '未知');
}

function formatDateTime(iso?: string) {
  if (!iso) return '暂无';
  return new Date(iso).toLocaleString('zh-CN', { hour12: false, timeZone: 'Asia/Shanghai' });
}
</script>

<style scoped>
.hidden-input {
  display: none;
}
.upload-box {
  margin-bottom: 14px;
  padding: var(--space-3);
  border: 1px dashed var(--el-border-color);
  border-radius: 8px;
}
.upload-row {
  display: flex;
  gap: 10px;
  align-items: center;
  flex-wrap: wrap;
}
.asset-thumb {
  width: 64px;
  height: 64px;
  border-radius: 6px;
}
.muted {
  margin: var(--space-2) 0 0;
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
</style>
