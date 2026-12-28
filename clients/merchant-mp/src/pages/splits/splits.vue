<template>
  <view class="page">
    <app-nav-bar title="分账明细" home-url="/pages/home/home" />
    <app-underline-tabs layout="auto" :items="splitTabs" :value="tab" @change="switchTab" />
    <view class="page-body">
      <view v-if="focusOrderId" class="focus-banner">
        <text class="focus-text">已定位订单 {{ displayBizNo(focusOrderId) }}</text>
        <text role="button" class="focus-clear" @click="clearFocusOrder">清除</text>
      </view>

      <list-skeleton v-if="loading && !list.length" :rows="3" label="分账" />
      <error-state v-else-if="error && !list.length" :title="error" @retry="retryLoad" />
      <empty-state
        v-else-if="!list.length"
        icon="/static/menu/splits.png"
        :title="emptyTitle"
        :hint="emptyHint"
      />
      <view v-else>
        <view
          v-for="s in list"
          :key="s.splitId"
          class="card item"
          :class="{ focus: focusOrderId && String(s.orderId) === focusOrderId }"
        >
          <view class="head">
            <text class="tag" :class="statusClass(s.status)">{{ statusLabel(s.status) }}</text>
            <text class="time">{{ formatTime(s.createdAt) }}</text>
          </view>
          <text class="title">订单 {{ displayBizNo(s.orderId) }}</text>
          <text class="meta"
            >柜机 {{ emptyDisplay(s.deviceName || s.deviceId, 'device') }} · 商户所得
            {{ money(s.merchantCents) }}</text
          >
          <text class="meta"
            >毛额 {{ money(s.grossCents) }} · 平台 {{ money(s.platformCents) }}</text
          >
          <text v-if="splitSettleMeta(s, formatTime)" class="meta">
            {{ splitSettleMeta(s, formatTime) }}
          </text>
          <text v-if="s.wechatOutOrderNo" class="meta">外部单 {{ s.wechatOutOrderNo }}</text>
          <text v-if="s.failureReason" class="fail"
            >失败原因：{{ splitFailureReasonLabel(s.failureReason) }}</text
          >
        </view>
        <view v-if="hasMore && !focusOrderId" class="load-more" role="button" @click="loadMore">{{
          loadingMore ? UI_COPY.loading : loadMoreLabel
        }}</view>
        <text v-else-if="list.length && !focusOrderId" class="trunc-hint">{{ doneHint }}</text>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { showLongError } from '@/utils/notify';
import { onLoad, onPullDownRefresh, onReachBottom, onShow } from '@dcloudio/uni-app';
import { hasPerm, merchantApi, isMerchantLoggedIn } from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import { displayLabel } from '@aicabinet/shared-dict';
import {
  emptyDisplay,
  displayBizNo,
  formatDateTimeMinute,
  fmtMoney
} from '@aicabinet/shared-uni/format';
import type { RevenueSplit } from '@aicabinet/shared-types';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import { splitFailureReasonLabel, splitSettleMeta } from '@/utils/list-meta-display';

/** M-P2-6：分页尺寸；与订单列表同量级，禁止一次拉 100。 */
const PAGE_SIZE = 20;
const FOCUS_SCAN_MAX_PAGES = 10;
/** 深链扫描用大页（接口无 orderId 过滤参数）：10 页×100 覆盖最近千条，仍未命中只报「未定位到」不宣称不存在 */
const FOCUS_SCAN_PAGE_SIZE = 100;
const focusScanTruncated = ref(false);

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const loading = ref(true);
const loadingMore = ref(false);
const error = ref('');
const tab = ref<'FAILED' | 'ALL'>('FAILED');
const splitTabs = [
  { key: 'FAILED', label: '失败' },
  { key: 'ALL', label: '全部' }
];
const list = ref<RevenueSplit[]>([]);
const pageIndex = ref(0);
const hasMore = ref(false);
const listTotal = ref(0);
/** M-P2-2：消息深链携带的订单号，用于置顶高亮。 */
const focusOrderId = ref('');

let loadSeq = 0;

const emptyTitle = computed(() => {
  if (focusOrderId.value && focusScanTruncated.value) return '未定位到该订单的分账';
  if (focusOrderId.value) return '未找到该订单的分账';
  return tab.value === 'FAILED' ? '暂无分账异常' : '暂无分账记录';
});
const emptyHint = computed(() => {
  if (focusOrderId.value && focusScanTruncated.value)
    return '已扫描最近的分账记录仍未定位到（更早记录未扫完），可清除定位后翻页查看，或核对订单号';
  if (focusOrderId.value) return '可清除定位后查看全部，或核对订单是否已分账';
  return '订单分账后会出现在这里；失败单请核对微信收款账户';
});
const loadMoreLabel = computed(() => {
  if (listTotal.value > 0) {
    return `加载更多（已显示 ${list.value.length}/${listTotal.value}）`;
  }
  return '加载更多';
});
const doneHint = computed(() => {
  if (listTotal.value > 0) return `共 ${listTotal.value} 条，已全部加载`;
  return `已显示 ${list.value.length} 条`;
});

onLoad((query) => {
  const status = String(query?.status || '').toUpperCase();
  if (status === 'ALL') tab.value = 'ALL';
  else tab.value = 'FAILED';
  focusOrderId.value = String(query?.orderId || query?.id || '').trim();
});

onShow(() => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  void load(true);
});

onPullDownRefresh(async () => {
  try {
    await load(true);
  } finally {
    uni.stopPullDownRefresh();
  }
});

onReachBottom(() => {
  if (!focusOrderId.value) void loadMore();
});

function switchTab(next: string) {
  const key = next === 'ALL' ? 'ALL' : 'FAILED';
  if (tab.value === key) return;
  tab.value = key;
  void load(true);
}

function clearFocusOrder() {
  focusOrderId.value = '';
  focusScanTruncated.value = false;
  void load(true);
}

function retryLoad() {
  void load(true);
}

function money(cents?: number | null) {
  return fmtMoney(cents);
}

// 与 list-meta-display.TimeFormatter 同签名（iso?: string | null）：splitSettleMeta 会把可空时间透传进来
function formatTime(t?: string | null) {
  return formatDateTimeMinute(t, '暂无');
}

function statusLabel(status?: string) {
  return displayLabel('split_status', status, '未知状态');
}

function statusClass(status?: string) {
  const s = String(status || '').toUpperCase();
  if (s === 'WECHAT_FAILED' || s === 'FAILED') return 'fail';
  if (s === 'SUCCESS' || s === 'SETTLED') return 'ok';
  if (s === 'LEDGER_ONLY') return 'warn';
  return 'warn';
}

function applyFocusOrder(rows: RevenueSplit[]): RevenueSplit[] {
  const oid = focusOrderId.value;
  if (!oid) return rows;
  const matched = rows.filter((x) => String(x.orderId || '') === oid);
  if (matched.length) {
    const rest = rows.filter((x) => String(x.orderId || '') !== oid);
    // 深链扫描最多收集 10 页×100 条：定位命中只置顶展示一页量级，
    // 全量渲染上千张卡会卡死小程序；其余记录清除定位后分页查看。
    return [...matched, ...rest].slice(0, Math.max(PAGE_SIZE, matched.length));
  }
  return [];
}

function mergeFailedPages(
  aItems: RevenueSplit[],
  bItems: RevenueSplit[],
  existingIds?: Set<string>
): RevenueSplit[] {
  const seen = existingIds ? new Set(existingIds) : new Set<string>();
  const out: RevenueSplit[] = [];
  for (const x of [...aItems, ...bItems]) {
    if (!x?.splitId || seen.has(x.splitId)) continue;
    seen.add(x.splitId);
    out.push(x);
  }
  out.sort((x, y) => String(y.createdAt || '').localeCompare(String(x.createdAt || '')));
  return out;
}

async function fetchPage(
  page: number,
  size = PAGE_SIZE
): Promise<{
  rows: RevenueSplit[];
  total: number;
  pageFull: boolean;
}> {
  if (tab.value === 'ALL') {
    const res = await merchantApi.revenueSplits(page, size);
    const rows = res?.items || [];
    const total = Number(res?.total ?? rows.length);
    return { rows, total, pageFull: rows.length >= size };
  }
  const [a, b] = await Promise.all([
    merchantApi.revenueSplits(page, size, 'WECHAT_FAILED'),
    merchantApi.revenueSplits(page, size, 'FAILED')
  ]);
  const aItems = a?.items || [];
  const bItems = b?.items || [];
  const rows = mergeFailedPages(aItems, bItems);
  const total = Number(a?.total || 0) + Number(b?.total || 0);
  const pageFull = aItems.length >= size || bItems.length >= size;
  return { rows, total, pageFull };
}

/** 深链：在多页中扫描目标订单（失败 Tab 未命中则切全部）。 */
async function loadFocused(seq: number): Promise<void> {
  const oid = focusOrderId.value;
  let collected: RevenueSplit[] = [];
  let mode: 'FAILED' | 'ALL' = tab.value;

  let truncated = false;
  const scan = async (which: 'FAILED' | 'ALL') => {
    tab.value = which;
    collected = [];
    truncated = false;
    for (let p = 0; p < FOCUS_SCAN_MAX_PAGES; p++) {
      const { rows, pageFull } = await fetchPage(p, FOCUS_SCAN_PAGE_SIZE);
      if (seq !== loadSeq) return false;
      const seen = new Set(collected.map((x) => x.splitId!).filter(Boolean));
      const extra = rows.filter((x) => x.splitId && !seen.has(x.splitId));
      collected = collected.concat(extra);
      if (collected.some((x) => String(x.orderId || '') === oid)) return true;
      if (!pageFull) break;
      if (p === FOCUS_SCAN_MAX_PAGES - 1) truncated = true;
    }
    return collected.some((x) => String(x.orderId || '') === oid);
  };

  let hit = await scan(mode);
  if (!hit && mode === 'FAILED') {
    hit = await scan('ALL');
  }
  if (seq !== loadSeq) return;
  focusScanTruncated.value = !hit && truncated;
  list.value = applyFocusOrder(collected);
  pageIndex.value = 0;
  hasMore.value = false;
  listTotal.value = list.value.length;
  if (!hit) {
    list.value = [];
  }
}

async function load(reset: boolean) {
  const seq = ++loadSeq;
  // 🔴 复位 loadingMore（第四轮审计回归，同 orders.vue）：loadMore 在途时
  // 切 tab/onShow 触发 load() → loadSeq 递增 → loadMore 的 finally 因 seq
  // 错位跳过复位 → loadingMore 永久 true，分页死锁。迟到结果由 seq 守卫丢弃。
  loadingMore.value = false;
  if (reset) {
    pageIndex.value = 0;
    hasMore.value = false;
    listTotal.value = 0;
    // MA-561：reset（切 Tab/清定位）时作废旧列表并置 loading——否则旧 Tab 的行会顶着
    // 新 Tab 标题显示，且 loading=false 不出骨架屏，资金页易被当成真实数据。
    list.value = [];
    loading.value = true;
  }
  error.value = '';
  // MA-562：refreshMe 失败但服务端态已知（meFromServer）时继续用既有权限发请求，不整页清空报错；
  // 只有权限真不可知才写 error（对照 bills/business 用 meFromServer 区分）。
  let meOk = true;
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return;
    seedMerchantMeDisplayCache(me);
    meOk = false;
  }
  if (seq !== loadSeq) return;
  if (!meOk && !meFromServer.value) {
    loading.value = false;
    error.value = '网络异常，暂时无法确认权限，请重试';
    list.value = [];
    hasMore.value = false;
    return;
  }
  try {
    if (!hasPerm(me.value, 'merchant:splits:list')) {
      if (seq !== loadSeq) return;
      error.value = '无分账明细权限';
      list.value = [];
      hasMore.value = false;
      return;
    }
    if (focusOrderId.value) {
      await loadFocused(seq);
      return;
    }
    const { rows, total, pageFull } = await fetchPage(0);
    if (seq !== loadSeq) return;
    list.value = rows;
    pageIndex.value = 0;
    listTotal.value = total;
    hasMore.value = pageFull && (total <= 0 || rows.length < total);
  } catch (e) {
    if (seq !== loadSeq) return;
    if (!isMerchantLoggedIn()) return;
    seedMerchantMeDisplayCache(me);
    list.value = [];
    hasMore.value = false;
    error.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

async function loadMore() {
  if (!hasMore.value || loadingMore.value || loading.value || focusOrderId.value) return;
  const seq = ++loadSeq;
  loadingMore.value = true;
  try {
    const next = pageIndex.value + 1;
    const { rows, total, pageFull } = await fetchPage(next);
    if (seq !== loadSeq) return;
    if (!rows.length) {
      hasMore.value = false;
      return;
    }
    const seen = new Set(list.value.map((x) => x.splitId).filter(Boolean) as string[]);
    const appended =
      tab.value === 'FAILED'
        ? mergeFailedPages(rows, [], seen)
        : rows.filter((x) => x.splitId && !seen.has(x.splitId));
    if (tab.value === 'FAILED') {
      // M-9：失败页签由 WECHAT_FAILED / FAILED 两源合并，页内排序不足以保证跨页顺序；
      // 合并后对整体按 createdAt 倒序重排。
      list.value = mergeFailedPages(list.value.concat(appended), []);
    } else {
      list.value = list.value.concat(appended);
    }
    pageIndex.value = next;
    if (total > 0) listTotal.value = total;
    hasMore.value =
      pageFull &&
      appended.length > 0 &&
      (listTotal.value <= 0 || list.value.length < listTotal.value);
  } catch (e) {
    if (seq !== loadSeq) return;
    showLongError(e, '加载失败');
  } finally {
    if (seq === loadSeq) loadingMore.value = false;
  }
}
</script>

<style scoped>
.page {
  padding: 0;
  min-height: 100vh;
  box-sizing: border-box;
}
.focus-banner {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--gap-sm);
  margin-bottom: var(--gap-sm);
  padding: var(--gap-sm) 20rpx;
  border-radius: var(--radius-card);
  background: var(--card-bg);
  border: 1rpx solid var(--brand);
}
.focus-text {
  flex: 1;
  font-size: var(--font-size-caption);
  color: var(--brand);
  font-weight: 600;
}
.focus-clear {
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  padding: 4rpx var(--gap-xs);
  /* 2026-12-14 热区可证（清除焦点筛选） */
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.card {
  margin-bottom: var(--gap-sm);
  /* 焦点态靠 border-color 表达（见 .card.item.focus），故保留透明描边占位 */
  border: 2rpx solid transparent;
}
.card.item.focus {
  border-color: var(--brand);
}
.state {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: var(--gap-sm);
  color: var(--text-muted);
}
.head {
  display: flex;
  align-items: center;
  gap: 12rpx;
  margin-bottom: 10rpx;
}
.tag {
  font-size: var(--font-size-sm);
  line-height: 1;
  padding: var(--gap-xs) 12rpx;
  border-radius: var(--radius-pill);
  font-weight: 600;
}
.tag.fail {
  color: var(--color-danger);
  background: rgba(185, 28, 28, 0.12);
}
.tag.ok {
  color: var(--brand);
  background: var(--brand-soft);
}
.tag.warn {
  color: var(--warning);
  background: rgba(180, 83, 9, 0.14);
}
.time {
  margin-left: auto;
  color: var(--text-subtle);
  font-size: var(--font-size-sm);
}
.title {
  display: block;
  font-size: var(--font-size-lg);
  font-weight: 650;
  color: var(--brand-deep);
}
.meta {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}
.fail {
  display: block;
  margin-top: 12rpx;
  font-size: var(--font-size-caption);
  color: var(--color-danger);
  line-height: 1.5;
}
.load-more {
  text-align: center;
  padding: var(--gap-md) var(--gap-sm);
  color: var(--brand);
  font-size: var(--font-size-caption);
  font-weight: 600;
  /* 2026-12-14 热区可证（整行可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.trunc-hint {
  display: block;
  text-align: center;
  padding: var(--gap-sm);
  color: var(--text-muted);
  font-size: var(--font-size-sm);
}
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(var(--gap-md) + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
</style>
