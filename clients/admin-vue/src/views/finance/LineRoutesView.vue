<template>
  <div class="line-routes-page">
    <el-card class="page-card" shadow="never">
      <template #header>
        <div class="page-card-head">
          <div class="page-card-head__meta">
            <div class="page-card-head__title">
              <span class="title"
                >线路与提成<HelpTip
                  content="线路与成员提成配置 · 月合计财务对账 · 补货员钱包打款。成员提成按配置：提成基数「按销售额」取 GMV×比例(bps)，「按补货数量」取件数×每件佣金；同一人可同时配线长/补货员两行，两行并行计入。月合计是账期汇总（订单数/销售额/补货件数），已含退款冲回；补货员钱包是累计入账，打款走钱包行「标记打款」——两者不是同一口径。"
                  aria-label="提成与月合计口径"
              /></span>
            </div>
          </div>
        </div>
      </template>
      <el-tabs v-model="activeTab" v-stable-tabs @tab-change="onTabChange">
        <!-- 线路管理 -->
        <el-tab-pane label="线路管理" name="routes">
          <CrudTable
            :table="routesCrud"
            pref-key="routes"
            row-key="id"
            selectable
            sort-field-label="线路编号"
            :empty-text="
              routeKeyword.trim() ? `没有匹配「${routeKeyword.trim()}」的线路` : '暂无线路'
            "
            :actions="routeActions"
            actions-test-id="line-route"
            @action="onRouteAction"
          >
            <template #toolbar>
              <el-input
                v-model="routeKeyword"
                clearable
                placeholder="线路 / 线长 / 备注"
                style="width: 220px"
                data-testid="line-route-keyword-filter"
                @keyup.enter="searchRoutes"
                @clear="searchRoutes"
              />
              <el-button type="primary" @click="searchRoutes">查询</el-button>
              <span class="hint">关键词对全量线路前端筛选</span>
              <span v-if="chiefRaw !== null" class="chief-line">
                总线路负责人（多个，可随时改指）：
                <el-tag v-for="c in chiefList" :key="c" size="small" class="chief-tag">{{
                  c
                }}</el-tag>
              </span>
              <el-button @click="openChiefEditor">总负责人配置说明</el-button>
              <el-button v-hasPermi="['ops:replenishment:edit']" type="primary" @click="openCreate"
                >新建线路</el-button
              >
            </template>
            <el-table-column prop="id" label="线路编号" width="90" />
            <el-table-column prop="routeName" label="线路名称" min-width="140" />
            <el-table-column label="线长姓名" width="180">
              <template #default="{ row }">{{ managerName(row.managerId) }}</template>
            </el-table-column>
            <el-table-column prop="remark" label="备注" min-width="140" />
            <el-table-column label="状态" width="90">
              <template #default="{ row }">
                <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'" size="small">
                  {{ routeStatusText(row.status) }}
                </el-tag>
              </template>
            </el-table-column>
          </CrudTable>
        </el-tab-pane>

        <!-- 岗位月合计 -->
        <el-tab-pane label="月合计（财务对账）" name="monthly">
          <h4>线长销售提成（线路柜销售额合计）</h4>
          <CrudTable
            :table="summaryManagersCrud"
            pref-key="summary-managers"
            row-key="managerId"
            selectable
            :show-refresh="false"
          >
            <template #toolbar>
              <el-input
                v-model="summaryKeyword"
                clearable
                placeholder="线长 / 补货员编号"
                style="width: 220px"
                data-testid="line-summary-keyword-filter"
                @keyup.enter="loadSummary"
                @clear="loadSummary"
              />
              <el-date-picker
                v-model="summaryMonth"
                type="month"
                value-format="YYYY-MM"
                placeholder="选择账期"
                :clearable="false"
              />
              <el-button type="primary" @click="loadSummary">查询</el-button>
            </template>
            <el-table-column prop="managerId" label="线长编号" width="140" />
            <el-table-column prop="orderCount" label="订单数" width="100" />
            <el-table-column
              label="销售额（元）"
              width="140"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }">{{ yuan(row.gmvCents) }}</template>
            </el-table-column>
            <el-table-column label="提成（元）" class-name="col-money" label-class-name="col-money">
              <template #default="{ row }">{{ yuan(row.commissionCents) }}</template>
            </el-table-column>
            <el-table-column
              label="其中退款冲回（元）"
              width="150"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }">{{ yuan(row.clawbackCents) }}</template>
            </el-table-column>
          </CrudTable>
          <h4>补货员佣金（按实际补货留痕）</h4>
          <CrudTable
            :table="summaryStaffsCrud"
            pref-key="summary-staffs"
            row-key="staffUserId"
            selectable
            :show-refresh="false"
          >
            <el-table-column prop="staffUserId" label="补货员编号" width="140" />
            <el-table-column prop="restockQty" label="补货件数" width="120" />
            <el-table-column label="佣金（元）" class-name="col-money" label-class-name="col-money">
              <template #default="{ row }">{{ yuan(row.commissionCents) }}</template>
            </el-table-column>
            <el-table-column
              label="其中退款冲回（元）"
              width="150"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }">{{ yuan(row.clawbackCents) }}</template>
            </el-table-column>
          </CrudTable>
        </el-tab-pane>

        <!-- 补货员钱包 -->
        <el-tab-pane label="补货员钱包" name="wallets">
          <CrudTable
            :table="walletsCrud"
            pref-key="wallets"
            row-key="staffUserId"
            selectable
            sort-field-label="补货员"
            :empty-text="
              walletKeyword.trim()
                ? `没有匹配「${walletKeyword.trim()}」的补货员钱包`
                : '暂无补货员钱包'
            "
            :actions="walletActions"
            actions-test-id="staff-wallet"
            @action="onWalletAction"
          >
            <template #toolbar>
              <el-input
                v-model="walletKeyword"
                clearable
                placeholder="补货员编号"
                style="width: 220px"
                data-testid="staff-wallet-keyword-filter"
                @keyup.enter="searchWallets"
                @clear="searchWallets"
              />
              <el-button type="primary" @click="searchWallets">查询</el-button>
            </template>
            <el-table-column prop="staffUserId" label="补货员编号" width="140" />
            <el-table-column
              label="余额（元）"
              width="140"
              class-name="col-money"
              label-class-name="col-money"
            >
              <template #default="{ row }">{{ yuan(row.balanceCents) }}</template>
            </el-table-column>
          </CrudTable>
        </el-tab-pane>
      </el-tabs>
    </el-card>

    <!-- 新建/编辑线路 -->
    <el-dialog
      v-model="routeDialogVisible"
      :title="routeForm.id ? '编辑线路' : '新建线路'"
      width="480px"
    >
      <el-form label-width="130px">
        <el-form-item label="线路名称" required>
          <el-input v-model="routeForm.routeName" placeholder="如：A 线路（可随时改）" />
        </el-form-item>
        <el-form-item label="线长编号" required>
          <el-input-number
            v-model="routeForm.managerId"
            :min="1"
            :precision="0"
            placeholder="已建线长的编号"
            controls-position="right"
          />
        </el-form-item>
        <el-form-item label="备注">
          <el-input v-model="routeForm.remark" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="routeDialogVisible = false">取消</el-button>
        <el-button type="primary" :loading="writeBusy" @click="saveRoute">保存</el-button>
      </template>
    </el-dialog>

    <!-- 成员管理 -->
    <el-dialog
      v-model="membersDialogVisible"
      :title="`线路成员（${activeRoute?.routeName || ''}）`"
      width="720px"
    >
      <CrudTable
        :table="membersCrud"
        pref-key="members"
        row-key="id"
        :actions="memberActions"
        actions-test-id="route-member"
        :show-refresh="false"
        @action="onMemberAction"
      >
        <el-table-column prop="id" label="成员行编号" width="90" />
        <el-table-column prop="userId" label="成员编号" width="110" />
        <el-table-column label="角色" width="100">
          <template #default="{ row }">
            <el-tag size="small" :type="row.role === 'MANAGER' ? 'danger' : 'primary'">
              {{ memberRoleText(row.role) }}
            </el-tag>
          </template>
        </el-table-column>
        <el-table-column label="提成基数" width="110">
          <template #default="{ row }">{{ basisText(row.commissionBasis) }}</template>
        </el-table-column>
        <el-table-column label="GMV 比例(bps)" width="120" prop="commissionRateBps" />
        <el-table-column
          label="每件佣金(元)"
          width="110"
          class-name="col-money"
          label-class-name="col-money"
        >
          <template #default="{ row }">{{ yuan(row.commissionPerUnitCents) }}</template>
        </el-table-column>
      </CrudTable>
      <el-divider>添加/更新成员（同一人可既是线长又是补货员，两行并行）</el-divider>
      <el-form inline>
        <el-form-item label="成员编号" required>
          <el-input-number
            v-model="memberForm.userId"
            :min="1"
            :precision="0"
            placeholder="用户编号"
            controls-position="right"
          />
        </el-form-item>
        <el-form-item label="角色">
          <el-select v-model="memberForm.role" style="width: 110px">
            <el-option label="补货员" value="STAFF" />
            <el-option label="线长" value="MANAGER" />
          </el-select>
        </el-form-item>
        <template v-if="memberForm.role === 'STAFF'">
          <el-form-item label="提成基数">
            <el-select v-model="memberForm.commissionBasis" style="width: 130px">
              <el-option label="按销售额" value="GMV" />
              <el-option label="按补货数量" value="RESTOCK_QTY" />
            </el-select>
          </el-form-item>
          <el-form-item v-if="memberForm.commissionBasis === 'GMV'" label="比例 bps">
            <el-input-number v-model="memberForm.commissionRateBps" :min="0" :max="10000" />
          </el-form-item>
          <el-form-item v-else label="每件佣金(元)">
            <el-input-number v-model="memberPerUnitYuan" :min="0" :precision="2" :step="0.1" />
          </el-form-item>
        </template>
        <el-form-item>
          <el-button
            v-hasPermi="['ops:replenishment:edit']"
            type="primary"
            :loading="writeBusy"
            @click="saveMember"
            >保存成员</el-button
          >
        </el-form-item>
      </el-form>
    </el-dialog>

    <!-- 总负责人只读说明：配置存 sys_config，本页无保存接口，不做假保存 -->
    <el-dialog v-model="chiefDialogVisible" title="总线路负责人" width="420px">
      <InlineNotice
        type="info"
        :closable="false"
        show-icon
        title="总负责人在系统设置中维护（line_route.chief_manager_ids，多个编号逗号分隔，0=未指定）。本页仅展示当前值，修改后刷新本页生效。"
        style="margin-bottom: 12px"
      />
      <el-input v-model="chiefDraft" disabled placeholder="0=未指定" />
      <template #footer>
        <el-button type="primary" @click="chiefDialogVisible = false">知道了</el-button>
      </template>
    </el-dialog>

    <!-- 标记打款 -->
    <el-dialog v-model="payoutDialogVisible" title="标记线下打款出账" width="420px">
      <el-form label-width="120px">
        <el-form-item label="补货员 userId">
          <span>{{ activeWallet?.staffUserId }}</span>
        </el-form-item>
        <el-form-item label="可用余额（元）">
          <span>{{ yuan(activeWallet?.balanceCents) }}</span>
        </el-form-item>
        <el-form-item label="打款金额（元）" required>
          <el-input-number
            v-model="payoutYuan"
            :min="0.01"
            :max="payoutMaxYuan"
            :precision="2"
            controls-position="right"
            :disabled="payoutSubmitting"
          />
          <span class="form-hint">本次最多可打款 {{ yuan(activeWallet?.balanceCents) }}</span>
        </el-form-item>
        <el-form-item label="备注">
          <el-input
            v-model="payoutRemark"
            maxlength="200"
            placeholder="如：支付宝代发回执号"
            :disabled="payoutSubmitting"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button :disabled="payoutSubmitting" @click="payoutDialogVisible = false"
          >取消</el-button
        >
        <el-button type="primary" :loading="payoutSubmitting" @click="submitPayout"
          >确认出账</el-button
        >
      </template>
    </el-dialog>

    <!-- 钱包流水 -->
    <el-dialog v-model="ledgerDialogVisible" title="钱包流水" width="640px">
      <CrudTable :table="ledgerCrud" pref-key="ledger" row-key="ledgerId" :show-refresh="false">
        <el-table-column label="时间" width="170">
          <template #default="{ row }">{{ formatDateTimeMinute(row.createdAt) }}</template>
        </el-table-column>
        <!-- MA-133：原来 prop="entryType" 直出裸码（STAFF_COMMISSION_DAILY/WITHDRAW_PAYOUT…），
             而同数据的 LineManagerView 走字典出中文 ⇒ 同一条流水两个页面各说各话。
             改走 shared-dict（V436 已补 WITHDRAW_PAYOUT/COMMISSION_CLAWBACK/WITHDRAW_FEE）。 -->
        <el-table-column label="类型" width="150">
          <template #default="{ row }">
            {{ displayLabel('wallet_entry_type', row.entryType, '未知') }}
          </template>
        </el-table-column>
        <el-table-column
          label="金额（元）"
          width="110"
          class-name="col-money"
          label-class-name="col-money"
        >
          <template #default="{ row }">{{ yuan(row.amountCents) }}</template>
        </el-table-column>
        <el-table-column label="余额（元）" class-name="col-money" label-class-name="col-money">
          <template #default="{ row }">{{ yuan(row.balanceAfter) }}</template>
        </el-table-column>
        <el-table-column prop="remark" label="备注" min-width="140" />
      </CrudTable>
    </el-dialog>
  </div>
</template>

<script setup lang="ts">
import { yuanText as yuan, centsToYuanNumber, yuanToCents } from '@/utils/display'; // 钱包/佣金缺失显未统计，不假 ¥0.00
import { computed, onMounted, ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Box, Edit, Money, Tickets, User } from '@element-plus/icons-vue';
import { api } from '@/api/client';
import { errorMessage } from '@/utils/error-message';
import { AdminEndpoints } from '@/api/endpoints';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { sortByPrimaryKey } from '@/utils/sort-by-pk';
import { displayLabel } from '@aicabinet/shared-dict';
import { reportSoftFail } from '@/utils/soft-fallback';

import InlineNotice from '@/components/InlineNotice.vue';
interface LineRoute {
  id: number;
  routeName: string;
  managerId: number;
  remark: string | null;
  status: string;
}
interface LineManagerOption {
  managerId: number;
  managerName?: string;
}
interface RouteMember {
  id: number;
  userId: number;
  role: string;
  commissionBasis: string;
  commissionRateBps: number;
  commissionPerUnitCents: number;
}
interface Wallet {
  staffUserId: number;
  balanceCents: number;
}
interface LedgerRow {
  ledgerId: number;
  createdAt: string;
  entryType: string;
  amountCents: number;
  balanceAfter: number;
  remark: string | null;
}
interface ManagerSummary {
  managerId: number;
  orderCount: number;
  gmvCents: number;
  commissionCents: number;
  clawbackCents?: number;
}
interface StaffSummary {
  staffUserId: number;
  restockQty: number;
  commissionCents: number;
  clawbackCents?: number;
}

const activeTab = ref('routes');
/** 各 tab 关键词：线路（名称/编号/线长/备注）、月合计（线长/补货员编号）、钱包（补货员编号，后端 keyword）。 */
const routeKeyword = ref('');
const summaryKeyword = ref('');
const walletKeyword = ref('');
const chiefRaw = ref<string | null>(null);
const chiefList = ref<string[]>([]);
const managerNames = ref<Record<string, string>>({});

/** 线路列表只回传 managerId，线长姓名从线长档案映射（无权限/失败时回退显示编号） */
async function loadManagerNames(): Promise<void> {
  try {
    const map: Record<string, string> = {};
    const size = 100; // 后端单页上限 100，线长超过一页时分页取全
    for (let page = 0; page < 20; page++) {
      const res = await api.request<{ items: LineManagerOption[]; total: number }>(
        AdminEndpoints.lineManagersList(
          new URLSearchParams({ page: String(page), size: String(size) })
        ),
        'GET'
      );
      const items = res.items || [];
      for (const item of items) {
        if (item.managerId != null && item.managerName) {
          map[String(item.managerId)] = item.managerName;
        }
      }
      if (items.length < size || (res.total != null && (page + 1) * size >= res.total)) break;
    }
    managerNames.value = map;
  } catch (e) {
    reportSoftFail(e, '线长姓名');
  }
}

function managerName(managerId?: number | string): string {
  if (managerId == null || managerId === '') return '—';
  return managerNames.value[String(managerId)] || String(managerId);
}

const routeDialogVisible = ref(false);
// 线长/成员编号不预填 1：预填会让「没改直接保存」把线路/提成挂到 1 号人身上
const routeForm = ref<{ id: number; routeName: string; managerId: number | null; remark: string }>({
  id: 0,
  routeName: '',
  managerId: null,
  remark: ''
});
/** 写动作在途守卫（建/改/归档/成员保存/移除共用，防双击重复建线路） */
const writeBusy = ref(false);

const membersDialogVisible = ref(false);
const activeRoute = ref<LineRoute | null>(null);
const memberForm = ref({
  userId: null as number | null,
  role: 'STAFF',
  commissionBasis: 'GMV',
  commissionRateBps: 0
});

/**
 * R2-A18①：表格列显示「元」，表单原先让填「分」——同一弹窗里元/分混用，
 * 运营按表格的元填进去会被当成分（10 元 ⇒ 1000 元）。表单统一按元录入，
 * 提交时用 yuanToCents 换算（与打款弹窗同一约定）。
 */
const memberPerUnitYuan = ref(0);

const chiefDialogVisible = ref(false);
const chiefDraft = ref('0');

// 2026-12-09：默认月份取**本地**年月——toISOString() 是 UTC，每月 1 日 00:00–07:59
// 会落到上个月（同 WarehouseView 的时区校正写法）
const summaryMonth = ref(
  new Date(Date.now() - new Date().getTimezoneOffset() * 60000).toISOString().slice(0, 7)
);

const payoutDialogVisible = ref(false);
const activeWallet = ref<Wallet | null>(null);
const payoutYuan = ref(0);
// 🔴 幂等键（审计 🔴5）：每次打开打款弹窗生成，重复提交/网络重试只扣一次
const payoutRequestNo = ref('');
const payoutRemark = ref('');
const ledgerDialogVisible = ref(false);
// §12 #92：出账是资金动作，在途必须锁住按钮（此前无 loading，双击＝两笔打款）
const payoutSubmitting = ref(false);
/** 在途的钱包 userId：行按钮按行置灰，避免同一行连点（弹窗关掉到响应返回之间仍可点） */
const payoutBusyId = ref(0);
/** 打款金额上限（元）：余额为 0 时给 0，靠 min 拦住 0 元打款 */
const payoutMaxYuan = computed(() =>
  Math.max(0, centsToYuanNumber(activeWallet.value?.balanceCents ?? 0))
);

function basisText(basis: string): string {
  if (basis === 'RESTOCK_QTY') return '按补货数量';
  if (basis === 'GMV') return '按销售额';
  return basis ? `未知基数（${basis}）` : '未配置';
}

function routeStatusText(status: string): string {
  if (status === 'ACTIVE') return '启用';
  if (status === 'ARCHIVED') return '已归档';
  return status ? `未知状态（${status}）` : '未知状态';
}

function memberRoleText(role: string): string {
  if (role === 'MANAGER') return '线长';
  if (role === 'STAFF') return '补货员';
  return role ? `未知角色（${role}）` : '未知角色';
}

// 列表状态机统一交给 CrudTable（防回潮门禁：views 禁裸 el-table）。
// 后端均为全量 list 接口 ⇒ fetchPage 拉全量后按页切片。
const routesCrud = useCrudTable<LineRoute>({
  rowKey: (r) => r.id,
  // 全量接口：server 模式让方向切换重查，fetchPage 对全量先排序再切片（local 只排本页是假顺序）
  sort: { prop: 'id', mode: 'server', defaultDir: 'desc' },
  fetchPage: async (p) => {
    const fetched = await api.request<LineRoute[]>(AdminEndpoints.lineRoutes, 'GET');
    const kw = routeKeyword.value.trim().toLowerCase();
    const all = kw
      ? fetched.filter(
          (r) =>
            String(r.id).includes(kw) ||
            (r.routeName || '').toLowerCase().includes(kw) ||
            String(r.managerId).includes(kw) ||
            managerName(r.managerId).toLowerCase().includes(kw) ||
            (r.remark || '').toLowerCase().includes(kw) ||
            routeStatusText(r.status).includes(kw)
        )
      : fetched;
    // 🔴 先排序再切片：local 排序只作用于本页，原「先切片后排序」⇒ 跨页顺序断裂
    const sorted = sortByPrimaryKey(
      all,
      (p.sortProp ?? 'id') as keyof LineRoute,
      p.sortDir ?? 'desc'
    );
    const start = p.page * p.size;
    return { items: sorted.slice(start, start + p.size), total: all.length };
  }
});

// 月合计两表共用一次请求（同月在途去重），不再各发一遍全量
let summaryInflight: {
  month: string;
  promise: Promise<{ managers: ManagerSummary[]; staffs: StaffSummary[] }>;
} | null = null;
function fetchSummary() {
  const month = summaryMonth.value;
  if (summaryInflight?.month === month) return summaryInflight.promise;
  const promise = api.request<{ managers: ManagerSummary[]; staffs: StaffSummary[] }>(
    AdminEndpoints.lineCommissionMonthlySummary(month),
    'GET'
  );
  summaryInflight = { month, promise };
  void promise.finally(() => {
    if (summaryInflight?.promise === promise) summaryInflight = null;
  });
  return promise;
}
const summaryManagersCrud = useCrudTable<ManagerSummary>({
  rowKey: (r) => r.managerId,
  autoLoad: false,
  fetchPage: async (p) => {
    const res = await fetchSummary();
    const kw = summaryKeyword.value.trim().toLowerCase();
    const all = (res.managers ?? []).filter(
      (r) =>
        !kw ||
        String(r.managerId).includes(kw) ||
        managerName(r.managerId).toLowerCase().includes(kw)
    );
    const start = p.page * p.size;
    return { items: all.slice(start, start + p.size), total: all.length };
  }
});

const summaryStaffsCrud = useCrudTable<StaffSummary>({
  rowKey: (r) => r.staffUserId,
  autoLoad: false,
  fetchPage: async (p) => {
    const res = await fetchSummary();
    const kw = summaryKeyword.value.trim();
    const all = (res.staffs ?? []).filter((r) => !kw || String(r.staffUserId).includes(kw));
    const start = p.page * p.size;
    return { items: all.slice(start, start + p.size), total: all.length };
  }
});

const walletsCrud = useCrudTable<Wallet>({
  rowKey: (r) => r.staffUserId,
  autoLoad: false,
  // 服务端分页且后端未提供 sortDir：禁用本地排序（只排当前页是假顺序），按服务端默认顺序展示
  fetchPage: async (p) => {
    const res = await api.request<{ items: Wallet[]; total: number }>(
      AdminEndpoints.staffWallets(p.page, p.size, walletKeyword.value),
      'GET'
    );
    return { items: res.items ?? [], total: res.total ?? 0 };
  }
});

const membersCrud = useCrudTable<RouteMember>({
  rowKey: (r) => r.id,
  autoLoad: false,
  fetchPage: async (p) => {
    if (!activeRoute.value) return { items: [], total: 0 };
    const all = await api.request<RouteMember[]>(
      AdminEndpoints.lineRouteMembers(activeRoute.value.id),
      'GET'
    );
    const start = p.page * p.size;
    return { items: all.slice(start, start + p.size), total: all.length };
  }
});

const ledgerCrud = useCrudTable<LedgerRow>({
  rowKey: (r) => r.ledgerId,
  autoLoad: false,
  fetchPage: async (p) => {
    if (!activeWallet.value) return { items: [], total: 0 };
    const all = await api.request<LedgerRow[]>(
      AdminEndpoints.staffWalletLedger(activeWallet.value.staffUserId),
      'GET'
    );
    const start = p.page * p.size;
    return { items: all.slice(start, start + p.size), total: all.length };
  }
});

async function loadChief(): Promise<void> {
  // R11-A-N6：onMounted 裸调用——失败不兜底会让负责人 tag 区静默空 + unhandled rejection
  try {
    const res = await api.request<{ raw: string }>(AdminEndpoints.lineRouteChiefManagers, 'GET');
    chiefRaw.value = res.raw;
    chiefList.value = res.raw && res.raw !== '0' ? res.raw.split(',').filter(Boolean) : [];
  } catch (e) {
    reportSoftFail(e, '线路负责人');
  }
}

function searchRoutes(): void {
  void routesCrud.search();
}

function searchWallets(): void {
  void walletsCrud.search();
}

const loadedTabs = new Set<string>(['routes']);
function onTabChange(name: string | number): void {
  const key = String(name);
  if (loadedTabs.has(key)) return;
  loadedTabs.add(key);
  if (key === 'monthly') loadSummary();
  else if (key === 'wallets') void walletsCrud.load();
}
function loadSummary(): void {
  void summaryManagersCrud.load({ resetPage: true });
  void summaryStaffsCrud.load({ resetPage: true });
}

function openCreate(): void {
  routeForm.value = { id: 0, routeName: '', managerId: null, remark: '' };
  routeDialogVisible.value = true;
}

function openEdit(row: LineRoute): void {
  routeForm.value = {
    id: row.id,
    routeName: row.routeName,
    managerId: row.managerId,
    remark: row.remark ?? ''
  };
  routeDialogVisible.value = true;
}

/**
 * R2-A4：本页四个写动作（建/改线路、归档、保存成员、移除成员）此前都是裸 await ——
 * 失败被 PageErrorBoundary 吞成整页错误页、归档/移除一点即生效。统一走「先确认后请求」。
 */
async function confirmWrite(content: string, title: string): Promise<boolean> {
  return ElMessageBox.confirm(content, title, {
    type: 'warning',
    confirmButtonText: '确认',
    cancelButtonText: '取消'
  })
    .then(() => true)
    .catch(() => false);
}

async function saveRoute(): Promise<void> {
  if (writeBusy.value) return;
  if (!routeForm.value.routeName.trim()) {
    ElMessage.warning('请填写线路名称');
    return;
  }
  if (!routeForm.value.managerId || routeForm.value.managerId <= 0) {
    ElMessage.warning('请填写已建线长的编号');
    return;
  }
  const body = {
    routeName: routeForm.value.routeName,
    managerId: routeForm.value.managerId,
    remark: routeForm.value.remark
  };
  writeBusy.value = true;
  try {
    if (routeForm.value.id) {
      await api.request(AdminEndpoints.lineRouteUpdate(routeForm.value.id), 'PUT', body);
    } else {
      await api.request(AdminEndpoints.lineRoutes, 'POST', body);
    }
    ElMessage.success('已保存');
    routeDialogVisible.value = false;
    await routesCrud.load();
    void loadManagerNames();
  } catch (e) {
    ElMessage.error(errorMessage(e, '保存失败，请重试'));
  } finally {
    writeBusy.value = false;
  }
}

async function archiveRoute(row: LineRoute): Promise<void> {
  if (writeBusy.value) return;
  writeBusy.value = true;
  if (
    !(await confirmWrite(
      `确认归档线路「${row.routeName}」？归档后不再派单，历史数据保留（可增减，不物理删除）。`,
      '确认归档'
    ))
  ) {
    writeBusy.value = false;
    return;
  }
  try {
    await api.request(AdminEndpoints.lineRouteArchive(row.id), 'POST');
    ElMessage.success('已归档（可增减，不物理删除）');
    await routesCrud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '归档失败'));
  } finally {
    writeBusy.value = false;
  }
}

function routeActions(row: LineRoute): CrudRowAction[] {
  const actions: CrudRowAction[] = [
    { key: 'edit', label: '编辑', icon: Edit, perm: 'ops:replenishment:edit' },
    { key: 'members', label: '成员', icon: User, perm: 'ops:replenishment:list' }
  ];
  if (row.status === 'ACTIVE') {
    actions.push({
      key: 'archive',
      label: '归档',
      icon: Box,
      type: 'warning',
      perm: 'ops:replenishment:edit'
    });
  }
  return actions;
}

async function onRouteAction(payload: { key: string; row: LineRoute }): Promise<void> {
  if (payload.key === 'edit') openEdit(payload.row);
  else if (payload.key === 'members') await openMembers(payload.row);
  else if (payload.key === 'archive') await archiveRoute(payload.row);
}

async function openMembers(row: LineRoute): Promise<void> {
  activeRoute.value = row;
  membersDialogVisible.value = true;
  await membersCrud.load({ resetPage: true });
}

async function saveMember(): Promise<void> {
  if (!activeRoute.value || writeBusy.value) return;
  if (!memberForm.value.userId || memberForm.value.userId <= 0) {
    ElMessage.warning('请填写成员编号');
    return;
  }
  // 按件提成才用得上「每件佣金」；其它基数下传 0，避免上一轮的残留值带进新配置
  const perUnitCents =
    memberForm.value.commissionBasis === 'RESTOCK_QTY' ? yuanToCents(memberPerUnitYuan.value) : 0;
  if (perUnitCents == null) {
    ElMessage.warning('每件佣金格式不正确');
    return;
  }
  // 线长行界面不展示提成字段，残留的基数/比例不得带进库（否则计佣口径不明）
  const isManager = memberForm.value.role === 'MANAGER';
  writeBusy.value = true;
  try {
    await api.request(AdminEndpoints.lineRouteMembers(activeRoute.value.id), 'PUT', {
      userId: memberForm.value.userId,
      role: memberForm.value.role,
      commissionBasis: isManager ? 'GMV' : memberForm.value.commissionBasis,
      commissionRateBps: isManager ? 0 : memberForm.value.commissionRateBps,
      commissionPerUnitCents: isManager ? 0 : perUnitCents
    });
    ElMessage.success('成员已保存（费用项/比例随时可改）');
    await membersCrud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '成员保存失败，请重试'));
  } finally {
    writeBusy.value = false;
  }
}

function memberActions(): CrudRowAction[] {
  return [
    { key: 'remove', label: '移除', icon: Box, type: 'danger', perm: 'ops:replenishment:edit' }
  ];
}

async function onMemberAction(payload: { key: string; row: RouteMember }): Promise<void> {
  if (payload.key !== 'remove' || !activeRoute.value || writeBusy.value) return;
  writeBusy.value = true;
  if (
    !(await confirmWrite(
      `确认把成员（userId=${payload.row.userId}）从「${activeRoute.value.routeName}」移除？移除后该成员不再计提成。`,
      '确认移除'
    ))
  ) {
    writeBusy.value = false;
    return;
  }
  try {
    await api.request(
      AdminEndpoints.lineRouteMemberRemove(activeRoute.value.id, payload.row.id),
      'DELETE'
    );
    ElMessage.success('已移除');
    await membersCrud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '移除失败'));
  } finally {
    writeBusy.value = false;
  }
}

function openChiefEditor(): void {
  chiefDraft.value = chiefRaw.value ?? '0';
  chiefDialogVisible.value = true;
}

function walletActions(row: Wallet): CrudRowAction[] {
  const balanceCents = Number(row.balanceCents) || 0;
  return [
    {
      key: 'payout',
      label: '标记打款',
      icon: Money,
      type: 'primary',
      // 审计 T6（2026-10-15）：对齐后端 OpsStaffWalletController（payout=ops:line-manager:edit）
      perm: 'ops:line-manager:edit',
      // §12 #92：余额为 0 时没有可打款金额（后端也会拒），在途时锁住本行——
      // 此前任意状态都能再点，一次误触就是第二笔出账。
      disabled: balanceCents <= 0 || payoutBusyId.value === row.staffUserId
    },
    { key: 'ledger', label: '流水', icon: Tickets, perm: 'ops:line-manager:list' }
  ];
}

async function onWalletAction(payload: { key: string; row: Wallet }): Promise<void> {
  if (payload.key === 'payout') openPayout(payload.row);
  else if (payload.key === 'ledger') await openLedger(payload.row);
}

function openPayout(row: Wallet): void {
  activeWallet.value = row;
  // §12 #92：不再默认填满全部余额——预填满值让「改金额」变成「删数字」，
  // 想打部分款的人极易顺手把整笔余额打出去（而余额是累计入账，打出去不可逆）。
  payoutYuan.value = 0;
  payoutRemark.value = '';
  payoutRequestNo.value =
    typeof crypto !== 'undefined' && 'randomUUID' in crypto
      ? crypto.randomUUID()
      : `STAFF_PAYOUT:${row.staffUserId}:${Date.now()}`;
  payoutDialogVisible.value = true;
}

async function submitPayout(): Promise<void> {
  const wallet = activeWallet.value;
  if (!wallet) return;
  // 在途守卫：按钮已有 loading，但 Enter/重复事件仍可能再次触发
  if (payoutSubmitting.value) return;
  const cents = yuanToCents(payoutYuan.value);
  const balanceCents = Number(wallet.balanceCents) || 0;
  if (cents == null || cents <= 0) {
    ElMessage.warning('打款金额必须大于 0');
    return;
  }
  if (cents > balanceCents) {
    ElMessage.warning(`打款金额不能超过可打款余额 ${yuan(balanceCents)}`);
    return;
  }
  const remainingCents = balanceCents - cents;
  try {
    // §12 #92：此前「确认出账」直接 POST，没有二次确认面。线下打款一旦记错人/记错金额，
    // 只能靠人工冲正。确认面必须给出：打给谁、打多少、打完剩多少。
    await ElMessageBox.confirm(
      `确认向补货员 ${wallet.staffUserId} 标记线下打款 ${yuan(cents)}？当前余额 ${yuan(balanceCents)}，打款后剩 ${yuan(remainingCents)}。该操作只登记台账，请确保线下已实际付款。`,
      '确认出账',
      { type: 'warning', confirmButtonText: '确认出账', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  payoutSubmitting.value = true;
  payoutBusyId.value = wallet.staffUserId;
  try {
    const applied = await api.request<boolean>(
      AdminEndpoints.staffWalletPayout(wallet.staffUserId),
      'POST',
      {
        amountCents: cents,
        remark: payoutRemark.value,
        requestNo: payoutRequestNo.value
      }
    );
    // applied=false 是幂等命中（同一 requestNo 已出过账），不能报成新出账
    ElMessage.success(applied ? '已标记出账' : '该笔已标记过，未重复出账');
    payoutDialogVisible.value = false;
    await walletsCrud.load();
  } catch (e) {
    // 原先这里空 catch，注释称"全局拦截器已提示"，但 admin 与 shared-api 都没有全局提示层
    // （P1-5）⇒ 打款失败时弹窗不关、列表不刷、零提示，运营会重复提交。
    // 弹窗保持打开，requestNo 复用同一幂等键，重试安全。
    ElMessage.error(errorMessage(e, '标记出账失败'));
  } finally {
    payoutSubmitting.value = false;
    payoutBusyId.value = 0;
  }
}

async function openLedger(row: Wallet): Promise<void> {
  activeWallet.value = row;
  ledgerDialogVisible.value = true;
  await ledgerCrud.load({ resetPage: true });
}

onMounted(() => {
  void loadChief();
  void loadManagerNames();
});
</script>

<style scoped>
.hint {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
.chief-line {
  margin-right: var(--space-2);
  font-size: 13px;
}
.chief-tag {
  margin-right: var(--space-1);
}
/* 打款弹窗的「最多可打款」提示：紧跟在金额输入后，同 PlatformFundView 的写法 */
.form-hint {
  margin-left: var(--space-2);
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
h4 {
  margin: 14px 0 6px;
}
</style>
