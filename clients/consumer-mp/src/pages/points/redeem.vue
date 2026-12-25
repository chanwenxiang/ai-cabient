<template>
  <view class="page-root">
    <app-nav-bar title="积分兑换" />
    <offline-pill />
    <view class="page-body">
      <view role="button" class="balance-bar" @click="goPoints">
        <text class="balance-label">我的积分</text>
        <text class="balance-value">{{ summary?.availablePoints ?? '—' }}</text>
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
      >
        <app-button label="扫码购物攒积分" @click="goShop" />
      </empty-state>
      <view v-else class="item-list">
        <view v-for="item in items" :key="item.itemId" class="item-card">
          <view class="item-main">
            <view class="item-emoji">{{ item.coverEmoji }}</view>
            <view class="item-copy">
              <text class="item-title">{{ item.title }}</text>
              <text class="item-subtitle">{{ item.subtitle || '兑换优惠券，结算自动使用' }}</text>
              <text v-if="item.denominationCents != null" class="item-coupon"
                >券面 {{ fmtMoney(item.denominationCents) }} ·
                {{
                  item.minSpendCents && item.minSpendCents > 0
                    ? `满 ${fmtMoney(item.minSpendCents)} 可用`
                    : '无门槛'
                }}</text
              >
              <text v-if="item.validityDays" class="item-coupon"
                >领后 {{ item.validityDays }} 天有效 · {{ deviceScopeText(item.deviceScope) }}</text
              >
              <text v-if="item.couponName && item.couponName !== item.title" class="item-coupon"
                >兑换得「{{ item.couponName }}」</text
              >
              <text v-if="Number(item.perUserLimit ?? 0) > 0" class="item-coupon"
                >每人限兑 {{ item.perUserLimit }} 份</text
              >
              <text class="item-stock">{{
                stockOf(item) > 0 ? `剩余 ${stockOf(item)} 份` : '已兑完'
              }}</text>
            </view>
          </view>
          <view class="item-side">
            <text class="item-cost">{{
              item.pointsCost != null ? `${item.pointsCost} 积分` : '积分 —'
            }}</text>
            <!--
              2026-12-17 按钮收敛：裸 <button class="redeem-btn">（60rpx，::after 扩热区被框架默认
              200%/scale(.5) 破坏 ⇒ 实际热区仍 60rpx 且上移）改为 app-button。
              · 默认 lg=88rpx 真正满足热区；:block="false" 因 .item-side 是右对齐列。
              · 弃用手写 .disabled（#c7d1cb 硬编码），改用组件 is-disabled（opacity .55）。
            -->
            <app-button
              variant="primary"
              :block="false"
              :disabled="
                !!redeeming || stockOf(item) <= 0 || (summary?.availablePoints ?? 0) < costOf(item)
              "
              :loading="redeeming === item.itemId"
              :label="
                redeeming === item.itemId
                  ? '兑换中…'
                  : stockOf(item) <= 0
                    ? '已兑完'
                    : (summary?.availablePoints ?? 0) < costOf(item)
                      ? '积分不足'
                      : '立即兑换'
              "
              @click="redeem(item)"
            />
          </view>
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { showError, showSuccess, showConfirm, showLongError } from '@/utils/notify';
import { onShow, onPullDownRefresh } from '@dcloudio/uni-app';
import OfflinePill from '@/components/offline-pill.vue';
import { clearRedeemIdempotencyKey, ensureRedeemIdempotencyKey } from '@/utils/redeem-idempotency';
import { fmtMoney } from '@aicabinet/shared-uni/format';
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
    if (items.value.length) showError(loadError.value);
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

function goShop() {
  uni.switchTab({ url: '/pages/index/index' });
}

onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));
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
  font-size: var(--font-size-caption);
  color: var(--brand-deep);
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
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}
.item-stock {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-caption);
  color: var(--brand-deep);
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
/* 2026-12-17：.redeem-btn / ::after / .disabled 已随按钮收敛到 app-button 删除（模板无引用）。 */
</style>
