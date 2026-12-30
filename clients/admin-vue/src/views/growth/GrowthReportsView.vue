<template>
  <el-card class="page-card report-page" shadow="never" data-testid="growth-reports-page">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >增长报表<HelpTip
                content="积分负债 / 增长成本 / 首单漏斗 / 召回明细 / 客服满意度。各 tab 按后端权限显隐，无权限不请求；导出与当前筛选同范围。"
                aria-label="增长报表说明"
            /></span>
          </div>
        </div>
      </div>
    </template>

    <el-empty v-if="visibleTabs.length === 0" description="暂无任一报表查看权限" />
    <el-tabs v-else v-model="tab" v-stable-tabs @tab-change="onTabChange">
      <!-- 积分负债 -->
      <el-tab-pane v-if="canPoints" label="积分负债" name="points">
        <el-form inline class="filter-bar" @submit.prevent="loadPoints">
          <el-form-item class="filter-item-actions">
            <el-button type="primary" :loading="pointsLoading" @click="loadPoints">刷新</el-button>
            <el-button :disabled="!points" @click="exportPoints">导出 CSV</el-button>
          </el-form-item>
        </el-form>
        <InlineNotice v-if="pointsError" type="error" :title="pointsError" />
        <el-descriptions v-if="points" :column="3" border>
          <el-descriptions-item label="总负债积分">{{
            num(points.totalLiabilityPoints)
          }}</el-descriptions-item>
          <el-descriptions-item label="会员可用积分">{{
            num(points.memberAvailablePoints)
          }}</el-descriptions-item>
          <el-descriptions-item label="批次/可用漂移">{{
            num(points.lotVsAvailableDrift)
          }}</el-descriptions-item>
          <el-descriptions-item label="估算面值">{{
            yuan(points.estimatedFaceCents)
          }}</el-descriptions-item>
          <el-descriptions-item label="面值口径">{{
            faceBasisLabel(points.faceValueBasis)
          }}</el-descriptions-item>
          <el-descriptions-item label="历史核销率">{{
            bps(points.historicalRedemptionRateBps)
          }}</el-descriptions-item>
          <el-descriptions-item label="30天内到期">{{
            num(points.dueWithin30dPoints)
          }}</el-descriptions-item>
          <el-descriptions-item label="31-60天到期">{{
            num(points.due31To60dPoints)
          }}</el-descriptions-item>
          <el-descriptions-item label="61-90天到期">{{
            num(points.due61To90dPoints)
          }}</el-descriptions-item>
          <el-descriptions-item label="90天后到期">{{
            num(points.dueAfter90dPoints)
          }}</el-descriptions-item>
          <el-descriptions-item label="永不过期">{{
            num(points.nonExpiringPoints)
          }}</el-descriptions-item>
          <el-descriptions-item label="预计核销积分">{{
            num(points.expectedRedeemPoints)
          }}</el-descriptions-item>
          <el-descriptions-item label="预计核销面值">{{
            yuan(points.expectedRedeemFaceCents)
          }}</el-descriptions-item>
          <el-descriptions-item label="待扣积分">{{
            num(points.pendingClawbackPoints)
          }}</el-descriptions-item>
          <el-descriptions-item label="待扣会员数">{{
            num(points.pendingClawbackMemberCount)
          }}</el-descriptions-item>
          <el-descriptions-item label="生成时间">{{
            formatTime(points.generatedAt)
          }}</el-descriptions-item>
        </el-descriptions>
      </el-tab-pane>

      <!-- 增长成本 -->
      <el-tab-pane v-if="canMarketing" label="增长成本" name="cost">
        <InlineNotice
          type="warning"
          title="口径：发生额台账，退款冲回尚未接入，金额为发生额而非净额。"
        />
        <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="loadCost">
          <el-form-item label="月份" class="filter-item-sm">
            <el-date-picker
              v-model="costMonth"
              type="month"
              value-format="YYYY-MM"
              placeholder="当月"
              clearable
            />
          </el-form-item>
          <el-form-item label="商户编号" class="filter-item-grow">
            <el-input
              v-model="costMerchantId"
              clearable
              placeholder="全部（仅全局账号）"
              @keyup.enter="loadCost"
            />
          </el-form-item>
          <el-form-item class="filter-item-actions">
            <el-button type="primary" :loading="costLoading" @click="loadCost">查询</el-button>
            <el-button :disabled="costRows.length === 0" @click="exportCost">导出 CSV</el-button>
          </el-form-item>
        </el-form>
        <InlineNotice v-if="costError" type="error" :title="costError" />
        <CrudTable :table="costCrud" pref-key="growth-cost" empty-text="暂无增长成本记录">
          <el-table-column prop="merchant_id" label="商户" min-width="140" class-name="col-text" />
          <el-table-column label="来源" min-width="150" class-name="col-text">
            <template #default="{ row }">{{ costSourceLabel(row.source_type) }}</template>
          </el-table-column>
          <el-table-column
            prop="entry_count"
            label="笔数"
            width="90"
            align="center"
            class-name="col-status"
          />
          <el-table-column label="总成本" width="130" align="right" class-name="col-money">
            <template #default="{ row }">{{ yuan(row.total_cents) }}</template>
          </el-table-column>
          <el-table-column label="平台承担" width="130" align="right" class-name="col-money">
            <template #default="{ row }">{{ yuan(row.platform_cents) }}</template>
          </el-table-column>
          <el-table-column label="商户承担" width="130" align="right" class-name="col-money">
            <template #default="{ row }">{{ yuan(row.merchant_cents) }}</template>
          </el-table-column>
        </CrudTable>
      </el-tab-pane>

      <!-- 首单漏斗 -->
      <el-tab-pane v-if="canUserAnalysis" label="首单漏斗" name="funnel">
        <InlineNotice
          type="info"
          title="口径：扫码未开门无会话行不计入扫码/开门；窗口默认近30天、上限366天。"
        />
        <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="loadFunnel">
          <el-form-item label="日期范围">
            <el-date-picker
              v-model="funnelRange"
              type="daterange"
              value-format="YYYY-MM-DD"
              start-placeholder="开始"
              end-placeholder="结束"
              clearable
            />
          </el-form-item>
          <el-form-item label="拆分">
            <el-select v-model="funnelGroupBy" style="width: 120px">
              <el-option label="按日" value="day" />
              <el-option label="按设备" value="device" />
            </el-select>
          </el-form-item>
          <el-form-item class="filter-item-actions">
            <el-button type="primary" :loading="funnelLoading" @click="loadFunnel">查询</el-button>
            <el-button :disabled="funnelRows.length === 0" @click="exportFunnel"
              >导出 CSV</el-button
            >
          </el-form-item>
        </el-form>
        <InlineNotice v-if="funnelError" type="error" :title="funnelError" />
        <CrudTable :table="funnelCrud" pref-key="growth-funnel" empty-text="暂无漏斗数据">
          <el-table-column
            prop="dimension"
            :label="funnelGroupBy === 'device' ? '设备' : '日期'"
            min-width="150"
            class-name="col-text"
          />
          <el-table-column
            prop="registered_users"
            label="注册"
            width="100"
            align="center"
            class-name="col-status"
          />
          <el-table-column
            prop="scanned_or_opened_users"
            label="扫码/开门"
            width="110"
            align="center"
            class-name="col-status"
          />
          <el-table-column
            prop="first_order_users"
            label="首单"
            width="100"
            align="center"
            class-name="col-status"
          />
          <el-table-column label="首单转化" width="110" align="center" class-name="col-status">
            <template #default="{ row }">{{
              rate(row.first_order_users, row.registered_users)
            }}</template>
          </el-table-column>
          <el-table-column
            prop="second_order_7d_users"
            label="7天二单"
            width="100"
            align="center"
            class-name="col-status"
          />
          <el-table-column
            prop="second_order_30d_users"
            label="30天二单"
            width="110"
            align="center"
            class-name="col-status"
          />
        </CrudTable>
      </el-tab-pane>

      <!-- 召回明细 -->
      <el-tab-pane v-if="canUserAnalysis" label="召回明细" name="recall">
        <InlineNotice
          type="info"
          title="口径：10% 哈希对照组（不发券）、30 天冷却跳过；点批次行查看逐人明细。"
        />
        <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="searchBatches">
          <el-form-item label="关键词" class="filter-item-grow">
            <el-input
              v-model="batchKeyword"
              clearable
              placeholder="批次号 / 券定义号"
              @keyup.enter="searchBatches"
              @clear="searchBatches"
            />
          </el-form-item>
          <el-form-item class="filter-item-actions">
            <el-button type="primary" @click="searchBatches">查询</el-button>
          </el-form-item>
        </el-form>
        <CrudTable
          :table="batchesCrud"
          pref-key="growth-recall-batches"
          row-key="batch_id"
          :actions="batchActions"
          :action-width="110"
          actions-testid="recall-batch"
          empty-text="暂无召回批次"
          @action="onBatchAction"
        >
          <el-table-column prop="batch_id" label="批次号" width="100" class-name="col-text" />
          <el-table-column prop="coupon_def_id" label="券定义" width="110" class-name="col-text" />
          <el-table-column
            prop="dormant_days"
            label="沉睡天数"
            width="100"
            align="center"
            class-name="col-status"
          />
          <el-table-column
            prop="target_count"
            label="目标"
            width="90"
            align="center"
            class-name="col-status"
          />
          <el-table-column
            prop="treatment_count"
            label="治疗组"
            width="90"
            align="center"
            class-name="col-status"
          />
          <el-table-column
            prop="control_count"
            label="对照组"
            width="90"
            align="center"
            class-name="col-status"
          />
          <el-table-column
            prop="cooldown_skipped_count"
            label="冷却跳过"
            width="100"
            align="center"
            class-name="col-status"
          />
          <el-table-column
            prop="issued_count"
            label="已发券"
            width="90"
            align="center"
            class-name="col-status"
          />
          <el-table-column label="创建时间" width="160" align="center" class-name="col-status">
            <template #default="{ row }">{{ formatTime(row.created_at) }}</template>
          </el-table-column>
        </CrudTable>

        <template v-if="selectedBatchId != null">
          <el-divider>批次 {{ selectedBatchId }} 目标明细</el-divider>
          <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="searchTargets">
            <el-form-item label="用户编号" class="filter-item-grow">
              <el-input
                v-model="targetKeyword"
                clearable
                placeholder="用户编号包含匹配"
                @keyup.enter="searchTargets"
                @clear="searchTargets"
              />
            </el-form-item>
            <el-form-item label="分组">
              <el-select
                v-model="targetGroup"
                clearable
                placeholder="全部"
                style="width: 120px"
                @change="searchTargets"
              >
                <el-option label="治疗组" value="TREATMENT" />
                <el-option label="对照组" value="CONTROL" />
              </el-select>
            </el-form-item>
            <el-form-item label="状态">
              <el-select
                v-model="targetStatus"
                clearable
                placeholder="全部"
                style="width: 140px"
                @change="searchTargets"
              >
                <el-option label="已发券" value="ISSUED" />
                <el-option label="对照保留" value="CONTROL_HELD" />
                <el-option label="冷却跳过" value="SKIPPED_COOLDOWN" />
              </el-select>
            </el-form-item>
            <el-form-item class="filter-item-actions">
              <el-button type="primary" @click="searchTargets">查询</el-button>
              <el-button :loading="targetExporting" @click="exportTargets"
                >导出 CSV（同筛选全量）</el-button
              >
            </el-form-item>
          </el-form>
          <CrudTable
            :table="targetsCrud"
            pref-key="growth-recall-targets"
            row-key="user_id"
            empty-text="该批次暂无匹配目标"
          >
            <el-table-column label="用户" min-width="140" class-name="col-text">
              <template #default="{ row }">用户 …{{ String(row.user_id).slice(-4) }}</template>
            </el-table-column>
            <el-table-column label="分组" width="110" align="center" class-name="col-status">
              <template #default="{ row }">{{ groupLabel(row.group_type) }}</template>
            </el-table-column>
            <el-table-column label="状态" width="120" align="center" class-name="col-status">
              <template #default="{ row }">{{ targetStatusLabel(row.status) }}</template>
            </el-table-column>
            <el-table-column prop="coupon_id" label="券编号" min-width="130" class-name="col-text">
              <template #default="{ row }">{{ row.coupon_id ?? '—' }}</template>
            </el-table-column>
            <el-table-column label="通知时间" width="160" align="center" class-name="col-status">
              <template #default="{ row }">{{
                row.notified_at ? formatTime(row.notified_at) : '—'
              }}</template>
            </el-table-column>
          </CrudTable>
        </template>
      </el-tab-pane>

      <!-- 客服满意度 -->
      <el-tab-pane v-if="canSatisfaction" label="客服满意度" name="satisfaction">
        <el-form inline class="filter-bar" @submit.prevent="loadSatisfaction">
          <el-form-item label="近 N 天">
            <el-input-number v-model="satisfactionDays" :min="1" :max="365" />
          </el-form-item>
          <el-form-item class="filter-item-actions">
            <el-button type="primary" :loading="satisfactionLoading" @click="loadSatisfaction"
              >查询</el-button
            >
            <el-button :disabled="!satisfaction" @click="exportSatisfaction">导出 CSV</el-button>
          </el-form-item>
        </el-form>
        <InlineNotice v-if="satisfactionError" type="error" :title="satisfactionError" />
        <template v-if="satisfaction">
          <el-divider>争议处理满意度</el-divider>
          <CrudTable
            :table="disputeScoreCrud"
            pref-key="growth-dispute-score"
            :show-refresh="false"
            empty-text="暂无争议评分"
          >
            <el-table-column label="处理人" min-width="160" class-name="col-text">
              <template #default="{ row }">{{
                row.assignee || `处理人 …${String(row.handler_id).slice(-4)}`
              }}</template>
            </el-table-column>
            <el-table-column
              prop="rating_count"
              label="评分笔数"
              width="110"
              align="center"
              class-name="col-status"
            />
            <el-table-column label="平均分" width="110" align="center" class-name="col-status">
              <template #default="{ row }">{{ avg(row.avg_rating) }}</template>
            </el-table-column>
          </CrudTable>
          <el-divider>反馈处理满意度</el-divider>
          <CrudTable
            :table="feedbackScoreCrud"
            pref-key="growth-feedback-score"
            :show-refresh="false"
            empty-text="暂无反馈评分"
          >
            <el-table-column label="处理人" min-width="160" class-name="col-text">
              <template #default="{ row }">处理人 …{{ String(row.handler_id).slice(-4) }}</template>
            </el-table-column>
            <el-table-column
              prop="rating_count"
              label="评分笔数"
              width="110"
              align="center"
              class-name="col-status"
            />
            <el-table-column label="平均分" width="110" align="center" class-name="col-status">
              <template #default="{ row }">{{ avg(row.avg_rating) }}</template>
            </el-table-column>
          </CrudTable>
        </template>
      </el-tab-pane>
    </el-tabs>
  </el-card>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage } from 'element-plus';
import { View } from '@element-plus/icons-vue';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { useAuthStore } from '@/stores/auth';
import { yuanText as yuan, centsToYuanCsv, bpsText, rateText } from '@/utils/display';
import HelpTip from '@/components/HelpTip.vue';
import InlineNotice from '@/components/InlineNotice.vue';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { downloadCsv as downloadCsvFile } from '@/utils/csv';

type Row = Record<string, any>;
const auth = useAuthStore();
const route = useRoute();
const router = useRouter();
const canPoints = computed(() => auth.hasPerm('ops:points:list'));
const canMarketing = computed(() => auth.hasPerm('ops:marketing-roi:view'));
const canUserAnalysis = computed(() => auth.hasPerm('ops:user-analysis:view'));
const canSatisfaction = computed(() => auth.hasPerm('ops:dispute:satisfaction'));
const visibleTabs = computed(() =>
  [
    canPoints.value ? 'points' : '',
    canMarketing.value ? 'cost' : '',
    canUserAnalysis.value ? 'funnel' : '',
    canUserAnalysis.value ? 'recall' : '',
    canSatisfaction.value ? 'satisfaction' : ''
  ].filter(Boolean)
);
const requestedTab = typeof route.query.tab === 'string' ? route.query.tab : '';
const tab = ref(
  visibleTabs.value.includes(requestedTab) ? requestedTab : visibleTabs.value[0] || 'points'
);

function num(v: unknown) {
  return v == null ? '未统计' : Number(v).toLocaleString('zh-CN');
}
function bps(v: unknown) {
  return bpsText(v);
}
function rate(numerator: unknown, denominator: unknown) {
  const d = Number(denominator || 0);
  return d > 0 ? rateText(Number(numerator || 0) / d, { digits: 1 }) : '—';
}
function avg(v: unknown) {
  return v == null ? '—' : Number(v).toFixed(2);
}
function formatTime(v: unknown) {
  return v ? formatDateTimeMinute(String(v)) : '—';
}
function faceBasisLabel(v: unknown) {
  return v === 'ACTIVE_REDEEM_ITEMS_WEIGHTED'
    ? '在售兑换品加权'
    : v === 'FALLBACK_1_POINT_1_CENT'
      ? '兜底 1 分=1 积分'
      : String(v || '未知');
}
function costSourceLabel(v: string) {
  return (
    (
      {
        PROMOTION_ACTIVITY: '促销活动',
        MEMBER_DISCOUNT: '会员折扣',
        POINTS_REDEEM_COUPON: '积分兑券',
        INVITE: '邀请',
        RECALL: '召回'
      } as Record<string, string>
    )[v] ||
    v ||
    '未知'
  );
}
function groupLabel(v?: string) {
  return v === 'CONTROL'
    ? '对照组'
    : v === 'TREATMENT'
      ? '治疗组'
      : v
        ? `未知分组（${v}）`
        : '未知分组';
}
function targetStatusLabel(v: string) {
  return v === 'ISSUED'
    ? '已发券'
    : v === 'CONTROL_HELD'
      ? '对照保留'
      : v === 'SKIPPED_COOLDOWN'
        ? '冷却跳过'
        : v || '未知';
}

// 走共享 downloadCsv：自写拼接无公式注入防护（=cmd 等单元格会被 Excel 当公式）
function downloadCsv(filePrefix: string, headers: string[], rows: Array<Array<string | number>>) {
  downloadCsvFile(`${filePrefix}.csv`, headers, rows);
}

// ── 积分负债 ──
const points = ref<Row | null>(null);
const pointsLoading = ref(false);
const pointsError = ref('');
async function loadPoints() {
  if (!canPoints.value) return;
  pointsLoading.value = true;
  pointsError.value = '';
  try {
    points.value = await api.request<Row>(AdminEndpoints.growthPointsLiability, 'GET');
  } catch (e) {
    pointsError.value = e instanceof Error ? e.message : '积分负债加载失败';
  } finally {
    pointsLoading.value = false;
  }
}
function exportPoints() {
  if (!points.value) return;
  const p = points.value;
  downloadCsv(
    '积分负债',
    ['指标', '值'],
    [
      ['总负债积分', p.totalLiabilityPoints ?? ''],
      ['会员可用积分', p.memberAvailablePoints ?? ''],
      ['批次/可用漂移', p.lotVsAvailableDrift ?? ''],
      ['估算面值（元）', centsToYuanCsv(p.estimatedFaceCents)],
      ['面值口径', faceBasisLabel(p.faceValueBasis)],
      ['30天内到期', p.dueWithin30dPoints ?? ''],
      ['31-60天到期', p.due31To60dPoints ?? ''],
      ['61-90天到期', p.due61To90dPoints ?? ''],
      ['90天后到期', p.dueAfter90dPoints ?? ''],
      ['永不过期', p.nonExpiringPoints ?? ''],
      ['历史核销率', bps(p.historicalRedemptionRateBps)],
      ['预计核销积分', p.expectedRedeemPoints ?? ''],
      ['预计核销面值（元）', centsToYuanCsv(p.expectedRedeemFaceCents)],
      ['待扣积分', p.pendingClawbackPoints ?? ''],
      ['待扣会员数', p.pendingClawbackMemberCount ?? ''],
      ['生成时间', formatTime(p.generatedAt)]
    ]
  );
}

// ── 增长成本 ──
const costMonth = ref('');
const costMerchantId = ref('');
const costRows = ref<Row[]>([]);
const costApplied = ref({ month: '', merchantId: '' });
let costSeq = 0;
const costLoading = ref(false);
const costError = ref('');
// 成本表走 CrudTable（裸 el-table 门禁）；接口返回全量聚合行，costRows 保留全量供导出
const costCrud = useCrudTable<Row>({
  rowKey: (r) => `${r.merchant_id}|${r.source_type}`,
  autoLoad: false,
  fetchPage: async () => {
    if (!canMarketing.value) return [];
    const seq = ++costSeq;
    const snapshot = { month: costMonth.value, merchantId: costMerchantId.value.trim() };
    costLoading.value = true;
    costError.value = '';
    try {
      const q = new URLSearchParams();
      if (snapshot.month) q.set('month', snapshot.month);
      if (snapshot.merchantId) q.set('merchantId', snapshot.merchantId);
      const rows = (await api.request<Row[]>(AdminEndpoints.growthCostMonthlyBill(q), 'GET')) || [];
      if (seq !== costSeq) return rows;
      costRows.value = rows;
      costApplied.value = snapshot;
      return costRows.value;
    } catch (e) {
      if (seq !== costSeq) return [];
      costError.value = e instanceof Error ? e.message : '增长成本加载失败';
      costRows.value = [];
      return [];
    } finally {
      if (seq === costSeq) costLoading.value = false;
    }
  }
});
async function loadCost() {
  if (!canMarketing.value) return;
  await costCrud.search();
}
function exportCost() {
  downloadCsv(
    `增长成本${costApplied.value.month ? `-${costApplied.value.month}` : ''}`,
    ['商户', '来源', '笔数', '总成本（元）', '平台承担（元）', '商户承担（元）'],
    costRows.value.map((r) => [
      r.merchant_id ?? '',
      costSourceLabel(r.source_type),
      r.entry_count ?? '',
      centsToYuanCsv(r.total_cents),
      centsToYuanCsv(r.platform_cents),
      centsToYuanCsv(r.merchant_cents)
    ])
  );
}

// ── 首单漏斗 ──
const funnelRange = ref<string[] | null>(null);
const funnelGroupBy = ref('day');
const funnelRows = ref<Row[]>([]);
const funnelAppliedGroupBy = ref('day');
let funnelSeq = 0;
const funnelLoading = ref(false);
const funnelError = ref('');
// 漏斗表走 CrudTable（裸 el-table 门禁）；接口返回全量行，funnelRows 保留全量供导出
const funnelCrud = useCrudTable<Row>({
  rowKey: (r) => String(r.dimension),
  autoLoad: false,
  fetchPage: async () => {
    if (!canUserAnalysis.value) return [];
    const seq = ++funnelSeq;
    const snapshot = {
      groupBy: funnelGroupBy.value,
      from: funnelRange.value?.[0] || '',
      to: funnelRange.value?.[1] || ''
    };
    funnelLoading.value = true;
    funnelError.value = '';
    try {
      const q = new URLSearchParams({ groupBy: snapshot.groupBy });
      if (snapshot.from) q.set('from', snapshot.from);
      if (snapshot.to) q.set('to', snapshot.to);
      const rows = (await api.request<Row[]>(AdminEndpoints.growthFunnel(q), 'GET')) || [];
      if (seq !== funnelSeq) return rows;
      funnelRows.value = rows;
      funnelAppliedGroupBy.value = snapshot.groupBy;
      return funnelRows.value;
    } catch (e) {
      if (seq !== funnelSeq) return [];
      funnelError.value = e instanceof Error ? e.message : '漏斗加载失败';
      funnelRows.value = [];
      return [];
    } finally {
      if (seq === funnelSeq) funnelLoading.value = false;
    }
  }
});
async function loadFunnel() {
  if (!canUserAnalysis.value) return;
  await funnelCrud.search();
}
function exportFunnel() {
  downloadCsv(
    '首单漏斗',
    [
      funnelAppliedGroupBy.value === 'device' ? '设备' : '日期',
      '注册',
      '扫码/开门',
      '首单',
      '首单转化',
      '7天二单',
      '30天二单'
    ],
    funnelRows.value.map((r) => [
      r.dimension ?? '',
      r.registered_users ?? '',
      r.scanned_or_opened_users ?? '',
      r.first_order_users ?? '',
      rate(r.first_order_users, r.registered_users),
      r.second_order_7d_users ?? '',
      r.second_order_30d_users ?? ''
    ])
  );
}

// ── 召回明细 ──
const batchKeyword = ref('');
const batchesCrud = useCrudTable<Row>({
  rowKey: (r) => r.batch_id,
  // 无 user-analysis 权限时 tab 不渲染，autoLoad 仍会首查 403：改进入 tab 时显式查
  autoLoad: false,
  fetchPage: (params) => {
    if (!canUserAnalysis.value) return Promise.resolve({ items: [], total: 0 });
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    if (batchKeyword.value.trim()) q.set('q', batchKeyword.value.trim());
    return api.request<{ items: Row[]; total: number }>(
      AdminEndpoints.growthRecallBatches(q),
      'GET'
    );
  },
  errorMessage: '召回批次加载失败，请重试'
});
function searchBatches() {
  void batchesCrud.search();
}
const batchActions = (): CrudRowAction[] => [
  { key: 'targets', label: '目标明细', icon: View, type: 'primary' }
];
const selectedBatchId = ref<number | null>(null);
function onBatchAction({ key, row }: { key: string; row: Row }) {
  if (key !== 'targets') return;
  selectedBatchId.value = Number(row.batch_id);
  void targetsCrud.search();
}
const targetKeyword = ref('');
const targetGroup = ref('');
const targetStatus = ref('');
type TargetFilter = { q: string; groupType: string; status: string };
function currentTargetFilter(): TargetFilter {
  return {
    q: targetKeyword.value.trim(),
    groupType: targetGroup.value,
    status: targetStatus.value
  };
}
function targetQuery(page: number, size: number, f: TargetFilter = currentTargetFilter()) {
  const q = new URLSearchParams({ page: String(page), size: String(size) });
  if (f.q) q.set('q', f.q);
  if (f.groupType) q.set('groupType', f.groupType);
  if (f.status) q.set('status', f.status);
  return q;
}
const targetsCrud = useCrudTable<Row>({
  rowKey: (r) => r.user_id,
  autoLoad: false,
  fetchPage: (params) => {
    if (selectedBatchId.value == null) return Promise.resolve({ items: [], total: 0 });
    return api.request<{ items: Row[]; total: number }>(
      AdminEndpoints.growthRecallBatchTargets(
        selectedBatchId.value,
        targetQuery(params.page, params.size)
      ),
      'GET'
    );
  },
  errorMessage: '召回目标明细加载失败，请重试'
});
function searchTargets() {
  void targetsCrud.search();
}
const targetExporting = ref(false);
async function exportTargets() {
  if (selectedBatchId.value == null || targetExporting.value) return;
  // 快照批次与筛选：导出途中切批次/改筛选不得混批
  const batchId = selectedBatchId.value;
  const filter = currentTargetFilter();
  targetExporting.value = true;
  try {
    const all: Row[] = [];
    let page = 0;
    let total = 0;
    do {
      const data = await api.request<{ items: Row[]; total: number }>(
        AdminEndpoints.growthRecallBatchTargets(batchId, targetQuery(page, 100, filter)),
        'GET'
      );
      total = data.total || 0;
      all.push(...(data.items || []));
      page += 1;
    } while (all.length < total && page < 50);
    if (all.length < total) {
      ElMessage.warning(`目标共 ${total} 条，仅导出前 ${all.length} 条（上限 5000）`);
    }
    downloadCsv(
      `召回批次${batchId}目标明细`,
      ['用户编号尾号', '分组', '状态', '券编号', '通知时间'],
      all.map((r) => [
        `…${String(r.user_id).slice(-4)}`,
        groupLabel(r.group_type),
        targetStatusLabel(r.status),
        r.coupon_id ?? '',
        r.notified_at ? formatTime(r.notified_at) : ''
      ])
    );
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '导出失败');
  } finally {
    targetExporting.value = false;
  }
}

// ── 客服满意度 ──
const satisfactionDays = ref(30);
const satisfactionAppliedDays = ref(30);
const satisfaction = ref<Row | null>(null);
const satisfactionLoading = ref(false);
const satisfactionError = ref('');
// 满意度两表走 CrudTable（裸 el-table 门禁）；数据随满意度接口一次返回，fetchPage 只读本地快照
const disputeScoreCrud = useCrudTable<Row>({
  rowKey: (r) => String(r.handler_id),
  autoLoad: false,
  fetchPage: () => Promise.resolve(satisfaction.value?.disputeByHandler || [])
});
const feedbackScoreCrud = useCrudTable<Row>({
  rowKey: (r) => String(r.handler_id),
  autoLoad: false,
  fetchPage: () => Promise.resolve(satisfaction.value?.feedbackByHandler || [])
});
async function loadSatisfaction() {
  if (!canSatisfaction.value) return;
  satisfactionLoading.value = true;
  satisfactionError.value = '';
  try {
    const days = satisfactionDays.value;
    satisfaction.value = await api.request<Row>(
      AdminEndpoints.disputeSatisfactionReport(days),
      'GET'
    );
    satisfactionAppliedDays.value = days;
    await Promise.all([disputeScoreCrud.search(), feedbackScoreCrud.search()]);
  } catch (e) {
    satisfactionError.value = e instanceof Error ? e.message : '满意度加载失败';
  } finally {
    satisfactionLoading.value = false;
  }
}
function exportSatisfaction() {
  if (!satisfaction.value) return;
  const rows: Array<Array<string | number>> = [];
  for (const r of satisfaction.value.disputeByHandler || []) {
    rows.push([
      '争议',
      r.assignee || `处理人 …${String(r.handler_id).slice(-4)}`,
      r.rating_count ?? '',
      avg(r.avg_rating)
    ]);
  }
  for (const r of satisfaction.value.feedbackByHandler || []) {
    rows.push([
      '反馈',
      `处理人 …${String(r.handler_id).slice(-4)}`,
      r.rating_count ?? '',
      avg(r.avg_rating)
    ]);
  }
  downloadCsv(
    `客服满意度-近${satisfactionAppliedDays.value}天`,
    ['类型', '处理人', '评分笔数', '平均分'],
    rows
  );
}

const loaded = new Set<string>();
function loadTab(name: string) {
  if (loaded.has(name)) return;
  loaded.add(name);
  if (name === 'points') void loadPoints();
  else if (name === 'cost') void loadCost();
  else if (name === 'funnel') void loadFunnel();
  else if (name === 'satisfaction') void loadSatisfaction();
  else if (name === 'recall' && canUserAnalysis.value) void batchesCrud.load();
}
function onTabChange(name: string | number) {
  const next = String(name);
  void router.replace({ query: { ...route.query, tab: next } });
  loadTab(next);
}
loadTab(tab.value);
</script>
