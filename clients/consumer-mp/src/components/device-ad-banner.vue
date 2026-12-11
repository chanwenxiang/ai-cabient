<template>
  <!--
    首页推广位（S1）。

    两种来源按优先级**择一**渲染（同一时刻只会出现一种，不叠加）：
      1. 该柜有生效中的投放计划 ⇒ 自有素材轮播（我们自己的活动/推广，曝光/完播/点击上报）；
      2. 否则腾讯流量主广告（微信原生组件，开关 + 广告单元 ID 齐备时）；
      3. 两者都没有 ⇒ 整块不渲染（不渲染占位图：占位不是广告、不下发计量，留空更干净）。

    优先级本身由 `resolvePromoSlot()` 单点决定（纯函数、有单测），模板只做分支渲染。

    ⚠️ 命名沿用 `device-ad-banner`：它确实是一个绑定柜机的横幅位。语义上已从「广告位」
    拓宽为「推广位」（自有 + 腾讯两种来源），改名会污染本批 diff，故只在注释里更正。
  -->
  <view v-if="promoSource !== 'none'" class="ad-banner" data-testid="device-ad-banner">
    <swiper
      v-if="promoSource === 'self'"
      class="ad-swiper"
      circular
      :autoplay="items.length > 1"
      :interval="slideMs"
      :duration="400"
      @change="onSwiperChange"
    >
      <swiper-item v-for="(item, idx) in items" :key="item.assetId + '-' + idx">
        <image
          v-if="isImage(item)"
          class="ad-media"
          mode="aspectFill"
          :src="mediaSrc(item)"
          :alt="item.title || '推广内容'"
          role="button"
          :aria-label="item.title || '查看详情'"
          @click="onClick(item)"
        />
        <video
          v-else-if="isVideo(item)"
          class="ad-media"
          :src="mediaSrc(item)"
          :controls="false"
          :autoplay="idx === currentIndex"
          :muted="true"
          :show-center-play-btn="false"
          object-fit="cover"
          @click="onClick(item)"
        />
        <view v-else role="button" aria-label="查看详情" class="ad-fallback" @click="onClick(item)">
          <text class="ad-fallback-title">{{ item.title || '推广内容' }}</text>
        </view>
      </swiper-item>
    </swiper>
    <!--
      第二优先级：腾讯流量主广告（微信原生广告组件，`consumer.wx_ad.*`）。
      只在「本柜没有自有投放 + 开关开 + 填了广告单元 ID」时渲染；组件内部再按平台能力收敛。
    -->
    <!-- #ifndef MP-ALIPAY -->
    <WxAdSlot v-else-if="promoSource === 'wxAd'" :unit-id="adUnitId" />
    <!-- #endif -->
    <text v-if="campaignName" class="ad-caption">{{ campaignName }}</text>
  </view>
</template>

<script setup lang="ts">
import { computed, onBeforeUnmount, ref, watch } from 'vue';
import { onHide, onPageHide, onPageShow } from '@dcloudio/uni-app';
import { API_BASE_URL } from '@/config/api';
import { consumerApi, isConsumerLoggedIn, onConsumerSessionReady } from '@/utils/consumer-api';
import { wxAdEnabled, wxAdUnitId } from '@/utils/feature-flags';
import { resolvePromoSlot } from '@/utils/promo-slot';
// #ifndef MP-ALIPAY
import WxAdSlot from '@/components/wx-ad-slot.vue';
// #endif
import type { ScreenContentItemDto } from '@aicabinet/shared-types';

const props = defineProps<{
  deviceId: string;
}>();

/**
 * 腾讯流量主广告位的两个配置值（`consumer.wx_ad.*`）。
 *
 * 🔴 二者都是**配置**（进程内缓存），不是运行时状态，故 setup 时取一次即可：
 * 首页是在 `loadConsumerConfig()` 里 `seedConsumerFlags()` 之后才把
 * `adBannerVisible` 置 true 的，本组件只在那一刻之后挂载 ⇒ 不存在「读到空缓存」的窗口。
 *
 * ⚠️ 开关开**不等于**可渲染：必须同时有广告单元 ID（空 unit-id 会触发组件报错）。
 */
const adUnitId = wxAdUnitId();
// 腾讯流量主广告是微信原生能力：支付宝端恒不可用，避免 promoSource 命中 'wxAd'
// 后渲染一块空占位（2026-12-09 复审：wx-ad-slot 曾被原样打进 mp-alipay 产物）。
// 用 let + 条件编译赋值（与 login.vue 的 isMpAlipay 同写法，vue-tsc 不报重复声明）。
let wxAdAvailable = false;
// #ifndef MP-ALIPAY
wxAdAvailable = wxAdEnabled() && adUnitId !== '';
// #endif

const campaignId = ref<number | null>(null);
const campaignName = ref('');
const items = ref<ScreenContentItemDto[]>([]);
const currentIndex = ref(0);
const completeTimers = new Map<number, ReturnType<typeof setTimeout>>();
const impressed = new Set<number>();
/**
 * 已上报 COMPLETE 的素材（2026-12-10 §18 观察 / §19 修复）。
 *
 * 🔴 为什么必须有：定时器触发后 `completeTimers.delete(assetId)` 即失忆，而 `onSwiperChange`
 * 与 `handleAdPageShow` 都会为当前素材重挂表 ⇒ 同一素材可多次上报 COMPLETE。服务端
 * `AdPlayEventDeduplicator` 窗口只有 60s，60s 外的重复照单全收 ⇒ 完播率/ROI 虚高
 * （服务端注释自陈 `ad_play_event` 是 ROI 唯一数据来源）。
 */
const completed = new Set<number>();

/** 本槽位当前该渲染哪一种来源（规则与判据都在 `@/utils/promo-slot`）。 */
const promoSource = computed(() =>
  resolvePromoSlot({
    hasOwnContent: items.value.length > 0,
    wxAdAvailable
  })
);

const slideMs = computed(() => {
  const cur = items.value[currentIndex.value];
  const sec = cur?.durationSeconds && cur.durationSeconds > 0 ? cur.durationSeconds : 8;
  return Math.min(30_000, Math.max(3_000, sec * 1000));
});

function isImage(item: ScreenContentItemDto) {
  return String(item.assetType || '').toUpperCase() === 'IMAGE';
}

function isVideo(item: ScreenContentItemDto) {
  return String(item.assetType || '').toUpperCase() === 'VIDEO';
}

function mediaSrc(item: ScreenContentItemDto) {
  const raw = (item.playUrl || item.storageUri || '').trim();
  if (!raw) return '';
  if (raw.startsWith('http://') || raw.startsWith('https://')) return raw;
  const base = API_BASE_URL.replace(/\/$/, '');
  return raw.startsWith('/') ? base + raw : `${base}/${raw}`;
}

// R11-C-N2（R3-C-R3-2 同款存量收口）：load 必须带请求时点守卫——切柜后旧 deviceId
// 的响应晚到不得覆盖新柜内容；声明先于 immediate watch（setup 期同步执行，TDZ 同科）。
let adLoadSeq = 0;

async function load() {
  const seq = ++adLoadSeq;
  const id = (props.deviceId || '').trim();
  if (!id) {
    reset();
    return;
  }
  // 🔴 未登录不拉：`/api/v2/**` 默认拒绝，screen-content 不在公开白名单，游客态拉必 401。
  // 与打点不同，投放清单是**有时效的内容快照**，攒下来补发没有意义 ——
  // 正解是等静默登录成功后重拉一次（onConsumerSessionReady 广播，见 consumer-api）。
  // 旧写法游客态也拉，结果是每次扫码进柜先吃一个 401 再静默 reset（控制台红字）。
  if (!isConsumerLoggedIn()) {
    reset();
    watchSessionReady();
    return;
  }
  try {
    const data = await consumerApi.screenContent(id);
    if (seq !== adLoadSeq) return;
    campaignId.value = data?.campaignId ?? null;
    campaignName.value = data?.campaignName || '';
    items.value = Array.isArray(data?.items) ? data.items : [];
    currentIndex.value = 0;
    impressed.clear();
    completed.clear();
    clearCompleteTimers();
    if (items.value.length) {
      void reportImpression(items.value[0]);
      scheduleComplete(items.value[0]);
    }
  } catch {
    if (seq !== adLoadSeq) return;
    reset();
  }
}

/** 登录就绪后的重拉（一次性）：游客态挂载的组件靠这一条把投放内容补上。 */
let offSessionReady: (() => void) | null = null;
function watchSessionReady() {
  if (offSessionReady) return;
  offSessionReady = onConsumerSessionReady(() => {
    offSessionReady = null;
    void load();
  });
}

function reset() {
  campaignId.value = null;
  campaignName.value = '';
  items.value = [];
  currentIndex.value = 0;
  impressed.clear();
  completed.clear();
  clearCompleteTimers();
}

function clearCompleteTimers() {
  for (const t of completeTimers.values()) clearTimeout(t);
  completeTimers.clear();
}

/**
 * 清掉「除 keepAssetId 之外」的挂起完播表（2026-12-10 §18 观察 / §19 修复）。
 *
 * 手动提前滑走时，上一张的定时器原本照常触发 ⇒ 未看满时长也计完播。
 * 切走即放弃：只保留当前展示那一张的表。
 */
function clearCompleteTimersExcept(keepAssetId?: number) {
  for (const [assetId, t] of completeTimers) {
    if (assetId === keepAssetId) continue;
    clearTimeout(t);
    completeTimers.delete(assetId);
  }
}

function onSwiperChange(e: { detail?: { current?: number } }) {
  const idx = Number(e?.detail?.current ?? 0);
  currentIndex.value = Number.isFinite(idx) ? idx : 0;
  const item = items.value[currentIndex.value];
  if (!item) return;
  // 切走即放弃上一张的挂起完播表（未看满时长不计完播）
  clearCompleteTimersExcept(item.assetId);
  void reportImpression(item);
  scheduleComplete(item);
}

async function reportImpression(item: ScreenContentItemDto) {
  if (!campaignId.value || !item?.assetId || impressed.has(item.assetId)) return;
  impressed.add(item.assetId);
  try {
    await consumerApi.reportAdPlay(props.deviceId, {
      campaignId: campaignId.value,
      assetId: item.assetId,
      eventType: 'IMPRESSION'
    });
  } catch {
    /* 曝光失败不打断开门 */
  }
}

function scheduleComplete(item: ScreenContentItemDto) {
  if (!campaignId.value || !item?.assetId) return;
  if (completeTimers.has(item.assetId)) return;
  // 已上报过 COMPLETE 的素材不再重挂表（回前台 / 来回滑动都不重复计完播）
  if (completed.has(item.assetId)) return;
  const waitMs = Math.min(30_000, Math.max(1_500, (item.durationSeconds || 8) * 1000));
  const timer = setTimeout(() => {
    completeTimers.delete(item.assetId);
    completed.add(item.assetId);
    void consumerApi
      .reportAdPlay(props.deviceId, {
        campaignId: campaignId.value!,
        assetId: item.assetId,
        eventType: 'COMPLETE'
      })
      .catch(() => undefined);
  }, waitMs);
  completeTimers.set(item.assetId, timer);
}

async function onClick(item: ScreenContentItemDto) {
  if (!campaignId.value || !item?.assetId) return;
  try {
    await consumerApi.reportAdPlay(props.deviceId, {
      campaignId: campaignId.value,
      assetId: item.assetId,
      eventType: 'CLICK'
    });
  } catch {
    /* ignore */
  }
}

watch(
  () => props.deviceId,
  () => {
    void load();
  },
  { immediate: true }
);

// 🔴 组件实例里页面级 onHide 在 mp-weixin 端**不触发**（同 use-auto-refresh 实测结论：
// uni 运行时把组件的 pageLifetimes 映射成 onPageShow/onPageHide，组件内注册的
// onHide/onShow 永不被调用）。两套钩子都要注册，缺一即静默失效——
// 只写 onHide 的话微信端切后台后挂起的 COMPLETE 定时器照常上报，完播率虚高。
// 曝光被中断即不算「完成」：清掉挂起定时器；回前台后给当前展示的那一张
// 重新挂表——swiper 不滑动、deviceId 不变时 onSwiperChange/load 都不会触发，
// 不补这一下，回前台后当前素材看再久也不计完播。
function handleAdPageHide() {
  clearCompleteTimers();
}
function handleAdPageShow() {
  const item = items.value[currentIndex.value];
  if (item) scheduleComplete(item);
}
onHide(handleAdPageHide);
onPageHide(handleAdPageHide);
onPageShow(handleAdPageShow);

onBeforeUnmount(() => {
  offSessionReady?.();
  offSessionReady = null;
  clearCompleteTimers();
});
</script>

<style scoped>
.ad-banner {
  margin: 12rpx var(--page-gutter) 0;
  border-radius: var(--radius-panel);
  overflow: hidden;
  background: var(--color-border-subtle);
}
.ad-swiper {
  height: 220rpx;
  width: 100%;
}
.ad-media {
  width: 100%;
  height: 220rpx;
  display: block;
}

.ad-fallback {
  width: 100%;
  height: 220rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  background: linear-gradient(135deg, #e8eef5, var(--surface-muted));
}
.ad-fallback-title {
  font-size: var(--font-size-md);
  color: var(--text-muted);
}
.ad-caption {
  display: block;
  padding: var(--gap-xs) var(--gap-sm) 12rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
</style>
