<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >固件版本<HelpTip
                content="支持发布与灰度；柜机需自行安装，后台不下发自动安装。灰度% 按 deviceId 哈希分桶命中（1–99 抽样，100=全量）；填了定向设备白名单时只推名单内设备（白名单优先于灰度）。后台只登记版本与下载地址，不推送安装，柜机自行下载安装；升级进度需开启「升级进度上报」开关，关闭时设备不上报、下方进度表为空表（不是页面故障）。"
                aria-label="固件发布口径"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-hasPermi="['ops:ota:publish']"
            type="danger"
            plain
            :disabled="!hasUnpublishableSelection"
            :loading="batchUnpublishing"
            @click="batchUnpublish"
          >
            批量下架
          </el-button>
          <el-button v-hasPermi="['ops:ota:publish']" type="primary" @click="openPublish"
            >发布版本</el-button
          >
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="searchReleases">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="版本 / 渠道 / 最低版本 / 说明…"
          @keyup.enter="searchReleases"
          @clear="searchReleases"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="searchReleases">查询</el-button>
        <el-button @click="resetReleases">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          auto-refresh
          selectable
          :actions="rowActions"
          :action-width="100"
          actions-testid="ota"
          :empty-text="
            keyword.trim()
              ? `未找到与「${keyword.trim()}」相关的固件版本，可清空关键词查看全部`
              : '暂无固件版本'
          "
          :csv="csvOptions"
          @action="onAction"
        >
          <el-table-column prop="appVersion" label="版本" min-width="120" class-name="col-text" />
          <el-table-column prop="channel" label="渠道" width="100" class-name="col-text">
            <template #default="{ row }">{{ channelLabel(row.channel) }}</template>
          </el-table-column>
          <el-table-column
            prop="status"
            label="状态"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ statusLabel(row.status) }}</template>
          </el-table-column>
          <el-table-column
            label="强制"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.mandatory ? '是' : '否' }}</template>
          </el-table-column>
          <el-table-column
            label="灰度%"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.grayPercent ?? 100 }}</template>
          </el-table-column>
          <el-table-column
            label="定向设备"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag v-if="row.deviceAllowlist?.length" size="small" type="warning" effect="plain">
                {{ row.deviceAllowlist.length }} 台
              </el-tag>
              <span v-else>{{ (row.grayPercent ?? 100) >= 100 ? '全量' : '按灰度' }}</span>
            </template>
          </el-table-column>
          <el-table-column prop="minVersion" label="最低版本" width="110" class-name="col-text" />
          <el-table-column
            align="center"
            label="发布时间"
            width="168"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-datetime">{{ formatDateTime(row.publishedAt) }}</span>
            </template>
          </el-table-column>
          <el-table-column
            prop="releaseNotes"
            label="说明"
            min-width="180"
            class-name="col-text"
            label-class-name="col-text"
          />
        </CrudTable>
      </div>
    </div>
  </el-card>

  <!-- O2：设备侧上报的升级进度（下载/安装）。数据源同受 ota.progress.enabled 控制：
       开关关闭时设备不上报，这里就是空表 —— 这是「没上报」而不是「页面坏了」，故给出明确空态。 -->
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >升级进度<HelpTip
                content="设备上报的下载/安装进度；未开启「升级进度上报」开关时设备不上报，这里显示空表不是页面故障。"
                aria-label="升级进度说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-input
            v-model="progressKeyword"
            clearable
            placeholder="设备编号 / 版本 / 失败原因…"
            style="width: 220px"
            @keyup.enter="loadProgress"
            @clear="loadProgress"
          />
          <el-select v-model="progressStatus" style="width: 150px" @change="loadProgress">
            <el-option label="全部状态" value="" />
            <el-option
              v-for="s in PROGRESS_STATUSES"
              :key="s"
              :label="progressStatusLabel(s)"
              :value="s"
            />
          </el-select>
          <el-button :icon="Refresh" :loading="progressLoading" @click="loadProgress"
            >刷新</el-button
          >
        </div>
      </div>
    </template>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <el-table
          v-loading="progressLoading"
          :data="progressItems"
          stripe
          border
          class="report-table"
          row-key="deviceId"
          empty-text=" "
        >
          <template #empty
            ><el-empty
              v-if="progressHydrated && !progressLoading"
              :description="
                progressLoadFailed
                  ? '升级进度加载失败，请刷新重试'
                  : progressKeyword.trim()
                    ? `未找到与「${progressKeyword.trim()}」相关的升级进度，可清空关键词查看全部`
                    : '暂无升级进度上报'
              "
          /></template>
          <el-table-column
            prop="deviceId"
            label="设备"
            min-width="140"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column
            label="当前版本"
            width="120"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">{{ row.appVersion || '—' }}</template>
          </el-table-column>
          <el-table-column
            label="目标版本"
            width="120"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">{{ row.targetVersion || '—' }}</template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="progressStatusTagType(row.upgradeStatus)" size="small" effect="plain">
                {{ progressStatusLabel(row.upgradeStatus) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="进度"
            width="170"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-progress :percentage="clampPercent(row.progressPercent)" :stroke-width="12" />
            </template>
          </el-table-column>
          <el-table-column
            label="失败原因"
            min-width="160"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">{{ row.errorMessage || '—' }}</template>
          </el-table-column>
          <el-table-column
            label="最近上报"
            width="168"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-datetime">{{ formatDateTime(row.updatedAt) }}</span>
            </template>
          </el-table-column>
        </el-table>
      </div>
    </div>
  </el-card>

  <el-dialog v-model="dialog" title="发布固件版本" class="dialog-wide" destroy-on-close>
    <el-form label-width="auto">
      <div class="form-group-title">版本信息</div>
      <el-row :gutter="16">
        <el-col :span="12">
          <el-form-item label="版本号" required>
            <el-input v-model="form.appVersion" placeholder="例如 1.2.0" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="发布渠道" required>
            <el-select
              v-model="form.channel"
              filterable
              style="width: 100%"
              placeholder="选择发布渠道"
            >
              <!-- 后端 channel 白名单仅 stable/beta：canary/internal 选项此前必吃 400 -->
              <el-option label="稳定版" value="stable" />
              <el-option label="测试版" value="beta" />
            </el-select>
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="最低兼容版本">
            <el-input v-model="form.minVersion" placeholder="可选；低于该版本的柜机不推送" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="强制升级">
            <el-switch v-model="form.mandatory" />
            <span class="field-hint inline">开启后柜机须升级成功才能继续营业</span>
          </el-form-item>
        </el-col>
      </el-row>

      <div class="form-group-title">发布包</div>
      <el-row :gutter="16">
        <el-col :span="24">
          <el-form-item label="下载地址" required>
            <el-input
              v-model="form.downloadUrl"
              placeholder="固件安装包的公网下载地址（https://…）"
            />
          </el-form-item>
        </el-col>
        <el-col :span="24">
          <el-form-item label="文件校验码" required>
            <el-input
              v-model="form.checksumSha256"
              :maxlength="64"
              show-word-limit
              placeholder="必填，64 位十六进制；柜机下载后用于校验固件是否完整"
            />
          </el-form-item>
        </el-col>
      </el-row>

      <div class="form-group-title">发布范围</div>
      <el-row :gutter="16">
        <el-col :span="12">
          <el-form-item label="灰度比例">
            <el-input-number v-model="form.grayPercent" :min="1" :max="100" style="width: 100%" />
            <HelpTip content="按比例随机抽取柜机试用，100 表示全量" aria-label="灰度比例说明" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="定向设备">
            <el-select
              v-model="form.deviceAllowlist"
              multiple
              filterable
              clearable
              placeholder="留空则按灰度比例"
              style="width: 100%"
            >
              <el-option
                v-for="d in deviceOptions"
                :key="d.deviceId"
                :label="`${d.deviceName || d.deviceId}（${d.deviceId}）`"
                :value="d.deviceId"
              />
            </el-select>
            <HelpTip
              content="指定后仅这些柜机收到该版本（优先于灰度比例）"
              aria-label="定向设备说明"
            />
          </el-form-item>
        </el-col>
        <el-col :span="24">
          <el-form-item label="版本说明">
            <el-input
              v-model="form.releaseNotes"
              type="textarea"
              :rows="3"
              placeholder="本次更新内容，展示在版本记录中"
            />
          </el-form-item>
        </el-col>
      </el-row>
    </el-form>
    <template #footer>
      <el-button @click="dialog = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="publish">发布</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, h, onMounted, reactive, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { CircleClose, Refresh } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useDeviceOptions } from '@/composables/useDeviceOptions';
import { formatDateTime } from '@aicabinet/shared-uni/format';

function statusLabel(s?: string) {
  const m: Record<string, string> = {
    DRAFT: '草稿',
    PUBLISHED: '已发布',
    UNPUBLISHED: '已下架',
    ARCHIVED: '已归档'
  };
  return (s && m[s]) || (s ? '未知' : '暂无');
}

function channelLabel(c?: string) {
  const m: Record<string, string> = {
    stable: '稳定版',
    beta: '测试版',
    canary: '灰度',
    internal: '内部'
  };
  return (c && m[c]) || (c ? '未知' : '暂无');
}

/** 与后端 OtaService.ALLOWED_PROGRESS_STATUS 对齐（未知状态后端直接 400，不会落库）。 */
const PROGRESS_STATUSES = ['IDLE', 'DOWNLOADING', 'INSTALLING', 'SUCCESS', 'FAILED'] as const;

function progressStatusLabel(s?: string) {
  const m: Record<string, string> = {
    IDLE: '空闲',
    DOWNLOADING: '下载中',
    INSTALLING: '安装中',
    SUCCESS: '已成功',
    FAILED: '失败'
  };
  return (s && m[s]) || (s ? '未知' : '暂无');
}

function progressStatusTagType(s?: string): 'success' | 'info' | 'warning' | 'danger' {
  if (s === 'SUCCESS') return 'success';
  if (s === 'FAILED') return 'danger';
  if (s === 'DOWNLOADING' || s === 'INSTALLING') return 'warning';
  return 'info';
}

/** 进度条只接受 0-100；后端已 clamp，这里再兜一层，避免脏数据把进度条画爆。 */
function clampPercent(v?: number) {
  if (typeof v !== 'number' || Number.isNaN(v)) return 0;
  return Math.min(100, Math.max(0, Math.round(v)));
}

interface OtaRelease {
  releaseId?: number;
  appVersion?: string;
  channel?: string;
  downloadUrl?: string;
  checksumSha256?: string;
  releaseNotes?: string;
  mandatory?: boolean;
  minVersion?: string;
  status?: string;
  publishedAt?: string;
  grayPercent?: number;
  deviceAllowlist?: string[];
}

/** 对应后端 OtaUpgradeProgressDto（GET /ops/ota/reports）。 */
interface OtaProgress {
  deviceId?: string;
  appVersion?: string | null;
  targetVersion?: string | null;
  upgradeStatus?: string;
  progressPercent?: number;
  errorMessage?: string | null;
  reportedAt?: string;
  updatedAt?: string;
}

const { deviceOptions, loadDeviceOptions } = useDeviceOptions();
const route = useRoute();
// 深链定位：?keyword= 落版本表关键词，?deviceId= 落升级进度关键词（跳当前记录）
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
const saving = ref(false);
const batchUnpublishing = ref(false);

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态防护 / 空态 全部内建（挂载后自动首查）
const crud = useCrudTable<OtaRelease>({
  rowKey: (r) => r.releaseId ?? `${r.appVersion}-${r.channel}`,
  fetchPage: (params) => {
    const q = new URLSearchParams({
      page: String(params.page),
      size: String(params.size)
    });
    if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
    return api.request<OtaRelease[] | { items: OtaRelease[]; total: number }>(
      AdminEndpoints.otaReleasesList(q),
      'GET'
    );
  }
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '固件版本',
  exportPerm: 'ops:ota:export',
  headers: [
    '发布ID',
    '版本',
    '渠道',
    '状态',
    '强制',
    '灰度%',
    '定向设备数',
    '最低版本',
    '发布时间',
    '说明'
  ],
  toRows: (rows) =>
    rows.map((r) => [
      r.releaseId ?? '',
      r.appVersion || '',
      channelLabel(r.channel),
      statusLabel(r.status),
      r.mandatory ? '是' : '否',
      r.grayPercent ?? 100,
      r.deviceAllowlist?.length ?? 0,
      r.minVersion || '',
      formatDateTime(r.publishedAt) || '',
      r.releaseNotes || ''
    ])
};

function searchReleases() {
  void crud.search();
}

function resetReleases() {
  keyword.value = '';
  void crud.search();
}

// ── O2 升级进度 ────────────────────────────────────────────────────────────
const progressStatus = ref('');
const progressKeyword = ref(typeof route.query.deviceId === 'string' ? route.query.deviceId : '');
const progressLoading = ref(false);
const progressHydrated = ref(false);
const progressLoadFailed = ref(false);
const progressItems = ref<OtaProgress[]>([]);

function rowActions(row: OtaRelease): CrudRowAction[] {
  return row.status === 'PUBLISHED'
    ? [
        {
          key: 'unpublish',
          label: '下架',
          icon: CircleClose,
          type: 'danger',
          perm: 'ops:ota:publish'
        }
      ]
    : [];
}

function onAction({ key, row }: { key: string; row: OtaRelease }) {
  if (key === 'unpublish') void unpublish(row);
}

/** 勾选中可下架的已发布版本；未勾选时为空。 */
const unpublishableSelected = computed(() => {
  if (!crud.hasSelection) return [];
  return crud
    .pickSelected(crud.items)
    .filter(
      (r): r is OtaRelease & { releaseId: number } =>
        r.status === 'PUBLISHED' && r.releaseId != null
    );
});
const hasUnpublishableSelection = computed(() => unpublishableSelected.value.length > 0);

const dialog = ref(false);
const form = reactive({
  appVersion: '',
  channel: 'stable',
  downloadUrl: '',
  checksumSha256: '',
  releaseNotes: '',
  mandatory: false,
  minVersion: '',
  grayPercent: 100,
  deviceAllowlist: [] as string[]
});

/** 拉取设备升级进度（不分页：后端固定返回最近 N 条，按最近上报倒序）。 */
let progressSeq = 0;
async function loadProgress() {
  const seq = ++progressSeq;
  progressLoading.value = true;
  try {
    const q = new URLSearchParams();
    if (progressStatus.value) q.set('status', progressStatus.value);
    if (progressKeyword.value.trim()) q.set('keyword', progressKeyword.value.trim());
    const data = await api.request<OtaProgress[]>(
      AdminEndpoints.otaReports(q.size ? q : undefined),
      'GET'
    );
    if (seq !== progressSeq) return; // 连续切状态筛选：过期响应不得覆盖
    progressItems.value = Array.isArray(data) ? data : [];
    progressLoadFailed.value = false;
  } catch (e) {
    if (seq !== progressSeq) return;
    progressLoadFailed.value = true;
    ElMessage.error(e instanceof Error ? e.message : '加载升级进度失败');
  } finally {
    if (seq === progressSeq) {
      progressHydrated.value = true;
      progressLoading.value = false;
    }
  }
}

function openPublish() {
  form.appVersion = '';
  form.channel = 'stable';
  form.downloadUrl = '';
  form.checksumSha256 = '';
  form.releaseNotes = '';
  form.mandatory = false;
  form.minVersion = '';
  form.grayPercent = 100;
  form.deviceAllowlist = [];
  dialog.value = true;
  void loadDeviceOptions();
}

async function publish() {
  const appVersion = form.appVersion.trim();
  const channel = form.channel.trim() || 'stable';
  const downloadUrl = form.downloadUrl.trim();
  const checksumSha256 = form.checksumSha256.trim().toLowerCase();
  if (!appVersion) {
    ElMessage.warning('请填写版本号');
    return;
  }
  // 与后端 OtaService 同口径 fail-closed：下载地址须 https、校验码必填 64 位十六进制，
  // 不能只靠表单 required 标记——此前校验码可空提交，直到后端 400 才暴露。
  let parsedUrl: URL | null = null;
  try {
    parsedUrl = new URL(downloadUrl);
  } catch {
    parsedUrl = null;
  }
  if (!parsedUrl || parsedUrl.protocol !== 'https:' || !parsedUrl.hostname || parsedUrl.username) {
    ElMessage.warning('下载地址必填且须为 https:// 开头的公网地址（不得内嵌账号口令）');
    return;
  }
  if (!/^[0-9a-f]{64}$/.test(checksumSha256)) {
    ElMessage.warning('文件校验码必填且须为 64 位十六进制（SHA-256）');
    return;
  }
  // H09：发布即时对设备端生效（status:'PUBLISHED'），与下架同级危险操作，需二次确认；
  // 确认框必须展示下载地址与完整校验码供人工核对，推错包是全车队事故。
  const scopeText = form.deviceAllowlist.length
    ? `指定 ${form.deviceAllowlist.length} 台设备`
    : form.grayPercent < 100
      ? `灰度 ${form.grayPercent}%`
      : '全量设备';
  const confirmLines = [
    `版本：${appVersion}（${channelLabel(channel)}）`,
    `发布范围：${scopeText} · 强制升级${form.mandatory ? '开' : '关'}`,
    ...(form.minVersion.trim() ? [`最低兼容版本：${form.minVersion.trim()}`] : []),
    `下载地址：${downloadUrl}`,
    `文件校验码（SHA-256）：${checksumSha256}`,
    '发布后设备端将立即收到更新，请逐项核对无误后再确认。'
  ];
  try {
    await ElMessageBox.confirm(
      h(
        'div',
        { style: 'word-break: break-all; line-height: 1.7' },
        confirmLines.map((line) => h('div', line))
      ),
      '发布版本',
      {
        type: 'warning',
        confirmButtonText: '确认发布',
        cancelButtonText: '取消'
      }
    );
  } catch {
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.otaReleases, 'POST', {
      appVersion,
      channel,
      downloadUrl,
      checksumSha256,
      releaseNotes: form.releaseNotes.trim() || undefined,
      mandatory: form.mandatory,
      minVersion: form.minVersion.trim() || undefined,
      grayPercent: form.grayPercent,
      deviceAllowlist: form.deviceAllowlist.length ? form.deviceAllowlist : undefined,
      status: 'PUBLISHED'
    });
    ElMessage.success('已发布');
    dialog.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '发布失败');
  } finally {
    saving.value = false;
  }
}

async function unpublish(row: OtaRelease) {
  if (row.releaseId == null) {
    ElMessage.error('该版本缺少 ID，无法下架');
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认下架版本 ${row.appVersion}？设备端将停止收到该版本。`,
      '下架版本',
      {
        type: 'warning',
        confirmButtonText: '下架',
        cancelButtonText: '取消'
      }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.otaReleaseUnpublish(row.releaseId), 'POST', {});
    ElMessage.success('已下架');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '下架失败');
  }
}

/** 批量下架勾选中的已发布版本。 */
async function batchUnpublish() {
  const targets = unpublishableSelected.value;
  if (!targets.length) {
    ElMessage.warning(
      crud.hasSelection ? '勾选行中没有「已发布」的版本' : '请先勾选需要下架的版本'
    );
    return;
  }
  try {
    await ElMessageBox.confirm(
      `确认下架 ${targets.length} 个已发布版本？设备端将停止收到这些版本。`,
      '批量下架',
      {
        type: 'warning',
        confirmButtonText: '下架',
        cancelButtonText: '取消'
      }
    );
  } catch {
    return;
  }
  batchUnpublishing.value = true;
  let ok = 0;
  let fail = 0;
  try {
    for (const row of targets) {
      try {
        await api.request(AdminEndpoints.otaReleaseUnpublish(row.releaseId), 'POST', {});
        ok += 1;
      } catch {
        fail += 1;
      }
    }
    if (fail === 0) {
      ElMessage.success(`已下架 ${ok} 个版本`);
    } else {
      ElMessage.warning(`成功 ${ok} 个，失败 ${fail} 个`);
    }
    await crud.load();
  } finally {
    batchUnpublishing.value = false;
  }
}

// 主列表由 useCrudTable 挂载后自动首查；这里只补拉设备升级进度
onMounted(() => {
  void loadProgress();
});

// keep-alive 复用时深链变化须重新落位（keyword→版本表，deviceId→升级进度）
watch(
  () => [route.query.keyword, route.query.deviceId] as const,
  ([kw, deviceId]) => {
    const nextKeyword = typeof kw === 'string' ? kw : '';
    if (nextKeyword !== keyword.value) {
      keyword.value = nextKeyword;
      void crud.search();
    }
    const nextDevice = typeof deviceId === 'string' ? deviceId : '';
    if (nextDevice !== progressKeyword.value) {
      progressKeyword.value = nextDevice;
      void loadProgress();
    }
  }
);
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
.field-hint.inline {
  margin-top: 0;
  margin-left: var(--space-2);
}
</style>
