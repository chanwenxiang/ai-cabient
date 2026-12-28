<script setup lang="ts">
// V326 配套：**供应商月度对账单**（E3，缺口 #8）。
//
//   行业公式（COMPETITOR_BENCHMARK CB-016，勤策 ERP 原文）：
//   期末余额 = 期初余额 + 本期新增应付 − 本期退货冲减 − 本期付款。
//
//   🔴 数据边界：对账基于事件流水（supplier_payable_entry，V326 起）+ 付款流水（supplier_payment）。
//   流水启用月份之前的月份**没有数据**——界面上如实提示「无流水数据」，
//   而不是把 0 当成「余额为 0」（这两种状态的处置完全不同）。
import { computed, ref } from 'vue';
import { ElMessage } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import { useAuthStore } from '@/stores/auth';
import { centsToYuanCsv, yuanText } from '@/utils/display'; // CSV 金额缺失导空串，不用 centsToYuanDigits 默认假 0.00
import { escapeCsvCell } from '@/utils/csv';

interface SupplierOption {
  supplierId: string;
  supplierName: string;
}

interface ReconciliationResult {
  supplierId: string;
  supplierName: string;
  month: string;
  openingCents: number;
  receivedCents: number;
  returnedCents: number;
  paidCents: number;
  closingCents: number;
  ledgerBalanceCents: number;
  mainBalanceCents: number;
  ledgerConsistent: boolean;
}

const auth = useAuthStore();
const canList = computed(() => auth.hasPerm('ops:procurement:list'));

/** 默认查上个自然月：对账惯例是「对上个月的账」，当月账还在滚动。 */
function defaultMonth(): string {
  const d = new Date();
  d.setDate(1);
  d.setMonth(d.getMonth() - 1);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`;
}

const supplierId = ref<string>('');
const suppliers = ref<SupplierOption[]>([]);
const month = ref<string>(defaultMonth());
const result = ref<ReconciliationResult | null>(null);
const loading = ref(false);

const suppliersLoading = ref(false);
async function loadSuppliers() {
  if (!canList.value) return;
  suppliersLoading.value = true;
  try {
    const data = await api.request<{ items: SupplierOption[] }>(
      AdminEndpoints.suppliersListAll,
      'GET'
    );
    suppliers.value = data.items || [];
  } catch (e) {
    // 供应商下拉加载失败须可见提示；下拉不可手输，失败时无法生成对账单（勿假装可手输 ID）
    ElMessage.error(e instanceof Error ? `供应商列表加载失败：${e.message}` : '供应商列表加载失败');
  } finally {
    suppliersLoading.value = false;
  }
}
void loadSuppliers();

/**
 * 生成对账单。
 *
 * 🔴 结果**成功也不清空旧结果之外的状态**——查询失败时保留旧结果并提示，
 * 「接口挂了」和「查无数据」是两回事（照 claim-ledger 的失败不致盲先例）。
 */
let generateSeq = 0;
async function generate() {
  if (loading.value) return;
  if (!supplierId.value || !month.value) {
    ElMessage.warning('请先选择供应商和对账月份');
    return;
  }
  const now = new Date();
  const currentMonth = `${now.getFullYear()}-${String(now.getMonth() + 1).padStart(2, '0')}`;
  if (month.value > currentMonth) {
    ElMessage.warning('对账月份不能是未来月份');
    return;
  }
  const seq = ++generateSeq;
  const reqSupplierId = supplierId.value;
  const reqMonth = month.value;
  loading.value = true;
  try {
    const q = new URLSearchParams({ supplierId: reqSupplierId, month: reqMonth });
    const fresh = await api.request<ReconciliationResult>(
      AdminEndpoints.supplierReconciliation(q),
      'GET'
    );
    if (seq !== generateSeq) return;
    result.value = fresh;
  } catch (e) {
    if (seq !== generateSeq) return;
    ElMessage.error(e instanceof Error ? e.message : '生成对账单失败');
  } finally {
    if (seq === generateSeq) loading.value = false;
  }
}

/** 换供应商/月份后旧对账单即失效：防把上一张单当当前选择导出外发 */
function invalidateResult() {
  generateSeq++;
  loading.value = false;
  result.value = null;
}

const hasAnyData = (r: ReconciliationResult) =>
  r.openingCents !== 0 ||
  r.receivedCents !== 0 ||
  r.returnedCents !== 0 ||
  r.paidCents !== 0 ||
  r.closingCents !== 0;

/**
 * 月份选择器回调。
 *
 * 🔴 el-date-picker 带 `value-format="YYYY-MM"` 时回传的是**字符串**，旧实现按 Date 取
 * `getFullYear()` ⇒ 运行期 TypeError、选择器回弹，运营只能对默认上月出单（拿错月份外发）。
 */
function onMonthChange(v: string | Date | null) {
  if (!v) return;
  invalidateResult();
  if (typeof v === 'string') {
    month.value = v.slice(0, 7);
    return;
  }
  month.value = `${v.getFullYear()}-${String(v.getMonth() + 1).padStart(2, '0')}`;
}

/**
 * CSV 导出：一行对账单 + 交叉验证说明，供与供应商线下核对（一期不做系统内收票登记）。
 *
 * 金额列要**纯数字**（表格软件直接求和/做差），所以走 `centsToYuanDigits` 而不是 `yuanText`：
 * 此前 7 处手写分→元换算是第 4 套换算（负额、精度都与界面口径无关）。
 */
function exportCsv() {
  const r = result.value;
  if (!r) return;
  if (r.supplierId !== supplierId.value || r.month !== month.value) {
    ElMessage.warning('当前选择已变更，请重新生成对账单后再导出');
    return;
  }
  const rows: string[][] = [
    ['供应商月度对账单'],
    ['供应商', r.supplierName, r.supplierId],
    ['对账月份', r.month],
    [],
    ['项目', '金额（元）'],
    ['期初余额', centsToYuanCsv(r.openingCents)],
    ['本期新增应付（收货）', centsToYuanCsv(r.receivedCents)],
    ['本期退货冲减', centsToYuanCsv(r.returnedCents)],
    ['本期付款', centsToYuanCsv(r.paidCents)],
    ['期末余额（应付供应商）', centsToYuanCsv(r.closingCents)],
    [],
    ['流水推算当前余额', centsToYuanCsv(r.ledgerBalanceCents)],
    ['系统应付主表当前余额', centsToYuanCsv(r.mainBalanceCents)],
    ['两套口径一致', r.ledgerConsistent ? '是' : '否（对账单不可信，需先排查）'],
    [],
    ['生成时间', new Date().toISOString()],
    [
      '口径说明',
      '月边界为 Asia/Shanghai 自然月；付款按实际付款时间归月；金额为含税应付口径；与供应商开票数的差异请线下人工核对（系统暂无收票登记）'
    ]
  ];
  // 🔴 2026-11-10 审计 P2-6：原先手写 `"${String(c).replace(/"/g,'""')}"` 拼装，
  // 只做了引号转义、没有中和公式注入——这份 CSV 是**外发给供应商**的，
  // 供应商名等外部字段以 = + - @ 开头时会被 Excel/WPS 当公式执行。
  // 改用共享的 escapeCsvCell（与页面内置导出同一套判据），空行仍保留。
  const csv =
    '\ufeff' + rows.map((row) => row.map((c) => escapeCsvCell(c ?? '')).join(',')).join('\r\n');
  const blob = new Blob([csv], { type: 'text/csv;charset=utf-8' });
  const a = document.createElement('a');
  a.href = URL.createObjectURL(blob);
  a.download = `对账单_${r.supplierId}_${r.month}.csv`;
  a.click();
  URL.revokeObjectURL(a.href);
}
</script>

<template>
  <!-- 🔴 标准页壳 page-card：统一外层。本页此前用裸 div.reconciliation（该类无任何样式定义），
       与待索赔台账/近效期预警同类的「缺一层壳」问题。 -->
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >供应商月度对账单<HelpTip
                content="期初 + 本期新增应付 − 本期退货冲减 − 本期付款 = 期末。只读聚合，不动任何资金。"
                aria-label="供应商月度对账单说明"
            /></span>
          </div>
        </div>
      </div>
    </template>

    <el-card shadow="never" style="margin-bottom: 12px">
      <el-form :inline="true" :model="{}" data-testid="recon-filter">
        <el-form-item label="供应商">
          <el-select
            v-model="supplierId"
            v-loading="suppliersLoading"
            filterable
            placeholder="选择供应商"
            style="width: 260px"
            data-testid="recon-supplier"
            @change="invalidateResult"
          >
            <el-option
              v-for="s in suppliers"
              :key="s.supplierId"
              :label="`${s.supplierName}（${s.supplierId}）`"
              :value="s.supplierId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="对账月份">
          <el-date-picker
            :model-value="month"
            type="month"
            placeholder="选择月份"
            value-format="YYYY-MM"
            data-testid="recon-month"
            @update:model-value="onMonthChange"
          />
        </el-form-item>
        <el-form-item>
          <el-button
            v-if="canList"
            type="primary"
            :loading="loading"
            data-testid="recon-generate"
            @click="generate"
            >生成对账单</el-button
          >
          <el-button v-if="canList && result" data-testid="recon-export" @click="exportCsv"
            >导出 CSV</el-button
          >
        </el-form-item>
      </el-form>
    </el-card>

    <template v-if="result">
      <!-- 🔴 流水与主表不一致 ⇒ 对账单整体不可信，必须先排查（有人绕过 Service 改库/有未登记事件）。
           这个红条比对账数字本身更重要——数字错了会传染到每一次与供应商的核对。 -->
      <el-alert
        v-if="!result.ledgerConsistent"
        type="error"
        :closable="false"
        show-icon
        data-testid="recon-inconsistent"
        title="🔴 流水推算余额与应付主表余额不一致 —— 对账单不可信。可能原因：绕过系统直改数据库、或有未走标准入口的账务变更。请先排查，不要用这张单对外核对。"
        style="margin-bottom: 12px"
      />

      <el-alert
        v-else-if="!hasAnyData(result)"
        type="warning"
        :closable="false"
        show-icon
        data-testid="recon-empty"
        title="该月份无流水数据。对账流水自 2026-10 起记录，更早的月份无法生成对账单 —— 这是「没数据」，不代表当月余额为 0。"
        style="margin-bottom: 12px"
      />

      <!-- 🔴 对账单是**单行结果**，用 el-descriptions 只读范式（同 claim-summary 先例），
           不套 CrudTable（服务端分页表格的收敛形态，套过来是假分页）；也不写裸 table（门禁只减不增）。 -->
      <el-card shadow="never">
        <template #header>
          <span
            >{{ result.supplierName }}（{{ result.supplierId }}）·
            {{ result.month }} 月度对账单</span
          >
        </template>
        <el-descriptions :column="1" border data-testid="recon-result">
          <el-descriptions-item label="期初余额">
            <b>{{ yuanText(result.openingCents) }}</b>
          </el-descriptions-item>
          <el-descriptions-item label="本期新增应付（收货累加）">
            <b>{{ yuanText(result.receivedCents) }}</b>
          </el-descriptions-item>
          <el-descriptions-item label="本期退货冲减">
            <b>{{ yuanText(result.returnedCents) }}</b>
          </el-descriptions-item>
          <el-descriptions-item label="本期付款">
            <b>{{ yuanText(result.paidCents) }}</b>
          </el-descriptions-item>
          <el-descriptions-item label="期末余额（尚应付供应商）">
            <b style="font-size: 1.15em">{{ yuanText(result.closingCents) }}</b>
          </el-descriptions-item>
          <el-descriptions-item label="交叉验证">
            <el-tag v-if="result.ledgerConsistent" type="success" size="small">
              流水与主表一致（{{ yuanText(result.ledgerBalanceCents) }}）
            </el-tag>
            <el-tag v-else type="danger" size="small">不一致，见顶部红条</el-tag>
          </el-descriptions-item>
        </el-descriptions>
        <div style="margin-top: 8px">
          开票差异<HelpTip
            content="与供应商开票数的差异请线下人工核对（CSV 可导出）；系统内收票登记为二期范围。"
            aria-label="开票差异说明"
          />
        </div>
      </el-card>
    </template>
    <el-empty v-else-if="canList" description="选择供应商与月份后生成对账单" />
    <el-empty v-else description="无「采购查看」权限" />
  </el-card>
</template>

<style scoped>
.hint {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
</style>
