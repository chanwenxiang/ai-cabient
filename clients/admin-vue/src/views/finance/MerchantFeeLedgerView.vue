<template>
  <div class="fee-ledger-page">
    <el-card class="page-card" shadow="never">
      <template #header>
        <div class="page-card-head">
          <div class="page-card-head__meta">
            <div class="page-card-head__title">
              <span class="title"
                >商户费率台账<HelpTip
                  content="口径（2026-10-16 拍板）：每日 00:20 从商户钱包真扣周期费用（租金=月额 ÷ 当月天数、流量费=分/天且不分租赁/买断），扣款成功后才写这一行并直接记「已结清」。费用为 0 或未配置的柜机不扣钱也不写行；只有「未结清 PENDING」才计入欠费催缴，未结清里最老一行满 7 天（系统参数 merchant.overdue.lock_days）锁柜，结清自动复机。"
                  aria-label="商户费率台账口径"
              /></span>
              <span class="hint">周期费用日扣流水 · 未结清计入欠费催缴与锁柜</span>
            </div>
          </div>
        </div>
      </template>
      <CrudTable
        :table="crud"
        row-key="ledgerId"
        sort-field-label="台账编号"
        selectable
        :csv="csvOptions"
        :actions="rowActions"
        actions-test-id="fee-ledger"
        :empty-text="filterKeyword.trim() ? '无匹配台账，请调整关键词' : '暂无费用台账'"
        @action="onRowAction"
      >
        <template #toolbar>
          <el-input
            v-model="filterKeyword"
            clearable
            placeholder="台账编号 / 商户编号或名称 / 柜机编号"
            style="width: 280px"
            @keyup.enter="applyFilters"
            @clear="applyFilters"
          />
          <el-select
            v-model="filterStatus"
            placeholder="状态（空=全部）"
            clearable
            style="width: 150px"
          >
            <el-option label="未结清 PENDING" value="PENDING" />
            <el-option label="已结清 SETTLED" value="SETTLED" />
            <el-option label="已撤销 VOIDED" value="VOIDED" />
          </el-select>
          <el-select
            v-model="filterFeeType"
            placeholder="费用类型（空=全部）"
            clearable
            style="width: 150px"
          >
            <el-option label="租金 REN" value="REN" />
            <el-option label="流量费 DATA" value="DATA" />
          </el-select>
          <el-button type="primary" @click="applyFilters">查询</el-button>
          <el-button @click="resetFilters">重置</el-button>
          <el-button
            v-hasPermi="['ops:merchant-withdraw:adjust']"
            type="warning"
            @click="openRerun"
          >
            按日期重跑日扣
          </el-button>
        </template>
        <el-table-column prop="ledgerId" label="台账编号" width="100" />
        <el-table-column label="商户" width="180">
          <template #default="{ row }">{{ row.merchantName || row.merchantId }}</template>
        </el-table-column>
        <el-table-column label="柜机" width="160">
          <template #default="{ row }">{{ row.deviceName || row.deviceId || '商户级' }}</template>
        </el-table-column>
        <el-table-column prop="feeDate" label="费用日期" width="120" />
        <el-table-column label="费用类型" width="110">
          <template #default="{ row }">{{ feeTypeText(row.feeType) }}</template>
        </el-table-column>
        <el-table-column
          label="金额（元）"
          width="110"
          class-name="col-money"
          label-class-name="col-money"
        >
          <template #default="{ row }">{{ yuan(row.amountCents) }}</template>
        </el-table-column>
        <el-table-column label="状态" width="100">
          <template #default="{ row }">
            <el-tag :type="feeStatusTagType(row.status)" size="small">
              {{ feeStatusLabel(row.status) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="结清时间" width="160">
          <template #default="{ row }">{{
            row.settledAt
              ? formatDateTime(row.settledAt)
              : row.status === 'VOIDED'
                ? '已撤销'
                : '未结清'
          }}</template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" min-width="180">
          <template #default="{ row }">{{ row.remark || '暂无备注' }}</template>
        </el-table-column>
      </CrudTable>
    </el-card>

    <el-dialog v-model="rerunVisible" title="按日期重跑周期费用日扣" width="480px">
      <el-form label-width="110px">
        <el-form-item label="费用日期" required>
          <el-date-picker
            v-model="rerunDate"
            type="date"
            value-format="YYYY-MM-DD"
            :clearable="false"
            style="width: 100%"
          />
        </el-form-item>
      </el-form>
      <el-alert
        type="warning"
        :closable="false"
        show-icon
        title="幂等只补「那天没扣成」的商户：已扣过的不会重扣，也不会追平当天改过的费率差额（要纠历史费率请走钱包调整 + 台账备注）。日期只能选昨天及更早、回溯 92 天内。"
      />
      <template #footer>
        <el-button @click="rerunVisible = false">取消</el-button>
        <el-button type="primary" :loading="rerunLoading" @click="submitRerun">重跑日扣</el-button>
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { yuanText as yuan, centsToYuanCsv } from '@/utils/display';
import { ref } from 'vue';
import { useRoute } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Check, CircleClose } from '@element-plus/icons-vue';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudRowAction, type CrudCsvOptions } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { canVoidMerchantFeeLedger } from '@/utils/void-entries';

interface MerchantFeeLedgerRow {
  ledgerId: number;
  merchantId: string;
  merchantName?: string | null;
  deviceId?: string | null;
  deviceName?: string | null;
  feeDate: string;
  feeType: string;
  amountCents: number;
  status: string;
  settledAt: string | null;
  remark: string | null;
}

const route = useRoute();
// 深链 keyword/merchantId 落入关键词框并真正筛选（跳当前记录）
const filterKeyword = ref(
  typeof route.query.keyword === 'string'
    ? route.query.keyword
    : typeof route.query.merchantId === 'string'
      ? route.query.merchantId
      : ''
);
const filterStatus = ref(typeof route.query.status === 'string' ? route.query.status : '');
const filterFeeType = ref('');

function feeTypeText(t: string): string {
  return t === 'REN' ? '租金' : t === 'DATA' ? '流量费' : t;
}

// 服务端分页 + 服务端排序（ledgerId，跨页一致；local 只排当前页）。
const crud = useCrudTable<MerchantFeeLedgerRow>({
  rowKey: (r) => r.ledgerId,
  sort: { prop: 'ledgerId', mode: 'server', defaultDir: 'desc' },
  fetchPage: async (params) => {
    const q = new URLSearchParams();
    if (filterKeyword.value.trim()) q.set('keyword', filterKeyword.value.trim());
    if (filterStatus.value) q.set('status', filterStatus.value);
    if (filterFeeType.value) q.set('feeType', filterFeeType.value);
    q.set('page', String(params.page));
    q.set('size', String(params.size));
    if (params.sortDir) q.set('sortDir', params.sortDir);
    const r = await api.request<{ items: MerchantFeeLedgerRow[]; total: number }>(
      `${AdminEndpoints.merchantFeeLedgers}?${q.toString()}`,
      'GET'
    );
    return { items: r.items || [], total: r.total ?? 0 };
  }
});

function applyFilters(): void {
  void crud.load({ resetPage: true });
}
function resetFilters(): void {
  filterKeyword.value = '';
  filterStatus.value = '';
  filterFeeType.value = '';
  applyFilters();
}

// 商户费率台账导出：列序对齐界面；结清时间为空记空串（界面显示「—」）。
const csvOptions: CrudCsvOptions = {
  filePrefix: '商户费率台账',
  exportPerm: 'ops:finance:export',
  headers: [
    '台账编号',
    '商户',
    '柜机',
    '费用日期',
    '费用类型',
    '金额（元）',
    '状态',
    '结清时间',
    '备注'
  ],
  toRows: (rows) =>
    rows.map((r) => [
      r.ledgerId,
      r.merchantName || r.merchantId,
      r.deviceName || r.deviceId || '商户级',
      r.feeDate,
      feeTypeText(r.feeType),
      centsToYuanCsv(r.amountCents),
      feeStatusLabel(r.status),
      r.settledAt ? formatDateTime(r.settledAt) : '',
      r.remark || ''
    ])
};

function feeStatusLabel(status: string): string {
  if (status === 'SETTLED') return '已结清';
  if (status === 'VOIDED') return '已撤销';
  if (status === 'PENDING') return '未结清';
  return status || '未知状态';
}

function feeStatusTagType(status: string): string {
  if (status === 'SETTLED') return 'success';
  if (status === 'VOIDED') return 'info';
  return 'warning';
}

function rowActions(row: MerchantFeeLedgerRow): CrudRowAction[] {
  // 批次2：仅 PENDING 可结清/撤销；SETTLED 已收款凭证、VOIDED 已撤销均无动作
  if (!canVoidMerchantFeeLedger(row.status)) return [];
  return [
    { key: 'settle', label: '标记结清', icon: Check, perm: 'ops:merchant-withdraw:adjust' },
    {
      key: 'void',
      label: '撤销台账',
      icon: CircleClose,
      type: 'danger',
      perm: 'ops:merchant-withdraw:adjust'
    }
  ];
}

async function onRowAction(payload: { key: string; row: MerchantFeeLedgerRow }): Promise<void> {
  if (payload.key === 'void') {
    await voidLedger(payload.row);
    return;
  }
  if (payload.key !== 'settle') return;
  let remark = '线下收款结清';
  try {
    const input = await ElMessageBox.prompt(
      `结清 ${payload.row.merchantId} 的${feeTypeText(payload.row.feeType)}（${payload.row.feeDate}，${yuan(payload.row.amountCents)}）。请填写依据（谁收的款/转账流水号）。`,
      '标记结清',
      {
        inputValue: remark,
        inputValidator: (v: string) =>
          v && v.trim() ? (v.trim().length <= 200 ? true : '依据不能超过 200 字') : '必须填写依据'
      }
    );
    remark = (input.value || remark).trim();
  } catch (e) {
    if (isUserDismiss(e)) return;
    ElMessage.error(errorMessage(e, '弹窗不可用，已取消'));
    return;
  }
  // 原先裸 await 无 try/catch：结清失败时既无提示也不刷新列表（P1-5）。
  try {
    await api.request(AdminEndpoints.merchantFeeLedgerSettle(payload.row.ledgerId, remark), 'POST');
    ElMessage.success('已标记结清；若该商户欠费清零，费用欠缴锁柜机会自动解除');
    await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '标记结清失败'));
  }
}

async function voidLedger(row: MerchantFeeLedgerRow): Promise<void> {
  let reason = '';
  try {
    const input = await ElMessageBox.prompt(
      `撤销 ${row.merchantId} 的${feeTypeText(row.feeType)}（${row.feeDate}，${yuan(row.amountCents)}）。撤销后该行不再计入欠费，理由必填并留审计。`,
      '撤销费用台账',
      {
        type: 'warning',
        inputType: 'textarea',
        inputPlaceholder: '撤销理由（必填，如误录/重复扣费）',
        inputValidator: (v: string) =>
          v && v.trim()
            ? v.trim().length <= 200
              ? true
              : '撤销理由不能超过 200 字'
            : '撤销理由必填',
        confirmButtonText: '确认撤销',
        cancelButtonText: '取消'
      }
    );
    reason = (input.value || '').trim();
  } catch (e) {
    if (isUserDismiss(e)) return;
    ElMessage.error(errorMessage(e, '弹窗不可用，已取消'));
    return;
  }
  if (!reason) return;
  try {
    await api.request(AdminEndpoints.merchantFeeLedgerVoid(row.ledgerId), 'POST', { reason });
    ElMessage.success('台账已撤销');
    await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '撤销失败'));
  }
}

const rerunVisible = ref(false);
const rerunLoading = ref(false);
const rerunDate = ref(yesterday());

function yesterday(): string {
  const d = new Date();
  d.setDate(d.getDate() - 1);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(d.getDate()).padStart(2, '0')}`;
}

function openRerun(): void {
  rerunVisible.value = true;
}

async function submitRerun(): Promise<void> {
  if (!rerunDate.value) {
    ElMessage.warning('请选择费用日期');
    return;
  }
  rerunLoading.value = true;
  try {
    const res = await api.request<{ chargedCents?: number; note?: string }>(
      AdminEndpoints.merchantFeeLedgerRerun(rerunDate.value),
      'POST'
    );
    ElMessage.success(
      `${rerunDate.value} 重跑完成，本轮实扣 ${yuan(res?.chargedCents)}（幂等，已扣过的不重扣）`
    );
    rerunVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '重跑失败'));
  } finally {
    rerunLoading.value = false;
  }
}
</script>

<style scoped>
.tip {
  margin-top: var(--space-3);
}
</style>
