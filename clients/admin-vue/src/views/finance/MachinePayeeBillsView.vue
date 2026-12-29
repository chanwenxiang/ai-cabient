<template>
  <div class="machine-bills-page">
    <el-card class="page-card" shadow="never">
      <template #header>
        <div class="page-card-head">
          <div class="page-card-head__meta">
            <div class="page-card-head__title">
              <span class="title"
                >机器账单<HelpTip
                  content="柜机费用月度账单与结清管理 · 手动出账 · 费用配置"
                  aria-label="机器账单说明"
              /></span>
            </div>
          </div>
        </div>
      </template>
      <el-tabs
        v-model="activeTab"
        @tab-change="(t: string | number) => t === 'config' && loadDeviceOptions()"
      >
        <!-- 月度账单（CrudTable 统一壳：分页/排序/刷新/空态内建） -->
        <el-tab-pane label="月度账单" name="bills">
          <CrudTable
            :table="crud"
            row-key="billId"
            sort-field-label="账单编号"
            selectable
            :csv="csvOptions"
            :actions="rowActions"
            actions-test-id="machine-bill"
            :empty-text="
              filterKeyword.trim()
                ? `没有匹配「${filterKeyword.trim()}」的机器账单`
                : '暂无机器账单'
            "
            @action="onRowAction"
          >
            <template #toolbar>
              <el-date-picker
                v-model="filterMonth"
                type="month"
                value-format="YYYY-MM"
                placeholder="账期（空=全部）"
                clearable
              />
              <el-select
                v-model="filterStatus"
                placeholder="状态（空=全部）"
                clearable
                style="width: 140px"
              >
                <el-option label="未结清" value="PENDING" />
                <el-option label="已结清" value="SETTLED" />
                <el-option label="已作废" value="VOID" />
              </el-select>
              <el-input
                v-model="filterKeyword"
                clearable
                placeholder="账单编号 / 柜机 / 收款人 / 手机 / 凭证号"
                data-testid="machine-bill-keyword-filter"
                style="width: 300px"
                @keyup.enter="applyFilters"
                @clear="applyFilters"
              />
              <el-button type="primary" @click="applyFilters">查询</el-button>
              <el-button v-hasPermi="['ops:device:edit']" type="warning" @click="openGenerate"
                >手动出账</el-button
              >
            </template>
            <el-table-column prop="billId" label="账单编号" width="100" />
            <el-table-column prop="billMonth" label="账期" width="100" />
            <el-table-column prop="deviceId" label="柜机" width="140" />
            <el-table-column label="费用类型" width="110">
              <template #default="{ row }">{{ feeTypeText(row.feeType) }}</template>
            </el-table-column>
            <el-table-column
              label="金额（元）"
              width="120"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }">{{ yuan(row.amountCents) }}</template>
            </el-table-column>
            <el-table-column
              label="分成基数 GMV（元）"
              width="150"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }">{{
                row.gmvCents == null ? '—' : yuan(row.gmvCents)
              }}</template>
            </el-table-column>
            <el-table-column prop="payeeName" label="收款人（场地方）" width="130" />
            <el-table-column label="电话" width="130">
              <template #default="{ row }">{{
                maskPhoneDisplay(row.payeePhone) || '暂无'
              }}</template>
            </el-table-column>
            <el-table-column label="付款凭证" min-width="140">
              <template #default="{ row }">{{ row.voucherNo || '—' }}</template>
            </el-table-column>
            <el-table-column label="实际付款时间" min-width="170">
              <template #default="{ row }">{{
                row.paidAt ? formatDateTime(row.paidAt) : '—'
              }}</template>
            </el-table-column>
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag
                  :type="
                    row.status === 'SETTLED'
                      ? 'success'
                      : row.status === 'VOID'
                        ? 'info'
                        : 'warning'
                  "
                  size="small"
                >
                  {{ billStatusText(row.status) }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column prop="remark" label="备注" min-width="120" />
          </CrudTable>
        </el-tab-pane>

        <!-- 点位费用配置 -->
        <el-tab-pane label="点位费用配置" name="config">
          <div class="toolbar">
            <el-select
              v-model="configDeviceId"
              filterable
              clearable
              allow-create
              default-first-option
              :loading="deviceOptionsLoading"
              placeholder="选择柜机（EG+12 位数字）"
              style="width: 260px"
              @change="(v: string) => (v ? loadConfig() : clearConfig())"
            >
              <el-option
                v-for="d in deviceOptions"
                :key="d.deviceId"
                :label="`${d.deviceName || d.deviceId}（${d.deviceId}）`"
                :value="d.deviceId"
              />
            </el-select>
            <el-button type="primary" :loading="configLoading" @click="loadConfig"
              >查询配置</el-button
            >
            <HelpTip
              content="费用项随时可改，只影响后续账期；场地方不是系统用户，收款人为文本快照，线下结算。"
              aria-label="费用配置口径"
            />
          </div>
          <el-form v-if="configLoaded" label-width="160px" style="max-width: 560px">
            <el-form-item label="柜机 deviceId">
              <el-input v-model="configForm.deviceId" disabled />
            </el-form-item>
            <el-form-item label="电费类型">
              <el-select v-model="configForm.electricType" style="width: 200px">
                <el-option label="无电费" value="NONE" />
                <el-option label="固定月额" value="FIXED" />
              </el-select>
            </el-form-item>
            <el-form-item label="月电费（元）">
              <el-input-number
                v-model="configElectricYuan"
                :min="0"
                :precision="2"
                controls-position="right"
              />
            </el-form-item>
            <el-form-item label="客情说明（送水/其他）">
              <el-input v-model="configForm.welfareInfo" maxlength="200" />
            </el-form-item>
            <el-form-item label="场地方销售分成（bps）">
              <el-input-number
                v-model="configForm.shareBps"
                :min="0"
                :max="10000"
                controls-position="right"
              />
              <span class="hint">{{ (configForm.shareBps / 100).toFixed(2) }}%</span>
            </el-form-item>
            <el-form-item label="收款人姓名" required>
              <el-input v-model="configForm.payeeName" maxlength="64" />
            </el-form-item>
            <el-form-item label="收款人电话">
              <el-input v-model="configForm.payeePhone" maxlength="20" />
            </el-form-item>
            <el-form-item label="启用">
              <el-switch v-model="configEnabled" />
            </el-form-item>
            <el-form-item>
              <el-button
                v-hasPermi="['ops:device:edit']"
                type="primary"
                :loading="configSaving"
                @click="saveConfig"
                >保存配置</el-button
              >
            </el-form-item>
          </el-form>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 线下付款登记 -->
    <el-dialog v-model="settleDialogVisible" title="登记线下付款并结清" width="620px">
      <el-form label-width="110px">
        <el-form-item label="账单"
          >{{ settleTarget?.billMonth }} ·
          {{ feeTypeText(settleTarget?.feeType || '') }}</el-form-item
        >
        <el-form-item label="应付金额">{{ yuan(settleTarget?.amountCents) }}</el-form-item>
        <SettlementPayeePicker
          :model-value="settleSelection"
          :categories="['SITE', 'OPERATOR']"
          :device-id="settleTarget?.deviceId"
          @update:model-value="settleSelection = $event"
        />
        <el-form-item label="付款凭证号" required>
          <el-input
            v-model="settleForm.voucherNo"
            maxlength="128"
            placeholder="银行流水号/转账凭证号"
          />
        </el-form-item>
        <el-form-item label="实际付款时间" required>
          <el-date-picker
            v-model="settleForm.paidAt"
            type="datetime"
            value-format="YYYY-MM-DDTHH:mm"
            style="width: 100%"
          />
        </el-form-item>
        <el-form-item label="备注"
          ><el-input v-model="settleForm.remark" type="textarea" :rows="2" maxlength="500"
        /></el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="settleDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="settleSaving" @click="submitSettle"
          >确认登记并结清</el-button
        >
      </template>
    </el-dialog>

    <!-- 手动出账 -->
    <el-dialog v-model="generateDialogVisible" title="手动出账" width="420px">
      <el-form label-width="120px">
        <el-form-item label="账期（出上月账）" required>
          <el-date-picker
            v-model="generateMonth"
            type="month"
            value-format="YYYY-MM"
            :clearable="false"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="generateSaving" @click="generateDialogVisible = false"
          >取消</el-button
        >
        <el-button type="primary" :loading="generateSaving" @click="submitGenerate"
          >出账（幂等，可重跑）</el-button
        >
      </template>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { yuanText as yuan, centsToYuanNumber, centsToYuanCsv, yuanToCents } from '@/utils/display';
import { isMaskedDisplayValue, maskPhoneDisplay } from '@/utils/phone-mask';
import { computed, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Check, CircleClose } from '@element-plus/icons-vue';
import { api } from '@/api/client';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudRowAction, type CrudCsvOptions } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { canVoidMachinePayeeBill } from '@/utils/void-entries';
import SettlementPayeePicker from '@/components/SettlementPayeePicker.vue';
import { formatDateTime } from '@aicabinet/shared-uni/format';

interface MachinePayeeBill {
  billId: number;
  deviceId: string;
  billMonth: string;
  feeType: string;
  amountCents: number;
  gmvCents: number | null;
  payeeName: string;
  payeePhone: string | null;
  status: string;
  voucherNo?: string | null;
  paidAt?: string | null;
  settledBy?: number | null;
  paymentRemark?: string | null;
  remark: string | null;
}
interface MachinePositionConfig {
  deviceId: string;
  electricType: string;
  electricAmountCents: number;
  welfareInfo: string | null;
  shareBps: number;
  payeeName: string;
  payeePhone: string | null;
  enabled: number;
}

const activeTab = ref('bills');
const filterMonth = ref<string | null>(null);
const filterStatus = ref<string | null>(null);
/** 月度账单关键词（后端 keyword，与账期/状态/数据范围取交集）。 */
const filterKeyword = ref('');

function feeTypeText(t: string): string {
  // lane B：未知费用类型不得把英文码直接露出。
  return t === 'ELECTRIC' ? '电费' : t === 'SHARE' ? '销售分成' : '其他费用';
}

function billStatusText(status: string): string {
  // lane B：未知状态不得冒充「未结清」（会诱导重复结清）。
  return status === 'SETTLED'
    ? '已结清'
    : status === 'VOID'
      ? '已作废'
      : status === 'PENDING'
        ? '未结清'
        : '未知状态';
}

// 列表状态机统一交给 CrudTable（防回潮门禁：新页面禁裸 el-table）。
// 服务端分页（billId 降序），不再全量拉回切片。
const crud = useCrudTable<MachinePayeeBill>({
  rowKey: (r) => r.billId,
  sort: { prop: 'billId', mode: 'local', defaultDir: 'desc' },
  fetchPage: async (params) => {
    const q = new URLSearchParams();
    if (filterMonth.value) q.set('billMonth', filterMonth.value);
    if (filterStatus.value) q.set('status', filterStatus.value);
    if (filterKeyword.value.trim()) q.set('keyword', filterKeyword.value.trim());
    q.set('page', String(params.page));
    q.set('size', String(params.size));
    const r = await api.request<{ items: MachinePayeeBill[]; total: number }>(
      `${AdminEndpoints.machinePayeeBills}?${q.toString()}`,
      'GET'
    );
    return { items: r.items || [], total: r.total ?? 0 };
  }
});

function applyFilters(): void {
  void crud.load({ resetPage: true });
}

// 月度账单导出：列序对齐界面；GMV 为空记空串（界面显示「—」）。
const csvOptions: CrudCsvOptions = {
  filePrefix: '机器账单',
  exportPerm: 'ops:finance:export',
  headers: [
    '账单编号',
    '账期',
    '柜机',
    '费用类型',
    '金额（元）',
    '分成基数 GMV（元）',
    '收款人（场地方）',
    '电话',
    '付款凭证',
    '实际付款时间',
    '状态',
    '备注'
  ],
  toRows: (rows) =>
    rows.map((r) => [
      r.billId,
      r.billMonth,
      r.deviceId,
      feeTypeText(r.feeType),
      centsToYuanCsv(r.amountCents),
      centsToYuanCsv(r.gmvCents),
      r.payeeName || '',
      maskPhoneDisplay(r.payeePhone),
      r.voucherNo || '',
      r.paidAt ? formatDateTime(r.paidAt) : '',
      billStatusText(r.status),
      r.remark || ''
    ])
};

function rowActions(row: MachinePayeeBill): CrudRowAction[] {
  // 仅未结清可结清/作废；已结清（终态）与已作废不再展示动作（此前 VOID 误露「标记结清」）
  if (!canVoidMachinePayeeBill(row.status)) return [];
  return [
    { key: 'settle', label: '标记结清', icon: Check, perm: 'ops:device:edit' },
    { key: 'void', label: '作废', icon: CircleClose, type: 'danger', perm: 'ops:device:edit' }
  ];
}

async function voidBill(row: MachinePayeeBill): Promise<void> {
  try {
    const { value } = await ElMessageBox.prompt(
      `作废后该笔应付不再计入对账（重新出账会按当前配置重算并复活同一行）：柜机 ${row.deviceId}｜账期 ${row.billMonth}｜${feeTypeText(row.feeType)} ${yuan(row.amountCents)} 元｜收款人 ${row.payeeName || '—'}。请输入作废理由`,
      '作废机器账单',
      {
        inputValidator: (v: string) =>
          (v.trim().length > 0 && v.trim().length <= 200) || '作废理由必填且不超过 200 字',
        inputErrorMessage: '作废理由不能为空',
        confirmButtonText: '确认作废',
        cancelButtonText: '取消'
      }
    );
    await api.request(AdminEndpoints.machinePayeeBillVoid(row.billId, value.trim()), 'POST');
    ElMessage.success('已作废');
    await crud.load();
  } catch (e) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '作废失败'));
  }
}

async function onRowAction(payload: { key: string; row: MachinePayeeBill }): Promise<void> {
  if (payload.key === 'void') {
    await voidBill(payload.row);
    return;
  }
  if (payload.key !== 'settle') return;
  settleTarget.value = payload.row;
  settleSelection.value = { payeeId: null, payeeAccountId: null };
  const now = new Date();
  settleForm.value = {
    voucherNo: '',
    paidAt: new Date(now.getTime() - now.getTimezoneOffset() * 60000).toISOString().slice(0, 16),
    remark: ''
  };
  settleDialogVisible.value = true;
}

const settleDialogVisible = ref(false);
const settleSaving = ref(false);
const settleTarget = ref<MachinePayeeBill | null>(null);
const settleSelection = ref<{ payeeId: number | null; payeeAccountId: number | null }>({
  payeeId: null,
  payeeAccountId: null
});
const settleForm = ref({ voucherNo: '', paidAt: '', remark: '' });

async function submitSettle(): Promise<void> {
  if (settleSaving.value || !settleTarget.value) return;
  if (!settleSelection.value.payeeId || !settleSelection.value.payeeAccountId) {
    ElMessage.warning('请选择收款方与收款账户');
    return;
  }
  if (!settleForm.value.voucherNo.trim()) {
    ElMessage.warning('请填写付款凭证号');
    return;
  }
  if (!settleForm.value.paidAt) {
    ElMessage.warning('请选择实际付款时间');
    return;
  }
  settleSaving.value = true;
  try {
    await api.request(AdminEndpoints.machinePayeeBillSettle(settleTarget.value.billId), 'POST', {
      payeeId: settleSelection.value.payeeId,
      payeeAccountId: settleSelection.value.payeeAccountId,
      voucherNo: settleForm.value.voucherNo.trim(),
      paidAt: new Date(settleForm.value.paidAt).toISOString(),
      remark: settleForm.value.remark.trim() || null
    });
    ElMessage.success('线下付款已登记并结清');
    settleDialogVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '登记并结清失败'));
  } finally {
    settleSaving.value = false;
  }
}

const generateDialogVisible = ref(false);
// §12 #95：出账按钮此前无 loading，双击＝两次 POST（幂等能兜住重复账单，
// 但第二次会覆盖首次的提示条数，运营分不清「跑了几条」）。在途锁住按钮。
const generateSaving = ref(false);
// 出账=出「上月」账：默认上个月（与每月 1 日自动任务同口径）
const generateMonth = ref(upperMonth());

function upperMonth(): string {
  const d = new Date();
  d.setDate(1);
  d.setMonth(d.getMonth() - 1);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`;
}

function openGenerate(): void {
  generateDialogVisible.value = true;
}

async function submitGenerate(): Promise<void> {
  if (!generateMonth.value || generateSaving.value) return;
  generateSaving.value = true;
  try {
    const n = await api.request<number>(
      AdminEndpoints.machinePayeeBillGenerate(generateMonth.value),
      'POST'
    );
    ElMessage.success(`出账已执行，新增 ${n} 条（已出账不重复；与预期不符请核对列表后重跑补缺）`);
    generateDialogVisible.value = false;
    filterMonth.value = generateMonth.value;
    await applyFilters();
  } catch (e) {
    ElMessage.error(errorMessage(e, '出账失败，请重试'));
  } finally {
    generateSaving.value = false;
  }
}

const configDeviceId = ref('');
const configLoaded = ref(false);
const configLoading = ref(false);
/** 柜机下拉（devicesOptions size=200，同 SettlementPayeesView 先例）；失败时 allow-create 手输兜底 */
const deviceOptions = ref<{ deviceId: string; deviceName?: string }[]>([]);
const deviceOptionsLoading = ref(false);
const deviceCatalogLoaded = ref(false);
async function loadDeviceOptions() {
  if (deviceCatalogLoaded.value) return;
  deviceOptionsLoading.value = true;
  try {
    const data = await api.request<
      | { items?: { deviceId: string; deviceName?: string }[] }
      | { deviceId: string; deviceName?: string }[]
    >(AdminEndpoints.devicesOptions, 'GET');
    deviceOptions.value = Array.isArray(data) ? data : data.items || [];
    deviceCatalogLoaded.value = true;
  } catch {
    // 目录拉取失败不阻塞配置查询：el-select allow-create 仍可手输柜机编号
  } finally {
    deviceOptionsLoading.value = false;
  }
}
const configForm = ref<MachinePositionConfig>(emptyConfig(''));
const configEnabled = ref(true);
// §12 #95：保存配置此前无 loading —— 分账 bps 是「钱怎么分」的参数，
// 双击就写两次（第二次覆盖第一次，时序上还可能是旧值后到）。在途锁住按钮 + 函数入口守卫。
const configSaving = ref(false);
const configElectricYuan = computed({
  get: () => centsToYuanNumber(configForm.value.electricAmountCents),
  set: (v: number) => {
    configForm.value.electricAmountCents = yuanToCents(v ?? 0) ?? 0;
  }
});

function emptyConfig(deviceId: string): MachinePositionConfig {
  return {
    deviceId,
    electricType: 'NONE',
    electricAmountCents: 0,
    welfareInfo: '',
    shareBps: 0,
    payeeName: '',
    payeePhone: '',
    enabled: 1
  };
}

let configLoadSeq = 0;
async function loadConfig(): Promise<void> {
  const deviceId = (configDeviceId.value ?? '').trim();
  if (!deviceId) {
    ElMessage.warning('请输入柜机 deviceId');
    return;
  }
  // R3-A-R3-2（A7 同族）：输入框 Enter 不受按钮 loading 拦截，在途可并发 ——
  // 用 seq 守卫，晚到的旧响应不得覆盖表单（否则保存会把 A 柜配置写进 B 柜）。
  // 🔴 2026-12-10 审查 P2：原「在途直接 return」会让**切换柜机**时新请求被丢弃，
  // A 的响应照样落地 ⇒ 下拉显示 B 柜、表单却是 A 柜配置，随后保存会再写一次 A。
  // 改为纯 seq 守卫，并在请求开始就把表单置为「未加载」，避免 B 加载期间显示 A 的残值。
  const seq = ++configLoadSeq;
  configLoaded.value = false;
  // 🔴 2026-11-10 审计 P1-5：查询失败时原实现既不提示也不清表单，
  // configLoaded 保持上次的 true ⇒ 表单继续显示**上一台柜机**的分账比例与收款人，
  // 运营照此保存会把这套配置写到当前这台柜（错设备写账）。
  configLoading.value = true;
  try {
    const cfg = await api.request<MachinePositionConfig | null>(
      AdminEndpoints.machinePayeeBillConfig(deviceId),
      'GET'
    );
    if (seq !== configLoadSeq) return;
    configForm.value = cfg ?? emptyConfig(deviceId);
    if (!cfg) configForm.value.deviceId = deviceId;
    configEnabled.value = (configForm.value.enabled ?? 1) === 1;
    configLoaded.value = true;
  } catch (e) {
    if (seq !== configLoadSeq) return;
    // 失败即回到「未加载」：表单不渲染、保存按钮不可用，绝不留上一台柜的残值
    configForm.value = emptyConfig(deviceId);
    configEnabled.value = true;
    configLoaded.value = false;
    ElMessage.error(errorMessage(e, '柜机配置加载失败，请重试'));
  } finally {
    if (seq === configLoadSeq) configLoading.value = false;
  }
}

function clearConfig(): void {
  configLoadSeq += 1;
  configLoaded.value = false;
  configForm.value = emptyConfig('');
  configEnabled.value = true;
}

async function saveConfig(): Promise<void> {
  if (!configForm.value.payeeName.trim()) {
    ElMessage.warning('收款人姓名必填');
    return;
  }
  if (configSaving.value) return;
  // 后端若回掩码收款人电话，禁止把掩码写回覆盖原号码。
  if (isMaskedDisplayValue(configForm.value.payeePhone)) {
    ElMessage.warning('收款人电话为脱敏值，请重新填写完整号码（或清空）后再保存');
    return;
  }
  const body = { ...configForm.value, enabled: configEnabled.value ? 1 : 0 };
  configSaving.value = true;
  try {
    await api.request(
      AdminEndpoints.machinePayeeBillConfig(configForm.value.deviceId),
      'PUT',
      body
    );
    ElMessage.success('配置已保存（只影响后续账期）');
  } catch (e) {
    ElMessage.error(errorMessage(e, '配置保存失败，请重试'));
  } finally {
    configSaving.value = false;
  }
}
</script>

<style scoped>
.toolbar {
  display: flex;
  gap: var(--space-2);
  align-items: center;
  margin-bottom: 10px;
}
.hint {
  margin-left: var(--space-2);
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
</style>
