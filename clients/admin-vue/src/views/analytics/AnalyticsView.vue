<template>
  <div v-loading="loading" class="analytics-page">
    <el-card class="page-card" shadow="never">
      <template #header>
        <div class="page-card-head">
          <div class="page-card-head__meta">
            <div class="page-card-head__title">
              <span class="title"
                >数据分析<HelpTip
                  content="上方为今日 / 近 24 小时快照，不受下方趋势范围影响。"
                  aria-label="数据分析说明"
              /></span>
            </div>
          </div>
          <div class="page-card-head__actions">
            <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
          </div>
        </div>
      </template>

      <!-- 数据口径横幅：后端 /data-scope 为运行期真值标签，演示数据不得冒充生产口径；
           接口失败时明示未确认，禁止默认当生产数据展示 -->
      <InlineNotice
        v-if="dataScopeLabel"
        :title="dataScopeLabel"
        type="warning"
        :closable="false"
        show-icon
        class="data-scope-alert"
      />

      <el-row :gutter="12" class="stats-row">
        <el-col :xs="12" :sm="6">
          <div
            class="stat-tile accent-teal"
            :class="{ 'is-clickable': canAccessPath('/finance') }"
            :role="canAccessPath('/finance') ? 'button' : undefined"
            :tabindex="canAccessPath('/finance') ? 0 : undefined"
            @click="goPath('/finance')"
            @keydown.enter="goPath('/finance')"
          >
            <!-- stats.revenueTodayCents 是 total_amount 毛额（不滤状态、不减退款），
                 与下方趋势的净额口径不同，标签必须写明毛额，勿称营收与财务净额混淆 -->
            <div class="stat-label">今日营业额（毛额）</div>
            <div class="stat-value">
              {{ kpiReady ? yuanText(stats.revenueTodayCents) : kpiFallback }}
            </div>
            <div class="stat-hint">
              <template v-if="!listHydrated">{{ UI_COPY.loading }}</template>
              <template v-else>{{
                canAccessPath('/finance')
                  ? '毛额口径 · 查看财务毛利（净额）'
                  : '毛额口径 · 今日快照'
              }}</template>
            </div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div
            class="stat-tile accent-blue"
            :class="{ 'is-clickable': canAccessPath('/orders') }"
            :role="canAccessPath('/orders') ? 'button' : undefined"
            :tabindex="canAccessPath('/orders') ? 0 : undefined"
            @click="goPath('/orders')"
            @keydown.enter="goPath('/orders')"
          >
            <!-- orderToday 不滤状态（含待支付/已取消），与趋势有效订单数口径不同 -->
            <div class="stat-label">今日订单（全部状态）</div>
            <div class="stat-value">
              {{ kpiReady ? reportCountText(stats.orderToday) : kpiFallback }}
            </div>
            <div class="stat-hint">
              <template v-if="!listHydrated">{{ UI_COPY.loading }}</template>
              <template v-else>{{
                canAccessPath('/orders') ? '查看订单列表' : '今日快照'
              }}</template>
            </div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div
            class="stat-tile accent-violet"
            :class="{ 'is-clickable': canAccessPath('/sessions') }"
            :role="canAccessPath('/sessions') ? 'button' : undefined"
            :tabindex="canAccessPath('/sessions') ? 0 : undefined"
            @click="goPath('/sessions')"
            @keydown.enter="goPath('/sessions')"
          >
            <div class="stat-label">24h 开门成功率</div>
            <div class="stat-value">
              {{ kpiReady ? boundedRateText(stats.doorSuccessRate24h) : kpiFallback }}
            </div>
            <div class="stat-hint">
              <template v-if="!listHydrated">{{ UI_COPY.loading }}</template>
              <template v-else>{{
                canAccessPath('/sessions') ? '查看开门记录' : '近 24 小时'
              }}</template>
            </div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div
            class="stat-tile accent-amber"
            :class="{ 'is-clickable': canAccessPath('/disputes') }"
            :role="canAccessPath('/disputes') ? 'button' : undefined"
            :tabindex="canAccessPath('/disputes') ? 0 : undefined"
            @click="goPath('/disputes')"
            @keydown.enter="goPath('/disputes')"
          >
            <!-- 后端 recognitionAutoRate24h = COMPLETED/(COMPLETED+DISPUTED)，
                 是已关闭会话完成率，并非识别自动化程度（人工审核后完成也计入分子） -->
            <div class="stat-label">24h 会话完成率</div>
            <div class="stat-value">
              {{ kpiReady ? boundedRateText(stats.recognitionAutoRate24h) : kpiFallback }}
            </div>
            <div class="stat-hint">
              <template v-if="!listHydrated">{{ UI_COPY.loading }}</template>
              <template v-else>{{
                canAccessPath('/disputes') ? '查看争议审核' : '近 24 小时'
              }}</template>
            </div>
          </div>
        </el-col>
      </el-row>
    </el-card>

    <div class="trend-toolbar">
      <div>
        <span class="trend-title">趋势与渠道</span>
        <span class="header-hint">当前范围：{{ rangeLabel }}</span>
      </div>
      <el-radio-group v-model="days" size="default" @change="onDaysChange">
        <el-radio-button :value="1">今天</el-radio-button>
        <el-radio-button :value="7">近 7 天</el-radio-button>
        <el-radio-button :value="30">近 30 天</el-radio-button>
        <el-radio-button :value="90">近 90 天</el-radio-button>
      </el-radio-group>
    </div>

    <div class="chart-grid chart-grid--2">
      <!-- 趋势为可计状态净额（扣退款、按订单日归期），与上方毛额 KPI 不同口径 -->
      <ChartPanel
        title="净营收趋势"
        :hint="`${rangeLabel} · 元 · 净额（扣退款） · ${trendCoverage}`"
      >
        <template #actions>
          <fieldset class="chart-type-switch" aria-label="图表类型">
            <button
              type="button"
              :class="{ active: revenueKind === 'line' }"
              @click="revenueKind = 'line'"
            >
              折线
            </button>
            <button
              type="button"
              :class="{ active: revenueKind === 'area' }"
              @click="revenueKind = 'area'"
            >
              面积
            </button>
            <button
              type="button"
              :class="{ active: revenueKind === 'bar' }"
              @click="revenueKind = 'bar'"
            >
              柱状
            </button>
          </fieldset>
        </template>
        <Transition name="chart-fade" mode="out-in">
          <EChart
            :key="`revenue-${revenueKind}`"
            :option="revenueOption"
            :height="260"
            :loading="loading && !listHydrated"
            :error="trendFailed ? '净营收趋势加载失败' : ''"
            empty-text="暂无净营收趋势"
            @retry="load"
          />
        </Transition>
        <template #footer>
          <span class="chart-legend-item"><i style="background: #2dd4bf" />净营收（元）</span>
        </template>
      </ChartPanel>

      <ChartPanel title="有效订单量" :hint="`${rangeLabel} · 单 · 可计状态 · ${trendCoverage}`">
        <template #actions>
          <fieldset class="chart-type-switch" aria-label="图表类型">
            <button
              type="button"
              :class="{ active: orderKind === 'line' }"
              @click="orderKind = 'line'"
            >
              折线
            </button>
            <button
              type="button"
              :class="{ active: orderKind === 'area' }"
              @click="orderKind = 'area'"
            >
              面积
            </button>
            <button
              type="button"
              :class="{ active: orderKind === 'bar' }"
              @click="orderKind = 'bar'"
            >
              柱状
            </button>
          </fieldset>
        </template>
        <Transition name="chart-fade" mode="out-in">
          <EChart
            :key="`order-${orderKind}`"
            :option="orderOption"
            :height="260"
            :loading="loading && !listHydrated"
            :error="trendFailed ? '订单趋势加载失败' : ''"
            empty-text="暂无订单趋势"
            @retry="load"
          />
        </Transition>
        <template #footer>
          <span class="chart-legend-item"><i style="background: #60a5fa" />订单量</span>
        </template>
      </ChartPanel>
    </div>

    <div class="chart-grid chart-grid--2">
      <ChartPanel
        title="订单支付渠道"
        :hint="`${rangeLabel} · 按净额（扣退款） · 占比分母=正金额渠道合计`"
        donut
      >
        <div class="donut-layout">
          <EChart
            :option="orderChannelOption"
            :height="168"
            :width="168"
            :loading="loading && !listHydrated"
            :error="channelsFailed ? '订单支付数据加载失败' : ''"
            empty-text="暂无订单支付数据"
            @retry="load"
          />
          <!-- 全零/负净额时环图为空，但图例仍须列出金额与单数，勿整段消失读成无数据 -->
          <ul v-if="orderChannelParts.length" class="donut-legend-list">
            <li v-for="(p, i) in orderChannelParts" :key="`${p.label}-${i}`">
              <i :style="{ background: p.color }" />
              {{ p.label }} {{ yuanText(p.value) }} · {{ p.share }}
              <span class="muted">（{{ p.count }} 单）</span>
            </li>
          </ul>
        </div>
      </ChartPanel>

      <ChartPanel
        title="充值渠道"
        :hint="
          rechargeScopeRestricted
            ? `${rangeLabel} · 设备域受限，充值无设备归属未统计`
            : `${rangeLabel} · 已到账净额（扣退款） · 占比分母=正金额渠道合计`
        "
        donut
      >
        <div class="donut-layout">
          <EChart
            :option="rechargeChannelOption"
            :height="168"
            :width="168"
            :loading="loading && !listHydrated"
            :error="channelsFailed ? '充值数据加载失败' : ''"
            :empty-text="rechargeScopeRestricted ? '域受限未统计' : '暂无充值数据'"
            @retry="load"
          />
          <ul v-if="rechargeChannelParts.length" class="donut-legend-list">
            <li v-for="(p, i) in rechargeChannelParts" :key="`${p.label}-${i}`">
              <i :style="{ background: p.color }" />
              {{ p.label }} {{ yuanText(p.value) }} · {{ p.share }}
              <span class="muted">（{{ p.count }} 笔）</span>
            </li>
          </ul>
        </div>
      </ChartPanel>
    </div>

    <div class="chart-grid chart-grid--split">
      <ChartPanel
        title="会话质量"
        :hint="`${rangeLabel} · 完成率 vs 争议率（分母=已关闭会话）${opsTrendTruncated ? ' · 样本截断（仅最新 5000 会话，早期日期可能缺失）' : ''}`"
      >
        <template #actions>
          <fieldset class="chart-type-switch" aria-label="图表类型">
            <button type="button" :class="{ active: opsKind === 'line' }" @click="opsKind = 'line'">
              折线
            </button>
            <button type="button" :class="{ active: opsKind === 'area' }" @click="opsKind = 'area'">
              面积
            </button>
            <button type="button" :class="{ active: opsKind === 'bar' }" @click="opsKind = 'bar'">
              柱状
            </button>
          </fieldset>
        </template>
        <Transition name="chart-fade" mode="out-in">
          <EChart
            :key="`ops-${opsKind}`"
            :option="opsOption"
            :height="260"
            :loading="loading && !listHydrated"
            :error="opsFailed ? '会话质量数据加载失败' : ''"
            empty-text="暂无会话质量数据"
            @retry="load"
          />
        </Transition>
        <template #footer>
          <span class="chart-legend-item"><i style="background: #2dd4bf" />完成率</span>
          <span class="chart-legend-item"><i style="background: #fbbf24" />争议率</span>
        </template>
      </ChartPanel>

      <div class="chart-aside">
        <!-- stats 设备数只算投放柜，下钻须带同筛选，否则离线数与列表对不上 -->
        <ChartPanel title="投放柜在线" fill donut>
          <template #actions>
            <el-button
              v-if="listHydrated && (offlineDevices ?? 0) > 0 && canAccessPath('/devices')"
              link
              type="primary"
              @click="goPath('/devices', { online: 'OFFLINE', lifecycleStatus: 'DEPLOYED' })"
            >
              查看离线 {{ offlineDevices }}
            </el-button>
          </template>
          <div class="donut-layout">
            <EChart
              :option="deviceOption"
              :height="168"
              :width="168"
              :loading="loading && !listHydrated"
              :error="statsFailed ? '设备数据加载失败' : ''"
              empty-text="暂无设备数据"
              @retry="load"
            />
            <ul v-if="deviceOption" class="donut-legend-list">
              <li>
                <i style="background: #2dd4bf" />在线
                {{ kpiReady ? reportCountText(stats.deviceOnline) : kpiFallback }}
              </li>
              <li>
                <i style="background: #64748b" />离线
                {{ kpiReady ? reportCountText(offlineDevices) : kpiFallback }}
              </li>
            </ul>
          </div>
        </ChartPanel>

        <ChartPanel title="经营快照" compact>
          <el-descriptions :column="1" border size="small" class="snapshot-desc">
            <el-descriptions-item label="累计营业额（毛额）">
              {{ kpiReady ? yuanText(stats.revenueTotalCents) : kpiFallback }}
            </el-descriptions-item>
            <el-descriptions-item label="累计订单（全部状态）">
              {{ kpiReady ? reportCountText(stats.orderTotal) : kpiFallback }}
            </el-descriptions-item>
            <el-descriptions-item label="待审争议">
              <template v-if="!kpiReady">{{ kpiFallback }}</template>
              <el-button
                v-else-if="(stats.disputeOpen || 0) > 0 && canAccessPath('/disputes')"
                link
                type="danger"
                @click="goPath('/disputes', { status: 'OPEN' })"
              >
                {{ stats.disputeOpen }} 条待审
              </el-button>
              <span v-else class="muted">{{ reportCountText(stats.disputeOpen) }}</span>
            </el-descriptions-item>
            <el-descriptions-item label="24h 争议率">
              {{ kpiReady ? boundedRateText(stats.disputeRate24h) : kpiFallback }}
            </el-descriptions-item>
            <el-descriptions-item label="今日毛利率">
              <template v-if="!listHydrated">{{ kpiFallback }}</template>
              <el-button
                v-else-if="canAccessPath('/finance')"
                link
                type="primary"
                @click="goPath('/finance')"
              >
                查看 {{ marginRateText }}
              </el-button>
              <span v-else>{{ marginRateText }}</span>
            </el-descriptions-item>
          </el-descriptions>
        </ChartPanel>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { yuanText, centsToYuanFixed, centsToYuanNumber } from '@/utils/display';
import {
  finiteOrNull,
  positiveTotal,
  reportCountText,
  shareText,
  trendCoverageText
} from '@/utils/report-metrics';
import { computed, onMounted, ref, watch } from 'vue';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { useRoute } from 'vue-router';
import { Refresh } from '@element-plus/icons-vue';
import { ElMessage } from 'element-plus';
import { displayLabel } from '@aicabinet/shared-dict';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import ChartPanel from '@/components/ChartPanel.vue';
import EChart from '@/components/EChart.vue';
import { useNavAccess } from '@/composables/useNavAccess';
import { donutOption, seriesOption, type ChartKind, type EChartsOption } from '@/utils/echarts';
import { formatPct, formatYuan, shortDate } from '@/utils/charts';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';

import InlineNotice from '@/components/InlineNotice.vue';
interface AdminStats {
  revenueTodayCents?: number;
  orderToday?: number;
  revenueTotalCents?: number;
  orderTotal?: number;
  doorSuccessRate24h?: number | null;
  recognitionAutoRate24h?: number | null;
  disputeRate24h?: number | null;
  disputeOpen?: number;
  deviceOnline?: number;
  deviceTotal?: number;
}

interface DailyStat {
  date: string;
  orderCount: number;
  revenueCents: number;
}
interface OpsDaily {
  date: string;
  recognitionRate: number | null;
  disputeRate: number | null;
}
interface FinanceStats {
  grossMarginRateToday?: number;
}
interface ChannelStat {
  channel: string;
  count: number;
  amountCents: number;
}
interface ChannelBreakdown {
  orderPayChannels?: ChannelStat[];
  /** null = 设备域受限未统计（充值无设备归属），与空数组（真实无充值）严格区分 */
  rechargeChannels?: ChannelStat[] | null;
}
interface DataScope {
  demoData?: boolean;
  mockEnabled?: boolean;
  label?: string;
}

const CHANNEL_COLORS: Record<string, string> = {
  WECHAT: '#07c160',
  ALIPAY: '#1677ff',
  BALANCE: '#f59e0b',
  MOCK: '#94a3b8',
  UNKNOWN: '#64748b'
};
/** 渠道代码兜底中文名（字典未加载时避免界面出现英文） */
const CHANNEL_LABELS: Record<string, string> = {
  WECHAT: '微信',
  ALIPAY: '支付宝',
  BALANCE: '余额',
  MOCK: '其他',
  UNKNOWN: '未知'
};

const route = useRoute();
const { router, canAccessPath, goPath } = useNavAccess();
const loading = ref(false);
/** 首屏未拉完前勿展示 ¥0 / 0% /「暂无」，避免与真实快照闪错 */
const listHydrated = ref(false);
/**
 * 🔴 KPI 就绪判据：`load()` 的 finally 无条件置 listHydrated，失败时 KPI 会渲染成 0 / ¥0.00，
 * 与「真实为 0」不可区分（DashboardView 已按同一判据修过）。
 */
const kpiReady = computed(() => listHydrated.value && !loadFailed.value && !statsFailed.value);
const kpiFallback = computed(() => (loadFailed.value ? '加载失败' : '…'));
/** 各块均失败时图表展示错误态 + 重试 */
const loadFailed = ref(false);
/** 分块失败标记：任一块失败只让该块显失败/未统计，不拖整页、也不假 0/假空 */
const statsFailed = ref(false);
const trendFailed = ref(false);
const opsFailed = ref(false);
const financeFailed = ref(false);
const channelsFailed = ref(false);
const days = ref(parseDays(route.query.days));
const stats = ref<AdminStats>({});
const trend = ref<DailyStat[]>([]);
const opsTrend = ref<OpsDaily[]>([]);
/** 第15轮：运营趋势样本截断标识（后端 DTO.truncated），截断时明示样本口径 */
const opsTrendTruncated = ref(false);
const finance = ref<FinanceStats | null>(null);
const channels = ref<ChannelBreakdown>({});
/** 数据口径标签（演示/生产）；null = 尚未确认，加载完成后失败也必须明示 */
const dataScopeLabel = ref<string | null>(null);
/** 在途加载数：loading 关闭不受过时守卫影响，防旧响应 finally 关掉新请求的遮罩 */
let analyticsLoadingInflight = 0;

/** 0~1 比率文案：缺失显「—」，越界显「数据异常」，禁止 >100%/负百分比直出 */
function boundedRateText(rate?: number | null): string {
  const r = finiteOrNull(rate);
  if (r == null) return '—';
  if (r < 0 || r > 1) return '数据异常';
  return `${(r * 100).toFixed(1)}%`;
}

const revenueKind = ref<ChartKind>('area');
const orderKind = ref<ChartKind>('bar');
const opsKind = ref<ChartKind>('line');

/** days=1 对应单选「今天」，禁止再写「近 1 天」造成与顶栏今日 KPI 误解 */
const rangeLabel = computed(() => (days.value === 1 ? '今天' : `近 ${days.value} 天`));

function parseDays(raw: unknown): number {
  const n = Number(raw);
  return n === 1 || n === 7 || n === 30 || n === 90 ? n : 1;
}

function onDaysChange() {
  router.replace({ query: { ...route.query, days: String(days.value) } });
  load({ resetSeries: true });
}

const offlineDevices = computed<number | null>(() => {
  const total = finiteOrNull(stats.value.deviceTotal);
  const online = finiteOrNull(stats.value.deviceOnline);
  // 总数/在线任一未知或在线>总数（口径不一致）⇒ 未统计，不钳 0 冒充全在线
  if (total == null || online == null || online > total) return null;
  return total - online;
});
const marginRateText = computed(() => {
  const rate = financeFailed.value ? null : finiteOrNull(finance.value?.grossMarginRateToday);
  return rate == null ? '未统计' : `${(rate * 100).toFixed(1)}%`;
});
const trendCoverage = computed(() =>
  trendFailed.value
    ? '趋势未统计'
    : trendCoverageText(
        trend.value.map((d) => d.date),
        days.value
      )
);
const labels = computed(() => trend.value.map((d) => shortDate(d.date)));

function channelParts(statsList?: ChannelStat[] | null) {
  const list = statsList || [];
  const total = positiveTotal(list.map((x) => x.amountCents));
  return list.map((s, i) => {
    const code = String(s.channel || 'UNKNOWN').toUpperCase();
    return {
      label: displayLabel('pay_channel', code, CHANNEL_LABELS[code] || '未知'),
      value: finiteOrNull(s.amountCents),
      share: shareText(s.amountCents, total),
      count: reportCountText(s.count),
      color: CHANNEL_COLORS[code] || ['#2dd4bf', '#60a5fa', '#a78bfa', '#fbbf24', '#f472b6'][i % 5]
    };
  });
}

const orderChannelParts = computed(() => channelParts(channels.value.orderPayChannels));
const rechargeChannelParts = computed(() => channelParts(channels.value.rechargeChannels));
/** 后端域受限时 rechargeChannels=null（未统计），勿与真实空数组混为「暂无充值」 */
const rechargeScopeRestricted = computed(
  () => !channelsFailed.value && channels.value.rechargeChannels === null
);

const revenueOption = computed<EChartsOption | null>(() => {
  if (!trend.value.length) return null;
  return seriesOption({
    labels: labels.value,
    series: [
      {
        name: '净营收',
        values: trend.value.map((d) => centsToYuanNumber(d.revenueCents)),
        color: '#2dd4bf'
      }
    ],
    kind: revenueKind.value,
    formatY: (v) => formatYuan(v * 100),
    formatValue: (v) => formatYuan(v * 100)
  });
});

const orderOption = computed<EChartsOption | null>(() => {
  if (!trend.value.length) return null;
  return seriesOption({
    labels: labels.value,
    series: [{ name: '有效订单', values: trend.value.map((d) => d.orderCount), color: '#60a5fa' }],
    kind: orderKind.value,
    formatY: (v) => String(Math.round(v))
  });
});

const opsOption = computed<EChartsOption | null>(() => {
  if (!opsTrend.value.length) return null;
  return seriesOption({
    labels: opsTrend.value.map((d) => shortDate(d.date)),
    series: [
      {
        name: '完成率',
        values: opsTrend.value.map((d) =>
          d.recognitionRate != null ? d.recognitionRate * 100 : null
        ),
        color: '#2dd4bf'
      },
      {
        name: '争议率',
        values: opsTrend.value.map((d) => (d.disputeRate != null ? d.disputeRate * 100 : null)),
        color: '#fbbf24'
      }
    ],
    kind: opsKind.value,
    formatY: (v) => formatPct(v / 100),
    formatValue: (v) => formatPct(v / 100)
  });
});

const orderChannelOption = computed<EChartsOption | null>(() => {
  const parts = orderChannelParts.value;
  if (!parts.length || !parts.some((p) => (p.value ?? 0) > 0)) return null;
  return donutOption({
    parts: parts
      .filter((p) => (p.value ?? 0) > 0)
      .map((p) => ({ label: p.label, value: p.value as number, color: p.color })),
    formatCenter: (cents) => centsToYuanFixed(cents),
    formatValue: (cents) => yuanText(cents),
    valueLabel: '金额'
  });
});

const rechargeChannelOption = computed<EChartsOption | null>(() => {
  const parts = rechargeChannelParts.value;
  if (!parts.length || !parts.some((p) => (p.value ?? 0) > 0)) return null;
  return donutOption({
    parts: parts
      .filter((p) => (p.value ?? 0) > 0)
      .map((p) => ({ label: p.label, value: p.value as number, color: p.color })),
    formatCenter: (cents) => centsToYuanFixed(cents),
    formatValue: (cents) => yuanText(cents),
    valueLabel: '金额'
  });
});

const deviceOption = computed<EChartsOption | null>(() => {
  if (statsFailed.value || offlineDevices.value == null) return null;
  const parts = [
    { label: '在线', value: stats.value.deviceOnline || 0, color: '#2dd4bf' },
    { label: '离线', value: offlineDevices.value, color: '#64748b' }
  ];
  if (!parts.some((p) => p.value > 0)) return null;
  return donutOption({
    parts,
    formatValue: (n) => `${n} 台`,
    valueLabel: '数量'
  });
});

// 🔴 过期响应守卫（createLoadSeq）：天数（route.query.days）连切时，慢的旧响应不得覆盖新图表
const loadSeq = createLoadSeq();

async function load(opts?: { resetSeries?: boolean }) {
  const seq = loadSeq.begin();
  analyticsLoadingInflight += 1;
  loading.value = true;
  loadFailed.value = false;
  // 切天数时清空系列，避免旧区间叠新图；软刷新保留。失败/截断标记一并清，
  // 否则新区间加载中仍挂旧区间的「加载失败/样本截断」提示冒充新结论
  if (opts?.resetSeries) {
    trend.value = [];
    opsTrend.value = [];
    opsTrendTruncated.value = false;
    channels.value = {};
    trendFailed.value = false;
    opsFailed.value = false;
    channelsFailed.value = false;
  }
  try {
    const d = days.value;
    // 财务等角色可能缺 ops 趋势权限；各块独立降级，避免整页空白
    const [s, t, o, f, c, scope] = await Promise.all([
      api.request<AdminStats>(AdminEndpoints.stats, 'GET').catch(() => null),
      api.request<{ last7Days: DailyStat[] }>(AdminEndpoints.trend(d), 'GET').catch(() => null),
      api
        .request<{ last7Days: OpsDaily[]; truncated?: boolean }>(AdminEndpoints.trendOps(d), 'GET')
        .catch(() => null),
      api.request<FinanceStats>(AdminEndpoints.financeStats, 'GET').catch(() => null),
      api.request<ChannelBreakdown>(AdminEndpoints.trendChannels(d), 'GET').catch(() => null),
      api.request<DataScope>(AdminEndpoints.dataScope, 'GET').catch(() => null)
    ]);
    // 过时响应整体丢弃：不写图表、不判失败（新请求自会给出结论）
    if (!loadSeq.isCurrent(seq)) return;
    // 口径标签独立落地：拿不到时明示未确认，禁止默认按生产口径展示
    // 仅后端明确「生产口径」且非演示/模拟才不展示横幅；演示、其它标签、未标注、接口失败均警告
    const demo = scope?.demoData === true || scope?.mockEnabled === true;
    dataScopeLabel.value = demo
      ? scope?.label || '演示数据'
      : scope?.label === '生产口径'
        ? null
        : scope?.label || (scope ? '数据口径未标注' : '数据口径未确认（口径接口加载失败）');
    if (!s && !t && !o && !f && !c) {
      loadFailed.value = true;
      // 全失败时各块都标失败：旧实现直接 return，刷新失败后旧图表无标记地冒充最新数据
      statsFailed.value = true;
      trendFailed.value = true;
      opsFailed.value = true;
      financeFailed.value = true;
      channelsFailed.value = true;
      ElMessage.error('经营分析数据加载失败，请重试');
      return;
    }
    // 分块落位：失败块显失败/未统计，成功块照常（旧实现 stats 失败仍渲染 ¥0/0 单）
    statsFailed.value = !s;
    trendFailed.value = !t;
    opsFailed.value = !o;
    financeFailed.value = !f;
    channelsFailed.value = !c;
    stats.value = s || {};
    trend.value = t?.last7Days || [];
    opsTrend.value = o?.last7Days || [];
    opsTrendTruncated.value = o?.truncated === true;
    finance.value = f;
    channels.value = c || {};
  } catch (e) {
    if (!loadSeq.isCurrent(seq)) return;
    loadFailed.value = true;
    ElMessage.error(e instanceof Error ? e.message : '加载失败，请重试');
  } finally {
    analyticsLoadingInflight = Math.max(0, analyticsLoadingInflight - 1);
    if (analyticsLoadingInflight === 0) loading.value = false;
    // 过时响应不得置 hydrated：切天数后旧请求先回来会把空系列渲染成「暂无数据」
    if (loadSeq.isCurrent(seq)) listHydrated.value = true;
  }
}

watch(
  () => route.query.days,
  (raw) => {
    const next = parseDays(raw);
    if (next !== days.value) {
      days.value = next;
      load({ resetSeries: true });
    }
  }
);

onMounted(load);
</script>

<style scoped>
.data-scope-alert {
  margin-bottom: var(--space-3);
}
.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.page-card-head__meta {
  min-width: 0;
}
.page-card-head__title {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}
.page-card-head__actions {
  display: flex;
  gap: var(--space-2);
  align-items: center;
}
.title {
  font-weight: 600;
  font-size: var(--admin-font-size-title);
}
.hint {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
}
.header-hint {
  display: block;
  margin-top: var(--space-1);
  font-size: var(--admin-font-size-sm);
  color: var(--layout-muted);
}
.trend-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin-top: var(--space-4);
  padding: var(--space-3) var(--space-4);
  border: 1px solid var(--layout-border);
  border-radius: 12px;
  background: var(--layout-card);
}
.trend-title {
  font-weight: 600;
  margin-right: var(--space-2);
}
.stats-row .stat-tile {
  border-radius: 10px;
  padding: var(--space-3) 14px;
  margin-bottom: var(--space-1);
  border: 1px solid var(--layout-border);
  background: var(--el-fill-color-light);
  position: relative;
  overflow: hidden;
  height: 100%;
  box-sizing: border-box;
  text-align: center;
}
.stats-row .stat-tile::before {
  content: '';
  position: absolute;
  left: 0;
  top: 0;
  bottom: 0;
  width: 3px;
}
.stat-tile.is-clickable {
  cursor: pointer;
  transition:
    border-color 0.15s ease,
    box-shadow 0.15s ease;
}
.stat-tile.is-clickable:hover,
.stat-tile.is-clickable:focus-visible {
  border-color: color-mix(in srgb, var(--app-primary, #0f766e) 40%, var(--layout-border));
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--app-primary, #0f766e) 16%, transparent);
  outline: none;
}
.stat-tile.accent-teal::before {
  background: #2dd4bf;
}
.stat-tile.accent-blue::before {
  background: #60a5fa;
}
.stat-tile.accent-violet::before {
  background: #a78bfa;
}
.stat-tile.accent-amber::before {
  background: #fbbf24;
}
.stat-label {
  font-size: var(--admin-font-size-hint);
  color: var(--layout-muted);
}
.stat-value {
  font-size: var(--admin-font-size-display-lg);
  font-weight: 700;
  margin-top: 6px;
  color: var(--layout-text);
}
.stat-hint {
  font-size: var(--admin-font-size-sm);
  color: var(--layout-muted);
  margin-top: var(--space-2);
}
.muted {
  color: var(--layout-muted);
  font-size: var(--admin-font-size-sm);
}
.donut-legend-list .muted {
  margin-left: var(--space-1);
}
.snapshot-desc :deep(.el-descriptions__label) {
  width: 110px;
}
</style>
