<template>
  <view class="page-root">
    <app-nav-bar title="我的优惠券" />
    <offline-pill />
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
        <view v-if="loadError" class="refresh-banner">
          <text>刷新失败，当前显示的是上次数据</text>
          <text role="button" class="refresh-retry" @click="load">重试</text>
        </view>
        <text v-if="locateCouponId && !locateFound && !loading" class="list-caption"
          >未在最近 {{ COUPON_LIST_CAP }} 张优惠券中找到该券，可能已作废或超出显示范围</text
        >
        <view
          v-for="c in list"
          :key="c.couponId"
          :id="c.couponId === locateCouponId ? 'locate-coupon' : undefined"
          class="coupon-card"
          :class="{
            expired: c.status === 'EXPIRED' || isExpiredByTime(c),
            used: c.status === 'USED',
            located: c.couponId === locateCouponId
          }"
        >
          <view class="coupon-left">
            <text class="coupon-amount">{{ fmtMoney(c.denominationCents) }}</text>
            <text class="coupon-type">{{ typeText(c.couponType) }}</text>
          </view>
          <view class="coupon-right">
            <view v-if="c.status" class="coupon-status-row">
              <text v-if="c.status === 'USED'" class="coupon-status-badge used">已使用</text>
              <text
                v-else-if="c.status === 'EXPIRED' || isExpiredByTime(c)"
                class="coupon-status-badge expired"
                >已过期</text
              >
              <text v-else-if="c.status === 'UNUSED'" class="coupon-status-badge">可使用</text>
              <text v-else class="coupon-status-badge">{{
                c.status === 'VOID' || c.status === 'CANCELLED' ? '已作废' : '状态待确认'
              }}</text>
            </view>
            <text class="coupon-name">{{ c.couponName }}</text>
            <text class="coupon-limit">{{ minSpendText(c) }}</text>
            <text v-if="c.status === 'USED' && c.usedAt" class="coupon-expire"
              >使用于 {{ formatTime(c.usedAt) }}</text
            >
            <text v-else class="coupon-expire"
              >有效期至 {{ formatTime(c.expireAt) }}{{ expireSoon(c) ? ' · 即将过期' : '' }}</text
            >
            <text v-if="c.receivedAt" class="coupon-expire"
              >领取于 {{ formatTime(c.receivedAt) }}</text
            >
            <text class="coupon-scope">{{ deviceScopeText(c.deviceScope) }}</text>
            <text v-if="c.description" class="coupon-desc">{{ c.description }}</text>
            <!-- A10 快赢（2026-12-24）：去掉「设为优先使用」——结算已自动择优，
                 手动指定只会让用户误以为不设就不用券。 -->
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
import { showError } from '@/utils/notify';
import { onLoad, onShow, onPullDownRefresh } from '@dcloudio/uni-app';
import OfflinePill from '@/components/offline-pill.vue';
import { displayLabel } from '@aicabinet/shared-dict';
import { consumerApi, ensureConsumerAuth, type CouponDto } from '@/utils/consumer-api';
import { formatDateTimeMinute, fmtMoney } from '@aicabinet/shared-uni/format';
import { parseLocateId, scrollToLocateAnchor } from '@/utils/locate-record';

// A10 快赢（2026-12-24）：默认「可用」，不再全部状态混排；「全部」仍可手动切。
const tabs = [
  { key: 'UNUSED', label: '可用' },
  { key: '', label: '全部' },
  { key: 'USED', label: '已使用' },
  { key: 'EXPIRED', label: '已过期' }
];

const couponTabItems = computed(() => tabs.map((t) => ({ key: t.key, label: t.label })));
function onCouponTab(key: string) {
  activeTab.value = key;
  // 筛选会话级记忆（2026-12-24 体验审查）：进详情/切页回来不重置
  // U-F8：「全部」key 为空串，与「无记忆」同形无法恢复——存储时用 ALL 哨兵
  try {
    uni.setStorageSync('consumer_coupons_tab', key || 'ALL');
  } catch {
    /* ignore */
  }
}

const activeTab = ref('UNUSED'); // A10：默认「可用」
const loading = ref(false);
const loadError = ref('');
const list = ref<CouponDto[]>([]);
/**
 * 与后端 `CouponService.LIST_MAX` 对齐（2026-12-10 §24）：后端列表查询已加有界上限，
 * 达到上限时必须明示截断，避免用户以为看到的是全量。
 */
const COUPON_LIST_CAP = 200;
/** 消息中心/深链定位的券（?couponId=）：高亮+滚动到该券，见 load() 档位回退。 */
const locateCouponId = ref(0);
const locateFound = ref(false);
/** 定位切档回退只做一次：否则用户手动切到其它档会被每次 load 拽回定位券所在档。 */
let locateFallbackDone = false;

onLoad((opts) => {
  const q = (opts || {}) as Record<string, string | undefined>;
  locateCouponId.value = parseLocateId(q.couponId);
  const tab = String(q.tab || '')
    .trim()
    .toUpperCase();
  if (tab === 'ALL') {
    activeTab.value = '';
  } else if (tab === 'UNUSED' || tab === 'USED' || tab === 'EXPIRED') {
    activeTab.value = tab;
  } else {
    // 无深链参数时恢复上次筛选（深链优先）；U-F8：ALL 哨兵 = 「全部」
    try {
      const saved = String(uni.getStorageSync('consumer_coupons_tab') || '');
      if (saved === 'ALL') activeTab.value = '';
      else if (saved === 'UNUSED' || saved === 'USED' || saved === 'EXPIRED') {
        activeTab.value = saved;
      }
    } catch {
      /* ignore */
    }
  }
});

onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));

const emptyTitle = computed(() => {
  if (activeTab.value === 'UNUSED') return '暂无可用优惠券';
  if (activeTab.value === 'USED') return '暂无已使用优惠券';
  if (activeTab.value === 'EXPIRED') return '暂无已过期优惠券';
  return '暂无优惠券';
});
const emptyHint = computed(() =>
  locateCouponId.value && !locateFound.value && !loading.value
    ? `未在最近 ${COUPON_LIST_CAP} 张优惠券中找到该券，可能已作废或超出显示范围`
    : activeTab.value
      ? '可切换状态再试，或去热门活动领券'
      : '可先去逛逛热门活动，或扫码购物后领取优惠券'
);

// R11-C-N3：onShow 与切 tab 的 load 可并发——旧 tab 的响应晚到会覆盖新 tab 列表
//（tab 高亮与内容错位）。声明先于 onShow 注册（TDZ 同科）。
let couponLoadSeq = 0;
/** 当前 list 实际对应的 tab；切 tab 失败时旧 tab 列表不得顶新 tab 高亮展示。 */
let loadedTab: string | null = null;
/** onLoad 恢复筛选会触发 watch：鉴权完成前不发请求，避免未登录先打接口再跳登录的竞态。 */
let authReady = false;
/** 定位回退程序化切档时抑制 watch 二次请求（本拍已用全部档数据过滤出目标档）。 */
let suppressTabWatch = false;

onShow(async () => {
  // A10：清掉旧版「优先使用」的残留指定，结算统一自动择优
  uni.removeStorageSync('preferred_coupon_id');
  if (!(await ensureConsumerAuth())) {
    // A14：登录回跳带当前 tab（+定位券），回来不丢筛选与定位
    const target =
      `/pages/coupons/coupons?tab=${encodeURIComponent(activeTab.value || 'ALL')}` +
      (locateCouponId.value ? `&couponId=${locateCouponId.value}` : '');
    uni.navigateTo({
      url: '/pages/login/login?redirect=' + encodeURIComponent(target)
    });
    return;
  }
  authReady = true;
  await load();
});
watch(activeTab, () => {
  if (suppressTabWatch) {
    suppressTabWatch = false;
    return;
  }
  if (authReady) void load();
});

async function load() {
  const seq = ++couponLoadSeq;
  const requestedTab = activeTab.value;
  if (!list.value.length) loading.value = true;
  loadError.value = '';
  try {
    let rows = await consumerApi.myCoupons(requestedTab || undefined);
    if (seq !== couponLoadSeq) return;
    // 定位券不在当前档（如过期提醒点开时券已过期、消息固定带 tab=UNUSED）：
    // 拉全部档找它并切到其所在档位，禁止把目标券藏成空列表；全部档仍无则显未命中说明。
    if (
      locateCouponId.value &&
      !locateFallbackDone &&
      requestedTab &&
      !rows.some((c) => c.couponId === locateCouponId.value)
    ) {
      locateFallbackDone = true;
      const all = await consumerApi.myCoupons(undefined);
      if (seq !== couponLoadSeq) return;
      const hit = all.find((c) => c.couponId === locateCouponId.value);
      if (hit) {
        const hitTab =
          hit.status === 'UNUSED' || hit.status === 'USED' || hit.status === 'EXPIRED'
            ? hit.status
            : '';
        if (hitTab !== requestedTab) {
          suppressTabWatch = true;
          activeTab.value = hitTab;
          try {
            uni.setStorageSync('consumer_coupons_tab', hitTab || 'ALL');
          } catch {
            /* ignore */
          }
          rows = hitTab ? all.filter((c) => c.status === hitTab) : all;
        } else {
          rows = all;
        }
      }
    }
    list.value = rows;
    loadedTab = activeTab.value;
    // 首拍成功即关闭定位回退（含首档已命中）：之后切档是用户意图，不再拽回
    if (locateCouponId.value) locateFallbackDone = true;
    locateFound.value =
      !!locateCouponId.value && rows.some((c) => c.couponId === locateCouponId.value);
    if (locateFound.value) scrollToLocateAnchor('locate-coupon');
  } catch (e) {
    if (seq !== couponLoadSeq) return;
    loadError.value = e instanceof Error ? e.message : '加载失败';
    if (loadedTab !== requestedTab) {
      // 切 tab 失败：清旧 tab 列表走 error-state，禁止 tab 高亮与内容错位（审计 M4）
      list.value = [];
    } else if (list.value.length) {
      showError(loadError.value);
    }
  } finally {
    if (seq === couponLoadSeq) loading.value = false;
  }
}

function typeText(t?: string) {
  return displayLabel('coupon_type', t || '', '优惠券');
}

/** 门槛缺失/非法≠无门槛：显式 0 才无门槛，未知以结算为准。 */
function minSpendText(c: CouponDto) {
  const cents = c.minSpendCents;
  if (cents == null || !Number.isFinite(Number(cents)) || Number(cents) < 0) {
    return '门槛以结算为准';
  }
  return Number(cents) > 0 ? `满${fmtMoney(Number(cents))}可用` : '无门槛';
}

function deviceScopeText(scope?: string) {
  // 缺失≠全柜可用：未知范围只能说以结算为准，显式 ALL 才显全柜可用
  if (!scope || !String(scope).trim()) return '适用柜机以结算为准';
  const s = String(scope).trim().toUpperCase();
  if (s === 'ALL') return '全柜可用';
  if (s === 'SELECTED' || s === 'DEVICE' || s === 'DEVICES') return '指定柜机可用';
  return `适用范围 ${scope}`;
}

/** 状态仍 UNUSED 但有效期已过（数据滞后/跨零点）：不得再报「可使用」。 */
function isExpiredByTime(c: CouponDto) {
  if (c.status !== 'UNUSED' || !c.expireAt) return false;
  const t = new Date(c.expireAt).getTime();
  return Number.isFinite(t) && t <= Date.now();
}

function expireSoon(c: CouponDto) {
  if (c.status !== 'UNUSED' || !c.expireAt) return false;
  const t = new Date(c.expireAt).getTime();
  if (!Number.isFinite(t)) return false;
  const days = (t - Date.now()) / 86400000;
  return days >= 0 && days <= 3;
}

function formatTime(t?: string) {
  // 有效期精确到分钟：只显日期会让用户误以为到期日全天可用
  return formatDateTimeMinute(t, '暂无');
}

function goShop() {
  uni.switchTab({ url: '/pages/index/index' });
}

function goMarketing() {
  uni.navigateTo({ url: '/pages/marketing/index' });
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
.refresh-banner {
  display: flex;
  justify-content: space-between;
  gap: var(--gap-sm);
  margin-bottom: var(--gap-sm);
  padding: 12rpx var(--gap-sm);
  border-radius: var(--radius-tag);
  background: var(--warning-soft);
  color: var(--color-warning);
  font-size: 24rpx;
}
.refresh-retry {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  font-weight: 600;
  min-width: 88rpx;
  min-height: 88rpx;
  text-align: right;
  box-sizing: border-box;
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
.coupon-card.expired,
.coupon-card.used {
  opacity: 0.6;
}
.coupon-card.located {
  outline: 3rpx solid var(--brand);
  outline-offset: -3rpx;
  opacity: 1;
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
  font-size: var(--font-size-caption);
  /* 2026-12-24 体验审查 S1：原误用边框色 --card-border（白底 1.23:1 基本不可见） */
  color: var(--text-muted);
  margin-top: var(--gap-xs);
  display: block;
}
.coupon-scope,
.coupon-desc {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}
/* 2026-12-17：.coupon-pick / ::after / .on 已随按钮收敛到 app-button（soft↔primary 两态）删除。 */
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
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}

/* 旧 WebView 不支持 flex gap：第二个空态按钮的间距兜底 */
.empty-btn-second {
  margin-top: var(--gap-sm);
}
</style>
