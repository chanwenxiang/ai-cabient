<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >消息记录<HelpTip
                content="站内信发送记录；可手动向消费者 / 商户发信。"
                aria-label="消息记录说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-hasPermi="['ops:notify:delete']"
            type="danger"
            plain
            :disabled="!crud.hasSelection"
            :loading="batchDeleting"
            @click="batchRemove"
            >删除选中</el-button
          >
          <el-button v-hasPermi="['ops:notify:send']" type="primary" @click="openSend"
            >发送站内信</el-button
          >
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="标题 / 内容 / 关联单号 / 商户编号"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="受众">
        <el-select
          v-model="audienceFilter"
          clearable
          placeholder="全部"
          style="width: 110px"
          @change="search"
        >
          <el-option label="消费者" value="CONSUMER" />
          <el-option label="商户" value="MERCHANT" />
        </el-select>
      </el-form-item>
      <el-form-item label="渠道">
        <el-select
          v-model="channelFilter"
          clearable
          placeholder="全部"
          style="width: 130px"
          @change="search"
        >
          <el-option label="站内信" value="IN_APP" />
          <el-option label="微信订阅" value="WECHAT_SUBSCRIBE" />
          <el-option label="短信" value="SMS" />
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
          <el-option label="已受理" value="SENT" />
          <el-option label="失败" value="FAILED" />
          <el-option :label="dictLabel('notification_log_status', 'CLOSED')" value="CLOSED" />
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
          row-key="id"
          selectable
          :actions="rowActions"
          :action-width="140"
          :actions-testid="'notify'"
          empty-text="暂无消息记录"
          sort-field-label="通知编号"
          :csv="csvOptions"
          @action="onAction"
        >
          <el-table-column prop="id" label="通知编号" width="90" class-name="col-text" />
          <el-table-column
            label="时间"
            width="150"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column
            label="受众"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="row.audience === 'CONSUMER' ? 'primary' : 'warning'">{{
                audienceLabel(row.audience)
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="收件人" width="140" class-name="col-text">
            <template #default="{ row }">{{ recipientLabel(row) }}</template>
          </el-table-column>
          <el-table-column
            label="渠道/状态"
            width="120"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                size="small"
                :type="
                  row.status === 'FAILED' ? 'danger' : row.status === 'CLOSED' ? 'info' : 'success'
                "
              >
                {{ channelLabel(row.channel) }} · {{ statusLabel(row.status) }}
              </el-tag>
              <div v-if="row.channel === 'IN_APP'" class="muted">
                {{ row.read ? '已读' : '未读' }}
              </div>
            </template>
          </el-table-column>
          <el-table-column
            prop="title"
            label="标题"
            min-width="150"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              {{ maskPhones(sanitizeNotifyTitle(row.title) || '') }}
            </template>
          </el-table-column>
          <el-table-column label="内容" min-width="240" class-name="col-text">
            <template #default="{ row }">
              <span
                class="cell-ellipsis"
                :title="maskPhones(rewriteBizNosInText(row.body)) || ''"
                >{{ maskPhones(rewriteBizNosInText(row.body)) }}</span
              >
            </template>
          </el-table-column>
          <el-table-column label="业务" width="100" class-name="col-text">
            <template #default="{ row }">
              <span
                class="cell-ellipsis"
                :title="dictLabel('notification_biz_type', row.bizType) || ''"
                >{{ dictLabel('notification_biz_type', row.bizType) }}</span
              >
            </template>
          </el-table-column>
          <el-table-column label="关联单号" width="150" class-name="col-text">
            <template #default="{ row }">{{ displayBizNo(row.bizId, '无') }}</template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog v-model="sendVisible" title="发送站内信" class="dialog-wide" destroy-on-close>
      <el-form label-width="auto">
        <div class="form-group-title">接收对象</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="受众" required>
              <el-radio-group v-model="sendForm.audience">
                <el-radio value="CONSUMER">消费者</el-radio>
                <el-radio value="MERCHANT">商户</el-radio>
              </el-radio-group>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item v-if="sendForm.audience === 'CONSUMER'" label="用户编号" required>
              <el-input v-model="sendForm.userId" placeholder="如 10001" />
            </el-form-item>
            <el-form-item v-else label="商户编号" required>
              <!-- 2026-12-21：12 位编号手输（要去列表复制粘贴）改商户下拉；
                   目录加载失败时 allow-create 仍可手输兜底 -->
              <el-select
                v-model="sendForm.merchantId"
                filterable
                clearable
                allow-create
                default-first-option
                :loading="merchantOptionsLoading"
                placeholder="选择商户"
                style="width: 100%"
              >
                <el-option
                  v-for="m in merchantOptions"
                  :key="m.merchantId"
                  :label="`${m.merchantName || m.merchantId}（${m.merchantId}）`"
                  :value="m.merchantId"
                />
              </el-select>
            </el-form-item>
          </el-col>
        </el-row>

        <div class="form-group-title">消息内容</div>
        <el-row :gutter="16">
          <el-col :span="24">
            <el-form-item label="标题" required>
              <el-input v-model="sendForm.title" maxlength="80" show-word-limit />
            </el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item label="内容" required>
              <el-input
                v-model="sendForm.body"
                type="textarea"
                :rows="4"
                maxlength="500"
                show-word-limit
              />
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="sendVisible = false">取消</el-button>
        <el-button type="primary" :loading="sending" @click="doSend">发送</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="editVisible" title="编辑站内信" destroy-on-close>
      <el-form label-width="auto">
        <el-form-item label="标题" required>
          <el-input v-model="editForm.title" maxlength="80" show-word-limit />
        </el-form-item>
        <el-form-item label="内容" required>
          <el-input
            v-model="editForm.body"
            type="textarea"
            :rows="4"
            maxlength="500"
            show-word-limit
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="doSaveEdit">保存</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { reactive, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { CircleClose, Delete, Edit, RefreshRight } from '@element-plus/icons-vue';
import { dictLabel } from '@aicabinet/shared-dict';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { useAuthStore } from '@/stores/auth';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import {
  displayBizNo,
  rewriteBizNosInText,
  sanitizeNotifyTitle
} from '@aicabinet/shared-uni/format';

type NotificationRow = {
  id: number;
  title: string;
  body: string;
  templateCode?: string;
  channel?: string;
  audience?: string;
  bizType?: string;
  bizId?: string;
  read?: boolean;
  readAt?: string;
  createdAt: string;
  recipientUserId?: number;
  recipientMerchantId?: string;
  recipientName?: string;
  status?: string;
};

// 深链 ?status=FAILED 等此前不读 query，失败通知无从定位（只能进页手动筛）；
// 非法值回落全部，避免脏参数查出空列表被误判无记录。
const route = useRoute();
const queryText = (key: string, allowed: string[]) => {
  const raw = typeof route.query[key] === 'string' ? route.query[key].trim().toUpperCase() : '';
  return allowed.includes(raw) ? raw : '';
};
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
const audienceFilter = ref(queryText('audience', ['CONSUMER', 'MERCHANT']));
const channelFilter = ref(queryText('channel', ['IN_APP', 'WECHAT_SUBSCRIBE', 'SMS']));
const statusFilter = ref(queryText('status', ['SENT', 'FAILED', 'CLOSED']));

function search() {
  void crud.search();
}
function reset() {
  keyword.value = '';
  audienceFilter.value = '';
  channelFilter.value = '';
  statusFilter.value = '';
  void crud.search();
}
/** 收件人脱敏：姓名留首尾、编号只露尾段，列表/导出同口径。 */
function maskName(name?: string) {
  const n = (name || '').trim();
  if (!n) return '';
  if (/^1\d{10}$/.test(n)) return maskPhones(n);
  return n.length <= 2 ? `${n[0]}*` : `${n[0]}*${n[n.length - 1]}`;
}
function maskPhones(text?: string) {
  return String(text || '').replace(/1[3-9]\d{9}/g, (m) => `${m.slice(0, 3)}****${m.slice(-4)}`);
}
function recipientLabel(row: NotificationRow) {
  const name = maskName(row.recipientName);
  if (row.audience === 'MERCHANT') {
    const id = row.recipientMerchantId || '';
    return name ? `${name}（…${id.slice(-4)}）` : id ? `商户 …${id.slice(-4)}` : '暂无';
  }
  return name || (row.recipientUserId ? `用户 …${String(row.recipientUserId).slice(-4)}` : '暂无');
}
function channelLabel(channel?: string) {
  return (
    ({ IN_APP: '站内信', WECHAT_SUBSCRIBE: '微信订阅', SMS: '短信' } as Record<string, string>)[
      channel || ''
    ] ||
    channel ||
    '未知渠道'
  );
}
function statusLabel(status?: string) {
  return status === 'SENT'
    ? '已受理'
    : status === 'FAILED'
      ? '失败'
      : status === 'CLOSED'
        ? dictLabel('notification_log_status', 'CLOSED')
        : status || '未知';
}

const sending = ref(false);
const saving = ref(false);
const batchDeleting = ref(false);
const auth = useAuthStore();

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建
const crud = useCrudTable<NotificationRow>({
  rowKey: (r) => r.id,
  fetchPage: (params) => {
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    if (keyword.value.trim()) q.set('q', keyword.value.trim());
    if (audienceFilter.value) q.set('audience', audienceFilter.value);
    if (channelFilter.value) q.set('channel', channelFilter.value);
    if (statusFilter.value) q.set('status', statusFilter.value);
    return api.request<{ items: NotificationRow[]; total: number }>(
      AdminEndpoints.growthNotificationsList(q)
    );
  }
  // 服务端分页且后端未提供 sortDir：禁用本地排序（只排当前页是假顺序），按服务端默认顺序展示
});

// keep-alive 缓存页再次深链进入时重新落位筛选（初始值只读一次）
watch(
  () =>
    [route.query.status, route.query.audience, route.query.channel, route.query.keyword] as const,
  () => {
    const nextStatus = queryText('status', ['SENT', 'FAILED', 'CLOSED']);
    const nextAudience = queryText('audience', ['CONSUMER', 'MERCHANT']);
    const nextChannel = queryText('channel', ['IN_APP', 'WECHAT_SUBSCRIBE', 'SMS']);
    const nextKeyword = typeof route.query.keyword === 'string' ? route.query.keyword : '';
    if (
      nextStatus === statusFilter.value &&
      nextAudience === audienceFilter.value &&
      nextChannel === channelFilter.value &&
      nextKeyword === keyword.value
    ) {
      return;
    }
    statusFilter.value = nextStatus;
    audienceFilter.value = nextAudience;
    channelFilter.value = nextChannel;
    keyword.value = nextKeyword;
    void crud.search();
  }
);

const csvOptions: CrudCsvOptions = {
  filePrefix: '消息记录',
  exportPerm: 'ops:notify:export',
  headers: [
    'ID',
    '时间',
    '受众',
    '收件人',
    '渠道',
    '状态',
    '已读',
    '标题',
    '内容',
    '业务',
    '关联单号'
  ],
  toRows: (rows) =>
    rows.map((row) => [
      row.id,
      formatTime(row.createdAt),
      audienceLabel(row.audience),
      recipientLabel(row),
      channelLabel(row.channel),
      statusLabel(row.status),
      row.channel === 'IN_APP' ? (row.read ? '已读' : '未读') : '',
      maskPhones(sanitizeNotifyTitle(row.title) || ''),
      maskPhones(rewriteBizNosInText(row.body || '')),
      dictLabel('notification_biz_type', row.bizType),
      displayBizNo(row.bizId, '无')
    ])
};

const failedBusyId = ref(0);
function rowActions(row: NotificationRow): CrudRowAction[] {
  // 投递失败处置（后端同闸）：外部渠道可重试重投，确认不再投递可关闭
  if (row.status === 'FAILED') {
    const busy = failedBusyId.value === row.id;
    const actions: CrudRowAction[] = [];
    if (row.channel !== 'IN_APP') {
      actions.push({
        key: 'retry',
        label: '重试',
        icon: RefreshRight,
        type: 'primary',
        perm: 'ops:notify:send',
        disabled: busy
      });
    }
    actions.push({
      key: 'close',
      label: '关闭',
      icon: CircleClose,
      type: 'danger',
      perm: 'ops:notify:edit',
      disabled: busy
    });
    return actions;
  }
  // 仅未读手动站内信可改删（后端同闸）：系统/外部/已读消息不给死入口
  if (row.templateCode !== 'OPS_MANUAL' || row.channel !== 'IN_APP' || row.read) return [];
  return [
    { key: 'edit', label: '编辑', icon: Edit, type: 'primary', perm: 'ops:notify:edit' },
    { key: 'delete', label: '删除', icon: Delete, type: 'danger', perm: 'ops:notify:delete' }
  ];
}

function onAction({ key, row }: { key: string; row: NotificationRow }) {
  if (key === 'edit') openEdit(row);
  else if (key === 'delete') void removeRow(row);
  else if (key === 'retry') void retryRow(row);
  else if (key === 'close') void closeRow(row);
}

async function retryRow(row: NotificationRow) {
  try {
    await ElMessageBox.confirm(
      `重试投递失败消息 #${row.id}（${channelLabel(row.channel)}）？将回置投递队列立即重投。`,
      '重试投递',
      { type: 'warning', confirmButtonText: '确认重试', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  failedBusyId.value = row.id;
  try {
    const updated = await api.request<NotificationRow>(
      AdminEndpoints.growthNotificationRetry(row.id),
      'POST',
      {}
    );
    if (updated.status === 'SENT') ElMessage.success('重试投递成功');
    else ElMessage.warning('本次重试仍失败，已回投递队列自动重试');
    await crud.refresh();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '重试失败');
  } finally {
    failedBusyId.value = 0;
  }
}

async function closeRow(row: NotificationRow) {
  let reason = '';
  try {
    const { value } = await ElMessageBox.prompt(
      `关闭投递失败消息 #${row.id}？关闭后不再投递，记录保留可查。`,
      '关闭失败消息',
      {
        type: 'warning',
        inputPlaceholder: '关闭原因（可选，记审计）',
        confirmButtonText: '确认关闭',
        cancelButtonText: '取消'
      }
    );
    reason = (value || '').trim();
  } catch {
    return;
  }
  failedBusyId.value = row.id;
  try {
    await api.request(AdminEndpoints.growthNotificationClose(row.id), 'POST', {
      reason: reason || undefined
    });
    ElMessage.success(dictLabel('notification_log_status', 'CLOSED'));
    await crud.refresh();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '关闭失败');
  } finally {
    failedBusyId.value = 0;
  }
}

const sendVisible = ref(false);
const sendForm = reactive({
  audience: 'CONSUMER',
  userId: '',
  merchantId: '',
  title: '',
  body: ''
});
const editVisible = ref(false);
const editForm = reactive({ id: 0, title: '', body: '' });

function audienceLabel(audience?: string) {
  return audience === 'CONSUMER' ? '消费者' : audience === 'MERCHANT' ? '商户' : audience || '未知';
}

function openSend() {
  sendForm.audience = 'CONSUMER';
  sendForm.userId = '';
  sendForm.merchantId = '';
  sendForm.title = '';
  sendForm.body = '';
  sendVisible.value = true;
  void loadMerchantOptions();
}

/** 商户下拉选项（merchantsCatalog，与费率台账同款）；失败不阻塞发送，allow-create 手输兜底 */
const merchantOptions = ref<Array<{ merchantId: string; merchantName?: string }>>([]);
const merchantOptionsLoading = ref(false);
let merchantCatalogLoaded = false;
async function loadMerchantOptions() {
  if (merchantCatalogLoaded || !auth.hasPerm('ops:merchant:list')) return;
  merchantOptionsLoading.value = true;
  try {
    const data = await api.request<{
      items?: Array<{ merchantId: string; merchantName?: string }>;
    }>(AdminEndpoints.merchantsCatalog, 'GET');
    merchantOptions.value = data.items || [];
    merchantCatalogLoaded = true;
  } catch {
    merchantOptions.value = [];
  } finally {
    merchantOptionsLoading.value = false;
  }
}

function openEdit(row: NotificationRow) {
  editForm.id = row.id;
  editForm.title = row.title || '';
  editForm.body = row.body || '';
  editVisible.value = true;
}

async function doSend() {
  // 消息重复修复（lane D）：loading 态按钮仍可被连点/回车重入，无守卫会并发发多条；
  // 后端另有 120 秒窗口去重兜底，前端先挡住同一次操作内的重复提交。
  if (sending.value) return;
  if (!sendForm.title.trim() || !sendForm.body.trim()) {
    ElMessage.warning('请填写标题与内容');
    return;
  }
  if (sendForm.audience === 'CONSUMER' && !/^\d+$/.test(sendForm.userId.trim())) {
    ElMessage.warning('用户ID须为正整数');
    return;
  }
  if (sendForm.audience === 'MERCHANT' && !(sendForm.merchantId ?? '').trim()) {
    ElMessage.warning('请填写商户编号');
    return;
  }
  sending.value = true;
  try {
    await api.request(AdminEndpoints.growthNotificationsSend, 'POST', {
      audience: sendForm.audience,
      userId: sendForm.audience === 'CONSUMER' ? Number(sendForm.userId) : null,
      merchantId: sendForm.audience === 'MERCHANT' ? (sendForm.merchantId ?? '').trim() : null,
      title: sendForm.title.trim(),
      body: sendForm.body.trim()
    });
    // 钉语义（2026-11-06 拍板 B 档）：后端 notification_log.status=SENT 只代表「渠道已受理」
    // （阿里云 Code=OK / 微信 errcode=0），表里没有投递回执列 ⇒ 文案不得写成「已发送」暗示已送达。
    ElMessage.success('渠道已受理（不代表用户已收到）');
    sendVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '发送失败');
  } finally {
    sending.value = false;
  }
}

async function doSaveEdit() {
  if (saving.value) return;
  if (!editForm.title.trim() || !editForm.body.trim()) {
    ElMessage.warning('请填写标题与内容');
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.growthNotification(editForm.id), 'PUT', {
      title: editForm.title.trim(),
      body: editForm.body.trim()
    });
    ElMessage.success('已更新');
    editVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

async function removeRow(row: NotificationRow) {
  try {
    await ElMessageBox.confirm(`确认删除消息 ${row.id}？`, '删除消息', { type: 'warning' });
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.growthNotification(row.id), 'DELETE');
    ElMessage.success('已删除');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败');
  }
}

async function batchRemove() {
  const ids = crud.selectedKeys.map(Number).filter((n) => Number.isFinite(n) && n > 0);
  if (!ids.length) return;
  try {
    await ElMessageBox.confirm(`确认删除选中的 ${ids.length} 条消息？`, '批量删除', {
      type: 'warning'
    });
  } catch {
    return;
  }
  batchDeleting.value = true;
  try {
    const res = await api.request<{ deleted: number }>(
      AdminEndpoints.growthNotificationsBatchDelete,
      'POST',
      { ids }
    );
    const deleted = Number(res?.deleted) || 0;
    if (deleted < ids.length)
      ElMessage.warning(
        `已删除 ${deleted} 条，${ids.length - deleted} 条不可删（系统/已读消息）或已不存在`
      );
    else ElMessage.success(`已删除 ${deleted} 条`);
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '批量删除失败');
  } finally {
    batchDeleting.value = false;
  }
}

function formatTime(t?: string) {
  if (!t) return '暂无';
  const d = new Date(t);
  if (Number.isNaN(d.getTime())) return '暂无';
  return d.toLocaleString('zh-CN', { hour12: false, timeZone: 'Asia/Shanghai' });
}
</script>

<style scoped>
.muted {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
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
</style>
