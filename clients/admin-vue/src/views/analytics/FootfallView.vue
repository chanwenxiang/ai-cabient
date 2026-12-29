<template>
  <el-card class="page-card report-page footfall-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title">客流坪效</span>
            <span class="hint"
              >开门客流 · 转化 · 时段热区 · 单柜净营收排行（无面积字段，非元/㎡）·
              自然日窗口，营收为可计状态净额（扣退款）</span
            >
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-input
            v-model="keyword"
            clearable
            placeholder="柜机名称 / 商品名称 / SKU"
            style="width: 220px"
            @keyup.enter="applyKeyword"
            @clear="applyKeyword"
          />
          <el-button @click="resetKeyword">重置</el-button>
          <el-select v-model="days" style="width: 110px" @change="load">
            <el-option label="今天" :value="1" />
            <el-option label="近 7 天" :value="7" />
            <el-option label="近 30 天" :value="30" />
          </el-select>
          <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
        </div>
      </div>
    </template>

    <div v-loading="loading" class="footfall-stack">
      <InlineNotice
        v-if="loadFailed"
        type="error"
        :closable="false"
        show-icon
        :title="
          data
            ? `刷新失败，下方仍是${loadedDaysLabel}的数据，可能已过期`
            : '客流数据加载失败，未统计（不是暂无数据）'
        "
        class="footfall-alert"
      />
      <div v-if="data" class="kpi-grid">
        <div class="kpi-card">
          <div class="kpi-n">{{ data.overview.totalOpens ?? '未统计' }}</div>
          <div class="kpi-l">会话次数（客流）</div>
        </div>
        <div class="kpi-card">
          <div class="kpi-n">{{ data.overview.totalPaidOrders ?? '未统计' }}</div>
          <div class="kpi-l">支付订单</div>
        </div>
        <div class="kpi-card">
          <div class="kpi-n">
            {{ conversionRateText(data.overview.conversionRate, data.overview.totalOpens) }}
          </div>
          <div class="kpi-l">开门转化率</div>
        </div>
        <div class="kpi-card">
          <div class="kpi-n">{{ avgOrderText }}</div>
          <div class="kpi-l">客单价（净额）</div>
        </div>
        <div class="kpi-card">
          <div class="kpi-n">{{ data.overview.repeatBuyers ?? '未统计' }}</div>
          <div class="kpi-l">复购用户</div>
        </div>
        <div class="kpi-card">
          <div class="kpi-n">{{ data.overview.deviceCount ?? '未统计' }}</div>
          <div class="kpi-l">柜机数</div>
        </div>
      </div>

      <h4 class="section-title">时段热区（支付订单量 / 24h，悬停看净营收）</h4>
      <div class="hour-bars">
        <div v-for="h in data?.hourly || []" :key="h.hour" class="hour-bar-col">
          <div
            class="hour-bar"
            :style="{ height: barHeight(h.orders) }"
            :title="`${h.hour} 时：${h.orders} 单 · ${yuanText(h.revenueCents)}`"
          />
          <span class="hour-label">{{ h.hour }}</span>
        </div>
      </div>

      <h4 class="section-title">
        柜机排行（净营收/开门/转化）
        <span class="section-hint"
          >开门=统计窗内创建的会话（含未成功开门）；有单无开门时转化显示「—」；订单可关联更早会话，转化率可能超过100%{{
            deviceCoverageHint
          }}</span
        >
      </h4>
      <!-- 不要再套带白底/边框的 table-scroll：边框就是 el-table 自己的 border，不会和内容脱节 -->
      <div class="footfall-table-wrap">
        <el-table
          :data="filteredDevices"
          size="small"
          border
          stripe
          class="report-table"
          style="width: 100%"
          :empty-text="
            loadFailed && !data
              ? '加载失败，未统计'
              : appliedKeyword.trim()
                ? '排行内无匹配柜机，可清空关键词看全部'
                : '暂无柜机数据'
          "
        >
          <el-table-column prop="deviceName" label="柜机" min-width="160" />
          <el-table-column
            prop="opens"
            label="开门"
            width="96"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column
            prop="orders"
            label="订单"
            width="96"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column
            label="转化率"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span
                v-if="(row.opens ?? 0) === 0 && (row.orders ?? 0) > 0"
                class="conv-na"
                title="统计窗内无开门会话，但有支付订单（订单可能关联更早会话）；转化率不适用"
                >—</span
              >
              <span v-else>{{ conversionRateText(row.conversionRate, row.opens) }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="净营收"
            width="120"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ yuanText(row.revenueCents) }}</template>
          </el-table-column>
        </el-table>
      </div>

      <h4 class="section-title">商品热区（TOP 20，可计状态净营收）</h4>
      <div class="footfall-table-wrap">
        <el-table
          :data="filteredTopSkus"
          size="small"
          border
          stripe
          class="report-table"
          style="width: 100%"
          :empty-text="
            loadFailed && !data
              ? '加载失败，未统计'
              : appliedKeyword.trim()
                ? 'TOP20 内无匹配商品，可清空关键词看全部'
                : '暂无商品数据'
          "
        >
          <el-table-column prop="skuName" label="商品" min-width="140" />
          <el-table-column prop="skuId" label="SKU" min-width="120" />
          <el-table-column
            prop="qtySold"
            label="销量"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            label="净营收"
            width="110"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">{{ yuanText(row.revenueCents) }}</template>
          </el-table-column>
          <el-table-column
            label="件均价"
            width="100"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">
              {{
                row.qtySold != null && row.qtySold > 0 && row.revenueCents != null
                  ? yuanText(Math.round(row.revenueCents / row.qtySold))
                  : '未统计'
              }}
            </template>
          </el-table-column>
          <el-table-column
            label="TOP20内营收占比"
            width="100"
            align="center"
            class-name="col-money"
            label-class-name="col-money"
          >
            <template #default="{ row }">
              {{ shareText(row.revenueCents, topSkuRevenueTotal) }}
            </template>
          </el-table-column>
        </el-table>
      </div>
    </div>
  </el-card>
</template>

<script setup lang="ts">
import { yuanText } from '@/utils/display';
import { positiveTotal, shareText } from '@/utils/report-metrics';
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { Refresh } from '@element-plus/icons-vue';
import { ElMessage } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import type { FootfallAnalytics } from '@aicabinet/shared-types';

import InlineNotice from '@/components/InlineNotice.vue';
const route = useRoute();
const router = useRouter();
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
const appliedKeyword = ref(keyword.value);
const loading = ref(false);
const loadFailed = ref(false);
const days = ref(7);
/** 当前 data 实际对应的窗口天数；切换后刷新失败时旧数据不得冒充新窗口。 */
const loadedDays = ref<number | null>(null);
const data = ref<FootfallAnalytics | null>(null);

const loadedDaysLabel = computed(() =>
  loadedDays.value == null ? '此前' : loadedDays.value === 1 ? '今天' : `近 ${loadedDays.value} 天`
);

/** 客单：支付订单为 0/缺失时客单不存在，显未统计而非 ¥0.00。 */
// 关键词在已加载排行内过滤：柜机前 200 台、商品 TOP20（标题/覆盖提示已明示上限）
const filteredDevices = computed(() => {
  const rows = data.value?.devices || [];
  const kw = appliedKeyword.value.trim().toLowerCase();
  if (!kw) return rows;
  return rows.filter((r) =>
    [(r as { deviceId?: string }).deviceId, r.deviceName].some((x) =>
      String(x || '')
        .toLowerCase()
        .includes(kw)
    )
  );
});
const filteredTopSkus = computed(() => {
  const rows = data.value?.topSkus || [];
  const kw = appliedKeyword.value.trim().toLowerCase();
  if (!kw) return rows;
  return rows.filter((r) =>
    [r.skuId, r.skuName].some((x) =>
      String(x || '')
        .toLowerCase()
        .includes(kw)
    )
  );
});

function applyKeyword() {
  appliedKeyword.value = keyword.value;
  void router.replace({
    query: keyword.value.trim() ? { keyword: keyword.value.trim() } : {}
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
  }
);

const avgOrderText = computed(() => {
  const orders = data.value?.overview.totalPaidOrders;
  if (orders == null || !Number.isFinite(Number(orders)) || Number(orders) <= 0) return '未统计';
  return yuanText(data.value?.overview.avgOrderValueCents);
});

/** 排行截断明示：后端 deviceLimit 上限 200，显示数小于柜机数时说清分母。 */
const deviceCoverageHint = computed(() => {
  const shown = data.value?.devices?.length ?? 0;
  const total = data.value?.overview.deviceCount;
  if (total == null || shown >= total) return '';
  return `；排行仅显示前 ${shown}/${total} 台（按净营收）`;
});

/** 转化率（后端百分数）：缺失显未统计；开门为 0 时比率不存在显 —，不假 0.0%。 */
function conversionRateText(rate?: number | null, opens?: number | null): string {
  if (opens != null && Number(opens) <= 0) return '—';
  if (rate == null || !Number.isFinite(Number(rate))) return '未统计';
  return `${Number(rate).toFixed(1)}%`;
}

/** 占比分母：任一行营收缺失 ⇒ 合计未知（null），不把未知当 0 低估分母抬高占比。 */
const topSkuRevenueTotal = computed<number | null>(() => {
  const rows = data.value?.topSkus || [];
  if (!rows.length || rows.some((row) => row.revenueCents == null)) return null;
  return positiveTotal(rows.map((row) => row.revenueCents));
});

onMounted(() => {
  load();
});

// 🔴 过期响应守卫（createLoadSeq）：天数切换连发请求时，慢的旧响应不得覆盖新结果。
const loadSeq = createLoadSeq();

async function load() {
  const seq = loadSeq.begin();
  const requestedDays = days.value;
  loading.value = true;
  try {
    const fresh = await api.request<FootfallAnalytics>(
      AdminEndpoints.analyticsFootfall(requestedDays, 200, 20),
      'GET'
    );
    // 过时响应（更新的请求已在途）整体丢弃：不写数据
    if (!loadSeq.isCurrent(seq)) return;
    data.value = fresh;
    loadedDays.value = requestedDays;
    loadFailed.value = false;
  } catch (e) {
    if (!loadSeq.isCurrent(seq)) return;
    loadFailed.value = true;
    ElMessage.error(e instanceof Error ? e.message : '加载失败，请重试');
  } finally {
    if (loadSeq.isCurrent(seq)) loading.value = false;
  }
}

function barHeight(orders: number) {
  const safe = (v: unknown) => {
    const n = Number(v);
    return Number.isFinite(n) && n > 0 ? n : 0;
  };
  const max = Math.max(1, ...(data.value?.hourly || []).map((h) => safe(h.orders)));
  return `${Math.max(2, Math.round((safe(orders) / max) * 120))}px`;
}
</script>

<style scoped>
/*
 * 白底 = 本页卡片，禁止被内容撑出整页横滑（否则左右边框会「缺一块」且白底会跟着动）。
 * 表只用 el-table 自带 border，不再套独立白壳。
 */
.footfall-stack {
  width: 100%;
  max-width: 100%;
  min-width: 0;
  box-sizing: border-box;
  overflow-x: hidden;
}
.footfall-alert {
  margin-bottom: var(--space-3);
}
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(130px, 1fr));
  gap: var(--space-3);
  margin-bottom: var(--space-2);
}
.kpi-card {
  padding: var(--space-3) 14px;
  border: 1px solid var(--layout-border, #ebeef5);
  border-radius: 10px;
  background: var(--el-fill-color-light);
  text-align: center;
}
.kpi-n {
  font-size: var(--admin-font-size-display-lg);
  font-weight: 700;
  color: var(--layout-text);
}
.kpi-l {
  margin-top: var(--space-1);
  font-size: var(--admin-font-size-hint);
  color: var(--layout-muted);
}
.section-title {
  margin: var(--space-4) 0 10px;
  font-size: var(--admin-font-size-title);
  font-weight: 600;
}
.section-hint {
  margin-left: var(--space-2);
  font-size: var(--admin-font-size-sm);
  font-weight: 400;
  color: var(--el-text-color-secondary);
}
.conv-na {
  color: var(--el-text-color-secondary);
  cursor: help;
}
.section-title--inline {
  margin: 0;
}
.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin: var(--space-4) 0 10px;
}
.footfall-table-wrap {
  width: 100%;
  max-width: 100%;
  min-width: 0;
  overflow-x: auto;
  /* 透明：没有自己的白底/边框，避免和表格「两层皮」 */
  background: transparent;
  border: none;
}
.footfall-table-wrap :deep(.el-table) {
  width: 100% !important;
}
.hour-bars {
  display: flex;
  align-items: flex-end;
  gap: var(--space-1);
  height: 150px;
  width: 100%;
  min-width: 0;
  margin-bottom: var(--space-1);
}
.hour-bar-col {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: flex-end;
  height: 100%;
}
.hour-bar {
  width: 100%;
  max-width: 18px;
  background: linear-gradient(180deg, #f97316, #f59e0b);
  border-radius: 3px 3px 0 0;
}
.hour-label {
  margin-top: var(--space-1);
  font-size: 10px;
  color: var(--el-text-color-secondary);
}
</style>
