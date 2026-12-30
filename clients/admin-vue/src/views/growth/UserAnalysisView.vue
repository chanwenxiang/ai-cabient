<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >用户分析<HelpTip
                content="基于已支付类订单（PAID/COMPLETED/PARTIAL_REFUNDED/REFUNDED，含全额退款单），无额外埋点。窗口选择只影响「订单/营收/客单价」；活跃/新增/复购为固定近7/30天，沉睡恒为末单30-90天前。营收为订单金额毛额（不减退款），且不含无用户ID订单，与销售报表净营收不可直接对账。新增=窗口内首单用户（非注册），活跃=窗口内有单用户。姓名/手机为脱敏值，名单导出需报表导出权限。"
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
          <!-- 纯前端 CSV（后端无导出端点，数据来自已加载的 summary）：双码 AND 门禁对齐
               安全路2 导出惯例——查看码 ops:user-analysis:view + 报表导出码 ops:report:export，
               只持查看权不得批量导出沉睡名单（上限 1000 人）；姓名/手机后端已脱敏、前端再兜底。 -->
          <el-button
            v-hasPermi.all="['ops:user-analysis:view', 'ops:report:export']"
            :disabled="loading || !s"
            @click="onExportDormant"
            >导出沉睡名单</el-button
          >
          <el-button
            v-hasPermi.all="['ops:user-analysis:view', 'ops:report:export']"
            :disabled="loading || !s"
            @click="onExportRepeat"
            >导出复购榜</el-button
          >
          <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
        </div>
      </div>
    </template>

    <InlineNotice
      v-if="loadFailed && s"
      type="warning"
      :closable="false"
      show-icon
      :title="`刷新失败，当前显示的是上次成功加载的数据（近${loadedDays}天窗口），不是最新值`"
      style="margin-bottom: 12px"
    />
    <div v-loading="loading" class="kpi-grid">
      <div class="kpi-card">
        <text class="kpi-label">活跃用户（近7天有单）</text>
        <text class="kpi-value">{{ s?.activeUsers7d ?? '暂无' }}</text>
        <text class="kpi-sub">近30天 {{ s?.activeUsers30d ?? '暂无' }}（固定窗口）</text>
      </div>
      <div class="kpi-card">
        <text class="kpi-label">首单用户（近7天）</text>
        <text class="kpi-value">{{ s?.newUsers7d ?? '暂无' }}</text>
        <text class="kpi-sub">近30天 {{ s?.newUsers30d ?? '暂无' }}（非注册数）</text>
      </div>
      <div class="kpi-card">
        <text class="kpi-label">复购用户（近7天≥2单）</text>
        <text class="kpi-value">{{ s?.repeatBuyer7d ?? '暂无' }}</text>
        <text class="kpi-sub">复购率 {{ pct(s?.repeatPurchaseRate7d) }}（分母=近7天活跃）</text>
      </div>
      <div class="kpi-card">
        <text class="kpi-label">沉睡用户（末单30-90天前）</text>
        <text class="kpi-value warn">{{ s?.dormantUsers30d ?? '暂无' }}</text>
        <text class="kpi-sub">不含90天以上未消费</text>
      </div>
      <div class="kpi-card">
        <text class="kpi-label">累计有单用户</text>
        <text class="kpi-value">{{ s?.totalUsers ?? '暂无' }}</text>
        <text class="kpi-sub">非注册用户总数</text>
      </div>
      <div class="kpi-card">
        <text class="kpi-label">近{{ loadedDays }}天订单 / 毛营收</text>
        <text class="kpi-value">{{ s?.totalOrders ?? '暂无' }}</text>
        <text class="kpi-sub">{{ yuan(s?.totalRevenueCents) }}（不减退款）</text>
      </div>
      <div class="kpi-card">
        <text class="kpi-label">客单价（近{{ loadedDays }}天）</text>
        <text class="kpi-value">{{ yuan(s?.avgOrderValueCents) }}</text>
        <text class="kpi-sub">毛营收/订单，0单显暂无</text>
      </div>
    </div>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="applyKeyword">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="用户ID / 姓名 / 手机（脱敏值，名单内筛选）"
          @keyup.enter="applyKeyword"
          @clear="applyKeyword"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="applyKeyword">查询</el-button>
        <el-button @click="resetKeyword">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="split-grid">
      <el-card shadow="never" class="inner-card">
        <template #header
          ><span class="inner-title">复购用户 TOP10（累计≥2单，按累计毛消费）</span></template
        >
        <el-table
          :data="filteredTopRepeatBuyers"
          size="small"
          :empty-text="keyword.trim() ? '名单内无匹配用户，可清空关键词看全部' : '暂无数据'"
        >
          <el-table-column
            prop="userId"
            label="用户ID"
            width="90"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column label="姓名/手机（脱敏）" min-width="120">
            <template #default="{ row }">{{ displayNamePhone(row) }}</template>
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
            label="累计消费"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ yuan(spentCents(row)) }}</template>
          </el-table-column>
          <el-table-column
            label="累计客单（毛）"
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
            <span class="inner-title"
              >沉睡用户（末单30-90天前，名单最多1000人{{ dormantTruncText }}）</span
            >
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
        <el-table
          :data="dormantPageRows"
          size="small"
          :empty-text="keyword.trim() ? '名单内无匹配用户，可清空关键词看全部' : '暂无数据'"
        >
          <el-table-column
            prop="userId"
            label="用户ID"
            width="100"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column label="姓名/手机（脱敏）" min-width="120">
            <template #default="{ row }">{{ displayNamePhone(row) }}</template>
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
            <template #default="{ row }">{{ yuan(spentCents(row)) }}</template>
          </el-table-column>
        </el-table>
        <el-pagination
          v-if="filteredDormantUsers.length > dormantPageSize"
          v-model:current-page="dormantPage"
          :page-size="dormantPageSize"
          :total="filteredDormantUsers.length"
          layout="total, prev, pager, next"
          small
          style="margin-top: 8px; justify-content: flex-end"
        />
      </el-card>
    </div>

    <el-dialog v-model="recallVisible" title="沉睡用户召回" destroy-on-close>
      <InlineNotice
        v-if="couponDefsFailed"
        type="error"
        :closable="false"
        show-icon
        title="优惠券列表加载失败，无法选择召回券（不是没有可用券）"
        style="margin-bottom: 12px"
      >
        <el-button size="small" :loading="couponDefsLoading" @click="loadCouponDefs"
          >重试加载</el-button
        >
      </InlineNotice>
      <InlineNotice
        v-if="couponDefsTruncated"
        type="warning"
        :closable="false"
        show-icon
        title="可用券超过 500 张，下拉只列前 500 张，可能选不到目标券"
        style="margin-bottom: 12px"
      />
      <el-form label-width="auto">
        <el-form-item label="召回优惠券" required>
          <el-select
            v-model="recallCouponDefId"
            filterable
            placeholder="选择要发放的优惠券"
            style="width: 100%"
            @change="newRecallRequestId"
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
          <span
            >{{
              s?.dormantUsers30d ?? '未统计'
            }}
            人（末单30-90天前，最多发1000人；实际发放可能因对照组/冷却期少于目标人数{{
              appliedKeyword.trim() ? '；页面关键词只过滤名单展示，不缩小召回范围' : ''
            }}）</span
          >
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="recallVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="recalling"
          :disabled="!recallCouponDefId || couponDefsFailed || recalling"
          @click="doRecall"
          >确认发放并通知</el-button
        >
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import InlineNotice from '@/components/InlineNotice.vue';
import { yuanTextNone as yuan, centsToYuanFixed, yuanToCents } from '@/utils/display';
import { computed, onMounted, ref, watch } from 'vue';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { ElMessage, ElMessageBox } from 'element-plus';
import { Refresh } from '@element-plus/icons-vue';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import { useAuthStore } from '@/stores/auth';
import { useListCsv } from '@/composables/useListCsv';
import { useRoute, useRouter } from 'vue-router';
import { maskNameDisplay, maskPhoneDisplay } from '@/utils/phone-mask';

type Row = {
  userId: number;
  phone?: string;
  name?: string;
  orderCount: number;
  totalSpentCents?: number | null;
  totalSpent?: number | null;
  lastOrderAt?: number | null;
};

type Summary = {
  activeUsers7d: number;
  activeUsers30d: number;
  newUsers7d: number;
  newUsers30d: number;
  repeatBuyer7d: number;
  repeatPurchaseRate7d: number | null;
  dormantUsers30d: number;
  totalUsers: number;
  totalOrders: number;
  totalRevenueCents: number;
  avgOrderValueCents: number | null;
  topRepeatBuyers: Row[];
  dormantUsers: Row[];
};

const loading = ref(false);
const route = useRoute();
const router = useRouter();
// 深链：?days=7/30/90 可直达对应窗口，非法值回落 30 不冒充
const queryDays = Number(route.query.days);
const days = ref([7, 30, 90].includes(queryDays) ? queryDays : 30);
/** 屏幕上数据实际对应的窗口：切换/失败时旧数据不得顶着新窗口标签 */
const loadedDays = ref(days.value);
const loadFailed = ref(false);
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
const appliedKeyword = ref(keyword.value);
const dormantPage = ref(1);
const dormantPageSize = 20;
const s = ref<Summary | null>(null);
const couponDefs = ref<CouponDef[]>([]);
const recallVisible = ref(false);
const recalling = ref(false);
const recallCouponDefId = ref<number | undefined>(undefined);
const couponDefsFailed = ref(false);
const couponDefsTruncated = ref(false);
const couponDefsLoading = ref(false);
/** 本次召回幂等键：后端 requestId 10 分钟去重；换券即换键，避免失败后改券被旧键拦截 */
const recallRequestId = ref('');
function newRecallRequestId() {
  recallRequestId.value =
    typeof crypto !== 'undefined' && crypto.randomUUID
      ? crypto.randomUUID()
      : `recall-${Date.now()}-${Math.random().toString(36).slice(2)}`;
}
const auth = useAuthStore();
const canRecall = computed(
  () => auth.hasPerm('ops:user-analysis:view') && auth.hasPerm('ops:coupon:create')
);
/** 导出双码 AND（与按钮 v-hasPermi.all 同口径）：查看权 alone 不得批量导出名单。 */
const canExport = computed(
  () => auth.hasPerm('ops:user-analysis:view') && auth.hasPerm('ops:report:export')
);
/** 姓名/手机展示：后端已脱敏（幂等），旧后端回明文时前端兜底不原样上屏。 */
function displayNamePhone(row: Row) {
  const parts = [maskNameDisplay(row.name), maskPhoneDisplay(row.phone)].filter(Boolean);
  return parts.length ? parts.join(' / ') : '暂无';
}

// 关键词在已加载名单内过滤（复购 TOP10 / 沉睡最多 1000 人，截断已明示）；
// 只按脱敏展示值与用户ID匹配：原始姓名/手机不进匹配，完整手机号搜不到（防脱敏 oracle）。
function matchesKeyword(row: Row) {
  const kw = appliedKeyword.value.trim().toLowerCase();
  if (!kw) return true;
  return [row.userId, displayNamePhone(row)].some((x) =>
    String(x || '')
      .toLowerCase()
      .includes(kw)
  );
}
const filteredTopRepeatBuyers = computed(() =>
  (s.value?.topRepeatBuyers || []).filter(matchesKeyword)
);
const filteredDormantUsers = computed(() => (s.value?.dormantUsers || []).filter(matchesKeyword));
const dormantPageRows = computed(() => {
  const rows = filteredDormantUsers.value;
  const start = (dormantPage.value - 1) * dormantPageSize;
  return rows.slice(start, start + dormantPageSize);
});

const { onExport: exportDormantCsv } = useListCsv({
  filePrefix: '沉睡用户名单',
  headers: ['用户ID', '姓名(脱敏)', '手机(脱敏)', '累计订单', '累计消费(元)', '上次消费'],
  // 导出必须与屏幕同口径：此前忽略关键词，筛完导出仍是全名单
  toRows: () =>
    filteredDormantUsers.value.map((r) => [
      r.userId,
      maskNameDisplay(r.name),
      maskPhoneDisplay(r.phone),
      r.orderCount,
      centsToYuanFixed(spentCents(r)),
      lastTime(r.lastOrderAt)
    ])
});

const { onExport: exportRepeatCsv } = useListCsv({
  filePrefix: '复购用户TOP10',
  headers: ['用户ID', '姓名(脱敏)', '手机(脱敏)', '累计订单', '累计消费(元)'],
  toRows: () =>
    filteredTopRepeatBuyers.value.map((r) => [
      r.userId,
      maskNameDisplay(r.name),
      maskPhoneDisplay(r.phone),
      r.orderCount,
      centsToYuanFixed(spentCents(r))
    ])
});

async function onExportDormant() {
  if (!canExport.value) {
    ElMessage.warning('无导出权限（需报表导出权限）');
    return;
  }
  if (loading.value || !s.value) {
    ElMessage.warning('数据加载中，请稍后再导出');
    return;
  }
  // 名单上限 1000 而 KPI 是全量：截断导出必须先明示，不静默少导；
  // 有关键词时导出的是过滤后名单，确认人数必须按过滤后报，不能报全名单人数
  const total = s.value.dormantUsers30d;
  const shown = s.value.dormantUsers?.length || 0;
  const exporting = filteredDormantUsers.value.length;
  if (total > shown || appliedKeyword.value.trim()) {
    try {
      await ElMessageBox.confirm(
        `沉睡用户共 ${total} 人，名单最多 ${shown} 人${appliedKeyword.value.trim() ? `，关键词「${appliedKeyword.value.trim()}」过滤后 ${exporting} 人` : ''}，本次只导出这 ${exporting} 人。`,
        '导出范围确认',
        { confirmButtonText: '仅导出名单内', cancelButtonText: '取消', type: 'warning' }
      );
    } catch {
      return;
    }
  }
  void exportDormantCsv();
}

function onExportRepeat() {
  if (loading.value || !s.value) {
    ElMessage.warning('数据加载中，请稍后再导出');
    return;
  }
  if (!canExport.value) {
    ElMessage.warning('无导出权限（需报表导出权限）');
    return;
  }
  void exportRepeatCsv();
}

onMounted(async () => {
  await Promise.all([load(), canRecall.value ? loadCouponDefs() : Promise.resolve()]);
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
  const reqDays = days.value;
  loading.value = true;
  try {
    const fresh = await api.request<Summary>(AdminEndpoints.growthUserAnalysis(reqDays));
    if (!loadSeq.isCurrent(seq)) return;
    s.value = fresh;
    loadedDays.value = reqDays;
    loadFailed.value = false;
    dormantPage.value = 1;
    void router.replace({ query: { ...route.query, days: String(reqDays) } });
  } catch (e) {
    if (!loadSeq.isCurrent(seq)) return;
    loadFailed.value = true;
    ElMessage.error(e instanceof Error ? e.message : '加载失败');
  } finally {
    if (loadSeq.isCurrent(seq)) loading.value = false;
  }
}

async function loadCouponDefs() {
  if (couponDefsLoading.value) return;
  couponDefsLoading.value = true;
  try {
    // 只列 ACTIVE 券：原目录含停用券，选了提交才被后端拒；total>items 时明示截断
    const page = await api.request<{ items: CouponDef[]; total?: number }>(
      AdminEndpoints.couponDefinitionsActive,
      'GET'
    );
    couponDefs.value = page.items || [];
    couponDefsTruncated.value = (page.total ?? couponDefs.value.length) > couponDefs.value.length;
    couponDefsFailed.value = false;
  } catch {
    couponDefs.value = [];
    couponDefsFailed.value = true;
  } finally {
    couponDefsLoading.value = false;
  }
}

function openRecall() {
  recallCouponDefId.value = undefined;
  newRecallRequestId();
  if (couponDefsFailed.value || !couponDefs.value.length) void loadCouponDefs();
  recallVisible.value = true;
}

async function doRecall() {
  if (!recallCouponDefId.value || recalling.value || couponDefsFailed.value) return;
  // 目标人数来自上次成功加载；加载失败/在途时人数可能是旧口径，不许拿它确认发券
  if (loading.value || loadFailed.value || !s.value) {
    ElMessage.warning('用户分析数据未成功加载，目标人数不可信，请刷新后再召回');
    return;
  }
  recalling.value = true;
  try {
    const def = couponDefs.value.find((c) => c.couponDefId === recallCouponDefId.value);
    await ElMessageBox.confirm(
      `确认向沉睡用户（目标 ${s.value?.dormantUsers30d ?? '未统计'} 人，最多1000人）发放「${def?.couponName || '所选优惠券'}」并通知？实际发放可能因对照组/冷却期少于目标人数，重复提交会被幂等拦截。`,
      '沉睡召回二次确认',
      { type: 'warning', confirmButtonText: '确认发放', cancelButtonText: '取消' }
    );
  } catch {
    recalling.value = false;
    return;
  }
  try {
    if (!recallRequestId.value) newRecallRequestId();
    const result = await api.request<{ issuedCount: number; notifiedCount: number }>(
      AdminEndpoints.growthUserRecall,
      'POST',
      // 沉睡口径恒为末单30-90天（目标人数 dormantUsers30d 同口径）：此前传页面窗口
      // days（7/90）会让实际发放范围与确认框人数不一致。窗口选择只影响订单/营收。
      { couponDefId: recallCouponDefId.value, days: 30, requestId: recallRequestId.value }
    );
    ElMessage.success(`已向 ${result.issuedCount} 位用户发券并通知 ${result.notifiedCount} 人`);
    recallVisible.value = false;
    void load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '召回失败');
  } finally {
    recalling.value = false;
  }
}

function pct(v?: number | null) {
  // 分母（近7天活跃）为 0 时复购率不存在：拦截旧后端假 0.0%
  if (v == null || !Number.isFinite(v) || !((s.value?.activeUsers7d ?? 0) > 0)) return '暂无';
  return `${(v * 100).toFixed(1)}%`;
}
/** 累计消费（分）：两字段皆缺 ⇒ null 未统计，禁止假 ¥0。 */
function spentCents(row: Row): number | null {
  if (row.totalSpentCents != null && Number.isFinite(row.totalSpentCents)) {
    return row.totalSpentCents;
  }
  if (row.totalSpent == null) return null;
  return yuanToCents(row.totalSpent);
}
/** 沉睡名单截断明示：KPI 为全量，名单/导出最多 1000。 */
const dormantTruncText = computed(() => {
  const total = s.value?.dormantUsers30d;
  const shown = s.value?.dormantUsers?.length ?? 0;
  return total != null && total > shown ? `，当前仅列 ${shown}/${total}` : '';
});

function applyKeyword() {
  appliedKeyword.value = keyword.value;
  dormantPage.value = 1;
  void router.replace({
    query: {
      ...route.query,
      keyword: keyword.value.trim() ? keyword.value.trim() : undefined
    }
  });
}

function resetKeyword() {
  keyword.value = '';
  applyKeyword();
}

watch(
  () => route.query.keyword,
  () => {
    const next = typeof route.query.keyword === 'string' ? route.query.keyword : '';
    if (next === keyword.value) return;
    keyword.value = next;
    appliedKeyword.value = next;
    dormantPage.value = 1;
  }
);
function avgTicket(row: Row) {
  const n = Number(row.orderCount || 0);
  const cents = spentCents(row);
  if (n <= 0 || cents == null) return '暂无';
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
