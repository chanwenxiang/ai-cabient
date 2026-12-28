<template>
  <view class="page-root">
    <app-nav-bar title="订单详情" home-url="/pages/home/home" />
    <view class="page-body">
      <view v-if="loading && !order" class="loading"
        ><text>{{ UI_COPY.loading }}</text></view
      >
      <error-state
        v-else-if="error && !order"
        :title="error"
        :show-retry="!missingId"
        @retry="load"
      />
      <view v-else-if="order">
        <view class="status-bar" :class="'s-' + (order.status || '').toLowerCase()">
          <text class="status-title">{{ statusText(order.status) }}</text>
          <text class="status-amt">{{ money(heroAmountCents) }}</text>
        </view>

        <view class="section">
          <text class="section-title">商品明细</text>
          <view v-for="(line, i) in order.lines || []" :key="i" class="line">
            <image
              v-if="line.imageUrl"
              class="line-thumb"
              :src="thumbUrl(line.imageUrl, 200)"
              mode="aspectFill"
              aria-hidden="true"
            />
            <view v-else class="line-thumb line-mark" aria-hidden="true">{{
              (line.skuName || '商').slice(0, 1)
            }}</view>
            <view class="line-main">
              <view class="line-top">
                <text class="line-name">{{ line.skuName?.trim() || '未知商品' }}</text>
                <text class="line-amt">{{ money(line.lineAmountCents) }}</text>
              </view>
              <text class="line-qty">{{ lineMeta(line) }}</text>
              <text v-if="line.batchNo" class="line-qty">批次 {{ line.batchNo }}</text>
              <text v-if="showLineUnit(line)" class="line-unit"
                >单价 {{ money(line.unitPriceCents) }}</text
              >
            </view>
          </view>
          <view v-if="!(order.lines || []).length" class="muted">{{ linesEmptyText }}</view>
          <view v-if="chargedCents != null && chargedCents > 0" class="sum-row">
            <text>已扣</text>
            <text class="sum-val">{{ money(chargedCents) }}</text>
          </view>
          <view v-if="Number(order.couponDiscountCents || 0) > 0" class="sum-row">
            <text>券优惠</text>
            <text class="sum-val">减{{ money(order.couponDiscountCents) }}</text>
          </view>
          <view v-if="Number(order.memberDiscountCents || 0) > 0" class="sum-row">
            <text>会员优惠</text>
            <text class="sum-val">减{{ money(order.memberDiscountCents) }}</text>
          </view>
          <view v-if="Number(order.activityDiscountCents || 0) > 0" class="sum-row">
            <text>活动优惠</text>
            <text class="sum-val">减{{ money(order.activityDiscountCents) }}</text>
          </view>
          <view v-if="refundCents > 0" class="sum-row">
            <text>已退</text>
            <text class="sum-val">{{ money(refundCents) }}</text>
          </view>
          <view class="sum-row strong">
            <text>实收</text>
            <text class="sum-val">{{ money(receivedCents) }}</text>
          </view>
        </view>

        <view class="section">
          <text class="section-title">订单信息</text>
          <view class="info-row"
            ><text class="lbl">订单号</text
            ><text class="val">{{ emptyDisplay(order.orderId, 'order') }}</text></view
          >
          <view class="info-row"
            ><text class="lbl">会话</text
            ><text class="val">{{ emptyDisplay(order.sessionId, 'session') }}</text></view
          >
          <view class="info-row"
            ><text class="lbl">柜机</text
            ><text class="val">{{
              emptyDisplay(order.deviceName || order.deviceId, 'device')
            }}</text></view
          >
          <view class="info-row"
            ><text class="lbl">支付方式</text><text class="val">{{ payChannelText }}</text></view
          >
          <view v-if="order.payTradeNo || order.paymentOperationId" class="info-row"
            ><text class="lbl">流水号</text
            ><text class="val">{{
              displayBizNo(order.payTradeNo || order.paymentOperationId)
            }}</text></view
          >
          <view v-if="order.splitStatus" class="info-row"
            ><text class="lbl">分账状态</text
            ><text class="val">{{ splitStatusText(order.splitStatus) }}</text></view
          >
          <view v-if="order.refundPolicy" class="info-row"
            ><text class="lbl">退款策略</text
            ><text class="val">{{ refundPolicyText(order.refundPolicy) }}</text></view
          >
          <view class="info-row"
            ><text class="lbl">创建时间</text
            ><text class="val">{{ formatTime(order.createdAt) }}</text></view
          >
          <view v-if="order.paidAt" class="info-row"
            ><text class="lbl">支付时间</text
            ><text class="val">{{ formatTime(order.paidAt) }}</text></view
          >
          <view
            v-if="
              order.refundedAt ||
              order.status === 'REFUNDED' ||
              order.status === 'PARTIAL_REFUNDED' ||
              refundCents > 0
            "
            class="info-row"
            ><text class="lbl">退款</text
            ><text class="val"
              >{{
                displayLabel(
                  'order_status',
                  order.status === 'PARTIAL_REFUNDED' ? 'PARTIAL_REFUNDED' : 'REFUNDED'
                )
              }}{{ refundCents > 0 ? ` ${fmtMoney(refundCents)}` : ''
              }}{{ order.refundedAt ? ` · ${formatTime(order.refundedAt)}` : '' }}</text
            ></view
          >
        </view>

        <!-- 主按钮独占一行，两个次要入口并排（改前三个整宽按钮上下堆叠，占掉近半屏） -->
        <view class="actions">
          <app-button v-if="order.deviceId" label="查看柜机" @click="goDevice" />
          <view class="actions-row">
            <view v-if="canShowVideo" class="actions-cell">
              <app-button variant="outline" block label="查看购物视频" @click="playVideo" />
            </view>
            <view class="actions-cell">
              <app-button variant="outline" block label="相关争议" @click="goDisputes" />
            </view>
          </view>
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { showError } from '@/utils/notify';
import { onLoad, onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { displayLabel } from '@aicabinet/shared-dict';
import {
  displayBizNo,
  emptyDisplay,
  formatDateTimeShort,
  orderStatusLabel,
  fmtMoney
} from '@aicabinet/shared-uni/format';
import { hasPerm, merchantApi, isMerchantLoggedIn } from '@/utils/merchant-api';
import { canShowOrderVideo } from '@/utils/order-video-url';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import { isOrderTerminal, useAutoRefresh } from '@/composables/use-auto-refresh';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import { thumbUrl } from '@aicabinet/shared-uni/product-image';

type OrderLine = {
  skuId?: string;
  skuName?: string;
  imageUrl?: string;
  quantity?: number;
  unit?: string;
  unitPriceCents?: number;
  lineAmountCents?: number;
  batchNo?: string;
  slotId?: string;
};

type OrderDetail = {
  orderId?: string;
  sessionId?: string;
  deviceId?: string;
  deviceName?: string;
  status?: string;
  payChannel?: string;
  payTradeNo?: string;
  paymentOperationId?: string;
  totalAmountCents?: number;
  couponDiscountCents?: number;
  memberDiscountCents?: number;
  /** MA-127：后端一直下发，此前本端全端 0 引用 ⇒ 活动单「已扣−会员−券≠实收」无法自证 */
  activityDiscountCents?: number;
  originalAmountCents?: number;
  refundPolicy?: string;
  refundedAt?: string;
  refundedCents?: number;
  lines?: OrderLine[];
  createdAt?: string;
  /** 支付完成时间：OrderReadModel Merchant 视图一直下发，此前详情未展示 */
  paidAt?: string;
  splitStatus?: string;
};

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const canList = computed(() => hasPerm(me.value, 'merchant:orders:list'));

const orderId = ref('');
const order = ref<OrderDetail | null>(null);
const loading = ref(true);
const error = ref('');
/** R2-B10：缺 orderId 属「怎么点重试都不会成功」，不给重试按钮（同 announcements/detail 缺参形态） */
const missingId = computed(() => !orderId.value);

const payChannelText = computed(() =>
  displayLabel('pay_channel', order.value?.payChannel, '未知渠道')
);

const refundCents = computed(() => {
  const o = order.value;
  if (!o) return 0;
  const n = Number(o.refundedCents ?? 0);
  return Number.isFinite(n) && n > 0 ? n : 0;
});

const chargedCents = computed<number | null>(() => {
  const o = order.value;
  if (!o || o.totalAmountCents == null || !Number.isFinite(Number(o.totalAmountCents))) return null;
  // MA-128：**不能**用 originalAmountCents —— 部分退后它被后端重写成「剩余折后行合计」
  // （SettlementOrderSupport.applyProportionalRefundPayable），前端再减一次已退 ⇒
  // 半退单显示「实收 ¥0.00」（真实净收 ¥1.21），且与钱包/分账基数 paidAmountCents 同单不同数。
  // 恒等式：已扣 = 当前应付 + 已退；实收 = 当前应付（全额退时当前应付为 0，两者仍自洽）。
  return Number(o.totalAmountCents || 0) + refundCents.value;
});

/** 商户实收 = 当前应付（后端已把退款扣减体现在 totalAmountCents 上）。 */
const receivedCents = computed<number | null>(() => {
  const o = order.value;
  if (!o || o.totalAmountCents == null || !Number.isFinite(Number(o.totalAmountCents))) return null;
  return Number(o.totalAmountCents);
});

/** 全额退展示退款额；其余展示实收。 */
const heroAmountCents = computed<number | null>(() => {
  const o = order.value;
  if (!o) return null;
  const st = String(o.status || '').toUpperCase();
  if (st === 'REFUNDED' && refundCents.value > 0) {
    return refundCents.value;
  }
  return receivedCents.value;
});

const linesEmptyText = computed(() => {
  if ((receivedCents.value ?? 0) > 0 && refundCents.value > 0) {
    return '剩余商品行缺失，实收以支付流水为准';
  }
  if (refundCents.value > 0) {
    return '按行退款后已无剩余商品';
  }
  return '无商品明细';
});

/** 有会话且已产生账单的订单可查看录像（由后端 /merchant/orders/{id}/video 鉴权拉流） */
const canShowVideo = computed(() => canShowOrderVideo(order.value));

/**
 * 首屏由 onLoad 负责；onShow 只在「已初始化」后补拉。
 * 用一个布尔闸门而不是比对 orderId：H5 同页改 hash/query 时 onLoad 可能不触发，
 * 直接比对会漏掉「同一单切回本页」这条路径。
 */
let booted = false;
onLoad((opt) => {
  const q = (opt || {}) as Record<string, string | undefined>;
  orderId.value = String(q.orderId || q.id || '').trim();
  booted = true;
  if (!orderId.value) {
    // 缺参不是网络问题：老实现直接 load() 会拉一个空 id 的 GET ⇒ 页面显示「请检查网络后重试」
    error.value = '缺少订单号，请从订单列表进入';
    loading.value = false;
    return;
  }
  void load();
});
/**
 * 🔴 从订单列表返回 / 切回前台必须重拉：订单状态、退款金额由后端异步推进，
 * 只在 onLoad 拉一次的话，回到本页看到的仍是进入时那份旧快照（lessons #110）。
 * load() 在已有 order 时不置 loading，可安全重复调用。
 */
onShow(() => {
  if (booted && orderId.value) void load();
});
onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));

/**
 * 支付/退款异步流转：未到终态时每 3 秒静默跟进一次，到终态即停表。
 * canRefresh 里额外判 canList：无权限时 load() 会 navigateBack，轮询重复触发会连续弹「无订单权限」。
 */
useAutoRefresh({
  intervalMs: 3000,
  load,
  shouldContinue: () => !isOrderTerminal(order.value?.status),
  maxDurationMs: 180_000,
  // detailInFlight 门闩（审计 M2）：静默刷新不置 loading，须单独标志防止上一轮 GET
  // 超 3s 未返回时轮询叠加，弱网下请求无界堆积（GET 幂等故仅 M 级）
  canRefresh: () => !!orderId.value && isMerchantLoggedIn() && canList.value && !detailInFlight
});

/** 订单详情 GET 在途标志（loading 只在首屏置位，静默轮询不置位，不能当门闩） */
let detailInFlight = false;
/** 代际守卫：onLoad 与紧随其后的 onShow 会各调一次 load，迟到旧响应不得覆盖新快照 */
let detailLoadSeq = 0;

async function load() {
  if (detailInFlight) return;
  detailInFlight = true;
  const seq = ++detailLoadSeq;
  try {
    await loadInner(seq);
  } finally {
    if (seq === detailLoadSeq) detailInFlight = false;
  }
}

async function loadInner(seq: number) {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  if (!orderId.value) {
    error.value = '缺少订单号';
    loading.value = false;
    return;
  }
  try {
    await refreshMe();
  } catch {
    seedMerchantMeDisplayCache(me);
  }
  if (seq !== detailLoadSeq) return;
  // R3-B-R3-4/R4-B-新3：弱网不可知 ≠「无订单权限」
  if (!meFromServer.value) {
    loading.value = false;
    // 已有订单时模板只渲染订单、不渲染 error，须明示当前是旧快照
    if (order.value) showError('刷新失败，当前显示的是上次数据');
    else error.value = '网络异常，暂时无法确认权限，请重试';
    return;
  }
  if (!canList.value) {
    showError('无订单权限');
    uni.navigateBack({ fail: () => uni.switchTab({ url: '/pages/home/home' }) });
    return;
  }
  if (!order.value) loading.value = true;
  error.value = '';
  try {
    const detail = (await merchantApi.orderDetail(orderId.value)) as OrderDetail;
    if (seq !== detailLoadSeq) return;
    order.value = detail;
  } catch (e) {
    if (seq !== detailLoadSeq) return;
    if (!order.value) {
      order.value = null;
      error.value = e instanceof Error ? e.message : '加载失败';
    } else {
      // MA-569：已有 order 时刷新失败不能静默——退款金额/状态是后端异步推进的，
      // 用户会误以为「数据没变就是没退款」。
      showError('刷新失败，当前显示的是上次数据');
    }
  } finally {
    if (seq === detailLoadSeq) loading.value = false;
  }
}

function statusText(s?: string) {
  return orderStatusLabel(s);
}

function refundPolicyText(policy?: string) {
  if (policy === 'AUTO_REFUND') return '自助退';
  if (policy === 'DISPUTE_ONLY') return '仅争议';
  if (!policy) return '默认规则';
  // 未知策略显未知，不冒充默认规则、不裸露英文码
  return displayLabel('refund_policy', policy, '未知策略');
}

function splitStatusText(status?: string) {
  // 已知别名 SUBMITTED/FAILED 字典暂未收录，先本地认；其余（含未知）走字典，未知显未知状态
  const alias: Record<string, string> = { SUBMITTED: '已提交', FAILED: '失败' };
  return (
    alias[String(status || '').toUpperCase()] || displayLabel('split_status', status, '未知状态')
  );
}

function money(cents?: number | null) {
  // 金额缺失显 —，不伪装 ¥0
  return cents == null || !Number.isFinite(Number(cents)) ? '—' : fmtMoney(cents);
}

function lineMeta(line: OrderLine) {
  const parts: string[] = [
    line.quantity == null ? '数量 —' : `x${line.quantity}${line.unit ? ` ${line.unit}` : ''}`
  ];
  if (line.slotId) parts.push(`货道 ${line.slotId}`);
  return parts.join(' · ');
}

function showLineUnit(line: OrderLine) {
  if (line.unitPriceCents == null) return false;
  const qty = Number(line.quantity || 0);
  if (qty <= 1 && Number(line.lineAmountCents) === Number(line.unitPriceCents)) return false;
  return true;
}

function formatTime(t?: string) {
  return formatDateTimeShort(t, '暂无');
}

function goDevice() {
  const id = order.value?.deviceId;
  if (!id) return;
  uni.navigateTo({
    url: `/pages/device-detail/device-detail?id=${encodeURIComponent(id)}`
  });
}

function goDisputes() {
  const sid = order.value?.sessionId;
  if (sid) {
    uni.navigateTo({
      url: `/pages/disputes/disputes?sessionId=${encodeURIComponent(sid)}`
    });
    return;
  }
  uni.navigateTo({ url: '/pages/disputes/disputes' });
}

function playVideo() {
  const oid = order.value?.orderId;
  const did = order.value?.deviceId || '';
  if (!oid) return;
  uni.navigateTo({
    url: `/pages/video/video?orderId=${encodeURIComponent(oid)}&deviceId=${encodeURIComponent(did)}`
  });
}
</script>

<style scoped>
/*
 * 2026-12-13（CB-103 布局批）：
 *   ① 页面底色从纯白改 --page-bg，区块从「白底 + 1rpx 描边」改成全端统一的
 *      卡片度量（--radius-card + --shadow-card），改前白底上画白框像线框稿；
 *   ② 状态条按状态取语义色底，去掉三处裸色描边；
 *   ③ 底部三个整宽按钮改「主按钮一行 + 两个次要入口并排」；
 *   ④ 删死 CSS（.app-btn/.btn-outline：前者是共享组件根类，页面 scoped 永不命中；
 *      后者模板已改用 app-button variant="outline"）。
 */
.page-root {
  min-height: 100vh;
  background: var(--page-bg);
  padding: 0;

  box-sizing: border-box;
}
.loading {
  text-align: center;
  padding: 80rpx var(--page-gutter);
  color: var(--text-muted);
  font-size: var(--font-size-md);
}
.status-bar {
  background: linear-gradient(135deg, var(--brand-soft), var(--white));
  color: var(--text-primary);
  border-radius: var(--radius-card);
  padding: 28rpx var(--page-gutter);
  margin-bottom: var(--gap-sm);
  text-align: center;
}
.status-bar.s-disputed {
  background: linear-gradient(135deg, var(--danger-soft), var(--white));
}
.status-bar.s-refunded,
.status-bar.s-partial_refunded {
  background: linear-gradient(135deg, var(--info-soft), var(--white));
}
.status-bar.s-pending,
.status-bar.s-processing {
  background: linear-gradient(135deg, var(--warning-soft), var(--white));
}
.status-title {
  display: block;
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--text-primary);
}
.status-amt {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-h1);
  font-weight: 700;
  /* 金额不用品牌色（2026-12-05 UI 审查）：本页金额统一中性深色，实收行才是主数字 */
  color: var(--text-primary);
  font-variant-numeric: tabular-nums;
}
.section {
  background: var(--card-bg);
  border-radius: var(--radius-card);
  box-shadow: var(--shadow-card);
  padding: var(--gap-lg);
  margin-bottom: var(--gap-sm);
  box-sizing: border-box;
}
.section-title {
  display: block;
  font-size: var(--font-size-body);
  font-weight: 600;
  color: var(--text-primary);
  margin-bottom: var(--gap-sm);
}
.line {
  display: flex;
  align-items: flex-start;
  padding: var(--gap-sm) 0;
  gap: var(--gap-sm);
}
.line-thumb {
  display: block;
  width: 96rpx;
  height: 96rpx;
  border-radius: var(--radius-control);
  background: var(--brand-soft);
  flex-shrink: 0;
}
/* 演示 SKU 本地图已下线（2026-10-24）：无图商品用首字占位 */
.line-mark {
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--brand);
  font-size: var(--font-size-md);
  font-weight: 700;
}
.line-main {
  flex: 1;
  min-width: 0;
}
.line-top {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--gap-sm);
}
.line-name {
  flex: 1;
  min-width: 0;
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
  line-height: 1.4;
  word-break: break-all;
}
.line-qty {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-caption);
  color: var(--text-subtle);
  line-height: 1.4;
  word-break: break-all;
}
.line-unit {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.line-amt {
  flex-shrink: 0;
  font-size: var(--font-size-md);
  color: var(--text-primary);
  font-weight: 600;
  font-variant-numeric: tabular-nums;
}
.sum-row {
  display: flex;
  justify-content: space-between;
  margin-top: 12rpx;
  padding-top: 12rpx;
  border-top: 1rpx solid var(--color-border-subtle);
  font-size: var(--font-size-body);
  color: var(--text-muted);
}
/* 金额值与标签分层：标签灰、金额中性深色（2026-12-05 UI 审查，同页不再出现第三种金额色） */
.sum-val {
  color: var(--text-primary);
  font-variant-numeric: tabular-nums;
}
.sum-row.strong {
  color: var(--text-primary);
  font-weight: 700;
  font-size: var(--font-size-lg);
}
.info-row {
  display: flex;
  justify-content: space-between;
  gap: var(--gap-sm);
  padding: 10rpx 0;
  font-size: var(--font-size-body);
}
.lbl {
  color: var(--text-subtle);
  flex-shrink: 0;
}
.val {
  color: var(--text-primary);
  text-align: right;
  word-break: break-all;
  font-size: var(--font-size-body);
}
.muted {
  color: var(--text-subtle);
  font-size: var(--font-size-body);
  padding: 12rpx 0;
}
.actions {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: var(--gap-sm);
  margin-top: var(--gap-xs);
}
.actions-row {
  display: flex;
  gap: var(--gap-sm);
}
.actions-cell {
  flex: 1;
  min-width: 0;
}
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
</style>
