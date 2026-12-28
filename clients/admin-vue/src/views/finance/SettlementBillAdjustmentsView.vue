<script setup lang="ts">
import InlineNotice from '@/components/InlineNotice.vue';
import { computed, onMounted, reactive, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { errorMessage } from '@/utils/error-message';
import { centsToYuanCsv, centsToYuanDigits, yuanToCents } from '@/utils/display';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { canCancelSettlementAdjustment, canVoidMerchantSettlementBill } from '@/utils/void-entries';

/** 金额展示：缺失显未统计（真实 0 仍 0.00），不用 centsToYuanDigits 默认假 0。 */
const yuanDigits = (cents?: number | null) => centsToYuanDigits(cents, '未统计');

type Adjustment = {
  adjustmentId: number;
  adjustmentNo: string;
  sourceType: string;
  sourceId: string;
  grossDeltaCents: number;
  platformDeltaCents: number;
  merchantDeltaCents: number;
  reason: string;
  status: string;
  requestedBy?: number;
  reviewedBy?: number;
  reviewRemark?: string;
  audits?: { action: string; operatorId?: number; detail: string }[];
};

type Summary = {
  billNo: string;
  merchantId: string;
  merchantName?: string;
  periodMonth?: string;
  billStatus: string;
  originalGrossCents: number;
  originalPlatformCents: number;
  originalMerchantCents: number;
  approvedGrossDeltaCents: number;
  approvedPlatformDeltaCents: number;
  approvedMerchantDeltaCents: number;
  netGrossCents: number;
  netPlatformCents: number;
  netMerchantCents: number;
  pendingCount: number;
  adjustments: Adjustment[];
};

/** CONFIRMED 月结单候选（/ops/admin/merchant-settlement-bills；gen:api-types 后可切换生成类型） */
type Candidate = {
  billNo: string;
  merchantId: string;
  merchantName?: string;
  periodMonth: string;
  status: string;
  grossCents: number;
  promotionDiscountCents?: number;
  platformPromotionDiscountCents?: number;
  merchantPromotionDiscountCents?: number;
  confirmedAt?: string;
};

/** 月结账单状态中文映射 */
function billStatusLabel(status?: string | null): string {
  const key = String(status || '').toUpperCase();
  const labels: Record<string, string> = {
    DRAFT: '草稿',
    PENDING: '待确认',
    CONFIRMED: '已确认',
    REJECTED: '已驳回',
    CANCELLED: '已取消',
    VOIDED: '已作废'
  };
  return labels[key] || '未知状态';
}

const billNo = ref('');
const summary = ref<Summary | null>(null);
const loading = ref(false);
const saving = ref(false);
const dialog = ref(false);
/** 单号候选下拉：手输单号易错，改为远程搜索选择 */
const candidates = ref<Candidate[]>([]);
const candidatesLoading = ref(false);
const candidatesLoaded = ref(false);
/** 已选候选缓存：远程搜索会整表替换 candidates，选中单被搜掉后让利行/账期不得跟着消失或串到别单。 */
const selectedCandidateCache = ref<Candidate | null>(null);
const selectedCandidate = computed(
  () =>
    candidates.value.find((c) => c.billNo === billNo.value) ||
    (selectedCandidateCache.value?.billNo === billNo.value ? selectedCandidateCache.value : null)
);
/** 当前 summary 的身份串（单号+商户+账期），确认框/表头共用，防错单。 */
function summaryIdentity(): string {
  const s = summary.value;
  if (!s) return '';
  const period = s.periodMonth ? String(s.periodMonth).slice(0, 7) : '账期未统计';
  return `月结单 ${s.billNo}｜商户 ${s.merchantName || s.merchantId}｜账期 ${period}`;
}
const form = reactive({
  sourceType: 'MANUAL',
  sourceId: '',
  /** §12 #89：三项金额改 el-input-number（precision=2、按安全整数范围给 min/max），
   *  裸 el-input 曾放过「1e3」这类科学计数法静默变整数分 */
  gross: null as number | null,
  platform: null as number | null,
  merchant: null as number | null,
  reason: '',
  remark: ''
});
/** 三项金额录入界（元）：对称卡到 yuanToCents 安全整数可承载的范围（超出会被单源拒收） */
const maxAdjustYuan = Math.floor(Number.MAX_SAFE_INTEGER / 1e2);
let requestKey = '';

const sourceText: Record<string, string> = {
  MANUAL: '人工调整',
  REFUND: '退款冲正',
  SUPPLEMENT: '补差'
};
const statusText: Record<string, string> = {
  PENDING: '待审批',
  APPROVED: '已通过',
  REJECTED: '已驳回',
  CANCELLED: '已取消'
};

const crud = useCrudTable<Adjustment>({
  rowKey: (row) => row.adjustmentId,
  fetchPage: async () => summary.value?.adjustments ?? [],
  autoLoad: false
});

// 月结调整单导出：列序对齐表格可见列（展开区里的毛额/平台调整属于详情，不进主表）。
const csvOptions: CrudCsvOptions = {
  filePrefix: '月结调整单',
  exportPerm: 'ops:finance:export',
  headers: ['调整单号', '来源', '来源单号', '商户调整（元）', '原因', '状态'],
  toRows: (rows) =>
    rows.map((r) => [
      r.adjustmentNo,
      sourceText[r.sourceType] || r.sourceType,
      r.sourceId,
      centsToYuanCsv(r.merchantDeltaCents),
      r.reason || '',
      statusText[r.status] || r.status
    ])
};

/** 远程搜索序号：慢响应后到不得覆盖新结果（防乱序竞态） */
let searchSeq = 0;
async function searchCandidates(keyword = '') {
  const seq = ++searchSeq;
  candidatesLoading.value = true;
  try {
    // api.request 无 query 支持，keyword 需拼进 URL
    const qs = keyword.trim() ? `?keyword=${encodeURIComponent(keyword.trim())}` : '';
    const data = await api.request<Candidate[]>(AdminEndpoints.merchantSettlementBills + qs, 'GET');
    if (seq !== searchSeq) return;
    candidates.value = data;
    candidatesLoaded.value = true;
  } catch (error) {
    if (seq === searchSeq) ElMessage.error(errorMessage(error, '月结单候选加载失败'));
  } finally {
    if (seq === searchSeq) candidatesLoading.value = false;
  }
}

function ensureCandidates() {
  if (!candidatesLoaded.value) void searchCandidates();
}

function onBillChange(value?: string) {
  // 🔴 切单先清旧 summary：原先新单加载中/失败时旧单金额与调整行还挂在页面上，
  // 「申请调整」按钮仍可用，金额按旧单想、提交却落到新单（错单）。
  if (!value || summary.value?.billNo !== value) summary.value = null;
  selectedCandidateCache.value =
    candidates.value.find((c) => c.billNo === value) || selectedCandidateCache.value;
  if (value) void load();
}

/** 月结单切换序号：快速切换时旧响应不得覆盖新单（否则表头是 B 单、金额与调整行是 A 单） */
let loadSeqNo = 0;
async function load() {
  const targetBillNo = (billNo.value ?? '').trim();
  if (!targetBillNo) return ElMessage.warning('请选择月结单号');
  const seq = ++loadSeqNo;
  loading.value = true;
  try {
    const data = await api.request<Summary>(
      AdminEndpoints.settlementBillAdjustments(targetBillNo),
      'GET'
    );
    if (seq !== loadSeqNo) return;
    // 回包单号与所选单不一致绝不挂上页面（防串单展示后按错单申请/审批）
    if (!data || data.billNo !== targetBillNo) {
      summary.value = null;
      ElMessage.error('月结单数据与所选单号不一致，请重新查询');
      return;
    }
    summary.value = data;
    await crud.load({ silent: true });
  } catch (error) {
    if (seq !== loadSeqNo) return;
    if (summary.value?.billNo !== targetBillNo) summary.value = null;
    ElMessage.error(errorMessage(error, '月结调整单加载失败'));
  } finally {
    if (seq === loadSeqNo) loading.value = false;
  }
}

function openCreate() {
  Object.assign(form, {
    sourceType: 'MANUAL',
    sourceId: '',
    gross: null,
    platform: null,
    merchant: null,
    reason: '',
    remark: ''
  });
  requestKey = `sba-${crypto.randomUUID()}`;
  dialog.value = true;
}

async function save() {
  // 提交目标必须是当前已查询的 summary 本单；切单后未查/串单时不许按新单号提交旧单金额
  const targetBillNo = (billNo.value ?? '').trim();
  if (!summary.value || summary.value.billNo !== targetBillNo) {
    return ElMessage.warning('月结单已切换或未查询，请重新查询确认单号、商户与账期后再申请调整');
  }
  if (
    !form.sourceId.trim() ||
    !form.reason.trim() ||
    form.gross == null ||
    form.platform == null ||
    form.merchant == null
  ) {
    return ElMessage.warning('请完整填写来源、三项金额和原因');
  }
  const grossDeltaCents = yuanToCents(form.gross);
  const platformDeltaCents = yuanToCents(form.platform);
  const merchantDeltaCents = yuanToCents(form.merchant);
  if (grossDeltaCents === null || platformDeltaCents === null || merchantDeltaCents === null) {
    return ElMessage.warning('金额格式不正确');
  }
  if (platformDeltaCents + merchantDeltaCents !== grossDeltaCents) {
    return ElMessage.warning('毛额调整必须等于平台调整加商户调整');
  }
  // §12 #89：提交前二次确认，必须带本次三项调整金额——调整单改动的是商户结算额，
  // 数字填错方向（正负）或错位（多打一个 0）只有看到金额才能拦住
  try {
    await ElMessageBox.confirm(
      `${summaryIdentity()}｜来源 ${form.sourceId.trim()}\n` +
        `毛额调整 ${centsToYuanDigits(grossDeltaCents)} 元｜平台调整 ${centsToYuanDigits(platformDeltaCents)} 元｜商户调整 ${centsToYuanDigits(merchantDeltaCents)} 元。` +
        `若审批通过，商户净额 ${centsToYuanDigits(summary.value.netMerchantCents)} 元 → ${centsToYuanDigits(summary.value.netMerchantCents + merchantDeltaCents)} 元。` +
        `请核对单号、商户与账期无误再提交；提交后进入审批流程，未审批前不改动净额。`,
      '提交调整单确认',
      { type: 'warning', confirmButtonText: '确认提交', cancelButtonText: '返回修改' }
    );
  } catch {
    return;
  }
  saving.value = true;
  try {
    await api.request(AdminEndpoints.settlementBillAdjustments(targetBillNo), 'POST', {
      billNo: targetBillNo,
      idempotencyKey: requestKey,
      sourceType: form.sourceType,
      sourceId: form.sourceId.trim(),
      grossDeltaCents,
      platformDeltaCents,
      merchantDeltaCents,
      reason: form.reason.trim(),
      remark: form.remark.trim() || null
    });
    dialog.value = false;
    ElMessage.success('调整单已创建，等待审批');
    await load();
  } catch (error) {
    const message = errorMessage(error, '调整单创建失败');
    // 同键内容不一致（改过金额重提）：旧键已被原单占用，换新键后可直接重提，
    // 否则只能关弹窗重填。网络类失败不换键，保留同键重试的幂等保护。
    if (message.includes('同一幂等键')) {
      requestKey = `sba-${crypto.randomUUID()}`;
      ElMessage.error(`${message}；已换新幂等键，核对金额后可直接再次提交`);
    } else {
      ElMessage.error(message);
    }
  } finally {
    saving.value = false;
  }
}

async function review(row: Adjustment, approve: boolean) {
  try {
    // P1-35（2026-12-04）：审批调整单时必须看到**本次调整金额**，而且是三项都给。
    // 原确认框只有「通过/驳回」两个字，审批人看不到自己在批多少钱——调整单改动的是商户结算额。
    // 只给「商户调整」不够：毛额/平台/商户三项是同一次调整的三个面，审批人需要判断「平台为什么变」。
    const grossText = yuanDigits(row.grossDeltaCents);
    const platformText = yuanDigits(row.platformDeltaCents);
    const merchantText = yuanDigits(row.merchantDeltaCents);
    const amountSummary = `毛额 ${grossText} 元｜平台 ${platformText} 元｜商户 ${merchantText} 元`;
    const targetBillNo = summary.value?.billNo ?? '';
    if (!targetBillNo || targetBillNo !== (billNo.value ?? '').trim()) {
      return ElMessage.warning('月结单已切换，请重新查询后再审批');
    }
    const { value } = await ElMessageBox.prompt(
      `${summaryIdentity()}\n调整单 ${row.adjustmentNo}｜${amountSummary}\n请输入审批备注`,
      approve ? '通过调整单' : '驳回调整单',
      {
        inputValidator: (value: string) => value.trim().length > 0 || '审批备注不能为空',
        inputErrorMessage: '审批备注不能为空',
        confirmButtonText: approve ? '通过' : '驳回',
        cancelButtonText: '取消'
      }
    );
    const result = await api.request<Adjustment>(
      AdminEndpoints.settlementBillAdjustmentReview(targetBillNo, row.adjustmentId),
      'POST',
      { approve, remark: value.trim() }
    );
    // 多节点审批：本节点通过后调整单仍是 PENDING（未终审、净额未变），
    // 必须按返回 status 提示，不得无条件报「已通过」。
    if (result?.status === 'APPROVED') {
      ElMessage.success('已终审通过，调整金额已计入净额');
    } else if (result?.status === 'REJECTED') {
      ElMessage.success('已驳回');
    } else if (result?.status === 'PENDING') {
      ElMessage.warning(
        approve
          ? '本节点已通过，等待后续节点审批（尚未终审，净额未变）'
          : '本节点已处理，调整单仍待审批（尚未终结）'
      );
    } else {
      ElMessage.warning(
        `审批已提交，当前状态：${statusText[result?.status ?? ''] || result?.status || '未知'}，请刷新确认`
      );
    }
    await load();
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(errorMessage(error, '审批失败'));
    }
  }
}

async function cancelAdjustment(row: Adjustment) {
  const targetBillNo = summary.value?.billNo ?? '';
  if (!targetBillNo || targetBillNo !== (billNo.value ?? '').trim()) {
    return ElMessage.warning('月结单已切换，请重新查询后再取消');
  }
  try {
    const { value } = await ElMessageBox.prompt(
      `${summaryIdentity()}\n取消待审批调整单 ${row.adjustmentNo}｜商户调整 ${yuanDigits(row.merchantDeltaCents)} 元。取消后审批待办同步撤回，净额不受影响。请输入取消理由`,
      '取消调整单',
      {
        inputValidator: (v: string) => v.trim().length > 0 || '取消理由不能为空',
        inputErrorMessage: '取消理由不能为空',
        confirmButtonText: '确认取消',
        cancelButtonText: '返回'
      }
    );
    await api.request(
      AdminEndpoints.settlementBillAdjustmentCancel(targetBillNo, row.adjustmentId),
      'POST',
      { reason: value.trim() }
    );
    ElMessage.success('已取消');
    await load();
  } catch (error) {
    if (error !== 'cancel' && error !== 'close') {
      ElMessage.error(errorMessage(error, '取消失败'));
    }
  }
}

const voidDialog = ref(false);
const voidSaving = ref(false);
const voidForm = reactive({ billNo: '', reason: '' });

function openVoidBill(prefillBillNo?: string) {
  voidForm.billNo = (prefillBillNo || '').trim();
  voidForm.reason = '';
  voidDialog.value = true;
}

async function submitVoidBill() {
  const targetBillNo = voidForm.billNo.trim();
  const reason = voidForm.reason.trim();
  if (!targetBillNo) {
    ElMessage.warning('请填写月结单号');
    return;
  }
  if (!reason) {
    ElMessage.warning('作废理由必填');
    return;
  }
  voidSaving.value = true;
  try {
    await api.request(AdminEndpoints.merchantSettlementBillVoid(targetBillNo), 'POST', { reason });
    ElMessage.success('月结单已作废');
    voidDialog.value = false;
    if (summary.value?.billNo === targetBillNo) {
      summary.value = null;
      billNo.value = '';
    }
    await searchCandidates();
  } catch (error) {
    ElMessage.error(errorMessage(error, '作废失败'));
  } finally {
    voidSaving.value = false;
  }
}

onMounted(() => {
  // 只预拉候选；billNo 未选时不自动 load（避免打开页面即弹「请选择月结单号」警告）
  void searchCandidates();
});
</script>

<template>
  <el-card class="page-card" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >月结调整单<HelpTip
                content="仅已确认（CONFIRMED）月结单可申请调整；原账单永不回写，只有审批通过的调整金额会带入净额汇总。"
                aria-label="月结调整单说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <!-- 批次2 结算单作废：候选下拉只有 CONFIRMED，待确认单无列表面，
               故按单号作废（仅 PENDING，理由必填）；权限与后端一致 -->
          <el-button v-hasPermi="['ops:merchant-withdraw:review']" @click="openVoidBill()">
            作废待确认月结单
          </el-button>
          <el-button :disabled="!summary" @click="openCreate">申请调整</el-button>
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="load">
      <el-form-item label="月结单号" class="filter-item-range">
        <!-- 🔴 remote-show-suffix 不能省：Element Plus 对 remote + filterable 的 select 默认把后缀箭头置空
             （useSelect.mjs：remote && filterable && !remoteShowSuffix ⇒ iconComponent = ''），
             于是这个「能点开选」的选择器长得和输入框一模一样，用起来像要手填单号。 -->
        <el-select
          v-model="billNo"
          filterable
          clearable
          remote
          remote-show-suffix
          :remote-method="searchCandidates"
          :loading="candidatesLoading"
          reserve-keyword
          placeholder="选择已确认月结单（可输入单号/商户号筛选）"
          @visible-change="(v: boolean) => v && ensureCandidates()"
          @change="onBillChange"
        >
          <el-option v-for="c in candidates" :key="c.billNo" :value="c.billNo" :label="c.billNo">
            <div class="candidate-row">
              <span>{{ c.billNo }}</span>
              <span class="candidate-row__meta"
                >商户 {{ c.merchantName || c.merchantId }} · 账期 {{ c.periodMonth?.slice(0, 7) }} ·
                {{ yuanDigits(c.grossCents) }} 元</span
              >
            </div>
          </el-option>
          <!-- 候选为空时别留一片空白：区分「没有已确认月结单」与「接口没返回」 -->
          <template #empty>
            <p class="select-empty-hint">
              {{
                candidatesLoading
                  ? '加载中…'
                  : '当前范围内暂无已确认月结单（待确认的月结单需先确认后才能调整）'
              }}
            </p>
          </template>
        </el-select>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" :loading="loading" :disabled="!billNo" @click="load"
          >查询</el-button
        >
      </el-form-item>
    </el-form>

    <template v-if="summary">
      <p class="meta">
        {{ summaryIdentity() }} · 账单状态 {{ billStatusLabel(summary.billStatus) }} · 待审批
        {{ summary.pendingCount ?? '未统计' }} 笔
        <el-button
          v-if="canVoidMerchantSettlementBill(summary.billStatus)"
          v-hasPermi="['ops:merchant-withdraw:review']"
          link
          type="danger"
          @click="openVoidBill(summary.billNo)"
          >作废此月结单</el-button
        >
      </p>
      <p v-if="selectedCandidate" class="meta">
        促销让利：总 {{ yuanDigits(selectedCandidate.promotionDiscountCents) }} 元 · 平台承担
        {{ yuanDigits(selectedCandidate.platformPromotionDiscountCents) }} 元 · 商户承担
        {{ yuanDigits(selectedCandidate.merchantPromotionDiscountCents) }} 元
        （让利已体现在券后实付与分账中，仅展示、不另扣商户）
      </p>
      <table class="summary-table">
        <thead>
          <tr>
            <th>口径</th>
            <th>原账单（元）</th>
            <th>已审批调整（元）</th>
            <th>净额（元）</th>
          </tr>
        </thead>
        <tbody>
          <tr>
            <td>毛额</td>
            <td>{{ yuanDigits(summary.originalGrossCents) }}</td>
            <td>{{ yuanDigits(summary.approvedGrossDeltaCents) }}</td>
            <td>{{ yuanDigits(summary.netGrossCents) }}</td>
          </tr>
          <tr>
            <td>平台</td>
            <td>{{ yuanDigits(summary.originalPlatformCents) }}</td>
            <td>{{ yuanDigits(summary.approvedPlatformDeltaCents) }}</td>
            <td>{{ yuanDigits(summary.netPlatformCents) }}</td>
          </tr>
          <tr>
            <td>商户</td>
            <td>{{ yuanDigits(summary.originalMerchantCents) }}</td>
            <td>{{ yuanDigits(summary.approvedMerchantDeltaCents) }}</td>
            <td>{{ yuanDigits(summary.netMerchantCents) }}</td>
          </tr>
        </tbody>
      </table>

      <CrudTable
        :table="crud"
        row-key="adjustmentId"
        selectable
        :csv="csvOptions"
        :show-refresh="false"
        empty-text="暂无调整单"
      >
        <el-table-column prop="adjustmentNo" label="调整单号" min-width="210" />
        <el-table-column label="来源" width="110"
          ><template #default="{ row }">{{
            sourceText[row.sourceType] || row.sourceType
          }}</template></el-table-column
        >
        <el-table-column prop="sourceId" label="来源单号" min-width="150" />
        <el-table-column
          label="商户调整（元）"
          width="140"
          class-name="col-money"
          label-class-name="col-money"
          ><template #default="{ row }">{{
            yuanDigits(row.merchantDeltaCents)
          }}</template></el-table-column
        >
        <el-table-column prop="reason" label="原因" min-width="180" />
        <el-table-column label="状态" width="90"
          ><template #default="{ row }">{{
            statusText[row.status] || row.status
          }}</template></el-table-column
        >
        <el-table-column label="操作" width="210" fixed="right">
          <template #default="{ row }">
            <template v-if="row.status === 'PENDING'">
              <!-- P1-35：审批动作后端要 ops:merchant-withdraw:review，而路由只挂了 :list。
                不补指令时「有 list 无 review」的账号能看到按钮、点了才 403。 -->
              <el-button
                v-hasPermi="['ops:merchant-withdraw:review']"
                link
                type="success"
                @click="review(row, true)"
                >通过</el-button
              >
              <el-button
                v-hasPermi="['ops:merchant-withdraw:review']"
                link
                type="danger"
                @click="review(row, false)"
                >驳回</el-button
              >
              <!-- 仅人工单可取消；退款/补差自动单是资金冲正，后端 409，前端不展示入口 -->
              <el-button
                v-if="canCancelSettlementAdjustment(row.status, row.sourceType)"
                v-hasPermi="['ops:merchant-withdraw:review']"
                link
                type="warning"
                @click="cancelAdjustment(row)"
                >取消</el-button
              >
            </template>
            <span v-else>{{ row.reviewRemark || '—' }}</span>
          </template>
        </el-table-column>
        <el-table-column type="expand">
          <template #default="{ row }">
            <p>
              毛额调整：{{ yuanDigits(row.grossDeltaCents) }} 元；平台调整：{{
                yuanDigits(row.platformDeltaCents)
              }}
              元
            </p>
            <p v-for="(audit, index) in row.audits" :key="index">
              {{ audit.action }} · 操作人 {{ audit.operatorId ?? '系统' }} · {{ audit.detail }}
            </p>
          </template>
        </el-table-column>
      </CrudTable>
    </template>
    <el-empty v-else description="选择已确认月结单后查询调整单" />

    <el-dialog v-model="dialog" title="申请月结调整" width="560px">
      <InlineNotice type="warning" :closable="false" show-icon style="margin-bottom: 12px">
        {{ summaryIdentity() }}。请核对单号、商户与账期，调整将落到这张月结单。
      </InlineNotice>
      <el-form label-width="110px">
        <el-form-item label="来源类型">
          <el-select v-model="form.sourceType"
            ><el-option label="人工调整" value="MANUAL" /><el-option
              label="退款冲正"
              value="REFUND" /><el-option label="补差" value="SUPPLEMENT"
          /></el-select>
        </el-form-item>
        <el-form-item label="来源单号"
          ><el-input v-model="form.sourceId" maxlength="160"
        /></el-form-item>
        <el-form-item label="毛额调整（元）"
          ><el-input-number
            v-model="form.gross"
            :min="-maxAdjustYuan"
            :max="maxAdjustYuan"
            :precision="2"
            controls-position="right"
            style="width: 100%"
        /></el-form-item>
        <el-form-item label="平台调整（元）"
          ><el-input-number
            v-model="form.platform"
            :min="-maxAdjustYuan"
            :max="maxAdjustYuan"
            :precision="2"
            controls-position="right"
            style="width: 100%"
        /></el-form-item>
        <el-form-item label="商户调整（元）"
          ><el-input-number
            v-model="form.merchant"
            :min="-maxAdjustYuan"
            :max="maxAdjustYuan"
            :precision="2"
            controls-position="right"
            style="width: 100%"
        /></el-form-item>
        <el-form-item label="原因"
          ><el-input v-model="form.reason" type="textarea" maxlength="500"
        /></el-form-item>
        <el-form-item label="备注"
          ><el-input v-model="form.remark" type="textarea" maxlength="500"
        /></el-form-item>
      </el-form>
      <template #footer
        ><el-button @click="dialog = false">取消</el-button
        ><el-button type="primary" :loading="saving" @click="save">提交审批</el-button></template
      >
    </el-dialog>

    <el-dialog v-model="voidDialog" title="作废待确认月结单" width="520px">
      <div class="void-hint">
        仅待确认（PENDING）月结单可作废；已确认单差异走调整单。作废后该商户该账期不再自动出账，理由必填并留审计。
      </div>
      <el-form label-width="110px" style="margin-top: 16px">
        <el-form-item label="月结单号" required>
          <el-input v-model="voidForm.billNo" placeholder="待确认月结单号" maxlength="64" />
        </el-form-item>
        <el-form-item label="作废理由" required>
          <el-input
            v-model="voidForm.reason"
            type="textarea"
            maxlength="500"
            placeholder="作废理由（必填，如账期/商户选错）"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="voidDialog = false">取消</el-button>
        <el-button type="danger" :loading="voidSaving" @click="submitVoidBill">确认作废</el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<style scoped>
.meta {
  color: var(--el-text-color-secondary);
}
.candidate-row {
  display: flex;
  justify-content: space-between;
  gap: var(--space-4);
  min-width: 0;
}
.candidate-row__meta {
  color: var(--el-text-color-secondary);
  font-size: 12px;
  white-space: nowrap;
}
.select-empty-hint {
  margin: 0;
  padding: var(--space-2) 0;
  color: var(--el-text-color-secondary);
  font-size: 13px;
  text-align: center;
}
.summary-table {
  width: 100%;
  max-width: 760px;
  margin-bottom: var(--space-4);
  border-collapse: collapse;
}
.summary-table th,
.summary-table td {
  padding: 10px var(--space-3);
  border-bottom: 1px solid var(--el-border-color-lighter);
  text-align: left;
}
/* 作废弹窗提示（替代常驻 el-alert；2026-12-26 横幅棘轮只降不升） */
.void-hint {
  margin: 0 0 var(--space-3);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--el-color-warning-light-5);
  border-radius: var(--el-border-radius-base);
  background: var(--el-color-warning-light-9);
  color: var(--el-color-warning-dark-2);
  font-size: 12px;
  line-height: 1.6;
}
</style>
