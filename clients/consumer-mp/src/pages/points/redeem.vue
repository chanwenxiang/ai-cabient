<template>
  <view class="page-root">
    <app-nav-bar title="积分兑换" />
    <view class="page-body">
      <view role="button" class="balance-bar" @click="goPoints">
        <text class="balance-label">我的积分</text>
        <text class="balance-value">{{ summary?.availablePoints ?? 0 }}</text>
        <text class="balance-action app-link-chevron">明细</text>
      </view>

      <list-skeleton v-if="loading && !items.length" :rows="4" label="积分商品" />
      <error-state
        v-else-if="loadError && !items.length"
        :title="loadError"
        hint="请检查网络后重试"
        @retry="load"
      />
      <empty-state
        v-else-if="!items.length"
        title="暂无兑换商品"
        hint="运营上架积分兑换后即可兑换优惠券"
      />
      <view v-else class="item-list">
        <view v-for="item in items" :key="item.itemId" class="item-card">
          <view class="item-main">
            <view class="item-emoji">{{ item.coverEmoji }}</view>
            <view class="item-copy">
              <text class="item-title">{{ item.title }}</text>
              <text class="item-subtitle">{{ item.subtitle || '兑换优惠券，结算自动使用' }}</text>
              <text v-if="item.denominationCents != null" class="item-coupon"
                >券面 {{ centsToYuanDigits(item.denominationCents) }} 元 ·
                {{
                  item.minSpendCents && item.minSpendCents > 0
                    ? `满 ${centsToYuanDigits(item.minSpendCents)} 可用`
                    : '无门槛'
                }}</text
              >
              <text v-if="item.validityDays" class="item-coupon"
                >领后 {{ item.validityDays }} 天有效 · {{ deviceScopeText(item.deviceScope) }}</text
              >
              <text class="item-stock">{{
                stockOf(item) > 0 ? `剩余 ${stockOf(item)} 份` : '已兑完'
              }}</text>
            </view>
          </view>
          <view class="item-side">
            <text class="item-cost">{{ costOf(item) }} 积分</text>
            <button
              class="redeem-btn"
              :class="{
                disabled:
                  !!redeeming ||
                  stockOf(item) <= 0 ||
                  (summary?.availablePoints ?? 0) < costOf(item)
              }"
              :disabled="
                !!redeeming || stockOf(item) <= 0 || (summary?.availablePoints ?? 0) < costOf(item)
              "
              @click="redeem(item)"
            >
              {{ redeeming === item.itemId ? '兑换中…' : '立即兑换' }}
            </button>
          </view>
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { showError, showSuccess, showConfirm, showLongError } from '@/utils/notify';
import { onShow } from '@dcloudio/uni-app';
import { clearRedeemIdempotencyKey, ensureRedeemIdempotencyKey } from '@/utils/redeem-idempotency';
import { centsToYuanDigits } from '@aicabinet/shared-uni/format';
import {
  consumerApi,
  ensureConsumerAuth,
  type MemberPointsSummaryDto,
  type PointsRedeemItemDto
} from '@/utils/consumer-api';

const loading = ref(false);
const redeeming = ref<number | null>(null);
const loadError = ref('');
const summary = ref<MemberPointsSummaryDto | null>(null);
const items = ref<PointsRedeemItemDto[]>([]);

onShow(async () => {
  if (!(await ensureConsumerAuth())) {
    uni.navigateTo({
      url: '/pages/login/login?redirect=' + encodeURIComponent('/pages/points/redeem')
    });
    return;
  }
  await load();
});

/**
 * 2026-12-10 §21 P3：`onShow` 与兑换成功后的 `await load()` 可并发 —— 补代际守卫：
 * 迟到的旧响应整拍丢弃，`loading` 只由最新一代收口（与 §18 points.vue 同族修法）。
 */
let loadSeq = 0;

async function load() {
  const seq = ++loadSeq;
  if (!items.value.length) loading.value = true;
  loadError.value = '';
  try {
    const [s, list] = await Promise.all([consumerApi.memberPoints(), consumerApi.redeemItems()]);
    if (seq !== loadSeq) return;
    summary.value = s;
    items.value = list;
  } catch (e) {
    if (seq !== loadSeq) return;
    loadError.value = e instanceof Error ? e.message : '加载失败';
    showError(loadError.value);
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

function deviceScopeText(scope?: string) {
  const s = String(scope || 'ALL').toUpperCase();
  if (s === 'ALL' || !s) return '全柜可用';
  if (s === 'SELECTED' || s === 'DEVICE' || s === 'DEVICES') return '指定柜可用';
  return scope || '全柜可用';
}

/**
 * 兑换项的积分成本 / 可兑库存。
 * 生成类型里两者都是可选的，直接参与比较会出现 `undefined <= 0 === false`
 * 这类恒假判断（按钮可点但兑不了），故统一按 0 兜底。
 */
function costOf(item: PointsRedeemItemDto) {
  return item.pointsCost ?? 0;
}

function stockOf(item: PointsRedeemItemDto) {
  return item.availableStock ?? 0;
}

async function redeem(item: PointsRedeemItemDto) {
  if (redeeming.value) return;
  // itemId 是兑换的必需主键；缺失时直接拒绝，避免打到 /points/redeem/undefined
  if (!item.itemId) return;
  if ((item.availableStock ?? 0) <= 0) {
    // 2026-12-10 §21 轻微：原先用 showSuccess（成功态图标）表达「已兑完」，语义不符 ⇒ 改中性提示
    uni.showToast({ title: '已兑完', icon: 'none' });
    return;
  }
  if ((summary.value?.availablePoints ?? 0) < (item.pointsCost ?? 0)) {
    showError('积分不足');
    return;
  }
  const confirmed = await showConfirm({
    title: '确认兑换',
    content: `将消耗 ${item.pointsCost ?? 0} 积分兑换「${item.title}」，兑换后发放至我的优惠券。`,
    confirmText: '确认兑换'
  });
  if (!confirmed) return;

  redeeming.value = item.itemId;
  // 2026-12-10 审查 P2：同一意图复用同一个幂等键（响应丢失后用户再点一次不会重复扣分/发券）。
  const idempotencyKey = ensureRedeemIdempotencyKey(item.itemId);
  try {
    await consumerApi.redeemPoints(item.itemId, idempotencyKey);
    // 兑换成功 ⇒ 清键：同一兑换项的下一次兑换是新意图。
    clearRedeemIdempotencyKey(item.itemId);
    showSuccess('兑换成功，已放入我的券');
    await load();
  } catch (e) {
    showLongError(e, '兑换失败');
  } finally {
    redeeming.value = null;
  }
}

function goPoints() {
  uni.navigateTo({ url: '/pages/points/points' });
}
</script>

<style scoped>
.page-root {
  min-height: 100%;
  padding: 0;
  background: var(--page-bg);
  box-sizing: border-box;
}
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.balance-bar {
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: var(--gap-xs);
  padding: 26rpx 28rpx;
  border-radius: var(--radius-card);
  /* 2026-12-14 热区可证（积分余额条可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
  color: var(--text-primary);
  background: #ffffff;
  border: none;
  text-align: center;
  position: relative;
}
.balance-label {
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  text-align: center;
}
.balance-value {
  font-size: var(--font-size-h2);
  font-weight: 800;
  color: var(--brand);
  text-align: center;
}
.balance-action {
  margin-left: 0;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--brand);
}
.loading {
  padding: 120rpx 0;
  text-align: center;
  color: var(--text-muted);
}
.item-card {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--gap-sm);
  margin-top: 20rpx;
  padding: var(--gap-md);
  border-radius: var(--radius-card);
  background: var(--card-bg);
}
.item-main {
  display: flex;
  align-items: center;
  gap: 20rpx;
  flex: 1;
  min-width: 0;
}
.item-emoji {
  width: 88rpx;
  height: 88rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-card);
  background: var(--brand-soft);
  font-size: var(--font-size-h1);
}
.item-title {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 700;
  color: var(--text-primary);
}
.item-subtitle {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.item-coupon {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-xs);
  color: var(--text-muted);
}
.item-stock {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-xs);
  color: var(--brand);
}
.item-side {
  display: flex;
  flex-direction: column;
  align-items: flex-end;
  gap: 12rpx;
}
.item-cost {
  font-size: var(--font-size-body);
  font-weight: 700;
  color: var(--warning);
}
.redeem-btn {
  position: relative;
  /* 热区/视觉分离：视觉尺寸不变，可点范围纵向 ≥88rpx；min-width 让横向可证 */
  min-width: 88rpx;
  margin: 0;
  padding: 0 28rpx;
  height: 60rpx;
  line-height: 60rpx;
  border-radius: var(--radius-pill);
  font-size: var(--font-size-caption);
  color: var(--white);
  background: var(--brand);
}

.redeem-btn::after {
  content: '';
  position: absolute;
  inset: -14rpx 0;
}
.redeem-btn.disabled {
  background: #c7d1cb;
}
</style>
