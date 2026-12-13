<template>
  <view class="page-root">
    <app-nav-bar title="我的优惠券" />
    <app-underline-tabs
      layout="auto"
      :items="couponTabItems"
      :value="activeTab"
      @change="onCouponTab"
    />
    <view class="page-body">
      <list-skeleton v-if="loading && !list.length" :rows="3" label="优惠券" />
      <error-state
        v-else-if="loadError && !list.length"
        :title="loadError"
        hint="请检查网络后重试"
        @retry="load"
      />
      <empty-state
        v-else-if="!list.length"
        icon="/static/menu/coupons.png"
        :title="emptyTitle"
        :hint="emptyHint"
      >
        <app-button label="扫码购物" @click="goShop" />
        <!-- 间距兜底：flex gap 部分安卓 WebView 不生效；margin 也不能挂在组件标签上
            （落在 inline 的自定义组件 wrapper 上垂直 margin 无效），必须包块级 view -->
        <view class="empty-btn-second">
          <app-button variant="ghost" label="看热门活动" @click="goMarketing" />
        </view>
      </empty-state>
      <view v-else>
        <view
          v-for="c in displayList"
          :key="c.couponId"
          class="coupon-card"
          :class="{
            expired: c.status === 'EXPIRED',
            used: c.status === 'USED',
            preferred: preferredId === c.couponId
          }"
        >
          <view class="coupon-left">
            <text class="coupon-amount">{{ fmtMoney(c.denominationCents) }}</text>
            <text class="coupon-type">{{ typeText(c.couponType) }}</text>
          </view>
          <view class="coupon-right">
            <view v-if="c.status === 'USED' || c.status === 'EXPIRED'" class="coupon-status-row">
              <text v-if="c.status === 'USED'" class="coupon-status-badge used">已使用</text>
              <text v-else class="coupon-status-badge expired">已过期</text>
            </view>
            <text class="coupon-name">{{ c.couponName }}</text>
            <text v-if="(c.minSpendCents ?? 0) > 0" class="coupon-limit"
              >满{{ fmtMoney(c.minSpendCents) }}可用</text
            >
            <text v-else class="coupon-limit">无门槛</text>
            <text class="coupon-expire"
              >有效期至 {{ formatTime(c.expireAt) }}{{ expireSoon(c) ? ' · 即将过期' : '' }}</text
            >
            <text class="coupon-scope">{{ deviceScopeText(c.deviceScope) }}</text>
            <text v-if="c.description" class="coupon-desc">{{ c.description }}</text>
            <text
              v-if="c.status === 'UNUSED'"
              role="button"
              class="coupon-pick"
              :class="{ on: preferredId === c.couponId }"
              @click.stop="pickForNextOpen(c)"
              >{{ preferredId === c.couponId ? '已设为优先使用' : '设为优先使用' }}</text
            >
          </view>
        </view>
        <!-- 2026-12-10 §24：后端列表查询已加有界上限，达到上限时必须明示截断（缺陷类门禁 G「静默截断」口径） -->
        <text v-if="list.length >= COUPON_LIST_CAP" class="list-caption"
          >仅显示最近 {{ COUPON_LIST_CAP }} 张优惠券</text
        >
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { showError, showSuccess } from '@/utils/notify';
import { onLoad, onShow } from '@dcloudio/uni-app';
import { displayLabel } from '@aicabinet/shared-dict';
import { consumerApi, ensureConsumerAuth, type CouponDto } from '@/utils/consumer-api';
import { formatDateTimeMinute, fmtMoney } from '@aicabinet/shared-uni/format';

const tabs = [
  { key: '', label: '全部' },
  { key: 'UNUSED', label: '未使用' },
  { key: 'USED', label: '已使用' },
  { key: 'EXPIRED', label: '已过期' }
];

const couponTabItems = computed(() => tabs.map((t) => ({ key: t.key, label: t.label })));
function onCouponTab(key: string) {
  activeTab.value = key;
}

const activeTab = ref('');
const loading = ref(false);
const loadError = ref('');
const list = ref<CouponDto[]>([]);
/**
 * 与后端 `CouponService.LIST_MAX` 对齐（2026-12-10 §24）：后端列表查询已加有界上限，
 * 达到上限时必须明示截断，避免用户以为看到的是全量。
 */
const COUPON_LIST_CAP = 200;
const preferredId = ref<number | null>(null);

onLoad((opts) => {
  const q = (opts || {}) as Record<string, string | undefined>;
  const tab = String(q.tab || '')
    .trim()
    .toUpperCase();
  if (tab === 'UNUSED' || tab === 'USED' || tab === 'EXPIRED') {
    activeTab.value = tab;
  }
  // 2026-12-10 §21 轻微：原先还读 fromMsg 写进 ref，但模板零引用（深链高亮实际靠
  // preferredId + displayList 置顶）⇒ 死状态已删，消息中心的 &fromMsg=1 也一并去掉。
});

const emptyTitle = computed(() => {
  if (activeTab.value === 'UNUSED') return '暂无未使用优惠券';
  if (activeTab.value === 'USED') return '暂无已使用优惠券';
  if (activeTab.value === 'EXPIRED') return '暂无已过期优惠券';
  return '暂无优惠券';
});
const emptyHint = computed(() =>
  activeTab.value
    ? '可切换状态再试，或去热门活动领券'
    : '可先去逛逛热门活动，或扫码购物后领取优惠券'
);

/** 优先券置顶，便于消息深链落地即看见 */
const displayList = computed(() => {
  const rows = list.value.slice();
  const pid = preferredId.value;
  if (!pid) return rows;
  rows.sort((a, b) => {
    if (a.couponId === pid) return -1;
    if (b.couponId === pid) return 1;
    return 0;
  });
  return rows;
});

// R11-C-N3：onShow 与切 tab 的 load 可并发——旧 tab 的响应晚到会覆盖新 tab 列表
//（tab 高亮与内容错位）。声明先于 onShow 注册（TDZ 同科）。
let couponLoadSeq = 0;

onShow(async () => {
  const raw = uni.getStorageSync('preferred_coupon_id');
  const n = Number(raw);
  preferredId.value = Number.isFinite(n) && n > 0 ? n : null;
  if (!(await ensureConsumerAuth())) {
    uni.navigateTo({
      url: '/pages/login/login?redirect=' + encodeURIComponent('/pages/coupons/coupons')
    });
    return;
  }
  await load();
});
watch(activeTab, () => load());

async function load() {
  const seq = ++couponLoadSeq;
  const requestedTab = activeTab.value;
  if (!list.value.length) loading.value = true;
  loadError.value = '';
  try {
    const rows = await consumerApi.myCoupons(requestedTab || undefined);
    if (seq !== couponLoadSeq) return;
    list.value = rows;
  } catch (e) {
    // 切 tab 失败必须提示：旧 tab 数据留着渲染会让「tab 高亮」与「列表内容」错位（审计 M4）。
    // 但初次加载失败时页面已渲染持久 error-state（含重试），同一错误不再弹 toast（审计 B2）。
    if (seq !== couponLoadSeq) return;
    loadError.value = e instanceof Error ? e.message : '加载失败';
    if (list.value.length) showError(loadError.value);
  } finally {
    if (seq === couponLoadSeq) loading.value = false;
  }
}

function typeText(t?: string) {
  return displayLabel('coupon_type', t || '', '优惠券');
}

function deviceScopeText(scope?: string) {
  const s = String(scope || 'ALL').toUpperCase();
  if (s === 'ALL' || !s) return '全柜可用';
  if (s === 'SELECTED' || s === 'DEVICE' || s === 'DEVICES') return '指定柜机可用';
  return `适用范围 ${scope}`;
}

function expireSoon(c: CouponDto) {
  if (c.status !== 'UNUSED' || !c.expireAt) return false;
  const t = new Date(c.expireAt).getTime();
  if (!Number.isFinite(t)) return false;
  const days = (t - Date.now()) / 86400000;
  return days >= 0 && days <= 3;
}

function formatTime(t?: string) {
  return formatDateTimeMinute(t, '暂无').slice(0, 10);
}

function goShop() {
  uni.switchTab({ url: '/pages/index/index' });
}

function goMarketing() {
  uni.navigateTo({ url: '/pages/marketing/index' });
}

function pickForNextOpen(c: CouponDto) {
  // 无 couponId 的券无法被「下次开门优先使用」，直接忽略（同时把 preferredId 收窄为 string）
  if (!c.couponId) return;
  if (preferredId.value === c.couponId) {
    preferredId.value = null;
    uni.removeStorageSync('preferred_coupon_id');
    showSuccess('已取消指定券');
    return;
  }
  preferredId.value = c.couponId;
  uni.setStorageSync('preferred_coupon_id', c.couponId);
  showSuccess('下次开门将优先用此券');
}
</script>

<style scoped>
.page-root {
  padding: 0;
  background: var(--page-bg);
  min-height: 100%;
}
.page-body {
  padding: var(--gap-sm) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.loading {
  text-align: center;
  padding: 80rpx var(--page-gutter);
  color: var(--text-muted);
}
.coupon-card {
  display: flex;
  background: var(--card-bg);
  border-radius: var(--radius-card);
  margin-bottom: var(--gap-sm);
  overflow: hidden;
  border: none;
  box-shadow: var(--shadow-card);
}
.coupon-card.preferred {
  box-shadow: inset 0 0 0 2rpx var(--brand);
}
.coupon-card.expired,
.coupon-card.used {
  opacity: 0.6;
}
.coupon-left {
  width: 200rpx;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  background: linear-gradient(135deg, var(--accent-orange), var(--accent-orange));
  padding: var(--gap-md);
}
.coupon-card.expired .coupon-left {
  background: var(--card-border);
}
.coupon-amount {
  color: var(--white);
  font-size: var(--font-size-display);
  font-weight: 700;
}
.coupon-type {
  color: rgba(255, 255, 255, var(--on-deep-opacity-92));
  font-size: var(--font-size-sm);
  margin-top: 4rpx;
}
.coupon-right {
  flex: 1;
  min-width: 0;
  padding: 20rpx;
  overflow: hidden;
}
.coupon-status-row {
  display: flex;
  justify-content: flex-end;
  margin: -4rpx 0 var(--gap-xs);
}
.coupon-name {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 600;
  line-height: 1.35;
  word-break: break-word;
  overflow-wrap: anywhere;
  white-space: normal;
}
.coupon-limit {
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  margin-top: 4rpx;
  display: block;
}
.coupon-expire {
  font-size: var(--font-size-sm);
  color: var(--card-border);
  margin-top: var(--gap-xs);
  display: block;
}
.coupon-scope,
.coupon-desc {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.coupon-pick {
  position: relative;
  /* 热区/视觉分离：视觉尺寸不变，可点范围纵向 ≥88rpx；min-width 让横向可证 */
  min-width: 88rpx;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-top: 12rpx;
  font-size: var(--font-size-sm);
  color: var(--brand-deep);
  padding: var(--gap-xs) var(--gap-sm);
  min-height: 48rpx;
  border-radius: var(--radius-pill);
  background: var(--brand-soft);
  border: 1rpx solid var(--brand-mist);
}

.coupon-pick::after {
  content: '';
  position: absolute;
  inset: -20rpx 0;
}
.coupon-pick.on {
  background: var(--brand-deep);
  color: var(--white);
  border-color: var(--brand-deep);
}
.coupon-status-badge {
  font-size: var(--font-size-xs);
  padding: 4rpx 12rpx;
  border-radius: var(--radius-tag);
  white-space: nowrap;
  line-height: 1.4;
}
.coupon-status-badge.used {
  background: var(--brand-soft);
  color: var(--brand-deep);
}
.coupon-status-badge.expired {
  background: var(--color-border-subtle);
  color: var(--text-muted);
}

/* 2026-12-10 §24：列表有界截断提示（与积分明细/消息中心同口径） */
.list-caption {
  display: block;
  padding: 20rpx 0 var(--gap-xs);
  text-align: center;
  font-size: var(--font-size-xs);
  color: var(--text-subtle);
}

/* 旧 WebView 不支持 flex gap：第二个空态按钮的间距兜底 */
.empty-btn-second {
  margin-top: var(--gap-sm);
}
</style>
