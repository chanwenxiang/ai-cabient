<template>
  <view class="page">
    <app-nav-bar title="我的发票" />
    <view class="page-body">
      <list-skeleton v-if="loading && !invoices.length" :rows="3" label="发票" />
      <error-state v-else-if="error && !invoices.length" :title="error" @retry="load" />
      <empty-state
        v-else-if="!authed"
        title="登录后查看发票"
        hint="登录后可查看已申请发票的处理进度"
      >
        <app-button label="去登录" @click="goLogin" />
      </empty-state>
      <empty-state
        v-else-if="!invoices.length"
        title="暂无发票申请"
        hint="在已支付订单的详情页可申请开票，申请后进度会显示在这里"
      >
        <app-button label="查看我的订单" @click="goOrders" />
      </empty-state>
      <view v-else>
        <view v-if="error" class="refresh-banner">
          <text>刷新失败，当前显示的是上次数据</text>
          <text role="button" class="refresh-retry" @click="load">重试</text>
        </view>
        <text v-if="locateInvoiceId && locateScanned && !locateFound" class="locate-miss"
          >未找到该张发票申请，可能已超出记录范围</text
        >
        <view
          v-for="inv in invoices"
          :key="inv.invoiceId"
          :id="inv.invoiceId === locateInvoiceId ? 'locate-invoice' : undefined"
          role="button"
          class="card invoice-card"
          :style="
            inv.invoiceId === locateInvoiceId
              ? 'outline:3rpx solid var(--brand);outline-offset:-3rpx'
              : ''
          "
          @click="goOrder(inv.orderId)"
        >
          <view class="invoice-head">
            <text class="invoice-title">{{ inv.title || '发票抬头未填写' }}</text>
            <text class="invoice-status">{{ inv.statusLabel || '状态待确认' }}</text>
          </view>
          <view class="invoice-row">
            <text class="invoice-label">开票金额</text>
            <text class="invoice-amount">{{
              inv.amountCents != null ? fmtMoney(inv.amountCents) : '—'
            }}</text>
          </view>
          <view v-if="titleTypeLabel(inv.titleType)" class="invoice-row">
            <text class="invoice-label">抬头类型</text>
            <text class="invoice-value">{{ titleTypeLabel(inv.titleType) }}</text>
          </view>
          <view class="invoice-row">
            <text class="invoice-label">关联订单</text>
            <text class="invoice-value">{{ displayBizNo(inv.orderId, '暂无单号') }}</text>
          </view>
          <view v-if="inv.createdAt" class="invoice-row">
            <text class="invoice-label">申请时间</text>
            <text class="invoice-value">{{ formatTime(inv.createdAt) }}</text>
          </view>
          <view v-if="inv.email" class="invoice-row">
            <text class="invoice-label">接收邮箱</text>
            <text class="invoice-value">{{ inv.email }}</text>
          </view>
          <view v-if="inv.rejectReason" class="invoice-row">
            <text class="invoice-label">驳回理由</text>
            <text class="invoice-value">{{ inv.rejectReason }}</text>
          </view>
          <view
            v-if="inv.redFlushRefundCents != null && inv.redFlushRefundCents > 0"
            class="invoice-row"
          >
            <text class="invoice-label">红冲退款</text>
            <text class="invoice-value">{{ fmtMoney(inv.redFlushRefundCents) }}</text>
          </view>
          <view v-if="inv.deliveredAt" class="invoice-row">
            <text class="invoice-label">交付时间</text>
            <text class="invoice-value">{{ formatTime(inv.deliveredAt) }}</text>
          </view>
          <view v-else-if="inv.promisedDeliverAt" class="invoice-row">
            <text class="invoice-label">{{
              promisedOverdue(inv) ? '交付已逾期' : '预计交付'
            }}</text>
            <text class="invoice-value"
              >{{ promisedOverdue(inv) ? '原承诺 ' : ''
              }}{{ formatTime(inv.promisedDeliverAt) }} 前</text
            >
          </view>
          <text class="invoice-link app-link-chevron">查看关联订单</text>
          <!-- 批次2 开票撤回：仅待开票；stop 防触发卡片跳订单 -->
          <app-button
            v-if="canWithdrawInvoice(inv.status)"
            :loading="withdrawingId === inv.invoiceId"
            label="撤回开票申请"
            @click.stop="onWithdraw(inv)"
          />
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { onLoad, onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { parseLocateId, scrollToLocateAnchor } from '@/utils/locate-record';
import { consumerApi, ensureConsumerAuth, isConsumerLoggedIn } from '@/utils/consumer-api';
import { showLongError, showSuccess, showConfirm } from '@/utils/notify';
import { canWithdrawInvoice } from '@/utils/withdraw-entries';
import { displayBizNo, formatDateTimeMinute, fmtMoney } from '@aicabinet/shared-uni/format';

/**
 * 发票列表（2026-12-25 任务C）：此前 listMyInvoices 只在订单详情按单匹配，
 * 已申请发票没有集中入口。字段以 consumerApi.listMyInvoices 返回为准；
 * 金额缺失显示 —，不按 0 冒充。驳回理由/接收邮箱/申请时间/红冲额后端回带须展示。
 */
type InvoiceRow = Awaited<ReturnType<typeof consumerApi.listMyInvoices>>[number];

const loading = ref(true);
const error = ref('');
const authed = ref(false);
const invoices = ref<InvoiceRow[]>([]);
let loadSeq = 0;
/** 深链/消息定位的发票（?invoiceId=）：高亮滚动到该张，未命中明示。 */
const locateInvoiceId = ref(0);
const locateFound = ref(false);
const locateScanned = ref(false);
let locateScanDone = false;

onLoad((opts) => {
  locateInvoiceId.value = parseLocateId(
    (opts as Record<string, string | undefined> | undefined)?.invoiceId
  );
});

function titleTypeLabel(titleType?: string) {
  if (titleType === 'PERSONAL') return '个人';
  if (titleType === 'ENTERPRISE') return '企业';
  return '';
}
function formatTime(value?: string) {
  return formatDateTimeMinute(value, '暂无');
}
function promisedOverdue(inv: InvoiceRow) {
  if (inv.deliveredAt || !inv.promisedDeliverAt) return false;
  const due = new Date(inv.promisedDeliverAt).getTime();
  return Number.isFinite(due) && due < Date.now();
}

async function load(): Promise<boolean> {
  const seq = ++loadSeq;
  loading.value = true;
  error.value = '';
  try {
    await ensureConsumerAuth();
    if (seq !== loadSeq) return false;
    authed.value = isConsumerLoggedIn();
    if (!authed.value) {
      invoices.value = [];
      return false;
    }
    const rows = await consumerApi.listMyInvoices();
    if (seq !== loadSeq) return false;
    invoices.value = rows || [];
    if (locateInvoiceId.value && !locateScanDone) {
      locateFound.value = invoices.value.some((x) => x.invoiceId === locateInvoiceId.value);
      locateScanned.value = true;
      locateScanDone = true;
      if (locateFound.value) scrollToLocateAnchor('locate-invoice');
    }
    return true;
  } catch (e) {
    if (seq !== loadSeq) return false;
    // 有旧列表保留 + 横幅；无旧列表才整页错误态（模板按 invoices.length 分流）
    error.value = e instanceof Error ? e.message : '发票列表加载失败，请重试';
    return false;
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

const withdrawingId = ref<number | null>(null);

async function onWithdraw(inv: InvoiceRow) {
  if (withdrawingId.value != null || !canWithdrawInvoice(inv.status)) return;
  // 弹窗前占位防连点开多个确认框
  withdrawingId.value = inv.invoiceId;
  const confirmed = await showConfirm({
    title: '撤回开票申请',
    content: '确认撤回这张发票申请？撤回后可在订单详情重新申请开票。',
    confirmText: '确认撤回'
  });
  if (!confirmed) {
    withdrawingId.value = null;
    return;
  }
  try {
    await consumerApi.withdrawInvoice(inv.invoiceId);
    showSuccess('开票申请已撤回');
    await load();
  } catch (e) {
    // 撤回结果未知先对账：重拉列表看状态是否已变，不直接报失败诱导重复撤回。
    // 对账本身失败/未登录时列表为空不等于已撤回，禁止假报成功。
    const reconciled = await load();
    const fresh = invoices.value.find((x) => x.invoiceId === inv.invoiceId);
    // 只有已撤回（或列表中已无此单）才算撤回成功：状态变已开票/已驳回同样不可撤回，不得假报
    if (
      reconciled &&
      (!fresh ||
        String(fresh.status || '')
          .trim()
          .toUpperCase() === 'WITHDRAWN')
    ) {
      showSuccess('开票申请已撤回');
    } else {
      showLongError(e, '撤回失败');
    }
  } finally {
    withdrawingId.value = null;
  }
}

function goOrder(orderId?: string) {
  if (!orderId) return;
  uni.navigateTo({
    url: `/pages/order-detail/order-detail?orderId=${encodeURIComponent(orderId)}`
  });
}
function goOrders() {
  uni.switchTab({ url: '/pages/orders/orders' });
}
function goLogin() {
  const target = locateInvoiceId.value
    ? `/pages/invoices/invoices?invoiceId=${locateInvoiceId.value}`
    : '/pages/invoices/invoices';
  uni.navigateTo({
    url: '/pages/login/login?redirect=' + encodeURIComponent(target)
  });
}

onShow(() => void load());
onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));
</script>

<style scoped>
.page {
  min-height: 100%;
  background: var(--page-bg);
  box-sizing: border-box;
}
.page-body {
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.card {
  background: var(--card-bg);
  border-radius: var(--radius-card);
  padding: var(--gap-lg);
  margin: 0 0 var(--gap-sm);
  width: 100%;
  box-sizing: border-box;
}
/* 可点发票卡显式 min-height：触控热区短边 ≥88rpx 可证（touch-target 门禁） */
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
.invoice-card {
  min-height: 88rpx;
}
.locate-miss {
  display: block;
  padding: 20rpx 0 var(--gap-xs);
  text-align: center;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
}
.invoice-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--gap-sm);
  margin-bottom: var(--gap-sm);
}
.invoice-title {
  flex: 1;
  min-width: 0;
  font-size: var(--font-size-md);
  font-weight: 700;
  color: var(--text-primary);
  word-break: break-word;
}
.invoice-status {
  flex-shrink: 0;
  font-size: var(--font-size-sm);
  font-weight: 600;
  color: var(--brand);
  background: var(--brand-soft);
  border-radius: var(--radius-pill);
  padding: 6rpx 14rpx;
}
.invoice-row {
  display: flex;
  justify-content: space-between;
  gap: var(--gap-sm);
  padding: var(--gap-xs) 0;
}
.invoice-label {
  font-size: var(--font-size-body);
  color: var(--text-muted);
}
.invoice-value {
  font-size: var(--font-size-body);
  color: var(--text-primary);
  text-align: right;
  word-break: break-all;
}
.invoice-amount {
  font-size: var(--font-size-md);
  font-weight: 700;
  color: var(--text-primary);
}
.invoice-link {
  display: block;
  margin-top: var(--gap-sm);
  font-size: var(--font-size-sm);
  font-weight: 600;
  color: var(--color-link-secondary);
}
</style>
