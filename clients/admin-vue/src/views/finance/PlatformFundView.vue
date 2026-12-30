<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >平台资金池<HelpTip
                content="商户提现打款前会校验对应渠道账户备付余额；未登记或已停用的渠道账户将拦截该渠道提现打款（fail-closed），须先新建账户并登记真实期初余额。充值=公司向渠道账户入金（备付增加）；归集=渠道账户资金转回公司对公账户（备付减少，填正数）；调整为差错更正（可正可负）。渠道账户备付台账。备付余额为台账值（人工登记/打款流出/微信账单对账推进），非渠道实时余额，以渠道实盘为准；「更新/核对时间」= 余额上次变动或对账核对时间。"
                aria-label="平台资金池口径"
            /></span>
            <span class="hint">备付余额为台账值，以渠道实盘为准</span>
            <!-- 把「余额为什么一直不动」摆在页面上：读 scheduled_task 的 reconciliation 行 -->
            <span
              v-if="reconHint"
              class="hint recon-hint"
              :class="{ 'recon-hint--warn': reconWarn }"
            >
              {{ reconHint }}
            </span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-hasPermi="['ops:fund:manage']" type="primary" @click="openCreate"
            >新建账户</el-button
          >
        </div>
      </div>
    </template>

    <InlineNotice
      v-if="missingChannels.length"
      type="warning"
      show-icon
      :closable="false"
      style="margin-bottom: 12px"
      :title="missingChannelsTitle"
      description="未登记渠道请点右上新建账户，按渠道实盘登记账户名称与真实期初余额；已停用渠道请在列表启用账户。登记/启用前该渠道提现打款会被拦截，不要填估算余额。"
    />

    <CrudTable
      :table="accountCrud"
      pref-key="accounts"
      row-key="accountId"
      selectable
      :csv="accountCsvOptions"
      :actions="accountActions"
      :action-width="120"
      :empty-text="
        accountKeyword.trim()
          ? '无匹配账户，请调整关键词'
          : '暂无账户——未登记渠道的提现打款将被备付门禁拦截，请先新建账户登记真实期初余额'
      "
      @action="onAccountAction"
    >
      <template #toolbar>
        <el-input
          v-model="accountKeyword"
          clearable
          placeholder="账户ID / 渠道 / 账户名称 / 状态"
          style="width: 260px"
          @keyup.enter="searchAccounts"
          @clear="searchAccounts"
        />
        <el-button type="primary" @click="searchAccounts">查询</el-button>
        <el-button @click="resetAccounts">重置</el-button>
        <span class="hint">关键词对全量账户前端筛选（可搜微信/支付宝/银行）</span>
      </template>
      <el-table-column
        prop="accountId"
        label="ID"
        width="70"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      />
      <el-table-column prop="channel" label="渠道" width="140">
        <template #default="{ row }">
          <el-tag size="small">{{ channelLabel(row.channel) }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column prop="accountName" label="账户名称" min-width="160" />
      <el-table-column
        label="备付余额"
        width="140"
        align="right"
        class-name="col-money"
        label-class-name="col-money"
      >
        <template #default="{ row }">{{ yuan(row.balanceCents) }}</template>
      </el-table-column>
      <el-table-column
        label="状态"
        width="90"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">
          <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" size="small">
            {{
              row.status === 'ACTIVE' ? '启用' : displayLabel('enable_status', row.status, '未知')
            }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column
        label="更新/核对时间"
        width="230"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">
          {{ formatTime(row.updatedAt) }}
          <el-tag
            v-if="(freshnessByAccountId.get(row.accountId)?.level ?? 'fresh') !== 'fresh'"
            size="small"
            :type="freshnessByAccountId.get(row.accountId)?.tagType"
          >
            {{ freshnessByAccountId.get(row.accountId)?.label }}
          </el-tag>
        </template>
      </el-table-column>
    </CrudTable>

    <!-- 新建账户 -->
    <el-dialog v-model="createVisible" title="新建资金池账户" width="440px">
      <el-form label-width="90px">
        <el-form-item label="渠道" required>
          <el-select v-model="createForm.channel" placeholder="请选择渠道" style="width: 100%">
            <el-option label="微信" value="微信" />
            <el-option label="支付宝" value="支付宝" />
            <el-option label="银行" value="银行" />
          </el-select>
        </el-form-item>
        <el-form-item label="账户名称" required>
          <el-input
            v-model="createForm.accountName"
            placeholder="如 微信运营账户"
            maxlength="128"
          />
        </el-form-item>
        <el-form-item label="期初余额">
          <el-input-number v-model="createForm.initialYuan" :min="0" :precision="2" :step="100" />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="createForm.remark" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="createVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitCreate">创建</el-button>
      </template>
    </el-dialog>

    <!-- 充值 / 归集 / 调整 -->
    <el-dialog v-model="amountVisible" :title="amountTitle" width="440px">
      <el-form label-width="90px">
        <el-form-item :label="amountKind === 'adjust' ? '调整金额' : '金额'" required>
          <el-input-number
            v-model="amountForm.yuan"
            :min="amountKind === 'adjust' ? adjustMinYuan : 0.01"
            :precision="2"
            :step="100"
            style="width: 200px"
          />
          <span v-if="amountKind === 'adjust'" class="form-hint"
            >调整支持负数（差错更正），下限为当前备付余额
            {{ yuan(amountTarget?.balanceCents) }}（不允许调成负数）</span
          >
          <span v-else-if="amountKind === 'sweep'" class="form-hint"
            >归集为出账：渠道账户 → 公司对公账户，备付余额减少；填正数，不超过当前备付
            {{ yuan(amountTarget?.balanceCents) }}</span
          >
          <span v-else class="form-hint"
            >充值为入金：公司 → 渠道账户，备付余额增加（当前备付
            {{ yuan(amountTarget?.balanceCents) }}）</span
          >
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="amountForm.remark" placeholder="资金来源 / 依据" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="amountVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitAmount">确认</el-button>
      </template>
    </el-dialog>

    <!-- 流水 -->
    <el-dialog v-model="flowsVisible" :title="`流水 — ${flowsAccountLabel}`" width="860px">
      <CrudTable
        :table="flowsCrud"
        pref-key="flows"
        row-key="flowId"
        :show-refresh="false"
        max-height="480"
        empty-text="暂无流水"
      >
        <el-table-column
          prop="flowId"
          label="ID"
          width="70"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        />
        <el-table-column
          label="类型"
          width="90"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">
            <el-tag :type="flowTagType(row.flowType)" size="small">{{
              flowLabel(row.flowType)
            }}</el-tag>
          </template>
        </el-table-column>
        <el-table-column
          label="金额"
          width="130"
          align="right"
          class-name="col-money"
          label-class-name="col-money"
        >
          <template #default="{ row }">
            <span
              :class="
                row.amountCents == null ? '' : row.amountCents >= 0 ? 'money-in' : 'money-out'
              "
            >
              {{ row.amountCents != null && row.amountCents >= 0 ? '+' : ''
              }}{{ yuan(row.amountCents) }}
            </span>
          </template>
        </el-table-column>
        <el-table-column
          label="变动后余额"
          width="130"
          align="right"
          class-name="col-money"
          label-class-name="col-money"
        >
          <template #default="{ row }">{{ yuan(row.balanceAfterCents) }}</template>
        </el-table-column>
        <el-table-column
          prop="refType"
          label="关联"
          width="110"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">{{ row.refType || '—' }}</template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" min-width="140">
          <template #default="{ row }">{{ row.remark || '—' }}</template>
        </el-table-column>
        <el-table-column
          label="时间"
          width="170"
          align="center"
          class-name="col-status"
          label-class-name="col-status"
        >
          <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
        </el-table-column>
      </CrudTable>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { yuanText as yuan, centsToYuanNumber, centsToYuanCsv, yuanToCents } from '@/utils/display';
import { displayLabel } from '@aicabinet/shared-dict';
import { computed, onMounted, reactive, ref } from 'vue';
import {
  CircleCheck,
  CircleClose,
  Download,
  EditPen,
  Plus,
  Tickets
} from '@element-plus/icons-vue';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { fundAccountToggleAction } from '@/utils/void-entries';
import { fundBalanceFreshness } from '@/utils/platform-fund-freshness';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudRowAction, type CrudCsvOptions } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import InlineNotice from '@/components/InlineNotice.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';

interface FundAccount {
  accountId: number;
  channel: string;
  accountName?: string;
  balanceCents: number;
  status: string;
  updatedAt?: string;
}

interface FundFlow {
  flowId: number;
  flowType: string;
  amountCents: number;
  balanceAfterCents: number;
  refType?: string;
  refId?: string;
  remark?: string;
  createdAt?: string;
}

const submitting = ref(false);

function formatTime(v?: string) {
  // Instant(UTC) → 北京时间；此前截断把 UTC 当本地展示，慢 8 小时（2026-10-14 巡检）
  if (!v) return '无';
  return formatDateTimeMinute(v);
}

// ── 最近对账（余额长期不动时，页面上要能看出对账到底跑没跑、为什么没调平） ─────
interface ReconTask {
  taskKey: string;
  lastRunAt?: string | null;
  lastResult?: string | null;
  lastMessage?: string | null;
}

const RESULT_LABELS: Record<string, string> = { SUCCESS: '成功', FAILED: '失败', SKIPPED: '跳过' };

const reconTask = ref<ReconTask | null>(null);
// 任务 SUCCESS 不等于备付余额已刷新：资金账单段可能是「跳过」（账单未就绪/未登记账户），
// 明细在 lastMessage 里。此前 SUCCESS 时把明细藏掉，页面只剩「对账成功」+ 一个多月前的
// 余额更新时间，运营无从判断余额是否可信。明细必须常显，跳过类结果按警告着色。
const reconSkipped = computed(() =>
  /跳过|未登记|未就绪|未启用/.test(reconTask.value?.lastMessage || '')
);
const reconWarn = computed(
  () =>
    (!!reconTask.value?.lastResult && reconTask.value.lastResult !== 'SUCCESS') ||
    reconSkipped.value
);
const reconHint = computed(() => {
  const t = reconTask.value;
  if (!t) return '';
  const when = t.lastRunAt ? formatTime(t.lastRunAt) : '未执行';
  const result = RESULT_LABELS[t.lastResult || ''] || t.lastResult || '未知';
  const detail = t.lastMessage ? `：${t.lastMessage.slice(0, 160)}` : '';
  const suffix = reconSkipped.value ? '（本次未核对备付余额，看下表更新/核对时间）' : '';
  return `最近对账 ${when} ${result}${detail}${suffix}`;
});

async function loadReconStatus() {
  try {
    const list = await api.request<ReconTask[]>(AdminEndpoints.scheduledTasks, 'GET');
    reconTask.value = Array.isArray(list)
      ? (list.find((t) => t.taskKey === 'reconciliation') ?? null)
      : null;
  } catch {
    // 这行只是辅助信息：无 ops:task:list 权限或接口异常时静默，不让资金页跟着报错
    reconTask.value = null;
  }
}

onMounted(() => {
  void loadReconStatus();
});

// ── 账户列表（CrudTable 化：分页壳 / 空态 / 刷新 / 操作列统一收口） ────────
const accountKeyword = ref('');
// 全量账户（未过滤）：未登记渠道判定不能用 displayItems，关键词筛选会误报缺失；null=尚未加载不提示
const allAccounts = ref<FundAccount[] | null>(null);
function channelLabel(channel?: string): string {
  const labels: Record<string, string> = { WECHAT: '微信', ALIPAY: '支付宝', BANK: '银行' };
  return channel ? labels[channel] || `未知渠道（${channel}）` : '未知渠道';
}
const missingChannels = computed(() => {
  if (!allAccounts.value) return [];
  // 后端 gatePayout 对未登记与已停用（INACTIVE）同样 fail-closed 拦截：
  // 只有 ACTIVE 账户算「已就绪」，停用账户不能让横幅消失假装可打款。
  const present = new Set(
    allAccounts.value.filter((r) => r.status === 'ACTIVE').map((r) => channelLabel(r.channel))
  );
  return ['微信', '支付宝', '银行'].filter((ch) => !present.has(ch));
});
const missingChannelsTitle = computed(
  () =>
    '未登记或已停用渠道：' +
    missingChannels.value.join('、') +
    '——该渠道提现打款将被备付门禁拦截（fail-closed）'
);
let accountSeq = 0;
const accountCrud = useCrudTable<FundAccount>({
  rowKey: (r) => r.accountId,
  fetchPage: async () => {
    const seq = ++accountSeq;
    const data = await api.request<FundAccount[]>(AdminEndpoints.platformFundAccounts, 'GET');
    // 全量接口（无分页参数）；关键词对全量集过滤后再分页，total 与命中集一致
    const rows = Array.isArray(data) ? data : [];
    // 旁路全量集带竞态守卫：旧响应不得盖新口径的未登记判定
    if (seq === accountSeq) allAccounts.value = rows;
    const kw = accountKeyword.value.trim().toLowerCase();
    if (!kw) return rows;
    return rows.filter((r) =>
      [
        String(r.accountId),
        r.channel,
        channelLabel(r.channel),
        r.accountName || '',
        r.status,
        r.status === 'ACTIVE' ? '启用' : '停用'
      ].some((v) => v.toLowerCase().includes(kw))
    );
  },
  errorMessage: '账户加载失败'
});
function searchAccounts(): void {
  void accountCrud.load({ resetPage: true });
}
function resetAccounts(): void {
  accountKeyword.value = '';
  searchAccounts();
}

// 新鲜度按行预计算：模板此前每行调 3 次 fundBalanceFreshness（v-if/type/label 各一次，
// 每次都重新 Date.parse），且非 warn 一律 danger 把 unknown 也标红。
// 现在每行只算一次，颜色走 util 的 tagType（unknown=info 中性）。
const freshnessByAccountId = computed(
  () =>
    new Map(accountCrud.displayItems.map((r) => [r.accountId, fundBalanceFreshness(r.updatedAt)]))
);

// 平台资金池账户导出：列序对齐界面；状态与模板同一判定（ACTIVE=启用，其余走字典）。
const accountCsvOptions: CrudCsvOptions = {
  filePrefix: '平台资金池账户',
  exportPerm: 'ops:fund:export',
  headers: ['ID', '渠道', '账户名称', '备付余额（元）', '状态', '更新/核对时间'],
  toRows: (rows) =>
    rows.map((r) => [
      r.accountId,
      channelLabel(r.channel),
      r.accountName || '',
      centsToYuanCsv(r.balanceCents),
      r.status === 'ACTIVE' ? '启用' : displayLabel('enable_status', r.status, '未知'),
      formatTime(r.updatedAt)
    ])
};

function accountActions(row: FundAccount): CrudRowAction[] {
  const active = fundAccountToggleAction(row.status) === 'disable';
  const inactive = fundAccountToggleAction(row.status) === 'enable';
  if (!active && !inactive) return [{ key: 'flows', label: '流水', icon: Tickets, type: 'info' }];
  return [
    ...(active
      ? [
          {
            key: 'recharge',
            label: '充值',
            icon: Plus,
            type: 'primary' as const,
            perm: 'ops:fund:manage'
          },
          {
            key: 'sweep',
            label: '归集',
            icon: Download,
            type: 'primary' as const,
            perm: 'ops:fund:manage'
          },
          {
            key: 'adjust',
            label: '调整',
            icon: EditPen,
            type: 'warning' as const,
            perm: 'ops:fund:manage'
          },
          {
            key: 'disable',
            label: '停用',
            icon: CircleClose,
            type: 'danger' as const,
            perm: 'ops:fund:manage'
          }
        ]
      : [
          {
            key: 'enable',
            label: '启用',
            icon: CircleCheck,
            type: 'success' as const,
            perm: 'ops:fund:manage'
          }
        ]),
    { key: 'flows', label: '流水', icon: Tickets, type: 'info' }
  ];
}

function onAccountAction({ key, row }: { key: string; row: FundAccount }) {
  if (key === 'flows') void openFlows(row);
  else if (key === 'disable') void disableAccount(row);
  else if (key === 'enable') void enableAccount(row);
  else openAmount(row, key as AmountKind);
}

async function disableAccount(row: FundAccount) {
  try {
    const { value } = await ElMessageBox.prompt(
      `停用「${row.channel} 账户（${row.accountName || row.accountId}）」后，该渠道提现将被备付门禁拦截，充值/归集/调账也须先启用。当前备付余额 ${yuan(row.balanceCents)} 元（非零后端会拒绝）。请输入停用理由`,
      '停用平台资金账户',
      {
        inputValidator: (v: string) => v.trim().length > 0 || '停用理由不能为空',
        inputErrorMessage: '停用理由不能为空',
        confirmButtonText: '确认停用',
        cancelButtonText: '取消'
      }
    );
    await api.request(AdminEndpoints.platformFundDisable(row.accountId), 'POST', {
      reason: value.trim()
    });
    ElMessage.success('账户已停用');
    await accountCrud.load();
  } catch (e) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '停用失败'));
  }
}

async function enableAccount(row: FundAccount) {
  try {
    await ElMessageBox.confirm(
      `启用「${row.channel} 账户（${row.accountName || row.accountId}）」后，该渠道提现备付门禁与充值/归集/调账恢复。`,
      '启用平台资金账户',
      { confirmButtonText: '确认启用', cancelButtonText: '取消' }
    );
    await api.request(AdminEndpoints.platformFundEnable(row.accountId), 'POST');
    ElMessage.success('账户已启用');
    await accountCrud.load();
  } catch (e) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '启用失败'));
  }
}

// ── 新建账户 ──────────────────────────────────────────────────────────
const createVisible = ref(false);
const createForm = reactive({ channel: '', accountName: '', initialYuan: 0, remark: '' });

function openCreate() {
  createForm.channel = '';
  createForm.accountName = '';
  createForm.initialYuan = 0;
  createForm.remark = '';
  createVisible.value = true;
}

async function submitCreate() {
  if (!createForm.channel.trim()) {
    ElMessage.warning('请填写渠道');
    return;
  }
  if (!createForm.accountName.trim()) {
    ElMessage.warning('请填写账户名称');
    return;
  }
  submitting.value = true;
  try {
    await api.request(AdminEndpoints.platformFundAccounts, 'POST', {
      channel: createForm.channel.trim(),
      accountName: createForm.accountName.trim() || null,
      initialBalanceCents: yuanToCents(createForm.initialYuan) ?? 0,
      remark: createForm.remark.trim() || null
    });
    ElMessage.success('账户已创建');
    createVisible.value = false;
    await accountCrud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '创建失败');
  } finally {
    submitting.value = false;
  }
}

// ── 充值 / 归集 / 调整 ────────────────────────────────────────────────
type AmountKind = 'recharge' | 'sweep' | 'adjust';
const amountVisible = ref(false);
const amountKind = ref<AmountKind>('recharge');
const amountTarget = ref<FundAccount | null>(null);
const amountForm = reactive({ yuan: 0, remark: '' });

const amountTitle = computed(() => {
  const name = amountTarget.value ? `${amountTarget.value.channel} 账户` : '';
  return amountKind.value === 'recharge'
    ? `登记充值 — ${name}`
    : amountKind.value === 'sweep'
      ? `登记归集 — ${name}`
      : `差错调整 — ${name}`;
});

function openAmount(row: FundAccount, kind: AmountKind) {
  amountTarget.value = row;
  amountKind.value = kind;
  amountForm.yuan = 0;
  amountForm.remark = '';
  amountRequestNo = '';
  amountRequestNoCents = 0;
  amountVisible.value = true;
}

// 2026-12-15 审查 P1-1：充值/归集/调账必须带幂等键 requestNo——后端原先 refType/refId 恒传 null，
// 查重分支整段被跳过，网关 5xx / 浏览器超时后运营原样重试就是第二笔真实记账（两笔在审计里都合法）。
// 键按「账户 + 动作 + 金额」绑定：金额或动作变了必须换键（否则后端回放旧流水、金额对不上会 409）；
// 成功后清键。纯数字（毫秒 + 6 位随机），与钱包/线长调账同口径；后端上限 64 字符。
let amountRequestNo = '';
let amountRequestNoCents = 0;

function buildAmountRequestNo(): string {
  return `${Date.now()}${String(Math.floor(Math.random() * 1_000_000)).padStart(6, '0')}`;
}

/**
 * 调整的下限 = 当前备付余额（负数方向）。
 * 存在理由（§12 #86）：原先 min 写死 -9999999，等于「负向无上限」，
 * 一次手滑就能把备付台账调成负数——而备付余额是提现打款前的校验基准，
 * 负余额会让后续所有校验失去意义。差错更正只该把余额拉回真实值，不该凭空扣穿。
 */
const adjustMinYuan = computed(() => -centsToYuanNumber(amountTarget.value?.balanceCents ?? 0));

const AMOUNT_ACTION_LABEL: Record<AmountKind, string> = {
  recharge: '登记充值',
  sweep: '登记归集',
  adjust: '差错调整'
};

async function confirmAmount(target: FundAccount, cents: number) {
  const balanceCents = Number(target.balanceCents) || 0;
  // 🔴 方向：充值入金 +、归集出账 −（后端 sweep 取负）、调整带符号。
  // 原先一律 balance + cents，归集确认框把变动后余额算反（显示增加、实际减少）。
  const deltaCents = amountKind.value === 'sweep' ? -cents : cents;
  const afterCents = balanceCents + deltaCents;
  const account = `${target.channel} 账户（${target.accountName || target.accountId}）`;
  // §12 #86：此前三种动作都是「提交即入账」，全文件没有任何二次确认。
  // 这是直接改备付台账的动作（且调整不可自动对账回归），必须让运营在点下去之前看到
  // 账户、变动金额与变动后余额——只报金额等于让运营自己心算。
  const direction =
    amountKind.value === 'sweep'
      ? '出账（渠道账户 → 公司对公账户）'
      : amountKind.value === 'recharge'
        ? '入金（公司 → 渠道账户）'
        : '差错更正';
  const lines = [
    `确认${AMOUNT_ACTION_LABEL[amountKind.value]}：${account}｜${direction}`,
    `本次变动 ${deltaCents >= 0 ? '+' : ''}${yuan(deltaCents)}；当前备付 ${yuan(balanceCents)} → 变动后 ${yuan(afterCents)}`,
    amountKind.value === 'adjust'
      ? '调整用于差错更正，会直接入账并留流水，请与原凭证核对后再提交。'
      : '登记后立即入账，将作为商户提现打款前的备付校验依据。'
  ];
  if (amountForm.remark.trim()) lines.push(`依据：${amountForm.remark.trim()}`);
  try {
    await ElMessageBox.confirm(lines.join('；'), AMOUNT_ACTION_LABEL[amountKind.value], {
      type: 'warning',
      confirmButtonText: '确认入账',
      cancelButtonText: '取消'
    });
    return true;
  } catch {
    return false;
  }
}

async function submitAmount() {
  const target = amountTarget.value;
  if (!target) return;
  const cents = yuanToCents(amountForm.yuan) ?? 0;
  if (amountKind.value !== 'adjust' && cents <= 0) {
    ElMessage.warning('金额必须大于 0');
    return;
  }
  // 调整允许负数但不允许 0（0 变动仍会落一条流水，纯噪音）
  if (amountKind.value === 'adjust' && cents === 0) {
    ElMessage.warning('调整金额不能为 0');
    return;
  }
  if (cents < 0 && cents + (Number(target.balanceCents) || 0) < 0) {
    ElMessage.warning(
      `调整后备付余额不能为负（当前 ${yuan(target.balanceCents)}，最多可调整 -${yuan(target.balanceCents)}）`
    );
    return;
  }
  // 归集出账不得超过当前备付（后端同口径兜底）；原先无上限可把台账归集成负数
  if (amountKind.value === 'sweep' && cents > (Number(target.balanceCents) || 0)) {
    ElMessage.warning(
      `归集金额不能超过当前备付余额 ${yuan(target.balanceCents)}（归集为出账，登记后备付减少）`
    );
    return;
  }
  if (!(await confirmAmount(target, cents))) return;
  if (!amountRequestNo || amountRequestNoCents !== cents) {
    amountRequestNo = buildAmountRequestNo();
    amountRequestNoCents = cents;
  }
  submitting.value = true;
  try {
    const url =
      amountKind.value === 'recharge'
        ? AdminEndpoints.platformFundRecharge(target.accountId)
        : amountKind.value === 'sweep'
          ? AdminEndpoints.platformFundSweep(target.accountId)
          : AdminEndpoints.platformFundAdjust(target.accountId);
    // 调整支持负数（Math.round 保留符号）；充值/归集由 min 保证为正
    await api.request(url, 'POST', {
      amountCents: cents,
      remark: amountForm.remark.trim() || null,
      requestNo: amountRequestNo
    });
    ElMessage.success('已登记');
    amountRequestNo = '';
    amountRequestNoCents = 0;
    amountVisible.value = false;
    await accountCrud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '登记失败');
  } finally {
    submitting.value = false;
  }
}

// ── 流水（弹窗表：CrudTable 壳 + el-table max-height 保持紧凑） ──────────
const flowsVisible = ref(false);
const flowsAccountLabel = ref('');
const flowsAccountId = ref(0);

const flowsCrud = useCrudTable<FundFlow>({
  rowKey: (r) => r.flowId,
  autoLoad: false,
  fetchPage: async () => {
    const data = await api.request<FundFlow[]>(
      AdminEndpoints.platformFundFlows(flowsAccountId.value),
      'GET'
    );
    return Array.isArray(data) ? data : [];
  },
  errorMessage: '流水加载失败'
});

const FLOW_LABELS: Record<string, string> = {
  RECHARGE: '充值入账',
  SWEEP: '归集出账',
  ADJUST: '调整',
  PAYOUT: '提现打款'
};

function flowLabel(t: string) {
  return FLOW_LABELS[t] || t;
}

function flowTagType(t: string) {
  if (t === 'PAYOUT') return 'danger';
  if (t === 'ADJUST' || t === 'SWEEP') return 'warning';
  return 'success';
}

async function openFlows(row: FundAccount) {
  flowsAccountLabel.value = `${channelLabel(row.channel)}（${row.accountName || row.accountId}）`;
  flowsAccountId.value = row.accountId;
  flowsVisible.value = true;
  await flowsCrud.load({ resetPage: true });
}
</script>

<style scoped>
.recon-hint {
  margin-left: var(--space-2);
}
.recon-hint--warn {
  color: var(--el-color-danger);
}
.t1-alert {
  margin-bottom: var(--space-3);
}
.form-hint {
  margin-left: var(--space-2);
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.money-in {
  color: var(--el-color-success);
}
.money-out {
  color: var(--el-color-danger);
}
</style>
