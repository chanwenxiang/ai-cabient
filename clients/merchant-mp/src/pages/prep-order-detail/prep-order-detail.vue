<template>
  <view class="page">
    <app-nav-bar title="备货单详情" home-url="/pages/home/home" />
    <view class="page-body">
      <view v-if="loading" class="empty-inline">{{ loadingLabel('备货单') }}</view>
      <view v-else-if="!detail" class="card">
        <empty-state
          :title="loadError ? '备货单加载失败' : '备货单不存在'"
          :hint="loadError || '可能已被撤销或不在你的数据范围内'"
        />
        <app-button v-if="loadError" block label="重试" @click="load" />
      </view>
      <block v-else>
        <view class="card head-card">
          <view class="head-top">
            <text class="device-name">{{ detail.deviceName }}</text>
            <text class="status-chip" :class="statusClass">{{ statusLabel }}</text>
          </view>
          <text class="meta">货柜编码：{{ detail.deviceId }}</text>
          <text v-if="detail.deviceAddress" class="meta">货柜地址：{{ detail.deviceAddress }}</text>
          <view class="kpi-row">
            <view class="kpi">
              <text class="kpi-label">商品</text>
              <text class="kpi-val">{{ detail.itemCount }}</text>
            </view>
            <view class="kpi">
              <text class="kpi-label">建议合计</text>
              <text class="kpi-val">{{ detail.suggestUnits }}</text>
            </view>
            <view class="kpi">
              <text class="kpi-label">确认合计</text>
              <text class="kpi-val is-brand">{{ confirmTotal }}</text>
            </view>
          </view>
          <text class="meta">生成时间：{{ fmt(detail.generatedAt) }}</text>
          <text v-if="detail.lockedAt" class="meta">锁定时间：{{ fmt(detail.lockedAt) }}</text>
          <text v-if="detail.uncheckedCount" class="warn-line"
            >还有 {{ detail.uncheckedCount }} 种商品未核对</text
          >
        </view>

        <view class="card">
          <view class="list-head">
            <text class="list-title">补货商品（{{ rows.length }}）</text>
            <view v-if="editable" class="list-actions">
              <!-- 2026-12-17 按钮收敛：.act-btn 手写胶囊 → app-button（outline / danger-outline，sm + pill）。
                   行内并排 ⇒ :block="false"。行内「添加」标签（.add-pick）不是按钮——整行才是点击目标，
                   保持原样，避免在可点行里再套一层 button。 -->
              <app-button
                variant="outline"
                size="sm"
                shape="pill"
                :block="false"
                label="添加商品"
                @click="openAdd()"
              />
              <app-button
                v-if="rows.length"
                variant="danger-outline"
                size="sm"
                shape="pill"
                :block="false"
                label="批量移除"
                @click="openBatch()"
              />
            </view>
            <text v-if="editable" class="list-tip">{{ autoSaveTip }}</text>
          </view>
          <view v-for="row in rows" :key="row.skuId" class="line-row">
            <image
              v-if="row.imageUrl"
              class="sku-thumb"
              :src="thumbUrl(row.imageUrl, 200)"
              mode="aspectFill"
              lazy-load
            />
            <view v-else class="sku-thumb sku-thumb--fallback">
              <text class="sku-thumb-text">{{
                (row.skuName || row.skuId || '?').slice(0, 1)
              }}</text>
            </view>
            <view class="line-copy">
              <text class="sku-name">{{ row.skuName }}</text>
              <text v-if="row.barcode" class="sku-meta">条形码 {{ row.barcode }}</text>
              <text class="sku-meta"
                >当前库存 {{ row.currentQty ?? '—' }}{{ row.currentQty == null ? '' : row.unit
                }}<text v-if="row.lastRestockQty != null">
                  · 上次配货后 {{ row.lastRestockQty }}{{ row.unit }}</text
                >
                · 容量 {{ row.capacity > 0 ? row.capacity + row.unit : '未设' }}</text
              >
              <text class="sku-suggest"
                >建议 {{ prepQtyText(row.suggestQty, row.packQty, row.unit) }}</text
              >
            </view>
            <view class="line-actions">
              <view
                class="check-line"
                role="button"
                :aria-label="`核对 ${row.skuName}`"
                @click="toggleChecked(row)"
              >
                <view class="check-box" :class="{ on: row.checked }">{{
                  row.checked ? '✓' : ''
                }}</view>
                <text class="check-text">{{ row.checked ? '已核对' : '未核对' }}</text>
              </view>
              <!-- 数量输入（2026-12-15 用户「把移除去掉」：行内移除按钮取消，移除统一走顶部「批量移除」） -->
              <view v-if="editable" class="qty-input-wrap">
                <input
                  :key="`${row.skuId}-${row.confirmQty}-${qtyResetNonce}`"
                  class="qty-input"
                  type="number"
                  :value="String(row.confirmQty)"
                  :aria-label="`${row.skuName} 确认数量`"
                  @blur="onQtyInput(row, $event)"
                  @confirm="onQtyInput(row, $event)"
                />
                <text class="qty-unit">{{ row.unit }}</text>
              </view>
              <text v-else class="qty-val"
                >确认 {{ prepQtyText(row.confirmQty, row.packQty, row.unit) }}</text
              >
            </view>
          </view>
        </view>

        <!-- M-6：备货备注，锁定后带入补货任务给现场补货员看 -->
        <view v-if="editable || remark" class="card remark-card">
          <text class="list-title">备货备注</text>
          <textarea
            v-if="editable"
            v-model="remark"
            class="remark-input"
            maxlength="200"
            placeholder="如：多带两箱水、优先补冷柜（锁定后补货员可见）"
            aria-label="备货备注"
            @blur="scheduleAutoSave"
          />
          <text v-else class="meta">{{ remark }}</text>
        </view>

        <block v-if="editable">
          <!-- B5：保存按钮多余（锁定本就先保存）——改自动保存，状态见上方提示 -->
          <app-button :loading="locking" label="锁定备货单（生成补货任务）" @click="lock" />
          <app-button
            variant="ghost"
            :loading="cancelling"
            label="撤销备货单"
            @click="cancelOrder"
          />
          <text class="foot-tip"
            >锁定后数量进入补货任务与出库，不能再改；这张单不备了可直接撤销。</text
          >
        </block>
        <block v-else-if="detail.status === 'LOCKED'">
          <app-button label="去补货任务" @click="goTask" />
          <app-button
            v-if="canRequest"
            variant="ghost"
            :loading="cancelling"
            label="撤销备货单"
            @click="cancelOrder"
          />
        </block>
        <text v-else-if="detail.status === 'COMPLETED'" class="foot-tip"
          >这张备货单已备货完成（补货任务已结束），不能再编辑或撤销</text
        >
        <text v-else-if="detail.status === 'CANCELLED'" class="foot-tip"
          >这张备货单已撤销，不能再编辑</text
        >
        <text v-else-if="detail.status === 'DRAFT' && !canRequest" class="foot-tip"
          >当前账号无补货发起权限，仅可查看</text
        >
      </block>

      <!-- 添加商品：本柜可售 SKU 里选，未保存前只在前端 rows 里（弹层走共用 AppSheet） -->
      <AppSheet :visible="showAdd" aria-label="添加商品" @close="showAdd = false">
        <view class="dialog-head">
          <text class="dialog-title">添加商品</text>
          <text class="dialog-close" role="button" aria-label="关闭" @click="showAdd = false"
            >×</text
          >
        </view>
        <input
          v-model="addKeyword"
          class="add-search"
          type="text"
          placeholder="商品名称 / 条形码"
          aria-label="按商品名称或条形码搜索"
        />
        <view v-if="addLoading" class="empty-inline">正在加载可添加的商品…</view>
        <view v-else-if="addError" class="empty-inline">
          <text>{{ addError }}</text>
          <!-- 重试 = 纯文字操作 ⇒ app-button text（透明底 + 品牌色，64rpx 热区由组件 ::after 扩） -->
          <app-button variant="text" :block="false" label="重试" @click="openAdd(true)" />
        </view>
        <view v-else-if="!addCandidates.length" class="empty-inline">没有可添加的商品</view>
        <view
          v-for="c in addCandidates"
          :key="c.skuId"
          class="add-row"
          role="button"
          :aria-label="`添加 ${c.skuName}`"
          @click="addRow(c)"
        >
          <image
            v-if="c.imageUrl"
            class="sku-thumb"
            :src="thumbUrl(c.imageUrl, 200)"
            mode="aspectFill"
            lazy-load
          />
          <view v-else class="sku-thumb sku-thumb--fallback">
            <text class="sku-thumb-text">{{ (c.skuName || c.skuId || '?').slice(0, 1) }}</text>
          </view>
          <view class="line-copy">
            <text class="sku-name">{{ c.skuName }}</text>
            <text v-if="c.barcode" class="sku-meta">条形码 {{ c.barcode }}</text>
          </view>
          <text class="add-pick act-btn">添加</text>
        </view>
      </AppSheet>

      <!-- 批量移除：整行勾选，底部操作栏常驻（AppSheet flex 模式 + scroll-view） -->
      <AppSheet
        :visible="showBatch"
        :body-scroll="false"
        fill-height
        aria-label="批量移除"
        @close="showBatch = false"
      >
        <view class="dialog-head">
          <text class="dialog-title">批量移除</text>
          <text class="dialog-close" role="button" aria-label="关闭" @click="showBatch = false"
            >×</text
          >
        </view>
        <view class="batch-all">
          <text class="batch-count">已选 {{ batchPicked.length }} / {{ rows.length }} 种</text>
          <!-- 2026-12-17 按钮收敛：全选/取消全选 → app-button outline / sm / pill（行内自适应宽） -->
          <app-button
            variant="outline"
            size="sm"
            shape="pill"
            :block="false"
            :label="allPicked ? '取消全选' : '全选'"
            @click="togglePickAll()"
          />
        </view>
        <scroll-view scroll-y class="sheet-scroll">
          <view
            v-for="row in rows"
            :key="row.skuId"
            class="add-row"
            role="button"
            :aria-label="`选择 ${row.skuName}`"
            @click="togglePick(row.skuId)"
          >
            <view class="check-box" :class="{ on: isPicked(row.skuId) }">{{
              isPicked(row.skuId) ? '✓' : ''
            }}</view>
            <image
              v-if="row.imageUrl"
              class="sku-thumb"
              :src="thumbUrl(row.imageUrl, 200)"
              mode="aspectFill"
              lazy-load
            />
            <view v-else class="sku-thumb sku-thumb--fallback">
              <text class="sku-thumb-text">{{
                (row.skuName || row.skuId || '?').slice(0, 1)
              }}</text>
            </view>
            <view class="line-copy">
              <text class="sku-name">{{ row.skuName }}</text>
              <text class="sku-meta"
                >确认 {{ row.confirmQty }}{{ row.unit }} · 当前库存 {{ row.currentQty
                }}{{ row.unit }}</text
              >
            </view>
          </view>
        </scroll-view>
        <view class="batch-actions">
          <app-button
            :disabled="!batchPicked.length"
            :label="`移除所选（${batchPicked.length}）`"
            @click="removePicked"
          />
          <app-button variant="ghost" label="取消" @click="showBatch = false" />
        </view>
      </AppSheet>
    </view>
  </view>
</template>

<script setup lang="ts">
/**
 * 备货单详情（CB-104）：生成后的单据可改确认值/核对/保存，锁定才建补货任务与出库。
 * 对齐竞品「DT527858备货单详情」：头部柜信息 + 补货商品(带图/条码/当前库存/上次配货后/容量/建议值/确认值)。
 */
import { computed, ref } from 'vue';
import { onLoad } from '@dcloudio/uni-app';
import { loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import AppButton from '@aicabinet/shared-uni/components/app-button.vue';
import AppNavBar from '@aicabinet/shared-uni/components/app-nav-bar.vue';
import AppSheet from '@/components/AppSheet.vue';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { formatDateTimeShort } from '@aicabinet/shared-uni/format';
import { thumbUrl } from '@aicabinet/shared-uni/product-image';
import { isMerchantLoggedIn, hasPerm, merchantApi } from '@/utils/merchant-api';
import { useMerchantMe } from '@/composables/useMerchantMe';
import { showError, showLongError, showSuccess } from '@/utils/notify';
import { prepQtyText } from '@/utils/prep-pack';
import type {
  MerchantSkuPricing,
  OpenApiMerchantPrepOrderDetailDto
} from '@aicabinet/shared-types';

/** 页内行：把接口的 optional 字段归一成必填，模板里不必到处非空断言 */
interface PrepRow {
  skuId: string;
  skuName: string;
  imageUrl: string;
  barcode: string;
  unit: string;
  /** 件装数（CB-061）：1 件 = packQty 个单位 */
  packQty: number;
  currentQty: number | null;
  lastRestockQty: number | null;
  capacity: number;
  suggestQty: number;
  confirmQty: number;
  checked: boolean;
}

function toRows(d: OpenApiMerchantPrepOrderDetailDto | null): PrepRow[] {
  return (d?.items || []).map((r) => ({
    skuId: String(r.skuId || ''),
    skuName: String(r.skuName || r.skuId || ''),
    imageUrl: String(r.imageUrl || ''),
    barcode: String(r.barcode || ''),
    unit: String(r.unit || '件'),
    packQty: Math.trunc(Number(r.packQty)) > 0 ? Math.trunc(Number(r.packQty)) : 1,
    currentQty:
      r.currentQty == null || !Number.isFinite(Number(r.currentQty)) ? null : Number(r.currentQty),
    lastRestockQty: r.lastRestockQty ?? null,
    capacity: Number(r.capacity) || 0,
    suggestQty: Number(r.suggestQty) || 0,
    confirmQty: Number(r.confirmQty) || 0,
    checked: !!r.checked
  }));
}

const loading = ref(true);
const saving = ref(false);
const locking = ref(false);
const cancelling = ref(false);
const detail = ref<OpenApiMerchantPrepOrderDetailDto | null>(null);
const loadError = ref('');
const qtyResetNonce = ref(0);
const rows = ref<PrepRow[]>([]);
/** M-6：备货备注，保存落库、锁定带入补货任务 notes 给现场补货员 */
const remark = ref('');
let prepOrderId = '';

/** 添加商品（CB-104）：候选 = 本柜可售 SKU（定价接口），排除已在明细里的 */
const showAdd = ref(false);
const addKeyword = ref('');
const addPool = ref<MerchantSkuPricing[]>([]);
const addLoading = ref(false);
const addError = ref('');
const addCandidates = computed(() => {
  const inRows = new Set(rows.value.map((r) => r.skuId));
  const kw = addKeyword.value.trim().toLowerCase();
  return addPool.value.filter(
    (s) =>
      !inRows.has(s.skuId) &&
      (!kw ||
        String(s.skuName || '')
          .toLowerCase()
          .includes(kw) ||
        String(s.barcode || '')
          .toLowerCase()
          .includes(kw))
  );
});

/**
 * 候选来自定价接口（本柜已配过且在架的 SKU），失败必须显式提示——
 * 静默吞掉会让「加载失败」和「本柜没有其他可加的商品」长得一模一样。
 */
let addSeq = 0;
async function openAdd(force = false) {
  if (!detail.value?.deviceId) {
    showError('货柜信息缺失，无法添加商品');
    return;
  }
  showAdd.value = true;
  if (addPool.value.length && !force) return;
  const seq = ++addSeq;
  addLoading.value = true;
  addError.value = '';
  try {
    const rows = (await merchantApi.pricing(detail.value.deviceId)) || [];
    if (seq !== addSeq) return;
    addPool.value = rows;
  } catch {
    if (seq !== addSeq) return;
    addPool.value = [];
    addError.value = '商品加载失败，请重试';
  } finally {
    if (seq === addSeq) addLoading.value = false;
  }
}

/** 新增行只带 skuId/确认值；库存/容量/单位由后端保存时从台账与目录补齐并回填 */
function addRow(s: MerchantSkuPricing) {
  rows.value.push({
    skuId: String(s.skuId),
    skuName: String(s.skuName || s.skuId),
    imageUrl: String(s.imageUrl || ''),
    barcode: String(s.barcode || ''),
    unit: '件',
    // 新增行先按无箱规展示；保存后后端按目录回填 unit/packQty（toRows 重建）
    packQty: 1,
    currentQty: null,
    lastRestockQty: null,
    capacity: 0,
    suggestQty: 0,
    confirmQty: 1,
    checked: false
  });
  showAdd.value = false;
  scheduleAutoSave();
}

/** 批量移除：整行勾选 + 底部操作栏常驻；只改前端 rows，点「保存备货单」才落库 */
const showBatch = ref(false);
const batchPicked = ref<string[]>([]);
const allPicked = computed(
  () => rows.value.length > 0 && batchPicked.value.length === rows.value.length
);

function isPicked(skuId: string) {
  return batchPicked.value.includes(skuId);
}

function openBatch() {
  batchPicked.value = [];
  showBatch.value = true;
}

function togglePick(skuId: string) {
  const i = batchPicked.value.indexOf(skuId);
  if (i >= 0) {
    batchPicked.value.splice(i, 1);
  } else {
    batchPicked.value.push(skuId);
  }
}

function togglePickAll() {
  batchPicked.value = allPicked.value ? [] : rows.value.map((r) => r.skuId);
}

function removePicked() {
  if (!batchPicked.value.length) return;
  if (batchPicked.value.length >= rows.value.length) {
    showError('至少保留一种商品；这张单不备了请点「撤销备货单」');
    return;
  }
  const picked = new Set(batchPicked.value);
  rows.value = rows.value.filter((r) => !picked.has(r.skuId));
  batchPicked.value = [];
  showBatch.value = false;
  showSuccess(`已移除 ${picked.size} 种，正在自动保存`);
  scheduleAutoSave();
}

/** MA-576：写操作必须整页有权限表达——无补货发起权限时只读，按钮不出现 */
const { me, refresh: refreshMe } = useMerchantMe();
const canRequest = computed(() => hasPerm(me.value, 'merchant:replenishment:request'));

const editable = computed(
  () =>
    !!detail.value &&
    detail.value.status === 'DRAFT' &&
    canRequest.value &&
    !saving.value &&
    !locking.value &&
    !cancelling.value
);
const confirmTotal = computed(() =>
  rows.value.reduce((s, r) => s + (Number(r.confirmQty) || 0), 0)
);
const statusLabel = computed(() => {
  const s = detail.value?.status;
  if (s === 'COMPLETED') return '已备货';
  if (s === 'LOCKED') return '已锁定';
  if (s === 'CANCELLED') return '已撤销';
  if (s === 'DRAFT') return '待锁定';
  return '未知状态';
});
const statusClass = computed(() => {
  const s = detail.value?.status;
  if (s === 'COMPLETED') return 'completed';
  if (s === 'LOCKED') return 'locked';
  if (s === 'CANCELLED') return 'cancelled';
  return 'draft';
});

onLoad(async (query) => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  prepOrderId = String((query as Record<string, string>)?.id || '');
  try {
    await refreshMe();
  } catch {
    /* 权限不可知时按只读渲染，写按钮由 canRequest 兜底 */
  }
  await load();
});

async function load() {
  loading.value = true;
  loadError.value = '';
  try {
    if (!prepOrderId) {
      detail.value = null;
      return;
    }
    detail.value = await merchantApi.prepOrderDetail(prepOrderId);
    rows.value = toRows(detail.value);
    remark.value = detail.value.remark || '';
  } catch (e) {
    detail.value = null;
    loadError.value = e instanceof Error ? e.message : '加载失败，请重试';
    showLongError(e, '备货单加载失败');
  } finally {
    loading.value = false;
  }
}

function fmt(v?: string) {
  return v ? formatDateTimeShort(v, '') : '—';
}

/** 与后端 MAX_CONFIRM_QTY 同值：容量/建议都没配时的兜底上限 */
const MAX_CONFIRM_QTY = 1000;

/**
 * 确认量上限：柜内容量（放不进柜就别填）；量/容量都没配的（手工加的行）才兜底 1000。
 * 与「批量备货」页「上限=补满」同口径——改前这里只钳 0..1000，能填出 28 件这种放不进的数。
 */
function rowMaxQty(row: PrepRow): number {
  if (row.capacity > 0) return Math.min(row.capacity, MAX_CONFIRM_QTY);
  if (row.suggestQty > 0) return Math.min(row.suggestQty, MAX_CONFIRM_QTY);
  return MAX_CONFIRM_QTY;
}

/** 直接输入：失焦/回车时取整并钳到上限，超限给「放不进柜」的明确提示 */
function onQtyInput(row: PrepRow, e: any) {
  const text = String(e?.detail?.value ?? '').trim();
  const raw = Number(text);
  if (text === '' || !Number.isFinite(raw)) {
    qtyResetNonce.value += 1;
    showError(`数量无效，已恢复为 ${row.confirmQty}${row.unit}`);
    return;
  }
  const max = rowMaxQty(row);
  const next = Math.max(0, Math.min(max, Math.round(raw)));
  if (raw > max) showError(`最多 ${max}${row.unit}（放不进柜）`);
  else if (next !== raw) showError(`数量已调整为 ${next}${row.unit}`);
  row.confirmQty = next;
  scheduleAutoSave();
}

function toggleChecked(row: PrepRow) {
  if (!editable.value) return;
  row.checked = !row.checked;
  scheduleAutoSave();
}

/**
 * 明细为空不允许保存/锁定：空 DRAFT 会占住「同柜唯一 DRAFT」，
 * 再点「生成备货单」只会幂等拿回这张空单，必须先撤销才能重生成。
 */
function assertRowsNotEmpty(): boolean {
  if (rows.value.length) return true;
  showLongError('至少保留一种商品；这张单不备了请点「撤销备货单」', '请至少保留一种商品');
  return false;
}

/** B5 自动保存：改量/核对/加品/移除后防抖落库；不置 saving（editable 依赖它，会闪没输入框） */
const autoSaving = ref(false);
const autoSaveState = ref<'idle' | 'pending' | 'saved' | 'failed'>('idle');
let autoSaveTimer: ReturnType<typeof setTimeout> | null = null;
/** U-F5：编辑代次——保存途中再编辑则代次前进，旧保存完成不得报已保存，须排队再存最新 rows */
let autoSaveEditGen = 0;
let autoSaveQueued = false;
const autoSaveTip = computed(() => {
  if (autoSaving.value || autoSaveState.value === 'pending') return '正在自动保存…';
  if (autoSaveState.value === 'saved') return '已自动保存';
  if (autoSaveState.value === 'failed') return '自动保存失败，改动后将重试';
  return '改确认值后自动保存';
});
function scheduleAutoSave() {
  if (!detail.value || detail.value.status !== 'DRAFT' || !rows.value.length) return;
  autoSaveEditGen += 1;
  autoSaveState.value = 'pending';
  if (autoSaveTimer) clearTimeout(autoSaveTimer);
  autoSaveTimer = setTimeout(() => {
    autoSaveTimer = null;
    void save(true);
  }, 800);
}

async function save(silent = false) {
  if (!detail.value) return;
  // 已锁定/已撤销后定时器迟到触发不得再保存（后端必拒，还会弹「保存失败」误导）
  if (detail.value.status !== 'DRAFT') return;
  if (saving.value || autoSaving.value) {
    // U-F5：保存途中触发的自动保存排队，不再直接丢弃后由旧请求报已保存
    if (silent) {
      autoSaveQueued = true;
      autoSaveState.value = 'pending';
    }
    return;
  }
  if (!rows.value.length) {
    if (!silent) assertRowsNotEmpty();
    return;
  }
  if (silent) autoSaving.value = true;
  else saving.value = true;
  const genAtStart = autoSaveEditGen;
  let saveSucceeded = false;
  try {
    const saved = await merchantApi.savePrepOrderItems(prepOrderId, {
      items: rows.value.map((r) => ({
        skuId: r.skuId,
        confirmQty: r.confirmQty,
        checked: r.checked
      })),
      // M21：回传明细版本令牌，他人已改则后端 409 而非静默覆盖
      expectedItemsVersion: (detail.value as { itemsVersion?: string } | null)?.itemsVersion,
      // M-6：备货备注随保存落库（空串=清空）
      remark: remark.value
    });
    detail.value = saved;
    saveSucceeded = true;
    // 无在途编辑时按服务端回包重建 rows（后端钳制/回填单位要如实显示）；
    // 保存途中又有编辑才保留本地 rows，避免打断输入
    if (!silent || autoSaveEditGen === genAtStart) rows.value = toRows(saved);
    if (autoSaveEditGen !== genAtStart) {
      // U-F5：保存途中又有编辑，本次落库的是旧快照——状态保持待保存并排队再存
      autoSaveQueued = true;
      autoSaveState.value = 'pending';
    } else {
      autoSaveState.value = 'saved';
      if (!silent) showSuccess('已保存');
    }
  } catch (e) {
    autoSaveState.value = 'failed';
    showLongError(e, '保存失败');
  } finally {
    saving.value = false;
    autoSaving.value = false;
    if (autoSaveQueued) {
      autoSaveQueued = false;
      if (saveSucceeded && detail.value?.status === 'DRAFT' && rows.value.length) {
        if (autoSaveTimer) {
          clearTimeout(autoSaveTimer);
          autoSaveTimer = null;
        }
        void save(true);
      } else if (!saveSucceeded) {
        autoSaveState.value = 'failed';
      }
    }
  }
}

async function lock() {
  if (!detail.value || locking.value || cancelling.value) return;
  if (!canRequest.value || detail.value.status !== 'DRAFT') return;
  if (!assertRowsNotEmpty()) return;
  if (confirmTotal.value <= 0) {
    showError('确认合计为 0，不能锁定；不备了请撤销备货单');
    return;
  }
  if (autoSaving.value) {
    showError('正在自动保存，请稍后再锁定');
    return;
  }
  if (autoSaveTimer) {
    clearTimeout(autoSaveTimer);
    autoSaveTimer = null;
  }
  locking.value = true;
  const unchecked = rows.value.filter((r) => !r.checked).length;
  const confirmed = await new Promise<boolean>((resolve) => {
    uni.showModal({
      title: '锁定备货单',
      content: `锁定后生成补货任务与出库，数量不能再改。确认合计 ${confirmTotal.value}${unchecked ? `，还有 ${unchecked} 种未核对` : ''}。确认锁定？`,
      confirmText: '确认锁定',
      cancelText: '再核对',
      success: (res) => resolve(res.confirm === true),
      fail: () => resolve(false)
    });
  });
  if (!confirmed) {
    locking.value = false;
    // 弹窗前清掉的自动保存定时器须恢复：否则 pending 编辑永不落库、状态卡在「正在自动保存」
    if (autoSaveState.value === 'pending') scheduleAutoSave();
    return;
  }
  try {
    // 先保存再锁：锁定后后端不再接受改量，避免「改了没存」被丢（备注同理，M-6）
    detail.value = await merchantApi.savePrepOrderItems(prepOrderId, {
      items: rows.value.map((r) => ({
        skuId: r.skuId,
        confirmQty: r.confirmQty,
        checked: r.checked
      })),
      expectedItemsVersion: (detail.value as { itemsVersion?: string } | null)?.itemsVersion,
      remark: remark.value
    });
    detail.value = await merchantApi.lockPrepOrder(prepOrderId);
    rows.value = toRows(detail.value);
    showSuccess('已锁定，补货任务已生成');
  } catch (e) {
    showLongError(e, '锁定失败');
  } finally {
    locking.value = false;
  }
}

function goTask() {
  const deviceId = detail.value?.deviceId || '';
  uni.navigateTo({
    url: `/pages/replenishment/replenishment?deviceId=${encodeURIComponent(deviceId)}`
  });
}

function cancelOrder() {
  if (!detail.value || cancelling.value || locking.value || autoSaving.value) return;
  // 撤销确认期间自动保存不得落库（撤销后更不得保存已作废单）；取消弹窗时恢复
  if (autoSaveTimer) {
    clearTimeout(autoSaveTimer);
    autoSaveTimer = null;
  }
  cancelling.value = true;
  uni.showModal({
    title: '撤销备货单',
    content:
      detail.value?.status === 'LOCKED'
        ? '撤销后这张备货单作废；已开始的补货任务不能撤销。'
        : '撤销后这张备货单作废，不能再恢复。',
    success: async (res) => {
      if (!res.confirm) {
        cancelling.value = false;
        if (autoSaveState.value === 'pending') scheduleAutoSave();
        return;
      }
      try {
        detail.value = await merchantApi.cancelPrepOrder(prepOrderId);
        rows.value = toRows(detail.value);
        showSuccess('已撤销');
      } catch (e) {
        showLongError(e, '撤销失败');
      } finally {
        cancelling.value = false;
      }
    },
    fail: () => {
      cancelling.value = false;
      if (autoSaveState.value === 'pending') scheduleAutoSave();
    }
  });
}
</script>

<style scoped>
.page {
  min-height: 100%;
  background: var(--page-bg);
}
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  gap: var(--gap-sm);
}
.head-card {
  display: flex;
  flex-direction: column;
  gap: var(--gap-xs);
}
.head-top {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--gap-xs);
}
.device-name {
  font-size: var(--font-size-xl);
  font-weight: 700;
  color: var(--text-primary);
}
.status-chip {
  font-size: var(--font-size-sm);
  line-height: 1;
  padding: var(--gap-xs) var(--gap-sm);
  border-radius: var(--radius-pill);
  font-weight: 600;
}
.status-chip.draft {
  color: var(--warning);
  background: var(--warning-soft);
}
.status-chip.locked {
  color: var(--brand);
  background: var(--brand-soft);
}
.status-chip.cancelled {
  color: var(--text-subtle);
  background: var(--page-bg);
}
/* 已备货完成（V568 终态）：用成功色区分「锁定未备完」 */
.status-chip.completed {
  color: var(--success);
  background: var(--success-soft);
}
.meta {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.remark-card {
  display: flex;
  flex-direction: column;
  gap: var(--gap-xs);
}
.remark-input {
  width: 100%;
  min-height: 96rpx;
  box-sizing: border-box;
  padding: var(--gap-sm);
  border: 1rpx solid var(--color-border-subtle);
  border-radius: var(--radius-control);
  background: var(--page-bg);
  font-size: var(--font-size-md);
  color: var(--text-primary);
}
.warn-line {
  font-size: var(--font-size-sm);
  color: var(--warning);
}
.kpi-row {
  display: flex;
  gap: var(--gap-xs);
  margin: var(--gap-xs) 0;
}
.kpi {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  padding: var(--gap-xs) 0;
  border-radius: var(--radius-control);
  background: var(--page-bg);
}
.kpi-label {
  font-size: var(--font-size-xs);
  color: var(--text-subtle);
}
.kpi-val {
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--text-primary);
}
.kpi-val.is-brand {
  color: var(--brand);
}
.list-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--gap-xs);
}
.list-title {
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
}
.list-tip {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.line-row {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
  padding: var(--gap-sm) 0;
  border-top: 1rpx solid var(--color-border-subtle);
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.line-row:first-of-type {
  border-top: none;
}
.sku-thumb {
  width: 88rpx;
  height: 88rpx;
  border-radius: var(--radius-control);
  background: var(--brand-soft);
  flex-shrink: 0;
}
.sku-thumb--fallback {
  display: flex;
  align-items: center;
  justify-content: center;
}
.sku-thumb-text {
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--brand);
}
.line-copy {
  flex: 1;
  min-width: 0;
}
.sku-name {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
}
.sku-meta {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.sku-suggest {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--brand);
  font-weight: 600;
}
.line-actions {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: var(--gap-xs);
  flex-shrink: 0;
}
.check-line {
  display: inline-flex;
  align-items: center;
  gap: var(--gap-xs);
  min-width: 88rpx;
  min-height: 88rpx;
}
.check-box {
  width: 32rpx;
  height: 32rpx;
  border-radius: var(--radius-tag);
  border: 2rpx solid var(--text-subtle);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: var(--font-size-xs);
  color: var(--white);
}
.check-box.on {
  background: var(--brand);
  border-color: var(--brand);
}
.check-text {
  font-size: var(--font-size-xs);
  color: var(--text-subtle);
}
/* 直接输入（用户 2026-12-15：步进器一个个加太麻烦）：输入框 + 单位，两轴补到 88rpx */
.qty-input-wrap {
  display: inline-flex;
  align-items: center;
  gap: 4rpx;
}
.qty-input {
  width: 128rpx;
  height: 88rpx;
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
  padding: 0 var(--gap-xs);
  text-align: center;
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
  border-radius: var(--radius-control);
  border: 1rpx solid var(--color-border-subtle);
  background: var(--page-bg);
}
.qty-unit {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.qty-val {
  min-width: 96rpx;
  text-align: center;
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
}
.foot-tip {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  text-align: center;
}
.empty-inline {
  padding: var(--gap-lg) 0;
  text-align: center;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
/* 2026-12-15 统一：本页原先的 5 处「纯文字操作」（添加商品/批量移除/移除/重试/全选）
   改描边小按钮，视觉 64rpx + ::after 外扩到 88rpx 热区，与备货单列表的 .po-btn 同款。
   2026-12-17 按钮收敛：其中 4 处已换成 app-button（sm + pill），本类只剩
   `.add-pick`（弹层候选行右侧的「添加」**标签**——整行才是点击目标，不能再套一层 button）。 */
.act-btn {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  height: 64rpx;
  min-height: 64rpx;
  padding: 0 var(--gap-sm);
  box-sizing: border-box;
  border-radius: var(--radius-pill);
  border: 1rpx solid var(--brand);
  background: var(--card-bg);
  color: var(--brand);
  font-size: var(--font-size-sm);
  font-weight: 600;
}
.act-btn::after {
  content: '';
  position: absolute;
  inset: -12rpx 0;
}
/* 2026-12-17：.act-btn.danger 已随「批量移除」收敛到 app-button danger-outline 删除（模板无引用）。 */
.dialog-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--gap-sm);
}
.dialog-title {
  font-size: var(--font-size-xl);
  font-weight: 700;
  color: var(--brand-deep);
}
.dialog-close {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 88rpx;
  color: var(--text-muted);
  font-size: var(--font-size-h2);
}
.list-actions {
  display: inline-flex;
  align-items: center;
  gap: var(--gap-xs);
}
.batch-all {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--gap-xs);
}
.batch-count {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.sheet-scroll {
  flex: 1 1 auto;
  min-height: 0;
}
.batch-actions {
  display: flex;
  flex-direction: column;
  gap: var(--gap-xs);
  margin-top: var(--gap-sm);
}
.add-search {
  margin: var(--gap-xs) 0;
  height: 88rpx;
  box-sizing: border-box;
  padding: 0 var(--gap-sm);
  border-radius: var(--radius-control);
  border: 1rpx solid var(--color-border-subtle);
  background: var(--page-bg);
  font-size: var(--font-size-body);
}
.add-row {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
  padding: var(--gap-xs) 0;
  border-top: 1rpx solid var(--color-border-subtle);
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.add-pick {
  /* 弹层候选行右侧的「添加」：形态走 .act-btn，这里只保留行内不压缩 */
  flex-shrink: 0;
}
</style>
