<template>
  <view class="page">
    <app-nav-bar title="新手引导" home-url="/pages/home/home" />
    <view class="page-body">
      <view class="card">
        <text class="section-title">首次任务清单</text>
        <text class="section-sub"
          >已完成 {{ progress.done }}/{{ progress.total }} ·
          完成状态按真实业务记录判定，接口取不到时显示未完成</text
        >
        <view class="bar-track"><view class="bar-fill" :style="progressStyle" /></view>
        <text v-if="loading" class="meta">正在核对完成状态…</text>
        <text v-else-if="unknownCount" class="meta warn"
          >有 {{ unknownCount }} 项状态暂时取不到（网络或权限），先按未完成展示，可下拉重试。</text
        >
      </view>
      <view class="card">
        <view
          v-for="t in tasks"
          :key="t.key"
          class="task-row"
          role="button"
          :aria-label="t.title"
          @click="goTask(t)"
        >
          <view class="check" :class="{ on: t.done }">{{ t.done ? '✓' : '' }}</view>
          <view class="task-main">
            <text class="task-title" :class="{ done: t.done }">{{ t.title }}</text>
            <text class="meta">{{ t.desc }}</text>
            <text class="meta hint">{{ t.done ? '已完成 · ' : '' }}{{ t.doneHint }}</text>
          </view>
          <text class="task-go app-link-chevron">{{ t.done ? '查看' : '去完成' }}</text>
        </view>
      </view>
      <view class="card">
        <text class="section-title">常见问题</text>
        <view v-for="(f, i) in faqs" :key="f.q" class="faq-row">
          <view class="faq-head" role="button" :aria-label="f.q" @click="toggleFaq(i)">
            <text class="faq-q">{{ f.q }}</text>
            <text class="faq-arrow">{{ openFaq === i ? '收起' : '展开' }}</text>
          </view>
          <text v-if="openFaq === i" class="meta faq-a">{{ f.a }}</text>
        </view>
      </view>
      <view class="card">
        <text class="section-title">经营教程入口</text>
        <view
          class="link-row"
          role="button"
          aria-label="经营分析"
          @click="go('/pages/business/business')"
        >
          <text>经营分析：看毛利、畅销慢销与 AI 洞察</text
          ><text class="app-link-chevron">进入</text>
        </view>
        <view
          class="link-row"
          role="button"
          aria-label="柜间对比"
          @click="go('/pages/cabinet-compare/cabinet-compare')"
        >
          <text>柜间对比：多柜收入/毛利/订单排名</text><text class="app-link-chevron">进入</text>
        </view>
        <view
          class="link-row"
          role="button"
          aria-label="点位定价"
          @click="go('/pages/pricing/pricing')"
        >
          <text>点位定价：成本、毛利率与改价预览</text><text class="app-link-chevron">进入</text>
        </view>
        <view
          class="link-row"
          role="button"
          aria-label="通知公告"
          @click="go('/pages/announcements/announcements')"
        >
          <text>通知公告：平台维护与规则通知</text><text class="app-link-chevron">进入</text>
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { getMerchantUserId, hasPerm, isMerchantLoggedIn, merchantApi } from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import {
  buildOnboardingTasks,
  onboardingProgress,
  ONBOARDING_PROGRESS_KEY,
  ONBOARDING_SETTLEMENT_VISITED_KEY,
  onboardingAccountKey,
  type OnboardingSignals,
  type OnboardingTask
} from '@/utils/pricing-insight';

/**
 * 第六轮路B新手引导：完成判定只认真实信号（绑定状态/柜机在线/调价历史/备货记录），
 * 「看对账」服务端无查看信号，用本机记录并在页面明示。接口失败/无权限=未知，按未完成展示。
 */
const { me, refresh: refreshMe } = useMerchantMe();
const loading = ref(true);
const unknownCount = ref(0);
const tasks = ref<OnboardingTask[]>(buildOnboardingTasks({}));
const progress = computed(() => onboardingProgress(tasks.value));
const progressStyle = computed(
  () => `width: ${progress.value.total ? (progress.value.done / progress.value.total) * 100 : 0}%`
);
const openFaq = ref(-1);
const faqs = [
  {
    q: '改价后为什么毛利率变红了？',
    a: '定价页按「售价 − 每支成本」算毛利率：≤0 标红亏本、<15% 标黄低毛利。只警示不拦截，清仓/引流价仍可保存；成本未录的商品先在后台商品档案补采购成本。'
  },
  {
    q: '覆盖天数怎么算？滞销是什么意思？',
    a: '覆盖 = 在架库存 ÷ 日均销量（按有销量日估算）。有货但近14天无销量标滞销；覆盖超过保质期标红，说明按当前速度卖完前会先过期，建议降价清仓或减少补货。'
  },
  {
    q: '备货单和补货任务有什么区别？',
    a: '备货单是出发前照单领货的清单；补货任务是到柜后的开门/上架操作。先生成备货单领货，再到柜完成补货任务。'
  },
  {
    q: '经营分析毛利和账单金额为什么对不上？',
    a: '经营分析毛利 = 营收 − 商品成本，不含退款与流量费；账单/结算含退款、流量费等扣项。两页口径不同，不是错账，明细看结算对账。'
  },
  {
    q: '收不到缺货/临期提醒怎么办？',
    a: '先在「微信提醒」绑定并开启对应提醒类型；订阅消息需要每次授权，绑定后仍收不到时重新绑定一次，并检查微信通知权限。'
  }
];
function toggleFaq(i: number) {
  openFaq.value = openFaq.value === i ? -1 : i;
}
function go(url: string) {
  uni.navigateTo({ url });
}
function accountKey(base: string): string {
  return onboardingAccountKey(base, getMerchantUserId());
}
function goTask(t: OnboardingTask) {
  if (t.key === 'settlement') {
    try {
      const key = accountKey(ONBOARDING_SETTLEMENT_VISITED_KEY);
      if (key) uni.setStorageSync(key, '1');
      uni.removeStorageSync(ONBOARDING_SETTLEMENT_VISITED_KEY);
    } catch {
      /* 存储失败不阻塞跳转，下次进来仍可点 */
    }
  }
  if (t.tab) uni.switchTab({ url: t.url });
  else uni.navigateTo({ url: t.url });
}
async function settle<T>(p: Promise<T>): Promise<T | null> {
  try {
    return await p;
  } catch {
    unknownCount.value++;
    return null;
  }
}
async function load() {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  loading.value = true;
  unknownCount.value = 0;
  try {
    try {
      await refreshMe();
    } catch {
      seedMerchantMeDisplayCache(me);
    }
    const signals: OnboardingSignals = {};
    const jobs: Promise<void>[] = [];
    jobs.push(
      (async () => {
        const [prefs, official] = await Promise.all([
          settle(merchantApi.notifyPrefs()),
          settle(merchantApi.notifyOfficialAccountStatus())
        ]);
        if (prefs || official) signals.notifyBound = !!(prefs?.wxBound || official?.bound);
      })()
    );
    if (hasPerm(me.value, 'merchant:devices:list')) {
      jobs.push(
        (async () => {
          const devices = await settle(merchantApi.devices());
          if (devices) {
            signals.deviceCount = devices.length;
            signals.onlineDeviceCount = devices.filter(
              (d) => String(d.onlineStatus || '').toUpperCase() === 'ONLINE'
            ).length;
          }
        })()
      );
    }
    if (hasPerm(me.value, 'merchant:pricing:view')) {
      jobs.push(
        (async () => {
          const history = await settle(merchantApi.pricingHistory());
          if (history) signals.pricingHistoryCount = history.length;
        })()
      );
    }
    jobs.push(
      (async () => {
        const prep = await settle(merchantApi.prepOrders());
        if (prep) signals.prepCount = prep.total ?? prep.items?.length ?? 0;
      })()
    );
    await Promise.all(jobs);
    try {
      const key = accountKey(ONBOARDING_SETTLEMENT_VISITED_KEY);
      signals.settlementVisited = !!key && uni.getStorageSync(key) === '1';
    } catch {
      signals.settlementVisited = false;
    }
    tasks.value = buildOnboardingTasks(signals);
    // 部分失败不覆盖进度缓存：未知项按未完成算出的进度会把已完成洗掉，
    // home 入口读到倒退进度。全部信号可知时才落盘（按账号隔离）。
    if (unknownCount.value === 0) {
      try {
        const key = accountKey(ONBOARDING_PROGRESS_KEY);
        if (key) {
          uni.setStorageSync(key, JSON.stringify(onboardingProgress(tasks.value)));
        }
        uni.removeStorageSync(ONBOARDING_PROGRESS_KEY);
      } catch {
        /* home 入口读不到缓存时仍显示入口，不影响本页 */
      }
    }
  } finally {
    loading.value = false;
  }
}
onShow(() => {
  void load();
});
onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));
</script>

<style scoped>
.page-body {
  padding: var(--gap-sm) 0 calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.card {
  margin: 0 var(--page-gutter) var(--gap-sm);
  padding: var(--gap-sm) var(--gap-lg);
  box-sizing: border-box;
}
.section-title {
  display: block;
  font-size: var(--font-size-lg);
  font-weight: 700;
}
.section-sub {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  line-height: 1.5;
}
.bar-track {
  margin-top: var(--gap-sm);
  height: 14rpx;
  border-radius: var(--radius-pill);
  background: var(--page-bg);
  overflow: hidden;
}
.bar-fill {
  height: 100%;
  border-radius: var(--radius-pill);
  background: var(--brand);
}
.meta {
  display: block;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
  margin-top: 4rpx;
  line-height: 1.5;
}
.warn {
  color: var(--color-warning);
}
.task-row {
  min-width: 88rpx;

  display: flex;
  align-items: flex-start;
  gap: var(--gap-sm);
  padding: var(--gap-sm) 0;
  border-top: 1rpx solid var(--color-border-subtle);
  min-height: 88rpx;
  box-sizing: border-box;
}
.task-row:first-child {
  border-top: none;
}
.check {
  flex-shrink: 0;
  width: 44rpx;
  height: 44rpx;
  border-radius: 50%;
  border: 2rpx solid var(--color-border);
  color: var(--white);
  font-size: 28rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  margin-top: 4rpx;
}
.check.on {
  background: var(--brand);
  border-color: var(--brand);
}
.task-main {
  flex: 1;
  min-width: 0;
}
.task-title {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 600;
}
.task-title.done {
  color: var(--text-muted);
}
.hint {
  color: var(--text-subtle);
}
.task-go {
  flex-shrink: 0;
  color: var(--brand);
  font-size: var(--font-size-sm);
  font-weight: 600;
  min-height: 88rpx;
  display: inline-flex;
  align-items: center;
}
.faq-row {
  padding: var(--gap-sm) 0;
  border-top: 1rpx solid var(--color-border-subtle);
}
.faq-row:first-of-type {
  border-top: none;
}
.faq-head {
  min-width: 88rpx;

  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--gap-sm);
  min-height: 88rpx;
}
.faq-q {
  flex: 1;
  font-size: var(--font-size-md);
  font-weight: 600;
}
.faq-arrow {
  flex-shrink: 0;
  color: var(--brand);
  font-size: var(--font-size-sm);
}
.faq-a {
  padding-bottom: var(--gap-xs);
}
.link-row {
  min-width: 88rpx;

  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--gap-sm);
  padding: var(--gap-sm) 0;
  border-top: 1rpx solid var(--color-border-subtle);
  min-height: 88rpx;
  box-sizing: border-box;
  font-size: var(--font-size-md);
}
</style>
