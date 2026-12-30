<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title">维修工单</span>
            <span class="hint">轻量工单流转 · 不含配件库存</span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <!-- 刷新迁入 CrudTable 内建统一交互行 -->
          <el-button
            v-hasPermi="['ops:repair:edit']"
            :disabled="!crud.hasSelection"
            @click="openAssign"
          >
            批量指派{{ crud.selectedKeys.length ? `（${crud.selectedKeys.length}）` : '' }}
          </el-button>
          <el-button v-hasPermi="['ops:repair:edit']" type="primary" @click="openCreate"
            >新建工单</el-button
          >
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="工单号 / 标题 / 设备 / 商户 / 负责人…"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="状态" class="filter-item-sm">
        <el-select v-model="status" clearable placeholder="全部" @change="search">
          <el-option
            v-for="item in statusOptions"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="设备" class="filter-item-grow">
        <el-select v-model="deviceId" clearable filterable placeholder="选择设备" @change="search">
          <el-option
            v-for="d in deviceOptions"
            :key="d.deviceId"
            :label="`${d.deviceName || d.deviceId}（${d.deviceId}）`"
            :value="d.deviceId"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="优先级" class="filter-item-sm">
        <el-select v-model="priority" clearable placeholder="全部" @change="search">
          <el-option
            v-for="item in priorityOptions"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="故障类型" class="filter-item-sm">
        <el-select v-model="faultType" clearable filterable placeholder="全部" @change="search">
          <el-option
            v-for="item in faultOptions"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="来源" class="filter-item-sm">
        <el-select v-model="source" clearable placeholder="全部" @change="search">
          <el-option
            v-for="item in sourceOptions"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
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
          row-key="ticketId"
          manage-table="repair_ticket"
          selectable
          :actions="rowActions"
          :action-width="190"
          actions-testid="repair"
          :empty-text="
            keyword.trim()
              ? `未找到与「${keyword.trim()}」相关的维修工单，可清空关键词查看全部`
              : '暂无维修工单'
          "
          sort-field-label="工单号"
          @action="onAction"
        >
          <el-table-column
            prop="ticketId"
            label="工单号"
            width="88"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              <span class="cell-id">{{ displayBizNo(row.ticketId) }}</span>
            </template>
          </el-table-column>
          <el-table-column
            prop="deviceId"
            label="设备"
            min-width="120"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              <el-button
                v-if="canAccessPath('/devices')"
                link
                type="primary"
                @click="goPath(`/devices/${encodeURIComponent(row.deviceId)}`)"
              >
                {{ row.deviceName || row.deviceId }}
              </el-button>
              <span v-else>{{ row.deviceName || row.deviceId }}</span>
            </template>
          </el-table-column>
          <el-table-column
            prop="merchantName"
            label="商户"
            min-width="100"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">{{ row.merchantName || row.merchantId || '无' }}</template>
          </el-table-column>
          <el-table-column
            prop="title"
            label="标题"
            min-width="110"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column
            prop="faultType"
            label="故障类型"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ faultLabel(row.faultType) }}</template>
          </el-table-column>
          <el-table-column
            prop="priority"
            label="优先级"
            width="64"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ priorityLabel(row.priority) }}</template>
          </el-table-column>
          <el-table-column
            prop="status"
            label="状态"
            width="72"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="statusType(row.status)" size="small">{{
                statusLabel(row.status)
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column
            prop="source"
            label="来源"
            width="84"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ sourceLabel(row.source) }}</template>
          </el-table-column>
          <el-table-column label="负责人" width="84" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="row.assignee || ''">{{
                row.assignee || '无'
              }}</span>
            </template>
          </el-table-column>
          <el-table-column label="备注" min-width="96" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="row.remark || ''">{{ row.remark || '无' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="创建时间"
            width="124"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ formatDateTime(row.createdAt) || '无' }}</template>
          </el-table-column>
          <el-table-column
            label="关闭时间"
            width="104"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ formatDateTime(row.closedAt) || '无' }}</template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog
      v-model="createVisible"
      title="新建维修工单"
      class="dialog-wide"
      destroy-on-close
      append-to-body
    >
      <el-form label-width="auto">
        <div class="form-group-title">工单信息</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="设备" required>
              <el-select
                v-model="form.deviceId"
                filterable
                clearable
                placeholder="从设备列表选择"
                style="width: 100%"
              >
                <el-option
                  v-for="d in deviceOptions"
                  :key="d.deviceId"
                  :label="`${d.deviceName || d.deviceId}（${d.deviceId}）`"
                  :value="d.deviceId"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="标题" required>
              <el-input v-model="form.title" placeholder="一句话描述故障" />
            </el-form-item>
          </el-col>
        </el-row>

        <div class="form-group-title">故障与指派</div>
        <el-row :gutter="16">
          <el-col :span="12">
            <el-form-item label="故障类型">
              <el-select
                v-model="form.faultType"
                filterable
                allow-create
                clearable
                placeholder="选择或输入"
                style="width: 100%"
              >
                <el-option
                  v-for="item in faultOptions"
                  :key="item.value"
                  :label="item.label"
                  :value="item.value"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="优先级">
              <el-select v-model="form.priority" style="width: 100%">
                <el-option
                  v-for="item in priorityOptions"
                  :key="item.value"
                  :label="item.label"
                  :value="item.value"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="负责人">
              <!-- 选项 = 部门管理中「维修部门」的成员；allow-create 兜底：
                   部门未建/无成员时仍可手动输入（后端 assignee 本就是自由文本） -->
              <el-select
                v-model="form.assignee"
                filterable
                clearable
                allow-create
                default-first-option
                placeholder="选择维修人员或手动输入"
                style="width: 100%"
              >
                <el-option
                  v-for="name in repairMemberOptions"
                  :key="name"
                  :label="name"
                  :value="name"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item label="备注">
              <!-- 后端维修备注上限 512 字 -->
              <el-input
                v-model="form.remark"
                type="textarea"
                :rows="3"
                maxlength="512"
                show-word-limit
              />
            </el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="create">创建</el-button>
      </template>
    </el-dialog>

    <ResizableDrawer
      v-model="detailVisible"
      title="工单详情"
      storage-key="admin.drawer.repair.detail"
      :default-width="480"
      :min-width="420"
      append-to-body
    >
      <div v-loading="!detailHydrated" class="repair-detail-pane">
        <template v-if="detail">
          <el-descriptions :column="1" border>
            <el-descriptions-item label="工单号">{{
              displayBizNo(detail.ticket.ticketId)
            }}</el-descriptions-item>
            <el-descriptions-item label="设备">{{
              detail.ticket.deviceName || detail.ticket.deviceId
            }}</el-descriptions-item>
            <el-descriptions-item
              v-if="detail.ticket.merchantName || detail.ticket.merchantId"
              label="商户"
            >
              {{ detail.ticket.merchantName || detail.ticket.merchantId }}
            </el-descriptions-item>
            <el-descriptions-item label="标题">{{ detail.ticket.title }}</el-descriptions-item>
            <el-descriptions-item label="来源">{{
              sourceLabel(detail.ticket.source)
            }}</el-descriptions-item>
            <el-descriptions-item label="故障类型">{{
              faultLabel(detail.ticket.faultType)
            }}</el-descriptions-item>
            <el-descriptions-item label="状态">{{
              statusLabel(detail.ticket.status)
            }}</el-descriptions-item>
            <el-descriptions-item label="优先级">{{
              priorityLabel(detail.ticket.priority)
            }}</el-descriptions-item>
            <el-descriptions-item label="负责人">{{
              detail.ticket.assignee || '无'
            }}</el-descriptions-item>
            <el-descriptions-item label="创建人">{{
              detail.ticket.createdBy || '无'
            }}</el-descriptions-item>
            <el-descriptions-item label="备注">{{
              detail.ticket.remark || '无'
            }}</el-descriptions-item>
            <el-descriptions-item label="创建时间">{{
              formatDateTime(detail.ticket.createdAt)
            }}</el-descriptions-item>
            <el-descriptions-item label="更新时间">{{
              formatDateTime(detail.ticket.updatedAt)
            }}</el-descriptions-item>
            <el-descriptions-item label="关闭时间">{{
              formatDateTime(detail.ticket.closedAt)
            }}</el-descriptions-item>
          </el-descriptions>
          <div class="event-title">流转记录</div>
          <el-timeline v-if="detail.events?.length">
            <el-timeline-item
              v-for="e in detail.events"
              :key="e.eventId"
              :timestamp="formatDateTime(e.createdAt)"
            >
              {{ eventActionLabel(e.action) }}：{{ eventStatusLabel(e.fromStatus) }} →
              {{ eventStatusLabel(e.toStatus) }}
              <span v-if="e.remark">（{{ e.remark }}）</span>
            </el-timeline-item>
          </el-timeline>
          <el-empty v-else-if="detailHydrated" description="暂无流转记录" :image-size="48" />
        </template>
        <el-empty v-else-if="detailHydrated" description="详情加载失败" :image-size="64" />
      </div>
    </ResizableDrawer>

    <el-dialog
      v-model="assignVisible"
      title="批量指派"
      destroy-on-close
      append-to-body
      :close-on-click-modal="false"
    >
      <el-alert
        type="info"
        :closable="false"
        show-icon
        :title="`已选 ${crud.selectedKeys.length} 张工单（已完成/已取消将自动跳过）`"
        class="assign-alert"
      />
      <el-form label-position="top" style="margin-top: 14px" @submit.prevent="submitAssign">
        <el-form-item label="指派人">
          <!-- 与新建弹窗同源：维修部门成员下拉，allow-create 兜底手动输入 -->
          <el-select
            v-model="assignee"
            filterable
            clearable
            allow-create
            default-first-option
            placeholder="选择维修人员或手动输入"
            style="width: 100%"
          >
            <el-option
              v-for="name in repairMemberOptions"
              :key="name"
              :label="name"
              :value="name"
            />
          </el-select>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="assignVisible = false">取消</el-button>
        <el-button type="primary" :loading="assignSaving" @click="submitAssign">确认指派</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { onActivated, onMounted, reactive, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { CircleCheck, CircleClose, VideoPlay, View } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { useAuthStore } from '@/stores/auth';
import { useNavAccess } from '@/composables/useNavAccess';
import { useDeviceOptions } from '@/composables/useDeviceOptions';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import ResizableDrawer from '@/components/ResizableDrawer.vue';
import { displayBizNo, formatDateTime } from '@aicabinet/shared-uni/format';
import { displayLabel } from '@aicabinet/shared-dict';
import { useDictOptions } from '@/composables/useDictOptions';

interface Ticket {
  ticketId: number;
  deviceId: string;
  deviceName?: string;
  merchantId?: string;
  merchantName?: string;
  title: string;
  faultType?: string;
  status: string;
  assignee?: string;
  priority?: string;
  remark?: string;
  createdBy?: number;
  createdAt?: string;
  updatedAt?: string;
  closedAt?: string;
  /** OPS 平台创建 / MERCHANT 商户申请 */
  source?: string;
  /** 仅完成流转响应有值：UNLOCKED/ALREADY_UNLOCKED/SKIPPED_OTHER_OPEN_TICKETS/SKIPPED_DEVICE_NOT_FOUND/NOT_REQUESTED */
  unlockResult?: string;
  deviceUnlocked?: boolean;
}

interface Detail {
  ticket: Ticket;
  events: Array<{
    eventId: number;
    fromStatus?: string;
    toStatus: string;
    action: string;
    remark?: string;
    createdAt?: string;
  }>;
}

const route = useRoute();
const { canAccessPath, goPath, router } = useNavAccess();
const saving = ref(false);
const keyword = ref('');
const status = ref('');
const deviceId = ref('');
const priority = ref('');
const faultType = ref('');
const source = ref('');
const { deviceOptions, loadDeviceOptions } = useDeviceOptions();

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建
const crud = useCrudTable<Ticket>({
  rowKey: (r) => r.ticketId,
  // 首查需等路由查询参数（deviceId）与设备选项先落位，故 autoLoad:false，onMounted 显式首查
  autoLoad: false,
  fetchPage: (params) => {
    const q = new URLSearchParams({
      page: String(params.page), // 0 起（useCrudTable 已换算）
      size: String(params.size)
    });
    if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
    if (status.value) q.set('status', status.value);
    if ((deviceId.value ?? '').trim()) q.set('deviceId', (deviceId.value ?? '').trim());
    if (priority.value) q.set('priority', priority.value);
    if (faultType.value) q.set('faultType', faultType.value);
    if (source.value) q.set('source', source.value);
    return api.request<{ items: Ticket[]; total: number }>(
      AdminEndpoints.repairTicketsList(q),
      'GET'
    );
  }
  // 服务端分页且后端未提供 sortDir：禁用本地排序（只排当前页是假顺序），按服务端默认顺序展示
});

const sourceOptions = useDictOptions('repair_ticket_source');
/** 设备详情等入口带 deviceId 时覆盖筛选；keep-alive 复用须再同步。
 * 定位键 keyword/ticketId 落关键词框（跳当前工单），不打开全部数据。 */
function applyRouteQuery() {
  let changed = false;
  if ('deviceId' in route.query) {
    const next = typeof route.query.deviceId === 'string' ? route.query.deviceId : '';
    if (next !== deviceId.value) {
      deviceId.value = next;
      changed = true;
    }
  }
  // 工作台下钻预置 source/status（如 source=MERCHANT&status=OPEN）：
  // 只认字典值域，非法值清回全部；筛选框可手动清回全部、重置亦清。
  if ('source' in route.query) {
    const raw = typeof route.query.source === 'string' ? route.query.source : '';
    // 来源值域以字典 repair_ticket_source 为准，不再硬编码白名单（新来源会被误清成全部）
    const known = sourceOptions.value.map((o) => String(o.value));
    const next = !raw || !known.length || known.includes(raw) ? raw : '';
    if (next !== source.value) {
      source.value = next;
      changed = true;
    }
  }
  if ('status' in route.query) {
    const raw = typeof route.query.status === 'string' ? route.query.status : '';
    const next = ['OPEN', 'IN_PROGRESS', 'DONE', 'CANCELLED'].includes(raw) ? raw : '';
    if (next !== status.value) {
      status.value = next;
      changed = true;
    }
  }
  const routeKeyword =
    typeof route.query.keyword === 'string'
      ? route.query.keyword
      : typeof route.query.ticketId === 'string'
        ? route.query.ticketId
        : null;
  if (routeKeyword !== null && routeKeyword !== keyword.value) {
    keyword.value = routeKeyword;
    changed = true;
  }
  return changed;
}
const createVisible = ref(false);
const detailVisible = ref(false);
const detailHydrated = ref(false);
const detail = ref<Detail | null>(null);
const assignVisible = ref(false);
const assignSaving = ref(false);
const assignee = ref('');
const form = reactive({
  deviceId: '',
  title: '',
  faultType: '',
  priority: 'NORMAL',
  assignee: '',
  remark: ''
});

const auth = useAuthStore();
const statusOptions = useDictOptions('repair_ticket_status');
const priorityOptions = useDictOptions('dispute_priority');
const faultOptions = useDictOptions('repair_fault_type');

/** 「维修部门」成员（deptName 精确匹配，2026-12-21 用户拍板）：新建工单负责人的下拉选项。
 *  部门不存在/接口失败时留空，下拉退化为 allow-create 手动输入，不挡创建。 */
const REPAIR_DEPT_NAME = '维修部门';
const repairMemberOptions = ref<string[]>([]);
async function loadRepairMemberOptions() {
  const canListDept =
    auth.hasPerm('ops:dept:list') ||
    auth.hasPerm('ops:approval:config') ||
    auth.hasPerm('ops:rbac:assign');
  if (!canListDept) return;
  try {
    const depts =
      (await api.request<Array<{ deptId: string | number; deptName: string }>>(
        AdminEndpoints.departments,
        'GET'
      )) || [];
    const dept = depts.find((d) => d.deptName === REPAIR_DEPT_NAME);
    // members 端点只放行 ops:dept:list / ops:dept:edit；仅凭审批配置或分配权限进来时不发必然 403 的请求
    if (!dept || (!auth.hasPerm('ops:dept:list') && !auth.hasPerm('ops:dept:edit'))) {
      repairMemberOptions.value = [];
      return;
    }
    const data = await api.request<{ userIds: number[]; userNames: string[] }>(
      AdminEndpoints.departmentMembers(dept.deptId),
      'GET'
    );
    repairMemberOptions.value = (data?.userNames || []).filter((n) => !!String(n || '').trim());
  } catch {
    repairMemberOptions.value = [];
  }
}

function openAssign() {
  if (!crud.hasSelection) return;
  assignee.value = '';
  assignVisible.value = true;
  void loadRepairMemberOptions();
}

const ASSIGNEE_MAX_LENGTH = 32;

async function submitAssign() {
  const name = (assignee.value ?? '').trim();
  if (!name) {
    ElMessage.warning('请填写指派人');
    return;
  }
  if (name.length > ASSIGNEE_MAX_LENGTH) {
    ElMessage.warning(`指派人不能超过 ${ASSIGNEE_MAX_LENGTH} 个字符`);
    return;
  }
  assignSaving.value = true;
  try {
    const count = await api.request<number>(AdminEndpoints.repairTicketsBatchAssign, 'POST', {
      ticketIds: crud.selectedKeys.map(Number),
      assignee: name
    });
    const selected = crud.selectedKeys.length;
    if (count < selected) {
      ElMessage.warning(`已指派 ${count} 张工单，跳过 ${selected - count} 张（已关闭）`);
    } else {
      ElMessage.success(`已指派 ${count} 张工单`);
    }
    assignVisible.value = false;
    await crud.load(); // 壳内 load 自带清空勾选
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '指派失败');
  } finally {
    assignSaving.value = false;
  }
}

const REPAIR_ACTION_LABELS: Record<string, string> = {
  CREATE: '创建',
  ASSIGN: '指派',
  START: '开始处理',
  UPDATE: '更新',
  CLOSE: '关闭',
  CANCEL: '取消',
  REOPEN: '重开',
  COMMENT: '备注',
  // 后端流转事件 action 固定为 TRANSITION（此前缺映射，详情一律显「操作」）
  TRANSITION: '状态流转'
};

function eventActionLabel(a?: string) {
  if (!a) return '操作';
  return REPAIR_ACTION_LABELS[a] || '操作';
}

function eventStatusLabel(s?: string) {
  if (!s) return '无';
  return displayLabel('repair_ticket_status', s, '无');
}

function statusLabel(s?: string) {
  return displayLabel('repair_ticket_status', s, '未知状态');
}
function statusType(s?: string) {
  return (
    (
      { OPEN: 'warning', IN_PROGRESS: '', DONE: 'success', CANCELLED: 'info' } as Record<
        string,
        string
      >
    )[s || ''] || ''
  );
}
function priorityLabel(p?: string) {
  return displayLabel('dispute_priority', p, '未知');
}
function faultLabel(f?: string) {
  return displayLabel('repair_fault_type', f, '未知');
}
function sourceLabel(s?: string) {
  // 缺失不得伪装成 OPS 平台创建
  return s ? displayLabel('repair_ticket_source', s, '未知来源') : '来源未知';
}

// 行操作迁入 CrudTable 统一操作列（TableActions 呈现）；权限过滤走 CrudRowAction.perm
function rowActions(row: Ticket): CrudRowAction[] {
  return [
    { key: 'detail', label: '详情', icon: View, type: 'primary' },
    ...(row.status === 'OPEN'
      ? [
          {
            key: 'start',
            label: '开始处理',
            icon: VideoPlay,
            type: 'warning' as const,
            perm: 'ops:repair:edit'
          }
        ]
      : []),
    ...(row.status === 'IN_PROGRESS'
      ? [
          {
            // 后端状态机允许 IN_PROGRESS→OPEN，此前前端无入口，误点开始处理无法退回
            key: 'back',
            label: '退回待处理',
            icon: CircleClose,
            type: 'warning' as const,
            perm: 'ops:repair:edit'
          },
          {
            key: 'done',
            label: '完成',
            icon: CircleCheck,
            type: 'success' as const,
            perm: 'ops:repair:edit'
          }
        ]
      : []),
    ...(row.status === 'OPEN' || row.status === 'IN_PROGRESS'
      ? [
          {
            key: 'cancel',
            label: '取消',
            icon: CircleClose,
            type: 'danger' as const,
            perm: 'ops:repair:edit'
          }
        ]
      : [])
  ];
}

function onAction({ key, row }: { key: string; row: Ticket }) {
  if (key === 'detail') void openDetail(row);
  else if (key === 'start') void transition(row, 'IN_PROGRESS');
  else if (key === 'back') void transition(row, 'OPEN');
  else if (key === 'done') void transition(row, 'DONE');
  else if (key === 'cancel') void transition(row, 'CANCELLED');
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (keyword.value.trim()) query.keyword = keyword.value.trim();
  if (status.value) query.status = status.value;
  if (source.value) query.source = source.value;
  if (deviceId.value) query.deviceId = deviceId.value;
  void router.replace({ query });
}
function search() {
  syncRouteQuery();
  void crud.search();
}

function reset() {
  keyword.value = '';
  status.value = '';
  deviceId.value = '';
  priority.value = '';
  faultType.value = '';
  source.value = '';
  syncRouteQuery();
  void crud.search();
}

function openCreate() {
  form.deviceId = deviceId.value || '';
  form.title = '';
  form.faultType = '';
  form.priority = 'NORMAL';
  form.assignee = '';
  form.remark = '';
  createVisible.value = true;
  if (!deviceOptions.value.length) void loadDeviceOptions();
  void loadRepairMemberOptions();
}

async function create() {
  if (!form.deviceId || !form.title.trim()) {
    ElMessage.warning('请填写设备与标题');
    return;
  }
  if ((form.assignee || '').trim().length > ASSIGNEE_MAX_LENGTH) {
    ElMessage.warning(`负责人不能超过 ${ASSIGNEE_MAX_LENGTH} 个字符`);
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.repairTickets, 'POST', {
      deviceId: form.deviceId,
      title: form.title.trim(),
      faultType: (form.faultType || '').trim() || undefined,
      priority: form.priority,
      assignee: (form.assignee || '').trim() || undefined,
      remark: (form.remark || '').trim() || undefined
    });
    ElMessage.success('已创建');
    createVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建失败');
  } finally {
    saving.value = false;
  }
}

/** 详情抽屉代际：连点两个工单时，A 的慢响应不得盖住 B（抽屉标题是 B、内容是 A） */
let detailSeq = 0;
async function openDetail(row: Ticket) {
  const seq = ++detailSeq;
  // 切换工单才清空；同单重开保留壳 + hydrated 门控
  if (detail.value?.ticket?.ticketId !== row.ticketId) {
    detail.value = null;
    detailHydrated.value = false;
  }
  detailVisible.value = true;
  try {
    const data = await api.request<Detail>(AdminEndpoints.repairTicket(row.ticketId), 'GET');
    if (seq !== detailSeq) return;
    detail.value = data;
  } catch (e) {
    if (seq !== detailSeq) return;
    ElMessage.error(e instanceof Error ? e.message : '加载详情失败');
    if (!detailHydrated.value) detail.value = null;
  } finally {
    if (seq === detailSeq) detailHydrated.value = true;
  }
}

async function promptRepairDoneUnlock(row: Ticket): Promise<boolean | null> {
  try {
    await ElMessageBox.confirm(
      `工单 ${row.ticketId}（${row.deviceId}）标为完成。\n若柜机因故障/离线自动锁机，可同时解锁恢复售卖。`,
      '完成维修',
      {
        distinguishCancelAndClose: true,
        confirmButtonText: '完成并解锁',
        cancelButtonText: '仅完成',
        type: 'warning'
      }
    );
    return true;
  } catch (error_) {
    if (error_ === 'close') return null;
    return false;
  }
}

async function promptRepairDoneRemark(): Promise<string | undefined | null> {
  const prompt = await ElMessageBox.prompt('可选备注（不超过 512 字）', '完成维修', {
    inputPlaceholder: '备注',
    // 后端 RepairTicketService 备注上限 512 字：前端先拦
    inputValidator: (v: string) => (v || '').trim().length <= 512 || '备注不能超过 512 字',
    confirmButtonText: '确认',
    cancelButtonText: '取消'
  }).catch(() => null);
  if (prompt === null) return null;
  return prompt.value?.trim() || undefined;
}

async function collectDoneTransitionInput(
  row: Ticket
): Promise<{ remark?: string; unlockDevice: boolean } | null> {
  const unlockDevice = await promptRepairDoneUnlock(row);
  if (unlockDevice === null) return null;
  const remark = await promptRepairDoneRemark();
  if (remark === null) return null;
  return { remark, unlockDevice };
}

async function collectOtherTransitionRemark(next: string): Promise<string | undefined | null> {
  // 取消=作废：理由必填（后端同步校验）；其余流转备注可选
  const cancelling = next === 'CANCELLED';
  const { value } = await ElMessageBox.prompt(
    cancelling ? '取消工单后不可恢复，请输入取消理由' : `将工单流转为「${statusLabel(next)}」`,
    cancelling ? '取消工单' : '状态流转',
    {
      inputPlaceholder: cancelling
        ? '取消理由（必填，不超过 512 字）'
        : '可选备注（不超过 512 字）',
      // 后端维修备注上限 512 字：取消必填与长度一并前端先拦
      inputValidator: (v: string) => {
        const text = (v || '').trim();
        if (cancelling && !text) return '取消理由不能为空';
        return text.length <= 512 || '备注不能超过 512 字';
      },
      inputErrorMessage: '取消理由不能为空且不能超过 512 字',
      confirmButtonText: cancelling ? '确认取消' : '确认',
      cancelButtonText: '返回'
    }
  ).catch(() => ({ value: null as string | null }));
  if (value === null) return null;
  return value.trim() || undefined;
}

const transitioningId = ref<number | null>(null);
async function transition(row: Ticket, next: string) {
  if (transitioningId.value != null) return;
  // busy 在确认框前置位，防双击重复 transition POST
  transitioningId.value = row.ticketId;
  try {
    let remark: string | undefined;
    let unlockDevice = false;
    if (next === 'DONE') {
      const input = await collectDoneTransitionInput(row);
      if (input === null) return;
      remark = input.remark;
      unlockDevice = input.unlockDevice;
    } else {
      const otherRemark = await collectOtherTransitionRemark(next);
      if (otherRemark === null) return;
      remark = otherRemark;
    }
    const result = await api.request<Ticket>(
      AdminEndpoints.repairTicketTransition(row.ticketId),
      'POST',
      {
        status: next,
        remark,
        unlockDevice: unlockDevice ? 'true' : 'false'
      }
    );
    // 完成 ≠ 已解锁：后端可能因同设备还有未完工单/设备不存在跳过解锁，
    // 必须按 unlockResult 提示，不得无条件报「已完成并解锁」。
    if (next === 'DONE' && unlockDevice) {
      if (result?.unlockResult === 'UNLOCKED') {
        ElMessage.success('已完成并解锁');
      } else if (result?.unlockResult === 'ALREADY_UNLOCKED') {
        ElMessage.success('已完成，柜机原本未锁机');
      } else if (result?.unlockResult === 'SKIPPED_OTHER_OPEN_TICKETS') {
        ElMessage.warning('工单已完成，但同设备还有未完工单，柜机未解锁');
      } else if (result?.unlockResult === 'SKIPPED_DEVICE_NOT_FOUND') {
        ElMessage.warning('工单已完成，但设备不存在，未能解锁');
      } else {
        ElMessage.warning('工单已完成，解锁结果未知，请到设备详情确认锁机状态');
      }
    } else {
      ElMessage.success(next === 'DONE' ? '已完成（未解锁）' : '已更新');
    }
    await crud.load();
  } catch (e) {
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error(e instanceof Error ? e.message : '流转失败');
    }
  } finally {
    transitioningId.value = null;
  }
}

// crud 已配 autoLoad:false：首查需等路由查询参数（deviceId）与设备选项落位后再显式触发
onMounted(async () => {
  applyRouteQuery();
  await loadDeviceOptions();
  await crud.load();
});

onActivated(() => {
  applyRouteQuery();
  void crud.load();
});

watch(
  () =>
    [
      route.query.deviceId,
      route.query.keyword,
      route.query.ticketId,
      route.query.source,
      route.query.status
    ] as const,
  () => {
    if (applyRouteQuery()) {
      void crud.search();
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
.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-3);
  flex-wrap: wrap;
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
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.event-title {
  margin: var(--space-4) 0 var(--space-2);
  font-weight: 600;
}
.repair-detail-pane {
  min-height: 160px;
}
.assign-alert {
  margin-bottom: var(--space-1);
}
</style>
