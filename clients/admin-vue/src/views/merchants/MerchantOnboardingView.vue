<template>
  <el-card shadow="never" class="page-card">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >进件工作台<HelpTip
                content="仅登记外部商户号与进件状态，不调用微信/支付宝进件接口，也不新建商户（商户须先在「商户与分账」创建）。审批通过仅表示登记生效，不代表微信/支付宝渠道已开通；每商户每渠道仅一条记录。审批中的记录不可改号；已登记生效记录换号须重新提交审批。"
                aria-label="进件口径"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-if="canReview"
            type="success"
            plain
            :disabled="!hasReviewableSelection"
            :loading="batching === 'approve'"
            @click="batchReview(true)"
          >
            批量通过
          </el-button>
          <el-button
            v-if="canReview"
            type="danger"
            plain
            :disabled="!hasReviewableSelection"
            :loading="batching === 'reject'"
            @click="batchReview(false)"
          >
            批量驳回
          </el-button>
          <el-button v-if="canEdit" type="primary" @click="openCreate">新建进件</el-button>
        </div>
      </div>
    </template>

    <!-- hints 拉取失败时显未知+error：此前 catch→null 后 type 落 success、渠道全显「测试」，
         正式环境接口抖动会被误读成测试模式的绿色成功条 -->
    <el-alert
      :type="hintsFailed ? 'error' : 'warning'"
      :closable="false"
      show-icon
      class="mb"
      :title="
        hintsFailed ? '支付模式加载失败，当前模式未知，请刷新重试' : hints?.hint || '加载登记模式…'
      "
    >
      <template #default>
        <span v-if="hintsFailed">微信 未知 · 支付宝 未知 · 支付分 未知</span>
        <span v-else-if="!hints">加载中…</span>
        <span v-else>
          {{
            hints?.registryOnly ? '模式：仅登记（真实进件未接，审批通过不代表渠道开通）· ' : ''
          }}微信支付配置 {{ hints?.wechatPayLive ? '正式' : '测试' }} · 支付宝支付配置
          {{ hints?.alipayPayLive ? '正式' : '测试' }} · 支付分配置
          {{ hints?.payScoreLive ? '正式' : '测试' }}
        </span>
      </template>
    </el-alert>

    <InlineNotice
      v-if="highlightId != null"
      type="info"
      :closable="false"
      show-icon
      class="mb"
      data-testid="onboarding-focus"
    >
      <template #title>
        已定位进件
        {{
          highlightId
        }}（仅展示该条且不受筛选影响；列表为空表示该进件不存在、不在您的数据范围内或已被删除）。
        <el-button link type="primary" @click="clearHighlight">查看全部进件</el-button>
      </template>
    </InlineNotice>

    <el-form inline class="filter-bar filter-bar--responsive">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="merchantId"
          clearable
          placeholder="商户名称 / 编号 / 外部商户号"
          data-testid="onboarding-keyword-filter"
          @keyup.enter="crud.search()"
          @clear="crud.search()"
        />
      </el-form-item>
      <el-form-item label="渠道" class="filter-item-sm">
        <el-select v-model="channel" clearable placeholder="全部">
          <el-option value="WECHAT" label="微信" />
          <el-option value="ALIPAY" label="支付宝" />
          <el-option value="PAYSCORE" label="微信支付分" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态" class="filter-item-sm">
        <el-select v-model="status" clearable placeholder="全部">
          <el-option value="DRAFT" label="草稿" />
          <el-option value="SUBMITTED" label="已提交" />
          <el-option value="ACTIVE" label="已登记生效" />
          <el-option value="REJECTED" label="已驳回" />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="crud.search()">查询</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <!-- 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 / CSV / 刷新 全部内建（本页无服务端排序） -->
        <CrudTable
          :table="crud"
          row-key="onboardingId"
          selectable
          :actions="showActionColumn ? rowActions : undefined"
          :action-width="180"
          actions-testid="onboarding"
          :empty-text="onboardingEmptyText(emptyInput)"
          :row-class-name="rowClassName"
          :csv="csvOptions"
          @action="onAction"
        >
          <!-- 真空引导出口（加载失败时不显的门控在 CrudTable 组件内，页面不重复写） -->
          <template #empty-extra>
            <div class="empty-guide">
              <p class="muted">{{ onboardingEmptyHint(emptyInput) }}</p>
              <div class="empty-guide__actions">
                <el-button v-if="highlightId != null" size="small" @click="clearHighlight">
                  查看全部进件
                </el-button>
                <el-button v-else-if="hasFilters" size="small" @click="clearFilters">
                  清空筛选
                </el-button>
                <el-button
                  v-if="canEdit && highlightId == null"
                  size="small"
                  type="primary"
                  @click="openCreate"
                >
                  新建进件
                </el-button>
              </div>
            </div>
          </template>
          <el-table-column prop="merchantId" label="商户" min-width="140">
            <template #default="{ row }">
              <div>{{ row.merchantName || row.merchantId }}</div>
              <div v-if="row.merchantName" class="muted">{{ row.merchantId }}</div>
            </template>
          </el-table-column>
          <el-table-column prop="channel" label="渠道" width="100">
            <template #default="{ row }">{{ channelLabel(row.channel) }}</template>
          </el-table-column>
          <el-table-column prop="status" label="状态" width="110">
            <template #default="{ row }">
              <el-tag :type="statusTag(row.status)" size="small">{{
                statusLabel(row.status)
              }}</el-tag>
              <div v-if="row.approvalStatus === 'PENDING'" class="muted">审批中</div>
              <div
                v-else-if="row.status === 'SUBMITTED' && row.approvalStatus === 'APPROVED'"
                class="muted"
              >
                审批已通过，待同步
              </div>
              <div
                v-else-if="row.status === 'SUBMITTED' && row.approvalStatus === 'REJECTED'"
                class="muted"
              >
                审批已驳回，待同步
              </div>
              <div v-else-if="row.status === 'SUBMITTED' && !row.approvalStatus" class="muted">
                审批未发起，请编辑重提
              </div>
              <div v-if="row.status === 'REJECTED' && row.rejectReason" class="muted">
                驳回原因：{{ row.rejectReason }}
              </div>
            </template>
          </el-table-column>
          <el-table-column label="外部商户号" min-width="140" class-name="col-text">
            <template #default="{ row }">
              <span v-if="row.externalMchId" class="cell-ellipsis" :title="row.externalMchId">{{
                row.externalMchId
              }}</span>
              <span v-else class="muted">未登记外部号</span>
            </template>
          </el-table-column>
          <el-table-column label="外部单号" min-width="120" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="row.externalRef || ''">{{
                row.externalRef || ''
              }}</span>
            </template>
          </el-table-column>
          <el-table-column label="渠道支付配置" width="120">
            <template #default="{ row }">
              <el-tag :type="row.payLiveHint ? 'warning' : 'info'" size="small">
                {{ row.payLiveHint ? '正式配置' : '测试配置' }}
              </el-tag>
              <div class="muted">非进件开通</div>
            </template>
          </el-table-column>
          <el-table-column label="备注" min-width="120" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="row.note || ''">{{ row.note || '' }}</span>
            </template>
          </el-table-column>
          <el-table-column label="创建时间" width="160">
            <template #default="{ row }">{{ formatDateTime(row.createdAt) || '' }}</template>
          </el-table-column>
          <el-table-column label="更新时间" width="160">
            <template #default="{ row }">{{ formatDateTime(row.updatedAt) || '' }}</template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>
  </el-card>

  <el-dialog
    v-model="dlg"
    :title="form.onboardingId ? '编辑进件' : '新建进件登记'"
    destroy-on-close
  >
    <InlineNotice type="info" :closable="false" show-icon class="mb">
      <template #title>
        本页只登记进件，不新建商户、不开通微信/支付宝渠道。商户须先在「商户与分账」创建，再填其商户编号；每商户每渠道仅一条，重复新建会被拒绝，请编辑已有记录。
      </template>
    </InlineNotice>
    <el-form label-width="auto">
      <el-form-item label="商户编号" required>
        <el-input
          v-model="form.merchantId"
          :disabled="!!form.onboardingId"
          maxlength="64"
          placeholder="已创建商户的编号"
        />
      </el-form-item>
      <el-form-item label="渠道" required>
        <el-select v-model="form.channel" :disabled="!!form.onboardingId" style="width: 100%">
          <el-option value="WECHAT" label="微信" />
          <el-option value="ALIPAY" label="支付宝" />
          <el-option value="PAYSCORE" label="微信支付分" />
        </el-select>
      </el-form-item>
      <el-form-item label="状态">
        <el-select v-model="form.status" style="width: 100%">
          <el-option value="DRAFT" label="草稿" :disabled="form.origStatus === 'ACTIVE'" />
          <el-option
            value="SUBMITTED"
            :label="hints?.approvalEnabled === false ? '提交审批（审批未启用）' : '提交审批'"
            :disabled="hints?.approvalEnabled === false"
          />
          <el-option
            v-if="hints?.approvalEnabled === false"
            value="ACTIVE"
            label="直接登记生效（审批未启用，仅登记）"
          />
          <el-option
            v-else-if="form.onboardingId && form.status === 'ACTIVE'"
            value="ACTIVE"
            label="已登记生效"
            disabled
          />
          <el-option value="REJECTED" label="已驳回" disabled />
        </el-select>
      </el-form-item>
      <el-form-item label="外部商户号">
        <el-input v-model="form.externalMchId" maxlength="128" placeholder="仅登记，不推送到渠道" />
        <div v-if="form.origStatus === 'ACTIVE'" class="muted">
          已登记生效记录换号（外部商户号/外部单号）须把状态选为「提交审批」，审批通过后新号才登记生效；审批期间该进件不处于已登记生效状态。审批未启用时换号将直接登记生效。
        </div>
      </el-form-item>
      <el-form-item label="外部单号/引用">
        <el-input v-model="form.externalRef" maxlength="256" placeholder="仅登记" />
      </el-form-item>
      <el-form-item label="备注">
        <el-input
          v-model="form.note"
          type="textarea"
          :rows="2"
          maxlength="512"
          show-word-limit
          placeholder="不要填写身份证、银行卡、执照照片链接等敏感资料；备注会在列表与导出中可见"
        />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="dlg = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">保存</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onActivated, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { CircleCheck, CircleClose, Edit } from '@element-plus/icons-vue';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useAuthStore } from '@/stores/auth';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import { displayLabel } from '@aicabinet/shared-dict';
import { onboardingEmptyHint, onboardingEmptyText } from '@/utils/merchant-onboarding-support';

import InlineNotice from '@/components/InlineNotice.vue';
interface OnboardRow {
  onboardingId: number;
  merchantId: string;
  merchantName?: string;
  channel: string;
  status: string;
  externalMchId?: string;
  externalRef?: string;
  note?: string;
  createdAt?: string;
  updatedAt?: string;
  payLiveHint?: boolean;
  approvalStatus?: string;
  rejectReason?: string;
}

const route = useRoute();
const router = useRouter();
const ONBOARD_STATUSES = ['DRAFT', 'SUBMITTED', 'ACTIVE', 'REJECTED'] as const;
function statusFromRoute(): string {
  const q = typeof route.query.status === 'string' ? route.query.status.toUpperCase() : '';
  return (ONBOARD_STATUSES as readonly string[]).includes(q) ? q : '';
}
const auth = useAuthStore();
const canEdit = computed(() => auth.hasPerm('ops:merchant:onboard:edit'));
/** 审批入口权限与后端一致（list 或 edit）；是否当前节点处理人/禁自审由后端审批流判定。 */
const canReview = computed(
  () => auth.hasPerm('ops:merchant:onboard:list') || auth.hasPerm('ops:merchant:onboard:edit')
);
const saving = ref(false);
/** 批量审批 loading：通过 / 驳回 */
const batching = ref<'approve' | 'reject' | ''>('');

const ONBOARD_CHANNELS = ['WECHAT', 'ALIPAY', 'PAYSCORE'] as const;
function channelFromRoute(): string {
  const q = typeof route.query.channel === 'string' ? route.query.channel.toUpperCase() : '';
  return (ONBOARD_CHANNELS as readonly string[]).includes(q) ? q : '';
}
// 筛选框已扩为关键词（商户名称/编号/外部商户号）；变量名沿用 merchantId 兼容旧深链，
// 初始化优先读 ?keyword=，其次旧 ?merchantId=。
const merchantId = ref(
  typeof route.query.keyword === 'string'
    ? route.query.keyword
    : typeof route.query.merchantId === 'string'
      ? route.query.merchantId
      : ''
);
const channel = ref(channelFromRoute());
const lastRouteMerchantId = ref(merchantId.value);
const lastRouteChannel = ref(channel.value);
// 工作台「进件待办」深链 ?status=SUBMITTED 首查即过滤（此前不读 status，落全量）
const status = ref(statusFromRoute());
const hints = ref<Record<string, any> | null>(null);
const hintsFailed = ref(false);
const highlightId = ref<number | null>(null);
/** 空态分型：深链 / 筛选 / 全量真空（加载失败由 CrudTable 单独显失败态） */
const hasFilters = computed(() => !!merchantId.value.trim() || !!channel.value || !!status.value);
const emptyInput = computed(() => ({
  highlight: highlightId.value != null,
  hasFilters: hasFilters.value,
  canEdit: canEdit.value
}));

function clearFilters() {
  merchantId.value = '';
  channel.value = '';
  status.value = '';
  lastRouteMerchantId.value = '';
  lastRouteChannel.value = '';
  const query = { ...route.query };
  delete query.merchantId;
  delete query.keyword;
  delete query.channel;
  delete query.status;
  void router.replace({ query });
  void crud.search();
}

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 / 刷新 / CSV 全部内建
const crud = useCrudTable<OnboardRow>({
  rowKey: (r) => r.onboardingId,
  fetchPage: async (params) => {
    // 服务端分页 + 数据范围下推：total 为真实总数，不再全量拉回前端切片
    // （旧后端 LIMIT 500 静默截断，超过 500 条时总数与深链定位都会假装不存在）。
    applyRouteHighlight();
    const q = new URLSearchParams();
    if (highlightId.value != null) {
      // 深链定位单条时不叠任何筛选，避免目标行被过滤掉后假装不存在
      q.set('onboardingId', String(highlightId.value));
      q.set('page', '0');
      q.set('size', '1');
    } else {
      if (merchantId.value.trim()) q.set('keyword', merchantId.value.trim());
      if (channel.value) q.set('channel', channel.value);
      if (status.value) q.set('status', status.value);
      q.set('page', String(params.page));
      q.set('size', String(params.size));
    }
    // hints 独立落状态：列表失败时也不能留下上一轮的旧模式冒充当前模式
    void api
      .request<Record<string, any>>(AdminEndpoints.merchantOnboardingLiveHints, 'GET')
      .then((h) => {
        hints.value = h;
        hintsFailed.value = false;
      })
      .catch(() => {
        hints.value = null;
        hintsFailed.value = true;
      });
    const list = await api.request<{ items: OnboardRow[]; total: number }>(
      AdminEndpoints.merchantOnboardingList(q),
      'GET'
    );
    return { items: list.items ?? [], total: list.total ?? 0 };
  },
  errorMessage: '加载失败'
});

function isOrphanSubmitted(row: OnboardRow) {
  // 已提交但审批实例缺失/已取消的孤儿行：可编辑重提自愈（后端同口径放行）
  return row.status === 'SUBMITTED' && (!row.approvalStatus || row.approvalStatus === 'CANCELLED');
}
function rowHasAction(row: OnboardRow) {
  if (canEdit.value && (row.status !== 'SUBMITTED' || isOrphanSubmitted(row))) return true;
  return (
    canReview.value &&
    row.status === 'SUBMITTED' &&
    ['PENDING', 'APPROVED', 'REJECTED'].includes(row.approvalStatus || '')
  );
}

/** 当前页无可编辑/审批项时隐藏操作列 */
const showActionColumn = computed(() => crud.items.some(rowHasAction));

/** 勾选中可审批的行（已提交且审批中）；未勾选时为空。 */
const reviewableSelected = computed(() => {
  if (!crud.hasSelection) return [];
  return crud
    .pickSelected(crud.items)
    .filter((r) => r.status === 'SUBMITTED' && r.approvalStatus === 'PENDING');
});
const hasReviewableSelection = computed(() => reviewableSelected.value.length > 0);

const csvOptions: CrudCsvOptions = {
  filePrefix: '进件工作台',
  exportPerm: 'ops:merchant:export',
  headers: [
    '进件ID',
    '商户ID',
    '商户名',
    '渠道',
    '状态',
    '审批状态',
    '外部商户号',
    '外部单号',
    '渠道支付配置（非进件开通）',
    '备注',
    '驳回原因',
    '创建时间',
    '更新时间'
  ],
  toRows: (rows: OnboardRow[]) =>
    rows.map((r) => [
      r.onboardingId,
      r.merchantId,
      r.merchantName || '',
      channelLabel(r.channel),
      statusLabel(r.status),
      r.approvalStatus || '',
      r.externalMchId || '',
      r.externalRef || '',
      r.payLiveHint ? '正式配置' : '测试配置',
      r.note || '',
      r.rejectReason || '',
      formatDateTime(r.createdAt) || '',
      formatDateTime(r.updatedAt) || ''
    ])
};

const REVIEW_PERMS = ['ops:merchant:onboard:list', 'ops:merchant:onboard:edit'];
function rowActions(row: OnboardRow): CrudRowAction[] {
  const actions: CrudRowAction[] = [];
  if (row.status !== 'SUBMITTED' || isOrphanSubmitted(row)) {
    actions.push({
      key: 'edit',
      label: isOrphanSubmitted(row) ? '编辑重提' : '编辑',
      icon: Edit,
      type: 'primary',
      perm: 'ops:merchant:onboard:edit'
    });
  }
  if (row.status === 'SUBMITTED' && row.approvalStatus === 'PENDING') {
    actions.push({
      key: 'approve',
      label: '通过',
      icon: CircleCheck,
      type: 'success',
      perm: REVIEW_PERMS
    });
    actions.push({
      key: 'reject',
      label: '驳回',
      icon: CircleClose,
      type: 'danger',
      perm: REVIEW_PERMS
    });
  }
  // 审批中心已办结但行未同步：只给同向同步入口，不给反向操作
  if (row.status === 'SUBMITTED' && row.approvalStatus === 'APPROVED') {
    actions.push({
      key: 'approve',
      label: '同步生效',
      icon: CircleCheck,
      type: 'success',
      perm: REVIEW_PERMS
    });
  }
  if (row.status === 'SUBMITTED' && row.approvalStatus === 'REJECTED') {
    actions.push({
      key: 'reject',
      label: '同步驳回',
      icon: CircleClose,
      type: 'danger',
      perm: REVIEW_PERMS
    });
  }
  return actions;
}

function onAction({ key, row }: { key: string; row: OnboardRow }) {
  if (key === 'edit') openEdit(row);
  else if (key === 'approve') void review(row, true);
  else if (key === 'reject') void review(row, false);
}

const dlg = ref(false);
const form = reactive({
  onboardingId: null as number | null,
  merchantId: '',
  channel: 'WECHAT',
  status: 'DRAFT',
  externalMchId: '',
  externalRef: '',
  note: '',
  // 打开编辑时的原值快照（不提交）：判定已生效记录是否换号
  origStatus: '',
  origExternalMchId: '',
  origExternalRef: ''
});

function channelLabel(c?: string) {
  return displayLabel('pay_channel', c || '');
}
function statusLabel(s?: string) {
  return (
    (
      { DRAFT: '草稿', SUBMITTED: '已提交', ACTIVE: '已登记生效', REJECTED: '已驳回' } as Record<
        string,
        string
      >
    )[String(s || '')] ||
    s ||
    ''
  );
}
function statusTag(s?: string): 'info' | 'warning' | 'primary' | 'danger' {
  switch (String(s || '')) {
    case 'ACTIVE':
      // 仅登记生效、非渠道开通，不用绿色成功态误导
      return 'primary';
    case 'SUBMITTED':
      return 'warning';
    case 'REJECTED':
      return 'danger';
    default:
      return 'info';
  }
}

/**
 * @param {{ row: OnboardRow }} param
 */
function rowClassName({ row }: { row: OnboardRow }) {
  return highlightId.value != null && row.onboardingId === highlightId.value
    ? 'is-highlight-row'
    : '';
}

/** 从审批历史深链带入 onboardingId 时高亮对应行。 */
function applyRouteHighlight() {
  const raw = route.query.onboardingId;
  const id = Number(Array.isArray(raw) ? raw[0] : raw);
  if (!Number.isInteger(id) || id <= 0) {
    highlightId.value = null;
    return;
  }
  highlightId.value = id;
}

function openCreate() {
  Object.assign(form, {
    onboardingId: null,
    merchantId: '',
    channel: 'WECHAT',
    status: 'DRAFT',
    externalMchId: '',
    externalRef: '',
    note: '',
    origStatus: '',
    origExternalMchId: '',
    origExternalRef: ''
  });
  dlg.value = true;
}

function openEdit(row: OnboardRow) {
  Object.assign(form, {
    onboardingId: row.onboardingId,
    merchantId: row.merchantId,
    channel: row.channel,
    status: row.status,
    externalMchId: row.externalMchId || '',
    externalRef: row.externalRef || '',
    note: row.note || '',
    origStatus: row.status || '',
    origExternalMchId: row.externalMchId || '',
    origExternalRef: row.externalRef || ''
  });
  dlg.value = true;
}

async function save() {
  if (!form.merchantId.trim() || !form.channel) {
    ElMessage.warning('请填写商户编号与渠道（商户须已在「商户与分账」创建）');
    return;
  }
  if (form.status === 'SUBMITTED' && hints.value?.approvalEnabled === false) {
    ElMessage.warning('进件审批流未启用：请保存为草稿，或选「直接登记生效」');
    return;
  }
  const externalChanged =
    form.externalMchId.trim() !== form.origExternalMchId.trim() ||
    form.externalRef.trim() !== form.origExternalRef.trim();
  if (form.origStatus === 'ACTIVE' && externalChanged && hints.value?.approvalEnabled !== false) {
    if (form.status !== 'SUBMITTED') {
      ElMessage.warning('已登记生效进件换号须重新提交审批：请把状态选为「提交审批」');
      return;
    }
    try {
      await ElMessageBox.confirm(
        '换号提交后该进件将回到审批中，审批通过后新号才登记生效；审批驳回后需重新提交。确认提交？',
        '进件换号',
        { type: 'warning' }
      );
    } catch {
      return;
    }
  }
  if (
    form.origStatus === 'ACTIVE' &&
    externalChanged &&
    hints.value?.approvalEnabled === false &&
    form.status === 'ACTIVE'
  ) {
    try {
      await ElMessageBox.confirm(
        '审批流未启用，换号将直接登记生效（仅登记，不开通渠道）。确认？',
        '进件换号',
        { type: 'warning' }
      );
    } catch {
      return;
    }
  }
  if (form.origStatus === 'ACTIVE' && !externalChanged && form.status === 'SUBMITTED') {
    ElMessage.warning('已登记生效进件无变更无需重复提交审批');
    return;
  }
  if ((form.status === 'SUBMITTED' || form.status === 'ACTIVE') && !form.externalMchId.trim()) {
    try {
      await ElMessageBox.confirm(
        '外部商户号为空：即使审批通过/登记生效，也没有外部号登记，更不代表渠道已开通。确认继续？',
        '外部商户号为空',
        { type: 'warning' }
      );
    } catch {
      return;
    }
  }
  saving.value = true;
  try {
    const body = {
      merchantId: form.merchantId.trim(),
      channel: form.channel,
      status: form.status,
      externalMchId: form.externalMchId.trim(),
      externalRef: form.externalRef.trim(),
      note: form.note.trim()
    };
    if (form.onboardingId) {
      await api.request(AdminEndpoints.merchantOnboardingItem(form.onboardingId), 'PUT', body);
    } else {
      await api.request(AdminEndpoints.merchantOnboarding, 'POST', body);
    }
    ElMessage.success(
      form.status === 'SUBMITTED'
        ? '已提交审批（仅登记）'
        : form.status === 'ACTIVE'
          ? '已登记生效（仅登记，渠道未开通）'
          : '已保存'
    );
    dlg.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function promptRejectReason(title: string): Promise<string | null> {
  try {
    const { value } = await ElMessageBox.prompt(
      '请填写驳回原因，提交人将按此原因修改后重提（必填，最多 500 字）',
      title,
      {
        type: 'warning',
        inputType: 'textarea',
        inputValidator: (v: string) =>
          v != null && v.trim().length > 0 && v.trim().length <= 500
            ? true
            : '驳回原因必填且最多 500 字'
      }
    );
    return value.trim();
  } catch {
    return null;
  }
}

async function postReview(
  row: OnboardRow,
  approve: boolean,
  remark: string,
  selfReview?: { confirmed: boolean; reason: string }
) {
  return api.request<OnboardRow>(
    AdminEndpoints.merchantOnboardingReview(row.onboardingId),
    'POST',
    {
      approve,
      remark,
      ...(selfReview
        ? { selfReviewConfirmed: selfReview.confirmed, selfReviewReason: selfReview.reason }
        : {})
    }
  );
}

async function review(row: OnboardRow, approve: boolean) {
  const syncOnly =
    (approve && row.approvalStatus === 'APPROVED') ||
    (!approve && row.approvalStatus === 'REJECTED');
  let remark = '审批通过';
  if (approve) {
    try {
      await ElMessageBox.confirm(
        syncOnly
          ? `审批已通过，确认把 ${row.merchantName || row.merchantId} · ${channelLabel(row.channel)} 同步为已登记生效？（仅登记，不开通渠道）`
          : `确认通过进件 ${row.merchantName || row.merchantId} · ${channelLabel(row.channel)} · 外部商户号 ${row.externalMchId || '未登记'}？通过仅表示登记生效，不开通微信/支付宝渠道。`,
        syncOnly ? '同步生效' : '审批通过',
        { type: 'info' }
      );
    } catch {
      return;
    }
  } else if (syncOnly) {
    remark = row.rejectReason || '审批已驳回';
    try {
      await ElMessageBox.confirm(
        `审批已驳回，确认把该进件同步为已驳回？${row.rejectReason ? `驳回原因：${row.rejectReason}` : ''}`,
        '同步驳回',
        { type: 'warning' }
      );
    } catch {
      return;
    }
  } else {
    const reason = await promptRejectReason('审批驳回');
    if (reason == null) return;
    remark = reason;
  }
  try {
    const updated = await postReview(row, approve, remark);
    if (approve && updated.status === 'SUBMITTED' && updated.approvalStatus === 'PENDING') {
      ElMessage.success('本节点已通过，仍在审批中（未登记生效）');
    } else {
      ElMessage.success(approve ? '已登记生效（仅登记）' : '已驳回');
    }
    await crud.load();
  } catch (e) {
    const message = e instanceof Error ? e.message : '审批失败';
    // 单人模式自审：提交人兼唯一审批人时后端要求二次确认+理由，在本页补齐后重试一次
    if (message.includes('单人模式自审')) {
      try {
        const { value } = await ElMessageBox.prompt(
          '您是提交人且当前无人可批。单人模式自审将记审计并在报表标记，请填写自审理由后确认。',
          '单人模式自审',
          {
            type: 'warning',
            inputType: 'textarea',
            inputValidator: (v: string) =>
              v != null && v.trim().length > 0 && v.trim().length <= 500
                ? true
                : '自审理由必填且最多 500 字'
          }
        );
        const updated = await postReview(row, approve, remark, {
          confirmed: true,
          reason: value.trim()
        });
        ElMessage.success(
          approve && updated.status === 'SUBMITTED'
            ? '本节点已通过，仍在审批中（未登记生效）'
            : approve
              ? '已登记生效（仅登记）'
              : '已驳回'
        );
        await crud.load();
        return;
      } catch (retryError) {
        if (retryError instanceof Error && retryError.message) {
          ElMessage.error(retryError.message);
        }
        return;
      }
    }
    ElMessage.error(message);
  }
}

/**
 * 批量审批勾选中的「已提交且审批中」进件。
 * @param approve 是否通过
 */
async function batchReview(approve: boolean) {
  const targets = reviewableSelected.value;
  if (!targets.length) {
    ElMessage.warning(
      crud.hasSelection ? '勾选行中没有「已提交且审批中」的进件' : '请先勾选需要审批的进件'
    );
    return;
  }
  let remark = '批量审批通过';
  if (approve) {
    try {
      await ElMessageBox.confirm(
        `确认对 ${targets.length} 条进件执行「通过」？通过仅表示登记生效，不开通微信/支付宝渠道；多节点进件可能仍停留在审批中。`,
        '批量通过',
        { type: 'info' }
      );
    } catch {
      return;
    }
  } else {
    const reason = await promptRejectReason(`批量驳回 ${targets.length} 条`);
    if (reason == null) return;
    remark = reason;
  }
  batching.value = approve ? 'approve' : 'reject';
  let ok = 0;
  let stillPending = 0;
  const failures: string[] = [];
  try {
    for (const row of targets) {
      try {
        const updated = await postReview(row, approve, remark);
        ok += 1;
        if (approve && updated.status === 'SUBMITTED') stillPending += 1;
      } catch (e) {
        failures.push(
          `${row.merchantName || row.merchantId}：${e instanceof Error ? e.message : '审批失败'}`
        );
      }
    }
    if (failures.length === 0) {
      ElMessage.success(
        approve
          ? `已通过 ${ok} 条${stillPending ? `，其中 ${stillPending} 条仍在审批中` : ''}`
          : `已驳回 ${ok} 条`
      );
    } else {
      ElMessage.warning(
        `成功 ${ok} 条，失败 ${failures.length} 条：${failures.slice(0, 3).join('；')}${failures.length > 3 ? '…' : ''}`
      );
    }
    await crud.load();
  } finally {
    batching.value = '';
  }
}

function clearHighlight() {
  highlightId.value = null;
  const query = { ...route.query };
  delete query.onboardingId;
  void router.replace({ query });
  void crud.search();
}

function applyRouteQuery() {
  const nextStatus = statusFromRoute();
  const statusChanged = nextStatus !== status.value;
  if (statusChanged) status.value = nextStatus;
  // merchant/channel 仅在路由值变化时覆盖，避免 keep-alive 返回时清掉手输筛选
  const nextMerchantId =
    typeof route.query.keyword === 'string'
      ? route.query.keyword
      : typeof route.query.merchantId === 'string'
        ? route.query.merchantId
        : '';
  const merchantChanged = nextMerchantId !== lastRouteMerchantId.value;
  if (merchantChanged) {
    lastRouteMerchantId.value = nextMerchantId;
    merchantId.value = nextMerchantId;
  }
  const nextChannel = channelFromRoute();
  const channelChanged = nextChannel !== lastRouteChannel.value;
  if (channelChanged) {
    lastRouteChannel.value = nextChannel;
    channel.value = nextChannel;
  }
  const before = highlightId.value;
  applyRouteHighlight();
  return statusChanged || merchantChanged || channelChanged || before !== highlightId.value;
}
watch(
  () =>
    [
      route.query.status,
      route.query.onboardingId,
      route.query.merchantId,
      route.query.keyword,
      route.query.channel
    ] as const,
  () => {
    if (applyRouteQuery()) void crud.search();
  }
);
// H07：页面被 AdminLayout keep-alive 缓存，深链二次进入只触发 onActivated 不走 onMounted；
// 这里重读 query.status/onboardingId（无参数时清掉旧状态/高亮）并重查。
onActivated(() => {
  if (applyRouteQuery()) void crud.search();
});
</script>

<style scoped>
.empty-guide {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--space-2);
  max-width: 620px;
}
.empty-guide p {
  margin: 0;
  line-height: 1.5;
}
.empty-guide__actions {
  display: flex;
  gap: var(--space-2);
  flex-wrap: wrap;
  justify-content: center;
}
.mb {
  margin-bottom: var(--space-3);
}
.muted {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
:deep(.is-highlight-row) > td {
  background: rgba(245, 158, 11, 0.12) !important;
}
</style>
