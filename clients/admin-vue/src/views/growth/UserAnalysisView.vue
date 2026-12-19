<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >用户分析<HelpTip
                content="活跃 / 新增 / 复购 / 沉睡 / 客单价（基于订单数据，无额外埋点）。"
                aria-label="用户分析说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-radio-group v-model="days" @change="load">
            <el-radio-button :value="7">近 7 天</el-radio-button>
            <el-radio-button :value="30">近 30 天</el-radio-button>
            <el-radio-button :value="90">近 90 天</el-radio-button>
          </el-radio-group>
          <el-button @click="onExportDormant">导出沉睡名单</el-button>
          <el-button @click="onExportRepeat">导出复购榜</el-button>
          <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
        </div>
      </div>
    </template>

    <div v-loading="loading" class="kpi-grid">
      <div class="kpi-card">
        <text class="kpi-label">活跃用户</text>
        <text class="kpi-value">{{ s?.activeUsers7d ?? '暂无' }}</text>
        <text class="kpi-sub">30 天 {{ s?.activeUsers30d ?? '暂无' }}</text>
      </div>
      <div class="kpi-card">
        <text class="kpi-label">新增用户</text>
        <text class="kpi-value">{{ s?.newUsers7d ?? '暂无' }}</text>
        <text class="kpi-sub">30 天 {{ s?.newUsers30d ?? '暂无' }}</text>
      </div>
      <div class="kpi-card">
        <text class="kpi-label">复购用户</text>
        <text class="kpi-value">{{ s?.repeatBuyer7d ?? '暂无' }}</text>
        <text class="kpi-sub">复购率 {{ pct(s?.repeatPurchaseRate7d) }}</text>
      </div>
      <div class="kpi-card">
        <text class="kpi-label">沉睡用户(30-90天)</text>
        <text class="kpi-value warn">{{ s?.dormantUsers30d ?? '暂无' }}</text>
        <text class="kpi-sub">近 30 天无消费</text>
      </div>
      <div class="kpi-card">
        <text class="kpi-label">累计用户</text>
        <text class="kpi-value">{{ s?.totalUsers ?? '暂无' }}</text>
        <text class="kpi-sub">有订单用户</text>
      </div>
      <div class="kpi-card">
        <text class="kpi-label">订单 / 营收</text>
        <text class="kpi-value">{{ s?.totalOrders ?? '暂无' }}</text>
        <text class="kpi-sub">{{ yuan(s?.totalRevenueCents) }}</text>
      </div>
      <div class="kpi-card">
        <text class="kpi-label">客单价</text>
        <text class="kpi-value">{{ yuan(s?.avgOrderValueCents) }}</text>
        <text class="kpi-sub">窗口期平均</text>
      </div>
    </div>

    <div class="split-grid">
      <el-card shadow="never" class="inner-card">
        <template #header><span class="inner-title">复购用户 TOP10（按累计消费）</span></template>
        <el-table :data="s?.topRepeatBuyers || []" size="small" empty-text="暂无数据">
          <el-table-column
            prop="userId"
            label="用户ID"
            width="90"
            class-name="col-text"
            label-class-name="col-text"
            show-overflow-tooltip
          />
          <el-table-column label="姓名/手机" min-width="120">
            <template #default="{ row }">{{ row.name || row.phone || '暂无' }}</template>
          </el-table-column>
          <el-table-column
            prop="orderCount"
            label="订单数"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            label="累计消费"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{
              yuan(
                row.totalSpentCents != null
                  ? row.totalSpentCents
                  : (yuanToCents(row.totalSpent ?? 0) ?? 0)
              )
            }}</template>
          </el-table-column>
          <el-table-column
            label="客单价"
            width="100"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ avgTicket(row) }}</template>
          </el-table-column>
        </el-table>
      </el-card>

      <el-card shadow="never" class="inner-card">
        <template #header>
          <div class="inner-head">
            <span class="inner-title">沉睡用户（30-90 天未消费）</span>
            <el-button
              v-if="canRecall"
              type="primary"
              size="small"
              :disabled="!s?.dormantUsers?.length"
              @click="openRecall"
              >一键召回</el-button
            >
          </div>
        </template>
        <el-table :data="s?.dormantUsers || []" size="small" empty-text="暂无数据">
          <el-table-column
            prop="userId"
            label="用户ID"
            width="100"
            class-name="col-text"
            label-class-name="col-text"
            show-overflow-tooltip
          />
          <el-table-column label="姓名/手机" min-width="120">
            <template #default="{ row }">{{ row.name || row.phone || '暂无' }}</template>
          </el-table-column>
          <el-table-column
            prop="orderCount"
            label="累计订单"
            width="80"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            label="上次消费"
            width="130"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ lastTime(row.lastOrderAt) }}</template>
          </el-table-column>
          <el-table-column
            label="累计消费"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{
              yuan(
                row.totalSpentCents != null
                  ? row.totalSpentCents
                  : (yuanToCents(row.totalSpent ?? 0) ?? 0)
              )
            }}</template>
          </el-table-column>
        </el-table>
      </el-card>
    </div>

    <el-dialog v-model="recallVisible" title="沉睡用户召回" destroy-on-close>
      <el-form label-width="auto">
        <el-form-item label="召回优惠券" required>
          <el-select
            v-model="recallCouponDefId"
            filterable
            placeholder="选择要发放的优惠券"
            style="width: 100%"
          >
            <el-option
              v-for="c in couponDefs"
              :key="c.couponDefId"
              :label="`${c.couponName}（${centsToYuanFixed(c.denominationCents)}元）`"
              :value="c.couponDefId"
            />
          </el-select>
        </el-form-item>
        <el-form-item label="目标人数">
          <span>{{ s?.dormantUsers30d ?? 0 }} 人（30-90 天沉睡名单，最多 1000 人）</span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="recallVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="recalling"
          :disabled="!recallCouponDefId"
          @click="doRecall"
          >确认发放并通知</el-button
        >
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { yuanTextNone as yuan, centsToYuanFixed, yuanToCents } from '@/utils/display';
import { computed, onMounted, ref } from 'vue';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { ElMessage } from 'element-plus';
import { Refresh } from '@element-plus/icons-vue';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import { useAuthStore } from '@/stores/auth';
import { useListCsv } from '@/composables/useListCsv';

type Row = {
  userId: number;
  phone?: string;
  name?: string;
  orderCount: number;
  totalSpentCents?: number;
  lastOrderAt?: number | null;
};

type Summary = {
  activeUsers7d: number;
  activeUsers30d: number;
  newUsers7d: number;
  newUsers30d: number;
  repeatBuyer7d: number;
  repeatPurchaseRate7d: number;
  dormantUsers30d: number;
  totalUsers: number;
  totalOrders: number;
  totalRevenueCents: number;
  avgOrderValueCents: number;
  topRepeatBuyers: Row[];
  dormantUsers: Row[];
};

const loading = ref(false);
const days = ref(30);
const s = ref<Summary | null>(null);
const couponDefs = ref<CouponDef[]>([]);
const recallVisible = ref(false);
const recalling = ref(false);
const recallCouponDefId = ref<number | undefined>(undefined);
const auth = useAuthStore();
const canRecall = computed(
  () => auth.hasPerm('ops:user-analysis:view') && auth.hasPerm('ops:coupon:create')
);

const { onExport: onExportDormant } = useListCsv({
  filePrefix: '沉睡用户名单',
  headers: ['用户ID', '姓名', '手机', '累计订单', '累计消费(元)', '上次消费'],
  toRows: () =>
    (s.value?.dormantUsers || []).map((r) => [
      r.userId,
      r.name || '',
      r.phone || '',
      r.orderCount,
      centsToYuanFixed(r.totalSpentCents ?? 0),
      lastTime(r.lastOrderAt)
    ])
});

const { onExport: onExportRepeat } = useListCsv({
  filePrefix: '复购用户TOP10',
  headers: ['用户ID', '姓名', '手机', '累计订单', '累计消费(元)'],
  toRows: () =>
    (s.value?.topRepeatBuyers || []).map((r) => [
      r.userId,
      r.name || '',
      r.phone || '',
      r.orderCount,
      centsToYuanFixed(r.totalSpentCents ?? 0)
    ])
});

onMounted(async () => {
  await Promise.all([load(), loadCouponDefs()]);
});

type CouponDef = {
  couponDefId: number;
  couponName: string;
  denominationCents: number;
};

// 🔴 过期响应守卫：天数切换连发请求时，慢的旧响应不得覆盖新结果（createLoadSeq 同款）
const loadSeq = createLoadSeq();

async function load() {
  const seq = loadSeq.begin();
  loading.value = true;
  try {
    const fresh = await api.request<Summary>(AdminEndpoints.growthUserAnalysis(days.value));
    if (!loadSeq.isCurrent(seq)) return;
    s.value = fresh;
  } catch (e) {
    if (!loadSeq.isCurrent(seq)) return;
    ElMessage.error(e instanceof Error ? e.message : '加载失败');
  } finally {
    loading.value = false;
  }
}

async function loadCouponDefs() {
  try {
    couponDefs.value =
      (await api.request<{ items: CouponDef[] }>(AdminEndpoints.couponDefinitionsCatalog, 'GET'))
        .items || [];
  } catch {
    couponDefs.value = [];
  }
}

function openRecall() {
  recallCouponDefId.value = undefined;
  recallVisible.value = true;
}

async function doRecall() {
  if (!recallCouponDefId.value) return;
  recalling.value = true;
  try {
    const result = await api.request<{ issuedCount: number; notifiedCount: number }>(
      AdminEndpoints.growthUserRecall,
      'POST',
      { couponDefId: recallCouponDefId.value, days: days.value }
    );
    ElMessage.success(`已向 ${result.issuedCount} 位用户发券并通知 ${result.notifiedCount} 人`);
    recallVisible.value = false;
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '召回失败');
  } finally {
    recalling.value = false;
  }
}

function pct(v?: number) {
  if (v == null || !Number.isFinite(v)) return '暂无';
  return `${(v * 100).toFixed(1)}%`;
}
function avgTicket(row: { orderCount?: number; totalSpentCents?: number; totalSpent?: number }) {
  const n = Number(row.orderCount || 0);
  if (n <= 0) return '暂无';
  const cents =
    row.totalSpentCents == null
      ? (yuanToCents(row.totalSpent ?? 0) ?? 0)
      : Number(row.totalSpentCents);
  return yuan(Math.round(cents / n));
}
function lastTime(value?: string | number | null) {
  if (value == null || value === '') return '暂无';
  const d = typeof value === 'number' ? new Date(value) : new Date(String(value));
  if (Number.isNaN(d.getTime())) return '暂无';
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}-${String(
    d.getDate()
  ).padStart(2, '0')}`;
}
</script>

<style scoped>
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(140px, 1fr));
  gap: 10px;
}
.kpi-card {
  padding: var(--space-3) 14px;
  border-radius: 10px;
  background: var(--el-fill-color-light);
  border: 1px solid var(--layout-border, #ebeef5);
  text-align: center;
}
.kpi-label {
  display: block;
  font-size: var(--admin-font-size-hint);
  color: var(--layout-muted);
}
.kpi-value {
  display: block;
  margin-top: 6px;
  font-size: var(--admin-font-size-display-lg);
  font-weight: 700;
  color: var(--layout-text);
}
.kpi-value.warn {
  color: #b45309;
}
.kpi-sub {
  display: block;
  margin-top: var(--space-1);
  font-size: var(--admin-font-size-sm);
  color: #9aa4a0;
}
.split-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: var(--space-4);
  margin-top: 18px;
}
@media (max-width: 1100px) {
  .split-grid {
    grid-template-columns: 1fr;
  }
}
.inner-card {
  border: 1px solid #eef2ef;
}
.inner-title {
  font-weight: 600;
}
.inner-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
}
</style>
