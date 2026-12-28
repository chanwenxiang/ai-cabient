<template>
  <view class="page-root">
    <app-nav-bar title="积分明细" />
    <offline-pill />
    <view class="page-body">
      <list-skeleton v-if="loading && !summary" :rows="3" label="积分" />
      <template v-else>
        <view class="summary">
          <view class="summary-main">
            <text class="summary-label">可用积分</text>
            <!-- 2026-12-24 体验审查 S2：拉不到显示「—」，永不显示假 0 -->
            <text class="summary-value">{{ fmtPoints(summary?.availablePoints) }}</text>
            <text class="summary-sub"
              >累计 {{ fmtPoints(summary?.totalPoints) }} · 已用 {{ fmtPoints(summary?.usedPoints)
              }}{{ expiredPointsText }}</text
            >
          </view>
          <view class="summary-meta">
            <view class="meta-row">
              <text class="meta-label">当前等级</text>
              <text class="meta-value">{{ levelText }}</text>
            </view>
            <view class="meta-row">
              <text class="meta-label">积分倍率</text>
              <text class="meta-value">{{ pointsRateText }}</text>
            </view>
            <view v-if="nextLevelGap != null && nextLevelGap > 0" class="meta-row">
              <text class="meta-label">升级还差</text>
              <text class="meta-value warn">{{ nextLevelGap }} 积分</text>
            </view>
          </view>
        </view>

        <!--
          🔴 「说明」单独占一行，**不塞进右侧 meta 栏**（2026-10-08 用户报「重新排版一下」）。
          成因：meta 栏 `min-width: 210rpx`，里面三项都是「标签 + 短值」的横向对；
          说明是 15 字整句，塞进去后旧样式给的是 `max-width: 140rpx` + 右对齐，
          真机渲染成「购物获积分，兑 / 换券有门槛与有 / 效期」三行右对齐碎字，
          左边标签「说明」还悬在第一行右侧，读起来完全断裂。
          现在改为整卡宽度的独立条：标题在上、正文左对齐，句子一次读完。
        -->
        <view class="summary-note">
          <text class="summary-note-title">积分说明</text>
          <text class="summary-note-text"
            >购物按实付金额累计积分；兑换券有使用门槛与有效期，逾期作废不作顺延。</text
          >
        </view>

        <view class="card">
          <view class="card-head">
            <text class="card-title">积分明细</text>
            <text role="button" class="card-link app-link-chevron" @click="goRedeem">去兑换</text>
          </view>
          <error-state
            v-if="loadError && !logs.length"
            :title="loadError"
            hint="请检查网络后重试"
            @retry="load"
          />
          <empty-state
            v-else-if="!logs.length"
            compact
            title="暂无积分记录"
            hint="购物支付后自动返积分，可在结算后查看"
          >
            <app-button label="扫码购物" @click="goShop" />
          </empty-state>
          <view v-else class="log-list">
            <view v-if="loadError" class="refresh-banner">
              <text>部分数据刷新失败，当前显示可能不是最新</text>
              <text role="button" class="refresh-retry" @click="load">重试</text>
            </view>
            <view v-for="l in logs" :key="l.id" class="log-row">
              <view class="log-main">
                <text class="log-title">{{ l.description || logTypeText(l.pointsType) }}</text>
                <text v-if="l.description" class="log-time">{{ logTypeText(l.pointsType) }}</text>
                <text class="log-time">{{ formatTime(l.createdAt) }}</text>
                <text v-if="l.expireAt && logPoints(l) > 0" class="log-expire"
                  >有效至 {{ formatTime(l.expireAt) }}</text
                >
              </view>
              <text
                class="log-points"
                :class="l.points == null ? '' : logPoints(l) >= 0 ? 'income' : 'outcome'"
                >{{
                  l.points == null ? '—' : logPoints(l) >= 0 ? `+${logPoints(l)}` : logPoints(l)
                }}</text
              >
            </view>
            <!-- 接口一次性返回上限 100 条、无游标分页，超限旧记录不可见须显式说明（审计 M5） -->
            <text v-if="logs.length >= 100" class="log-cap">仅显示最近 100 条积分记录</text>
          </view>
        </view>
      </template>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { displayLabel } from '@aicabinet/shared-dict';
import { showError } from '@/utils/notify';
import { onShow, onPullDownRefresh } from '@dcloudio/uni-app';
import OfflinePill from '@/components/offline-pill.vue';
import {
  consumerApi,
  ensureConsumerAuth,
  type MemberPointsLogDto,
  type MemberPointsSummaryDto
} from '@/utils/consumer-api';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';

const loading = ref(false);
const loadError = ref('');
const summary = ref<MemberPointsSummaryDto | null>(null);
const logs = ref<MemberPointsLogDto[]>([]);
/** 未知等级不伪装普通会员：levelName 优先，其次字典 member_level，未知显等级未知 */
const levelText = computed(() => {
  const s = summary.value;
  if (!s) return '—';
  if (s.levelName?.trim()) return s.levelName;
  if (s.levelCode) return displayLabel('member_level', String(s.levelCode), '等级未知');
  return '等级未知';
});

function knownPoints(value?: number | null): number | null {
  if (value == null || !Number.isFinite(Number(value)) || Number(value) < 0) return null;
  return Number(value);
}
function fmtPoints(value?: number | null) {
  const known = knownPoints(value);
  return known == null ? '—' : String(known);
}
const expiredPointsText = computed(() => {
  const expired = knownPoints(summary.value?.expiredPoints);
  return expired != null && expired > 0 ? ` · 已过期 ${expired}` : '';
});
const pointsRateText = computed(() => {
  const rate = summary.value?.pointsRate;
  return rate != null && Number.isFinite(Number(rate)) && Number(rate) >= 0
    ? `¥1 = ${rate} 积分`
    : '—';
});
const nextLevelGap = computed(() => knownPoints(summary.value?.nextLevelPointsGap));

onShow(async () => {
  if (!(await ensureConsumerAuth())) {
    uni.navigateTo({
      url: '/pages/login/login?redirect=' + encodeURIComponent('/pages/points/points')
    });
    return;
  }
  await load();
});

/**
 * 2026-12-10 §18 观察 / §19 修复：`onShow` 快速连击/切页会并发两拍，旧响应可能覆盖新结果，
 * 旧请求的 `finally` 还会提前关掉新请求的 `loading`（与 §9 第 4 项、§10 第 5 项同族）。
 * 补代际守卫：迟到的旧响应整拍丢弃，loading 只由最新一代收口。
 */
let loadSeq = 0;

async function load() {
  const seq = ++loadSeq;
  if (!summary.value) loading.value = true;
  loadError.value = '';
  try {
    // 独立落数：一边失败不拖死另一边（原 Promise.all 全有全无）
    const [sRes, listRes] = await Promise.allSettled([
      consumerApi.memberPoints(),
      consumerApi.memberPointsLog(100)
    ]);
    if (seq !== loadSeq) return;
    const errors: string[] = [];
    if (sRes.status === 'fulfilled') summary.value = sRes.value;
    else errors.push(sRes.reason instanceof Error ? sRes.reason.message : '积分汇总加载失败');
    if (listRes.status === 'fulfilled') logs.value = listRes.value;
    else errors.push(listRes.reason instanceof Error ? listRes.reason.message : '积分明细加载失败');
    if (errors.length) {
      loadError.value = errors.join('；');
      if (summary.value || logs.value.length) showError('部分数据刷新失败，当前显示可能不是最新');
    }
  } catch (e) {
    if (seq !== loadSeq) return;
    loadError.value = e instanceof Error ? e.message : '加载失败';
    if (summary.value) showError(loadError.value);
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

/** 明细行的积分数（缺字段按 0，避免模板里出现裸 undefined 参与比较/显示）。 */
function logPoints(l: MemberPointsLogDto) {
  return l.points ?? 0;
}

function logTypeText(t?: string) {
  if (t === 'EARN') return '积分获得';
  if (t === 'USE') return '积分使用';
  if (t === 'EXPIRE') return '积分过期';
  return '积分记录';
}

function formatTime(t?: string) {
  return formatDateTimeMinute(t, '暂无');
}

function goRedeem() {
  uni.navigateTo({ url: '/pages/points/redeem' });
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
.loading {
  padding: 120rpx 0;
  text-align: center;
  color: var(--text-muted);
}
.summary {
  display: flex;
  justify-content: space-between;
  gap: 20rpx;
  padding: var(--gap-lg);
  border-radius: var(--radius-card);
  color: var(--text-primary);
  background: var(--card-bg);
  border: none;
  box-shadow: var(--shadow-card);
  width: 100%;
  max-width: 100%;
  box-sizing: border-box;
  margin: 0;
}
.summary-main {
  flex: 1;
  min-width: 0;
  text-align: center;
}
.summary-label {
  display: block;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  text-align: center;
}
.summary-value {
  display: block;
  margin-top: 6rpx;
  font-size: 64rpx;
  font-weight: 800;
  line-height: 1;
  color: var(--brand);
  text-align: center;
}
.summary-sub {
  display: block;
  margin-top: 12rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
  text-align: center;
}
.summary-meta {
  min-width: 210rpx;
  padding: 18rpx 20rpx;
  border-radius: 18rpx;
  background: var(--brand-soft);
}
.meta-row {
  display: flex;
  justify-content: space-between;
  gap: 12rpx;
  padding: 6rpx 0;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.meta-label {
  color: var(--text-muted);
}
.meta-value.warn {
  color: var(--warning);
}

/*
 * 「积分说明」独立条（2026-10-08）。
 * 🔴 为什么不用 `.meta-row.tip`：那一行是「标签 + 值」的横向对布局，
 * 值被限制在 140rpx 窄列里右对齐，整句会被折成三行碎字（见上方模板注释）。
 * 说明是**整句**，不是可对照的短值 —— 版式必须给它整行宽度 + 左对齐。
 */
.summary-note {
  margin-top: var(--gap-sm);
  padding: 20rpx var(--page-gutter);
  border-radius: 18rpx;
  background: var(--brand-soft);
}
.summary-note-title {
  display: block;
  font-size: var(--font-size-sm);
  font-weight: 600;
  color: var(--text-muted);
}
.summary-note-text {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  line-height: 1.6;
  /* 说明句允许折行，但不允许截断：折行后仍须能读完整句 */
  word-break: break-all;
}
.card {
  margin: var(--gap-md) 0 0;
  padding: 28rpx var(--page-gutter);
  border-radius: var(--radius-card);
  background: var(--card-bg);
  width: 100%;
  max-width: 100%;
  box-sizing: border-box;
}
.card-head {
  display: flex;
  justify-content: space-between;
  align-items: center;
  margin-bottom: var(--gap-sm);
}
.card-title {
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--text-primary);
}
.card-link {
  font-size: var(--font-size-caption);
  color: var(--brand-deep);
  /* 2026-12-14 热区可证（卡内文字链） */
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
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
  box-sizing: border-box;
}
.log-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 20rpx 0;
  border-bottom: 1rpx solid var(--color-border-subtle);
}
.log-row:last-child {
  border-bottom: none;
}
.log-title {
  display: block;
  font-size: var(--font-size-body);
  color: var(--text-primary);
}
.log-time {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}
.log-expire {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-caption);
  color: var(--warning);
}
.log-points {
  font-size: var(--font-size-lg);
  font-weight: 700;
}
.log-points.income {
  color: var(--brand-deep);
}
.log-points.outcome {
  color: var(--color-danger);
}
.log-cap {
  display: block;
  margin-top: var(--gap-sm);
  text-align: center;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}
</style>
