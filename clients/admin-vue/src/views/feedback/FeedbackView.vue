<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >用户反馈<HelpTip :content="FEEDBACK_REPLY_VISIBILITY_TIP" aria-label="用户反馈说明"
            /></span>
          </div>
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-md">
        <el-input
          v-model="keyword"
          clearable
          placeholder="反馈编号 / 内容 / 回复 / 用户 / 设备…"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="状态" class="filter-item-sm">
        <el-select v-model="status" clearable placeholder="全部" @change="onStatusChange">
          <el-option
            v-for="item in dictOptions('feedback_status')"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="类型" class="filter-item-sm">
        <el-select v-model="feedbackType" clearable placeholder="全部" @change="search">
          <el-option
            v-for="item in dictOptions('feedback_type')"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="提交日期">
        <el-date-picker
          v-model="dateRange"
          type="daterange"
          value-format="YYYY-MM-DD"
          range-separator="至"
          start-placeholder="开始日期"
          end-placeholder="结束日期"
          clearable
          @change="search"
        />
      </el-form-item>
      <el-form-item label="超期">
        <el-checkbox
          v-model="overdueOnly"
          :disabled="!isFeedbackOverdueApplicable(status)"
          @change="search"
          >只看超期未处理</el-checkbox
        >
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
          row-key="feedbackId"
          selectable
          :actions="showActionColumn ? feedbackActions : undefined"
          :action-width="140"
          :empty-text="feedbackEmptyText(hasFilters)"
          sort-field-label="反馈编号"
          :csv="csvOptions"
          :row-class-name="feedbackRowClass"
          @action="onFeedbackAction"
        >
          <!-- 真空引导出口（加载失败时不显的门控在 CrudTable 组件内，页面不重复写） -->
          <template #empty-extra>
            <div class="empty-guide">
              <p class="muted">{{ feedbackEmptyHint(hasFilters) }}</p>
              <el-button v-if="hasFilters" size="small" @click="reset">重置筛选</el-button>
            </div>
          </template>
          <el-table-column prop="feedbackId" label="反馈编号" width="100" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-id">{{ row.feedbackId }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="类型"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span :title="row.feedbackType || ''">{{
                feedbackTypeLabel(dictLabel('feedback_type', row.feedbackType), row.feedbackType)
              }}</span>
            </template>
          </el-table-column>
          <el-table-column label="内容" min-width="220" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="row.content || ''">{{
                row.content || '无'
              }}</span>
            </template>
          </el-table-column>
          <!-- 联系方式后端运营视图只下发脱敏值，展示/导出再过 maskFeedbackContact 兜底，原文不上屏 -->
          <el-table-column label="联系方式（脱敏）" min-width="120" class-name="col-text">
            <template #default="{ row }">
              <span v-if="maskFeedbackContact(row.contactInfo)" class="cell-ellipsis">{{
                maskFeedbackContact(row.contactInfo)
              }}</span>
              <span v-else class="muted">未留</span>
            </template>
          </el-table-column>
          <el-table-column label="回复（用户可见）/ 处理" min-width="160" class-name="col-text">
            <template #default="{ row }">
              <template v-if="row.reply">
                <span class="cell-ellipsis" :title="row.reply">{{ row.reply }}</span>
                <div v-if="row.handledAt || row.handlerId" class="muted">
                  {{
                    row.handlerId
                      ? `处理人 ${enrichedActorDisplay(row.handlerName, row.handlerId).primary}`
                      : ''
                  }}
                  {{ row.handledAt ? formatDateTime(row.handledAt) : '' }}
                </div>
              </template>
              <span v-else class="muted">未回复</span>
            </template>
          </el-table-column>
          <el-table-column label="用户" min-width="130" class-name="col-text">
            <template #default="{ row }">
              <button
                v-if="row.userId"
                type="button"
                class="link-cell"
                @click="goPath('/users', { keyword: String(row.userId) })"
              >
                {{ enrichedUserDisplay(row).primary }}
              </button>
              <span v-else class="muted">{{ enrichedUserDisplay(row).primary }}</span>
              <div v-if="enrichedUserDisplay(row).secondary" class="muted">
                {{ enrichedUserDisplay(row).secondary }}
              </div>
            </template>
          </el-table-column>
          <el-table-column label="设备" min-width="120" class-name="col-text">
            <template #default="{ row }">
              <button
                v-if="row.deviceId"
                type="button"
                class="link-cell"
                @click="goPath(`/devices/${encodeURIComponent(row.deviceId)}`)"
              >
                {{ enrichedNameDisplay(row.deviceName, null, row.deviceId).primary }}
              </button>
              <div
                v-if="enrichedNameDisplay(row.deviceName, null, row.deviceId).secondary"
                class="muted"
              >
                {{ enrichedNameDisplay(row.deviceName, null, row.deviceId).secondary }}
              </div>
              <span v-if="!row.deviceId" class="muted">无</span>
            </template>
          </el-table-column>
          <el-table-column
            label="评分 / 满意度"
            width="118"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <div>{{ feedbackRatingDisplay(row).submitText }}</div>
              <div class="muted" :title="row.satisfactionComment || ''">
                {{ feedbackRatingDisplay(row).satisfactionText }}
              </div>
            </template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="dictTagType(row.status)" size="small" :title="row.status || ''">
                {{ feedbackStatusLabel(dictLabel('feedback_status', row.status), row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="分类"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" effect="plain" type="info">{{
                feedbackCategoryLabel(row)
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="SLA"
            width="130"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                v-if="feedbackSla(row).label"
                size="small"
                :type="
                  feedbackSla(row).overdue ? 'danger' : feedbackSla(row).urgent ? 'warning' : 'info'
                "
                :effect="feedbackSla(row).overdue ? 'dark' : 'plain'"
                :title="
                  feedbackSla(row).dueAt ? `截止 ${formatDateTime(feedbackSla(row).dueAt)}` : ''
                "
                >{{ feedbackSla(row).label }}</el-tag
              >
              <span v-else class="muted">—</span>
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="时间"
            width="168"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-datetime">{{ formatDateTime(row.createdAt) }}</span>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>
  </el-card>

  <el-dialog
    v-model="replyDialog"
    :title="isAppendReply(current?.status) ? '追加回复（用户可见）' : '回复反馈（用户可见）'"
    destroy-on-close
  >
    <InlineNotice
      type="warning"
      :closable="false"
      show-icon
      :title="FEEDBACK_REPLY_DIALOG_WARNING"
      class="reply-warning"
    />
    <p class="reply-content">{{ current?.content }}</p>
    <p v-if="maskFeedbackContact(current?.contactInfo)" class="muted">
      联系方式（脱敏）：{{ maskFeedbackContact(current?.contactInfo) }}
    </p>
    <template v-if="isAppendReply(current?.status) && previousReplies.length">
      <p class="muted">已发出的回复（不可修改/撤回，用户均可见）：</p>
      <p v-for="(text, index) in previousReplies" :key="index" class="reply-content">
        {{ text }}
      </p>
    </template>
    <el-input
      v-model="replyText"
      type="textarea"
      :rows="4"
      maxlength="2000"
      show-word-limit
      :placeholder="
        isAppendReply(current?.status)
          ? '追加回复内容（用户可见）'
          : '回复内容（用户可见，请勿填写内部备注）'
      "
    />
    <template #footer>
      <el-button @click="replyDialog = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="submitReply">
        {{ isAppendReply(current?.status) ? '提交追加回复' : '提交回复' }}
      </el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import InlineNotice from '@/components/InlineNotice.vue';
import { computed, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { ChatDotRound, Delete } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useNavAccess } from '@/composables/useNavAccess';
import { useAuthStore } from '@/stores/auth';
import { dictLabel, dictOptions, dictTagType } from '@aicabinet/shared-dict';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import type { UserFeedbackDto } from '@aicabinet/shared-types';
import { feedbackCategoryLabel, slaState } from '@/utils/dispute-support';
import {
  FEEDBACK_REPLY_DIALOG_WARNING,
  FEEDBACK_REPLY_VISIBILITY_TIP,
  canDeleteFeedback,
  canReplyFeedback,
  feedbackEmptyHint,
  feedbackEmptyText,
  feedbackRatingDisplay,
  feedbackReplyConfirmText,
  feedbackStatusLabel,
  feedbackTypeLabel,
  isAppendReply,
  isFeedbackOverdueApplicable,
  maskFeedbackContact
} from '@/utils/feedback-support';
import {
  enrichedActorDisplay,
  enrichedNameDisplay,
  enrichedUserDisplay
} from '@/utils/display-enrichment';

/** 第六轮后端新增字段（部署窗口容错：旧响应缺失时分类退 feedbackType、SLA 显示 —） */
type Row = UserFeedbackDto & {
  /** 后端 FeedbackEnriched 展示字段 */
  userName?: string;
  userPhone?: string;
  handlerName?: string;
  deviceName?: string;
  category?: string;
  feedbackCategory?: string;
  slaDueAt?: string;
  overdue?: boolean;
  slaOverdue?: boolean;
  slaHoursRemaining?: number;
  priority?: string;
  /** 后端追加式回复全串（旧响应缺失时退 reply 最新一条） */
  messages?: Array<{ messageId?: number; authorType?: string; body?: string; createdAt?: string }>;
  satisfactionRating?: number | null;
  satisfactionComment?: string | null;
};

/** SLA 只对待处理有意义：已回复/已撤回行即使截止已过也不得标「已超时」。 */
function feedbackSla(row: Row) {
  return row.status === 'PENDING'
    ? slaState(row)
    : { overdue: false, label: '', urgent: false, dueAt: '' };
}

function feedbackRowClass({ row }: { row: Row }): string {
  return feedbackSla(row).overdue ? 'row-sla-overdue' : '';
}
const route = useRoute();
const { router, goPath } = useNavAccess();
const auth = useAuthStore();
const canReply = computed(() => auth.hasPerm('ops:feedback:reply'));
// 删除是物理删用户原文：后端只认 ops:feedback:reply（MA-111），查看码不得触发。
// 此处曾用 OR 把 ops:feedback 也算进来，只有查看权的运营会看到必 403 的删除按钮。
const canDelete = computed(() => auth.hasPerm('ops:feedback:reply'));

const saving = ref(false);
const keyword = ref('');
const status = ref('');
const feedbackType = ref('');
const dateRange = ref<string[] | null>(null);
const overdueOnly = ref(false);
/** 是否带筛选：决定空态是「筛选无结果」还是「全量暂无反馈」 */
const hasFilters = computed(
  () =>
    !!keyword.value.trim() ||
    !!status.value ||
    !!feedbackType.value ||
    !!(dateRange.value?.[0] || dateRange.value?.[1]) ||
    overdueOnly.value
);
const replyDialog = ref(false);
const replyText = ref('');
const current = ref<Row | null>(null);
/** 已发回复全串：优先后端 messages，旧响应退 reply 最新一条。 */
const previousReplies = computed<string[]>(() => {
  const row = current.value;
  if (!row) return [];
  const fromMessages = (row.messages || []).map((m) => String(m.body || '').trim()).filter(Boolean);
  if (fromMessages.length) return fromMessages;
  return row.reply ? [row.reply] : [];
});

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建
const crud = useCrudTable<Row>({
  rowKey: (r) => r.feedbackId,
  // 首查前需先应用路由查询参数（applyRouteQuery），故关闭 autoLoad 由 onMounted 显式首查
  autoLoad: false,
  fetchPage: async (params) => {
    const q = new URLSearchParams({
      page: String(params.page), // 0 起（useCrudTable 已换算）
      size: String(params.size)
    });
    if (status.value) q.set('status', status.value);
    if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
    if (feedbackType.value) q.set('feedbackType', feedbackType.value);
    if (dateRange.value?.[0]) q.set('createdFrom', dateRange.value[0]);
    if (dateRange.value?.[1]) q.set('createdTo', dateRange.value[1]);
    if (overdueOnly.value && isFeedbackOverdueApplicable(status.value)) {
      q.set('overdueOnly', 'true');
    }
    return api.request<{ items: Row[]; total: number }>(AdminEndpoints.feedbackList(q), 'GET');
  },
  // 反馈编号本地排序（替代原 useIdColumnSort 表头排序，改由壳内「按反馈编号 升/降序」切换）
  sort: { prop: 'feedbackId', mode: 'local' }
});

// 导出统一并入 CrudTable 工具条（选中优先导出、文件命名由组件内置）
const csvOptions: CrudCsvOptions = {
  filePrefix: '用户反馈',
  exportPerm: 'ops:feedback:export',
  headers: [
    'ID',
    '类型',
    '分类',
    'SLA',
    '内容',
    '联系方式（脱敏）',
    '回复（用户可见）',
    '处理人',
    '处理时间',
    '用户',
    '设备',
    '评分',
    '满意度',
    '状态',
    '时间'
  ],
  toRows: (rows) =>
    rows.map((row) => [
      row.feedbackId,
      feedbackTypeLabel(dictLabel('feedback_type', row.feedbackType), row.feedbackType),
      feedbackCategoryLabel(row),
      feedbackSla(row).label,
      row.content,
      maskFeedbackContact(row.contactInfo),
      row.reply || '',
      enrichedActorDisplay(row.handlerName, row.handlerId, '').primary,
      row.handledAt ? formatDateTime(row.handledAt) : '',
      enrichedUserDisplay(row).primary,
      enrichedNameDisplay(row.deviceName, null, row.deviceId).primary,
      row.rating,
      row.satisfactionRating ?? '',
      feedbackStatusLabel(dictLabel('feedback_status', row.status), row.status),
      formatDateTime(row.createdAt)
    ])
};

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (keyword.value.trim()) query.keyword = keyword.value.trim();
  if (status.value) query.status = status.value;
  if (feedbackType.value) query.feedbackType = feedbackType.value;
  if (dateRange.value?.[0]) query.createdFrom = dateRange.value[0];
  if (dateRange.value?.[1]) query.createdTo = dateRange.value[1];
  if (overdueOnly.value && isFeedbackOverdueApplicable(status.value)) query.overdueOnly = 'true';
  router.replace({ query });
}

function applyRouteQuery() {
  const q = (key: string): string =>
    typeof route.query[key] === 'string' ? (route.query[key] as string) : '';
  // 定位键 feedbackId/userId/deviceId/sessionId 落关键词（跳当前记录，不打开全部）
  const nextKeyword =
    q('keyword') || q('feedbackId') || q('userId') || q('deviceId') || q('sessionId');
  // 路由参数白名单：非法状态/类型不进筛选（后端 400 或空列表都会误导运营）
  const rawStatus = q('status').toUpperCase();
  const nextStatus = ['PENDING', 'HANDLED', 'REPLIED', 'CLOSED', 'WITHDRAWN'].includes(rawStatus)
    ? rawStatus
    : '';
  const rawType = q('feedbackType').toUpperCase();
  const nextType = ['COMPLAINT', 'SUGGESTION', 'BUG', 'PRAISE'].includes(rawType) ? rawType : '';
  const nextFrom = q('createdFrom');
  const nextTo = q('createdTo');
  const nextOverdue = q('overdueOnly') === 'true' && isFeedbackOverdueApplicable(nextStatus);
  const nextRange = nextFrom || nextTo ? [nextFrom, nextTo] : null;
  const changed =
    nextKeyword !== keyword.value ||
    nextStatus !== status.value ||
    nextType !== feedbackType.value ||
    nextOverdue !== overdueOnly.value ||
    JSON.stringify(nextRange) !== JSON.stringify(dateRange.value);
  if (!changed) return false;
  keyword.value = nextKeyword;
  status.value = nextStatus;
  feedbackType.value = nextType;
  dateRange.value = nextRange;
  overdueOnly.value = nextOverdue;
  return true;
}

function search() {
  syncRouteQuery();
  void crud.search();
}

function onStatusChange() {
  if (!isFeedbackOverdueApplicable(status.value)) overdueOnly.value = false;
  search();
}

function reset() {
  keyword.value = '';
  status.value = '';
  feedbackType.value = '';
  dateRange.value = null;
  overdueOnly.value = false;
  syncRouteQuery();
  void crud.search();
}

function openReply(row: Row) {
  current.value = row;
  // 追加回复不回填旧回复：旧条已发出不可改，回填提交会把同一条重复通知用户；
  // 旧回复在弹窗内只读展示，新回复从空开始写。
  replyText.value = '';
  replyDialog.value = true;
}

function feedbackActions(row: Row): CrudRowAction[] {
  const acts: CrudRowAction[] = [];
  if (canReplyFeedback(row.status)) {
    acts.push({
      key: 'reply',
      label: isAppendReply(row.status) ? '追加回复' : '回复',
      icon: ChatDotRound,
      type: 'primary',
      perm: 'ops:feedback:reply'
    });
  }
  // 物理删仅待处理/已撤回（后端同口径）：已处理有用户可见回复，不能只剩删除入口
  if (canDeleteFeedback(row.status)) {
    acts.push({
      key: 'delete',
      label: '删除',
      icon: Delete,
      type: 'danger',
      // 与后端删除端点权限对齐：只认回复码，查看码不得触发物理删
      perm: 'ops:feedback:reply'
    });
  }
  return acts;
}

/** 当前页无可操作项时隐藏操作列（与行操作配置同口径：权限 + 状态） */
const showActionColumn = computed(() =>
  crud.items.some(
    (row) =>
      (canReply.value && canReplyFeedback(row.status)) ||
      (canDelete.value && canDeleteFeedback(row.status))
  )
);

function onFeedbackAction({ key, row }: { key: string; row: Row }) {
  if (key === 'reply') openReply(row);
  else if (key === 'delete') void removeFeedback(row);
}

async function removeFeedback(row: Row) {
  try {
    await ElMessageBox.confirm(
      `确认删除反馈 ${row.feedbackId}？这是物理删除，用户原文将被抹除且不可恢复（审计仅留非敏感摘要）。`,
      '删除反馈',
      { type: 'warning', confirmButtonText: '确认删除' }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.feedback(row.feedbackId), 'DELETE');
    ElMessage.success('已删除');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败');
  }
}

async function submitReply() {
  if (!current.value) return;
  if (!replyText.value.trim()) return ElMessage.warning('请填写回复内容');
  // 提交前二次确认可见性：回复用户可见 + 站内通知，不是内部备注
  try {
    await ElMessageBox.confirm(
      feedbackReplyConfirmText(isAppendReply(current.value.status)),
      '回复用户确认',
      { type: 'warning', confirmButtonText: '确认发送给用户' }
    );
  } catch {
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.feedbackReply(current.value.feedbackId), 'POST', {
      reply: replyText.value.trim()
    });
    replyDialog.value = false;
    // 通知发送失败后端不阻断回复落库，此处不宣称「通知已触发」
    ElMessage.success('已回复用户，用户可在「我的反馈」查看');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '回复失败');
  } finally {
    saving.value = false;
  }
}

// 首查前需先应用路由查询参数（applyRouteQuery），故关闭 autoLoad 由这里显式首查
onMounted(() => {
  applyRouteQuery();
  void crud.load();
});

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  await crud.search();
}

watch(
  () => [
    route.query.keyword,
    route.query.status,
    route.query.feedbackType,
    route.query.createdFrom,
    route.query.createdTo,
    route.query.overdueOnly,
    route.query.feedbackId,
    route.query.userId,
    route.query.deviceId,
    route.query.sessionId
  ],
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
  font-weight: 600;
  font-size: var(--admin-font-size-title);
}
.hint {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
}
.link-cell {
  appearance: none;
  border: 0;
  padding: 0;
  margin: 0;
  background: transparent;
  color: var(--el-color-primary);
  cursor: pointer;
  font: inherit;
}
.link-cell:hover {
  text-decoration: underline;
}
.muted {
  color: var(--layout-muted);
  font-size: var(--admin-font-size-table);
}
:deep(.row-sla-overdue) > td.el-table__cell {
  background: var(--el-color-danger-light-9) !important;
}
.empty-guide {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--space-2);
  max-width: 560px;
}
.empty-guide p {
  margin: 0;
  line-height: 1.5;
}
.reply-warning {
  margin-bottom: var(--space-3);
}
.reply-content {
  margin: 0 0 var(--space-3);
  color: var(--layout-muted);
  line-height: 1.5;
}
</style>
