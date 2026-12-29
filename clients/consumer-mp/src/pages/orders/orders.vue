<template>
  <view class="page page-fill" :style="alipayRootStyle">
    <!-- tab 页不显示返回箭头（2026-12-24 体验审查 S4） -->
    <app-nav-bar title="我的订单" hide-back home-url="/pages/index/index" />
    <offline-pill />
    <app-underline-tabs
      layout="scroll"
      :items="statusTabItems"
      :value="filter"
      @change="onStatusTab"
    />
    <view v-if="booting" class="state-wrap">
      <list-skeleton :rows="4" label="订单" />
    </view>
    <empty-state
      v-else-if="error && !orders.length"
      class="state-wrap"
      :title="UI_COPY.loadFailed"
      :hint="error"
    >
      <view class="btn-slot">
        <app-button :label="UI_COPY.retry" @click="load" />
      </view>
      <view class="btn-slot">
        <app-button variant="ghost" label="扫码购物" @click="goShop" />
      </view>
    </empty-state>
    <empty-state
      v-else-if="!authed"
      class="state-wrap"
      title="登录后查看订单"
      hint="登录后可查看购物账单与审核进度"
    >
      <view class="btn-slot">
        <app-button label="去登录" @click="onAuth" />
      </view>
      <view class="btn-slot">
        <app-button variant="ghost" label="扫码购物" @click="goShop" />
      </view>
    </empty-state>
    <view v-else class="orders-main">
      <!-- 关注区 + 筛选 + 列表同一滚动，避免上半区固定挤占购买记录 -->
      <scroll-view
        scroll-y
        class="main-scroll"
        :show-scrollbar="false"
        lower-threshold="120"
        @scrolltolower="loadMore"
      >
        <!-- 有旧订单时刷新失败不再无声过期（同商户柜机页 MA-575）：error 此前只在无订单时展示 -->
        <view v-if="error && orders.length" class="stale-banner" role="status">
          <text>刷新失败，当前显示的是上次数据</text>
          <text role="button" aria-label="重新加载订单" class="stale-retry" @click="load"
            >重试</text
          >
        </view>
        <!--
          🔴 「需要关注」区在 issue 档必须整体隐藏（2026-10-08 用户报「我的订单重复了」）。
          成因：两块渲染的是**同一个数组**——
            · 关注区   → reviewingDisputesPreview（= reviewingDisputes 前 3 条）
            · 下方列表 → issueDisputeEntries（filter==='issue' 时 = 整个 reviewingDisputes）
          切到「有疑问」档时下方列表已全量呈现，关注区不撤 ⇒ 同一张「账单审核中」卡
          在页面上出现两次（真机截图：有疑问 1 条，页面上却看到两张卡）。
          下方列表是 issue 档的**正规呈现位置**（它才带筛选行与空态），故撤关注区而非撤列表。

          ⚠️⚠️ 此处**必须**用 HTML 注释（尖括号 + 两个减号），**不可**用 JSX 式注释
          （花括号包裹斜杠星号）。成因（2026-10-08 真机截图实测）：小程序编译器不识别后者，
          把它当**普通文本节点**编译进 wxml，于是整段成因注释被原样渲染到用户界面上。
          判据：产物 wxml 里该页的注释文本必须为 0 命中；
          ⚠️ `vue-tsc` 与 `prettier` 都发现不了（语法合法，只是语义错），只有真机/产物才暴露。
          已由 `scripts/check-mp-template-comments.mjs` 钉成可红的门禁（挂在 check:audit-gates）。
          ⚠️ 该门禁按**模板区**扫描 —— 所以本段注释里也不能写出那个原始序列，否则会自触发。
        -->
        <view v-if="reviewingDisputes.length && filter !== 'issue'" class="review-section">
          <text class="section-label"
            >需要关注{{
              reviewingDisputes.length > 3 ? `（${reviewingDisputes.length}）` : ''
            }}</text
          >
          <view
            v-for="d in reviewingDisputesPreview"
            role="button"
            :key="d.ticketId"
            class="review-card"
            :class="'tone-' + reviewCopy(d).tone"
            @click="goDisputeDetail(d)"
          >
            <view class="review-icon">{{ reviewCopy(d).icon }}</view>
            <view class="review-body">
              <view class="review-top">
                <text class="review-title">{{ reviewCopy(d).title }}</text>
                <text class="chip pending">{{ displayLabel('dispute_status', d.status) }}</text>
              </view>
              <text class="review-detail">{{ reviewCopy(d).detail }}</text>
              <text v-if="disputeMetaText(d)" class="review-detail">{{ disputeMetaText(d) }}</text>
              <view class="review-foot">
                <text class="review-time">{{ formatTime(d.createdAt) }}</text>
                <text class="review-link app-link-chevron">查看详情</text>
              </view>
            </view>
          </view>
          <view v-if="reviewingDisputesMore > 0" class="review-more" @click="filter = 'issue'">
            <text class="app-link-chevron"
              >还有 {{ reviewingDisputesMore }} 条待确认，可在「有疑问」筛选查看</text
            >
          </view>
        </view>

        <!-- 已结案争议入口：此前 RESOLVED/CLOSED 工单在列表无任何入口，只能靠消息/深链进详情。
             入口行常驻（有已结案才出），点开切到「有疑问」档并展开已结案卡；手动切档时收起，
             避免已结案条数污染「有疑问」待处理计数。 -->
        <view
          v-if="closedDisputes.length && !(filter === 'issue' && showClosedDisputes)"
          class="closed-disputes-wrap"
        >
          <view
            role="button"
            aria-label="查看已结案争议"
            class="review-more closed-disputes-entry"
            @click="openClosedDisputes"
          >
            <text class="app-link-chevron"
              >已结案争议（{{ closedDisputes.length }}）· 查看处理结果</text
            >
          </view>
        </view>

        <view class="filter-block">
          <!-- 扩展功能：订单关键字搜索（consumer.order_search.enabled，关时不渲染） -->
          <view v-if="searchEnabled" class="search-row">
            <input
              v-model="searchKeyword"
              class="search-input"
              type="text"
              aria-label="搜索订单"
              placeholder="搜索订单号 / 柜机 / 商户 / 商品"
              placeholder-class="search-placeholder"
              confirm-type="search"
            />
            <text
              v-if="searchKeyword"
              role="button"
              class="search-clear"
              @click="searchKeyword = ''"
              >清空</text
            >
          </view>
          <view class="filter-aux">
            <text
              v-for="t in timeFilters"
              role="button"
              :key="t.value"
              class="aux-link"
              :class="{ active: timeRange === t.value }"
              :aria-label="`${t.label}${timeRange === t.value ? '，已选中' : ''}`"
              @click="timeRange = t.value"
              >{{ t.label }}</text
            >
            <text
              role="button"
              class="aux-link"
              :class="{ active: hideZeroOrders }"
              :aria-label="hideZeroOrders ? '隐藏零元单，已开启，点击显示' : '零元单，点击隐藏'"
              @click="toggleHideZeroOrders"
              >{{ hideZeroOrders ? '隐藏零元单' : '零元单' }}</text
            >
          </view>
        </view>

        <list-skeleton
          v-if="loading && !orders.length && !reviewingDisputes.length"
          :rows="4"
          label="订单"
        />
        <empty-state
          v-else-if="!orders.length && !reviewingDisputes.length && !issueDisputeEntries.length"
          class="state-wrap"
          title="暂无订单"
          hint="扫码开门购物后，账单会显示在这里"
        >
          <app-button label="扫码购物" @click="goShop" />
        </empty-state>
        <view v-else class="list-inner">
          <!-- F1-UX：有疑问视图下的无订单争议卡（与关注区同款，点击进争议详情）；
               已结案卡经入口行展开后同列此处，徽标/时间按结案口径，不再冒充待处理 -->
          <view
            v-for="d in issueDisputeEntries"
            :key="d.ticketId"
            role="button"
            class="review-card"
            :class="'tone-' + reviewCopy(d).tone"
            @click="goDisputeDetail(d)"
          >
            <view class="review-icon">{{ reviewCopy(d).icon }}</view>
            <view class="review-body">
              <view class="review-top">
                <text class="review-title">{{ reviewCopy(d).title }}</text>
                <text
                  class="chip"
                  :class="d.status === 'RESOLVED' || d.status === 'CLOSED' ? 'paid' : 'pending'"
                  >{{ displayLabel('dispute_status', d.status) }}</text
                >
              </view>
              <text class="review-detail">{{ reviewCopy(d).detail }}</text>
              <text v-if="disputeMetaText(d)" class="review-detail">{{ disputeMetaText(d) }}</text>
              <view class="review-foot">
                <text class="review-time">{{
                  d.resolvedAt || d.closedAt
                    ? `结案于 ${formatTime(d.resolvedAt || d.closedAt)}`
                    : formatTime(d.createdAt)
                }}</text>
                <text class="review-link app-link-chevron">查看详情</text>
              </view>
            </view>
          </view>
          <text v-if="locateOrderId && locateScanned && !locateFound" class="locate-miss"
            >未在已加载订单中找到该订单，可下拉刷新或加载更多后查看</text
          >
          <view
            v-for="o in visibleOrders"
            role="button"
            :key="o.orderId"
            :id="o.orderId === locateOrderId ? 'locate-order' : undefined"
            class="order-card"
            :class="{ located: o.orderId === locateOrderId }"
            hover-class="wx-cell-hover"
            @click="goDetail(o)"
          >
            <view class="order-top">
              <view class="order-meta">
                <text class="order-device-name">{{ deviceDisplay(o) }}</text>
                <text class="order-id">{{ orderIdDisplay(o.orderId) }}</text>
              </view>
              <text class="chip" :class="chipClass(o.status)">{{ statusLabel(o.status) }}</text>
            </view>
            <view class="order-mid">
              <image
                v-if="o.coverImageUrl"
                class="order-thumb"
                :src="thumbUrl(o.coverImageUrl, 200)"
                mode="aspectFill"
                aria-hidden="true"
              />
              <view v-else class="order-thumb order-mark" aria-hidden="true">{{
                (firstProductName(o.lineSummary) || '购').slice(0, 1)
              }}</view>
              <view class="order-copy">
                <view class="order-copy-main">
                  <text class="order-summary">{{ orderSummaryText(o) }}</text>
                  <view class="order-tags">
                    <text v-if="Number(o.lineCount ?? 0) > 0" class="order-tag"
                      >{{ o.lineCount }} 件商品</text
                    >
                    <text class="order-tag">{{ payChannelText(o.payChannel) }}</text>
                    <!-- OrderSummary.merchantName 已下发；无名时不占位、不露 merchantId -->
                    <text v-if="o.merchantName" class="order-tag">商户 {{ o.merchantName }}</text>
                    <!-- 后端 couponDiscountCents 为 primitive int（无券恒 0），必须 > 0 才算有券 -->
                    <text v-if="Number(o.couponDiscountCents ?? 0) > 0" class="order-tag soft"
                      >券减{{ fmtMoney(o.couponDiscountCents) }}</text
                    >
                    <text v-if="Number(o.memberDiscountCents ?? 0) > 0" class="order-tag soft"
                      >会员减{{ fmtMoney(o.memberDiscountCents) }}</text
                    >
                    <text v-if="Number(o.activityDiscountCents ?? 0) > 0" class="order-tag soft"
                      >活动减{{ fmtMoney(o.activityDiscountCents) }}</text
                    >
                    <text v-if="payTradeDisplay(o)" class="order-tag mono">{{
                      payTradeDisplay(o)
                    }}</text>
                    <text v-if="canInvoiceHint(o)" class="order-tag soft">可开票</text>
                  </view>
                </view>
                <view class="order-amt-block">
                  <text v-if="showOriginal(o)" class="amt-origin">{{
                    fmtMoney(Number(o.originalAmountCents))
                  }}</text>
                  <text class="amt">{{ fmtMoney(o.totalAmountCents) }}</text>
                  <text v-if="discountCents(o) > 0" class="discount"
                    >优惠减{{ fmtMoney(discountCents(o)) }}</text
                  >
                </view>
              </view>
            </view>
            <view class="order-bottom">
              <view class="order-bottom-left">
                <text class="order-time">{{ formatTime(o.createdAt) }}</text>
                <text v-if="refundCents(o) > 0" class="order-refund-amt"
                  >已退 {{ fmtMoney(refundCents(o)) }}</text
                >
              </view>
              <!-- 🔴 2026-12-10 P2：待支付单在卡片上给「去支付」（原先只有「查看详情」）。
                   整卡仍可点进详情；补缴口径与订单详情页同源（useOrderPay）。 -->
              <text
                v-if="isPayable(o)"
                role="button"
                aria-label="去支付"
                class="pay-cta"
                @click.stop="onPayOrder(o)"
                >{{ payingOrderId === o.orderId ? '支付中…' : '去支付' }}</text
              >
              <text
                v-else-if="
                  o.status === 'REFUNDED' || o.status === 'PARTIAL_REFUNDED' || o.refundedAt
                "
                class="order-hint refund app-link-chevron"
                >{{
                  o.status === 'PARTIAL_REFUNDED' || o.status === 'REFUNDED'
                    ? displayLabel('order_status', o.status)
                    : '有退款记录'
                }}{{ o.refundedAt ? ` · ${formatTime(o.refundedAt)}` : '' }}</text
              >
              <text v-else-if="o.status === 'DISPUTED'" class="order-hint app-link-chevron">{{
                displayLabel('order_status', 'DISPUTED')
              }}</text>
              <text v-else class="order-hint app-link-chevron">查看详情</text>
            </view>
          </view>
          <empty-state
            v-if="!visibleOrders.length && !issueDisputeEntries.length"
            compact
            title="当前筛选暂无订单"
            :hint="emptyHint"
          >
            <app-button label="清除筛选" @click="resetFilters" />
          </empty-state>
          <view v-if="loadingMore" class="load-more">{{ UI_COPY.loading }}</view>
          <view
            v-else-if="hasMore && orders.length"
            role="button"
            class="load-more hint"
            @click="loadMore"
            >上拉加载更多</view
          >
          <view v-else-if="orders.length && !hasMore" class="load-more hint">没有更多了</view>
          <view class="list-foot">
            <!-- 2026-12-08 用户拍板：两个大 pill 按钮改为首页同款一行小字辅助链接
                 （兜底操作不做主操作视觉，主次分明与首页支持条统一）。 -->
            <view class="foot-actions">
              <text role="button" class="foot-link" @click="goReport">故障报修</text>
              <text class="foot-sep" aria-hidden="true">·</text>
              <text role="button" class="foot-link" @click="goHelp">帮助与客服</text>
            </view>
          </view>
        </view>
      </scroll-view>
    </view>
    <PayChannelSheet
      :visible="showPayChannelSheet"
      :options="payChannelOptions"
      :paying="payingOrder"
      :failure-message="payFailure?.message || ''"
      :show-recharge="!!payFailure && /余额不足/.test(payFailure.message)"
      @select="payWithChannel"
      @retry="retryPay"
      @recharge="goRechargeForPay"
      @close="closeChannelSheet"
    />
  </view>
</template>

<script setup lang="ts">
import { onShow, onPullDownRefresh } from '@dcloudio/uni-app';
import { isOrderTerminal, useAutoRefresh } from '@/composables/use-auto-refresh';
import { computed, ref, watch } from 'vue';

/**
 * 支付宝端撑满：page 高度不参与百分比链，组件/页面 scoped acss 的
 * `.page{height:100vh}` 实测不生效（2026-12-08 支付宝模拟器实锤，页面级
 * 无 scoped 的规则才生效）。用系统窗口高度（px）内联样式兜底，
 * 绕开选择器/单位/样式隔离；微信端留空零影响。
 * 详见 components/HomeLanding.vue 同名处理与 landingRootStyle 注释。
 */
const alipayRootStyle = ref('');
// #ifdef MP-ALIPAY
const alipayRootSys = uni.getSystemInfoSync();
alipayRootStyle.value = `height:${alipayRootSys.windowHeight}px`;
// #endif
import { consumerApi, ensureConsumerAuth, isConsumerLoggedIn } from '@/utils/consumer-api';
import { loadConsumerFlags, orderSearchEnabled } from '@/utils/feature-flags';
import {
  displayBizNo,
  formatDateTimeShort,
  startOfTodayShanghaiMs,
  orderStatusLabel,
  fmtMoney
} from '@aicabinet/shared-uni/format';
import { cleanLineSummary, firstProductName, thumbUrl } from '@aicabinet/shared-uni/product-image';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import { displayLabel } from '@aicabinet/shared-dict';
import { payChannelLabel } from '@/utils/pay-channel-label';
import { showDisputeResolvedToast, showLongError } from '@/utils/notify';
import { useOrderPay } from '@/composables/use-order-pay';
import PayChannelSheet from '@/components/pay-channel-sheet.vue';
import OfflinePill from '@/components/offline-pill.vue';
import { buildRechargeUrl } from '@/utils/open-funnel';
import { scrollToLocateAnchor } from '@/utils/locate-record';
import { consumerDisputeReviewCopy } from '@/utils/dispute-copy';
import { applyTabBarSkin } from '@/utils/tabbar-skin';
import type { DisputeTicketDto, OrderSummary } from '@aicabinet/shared-types';

const loading = ref(true);
const booting = ref(true);
const loadingMore = ref(false);
const error = ref('');
const authed = ref(false);
const orders = ref<OrderSummary[]>([]);
const disputes = ref<DisputeTicketDto[]>([]);
const pageIndex = ref(0);
const hasMore = ref(false);
/** page.total 缺失/非法时为 null（总数未知），不按 0 冒充没有更多。 */
const ordersTotal = ref<number | null>(null);
const PAGE_SIZE = 20;
/** ensureConsumerAuth（boot+refresh+dicts）在轮询路径的节流窗口（接口层审计 高-1） */
const AUTH_BOOTSTRAP_INTERVAL_MS = 60_000;
let lastAuthBootstrapAt = 0;
/** 请求序号守卫（接口层审计 中-6）：onShow/下拉/轮询触发并发 load 时旧响应不得覆盖新结果 */
let loadSeq = 0;
type OrderStatusFilter = 'all' | 'paid' | 'pending' | 'issue' | 'refunded' | 'cancelled';
type TimeRange = 'all' | 'today' | '7d' | '30d';
// 筛选会话级记忆（2026-12-24 体验审查）：恢复上次状态/时间筛选；深链 pending 仍优先覆盖
function readSavedFilter(): OrderStatusFilter {
  try {
    const v = String(uni.getStorageSync('consumer_orders_filter') || '');
    if (['all', 'paid', 'pending', 'issue', 'refunded', 'cancelled'].includes(v)) {
      return v as OrderStatusFilter;
    }
  } catch {
    /* ignore */
  }
  return 'all';
}
function readSavedTimeRange(): TimeRange {
  try {
    const v = String(uni.getStorageSync('consumer_orders_time_range') || '');
    if (['all', 'today', '7d', '30d'].includes(v)) return v as TimeRange;
  } catch {
    /* ignore */
  }
  return 'all';
}
const filter = ref<OrderStatusFilter>(readSavedFilter());
const timeRange = ref<TimeRange>(readSavedTimeRange());
watch([filter, timeRange], () => {
  try {
    uni.setStorageSync('consumer_orders_filter', filter.value);
    uni.setStorageSync('consumer_orders_time_range', timeRange.value);
  } catch {
    /* ignore */
  }
});
const HIDE_ZERO_STORAGE_KEY = 'consumer_orders_hide_zero';
const hideZeroOrders = ref(readHideZeroPreference());
/**
 * 扩展功能：订单关键字搜索（`consumer.order_search.enabled`）。
 * 默认关 ⇒ 搜索框不渲染、过滤条件不参与，与接入前完全一致。
 */
const searchEnabled = ref(false);
const searchKeyword = ref('');
/** 消息中心「待支付」深链经此一次性 storage 传过滤（tabBar 页无法带参跳转） */
const ORDERS_PENDING_FILTER_KEY = 'orders_pending_filter';
const ORDERS_LOCATE_ORDER_KEY = 'orders_locate_order_id';
const locateOrderId = ref('');
const locateFound = ref(false);
const locateScanned = ref(false);
const reviewingDisputes = computed(() =>
  disputes.value.filter(
    (d) => d.status === 'OPEN' && !orders.value.some((o) => o.sessionId === d.sessionId)
  )
);
/** 关注区最多展示 3 条，避免联调残留工单挤占购买记录 */
const REVIEW_PREVIEW_LIMIT = 3;
const reviewingDisputesPreview = computed(() =>
  reviewingDisputes.value.slice(0, REVIEW_PREVIEW_LIMIT)
);
const reviewingDisputesMore = computed(() =>
  Math.max(0, reviewingDisputes.value.length - REVIEW_PREVIEW_LIMIT)
);
/**
 * F1-UX 修复：无订单争议（开门超时/识别转人工，结算未生成订单）在「有疑问」tab 下
 * 以会话级卡片全量呈现——此前只引导「可在有疑问筛选查看」，但订单列表里永远为空。
 */
/** 已结案争议（RESOLVED/CLOSED）：入口行展开后在「有疑问」档呈现，点卡进详情看结果/评价 */
const closedDisputes = computed(() =>
  disputes.value.filter((d) => {
    const s = String(d.status || '').toUpperCase();
    return s === 'RESOLVED' || s === 'CLOSED';
  })
);
const showClosedDisputes = ref(false);
const issueDisputeEntries = computed(() =>
  filter.value === 'issue'
    ? [
        ...reviewingDisputes.value,
        ...(showClosedDisputes.value ? closedDisputes.value : [])
      ].filter((d) => matchesTimeRange(d.createdAt, timeRange.value) && matchesDisputeKeyword(d))
    : []
);
/** 争议卡与订单卡同受时间/关键字筛选：否则搜某单时无关争议卡仍占屏、计数与呈现对不上。 */
function matchesDisputeKeyword(d: DisputeTicketDto) {
  if (!searchEnabled.value) return true;
  const kw = searchKeyword.value.trim().toLowerCase();
  if (!kw) return true;
  return [d.ticketId, d.sessionId, d.orderId, d.deviceName, d.deviceId].some((v) =>
    String(v ?? '')
      .toLowerCase()
      .includes(kw)
  );
}
function openClosedDisputes() {
  showClosedDisputes.value = true;
  filter.value = 'issue';
}
const filters = [
  { label: '全部', value: 'all' as const },
  { label: displayLabel('order_status', 'COMPLETED'), value: 'paid' as const },
  { label: displayLabel('order_status', 'PENDING'), value: 'pending' as const },
  { label: '有疑问', value: 'issue' as const },
  { label: displayLabel('order_status', 'REFUNDED'), value: 'refunded' as const },
  { label: displayLabel('order_status', 'CANCELLED'), value: 'cancelled' as const }
];
const timeFilters = [
  { label: '全部时间', value: 'all' as const },
  { label: '今天', value: 'today' as const },
  { label: '近7天', value: '7d' as const },
  { label: '近30天', value: '30d' as const }
];
const statusTabItems = computed(() =>
  filters.map((f) => ({
    key: f.value,
    label: f.label,
    badge: filterCountSuffix(f.value).trim() || undefined
  }))
);
function onStatusTab(key: string) {
  // 手动切档收起已结案展开（入口行重新出现）；「有疑问」计数只算待处理，不含已结案
  showClosedDisputes.value = false;
  filter.value = key as OrderStatusFilter;
}
const visibleOrders = computed(() =>
  orders.value.filter(
    (o) =>
      matchesFilter(o, filter.value) &&
      matchesTimeRange(o.createdAt, timeRange.value) &&
      matchesZeroFilter(o) &&
      matchesKeyword(o)
  )
);

/**
 * 🔴 2026-12-10 P2：筛选命中为空时自动续页。
 *
 * 原实现 `visibleOrders` 只在**已加载页**（首屏 20 条 + 手动上拉）里过滤 ⇒ 消息中心
 * 「待支付」深链把 filter 切到 pending 时，只要待支付单不在前 20 条里，用户看到的就是
 * 「当前筛选暂无订单」（假空），而 toast 明明刚提示过「待支付 ¥x」。
 * 这里在「命中为空且还有下一页」时自动续页，直到命中 / 没有更多 / 达到上限。
 *
 * 上限（{@link FILTER_AUTO_PAGES_MAX}）防一次性把整库拉完；到上限仍未命中时
 * 空态文案改为说明「已自动翻页仍未命中」（{@link emptyHint}）。
 * 副作用（与手动上拉同口径）：翻过页后 `pageIndex > 0`，10s 自动跟进轮询会停，
 * 需下拉刷新。
 */
const FILTER_AUTO_PAGES_MAX = 10;
let autoPaging = false;
let autoPagedPages = 0;
const filterAutoCapped = ref(false);

async function ensureFilteredMatchesLoaded() {
  if (autoPaging || !authed.value || loading.value || loadingMore.value) return;
  // 「有疑问」档已有争议卡呈现时不是假空，不为凑订单卡自动翻页
  if (visibleOrders.value.length > 0 || issueDisputeEntries.value.length > 0 || !hasMore.value)
    return;
  if (autoPagedPages >= FILTER_AUTO_PAGES_MAX) {
    filterAutoCapped.value = true;
    return;
  }
  autoPaging = true;
  try {
    while (
      visibleOrders.value.length === 0 &&
      hasMore.value &&
      !loadingMore.value &&
      autoPagedPages < FILTER_AUTO_PAGES_MAX
    ) {
      autoPagedPages += 1;
      const before = orders.value.length;
      await loadMore();
      if (!hasMore.value) break;
      // 翻页被并发 load()/loadMore 打断（seq 守卫丢弃了本页）：不空转
      if (orders.value.length === before && !loadingMore.value) break;
    }
    filterAutoCapped.value =
      visibleOrders.value.length === 0 && hasMore.value && autoPagedPages >= FILTER_AUTO_PAGES_MAX;
  } finally {
    autoPaging = false;
  }
}

const emptyHint = computed(() => {
  if (filterAutoCapped.value) {
    return `已自动翻到第 ${FILTER_AUTO_PAGES_MAX} 页仍未命中，可下拉刷新或切换时间/状态再试`;
  }
  return hideZeroOrders.value ? '可关闭「隐藏零元单」或切换时间/状态再试' : '可切换时间或状态再试';
});

// 筛选条件变了就重新计上限并立即续页；加载/翻页结束后再判一次（深链切 filter 后首屏才到）。
watch(
  () => [filter.value, timeRange.value, hideZeroOrders.value, searchKeyword.value].join('|'),
  () => {
    autoPagedPages = 0;
    filterAutoCapped.value = false;
    void ensureFilteredMatchesLoaded();
  }
);
watch(
  () => [loading.value, loadingMore.value, hasMore.value, orders.value.length].join('|'),
  () => {
    void ensureFilteredMatchesLoaded();
  }
);

function readHideZeroPreference(): boolean {
  try {
    const raw = uni.getStorageSync(HIDE_ZERO_STORAGE_KEY);
    if (raw === false || raw === '0' || raw === 'false') return false;
  } catch {
    /* ignore */
  }
  return true;
}

function toggleHideZeroOrders() {
  hideZeroOrders.value = !hideZeroOrders.value;
  try {
    uni.setStorageSync(HIDE_ZERO_STORAGE_KEY, hideZeroOrders.value);
  } catch {
    /* ignore */
  }
}

function resetFilters() {
  filter.value = 'all';
  timeRange.value = 'all';
  searchKeyword.value = '';
  if (hideZeroOrders.value) toggleHideZeroOrders();
}

function isZeroAmountOrder(order: OrderSummary) {
  // 金额缺失/非法≠零元单：未知金额不得被「隐藏零元单」过滤藏掉
  const cents = order.totalAmountCents;
  return cents != null && Number.isFinite(Number(cents)) && Number(cents) <= 0;
}

function matchesZeroFilter(order: OrderSummary) {
  return !hideZeroOrders.value || !isZeroAmountOrder(order);
}

/**
 * 关键字搜索：匹配订单号 / 柜机名 / 商品摘要（大小写不敏感）。
 * 开关关闭或关键字为空时**恒返回 true**（不过滤），保证默认路径零影响。
 */
function matchesKeyword(order: OrderSummary) {
  if (!searchEnabled.value) return true;
  const kw = searchKeyword.value.trim().toLowerCase();
  if (!kw) return true;
  return [order.orderId, order.deviceName, order.merchantName, order.lineSummary].some((v) =>
    String(v ?? '')
      .toLowerCase()
      .includes(kw)
  );
}

function startOfTodayShanghai(): number {
  return startOfTodayShanghaiMs();
}

function matchesTimeRange(createdAt: string | undefined, range: TimeRange) {
  if (range === 'all' || !createdAt) return range === 'all';
  const ts = new Date(createdAt).getTime();
  if (Number.isNaN(ts)) return false;
  const now = Date.now();
  if (range === 'today') return ts >= startOfTodayShanghai();
  if (range === '7d') return ts >= now - 7 * 24 * 60 * 60 * 1000;
  if (range === '30d') return ts >= now - 30 * 24 * 60 * 60 * 1000;
  return true;
}

/**
 * 待支付单可补缴（PENDING = 结算单待支付，UNPAID = 另一类应付单；与订单详情页同判据）。
 * PROCESSING 不给按钮：订单详情页也不给（后端未到可补缴态）。
 */
function isPayable(order: OrderSummary) {
  return order.status === 'PENDING' || order.status === 'UNPAID';
}

const {
  paying: payingOrder,
  payNow: payOrderNow,
  payChannelOptions,
  showChannelSheet: showPayChannelSheet,
  payFailure,
  payWithChannel,
  retryPay,
  closeChannelSheet
} = useOrderPay();
function goRechargeForPay() {
  const failed = orders.value.find((o) => o.orderId === payFailure.value?.orderId);
  closeChannelSheet();
  uni.navigateTo({ url: buildRechargeUrl({ deviceId: failed?.deviceId }) });
}
/** 2026-12-10 §22 轻微：正在补缴的那一张单（原先只看全局 payingOrder，多张待支付单会全部显示「支付中…」） */
const payingOrderId = ref('');

function onPayOrder(order: OrderSummary) {
  if (!order.orderId || payingOrder.value) return;
  payingOrderId.value = order.orderId;
  void payOrderNow(order.orderId, { onPaid: () => load() }).finally(() => {
    if (payingOrderId.value === order.orderId) payingOrderId.value = '';
  });
}

function matchesFilter(order: OrderSummary, value: OrderStatusFilter) {
  if (value === 'paid') return order.status === 'PAID' || order.status === 'COMPLETED';
  // UNPAID 与 PENDING 同为待支付应付单（isPayable 同判据），必须进待支付档
  if (value === 'pending')
    return order.status === 'PENDING' || order.status === 'UNPAID' || order.status === 'PROCESSING';
  if (value === 'issue') return order.status === 'DISPUTED' || order.status === 'FAILED';
  if (value === 'refunded')
    return order.status === 'REFUNDED' || order.status === 'PARTIAL_REFUNDED';
  if (value === 'cancelled') return order.status === 'CANCELLED';
  return true;
}
function countBy(value: OrderStatusFilter) {
  const orderCount = orders.value.filter(
    (order) =>
      matchesFilter(order, value) &&
      matchesTimeRange(order.createdAt, timeRange.value) &&
      matchesZeroFilter(order) &&
      matchesKeyword(order)
  ).length;
  // F1-UX：「有疑问」计数包含无订单争议卡（与该 tab 实际呈现一致，同受时间/关键字筛选）
  if (value === 'issue')
    return (
      orderCount +
      reviewingDisputes.value.filter(
        (d) => matchesTimeRange(d.createdAt, timeRange.value) && matchesDisputeKeyword(d)
      ).length
    );
  return orderCount;
}

/** Avoid showing partial page counts as if they were globals while more pages remain. */
function filterCountSuffix(value: OrderStatusFilter) {
  if (hasMore.value) {
    // 总数只在无任何本地筛选（时间/零元/关键字）时才是「全部」档的真实计数
    if (
      value === 'all' &&
      timeRange.value === 'all' &&
      !hideZeroOrders.value &&
      !searchKeyword.value.trim() &&
      (ordersTotal.value ?? 0) > 0
    ) {
      return ` ${ordersTotal.value}`;
    }
    // 未加载完时展示「至少 N+」，避免把部分计数当成全局
    const loaded = countBy(value);
    return loaded > 0 ? ` ${loaded}+` : '';
  }
  return ` ${countBy(value)}`;
}
function orderIdDisplay(id?: string) {
  return displayBizNo(id, '暂无单号');
}
function deviceDisplay(o: { deviceId?: string; deviceName?: string } | string | undefined) {
  if (!o) return '无柜机';
  if (typeof o === 'string') {
    const lastId = uni.getStorageSync('last_device_id');
    const lastName = uni.getStorageSync('last_device_name');
    if (lastId === o && lastName) return String(lastName);
    return o;
  }
  if (o.deviceName) return o.deviceName;
  if (!o.deviceId) return '无柜机';
  const lastId = uni.getStorageSync('last_device_id');
  const lastName = uni.getStorageSync('last_device_name');
  if (lastId === o.deviceId && lastName) return String(lastName);
  return o.deviceId;
}
function orderSummaryText(o: OrderSummary) {
  const summary = cleanLineSummary(o.lineSummary);
  if (summary) return summary;
  const n = o.lineCount ?? 0;
  if (n > 0) return `共 ${n} 件商品`;
  return '购物账单';
}
function discountCents(o: OrderSummary) {
  // 与 result.vue / order-detail.vue 的「会员/活动/券」三档同口径：漏掉 activityDiscountCents
  // 会让活动单的「优惠减」只显示券+会员，原价−优惠减算不回实付（订单 1794190141398840109525
  // 原价 3.50、只显示减 0.07、实付 0.68）。
  const sum =
    Number(o.couponDiscountCents ?? 0) +
    Number(o.memberDiscountCents ?? 0) +
    Number(o.activityDiscountCents ?? 0);
  return Number.isFinite(sum) ? Math.max(0, sum) : 0;
}
function showOriginal(o: OrderSummary) {
  // 任一金额缺失/非法都不推断原价高于实付
  if (o.originalAmountCents == null || o.totalAmountCents == null) return false;
  const origin = Number(o.originalAmountCents);
  const total = Number(o.totalAmountCents);
  return Number.isFinite(origin) && Number.isFinite(total) && origin > total && origin > 0;
}
function refundCents(o: OrderSummary) {
  // M-6：只信服务端 refundedCents
  const n = Number(o.refundedCents ?? 0);
  return Number.isFinite(n) && n > 0 ? n : 0;
}
function canInvoiceHint(o: OrderSummary) {
  const s = String(o.status || '');
  return s === 'PAID' || s === 'COMPLETED' || s === 'PARTIAL_REFUNDED';
}
function payTradeDisplay(o: OrderSummary) {
  const id = o.payTradeNo || o.paymentOperationId;
  if (!id) return '';
  return displayBizNo(id);
}
function formatTime(value?: string) {
  return formatDateTimeShort(value);
}
/** 争议卡副行：柜机名（无名才回退编号）+ 金额 + SLA，字段均已由 DisputeTicketDto 下发 */
function disputeMetaText(d: DisputeTicketDto) {
  const parts: string[] = [];
  if (d.deviceName || d.deviceId) parts.push(d.deviceName || String(d.deviceId));
  if (d.billedAmountCents != null) parts.push(`账单 ${fmtMoney(d.billedAmountCents)}`);
  else if (d.claimedAmountCents != null) parts.push(`识别参考 ${fmtMoney(d.claimedAmountCents)}`);
  if (Number(d.refundedAmountCents ?? 0) > 0) parts.push(`已退 ${fmtMoney(d.refundedAmountCents)}`);
  if (d.slaDueAt && d.status === 'OPEN') parts.push(`预计 ${formatTime(d.slaDueAt)} 前处理`);
  return parts.join(' · ');
}
function reviewCopy(d: DisputeTicketDto) {
  return consumerDisputeReviewCopy(d);
}
function statusLabel(status?: string) {
  return orderStatusLabel(status);
}
function payChannelText(channel?: string) {
  return payChannelLabel(channel, '未知渠道');
}
function chipClass(status?: string) {
  if (status === 'PAID' || status === 'COMPLETED') return 'paid';
  if (status === 'PENDING' || status === 'UNPAID' || status === 'PROCESSING') return 'pending';
  if (status === 'DISPUTED' || status === 'FAILED') return 'disputed';
  if (status === 'REFUNDED' || status === 'PARTIAL_REFUNDED') return 'refunded';
  if (status === 'CANCELLED') return 'cancelled';
  return 'default';
}

function goShop() {
  // C-08：禁止页内自管 Storage key（active_session_id 单源在 utils/landing-session）；
  // 切换 tab 不影响 index 页恢复逻辑，这里不再直接删本地会话指针。
  uni.switchTab({ url: '/pages/index/index' });
}

async function onAuth() {
  const ok = await ensureConsumerAuth();
  if (!ok) {
    uni.navigateTo({
      url: '/pages/login/login?redirect=' + encodeURIComponent('/pages/orders/orders')
    });
    return;
  }
  await load();
}

/** page.total 缺失/非法返回 null（总数未知），不按 0 判没有更多。 */
function knownPageTotal(page: { total?: number | null }): number | null {
  if (page.total == null || !Number.isFinite(Number(page.total)) || Number(page.total) < 0) {
    return null;
  }
  return Number(page.total);
}

/**
 * 是否还有下一页：total 已知按总数判；total 未知时只能按本页是否满页推断——
 * 满页可能还有下一页（给加载更多，下一页为空再收口），不满页才是真没有更多。
 */
function hasMoreAfterPage(total: number | null, loadedCount: number, pageItemCount: number) {
  if (total != null) return loadedCount < total;
  return pageItemCount >= PAGE_SIZE;
}

async function load() {
  // 序号在鉴权 await 之前占位：否则慢鉴权的旧 load 会在新 load 落数后才领号、反客为主覆盖
  const seq = ++loadSeq;
  loadingMore.value = false;
  if (!orders.value.length && !disputes.value.length) loading.value = true;
  error.value = '';
  // 列表重置 ⇒ 自动续页计数也要归零（否则上一次筛选用完的上限会把本次钉死）
  autoPagedPages = 0;
  filterAutoCapped.value = false;
  // 分页状态只在刷新成功后重置：入口先清会在弱网失败时把已翻页列表的 hasMore/total 抹掉成死路
  // 接口层审计（2026-10-20）高-1：useAutoRefresh 每 10s 调 load，原实现每 tick 都跑
  // ensureConsumerAuth（server-boot+refresh+dicts 共 4-5 个请求，请求放大 5 倍）。
  // 改为 60s 节流：常规 tick 只发 2 个业务请求；401 自愈由 request 层单飞刷新兜底，
  // boot-epoch 探测（服务重启清会话）保留在节流窗口内不丢失。
  if (Date.now() - lastAuthBootstrapAt > AUTH_BOOTSTRAP_INTERVAL_MS) {
    lastAuthBootstrapAt = Date.now();
    // 2026-12-10 §22 P3：鉴权 await 原在 try 之外 ⇒ 该调用抛错时 loading / booting 永不复位（卡骨架屏）
    try {
      await ensureConsumerAuth();
    } catch (e) {
      if (seq !== loadSeq) return;
      error.value = e instanceof Error ? e.message : '加载失败';
      loading.value = false;
      booting.value = false;
      return;
    }
  }
  if (seq !== loadSeq) return;
  authed.value = isConsumerLoggedIn();
  if (!authed.value) {
    // 登出/换号后旧账号订单与争议不得残留在内存（计数/轮询/回登瞬间都会串号）
    orders.value = [];
    disputes.value = [];
    ordersTotal.value = null;
    hasMore.value = false;
    pageIndex.value = 0;
    loading.value = false;
    booting.value = false;
    return;
  }
  // A 类（分页在途死锁）：load() 入口已无条件复位在途 loadMore（见函数头）
  try {
    // 独立落数：争议接口抖动不得拖死订单列表（原 Promise.all 全有全无）
    const [pageRes, mineRes] = await Promise.allSettled([
      consumerApi.listOrders(0, PAGE_SIZE),
      consumerApi.listMyDisputes()
    ]);
    if (seq !== loadSeq) return;
    if (pageRes.status === 'rejected') throw pageRes.reason;
    const page = pageRes.value;
    const mine = mineRes.status === 'fulfilled' ? mineRes.value : null;
    orders.value = page.items || [];
    const total = knownPageTotal(page);
    ordersTotal.value = total;
    hasMore.value = hasMoreAfterPage(total, orders.value.length, orders.value.length);
    pageIndex.value = 0;
    if (mine != null) disputes.value = mine || [];
    else error.value = '争议记录刷新失败，当前显示可能不是最新';
    const lastSid = String(uni.getStorageSync('last_disputed_session_id') || '');
    if (mine != null && lastSid) {
      const ticket = disputes.value.find((d) => d.sessionId === lastSid);
      if (!ticket || ticket.status !== 'OPEN') {
        uni.removeStorageSync('last_disputed_session_id');
        if (ticket?.status === 'RESOLVED') {
          showDisputeResolvedToast(ticket);
        }
      }
    }
  } catch (e) {
    if (seq !== loadSeq) return;
    error.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    if (seq === loadSeq) {
      loading.value = false;
      booting.value = false;
    }
  }
}

async function loadMore() {
  if (!authed.value || loading.value || loadingMore.value || !hasMore.value) return;
  // H 翻页污染守卫（2026-10-24 缺陷类门禁）：load()/自动刷新在途时切 tab，
  // 迟到旧页不得 append 到新列表——与 merchant orders/splits/tally 同口径
  const seq = ++loadSeq;
  loadingMore.value = true;
  try {
    const nextPage = pageIndex.value + 1;
    const page = await consumerApi.listOrders(nextPage, PAGE_SIZE);
    if (seq !== loadSeq) return;
    const items = page.items || [];
    if (!items.length) {
      hasMore.value = false;
      return;
    }
    const seen = new Set(orders.value.map((o) => o.orderId));
    const appended = items.filter((o) => o.orderId && !seen.has(o.orderId));
    orders.value = orders.value.concat(appended);
    pageIndex.value = nextPage;
    const total = knownPageTotal(page);
    if (total != null) ordersTotal.value = total;
    hasMore.value = hasMoreAfterPage(total, orders.value.length, items.length); // total 已知以总数为准，单页不足不得误判到底
  } catch (e) {
    if (seq !== loadSeq) return;
    showLongError(e, '加载失败');
  } finally {
    if (seq === loadSeq) loadingMore.value = false;
  }
}

function goDisputeDetail(d: DisputeTicketDto) {
  const q = [
    d.ticketId ? `ticketId=${encodeURIComponent(d.ticketId)}` : '',
    d.sessionId ? `sessionId=${encodeURIComponent(d.sessionId)}` : ''
  ]
    .filter(Boolean)
    .join('&');
  uni.navigateTo({ url: `/pages/dispute/detail?${q}` });
}

function goDetail(o: OrderSummary) {
  if (!o.orderId) return;
  uni.navigateTo({
    url: `/pages/order-detail/order-detail?orderId=${encodeURIComponent(o.orderId)}`
  });
}

function goReport() {
  uni.navigateTo({ url: '/pages/report/report' });
}

function goHelp() {
  uni.navigateTo({ url: '/pages/help/help' });
}

/**
 * 一次性消费消息中心写入的过滤意图（orders_pending_filter）：
 * 存在则把筛选切到对应档位并立即移除 key，仅本次进入生效；值不合法时忽略。
 */
function applyPendingFilterFromStorage() {
  try {
    const locate = String(uni.getStorageSync(ORDERS_LOCATE_ORDER_KEY) || '').trim();
    if (locate) {
      uni.removeStorageSync(ORDERS_LOCATE_ORDER_KEY);
      locateOrderId.value = locate;
      locateFound.value = false;
      locateScanned.value = false;
    }
    const raw = uni.getStorageSync(ORDERS_PENDING_FILTER_KEY);
    if (!raw && !locate) {
      // tab 页常驻：上一次深链定位只生效一次，无新意图回页不得反复滚动/自动翻页找旧单
      locateOrderId.value = '';
      locateFound.value = false;
      locateScanned.value = false;
      return;
    }
    if (raw) uni.removeStorageSync(ORDERS_PENDING_FILTER_KEY);
    if (locate) {
      // 定位到具体订单优先于状态档深链：目标单不在该档时会被筛选藏掉、定位假命中
      filter.value = 'all';
    } else if (filters.some((f) => f.value === raw)) {
      filter.value = raw as OrderStatusFilter;
    }
    // 深链定位优先于会话级保存筛选：保存的时间范围/关键字/隐藏零元单
    // 原先会继续生效，把待支付/目标订单藏成空列表（定位失效）。
    timeRange.value = 'all';
    searchKeyword.value = '';
    hideZeroOrders.value = false;
  } catch {
    /* ignore */
  }
}

/** 定位订单不在首屏时逐页加载查找（上限与筛选自动续页同为 10 页），命中后滚动高亮。 */
async function ensureLocateOrderLoaded() {
  if (!locateOrderId.value) return;
  // 命中以「当前筛选下可见」为准：在已加载数组里但被筛选藏掉不算定位成功
  const isVisible = () => visibleOrders.value.some((o) => o.orderId === locateOrderId.value);
  locateFound.value = isVisible();
  let pages = 0;
  while (!locateFound.value && hasMore.value && pages < FILTER_AUTO_PAGES_MAX) {
    pages += 1;
    const before = orders.value.length;
    await loadMore();
    locateFound.value = isVisible();
    if (orders.value.length === before) break;
  }
  locateScanned.value = true;
  if (locateFound.value) scrollToLocateAnchor('locate-order');
}

onShow(() => {
  uni.showTabBar({ animation: false });
  // tabBar 皮肤是持久设置（首页落地页会换成深绿），切到本页必须显式套回浅色
  applyTabBarSkin(false);
  applyPendingFilterFromStorage();
  void load().then(() => ensureLocateOrderLoaded());
  // 扩展功能开关（fail-closed：配置取不到就保持关闭，行为与接入前一致）
  // 先同步读一次：若缓存已被首页预置（seedConsumerFlags）则首屏即为正确值，不会再「闪」出搜索框。
  searchEnabled.value = orderSearchEnabled();
  void loadConsumerFlags().then(() => {
    searchEnabled.value = orderSearchEnabled();
  });
});
onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));

/**
 * 后端结果是异步到达的（落单 → 审核 → 扣款 / 争议结案）：列表里只要还有未到终态的行，
 * 就每 10 秒静默跟进一次，用户不必手动下拉。
 *
 * 只在「还没翻过页」时轮询：load() 会把列表重置回第一页，若用户已经「加载更多」，
 * 轮询就会把他的翻页结果吞掉。翻过页后仍可手动下拉刷新。
 */
useAutoRefresh({
  intervalMs: 10_000,
  load,
  shouldContinue: () =>
    orders.value.some((o) => !isOrderTerminal(o.status)) ||
    disputes.value.some((d) => {
      const s = String(d.status || '').toUpperCase();
      return s !== 'RESOLVED' && s !== 'CLOSED';
    }),
  maxDurationMs: 300_000,
  canRefresh: () => authed.value && pageIndex.value === 0 && !loading.value && !loadingMore.value
});
</script>

<style scoped src="./orders.page.css"></style>

<style>
/* 非 scoped：确保列表滚动条不露出来 */
.page .main-scroll,
.page .filter-scroll {
  scrollbar-width: none !important;
  -ms-overflow-style: none !important;
}
.page .main-scroll::-webkit-scrollbar,
.page .filter-scroll::-webkit-scrollbar {
  width: 0 !important;
  height: 0 !important;
  display: none !important;
}
.order-card.located {
  outline: 3rpx solid var(--brand);
  outline-offset: -3rpx;
}
.locate-miss {
  display: block;
  padding: var(--gap-sm) var(--page-gutter);
  color: var(--text-muted);
  font-size: var(--font-size-sm);
}
</style>
