<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title">风控</span>
            <span class="hint">风险事件与黑名单；按 Tab 切换</span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-if="canBlacklist && tab === 'blacklist'" type="primary" @click="openAdd">
            加入黑名单
          </el-button>
          <!-- 无勾选走后端全量导出，有勾选（含勾满当前页）只导勾选行。
               双 tab 后端双码不同：事件 AND risk:export+risk:list（页码 list 兜得住），
               黑名单 AND risk:export+risk:blacklist（页码兜不住），
               故按 tab 动态 .all，只挂导出码时无 blacklist 码者点黑名单导出必 403 -->
          <el-button
            v-hasPermi.all="
              tab === 'blacklist'
                ? ['ops:risk:export', 'ops:risk:blacklist']
                : ['ops:risk:export', 'ops:risk:list']
            "
            @click="onExport"
            >{{ exportButtonLabel }}</el-button
          >
        </div>
      </div>
    </template>

    <el-tabs v-model="tab" v-stable-tabs @tab-change="onTabChange">
      <el-tab-pane label="风险事件" name="events">
        <div class="table-scroll">
          <div class="table-scroll-inner">
            <CrudTable
              :table="eventsCrud"
              pref-key="events"
              row-key="eventId"
              selectable
              :empty-text="eventKeyword.trim() ? '无匹配风险事件，请调整关键词' : '暂无风险事件'"
              :actions="canDispose ? eventActions : undefined"
              :action-width="100"
              actions-testid="risk-events"
              @action="onEventAction"
            >
              <template #toolbar>
                <el-input
                  v-model="eventKeyword"
                  clearable
                  placeholder="事件ID / 用户ID / 柜机编号 / 类型"
                  style="width: 300px"
                  @keyup.enter="eventsCrud.search()"
                  @clear="eventsCrud.search()"
                />
                <el-button type="primary" @click="eventsCrud.search()">查询</el-button>
                <el-button @click="resetEventFilters">重置</el-button>
              </template>
              <el-table-column label="事件" min-width="140" class-name="col-text">
                <template #default="{ row }">
                  <div class="id-cell">
                    <strong>{{ displayLabel('risk_event_type', row.eventType, '未知') }}</strong>
                    <small>{{ row.eventId }}</small>
                  </div>
                </template>
              </el-table-column>
              <el-table-column label="用户" width="100" class-name="col-text">
                <template #default="{ row }">
                  <button
                    v-if="row.userId"
                    type="button"
                    class="link-cell"
                    @click="goPath('/users', { keyword: String(row.userId) })"
                  >
                    {{ row.userId }}
                  </button>
                  <span v-else class="muted">无</span>
                </template>
              </el-table-column>
              <el-table-column
                label="设备"
                min-width="110"
                class-name="col-text"
                label-class-name="col-text"
              >
                <template #default="{ row }">
                  <button
                    v-if="row.deviceId"
                    type="button"
                    class="link-cell"
                    @click="goPath(`/devices/${encodeURIComponent(row.deviceId)}`)"
                  >
                    {{ row.deviceId }}
                  </button>
                  <span v-else class="muted">无</span>
                </template>
              </el-table-column>
              <el-table-column label="详情" min-width="160" class-name="col-text">
                <template #default="{ row }">{{
                  maskFreeTextDisplay(formatRiskEventDetail(row.detail)) || '暂无'
                }}</template>
              </el-table-column>
              <el-table-column
                label="级别"
                width="100"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <el-tag :type="dictTagType(row.severity)" size="small">
                    {{ dictLabel('risk_severity', row.severity) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column
                label="处置"
                width="120"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <el-tag size="small" :type="dispositionTag(row.dispositionStatus)">
                    {{ dispositionLabel(row.dispositionStatus) }}
                  </el-tag>
                </template>
              </el-table-column>
              <el-table-column
                label="处置备注"
                min-width="120"
                class-name="col-text"
                label-class-name="col-text"
              >
                <template #default="{ row }">{{
                  maskFreeTextDisplay(row.dispositionNote) || '暂无'
                }}</template>
              </el-table-column>
              <el-table-column
                align="center"
                label="处置时间"
                width="150"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">
                  <span v-if="row.dispositionAt" class="cell-datetime">{{
                    formatDateTime(row.dispositionAt)
                  }}</span>
                  <span v-else class="muted">暂无</span>
                </template>
              </el-table-column>
              <el-table-column
                align="center"
                label="操作人"
                width="110"
                class-name="col-status"
                label-class-name="col-status"
              >
                <!-- 2026-12-01 纠错：此列一度被误删。审计时查到的「risk_event 无 disposition_operator_id」
                     是**旧镜像**的 schema（V523 尚未执行）；重建镜像后 V523 已加列，
                     且 OpsRiskAdminService 会写入人工处置人 ⇒ 本列合法，恢复。 -->
                <template #default="{ row }">
                  <span v-if="row.dispositionOperatorId">{{ row.dispositionOperatorId }}</span>
                  <span v-else-if="row.dispositionStatus === 'ACKED'" class="muted">系统</span>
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
      </el-tab-pane>

      <el-tab-pane label="黑名单" name="blacklist">
        <div class="table-scroll">
          <div class="table-scroll-inner">
            <CrudTable
              :table="blacklistCrud"
              pref-key="blacklist"
              row-key="userId"
              selectable
              :empty-text="
                blacklistKeyword.trim() ? '无匹配黑名单记录，请调整关键词' : '暂无黑名单'
              "
              :actions="canBlacklist ? blacklistActions : undefined"
              :action-width="88"
              actions-testid="risk-blacklist"
              @action="onBlacklistAction"
            >
              <template #toolbar>
                <el-input
                  v-model="blacklistKeyword"
                  clearable
                  placeholder="用户ID / 来源"
                  style="width: 240px"
                  @keyup.enter="blacklistCrud.search()"
                  @clear="blacklistCrud.search()"
                />
                <el-button type="primary" @click="blacklistCrud.search()">查询</el-button>
                <el-button @click="resetBlacklistFilters">重置</el-button>
              </template>
              <el-table-column label="用户" width="120" class-name="col-text">
                <template #default="{ row }">
                  <button
                    type="button"
                    class="link-cell"
                    @click="goPath('/users', { keyword: String(row.userId) })"
                  >
                    {{ row.userId }}
                  </button>
                </template>
              </el-table-column>
              <el-table-column label="原因" min-width="180" class-name="col-text">
                <template #default="{ row }">{{
                  maskFreeTextDisplay(row.reason) || '无'
                }}</template>
              </el-table-column>
              <el-table-column
                label="来源"
                width="100"
                align="center"
                class-name="col-status"
                label-class-name="col-status"
              >
                <template #default="{ row }">{{ blacklistSourceLabel(row.source) }}</template>
              </el-table-column>
              <el-table-column label="到期" width="150" class-name="col-text">
                <template #default="{ row }">
                  <span v-if="row.expiresAt" class="cell-datetime">{{
                    isExpired(row.expiresAt)
                      ? `已到期 ${formatDateTime(row.expiresAt)}`
                      : formatDateTime(row.expiresAt)
                  }}</span>
                  <span v-else class="muted">永久</span>
                </template>
              </el-table-column>
              <el-table-column
                align="center"
                label="加入时间"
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
      </el-tab-pane>
    </el-tabs>

    <el-dialog v-model="disposeDialog" title="确认处置" destroy-on-close>
      <el-form ref="disposeFormRef" :model="disposeForm" :rules="disposeRules" label-width="auto">
        <el-form-item label="事件 ID">
          <span>{{ disposingEvent?.eventId }}</span>
        </el-form-item>
        <el-form-item label="处置备注" prop="note">
          <el-input
            v-model="disposeForm.note"
            type="textarea"
            :rows="4"
            maxlength="256"
            show-word-limit
            placeholder="请填写复核结论或处置依据（必填）"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="disposeDialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveDisposition">确认处置</el-button>
      </template>
    </el-dialog>

    <el-dialog v-model="addDialog" title="加入黑名单" destroy-on-close>
      <!-- 手工加黑不传 expiresAt ⇒ 永久封禁（到期列显「永久」），此前弹窗零提示 -->
      <InlineNotice
        type="warning"
        :closable="false"
        show-icon
        title="手工加入为永久封禁，不会自动到期；如需解除，须在本页手工移出。"
        style="margin-bottom: 12px"
      />
      <!-- H08：userId 不预填 1，必填校验走 el-form rules -->
      <el-form ref="addFormRef" :model="addForm" :rules="addRules" label-width="auto">
        <el-form-item label="用户 ID" prop="userId">
          <el-input-number
            v-model="addForm.userId"
            :min="1"
            :precision="0"
            controls-position="right"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="原因" prop="reason">
          <el-input v-model="addForm.reason" type="textarea" maxlength="200" show-word-limit />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="addDialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="saveBlacklist">确认</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import InlineNotice from '@/components/InlineNotice.vue';
import { computed, onActivated, onMounted, reactive, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { Delete, Check } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox, type FormInstance, type FormRules } from 'element-plus';
import { api, downloadAuthFile } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useListCsv } from '@/composables/useListCsv';
import { useNavAccess } from '@/composables/useNavAccess';
import { useAuthStore } from '@/stores/auth';
import { csvFileName } from '@/utils/csv';
import type {
  OpenApiRiskEventDto,
  OpenApiUserBlacklistDto,
  PageResult
} from '@aicabinet/shared-types';
import {
  dictLabel,
  dictTagType,
  displayLabel,
  formatRiskEventDetail
} from '@aicabinet/shared-dict';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { maskFreeTextDisplay } from '@/utils/phone-mask';

function isExpired(expiresAt?: string | null) {
  if (!expiresAt) return false;
  const t = Date.parse(expiresAt);
  return Number.isFinite(t) && t <= Date.now();
}
import {
  blacklistSourceLabel,
  canDisposeRiskEvent,
  dispositionLabel,
  normalizeDispositionNote,
  RISK_BLACKLIST_EXPORT_HEADERS,
  RISK_EVENT_EXPORT_HEADERS,
  riskBlacklistExportRow,
  riskEventExportRow,
  riskExportButtonLabel,
  riskExportUsesSelection,
  validDispositionNote
} from '@/utils/risk-admin-guards';

function dispositionTag(s?: string) {
  if (s === 'AUTO_CLEARED') return 'success';
  if (s === 'ACKED') return 'info';
  return 'warning';
}

type RiskEventRow = OpenApiRiskEventDto;
type BlacklistRow = OpenApiUserBlacklistDto;
const route = useRoute();
const { router, goPath } = useNavAccess();
const auth = useAuthStore();
const canBlacklist = computed(() => auth.hasPerm('ops:risk:blacklist'));
const canDispose = computed(() => auth.hasPerm('ops:risk:dispose'));

const saving = ref(false);
const tab = ref('events');
const routeKeyword = typeof route.query.keyword === 'string' ? route.query.keyword : '';
const eventKeyword = ref(route.query.tab === 'blacklist' ? '' : routeKeyword);
const blacklistKeyword = ref(route.query.tab === 'blacklist' ? routeKeyword : '');
function resetEventFilters(): void {
  eventKeyword.value = '';
  eventsCrud.search();
}
function resetBlacklistFilters(): void {
  blacklistKeyword.value = '';
  blacklistCrud.search();
}
// 🔴 不得预置 'events'：深链 ?tab=blacklist 首查只拉黑名单，loaded 却声称事件已拉，
// 切回风险事件时 onTabChange 跳过加载 ⇒ 永久空表（只能 F5）。两 tab 都以实际拉取成功为准。
const loaded = ref(new Set<string>());
const appliedEventKeyword = ref('');
const appliedBlacklistKeyword = ref('');
const addDialog = ref(false);
// H08：不再预填 userId=1（误触会把无关用户拉黑）；必填校验交给 el-form rules
const addFormRef = ref<FormInstance>();
const addForm = reactive<{ userId?: number; reason: string }>({ userId: undefined, reason: '' });
const addRules: FormRules = {
  userId: [{ required: true, message: '请填写用户 ID', trigger: 'blur' }],
  reason: [{ required: true, message: '请填写原因', trigger: 'blur' }]
};

const disposeDialog = ref(false);
const disposingEvent = ref<RiskEventRow | null>(null);
const disposeFormRef = ref<FormInstance>();
const disposeForm = reactive({ note: '' });
const disposeRules: FormRules = {
  note: [{ required: true, message: '请填写处置备注', trigger: 'blur' }]
};

// 列表状态机统一交给 CrudTable：分页 / 多选 / 竞态 / 空态 / 刷新 全部内建
const eventsCrud = useCrudTable<RiskEventRow>({
  rowKey: (r) => r.eventId ?? '',
  errorMessage: '风险事件加载失败',
  // 首查依赖路由 query.tab 的解析结果，故关闭自动加载，onMounted 里显式首查当前 Tab
  autoLoad: false,
  fetchPage: async (params) => {
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    appliedEventKeyword.value = eventKeyword.value.trim();
    if (appliedEventKeyword.value) q.set('keyword', appliedEventKeyword.value);
    const data = await api.request<PageResult<RiskEventRow> | RiskEventRow[]>(
      AdminEndpoints.riskEventsList(q),
      'GET'
    );
    loaded.value.add('events');
    return data;
  }
});

const blacklistCrud = useCrudTable<BlacklistRow>({
  rowKey: (r) => r.userId ?? '',
  errorMessage: '黑名单加载失败',
  // 首查延迟到首次切到黑名单 Tab（loaded 懒加载约定），同样关闭自动加载
  autoLoad: false,
  fetchPage: async (params) => {
    if (!canBlacklist.value) {
      // 无权限：不请求，置空并提示（与迁移前行为一致，不记入 loaded，切回仍会重试提示）
      ElMessage.warning('当前账号无黑名单权限');
      return { items: [], total: 0 };
    }
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    appliedBlacklistKeyword.value = blacklistKeyword.value.trim();
    if (appliedBlacklistKeyword.value) q.set('keyword', appliedBlacklistKeyword.value);
    const data = await api.request<PageResult<BlacklistRow>>(
      AdminEndpoints.riskBlacklistList(q),
      'GET'
    );
    loaded.value.add('blacklist');
    // 后端已分页（searchPage）：直接用其 items/total，不再前端全量切片
    return { items: data.items ?? [], total: data.total ?? 0 };
  }
});

const exportButtonLabel = computed(() =>
  riskExportButtonLabel(
    tab.value === 'blacklist' ? blacklistCrud.selectedKeys.length : eventsCrud.selectedKeys.length
  )
);

// 页头导出：有勾选（含勾满当前页）只导勾选行，无勾选走后端全量（上限 5000 条，
// ExportGuardAspect 审计+限流+截断头）。选中导出是纯前端 CSV：数据已在当前页可见、
// 按钮有双码门，但无服务端审计/限流——残留，是否建「按 ID 后端导出」端点待拍板。
// 两种导出共用同一列集（risk-admin-guards 常量，后端 OpsCsvExportService 同序）。
const { onExport: exportEvents } = useListCsv({
  filePrefix: '风险事件',
  scope: () => ({ total: eventsCrud.total, selected: eventsCrud.hasSelection }),
  headers: RISK_EVENT_EXPORT_HEADERS,
  toRows: () =>
    eventsCrud.pickSelected(eventsCrud.items).map((row) =>
      riskEventExportRow(row, {
        eventTypeLabel: (code) => displayLabel('risk_event_type', code, '未知'),
        severityLabel: (code) => dictLabel('risk_severity', code),
        detailText: (detail) => (detail ? maskFreeTextDisplay(formatRiskEventDetail(detail)) : ''),
        formatDateTime: (value) => formatDateTime(value ?? undefined)
      })
    )
});

const { onExport: exportBlacklist } = useListCsv({
  filePrefix: '黑名单',
  scope: () => ({ total: blacklistCrud.total, selected: blacklistCrud.hasSelection }),
  headers: RISK_BLACKLIST_EXPORT_HEADERS,
  toRows: () =>
    blacklistCrud
      .pickSelected(blacklistCrud.items)
      .map((row) => riskBlacklistExportRow(row, (value) => formatDateTime(value ?? undefined)))
});

async function onExport() {
  const isBlacklist = tab.value === 'blacklist';
  const selectedCount = isBlacklist
    ? blacklistCrud.selectedKeys.length
    : eventsCrud.selectedKeys.length;
  if (riskExportUsesSelection(selectedCount)) {
    if (isBlacklist) exportBlacklist();
    else exportEvents();
    return;
  }
  try {
    const appliedKeyword = isBlacklist ? appliedBlacklistKeyword.value : appliedEventKeyword.value;
    const exportUrl =
      (isBlacklist ? AdminEndpoints.riskBlacklistExport : AdminEndpoints.riskEventsExport) +
      (appliedKeyword ? `?keyword=${encodeURIComponent(appliedKeyword)}` : '');
    const result = await downloadAuthFile(
      exportUrl,
      csvFileName(isBlacklist ? '黑名单' : '风险事件')
    );
    if (result.truncated) {
      ElMessage.warning(`已导出最新 ${result.rows ?? 5000} 条（已达 5000 条上限，其余未导出）`);
    } else if (result.rows != null) {
      ElMessage.success(`已导出全部 ${result.rows} 条`);
    } else {
      ElMessage.success('已导出');
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '导出失败');
  }
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (tab.value && tab.value !== 'events') query.tab = tab.value;
  router.replace({ query });
}

function applyRouteQuery() {
  const qTab = typeof route.query.tab === 'string' ? route.query.tab : '';
  const next = qTab === 'blacklist' ? 'blacklist' : 'events';
  if (next !== tab.value) {
    tab.value = next;
    return true;
  }
  return false;
}

function onTabChange(name: string | number) {
  const key = String(name);
  syncRouteQuery();
  if (!loaded.value.has(key)) {
    if (key === 'blacklist') void blacklistCrud.load();
    else void eventsCrud.load();
  }
}

function eventActions(row: RiskEventRow): CrudRowAction[] {
  if (!canDisposeRiskEvent(row)) return [];
  return [{ key: 'dispose', label: '确认处置', icon: Check, type: 'primary' }];
}

function onEventAction({ key, row }: { key: string; row: RiskEventRow }) {
  if (key === 'dispose') openDispose(row);
}

function openDispose(row: RiskEventRow) {
  disposingEvent.value = row;
  disposeForm.note = '';
  disposeDialog.value = true;
}

async function saveDisposition() {
  if (saving.value) return;
  const row = disposingEvent.value;
  if (!row?.eventId) return;
  if (disposeFormRef.value) {
    const valid = await disposeFormRef.value.validate().then(
      () => true,
      () => false
    );
    if (!valid) return;
  }
  const note = normalizeDispositionNote(disposeForm.note);
  if (!validDispositionNote(note)) {
    ElMessage.warning('请填写 1～256 个字符的处置备注');
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.riskEventDispose(row.eventId), 'POST', { note });
    disposeDialog.value = false;
    ElMessage.success('已确认处置');
    await eventsCrud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '处置失败'));
  } finally {
    saving.value = false;
  }
}

function blacklistActions(_row: BlacklistRow): CrudRowAction[] {
  return [{ key: 'remove', label: '移出', icon: Delete, type: 'danger' }];
}

function onBlacklistAction({ key, row }: { key: string; row: BlacklistRow }) {
  if (key === 'remove') void removeBlacklist(row);
}

function openAdd() {
  Object.assign(addForm, { userId: undefined, reason: '' });
  addDialog.value = true;
}

async function saveBlacklist() {
  if (saving.value) return;
  if (addFormRef.value) {
    const valid = await addFormRef.value.validate().then(
      () => true,
      () => false
    );
    if (!valid) return;
  }
  if (!addForm.userId || !addForm.reason.trim()) {
    return ElMessage.warning('请填写用户 ID 和原因');
  }
  try {
    await ElMessageBox.confirm(
      `确认将用户 ${addForm.userId} 永久加入黑名单？不会自动到期，解除须手工移出。`,
      '永久封禁确认',
      { type: 'warning', confirmButtonText: '永久加入', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.riskBlacklist, 'POST', {
      userId: addForm.userId,
      reason: addForm.reason.trim()
    });
    addDialog.value = false;
    ElMessage.success('已加入黑名单');
    loaded.value.delete('blacklist');
    await blacklistCrud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败');
  } finally {
    saving.value = false;
  }
}

async function removeBlacklist(row: BlacklistRow) {
  if (row.userId == null) {
    ElMessage.error('缺少用户 ID');
    return;
  }
  try {
    await ElMessageBox.confirm(`确认将用户 ${row.userId} 移出黑名单？`, '移出黑名单', {
      type: 'warning'
    });
    await api.request(AdminEndpoints.riskBlacklistUser(row.userId), 'DELETE');
    ElMessage.success('已移出');
    await blacklistCrud.load();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '操作失败'));
  }
}

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  if (tab.value === 'blacklist') await blacklistCrud.load();
  else await eventsCrud.load();
}

watch(
  () => route.query.tab,
  () => {
    void reloadFromRouteQuery();
  }
);

onMounted(() => {
  applyRouteQuery();
  // 两个 crud 均已 autoLoad:false：首查依赖路由 query.tab 解析结果，这里显式首查当前 Tab
  if (tab.value === 'blacklist') void blacklistCrud.load();
  else void eventsCrud.load();
});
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
.page-card-head__actions {
  display: flex;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.id-cell {
  display: grid;
  gap: 2px;
  line-height: 1.35;
}
.id-cell strong {
  font-weight: 650;
}
.id-cell small {
  color: var(--el-text-color-secondary);
  font-family: inherit;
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
  color: var(--el-text-color-secondary);
}
</style>
