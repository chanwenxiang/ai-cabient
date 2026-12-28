<template>
  <view class="page">
    <app-nav-bar title="会员中心" />
    <offline-pill />
    <!-- 2026-12-24 体验审查 S3：首载骨架，不再闪「普通会员 ¥0.00 0积分」假数据 -->
    <list-skeleton v-if="loading && !profile" :rows="3" label="会员" />
    <error-state
      v-if="loadError"
      compact
      :title="loadError"
      hint="会员数据可能不是最新"
      @retry="load"
    />
    <view
      v-if="profile"
      class="hero"
      :class="'lv-' + (profile?.levelCode || 'unknown').toLowerCase()"
    >
      <view class="hero-top">
        <view>
          <text class="hero-kicker">会员俱乐部</text>
          <!-- 等级名缺失≠普通会员：未知显 —，不替后端编档位 -->
          <text class="hero-level">{{ profile?.levelName || '—' }}</text>
        </view>
        <view class="spent-chip">
          <text class="spent-num">{{ spentText }}</text>
          <text class="spent-unit">累计消费</text>
        </view>
      </view>
      <!-- 档位未配置时 nextLevelName 也是 null，若照常渲染会谎称「已达最高等级」 -->
      <view v-if="levelsConfigured && progressKnown" class="progress-block">
        <view class="progress-track">
          <view class="progress-fill" :style="{ width: progressWidth }" />
        </view>
        <text class="progress-text">
          <text v-if="profile?.nextLevelName && profile.spentToNextLevel != null"
            >距{{ profile.nextLevelName }}还差约
            {{ formatYuan(profile.spentToNextLevel) }} 消费</text
          >
          <text v-else-if="profile?.nextLevelName">下一等级 {{ profile.nextLevelName }}</text>
          <text v-else-if="currentLevel">已达最高等级</text>
          <text v-else>等级进度以账户为准</text>
        </text>
      </view>
      <text v-if="levelsConfigured && !progressKnown" class="progress-text"
        >升级进度未统计{{
          profile?.nextLevelName ? ` · 下一等级 ${profile.nextLevelName}` : ''
        }}</text
      >
      <view role="button" class="points-chip" @click="goPoints">
        <view class="points-left">
          <text class="points-label">可用积分</text>
          <text class="points-value">{{ profile?.availablePoints ?? '—' }}</text>
        </view>
        <text class="points-action app-link-chevron">积分明细</text>
      </view>
      <view class="hero-meta">
        <text v-if="currentLevelRate" class="hero-meta-item"
          >积分倍率 ¥1 = {{ currentLevelRate }} 分</text
        >
        <text v-if="profile?.orderCount != null" class="hero-meta-item"
          >累计订单 {{ profile.orderCount }} 笔</text
        >
        <text v-if="profile?.totalPoints != null" class="hero-meta-item"
          >累计积分 {{ profile.totalPoints }}</text
        >
        <text v-if="profile?.createdAt" class="hero-meta-item"
          >入会 {{ shanghaiDateKey(profile.createdAt) }}</text
        >
        <text v-if="expireSoonCoupons > 0" class="hero-meta-item warn"
          >{{ expireSoonCoupons }} 张券即将过期{{ expireSoonTruncated ? '（可能更多）' : '' }}</text
        >
        <text v-else-if="expireSoonUnknown" class="hero-meta-item">即将过期券未统计</text>
      </view>
    </view>

    <!-- 重复入口收敛（2026-12-27）：只留会员相关入口；消息/订单/购物在「我的」与底部 Tab 已有。 -->
    <view v-if="profile" class="quick-grid">
      <view role="button" class="quick" @click="goRedeem">
        <image class="quick-mark" :src="menuIcon('coupons')" mode="aspectFit" />
        <text class="quick-title">积分兑换</text>
        <text class="quick-desc">积分换券</text>
      </view>
      <view role="button" class="quick" @click="goCoupons">
        <image class="quick-mark" :src="menuIcon('coupons')" mode="aspectFit" />
        <text class="quick-title">我的券</text>
        <text class="quick-desc">{{ couponCount == null ? '—' : `${couponCount} 张可用` }}</text>
      </view>
      <view role="button" class="quick" @click="goMarketing">
        <image class="quick-mark" :src="menuIcon('hot')" mode="aspectFit" />
        <text class="quick-title">热门活动</text>
        <text class="quick-desc">看看活动</text>
      </view>
    </view>

    <view v-if="benefits.length" class="section">
      <text class="section-title">会员权益</text>
      <view class="benefit-list">
        <view v-for="b in benefits" :key="b.title" class="benefit-row">
          <image class="benefit-mark" :src="menuIcon(b.mark)" mode="aspectFit" />
          <view class="benefit-copy">
            <text class="benefit-title">{{ b.title }}</text>
            <text class="benefit-desc">{{ b.desc }}</text>
          </view>
        </view>
      </view>
    </view>

    <view v-if="levelsConfigured" class="section">
      <text class="section-title">等级说明</text>
      <view
        v-for="lv in profile?.levels || []"
        :key="lv.levelCode"
        class="level-row"
        :class="{ on: lv.levelCode === profile?.levelCode }"
      >
        <view>
          <text class="level-name">{{ lv.levelName }}</text>
          <text class="level-range"
            >累计消费 {{ formatYuan(lv.minSpent) }} }}{{
              lv.maxSpent != null ? ' - ' + formatYuan(Number(lv.maxSpent)) : '+'
            }}</text
          >
          <text v-if="lv.pointsRate != null" class="level-rate"
            >积分倍率 ¥1 = {{ lv.pointsRate }} 分</text
          >
          <text v-if="Number(lv.minPoints ?? 0) > 0" class="level-rate"
            >累计积分满 {{ lv.minPoints }} 可达</text
          >
          <text v-if="Number(lv.priceDiscountPct || 0) > 0" class="level-rate"
            >会员价立减 {{ lv.priceDiscountPct }}%</text
          >
        </view>
        <text v-if="lv.levelCode === profile?.levelCode" class="level-badge">当前</text>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { showError } from '@/utils/notify';
import { onShow, onPullDownRefresh } from '@dcloudio/uni-app';
import OfflinePill from '@/components/offline-pill.vue';
import { fmtMoney, shanghaiDateKey } from '@aicabinet/shared-uni/format';
import { consumerApi, ensureConsumerAuth, type MemberProfileDto } from '@/utils/consumer-api';
import { menuIcon } from '@/utils/menu-icon';
import { softFallback } from '@/utils/soft-fallback';

const profile = ref<MemberProfileDto | null>(null);
const loading = ref(true);
const loadError = ref('');
const couponCount = ref<number | null>(null);
const expireSoonCoupons = ref(0);
const expireSoonUnknown = ref(false);
/** 券列表触顶 200 张且可用券更多时，到期数只是下限。 */
const expireSoonTruncated = ref(false);

const progressKnown = computed(
  () =>
    profile.value?.progressPercent != null && Number.isFinite(Number(profile.value.progressPercent))
);
const progressWidth = computed(() => {
  if (!progressKnown.value) return '0%';
  const pct = Math.min(100, Math.max(0, profile.value?.progressPercent || 0));
  // 进度极小（如 5.5/1000 ≈ 0.55%）时按真实百分比渲染肉眼不可见；给约 2% 的最小可见宽度
  // 让用户知道进度条存在，数值本身仍由下方文案如实展示，不夸大进度。
  return pct > 0 && pct < 2 ? '2%' : `${pct}%`;
});
const currentLevel = computed(() => {
  const code = profile.value?.levelCode;
  return (profile.value?.levels || []).find((x) => x.levelCode === code) || null;
});
/** 后台是否配了档位规则；未配置时「已达最高等级」「等级说明」都是假信息，直接不渲染。 */
const levelsConfigured = computed(() => (profile.value?.levels || []).length > 0);
const currentLevelRate = computed(() => currentLevel.value?.pointsRate ?? null);

/**
 * 权益文案由当前档位规则生成（会员折扣 / 最高档位），不再写死营销话术。
 * 2026-12-05 UI 审查：积分倍率与「距下一档还差约 ¥x」已分别在顶部 hero 的
 * 「积分倍率」与升级进度条文案里展示，权益区不再重复同一信息。
 */
const benefits = computed(() => {
  const rows: Array<{ mark: string; title: string; desc: string }> = [];
  const lv = currentLevel.value;
  const discount = Number(lv?.priceDiscountPct ?? 0);
  if (Number.isFinite(discount) && discount > 0) {
    rows.push({
      mark: 'coupons',
      title: '会员价折扣',
      // 2026-12-10 §21 P3：后端 priceDiscountPct 语义是「5 → 95 折」（applyMemberPriceDiscount:
      // factor = 1 - pct/100，写侧钳 0-90），原文案「会员折扣 5%」易被读成「打 5 折」⇒ 改「立减」。
      desc: `结算立减 ${discount}%（以商品与活动规则为准）`
    });
  }
  if (levelsConfigured.value && currentLevel.value && !profile.value?.nextLevelName) {
    rows.push({
      mark: 'hot',
      title: '最高档位',
      desc: '已达当前最高会员等级，继续消费可累计更多积分'
    });
  }
  return rows;
});

function formatYuan(n?: number | null) {
  // 入参为元；缺失/非法 ⇒ 未统计，不假 ¥0.00
  if (n == null || !Number.isFinite(Number(n))) return '未统计';
  return fmtMoney(Math.round(Number(n) * 100));
}
const spentText = computed(() => (profile.value ? formatYuan(profile.value.totalSpent) : '—'));

onShow(async () => {
  if (!(await ensureConsumerAuth())) {
    uni.navigateTo({
      url: '/pages/login/login?redirect=' + encodeURIComponent('/pages/member/index')
    });
    return;
  }
  await load();
});

/** 2026-12-10 §21 P3：`onShow` 与 error-state 重试可并发 —— 补代际守卫：迟到的旧响应整拍丢弃。 */
let loadSeq = 0;

async function load() {
  const seq = ++loadSeq;
  if (!profile.value) loading.value = true;
  loadError.value = '';
  try {
    /**
     * 🔴 2026-12-10 审查 §7 P3：原先为了算「7 天内到期」这一个数，与档案同批**全量**拉
     * `myCoupons()`（含已用、已过期），券多时就是整库拉取。
     *
     * 改为两步：
     * 1. 先并行取档案 + 可用券数（`couponCount` 已是「未使用且未过期」口径）；
     * 2. 可用券数为 0 ⇒ **不再发**券列表请求（到期数直接为 0）；
     *    > 0 ⇒ 只拉 `UNUSED`（服务端按状态过滤并剔除已过期，见 CouponService#listUserCoupons），
     *    不再拉已用/已过期的那部分。
     *
     * 残留：可用券很多时仍是「全部未使用券」一次拉回（接口无分页/无「即将到期数」口径），
     * 根治需后端补一个到期数接口 —— 见 docs/CONSUMER_MP_REVIEW_2026-12-10.md 台账。
     */
    // 独立落数：券数接口抖动不得拖死会员档案（原 Promise.all 全有全无）
    const [pRes, countRes] = await Promise.allSettled([
      consumerApi.memberProfile(),
      consumerApi.couponCount()
    ]);
    if (seq !== loadSeq) return;
    if (pRes.status === 'rejected') throw pRes.reason;
    const p = pRes.value;
    const count = countRes.status === 'fulfilled' ? countRes.value : null;
    profile.value = p;
    // 券数缺失/非法保留 null（显 —），不按 0 张冒充无券；显式 0 才是 0 张
    const countNum = count == null ? null : Number(count);
    couponCount.value =
      countNum != null && Number.isFinite(countNum) && countNum >= 0 ? countNum : null;
    expireSoonCoupons.value = 0;
    expireSoonTruncated.value = false;
    expireSoonUnknown.value = couponCount.value == null;
    if ((couponCount.value ?? 0) > 0) {
      const coupons = await softFallback(consumerApi.myCoupons('UNUSED'), null, '优惠券');
      if (seq !== loadSeq) return;
      expireSoonUnknown.value = coupons === null;
      expireSoonTruncated.value =
        coupons != null && coupons.length >= 200 && (couponCount.value ?? 0) > coupons.length;
      const now = Date.now();
      const soon = 7 * 24 * 60 * 60 * 1000;
      expireSoonCoupons.value = (coupons || []).filter((c) => {
        if (String(c.status || '').toUpperCase() !== 'UNUSED') return false;
        if (!c.expireAt) return false;
        const t = new Date(c.expireAt).getTime();
        return Number.isFinite(t) && t > now && t - now <= soon;
      }).length;
    }
  } catch (e) {
    if (seq !== loadSeq) return;
    loadError.value = e instanceof Error ? e.message : '加载失败';
    if (profile.value) showError(loadError.value);
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));

function goCoupons() {
  // 格子文案是「N 张可用」，落地必须就是可用档，不吃上次记忆档位
  uni.navigateTo({ url: '/pages/coupons/coupons?tab=UNUSED' });
}
function goMarketing() {
  uni.navigateTo({ url: '/pages/marketing/index' });
}
function goPoints() {
  uni.navigateTo({ url: '/pages/points/points' });
}
function goRedeem() {
  uni.navigateTo({ url: '/pages/points/redeem' });
}
</script>

<style scoped>
.page {
  min-height: 100%;
  padding: 0 0 calc(48rpx + env(safe-area-inset-bottom));
  /* 2026-10-23 全局样式统一（用户拍板以开通支付页为准）：白底直铺 */
  background: var(--card-bg);
}
.hero {
  position: relative;
  overflow: hidden;
  margin: var(--gap-md) var(--page-gutter) 0;
  padding: 36rpx var(--gap-lg) 28rpx;
  border-radius: var(--radius-card);
  color: var(--text-primary);
  background: var(--card-bg);
  border: none;
  box-shadow: var(--shadow-card);
}
.hero.lv-silver {
  background: linear-gradient(135deg, var(--color-border-subtle), var(--white));
  border-color: var(--color-border);
}
.hero.lv-gold {
  background: linear-gradient(135deg, #f9f1eb, var(--white));
  border-color: var(--warning-soft);
}
.hero.lv-platinum {
  background: linear-gradient(135deg, #eef2ff, var(--white));
  border-color: #c7d2fe;
}
.hero-top {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: 20rpx;
}
.hero-kicker {
  display: block;
  font-size: var(--font-size-xs);
  letter-spacing: 2rpx;
  color: var(--text-muted);
}
.hero-level {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-h2);
  font-weight: 800;
  color: var(--brand);
}
.hero.lv-silver .hero-level {
  color: var(--text-muted);
}
.hero.lv-gold .hero-level {
  color: var(--warning);
}
.hero.lv-platinum .hero-level {
  color: #4338ca;
}
.spent-chip {
  min-width: 140rpx;
  padding: var(--gap-sm) 22rpx;
  border-radius: var(--radius-card);
  background: var(--brand-soft);
  text-align: center;
}
.hero.lv-silver .spent-chip {
  background: var(--color-border-subtle);
}
.hero.lv-gold .spent-chip {
  background: #f5e7dd;
}
.hero.lv-platinum .spent-chip {
  background: #e0e7ff;
}
.spent-num {
  display: block;
  font-size: var(--font-size-display-sm);
  font-weight: 800;
  line-height: 1;
  color: var(--text-primary);
}
.spent-unit {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.progress-block {
  margin-top: 28rpx;
}
.progress-track {
  height: 10rpx;
  border-radius: var(--radius-pill);
  background: var(--brand-soft);
  overflow: hidden;
}
.hero.lv-silver .progress-track {
  background: var(--color-border);
}
.hero.lv-gold .progress-track {
  background: var(--warning-soft);
}
.hero.lv-platinum .progress-track {
  background: #c7d2fe;
}
.progress-fill {
  height: 100%;
  border-radius: var(--radius-pill);
  background: var(--brand);
}
.hero.lv-silver .progress-fill {
  background: var(--text-muted);
}
.hero.lv-gold .progress-fill {
  background: var(--warning);
}
.hero.lv-platinum .progress-fill {
  background: #4f46e5;
}
.progress-text {
  display: block;
  margin-top: 14rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
  line-height: 1.4;
}
.points-chip {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-top: 20rpx;
  padding: var(--gap-sm) 22rpx;
  border-radius: 18rpx;
  background: var(--brand-soft);
  /* 2026-12-14 热区可证（整条可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.hero.lv-silver .points-chip {
  background: var(--color-border-subtle);
}
.hero.lv-gold .points-chip {
  background: #f5e7dd;
}
.hero.lv-platinum .points-chip {
  background: #e0e7ff;
}
.hero-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 12rpx 20rpx;
  margin-top: var(--gap-sm);
}
.hero-meta-item {
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.hero-meta-item.warn {
  color: var(--warning);
  font-weight: 600;
}
.points-left {
  display: flex;
  align-items: baseline;
  gap: 12rpx;
}
.points-label {
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.points-value {
  font-size: var(--font-size-display-sm);
  font-weight: 800;
  color: var(--brand);
}
.points-action {
  font-size: var(--font-size-sm);
  color: var(--brand);
}

.quick-grid {
  display: grid;
  /* 2026-12-13 CB-103 布局批：6 个入口改 3 列 × 2 行（改前 4 列 ⇒ 第二行只剩 2 个，参差留白） */
  grid-template-columns: repeat(3, 1fr);
  gap: 12rpx;
  /* 2026-10-14 用户反馈「左右边距太挤」：宫格此前贴屏，与 hero 卡 24rpx 对齐 */
  margin: 22rpx var(--page-gutter) 0;
}
.quick {
  padding: 22rpx 10rpx;
  border-radius: var(--radius-card);
  background: var(--card-bg);
  text-align: center;
  box-shadow: var(--shadow-card);
  /* 2026-12-14 热区可证（快捷入口格） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.quick-mark {
  display: inline-flex;
  width: 56rpx;
  height: 56rpx;
  margin: 0 auto;
  align-items: center;
  justify-content: center;
  border-radius: var(--radius-panel);
  background: var(--brand-soft);
  font-size: var(--font-size-body);
  font-weight: 700;
  color: var(--brand);
}
.quick-title {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-caption);
  font-weight: 650;
  color: var(--text-primary);
}
.quick-desc {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-xs);
  color: var(--text-muted);
}

.section {
  /* 2026-10-14 用户反馈「左右边距太挤」：权益/等级区块此前全幅贴屏，统一 24rpx */
  margin: var(--gap-md) var(--page-gutter) 0;
  padding: 28rpx var(--page-gutter);
  border-radius: var(--radius-card);
  background: var(--card-bg);
  box-shadow: var(--shadow-card);
}
.section-title {
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--text-primary);
}

.benefit-row {
  display: flex;
  gap: 18rpx;
  padding: 18rpx 0;
  border-bottom: 1rpx solid var(--color-border-subtle);
}
.benefit-row:last-child {
  border-bottom: 0;
}
.benefit-mark {
  width: 56rpx;
  height: 56rpx;
  flex-shrink: 0;
  border-radius: var(--radius-panel);
  background: var(--brand-soft);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: var(--font-size-body);
  font-weight: 700;
  color: var(--brand);
}
.benefit-title {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 650;
  color: var(--text-primary);
}
.benefit-desc {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}

.level-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 20rpx 18rpx;
  margin-top: 12rpx;
  border-radius: var(--radius-panel);
  background: var(--page-bg);
}
.level-row.on {
  background: var(--brand-soft);
  border: 1rpx solid var(--brand-mist);
}
.level-name {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 650;
  color: var(--text-primary);
}
.level-range {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.level-rate {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-xs);
  color: var(--brand);
}
.level-badge {
  font-size: var(--font-size-caption);
  color: var(--brand);
  font-weight: 700;
}
</style>
