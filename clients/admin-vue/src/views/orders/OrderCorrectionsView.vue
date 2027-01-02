<template>
  <div class="order-correction-page">
    <el-card class="page-card" shadow="never">
      <template #header>
        <div class="page-card-head">
          <div class="page-card-head__meta">
            <div class="page-card-head__title">
              <span class="title"
                >发起订单纠错<HelpTip
                  content="额外退款按支付流水净实收为上限、原渠道退回且不改历史结算；失败重试同参自动复用原幂等请求号（对应原渠道退款单号），未确认的渠道退款在途时系统拒绝再次发起。已收款订单不能关单，只能走退款；催缴复用既有 30 分钟冷却规则。所有操作均需二次确认并写审计。"
                  aria-label="订单纠错口径说明"
              /></span>
              <span class="hint">额外退款 / 关单 / 催缴 / 拉黑</span>
            </div>
          </div>
        </div>
      </template>

      <el-form label-position="top" @submit.prevent>
        <el-row :gutter="16">
          <el-col :xs="24" :md="10">
            <el-form-item label="订单号">
              <el-input
                v-model="targetOrderId"
                clearable
                placeholder="输入原订单号（订单详情可深链带入）"
                @change="invalidateAttemptCache"
              />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :md="14">
            <el-form-item label="纠错原因（4-200 字，写审计）">
              <el-input
                v-model="reason"
                maxlength="200"
                clearable
                placeholder="例如：商品标价设置错误，补偿差价"
                @change="invalidateAttemptCache"
              />
            </el-form-item>
          </el-col>
        </el-row>
        <el-row :gutter="16" align="middle">
          <el-col v-if="canExtraRefund" :xs="24" :sm="8" :md="5">
            <el-form-item label="退款金额（元）">
              <el-input
                v-model="amountYuan"
                clearable
                placeholder="如 12.30"
                @change="invalidateAttemptCache"
              />
            </el-form-item>
          </el-col>
          <el-col v-if="canBlacklist" :xs="24" :sm="8" :md="4">
            <el-form-item label="拉黑天数">
              <el-input-number
                v-model="blacklistDays"
                :min="1"
                :max="365"
                :disabled="actionBusy"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :xs="24" :md="15" class="action-buttons-col">
            <div class="action-buttons">
              <el-button
                v-if="canExtraRefund"
                v-hasPermi="['ops:order-correction:refund']"
                type="primary"
                :disabled="actionBusy"
                :loading="actionBusy && activeAction === 'refund'"
                @click="submitExtraRefund"
                >额外退款</el-button
              >
              <el-button
                v-hasPermi="['ops:order:cancel']"
                type="danger"
                plain
                :disabled="actionBusy"
                :loading="actionBusy && activeAction === 'close'"
                @click="submitClose"
                >关单</el-button
              >
              <el-button
                v-hasPermi="['ops:order:remind']"
                type="warning"
                :disabled="actionBusy"
                :loading="actionBusy && activeAction === 'remind'"
                @click="submitRemind"
                >未付催缴</el-button
              >
              <el-button
                v-if="canBlacklist"
                v-hasPermi="['ops:risk:blacklist']"
                type="warning"
                plain
                :disabled="actionBusy"
                :loading="actionBusy && activeAction === 'blacklist'"
                @click="submitBlacklist"
                >拉黑用户</el-button
              >
              <el-button
                v-if="canOpenExceptions"
                v-hasPermi="['ops:exception:list']"
                :disabled="!targetOrderId.trim() || actionBusy"
                @click="goExceptions(targetOrderId)"
                >异常订单处理入口</el-button
              >
            </div>
          </el-col>
        </el-row>
      </el-form>
    </el-card>

    <el-card class="page-card" shadow="never">
      <template #header>
        <div class="page-card-head">
          <div class="page-card-head__meta">
            <div class="page-card-head__title">
              <span class="title"
                >纠错明细台账<HelpTip
                  content="每笔纠错留痕原订单、操作人、原因、金额（整数分展示为元）与幂等请求号。催缴结果如实记录渠道返回：30 分钟冷却跳过、未绑定微信或发送失败会记为失败并展示原因，不会伪装成已送达。通用数据管理通道对本表只读。"
                  aria-label="纠错明细口径说明"
              /></span>
              <span class="hint">可追溯操作人、原因与金额</span>
            </div>
          </div>
        </div>
      </template>
      <CrudTable
        :table="crud"
        row-key="correctionId"
        :actions="rowActions"
        :action-width="210"
        empty-text="暂无纠错记录"
        @action="onRowAction"
      >
        <template #toolbar>
          <el-input
            v-model="filterOrderId"
            clearable
            placeholder="按原订单号过滤"
            style="width: 240px"
            @keyup.enter="applyFilters"
            @clear="applyFilters"
          />
          <el-select
            v-model="filterType"
            placeholder="类型（空=全部）"
            clearable
            style="width: 150px"
          >
            <el-option label="额外退款" value="EXTRA_REFUND" />
            <el-option label="关单" value="ORDER_CLOSE" />
            <el-option label="拉黑用户" value="BLACKLIST" />
            <el-option label="未付催缴" value="UNPAID_REMIND" />
          </el-select>
          <el-select
            v-model="filterState"
            placeholder="状态（空=全部）"
            clearable
            style="width: 140px"
          >
            <el-option label="已成功" value="SUCCEEDED" />
            <el-option label="失败" value="FAILED" />
            <el-option label="处理中" value="PENDING" />
          </el-select>
          <el-button type="primary" :disabled="actionBusy" @click="applyFilters">查询</el-button>
          <el-button :disabled="actionBusy" @click="resetFilters">重置</el-button>
        </template>
        <el-table-column prop="correctionNo" label="纠错单号" width="175" />
        <el-table-column label="类型" width="110">
          <template #default="{ row }">{{ correctionTypeLabel(row.correctionType) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="105" class-name="col-status">
          <template #default="{ row }">
            <el-tag :type="correctionStateTagType(row.correctionState)" size="small">
              {{ correctionStateLabel(row.correctionState) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column prop="orderId" label="原订单号" min-width="185" />
        <el-table-column
          label="金额（元）"
          width="120"
          class-name="col-money"
          label-class-name="col-money"
        >
          <template #default="{ row }">{{ yuanText(row.amountCents) }}</template>
        </el-table-column>
        <el-table-column prop="reason" label="原因" min-width="170" />
        <el-table-column label="结果说明" min-width="220">
          <template #default="{ row }">{{ row.errorMessage || row.resultMessage || '—' }}</template>
        </el-table-column>
        <el-table-column prop="operatorId" label="操作人 ID" width="105" />
        <el-table-column prop="clientRequestNo" label="幂等请求号" min-width="190" />
        <el-table-column label="创建时间" width="165">
          <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
        </el-table-column>
      </CrudTable>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { Search, Warning } from '@element-plus/icons-vue';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { useAuthStore } from '@/stores/auth';
import { errorMessage } from '@/utils/error-message';
import { confirmDanger } from '@/utils/danger-confirm';
import { yuanText } from '@/utils/display';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import {
  correctionSignature,
  correctionStateLabel,
  correctionStateTagType,
  correctionTypeLabel,
  parseExtraRefundCents,
  resolveClientRequestNo,
  validateCorrectionReason,
  type AttemptKeyCache,
  type CorrectionActionKey,
  type CorrectionPageResult,
  type OrderCorrectionRow
} from '@/utils/order-correction';

const route = useRoute();
const router = useRouter();
const auth = useAuthStore();

const initialOrderId = typeof route.query.orderId === 'string' ? route.query.orderId : '';
const targetOrderId = ref(initialOrderId);
const filterOrderId = ref(initialOrderId);
const filterType = ref('');
const filterState = ref('');
const reason = ref('');
const amountYuan = ref('');
const blacklistDays = ref(30);

const actionBusy = ref(false);
const activeAction = ref<CorrectionActionKey | ''>('');
const lastAttempt = ref<AttemptKeyCache | null>(null);

const canExtraRefund = computed(() => auth.hasPerm('ops:order-correction:refund'));
const canBlacklist = computed(() => auth.hasPerm('ops:risk:blacklist'));
const canOpenExceptions = computed(() => auth.hasPerm('ops:exception:list'));

const crud = useCrudTable<OrderCorrectionRow>({
  rowKey: (r) => r.correctionId,
  fetchPage: async (params) => {
    const q = new URLSearchParams();
    if (filterOrderId.value.trim()) q.set('orderId', filterOrderId.value.trim());
    if (filterType.value) q.set('type', filterType.value);
    if (filterState.value) q.set('state', filterState.value);
    q.set('page', String(params.page));
    q.set('size', String(params.size));
    return api.request<CorrectionPageResult>(AdminEndpoints.orderCorrections(q), 'GET');
  }
});

function applyFilters(): void {
  void crud.load({ resetPage: true });
}
function resetFilters(): void {
  filterOrderId.value = '';
  filterType.value = '';
  filterState.value = '';
  applyFilters();
}

function invalidateAttemptCache(): void {
  lastAttempt.value = null;
}

let fallbackSeq = 0;

function generateRequestNo(): string {
  const raw =
    typeof crypto !== 'undefined' && typeof crypto.randomUUID === 'function'
      ? crypto.randomUUID().replace(/-/g, '')
      : `${Date.now().toString(36)}${(++fallbackSeq).toString(36).padStart(8, '0')}`;
  return `OC_${raw}`.slice(0, 64);
}

function validatedInputs(): { orderId: string; reason: string; amountCents: number; ok: boolean } {
  const orderId = targetOrderId.value.trim();
  if (!orderId) {
    ElMessage.warning('请先填写订单号');
    return { orderId: '', reason: '', amountCents: 0, ok: false };
  }
  const reasonErr = validateCorrectionReason(reason.value);
  if (reasonErr) {
    ElMessage.warning(reasonErr);
    return { orderId, reason: '', amountCents: 0, ok: false };
  }
  const parsed = parseExtraRefundCents(amountYuan.value);
  if (parsed.error || parsed.cents == null) {
    ElMessage.warning(parsed.error || '退款金额无效');
    return { orderId, reason: '', amountCents: 0, ok: false };
  }
  return { orderId, reason: reason.value.trim(), amountCents: parsed.cents, ok: true };
}

function keyForAction(
  action: CorrectionActionKey,
  orderId: string,
  amountCents: number,
  cleanReason: string
): string {
  const signature = correctionSignature(
    action,
    orderId,
    amountCents,
    cleanReason,
    blacklistDays.value
  );
  const key = resolveClientRequestNo(lastAttempt.value, signature, generateRequestNo);
  lastAttempt.value = { signature, clientRequestNo: key };
  return key;
}

function handleResult(r: OrderCorrectionRow, okMsg: string): void {
  if (r.correctionState === 'SUCCEEDED') {
    ElMessage.success(okMsg);
    // 成功后清空幂等键缓存：下次主动点同一按钮视为新的一单（允许同单同额合法多次部分退款）
    lastAttempt.value = null;
  } else {
    ElMessage.warning(r.resultMessage || r.errorMessage || '操作未成功，请查看台账明细');
  }
}

async function runAction(
  action: CorrectionActionKey,
  task: () => Promise<OrderCorrectionRow>,
  okMsg: string
) {
  if (actionBusy.value) return;
  actionBusy.value = true;
  activeAction.value = action;
  try {
    const r = await task();
    handleResult(r, okMsg);
  } catch (e) {
    // 失败/超时保留 lastAttempt 与当前表单参数：重试同参仍复用原 clientRequestNo
    ElMessage.error(errorMessage(e, '操作失败，请核对台账明细后重试'));
  } finally {
    actionBusy.value = false;
    activeAction.value = '';
    // 失败或成功后都对账刷新台账，不在界面残留陈旧状态
    void crud.load({ silent: true });
  }
}

async function submitExtraRefund(): Promise<void> {
  if (actionBusy.value || !canExtraRefund.value) return;
  const input = validatedInputs();
  if (!input.ok) return;
  const ok = await confirmDanger({
    action: '额外退款',
    target: `订单 ${input.orderId}`,
    amountText: yuanText(input.amountCents),
    consequence: '款项将原路退回消费者支付渠道，不修改历史结算单；如有在途退款未确认系统会拒绝执行',
    recoverable: false
  });
  if (!ok) return;
  const clientRequestNo = keyForAction('refund', input.orderId, input.amountCents, input.reason);
  await runAction(
    'refund',
    () =>
      api.request<OrderCorrectionRow>(
        AdminEndpoints.orderCorrectionExtraRefund(input.orderId),
        'POST',
        {
          amountCents: input.amountCents,
          reason: input.reason,
          clientRequestNo,
          confirm: true
        }
      ),
    '额外退款已执行成功'
  );
}

async function submitClose(): Promise<void> {
  if (actionBusy.value) return;
  const orderId = targetOrderId.value.trim();
  if (!orderId) {
    ElMessage.warning('请先填写订单号');
    return;
  }
  const reasonErr = validateCorrectionReason(reason.value);
  if (reasonErr) {
    ElMessage.warning(reasonErr);
    return;
  }
  const cleanReason = reason.value.trim();
  const ok = await confirmDanger({
    action: '关单',
    target: `未支付订单 ${orderId}`,
    consequence: '将取消未支付订单并释放库存/优惠券/预授权；已收款订单会被系统拒绝',
    recoverable: false
  });
  if (!ok) return;
  const clientRequestNo = keyForAction('close', orderId, 0, cleanReason);
  await runAction(
    'close',
    () =>
      api.request<OrderCorrectionRow>(AdminEndpoints.orderCorrectionClose(orderId), 'POST', {
        reason: cleanReason,
        clientRequestNo,
        confirm: true,
        blacklist: false
      }),
    '关单已执行'
  );
}

async function submitRemind(): Promise<void> {
  if (actionBusy.value) return;
  const orderId = targetOrderId.value.trim();
  if (!orderId) {
    ElMessage.warning('请先填写订单号');
    return;
  }
  const reasonErr = validateCorrectionReason(reason.value);
  if (reasonErr) {
    ElMessage.warning(reasonErr);
    return;
  }
  const cleanReason = reason.value.trim();
  const ok = await confirmDanger({
    action: '未付催缴',
    target: `待支付订单 ${orderId}`,
    consequence: '按既有催缴规则发送催付通知（30 分钟冷却内或未绑定微信会如实拒绝，不改订单状态）',
    recoverable: false
  });
  if (!ok) return;
  const clientRequestNo = keyForAction('remind', orderId, 0, cleanReason);
  await runAction(
    'remind',
    () =>
      api.request<OrderCorrectionRow>(AdminEndpoints.orderCorrectionRemind(orderId), 'POST', {
        reason: cleanReason,
        clientRequestNo,
        confirm: true
      }),
    '催缴消息已发出'
  );
}

async function submitBlacklist(): Promise<void> {
  if (actionBusy.value || !canBlacklist.value) return;
  const orderId = targetOrderId.value.trim();
  if (!orderId) {
    ElMessage.warning('请先填写订单号');
    return;
  }
  const reasonErr = validateCorrectionReason(reason.value);
  if (reasonErr) {
    ElMessage.warning(reasonErr);
    return;
  }
  const cleanReason = reason.value.trim();
  const ok = await confirmDanger({
    action: '拉黑用户',
    target: `订单 ${orderId} 的下单用户`,
    consequence: `用户将被加入平台黑名单 ${blacklistDays.value} 天，期间限制相关使用（可在风控黑名单中解除）`,
    recoverable: true
  });
  if (!ok) return;
  const clientRequestNo = keyForAction('blacklist', orderId, 0, cleanReason);
  await runAction(
    'blacklist',
    () =>
      api.request<OrderCorrectionRow>(AdminEndpoints.orderCorrectionBlacklist(orderId), 'POST', {
        reason: cleanReason,
        clientRequestNo,
        confirm: true,
        blacklistDays: blacklistDays.value
      }),
    '用户已拉黑'
  );
}

function goExceptions(orderId: string): void {
  const id = orderId.trim();
  if (!id) return;
  void router.push({
    path: '/exceptions',
    query: { orderId: id, keyword: id, includeArchived: '1' }
  });
}

function rowActions(_row: OrderCorrectionRow): CrudRowAction[] {
  const actions: CrudRowAction[] = [{ key: 'locate', label: '定位本单', icon: Search }];
  if (canOpenExceptions.value) {
    actions.push({
      key: 'exceptions',
      label: '异常处理',
      icon: Warning,
      type: 'warning',
      perm: 'ops:exception:list'
    });
  }
  return actions;
}

function onRowAction(payload: { key: string; row: OrderCorrectionRow }): void {
  if (payload.key === 'locate') {
    targetOrderId.value = payload.row.orderId;
    filterOrderId.value = payload.row.orderId;
    applyFilters();
  } else if (payload.key === 'exceptions') {
    goExceptions(payload.row.orderId);
  }
}
</script>

<style scoped>
.action-buttons {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-2);
}
.action-buttons-col {
  padding-bottom: var(--space-3);
}
</style>
