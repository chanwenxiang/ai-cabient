<template>
  <el-card class="page-card" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >投放计划<HelpTip
                content="投放后消费者小程序首页（开门页）可拉取素材并回传曝光/完播/点击。"
                aria-label="投放计划说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-if="crud.hasSelection"
            v-hasPermi="['ops:ad:edit']"
            type="warning"
            :loading="batchLoading === 'stop'"
            @click="batchStop"
          >
            批量停止
          </el-button>
          <el-button v-hasPermi="['ops:ad:edit']" type="primary" @click="openCreate">
            新建投放
          </el-button>
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="名称 / 状态"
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
          row-key="campaignId"
          selectable
          :actions="rowActions"
          :action-width="200"
          actions-testid="ad-campaign"
          empty-text="暂无投放计划"
          sort-field-label="活动编号"
          :csv="csvOptions"
          @action="onAction"
        >
          <el-table-column
            prop="campaignId"
            label="活动编号"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column prop="name" label="名称" min-width="160" />
          <el-table-column
            label="状态"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" :type="statusType(row.status)">{{
                statusLabel(row.status)
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="范围"
            width="120"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                :type="row.channel === 'MINI_PROGRAM' ? 'warning' : 'info'"
                size="small"
                style="margin-right: 6px"
              >
                {{ channelLabel(row.channel) }}
              </el-tag>
              {{ scopeLabel(row) }}
            </template>
          </el-table-column>
          <el-table-column
            label="素材"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ (row.assetIds || []).length }} 个</template>
          </el-table-column>
          <el-table-column
            label="曝光"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.impressionCount ?? '未统计' }}</template>
          </el-table-column>
          <el-table-column
            label="完播"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.completeCount ?? '未统计' }}</template>
          </el-table-column>
          <el-table-column
            label="完播率"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              {{ reportRateText(row.completeCount, row.impressionCount) }}
            </template>
          </el-table-column>
          <el-table-column
            label="柜机数"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{
              Array.isArray(row.deviceIds) ? row.deviceIds.length : '暂无'
            }}</template>
          </el-table-column>
          <el-table-column
            label="时间窗"
            min-width="220"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              {{ formatRange(row) }}
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog
      v-model="dialogVisible"
      :title="editingId ? '编辑投放' : '新建投放'"
      class="dialog-wide"
    >
      <el-form label-width="auto">
        <div class="form-group-title">投放内容</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="名称">
              <el-input v-model="form.name" placeholder="如：暑期饮料促销" />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="投放端">
              <el-radio-group v-model="form.channel">
                <el-radio value="CABINET_SCREEN">柜机屏</el-radio>
                <el-radio value="MINI_PROGRAM">小程序轮播位</el-radio>
              </el-radio-group>
            </el-form-item>
          </el-col>
          <el-col v-if="form.channel === 'MINI_PROGRAM'" :span="24">
            <el-form-item label="跳转链接">
              <el-input
                v-model="form.linkUrl"
                placeholder="小程序内页面路径，如 /pages/coupons/coupons（可空）"
              />
            </el-form-item>
          </el-col>
        </el-row>

        <div class="form-group-title">投放范围</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="投放范围">
              <el-radio-group v-model="form.deviceScope">
                <el-radio value="ALL">{{
                  form.channel === 'MINI_PROGRAM' ? '全部场景' : '全部设备'
                }}</el-radio>
                <el-radio value="SPECIFIC">{{
                  form.channel === 'MINI_PROGRAM' ? '指定柜机场景' : '指定设备'
                }}</el-radio>
              </el-radio-group>
            </el-form-item>
          </el-col>
          <el-col v-if="form.deviceScope === 'SPECIFIC'" :span="12">
            <el-form-item label="选择设备">
              <el-select
                v-model="form.deviceIds"
                multiple
                filterable
                placeholder="选择柜机"
                style="width: 100%"
              >
                <el-option
                  v-for="d in deviceOptions"
                  :key="d.deviceId"
                  :label="d.deviceName || d.deviceId"
                  :value="d.deviceId"
                />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>

        <div class="form-group-title">投放排期</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="投放时间窗">
              <el-date-picker
                v-model="form.window"
                type="datetimerange"
                :default-time="DEFAULT_DATETIME_RANGE_TIME"
                start-placeholder="开始"
                end-placeholder="结束"
                style="width: 100%"
              />
              <div class="field-hint">留空表示不限时间</div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item>
              <template #label>
                轮播素材
                <HelpTip content="按选择顺序轮播。" aria-label="轮播素材说明" />
              </template>
              <el-select
                v-model="form.assetIds"
                multiple
                placeholder="选择素材"
                style="width: 100%"
              >
                <el-option
                  v-for="a in assets"
                  :key="a.assetId"
                  :label="`${a.title}（${typeLabel(a.assetType)}）`"
                  :value="a.assetId"
                />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="dialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="save">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue';
import { Delete, EditPen, VideoPause, VideoPlay } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { DEFAULT_DATETIME_RANGE_TIME } from '@/utils/date-time-presets';
import { dictOptions, displayLabel } from '@aicabinet/shared-dict';
import type { AdCampaignDto, MediaAssetDto } from '@aicabinet/shared-types';
import { reportRateText } from '@/utils/report-metrics';

const keyword = ref('');
const saving = ref(false);
const batchLoading = ref<'stop' | ''>('');

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建
const crud = useCrudTable<AdCampaignDto>({
  rowKey: (r) => r.campaignId,
  fetchPage: async (params) => {
    const qs = new URLSearchParams({
      page: String(params.page), // 0 起（useCrudTable 已换算）
      size: String(params.size)
    });
    // MA-012：关键词/状态进 query 由后端过滤（原先只过滤当前页、total 仍取服务端 ⇒ 行数≠总数）。
    // 状态是中文标签时（如「投放中」）翻成值再作为 status 参数，保持原有「按标签搜」的可用性。
    const kw = keyword.value.trim();
    if (kw) {
      // 只认完整标签：此前 label.includes(kw) 让「投」这类名称关键词被翻译成状态过滤吞掉
      const byLabel = dictOptions('ad_campaign_status').find((o) => o.label === kw);
      // 状态标签只传 status：此前 q=投放中 与 status=RUNNING 同时传、后端 AND，
      // 名称不含「投放中」就一条都搜不到
      if (byLabel) qs.set('status', byLabel.value);
      else qs.set('q', kw);
    }
    const data = await api.request<{ items: AdCampaignDto[]; total: number }>(
      AdminEndpoints.adCampaignsList(qs),
      'GET'
    );
    return { items: data.items || [], total: Number(data.total) || 0 };
  }
  // 服务端分页且后端未提供 sortDir：禁用本地排序（只排当前页是假顺序），按服务端默认顺序展示
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '投放计划',
  exportPerm: 'ops:ad:export',
  headers: ['ID', '名称', '状态', '投放端', '范围', '素材数', '曝光', '完播', '时间窗'],
  toRows: (rows) =>
    rows.map((r: AdCampaignDto) => [
      r.campaignId,
      r.name,
      statusLabel(r.status),
      channelLabel(r.channel),
      scopeLabel(r),
      (r.assetIds || []).length,
      r.impressionCount ?? '',
      r.completeCount ?? '',
      formatRange(r)
    ])
};

const assets = ref<MediaAssetDto[]>([]);
const deviceOptions = ref<{ deviceId: string; deviceName?: string }[]>([]);
const dialogVisible = ref(false);
const editingId = ref<number | null>(null);
const form = ref<{
  name: string;
  deviceScope: string;
  channel: string;
  linkUrl: string;
  deviceIds: string[];
  assetIds: number[];
  window: [Date, Date] | null;
}>({
  name: '',
  deviceScope: 'ALL',
  channel: 'CABINET_SCREEN',
  linkUrl: '',
  deviceIds: [],
  assetIds: [],
  window: null
});

// 列表首查由 useCrudTable autoLoad（默认 true）在挂载时执行；这里只拉弹窗所需的素材/设备选项
onMounted(() => {
  void loadAssets();
  void loadDevices();
});

function search() {
  void crud.search();
}

function reset() {
  keyword.value = '';
  void crud.search();
}

function rowActions(row: AdCampaignDto): CrudRowAction[] {
  const actions: CrudRowAction[] = [
    { key: 'edit', label: '编辑', icon: EditPen, type: 'primary', perm: 'ops:ad:edit' }
  ];
  if (row.status === 'DRAFT' || row.status === 'STOPPED') {
    actions.push({
      key: 'launch',
      label: '上线',
      icon: VideoPlay,
      type: 'success',
      perm: 'ops:ad:edit'
    });
  }
  if (row.status === 'RUNNING') {
    actions.push({
      key: 'stop',
      label: '停止',
      icon: VideoPause,
      type: 'warning',
      perm: 'ops:ad:edit'
    });
  }
  if (row.status !== 'RUNNING') {
    actions.push({
      key: 'delete',
      label: '删除',
      icon: Delete,
      type: 'danger',
      overflow: true,
      perm: 'ops:ad:edit'
    });
  }
  return actions;
}

function onAction({ key, row }: { key: string; row: AdCampaignDto }) {
  if (key === 'edit') openEdit(row);
  else if (key === 'launch') void launch(row);
  else if (key === 'stop') void stop(row);
  else if (key === 'delete') void removeCampaign(row);
}

async function loadAssets() {
  try {
    // 只列在用素材且分页拉全：此前 size=500 静默截断、停用素材也能选进计划
    const all: MediaAssetDto[] = [];
    for (let page = 0; page < 100; page += 1) {
      const q = new URLSearchParams({ page: String(page), size: '500', status: 'ACTIVE' });
      const data = await api.request<{ items: MediaAssetDto[]; total: number }>(
        AdminEndpoints.adAssetsList(q),
        'GET'
      );
      const items = data.items || [];
      all.push(...items);
      if (!items.length || all.length >= (Number(data.total) || 0)) break;
    }
    assets.value = all;
  } catch (e) {
    assets.value = [];
    ElMessage.warning(e instanceof Error ? `素材选项加载失败：${e.message}` : '素材选项加载失败');
  }
}

async function loadDevices() {
  try {
    deviceOptions.value =
      (await api.request<{ deviceId: string; deviceName?: string }[]>(
        AdminEndpoints.devicesRef,
        'GET'
      )) || [];
  } catch (e) {
    deviceOptions.value = [];
    ElMessage.warning(e instanceof Error ? `设备选项加载失败：${e.message}` : '设备选项加载失败');
  }
}

function openCreate() {
  editingId.value = null;
  form.value = {
    name: '',
    deviceScope: 'ALL',
    channel: 'CABINET_SCREEN',
    linkUrl: '',
    deviceIds: [],
    assetIds: [],
    window: null
  };
  dialogVisible.value = true;
}

function openEdit(row: AdCampaignDto) {
  editingId.value = row.campaignId;
  form.value = {
    name: row.name,
    deviceScope: row.deviceScope,
    channel: row.channel || 'CABINET_SCREEN',
    linkUrl: row.linkUrl || '',
    deviceIds: [...(row.deviceIds || [])],
    assetIds: [...(row.assetIds || [])],
    window: row.startAt && row.endAt ? [new Date(row.startAt), new Date(row.endAt)] : null
  };
  dialogVisible.value = true;
}

async function save() {
  if (saving.value) return;
  if (!form.value.name.trim()) {
    ElMessage.warning('请填写名称');
    return;
  }
  if (!form.value.assetIds.length) {
    ElMessage.warning('请至少选择一个素材');
    return;
  }
  if (form.value.deviceScope === 'SPECIFIC' && !form.value.deviceIds.length) {
    ElMessage.warning('定向投放请选择设备');
    return;
  }
  if (
    form.value.channel === 'MINI_PROGRAM' &&
    form.value.linkUrl.trim() &&
    !form.value.linkUrl.trim().startsWith('/pages/')
  ) {
    ElMessage.warning('跳转链接仅支持小程序内页面路径（/pages/...）');
    return;
  }
  saving.value = true;
  try {
    const body = {
      name: form.value.name.trim(),
      deviceScope: form.value.deviceScope,
      channel: form.value.channel,
      linkUrl: form.value.channel === 'MINI_PROGRAM' ? form.value.linkUrl.trim() || null : null,
      startAt: form.value.window?.[0]?.toISOString() ?? null,
      endAt: form.value.window?.[1]?.toISOString() ?? null,
      assetIds: form.value.assetIds,
      deviceIds: form.value.deviceScope === 'SPECIFIC' ? form.value.deviceIds : []
    };
    if (editingId.value) {
      await api.request(AdminEndpoints.adCampaign(editingId.value), 'PUT', body);
    } else {
      await api.request(AdminEndpoints.adCampaigns, 'POST', body);
    }
    ElMessage.success('已保存');
    dialogVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function launch(row: AdCampaignDto) {
  try {
    await api.request(AdminEndpoints.adCampaignLaunch(row.campaignId), 'POST');
    ElMessage.success('已上线');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '上线失败');
  }
}

async function stop(row: AdCampaignDto) {
  try {
    await api.request(AdminEndpoints.adCampaignStop(row.campaignId), 'POST');
    ElMessage.success('已停止');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '停止失败');
  }
}

async function batchStop() {
  const targets = crud.pickSelected(crud.displayItems).filter((r) => r.status === 'RUNNING');
  if (!targets.length) {
    ElMessage.warning('请先勾选运行中的投放计划');
    return;
  }
  try {
    await ElMessageBox.confirm(`确认停止选中的 ${targets.length} 个投放计划？`, '批量停止', {
      type: 'warning'
    });
  } catch {
    return;
  }
  batchLoading.value = 'stop';
  const results = await Promise.allSettled(
    targets.map((row) => api.request(AdminEndpoints.adCampaignStop(row.campaignId), 'POST'))
  );
  batchLoading.value = '';
  const ok = results.filter((r) => r.status === 'fulfilled').length;
  if (ok < targets.length)
    ElMessage.warning(`批量停止完成：成功 ${ok}，失败 ${targets.length - ok}`);
  else ElMessage.success(`批量停止完成：成功 ${ok}，失败 0`);
  await crud.load();
}

async function removeCampaign(row: AdCampaignDto) {
  try {
    await ElMessageBox.confirm(`确认删除投放计划「${row.name}」？`, '删除投放', {
      type: 'warning',
      confirmButtonText: '删除'
    });
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.adCampaign(row.campaignId), 'DELETE');
    ElMessage.success('已删除');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败');
  }
}

function channelLabel(channel?: string) {
  return channel === 'MINI_PROGRAM'
    ? '小程序'
    : channel === 'CABINET_SCREEN'
      ? '柜机屏'
      : channel
        ? `未知渠道（${channel}）`
        : '未知渠道';
}
function scopeLabel(row: AdCampaignDto) {
  if (row.deviceScope === 'SPECIFIC') return `${(row.deviceIds || []).length} 台定向`;
  if (row.deviceScope !== 'ALL')
    return row.deviceScope ? `未知范围（${row.deviceScope}）` : '未知范围';
  return row.channel === 'MINI_PROGRAM' ? '全部场景' : '全部设备';
}
function statusLabel(s: string) {
  return displayLabel('ad_campaign_status', s, '未知');
}

function statusType(s: string) {
  return (
    ({ DRAFT: 'info', RUNNING: 'success', STOPPED: 'warning' } as Record<string, string>)[s] ||
    'info'
  );
}

function typeLabel(t: string) {
  return displayLabel('ad_asset_type', t, '未知');
}

function formatRange(row: AdCampaignDto) {
  if (!row.startAt && !row.endAt) return '不限';
  const f = (iso?: string) =>
    iso
      ? new Date(iso).toLocaleString('zh-CN', { hour12: false, timeZone: 'Asia/Shanghai' })
      : '暂无';
  return `${f(row.startAt)} ~ ${f(row.endAt)}`;
}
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
.field-hint {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
  line-height: 1.5;
  margin-top: var(--space-1);
}
</style>
