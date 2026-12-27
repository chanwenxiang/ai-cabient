<template>
  <view>
    <app-nav-bar title="点位定价" home-url="/pages/home/home" />
    <view class="page-body">
      <view v-if="!canView" class="card">
        <text class="err">{{
          meFromServer ? '当前账号无定价查看权限' : '网络异常，暂时无法确认权限，请重试'
        }}</text>
        <!-- R9-化妆3：弱网不可知给页内重试（本页无下拉刷新声明） -->
        <view v-if="!meFromServer" role="button" class="retry-hit" @click="load(false)">重试</view>
      </view>
      <template v-else>
        <view class="card">
          <view class="toolbar">
            <view class="toolbar-main">
              <picker :range="deviceOptions" range-key="label" @change="onDevicePick">
                <view class="picker">柜机：{{ selectedLabel }}</view>
              </picker>
            </view>
            <!-- 2026-12-17 按钮收敛：.history-btn 手写胶囊 → app-button ghost / sm / pill。
                 · ghost（brand-soft 底 + brand 字）与原配色等价。
                 · :block="false"：原 flex-shrink:0 + 写死 130rpx 宽，与左侧柜机选择器同行。 -->
            <app-button
              variant="ghost"
              size="sm"
              shape="pill"
              :block="false"
              label="调价历史"
              @click="openHistory"
            />
          </view>
          <text v-if="!canEdit" class="meta warn"
            >定价只读：请运营后台「商户」打开「商户改价」，且账号具备改价权限后重新进入本页</text
          >
          <text v-else class="meta tip"
            >点右侧价格框改价，离开即保存；勾选多柜可一次同价批量保存，清空批量价则恢复基准价</text
          >
          <!-- 第四轮 B2：搜索（商品/柜机）+ 筛选记忆；20 柜同价不再逐柜逐行 -->
          <view class="search-row">
            <input
              v-model="keyword"
              class="search-input"
              type="text"
              placeholder="搜索商品名 / 编码 / 柜机"
              confirm-type="search"
              @input="persistFilterMemory"
            />
            <text v-if="keyword" role="button" class="search-clear" @click="clearKeyword"
              >清除</text
            >
          </view>
          <view v-if="canEdit" class="batch-bar">
            <text role="button" class="batch-toggle" @click="toggleSelectAllFiltered">{{
              allFilteredSelected ? '取消全选' : `全选当前 ${filteredRows.length} 条`
            }}</text>
            <text class="batch-count">已选 {{ selectedRows.length }} 条</text>
            <view class="batch-price">
              <text class="yen">¥</text>
              <input
                v-model="batchPriceYuan"
                class="batch-input"
                type="digit"
                placeholder="统一价"
                :disabled="batchSaving"
              />
            </view>
            <app-button
              size="sm"
              shape="pill"
              :block="false"
              :loading="batchSaving"
              :disabled="!selectedRows.length"
              label="批量保存"
              @click="saveBatch"
            />
          </view>
          <text v-if="canEdit && batchMarginWarning" class="meta batch-warn">
            {{ batchMarginWarning }}
          </text>
        </view>

        <list-skeleton v-if="loading && !rows.length" :rows="4" label="价格" />
        <error-state v-else-if="error && !rows.length" :title="error" @retry="() => load(false)" />
        <view v-else>
          <view v-if="error" class="banner-err">
            <text>{{ error }}</text>
            <text role="button" aria-label="重试" class="banner-retry" @click="load(false)"
              >重试</text
            >
          </view>
          <view v-for="p in filteredRows" :key="draftKey(p)" class="card row">
            <view
              v-if="canEdit"
              class="check"
              :class="{ on: isSelected(p) }"
              role="checkbox"
              :aria-checked="isSelected(p)"
              :aria-label="`勾选 ${p.deviceName || p.deviceId} ${p.skuName}`"
              @click="toggleSelect(p)"
              >{{ isSelected(p) ? '✓' : '' }}</view
            >
            <!-- 商品图/条码/库存：定价接口 MerchantSkuPricing 一直返回，此前行内未展示 -->
            <image
              v-if="p.imageUrl"
              class="sku-thumb"
              :src="thumbUrl(p.imageUrl, 200)"
              mode="aspectFill"
              lazy-load
            />
            <view v-else class="sku-thumb sku-thumb--fallback" aria-hidden="true">
              <text class="sku-thumb-text">{{ (p.skuName || '?').slice(0, 1) }}</text>
            </view>
            <view class="row-main">
              <text class="name">{{ p.skuName }}</text>
              <text class="meta"
                >{{ p.deviceName || p.deviceId
                }}<text v-if="p.inventoryQty != null"> · 库存 {{ p.inventoryQty }}</text
                ><text v-if="p.barcode"> · 条码 {{ p.barcode }}</text></text
              >
              <text class="meta range"
                >基准 {{ money(p.basePriceCents) }}
                <text v-if="p.minPriceCents != null || p.maxPriceCents != null">
                  · 可改 {{ p.minPriceCents != null ? money(p.minPriceCents) : '未设' }}–{{
                    p.maxPriceCents != null ? money(p.maxPriceCents) : '未设'
                  }}
                </text>
              </text>
              <!-- 第六轮路B定价洞察：成本(每支)/现价毛利率/近7天销量；成本未录如实标注不按0算 -->
              <text class="meta insight" :class="marginClass(p.effectivePriceCents, p)">
                {{ insightText(p) }}
              </text>
            </view>
            <view class="price-col">
              <text class="effective">{{ money(p.effectivePriceCents) }}</text>
              <view v-if="canEdit" class="price-edit">
                <text class="yen">¥</text>
                <input
                  v-model="draft[draftKey(p)]"
                  class="input"
                  type="digit"
                  :placeholder="pricePlaceholder(p)"
                  :disabled="savingKey === draftKey(p)"
                  @blur="savePrice(p)"
                />
              </view>
              <!-- 改价实时预览：草稿价（清空=基准价）对应的毛利率，亏本/低毛利标红黄，只警示不拦截 -->
              <text
                v-if="canEdit && previewText(p)"
                class="price-preview"
                :class="marginClass(previewPriceCents(p), p)"
                >{{ previewText(p) }}</text
              >
              <text v-if="canEdit" class="price-hint">{{
                savingKey === draftKey(p)
                  ? '保存中…'
                  : p.overridePriceCents != null
                    ? '已覆盖 · 清空恢复基准'
                    : '输入新价后离开保存'
              }}</text>
            </view>
          </view>
          <empty-state
            v-if="!filteredRows.length"
            icon="/static/menu/pricing.png"
            :title="rows.length ? '当前筛选暂无定价' : '暂无定价数据'"
            :hint="rows.length ? '试试清除搜索或切换柜机' : '选择柜机后可查看 SKU 基准价与覆盖价'"
          />
        </view>

        <AppSheet
          :visible="historyVisible"
          :body-scroll="false"
          aria-label="调价历史"
          @close="historyVisible = false"
        >
          <view class="dialog-head">
            <text class="dialog-title">调价历史</text>
            <text
              class="dialog-close"
              role="button"
              aria-label="关闭"
              @click="historyVisible = false"
              >×</text
            >
          </view>
          <scroll-view scroll-y class="sheet-scroll">
            <view v-if="historyLoading" class="meta center">{{ UI_COPY.loading }}</view>
            <view v-else-if="!history.length" class="meta center"
              >暂无本商户柜机的调价记录；改价成功后会出现在这里</view
            >
            <view v-for="(h, i) in history" :key="i" class="history-row">
              <view class="history-main">
                <text class="history-sku">{{ historyProductName(h) }}</text>
                <text class="history-detail">{{ formatMerchantPriceHistoryDetail(h.detail) }}</text>
              </view>
              <view class="history-time">
                <text class="meta">{{ historyCabinet(h) }}</text>
                <text class="meta">{{ formatTime(h.changedAt) }}</text>
              </view>
            </view>
          </scroll-view>
        </AppSheet>
      </template>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { showError, showSuccess, showLongError } from '@/utils/notify';
import { onHide, onShow, onUnload } from '@dcloudio/uni-app';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import AppSheet from '@/components/AppSheet.vue';
import {
  centsToYuanDigits,
  yuanToCents,
  fmtMoney,
  formatDateTimeShort,
  formatSkuNameWithSpec,
  formatMerchantPriceHistoryDetail
} from '@aicabinet/shared-uni/format';
import { hasPerm, merchantApi, isMerchantLoggedIn } from '@/utils/merchant-api';
import {
  marginLevel,
  marginLevelLabel,
  marginRateText,
  unitMarginCents
} from '@/utils/pricing-insight';
import type { MerchantSkuVelocity } from '@aicabinet/shared-types';
import {
  useMerchantMe,
  canEditPricingWithPerm,
  seedMerchantMeDisplayCache
} from '@/composables/useMerchantMe';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import { thumbUrl } from '@aicabinet/shared-uni/product-image';
import { readFilterMemory, writeFilterMemory } from '@/utils/filter-memory';
import type { MerchantSkuPriceChange, MerchantSkuPricing } from '@aicabinet/shared-types';

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const loading = ref(true);
const error = ref('');
const rows = ref<MerchantSkuPricing[]>([]);
const draft = ref<Record<string, string>>({});
const devices = ref<{ deviceId: string; deviceName?: string }[]>([]);
/** 第四轮 B2/B15：筛选记忆（柜机 + 搜索词），退出再进不重置 */
const PRICING_FILTER_KEY = 'merchant-pricing-filter-v1';
const rememberedFilter = readFilterMemory<{ deviceId: string; keyword: string }>(
  PRICING_FILTER_KEY
);
const selectedDeviceId = ref(rememberedFilter.deviceId || '');
const keyword = ref(rememberedFilter.keyword || '');
const selectedKeys = ref<Record<string, boolean>>({});
const batchPriceYuan = ref('');
const batchSaving = ref(false);
/** 第六轮路B：近7天销量（velocity 按柜拉取，key=deviceId::skuId）；U-F4 成功柜集合外（无权限/失败/超20柜截断）显「未统计」不假 0 */
const soldQty7dByKey = ref<Record<string, number>>({});
const velocityLoadedDeviceIds = ref<Set<string>>(new Set());

function persistFilterMemory() {
  writeFilterMemory(PRICING_FILTER_KEY, {
    deviceId: selectedDeviceId.value,
    keyword: keyword.value.trim()
  });
}

function clearKeyword() {
  keyword.value = '';
  persistFilterMemory();
}
const gated = ref(false);
const savingKey = ref('');
const historyVisible = ref(false);
const historyLoading = ref(false);
const history = ref<MerchantSkuPriceChange[]>([]);
/** 防止 refreshMe → me 变更 → 再次 load 的抖动循环 */
let loadSeq = 0;
let loadingInFlight = false;
let pendingReload: 'soft' | 'hard' | null = null;

const canView = computed(() => hasPerm(me.value, 'merchant:pricing:view'));
const canEdit = computed(() => canEditPricingWithPerm(me.value));

const deviceOptions = computed(() => [
  { deviceId: '', label: '全部柜机' },
  ...devices.value.map((d) => ({ deviceId: d.deviceId, label: d.deviceName || d.deviceId }))
]);

const selectedLabel = computed(() => {
  const hit = deviceOptions.value.find((d) => d.deviceId === selectedDeviceId.value);
  return hit?.label || '全部柜机';
});

function draftKey(p: { skuId: string; deviceId: string }) {
  return `${p.deviceId}::${p.skuId}`;
}

/** 搜索过滤：商品名/编码/柜机名/柜机号任一命中（大小写不敏感） */
const filteredRows = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  if (!kw) return rows.value;
  return rows.value.filter((p) =>
    [p.skuName, p.skuId, p.deviceName, p.deviceId].some((v) =>
      String(v || '')
        .toLowerCase()
        .includes(kw)
    )
  );
});

const selectedRows = computed(() => rows.value.filter((p) => selectedKeys.value[draftKey(p)]));
const allFilteredSelected = computed(
  () =>
    filteredRows.value.length > 0 &&
    filteredRows.value.every((p) => selectedKeys.value[draftKey(p)])
);

function isSelected(p: MerchantSkuPricing) {
  return !!selectedKeys.value[draftKey(p)];
}

function toggleSelect(p: MerchantSkuPricing) {
  const key = draftKey(p);
  selectedKeys.value = { ...selectedKeys.value, [key]: !selectedKeys.value[key] };
}

function toggleSelectAllFiltered() {
  const next = { ...selectedKeys.value };
  const target = !allFilteredSelected.value;
  for (const p of filteredRows.value) next[draftKey(p)] = target;
  selectedKeys.value = next;
}

function money(cents?: number | null) {
  return fmtMoney(cents);
}

/** 行内洞察：成本(每支) · 现价毛利率(单件毛利) · 近7天销量。成本未录/销量未取到如实标注。 */
function insightText(p: MerchantSkuPricing) {
  const sold = soldQty7dByKey.value[draftKey(p)];
  const soldText = velocityLoadedDeviceIds.value.has(p.deviceId)
    ? `近7天卖 ${sold ?? 0} 件`
    : '近7天销量 未统计';
  if (p.unitCostCents == null) return `成本未录 · ${soldText}`;
  const margin = unitMarginCents(p.effectivePriceCents, p.unitCostCents);
  return `成本 ${money(p.unitCostCents)} · 毛利率 ${marginRateText(p.effectivePriceCents, p.unitCostCents)}（单件 ${money(margin)}） · ${soldText}`;
}

function marginClass(priceCents: number | null, p: MerchantSkuPricing) {
  const level = marginLevel(priceCents, p.unitCostCents);
  return level === 'loss' ? 'margin-loss' : level === 'low' ? 'margin-low' : '';
}

/** 草稿预览价（分）：输入中取草稿，清空=恢复基准价，无草稿变化返回 null 不显示预览。 */
function previewPriceCents(p: MerchantSkuPricing): number | null {
  const raw = (draft.value[draftKey(p)] || '').trim();
  if (raw === draftValueFor(p)) return null;
  if (raw === '') return p.basePriceCents;
  return yuanToCents(raw);
}

function previewText(p: MerchantSkuPricing) {
  const price = previewPriceCents(p);
  if (price == null) return '';
  if (p.unitCostCents == null) return '成本未录，无法预览毛利';
  const level = marginLevel(price, p.unitCostCents);
  const warn = level === 'loss' ? ' · 亏本！' : level === 'low' ? ' · 低毛利' : '';
  return `改后毛利率 ${marginRateText(price, p.unitCostCents)}${warn}`;
}

/** 批量统一价预览：已选行中亏本/低毛利条数（成本未录不计入，单独提示）。 */
const batchMarginWarning = computed(() => {
  const raw = batchPriceYuan.value.trim();
  if (!raw || !selectedRows.value.length) return '';
  const price = yuanToCents(raw);
  if (price == null) return '';
  let loss = 0;
  let low = 0;
  let unknown = 0;
  for (const p of selectedRows.value) {
    const level = marginLevel(price, p.unitCostCents);
    if (level === 'loss') loss++;
    else if (level === 'low') low++;
    else if (level === 'unknown') unknown++;
  }
  const parts: string[] = [];
  if (loss) parts.push(`${loss} 条亏本`);
  if (low) parts.push(`${low} 条${marginLevelLabel('low')}`);
  if (unknown) parts.push(`${unknown} 条成本未录无法判断`);
  return parts.length ? `统一价预览：${parts.join(' · ')}（只警示，不拦截保存）` : '';
});

function pricePlaceholder(p: MerchantSkuPricing) {
  const cents = p.effectivePriceCents ?? p.basePriceCents;
  if (cents == null || !Number.isFinite(Number(cents))) return '0.00';
  return centsToYuanDigits(cents);
}

// 2026-10-23 审计 L2：收敛到共享 formatDateTimeShort（防格式漂移，与全 app 一致）
const formatTime = (iso?: string) => formatDateTimeShort(iso, '');

function historyProductName(h: MerchantSkuPriceChange) {
  const hit = rows.value.find((r) => r.skuId === h.skuId);
  return formatSkuNameWithSpec(hit?.skuName, '', h.skuId);
}

function historyCabinet(h: MerchantSkuPriceChange) {
  if (!h.deviceId) return '';
  const hit =
    rows.value.find((r) => r.deviceId === h.deviceId) ||
    devices.value.find((d) => d.deviceId === h.deviceId);
  return hit?.deviceName || h.deviceId;
}

async function openHistory() {
  if (historyVisible.value) return;
  historyVisible.value = true;
  historyLoading.value = true;
  try {
    history.value = (await merchantApi.pricingHistory(selectedDeviceId.value || undefined)) || [];
  } catch (e) {
    history.value = [];
    showLongError(e, '加载历史失败');
  } finally {
    historyLoading.value = false;
  }
}

function draftValueFor(p: MerchantSkuPricing) {
  return p.overridePriceCents == null ? '' : centsToYuanDigits(p.overridePriceCents);
}

onShow(() => {
  // R-16：离开页面前未失焦的草稿先落库，再重新拉服务端数据，避免静默丢失。
  void (async () => {
    await flushPendingDrafts();
    await load(true);
  })();
});
onHide(() => {
  void flushPendingDrafts();
});
onUnload(() => {
  void flushPendingDrafts();
});

function denyPricingAccess() {
  loading.value = false;
  if (!gated.value) {
    gated.value = true;
    showError('无定价查看权限');
    uni.switchTab({ url: '/pages/home/home' });
  }
}

function queuePricingReload(soft: boolean) {
  pendingReload = soft ? pendingReload || 'soft' : 'hard';
}

async function runPricingLoad(seq: number) {
  if (!(await ensurePricingAccess(seq))) return;
  const list = await fetchPricingRows(seq);
  if (!list || seq !== loadSeq) return;
  applyPricingRows(list);
  void loadVelocity7d(list, seq);
}

/**
 * 近7天销量：velocity 是按柜接口，全部柜机时逐柜拉（上限 20 柜防扇出失控，超出柜行显示销量—）。
 * 无 merchant:analytics:view 时不发请求（避免 403 噪音，与柜详情同纪律）；失败软兜底不阻塞定价。
 */
async function loadVelocity7d(list: MerchantSkuPricing[], seq: number) {
  velocityLoadedDeviceIds.value = new Set();
  soldQty7dByKey.value = {};
  if (!hasPerm(me.value, 'merchant:analytics:view')) return;
  const deviceIds = [...new Set(list.map((p) => p.deviceId).filter(Boolean))].slice(0, 20);
  if (!deviceIds.length) return;
  // U-F4：逐柜区分成败——失败柜不进成功集（显未统计），不再 softFallback 空数组装 0 销量
  const results = await Promise.all(
    deviceIds.map(async (deviceId) => {
      try {
        const rows = await merchantApi.skuVelocity(deviceId);
        return { deviceId, rows: rows as MerchantSkuVelocity[] | null };
      } catch {
        return { deviceId, rows: null };
      }
    })
  );
  if (seq !== loadSeq) return;
  const next: Record<string, number> = {};
  const loaded = new Set<string>();
  for (const { deviceId, rows } of results) {
    if (!rows) continue;
    loaded.add(deviceId);
    for (const v of rows) next[`${deviceId}::${v.skuId}`] = v.soldQty7d ?? 0;
  }
  soldQty7dByKey.value = next;
  velocityLoadedDeviceIds.value = loaded;
}

async function load(soft = false) {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  if (loadingInFlight) {
    queuePricingReload(soft);
    return;
  }
  loadingInFlight = true;
  const seq = ++loadSeq;
  if (!soft || !rows.value.length) loading.value = true;
  error.value = '';
  try {
    await runPricingLoad(seq);
  } catch (e) {
    if (seq === loadSeq) {
      error.value = e instanceof Error ? e.message : '加载失败';
    }
  } finally {
    finishPricingLoad(seq);
  }
}

async function ensurePricingAccess(seq: number): Promise<boolean> {
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return false;
    seedMerchantMeDisplayCache(me);
  }
  if (seq !== loadSeq) return false;
  // R3-B-R3-4/R4-B-新3：弱网不可知 ≠「无定价权限」
  if (!meFromServer.value) {
    loading.value = false;
    error.value = '网络异常，暂时无法确认权限，请重试';
    return false;
  }
  if (!canView.value) {
    denyPricingAccess();
    return false;
  }
  return true;
}

async function fetchPricingRows(seq: number) {
  if (!devices.value.length) {
    // 只保留有 deviceId 的柜机（生成类型里该字段可选）；缺 id 会污染「全部柜机」的空值项
    const deviceRows = await merchantApi.devices();
    // R11-M-N5：缓存回写须在 seq 判定之后——旧响应晚到会把柜机下拉源回写旧值
    if (seq !== loadSeq) return null;
    devices.value = deviceRows.flatMap((d) =>
      d.deviceId ? [{ deviceId: d.deviceId, deviceName: d.deviceName }] : []
    );
  }
  if (seq !== loadSeq) return null;
  return merchantApi.pricing(selectedDeviceId.value || undefined);
}

function applyPricingRows(list: MerchantSkuPricing[]) {
  rows.value = list;
  const next: Record<string, string> = {};
  const alive = new Set<string>();
  for (const p of list) {
    next[draftKey(p)] = draftValueFor(p);
    alive.add(draftKey(p));
  }
  draft.value = next;
  // 勾选只保留仍在列表里的行（切柜机后旧勾选不串到新列表）
  selectedKeys.value = Object.fromEntries(
    Object.entries(selectedKeys.value).filter(([key, on]) => on && alive.has(key))
  );
}

function finishPricingLoad(seq: number) {
  if (seq !== loadSeq) return;
  loading.value = false;
  loadingInFlight = false;
  const again = pendingReload;
  pendingReload = null;
  if (again) void load(again === 'soft');
}

function onDevicePick(e: { detail: { value: string } }) {
  const idx = Number(e.detail.value);
  selectedDeviceId.value = deviceOptions.value[idx]?.deviceId || '';
  persistFilterMemory();
  void load(false);
}

let draftFlushInFlight: Promise<void> | null = null;

/** R-16：把尚未失焦提交的草稿按行落库（隐藏/离开页面/切回时调用）。 */
async function flushPendingDrafts(): Promise<void> {
  if (draftFlushInFlight) return draftFlushInFlight;
  draftFlushInFlight = (async () => {
    for (const p of [...rows.value]) {
      const key = draftKey(p);
      const raw = (draft.value[key] || '').trim();
      if (raw === draftValueFor(p)) continue;
      await savePrice(p, true);
    }
  })().finally(() => {
    draftFlushInFlight = null;
  });
  return draftFlushInFlight;
}

async function savePrice(p: MerchantSkuPricing, silent = false) {
  if (!canEdit.value || !p.deviceId) return;
  const key = draftKey(p);
  if (savingKey.value === key) return;
  const raw = (draft.value[key] || '').trim();
  const prev = draftValueFor(p);
  // 值未变化先早退（修复 2026-10-14：否则残留非法草稿时每次失焦都重复弹错）。
  if (raw === prev) return;
  const priceCents = raw === '' ? null : yuanToCents(raw);
  if (raw !== '' && (priceCents == null || priceCents < 0)) {
    if (!silent) showError('价格无效');
    return;
  }
  // 后端 SkuPriceBounds 恒回解析后的界（运行时不会为 null；类型可空仅为兼容旧 DTO）。
  if (p.minPriceCents != null && priceCents != null && priceCents < p.minPriceCents) {
    if (!silent) showError(`不低于 ${fmtMoney(p.minPriceCents)}`);
    return;
  }
  if (p.maxPriceCents != null && priceCents != null && priceCents > p.maxPriceCents) {
    if (!silent) showError(`不高于 ${fmtMoney(p.maxPriceCents)}`);
    return;
  }

  savingKey.value = key;
  try {
    const updated = await merchantApi.updatePricing(p.skuId, {
      deviceId: p.deviceId,
      priceCents,
      expectedVersion: p.priceVersion ?? 0
    });
    const idx = rows.value.findIndex((r) => draftKey(r) === key);
    if (idx >= 0) {
      rows.value[idx] = { ...rows.value[idx], ...updated };
      draft.value[key] = draftValueFor(rows.value[idx]);
    }
    if (!silent) showSuccess('已更新');
  } catch (e) {
    draft.value[key] = prev;
    const err = e as { status?: number; message?: string };
    const isConflict = err?.status === 409;
    // MA-580：409 冲突是固定短文案（toast 即可）；其余走服务端消息，长度不可控 ⇒ showLongError
    if (isConflict) showError('他人已修改，请刷新');
    else showLongError(e, '保存失败');
    if (isConflict) {
      void load(false);
    }
  } finally {
    // 只清自己的槽（审计 M7）：快速连改两行时，A 的 finally 不能把正在保存中的 B 行门闩一并清掉
    if (savingKey.value === key) savingKey.value = '';
  }
}
/**
 * 第四轮 B2 批量同价保存：显式点「批量保存」才提交（与逐行失焦保存并存）。
 * 统一价为空 = 批量取消覆盖恢复基准价。服务端逐条落库逐条回结果：
 * 成功行回填新价/版本并取消勾选，失败行保留勾选并汇总首个失败原因。
 */
async function saveBatch() {
  if (!canEdit.value || batchSaving.value || !selectedRows.value.length) return;
  const raw = batchPriceYuan.value.trim();
  const priceCents = raw === '' ? null : yuanToCents(raw);
  if (raw !== '' && (priceCents == null || priceCents < 0)) {
    showError('统一价无效');
    return;
  }
  const targets = [...selectedRows.value];
  batchSaving.value = true;
  try {
    const result = await merchantApi.batchUpdatePricing(
      targets.map((p) => ({
        deviceId: p.deviceId,
        skuId: p.skuId,
        priceCents,
        expectedVersion: p.priceVersion ?? 0
      }))
    );
    const nextSelected = { ...selectedKeys.value };
    let firstFailure = '';
    for (const item of result.results || []) {
      const key = `${item.deviceId}::${item.skuId}`;
      if (item.success && item.pricing) {
        const idx = rows.value.findIndex((r) => draftKey(r) === key);
        if (idx >= 0) {
          rows.value[idx] = { ...rows.value[idx], ...item.pricing };
          draft.value[key] = draftValueFor(rows.value[idx]);
        }
        nextSelected[key] = false;
      } else if (!firstFailure) {
        firstFailure = item.message || '部分保存失败';
      }
    }
    selectedKeys.value = nextSelected;
    if (result.failureCount > 0) {
      showLongError(
        `成功 ${result.successCount} 条，失败 ${result.failureCount} 条：${firstFailure}（失败行已保留勾选）`,
        '批量调价部分失败'
      );
    } else {
      batchPriceYuan.value = '';
      showSuccess(`已批量更新 ${result.successCount} 条`);
    }
  } catch (e) {
    showLongError(e, '批量保存失败');
  } finally {
    batchSaving.value = false;
  }
}
</script>

<style scoped>
.toolbar {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
}

.toolbar-main {
  flex: 1;
  min-width: 0;
}
.search-row {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
  margin-top: var(--gap-sm);
}
.search-input {
  flex: 1;
  min-width: 0;
  height: 72rpx;
  padding: 0 20rpx;
  border-radius: var(--radius-pill);
  background: var(--page-bg);
  border: 1rpx solid var(--color-border);
  box-sizing: border-box;
  font-size: var(--font-size-md);
}
.search-clear {
  color: var(--brand);
  font-size: var(--font-size-sm);
  min-width: 88rpx;
  min-height: 88rpx;
  display: inline-flex;
  align-items: center;
  justify-content: center;
}
.batch-bar {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
  margin-top: var(--gap-sm);
  flex-wrap: wrap;
}
.batch-toggle {
  min-width: 88rpx;

  color: var(--brand);
  font-size: var(--font-size-sm);
  font-weight: 600;
  min-height: 88rpx;
  display: inline-flex;
  align-items: center;
}
.batch-count {
  color: var(--text-muted);
  font-size: var(--font-size-sm);
}
.batch-price {
  display: flex;
  align-items: center;
  gap: 4rpx;
  height: 72rpx;
  padding: 0 var(--gap-sm);
  border-radius: var(--radius-pill);
  background: var(--page-bg);
  border: 1rpx solid var(--color-border);
  box-sizing: border-box;
}
.batch-input {
  width: 140rpx;
  height: 72rpx;
  line-height: 72rpx;
  text-align: right;
  font-size: var(--font-size-md);
  font-weight: 600;
}
.check {
  flex-shrink: 0;
  width: 44rpx;
  height: 44rpx;
  border-radius: 50%;
  border: 2rpx solid var(--color-border);
  color: var(--white);
  font-size: 28rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  position: relative;
}
.check::after {
  content: '';
  position: absolute;
  inset: -22rpx;
}
.check.on {
  background: var(--brand);
  border-color: var(--brand);
}

/* 2026-12-17：.history-btn / ::after 已随「调价历史」收敛到 app-button 删除（模板无引用）。 */

.dialog-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: 18rpx;
}
.dialog-title {
  font-size: var(--font-size-xl);
  font-weight: 700;
  color: var(--brand-deep);
}
.dialog-close {
  padding: 4rpx 10rpx;
  color: var(--text-muted);
  font-size: var(--font-size-h2);
  /* 2026-12-14 热区可证（弹窗关闭键） */
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.history-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--gap-sm);
  padding: var(--gap-sm) 0;
  border-bottom: 1rpx solid var(--color-border-subtle);
}
.history-row:last-child {
  border-bottom: none;
}
.history-main {
  flex: 1;
  min-width: 0;
}
.history-time {
  flex-shrink: 0;
  text-align: right;
}
.history-sku {
  display: block;
  font-size: var(--font-size-body);
  font-weight: 650;
  color: var(--text-primary);
}
.history-detail {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}
.center {
  text-align: center;
  padding: 30rpx 0;
}

.picker {
  padding: 8px 0;
  font-weight: 600;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-height: 48px;
}
.warn {
  color: var(--warning);
  display: block;
  margin-top: var(--gap-xs);
}
.tip {
  color: var(--brand);
  display: block;
  margin-top: var(--gap-xs);
}
.row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--gap-md);
}
.sku-thumb {
  width: 88rpx;
  height: 88rpx;
  border-radius: 12rpx;
  flex-shrink: 0;
  background: var(--page-bg);
}
.sku-thumb--fallback {
  display: flex;
  align-items: center;
  justify-content: center;
}
.sku-thumb-text {
  font-size: 34rpx;
  font-weight: 600;
  color: var(--text-muted);
}
.row-main {
  flex: 1;
  min-width: 0;
}
.name {
  font-weight: 600;
  display: block;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.meta {
  color: var(--text-muted);
  font-size: var(--font-size-sm);
  display: block;
  margin-top: 4rpx;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.meta.range {
  color: var(--text-subtle);
}
.effective {
  font-size: var(--font-size-xl);
  font-weight: 700;
  color: var(--brand);
  display: block;
  line-height: 1.2;
}
.price-col {
  flex: 0 0 200rpx;
  width: 200rpx;
  text-align: right;
}
.price-edit {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 4rpx;
  margin-top: 10rpx;
  height: 64rpx;
  padding: 0 var(--gap-sm);
  border-radius: var(--radius-pill);
  background: var(--page-bg);
  border: 1rpx solid var(--color-border);
  box-sizing: border-box;
}
.yen {
  font-size: var(--font-size-md);
  font-weight: 700;
  color: var(--text-muted);
  line-height: 1;
}
.input {
  flex: 1;
  min-width: 0;
  height: 64rpx;
  min-height: 64rpx;
  line-height: 64rpx;
  padding: 0;
  margin: 0;
  border: none;
  background: transparent;
  text-align: right;
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
}
.price-hint {
  display: block;
  margin-top: var(--gap-xs);
  font-size: 20rpx;
  color: var(--text-subtle);
  line-height: 1.3;
}
/* 第六轮路B定价洞察 */
.meta.insight {
  white-space: normal;
  line-height: 1.4;
}
.price-preview {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-caption);
  color: var(--brand);
  line-height: 1.3;
}
.margin-loss {
  color: var(--color-danger) !important;
  font-weight: 700;
}
.margin-low {
  color: var(--color-warning) !important;
  font-weight: 600;
}
.meta.batch-warn {
  white-space: normal;
  color: var(--color-danger);
  font-weight: 600;
  margin-top: var(--gap-sm);
}
.banner-err {
  margin: 0 0 12rpx;
  padding: var(--gap-sm) 20rpx;
  border-radius: var(--radius-control);
  background: #f9eded;
  color: var(--color-danger);
  font-size: var(--font-size-caption);
  display: flex;
  justify-content: space-between;
  gap: 12rpx;
}
.banner-retry {
  color: var(--brand);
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
.err {
  color: var(--color-danger);
}
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
/* 调价历史弹层（AppSheet bodyScroll=false）：列表滚动区，flex 列内占满剩余高度可滚动 */
.sheet-scroll {
  flex: 1 1 auto;
  min-height: 0;
}

/* R9-化妆3 配套：重试钮给显式热区（88rpx），避免进触控棘轮「量不出」桶 */
.retry-hit {
  color: var(--color-warning);
  display: inline-block;
  min-width: 88rpx;
  min-height: 88rpx;
  line-height: 88rpx;
}
</style>
