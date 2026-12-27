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
          <el-table-column
            prop="title"
            label="标题"
            min-width="150"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">{{ sanitizeNotifyTitle(row.title) }}</template>
          </el-table-column>
          <el-table-column label="内容" min-width="240" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="rewriteBizNosInText(row.body) || ''">{{
                rewriteBizNosInText(row.body)
              }}</span>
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
import { reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Delete, Edit } from '@element-plus/icons-vue';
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
  audience?: string;
  bizType?: string;
  bizId?: string;
  createdAt: string;
};

const sending = ref(false);
const saving = ref(false);
const batchDeleting = ref(false);
const auth = useAuthStore();

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建
const crud = useCrudTable<NotificationRow>({
  rowKey: (r) => r.id,
  fetchPage: (params) => {
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    return api.request<{ items: NotificationRow[]; total: number }>(
      AdminEndpoints.growthNotificationsList(q)
    );
  },
  sort: { prop: 'id', mode: 'local' }
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '消息记录',
  exportPerm: 'ops:notify:export',
  headers: ['ID', '时间', '受众', '标题', '内容', '业务', '关联单号'],
  toRows: (rows) =>
    rows.map((row) => [
      row.id,
      formatTime(row.createdAt),
      audienceLabel(row.audience),
      row.title || '',
      rewriteBizNosInText(row.body || ''),
      dictLabel('notification_biz_type', row.bizType),
      displayBizNo(row.bizId, '无')
    ])
};

function rowActions(_row: NotificationRow): CrudRowAction[] {
  return [
    { key: 'edit', label: '编辑', icon: Edit, type: 'primary', perm: 'ops:notify:edit' },
    { key: 'delete', label: '删除', icon: Delete, type: 'danger', perm: 'ops:notify:delete' }
  ];
}

function onAction({ key, row }: { key: string; row: NotificationRow }) {
  if (key === 'edit') openEdit(row);
  else if (key === 'delete') void removeRow(row);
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
  if (sendForm.audience === 'CONSUMER' && !sendForm.userId.trim()) {
    ElMessage.warning('请填写用户ID');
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
    ElMessage.success(`已删除 ${res?.deleted ?? ids.length} 条`);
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
  const p = (n: number) => String(n).padStart(2, '0');
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(
    d.getMinutes()
  )}`;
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
</style>
