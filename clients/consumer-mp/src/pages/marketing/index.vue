<template>
  <view class="page page-root page-fill" :style="alipayRootStyle">
    <app-nav-bar title="热门活动" />
    <offline-pill />
    <view class="page-scroll">
      <view class="page-body">
        <!-- 单图时指示点无意义（2026-12-05 UI 审查）：≥2 张横幅才显示指示点 -->
        <swiper
          class="banner"
          circular
          autoplay
          :interval="4200"
          :indicator-dots="banners.length > 1"
          indicator-active-color="var(--brand)"
        >
          <swiper-item v-for="b in banners" :key="b.id">
            <view
              role="button"
              class="banner-card"
              :class="b.imageUrl ? 'banner-card--media' : 'tone-' + b.tone"
              @click="onBannerTap(b)"
            >
              <image
                v-if="b.imageUrl"
                class="banner-media"
                :src="thumbUrl(b.imageUrl, 400)"
                mode="aspectFill"
                lazy-load
              />
              <view v-if="b.imageUrl" class="banner-scrim" aria-hidden="true" />
              <view class="banner-copy">
                <text class="banner-title">{{ b.title }}</text>
                <text v-if="b.subtitle" class="banner-sub">{{ b.subtitle }}</text>
                <text class="banner-cta app-link-chevron">{{
                  b.imageUrl ? '查看详情' : '立即查看'
                }}</text>
              </view>
              <image
                v-if="!b.imageUrl"
                class="banner-mark"
                :src="menuIcon('gift')"
                mode="aspectFit"
              />
            </view>
          </swiper-item>
        </swiper>

        <view role="button" class="entry" @click="goCoupons">
          <view>
            <text class="entry-title">我的优惠券</text>
            <text class="entry-sub">{{ couponEntrySub }}</text>
          </view>
          <view class="entry-arrow app-icon app-icon--chevron" aria-hidden="true" />
        </view>

        <view class="section-title">进行中</view>
        <list-skeleton v-if="loading && !campaigns.length" :rows="3" label="活动" />
        <error-state
          v-else-if="loadError && !campaigns.length"
          :title="loadError"
          hint="请检查网络后重试"
          @retry="load"
        />
        <view v-else-if="!campaigns.length" class="market-empty">
          <empty-state
            icon="/static/menu/hot.png"
            title="暂无进行中活动"
            hint="可先领券，或扫码开门购物"
          />
          <!-- 按钮放在页面层，与 banner/entry 同一包含块，避免自定义组件内 width:100% 撑出 page-body -->
          <view class="market-actions">
            <app-button label="扫码购物" @click="goShop" />
            <!-- 间距必须落在块级 view 上：页面样式进不去 app-button 组件内部（真机贴死实锤） -->
            <view class="market-btn-second">
              <app-button variant="ghost" label="去领券" @click="goCoupons" />
            </view>
          </view>
        </view>
        <view v-else>
          <text v-if="locateCampaignId && !locateFound && !loading" class="locate-miss"
            >该活动不在进行中列表中，可能已结束</text
          >
          <view
            v-for="c in campaigns"
            role="button"
            :key="c.id"
            :id="c.id === locateCampaignId ? 'locate-campaign' : undefined"
            class="campaign"
            :class="{ located: c.id === locateCampaignId }"
            @click="onCampaignClick(c)"
          >
            <view class="campaign-badge" :class="'tone-' + c.coverColor">{{ c.typeLabel }}</view>
            <text class="campaign-title">{{ c.title }}</text>
            <text class="campaign-desc">{{ c.description }}</text>
            <view class="campaign-foot">
              <view class="campaign-time-wrap">
                <text class="campaign-time">{{ formatRange(c.startTime, c.endTime) }}</text>
                <text v-if="remainText(c.endTime)" class="campaign-remain">{{
                  remainText(c.endTime)
                }}</text>
              </view>
              <text
                class="campaign-cta app-link-chevron"
                :class="{
                  muted: c.claimed || !c.claimable || isClaimLocked(claimingIds, c.id ?? 0)
                }"
              >
                {{ isClaimLocked(claimingIds, c.id ?? 0) ? '领取中…' : displayCta(c) }}
              </text>
            </view>
          </view>
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, reactive, ref } from 'vue';
import { isClaimLocked, releaseClaimLock, tryAcquireClaimLock } from '@/utils/campaign-claim-lock';

/**
 * 支付宝端撑满：page 高度不参与百分比链，scoped acss 的
 * `.page{height:100vh}` 实测不生效（2026-12-08 支付宝模拟器实锤，页面级
 * 无 scoped 的规则才生效）。用系统窗口高度（px）内联样式兜底，
 * 绕开选择器/单位/样式隔离；微信端留空零影响。
 * 详见 components/HomeLanding.vue landingRootStyle 注释。
 */
const alipayRootStyle = ref('');
// #ifdef MP-ALIPAY
const alipayRootSys = uni.getSystemInfoSync();
alipayRootStyle.value = `height:${alipayRootSys.windowHeight}px`;
// #endif
import { showError, showSuccess, showLongError } from '@/utils/notify';
import {
  onShareAppMessage,
  onShareTimeline,
  onLoad,
  onShow,
  onPullDownRefresh
} from '@dcloudio/uni-app';
import OfflinePill from '@/components/offline-pill.vue';
import {
  consumerApi,
  isConsumerLoggedIn,
  requireConsumerAuth,
  type MarketingBannerDto,
  type MarketingCampaignDto
} from '@/utils/consumer-api';
import { menuIcon } from '@/utils/menu-icon';
import { formatDateShort, shanghaiDateKey } from '@aicabinet/shared-uni/format';
import { thumbUrl } from '@/utils/product-thumb';
import { isSafeCampaignPath, openCampaignPath } from '@/utils/campaign-path';
import { parseLocateId, scrollToLocateAnchor } from '@/utils/locate-record';

/*
 * F3 原生分享（竞品标配，本仓此前两端 0 命中）。
 * 活动页是对外扩散价值最高的一页，故除首页外先补这里。
 *
 * 2026-11-23 产品决定不做邀请裂变（营销 2）：分享卡恢复无参数「纯扩散」，
 * 归因与发券入口已下线（见 docs/BUSINESS_GAP_RECHECK_2026-11-22.md §11.4 撤回注记）。
 */
const SHARE_TITLE = 'AI开门柜 · 领券与热门活动';
const SHARE_PATH = '/pages/marketing/index';

const banners = ref<MarketingBannerDto[]>([]);

// onShareAppMessage 微信/支付宝双端恢复（支付宝端同样支持好友分享卡片，活动图保留）；
// 朋友圈 onShareTimeline 为微信专属，单独条件编译隔离。
/** 分享卡带图：优先取广告横幅图，兜底品牌静态分享图（官方卡片规范 5:4） */
onShareAppMessage(() => ({
  title: SHARE_TITLE,
  path: SHARE_PATH,
  imageUrl:
    thumbUrl(banners.value.find((b) => !!b.imageUrl)?.imageUrl, 400) || '/static/share-card.jpg'
}));
// 朋友圈分享只认 query（不认 path）；邀请归因已下线，这里不再拼参数
// #ifdef MP-WEIXIN
onShareTimeline(() => ({ title: SHARE_TITLE }));
// #endif

// 开启右上角「发送给朋友/分享到朋友圈」原生入口（与首页同口径；失败静默）
const locateCampaignId = ref(0);
const locateFound = ref(false);

onLoad((opts) => {
  locateCampaignId.value = parseLocateId(
    (opts as Record<string, string | undefined> | undefined)?.campaignId
  );
  // #ifdef MP-WEIXIN
  if (typeof uni.showShareMenu === 'function') {
    uni.showShareMenu({ menus: ['shareAppMessage', 'shareTimeline'], fail: () => {} });
  }
  // #endif
});
/** P3-6：广告横幅曝光上报实例内去重（服务端另有 60s 窗口） */
const impressedAds = new Set<string>();

function reportAdEvent(b: MarketingBannerDto, eventType: 'IMPRESSION' | 'CLICK') {
  if (!b.adCampaignId || !b.assetId) return;
  const key = eventType + ':' + b.adCampaignId + ':' + b.assetId;
  if (impressedAds.has(key)) return;
  impressedAds.add(key);
  consumerApi.marketingAdEvent(b.adCampaignId, b.assetId, eventType).catch(() => {
    // 上报失败（如游客态 401）不得烧掉去重键：登录后下一次曝光/点击应能补报。
    impressedAds.delete(key);
  });
}

function onBannerTap(b: MarketingBannerDto) {
  reportAdEvent(b, 'CLICK');
  openPath(b.ctaPath);
}
const campaigns = ref<MarketingCampaignDto[]>([]);
const loadError = ref('');
const couponCount = ref<number | null>(null);
const authed = ref(false);
const loading = ref(false);
// 按活动 id 分别上锁：跨券连点互不冲锁、互不解锁（单槽 claimingId 会双发）
const claimingIds = reactive(new Set<number>());

const couponEntrySub = computed(() =>
  authed.value && couponCount.value != null
    ? `${couponCount.value} 张可用 · 结算时自动选用最优券抵扣`
    : authed.value
      ? '查看可用优惠券 · 结算时自动选用最优券抵扣'
      : '登录后查看可用优惠券 · 结算时自动选用最优券'
);

/**
 * 🔴 2026-12-10 审查 P3：代际守卫。
 * 原先 `onShow(() => load())` 无守卫：快速切页时旧响应可以覆盖新结果（活动/横幅错位），
 * 与 coupons / orders / messages 的口径不一致。声明必须先于 onShow 注册（TDZ 同科）。
 */
let loadSeq = 0;

onShow(() => load());

onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));

async function load() {
  const seq = ++loadSeq;
  if (!campaigns.value.length && !banners.value.length) loading.value = true;
  loadError.value = '';
  authed.value = isConsumerLoggedIn();
  try {
    const [b, c] = await Promise.all([
      consumerApi.marketingBanners(),
      consumerApi.marketingCampaigns()
    ]);
    if (seq !== loadSeq) return;
    banners.value = b?.length
      ? b
      : [
          {
            id: 0,
            // 无横幅时的兜底卡不得承诺不存在的满减/新客礼，只作活动/券包入口。
            title: '热门活动',
            subtitle: '查看进行中活动与我的优惠券',
            tone: 'mint',
            emoji: '惠',
            ctaPath: '/pages/coupons/coupons'
          }
        ];
    // P3-6：广告横幅曝光留痕（fire-and-forget，失败不打扰）
    banners.value.forEach((banner) => reportAdEvent(banner, 'IMPRESSION'));
    // POINTS 已下线，兜底过滤（后端也会过滤）
    campaigns.value = (c || []).filter((x) => String(x.type || '').toUpperCase() !== 'POINTS');
    locateFound.value =
      !!locateCampaignId.value && campaigns.value.some((x) => x.id === locateCampaignId.value);
    if (locateFound.value) scrollToLocateAnchor('locate-campaign');
    if (authed.value) {
      try {
        const rawCount = await consumerApi.couponCount();
        if (seq !== loadSeq) return;
        // 缺失/非法/负数是未知（null），不得假报 0 张可用（与会员页同口径）
        const countNum = rawCount == null ? null : Number(rawCount);
        couponCount.value =
          countNum != null && Number.isFinite(countNum) && countNum >= 0 ? countNum : null;
      } catch {
        if (seq !== loadSeq) return;
        couponCount.value = null;
      }
    } else {
      couponCount.value = null;
    }
  } catch (e) {
    if (seq !== loadSeq) return;
    if (!campaigns.value.length) {
      banners.value = [];
      campaigns.value = [];
      loadError.value = e instanceof Error ? e.message : '加载失败';
    }
    showLongError(e, '加载失败');
  } finally {
    // 迟到的旧请求不得把新请求的 loading 提前关掉
    if (seq === loadSeq) loading.value = false;
  }
}

function openPath(path?: string) {
  // 校验与跳转统一收敛到 campaign-path（审计 M3，与 marketing-ad-banner 同口径）
  if (path && !isSafeCampaignPath(path)) {
    showError('活动链接无效');
    return;
  }
  openCampaignPath(path);
}

function displayCta(c: MarketingCampaignDto) {
  if (c.claimed) return c.ctaLabel || '查看券包';
  if (c.claimable === false) return c.ctaLabel || '暂不可领';
  return c.ctaLabel || '立即领取';
}

function claimIntentKey(activityId: number): string {
  const storageKey = 'campaign_claim_intent:' + activityId;
  try {
    const saved = String(uni.getStorageSync(storageKey) || '');
    if (/^[A-Za-z0-9_-]{8,32}$/.test(saved)) return saved;
    const fresh = Date.now().toString(36) + Math.random().toString(36).slice(2, 14);
    uni.setStorageSync(storageKey, fresh);
    return fresh;
  } catch {
    return Date.now().toString(36) + Math.random().toString(36).slice(2, 14);
  }
}
function clearClaimIntent(activityId: number) {
  try {
    uni.removeStorageSync('campaign_claim_intent:' + activityId);
  } catch {
    /* ignore */
  }
}

async function onCampaignClick(c: MarketingCampaignDto) {
  if (!c?.id) return;
  if (String(c.type || '').toUpperCase() === 'POINTS') {
    showError('该活动类型已下线');
    return;
  }
  if (c.claimed || c.claimable === false) {
    openPath(c.ctaPath || '/pages/coupons/coupons');
    return;
  }
  // 同步上锁必须在任何 await 之前，且按活动 id 分别上锁：
  // 单槽锁会被跨券连点覆盖、先完成者的 finally 又无条件解锁，双发领券。
  if (!tryAcquireClaimLock(claimingIds, c.id)) return;
  try {
    const redirect =
      '/pages/marketing/index' +
      (locateCampaignId.value ? `?campaignId=${locateCampaignId.value}` : '');
    if (!(await requireConsumerAuth('领取活动需先完成登录', redirect))) return;
    const coupon = await consumerApi.claimCampaign(c.id, claimIntentKey(c.id));
    clearClaimIntent(c.id);
    const name = coupon?.couponName || '优惠券';
    showSuccess(`已领取 ${name}`);
    c.claimed = true;
    c.claimable = false;
    c.ctaLabel = '查看券包';
    try {
      couponCount.value = await consumerApi.couponCount();
    } catch {
      /* keep previous count */
    }
    // A10 快赢（2026-12-24）：领券成功留在当前页提示，不强制跳券包；
    // 按钮已变「查看券包」，想看的人自己点。
  } catch (e) {
    const status = (e as { status?: unknown } | null)?.status;
    if (typeof status === 'number' && status >= 400 && status < 500) {
      clearClaimIntent(c.id);
    }
    const msg = e instanceof Error ? e.message : '领取失败';
    showError(msg);
    if (String(msg).includes('已领取')) {
      // A10：已领取同样不强制跳券包，留在当前页（按钮变「查看券包」供自愿点）
      c.claimed = true;
      c.claimable = false;
      c.ctaLabel = '查看券包';
    }
  } finally {
    // 只释放自己这张券的锁，不影响其它在途领取
    releaseClaimLock(claimingIds, c.id);
  }
}

function goCoupons() {
  uni.navigateTo({ url: '/pages/coupons/coupons' });
}
function goShop() {
  uni.switchTab({ url: '/pages/index/index' });
}

function formatRange(start?: string, end?: string) {
  // F-11：后端是 Instant（带 Z 的 UTC），不能按字符串截取日期段；统一走东八区墙钟。
  const s = start ? formatDateShort(start, '') : '';
  const e = end ? formatDateShort(end, '') : '';
  if (!s && !e) return '长期有效';
  if (!s) return `${e} 前有效`;
  if (!e) return `${s} 起`;
  return `${s} - ${e}`;
}

function remainText(end?: string) {
  if (!end) return '';
  const t = new Date(end).getTime();
  if (!Number.isFinite(t)) return '';
  const diff = t - Date.now();
  // 已过 endTime（含客户端时钟小幅偏差）显示「已结束」，不能落进「即将结束」分支（审计 L7）
  if (diff <= 0) return '已结束';
  if (shanghaiDateKey(end) === shanghaiDateKey(new Date())) return '今日截止';
  const days = Math.ceil(diff / (24 * 60 * 60 * 1000));
  if (days <= 7) return `剩 ${days} 天`;
  return '';
}
</script>

<style scoped>
.page {
  height: 100%;
  min-height: 100%;
  padding: 0;
  background: var(--card-bg);
  box-sizing: border-box;
  overflow: hidden;
  display: flex;
  flex-direction: column;
}
/* #ifdef MP-ALIPAY */
/* 支付宝端 page 高度不参与百分比链（index 购物页 2026-12-08 真测实锤同因）：
   根节点 height:100% 撑不满 ⇒ .page-scroll（flex:1 + height:0）塌成 0 高。
   显式 100vh 撑满视口；#ifdef 只影响支付宝端，微信端零改动。 */
.page {
  height: 100vh;
  min-height: 100vh;
}
/* #endif */
.page-scroll {
  flex: 1 1 0;
  height: 0;
  min-height: 0;
  width: 100%;
  overflow-x: hidden;
  overflow-y: auto;
  -webkit-overflow-scrolling: touch;
  overscroll-behavior: contain;
  scrollbar-width: none;
}
.page-scroll::-webkit-scrollbar {
  width: 0;
  height: 0;
  display: none;
}
.page-body {
  /* 唯一水平边距：banner / 入口卡 / 底部操作同宽（勿用 CSS 变量，旧基础库可能整段 padding 失效） */
  padding: 20rpx var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
  width: 100%;
}
.banner {
  height: 280rpx;
  margin: 0 0 20rpx;
  width: 100%;
  max-width: 100%;
  box-sizing: border-box;
}
.banner-card {
  width: 100%;
  height: 100%;
  /* 2026-12-14 热区可证：height:% 判据不认，补 min-height */
  min-height: 88rpx;
  margin: 0;
  padding: 36rpx 28rpx;
  border-radius: var(--radius-card);
  display: flex;
  justify-content: space-between;
  align-items: center;
  color: var(--white);
  background: linear-gradient(135deg, var(--brand-deep), var(--brand));
  box-sizing: border-box;
}
.banner-card--media {
  position: relative;
  padding: 0;
  overflow: hidden;
  background: var(--brand-deep);
}
.banner-media {
  position: absolute;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  width: 100%;
  height: 100%;
}
.banner-scrim {
  position: absolute;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  background: linear-gradient(180deg, rgba(0, 0, 0, 0) 40%, rgba(17, 24, 39, 0.55) 100%);
}
.banner-card--media .banner-copy {
  position: absolute;
  left: 28rpx;
  right: 28rpx;
  bottom: 24rpx;
}
.banner-card.tone-amber {
  background: linear-gradient(135deg, var(--warning), var(--warning));
}
.banner-card.tone-sky {
  background: linear-gradient(135deg, #0c4a6e, var(--info));
}
.banner-card.tone-rose {
  background: linear-gradient(135deg, var(--accent-rose), var(--accent-rose));
}
.banner-card.tone-mint {
  background: linear-gradient(135deg, var(--brand-deep), var(--success));
}
.banner-title {
  display: block;
  font-size: var(--font-size-h2);
  font-weight: 800;
}
.banner-sub {
  display: block;
  margin-top: 10rpx;
  font-size: var(--font-size-caption);
  opacity: 0.9;
  max-width: 420rpx;
}
.banner-cta {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-top: 22rpx;
  padding: var(--gap-xs) 18rpx;
  min-height: 48rpx;
  border-radius: var(--radius-pill);
  background: rgba(255, 255, 255, 0.2);
  font-size: var(--font-size-sm);
}
.banner-mark {
  width: 96rpx;
  height: 96rpx;
  border-radius: var(--radius-card);
  background: rgba(17, 94, 89, 0.55);
  border: 2rpx solid rgba(255, 255, 255, 0.28);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: var(--font-size-h2);
  font-weight: 800;
  color: var(--white);
}

.entry {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 28rpx var(--page-gutter);
  margin: 0 0 var(--gap-sm);
  border-radius: var(--radius-card);
  background: var(--card-bg);
  box-shadow: 0 6rpx 18rpx rgba(15, 23, 42, 0.04);
  box-sizing: border-box;
  /* 2026-12-14 热区可证（整条可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  width: 100%;
  max-width: 100%;
}
.entry.mint {
  background: linear-gradient(90deg, var(--white), var(--brand-soft));
  border: 1rpx solid var(--brand-soft);
}
.entry-title {
  display: block;
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--text-primary);
}
.entry-sub {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.entry-arrow {
  color: var(--text-subtle);
  flex-shrink: 0;
  width: 0.55em;
  height: 0.55em;
  font-size: var(--font-size-lg);
}

.section-title {
  margin: 18rpx 0 14rpx;
  font-size: var(--font-size-lg);
  font-weight: 750;
  color: var(--text-primary);
}
.campaign {
  padding: 26rpx var(--page-gutter);
  margin-bottom: var(--gap-sm);
  border-radius: var(--radius-card);
  background: var(--card-bg);
  box-shadow: 0 6rpx 18rpx rgba(15, 23, 42, 0.04);
  /* 2026-12-14 热区可证（整卡可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.campaign.located {
  outline: 3rpx solid var(--brand);
  outline-offset: -3rpx;
}
.locate-miss {
  display: block;
  padding: var(--gap-sm) var(--page-gutter);
  color: var(--text-muted);
  font-size: var(--font-size-sm);
}
.campaign-badge {
  display: inline-flex;
  align-items: center;
  gap: 6rpx;
  padding: 6rpx 14rpx;
  border-radius: var(--radius-pill);
  font-size: var(--font-size-sm);
  color: var(--brand-deep);
  background: var(--brand-soft);
}
.campaign-badge.tone-amber {
  color: var(--warning);
  background: #f5e7dd;
}
.campaign-badge.tone-sky {
  color: #075985;
  background: var(--info-soft);
}
.campaign-badge.tone-rose {
  color: var(--accent-rose);
  background: var(--danger-soft);
}
.campaign-title {
  display: block;
  margin-top: 14rpx;
  font-size: var(--font-size-xl);
  font-weight: 750;
  color: var(--text-primary);
}
.campaign-desc {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  line-height: 1.5;
}
.campaign-foot {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-top: 18rpx;
  gap: var(--gap-sm);
}
.campaign-time-wrap {
  display: flex;
  flex-direction: column;
  gap: 4rpx;
  min-width: 0;
}
.campaign-time {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.campaign-remain {
  font-size: var(--font-size-xs);
  color: var(--warning);
  font-weight: 600;
}
.campaign-cta {
  font-size: var(--font-size-caption);
  color: var(--brand);
  font-weight: 700;
}
.campaign-cta.muted {
  color: var(--text-subtle);
}
.empty {
  text-align: center;
  padding: 60rpx 0;
  color: var(--text-subtle);
}
.market-empty {
  width: 100%;
  max-width: 100%;
  box-sizing: border-box;
}
.market-actions {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  width: 100%;
  max-width: 100%;
  box-sizing: border-box;
  margin-top: var(--gap-xs);
}
/* 按钮间距落在块级 view 上：页面 scoped 样式无法进入 app-button 组件内部，
   原先的 `.market-actions .app-btn + .app-btn { margin-top }` 是死规则（真机两按钮贴死实锤）。
   通栏/高度由 AppButton 自身 block 默认值统一（微信 88rpx 触控）。 */
.market-btn-second {
  margin-top: var(--gap-md);
}
</style>
