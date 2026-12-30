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
          <text class="hint"
            >只进您负责的分仓<text v-if="warehouseAddress"> · {{ warehouseAddress }}</text></text
          >
          <view v-if="warehouseId && !suppliers.length" class="ctx-row ctx-row--pick">
            <text class="label label--inline">供应商</text>
            <text class="ctx-val">暂无可用供应商，请联系后台维护</text>
          </view>
          <picker v-else :range="supplierLabels" :value="supplierIndex" @change="onSupplierPick">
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
          <input
            v-if="skuLines.length"
            class="input search-input"
            :value="skuKeyword"
            placeholder="搜索商品名称 / 编码"
            confirm-type="search"
            @input="skuKeyword = eventInput($event)"
          />
          <view v-if="createLoading" class="empty-inline">{{ loadingLabel('商品') }}</view>
          <view v-else-if="!skuLines.length" class="empty-inline"
            >暂无可采购商品（目录未维护采购价的商品不在此列，请联系后台补录）</view
          >
          <view v-else-if="!filteredSkuLines.length" class="empty-inline"
            >没有符合「{{ skuKeyword }}」的商品，换个关键词试试</view
          >
          <view
            v-for="line in filteredSkuLines"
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
                  · 1 件 = {{ line.packQty }}{{ purchaseOrderLineUnitLabel(line) }}</text
                ></text
              >
              <text v-if="line.selected && line.qty > 0" class="sku-sub"
                >已选 {{ line.qty }} 件 · 小计
                {{ money(line.qty * line.catalogUnitCostCents) }}</text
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
          <text v-if="skuLines.length >= 80" class="hint"
            >目录较多，仅显示前 80 种可采购商品；搜不到的请联系后台确认采购价是否已维护</text
          >
          <view v-if="selectedCount > 0" class="total-row">
            <text class="total-label">合计（{{ selectedCount }} 种 · {{ selectedCases }} 件）</text>
            <text class="total-amount">{{ money(selectedTotalCents) }}</text>
          </view>
        </view>

        <view class="card">
          <text class="label">备注（选填）</text>
          <input
            class="input"
            :value="purchaseNotes"
            maxlength="200"
            placeholder="如加急、指定批次，审批人可见"
            @input="purchaseNotes = eventInput($event)"
          />
        </view>

        <app-button
          variant="primary"
          block
          :disabled="!canSubmit || submitting"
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
        <view v-if="orders.length && !listError" class="list-controls">
          <input
            class="input"
            :value="listKeyword"
            placeholder="搜索单号 / 供应商 / 商品 / 参考号"
            confirm-type="search"
            @input="listKeyword = eventInput($event)"
          />
          <app-underline-tabs
            layout="scroll"
            :items="listFilterTabs"
            :value="listFilter"
            @change="onListFilterTab"
          />
          <text v-if="orders.length >= 50" class="hint"
            >仅显示最近 50 单，更早的单据请到后台查询</text
          >
        </view>
        <view v-if="orders.length && !listError && !filteredOrders.length" class="card">
          <empty-state title="无符合条件的采购单" hint="换个状态或关键词试试" />
          <app-button block label="清除筛选" @click="clearListFilter" />
        </view>
        <view v-for="order in filteredOrders" :key="order.purchaseOrderId" class="card req-card">
          <view class="req-head">
            <text class="req-id">采购单 {{ order.purchaseOrderId }}</text>
            <text class="status" :class="statusClass(order.status)">{{
              satellitePurchaseStatusLabel(order.status)
            }}</text>
          </view>
          <text class="req-meta"
            >供应商 {{ order.supplierName || supplierName(order.supplierId)
            }}<text v-if="order.warehouseName || order.warehouseId">
              · 收货仓 {{ order.warehouseName || order.warehouseId }}</text
            ><text v-if="order.createdAt"> · 提交 {{ formatDateTimeMinute(order.createdAt) }}</text
            ><text v-if="order.receivedAt">
              · 收货 {{ formatDateTimeMinute(order.receivedAt) }}</text
            ></text
          >
          <text v-if="satellitePurchaseApprovalText(order)" class="req-meta req-meta--approval">{{
            satellitePurchaseApprovalText(order)
          }}</text>
          <text v-if="satellitePurchaseRejectText(order)" class="sku-warn">{{
            satellitePurchaseRejectText(order)
          }}</text>
          <text v-if="order.refNo || order.notes" class="req-meta"
            ><text v-if="order.refNo">参考号 {{ order.refNo }}</text
            ><text v-if="order.notes">
              {{ order.refNo ? ' · ' : '' }}备注 {{ order.notes }}</text
            ></text
          >
          <text v-if="order.lines?.length" class="req-meta">{{
            purchaseOrderQtySummaryText(order.lines)
          }}</text>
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
                    }}{{ purchaseOrderLineUnitLabel(line) }} ·
                    {{
                      line.unitCostCents && line.unitCostCents > 0
                        ? `每件 ${money(line.unitCostCents)}`
                        : '每件单价暂无'
                    }}
                    · 行金额 {{ purchaseLineAmountText(line) }}</text
                  >
                  <text class="sku-meta"
                    >{{ line.skuId
                    }}<text v-if="line.packQty && line.packQty > 1">
                      · 1 件 = {{ line.packQty }}{{ purchaseOrderLineUnitLabel(line) }}</text
                    ><text v-if="line.alreadyReceived"> · 已收 {{ line.alreadyReceived }} 件</text
                    ><text v-if="purchaseLineRemainingQty(line) > 0">
                      · 待收 {{ purchaseLineRemainingQty(line) }} 件</text
                    ><text v-if="line.returnedQty"> · 已退 {{ line.returnedQty }} 件</text></text
                  >
                  <text
                    v-if="
                      line.productionDate ||
                      (!canReceiveSatellitePurchase(order.status) &&
                        (line.batchNo || line.expiryDate))
                    "
                    class="sku-meta"
                    ><text v-if="line.batchNo">批次 {{ line.batchNo }}</text
                    ><text v-if="line.productionDate">
                      {{ line.batchNo ? ' · ' : '' }}生产 {{ line.productionDate }}</text
                    ><text v-if="line.expiryDate">
                      {{ line.batchNo || line.productionDate ? ' · ' : '' }}到期
                      {{ line.expiryDate }}</text
                    ></text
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
                  placeholder="批次号（必填）"
                  @input="line.batchNo = eventInput($event)"
                />
                <picker
                  mode="date"
                  :value="line.expiryDate"
                  :start="minExpiryDate"
                  @change="onExpiryPick(line, $event)"
                >
                  <view class="picker">到期日（必填）{{ line.expiryDate || '请选择' }}</view>
                </picker>
              </template>
            </view>
          </view>
          <!-- 语义说明（2026-12-27 收口）：只提交有增量/批次修正的行，
               整行未到保持已收数即不入库，待收保留 -->
          <text v-if="canReceiveSatellitePurchase(order.status)" class="recv-hint"
            >实收数是累计数（默认补齐待收）；整行未到的把实收数保持在已收数（未收过填
            0），该行本次不入库、待收保留；到期日在 {{ minExpiryDate }} 之前的临期品会被拒收</text
          >
          <text v-if="order.status === 'PENDING_APPROVAL'" class="recv-hint"
            >待审核通过后变为「待收货」，届时在此确认收货入库；审核前不能收货</text
          >
          <app-button
            v-if="canReceiveSatellitePurchase(order.status)"
            variant="primary"
            block
            :loading="receivingId === order.purchaseOrderId"
            :disabled="
              !canWrite || !canConfirmOrder(order) || withdrawingId === order.purchaseOrderId
            "
            label="货已到仓，确认收货"
            @click="receive(order)"
          />
          <text v-if="canReceiveSatellitePurchase(order.status) && !canWrite" class="hint"
            >当前账号无收货权限（merchant:replenishment:request），请联系管理员开通后再收货</text
          >
          <!-- 批次2 采购撤回：待审核/待收货且未收货，本人提交由后端校验 -->
          <app-button
            v-if="canWithdrawSatellitePurchase(order)"
            block
            :disabled="receivingId === order.purchaseOrderId"
            :loading="withdrawingId === order.purchaseOrderId"
            label="撤回采购单"
            @click="withdrawOrder(order)"
          />
          <text
            v-if="canReceiveSatellitePurchase(order.status) && receiveHintFor(order)"
            class="hint"
            >{{ receiveHintFor(order) }}</text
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
import { secureRandomToken } from '@/utils/secure-id';
import { isRetriableMpTransportError } from '@aicabinet/shared-uni/request';
import {
  clearPendingPurchaseAttempt,
  loadPendingPurchaseAttempt,
  loadPendingPurchaseAttemptState,
  purchaseIntentFingerprint,
  savePendingPurchaseAttempt
} from '@/utils/pending-idempotency';
import {
  canConfirmSatelliteReceive,
  canReceiveSatellitePurchase,
  canSubmitSatellitePurchase,
  canWithdrawSatellitePurchase,
  defaultSatelliteReceiveBatch,
  defaultSatelliteReceiveExpiry,
  isSatellitePurchaseCreateAccepted,
  isSatellitePurchaseReceiveSuccess,
  isSuspectSingleUnitPurchaseCost,
  matchesPurchaseSkuKeyword,
  matchesSatellitePurchaseFilter,
  parsePurchaseQtyInput,
  purchaseCatalogPriceLabel,
  purchaseLineAmountText,
  purchaseLineRemainingQty,
  purchaseLineTotalUnits,
  purchaseOrderLineUnitLabel,
  purchaseOrderQtySummary,
  purchaseOrderTotalText,
  purchaseSelectedTotalCents,
  satellitePurchaseApprovalText,
  satellitePurchaseRejectText,
  satellitePurchaseStatusLabel,
  satellitePurchaseSubmitHint,
  satelliteReceiveHint,
  satelliteReceiveMinExpiryDate,
  satelliteReceiveSubmittedLines,
  suspectSingleUnitPurchaseCostHint,
  type SatellitePurchaseStatusFilter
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
// M7：下单/收货/撤单对齐写权限 merchant:replenishment:request（后端同口径），
// 只有 view 的只读角色可看单据、不可写，避免点完才吃 403。
const canWrite = computed(() => hasPerm(me.value, 'merchant:replenishment:request'));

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
  if (!canView.value) {
    // 无权限不能落假空态（此前申请页空白、单据页「暂无采购单」，现场无从判断）
    pageError.value = '当前账号无采购权限（merchant:replenishment:view），请联系管理员开通';
    listError.value = pageError.value;
    return false;
  }
  return true;
}

const warehouseId = ref('');
const warehouseName = ref('');
const warehouseAddress = ref('');
const skuKeyword = ref('');
const purchaseNotes = ref('');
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
  // 与提现同口径走 CSPRNG（secure-id），不用 Math.random 生成幂等键
  return `MP-${Date.now()}-${secureRandomToken(3).toUpperCase()}`;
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
// -1 = 未选：此前默认自动选第一家，现场没注意就会下错供应商（提交确认再兜一层）
const supplierIndex = ref(-1);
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
  productionDate?: string;
  /** 件装数快照：采购数按「件」，收货入库按 件×packQty 换算 */
  packQty?: number;
  /** 服务端累计已收数（hydrate 时快照；后端对 ≤该值的目标静默无操作）。 */
  alreadyReceived?: number;
  batchNo?: string;
  expiryDate?: string;
  /** 收货草稿所属采购单：同 SKU 出现在多张单时，批次/实收草稿不得串单 */
  receiveOrderId?: number;
};

type PurchaseOrderRow = {
  purchaseOrderId: number;
  supplierId: string;
  supplierName?: string;
  warehouseId?: string;
  warehouseName?: string;
  status: string;
  refNo?: string;
  notes?: string;
  createdAt?: string;
  receivedAt?: string;
  approvalCurrentNodeName?: string | null;
  approvalPendingForMe?: boolean | null;
  approvalPendingAssigneeNames?: string[] | null;
  approvalSelfSubmitted?: boolean | null;
  approvalRejectReason?: string | null;
  lines?: OrderLine[];
};
const orders = ref<PurchaseOrderRow[]>([]);
const listKeyword = ref('');
const listFilter = ref<SatellitePurchaseStatusFilter>('ALL');
/** 收货到期日下限（后端临期 7 天拒收），picker 与校验同口径 */
const minExpiryDate = ref(satelliteReceiveMinExpiryDate());
const listLoading = ref(false);
const listError = ref('');
const receivingId = ref<number | null>(null);
const withdrawingId = ref<number | null>(null);

/** 金额（分→¥）。采购页此前没有任何金额展示，2026-12-09 补。 */
const money = (cents?: number | null) => fmtMoney(cents);
const selectedCount = computed(() => skuLines.value.filter((l) => l.selected && l.qty > 0).length);
const selectedCases = computed(() =>
  skuLines.value.reduce((sum, l) => sum + (l.selected && l.qty > 0 ? l.qty : 0), 0)
);
const filteredSkuLines = computed(() =>
  skuLines.value.filter((l) => matchesPurchaseSkuKeyword(l, skuKeyword.value))
);
const filteredOrders = computed(() =>
  orders.value.filter((o) => matchesSatellitePurchaseFilter(o, listFilter.value, listKeyword.value))
);
function countListFilter(f: SatellitePurchaseStatusFilter) {
  return orders.value.filter((o) => matchesSatellitePurchaseFilter(o, f, '')).length;
}
const listFilterTabs = computed(() => [
  { key: 'ALL', label: `全部 ${countListFilter('ALL')}` },
  { key: 'PENDING_APPROVAL', label: `待审核 ${countListFilter('PENDING_APPROVAL')}` },
  { key: 'RECEIVABLE', label: `待收货 ${countListFilter('RECEIVABLE')}` },
  { key: 'RECEIVED', label: `已收货 ${countListFilter('RECEIVED')}` },
  { key: 'REJECTED', label: `已驳回 ${countListFilter('REJECTED')}` },
  { key: 'CANCELLED', label: `已取消 ${countListFilter('CANCELLED')}` }
]);

function onListFilterTab(value: string) {
  listFilter.value = value as SatellitePurchaseStatusFilter;
}

function clearListFilter() {
  listFilter.value = 'ALL';
  listKeyword.value = '';
}

/** 卡头数量进度：X 种 · 采购 Y 件 · 已收 A 件 · 待收 B 件（已退单列） */
function purchaseOrderQtySummaryText(lines: OrderLine[]): string {
  const q = purchaseOrderQtySummary(lines);
  const parts = [`${q.lineCount} 种`, `采购 ${q.orderedCases} 件`];
  if (q.receivedCases > 0) parts.push(`已收 ${q.receivedCases} 件`);
  if (q.remainingCases > 0) parts.push(`待收 ${q.remainingCases} 件`);
  if (q.returnedCases > 0) parts.push(`已退 ${q.returnedCases} 件`);
  return parts.join(' · ');
}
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
  return `${line.receiveOrderId ?? 'order'}:${line.lineId ?? line.skuId}`;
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
  prevByKey?: Map<string, OrderLine>,
  receiveOrderId?: number
): OrderLine[] {
  const batch = defaultSatelliteReceiveBatch();
  const expiry = defaultSatelliteReceiveExpiry();
  return (rows || []).map((line) => {
    const hydrated: OrderLine = {
      ...line,
      receiveOrderId,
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
      const prevEdited =
        String(prev.batchNo || '') !== prevOrig.batchNo ||
        String(prev.expiryDate || '') !== prevOrig.expiryDate;
      const serverCaughtUp =
        String(hydrated.batchNo || '') === String(prev.batchNo || '') &&
        String(hydrated.expiryDate || '') === String(prev.expiryDate || '');
      if (!prevEdited || serverCaughtUp) {
        // 无未提交修正，或服务端已落到本地修正值（收货成功/他人已改成同值）：
        // 快照重置为服务端当前值。原实现永不清除「已修正」标记，刷新后假有变更、
        // 可反复重提旧批次覆盖他人后续修正。
        receiveLineOriginals.set(key, {
          batchNo: String(hydrated.batchNo || ''),
          expiryDate: String(hydrated.expiryDate || '')
        });
      } else {
        // MA-550：刷新/切页签保留用户已改字段；原快照不动（否则下次刷新丢失「已改」判据）
        if (String(prev.batchNo || '') !== prevOrig.batchNo) hydrated.batchNo = prev.batchNo;
        if (String(prev.expiryDate || '') !== prevOrig.expiryDate) {
          hydrated.expiryDate = prev.expiryDate;
        }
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
  if (!(await ensurePurchaseAccess()) || seq !== createSeq) return;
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
    warehouseAddress.value = wh.address || '';
    // 刷新后供应商列表可能重排：按 supplierId 保住已选，不能只保下标串到另一家
    const prevSupplierId = suppliers.value[supplierIndex.value]?.supplierId;
    suppliers.value = sup || [];
    supplierIndex.value = prevSupplierId
      ? suppliers.value.findIndex((s) => s.supplierId === prevSupplierId)
      : supplierIndex.value >= suppliers.value.length
        ? -1
        : supplierIndex.value;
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
  minExpiryDate.value = satelliteReceiveMinExpiryDate();
  if (!(await ensurePurchaseAccess()) || seq !== listSeq) return;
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
      lines: hydrateReceiveLines(row.lines, prevByKey, row.purchaseOrderId)
    }));
    // 高危 19：落盘的待确认参考号已在单据列表出现 ⇒ 旧单已建，清键解锁新意图
    const storedAttempt = loadPendingPurchaseAttempt();
    if (storedAttempt && rows.some((row) => row.refNo === storedAttempt.refNo)) {
      clearPendingPurchaseAttempt(storedAttempt.refNo);
      if (submitRequestNo.value === storedAttempt.refNo) submitRequestNo.value = '';
    }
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
  // 下限=已收数（未收过即 0）：整行未到时调到 0 表示本次不收该行；
  // 后端对 ≤已收 的目标静默无操作，提交时这类行直接不发（见 receive）。
  const max = Math.max(line.orderedQty, line.alreadyReceived ?? 0);
  const floor = Math.max(0, line.alreadyReceived ?? 0);
  const current = Math.max(floor, Number(line.receivedQty ?? line.orderedQty) || 0);
  line.receivedQty = Math.min(max, Math.max(floor, current + delta));
}

/** 第四轮 B8：实收数量直输，钳制口径与步进器一致（已收下限..采购上限） */
function onReceivedQtyInput(line: OrderLine, e: unknown) {
  const max = Math.max(line.orderedQty, line.alreadyReceived ?? 0);
  const floor = Math.max(0, line.alreadyReceived ?? 0);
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

/** 本次提交行判定须带批次修正标记，与 receive 的 payload 过滤同口径。 */
function annotatedReceiveLines(order: { lines?: OrderLine[] }) {
  return (order.lines || []).map((line) => ({
    ...line,
    batchEdited: isReceiveLineBatchEdited(line)
  }));
}

function canConfirmOrder(order: { lines?: OrderLine[] }): boolean {
  return canConfirmSatelliteReceive(annotatedReceiveLines(order));
}

function receiveHintFor(order: { lines?: OrderLine[] }): string {
  return satelliteReceiveHint(annotatedReceiveLines(order));
}

async function withdrawOrder(order: {
  purchaseOrderId: number;
  status: string;
  lines?: OrderLine[];
}) {
  if (!canWrite.value) {
    showError('当前账号无采购写权限（merchant:replenishment:request），请联系管理员开通');
    return;
  }
  if (withdrawingId.value || receivingId.value || !canWithdrawSatellitePurchase(order)) return;
  withdrawingId.value = order.purchaseOrderId;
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
  if (!confirmed) {
    withdrawingId.value = null;
    return;
  }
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
  if (!canWrite.value) {
    showError('当前账号无采购写权限（merchant:replenishment:request），请联系管理员开通');
    return;
  }
  if (receivingId.value || withdrawingId.value || !canConfirmOrder(order)) return;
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
  // 只提交本次有增量或批次/效期修正的行（2026-12-27 收口，替代整单/部分双模式）：
  // - 整行未到（实收=已收，含 0）与已收满的行不发，后端只遍历请求 lines，待收保留；
  // - 此前双模式下「只缺一行、其余全到」无从表达，且整单模式会把已收满行连同
  //   hydrate 预填的默认批次/效期一并重发，有覆盖真实批次的风险；
  // - 批次/效期修正行保留（后端 P1-1 对无增量行也落库修正），纯数量过滤会丢修正。
  const payloadLines = satelliteReceiveSubmittedLines(annotatedReceiveLines(order));
  const deltaCases = payloadLines.reduce(
    (sum, l) => sum + Math.max(0, (Number(l.receivedQty) || 0) - (l.alreadyReceived ?? 0)),
    0
  );
  const skippedKinds = (order.lines || []).length - payloadLines.length;
  receivingId.value = order.purchaseOrderId;
  const confirmed = await new Promise<boolean>((resolve) => {
    uni.showModal({
      title: '确认收货',
      content:
        `采购单 ${order.purchaseOrderId}：本次入库 ${payloadLines.length} 种 · ${deltaCases} 件` +
        (skippedKinds > 0 ? `；另有 ${skippedKinds} 种本次不入库，待收保留` : '') +
        '。入库后库存与供应商应付同步记账，确认无误？',
      confirmText: '确认收货',
      cancelText: '再核对',
      success: (res) => resolve(res.confirm === true),
      fail: () => resolve(false)
    });
  });
  if (!confirmed) {
    receivingId.value = null;
    return;
  }
  try {
    const received = await merchantApi.receiveSatellitePurchaseOrder(order.purchaseOrderId, {
      lines: payloadLines.map((line) => ({
        lineId: line.lineId,
        skuId: line.skuId,
        batchNo: String(line.batchNo || '').trim(),
        expiryDate: String(line.expiryDate || '').trim(),
        // submitted 行目标必 >0（有增量或批次修正且目标>0），不再钳到 1 误收整行缺货
        receivedQty: Number(line.receivedQty) || line.orderedQty
      }))
    });
    // 中危：2xx 不等于收货成功——回包单号/状态不对（未受理/已驳回/已取消/未知）
    // 不得报已收货、不得推进本地快照，先刷新单据以服务端状态为准。
    if (!isSatellitePurchaseReceiveSuccess(received, order.purchaseOrderId, deltaCases > 0)) {
      showError(
        `收货未确认：服务端返回状态 ${satellitePurchaseStatusLabel(received?.status || '')}，请刷新单据核对后再操作`
      );
      await loadOrders();
      return;
    }
    // 成功即把已提交行快照推进到提交值：随后的 loadOrders 若失败/服务端已规范化，
    // 也不会把已落库修正继续判为「待提交变更」反复重提覆盖他人。
    for (const line of payloadLines) {
      receiveLineOriginals.set(receiveLineKey(line), {
        batchNo: String(line.batchNo || '').trim(),
        expiryDate: String(line.expiryDate || '').trim()
      });
    }
    showSuccess(`已收货 采购单 ${order.purchaseOrderId}`);
    await loadOrders();
  } catch (e) {
    showError(requestActionErrorMessage(e, '收货失败'));
  } finally {
    receivingId.value = null;
  }
}

async function submit() {
  if (!canWrite.value) {
    showError('当前账号无采购写权限（merchant:replenishment:request），请联系管理员开通');
    return;
  }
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
  // 提交前确认：供应商/收货仓/件数/总额一屏说清，疑似单价录错时额外提醒
  const suspectCount = skuLines.value.filter(
    (l) => l.selected && l.qty > 0 && isSuspectSingleUnitPurchaseCost(l)
  ).length;
  const confirmed = await new Promise<boolean>((resolve) => {
    uni.showModal({
      title: '提交采购申请',
      content:
        `供应商 ${supplier.supplierName || supplier.supplierId} · 收货仓 ${warehouseName.value}\n` +
        `${selectedCount.value} 种 · ${selectedCases.value} 件 · 合计 ${money(selectedTotalCents.value)}` +
        (purchaseNotes.value.trim() ? `\n备注：${purchaseNotes.value.trim()}` : '') +
        (suspectCount > 0
          ? `\n⚠ ${suspectCount} 种商品采购价疑似按单件录入，请确认目录价无误`
          : ''),
      confirmText: '确认提交',
      cancelText: '再核对',
      success: (res) => resolve(res.confirm === true),
      fail: () => resolve(false)
    });
  });
  if (!confirmed) {
    submitting.value = false;
    return;
  }
  try {
    // 高危 19：键 + 意图指纹落盘，超时后杀进程重进仍复用同键；
    // 同意图（供应商/仓库/行明细/备注一致）复用，意图已变且旧单结果未知时
    // 不得直接换新键（旧单可能已建，换键即第二张），先让用户到单据页按参考号核对。
    const fingerprint = purchaseIntentFingerprint(lines, purchaseNotes.value);
    const storedState = loadPendingPurchaseAttemptState();
    if (storedState.kind === 'corrupt') {
      // 中危 41 同型：损坏记录不自动删、不当无意图，先到单据页核对
      showError('本地保存的采购记录已损坏，请先到「单据」页核对是否已有未确认采购单');
      mode.value = 'list';
      await loadOrders();
      return;
    }
    // stale 与 fresh 同等对待：过期不自动删键（中危 40），仍走下方核对流程
    const stored =
      storedState.kind === 'fresh' || storedState.kind === 'stale' ? storedState.attempt : null;
    if (
      stored &&
      (stored.supplierId !== supplier.supplierId ||
        stored.warehouseId !== warehouseId.value ||
        stored.fingerprint !== fingerprint)
    ) {
      const abandon = await new Promise<boolean>((resolve) => {
        uni.showModal({
          title: '上一笔采购结果未确认',
          content:
            `参考号 ${stored.refNo} 的提交结果尚未确认（可能已建单）。` +
            '请先到「单据」页核对：已有该参考号请勿重提；确认没有该单后，再继续本次新提交。',
          confirmText: '已核对无此单',
          cancelText: '去单据核对',
          success: (res) => resolve(res.confirm === true),
          fail: () => resolve(false)
        });
      });
      if (!abandon) {
        mode.value = 'list';
        await loadOrders();
        return;
      }
      // 低危：自报「已核对无此单」不能直接清键——先实查单据列表：
      // 查到该参考号说明旧单已建（清键解锁但本次不重提）；列表加载失败不清键。
      await loadOrders();
      if (listError.value) {
        showError('单据列表加载失败，无法核对上一笔采购，请稍后重试');
        return;
      }
      if (orders.value.some((row) => row.refNo === stored.refNo)) {
        clearPendingPurchaseAttempt(stored.refNo);
        submitRequestNo.value = '';
        showError(`上一笔采购单已生成（参考号 ${stored.refNo}），请勿重复提交`);
        mode.value = 'list';
        return;
      }
      clearPendingPurchaseAttempt(stored.refNo);
      submitRequestNo.value = '';
    }
    if (!submitRequestNo.value) {
      submitRequestNo.value =
        stored &&
        stored.supplierId === supplier.supplierId &&
        stored.warehouseId === warehouseId.value &&
        stored.fingerprint === fingerprint
          ? stored.refNo
          : newSubmitRequestNo();
    }
    // 发请求前落盘：此后杀进程重进恢复同键；落盘失败 fail-closed（中危 39）
    if (
      !savePendingPurchaseAttempt({
        refNo: submitRequestNo.value,
        supplierId: supplier.supplierId,
        warehouseId: warehouseId.value,
        fingerprint,
        createdAt: Date.now()
      })
    ) {
      showError('本地保存失败，无法安全提交采购，请清理存储空间后重试');
      return;
    }
    const created = await merchantApi.createSatellitePurchaseOrder({
      supplierId: supplier.supplierId,
      warehouseId: warehouseId.value,
      refNo: submitRequestNo.value,
      notes: purchaseNotes.value.trim() || undefined,
      lines
    });
    // 2xx 回放旧单（已驳回/已取消）不得报已提交：清键并明示状态，用户改单重提
    if (!isSatellitePurchaseCreateAccepted(created)) {
      clearPendingPurchaseAttempt(submitRequestNo.value);
      submitRequestNo.value = '';
      showError(
        `提交未受理：采购单 ${created?.purchaseOrderId ?? ''} 状态 ${satellitePurchaseStatusLabel(created?.status || '')}，请到单据页核对`
      );
      mode.value = 'list';
      await loadOrders();
      return;
    }
    showSuccess(
      `已提交采购单 ${created.purchaseOrderId}，${satellitePurchaseStatusLabel(created.status)}`
    );
    clearPendingPurchaseAttempt(submitRequestNo.value);
    submitRequestNo.value = '';
    purchaseNotes.value = '';
    skuLines.value.forEach((line) => {
      line.selected = false;
      line.qty = 0;
    });
    mode.value = 'list';
    await loadOrders();
  } catch (e) {
    // R4-D2：业务失败（内容冲突/驳回等，非传输类）清键 —— 保留会让下一次不同内容的
    // 提交被旧单回放吞掉；传输未知保留（首提是否落库未知，重试回放同一意图）。
    if (!isRetriableMpTransportError(e)) {
      clearPendingPurchaseAttempt(submitRequestNo.value);
      submitRequestNo.value = '';
    }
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
