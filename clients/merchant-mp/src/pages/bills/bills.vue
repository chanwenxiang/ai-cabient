<template>
  <view class="page-root">
    <app-nav-bar title="账单" home-url="/pages/home/home" />
    <view class="page-body">
      <!-- 筛选：月份 + 设备（全部设备/单台），对照老系统账单页 -->
      <view class="filter-card">
        <picker mode="date" fields="month" :value="month" @change="onMonthChange">
          <view class="filter-chip">
            <text class="filter-label">月份</text>
            <text class="filter-value">{{ month }}</text>
          </view>
        </picker>
        <picker mode="selector" :range="deviceLabels" :value="deviceIndex" @change="onDeviceChange">
          <view class="filter-chip">
            <text class="filter-label">设备</text>
            <text class="filter-value">{{ deviceLabels[deviceIndex] || '全部设备' }}</text>
          </view>
        </picker>
      </view>

      <view v-if="loadError" class="banner-err">
        <text>{{ loadError }}</text>
        <text role="button" aria-label="重试" class="banner-retry" @click="load">重试</text>
      </view>

      <!-- 月销售报表：销售额/销售量/即时退款/余额退款/流量费/利润额 -->
      <view v-if="bill" class="bill-summary">
        <view class="bill-hero">
          <text class="hero-kicker"
            >{{ month }} · {{ deviceLabels[deviceIndex] || '全部设备' }}</text
          >
          <text class="hero-amount">{{ money(bill.salesCents) }}</text>
          <text class="hero-sub">销售额 {{ bill.salesQty }} 件 · {{ bill.orderCount }} 单</text>
        </view>
        <view class="kpi-grid">
          <view class="kpi-cell">
            <text class="kpi-label">销售额</text>
            <text class="kpi-value">{{ money(bill.salesCents) }}</text>
          </view>
          <view class="kpi-cell">
            <text class="kpi-label">销售量</text>
            <text class="kpi-value">{{ bill.salesQty }}</text>
          </view>
          <view class="kpi-cell">
            <text class="kpi-label">即时退款</text>
            <text class="kpi-value">{{ money(bill.instantRefundCents) }}</text>
          </view>
          <view class="kpi-cell">
            <text class="kpi-label">余额退款</text>
            <text class="kpi-value">{{ money(bill.balanceRefundCents) }}</text>
          </view>
          <view class="kpi-cell">
            <text class="kpi-label">流量费</text>
            <!-- MA-299（拍板）：流量费是商户级日扣费用（merchant_fee_ledger 无 device 维度），
                 按柜机筛选时该项不按销售额分摊，显示「商户级」而非误导性的 0。 -->
            <text class="kpi-value">{{
              selectedDeviceId && bill.dataFeeBasis === 'MERCHANT'
                ? '商户级'
                : money(bill.dataFeeCents)
            }}</text>
          </view>
          <view class="kpi-cell kpi-profit">
            <text class="kpi-label">利润额</text>
            <text class="kpi-value" :class="{ neg: Number(bill.profitCents ?? 0) < 0 }">{{
              money(bill.profitCents)
            }}</text>
          </view>
        </view>
        <!-- 第六轮路C 勾稽桥：C3 口径销售额已净退款，退款展示额不再减（旧文案双减误导） -->
        <view class="bridge">
          <view v-for="line in bridgeLines" :key="line.label" class="bridge-row">
            <view class="bridge-main">
              <text class="bridge-label" :class="{ total: line.total }">{{ line.label }}</text>
              <text v-if="line.note" class="bridge-note">{{ line.note }}</text>
            </view>
            <text class="bridge-amount" :class="{ total: line.total }">{{
              money(line.cents)
            }}</text>
          </view>
        </view>
        <view class="bill-note">
          <text v-if="selectedDeviceId && bill.dataFeeBasis === 'MERCHANT'"
            >单柜视图利润额未扣商户级流量费（不按柜机分摊），全量视图已扣。</text
          >
          <text v-else>利润额 = 销售额（已净退款）− 商品成本 − 流量费 − 商户承担券成本</text>
          <!-- 2026-12-09：与「经营分析」口径区分——两页都显示销售额/单数但算法不同，
               商户常问「为什么数字不一样」 -->
          <text class="bill-note-sub"
            >本页为月账单·剩余行销售利润口径（含退款与流量费）；「结算对账」的月度结算单为分账发生额口径，两者并存不互替、金额不可直接互减。近
            N 天毛利看「经营分析」。</text
          >
          <!-- 2026-12-09：流量费/租金此前只有汇总数字，看不到逐条扣费依据 -->
          <view
            class="bill-note-link"
            role="button"
            aria-label="查看费用明细"
            @click="goSettlementDetail('fee')"
          >
            <text>费用明细（租金 / 流量费逐条）</text>
            <view class="bill-note-chevron app-icon app-icon--chevron" aria-hidden="true" />
          </view>
        </view>
      </view>

      <view v-if="loading" class="muted center">{{ loadingLabel() }}</view>
      <EmptyState v-else-if="bill && bill.days.length === 0" description="该月暂无账单数据" />

      <!-- 按日明细：每天一块（对照老系统逐日展开行） -->
      <view v-if="bill && bill.days.length" class="section">
        <view class="section-title">
          <text>按日明细</text>
        </view>
        <!--
          深链指向的那天可能不在明细里：后端只返回「有交易」的日子，零销售额（如刚过零点还没出单）
          当天就没有这一行，此时既无卡可滚也无卡可描边。2026-12-14 实测点「经营日报」就落在这里，
          不给提示会像「又跳错了」⇒ 明说这一天的明细为空。
        -->
        <view v-if="focusDayMiss" class="day-focus-miss"
          >{{ focusDay }} 无交易明细（该日销售额为 0，账单只列有交易的日子）</view
        >
        <view
          v-for="day in bill.days"
          :key="day.day"
          :id="'day-' + day.day"
          class="day-card"
          :class="{ 'day-card--focus': day.day === focusDay }"
        >
          <view class="day-head">
            <text class="day-date">{{ day.day }}</text>
            <text class="day-profit" :class="{ neg: day.profitCents < 0 }">
              利润 {{ money(day.profitCents) }}
            </text>
          </view>
          <view class="day-grid">
            <view class="day-cell">
              <text class="day-label">销售额</text>
              <text class="day-value">{{ money(day.salesCents) }}</text>
            </view>
            <view class="day-cell">
              <text class="day-label">销售量</text>
              <text class="day-value">{{ day.salesQty }}</text>
            </view>
            <view class="day-cell">
              <text class="day-label">订单</text>
              <text class="day-value">{{ day.orderCount }}</text>
            </view>
            <view class="day-cell">
              <text class="day-label">即时退款</text>
              <text class="day-value">{{ money(day.instantRefundCents) }}</text>
            </view>
            <view class="day-cell">
              <text class="day-label">余额退款</text>
              <text class="day-value">{{ money(day.balanceRefundCents) }}</text>
            </view>
          </view>
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onLoad, onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { computed, ref } from 'vue';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { fmtMoney, shanghaiDateKey } from '@aicabinet/shared-uni/format';
import { loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import { hasPerm, merchantApi, isMerchantLoggedIn } from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import type { MerchantMonthlyBill } from '@aicabinet/shared-types';
import { monthlyBillBridge } from '@/utils/profit-bridge';

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const canView = computed(() => hasPerm(me.value, 'merchant:settlements:view'));

function currentMonth() {
  const d = new Date();
  // MA-579：月份键与展示同源东八区（设备非 +8 时区时本地 getMonth 会跨月错位）
  return shanghaiDateKey(d).slice(0, 7);
}

const month = ref(currentMonth());
/**
 * 选中设备存 deviceId（'' = 全部设备），下标只做 picker 派生展示。
 * 原按下标存选中：设备列表刷新后顺序/增减变化，下标会串到另一台柜机，
 * 标题与账单口径静默换柜。
 */
const selectedDeviceId = ref('');
const devices = ref<Array<{ deviceId: string; deviceName?: string }>>([]);
const deviceIndex = computed(() => {
  if (!selectedDeviceId.value) return 0;
  const idx = devices.value.findIndex((d) => d.deviceId === selectedDeviceId.value);
  return idx >= 0 ? idx + 1 : 0;
});
const deviceLabels = computed(() => [
  '全部设备',
  ...devices.value.map((d) => d.deviceName || d.deviceId)
]);
const bill = ref<MerchantMonthlyBill | null>(null);
const bridgeLines = computed(() => (bill.value ? monthlyBillBridge(bill.value) : []));
const loading = ref(false);
const loadError = ref('');
/**
 * 深链定位（2026-12-14）：消息中心「经营日报」的 bizId 是日期键，跳本页时带
 * `?month=YYYY-MM&day=YYYY-MM-DD`，进来直接切到那一个月并滚到那一天。
 * 只定位一次（scrolledFor），避免每次 onShow 重新跳把用户手滑的位置拽回去。
 */
const focusDay = ref('');
let scrolledFor = '';
/** 深链指向的这天没有明细行（后端只返回有交易的日子）⇒ 列表里给一句说明，别让人以为跳错了 */
const focusDayMiss = computed(
  () =>
    !!focusDay.value &&
    !!bill.value &&
    !(bill.value.days || []).some((d) => d.day === focusDay.value)
);

/** 金额展示（分→元）走 fmtMoney 口径：缺失/非法显「暂无」，不假 ¥0.00。 */
function money(cents?: number | null) {
  return fmtMoney(cents);
}

/** 2026-12-09：进入结算明细页（费用 / 调整记录两个 tab）。 */
function goSettlementDetail(tab: 'fee' | 'adjust') {
  uni.navigateTo({ url: `/pages/settlement-detail/settlement-detail?tab=${tab}` });
}

function onMonthChange(e: { detail: { value: string } }) {
  month.value = e.detail.value;
  // 手动换月后深链定位日失效：不清会误报「该日无明细」并在切回时误高亮
  focusDay.value = '';
  scrolledFor = '';
  // R2-B8：标题取 month、内容取 bill —— 不清就会在「新月份」的标题下显示上个月的
  // 销售额/利润（以及加载中那一段的错配）。换筛选即视为旧内容作废。
  bill.value = null;
  void load();
}

function onDeviceChange(e: { detail: { value: number } }) {
  const idx = Number(e.detail.value) || 0;
  selectedDeviceId.value = idx > 0 ? (devices.value[idx - 1]?.deviceId ?? '') : '';
  // 换柜后定位日口径已变（日报是全柜口径），清定位避免误报无明细
  focusDay.value = '';
  scrolledFor = '';
  bill.value = null;
  void load();
}

async function loadDevices() {
  try {
    devices.value = ((await merchantApi.devices()) || []).filter(
      (d): d is typeof d & { deviceId: string } => !!d.deviceId
    );
  } catch {
    // MA-563：列表失败保留旧 devices 与已选 deviceId，口径不静默变化
    return;
  }
  // 刷新后按 deviceId 校验：选中柜已不在列表（被移除/解绑）才回落全部设备并重拉，
  // 顺序变化只影响派生下标，不串柜。
  if (selectedDeviceId.value && !devices.value.some((d) => d.deviceId === selectedDeviceId.value)) {
    selectedDeviceId.value = '';
    bill.value = null;
    void load();
  }
}

/** 请求序号守卫（接口层审计 2026-10-20 M10）：快速切换月份/设备时旧响应不得覆盖新结果 */
let loadSeq = 0;

async function load() {
  if (!isMerchantLoggedIn()) return;
  const seq = ++loadSeq;
  // 🔴 冷启动首屏 me 必为 null（composable 的 onShow 刷新是异步，页面 load 同步先跑）：
  // 先拉 me 再判权限，否则首屏误报「没有查看账单的权限」（2026-11-10 审计 §7#1，
  // 对齐 orders/settlements 等页 ensureXMerchantMe 先例）。
  // R2-B9：refreshMe 失败会走去权缓存（permissions 清空）——那是「权限不知道」，
  // 不是「没有权限」。只有压根没有内存态（me 为 null）时才算不可知，报网络错误可重试。
  let permUnknown = false;
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return;
    permUnknown = !meFromServer.value;
    seedMerchantMeDisplayCache(me);
  }
  if (seq !== loadSeq) return;
  if (permUnknown) {
    loading.value = false;
    loadError.value = '网络异常，暂时无法确认查看账单的权限，请重试';
    return;
  }
  if (!canView.value) {
    // MA-563：无权限分支也要复位 loading 并清空 bill——否则在途 load 的 finally 因 seq 跳过，
    // loading 永久 true，错误条下面一直转「加载中」
    loading.value = false;
    bill.value = null;
    loadError.value = '没有查看账单的权限';
    return;
  }
  loading.value = true;
  loadError.value = '';
  try {
    const deviceId = selectedDeviceId.value || undefined;
    const data = await merchantApi.monthlyBill(month.value, deviceId);
    if (seq !== loadSeq) return;
    // 2026-12-14 用户要求：按日明细最近的一天排最前（后端按升序返回，展示层倒排）。
    // 不原地 sort——data 可能来自接口缓存对象，改它的数组会污染缓存。
    bill.value = {
      ...data,
      days: [...(data.days || [])].sort((a, b) => String(b.day).localeCompare(String(a.day)))
    };
    void scrollToFocusDay();
  } catch (err) {
    if (seq !== loadSeq) return;
    loadError.value = err instanceof Error ? err.message : '账单加载失败';
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

onLoad((opts) => {
  const monthParam = String(opts?.month || '').trim();
  const dayParam = String(opts?.day || '').trim();
  // 只接受严格格式，脏参数一律忽略（不把用户带到「不存在的月份」）
  if (/^\d{4}-\d{2}$/.test(monthParam)) month.value = monthParam;
  if (/^\d{4}-\d{2}-\d{2}$/.test(dayParam)) focusDay.value = dayParam;
});

onShow(() => {
  void load();
  // 设备列表低频变化：已有缓存时 onShow 不重拉（省一次全量 devices 请求），下拉刷新才强制更新
  if (!devices.value.length) void loadDevices();
});

onPullDownRefresh(async () => {
  try {
    await Promise.all([load(), loadDevices()]);
  } finally {
    uni.stopPullDownRefresh();
  }
});

/**
 * 滚动到深链指定的那一天（只做一次）。用 selectorQuery 取相对视口的位置再换算 scrollTop，
 * 比 `pageScrollTo({ selector })` 在各端更稳（支付宝端不支持 selector 形式）。
 */
async function scrollToFocusDay() {
  const day = focusDay.value;
  if (!day || scrolledFor === day) return;
  if (!bill.value?.days?.some((d) => d.day === day)) return;
  scrolledFor = day;
  await new Promise((r) => setTimeout(r, 120));
  uni
    .createSelectorQuery()
    .select(`#day-${day}`)
    .boundingClientRect((rect) => {
      const top = (rect as { top?: number } | null)?.top;
      if (top == null) return;
      // 顶部有筛选卡与汇总块：留一点余量，别把目标卡顶到状态栏下面
      uni.pageScrollTo({ scrollTop: Math.max(0, top - 24), duration: 260 });
    })
    .exec();
}
</script>

<style scoped>
.page-root {
  min-height: 100vh;
  background: var(--page-bg);
}
.page-body {
  padding: var(--gap-md) var(--gap-md) var(--gap-lg);
}
.filter-card {
  display: flex;
  gap: var(--gap-xs);
  margin-bottom: var(--gap-sm);
}
/* 2026-12-14 用户要求：月份与设备两个筛选平分一行。
   picker 是页面模板里的内建标签（非子组件），页面 scoped 样式够得到；
   min-width: 0 让长设备名能收缩，不会把另一半挤没。 */
.filter-card > picker {
  flex: 1 1 0;
  min-width: 0;
}
.filter-chip {
  display: flex;
  align-items: center;
  gap: var(--gap-xs);
  background: var(--card-bg);
  border-radius: var(--radius-control);
  padding: var(--gap-xs) var(--gap-sm);
  font-size: var(--font-size-md);
  box-sizing: border-box;
  width: 100%;
  min-width: 0;
}
.filter-label {
  color: var(--text-muted);
  flex-shrink: 0;
}
.filter-value {
  flex: 1 1 auto;
  min-width: 0;
  font-weight: 600;
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.banner-err {
  display: flex;
  justify-content: space-between;
  align-items: center;
  background: var(--danger-soft);
  color: var(--danger);
  border-radius: var(--radius-control);
  padding: var(--gap-xs) var(--gap-sm);
  font-size: var(--font-size-body);
  margin-bottom: var(--gap-sm);
}
.banner-retry {
  font-weight: 600;
  /* 2026-12-14 热区可证：视觉不变，纵向用伪元素扩到 88rpx */
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 32rpx;
  box-sizing: border-box;
}
.banner-retry::after {
  content: '';
  position: absolute;
  inset: -28rpx 0;
}
.bill-summary {
  background: var(--card-bg);
  border-radius: var(--radius-card);
  padding: var(--gap-md);
  margin-bottom: var(--gap-sm);
}
/* 第六轮路C 利润勾稽桥 */
.bridge {
  margin-top: var(--gap-sm);
}
.bridge-row {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--gap-sm);
  padding: 10rpx 0;
  border-bottom: 1rpx solid var(--color-border-subtle);
}
.bridge-main {
  display: flex;
  flex-direction: column;
  gap: 4rpx;
  min-width: 0;
}
.bridge-label {
  font-size: var(--font-size-sm);
  color: var(--text-primary);
}
.bridge-label.total,
.bridge-amount.total {
  font-weight: 700;
}
.bridge-note {
  font-size: var(--font-size-xs);
  color: var(--text-muted);
  line-height: 1.45;
}
.bridge-amount {
  font-size: var(--font-size-sm);
  color: var(--text-primary);
  white-space: nowrap;
}
.bill-hero {
  display: flex;
  flex-direction: column;
  gap: var(--gap-xs);
  padding-bottom: var(--gap-xs);
  border-bottom: 1rpx solid var(--color-border-subtle);
  /* 2026-12-13 用户要求：主数字与指标块一律居中（与首页/经营分析/结算对账同口径） */
  text-align: center;
}
.hero-kicker {
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.hero-amount {
  font-size: var(--font-size-display);
  font-weight: 700;
  color: var(--text-primary);
  font-variant-numeric: tabular-nums;
}
.hero-sub {
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: var(--gap-xs);
  padding-top: var(--gap-xs);
}
/* 2026-12-13 用户要求：全端「数字 + 标签」指标块一律居中（与首页主数字/三格指标同口径） */
.kpi-cell {
  display: flex;
  flex-direction: column;
  gap: var(--gap-xs);
  text-align: center;
}
.kpi-label {
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.kpi-value {
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
  /* 金额排版：等宽数字（ui-style-guide 硬规则） */
  font-variant-numeric: tabular-nums;
}
/* 金额语义（2026-12-05 UI 审查）：零/正利润用中性深色，只有亏损（负数）才标红 */
.kpi-profit .kpi-value.neg {
  color: var(--color-neg);
}
.bill-note {
  margin-top: var(--gap-xs);
  font-size: var(--font-size-xs);
  color: var(--text-subtle);
}
.section {
  margin-top: var(--gap-xs);
}
.section-title {
  font-size: var(--font-size-md);
  font-weight: 600;
  margin: var(--gap-xs) 4rpx;
  color: var(--text-primary);
}
.day-card {
  background: var(--card-bg);
  border-radius: var(--radius-card);
  padding: var(--gap-sm) var(--gap-md);
  margin-bottom: var(--gap-sm);
}
/* 从「消息中心 → 经营日报」带 ?day= 进来时，定位到的那一天描一圈品牌色，便于一眼找到 */
.day-card--focus {
  box-shadow: 0 0 0 3rpx var(--brand-mist);
}
/* 目标日没有明细行时的说明（见模板注释）：与日期卡同宽，弱化为提示语气 */
.day-focus-miss {
  margin-bottom: var(--gap-sm);
  padding: var(--gap-xs) var(--gap-sm);
  border-radius: var(--radius-tag);
  background: var(--brand-soft);
  color: var(--text-muted);
  font-size: var(--font-size-caption);
  line-height: 1.5;
}
.day-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding-bottom: var(--gap-xs);
  border-bottom: 1rpx solid var(--color-border-subtle);
}
.day-date {
  font-weight: 600;
  font-size: var(--font-size-md);
  color: var(--text-primary);
}
.day-profit {
  font-size: var(--font-size-body);
  font-weight: 600;
  /* 与上方利润额 KPI 同口径：零/正值中性深色，只有负数（亏损）标红（2026-12-05 UI 审查） */
  color: var(--text-primary);
  font-variant-numeric: tabular-nums;
}
.day-profit.neg {
  color: var(--color-neg);
}
.day-grid {
  display: grid;
  grid-template-columns: repeat(3, 1fr);
  gap: var(--gap-xs);
  padding-top: var(--gap-xs);
}
.day-cell {
  display: flex;
  flex-direction: column;
  gap: var(--gap-xs);
  text-align: center;
}
.day-label {
  font-size: var(--font-size-xs);
  color: var(--text-muted);
}
.day-value {
  font-size: var(--font-size-body);
  font-weight: 600;
  color: var(--text-primary);
  font-variant-numeric: tabular-nums;
}
.muted.center {
  text-align: center;
  color: var(--text-muted);
  padding: var(--gap-lg) 0;
  font-size: var(--font-size-body);
}

.bill-note-sub {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-xs);
  line-height: 1.5;
  color: var(--text-muted);
}

.bill-note-link {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: var(--gap-xs);
  padding: var(--gap-xs) 0;
  /* 2026-12-14 热区可证（整行可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
  font-size: var(--font-size-sm);
  color: var(--brand);
}
.bill-note-chevron {
  font-size: var(--font-size-lg);
  color: var(--text-subtle);
}
</style>
