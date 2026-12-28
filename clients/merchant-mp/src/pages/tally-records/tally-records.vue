<script setup lang="ts">
/**
 * 理货记录（CB-050 扩展，嗨便利对照）：按柜机聚合「盘点 / 配货」两类动作历史。
 * 配货 = 补货任务行粒度（TallyLedgerService 只读聚合）；盘点 = AISLE_AUDIT 事件流。
 */
import { onLoad, onPullDownRefresh } from '@dcloudio/uni-app';
import { ref } from 'vue';
import { showError, showLongError } from '@/utils/notify';
import { isMerchantLoggedIn, merchantApi } from '@/utils/merchant-api';
import { displayLabel } from '@aicabinet/shared-dict';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import { formatDateTimeShort } from '@aicabinet/shared-uni/format';
import { tallyTimeLabel } from '@/utils/list-meta-display';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import type {
  OpenApiPageResultDeviceOpsEventDto,
  OpenApiPageResultTallyRecordRowDto
} from '@aicabinet/shared-types';

function recordTime(kind: 'restock' | 'stocktake', iso?: string | null) {
  return tallyTimeLabel(kind, iso, (t) => formatDateTimeShort(t, ''));
}

const deviceId = ref('');
const deviceName = ref('');
const mode = ref<'restock' | 'stocktake'>('restock');
const loading = ref(false);
const loadError = ref('');

interface RestockRow {
  lineId: number;
  taskId: number;
  lineType: string;
  skuName: string;
  quantity: number | null;
  slotId: string | null;
  operatorName: string | null;
  taskStatus: string;
  completedAt: string | null;
}
interface StocktakeRow {
  eventId: number;
  title: string;
  detail: string | null;
  createdAt: string;
}
const restockRows = ref<RestockRow[]>([]);
const stocktakeRows = ref<StocktakeRow[]>([]);
const restockTotal = ref(0);
const stocktakeTotal = ref(0);
const restockLoaded = ref(false);
const stocktakeLoaded = ref(false);
// 2026-10-23 审计 M4：原先两 tab 固定 page0/size50 静默截断，补加载更多。
const PAGE_SIZE = 50;
const restockPage = ref(0);
const stocktakePage = ref(0);
const restockHasMore = ref(false);
const stocktakeHasMore = ref(false);
const loadingMore = ref(false);
/** loadMore 序号守卫（2026-10-23 第五轮审计 L-3）：切 tab 使迟到的旧页 append 失效 */
let loadMoreSeq = 0;

onLoad((opts) => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  // uni 已解码 query：柜名含 %（如「50%折扣柜」）二次 decode 会抛 URIError 令页面空白
  const safeDecode = (v: unknown) => {
    const s = v ? String(v) : '';
    try {
      return decodeURIComponent(s);
    } catch {
      return s;
    }
  };
  deviceId.value = safeDecode(opts?.deviceId);
  deviceName.value = safeDecode(opts?.name);
  void load();
});

async function load() {
  if (!deviceId.value) return;
  // 🔴 作废在途 loadMore（2026-10-23 第五轮审计）：切 tab 触发 load() 时，
  // 迟到的旧页 append 会污染新列表；同时复位 loadingMore 防分页死锁
  // （同 orders/splits/disputes 已修模式，check-mp-defect-classes 门禁兜底）
  // R11-M-N7：load 自身也持有代际（onLoad/下拉/切 tab 三入口可并发）——
  // 旧 load 的迟到响应会提前收起 loading、并把 loadError 写进错误 tab
  const seq = ++loadMoreSeq;
  loading.value = true;
  loadError.value = '';
  loadingMore.value = false;
  try {
    if (mode.value === 'restock') {
      const res = await merchantApi.deviceTallyRecords(deviceId.value, 0, PAGE_SIZE, 30);
      if (seq !== loadMoreSeq) return;
      restockRows.value = toRestockRows(res);
      restockTotal.value = Number(res.total ?? restockRows.value.length);
      restockPage.value = 0;
      restockHasMore.value =
        restockRows.value.length >= PAGE_SIZE && restockRows.value.length < restockTotal.value;
      restockLoaded.value = true;
    } else {
      const res = await merchantApi.deviceStocktakeEvents(deviceId.value, 0, PAGE_SIZE);
      if (seq !== loadMoreSeq) return;
      stocktakeRows.value = toStocktakeRows(res);
      stocktakeTotal.value = Number(res.total ?? stocktakeRows.value.length);
      stocktakePage.value = 0;
      stocktakeHasMore.value =
        stocktakeRows.value.length >= PAGE_SIZE &&
        stocktakeRows.value.length < stocktakeTotal.value;
      stocktakeLoaded.value = true;
    }
  } catch (e) {
    if (seq !== loadMoreSeq) return;
    loadError.value = e instanceof Error ? e.message : '加载理货记录失败';
    showError(loadError.value);
  } finally {
    if (seq === loadMoreSeq) loading.value = false;
  }
}

async function loadMore() {
  if (loadingMore.value || loading.value) return;
  if (mode.value === 'restock' && !restockHasMore.value) return;
  if (mode.value === 'stocktake' && !stocktakeHasMore.value) return;
  // seq 守卫（2026-10-23 第五轮审计 L-3）：restock 翻页在途时切到 stocktake tab，
  // load() 已重置 restockRows，迟到的旧页append 进来会让 restock 列表缺第 0 页
  const seq = ++loadMoreSeq;
  loadingMore.value = true;
  try {
    if (mode.value === 'restock') {
      const res = await merchantApi.deviceTallyRecords(
        deviceId.value,
        restockPage.value + 1,
        PAGE_SIZE,
        30
      );
      if (seq !== loadMoreSeq) return;
      const rows = toRestockRows(res);
      // 翻页去重：台账在翻页间新增会让页边界重叠，同 lineId 只留一份
      const seen = new Set(restockRows.value.map((r) => r.lineId).filter((id) => id > 0));
      restockRows.value = restockRows.value.concat(
        rows.filter((r) => !(r.lineId > 0 && seen.has(r.lineId)))
      );
      restockTotal.value = Number(res.total ?? restockTotal.value);
      restockPage.value += 1;
      restockHasMore.value =
        rows.length >= PAGE_SIZE && restockRows.value.length < restockTotal.value;
    } else {
      const res = await merchantApi.deviceStocktakeEvents(
        deviceId.value,
        stocktakePage.value + 1,
        PAGE_SIZE
      );
      if (seq !== loadMoreSeq) return;
      const rows = toStocktakeRows(res);
      const seen = new Set(stocktakeRows.value.map((r) => r.eventId).filter((id) => id > 0));
      stocktakeRows.value = stocktakeRows.value.concat(
        rows.filter((r) => !(r.eventId > 0 && seen.has(r.eventId)))
      );
      stocktakeTotal.value = Number(res.total ?? stocktakeTotal.value);
      stocktakePage.value += 1;
      stocktakeHasMore.value =
        rows.length >= PAGE_SIZE && stocktakeRows.value.length < stocktakeTotal.value;
    }
  } catch (e) {
    if (seq !== loadMoreSeq) return;
    showLongError(e, '加载更多失败');
  } finally {
    if (seq === loadMoreSeq) loadingMore.value = false;
  }
}

function toRestockRows(res: OpenApiPageResultTallyRecordRowDto): RestockRow[] {
  return (res.items || []).map((r) => ({
    lineId: Number(r.lineId ?? 0),
    taskId: Number(r.taskId ?? 0),
    lineType: String(r.lineType || ''),
    skuName: String(r.skuName || '').trim() || '未知商品',
    quantity:
      r.quantity == null || !Number.isFinite(Number(r.quantity)) ? null : Number(r.quantity),
    slotId: r.slotId == null ? null : String(r.slotId),
    operatorName: r.operatorName == null ? null : String(r.operatorName),
    taskStatus: String(r.taskStatus || ''),
    completedAt: r.completedAt == null ? null : String(r.completedAt)
  }));
}

function toStocktakeRows(res: OpenApiPageResultDeviceOpsEventDto): StocktakeRow[] {
  return (res.items || []).map((e) => ({
    eventId: Number(e.eventId ?? 0),
    title: String(e.title || ''),
    detail: e.detail == null ? null : String(e.detail),
    createdAt: String(e.createdAt || '')
  }));
}

function switchMode(m: 'restock' | 'stocktake') {
  if (mode.value === m) return;
  mode.value = m;
  void load();
}

// MA-130：本地 map 只认 `PUT_ON`——那是这一页发明的键，后端全仓 0 处写入，
// 实际写的是 RESTOCK（上架）/ PULL_OFF（下架）⇒ 配货 Tab 每行 chip 裸显 "RESTOCK"。
// 改走 shared-dict 单源（restock_line_type / replenishment_task_status，V171 已种）。
/**
 * MA-546：下架判定对齐后端三值（isPullOffType：PULL_OFF | REMOVE | PULL）——
 * 历史别名 REMOVE/PULL 不在字典里（V418 只删字典项未改数据），只认 PULL_OFF 会把它们当上架。
 */
function isPullOff(t: string): boolean {
  const code = String(t || '')
    .trim()
    .toUpperCase();
  return code === 'PULL_OFF' || code === 'REMOVE' || code === 'PULL';
}

function lineTypeLabel(t: string): string {
  // 历史下架别名统一按 PULL_OFF 的字典标签展示，避免「未知类型」
  return displayLabel('restock_line_type', isPullOff(t) ? 'PULL_OFF' : t, '未知类型');
}

function taskStatusLabel(s: string): string {
  return displayLabel('replenishment_task_status', s, '未知状态');
}

onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));

/** 缺参属不可恢复错误（重试读同一个空 id 永远失败）：给「返回上一页」兜底动作 */
function goBack() {
  uni.navigateBack({ fail: () => uni.switchTab({ url: '/pages/home/home' }) });
}
</script>

<template>
  <view>
    <app-nav-bar title="理货记录" home-url="/pages/home/home" />
    <view class="page-body">
      <!-- 缺参走共享 error-state 整页空态（与 device-detail/announcements-detail 同形态）；
           不可恢复 ⇒ 不给重试，只给返回动作（2026-12-05 UI 审查：去顶部红字横条） -->
      <error-state
        v-if="!deviceId"
        title="缺少柜机参数"
        hint="请从柜机详情进入"
        :show-retry="false"
      >
        <app-button label="返回上一页" @click="goBack" />
      </error-state>
      <template v-else>
        <view class="card head-card">
          <text class="title">{{ deviceName || `柜机 ${deviceId}` }}</text>
          <text class="meta"
            >{{ mode === 'stocktake' ? '近 14 天记录' : '近 30 天记录' }} · 实时同步自平台台账</text
          >
        </view>

        <view class="mode-tabs">
          <view
            class="mode-tab"
            :class="{ active: mode === 'restock' }"
            role="button"
            @click="switchMode('restock')"
          >
            <text>{{ restockLoaded ? `配货（${restockTotal}）` : '配货' }}</text>
          </view>
          <view
            class="mode-tab"
            :class="{ active: mode === 'stocktake' }"
            role="button"
            @click="switchMode('stocktake')"
          >
            <text>{{ stocktakeLoaded ? `盘点（${stocktakeTotal}）` : '盘点' }}</text>
          </view>
        </view>

        <view v-if="loading" class="card"
          ><text class="meta">{{ UI_COPY.loading }}</text></view
        >
        <error-state
          v-else-if="loadError"
          :title="loadError"
          hint="请检查网络后重试"
          @retry="load"
        />
        <template v-else-if="mode === 'restock'">
          <!-- 行身份用 lineId：开门柜 slot_id 恒 null，用 taskId-skuName-slotId 拼会让
               同任务同 SKU 的两行撞 key，「加载更多」增量渲染时错行。 -->
          <view
            v-for="(r, idx) in restockRows"
            :key="r.lineId > 0 ? r.lineId : `r-${idx}`"
            class="card record-card"
          >
            <view class="record-head">
              <text class="record-tag" :class="isPullOff(r.lineType) ? 'off' : 'on'">
                {{ lineTypeLabel(r.lineType) }}
              </text>
              <text class="record-title">{{ r.skuName }}</text>
              <text class="record-qty" :class="isPullOff(r.lineType) ? 'off' : 'on'">
                {{
                  r.quantity == null
                    ? '—'
                    : r.quantity === 0
                      ? '0'
                      : `${isPullOff(r.lineType) ? '-' : '+'}${Math.abs(r.quantity)}`
                }}
              </text>
            </view>
            <text class="meta">
              {{ r.slotId ? `货道 ${r.slotId} · ` : '' }}{{ r.operatorName || '未知操作员' }} ·
              {{ taskStatusLabel(r.taskStatus) }}
            </text>
            <text v-if="recordTime('restock', r.completedAt)" class="meta">
              {{ recordTime('restock', r.completedAt) }}
            </text>
          </view>
          <view v-if="restockLoaded && !restockRows.length" class="card">
            <empty-state compact title="近 30 天没有配货记录" />
          </view>
          <text v-if="restockHasMore" role="button" class="load-more" @click="loadMore">
            {{
              loadingMore
                ? UI_COPY.loading
                : `加载更多（已显示 ${restockRows.length}/${restockTotal}）`
            }}
          </text>
        </template>
        <template v-else>
          <view
            v-for="(e, idx) in stocktakeRows"
            :key="e.eventId > 0 ? e.eventId : `e-${idx}`"
            class="card record-card"
          >
            <view class="record-head">
              <text class="record-tag st">盘点</text>
              <text class="record-title">{{ e.title?.trim() || '盘点记录' }}</text>
            </view>
            <text v-if="e.detail" class="meta">{{ e.detail }}</text>
            <text v-if="recordTime('stocktake', e.createdAt)" class="meta">
              {{ recordTime('stocktake', e.createdAt) }}
            </text>
          </view>
          <view v-if="stocktakeLoaded && !stocktakeRows.length" class="card">
            <empty-state compact title="暂无盘点记录——可在柜机详情点「柜机盘点」开始第一次实盘" />
          </view>
          <text v-if="stocktakeHasMore" role="button" class="load-more" @click="loadMore">
            {{
              loadingMore
                ? UI_COPY.loading
                : `加载更多（已显示 ${stocktakeRows.length}/${stocktakeTotal}）`
            }}
          </text>
        </template>
      </template>
    </view>
  </view>
</template>

<style scoped>
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
}
.card {
  margin-bottom: var(--gap-md);
}
.load-more {
  display: block;
  text-align: center;
  color: var(--brand);
  font-size: var(--font-size-caption);
  font-weight: 600;
  padding: 12rpx 0 var(--gap-xs);
  /* 2026-12-14 热区可证（整行可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.head-card {
  display: flex;
  flex-direction: column;
  gap: var(--gap-xs);
}
.title {
  font-size: 32rpx;
  font-weight: 700;
}
.meta {
  font-size: 24rpx;
  color: var(--text-subtle);
}
.mode-tabs {
  display: flex;
  gap: var(--gap-sm);
  margin-bottom: var(--gap-md);
}
/* 配货/盘点切换 = Type B 选择类 chip（语义是「选哪个视图」不是「做一件事」）⇒ 不收敛到 app-button。
   2026-12-17：只把写死的 #fff 换成令牌（值等价，--card-bg / --white 都是 #ffffff）。 */
.mode-tab {
  flex: 1;
  text-align: center;
  padding: var(--gap-sm) 0;
  /* 2026-12-14 热区可证：等分切换补最小两轴 */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
  border-radius: var(--radius-control);
  background: var(--card-bg);
  font-size: 28rpx;
  color: var(--text-muted);
  border: 1rpx solid var(--color-border);
}
.mode-tab.active {
  background: var(--color-primary);
  color: var(--white);
  border-color: var(--color-primary);
  font-weight: 600;
}
.record-card {
  display: flex;
  flex-direction: column;
  gap: var(--gap-xs);
}
.record-head {
  display: flex;
  align-items: center;
  gap: 12rpx;
}
.record-tag {
  font-size: 22rpx;
  padding: 4rpx 12rpx;
  border-radius: var(--radius-tag);
  background: var(--success-soft);
  color: var(--success);
}
.record-tag.off {
  background: var(--danger-soft);
  color: var(--danger);
}
.record-tag.st {
  background: var(--info-soft);
  color: var(--info);
}
.record-title {
  font-size: 28rpx;
  font-weight: 600;
  flex: 1;
  min-width: 0;
  overflow-wrap: anywhere;
}
.record-qty {
  font-weight: 700;
  font-variant-numeric: tabular-nums;
}
.record-qty.on {
  color: var(--success);
}
.record-qty.off {
  color: var(--danger);
}
</style>
