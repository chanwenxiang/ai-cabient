<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >审批流配置<HelpTip
                content="用节点图配置多级审批；指派支持部门 / 权限 / 角色 / 指定用户。"
                aria-label="审批流配置说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-if="canEdit" type="primary" @click="openCreate">新增</el-button>
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="审批流名称 / 业务类型 / 节点 / 备注"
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
          row-key="defId"
          :empty-text="
            keyword.trim()
              ? `未找到与「${keyword.trim()}」匹配的审批定义，可清空关键词看全部`
              : '暂无审批定义'
          "
          :actions="canEdit ? rowActions : undefined"
          :action-width="160"
          @action="onAction"
        >
          <el-table-column type="expand">
            <template #default="{ row }">
              <div class="flow-preview">
                <div class="flow-preview__rail">
                  <div class="flow-chip flow-chip--start">提交</div>
                  <template v-for="(n, i) in sortedNodes(row.nodes)" :key="n.nodeId || i">
                    <div class="flow-arrow" aria-hidden="true" />
                    <div class="flow-chip">
                      <span class="flow-chip__seq">{{ i + 1 }}</span>
                      <span class="flow-chip__name">{{ n.nodeName }}</span>
                      <span class="flow-chip__meta">{{ assigneeBrief(n) }}</span>
                    </div>
                  </template>
                  <div class="flow-arrow" aria-hidden="true" />
                  <div class="flow-chip flow-chip--end">通过 / 驳回</div>
                </div>
              </div>
            </template>
          </el-table-column>
          <el-table-column
            label="业务"
            min-width="160"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <div>{{ bizLabel(row.bizType) }}</div>
              <div class="cell-hint">{{ row.bizType }}</div>
            </template>
          </el-table-column>
          <el-table-column
            prop="defName"
            label="名称"
            min-width="140"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column
            :label="displayLabel('enable_status', 'ACTIVE')"
            width="90"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              <el-tag :type="row.enabled ? 'success' : 'info'" size="small">
                {{ row.enabled ? '是' : '否' }}
              </el-tag>
              <div v-if="row.pendingInstanceCount" class="cell-hint">
                在途 {{ row.pendingInstanceCount }} 单
              </div>
            </template>
          </el-table-column>
          <el-table-column
            label="流程预览"
            min-width="280"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="flow-inline">
                {{ ['提交', ...sortedNodes(row.nodes).map((n) => n.nodeName), '结束'].join(' → ') }}
              </span>
            </template>
          </el-table-column>
          <el-table-column
            prop="remark"
            label="备注"
            min-width="160"
            class-name="col-text"
            label-class-name="col-text"
          />
        </CrudTable>
      </div>
    </div>
  </el-card>

  <el-dialog
    v-model="metaDlg"
    :title="creating ? '新增审批流' : '编辑审批流'"
    class="dialog-wide"
    destroy-on-close
  >
    <el-form label-width="auto">
      <div class="form-group-title">基础信息</div>
      <el-row :gutter="16">
        <el-col :span="12">
          <el-form-item label="业务类型" required>
            <el-select
              v-if="creating"
              v-model="metaForm.bizType"
              filterable
              allow-create
              default-first-option
              placeholder="选择或输入业务类型"
              style="width: 100%"
            >
              <el-option
                v-for="opt in bizTypeOptions"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
            <el-input v-else :model-value="bizLabel(metaForm.bizType)" disabled />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item label="名称" required>
            <el-input v-model="metaForm.defName" maxlength="64" placeholder="审批流名称" />
          </el-form-item>
        </el-col>
        <el-col :span="12">
          <el-form-item :label="displayLabel('enable_status', 'ACTIVE')">
            <el-switch v-model="metaForm.enabled" />
          </el-form-item>
        </el-col>
        <el-col :span="24">
          <el-form-item label="禁止提交人自审">
            <el-switch v-model="metaForm.noSelfApproval" />
            <span style="margin-left: 12px; color: var(--el-text-color-secondary); font-size: 12px">
              资金 /
              承诺类审批建议开启：当审批节点没有有效审批人时，直接拒绝提交，绝不把单据派给提交人自己审。
            </span>
          </el-form-item>
        </el-col>
        <el-col :span="24">
          <el-form-item label="备注">
            <el-input
              v-model="metaForm.remark"
              type="textarea"
              :rows="2"
              maxlength="256"
              show-word-limit
            />
          </el-form-item>
        </el-col>
      </el-row>
      <div v-if="hitPreview" class="flow-hit-preview">{{ hitPreview }}</div>
    </el-form>
    <template #footer>
      <el-button v-if="!creating" @click="openFlowFromMeta">编辑流程图</el-button>
      <el-button @click="metaDlg = false">取消</el-button>
      <el-button type="primary" :loading="metaSaving" @click="saveMeta">保存</el-button>
    </template>
  </el-dialog>

  <el-dialog v-model="startDlg" title="发起审批实例" width="480px" destroy-on-close>
    <el-form label-width="auto">
      <el-form-item label="审批流">
        <el-input :model-value="bizLabel(startForm.bizType)" disabled />
      </el-form-item>
      <el-form-item label="业务单号" required>
        <el-input v-model="startForm.bizId" placeholder="业务单据编号（bizId）" maxlength="64" />
      </el-form-item>
      <el-form-item label="标题">
        <el-input v-model="startForm.title" placeholder="留空则自动生成" maxlength="128" />
      </el-form-item>
    </el-form>
    <template #footer>
      <el-button @click="startDlg = false">取消</el-button>
      <el-button type="primary" :loading="startSaving" @click="submitStart">发起</el-button>
    </template>
  </el-dialog>

  <el-dialog
    v-model="dlg"
    :title="`流程图 · ${bizLabel(editForm.bizType)}`"
    top="4vh"
    destroy-on-close
    class="dialog-wide flow-dialog"
  >
    <div class="flow-meta">
      <el-form inline label-width="auto" class="flow-meta__form">
        <el-form-item label="名称">
          <el-input v-model="editForm.defName" maxlength="64" style="width: 200px" />
        </el-form-item>
        <el-form-item :label="displayLabel('enable_status', 'ACTIVE')">
          <el-switch v-model="editForm.enabled" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input
            v-model="editForm.remark"
            maxlength="256"
            style="width: 260px"
            placeholder="可选"
          />
        </el-form-item>
      </el-form>
    </div>

    <div class="flow-canvas">
      <div class="flow-node flow-node--terminal">
        <div class="flow-node__badge">开始</div>
        <div class="flow-node__title">业务提交</div>
        <div class="flow-node__sub">{{ bizLabel(editForm.bizType) }}</div>
      </div>

      <button type="button" class="flow-insert" title="在此处插入节点" @click="insertNode(0)">
        <span class="flow-insert__line" />
        <span class="flow-insert__plus">+</span>
        <span class="flow-insert__line" />
      </button>

      <template v-for="(n, idx) in editForm.nodes" :key="n._key">
        <div class="flow-node" :class="{ 'is-active': activeIdx === idx }" @click="activeIdx = idx">
          <div class="flow-node__head">
            <span class="flow-node__badge">节点 {{ idx + 1 }}</span>
            <div class="flow-node__actions" @click.stop>
              <el-button
                link
                :disabled="idx === 0"
                :icon="ArrowUp"
                title="上移"
                @click="moveNode(idx, -1)"
              />
              <el-button
                link
                :disabled="idx === editForm.nodes.length - 1"
                :icon="ArrowDown"
                title="下移"
                @click="moveNode(idx, 1)"
              />
              <el-button
                link
                type="danger"
                :icon="Delete"
                title="删除"
                :disabled="editForm.nodes.length <= 1"
                @click="removeNode(idx)"
              />
            </div>
          </div>
          <el-input
            v-model="n.nodeName"
            class="flow-node__name"
            maxlength="64"
            placeholder="节点名称"
            @click.stop
          />
          <div class="flow-node__fields" @click.stop>
            <el-select
              v-model="n.assigneeType"
              placeholder="指派类型"
              style="width: 100%"
              @change="onAssigneeTypeChange(n)"
            >
              <el-option
                v-for="opt in assigneeTypeOptions"
                :key="opt.value"
                :label="opt.label"
                :value="opt.value"
              />
            </el-select>
            <el-select
              v-if="n.assigneeType === 'DEPT'"
              v-model="n.assigneeValue"
              placeholder="选择部门"
              filterable
              style="width: 100%"
              @change="previewHit(n)"
            >
              <el-option
                v-for="d in departments"
                :key="d.deptKey"
                :label="d.deptName"
                :value="d.deptKey"
              />
            </el-select>
            <el-input
              v-else
              v-model="n.assigneeValue"
              maxlength="64"
              :placeholder="assigneeValuePlaceholder(n.assigneeType)"
              @change="previewHit(n)"
            />
            <el-select v-model="n.passRule" style="width: 100%">
              <el-option value="ANY" label="通过规则：任一处理人同意" />
              <el-option value="ALL" label="通过规则：全部处理人同意" />
            </el-select>
          </div>
          <div class="flow-node__footer">{{ n._hitText || assigneeBrief(n) }}</div>
        </div>

        <button
          type="button"
          class="flow-insert"
          title="在此处插入节点"
          @click="insertNode(idx + 1)"
        >
          <span class="flow-insert__line" />
          <span class="flow-insert__plus">+</span>
          <span class="flow-insert__line" />
        </button>
      </template>

      <div class="flow-ends">
        <div class="flow-node flow-node--terminal flow-node--ok">
          <div class="flow-node__badge">结束</div>
          <div class="flow-node__title">审批通过</div>
        </div>
        <div class="flow-node flow-node--terminal flow-node--reject">
          <div class="flow-node__badge">结束</div>
          <div class="flow-node__title">审批驳回</div>
        </div>
      </div>
    </div>

    <template #footer>
      <el-button @click="dlg = false">取消</el-button>
      <el-button type="primary" :loading="saving" @click="save">保存流程图</el-button>
    </template>
  </el-dialog>
</template>

<script setup lang="ts">
import { computed, onActivated, reactive, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { ArrowDown, ArrowUp, Delete, EditPen, Share } from '@element-plus/icons-vue';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable, type CrudPageParams } from '@/composables/useCrudTable';
import { useAuthStore } from '@/stores/auth';
import { softFallback } from '@/utils/soft-fallback';
import { dictLabel, dictOptions, displayLabel } from '@aicabinet/shared-dict';
import { yuanText } from '@/utils/display';

interface ApprovalNode {
  nodeId?: number;
  seq: number;
  nodeName: string;
  assigneeType: string;
  assigneeValue: string;
  passRule: string;
  /** 金额分级门槛（分）：只读展示并原样传回，保存不得丢；删节点重建会丢，删除时警告。 */
  minAmountCents?: number | null;
  maxAmountCents?: number | null;
  assigneeHitCount?: number | null;
  assigneeNames?: string[] | null;
  _key?: string;
  _hitText?: string;
  _hitSeq?: number;
}

interface ApprovalDef {
  defId: number;
  bizType: string;
  defName: string;
  enabled: boolean;
  noSelfApproval?: boolean;
  remark?: string;
  nodes: ApprovalNode[];
  pendingInstanceCount?: number;
}

interface DeptRow {
  deptKey: string;
  deptName: string;
}

let keySeq = 0;
function nextKey() {
  keySeq += 1;
  return `n-${Date.now()}-${keySeq}`;
}

const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
const canEdit = computed(() => auth.hasPerm('ops:approval:config'));
const saving = ref(false);
const metaSaving = ref(false);
const creating = ref(false);
const departments = ref<DeptRow[]>([]);
const dlg = ref(false);
const metaDlg = ref(false);
const activeIdx = ref(0);
const editForm = reactive({
  defId: 0,
  bizType: '',
  defName: '',
  enabled: true,
  noSelfApproval: false,
  remark: '',
  nodes: [] as ApprovalNode[]
});
/** 当前编辑行（命中预览与弹窗内进流程图用）。 */
const editingRow = ref<ApprovalDef | null>(null);
const metaForm = reactive({
  defId: 0,
  bizType: '',
  defName: '',
  enabled: true,
  noSelfApproval: false,
  remark: ''
});

const assigneeTypeOptions = computed(() => dictOptions('approval_assignee_type'));
const bizTypeOptions = computed(() => dictOptions('approval_biz_type'));

// 资金/系统业务审批只能由业务页面校验单据/金额后自动发起，后台手动预造实例
// 会绕过业务校验（后端 startManual 同名单 400 拒绝）；此处不给必失败的入口。
// 名单须与后端 ApprovalWorkflowService.SYSTEM_BIZ_TYPES 同步。
const MANUAL_START_FORBIDDEN_BIZ_TYPES = new Set([
  'BALANCE_REFUND',
  'MERCHANT_WITHDRAW',
  'LINE_WITHDRAW',
  'MERCHANT_WALLET_ADJUST',
  'SETTLEMENT_BILL_ADJUSTMENT',
  'MERCHANT_ONBOARD',
  'PURCHASE_ORDER',
  'INVENTORY_ADJUSTMENT',
  'INVENTORY_LOSS_ADJUSTMENT',
  'WAREHOUSE_INBOUND',
  'WAREHOUSE_STOCKTAKE_DIFF',
  'CS_MONEY_ACTION',
  'PULL_OFF',
  'BATCH_ORDER_REFUND',
  'MERCHANT_REPLEN_REQUEST'
]);

function rowActions(row: ApprovalDef): CrudRowAction[] {
  // 批次1单入口：此前「编辑」与「编辑流程图」双入口各存一半字段，流程图保存不带
  // noSelfApproval 易被误读为重置。现只保留一个编辑入口，流程图从编辑弹窗内进入。
  const actions: CrudRowAction[] = [{ key: 'edit', label: '编辑', icon: EditPen, type: 'primary' }];
  if (row.enabled && !MANUAL_START_FORBIDDEN_BIZ_TYPES.has(row.bizType) && !row.noSelfApproval) {
    actions.push({ key: 'start', label: '发起实例', icon: Share, type: 'primary' });
  }
  actions.push({ key: 'delete', label: '删除', icon: Delete, type: 'danger', overflow: true });
  return actions;
}

function onAction({ key, row }: { key: string; row: ApprovalDef }) {
  if (key === 'edit') openMetaEdit(row);
  else if (key === 'flow') openFlowEdit(row);
  else if (key === 'start') openStartDlg(row);
  else if (key === 'delete') void onDelete(row);
}

/* R9 拍板：手动发起审批——后台建好定义即可对本系统任意业务单号发起，无需代码接线。 */
const startDlg = ref(false);
const startSaving = ref(false);
const startForm = reactive({ bizType: '', bizId: '', title: '' });
function openStartDlg(row: ApprovalDef) {
  startForm.bizType = row.bizType;
  startForm.bizId = '';
  startForm.title = '';
  startDlg.value = true;
}
async function submitStart() {
  if (!startForm.bizId.trim()) {
    ElMessage.warning('请填写业务单号');
    return;
  }
  startSaving.value = true;
  try {
    const r = await api.request<Record<string, unknown>>(
      AdminEndpoints.approvalsInstances,
      'POST',
      {
        bizType: startForm.bizType,
        bizId: startForm.bizId.trim(),
        title: startForm.title.trim() || undefined
      }
    );
    ElMessage.success(`已发起（实例 ${r.instanceId ?? ''}），待办已推给第一节点审批人`);
    startDlg.value = false;
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '发起失败');
  } finally {
    startSaving.value = false;
  }
}

function bizLabel(bizType: string) {
  return dictLabel('approval_biz_type', bizType) || bizType;
}

function sortedNodes(nodes?: ApprovalNode[]) {
  return [...(nodes || [])].sort((a, b) => (a.seq || 0) - (b.seq || 0));
}

function deptName(key?: string) {
  if (!key) return '';
  return departments.value.find((d) => d.deptKey === key)?.deptName || key;
}

function assigneeBrief(n: ApprovalNode) {
  const typeLabel = dictLabel('approval_assignee_type', n.assigneeType || '') || n.assigneeType;
  const names = (n.assigneeNames || []).filter(Boolean);
  const who = names.length
    ? `（${names.slice(0, 3).join('、')}${names.length > 3 ? '等' : ''}）`
    : '';
  const hit =
    n.assigneeHitCount == null
      ? ''
      : n.assigneeHitCount > 0
        ? ` · 命中${n.assigneeHitCount}人`
        : ' · 命中0人';
  if (n.assigneeType === 'DEPT') {
    return `${typeLabel} · ${deptName(n.assigneeValue)}${who}${hit}${thresholdText(n)}`;
  }
  return `${typeLabel} · ${n.assigneeValue || '未指定'}${who}${hit}${thresholdText(n)}`;
}

/** 金额门槛文案（分→元展示，口径不变）：如「 · 金额≥¥500.01走本节点」。 */
function thresholdText(n: ApprovalNode) {
  const parts: string[] = [];
  if (n.minAmountCents != null) parts.push(`金额≥${yuanText(n.minAmountCents)}`);
  if (n.maxAmountCents != null) parts.push(`金额≤${yuanText(n.maxAmountCents)}`);
  return parts.length ? ` · ${parts.join('且')}走本节点` : '';
}

function assigneeValuePlaceholder(type: string) {
  switch (type) {
    case 'PERM':
      return '权限标识，如 ops:finance:review';
    case 'ROLE':
      return '角色标识，如 finance';
    case 'USER':
      return '用户编号，如 100000001';
    default:
      return '指派值';
  }
}

/** 切换指派类型清旧值：部门键留作权限码/角色键必然命中 0 人。 */
function onAssigneeTypeChange(n: ApprovalNode) {
  n.assigneeValue = n.assigneeType === 'DEPT' ? departments.value[0]?.deptKey || '' : '';
  n.assigneeHitCount = null;
  n.assigneeNames = null;
  n._hitText = '';
  if (n.assigneeValue) void previewHit(n);
}

/** 指派命中预览：改完即查人数/姓名；命中 0 人保存会被后端拦截，先在这里显形。 */
async function previewHit(n: ApprovalNode) {
  const value = String(n.assigneeValue || '').trim();
  const seq = (n._hitSeq || 0) + 1;
  n._hitSeq = seq;
  if (!value) {
    n.assigneeHitCount = 0;
    n.assigneeNames = [];
    n._hitText = '未指定处理人，命中 0 人';
    return;
  }
  try {
    const r = await api.request<{ hitCount: number; assigneeNames?: string[] }>(
      AdminEndpoints.approvalsPreviewAssignees,
      'POST',
      { assigneeType: n.assigneeType, assigneeValue: value }
    );
    if (seq !== n._hitSeq) return;
    n.assigneeHitCount = r.hitCount;
    n.assigneeNames = r.assigneeNames || [];
    n._hitText =
      r.hitCount > 0
        ? assigneeBrief(n)
        : '命中 0 人：' + value + ' 无有效审批人，保存将被拦截，请改指派或先配置部门/角色/权限';
  } catch {
    if (seq !== n._hitSeq) return;
    n.assigneeHitCount = null;
    n.assigneeNames = null;
    n._hitText = '命中预览失败，保存时后端将复核命中人数';
  }
}

/** 在途单警告：定义无版本冻结，在途实例按新节点推进；停用后新单不走本流。 */
async function confirmInFlight(action: string): Promise<boolean> {
  const pending = editingRow.value?.pendingInstanceCount || 0;
  if (!pending) return true;
  try {
    await ElMessageBox.confirm(
      `本审批流有 ${pending} 单在途。${action}后在途单按新配置继续推进（无版本冻结），` +
        '停用则新提交不再走本流。确认继续？',
      '在途单影响',
      { type: 'warning', confirmButtonText: '确认保存', cancelButtonText: '取消' }
    );
    return true;
  } catch {
    return false;
  }
}

function reseq() {
  editForm.nodes.forEach((n, i) => {
    n.seq = i + 1;
  });
}

// 列表状态机统一交给 CrudTable：分页 / 竞态 / 空态 / 刷新全部内建。
// 本页无服务端分页：fetchPage 拉全量定义（连同部门选项，沿用原 Promise.all）→ 前端切片成一页。
async function fetchPage(params: CrudPageParams) {
  const [defs, depts] = await Promise.all([
    api.request<ApprovalDef[]>(AdminEndpoints.approvalsDefinitions, 'GET'),
    softFallback(
      api.request<DeptRow[]>(AdminEndpoints.departments, 'GET'),
      [] as DeptRow[],
      '部门选项'
    )
  ]);
  departments.value = depts || [];
  const kw = keyword.value.trim().toLowerCase();
  const list = (defs || []).filter((row) => {
    if (!kw) return true;
    const hay = [
      row.defId,
      row.defName,
      row.bizType,
      bizLabel(row.bizType),
      row.remark,
      ...(row.nodes || []).flatMap((n) => [n.nodeName, n.assigneeValue])
    ];
    return hay.some((x) =>
      String(x || '')
        .toLowerCase()
        .includes(kw)
    );
  });
  const start = params.page * params.size;
  return { items: list.slice(start, start + params.size), total: list.length };
}

const crud = useCrudTable<ApprovalDef>({
  rowKey: (r) => r.defId,
  fetchPage,
  // 审批定义通常个位数条，默认一页展示完，最接近原「整表一次渲染」
  pageSize: 50
});

function search() {
  void router.replace({
    query: keyword.value.trim() ? { keyword: keyword.value.trim() } : {}
  });
  void crud.search();
}

function reset() {
  keyword.value = '';
  search();
}

watch(
  () => route.query.keyword,
  () => {
    const next = typeof route.query.keyword === 'string' ? route.query.keyword : '';
    if (next === keyword.value) return;
    keyword.value = next;
    void crud.search();
  }
);

function openCreate() {
  creating.value = true;
  editingRow.value = null;
  metaForm.defId = 0;
  metaForm.bizType = '';
  metaForm.defName = '';
  metaForm.enabled = true;
  metaForm.noSelfApproval = false;
  metaForm.remark = '';
  metaDlg.value = true;
}

function openMetaEdit(row: ApprovalDef) {
  creating.value = false;
  editingRow.value = row;
  metaForm.defId = row.defId;
  metaForm.bizType = row.bizType;
  metaForm.defName = row.defName;
  metaForm.enabled = row.enabled;
  metaForm.noSelfApproval = !!row.noSelfApproval;
  metaForm.remark = row.remark || '';
  metaDlg.value = true;
}

function openFlowFromMeta() {
  if (!editingRow.value) return;
  if (!metaForm.defName.trim()) {
    ElMessage.warning('请填写名称');
    return;
  }
  metaDlg.value = false;
  // M-11：把元数据弹窗里未保存的修改并入流程图表单——旧写法用打开弹窗时的
  // editingRow 旧快照初始化，改过的名称/启用/禁自审/备注被静默丢弃，
  // 保存流程图时还会把旧 noSelfApproval 写回后端。节点仍取 editingRow 的。
  openFlowEdit({
    ...editingRow.value,
    defName: metaForm.defName,
    enabled: metaForm.enabled,
    noSelfApproval: metaForm.noSelfApproval,
    remark: metaForm.remark
  });
}

/** 命中预览：保存前摊开这条定义实际命中的业务与禁自审口径，防改错流/误关禁自审。 */
const hitPreview = computed(() => {
  const biz = metaForm.bizType ? bizLabel(metaForm.bizType) : '未选业务类型';
  const nodes = sortedNodes(editingRow.value?.nodes)
    .map((n) => `${n.seq}.${n.nodeName}（${assigneeBrief(n)}）`)
    .join(' → ');
  return (
    `命中：${biz}的审批单走本流；${metaForm.enabled ? '已启用' : '已停用（新单不走本流）'}；` +
    `禁止提交人自审${metaForm.noSelfApproval ? '开（无有效审批人时拒绝提交）' : '关'}；` +
    (editingRow.value?.pendingInstanceCount
      ? `在途 ${editingRow.value.pendingInstanceCount} 单，改配置后按新配置推进；`
      : '') +
    `节点：${nodes || '保存后在流程图里配置'}`
  );
});

function openFlowEdit(row: ApprovalDef) {
  if (!editingRow.value || editingRow.value.defId !== row.defId) editingRow.value = row;
  editForm.defId = row.defId;
  editForm.bizType = row.bizType;
  editForm.defName = row.defName;
  editForm.enabled = row.enabled;
  editForm.noSelfApproval = !!row.noSelfApproval;
  editForm.remark = row.remark || '';
  editForm.nodes = sortedNodes(row.nodes).map((n) => ({ ...n, _key: nextKey() }));
  if (!editForm.nodes.length) insertNode(0);
  activeIdx.value = 0;
  dlg.value = true;
}

async function saveMeta() {
  if (!metaForm.defName.trim()) {
    ElMessage.warning('请填写名称');
    return;
  }
  if (creating.value && !/^[A-Za-z0-9_]{1,32}$/.test(metaForm.bizType.trim())) {
    ElMessage.warning('业务类型须为 1-32 位字母/数字/下划线');
    return;
  }
  // eslint-disable-next-line local/no-hardcoded-status-label -- button verb, not status label
  if (!creating.value && !(await confirmInFlight(metaForm.enabled ? '保存' : '停用'))) return;
  metaSaving.value = true;
  try {
    if (creating.value) {
      await api.request(AdminEndpoints.approvalsDefinitions, 'POST', {
        bizType: metaForm.bizType.trim().toUpperCase(),
        defName: metaForm.defName.trim(),
        enabled: metaForm.enabled,
        noSelfApproval: metaForm.noSelfApproval,
        remark: metaForm.remark.trim() || null
      });
      ElMessage.success('已新增，可继续编辑流程图');
    } else {
      await api.request(AdminEndpoints.approvalsDefinition(metaForm.defId), 'PUT', {
        defName: metaForm.defName.trim(),
        enabled: metaForm.enabled,
        noSelfApproval: metaForm.noSelfApproval,
        remark: metaForm.remark.trim()
      });
      ElMessage.success('已保存');
    }
    metaDlg.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    metaSaving.value = false;
  }
}

async function onDelete(row: ApprovalDef) {
  try {
    await ElMessageBox.confirm(
      `确认删除审批流「${row.defName}」？已有审批实例（含历史）时无法删除，只能停用；` +
        (row.pendingInstanceCount ? `当前在途 ${row.pendingInstanceCount} 单。` : ''),
      '删除',
      { type: 'warning' }
    );
  } catch {
    return;
  }
  try {
    await api.request(AdminEndpoints.approvalsDefinition(row.defId), 'DELETE');
    ElMessage.success('已删除');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '删除失败');
  }
}

function blankNode(seq: number): ApprovalNode {
  // 无部门时不臆造 'HQ'（可能不存在/无人，保存才被拦）；默认权限指派与后端新建默认一致。
  const dept = departments.value[0]?.deptKey;
  return {
    seq,
    nodeName: `节点${seq}`,
    assigneeType: dept ? 'DEPT' : 'PERM',
    assigneeValue: dept || 'ops:approval:list',
    passRule: 'ANY',
    _key: nextKey()
  };
}

function insertNode(at: number) {
  editForm.nodes.splice(at, 0, blankNode(at + 1));
  reseq();
  activeIdx.value = at;
}

async function confirmRemoveThresholdNode(node: ApprovalNode): Promise<boolean> {
  try {
    await ElMessageBox.confirm(
      '节点「' +
        node.nodeName +
        '」带金额门槛' +
        thresholdText(node) +
        '，删除后新建节点不带门槛，金额分级将改变。确认删除？',
      '删除带门槛节点',
      { type: 'warning', confirmButtonText: '确认删除', cancelButtonText: '取消' }
    );
    return true;
  } catch {
    return false;
  }
}

async function removeNode(idx: number) {
  if (editForm.nodes.length <= 1) {
    ElMessage.warning('至少保留一个审批节点');
    return;
  }
  const node = editForm.nodes[idx];
  if (node.minAmountCents != null || node.maxAmountCents != null) {
    const ok = await confirmRemoveThresholdNode(node);
    if (!ok) return;
  }
  editForm.nodes.splice(idx, 1);
  reseq();
  activeIdx.value = Math.min(idx, editForm.nodes.length - 1);
}

function moveNode(idx: number, delta: number) {
  const to = idx + delta;
  if (to < 0 || to >= editForm.nodes.length) return;
  const list = editForm.nodes;
  const tmp = list[idx];
  list[idx] = list[to];
  list[to] = tmp;
  reseq();
  activeIdx.value = to;
}

async function save() {
  if (!editForm.defName.trim()) {
    ElMessage.warning('请填写名称');
    return;
  }
  if (!editForm.nodes.length) {
    ElMessage.warning('至少保留一个审批节点');
    return;
  }
  for (const n of editForm.nodes) {
    if (!n.nodeName?.trim() || !n.assigneeType || !String(n.assigneeValue || '').trim()) {
      ElMessage.warning('请完整填写每个节点的名称与处理人');
      return;
    }
  }
  if (
    editForm.nodes.some(function (n) {
      return n.assigneeHitCount === 0;
    })
  ) {
    ElMessage.warning('有节点命中 0 人，请改指派后再保存');
    return;
  }
  if (!(await confirmInFlight('保存流程图'))) return;
  saving.value = true;
  try {
    reseq();
    await api.request(AdminEndpoints.approvalsDefinition(editForm.defId), 'PUT', {
      defName: editForm.defName,
      enabled: editForm.enabled,
      // 防重置：流程图保存显式带回当前禁自审口径，不靠后端 null 保留兜底
      noSelfApproval: editForm.noSelfApproval,
      remark: editForm.remark,
      nodes: editForm.nodes.map((n) => ({
        nodeId: n.nodeId ?? null,
        seq: n.seq,
        nodeName: n.nodeName.trim(),
        assigneeType: n.assigneeType,
        assigneeValue: String(n.assigneeValue).trim(),
        passRule: n.passRule || 'ANY',
        minAmountCents: n.minAmountCents ?? null,
        maxAmountCents: n.maxAmountCents ?? null
      }))
    });
    ElMessage.success('流程图已保存');
    dlg.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '保存失败');
  } finally {
    saving.value = false;
  }
}

// 首次 activated 紧随挂载（crud 自动首查已带上部门选项），跳过防双请求
let activatedOnce = false;
onActivated(() => {
  if (!activatedOnce) {
    activatedOnce = true;
    return;
  }
  // keep-alive 缓存页恢复时重查：部门选项在 fetchPage 内一并拉取，部门管理页增删后切回本页不缺
  void crud.load();
});
</script>

<style scoped>
/* 命中预览提示（替代常驻 el-alert；2026-12-26 横幅棘轮只降不升） */
.flow-hit-preview {
  margin: 0 0 var(--space-3);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--el-color-info-light-5);
  border-radius: var(--el-border-radius-base);
  background: var(--el-color-info-light-9);
  color: var(--el-color-info-dark-2);
  font-size: 12px;
  line-height: 1.6;
}
.cell-hint {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
.flow-inline {
  font-size: var(--admin-font-size-table);
  color: var(--el-text-color-regular);
}
.flow-preview {
  padding: var(--space-3) var(--space-4) var(--space-4);
  overflow-x: auto;
}
.flow-preview__rail {
  display: flex;
  align-items: center;
  gap: 0;
  min-width: max-content;
}
.flow-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: var(--space-2) var(--space-3);
  border-radius: 10px;
  border: 1px solid var(--el-border-color);
  background: var(--el-bg-color);
  font-size: var(--admin-font-size-table);
  white-space: nowrap;
}
.flow-chip--start,
.flow-chip--end {
  background: var(--el-fill-color-light);
  color: var(--el-text-color-secondary);
}
.flow-chip__seq {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  border-radius: 50%;
  background: var(--el-color-primary);
  color: #fff;
  font-size: var(--admin-font-size-sm);
}
.flow-chip__meta {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
.flow-arrow {
  width: 28px;
  height: 2px;
  margin: 0 var(--space-1);
  background: var(--el-border-color-darker);
  position: relative;
  flex-shrink: 0;
}
.flow-arrow::after {
  content: '';
  position: absolute;
  right: -1px;
  top: -3px;
  border: 4px solid transparent;
  border-left-color: var(--el-border-color-darker);
}

.flow-meta {
  margin-bottom: var(--space-2);
  padding-bottom: var(--space-2);
  border-bottom: 1px solid var(--el-border-color-lighter);
}
.flow-meta__form {
  margin-bottom: 0;
}
.flow-canvas {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 0;
  max-height: min(68vh, 720px);
  overflow-y: auto;
  padding: var(--space-2) var(--space-1) var(--space-4);
  background: radial-gradient(circle at 1px 1px, var(--el-border-color-lighter) 1px, transparent 0)
    0 0 / 16px 16px;
  border-radius: 8px;
}
.flow-node {
  width: min(420px, 100%);
  padding: var(--space-3) 14px;
  border-radius: 12px;
  border: 1px solid var(--el-border-color);
  background: var(--el-bg-color);
  box-shadow: 0 1px 2px rgba(0, 0, 0, 0.04);
  cursor: pointer;
  transition:
    border-color 0.15s ease,
    box-shadow 0.15s ease;
}
.flow-node.is-active {
  border-color: var(--el-color-primary);
  box-shadow: 0 0 0 2px var(--el-color-primary-light-7);
}
.flow-node--terminal {
  cursor: default;
  text-align: center;
  background: var(--el-fill-color-blank);
}
.flow-node--ok {
  border-color: var(--el-color-success-light-5);
}
.flow-node--reject {
  border-color: var(--el-color-danger-light-5);
}
.flow-node__head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--space-2);
}
.flow-node__badge {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.flow-node__actions {
  display: inline-flex;
  gap: 0;
}
.flow-node__title {
  font-weight: 600;
  font-size: var(--admin-font-size-title);
}
.flow-node__sub {
  margin-top: var(--space-1);
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.flow-node__name {
  margin-bottom: var(--space-2);
}
.flow-node__fields {
  display: flex;
  flex-direction: column;
  gap: var(--space-2);
}
.flow-node__footer {
  margin-top: 10px;
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.flow-insert {
  display: flex;
  flex-direction: column;
  align-items: center;
  width: 40px;
  padding: var(--space-1) 0;
  border: 0;
  background: transparent;
  cursor: pointer;
  color: var(--el-color-primary);
}
.flow-insert__line {
  width: 2px;
  height: 14px;
  background: var(--el-border-color-darker);
}
.flow-insert__plus {
  width: 22px;
  height: 22px;
  border-radius: 50%;
  border: 1px dashed var(--el-color-primary);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  font-size: var(--font-size-lg, 16px);
  line-height: 1;
  background: var(--el-bg-color);
}
.flow-insert:hover .flow-insert__plus {
  background: var(--el-color-primary-light-9);
}
.flow-ends {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: var(--space-3);
  width: min(420px, 100%);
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
