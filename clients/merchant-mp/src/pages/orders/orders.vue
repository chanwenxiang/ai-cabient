<template>
  <view class="page-root">
    <app-nav-bar title="柜机订单" home-url="/pages/home/home" />
    <app-underline-tabs
      layout="scroll"
      :items="statusTabItems"
      :value="status"
      @change="setStatus"
    />
    <view class="page-body">
      <view v-if="booting" class="loading"
        ><text>{{ UI_COPY.loading }}</text></view
      >
      <error-state
        v-else-if="error && !list.length && !filtersActive"
        :title="error"
        @retry="load"
      />
      <view v-else>
        <!-- 2026-11-10 筛选区瘦身：原来「搜索框 / 柜机+时间+零元单+重置 / 整宽导出按钮 / 导出说明」
             四段吃掉首屏约 40%，首条订单被推到 2/5 屏以下。现在：
             ① 重置并到搜索框行尾（低频但常要随手点，且脱离 aux 行后热区不再受限）；
             ② 导出从整宽按钮降级为 aux 行末的链接（低频动作不配整宽 + loading 文案已够反馈）；
             ③ 导出口径说明保留（审计 M3 要求披露「导出只认柜机筛选」），收成一行小字。 -->
        <view class="filter-panel">
          <scroll-view scroll-x :show-scrollbar="false" class="filter-aux">
            <text
              v-for="t in timeOptions"
              role="button"
              :key="t.value"
              class="aux-link"
              :class="{ active: timeRange === t.value }"
              @click="setTime(t.value)"
              >{{ t.label }}</text
            >
            <text
              role="button"
              class="aux-link"
              :class="{ active: showZeroOrders }"
              :aria-label="showZeroOrders ? '隐藏零元单' : '显示零元单'"
              @click="toggleZeroOrders"
              >{{ showZeroOrders ? '隐藏零元单' : '零元单' }}</text
            >
            <text
              v-if="canExport"
              role="button"
              class="aux-link aux-export"
              :aria-label="exporting ? '导出中' : '导出订单'"
              @click="exportOrders"
              >{{ exporting ? '导出中…' : '导出' }}</text
            >
          </scroll-view>
          <view class="search-row">
            <!-- 2026-12-09 用户指正换位置：柜机=维度筛选，与时间选项同排混淆——移到搜索行左侧 -->
            <view class="filter-picker-wrap">
              <picker
                :range="deviceOptions"
                range-key="label"
                :value="deviceIndex"
                @change="onDeviceChange"
              >
                <view class="filter-picker"
                  >{{ deviceLabel
                  }}<view
                    class="filter-picker-caret app-icon app-icon--chevron is-down"
                    aria-hidden="true"
                /></view>
              </picker>
            </view>
            <input
              v-model="keyword"
              class="search-input"
              placeholder="搜订单号或柜机"
              confirm-type="search"
              aria-label="搜索订单"
              @confirm="applySearch"
            />
            <!--
              2026-12-17 按钮收敛：filter-reset「重置」原 text-subtle(#b2b2b2) 压白底 2.1:1、22rpx → app-button text。
              · text 变体用 brand 色，对比度远优于原；:block="false" 保持行尾内联（原 inline-flex + flex-shrink:0）。
            -->
            <app-button
              variant="text"
              :block="false"
              aria-label="重置筛选"
              label="重置"
              @click="resetFilters"
            />
          </view>
          <!-- 口径说明（审计 M3 + P1）：导出按柜机/所选组织请求；状态/时间/关键词只影响列表 -->
          <text v-if="canExport" class="export-hint">{{ exportScopeText }}</text>
        </view>

        <view v-if="loading" class="loading inline"><text>筛选中…</text></view>
        <error-state v-else-if="error" compact :title="error" @retry="load" />
        <empty-state
          v-else-if="!visibleList.length"
          kind="orders"
          icon="/static/menu/orders.png"
          :title="filtersActive ? '当前筛选暂无订单' : '暂无柜机订单'"
          :hint="filtersActive ? '试试切换状态、点「零元单」或「重置」' : '有成交后会显示在这里'"
        />
        <view v-else class="wx-cells">
          <view
            v-for="item in visibleList"
            :key="item.orderId"
            class="wx-cell"
            hover-class="wx-cell-hover"
            role="button"
            :aria-label="`订单 ${fullId(item.orderId)} ${statusText(item.status)} ${money(item.totalAmountCents)}`"
            @click="onDetail(item)"
          >
            <view class="card-header">
              <text class="card-device">{{
                emptyDisplay(item.deviceName || item.deviceId, 'device')
              }}</text>
              <text class="card-status" :class="item.status">{{ statusText(item.status) }}</text>
            </view>
            <view class="card-main">
              <!-- 列表封面图：后端 OrderReadModel.coverImageUrl 一直下发，此前列表未展示 -->
              <image
                v-if="coverImageUrl(item)"
                class="card-cover"
                :src="thumbUrl(coverImageUrl(item), 200)"
                mode="aspectFill"
                lazy-load
              />
              <view v-else class="card-cover card-cover--fallback" aria-hidden="true">
                <text class="card-cover-text">{{ lineSummaryText(item).slice(0, 1) }}</text>
              </view>
              <view class="card-copy">
                <text class="card-goods">{{ lineSummaryText(item) }}</text>
                <!-- 信息密度（MA-511 ③）：零散的状态行并成两条行内片段，信息一条不减，
                     商品行以下从最多 5 行收到 2～3 行 -->
                <view class="card-meta-row">
                  <text class="card-meta"
                    >{{ channelText(item.payChannel) }} · {{ formatTime(item.createdAt) }}</text
                  ><text v-if="splitShown(item)" class="card-meta">
                    · 分账 {{ splitStatusText(item.splitStatus) }}</text
                  >
                </view>
                <view v-if="refundShown(item) || discountCents(item) > 0" class="card-meta-row">
                  <text v-if="refundShown(item)" class="card-refund">{{ refundText(item) }}</text
                  ><text v-if="discountCents(item) > 0" class="card-discount"
                    >{{ refundShown(item) ? ' · ' : '' }}优惠减{{
                      money(discountCents(item))
                    }}</text
                  >
                </view>
                <text class="card-id">单号 {{ fullId(item.orderId) }}</text>
              </view>
              <view class="card-amount-col">
                <text class="card-amount">{{ money(item.totalAmountCents) }}</text>
                <text
                  v-if="Number(item.originalAmountCents ?? 0) > Number(item.totalAmountCents ?? 0)"
                  class="card-origin"
                  >原价 {{ money(item.originalAmountCents) }}</text
                >
              </view>
            </view>
          </view>
          <view v-if="hasMore" class="load-more" role="button" @click="loadMore">
            {{ loadingMore ? UI_COPY.loading : `加载更多（已显示 ${list.length}/${listTotal}）` }}
          </view>
          <text v-else-if="listTruncated" class="trunc-hint"
            >共 {{ listTotal }} 条，已全部加载</text
          >
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, computed } from 'vue';
import { showError, showLongError } from '@/utils/notify';
import { onLoad, onPullDownRefresh, onReachBottom, onShow } from '@dcloudio/uni-app';
import { getOrgFilter } from '@/utils/org-filter';
import {
  emptyDisplay,
  formatDateTimeShort,
  orderStatusLabel,
  fmtMoney,
  shanghaiDateKey
} from '@aicabinet/shared-uni/format';
import { displayLabel } from '@aicabinet/shared-dict';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import {
  hasPerm,
  merchantApi,
  downloadAuthedFile,
  openExportedFile,
  isMerchantLoggedIn
} from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import { isOrderTerminal, useAutoRefresh } from '@/composables/use-auto-refresh';
import type { OpenApiOrderReadModelMerchant } from '@aicabinet/shared-types';
import { cleanLineSummary, thumbUrl } from '@aicabinet/shared-uni/product-image';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import { clearFilterMemory, readFilterMemory, writeFilterMemory } from '@/utils/filter-memory';
import {
  ordersExportDeviceGate,
  ordersExportScopeText,
  reconcileDeviceFilter
} from '@/utils/merchant-p1-guards';

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const canList = computed(() => hasPerm(me.value, 'merchant:orders:list'));
const canExport = computed(() => hasPerm(me.value, 'merchant:reports:export'));
const exporting = ref(false);
/** 当前所选组织（导出与列表同口径）；onShow/loadDevices 时刷新，导出时再读最新值 */
const exportOrgId = ref(getOrgFilter());

async function exportOrders() {
  if (exporting.value) return;
  exporting.value = true;
  try {
    // 与列表同口径传柜机 + 所选组织（P1：原只传柜机，未选柜机时导出范围大于组织收窄后的列表）。
    // 状态/时间/关键词仍不进导出，页面 export-hint 已明示。
    exportOrgId.value = getOrgFilter();
    const gate = ordersExportDeviceGate(
      filterDeviceId.value,
      deviceOptions.value.map((d) => d.value)
    );
    if (!gate.ok) {
      showLongError(gate.message, '导出失败');
      return;
    }
    const url = `${merchantApi.exportOrdersUrl(
      filterDeviceId.value || undefined,
      exportOrgId.value || undefined
    )}`;
    const file = await downloadAuthedFile(url);
    // MA-579：导出文件名里的日期取东八区（与列表展示同源）
    await openExportedFile(
      file,
      `merchant-orders-${shanghaiDateKey(new Date()).replace(/-/g, '')}.csv`
    );
  } catch (e) {
    showLongError(e, '导出失败');
  } finally {
    exporting.value = false;
  }
}

const loading = ref(false);
const booting = ref(true);
const loadingMore = ref(false);
const error = ref('');
const list = ref<OpenApiOrderReadModelMerchant[]>([]);
let loadSeq = 0;
const listTotal = ref(0);
const pageIndex = ref(0);
const hasMore = ref(false);
const PAGE_SIZE = 50;

const listTruncated = computed(
  () => listTotal.value > 0 && list.value.length > 0 && listTotal.value > list.value.length
);

/** 第四轮 B15：筛选记忆，退出再进不重置；深链参数（onLoad）在其后覆盖 */
const ORDERS_FILTER_KEY = 'merchant-orders-filter-v1';
const rememberedOrdersFilter = readFilterMemory<{
  keyword: string;
  status: string;
  timeRange: string;
  deviceId: string;
  showZero: string;
}>(ORDERS_FILTER_KEY);
const keyword = ref(rememberedOrdersFilter.keyword || '');
const status = ref(rememberedOrdersFilter.status || '');
const timeRange = ref(rememberedOrdersFilter.timeRange || 'all');
const filterDeviceId = ref(rememberedOrdersFilter.deviceId || '');
const showZeroOrders = ref(rememberedOrdersFilter.showZero === '1');

function persistOrdersFilter() {
  writeFilterMemory(ORDERS_FILTER_KEY, {
    keyword: keyword.value.trim(),
    status: status.value,
    timeRange: timeRange.value,
    deviceId: filterDeviceId.value,
    showZero: showZeroOrders.value ? '1' : '0'
  });
}
const filtersActive = computed(
  () =>
    !!status.value ||
    timeRange.value !== 'all' ||
    !!filterDeviceId.value ||
    !!keyword.value.trim() ||
    showZeroOrders.value
);
const deviceOptions = ref<{ label: string; value: string }[]>([]);
const statusOptions = [
  { value: '', label: '全部' },
  { value: 'PAID', label: displayLabel('order_status', 'PAID') },
  { value: 'REFUNDED', label: displayLabel('order_status', 'REFUNDED') },
  { value: 'PARTIAL_REFUNDED', label: displayLabel('order_status', 'PARTIAL_REFUNDED') },
  { value: 'DISPUTED', label: displayLabel('order_status', 'DISPUTED') },
  { value: 'CANCELLED', label: displayLabel('order_status', 'CANCELLED') }
];
const statusTabItems = statusOptions.map((s) => ({ key: s.value, label: s.label }));
const timeOptions = [
  { value: 'all', label: '全部时间' },
  { value: 'today', label: '今天' },
  { value: '7d', label: '近7天' },
  { value: '30d', label: '近30天' }
];
// 记忆里的状态/时间若已不在选项内（版本变更/脏数据），回落默认而非带着非法筛选查空
if (!statusOptions.some((s) => s.value === status.value)) status.value = '';
if (!timeOptions.some((t) => t.value === timeRange.value)) timeRange.value = 'all';
const deviceIndex = computed(() => {
  const i = deviceOptions.value.findIndex((d) => d.value === filterDeviceId.value);
  return Math.max(0, i);
});
const deviceLabel = computed(() => {
  const hit = deviceOptions.value.find((d) => d.value === filterDeviceId.value);
  if (hit) return hit.label;
  // 柜机下拉加载失败时保留原筛选（见 loadDevices catch），标签不得回落「全部柜机」
  // 冒充未筛选——列表仍按旧柜过滤，须把筛选柜机号明示出来。
  return filterDeviceId.value ? `柜机 ${filterDeviceId.value}` : '全部柜机';
});
const exportScopeText = computed(() =>
  ordersExportScopeText({
    deviceId: filterDeviceId.value,
    deviceLabel: deviceLabel.value,
    merchantId: exportOrgId.value
  })
);

function dateStr(offsetDays: number) {
  // MA-579：东八区日键（中国无夏令时，-N 天即 -N×24h），不再用本地 setDate 取日
  return shanghaiDateKey(new Date(Date.now() - offsetDays * 86400000));
}

function shouldExcludeZero() {
  if (showZeroOrders.value) return false;
  // 退款类 Tab 不过滤零额单：全额退款单总额可能为 0，部分退款单退款额>0 本就不为零，
  // 统一放行避免切到退款 Tab 后漏单（MA-527）。
  if (status.value === 'REFUNDED' || status.value === 'PARTIAL_REFUNDED') return false;
  return true;
}

function isZeroMoneyOrder(item: OpenApiOrderReadModelMerchant) {
  return Number(item.totalAmountCents ?? 0) <= 0 && Number(item.refundedCents ?? 0) <= 0;
}

const visibleList = computed(() =>
  shouldExcludeZero() ? list.value.filter((o) => !isZeroMoneyOrder(o)) : list.value
);

function orderParams(page = 0, size = PAGE_SIZE) {
  const params: Record<string, string | number> = { page, size };
  // CB-050 收尾：「我的-切换组织」上下文——默认按所选商户收窄订单（与柜机列表同语义）
  const org = getOrgFilter();
  if (org) params.merchantId = org;
  if (filterDeviceId.value) params.deviceId = filterDeviceId.value;
  if (status.value) params.status = status.value;
  if (timeRange.value === 'today') params.from = dateStr(0);
  else if (timeRange.value === '7d') params.from = dateStr(6);
  else if (timeRange.value === '30d') params.from = dateStr(29);
  const kw = keyword.value.trim();
  if (kw) params.keyword = kw;
  if (shouldExcludeZero()) params.excludeZero = 1;
  return params;
}

async function loadDevices() {
  try {
    // 与订单同一组织口径：所选商户下才有资格进筛选下拉
    const orgScope = getOrgFilter() || '';
    exportOrgId.value = orgScope;
    const devices = await merchantApi.devices();
    deviceOptions.value = [
      { label: '全部柜机', value: '' },
      // 生成类型里 deviceId 可选；缺 id 的柜机无法作为筛选项，直接丢弃（否则会与「全部柜机」撞空值）
      ...devices.flatMap((d) =>
        d.deviceId && (!orgScope || d.merchantId === orgScope)
          ? [{ label: d.deviceName || d.deviceId, value: d.deviceId }]
          : []
      )
    ];
    // P1：记忆/深链柜机已不在当前组织柜机内（解绑/切组织）时清筛选并明示——
    // 原实现标签回落「全部柜机」但列表仍按旧柜过滤，用户无从察觉。
    const reconciled = reconcileDeviceFilter(
      filterDeviceId.value,
      deviceOptions.value.map((d) => d.value)
    );
    if (reconciled.cleared) {
      filterDeviceId.value = reconciled.value;
      persistOrdersFilter();
      showError('原筛选柜机已不在当前柜机列表，已清除柜机筛选');
    }
  } catch {
    // 加载失败是「未知」不是「柜机已失效」：保留原筛选，只回落下拉选项，不误清深链/记忆
    deviceOptions.value = [{ label: '全部柜机', value: '' }];
  }
}

function applySearch() {
  persistOrdersFilter();
  load();
}

function setStatus(value: string) {
  status.value = value;
  persistOrdersFilter();
  load();
}

function setTime(value: string) {
  timeRange.value = value;
  persistOrdersFilter();
  load();
}

function toggleZeroOrders() {
  showZeroOrders.value = !showZeroOrders.value;
  persistOrdersFilter();
  load();
}

function onDeviceChange(e: { detail: { value: number } }) {
  const opt = deviceOptions.value[e.detail.value];
  filterDeviceId.value = opt ? opt.value : '';
  persistOrdersFilter();
  load();
}

function resetFilters() {
  keyword.value = '';
  status.value = '';
  timeRange.value = 'all';
  filterDeviceId.value = '';
  showZeroOrders.value = false;
  clearFilterMemory(ORDERS_FILTER_KEY);
  load();
}

/** 封面图字段后端已下发；生成类型若滞后也不让 type-check 红，缺失走首字兜底。 */
function coverImageUrl(item: OpenApiOrderReadModelMerchant): string {
  return String((item as { coverImageUrl?: string | null }).coverImageUrl || '');
}

function lineSummaryText(item: OpenApiOrderReadModelMerchant) {
  const summary = cleanLineSummary(item.lineSummary);
  if (summary) return summary;
  const n = Number(item.lineCount ?? 0);
  if (n <= 0 && Number(item.totalAmountCents ?? 0) <= 0) return '本次未取货';
  if (n <= 0) return '无商品明细';
  return `${n} 件商品`;
}

// CB-050：柜机详情「货柜订单」入口带 deviceId 预置筛选
onLoad((opts) => {
  const id = opts?.deviceId ? String(opts.deviceId) : '';
  // 2026-12-14：工作台「退款单」深链带 status（口径与后端 refundOrders=REFUNDED 一致）
  const st = opts?.status ? String(opts.status) : '';
  const validStatus = st && statusOptions.some((s) => s.value === st) ? st : '';
  if (!id && !validStatus) return;
  // 深链定位优先于筛选记忆：旧关键词/时间/零额/状态会把目标柜机或退款单藏空
  keyword.value = '';
  timeRange.value = 'all';
  showZeroOrders.value = false;
  status.value = validStatus;
  // uni 已解码 query：二次 decode 对含 % 的柜机号会抛 URIError 令 onLoad 中断，失败回落原值
  try {
    filterDeviceId.value = id ? decodeURIComponent(id) : '';
  } catch {
    filterDeviceId.value = id;
  }
  persistOrdersFilter();
});

onShow(() => {
  // 先校验柜机筛选是否仍有效再拉列表，避免失效旧柜先查一遍、清筛选后列表仍是旧口径
  void (async () => {
    await loadDevices();
    await load();
  })();
});
onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));

/**
 * 订单列表是分页的：load() 会把列表重置回第一页 ⇒ 已翻页时必须停表，否则把用户的翻页吞掉。
 * 有未到终态的订单时每 10 秒静默跟进，全部到终态即停表。
 */
useAutoRefresh({
  intervalMs: 10_000,
  load,
  shouldContinue: () => list.value.some((o) => !isOrderTerminal(o.status)),
  maxDurationMs: 300_000,
  canRefresh: () =>
    !loading.value && !loadingMore.value && pageIndex.value === 0 && !exporting.value
});

async function ensureOrdersMerchantMe(seq: number): Promise<boolean> {
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return false;
    seedMerchantMeDisplayCache(me);
  }
  if (seq !== loadSeq) return false;
  if (!me.value) {
    seedMerchantMeDisplayCache(me);
  }
  // R3-B-R3-4/R4-B-新3：弱网不可知 ≠「无订单权限」—— 返回 false 由调用方静默中止，
  // 网络态直接呈现在错误位（不踢回首页）
  if (!meFromServer.value) {
    booting.value = false;
    loading.value = false;
    error.value = '网络异常，暂时无法确认权限，请重试';
    return false;
  }
  return true;
}

function applyOrdersResponse(
  res: OpenApiOrderReadModelMerchant[] | { items?: OpenApiOrderReadModelMerchant[]; total?: number }
) {
  if (Array.isArray(res)) {
    list.value = res;
    listTotal.value = res.length;
  } else {
    list.value = res?.items || [];
    listTotal.value = res?.total ?? list.value.length;
  }
  pageIndex.value = 0;
  hasMore.value = list.value.length < listTotal.value;
}

function denyOrdersAccess() {
  booting.value = false;
  loading.value = false;
  showError('无订单权限');
  uni.navigateBack({ fail: () => uni.switchTab({ url: '/pages/home/home' }) });
}

async function fetchOrdersPage(seq: number) {
  const res = await merchantApi.orders(orderParams(0, PAGE_SIZE));
  if (seq !== loadSeq) return;
  applyOrdersResponse(res);
}

async function load() {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  const seq = ++loadSeq;
  // 🔴 复位 loadingMore（第四轮审计回归）：loadMore 在途时用户切筛选 → load() 递增
  // loadSeq → loadMore 的 finally 因 seq 错位跳过复位 → loadingMore 永久 true，
  // 此后触底/手动加载全被守卫拦死（分页死锁）。新 load 已重置 pageIndex/hasMore，
  // 在途 loadMore 的迟到结果由 seq 守卫丢弃，不会重复追加。
  loadingMore.value = false;
  if (!(await ensureOrdersMerchantMe(seq))) return;
  if (!canList.value) {
    denyOrdersAccess();
    return;
  }
  if (!list.value.length) loading.value = true;
  error.value = '';
  try {
    await fetchOrdersPage(seq);
  } catch (e) {
    if (seq !== loadSeq) return;
    if (list.value.length) {
      // 刷新失败保留已有列表并明示是旧数据，不得清空成「暂无订单」假状态
      showLongError(e, '刷新失败，当前显示的是上次数据');
    } else {
      listTotal.value = 0;
      hasMore.value = false;
      error.value = e instanceof Error ? e.message : '加载失败';
    }
  } finally {
    if (seq === loadSeq) {
      loading.value = false;
      booting.value = false;
    }
  }
}

// 触底自动加载（2026-10-23 审计 L4）：与 splits 页对齐；此前只有手动点「加载更多」
onReachBottom(() => {
  void loadMore();
});

async function loadMore() {
  if (!hasMore.value || loadingMore.value || loading.value) return;
  const seq = ++loadSeq;
  loadingMore.value = true;
  try {
    const next = pageIndex.value + 1;
    const res = await merchantApi.orders(orderParams(next, PAGE_SIZE));
    if (seq !== loadSeq) return;
    const items = Array.isArray(res) ? res : res?.items || [];
    if (!items.length) {
      hasMore.value = false;
      return;
    }
    const seen = new Set(list.value.map((o) => o.orderId));
    const appended = items.filter((o) => o.orderId && !seen.has(o.orderId));
    list.value = list.value.concat(appended);
    pageIndex.value = next;
    const total = Array.isArray(res) ? list.value.length : Number(res?.total ?? list.value.length);
    listTotal.value = total;
    hasMore.value = list.value.length < total && items.length >= PAGE_SIZE;
  } catch (e) {
    if (seq !== loadSeq) return;
    showLongError(e, '加载失败');
  } finally {
    if (seq === loadSeq) loadingMore.value = false;
  }
}

function statusText(s?: string) {
  return orderStatusLabel(s);
}

function channelText(channel?: string) {
  // 2026-10-14 巡检：改走 sys_dict（pay_channel），本地 map 已收编（含 PAYSCORE）
  return displayLabel('pay_channel', channel);
}

function splitStatusText(status?: string) {
  return (
    (
      {
        PENDING: '待处理',
        LEDGER_ONLY: '仅记账',
        ACCRUED: '待分账',
        WECHAT_SUBMITTED: '已提交',
        WECHAT_FAILED: '失败',
        SUBMITTED: '已提交',
        SUCCESS: '成功',
        FAILED: '失败',
        SETTLED: '已完结',
        VOIDED: '已冲正'
      } as Record<string, string>
    )[String(status || '').toUpperCase()] || String(status || '')
  );
}

function money(cents?: number) {
  return fmtMoney(cents);
}

function refundCents(item: OpenApiOrderReadModelMerchant) {
  // M-6：只信服务端 refundedCents，不再用 REFUNDED 状态反推全额
  const n = Number(item.refundedCents ?? 0);
  return Number.isFinite(n) && n > 0 ? n : 0;
}

/**
 * 订单号 / 流水号是客服与商户的**查询凭据**，列表必须与详情页一致地展示完整号。
 * 旧实现取末尾 14 位（`shortBizNo`），而订单详情页给的是完整号 —— 同一单号两处不一致，
 * 凭列表号查不到（W-8 同类）。此处只做空值兜底，不再截断。
 */
function fullId(id?: string) {
  return emptyDisplay(id, 'order');
}

function formatTime(t?: string) {
  return formatDateTimeShort(t, '暂无');
}

// 卡片两条行内片段的取值（MA-511 ③）：金额与判定只算一次，模板里不再堆长表达式
function discountCents(item: OpenApiOrderReadModelMerchant): number {
  return (
    Number(item.couponDiscountCents ?? 0) +
    Number(item.memberDiscountCents ?? 0) +
    Number(item.activityDiscountCents ?? 0)
  );
}

function splitShown(item: OpenApiOrderReadModelMerchant): boolean {
  return Boolean(item.splitStatus) && item.splitStatus !== 'LEDGER_ONLY';
}

function refundShown(item: OpenApiOrderReadModelMerchant): boolean {
  return (
    item.status === 'REFUNDED' ||
    item.status === 'PARTIAL_REFUNDED' ||
    Boolean(item.refundedAt) ||
    refundCents(item) > 0
  );
}

function refundText(item: OpenApiOrderReadModelMerchant): string {
  const label = displayLabel(
    'order_status',
    item.status === 'PARTIAL_REFUNDED' ? 'PARTIAL_REFUNDED' : 'REFUNDED'
  );
  const amount = refundCents(item) > 0 ? ` ${money(refundCents(item))}` : '';
  const at = item.refundedAt ? ` · ${formatTime(item.refundedAt)}` : '';
  return `${label}${amount}${at}`;
}

function onDetail(item: OpenApiOrderReadModelMerchant) {
  if (!item.orderId) return;
  uni.navigateTo({
    url: `/pages/order-detail/order-detail?orderId=${encodeURIComponent(item.orderId)}`
  });
}
</script>

<style scoped>
/* 2026-12-14：本页可点列表行用的是全局 .wx-cell（这里补显式热区，让门禁能证明整行可点） */
.wx-cell {
  min-width: 88rpx;
  min-height: 88rpx;
}
.card-meta-row {
  margin-top: var(--gap-xs);
}
.card-discount {
  font-size: var(--font-size-sm);
  color: var(--color-danger);
  font-weight: 600;
}
.card-refund {
  font-size: var(--font-size-sm);
  color: var(--warning);
}
.card-amount-col {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 4rpx;
  flex: 0 0 140rpx;
  width: 140rpx;
  min-width: 140rpx;
  box-sizing: border-box;
}
.card-origin {
  font-size: var(--font-size-xs);
  color: var(--text-subtle);
  text-decoration: line-through;
}

.page-root {
  /* globals in App.vue */
}
/* .empty 已删（模板零匹配，空态走 error-state 组件） */
.loading {
  text-align: center;
  padding: 80rpx var(--page-gutter);
  color: var(--text-muted);
  font-size: var(--font-size-md);
}
.loading.inline {
  padding: 40rpx var(--page-gutter);
}
/* 2026-10-23 死 CSS 清理：.compact-empty/.err/.card-hover/.card-thumb/.card-time
   均与模板零匹配（错误态走 error-state 组件、hover 用 wx-cell-hover、时间并入 card-meta） */
.filter-panel {
  background: var(--card-bg);
  border-radius: 0;
  padding: 20rpx var(--page-gutter) 14rpx;
  margin: 0;
  border: none;
  border-bottom: 1rpx solid rgba(0, 0, 0, 0.08);
}
/* 2026-11-10 筛选瘦身：搜索框与「重置」同行。重置离开 aux 行后不再有「撞 aux-link 热区」
   的约束（原 MA-162 注释所述场景已不存在），热区可以正常向四周扩。 */
.search-row {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
  /* 2026-12-09：排在时间行下方，留一行间距 */
  margin-top: 12rpx;
}
.search-input {
  /* 2026-12-09 用户反馈「这块太丑」：88rpx 深灰大块压迫感重，改细边浅底 pill——
     与 aux 行 chip 同视觉语言（浅底 + 1rpx 边 + 36rpx 圆角 + 76rpx 高）。 */
  flex: 1;
  min-width: 0;
  height: 76rpx;
  box-sizing: border-box;
  background: var(--card-bg);
  border: 1rpx solid var(--card-border);
  border-radius: var(--radius-control);
  padding: 0 28rpx;
  font-size: var(--font-size-body);
}
/* 筛选行横向滑动（2026-12-05 UI 审查）：窄屏不再换行/挤贴右缘，超宽部分左右滑出；
   写法对齐 consumer index .category-row（scroll-view + nowrap + 单行高度） */
.filter-aux {
  display: flex;
  align-items: center;
  gap: var(--gap-xs);
  flex-wrap: nowrap;
  white-space: nowrap;
  /* 2026-12-09：时间行上移到第一行（用户指正），不再需要上边距 */
  margin-top: 0;
  width: 100%;
  height: 72rpx;
  box-sizing: border-box;
}
/* 2026-12-17 统一（Type B 选择类 chip，不收敛到 app-button）：本页 .aux-link 曾是
   「#f1f5f9 浅灰底 + 透明边」，而 business / settlements / settlement-detail 三处同名类各写各的
   （无底 / 无底 / 白底+--radius-tag）。四处统一成下面这一份：
   · 白底 + 1rpx 描边 + 胶囊：白卡上靠描边可见、灰底页（settlement-detail）上靠白底可见，
     两个场景都成立；且与同排的 .filter-picker / .search-input 同视觉语言。
   · 选中态统一为「浅绿底 + 品牌字 + brand-mist 边」。
   · 热区配方不变：min-width/min-height + ::after 纵向外扩（MA-157 口径）。 */
.aux-link {
  position: relative;
  padding: var(--gap-xs) 20rpx;
  min-width: 88rpx;
  min-height: 32rpx;
  box-sizing: border-box;
  text-align: center;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
  flex-shrink: 0;
  border-radius: var(--radius-pill);
  background: var(--card-bg);
  border: 1rpx solid var(--color-border);
}
.aux-link::after {
  content: '';
  position: absolute;
  inset: -28rpx 0;
}
.aux-link.active {
  color: var(--brand);
  font-weight: 600;
  background: var(--brand-soft);
  border-color: var(--brand-mist);
}
/* 导出：低频动作降级为 aux 行末链接（原整宽 outline 按钮 + 说明行吃掉约 140rpx 首屏高度）。
   ⚠️ 门禁按类逐个算热区：尺寸写在 .aux-link 上救不了 .aux-export 本身，必须重复声明，
   纵向热区也同理——::after 与 .aux-link 同配方（横向不扩：左侧紧邻「零元单」chip）。 */
.aux-export {
  margin-left: auto;
  min-width: 88rpx;
  min-height: 32rpx;
  color: var(--brand);
  font-weight: 600;
}
.aux-export::after {
  content: '';
  position: absolute;
  inset: -28rpx 0;
}
.filter-picker-wrap {
  /* 搜索行内左侧的柜机选择器：内容宽、不参与拉伸（picker 根节点块级，view 包裹收宽） */
  display: inline-flex;
  flex-shrink: 0;
}
.filter-picker {
  /* 2026-12-09：浅绿整块视觉重量接近输入框，改细边浅底 chip（与 aux-link 同语言），
     右侧 ▾ 明示可点开选择器。 */
  display: inline-flex;
  align-items: center;
  gap: 6rpx;
  padding: var(--gap-xs) 20rpx;
  border-radius: var(--radius-pill);
  font-size: var(--font-size-sm);
  color: var(--text-muted);
  background: var(--card-bg);
  border: 1rpx solid var(--card-border);
  flex-shrink: 0;
}
.filter-picker-caret {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  margin-left: var(--gap-xs);
}
/* 2026-12-17：.filter-reset 已随「重置」收敛到 app-button text 删除（模板无引用）。 */
.export-hint {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-xs);
  color: var(--text-subtle);
}
.card {
  margin: 0 0 var(--gap-sm);
}
.card-header {
  display: flex;
  justify-content: space-between;
  margin-bottom: 10rpx;
}
.card-id {
  display: block;
  margin-top: 10rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  word-break: break-all;
}
.card-device {
  flex: 1;
  min-width: 0;
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.card-status {
  min-width: 108rpx;
  text-align: center;
  font-size: var(--font-size-sm);
  /* 2026-12-13 CB-103 打磨：四个状态色原先混着裸色（#f5e7dd / #1e40af / #dbeafe）与令牌，
     收口到语义令牌：待处理=警示、已支付=品牌、已退款=信息蓝、争议=橙、终态失败=中性灰。 */
  color: var(--warning);
  background: var(--warning-soft);
  padding: 4rpx 12rpx;
  border-radius: var(--radius-pill);
  box-sizing: border-box;
  flex-shrink: 0;
}
.card-status.PAID,
.card-status.COMPLETED {
  color: var(--brand-deep);
  background: var(--brand-soft);
}
.card-status.REFUNDED,
.card-status.PARTIAL_REFUNDED {
  color: var(--info);
  background: var(--info-soft);
}
.card-status.DISPUTED {
  color: var(--accent-orange);
  background: var(--warning-soft);
}
.card-status.CANCELLED,
.card-status.FAILED {
  color: var(--text-muted);
  background: var(--color-border);
}
.card-main {
  display: flex;
  align-items: center;
  gap: 20rpx;
  margin-top: 12rpx;
}
.card-cover {
  width: 96rpx;
  height: 96rpx;
  border-radius: 12rpx;
  flex-shrink: 0;
  background: var(--brand-mist);
}
.card-cover--fallback {
  display: flex;
  align-items: center;
  justify-content: center;
}
.card-cover-text {
  font-size: 36rpx;
  font-weight: 600;
  color: var(--text-subtle);
}
.card-copy {
  flex: 1;
  min-width: 0;
}
.card-goods {
  display: block;
  font-size: var(--font-size-body);
  font-weight: 600;
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.card-amount {
  font-size: var(--font-size-display-sm);
  font-weight: 700;
  color: var(--text-primary);
  flex-shrink: 0;
}
.card-meta {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.trunc-hint {
  display: block;
  text-align: center;
  color: var(--text-subtle);
  font-size: var(--font-size-sm);
  margin-top: var(--gap-xs);
}
.load-more {
  display: block;
  text-align: center;
  color: var(--brand);
  font-size: var(--font-size-caption);
  font-weight: 600;
  padding: 20rpx 0 var(--gap-xs);
  /* 2026-12-14 热区可证：整行可点，补齐两轴显式尺寸 */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.page-body {
  padding: 0 0 calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
</style>
