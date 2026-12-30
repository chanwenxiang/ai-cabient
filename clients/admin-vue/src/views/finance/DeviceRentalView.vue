<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >设备租赁<HelpTip
                content="押金是负债不是收入：登记→扣款抵欠（累计不超过本金）→退租结算返还；月租账单按月出账，逾期未付自动锁柜（欠租解锁不影响维修/风控锁）。押金收据化 + 月租应收账单。ONLINE 从商户余额真扣；OFFLINE 仅收据化登记。"
                aria-label="设备租赁口径"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-hasPermi="['ops:rental:manage']"
            type="primary"
            @click="generateVisible = true"
            >生成月租账单</el-button
          >
          <el-button v-hasPermi="['ops:rental:manage']" @click="openRegisterDeposit"
            >登记押金</el-button
          >
          <el-button :icon="Refresh" :loading="tabBusy" @click="reload">刷新</el-button>
        </div>
      </div>
    </template>

    <el-tabs v-model="tab" v-stable-tabs>
      <!-- 月租账单 -->
      <el-tab-pane label="月租账单" name="bills">
        <el-form
          inline
          class="filter-bar filter-bar--responsive"
          @submit.prevent="billsCrud.search()"
        >
          <el-form-item label="账期月" class="filter-item-sm">
            <el-date-picker
              v-model="billMonth"
              type="month"
              value-format="YYYY-MM"
              placeholder="全部"
              clearable
            />
          </el-form-item>
          <el-form-item label="状态" class="filter-item-sm">
            <!-- P3-10（2026-11-12）：原手写「未付」与字典 device_rental_bill_status 的「待付」冲突；
                 同族 V436 已因手写 VOIDED 踩过一次（后端常量是 VOID）。改为字典驱动消掉漂移。 -->
            <el-select v-model="billStatus" clearable placeholder="全部">
              <el-option
                v-for="item in billStatusOptions"
                :key="item.value"
                :label="item.label"
                :value="item.value"
              />
            </el-select>
          </el-form-item>
          <el-form-item label="逾期" class="filter-item-sm">
            <el-select
              v-model="billOverdue"
              clearable
              placeholder="全部"
              @change="billsCrud.search()"
            >
              <el-option label="仅逾期（欠租判据）" value="1" />
            </el-select>
          </el-form-item>
          <el-form-item label="关键词" class="filter-item-grow">
            <el-input
              v-model="billDeviceId"
              clearable
              placeholder="设备名称 / 设备编号 / 商户编号 / 账单编号"
              data-testid="rental-bill-keyword-filter"
              @keyup.enter="billsCrud.search()"
              @clear="billsCrud.search()"
            />
          </el-form-item>
          <el-form-item class="filter-item-actions">
            <el-button type="primary" @click="billsCrud.search()">查询</el-button>
          </el-form-item>
        </el-form>
        <CrudTable
          :table="billsCrud"
          pref-key="bills"
          row-key="billId"
          selectable
          :csv="billCsvOptions"
          :show-refresh="false"
          :actions="billActions"
          :action-width="110"
          :empty-text="
            billDeviceId.trim()
              ? `没有匹配「${billDeviceId.trim()}」的月租账单`
              : '暂无账单——点右上「生成月租账单」按设备月租出账'
          "
          @action="onBillAction"
        >
          <el-table-column
            prop="billId"
            label="ID"
            width="70"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column prop="deviceId" label="设备" width="130" />
          <el-table-column prop="deviceName" label="设备名称" min-width="130">
            <template #default="{ row }">{{ row.deviceName || '无' }}</template>
          </el-table-column>
          <el-table-column prop="merchantId" label="商户" width="120" />
          <el-table-column
            prop="billMonth"
            label="账期月"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column label="月租" width="110" align="right">
            <template #default="{ row }">{{ yuan(row.amountCents) }}</template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="billTagType(row.status)" size="small">
                {{ billLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="锁柜"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag v-if="row.lockAt" type="danger" size="small">已锁</el-tag>
              <span v-else>—</span>
            </template>
          </el-table-column>
        </CrudTable>
      </el-tab-pane>

      <!-- 押金台账 -->
      <el-tab-pane label="押金台账" name="deposits">
        <el-form
          inline
          class="filter-bar filter-bar--responsive"
          @submit.prevent="depositsCrud.search()"
        >
          <el-form-item label="关键词" class="filter-item-grow">
            <el-input
              v-model="depositKeyword"
              clearable
              placeholder="押金编号 / 设备编号 / 商户编号 / 状态"
              data-testid="rental-deposit-keyword-filter"
              @keyup.enter="depositsCrud.search()"
              @clear="depositsCrud.search()"
            />
          </el-form-item>
          <el-form-item class="filter-item-actions">
            <el-button type="primary" @click="depositsCrud.search()">查询</el-button>
          </el-form-item>
        </el-form>
        <CrudTable
          :table="depositsCrud"
          pref-key="deposits"
          row-key="depositId"
          selectable
          :csv="depositCsvOptions"
          :show-refresh="false"
          :actions="depositActions"
          :action-width="110"
          :empty-text="
            depositKeyword.trim()
              ? `没有匹配「${depositKeyword.trim()}」的押金记录`
              : '暂无押金——设备置为 RENTAL 模式后在此登记（线上=从商户余额扣，线下=收据化）'
          "
          @action="onDepositAction"
        >
          <el-table-column
            prop="depositId"
            label="ID"
            width="70"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column prop="deviceId" label="设备" width="130" />
          <el-table-column prop="merchantId" label="商户" width="120" />
          <el-table-column label="押金本金" width="120" align="right">
            <template #default="{ row }">{{ yuan(row.amountCents) }}</template>
          </el-table-column>
          <el-table-column
            label="可用余额"
            width="120"
            align="right"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ yuan(row.balanceCents) }}</template>
          </el-table-column>
          <el-table-column
            label="撤机安装费"
            width="110"
            align="right"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ yuan(row.installFeeDeductCents) }}</template>
          </el-table-column>
          <el-table-column
            label="收取方式"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                :type="
                  row.chargeMode === 'OFFLINE'
                    ? 'info'
                    : row.chargeMode === 'ONLINE'
                      ? 'success'
                      : 'warning'
                "
                size="small"
              >
                {{ chargeModeLabel(row.chargeMode) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="depositTagType(row.status)" size="small">
                {{ depositLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="登记时间"
            width="170"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ formatTime(row.createdAt) }}</template>
          </el-table-column>
        </CrudTable>
      </el-tab-pane>
    </el-tabs>

    <!-- 生成月租账单 -->
    <el-dialog v-model="generateVisible" title="生成月租账单" width="420px">
      <el-form label-width="90px">
        <el-form-item label="账期月" required>
          <el-date-picker v-model="generateForm.billMonth" type="month" value-format="YYYY-MM" />
        </el-form-item>
        <el-form-item label="设备">
          <el-input v-model="generateForm.deviceId" placeholder="留空=全部 RENTAL 设备" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="generateVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitGenerate">生成</el-button>
      </template>
    </el-dialog>

    <!-- 登记押金 -->
    <el-dialog v-model="registerVisible" title="登记押金" width="420px">
      <InlineNotice type="warning" :closable="false" show-icon style="margin-bottom: 12px">
        登记即从该柜所属商户的余额真扣押金（线上收取），余额不足会挂欠款；这不是线下收据登记，线下已收的押金不要在此重复登记。
      </InlineNotice>
      <el-form label-width="90px">
        <el-form-item label="设备编号" required>
          <el-input v-model="registerForm.deviceId" placeholder="RENTAL 模式设备" />
        </el-form-item>
        <el-form-item label="押金(元)" required>
          <el-input-number v-model="registerForm.yuan" :min="0.01" :precision="2" :step="100" />
        </el-form-item>
        <!-- CB-044 三件套按柜配置（2026-10-17 用户拍板「费用默认为 0、做成按柜子配置」）：
             老系统是全局硬编码 100 元，我方开箱不收、要收就逐柜填 -->
        <el-form-item label="撤机安装费">
          <el-input-number
            v-model="registerForm.installFeeYuan"
            :min="0"
            :precision="2"
            :step="50"
          />
          <span class="hint">0 = 不收（默认）；撤机结算时从押金扣</span>
        </el-form-item>
        <el-form-item label="合同年数">
          <el-input-number v-model="registerForm.contractYears" :min="1" :max="20" :step="1" />
          <span class="hint">押金退完且满期才发期满奖励；未退完仍扣安装费</span>
        </el-form-item>
        <el-form-item label="未满期倒扣">
          <el-switch v-model="registerForm.installFeeClawbackEnabled" />
          <span class="hint">押金已退完且未满期时向商户余额追扣（资损面，默认关）</span>
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="registerForm.remark" placeholder="合同号 / 备注" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="registerVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitRegister">登记</el-button>
      </template>
    </el-dialog>

    <!-- 押金扣款 -->
    <el-dialog v-model="deductVisible" title="押金扣款" width="440px">
      <el-form label-width="90px">
        <el-form-item label="设备">
          <span>{{ deductTarget?.deviceId }}</span>
        </el-form-item>
        <el-form-item label="可用余额">
          <span>{{ yuan(deductTarget?.balanceCents) }}</span>
        </el-form-item>
        <el-form-item label="扣款(元)" required>
          <el-input-number v-model="deductForm.yuan" :min="0.01" :precision="2" :step="100" />
        </el-form-item>
        <el-form-item label="扣款依据" required>
          <el-input v-model="deductForm.reason" placeholder="如：欠租 2026-09 抵扣 / 验机损坏" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="deductVisible = false">取消</el-button>
        <el-button type="primary" :loading="submitting" @click="submitDeduct">确认扣款</el-button>
      </template>
    </el-dialog>

    <!-- 押金流水 -->
    <el-dialog v-model="eventsVisible" :title="`押金流水 — ${eventsDeviceLabel}`" width="760px">
      <CrudTable
        :table="eventsCrud"
        pref-key="deposit-events"
        row-key="eventId"
        :show-refresh="false"
        max-height="440"
        empty-text="暂无流水"
      >
        <el-table-column
          prop="eventId"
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
            <el-tag :type="eventTagType(row.eventType)" size="small">
              {{ eventLabel(row.eventType) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column
          label="金额"
          width="120"
          align="right"
          class-name="col-money"
          label-class-name="col-money"
        >
          <template #default="{ row }">{{ yuan(row.amountCents) }}</template>
        </el-table-column>
        <el-table-column prop="reason" label="依据" min-width="150">
          <template #default="{ row }">{{ row.reason || '—' }}</template>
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
import InlineNotice from '@/components/InlineNotice.vue';
import { yuanText as yuan, centsToYuanCsv, yuanToCents } from '@/utils/display';
import { computed, reactive, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { CircleCheck, CircleClose, Money, Refresh, Tickets } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { displayLabel } from '@aicabinet/shared-dict';
import CrudTable, { type CrudRowAction, type CrudCsvOptions } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useDictOptions } from '@/composables/useDictOptions';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import { canVoidRentalDeposit } from '@/utils/void-entries';

interface RentalBill {
  billId: number;
  deviceId: string;
  deviceName?: string;
  merchantId?: string;
  billMonth: string;
  amountCents: number;
  status: string;
  lockAt?: string;
  paidAt?: string;
}

interface RentalDeposit {
  depositId: number;
  deviceId: string;
  merchantId?: string;
  amountCents: number;
  balanceCents: number;
  status: string;
  createdAt?: string;
  /** 撤机安装费（分）：登记时逐柜填，0=不收（V383 默认） */
  installFeeDeductCents?: number;
  /** ONLINE=线上（押金已在商户余额里扣过）/ OFFLINE=线下收缴登记 */
  chargeMode?: string;
  contractYears?: number;
  /** DC-29：未满期且余额退完时是否从商户余额倒扣安装费（可挂负）；默认关 */
  installFeeClawbackEnabled?: boolean;
  /** 期满奖励（分）：满 contractYears 撤机时发 */
  expireRewardCents?: number;
}

interface DepositEvent {
  eventId: number;
  eventType: string;
  amountCents: number;
  reason?: string;
  createdAt?: string;
}

const tab = ref('bills');
const submitting = ref(false);
/** 账单行的在途定位（§12 #93）：两动作共用一个 submitting 时，仍要知道是哪一行在跑 */
const billBusyId = ref(0);

function formatTime(v?: string) {
  // Instant(UTC) → 北京时间；此前截断把 UTC 当本地展示，慢 8 小时（2026-10-14 巡检）
  if (!v) return '无';
  return formatDateTimeMinute(v);
}

const tabBusy = computed(() => (tab.value === 'bills' ? billsCrud.loading : depositsCrud.loading));

function reload() {
  if (tab.value === 'bills') void billsCrud.refresh();
  else void depositsCrud.load();
}

// ── 月租账单（CrudTable 化：分页/空态/操作列统一收口） ───────────────────
const billMonth = ref('');
const billStatus = ref('');
// 工作台下钻 ?overdue=1：后端逾期判据与欠租锁柜同源，计数与列表同口径
const route = useRoute();
const billOverdue = ref(route.query.overdue === '1' ? '1' : '');
// 端点词表以 SysDictBootstrap 为准（UNPAID=待付 / PAID=已付 / VOID=已作废）。
const billStatusOptions = useDictOptions('device_rental_bill_status');
// 筛选框已扩为关键词（设备名称/编号/商户/账单号，后端 keyword）；变量名沿用 billDeviceId。
const billDeviceId = ref('');
/** 押金台账关键词：后端全量返回已按数据范围过滤，前端过滤后交 CrudTable 切片。 */
const depositKeyword = ref('');

const billsCrud = useCrudTable<RentalBill>({
  rowKey: (r) => r.billId,
  fetchPage: async (p) => {
    const q = new URLSearchParams();
    if (billMonth.value) q.set('billMonth', billMonth.value);
    if (billStatus.value) q.set('status', billStatus.value);
    if (billOverdue.value) q.set('overdue', billOverdue.value);
    if (billDeviceId.value.trim()) q.set('keyword', billDeviceId.value.trim());
    // 账单接口 page 从 1 起（其余列表多为 0 基），useCrudTable 给的是 page-1
    q.set('page', String(p.page + 1));
    q.set('size', String(p.size));
    return api.request<{ items: RentalBill[]; total: number }>(
      AdminEndpoints.rentalBills(q),
      'GET'
    );
  },
  errorMessage: '账单加载失败，请重试'
});

watch(
  () => route.query.overdue,
  (v) => {
    const next = v === '1' ? '1' : '';
    if (next !== billOverdue.value) {
      billOverdue.value = next;
      tab.value = 'bills';
      void billsCrud.search();
    }
  }
);

// MA-131：原先本地 map 把作废写成 `VOIDED`，而后端常量是 FEE_BILL_STATUS_VOID=`VOID`
// ⇒ 状态列裸显 "VOID"、且「已作废」筛选值传到 mapper 的 eq(status) 后恒查空。
// 改走 shared-dict 单源（V436 已补 device_rental_bill_status），词表与 site_rent_bill_status 对齐。
function billLabel(s: string) {
  return displayLabel('device_rental_bill_status', s, '未知状态');
}

function billTagType(s: string) {
  if (s === 'PAID') return 'success';
  if (s === 'VOID') return 'info';
  if (s === 'UNPAID') return 'danger';
  return 'warning';
}

// 月租账单导出：列顺序与界面一致（金额走纯数字元，不带 ¥）。
const billCsvOptions: CrudCsvOptions = {
  filePrefix: '设备月租账单',
  exportPerm: 'ops:finance:export',
  headers: ['ID', '设备', '设备名称', '商户', '账期月', '月租（元）', '状态', '锁柜'],
  toRows: (rows) =>
    rows.map((r) => [
      r.billId,
      r.deviceId,
      r.deviceName || '',
      r.merchantId || '',
      r.billMonth,
      centsToYuanCsv(r.amountCents),
      billLabel(r.status),
      r.lockAt ? '已锁' : ''
    ])
};

function billActions(row: RentalBill): CrudRowAction[] {
  if (row.status !== 'UNPAID') return [];
  // §12 #93：两个动作共用 submitting 这一个在途标记，且在途时按钮仍可点 ⇒
  // 先点「标记已付」再点「作废」（或连点）会打出两个互相矛盾的写请求。按行置灰。
  const busy = billBusyId.value === row.billId;
  return [
    {
      key: 'markPaid',
      label: '标记已付',
      icon: CircleCheck,
      type: 'success',
      perm: 'ops:rental:manage',
      disabled: busy
    },
    {
      key: 'void',
      label: '作废',
      icon: CircleClose,
      type: 'danger',
      perm: 'ops:rental:manage',
      disabled: busy
    }
  ];
}

function onBillAction({ key, row }: { key: string; row: RentalBill }) {
  if (key === 'markPaid') void markPaid(row);
  else if (key === 'void') void voidBill(row);
}

async function markPaid(row: RentalBill) {
  try {
    await ElMessageBox.confirm(
      `确认设备 ${row.deviceId} ${row.billMonth} 月租 ${yuan(row.amountCents)} 已线下收款？`,
      '标记已付',
      { type: 'warning' }
    );
  } catch {
    return;
  }
  billBusyId.value = row.billId;
  submitting.value = true;
  try {
    await api.request(AdminEndpoints.rentalBillMarkPaid(row.billId), 'POST', {});
    ElMessage.success('已标记已付');
    await billsCrud.refresh();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败，请重试');
  } finally {
    submitting.value = false;
    billBusyId.value = 0;
  }
}

async function voidBill(row: RentalBill) {
  try {
    // §12 #93：「标记已付」的确认框已带金额，作废的反而不带——作废把这条应收凭空抹掉，
    // 更需要金额：没有金额就分不清抹掉的是 300 元还是 30000 元。
    await ElMessageBox.confirm(
      `作废后不可恢复：设备 ${row.deviceId} ${row.billMonth} 月租 ${yuan(row.amountCents)}（状态「未付」→「作废」，该笔应收不再计入对账）？`,
      '作废账单',
      { type: 'warning', confirmButtonText: '确认作废', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  billBusyId.value = row.billId;
  submitting.value = true;
  try {
    await api.request(AdminEndpoints.rentalBillVoid(row.billId), 'POST', {});
    ElMessage.success('已作废');
    await billsCrud.refresh();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '操作失败，请重试');
  } finally {
    submitting.value = false;
    billBusyId.value = 0;
  }
}

// ── 押金 ──────────────────────────────────────────────────────────────
const DEPOSIT_LABELS: Record<string, string> = {
  HELD: '冻结中',
  SETTLED: '已结算',
  VOIDED: '已作废'
};

function depositLabel(s: string) {
  return DEPOSIT_LABELS[s] || '未知状态';
}
function chargeModeLabel(m?: string) {
  return m === 'OFFLINE' ? '线下' : m === 'ONLINE' ? '线上' : '未知方式';
}

function depositTagType(s: string) {
  return s === 'SETTLED' || s === 'VOIDED' ? 'info' : 'warning';
}

// 押金台账导出：列顺序与界面一致；金额缺失导空串（未知），真实 0 导 0.00。
const depositCsvOptions: CrudCsvOptions = {
  filePrefix: '设备押金台账',
  exportPerm: 'ops:finance:export',
  headers: [
    'ID',
    '设备',
    '商户',
    '押金本金（元）',
    '可用余额（元）',
    '撤机安装费（元）',
    '收取方式',
    '状态',
    '登记时间'
  ],
  toRows: (rows) =>
    rows.map((r) => [
      r.depositId,
      r.deviceId,
      r.merchantId || '',
      centsToYuanCsv(r.amountCents),
      centsToYuanCsv(r.balanceCents),
      centsToYuanCsv(r.installFeeDeductCents),
      chargeModeLabel(r.chargeMode),
      depositLabel(r.status),
      formatTime(r.createdAt)
    ])
};

const depositsCrud = useCrudTable<RentalDeposit>({
  rowKey: (r) => r.depositId,
  autoLoad: false,
  fetchPage: async () => {
    const data = await api.request<RentalDeposit[]>(AdminEndpoints.rentalDeposits, 'GET');
    const rows = Array.isArray(data) ? data : [];
    const kw = depositKeyword.value.trim().toLowerCase();
    if (!kw) return rows;
    const hit = (v: unknown) =>
      String(v ?? '')
        .toLowerCase()
        .includes(kw);
    return rows.filter(
      (r) =>
        hit(r.depositId) ||
        hit(r.deviceId) ||
        hit(r.merchantId) ||
        hit(r.status) ||
        hit(depositLabel(r.status)) ||
        hit(chargeModeLabel(r.chargeMode))
    );
  },
  errorMessage: '押金加载失败，请重试'
});

function depositActions(row: RentalDeposit): CrudRowAction[] {
  const acts: CrudRowAction[] = [{ key: 'events', label: '流水', icon: Tickets, type: 'info' }];
  if (row.status === 'HELD') {
    acts.push(
      { key: 'deduct', label: '扣款', icon: Money, type: 'warning', perm: 'ops:rental:manage' },
      {
        key: 'settle',
        label: '结算返还',
        icon: CircleCheck,
        type: 'success',
        perm: 'ops:rental:manage'
      }
    );
    // 批次2 押金作废：仅未扣款/未月退（余额=本金）可作废，已动过余额走结算返还
    if (canVoidRentalDeposit(row.status, row.amountCents, row.balanceCents)) {
      acts.push({
        key: 'void',
        label: '作废押金',
        icon: CircleClose,
        type: 'danger',
        perm: 'ops:rental:manage'
      });
    }
  }
  return acts;
}

function onDepositAction({ key, row }: { key: string; row: RentalDeposit }) {
  if (key === 'events') void openEvents(row);
  else if (key === 'deduct') openDeduct(row);
  else if (key === 'settle') void settle(row);
  else if (key === 'void') void voidDeposit(row);
}

const registerVisible = ref(false);
const registerForm = reactive({
  deviceId: '',
  yuan: 0,
  remark: '',
  installFeeYuan: 0,
  contractYears: 5,
  installFeeClawbackEnabled: false
});

function openRegisterDeposit() {
  registerForm.deviceId = '';
  registerForm.yuan = 0;
  registerForm.remark = '';
  // 三件套默认：安装费 0=不收、合同 5 年、倒扣关（2026-10-17 拍板，对齐 V383/V376 列默认）
  registerForm.installFeeYuan = 0;
  registerForm.contractYears = 5;
  registerForm.installFeeClawbackEnabled = false;
  registerVisible.value = true;
}

async function submitRegister() {
  if (submitting.value) return;
  if (!registerForm.deviceId.trim() || registerForm.yuan <= 0) {
    ElMessage.warning('请填写设备编号与押金金额');
    return;
  }
  // 🔴 登记即真扣：后端 registerDeposit 恒 ONLINE，从商户余额扣押金（可挂负=欠款）。
  // 原先弹窗像收据登记（备注还写收据号/收款方式）、提交无确认，运营易把线下已收押金
  // 再登记一次造成商户被真扣。与同页扣款/结算/作废的确认口径对齐。
  const amountCents = yuanToCents(registerForm.yuan) ?? 0;
  try {
    await ElMessageBox.confirm(
      `设备 ${registerForm.deviceId.trim()}｜登记押金 ${yuan(amountCents)}，将立即从该柜所属商户余额真扣（余额不足挂欠款）。` +
        `这不是线下收据登记——线下已收取的押金请勿在此登记。确认登记并扣款？`,
      '确认登记押金并扣款',
      { type: 'warning', confirmButtonText: '确认登记并扣款', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  submitting.value = true;
  try {
    await api.request(AdminEndpoints.rentalDeposits, 'POST', {
      deviceId: registerForm.deviceId.trim(),
      amountCents,
      remark: registerForm.remark.trim() || null,
      installFeeDeductCents: yuanToCents(registerForm.installFeeYuan),
      contractYears: registerForm.contractYears,
      installFeeClawbackEnabled: registerForm.installFeeClawbackEnabled
    });
    ElMessage.success('押金已登记并从商户余额扣除');
    registerVisible.value = false;
    tab.value = 'deposits';
    await depositsCrud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '登记失败');
  } finally {
    submitting.value = false;
  }
}

const deductVisible = ref(false);
const deductTarget = ref<RentalDeposit | null>(null);
const deductForm = reactive({ yuan: 0, reason: '' });

function openDeduct(row: RentalDeposit) {
  deductTarget.value = row;
  deductForm.yuan = 0;
  deductForm.reason = '';
  deductVisible.value = true;
}

async function submitDeduct() {
  if (submitting.value) return;
  const target = deductTarget.value;
  if (!target) return;
  if (deductForm.yuan <= 0 || !deductForm.reason.trim()) {
    ElMessage.warning('请填写扣款金额与依据');
    return;
  }
  // 🔴 押金扣款直接减少应退商户的押金负债，此前无确认面也看不到扣后余额；
  // 与同页 settle/markPaid/voidBill 三个资金动作的确认口径对齐
  const amountCents = yuanToCents(deductForm.yuan) ?? 0;
  const balanceCents = Number(target.balanceCents ?? 0);
  if (amountCents > balanceCents) {
    ElMessage.warning(`扣款超过剩余可退押金（余额 ${yuan(balanceCents)}）`);
    return;
  }
  try {
    await ElMessageBox.confirm(
      `设备 ${target.deviceId}｜本次扣款 ${yuan(amountCents)}｜扣后押金余额 ${yuan(balanceCents - amountCents)}。确认登记？`,
      '确认押金扣款',
      { type: 'warning', confirmButtonText: '确认扣款', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  submitting.value = true;
  try {
    await api.request(AdminEndpoints.rentalDepositDeduct(target.depositId), 'POST', {
      amountCents,
      reason: deductForm.reason.trim()
    });
    ElMessage.success('扣款已登记');
    deductVisible.value = false;
    await depositsCrud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '扣款失败');
  } finally {
    submitting.value = false;
  }
}

/** Asia/Shanghai 日历日（YYYY-MM-DD）：与后端 ScheduleZones.ZONE 同口径。 */
function shanghaiDate(d: Date): string {
  return new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Shanghai' }).format(d);
}

/**
 * 合同是否满 contractYears（与 DeviceRentalService#contractExpired 同式：
 * createdAt 缺失 / contractYears<=0 一律按未满期；满期 = 登记日 + 年数 ≤ 今天）。
 */
function isContractExpired(createdAt: string | undefined, contractYears: number): boolean {
  if (!createdAt || contractYears <= 0) return false;
  const created = new Date(createdAt);
  if (Number.isNaN(created.getTime())) return false;
  const [y, m, d] = shanghaiDate(created).split('-').map(Number);
  const expire = new Date(Date.UTC(y + contractYears, m - 1, d)).toISOString().slice(0, 10);
  return expire <= shanghaiDate(new Date());
}

async function settle(row: RentalDeposit) {
  if (submitting.value) return;
  const refund = Math.max(0, Number(row.balanceCents ?? 0));
  const online = (row.chargeMode ?? 'ONLINE') === 'ONLINE';
  // 2026-12-12：确认框必须与 DeviceRentalService#settle 同式，否则运营按错数记账：
  // ① 满期一律免安装费（后端 contractExpired ? 0 : min(安装费, 余额)）；
  // ② 余额已退完且未满期且开了倒扣 ⇒ 后端会从商户余额**另扣**安装费（可挂负），旧文案写「不收」。
  const installFee = Math.max(0, Number(row.installFeeDeductCents ?? 0));
  const contractYears = row.contractYears == null ? 5 : Number(row.contractYears);
  const contractExpired = isContractExpired(row.createdAt, contractYears);
  const clawback = row.installFeeClawbackEnabled === true;
  const reward = Math.max(0, Number(row.expireRewardCents ?? 0));
  let detail: string;
  if (!online) {
    detail = `线下收缴押金：台账记全额退还 ${yuan(refund)}，系统不动钱——须确认已线下退还（撤机安装费线下另收）`;
  } else if (contractExpired) {
    detail =
      `合同已满 ${contractYears} 年：免收撤机安装费，实退 ${yuan(refund)} 退入商户余额` +
      (reward > 0 ? `；另发期满奖励 ${yuan(reward)}` : '');
  } else if (refund > 0) {
    const fee = Math.min(installFee, refund);
    detail =
      `押金余额 ${yuan(refund)}，` +
      (fee > 0
        ? `扣撤机安装费 ${yuan(fee)}，实退 ${yuan(refund - fee)} 退入商户余额`
        : '不收撤机安装费，实退全额退入商户余额') +
      `（未满 ${contractYears} 年）`;
  } else if (clawback && installFee > 0) {
    detail =
      `押金余额已退完且未满 ${contractYears} 年：将从商户余额**另扣**撤机安装费 ${yuan(installFee)}` +
      `（可挂负，商户余额不足即欠款）`;
  } else {
    detail = `押金余额 ${yuan(refund)}，不收撤机安装费，实退 ${yuan(refund)} 退入商户余额`;
  }
  try {
    await ElMessageBox.confirm(`设备 ${row.deviceId} ${detail}。确认结算？`, '结算返还', {
      type: 'warning'
    });
  } catch {
    return;
  }
  submitting.value = true;
  try {
    await api.request(AdminEndpoints.rentalDepositSettle(row.depositId), 'POST', {});
    ElMessage.success('押金已结算');
    await depositsCrud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '结算失败');
  } finally {
    submitting.value = false;
  }
}

async function voidDeposit(row: RentalDeposit) {
  if (submitting.value) return;
  let reason = '';
  try {
    const input = await ElMessageBox.prompt(
      `作废设备 ${row.deviceId} 的押金 ${yuan(row.amountCents)}？仅未扣款/未月退的押金可作废，作废后可重新登记；线上押金将退回商户余额。理由必填并留审计。`,
      '作废押金',
      {
        type: 'warning',
        inputType: 'textarea',
        inputPlaceholder: '作废理由（必填，如登记错误/重复登记）',
        inputValidator: (v: string) => (v && v.trim() ? true : '作废理由必填'),
        confirmButtonText: '确认作废',
        cancelButtonText: '取消'
      }
    );
    reason = (input.value || '').trim();
  } catch {
    return;
  }
  if (!reason) return;
  submitting.value = true;
  try {
    await api.request(AdminEndpoints.rentalDepositVoid(row.depositId), 'POST', { reason });
    ElMessage.success('押金已作废，可重新登记');
    await depositsCrud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '作废失败');
  } finally {
    submitting.value = false;
  }
}

// ── 押金流水（弹窗表） ─────────────────────────────────────────────────
const eventsVisible = ref(false);
const eventsDeviceLabel = ref('');
const eventsDepositId = ref(0);

const eventsCrud = useCrudTable<DepositEvent>({
  rowKey: (r) => r.eventId,
  autoLoad: false,
  fetchPage: async () => {
    const data = await api.request<DepositEvent[]>(
      AdminEndpoints.rentalDepositEvents(eventsDepositId.value),
      'GET'
    );
    return Array.isArray(data) ? data : [];
  },
  errorMessage: '流水加载失败，请重试'
});

// 词表对齐后端 DeviceRentalDeposit.EVENT_*（CHARGE/DEDUCT/RETURN）——原先写的 REGISTER/REFUND
// 后端从不落库，流水里只剩裸码。
const EVENT_LABELS: Record<string, string> = {
  CHARGE: '收取',
  DEDUCT: '扣款',
  RETURN: '返还'
};

function eventLabel(t: string) {
  return EVENT_LABELS[t] || '未知类型';
}

function eventTagType(t: string) {
  if (t === 'CHARGE') return 'warning';
  if (t === 'DEDUCT') return 'danger';
  if (t === 'RETURN') return 'success';
  return 'info';
}

async function openEvents(row: RentalDeposit) {
  eventsDeviceLabel.value = row.deviceId;
  eventsDepositId.value = row.depositId;
  eventsVisible.value = true;
  await eventsCrud.load({ resetPage: true });
}

// ── 生成账单 ──────────────────────────────────────────────────────────
const generateVisible = ref(false);
const generateForm = reactive({ billMonth: '', deviceId: '' });

async function submitGenerate() {
  if (submitting.value) return;
  if (!generateForm.billMonth) {
    ElMessage.warning('请选择账期月');
    return;
  }
  submitting.value = true;
  try {
    const body: Record<string, string> = { billMonth: generateForm.billMonth };
    if (generateForm.deviceId.trim()) body.deviceId = generateForm.deviceId.trim();
    const res = await api.request<unknown>(AdminEndpoints.rentalBillsGenerate, 'POST', body);
    const created = Array.isArray(res) ? res.length : 1;
    if (created === 0) {
      ElMessage.warning('未新增账单：该账期可能已出账，或范围内无 RENTAL 柜机/未配月租');
    } else {
      ElMessage.success(`账单已生成 ${created} 笔`);
    }
    generateVisible.value = false;
    tab.value = 'bills';
    await billsCrud.refresh();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '生成失败');
  } finally {
    submitting.value = false;
  }
}

watch(tab, (v) => {
  if (v === 'deposits' && !depositsCrud.items.length) void depositsCrud.load();
});
</script>

<style scoped>
.t1-alert {
  margin-bottom: var(--space-3);
}
</style>
