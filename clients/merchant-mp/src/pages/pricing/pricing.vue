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
          <!-- V677：上下架状态筛选（已下架商品仍可见，带徽标与上架按钮；筛选记忆随柜机/搜索一起保留） -->
          <view class="shelf-filter" role="tablist" aria-label="按上下架状态筛选">
            <text
              v-for="opt in shelfFilterOptions"
              :key="opt.value"
              role="button"
              class="shelf-chip"
              :class="{ on: shelfFilter === opt.value, off: opt.value === 'off' }"
              :aria-label="`筛选：${opt.label}`"
              @click="setShelfFilter(opt.value)"
              >{{ opt.label }}</text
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
                :disabled="batchSaving || !!shelfBusyKey"
              />
            </view>
            <app-button
              size="sm"
              shape="pill"
              :block="false"
              :loading="batchSaving"
              :disabled="!selectedRows.length || !!shelfBusyKey"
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
              <!-- V677：已下架行徽标 + 上架按钮；在售行给下架按钮（无权限不显示；后端为准） -->
              <view v-if="p.offShelf || canOffShelf" class="shelf-line">
                <text v-if="p.offShelf" class="shelf-badge">{{ shelfBadgeText(p) }}</text>
                <app-button
                  v-if="p.offShelf && canOnShelf"
                  variant="ghost"
                  size="sm"
                  shape="pill"
                  :block="false"
                  :loading="shelfBusyKey === draftKey(p)"
                  :disabled="(!!shelfBusyKey && shelfBusyKey !== draftKey(p)) || batchSaving"
                  label="上架"
                  @click="askOnShelf(p)"
                />
                <app-button
                  v-else-if="!p.offShelf && canOffShelf"
                  variant="ghost"
                  size="sm"
                  shape="pill"
                  :block="false"
                  :loading="shelfBusyKey === draftKey(p)"
                  :disabled="(!!shelfBusyKey && shelfBusyKey !== draftKey(p)) || batchSaving"
                  label="下架"
                  @click="askOffShelf(p)"
                />
                <app-button
                  v-if="p.offShelf && p.offShelfScope !== 'STORE' && canOffShelf"
                  variant="ghost"
                  size="sm"
                  shape="pill"
                  :block="false"
                  :loading="shelfBusyKey === draftKey(p)"
                  :disabled="(!!shelfBusyKey && shelfBusyKey !== draftKey(p)) || batchSaving"
                  label="全店下架"
                  @click="askStoreOffShelf(p)"
                />
              </view>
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
                  :disabled="savingKeys.has(draftKey(p))"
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
              <text
                v-if="canEdit"
                class="price-hint"
                :class="{ 'margin-loss': isDraftConflict(p) }"
                >{{
                  savingKeys.has(draftKey(p))
                    ? '保存中…'
                    : isDraftConflict(p)
                      ? '他人已改价，草稿未提交'
                      : p.overridePriceCents != null
                        ? '已覆盖 · 清空恢复基准'
                        : '输入新价后离开保存'
                }}</text
              >
              <text
                v-if="canEdit && isDraftConflict(p)"
                role="button"
                class="conflict-discard"
                :aria-label="`放弃 ${p.skuName} 的价格草稿`"
                @click="discardDraft(p)"
                >放弃草稿</text
              >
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
          @close="closeHistory"
        >
          <view class="dialog-head">
            <text class="dialog-title">调价历史</text>
            <text class="dialog-close" role="button" aria-label="关闭" @click="closeHistory"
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
      <!-- 批量清空恢复基准 / 低于成本的强确认（明示条数与后果） -->
      <AppConfirmDialog
        :visible="confirmDialog.visible"
        :title="confirmDialog.title"
        :content="confirmDialog.content"
        :confirm-text="confirmDialog.confirmText"
        :cancel-text="confirmDialog.cancelText"
        :tone="confirmDialog.tone"
        @confirm="resolveConfirm(true)"
        @cancel="resolveConfirm(false)"
      />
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
import {
  PRICING_FILTER_KEY,
  computeBatchPricingOutcome,
  formatBatchFailureText,
  offShelfConfirmContent,
  onShelfConfirmContent,
  shelfResultToast,
  storeOffShelfOptionLabel,
  storeOnShelfOptionLabel,
  type ShelfScope
} from '@/utils/pricing-shelf';
import AppConfirmDialog from '@/components/AppConfirmDialog.vue';
import { useAppConfirmDialog } from '@/composables/useAppConfirmDialog';
import {
  assessBatchPricing,
  draftVersionConflict,
  resolveDraftBaseline
} from '@/utils/merchant-p1-guards';
import type { MerchantSkuPriceChange, MerchantSkuPricing } from '@aicabinet/shared-types';

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const loading = ref(true);
const error = ref('');
const rows = ref<MerchantSkuPricing[]>([]);
const draft = ref<Record<string, string>>({});
const devices = ref<{ deviceId: string; deviceName?: string; merchantId?: string }[]>([]);
/** 第四轮 B2/B15：筛选记忆（柜机 + 搜索词 + 上下架状态），退出再进不重置；登出由 clearSession 清除 */
const rememberedFilter = readFilterMemory<{ deviceId: string; keyword: string; shelf: string }>(
  PRICING_FILTER_KEY
);
const selectedDeviceId = ref(rememberedFilter.deviceId || '');
const keyword = ref(rememberedFilter.keyword || '');
/** V677：上下架状态筛选（all/on/off）；随筛选记忆持久化，下架/上架成功刷新后保留 */
const shelfFilter = ref<'all' | 'on' | 'off'>(
  rememberedFilter.shelf === 'on' || rememberedFilter.shelf === 'off'
    ? rememberedFilter.shelf
    : 'all'
);
const selectedKeys = ref<Record<string, boolean>>({});
const batchPriceYuan = ref('');
const batchSaving = ref(false);
/** 第六轮路B：近7天销量（velocity 按柜拉取，key=deviceId::skuId）；U-F4 成功柜集合外（无权限/失败/超20柜截断）显「未统计」不假 0 */
const soldQty7dByKey = ref<Record<string, number>>({});
const velocityLoadedDeviceIds = ref<Set<string>>(new Set());

function persistFilterMemory() {
  writeFilterMemory(PRICING_FILTER_KEY, {
    deviceId: selectedDeviceId.value,
    keyword: keyword.value.trim(),
    shelf: shelfFilter.value
  });
}

/** 商品名/编码/柜机名/柜机号关键词命中（chip 计数与 filteredRows 共用同一搜索口径） */
function matchesKeyword(p: MerchantSkuPricing, kw: string): boolean {
  if (!kw) return true;
  return [p.skuName, p.skuId, p.barcode, p.deviceName, p.deviceId].some((v) =>
    String(v || '')
      .toLowerCase()
      .includes(kw)
  );
}

/**
 * V677：状态筛选 chip 计数口径 = 当前柜机 + 当前搜索词命中的行（只按上下架状态分列，
 * 不再拿未过滤 rows.value 导致搜索后 chip 数字与下方列表条数不一致）。
 */
const shelfFilterOptions = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  const base = rows.value.filter((p) => matchesKeyword(p, kw));
  return [
    { value: 'all' as const, label: `全部 ${base.length}` },
    { value: 'on' as const, label: `在售 ${base.filter((p) => !p.offShelf).length}` },
    { value: 'off' as const, label: `已下架 ${base.filter((p) => !!p.offShelf).length}` }
  ];
});

function setShelfFilter(next: 'all' | 'on' | 'off') {
  if (shelfFilter.value === next) return;
  shelfFilter.value = next;
  persistFilterMemory();
}

function clearKeyword() {
  keyword.value = '';
  persistFilterMemory();
}
const gated = ref(false);
/** 按行保存门闩集合：单槽 savingKey 会被并发另一行覆盖/清掉，串行失效 */
const savingKeys = ref<Set<string>>(new Set());
/** 草稿基线版本（key=deviceId::skuId）：刷新保留草稿时沿用产生时版本，防借新版本绕乐观锁 */
const draftBaseVersion = ref<Record<string, number>>({});
const { confirmDialog, askConfirm, resolveConfirm } = useAppConfirmDialog();
const historyVisible = ref(false);
const historyLoading = ref(false);
const history = ref<MerchantSkuPriceChange[]>([]);
/** 防止 refreshMe → me 变更 → 再次 load 的抖动循环 */
let loadSeq = 0;
let loadingInFlight = false;
let pendingReload: 'soft' | 'hard' | null = null;

const canView = computed(() => hasPerm(me.value, 'merchant:pricing:view'));
const canEdit = computed(() => canEditPricingWithPerm(me.value));
/** V677：下架/上架各自独立权限码（仅商户管理员/店主类角色默认持有）；无权限不显示入口，后端仍为准 */
const canOffShelf = computed(() => hasPerm(me.value, 'merchant:pricing:off-shelf'));
const canOnShelf = computed(() => hasPerm(me.value, 'merchant:pricing:on-shelf'));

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

/** 搜索 + 上下架状态过滤：商品名/编码/柜机名/柜机号任一命中（大小写不敏感） */
const filteredRows = computed(() => {
  const kw = keyword.value.trim().toLowerCase();
  return rows.value.filter(
    (p) =>
      (shelfFilter.value === 'all'
        ? true
        : shelfFilter.value === 'off'
          ? !!p.offShelf
          : !p.offShelf) && matchesKeyword(p, kw)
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
  // 批量确认/保存期间 targets 已快照，改勾选会让「已选 N 条」与实际提交不一致
  if (batchSaving.value) return;
  const key = draftKey(p);
  selectedKeys.value = { ...selectedKeys.value, [key]: !selectedKeys.value[key] };
}

function toggleSelectAllFiltered() {
  if (batchSaving.value) return;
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
  return parts.length ? `统一价预览：${parts.join(' · ')}（低于成本保存前会再次确认）` : '';
});

function pricePlaceholder(p: MerchantSkuPricing) {
  const cents = p.effectivePriceCents ?? p.basePriceCents;
  if (cents == null || !Number.isFinite(Number(cents))) return '0.00';
  return centsToYuanDigits(cents);
}

// 2026-10-23 审计 L2：收敛到共享 formatDateTimeShort（防格式漂移，与全 app 一致）
const formatTime = (iso?: string) => formatDateTimeShort(iso, '');

function historyProductName(h: MerchantSkuPriceChange) {
  // 同 SKU 多柜时优先本柜行，避免借别柜商品名
  const hit =
    rows.value.find((r) => r.skuId === h.skuId && (!h.deviceId || r.deviceId === h.deviceId)) ||
    rows.value.find((r) => r.skuId === h.skuId);
  return formatSkuNameWithSpec(hit?.skuName, '', h.skuId);
}

function historyCabinet(h: MerchantSkuPriceChange) {
  if (!h.deviceId) return '';
  const hit =
    rows.value.find((r) => r.deviceId === h.deviceId) ||
    devices.value.find((d) => d.deviceId === h.deviceId);
  return hit?.deviceName || h.deviceId;
}

let historySeq = 0;

function closeHistory() {
  historySeq += 1;
  historyVisible.value = false;
  historyLoading.value = false;
}

async function openHistory() {
  if (historyVisible.value) return;
  const seq = ++historySeq;
  const deviceIdSnapshot = selectedDeviceId.value || '';
  historyVisible.value = true;
  historyLoading.value = true;
  try {
    const rows = (await merchantApi.pricingHistory(deviceIdSnapshot || undefined)) || [];
    // 代际+快照校验：关闭重开/切柜后迟到的旧柜历史不得顶掉当前抽屉，
    // 且只保留与快照柜机一致的行（无 deviceId 的行无法归属，保留展示）。
    if (seq !== historySeq || selectedDeviceId.value !== deviceIdSnapshot) return;
    history.value = deviceIdSnapshot
      ? rows.filter((h) => !h.deviceId || h.deviceId === deviceIdSnapshot)
      : rows;
  } catch (e) {
    if (seq !== historySeq) return;
    history.value = [];
    showLongError(e, '加载历史失败');
  } finally {
    if (seq === historySeq) historyLoading.value = false;
  }
}

function draftValueFor(p: MerchantSkuPricing) {
  return p.overridePriceCents == null ? '' : centsToYuanDigits(p.overridePriceCents);
}

/** 草稿与服务端不一致且基线版本已落后于当前行版本 = 他人已改价，禁止提交旧草稿 */
function isDraftConflict(p: MerchantSkuPricing) {
  const key = draftKey(p);
  const raw = (draft.value[key] || '').trim();
  if (raw === draftValueFor(p)) return false;
  return draftVersionConflict(draftBaseVersion.value[key], p.priceVersion);
}

/** 冲突草稿的出口：放弃草稿回到服务端现价并重置基线（否则冲突行永远无法再改价） */
function discardDraft(p: MerchantSkuPricing) {
  const key = draftKey(p);
  draft.value = { ...draft.value, [key]: draftValueFor(p) };
  draftBaseVersion.value = { ...draftBaseVersion.value, [key]: p.priceVersion ?? 0 };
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
  // 柜机每次刷新重拉对账（原只拉一次，解绑/新绑后下拉与记忆筛选是旧口径）；
  // 重拉失败保留旧下拉继续拉定价，不拖死整页。
  try {
    // 只保留有 deviceId 的柜机（生成类型里该字段可选）；缺 id 会污染「全部柜机」的空值项
    const deviceRows = await merchantApi.devices();
    // R11-M-N5：缓存回写须在 seq 判定之后——旧响应晚到会把柜机下拉源回写旧值
    if (seq !== loadSeq) return null;
    devices.value = deviceRows.flatMap((d) =>
      d.deviceId
        ? [{ deviceId: d.deviceId, deviceName: d.deviceName, merchantId: d.merchantId }]
        : []
    );
    // 记忆柜机已不在可见列表（解绑/换号）：标签回落「全部柜机」但请求仍按旧柜过滤会藏空
    if (
      selectedDeviceId.value &&
      !devices.value.some((d) => d.deviceId === selectedDeviceId.value)
    ) {
      selectedDeviceId.value = '';
      persistFilterMemory();
      showError('原筛选柜机已不在当前柜机列表，已清除柜机筛选');
    }
  } catch {
    if (!devices.value.length) throw new Error('柜机列表加载失败，请重试');
  }
  if (seq !== loadSeq) return null;
  return merchantApi.pricing(selectedDeviceId.value || undefined);
}

function applyPricingRows(list: MerchantSkuPricing[]) {
  // 未保存草稿（与旧行服务端值不同，含非法草稿）跨刷新保留：
  // 原实现整表重置 draft，切柜/回前台刷新静默冲掉草稿。
  const prevByKey = new Map(rows.value.map((p) => [draftKey(p), p]));
  rows.value = list;
  const next: Record<string, string> = {};
  const nextBase: Record<string, number> = {};
  const alive = new Set<string>();
  let conflictCount = 0;
  for (const p of list) {
    const key = draftKey(p);
    const prev = prevByKey.get(key);
    const prevDraft = draft.value[key];
    // 草稿已与新服务端值一致时不再算保留（他人改成同价/自己已落库），基线重置到新版本
    const preserved =
      !!prev &&
      prevDraft != null &&
      prevDraft.trim() !== draftValueFor(prev) &&
      prevDraft.trim() !== draftValueFor(p);
    next[key] = preserved ? (prevDraft as string) : draftValueFor(p);
    nextBase[key] = resolveDraftBaseline({
      preserved,
      previousBaseVersion: draftBaseVersion.value[key],
      previousVersion: prev?.priceVersion,
      currentVersion: p.priceVersion
    });
    if (preserved && draftVersionConflict(nextBase[key], p.priceVersion)) conflictCount += 1;
    alive.add(key);
  }
  draft.value = next;
  draftBaseVersion.value = nextBase;
  if (conflictCount > 0) {
    showError(`有 ${conflictCount} 条价格草稿与他人最新改价冲突，草稿未提交，请放弃草稿后重新填写`);
  }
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

async function onDevicePick(e: { detail: { value: string } }) {
  const idx = Number(e.detail.value);
  const nextDeviceId = deviceOptions.value[idx]?.deviceId || '';
  if (nextDeviceId === selectedDeviceId.value) return;
  if (batchSaving.value) {
    showError('批量调价进行中，请等完成后再切换柜机');
    return;
  }
  // 切柜前先落草稿； 有草稿保存失败/非法时阻止切换并明示（原直接切柜静默冲草稿）
  const flushed = await flushPendingDrafts();
  if (!flushed) {
    showError('有价格草稿未保存，已阻止切换柜机，请修正或保存后再切换');
    return;
  }
  selectedDeviceId.value = nextDeviceId;
  persistFilterMemory();
  void load(false);
}

let draftFlushInFlight: Promise<boolean> | null = null;

/**
 * R-16：把尚未失焦提交的草稿按行落库（隐藏/离开页面/切回/切柜前调用）。
 * 返回是否全部落库；非法/失败草稿保留并明示（原 silent 吞掉，用户以为已保存）。
 */
async function flushPendingDrafts(): Promise<boolean> {
  // 批量保存/确认在途时不逐行 flush（行门闩被批量占用会误报失败）；草稿保留，回页再 flush
  if (batchSaving.value) return true;
  if (draftFlushInFlight) return draftFlushInFlight;
  draftFlushInFlight = (async () => {
    let failed = 0;
    for (const p of [...rows.value]) {
      const key = draftKey(p);
      // 失焦保存可能已在途：savePrice 返回同一在途结果并等待其落定，不把「正在保存」误报失败。
      // 等待期间用户又改了草稿时复查并续存新值，直到草稿与服务端一致或保存失败。
      for (let attempt = 0; ; attempt += 1) {
        const current = rows.value.find((r) => draftKey(r) === key) || p;
        const raw = (draft.value[key] || '').trim();
        if (raw === draftValueFor(current)) break;
        // 上限防行已被刷新移除/回填口径异常时成功却恒不一致的死循环；超限按未保存明示。
        if (attempt >= 3 || !(await savePrice(current, true))) {
          failed += 1;
          break;
        }
      }
    }
    if (failed > 0) {
      showError(`有 ${failed} 条价格草稿未保存（价格无效或保存失败），草稿已保留，请修正后再试`);
    }
    return failed === 0;
  })().finally(() => {
    draftFlushInFlight = null;
  });
  return draftFlushInFlight;
}

const savingPriceTasks = new Map<string, Promise<boolean>>();

function savePrice(p: MerchantSkuPricing, silent = false): Promise<boolean> {
  const key = draftKey(p);
  const inFlight = savingPriceTasks.get(key);
  // 同行已有保存（多为失焦触发）在途：共享其结果等待落定，而非返回 false 被 flush 误计失败。
  if (inFlight) return inFlight;
  const task = savePriceOnce(p, silent).finally(() => {
    if (savingPriceTasks.get(key) === task) savingPriceTasks.delete(key);
  });
  savingPriceTasks.set(key, task);
  return task;
}

async function savePriceOnce(p: MerchantSkuPricing, silent = false): Promise<boolean> {
  if (!canEdit.value || !p.deviceId) return false;
  const key = draftKey(p);
  if (savingKeys.value.has(key) || batchSaving.value) return false;
  const raw = (draft.value[key] || '').trim();
  const prev = draftValueFor(p);
  // 值未变化先早退（修复 2026-10-14：否则残留非法草稿时每次失焦都重复弹错）。
  if (raw === prev) return true;
  // 基线版本落后 = 草稿产生后他人已改价：禁止借新 priceVersion 提交旧草稿绕乐观锁
  if (isDraftConflict(p)) {
    if (!silent) showError('他人已修改该价格，草稿未提交，请放弃草稿后重新填写');
    return false;
  }
  const priceCents = raw === '' ? null : yuanToCents(raw);
  if (raw !== '' && (priceCents == null || priceCents < 0)) {
    if (!silent) showError('价格无效');
    return false;
  }
  // 0 元价前端拦截（原 <0 才拦，0 元可直达服务端）；恢复基准价请清空，不要填 0
  if (priceCents === 0) {
    if (!silent) showError('价格不能为 0 元；如需恢复基准价请清空价格框');
    return false;
  }
  // 后端 SkuPriceBounds 恒回解析后的界（运行时不会为 null；类型可空仅为兼容旧 DTO）。
  if (p.minPriceCents != null && priceCents != null && priceCents < p.minPriceCents) {
    if (!silent) showError(`不低于 ${fmtMoney(p.minPriceCents)}`);
    return false;
  }
  if (p.maxPriceCents != null && priceCents != null && priceCents > p.maxPriceCents) {
    if (!silent) showError(`不高于 ${fmtMoney(p.maxPriceCents)}`);
    return false;
  }

  savingKeys.value = new Set(savingKeys.value).add(key);
  try {
    const updated = await merchantApi.updatePricing(p.skuId, {
      deviceId: p.deviceId,
      priceCents,
      // 提交草稿基线版本而非行上最新版本（无基线记录时才回落当前版本）
      expectedVersion: draftBaseVersion.value[key] ?? p.priceVersion ?? 0
    });
    const idx = rows.value.findIndex((r) => draftKey(r) === key);
    if (idx >= 0) {
      rows.value[idx] = { ...rows.value[idx], ...updated };
      // 在途期间用户又改了草稿：保留新草稿待续存，不被本次回填冲掉；基线推进到新版本。
      if ((draft.value[key] || '').trim() === raw) {
        draft.value[key] = draftValueFor(rows.value[idx]);
      }
      draftBaseVersion.value = {
        ...draftBaseVersion.value,
        [key]: rows.value[idx].priceVersion ?? 0
      };
    }
    if (!silent) showSuccess('已更新');
    return true;
  } catch (e) {
    // 保存失败保留草稿（原回滚到 prev，用户输入静默丢失）；错误已明示，可修正后重试
    const err = e as { status?: number; message?: string };
    const isConflict = err?.status === 409;
    // MA-580：409 冲突是固定短文案（toast 即可）；其余走服务端消息，长度不可控 ⇒ showLongError
    if (isConflict) showError('他人已修改，请刷新');
    else showLongError(e, '保存失败');
    if (isConflict) {
      void load(false);
    }
    return false;
  } finally {
    // 只删自己行的门闩：并发保存多行互不覆盖、互不清槽
    const nextSaving = new Set(savingKeys.value);
    nextSaving.delete(key);
    savingKeys.value = nextSaving;
  }
}
// ---------------- V677 商品下架 / 上架 ----------------

/** 单行下架/上架在途门闩（按行 key）：防连点，同时只允许一行在途，避免并发下架/上架互相打架 */
const shelfBusyKey = ref('');

function shelfBadgeText(p: MerchantSkuPricing): string {
  return p.offShelfScope === 'STORE' ? '已下架 · 全店' : '已下架 · 本柜';
}

function cabinetLabel(p: MerchantSkuPricing): string {
  return p.deviceName || p.deviceId;
}

function releaseShelfBusy(p: MerchantSkuPricing) {
  if (shelfBusyKey.value === draftKey(p)) shelfBusyKey.value = '';
}

/** 上下架统一占闩：ask 阶段即置位（防 ActionSheet 开着时点别行/连点）；batchSaving 期间互斥拒绝 */
function tryAcquireShelfBusy(p: MerchantSkuPricing): boolean {
  if (shelfBusyKey.value || batchSaving.value) return false;
  shelfBusyKey.value = draftKey(p);
  return true;
}

/** 上下架失败/异常后向服务端对账一次（CAS 冲突或超时不明时以库内真值刷新列表与徽标） */
async function reconcileShelfAfterError(p: MerchantSkuPricing) {
  try {
    await load(true);
  } catch {
    // 对账失败不覆盖原始失败提示，筛选与旧行仍保留
  }
  releaseShelfBusy(p);
}

/** 下架：先选范围（仅本柜 / 全店），再按范围给出不同确认文案（警示色）；绝不默认全店 */
function askOffShelf(p: MerchantSkuPricing) {
  if (!canOffShelf.value || !p.deviceId) return;
  if (!tryAcquireShelfBusy(p)) return;
  uni.showActionSheet({
    itemList: [`仅本柜（${cabinetLabel(p)}）`, storeOffShelfOptionLabel(devices.value, p.deviceId)],
    success: (res) => {
      void doOffShelf(p, res.tapIndex === 1 ? 'STORE' : 'CABINET', true);
    },
    fail: () => releaseShelfBusy(p)
  });
}

/** 已单柜下架行升级为全店下架入口：直接进全店下架确认（不再弹范围二选一） */
function askStoreOffShelf(p: MerchantSkuPricing) {
  if (!canOffShelf.value || !p.deviceId) return;
  void doOffShelf(p, 'STORE');
}

async function doOffShelf(p: MerchantSkuPricing, scope: ShelfScope, latchHeld = false) {
  if (!latchHeld && !tryAcquireShelfBusy(p)) return;
  try {
    const ok = await askConfirm({
      title: scope === 'STORE' ? '确认全店下架' : '确认单柜下架',
      content: offShelfConfirmContent(p, cabinetLabel(p), scope, devices.value),
      confirmText: '确认下架',
      tone: 'danger'
    });
    if (!ok) return;
    if (batchSaving.value) {
      showError('批量调价进行中，请稍后再操作上下架');
      return;
    }
    const result = await merchantApi.offShelfPricing(p.skuId, { scope, deviceId: p.deviceId });
    showSuccess(shelfResultToast(result, 'OFF_SHELF'));
    // 刷新列表（保留当前柜机/搜索/状态筛选）；不做乐观更新，以服务端结果为准
    await load(true);
  } catch (e) {
    showLongError(e, '下架失败');
    await reconcileShelfAfterError(p);
  } finally {
    releaseShelfBusy(p);
  }
}

/** 上架：全店下架的行可选「仅本柜上架 / 全店上架」；单柜下架的行只恢复本柜 */
function askOnShelf(p: MerchantSkuPricing) {
  if (!canOnShelf.value || !p.deviceId) return;
  if (p.offShelfScope !== 'STORE') {
    void doOnShelf(p, 'CABINET');
    return;
  }
  if (!tryAcquireShelfBusy(p)) return;
  uni.showActionSheet({
    itemList: [
      `仅本柜上架（只恢复${cabinetLabel(p)}）`,
      storeOnShelfOptionLabel(devices.value, p.deviceId)
    ],
    success: (res) => {
      void doOnShelf(p, res.tapIndex === 1 ? 'STORE' : 'CABINET', true);
    },
    fail: () => releaseShelfBusy(p)
  });
}

async function doOnShelf(p: MerchantSkuPricing, scope: ShelfScope, latchHeld = false) {
  if (!latchHeld && !tryAcquireShelfBusy(p)) return;
  try {
    const ok = await askConfirm({
      title: scope === 'STORE' ? '确认全店上架' : '确认单柜上架',
      content: onShelfConfirmContent(p, cabinetLabel(p), scope, devices.value),
      confirmText: '确认上架',
      tone: 'default'
    });
    if (!ok) return;
    if (batchSaving.value) {
      showError('批量调价进行中，请稍后再操作上下架');
      return;
    }
    const result = await merchantApi.onShelfPricing(p.skuId, { scope, deviceId: p.deviceId });
    showSuccess(shelfResultToast(result, 'ON_SHELF'));
    await load(true);
  } catch (e) {
    showLongError(e, '上架失败');
    await reconcileShelfAfterError(p);
  } finally {
    releaseShelfBusy(p);
  }
}

/**
 * 第四轮 B2 批量同价保存：显式点「批量保存」才提交（与逐行失焦保存并存）。
 * 统一价为空 = 批量取消覆盖恢复基准价。服务端逐条落库逐条回结果：
 * 成功行回填新价/版本并取消勾选，失败行保留勾选并汇总首个失败原因。
 */
async function saveBatch() {
  if (!canEdit.value || batchSaving.value || !selectedRows.value.length) return;
  // 上下架与批量改价互斥：有上下架确认框/请求在途时不允许开批量
  if (shelfBusyKey.value) {
    showError('有商品正在上下架，请完成后再批量调价');
    return;
  }
  const raw = batchPriceYuan.value.trim();
  const priceCents = raw === '' ? null : yuanToCents(raw);
  if (raw !== '' && (priceCents == null || priceCents < 0)) {
    showError('统一价无效');
    return;
  }
  const targets = [...selectedRows.value];
  if (targets.some((p) => savingKeys.value.has(draftKey(p)))) {
    showError('有已选行正在保存，请等保存完成后再批量调价');
    return;
  }
  const assessment = assessBatchPricing(priceCents, targets);
  // 0 元统一价拦截（原前端放行）；恢复基准价走空价 + 下方强确认
  if (assessment.zeroBlocked) {
    showError('统一价不能为 0 元；如需批量恢复基准价请清空统一价');
    return;
  }
  const conflictCount = targets.filter((p) => isDraftConflict(p)).length;
  // 先占批量门闩再弹确认：确认期间连点不得重复开框/重复提交，行内保存也被 batchSaving 拦住
  batchSaving.value = true;
  // 确认期即锁已选行输入，防确认期间改草稿又被批量结果覆盖
  savingKeys.value = new Set([...savingKeys.value, ...targets.map((p) => draftKey(p))]);
  try {
    if (assessment.needsConfirm || conflictCount > 0) {
      const extra =
        conflictCount > 0
          ? `另有 ${conflictCount} 条存在他人改价冲突的未提交草稿，批量保存将覆盖其现价并清掉草稿。`
          : '';
      const ok = await askConfirm({
        title: assessment.needsConfirm ? assessment.confirmTitle : '确认批量调价',
        content: [assessment.confirmContent, extra].filter(Boolean).join('\n'),
        confirmText: '确认批量保存',
        tone: 'danger'
      });
      if (!ok) return;
    }
    const result = await merchantApi.batchUpdatePricing(
      targets.map((p) => ({
        deviceId: p.deviceId,
        skuId: p.skuId,
        priceCents,
        expectedVersion: p.priceVersion ?? 0
      }))
    );
    const nextSelected = { ...selectedKeys.value };
    for (const item of result.results || []) {
      const key = `${item.deviceId}::${item.skuId}`;
      if (item.success && item.pricing) {
        const idx = rows.value.findIndex((r) => draftKey(r) === key);
        if (idx >= 0) {
          rows.value[idx] = { ...rows.value[idx], ...item.pricing };
          draft.value[key] = draftValueFor(rows.value[idx]);
          draftBaseVersion.value = {
            ...draftBaseVersion.value,
            [key]: rows.value[idx].priceVersion ?? 0
          };
        }
        nextSelected[key] = false;
      }
    }
    selectedKeys.value = nextSelected;
    // V677：已下架 skipped 行不进失败、不占 firstFailure（computeBatchPricingOutcome 单源判据）
    const outcome = computeBatchPricingOutcome(result, targets.length);
    const { successCount, failureCount, skippedCount } = outcome;
    if (failureCount > 0) {
      showLongError(formatBatchFailureText(outcome, targets.length), '批量调价部分失败');
      await load(true);
    } else if (skippedCount > 0) {
      batchPriceYuan.value = '';
      showSuccess(`已批量更新 ${successCount} 条，已下架跳过 ${skippedCount} 条`);
    } else {
      batchPriceYuan.value = '';
      showSuccess(`已批量更新 ${successCount} 条`);
    }
  } catch (e) {
    showLongError(e, '批量保存失败');
    try {
      await load(true);
    } catch {
      /* 对账失败不覆盖原始错误提示 */
    }
  } finally {
    batchSaving.value = false;
    const nextSaving = new Set(savingKeys.value);
    for (const p of targets) nextSaving.delete(draftKey(p));
    savingKeys.value = nextSaving;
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
/* V677：上下架状态筛选 chip（热区 88rpx；选中态用品牌/危险色令牌，无裸色） */
.shelf-filter {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
  margin-top: var(--gap-xs);
}
.shelf-chip {
  min-height: 88rpx;
  min-width: 88rpx;
  padding: 0 var(--gap-sm);
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-pill);
  background: var(--page-bg);
  border: 1rpx solid var(--color-border);
  color: var(--text-muted);
  font-size: var(--font-size-sm);
  box-sizing: border-box;
}
.shelf-chip.on {
  color: var(--brand);
  background: var(--brand-soft);
  border-color: var(--brand);
  font-weight: 600;
}
.shelf-chip.off.on {
  color: var(--color-danger);
  background: var(--page-bg);
  border-color: var(--color-danger);
}
/* V677：行内下架徽标 + 上下架按钮 */
.shelf-line {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--gap-sm);
  margin-top: var(--gap-xs);
}
.shelf-badge {
  font-size: var(--font-size-sm);
  color: var(--color-danger);
  background: var(--page-bg);
  border: 1rpx solid var(--color-danger);
  border-radius: var(--radius-tag);
  padding: 2rpx 12rpx;
  line-height: 1.4;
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
.conflict-discard {
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  min-width: 88rpx;
  min-height: 88rpx;
  color: var(--brand);
  font-size: var(--font-size-sm);
  font-weight: 600;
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
