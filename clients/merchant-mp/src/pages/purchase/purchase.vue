<template>
  <view class="page">
    <app-nav-bar title="采购入库" home-url="/pages/home/home" />
    <OfflineBar />
    <app-underline-tabs layout="auto" :items="modeTabs" :value="mode" @change="onModeTab" />
    <view class="page-body">
      <view v-if="mode === 'create'" class="panel">
        <view v-if="pageError" class="card">
          <error-state :message="pageError" retry-label="重试" @retry="loadCreate" />
        </view>
        <view v-else class="card">
          <!-- 收货仓（只读）+ 供应商（可选）合成一张「采购信息」卡，两行键值；
               改前各占一张卡、每张卡里又是「标签在上 + 灰底框在下」，两只选择器吃掉一屏。 -->
          <view class="ctx-row">
            <text class="label label--inline">收货仓</text>
            <text class="ctx-val">{{ warehouseName || '加载中…' }}</text>
          </view>
          <text class="hint">只进您负责的分仓</text>
          <picker :range="supplierLabels" :value="supplierIndex" @change="onSupplierPick">
            <view class="ctx-row ctx-row--pick">
              <text class="label label--inline">供应商</text>
              <view class="ctx-pick">
                <text class="ctx-val">{{ supplierLabels[supplierIndex] || '请选择供应商' }}</text>
                <view class="app-icon app-icon--chevron is-down" aria-hidden="true" />
              </view>
            </view>
          </picker>
        </view>

        <view class="card">
          <text class="label">采购明细</text>
          <view v-if="createLoading" class="empty-inline">{{ loadingLabel('商品') }}</view>
          <view v-else-if="!skuLines.length" class="empty-inline">暂无可采购商品</view>
          <view
            v-for="line in skuLines"
            :key="line.skuId"
            role="button"
            class="line-row"
            @click="toggleLine(line)"
          >
            <view class="check" :class="{ on: line.selected }">{{ line.selected ? '✓' : '' }}</view>
            <!-- 2026-12-09 真机反馈：明细只有名称+编码太简陋——补商品图与价格 -->
            <image
              v-if="line.imageUrl"
              class="sku-thumb"
              :src="line.imageUrl"
              mode="aspectFill"
              lazy-load
            />
            <view v-else class="sku-thumb sku-thumb--fallback">
              <text class="sku-thumb-text">{{
                (line.skuName || line.skuId || '?').slice(0, 1)
              }}</text>
            </view>
            <view class="line-copy">
              <text class="sku-name">{{ line.skuName || line.skuId }}</text>
              <!-- 单价/合计一律按目录采购价，不再带入上次价作提交价 -->
              <text class="sku-meta">{{ purchaseCatalogPriceLabel(line) }}</text>
              <text class="sku-meta"
                >{{ line.skuId
                }}<text v-if="line.packQty > 1">
                  · 1 件 = {{ line.packQty }}{{ line.unit }}</text
                ></text
              >
              <text v-if="isSuspectSingleUnitPurchaseCost(line)" class="sku-warn"
                >⚠ {{ suspectSingleUnitPurchaseCostHint(line) }}</text
              >
            </view>
            <view class="qty-box" @click.stop>
              <text role="button" class="qty-btn" @click="adjustQty(line, -1)">−</text>
              <!-- 第四轮 B8：数量可直接输入（50 件不再点 50 次），失焦/确认时钳制 -->
              <input
                :key="`${line.skuId}-${line.qty}-${qtyResetNonce}`"
                class="qty-input"
                type="number"
                :value="String(line.qty)"
                :aria-label="`${line.skuName || line.skuId} 采购件数`"
                @blur="onQtyInput(line, $event)"
                @confirm="onQtyInput(line, $event)"
              />
              <text class="qty-unit">件</text>
              <text role="button" class="qty-btn" @click="adjustQty(line, 1)">+</text>
            </view>
          </view>
          <view v-if="selectedTotalCents > 0" class="total-row">
            <text class="total-label">合计（{{ selectedCount }} 种）</text>
            <text class="total-amount">{{ money(selectedTotalCents) }}</text>
          </view>
        </view>

        <app-button
          variant="primary"
          block
          :disabled="!canSubmit"
          :loading="submitting"
          label="提交采购申请"
          @click="submit"
        />
        <text v-if="submitHint" class="hint">{{ submitHint }}</text>
      </view>

      <view v-else class="panel">
        <view v-if="listError" class="card">
          <error-state :message="listError" retry-label="重试" @retry="loadOrders" />
        </view>
        <list-skeleton v-else-if="listLoading && !orders.length" :rows="3" label="采购单" />
        <empty-state
          v-else-if="!orders.length"
          title="暂无采购单"
          hint="提交后在这里查看审核进度"
        />
        <view v-for="order in orders" :key="order.purchaseOrderId" class="card req-card">
          <view class="req-head">
            <text class="req-id">采购单 {{ order.purchaseOrderId }}</text>
            <text class="status" :class="statusClass(order.status)">{{
              satellitePurchaseStatusLabel(order.status)
            }}</text>
          </view>
          <text class="req-meta"
            >供应商 {{ order.supplierName || supplierName(order.supplierId)
            }}<text v-if="order.createdAt">
              · {{ formatDateTimeMinute(order.createdAt) }}</text
            ></text
          >
          <view v-if="order.lines?.length" class="total-row total-row--order">
            <text class="total-label">单据总额</text>
            <text class="total-amount">{{ purchaseOrderTotalText(order.lines) }}</text>
          </view>
          <view v-if="order.lines?.length" class="line-list">
            <view
              v-for="line in order.lines"
              :key="line.skuId + String(line.lineId || '')"
              class="recv-line"
            >
              <view class="recv-line-head">
                <image
                  v-if="line.imageUrl"
                  class="sku-thumb"
                  :src="thumbUrl(line.imageUrl, 200)"
                  mode="aspectFill"
                  lazy-load
                />
                <view v-else class="sku-thumb sku-thumb--fallback">
                  <text class="sku-thumb-text">{{
                    (line.skuName || line.skuId || '?').slice(0, 1)
                  }}</text>
                </view>
                <view class="line-copy">
                  <text class="sku-name">{{ line.skuName || line.skuId }}</text>
                  <text class="sku-meta"
                    >采购 {{ line.orderedQty }} 件 · 共 {{ purchaseLineTotalUnits(line)
                    }}{{ line.unit || '罐' }} · 每件 {{ money(line.unitCostCents) }} · 行金额
                    {{ purchaseLineAmountText(line) }}</text
                  >
                  <text class="sku-meta"
                    >{{ line.skuId
                    }}<text v-if="line.packQty && line.packQty > 1">
                      · 1 件 = {{ line.packQty }}{{ line.unit || '罐' }}</text
                    ><text v-if="line.alreadyReceived"> · 已收 {{ line.alreadyReceived }} 件</text
                    ><text v-if="line.returnedQty"> · 已退 {{ line.returnedQty }} 件</text></text
                  >
                </view>
                <view
                  v-if="canReceiveSatellitePurchase(order.status)"
                  role="button"
                  class="qty-box"
                  @click.stop
                >
                  <text role="button" class="qty-btn" @click="adjustReceivedQty(line, -1)">−</text>
                  <input
                    :key="`${line.skuId}-${line.receivedQty ?? line.orderedQty}-${qtyResetNonce}`"
                    class="qty-input"
                    type="number"
                    :value="String(line.receivedQty ?? line.orderedQty)"
                    :aria-label="`${line.skuId} 实收件数`"
                    @blur="onReceivedQtyInput(line, $event)"
                    @confirm="onReceivedQtyInput(line, $event)"
                  />
                  <text class="qty-unit">件</text>
                  <text role="button" class="qty-btn" @click="adjustReceivedQty(line, 1)">+</text>
                </view>
              </view>
              <template v-if="canReceiveSatellitePurchase(order.status)">
                <input
                  class="input"
                  :value="line.batchNo"
                  placeholder="批次"
                  @input="line.batchNo = eventInput($event)"
                />
                <picker mode="date" :value="line.expiryDate" @change="onExpiryPick(line, $event)">
                  <view class="picker">到期 {{ line.expiryDate || '请选择' }}</view>
                </picker>
              </template>
            </view>
          </view>
          <!-- 语义说明（2026-10-23 审计 M6）：全部行保持默认=整单收货；
               任一行调低=部分收货，只入库有增量的行，未调整的行不入库 -->
          <text v-if="canReceiveSatellitePurchase(order.status)" class="recv-hint"
            >全部行保持默认即整单收货；只到了部分货时，把实收数调低，未调整的行不入库</text
          >
          <app-button
            v-if="canReceiveSatellitePurchase(order.status)"
            variant="primary"
            block
            :loading="receivingId === order.purchaseOrderId"
            :disabled="!canConfirmSatelliteReceive(order.lines || [])"
            label="货已到仓，确认收货"
            @click="receive(order)"
          />
          <!-- 批次2 采购撤回：待审核/待收货且未收货，本人提交由后端校验 -->
          <app-button
            v-if="canWithdrawSatellitePurchase(order)"
            block
            :loading="withdrawingId === order.purchaseOrderId"
            label="撤回采购单"
            @click="withdrawOrder(order)"
          />
          <text
            v-if="
              canReceiveSatellitePurchase(order.status) && satelliteReceiveHint(order.lines || [])
            "
            class="hint"
            >{{ satelliteReceiveHint(order.lines || []) }}</text
          >
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { showError, showSuccess } from '@/utils/notify';
import { hasPerm, isMerchantLoggedIn, merchantApi } from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import { loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import OfflineBar from '@/components/OfflineBar.vue';
import { thumbUrl } from '@aicabinet/shared-uni/product-image';
import { fmtMoney, formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import { requestActionErrorMessage } from '@/utils/self-replenish-submit';
import { isRetriableMpTransportError } from '@aicabinet/shared-uni/request';
import {
  canConfirmSatelliteReceive,
  canReceiveSatellitePurchase,
  canSubmitSatellitePurchase,
  canWithdrawSatellitePurchase,
  defaultSatelliteReceiveBatch,
  defaultSatelliteReceiveExpiry,
  isSuspectSingleUnitPurchaseCost,
  parsePurchaseQtyInput,
  purchaseCatalogPriceLabel,
  purchaseLineAmountText,
  purchaseLineTotalUnits,
  purchaseOrderTotalText,
  purchaseSelectedTotalCents,
  satellitePurchaseStatusLabel,
  satellitePurchaseSubmitHint,
  satelliteReceiveHint,
  suspectSingleUnitPurchaseCostHint
} from '@/utils/purchase-display';

// 2026-12-07 修：app-underline-tabs 的 items 字段名是 key（其余 17 处页面都按 key 传），
// 这里误写成 value ⇒ item.key 全为 undefined，两个页签都不高亮、点击 onPick(undefined) 无反应
//（用户实测「单据点不动」）。改回 key。
const modeTabs = [
  { key: 'create', label: '申请' },
  { key: 'list', label: '单据' }
];
const mode = ref<'create' | 'list'>('create');
const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const canView = computed(() => hasPerm(me.value, 'merchant:replenishment:view'));

/**
 * 请求序号守卫：R2-B3 —— 申请/单据**各自一个**序号（原共用一个 loadSeq：
 * 申请页在途时切「单据」页签会把 seq 顶掉，createLoading 永不复位 ⇒ 切回「申请」卡加载）。
 */
let createSeq = 0;
let listSeq = 0;

/**
 * 🔴 冷启动首屏 me 必为 null（composable 的 onShow 刷新是异步，页面 load 同步先跑）：
 * 先拉 me 再判权限，否则首屏静默不加载、误判无权限（2026-11-10 审计 §7#1，
 * 对齐 orders/settlements 等页 ensureXMerchantMe 先例）。
 */
async function ensurePurchaseAccess(): Promise<boolean> {
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return false;
    seedMerchantMeDisplayCache(me);
  }
  // R3-B-R3-4/R4-B-新3：弱网不可知 ≠ 无权限 —— pageError 呈现网络错误（此前静默空态，B-新8）
  if (!meFromServer.value) {
    pageError.value = '网络异常，暂时无法确认权限，请重试';
    // R5-B5：list 面板只认 listError —— 不写的话切「单据」页签落「暂无采购单」假空态
    listError.value = pageError.value;
    return false;
  }
  return canView.value;
}

const warehouseId = ref('');
const warehouseName = ref('');
const pageError = ref('');
const createLoading = ref(false);
const submitting = ref(false);
/**
 * R2-B14：采购申请的客户端幂等键（后端按「仓库 + refNo」回放）。
 * 🔴 只在**成功后**换新键：网络超时时后端可能已经建单，重试必须还带同一个键，
 * 否则会生成第二张 CREATED 采购单（收货要人工逐单，等于两笔在途采购）。
 */
const submitRequestNo = ref('');

/** 可读且不撞车的键：MP-<时间戳>-<随机 6 位>，同时充当采购单「参考号」 */
function newSubmitRequestNo(): string {
  const rand = Math.random().toString(36).slice(2, 8).toUpperCase();
  return `MP-${Date.now()}-${rand}`;
}

type SupplierRow = { supplierId: string; supplierName: string };
type SkuLine = {
  skuId: string;
  skuName: string;
  /** 目录每件采购价（整数分）：提交价与合计唯一口径，不带入上次价 */
  catalogUnitCostCents: number;
  basePriceCents?: number;
  imageUrl?: string;
  /** 最小计量单位（罐/瓶…） */
  unit: string;
  /** 件装数（CB-061）：1 件 = packQty 个单位；采购数量按「件」下单 */
  packQty: number;
  selected: boolean;
  qty: number;
};

const suppliers = ref<SupplierRow[]>([]);
const supplierIndex = ref(0);
const skuLines = ref<SkuLine[]>([]);
const supplierLabels = computed(() => suppliers.value.map((s) => s.supplierName || s.supplierId));

type OrderLine = {
  lineId?: number;
  skuId: string;
  skuName?: string;
  imageUrl?: string;
  /** 计量单位（罐/瓶…） */
  unit?: string;
  orderedQty: number;
  receivedQty?: number;
  /** 每件采购单价（整数分） */
  unitCostCents?: number;
  returnedQty?: number;
  /** 件装数快照：采购数按「件」，收货入库按 件×packQty 换算 */
  packQty?: number;
  /** 服务端累计已收数（hydrate 时快照；后端对 ≤该值的目标静默无操作）。 */
  alreadyReceived?: number;
  batchNo?: string;
  expiryDate?: string;
};

const orders = ref<
  {
    purchaseOrderId: number;
    supplierId: string;
    supplierName?: string;
    status: string;
    createdAt?: string;
    receivedAt?: string;
    lines?: OrderLine[];
  }[]
>([]);
const listLoading = ref(false);
const listError = ref('');
const receivingId = ref<number | null>(null);
const withdrawingId = ref<number | null>(null);

/** 金额（分→¥）。采购页此前没有任何金额展示，2026-12-09 补。 */
const money = (cents?: number | null) => fmtMoney(cents);
const selectedCount = computed(() => skuLines.value.filter((l) => l.selected && l.qty > 0).length);
const selectedTotalCents = computed(() => purchaseSelectedTotalCents(skuLines.value));

const canSubmit = computed(() =>
  canSubmitSatellitePurchase({
    warehouseId: warehouseId.value,
    supplierId: suppliers.value[supplierIndex.value]?.supplierId || '',
    lines: skuLines.value
  })
);
/** 禁用原因常驻按钮下方（缺仓库/供应商/商品时逐项指出） */
/** 数量非法回滚时 bump，强制输入框按恢复值重渲染 */
const qtyResetNonce = ref(0);
const submitHint = computed(() =>
  satellitePurchaseSubmitHint({
    warehouseId: warehouseId.value,
    supplierId: suppliers.value[supplierIndex.value]?.supplierId || '',
    lines: skuLines.value
  })
);

function onModeTab(value: string) {
  mode.value = value === 'list' ? 'list' : 'create';
  if (mode.value === 'list') void loadOrders();
}

function onSupplierPick(e: { detail?: { value?: string | number } }) {
  supplierIndex.value = Number(e.detail?.value || 0);
  // 单价按目录采购价，与供应商无关，不再按供应商带入上次价
}

function toggleLine(line: SkuLine) {
  line.selected = !line.selected;
  if (line.selected && line.qty < 1) line.qty = 1;
}

function adjustQty(line: SkuLine, delta: number) {
  const next = Math.max(0, line.qty + delta);
  line.qty = next;
  line.selected = next > 0;
}

/** 第四轮 B8：数量直输（失焦/键盘确认时解析钳制，非法恢复原值由 :value 回绑） */
function onQtyInput(line: SkuLine, e: unknown) {
  const raw = eventInput(e);
  const parsed = parsePurchaseQtyInput(raw);
  if (parsed == null) {
    // 非法输入回滚必须告知（2026-12-24 体验审查）：静默恢复会让现场以为改成功
    qtyResetNonce.value += 1;
    showError(`数量无效，已恢复为 ${line.qty} 件`);
    return;
  }
  if (parsed !== Number(raw.trim())) showError(`数量已调整为 ${parsed} 件`);
  line.qty = parsed;
  line.selected = parsed > 0;
}

function statusClass(status: string) {
  const key = String(status || '').toUpperCase();
  if (key === 'RECEIVED') return 'completed';
  if (key === 'REJECTED' || key === 'CANCELLED') return 'rejected';
  if (key === 'CREATED' || key === 'PARTIAL_RECEIVED') return 'accepted';
  return 'awaiting';
}

function eventInput(e: unknown) {
  return String((e as { detail?: { value?: string } })?.detail?.value || '');
}

function onExpiryPick(line: OrderLine, e: { detail?: { value?: string } }) {
  line.expiryDate = String(e.detail?.value || '');
}

/**
 * 收货行「字段原值快照」：hydrate 时写入，用于判断用户是否改过批次/效期。
 * 后端 P1-1 语义（ProcurementService.doReceive）：即使数量无增量，
 * 请求里带了 batchNo/expiryDate 也会覆盖订单行——所以这些行必须随提交发出。
 */
const receiveLineOriginals = new Map<string, { batchNo: string; expiryDate: string }>();

function receiveLineKey(line: OrderLine): string {
  return String(line.lineId ?? line.skuId);
}

function isReceiveLineBatchEdited(line: OrderLine): boolean {
  const orig = receiveLineOriginals.get(receiveLineKey(line));
  if (!orig) return false;
  return (
    String(line.batchNo || '') !== orig.batchNo || String(line.expiryDate || '') !== orig.expiryDate
  );
}

function hydrateReceiveLines(
  rows: OrderLine[] | undefined,
  prevByKey?: Map<string, OrderLine>
): OrderLine[] {
  const batch = defaultSatelliteReceiveBatch();
  const expiry = defaultSatelliteReceiveExpiry();
  return (rows || []).map((line) => {
    const hydrated: OrderLine = {
      ...line,
      batchNo: line.batchNo || batch,
      expiryDate: line.expiryDate || expiry,
      // 修复 2026-10-14：后端把提交值当「累计已收目标」（≤已收静默无操作）。
      // 保留服务端已收数供展示与下限约束，目标默认=采购数（补齐剩余）。
      alreadyReceived: Math.max(0, Number(line.receivedQty) || 0),
      receivedQty: Math.max(line.orderedQty, Number(line.receivedQty) || 0)
    };
    const key = receiveLineKey(hydrated);
    const prev = prevByKey?.get(key);
    const prevOrig = receiveLineOriginals.get(key);
    if (prev && prevOrig) {
      // MA-550：刷新/切页签保留用户已改字段；原快照不动（否则下次刷新丢失「已改」判据）
      if (String(prev.batchNo || '') !== prevOrig.batchNo) hydrated.batchNo = prev.batchNo;
      if (String(prev.expiryDate || '') !== prevOrig.expiryDate) {
        hydrated.expiryDate = prev.expiryDate;
      }
      const def = Math.max(Number(hydrated.orderedQty) || 0, Number(hydrated.alreadyReceived) || 0);
      if (Number(prev.receivedQty) !== def) {
        hydrated.receivedQty = Math.max(
          Number(hydrated.alreadyReceived) || 0,
          Number(prev.receivedQty) || 0
        );
      }
      return hydrated;
    }
    // 快照「用户可编辑字段」的初始值：之后凡与快照不同即视为已修正，提交时保留
    receiveLineOriginals.set(key, {
      batchNo: String(hydrated.batchNo || ''),
      expiryDate: String(hydrated.expiryDate || '')
    });
    return hydrated;
  });
}

async function loadCreate() {
  if (!isMerchantLoggedIn()) return;
  const seq = ++createSeq;
  if (!(await ensurePurchaseAccess())) return;
  createLoading.value = true;
  pageError.value = '';
  try {
    const [wh, sup, skus] = await Promise.all([
      merchantApi.satelliteWarehouse(),
      merchantApi.satellitePurchaseSuppliers(),
      merchantApi.satellitePurchaseSkus()
    ]);
    if (seq !== createSeq) return;
    warehouseId.value = wh.warehouseId || '';
    warehouseName.value = wh.warehouseName || wh.warehouseId || '';
    suppliers.value = sup || [];
    if (supplierIndex.value >= suppliers.value.length) supplierIndex.value = 0;
    // MA-550：刷新保留用户已选/已填数量（否则下拉/切页签即丢失，合计归零）
    const prev = new Map(skuLines.value.map((l) => [l.skuId, l]));
    skuLines.value = (skus || []).map((sku) => {
      const old = prev.get(sku.skuId);
      return {
        skuId: sku.skuId,
        skuName: sku.skuName,
        catalogUnitCostCents: sku.unitCostCents,
        basePriceCents: sku.basePriceCents || 0,
        imageUrl: thumbUrl(sku.imageUrl, 200) || undefined,
        unit: String(sku.unit || '件').trim() || '件',
        packQty: Math.trunc(Number(sku.packQty)) > 0 ? Math.trunc(Number(sku.packQty)) : 1,
        selected: old ? old.selected : false,
        qty: old ? old.qty : 0
      };
    });
  } catch (e) {
    if (seq !== createSeq) return;
    pageError.value = requestActionErrorMessage(e, '加载失败');
  } finally {
    if (seq === createSeq) createLoading.value = false;
  }
}

async function loadOrders() {
  if (!isMerchantLoggedIn()) return;
  const seq = ++listSeq;
  if (!(await ensurePurchaseAccess())) return;
  listLoading.value = true;
  listError.value = '';
  try {
    if (!suppliers.value.length) {
      const supplierRows = await merchantApi.satellitePurchaseSuppliers();
      // R11-M-N6：缓存回写须在 seq 判定之后——create/list 双 tab 共用 suppliers，
      // 并发 loadOrders 交叉回写会让下拉源短暂陈旧
      if (seq !== listSeq) return;
      suppliers.value = supplierRows;
    }
    const rows = await merchantApi.satellitePurchaseOrders();
    if (seq !== listSeq) return;
    // MA-550：刷新前按行键快照在途编辑，hydrate 时保留（否则实收数/批次/效期被重置）
    const prevByKey = new Map<string, OrderLine>();
    for (const o of orders.value) {
      for (const l of o.lines || []) prevByKey.set(receiveLineKey(l), l);
    }
    orders.value = rows.map((row) => ({
      ...row,
      lines: hydrateReceiveLines(row.lines, prevByKey)
    }));
  } catch (e) {
    if (seq !== listSeq) return;
    listError.value = requestActionErrorMessage(e, '加载失败');
  } finally {
    if (seq === listSeq) listLoading.value = false;
  }
}

function supplierName(id: string) {
  return suppliers.value.find((s) => s.supplierId === id)?.supplierName || id;
}

/**
 * 审计 P2-19 附加：实收数量可编辑（1..采购数，默认=采购数）。
 * 竞品（easygo）入库一次性全额、实际到货数不入账——账实漂移根源，不可学；
 * 后端分仓收货复用 processReceiveLine，本就支持部分收货（PARTIAL_RECEIVED）。
 * 供应商少发/运输破损时按实收入账，剩余量可后续再收。
 */
function adjustReceivedQty(line: OrderLine, delta: number) {
  // 下限=已收数（后端对 ≤已收 的目标静默无操作，UI 直接不允许调低到已收以下）。
  const max = Math.max(1, line.orderedQty, line.alreadyReceived ?? 0);
  const floor = Math.max(1, line.alreadyReceived ?? 0);
  const current = Math.max(floor, Number(line.receivedQty) || line.orderedQty);
  line.receivedQty = Math.min(max, Math.max(floor, current + delta));
}

/** 第四轮 B8：实收数量直输，钳制口径与步进器一致（已收下限..采购上限） */
function onReceivedQtyInput(line: OrderLine, e: unknown) {
  const max = Math.max(1, line.orderedQty, line.alreadyReceived ?? 0);
  const floor = Math.max(1, line.alreadyReceived ?? 0);
  const raw = eventInput(e);
  const parsed = parsePurchaseQtyInput(raw, { min: floor, max });
  if (parsed == null) {
    qtyResetNonce.value += 1;
    showError(`实收数量无效，已恢复为 ${line.receivedQty ?? line.orderedQty} 件`);
    return;
  }
  if (parsed !== Number(raw.trim())) {
    showError(`实收数量须在 ${floor}–${max} 件之间，已调整为 ${parsed} 件`);
  }
  line.receivedQty = parsed;
}

async function withdrawOrder(order: {
  purchaseOrderId: number;
  status: string;
  lines?: OrderLine[];
}) {
  if (withdrawingId.value || !canWithdrawSatellitePurchase(order)) return;
  const confirmed = await new Promise<boolean>((resolve) => {
    uni.showModal({
      title: '撤回采购单',
      content: `确认撤回采购单 ${order.purchaseOrderId}？撤回后单据作废，待审核的审批同步取消；已收货的单据不能撤回。`,
      confirmText: '确认撤回',
      cancelText: '再想想',
      success: (res) => resolve(res.confirm === true),
      fail: () => resolve(false)
    });
  });
  if (!confirmed) return;
  withdrawingId.value = order.purchaseOrderId;
  try {
    await merchantApi.withdrawSatellitePurchaseOrder(order.purchaseOrderId);
    showSuccess(`已撤回采购单 ${order.purchaseOrderId}`);
    await loadOrders();
  } catch (e) {
    showError(requestActionErrorMessage(e, '撤回失败'));
  } finally {
    withdrawingId.value = null;
  }
}

async function receive(order: { purchaseOrderId: number; lines?: OrderLine[] }) {
  if (receivingId.value || !canConfirmSatelliteReceive(order.lines || [])) return;
  // 修复 2026-10-14：目标 ≤ 已收 时后端静默 return 0（无入库），此前却 toast 成功。
  const hasDelta = (order.lines || []).some(
    (line) =>
      (Number(line.receivedQty) || 0) > (line.alreadyReceived ?? 0) ||
      // 批次/效期修正也算「有变更」：后端对数量无增量的行也会落库批次修正（P1-1），
      // 此前只改批次号时本门闩直接报「数量未变化」，修正没有提交入口。
      isReceiveLineBatchEdited(line)
  );
  if (!hasDelta) {
    showError('收货未变化：没有可入库的增量，也没有批次/效期修正');
    return;
  }
  receivingId.value = order.purchaseOrderId;
  try {
    const lines = order.lines || [];
    // 语义收口（2026-10-23 审计 M6/M4）：
    // - 整单模式：所有行都保持默认（实收=剩余全量）→ 全量行提交，行为与旧版一致；
    // - 部分模式：任一行被调低（实收 < 默认全额）→ 只提交「有增量」的行。
    //   后端对请求里没有的行不收货（ProcurementService 只遍历请求 lines，@NotEmpty 仅要求 ≥1 行），
    //   此前 A 行改 3、未调整的 B 行也按 5 全额入库的写穿场景由此消除。
    // - 🔴 修正（第四轮回归）：有增量之外，「批次/效期被修正」的行也必须保留——
    //   后端对数量无增量的行同样会持久化 batchNo/expiryDate（P1-1），
    //   按纯数量过滤会把这类修正静默丢掉。
    const defaultFull = (l: OrderLine) => Math.max(l.orderedQty, l.alreadyReceived ?? 0);
    const partialMode = lines.some((l) => (Number(l.receivedQty) || 0) < defaultFull(l));
    const payloadLines = partialMode
      ? lines.filter(
          (l) =>
            (Number(l.receivedQty) || 0) > (l.alreadyReceived ?? 0) || isReceiveLineBatchEdited(l)
        )
      : lines;
    await merchantApi.receiveSatellitePurchaseOrder(order.purchaseOrderId, {
      lines: payloadLines.map((line) => ({
        lineId: line.lineId,
        skuId: line.skuId,
        batchNo: String(line.batchNo || '').trim(),
        expiryDate: String(line.expiryDate || '').trim(),
        receivedQty: Math.max(1, Number(line.receivedQty) || line.orderedQty)
      }))
    });
    showSuccess(`已收货 采购单 ${order.purchaseOrderId}`);
    await loadOrders();
  } catch (e) {
    showError(requestActionErrorMessage(e, '收货失败'));
  } finally {
    receivingId.value = null;
  }
}

async function submit() {
  if (!canSubmit.value || submitting.value) return;
  const supplier = suppliers.value[supplierIndex.value];
  const lines = skuLines.value
    .filter((line) => line.selected && line.qty > 0)
    .map((line) => ({
      skuId: line.skuId,
      orderedQty: line.qty,
      // 提交价按目录采购价，不带入上次价
      unitCostCents: line.catalogUnitCostCents,
      // CB-061：采购单行按「件」下单，携带件装数快照供收货时换算库存单位
      packQty: line.packQty
    }));
  submitting.value = true;
  try {
    // 键在第一次提交时生成，失败/超时重试沿用同一个（成功后才清）
    if (!submitRequestNo.value) submitRequestNo.value = newSubmitRequestNo();
    const created = await merchantApi.createSatellitePurchaseOrder({
      supplierId: supplier.supplierId,
      warehouseId: warehouseId.value,
      refNo: submitRequestNo.value,
      lines
    });
    showSuccess(`已提交采购单 ${created.purchaseOrderId}`);
    submitRequestNo.value = '';
    skuLines.value.forEach((line) => {
      line.selected = false;
      line.qty = 0;
    });
    mode.value = 'list';
    await loadOrders();
  } catch (e) {
    // R4-D2：业务失败（内容冲突/驳回等，非传输类）清键 —— 保留会让下一次不同内容的
    // 提交被旧单回放吞掉；传输未知保留（首提是否落库未知，重试回放同一意图）。
    if (!isRetriableMpTransportError(e)) submitRequestNo.value = '';
    // MA-565：非传输失败可能是「上一次超时提交其实已建单 + 这次改量触发内容冲突」——
    // 提示先到单据页核对，避免清键后盲目重提建出第二张单。
    showError(
      `${requestActionErrorMessage(e, '提交失败')}；若此前有提交超时，请先到「单据」核对是否已生成，勿直接重提`
    );
  } finally {
    submitting.value = false;
  }
}

onShow(() => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  if (mode.value === 'create') void loadCreate();
  else void loadOrders();
});

onPullDownRefresh(async () => {
  try {
    if (mode.value === 'create') await loadCreate();
    else await loadOrders();
  } finally {
    uni.stopPullDownRefresh();
  }
});
</script>

<style scoped src="./purchase.page.css"></style>
