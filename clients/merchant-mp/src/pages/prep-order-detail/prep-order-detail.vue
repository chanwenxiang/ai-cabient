<template>
  <view class="page">
    <app-nav-bar title="备货单详情" home-url="/pages/home/home" />
    <view class="page-body">
      <view v-if="loading" class="empty-inline">{{ loadingLabel('备货单') }}</view>
      <view v-else-if="!detail" class="card">
        <empty-state title="备货单不存在" hint="可能已被撤销或不在你的数据范围内" />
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
            <text v-if="editable" class="list-tip">改确认值后点「保存」</text>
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
                >当前库存 {{ row.currentQty
                }}<text v-if="row.lastRestockQty != null">
                  · 上次配货后 {{ row.lastRestockQty }}</text
                >
                · 容量 {{ row.capacity > 0 ? row.capacity : '未设' }}</text
              >
              <text class="sku-suggest">建议 {{ row.suggestQty }}{{ row.unit }}</text>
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
              <view v-if="editable" class="stepper">
                <view
                  role="button"
                  class="step-btn"
                  :class="{ 'is-off': row.confirmQty <= 0 }"
                  aria-label="减少确认量"
                  @click="setQty(row, row.confirmQty - 1)"
                  >−</view
                >
                <text class="qty-val">{{ row.confirmQty }}{{ row.unit }}</text>
                <view
                  role="button"
                  class="step-btn"
                  aria-label="增加确认量"
                  @click="setQty(row, row.confirmQty + 1)"
                  >+</view
                >
              </view>
              <text v-else class="qty-val">确认 {{ row.confirmQty }}{{ row.unit }}</text>
            </view>
          </view>
        </view>

        <block v-if="editable">
          <app-button :loading="saving" label="保存备货单" @click="save" />
          <app-button :loading="locking" label="锁定备货单（生成补货任务）" @click="lock" />
          <text class="foot-tip">锁定后数量进入补货任务与出库，不能再改；要撤回请先撤销。</text>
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
        <text v-else-if="detail.status === 'DRAFT' && !canRequest" class="foot-tip"
          >当前账号无补货发起权限，仅可查看</text
        >
      </block>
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
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { formatDateTimeShort } from '@aicabinet/shared-uni/format';
import { thumbUrl } from '@aicabinet/shared-uni/product-image';
import { isMerchantLoggedIn, hasPerm, merchantApi } from '@/utils/merchant-api';
import { useMerchantMe } from '@/composables/useMerchantMe';
import { showLongError, showSuccess } from '@/utils/notify';
import type { OpenApiMerchantPrepOrderDetailDto } from '@aicabinet/shared-types';

/** 页内行：把接口的 optional 字段归一成必填，模板里不必到处非空断言 */
interface PrepRow {
  skuId: string;
  skuName: string;
  imageUrl: string;
  barcode: string;
  unit: string;
  currentQty: number;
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
    currentQty: Number(r.currentQty) || 0,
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
const rows = ref<PrepRow[]>([]);
let prepOrderId = '';

/** MA-576：写操作必须整页有权限表达——无补货发起权限时只读，按钮不出现 */
const { me, refresh: refreshMe } = useMerchantMe();
const canRequest = computed(() => hasPerm(me.value, 'merchant:replenishment:request'));

const editable = computed(
  () =>
    !!detail.value &&
    detail.value.status === 'DRAFT' &&
    canRequest.value &&
    !saving.value &&
    !locking.value
);
const confirmTotal = computed(() =>
  rows.value.reduce((s, r) => s + (Number(r.confirmQty) || 0), 0)
);
const statusLabel = computed(() => {
  const s = detail.value?.status;
  if (s === 'LOCKED') return '已锁定';
  if (s === 'CANCELLED') return '已撤销';
  return '待锁定';
});
const statusClass = computed(() =>
  detail.value?.status === 'LOCKED'
    ? 'locked'
    : detail.value?.status === 'CANCELLED'
      ? 'cancelled'
      : 'draft'
);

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
  try {
    if (!prepOrderId) {
      detail.value = null;
      return;
    }
    detail.value = await merchantApi.prepOrderDetail(prepOrderId);
    rows.value = toRows(detail.value);
  } catch (e) {
    detail.value = null;
    showLongError(e, '备货单加载失败');
  } finally {
    loading.value = false;
  }
}

function fmt(v?: string) {
  return v ? formatDateTimeShort(v, '') : '—';
}

function setQty(row: PrepRow, next: number) {
  row.confirmQty = Math.max(0, Math.min(1000, Math.round(next) || 0));
}

function toggleChecked(row: PrepRow) {
  if (!editable.value) return;
  row.checked = !row.checked;
}

async function save() {
  if (!detail.value || saving.value) return;
  saving.value = true;
  try {
    detail.value = await merchantApi.savePrepOrderItems(prepOrderId, {
      items: rows.value.map((r) => ({
        skuId: r.skuId,
        confirmQty: r.confirmQty,
        checked: r.checked
      }))
    });
    rows.value = toRows(detail.value);
    showSuccess('已保存');
  } catch (e) {
    showLongError(e, '保存失败');
  } finally {
    saving.value = false;
  }
}

async function lock() {
  if (!detail.value || locking.value) return;
  locking.value = true;
  try {
    // 先保存再锁：锁定后后端不再接受改量，避免「改了没存」被丢
    detail.value = await merchantApi.savePrepOrderItems(prepOrderId, {
      items: rows.value.map((r) => ({
        skuId: r.skuId,
        confirmQty: r.confirmQty,
        checked: r.checked
      }))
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
  if (!detail.value || cancelling.value) return;
  uni.showModal({
    title: '撤销备货单',
    content: '撤销后这张备货单作废；已开始的补货任务不能撤销。',
    success: async (res) => {
      if (!res.confirm) return;
      cancelling.value = true;
      try {
        detail.value = await merchantApi.cancelPrepOrder(prepOrderId);
        rows.value = toRows(detail.value);
        showSuccess('已撤销');
      } catch (e) {
        showLongError(e, '撤销失败');
      } finally {
        cancelling.value = false;
      }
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
.meta {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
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
.stepper {
  display: inline-flex;
  align-items: center;
  gap: var(--gap-xs);
}
.step-btn {
  width: 88rpx;
  height: 88rpx;
  border-radius: 50%;
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: var(--font-size-lg);
  color: var(--brand);
  background: var(--brand-soft);
}
.step-btn.is-off {
  opacity: 0.35;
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
</style>
