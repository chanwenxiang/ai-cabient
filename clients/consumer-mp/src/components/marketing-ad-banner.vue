<template>
  <!--
    P3-6：营销轮播位（无柜码上下文）。

    与设备绑定的 `device-ad-banner.vue`（切片 1，设备维度）互补：
    本组件消费 `GET /marketing/banners` 里带 `imageUrl` 的 MINI_PROGRAM 渠道广告，
    不依赖 deviceId —— Tab 首页 / 未扫柜场景也能出「自有投放」。

    🔴 fail-silent：无广告数据（或请求失败）⇒ 整块不渲染，不留占位空块。
    曝光/点击经 `POST /marketing/ads/{id}/events` 上报（须登录；服务端 60s 窗口去重），
    本组件再按 campaignId+assetId+事件类型做实例内去重，避免翻页重复上报。
  -->
  <view v-if="slides.length" class="mab" data-testid="marketing-ad-banner">
    <swiper
      class="mab-swiper"
      circular
      :autoplay="slides.length > 1"
      :interval="4200"
      indicator-dots
      indicator-active-color="var(--brand)"
      @change="onChange"
    >
      <swiper-item v-for="(s, i) in slides" :key="String(s.adCampaignId) + '-' + i">
        <view role="button" class="mab-card" @click="onTap(i)">
          <image class="mab-img" :src="thumbUrl(s.imageUrl, 400)" mode="aspectFill" />
          <view class="mab-scrim" aria-hidden="true" />
          <view class="mab-copy">
            <text class="mab-title">{{ s.title }}</text>
            <text v-if="s.ctaPath && isSafeCampaignPath(s.ctaPath)" class="mab-cta app-link-chevron"
              >查看详情</text
            >
          </view>
        </view>
      </swiper-item>
    </swiper>
  </view>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';
import { consumerApi, type MarketingBannerDto } from '@/utils/consumer-api';
import { isSafeCampaignPath, openCampaignPath } from '@/utils/campaign-path';
import { thumbUrl } from '@/utils/product-thumb';

/**
 * 设备上下文（可选）：有柜码时带上，让后端过滤 SPECIFIC 投放范围
 * （index.vue:53 v-else 分支传入；无柜码场景只出 ALL 范围广告）。
 */
const props = defineProps<{ deviceId?: string | null }>();
/** CB-082：把「本槽位是否有内容」交给首页决定是否回落到设备投放位（避免同屏双轮播）。 */
const emit = defineEmits<{ 'slot-visible': [boolean] }>();

const slides = ref<MarketingBannerDto[]>([]);
watch(slides, (v) => emit('slot-visible', v.length > 0), { immediate: true });
/** 实例内去重：campaignId+assetId+事件 各一次（服务端另有 60s 窗口兜底）。 */
const reported = new Set<string>();

// 🔴 组件级 onShow 在 mp-weixin 端永不触发（同 use-auto-refresh 实测结论），
// 曾经的 onShow(() => load()) 导致营销位在微信端静默永不加载。
// 改用 device-ad-banner.vue 同款 watch+immediate：挂载即拉一次，deviceId 变化重拉。
// R2-C5：原写法 `if (!slides.value.length) void load()` 只在「还没内容」时才拉 ——
// 首页 Tab 态先按无柜码拉到 ALL 投放内容后，扫码进柜（deviceId 有值）不会重拉，
// SPECIFIC 定向投放永远出不来。deviceId 变了就必须重算，无条件拉。
// R10：loadSeq 声明必须先于 immediate watch —— immediate 回调在 setup 期同步执行，
// 声明在后会撞 TDZ（CI e2e-h5 TC-QUAL-001 实证，messages.vue 同款第二处）。
let loadSeq = 0;

watch(
  () => props.deviceId,
  () => {
    void load();
  },
  { immediate: true }
);
async function load() {
  // R3-C-R3-2：无条件重拉必须配请求时点守卫 —— 弱网下旧 deviceId 的响应晚到不得覆盖新内容，
  // 失败也不得清掉「已展示的新内容」。
  const seq = ++loadSeq;
  try {
    const all = await consumerApi.marketingBanners(props.deviceId || undefined);
    if (seq !== loadSeq) return;
    slides.value = (all || []).filter((b) => !!b.imageUrl);
    // 2026-12-10 §18 观察 / §19 修复：原先对**全部** slides 上报 IMPRESSION，未展示的素材也计曝光
    // （与 device-ad-banner「只报当前张 + onChange 补报」口径不一致；服务端 60s 窗口只挡重复、
    // 不挡「首次就多报」）。改为只报首张，其余由 @change 补报。
    const first = slides.value[0];
    if (first) report(first, 'IMPRESSION');
  } catch {
    if (seq !== loadSeq) return;
    slides.value = []; // 营销位失败必须静默，不得打扰首页
  }
}

function onChange(e: { detail: { current: number } }) {
  const current = slides.value[e?.detail?.current];
  if (current) report(current, 'IMPRESSION');
}

function onTap(index: number) {
  const banner = slides.value[index];
  if (!banner?.ctaPath || !isSafeCampaignPath(banner.ctaPath)) return;
  report(banner, 'CLICK');
  openCampaignPath(banner.ctaPath);
}

function report(banner: MarketingBannerDto, eventType: 'IMPRESSION' | 'CLICK') {
  if (!banner.adCampaignId || !banner.assetId) return;
  const key = eventType + ':' + banner.adCampaignId + ':' + banner.assetId;
  if (reported.has(key)) return;
  reported.add(key);
  // 🔴 打点必须走 reportPlacementEvent（未登录先入队、静默登录成功后补发）：
  // 首屏挂载早于微信静默登录完成，直连端点必产 401（2026-11-11 实证，见 utils/placement-event-queue）。
  consumerApi.reportPlacementEvent({
    position: 'BANNER',
    campaignId: banner.adCampaignId,
    assetId: banner.assetId,
    eventType
  });
}
</script>

<style scoped>
.mab {
  width: 100%;
  /* 与顶部状态条留出呼吸位（用户 2026-11-01 反馈：轮播图顶到导航条上） */
  margin: 28rpx 0 20rpx;
}
.mab-swiper {
  height: 280rpx;
  width: 100%;
}
.mab-card {
  position: relative;
  width: 100%;
  height: 100%;
  /* 2026-12-14 热区可证：height:% 判据不认，补 min-height */
  min-height: 88rpx;
  border-radius: var(--radius-card);
  overflow: hidden;
}
.mab-img {
  position: absolute;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  width: 100%;
  height: 100%;
}
.mab-scrim {
  position: absolute;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  background: linear-gradient(180deg, rgba(0, 0, 0, 0) 40%, rgba(17, 24, 39, 0.55) 100%);
}
.mab-copy {
  position: absolute;
  left: 28rpx;
  right: 28rpx;
  bottom: 24rpx;
  display: flex;
  justify-content: space-between;
  align-items: center;
  color: var(--white);
}
.mab-title {
  font-size: var(--font-size-md);
  font-weight: var(--font-weight-semibold);
}
.mab-cta {
  font-size: var(--font-size-sm);
}
</style>
