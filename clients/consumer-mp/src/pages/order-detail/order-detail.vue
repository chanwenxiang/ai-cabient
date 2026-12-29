<template>
  <view class="page-root">
    <app-nav-bar title="订单详情" />
    <view class="page-body">
      <view v-if="loading && !order" class="loading"
        ><text>{{ UI_COPY.loading }}</text></view
      >
      <!-- 与审核详情/公告详情同一套错误态（共享 error-state）：缺订单编号 / 服务端 404 是入口问题，
           重试读的还是同一个参数 ⇒ 必然再失败，不给「重试」，给能走通的动作（MA-501 同族判据）。 -->
      <view v-else-if="error && !order" class="error">
        <error-state
          :title="error"
          :hint="errorHint"
          :show-retry="!loadNotFound && !needsLogin"
          :retrying="loading"
          @retry="reload"
        >
          <app-button v-if="needsLogin" label="去登录" @click="goLogin" />
          <app-button
            v-if="loadNotFound"
            variant="outline"
            label="返回订单列表"
            @click="goOrders"
          />
        </error-state>
      </view>
      <view v-else-if="order">
        <view v-if="refreshError" class="refresh-banner" role="status">
          <text>刷新失败，当前显示的是上次数据</text>
          <text role="button" class="refresh-retry" @click="reload">重试</text>
        </view>
        <view class="status-bar" :class="'status-' + (order?.status || '').toLowerCase()">
          <text class="status-icon">{{ statusIcon }}</text>
          <view class="status-copy">
            <text class="status-title">{{ statusTitle }}</text>
            <text class="status-detail">{{ statusDetail }}</text>
          </view>
        </view>

        <view class="section">
          <text class="section-title">商品清单</text>
          <view
            v-for="(item, idx) in order?.lines || []"
            :key="`${item.skuId || 'line'}-${item.batchNo || idx}`"
            class="item-row"
          >
            <image
              v-if="item.imageUrl"
              class="item-thumb"
              :src="absoluteImageUrl(item.imageUrl)"
              mode="aspectFill"
              aria-hidden="true"
            />
            <view v-else class="item-thumb item-mark" aria-hidden="true">{{
              (item.skuName || '商').slice(0, 1)
            }}</view>
            <view class="item-info">
              <text class="item-name">{{ item.skuName || '商品' }}</text>
              <text class="item-qty"
                >x{{ item.quantity }}{{ item.unit ? ` ${item.unit}` : '' }}</text
              >
              <text v-if="item.unitPriceCents != null" class="item-unit"
                >单价 {{ fmtMoney(item.unitPriceCents) }}</text
              >
            </view>
            <text class="item-price">{{ fmtMoney(item.lineAmountCents) }}</text>
          </view>
          <view v-if="!(order?.lines || []).length" class="empty-lines">本次未识别到取走商品</view>
          <view class="total-row">
            <text class="total-label">{{
              refundedShownCents > 0 ? '剩余商品合计' : '商品合计'
            }}</text>
            <text class="total-amount">{{
              fmtMoney(refundedShownCents > 0 ? remainingGrossCents : grossCents)
            }}</text>
          </view>
          <!-- MA-024：与购物结果页同口径把「会员 / 活动 / 券」三档摊开，
               任何一档为 0 就不占行；合计 − 各档 = 实付 必须能被用户自己算平。 -->
          <view v-if="memberShownCents > 0" class="discount-row">
            <text class="discount-label">会员优惠</text>
            <text class="discount-amount">减{{ fmtMoney(memberShownCents) }}</text>
          </view>
          <view v-if="activityShownCents > 0" class="discount-row">
            <text class="discount-label">活动优惠</text>
            <text class="discount-amount">减{{ fmtMoney(activityShownCents) }}</text>
          </view>
          <view v-if="couponShownCents > 0" class="discount-row">
            <text class="discount-label">优惠券抵扣</text>
            <text class="discount-amount">减{{ fmtMoney(couponShownCents) }}</text>
          </view>
          <!-- 优惠未用解释行：数据面无未用原因字段，按已有三档推导（见 bill-copy） -->
          <text v-if="discountHintText" class="discount-hint">{{ discountHintText }}</text>
          <view class="total-row pay">
            <text class="total-label">实付</text>
            <text class="total-amount">{{ fmtMoney(order?.totalAmountCents) }}</text>
          </view>
        </view>

        <view class="section">
          <text class="section-title">支付信息</text>
          <view class="info-row"
            ><text class="info-label">支付方式</text
            ><text class="info-value">{{ payChannelText }}</text></view
          >
          <!--
            微信支付分品牌标签（CB-067 规范 P14 订单完成页=标签 / P11 扣款成功页=基本说明）：
            支付方式为微信支付分时展示官方品牌标识，让用户明确「本次是先用后付」。
            🔴 只在 WECHAT 渠道展示——支付宝侧品牌体系不同（芝麻先享/信用代扣），
            不得套用微信支付分 logo（评审会判「支付渠道标识错用」）。
          -->
          <!-- #ifndef MP-ALIPAY -->
          <view v-if="showPayScoreTag" class="info-row">
            <text class="info-label">免密方式</text>
            <pay-score-tag variant="label" biz="先取后付" />
          </view>
          <!-- #endif -->
          <view v-if="order?.payTradeNo || order?.paymentOperationId" class="info-row"
            ><text class="info-label">流水号</text
            ><text class="info-value mono">{{
              displayBizNo(order?.payTradeNo || order?.paymentOperationId)
            }}</text></view
          >
          <view v-if="order?.createdAt" class="info-row"
            ><text class="info-label">下单时间</text
            ><text class="info-value">{{ formatTime(order.createdAt) }}</text></view
          >
          <view class="info-row"
            ><text class="info-label">扣款时间</text
            ><text class="info-value">{{
              order?.paidAt || order?.payTime ? formatTime(order.paidAt || order.payTime) : '未扣款'
            }}</text></view
          >
          <view
            v-if="order?.balanceBeforeCents != null && order?.balanceAfterCents != null"
            class="info-row"
            ><text class="info-label">余额变动</text
            ><text class="info-value"
              >{{ fmtMoney(order.balanceBeforeCents) }} →
              {{ fmtMoney(order.balanceAfterCents) }}</text
            ></view
          >
          <view
            v-if="
              order?.status === 'REFUNDED' ||
              order?.status === 'PARTIAL_REFUNDED' ||
              refundCents > 0
            "
            class="info-row"
          >
            <text class="info-label">退款</text>
            <text class="info-value pos"
              >{{
                order?.status === 'PARTIAL_REFUNDED' || order?.status === 'REFUNDED'
                  ? displayLabel('order_status', order.status)
                  : '有退款记录'
              }}{{ refundCents > 0 ? ` ${fmtMoney(refundCents)}` : '' }}</text
            >
          </view>
          <view
            v-if="order?.status === 'REFUNDED' || order?.status === 'PARTIAL_REFUNDED'"
            class="info-row"
          >
            <text class="info-label">退款时间</text>
            <text class="info-value">{{
              order?.refundedAt ? formatTime(order.refundedAt) : '处理中'
            }}</text>
          </view>
          <view
            v-if="
              order?.status === 'REFUNDED' ||
              order?.status === 'PARTIAL_REFUNDED' ||
              refundCents > 0
            "
            class="info-row"
          >
            <text class="info-label">退款进度</text>
            <text class="info-value refund-hint">{{ refundHintText }}</text>
          </view>
          <view class="info-row"
            ><text class="info-label">订单编号</text
            ><text class="info-value mono">{{ displayBizNo(order?.orderId) }}</text></view
          >
          <view class="info-row"
            ><text class="info-label">柜机</text
            ><text class="info-value mono">{{
              emptyDisplay(order?.deviceName || order?.deviceId, 'device')
            }}</text></view
          >
          <view v-if="order?.merchantName" class="info-row"
            ><text class="info-label">商户</text
            ><text class="info-value">{{ order.merchantName }}</text></view
          >
          <view v-if="invoiceInfo" class="info-row"
            ><text class="info-label">发票</text
            ><text class="info-value">{{ invoiceInfoText }}</text></view
          >
        </view>

        <view class="actions">
          <!-- A4 支付失败恢复：重试 / 换渠道直达（渠道弹层就在本页），不只弹 toast -->
          <view v-if="payFailureMessage" class="pay-failure">
            <text class="pay-failure-title">支付失败</text>
            <text class="pay-failure-detail">{{ payFailureMessage }}</text>
            <view class="pay-failure-actions">
              <app-button
                :block="false"
                :loading="paying"
                :disabled="paying"
                label="重试支付"
                @click="retryPay"
              />
              <app-button
                v-if="payChannelOptions.length >= 2"
                variant="ghost"
                :block="false"
                label="换支付方式"
                @click="showPayChannel = true"
              />
              <!-- 支付宝在线充值未开通时不给「去充值」死路，改如实说明 -->
              <app-button
                v-if="/余额不足/.test(payFailureMessage) && !rechargeUnavailable"
                variant="ghost"
                :block="false"
                label="去充值"
                @click="goRechargeForPay"
              />
              <text
                v-else-if="/余额不足/.test(payFailureMessage) && rechargeUnavailable"
                class="pay-failure-detail"
                >在线充值暂未开通，敬请期待；如需协助请联系客服。</text
              >
            </view>
          </view>
          <!-- 2026-12-13 CB-103 布局批：主行动通栏一行；退款 / 申诉 / 开票三个次要入口两列并排；
               帮助与客服降级为文字入口（改前 6 个整宽按钮竖排，占掉近半屏且主次不分）。 -->
          <view class="actions-main">
            <app-button v-if="order?.deviceId" label="再去本柜购物" @click="reopenCabinet" />
            <!-- 后端结算单待支付是 PENDING（SettlementOrderFinalizeService），UNPAID 为另一类应付单；两类都允许去支付 -->
            <app-button
              v-if="order?.status === 'PENDING' || order?.status === 'UNPAID'"
              :disabled="paying"
              :loading="paying"
              :label="paying ? '支付中…' : '去支付'"
              @click="payNow"
            />
          </view>
          <view class="actions-sub">
            <!-- 🔴 2026-12-14 CB-103 支付宝端修正：每个次要入口包一层页面级 .action-cell。
                 页面作用域样式够不到子组件根节点（app-button 只带自己的 data-v 作用域 id，见
                 shared-uni/app-button.vue 注释与 lessons #288），原先写在子组件根节点上的两列规则
                 在支付宝端静默失效（实测三个按钮退回整宽竖排）。包裹层是页面元素，两端都带页面
                 作用域 id；按钮自身默认满宽，撑满格子。 -->
            <view v-if="canRefund" class="action-cell">
              <app-button
                variant="danger-outline"
                :disabled="refundLoading || disputeLoading"
                :label="refundDone ? displayLabel('order_status', 'REFUNDED') : '立即退款'"
                @click="openRefund"
              />
            </view>
            <view v-if="canDispute" class="action-cell">
              <app-button
                variant="ghost"
                :disabled="disputeLoading || refundLoading"
                :label="
                  disputeFiled
                    ? '申诉已提交'
                    : autoRefundEnabled
                      ? '提交账单申诉'
                      : '申请退款 / 账单申诉'
                "
                @click="openDispute"
              />
            </view>
            <view v-if="canInvoice" class="action-cell">
              <app-button
                variant="ghost"
                :disabled="invoiceLoading || invoiceDone"
                :label="invoiceDone ? '已申请开票' : '申请开票'"
                @click="openInvoice"
              />
            </view>
          </view>
          <!-- 微信客服入口在「帮助与客服」页内，订单详情不再重复放在线客服按钮（2026-12-25 用户拍板）。 -->
          <app-button variant="text" label="帮助与客服" @click="goHelp" />
        </view>

        <!-- 2026-12-09 用户拍板：已有「帮助与客服」按钮直达客服页，底部这两行客服链接是冗余入口，删除。 -->
      </view>

      <view
        v-if="showInvoice"
        role="button"
        aria-label="关闭"
        class="dispute-mask"
        @click="closeInvoice"
      >
        <view role="button" class="dispute-panel" @click.stop>
          <text class="dispute-title">申请开票</text>
          <text class="dispute-sub">提交即受理，承诺 5 个工作日内交付电子发票至您填写的邮箱</text>
          <text class="field-label">抬头类型</text>
          <view class="chip-row">
            <text
              role="button"
              :class="['reason-chip', invoiceTitleType === 'PERSONAL' ? 'on' : '']"
              @click="invoiceTitleType = 'PERSONAL'"
              >个人</text
            >
            <text
              role="button"
              :class="['reason-chip', invoiceTitleType === 'ENTERPRISE' ? 'on' : '']"
              @click="invoiceTitleType = 'ENTERPRISE'"
              >企业</text
            >
          </view>
          <text class="field-label">发票抬头</text>
          <input
            v-model="invoiceTitle"
            class="dispute-input"
            maxlength="64"
            placeholder="个人姓名或公司全称"
          />
          <text class="field-label">{{
            invoiceTitleType === 'ENTERPRISE' ? '税号（企业必填）' : '税号（选填）'
          }}</text>
          <input
            v-model="invoiceTaxNo"
            class="dispute-input"
            maxlength="32"
            placeholder="纳税人识别号"
          />
          <text class="field-label">接收邮箱（选填）</text>
          <input
            v-model="invoiceEmail"
            class="dispute-input"
            maxlength="128"
            placeholder="发票发送邮箱"
          />
          <view class="dispute-actions">
            <app-button variant="outline" :block="false" label="取消" @click="closeInvoice" />
            <app-button
              :block="false"
              :loading="invoiceLoading"
              :label="invoiceLoading ? '提交中…' : '提交申请'"
              @click="submitInvoice"
            />
          </view>
        </view>
      </view>

      <OrderAppealSheet
        :visible="showDispute"
        surface="order-detail"
        :refund-mode="refundMode"
        :reason="disputeReason"
        :selected-label="selectedChip?.label ?? ''"
        :evidence="evidence"
        :dispute-loading="disputeLoading"
        :refund-loading="refundLoading"
        @close="closeDispute"
        @submit="submitAction"
        @update:reason="(v) => (disputeReason = v)"
        @clear="clearAppealText"
        @pick-chip="pickChip"
        @add-evidence="onAddEvidence"
        @remove-evidence="removeEvidence"
      >
        <template #partial>
          <view v-if="refundMode && refundLineRows.length" class="partial-block">
            <text class="field-label">退款范围</text>
            <view class="refund-scope" role="group" aria-label="选择退款范围">
              <view
                class="scope-option"
                :style="scopeStyle(!partialRefundEnabled)"
                role="button"
                aria-label="全额退款"
                @click="setRefundScope(false)"
              >
                <text>全额退款</text>
              </view>
              <view
                class="scope-option"
                :style="scopeStyle(partialRefundEnabled)"
                role="button"
                aria-label="按行退款"
                @click="setRefundScope(true)"
              >
                <text>按行退款</text>
              </view>
            </view>
            <text v-if="!partialRefundEnabled" class="hint">将退回本单全部可退金额</text>
            <view v-else class="partial-lines">
              <view v-for="row in refundLineRows" :key="row.skuId" class="partial-row">
                <text class="partial-name">{{ row.skuName }}</text>
                <text class="partial-meta">可退 {{ row.maxQty }}</text>
                <input
                  class="partial-qty"
                  type="number"
                  :value="String(row.qty)"
                  placeholder="数量"
                  @input="onPartialQtyInput(row, $event)"
                />
              </view>
            </view>
          </view>
        </template>
      </OrderAppealSheet>

      <view
        v-if="showPayChannel"
        role="button"
        aria-label="关闭支付方式选择"
        class="dispute-mask"
        @click="closePayChannel"
      >
        <view role="button" class="dispute-panel" @click.stop>
          <text class="dispute-title">选择支付方式</text>
          <text class="dispute-sub">
            仅对本单生效。选「账户余额」先花掉余额；选免密则按所选渠道扣款，若该渠道未开通会提示重新选择。
          </text>
          <view class="chip-row">
            <!-- 同申诉弹层：胶囊用 view，text 在小程序里不吃 flex-basis，会各占整行 -->
            <view
              v-for="opt in payChannelOptions"
              role="button"
              :key="opt.key"
              class="reason-chip"
              :class="{ busy: paying }"
              @click="submitPay(opt.key)"
              >{{ opt.label }}</view
            >
          </view>
          <text
            role="button"
            class="dispute-cancel"
            aria-label="取消支付方式选择"
            @click="closePayChannel"
            >取消</text
          >
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, computed, onMounted, onUnmounted } from 'vue';
import { absoluteImageUrl } from '@aicabinet/shared-uni/product-image';
import { showError, showSuccess, showConfirm, showLongError } from '@/utils/notify';
import { invoiceFormError } from '@/utils/invoice-form';
import { discountUnusedHint, refundChannelHint } from '@/utils/bill-copy';
import { onLoad, onPullDownRefresh, onShow } from '@dcloudio/uni-app';
import { displayLabel } from '@aicabinet/shared-dict';
import { currentPayChannelLabelPlatform, payChannelLabel } from '@/utils/pay-channel-label';
import { consumerApi } from '@/utils/consumer-api';
import {
  emptyDisplay,
  displayBizNo,
  formatDateTimeMinute,
  formatError,
  orderStatusLabel,
  fmtMoney
} from '@aicabinet/shared-uni/format';
import { buildRechargeUrl } from '@/utils/open-funnel';
import { queryGet } from '@aicabinet/shared-uni/query';
import { getRuntimeApi } from '@aicabinet/shared-uni/runtime-api';
import { isOrderTerminal, useAutoRefresh } from '@/composables/use-auto-refresh';
import { isOrderNotPendingError, isOrderPaidOnServer } from '@/composables/use-order-pay';
import type { AccountDto, OrderDetailDto } from '@aicabinet/shared-types';
import { loadConsumerFlags, payChannelSelectEnabled } from '@/utils/feature-flags';
import { isRechargeAvailable } from '@/utils/recharge-availability';
import {
  payChannelOptions as buildPayChannelOptions,
  shouldAskPayChannel
} from '@/utils/pay-channel';
import {
  applyChipToReason,
  DEFAULT_DISPUTE_CATEGORY,
  inferRestoreInventory,
  type DisputeReasonChip
} from '@/utils/dispute-form';
import {
  buildOrderRefundBody,
  buildOrderRefundLines,
  buildOrderRefundRows,
  canRefundOnOrderDetail,
  refundConfirmContent,
  refundIntentFingerprint,
  resolveRefundClientId,
  type OrderRefundRow
} from '@/utils/money-ui-contracts';
import {
  buildFileDisputeBody,
  seedDisputeForm,
  seedRefundForm,
  validateAppealForm
} from '@/utils/order-appeal';
import { consumerAppealErrorMessage } from '@/utils/dispute-copy';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import {
  pickAndUploadEvidence,
  evidenceFileIds,
  removeEvidenceAt,
  type LocalEvidence
} from '@/utils/dispute-evidence';
import OrderAppealSheet from '@/components/order-appeal-sheet.vue';
const orderId = ref('');
const order = ref<OrderDetailDto | null>(null);

/**
 * MA-024：把「会员 / 活动 / 券」三档摊开，且保证「商品合计 − 各档 = 实付」用户能自己算平。
 *
 * 会员档优先取账面 `memberDiscountCents`；账面为 0 时（现行结算把会员价直接算进单价，
 * 该列没有写入者——入账口径待人工定，见 rounds/R09 MA-023②）用
 * `原价毛额 − 实付 − 活动 − 券` 反推，避免用户看到「原价 3.50、活动减 1.00、实付 2.43」
 * 中间凭空少掉的 0.07。已退款单不反推（退款会让实付变小，会把退款额误标成会员优惠）。
 */
/** 非有限金额按 0 参与展示推导，禁止 NaN 污染合计/优惠行（Math.max(0, NaN) 仍是 NaN）。 */
function finiteCents(v: number | null | undefined): number {
  const n = Number(v ?? 0);
  return Number.isFinite(n) ? Math.max(0, n) : 0;
}
const grossCents = computed(() => {
  const o = order.value;
  if (!o) return 0;
  return finiteCents(o.grossAmountCents ?? o.originalAmountCents ?? o.totalAmountCents);
});
const activityShownCents = computed(() => finiteCents(order.value?.activityDiscountCents));
const couponShownCents = computed(() => finiteCents(order.value?.couponDiscountCents));
/**
 * MA-129（拍板：选②「补一行剩余合计」，不动资金算式）：
 * 部分退后后端把 member/activity 等比缩、gross **不缩**（OrderPaymentLedger 契约：毛额不随
 * 部分退款变小），于是「商品合计 − 三档」比实付多出一截，且退款行只交代现金退款额，
 * 用户算不平 MA-024 承诺的「合计 − 各档 = 实付」。
 * 不新增后端字段：剩余毛额由四列恒等式直接得出（剩余合计 = 实付 + 券 + 会员 + 活动）。
 */
const remainingGrossCents = computed(() => {
  // 实付缺失/非法时恒等式不成立：回退毛额，不拿三档优惠冒充剩余合计
  const total = order.value?.totalAmountCents;
  if (total == null || !Number.isFinite(Number(total))) return grossCents.value;
  return (
    finiteCents(total) + memberShownCents.value + activityShownCents.value + couponShownCents.value
  );
});
const refundedShownCents = computed(() => finiteCents(order.value?.refundedCents));
const memberShownCents = computed(() => {
  const o = order.value;
  if (!o) return 0;
  const booked = finiteCents(o.memberDiscountCents);
  if (booked > 0) return booked;
  if (finiteCents(o.refundedCents) > 0) return 0;
  const total = finiteCents(o.totalAmountCents);
  return Math.max(0, grossCents.value - total - activityShownCents.value - couponShownCents.value);
});
const discountHintText = computed(() =>
  discountUnusedHint({
    grossCents: grossCents.value,
    totalCents: order.value?.totalAmountCents,
    memberDiscountCents: memberShownCents.value,
    activityDiscountCents: activityShownCents.value,
    couponDiscountCents: couponShownCents.value
  })
);
/** 退款进度：明示渠道 + 预计到账（原支付渠道推导，见 bill-copy） */
const refundHintText = computed(() =>
  refundChannelHint(order.value?.payChannel, currentPayChannelLabelPlatform())
);
const loading = ref(true);
const error = ref('');
/** 已有订单快照时刷新失败的横幅（原先静默保留旧状态，用户以为是最新） */
const refreshError = ref('');
/**
 * 入口问题分型（决定错误态给不给「重试」，MA-501 同族判据）：缺订单编号 / 服务端 404 时
 * 重试读的还是同一个参数 ⇒ 不给「重试」，给「返回订单列表」。
 */
const loadNotFound = ref(false);
/**
 * 401（登录态失效）分型（2026-12-15 审查 P1-7）：本页原先没有任何登录引导，401 后只有
 * 「重试」，而重试读的还是同一张过期票据 ⇒ 永远同一个 401，用户被困在错误态。
 */
const needsLogin = ref(false);
const errorHint = computed(() =>
  loadNotFound.value
    ? '入口没有带订单编号，或该订单已不存在，请从订单列表重新进入'
    : '请检查网络后重试'
);
const showDispute = ref(false);
const refundMode = ref(false);
const disputeReason = ref('');
const disputeLoading = ref(false);
const refundLoading = ref(false);
const partialClientRefundId = ref('');
let partialRefundSequence = 0;

/**
 * 按行退款的客户端幂等键（`clientRefundId`）落盘。
 *
 * 🔴 2026-12-10 P3：原先是「一个订单一个 storage 键」，只在退款**成功**时清 ——
 * 用户开了按行退款面板又放弃（绝大多数），键就永久留着，单量越多键越多。
 * 现改为「有界索引」：只保留最近 {@link PARTIAL_REFUND_INDEX_MAX} 个订单的键，
 * 超出按最早写入淘汰；首次访问顺手把历史遗留的孤儿键扫掉（与 utils/popup-seen 同族做法）。
 * 语义不变：同一订单的同一次按行退款意图仍复用同一个键（重试=同一意图，服务端按幂等去重）。
 */
const PARTIAL_REFUND_KEY_PREFIX = 'partial_refund_request:';
const PARTIAL_REFUND_INDEX_KEY = 'partial_refund_request__index';
const PARTIAL_REFUND_INDEX_MAX = 20;
let partialRefundIndexSwept = false;

function partialRefundStorageKey(orderId: string) {
  return `${PARTIAL_REFUND_KEY_PREFIX}${orderId}`;
}

function readPartialRefundIndex(): string[] {
  try {
    const raw = uni.getStorageSync(PARTIAL_REFUND_INDEX_KEY);
    return Array.isArray(raw) ? raw.filter((v): v is string => typeof v === 'string' && !!v) : [];
  } catch {
    return [];
  }
}

function writePartialRefundIndex(list: string[]) {
  try {
    uni.setStorageSync(PARTIAL_REFUND_INDEX_KEY, list);
  } catch {
    /* 索引写失败不影响主流程：最坏是键不被淘汰 */
  }
}

/** 首次访问扫掉「不在索引里」的遗留键（只跑一次，读路径也要跑——否则老键永远没人清）。 */
function sweepPartialRefundOrphans(index: string[]) {
  if (partialRefundIndexSwept) return;
  partialRefundIndexSwept = true;
  try {
    const keys = (uni.getStorageInfoSync?.()?.keys || []) as string[];
    const keep = new Set(index);
    for (const key of keys) {
      if (!key.startsWith(PARTIAL_REFUND_KEY_PREFIX)) continue;
      const orderId = key.slice(PARTIAL_REFUND_KEY_PREFIX.length);
      if (!keep.has(orderId)) uni.removeStorageSync(key);
    }
  } catch {
    /* 读不到存储信息就跳过：只影响清理，不影响幂等语义 */
  }
}

/**
 * 命中已有键时把该订单补进索引（**不做孤儿清扫**）。
 *
 * 🔴 2026-12-12：索引写失败/部分丢失时，一个仍在途的意图键会在**别的订单**新建键时被清扫掉
 * ⇒ 用户重试拿到新键 ⇒ 服务端按 clientRefundId 去重失效 ⇒ 重复退款（资损）。
 * 与 utils/redeem-idempotency.ts 的 ensureIndexed 同款修法。
 */
function ensurePartialRefundIndexed(orderId: string) {
  const index = readPartialRefundIndex();
  if (index.includes(orderId)) return;
  const next = [...index, orderId];
  while (next.length > PARTIAL_REFUND_INDEX_MAX) {
    const evicted = next.shift();
    if (evicted) uni.removeStorageSync(partialRefundStorageKey(evicted));
  }
  writePartialRefundIndex(next);
}

function trackPartialRefundKey(orderId: string) {
  const index = readPartialRefundIndex();
  const next = [...index.filter((id) => id !== orderId), orderId];
  // 🔴 2026-12-12：keep 必须是**已含本次新增项**的索引——否则刚写进 storage 的键会被当孤儿删掉
  //（首次实现踩过：先写键再按旧索引清扫 ⇒ 第二次取键拿不到同一个键，幂等失效）。
  // 索引读不到/为空时一律不清扫：空索引不代表「没有在途键」，只代表索引丢了。
  if (index.length > 0) sweepPartialRefundOrphans(next);
  while (next.length > PARTIAL_REFUND_INDEX_MAX) {
    const evicted = next.shift();
    if (evicted) uni.removeStorageSync(partialRefundStorageKey(evicted));
  }
  writePartialRefundIndex(next);
}

function ensurePartialRefundId(orderId: string, fingerprint: string) {
  const key = partialRefundStorageKey(orderId);
  const raw = uni.getStorageSync(key);
  let saved: { fingerprint: string; clientRefundId: string } | null = null;
  if (typeof raw === 'string' && raw) {
    try {
      const parsed = JSON.parse(raw) as { fingerprint?: unknown; clientRefundId?: unknown };
      if (typeof parsed.fingerprint === 'string' && typeof parsed.clientRefundId === 'string') {
        saved = { fingerprint: parsed.fingerprint, clientRefundId: parsed.clientRefundId };
      }
    } catch {
      // 旧格式是无指纹的裸键：无法证明与当前意图相同，禁止跨意图复用、直接换新键
      saved = null;
    }
  }
  const resolved = resolveRefundClientId(
    saved,
    fingerprint,
    () => `${orderId}-${Date.now()}-${++partialRefundSequence}`
  );
  if (resolved.reused) {
    // 命中也补索引：避免索引缺失时被后续清扫当孤儿删掉
    ensurePartialRefundIndexed(orderId);
    return resolved.clientRefundId;
  }
  uni.setStorageSync(key, JSON.stringify({ fingerprint, clientRefundId: resolved.clientRefundId }));
  trackPartialRefundKey(orderId);
  return resolved.clientRefundId;
}

function clearPartialRefundId(orderId: string) {
  uni.removeStorageSync(partialRefundStorageKey(orderId));
  writePartialRefundIndex(readPartialRefundIndex().filter((id) => id !== orderId));
}

const paying = ref(false);
/** A4：支付失败恢复态（重试沿用上次渠道，换渠道走本页弹层） */
const payFailureMessage = ref('');
let lastPayChannel: string | null = null;
/** F6：结算页渠道选择弹层可见性 */
const showPayChannel = ref(false);
/** F6：账号状态（渠道就绪判据）；仅在开关打开时拉取，未取到时为 null ⇒ 不显示选择 */
const account = ref<AccountDto | null>(null);
/** F6：`consumer.pay_channel_select.enabled`；配置未取到恒为 false（fail-closed） */
const payChannelSelectOn = ref(false);
/** 支付宝在线充值是否未开通（支付失败「去充值」死路守卫，与 index/balance 同口径） */
const alipayPayLive = ref(false);
const flagsLoaded = ref(false);
const disputeFiled = ref(false);
const refundDone = ref(false);
const invoiceLoading = ref(false);
const invoiceDone = ref(false);
const showInvoice = ref(false);
const invoiceTitle = ref('');
const invoiceTitleType = ref<'PERSONAL' | 'ENTERPRISE'>('PERSONAL');
const invoiceTaxNo = ref('');
const invoiceEmail = ref('');
/** 已申请发票（listMyInvoices 按 orderId 匹配）：申请后回本页仍能看抬头/金额/状态/交付时间 */
type InvoiceInfo = Awaited<ReturnType<typeof consumerApi.listMyInvoices>>[number];
const invoiceInfo = ref<InvoiceInfo | null>(null);
const invoiceInfoText = computed(() => {
  const inv = invoiceInfo.value;
  if (!inv) return '';
  const parts = [inv.statusLabel || '已申请'];
  if (inv.title) parts.push(inv.title);
  if (inv.amountCents != null) parts.push(fmtMoney(inv.amountCents));
  if (inv.deliveredAt) parts.push(`交付于 ${formatTime(inv.deliveredAt)}`);
  else if (inv.promisedDeliverAt) {
    const promised = new Date(inv.promisedDeliverAt).getTime();
    parts.push(
      Number.isFinite(promised) && promised < Date.now()
        ? `原承诺 ${formatTime(inv.promisedDeliverAt)} 前交付，已逾期处理中`
        : `预计 ${formatTime(inv.promisedDeliverAt)} 前交付`
    );
  }
  return parts.join(' · ');
});
let invoiceLoadedFor = '';
async function loadInvoiceInfo(oid: string) {
  if (!oid || invoiceLoadedFor === oid) return;
  invoiceLoadedFor = oid;
  try {
    const rows = await consumerApi.listMyInvoices();
    if (orderId.value !== oid) return;
    // 同单可有多张（撤回后重开）：优先仍有效的那张；已撤回/作废/驳回的不得挡住重新申请
    // （发票页撤回文案承诺「可在订单详情重新申请」，原先任一历史发票即置 invoiceDone）。
    const mine = (rows || []).filter((r) => r.orderId === oid);
    const inactive = ['WITHDRAWN', 'CANCELLED', 'CANCELED', 'REJECTED', 'VOID', 'FAILED'];
    const active = mine.find(
      (r) =>
        !inactive.includes(
          String(r.status || '')
            .trim()
            .toUpperCase()
        )
    );
    invoiceInfo.value = active || mine[0] || null;
    invoiceDone.value = !!active;
  } catch {
    invoiceLoadedFor = '';
  }
}
const selectedCategory = ref('USER_APPEAL');
const selectedChip = ref<DisputeReasonChip | null>(null);
const evidence = ref<LocalEvidence[]>([]);

/** 合并 onLoad/onShow 同刻并发，避免首屏打两次订单详情 */
let bootstrapPromise: Promise<void> | null = null;
let bootstrapTarget = '';

function currentPageOptions(): Record<string, string | undefined> {
  const pages = getCurrentPages();
  const cur = pages[pages.length - 1] as { options?: Record<string, string> } | undefined;
  return cur?.options || {};
}

function resolveOrderId(opt?: Record<string, string | undefined>): string {
  const merged = { ...currentPageOptions(), ...opt };
  const fromOpt = String(merged.orderId || merged.id || '').trim();
  if (fromOpt) return fromOpt;
  const location = getRuntimeApi('location') as { hash?: string; search?: string } | undefined;
  if (location != null) {
    try {
      const hash = String(location.hash || '');
      const hashQuery = hash.includes('?') ? hash.slice(hash.indexOf('?') + 1) : '';
      const search = String(location.search || '').replace(/^\?/, '');
      const fromUrl =
        queryGet(hashQuery || search, 'orderId') || queryGet(hashQuery || search, 'id');
      if (fromUrl.trim()) return fromUrl.trim();
    } catch {
      /* keep fallback */
    }
  }
  return String(orderId.value || '').trim();
}

// 请求序号守卫（2026-11-10 审计 §7#5）：退款/争议动作后的 reload 与 onShow/bootstrap
// 的 reload 可能并发，旧响应不得覆盖新快照（同 orders.vue 口径）。
// 声明必须先于 onLoad/onShow 注册 —— H5 端回调可在 setup 期间同步触发（R10-1 同科，
// e2e-h5 TC-QUAL-001 对 messages.vue 实证），bootstrap → reload() 读 reloadSeq 会撞 TDZ。
let reloadSeq = 0;

async function bootstrap(opt?: Record<string, string | undefined>) {
  const nextId = resolveOrderId(opt);
  if (!nextId) {
    orderId.value = '';
    error.value = '找不到这个订单';
    loadNotFound.value = true;
    loading.value = false;
    return;
  }
  // H5 同页改 hash/query 时 onLoad 可能不触发；同单 onShow 需拉最新状态
  if (bootstrapPromise && bootstrapTarget === nextId) {
    await bootstrapPromise;
    return;
  }
  const idChanged = nextId !== orderId.value;
  orderId.value = nextId;
  if (idChanged) {
    // 换单清旧单快照/申诉态，防弱网下新单号配旧单内容、旧退款意图串单
    order.value = null;
    invoiceInfo.value = null;
    invoiceDone.value = false;
    invoiceLoadedFor = '';
    disputeFiled.value = false;
    refundDone.value = false;
    showDispute.value = false;
    showPayChannel.value = false;
    // 开票弹层/表单与支付失败态同属旧单：不清会拿旧抬头给新单开票、旧失败横幅挂新单
    showInvoice.value = false;
    invoiceTitle.value = '';
    invoiceTaxNo.value = '';
    invoiceEmail.value = '';
    payFailureMessage.value = '';
    lastPayChannel = null;
    refundMode.value = false;
    selectedCategory.value = 'USER_APPEAL';
    disputeReason.value = '';
    selectedChip.value = null;
    evidence.value = [];
    // refundLineRows/partialRefundEnabled 声明在本函数之后且 openRefund 时会 syncRefundLines 重建，
    // 这里不引用，防 H5 onShow 同步触发时撞 TDZ。
    partialClientRefundId.value = '';
  }
  // 每次回到本页重拉发票状态：在发票页撤回后返回，须能重新申请（轮询 reload 不走这里）
  invoiceLoadedFor = '';
  bootstrapTarget = nextId;
  bootstrapPromise = (async () => {
    void loadPublicFlags();
    await reload();
  })().finally(() => {
    if (bootstrapTarget === nextId) {
      bootstrapPromise = null;
      bootstrapTarget = '';
    }
  });
  await bootstrapPromise;
}

onLoad((opt) => {
  void bootstrap(opt);
});

onShow(() => {
  void bootstrap(currentPageOptions());
});

function onHashChange() {
  void bootstrap();
}

onMounted(() => {
  if (typeof globalThis !== 'undefined') {
    globalThis.addEventListener('hashchange', onHashChange);
  }
});

onUnmounted(() => {
  if (typeof globalThis !== 'undefined') {
    globalThis.removeEventListener('hashchange', onHashChange);
  }
});

// 后端结果是异步到达的（落单 → 审核 → 扣款 → 退款）：未到终态就每 3 秒静默跟进一次。
// reload() 本身可静默重入（已有单时不闪 loading、失败不覆盖画面），直接作为 tick 动作。
useAutoRefresh({
  intervalMs: 3000,
  load: reload,
  shouldContinue: () => {
    // 🔴 2026-12-10 审查 §14 P3：订单 404 / 缺 orderId 时 `order` 恒为 null，而
    // `isOrderTerminal(undefined)` 按设计返回 false（「无订单/缺状态一律视为未终态」）
    // ⇒ 每 3s 空转到 180s 上限（约 60 次必然 404 的请求）。确定取不到时直接停表
    // （与 dispute/detail 的 `unresolvable` 同款）。初次加载中 `loadNotFound` 仍为 false，轮询不受影响。
    if (loadNotFound.value) return false;
    return !isOrderTerminal(order.value?.status);
  },
  maxDurationMs: 180_000,
  canRefresh: () =>
    !showDispute.value &&
    !showInvoice.value &&
    !showPayChannel.value &&
    !disputeLoading.value &&
    !refundLoading.value &&
    !paying.value &&
    !invoiceLoading.value
});

onPullDownRefresh(() => reload().finally(() => uni.stopPullDownRefresh()));

/**
 * 公开配置 → 支付渠道选择开关（F6）。
 *
 * 🔴 2026-12-10 审查 §14 P3：原函数名 `loadSupportPhone`（客服电话行 12-09 已删，名字与注释都过期），
 * 且每次 bootstrap（onLoad / onShow / hashchange）都直打 `consumerPublicConfig()`。
 * 现改走 `loadConsumerFlags()` 进程内缓存（命中即零请求，失败 30s 负缓存窗口内不重试），
 * 与其它页同口径；不再需要 `seedConsumerFlags`（缓存由 loadConsumerFlags 自己填）。
 */
async function loadPublicFlags() {
  try {
    const cfg = await loadConsumerFlags();
    alipayPayLive.value = cfg?.alipayPayLive === 'true';
    flagsLoaded.value = true;
    payChannelSelectOn.value = payChannelSelectEnabled();
    if (payChannelSelectOn.value) {
      await loadPayChannels();
    }
  } catch {
    /* keep defaults */
  }
}

/**
 * 渠道选择所需的账号状态（F6）。
 *
 * 🔴 **仅在开关打开时调用** —— 开关关闭时一个多余请求都不发，行为与接入前完全一致。
 * 取不到（未登录/网络失败）⇒ 保持 `null` ⇒ `payChannelOptions` 为空 ⇒ 退回「直接补缴」。
 */
async function loadPayChannels() {
  try {
    account.value = await consumerApi.account();
  } catch {
    account.value = null;
  }
}

async function reload() {
  if (!orderId.value) {
    error.value = '找不到这个订单';
    loadNotFound.value = true;
    loading.value = false;
    return;
  }
  const seq = ++reloadSeq;
  if (!order.value) loading.value = true;
  error.value = '';
  loadNotFound.value = false;
  needsLogin.value = false;
  try {
    const next = await consumerApi.getOrder(orderId.value);
    if (seq !== reloadSeq) return;
    order.value = next;
    refreshError.value = '';
    void loadInvoiceInfo(orderId.value);
    if (order.value?.status === 'DISPUTED') disputeFiled.value = true;
    if (order.value?.status === 'REFUNDED') {
      refundDone.value = true;
      disputeFiled.value = true;
    }
    // 服务端已支付/退款时旧「支付失败」横幅必须撤下，否则诱导重复补缴
    if (['PAID', 'COMPLETED', 'REFUNDED', 'PARTIAL_REFUNDED'].includes(order.value?.status || '')) {
      payFailureMessage.value = '';
    }
  } catch (e) {
    if (seq !== reloadSeq) return;
    if (order.value) refreshError.value = e instanceof Error ? e.message : '刷新失败';
    if (!order.value) {
      // mp 请求层（createMpApiError）把 HTTP 状态码挂在 e.status 上；404 ⇒ 订单不存在，重试必然再 404
      loadNotFound.value = (e as { status?: number }).status === 404;
      // 2026-12-15 审查 P1-7：401 ⇒ 给「去登录」，不再给必然再 401 的「重试」
      needsLogin.value = (e as { status?: number }).status === 401;
      error.value = e instanceof Error ? e.message : '加载失败';
    }
  } finally {
    if (seq === reloadSeq) loading.value = false;
  }
}

function goOrders() {
  uni.switchTab({ url: '/pages/orders/orders' });
}

/** 2026-12-15 审查 P1-7：401 后的登录入口（登录页「返回」已改为回首页，不会再弹回本页）。 */
function goLogin() {
  const oid = String(orderId.value || order.value?.orderId || '').trim();
  const target = oid
    ? `/pages/order-detail/order-detail?orderId=${encodeURIComponent(oid)}`
    : '/pages/order-detail/order-detail';
  uni.navigateTo({
    url: '/pages/login/login?redirect=' + encodeURIComponent(target)
  });
}

const statusIcon = computed(() => {
  const map: Record<string, string> = {
    paid: '✓',
    completed: '✓',
    refunded: '↩',
    partial_refunded: '↩',
    disputed: '!',
    pending: '…',
    unpaid: '…',
    processing: '…',
    failed: '✕',
    cancelled: '无'
  };
  // 未知/待支付不得默认成功勾（与结果页 resultOrderHeader 同口径）
  return map[(order.value?.status || '').toLowerCase()] || '?';
});

const statusTitle = computed(() => orderStatusLabel(order.value?.status) || '订单详情');

const refundCents = computed(() => {
  const o = order.value;
  if (!o) return 0;
  // M-6：只信服务端 refundedCents
  const n = Number(o.refundedCents ?? 0);
  return Number.isFinite(n) && n > 0 ? n : 0;
});

const canDispute = computed(() => {
  const s = order.value?.status;
  if (!order.value?.sessionId || disputeFiled.value) return false;
  if (
    s === 'REFUNDED' ||
    s === 'PARTIAL_REFUNDED' ||
    s === 'DISPUTED' ||
    s === 'CANCELLED' ||
    s === 'FAILED'
  ) {
    return false;
  }
  return s === 'PAID' || s === 'COMPLETED';
});

const autoRefundEnabled = computed(() => order.value?.refundPolicy !== 'DISPUTE_ONLY');

const canRefund = computed(() =>
  canRefundOnOrderDetail({
    status: order.value?.status,
    orderId: order.value?.orderId,
    refundDone: refundDone.value,
    refundPolicy: order.value?.refundPolicy
  })
);

const canInvoice = computed(() => {
  const s = order.value?.status;
  return (
    !!order.value?.orderId &&
    !invoiceDone.value &&
    (s === 'PAID' || s === 'COMPLETED' || s === 'PARTIAL_REFUNDED') &&
    (order.value?.totalAmountCents ?? 0) > 0
  );
});

function openInvoice() {
  invoiceTitle.value = '';
  invoiceTitleType.value = 'PERSONAL';
  invoiceTaxNo.value = '';
  invoiceEmail.value = '';
  showInvoice.value = true;
}

function closeInvoice() {
  showInvoice.value = false;
}

async function submitInvoice() {
  if (invoiceLoading.value) return;
  const oid = order.value?.orderId;
  if (!oid) return;
  const title = invoiceTitle.value.trim();
  const taxNo = invoiceTaxNo.value.trim();
  const email = invoiceEmail.value.trim();
  const formErr = invoiceFormError({ title, taxNo, email, titleType: invoiceTitleType.value });
  if (formErr) {
    showError(formErr);
    return;
  }
  invoiceLoading.value = true;
  try {
    await consumerApi.applyInvoice(oid, {
      title,
      titleType: invoiceTitleType.value,
      taxNo: taxNo || undefined,
      email: email || undefined
    });
    // 在途期间已换单：旧单开票结果不得写进新单页面状态
    if (orderId.value !== oid) return;
    invoiceDone.value = true;
    invoiceLoadedFor = '';
    void loadInvoiceInfo(oid);
    showInvoice.value = false;
    showSuccess('开票申请已受理，承诺 5 个工作日内交付');
  } catch (e: unknown) {
    showLongError(e, '提交失败');
  } finally {
    invoiceLoading.value = false;
  }
}
const refundLineRows = ref<OrderRefundRow[]>([]);
const partialRefundEnabled = ref(false);

function syncRefundLines() {
  partialRefundEnabled.value = false;
  partialClientRefundId.value = '';
  refundLineRows.value = buildOrderRefundRows(order.value?.lines || [], false);
}

function setRefundScope(partial: boolean) {
  partialRefundEnabled.value = partial;
  partialClientRefundId.value = '';
  if (!partial) return;
  // 幂等键不在选范围时预生成：那时行/数量/原因还没定，预生成的键会被不同意图复用。
  // 提交时按意图指纹取键（同意图复用、异意图换新）。
  for (const row of refundLineRows.value) {
    if (row.qty <= 0) row.qty = row.maxQty;
  }
}

function scopeStyle(active: boolean) {
  return active
    ? {
        borderColor: 'var(--brand)',
        background: 'var(--brand-soft)',
        color: 'var(--brand)',
        fontWeight: 600
      }
    : {};
}

function onPartialQty(row: OrderRefundRow, e: unknown) {
  const ev = e as { detail?: { value?: string }; target?: { value?: string } };
  const raw = String(ev?.detail?.value ?? ev?.target?.value ?? '').trim();
  if (!raw) {
    row.qty = 0;
    return;
  }
  if (!/^\d+$/.test(raw)) {
    showError('请输入有效退款数量');
    row.qty = 0;
    return;
  }
  row.qty = Math.min(row.maxQty, Number.parseInt(raw, 10));
}

/** 模板内联适配器（2026-10-23 第五轮审计）：Vue 模板表达式不支持 TS 类型字面量
 * 花括号，@input 事件经此转入 onPartialQty，避免为绕开类型报错而写 any。 */
function onPartialQtyInput(row: OrderRefundRow, e: unknown) {
  onPartialQty(row, e);
}

const statusDetail = computed(() => {
  if (order.value?.status === 'PAID' || order.value?.status === 'COMPLETED') {
    return autoRefundEnabled.value
      ? '关门自动扣款成功，如有疑问可立即退款或提交申诉'
      : '关门自动扣款成功，如有疑问请提交账单申诉，由运营审核后退款';
  }
  if (order.value?.status === 'REFUNDED') return refundHintText.value;
  if (order.value?.status === 'PARTIAL_REFUNDED') return `本单已部分退款 · ${refundHintText.value}`;
  if (order.value?.status === 'DISPUTED') return '账单审核中，请耐心等待';
  if (order.value?.status === 'PENDING' || order.value?.status === 'UNPAID') {
    return '订单待支付，请完成补扣后再继续购物';
  }
  if (order.value?.status === 'PROCESSING') return '订单处理中，请稍候刷新查看结果';
  if (order.value?.status === 'FAILED') return '本次结算未完成，如已扣款请提交申诉或联系客服';
  if (order.value?.status === 'CANCELLED') return '本次购物已取消，未产生扣款';
  return '';
});

const payChannelText = computed(() => {
  const ch = order.value?.payChannel;
  if (!ch) return '未记录';
  return payChannelLabel(ch, '未知渠道');
});

/** 退款确认弹窗里复述的「支付方式」标签：字典解析不出（含 UNKNOWN）就不带括号，不写「未知」 */
const refundRouteLabel = computed(() => {
  const ch = order.value?.payChannel;
  return ch && ch !== 'UNKNOWN' ? payChannelLabel(ch, '') : '';
});

/**
 * 是否展示微信支付分品牌标签（CB-067 规范 P11/P14）。
 * 🔴 仅 WECHAT 渠道——支付宝侧品牌体系不同，不得套用微信支付分 logo。
 */
const showPayScoreTag = computed(() => order.value?.payChannel === 'WECHAT');

/**
 * 结算页可选的支付方式（F6）。规则在 `@/utils/pay-channel`（纯函数，有单测）——
 * 就绪判据与后端 `PayScoreService.isChannelUsable` 同源，前端不另立一套。
 */
// 微信小程序内不存在支付宝渠道（2026-12-09 F5）：选择列表按平台过滤。
let isMpWeixin = false;
// #ifdef MP-WEIXIN
isMpWeixin = true;
// #endif
let isMpAlipay = false;
// #ifdef MP-ALIPAY
isMpAlipay = true;
// #endif
const payChannelOptions = computed(() =>
  buildPayChannelOptions(account.value, isMpWeixin ? 'weixin' : isMpAlipay ? 'alipay' : 'other')
);
const rechargeUnavailable = computed(
  () =>
    isMpAlipay &&
    flagsLoaded.value &&
    !isRechargeAvailable({ alipayPayLive: String(alipayPayLive.value) }, 'alipay')
);

function formatTime(t?: string) {
  return formatDateTimeMinute(t, '暂无');
}

function openDispute() {
  const seed = seedDisputeForm();
  refundMode.value = seed.refundMode;
  disputeReason.value = seed.disputeReason;
  selectedCategory.value = seed.selectedCategory;
  selectedChip.value = seed.selectedChip;
  evidence.value = [];
  showDispute.value = true;
}

function openRefund() {
  const seed = seedRefundForm();
  refundMode.value = seed.refundMode;
  disputeReason.value = seed.disputeReason;
  selectedCategory.value = seed.selectedCategory;
  selectedChip.value = seed.selectedChip;
  evidence.value = [];
  syncRefundLines();
  showDispute.value = true;
}

/**
 * 「去支付」：
 * - 开关关 / 可用渠道 < 2 ⇒ 直接补缴（渠道由服务端自动决策）—— 与接入前一致；
 * - 开关开且 ≥2 个可用渠道 ⇒ 先弹选择，避免替用户决定用哪个渠道扣钱。
 */
async function payNow() {
  if (!order.value?.orderId || paying.value) return;
  if (shouldAskPayChannel(payChannelSelectOn.value, payChannelOptions.value)) {
    showPayChannel.value = true;
    return;
  }
  await submitPay(null);
}

/**
 * 提交补缴。{@code channel} 非空时为用户**显式选择**的渠道；
 * 服务端只按该渠道扣款、不降级（未就绪返回 412，此处按普通错误提示用户改选）。
 */
async function submitPay(channel: string | null) {
  const oid = order.value?.orderId;
  if (!oid || paying.value) return;
  paying.value = true;
  lastPayChannel = channel;
  try {
    const payResult = await consumerApi.payOrder(oid, channel || undefined);
    if (orderId.value !== oid) return;
    showPayChannel.value = false;
    const payStatus = String(payResult?.status || '').toUpperCase();
    if (payStatus === 'PAID' || payStatus === 'COMPLETED' || payStatus === 'DISPUTED') {
      payFailureMessage.value = '';
      showSuccess('支付成功');
    } else if (payStatus === 'PENDING' || payStatus === 'PROCESSING') {
      payFailureMessage.value = '';
      showSuccess('支付已受理，确认到账后自动更新');
    } else {
      payFailureMessage.value = '支付结果待确认，请稍后刷新订单查看';
    }
    await reload();
  } catch (e) {
    if (orderId.value !== oid) return;
    if (isOrderNotPendingError(e) && (await isOrderPaidOnServer(oid))) {
      showPayChannel.value = false;
      payFailureMessage.value = '';
      showSuccess('本单已支付');
      await reload();
      return;
    }
    // A4：失败落恢复横幅（重试/换渠道/去充值直达），并补拉渠道选项供换渠道
    showPayChannel.value = false;
    payFailureMessage.value = formatError(e);
    if (!account.value) void loadPayChannels();
  } finally {
    paying.value = false;
  }
}

function retryPay() {
  void submitPay(lastPayChannel);
}

function goRechargeForPay() {
  uni.navigateTo({ url: buildRechargeUrl({ deviceId: order.value?.deviceId }) });
}

function closePayChannel() {
  showPayChannel.value = false;
}

function closeDispute() {
  if (refundLoading.value || disputeLoading.value) return;
  showDispute.value = false;
}

/**
 * v2（2026-10-08 用户实测否决旧交互）：快捷选项=单选快填+可点掉。
 * 旧版按 category 高亮（3 类 × 每类 2 条 ⇒ 点一条亮俩）且「；」追加永不取消。
 */
function pickChip(chip: DisputeReasonChip) {
  const wasSelected = selectedChip.value?.label === chip.label;
  if (wasSelected) {
    selectedChip.value = null;
    selectedCategory.value = DEFAULT_DISPUTE_CATEGORY;
  } else {
    selectedCategory.value = chip.category;
    selectedChip.value = chip;
  }
  disputeReason.value = applyChipToReason(disputeReason.value, chip, wasSelected);
}

/** 「清空」：仅清说明+取消选中（分类回落兜底）；证据图有独立删除流程，不在此清。 */
function clearAppealText() {
  disputeReason.value = '';
  selectedChip.value = null;
  selectedCategory.value = DEFAULT_DISPUTE_CATEGORY;
}

async function onAddEvidence() {
  evidence.value = await pickAndUploadEvidence(evidence.value, 5, (items) => {
    evidence.value = items;
  });
}

async function removeEvidence(idx: number) {
  const confirmed = await showConfirm({
    title: '删除图片',
    content: '确定删除这张申诉附图吗？',
    confirmText: '删除',
    cancelText: '保留'
  });
  if (!confirmed) return;
  evidence.value = removeEvidenceAt(evidence.value, idx);
}

async function submitAction() {
  if (refundMode.value) await submitRefund();
  else await submitDispute();
}

async function submitDispute() {
  if (disputeLoading.value || refundLoading.value) return;
  const oid = order.value?.orderId;
  const sessionId = order.value?.sessionId;
  const reason = disputeReason.value.trim();
  if (!sessionId) {
    showError('缺少订单信息');
    return;
  }
  const formErr = validateAppealForm(reason, evidence.value, 'dispute');
  if (formErr) {
    showError(formErr);
    return;
  }
  disputeLoading.value = true;
  try {
    await consumerApi.fileDispute(
      buildFileDisputeBody({
        sessionId,
        reason,
        category: selectedCategory.value,
        evidenceFileIds: evidenceFileIds(evidence.value)
      })
    );
    if (orderId.value !== oid) return;
    disputeFiled.value = true;
    showDispute.value = false;
    showSuccess('申诉已提交');
    await reload();
  } catch (e) {
    if (orderId.value !== oid) return;
    showError(consumerAppealErrorMessage(e, '提交失败'));
    // 结果未知时回读同步：服务端已受理则状态切 DISPUTED，不诱导重复申诉
    await reload();
  } finally {
    disputeLoading.value = false;
  }
}

function orderRefundConfirmContent(
  isPartial: boolean,
  restoreInventory: boolean | undefined,
  lineCount: number,
  estimatedCents?: number | null
): string {
  return refundConfirmContent({
    isPartial,
    restoreInventory,
    lineCount,
    // 全额 = 服务端净实付；按行 = MA-512 服务端只读预估（与写侧同口径，前端不自算）；
    // 预估失败时 estimatedCents 为 null ⇒ 降级为「不写金额」文案。
    refundAmountCents: estimatedCents,
    payChannelLabel: refundRouteLabel.value
  });
}

async function submitRefund() {
  // 入口第一行同步占门闩，覆盖预估/确认弹窗/请求全程：旧实现确认后才置位，
  // 预估与弹窗期间连点可并发两条退款。与申诉互斥（同 submitDispute）。
  if (refundLoading.value || disputeLoading.value) return;
  refundLoading.value = true;
  const oid = order.value?.orderId;
  try {
    const reason = disputeReason.value.trim();
    if (!oid) {
      showError('缺少订单编号');
      return;
    }
    const formErr = validateAppealForm(reason, evidence.value, 'refund');
    if (formErr) {
      showError(formErr);
      return;
    }
    const restoreInventory = inferRestoreInventory(reason, selectedChip.value);
    const lines = partialRefundEnabled.value
      ? buildOrderRefundLines({
          rows: refundLineRows.value.map((r) => ({ skuId: r.skuId, qty: r.qty })),
          restoreInventory
        })
      : [];
    if (partialRefundEnabled.value && lines.length === 0) {
      showError('请至少选择一件退款商品');
      return;
    }
    const isPartial = lines.length > 0;
    const evidenceIds = evidenceFileIds(evidence.value);
    // MA-512：按行分支先取服务端预估金额（与写侧同口径）。失败不阻塞退款，只降级为不写金额。
    let estimatedCents: number | null = null;
    // W-10：全额也走服务端预估（净实收剩余），不再拿订单总额冒充到账额。
    {
      try {
        const estimate = await consumerApi.estimateRefund(oid, {
          reason,
          evidenceFileIds: evidenceIds,
          restoreInventory,
          lines
        });
        estimatedCents = estimate?.refundCents ?? null;
      } catch (e) {
        console.warn('退款预估失败，确认弹窗降级为不写金额', e);
      }
    }
    const confirmed = await showConfirm({
      title: isPartial ? '确认按行退款' : '确认退款',
      content: orderRefundConfirmContent(isPartial, restoreInventory, lines.length, estimatedCents),
      confirmText: '确认退款'
    });
    if (!confirmed) return;
    // 预估/确认弹窗期间已换单：确认的金额属于旧单，禁止在新单页面上把旧单退掉
    if (orderId.value !== oid) {
      showError('订单已切换，请重新确认退款');
      return;
    }
    const fingerprint = refundIntentFingerprint({
      orderId: oid,
      scope: isPartial ? 'PARTIAL' : 'FULL',
      lines,
      reason,
      restoreInventory
    });
    const clientRefundId = ensurePartialRefundId(oid, fingerprint);
    partialClientRefundId.value = clientRefundId;
    const result = await consumerApi.refundOrder(
      oid,
      buildOrderRefundBody({
        reason,
        evidenceFileIds: evidenceIds,
        restoreInventory,
        lines: isPartial ? lines : undefined,
        clientRefundId
      })
    );
    clearPartialRefundId(oid);
    if (orderId.value !== oid) return;
    partialClientRefundId.value = '';
    refundDone.value = true;
    disputeFiled.value = true;
    showDispute.value = false;
    showSuccess(result.message || '退款成功');
    await reload();
  } catch (e) {
    if (orderId.value !== oid) return;
    showError(consumerAppealErrorMessage(e, '退款失败'));
    // 结果未知先回读：已退则刷新可退行/状态，避免按旧 maxQty 重复按行退款
    await reload();
    if (partialRefundEnabled.value) syncRefundLines();
  } finally {
    refundLoading.value = false;
  }
}

function reopenCabinet() {
  const id = order.value?.deviceId;
  if (!id) {
    showError('缺少柜机编号');
    return;
  }
  uni.setStorageSync('reopen_device_id', id);
  uni.switchTab({ url: '/pages/index/index' });
}

function goHelp() {
  uni.navigateTo({ url: '/pages/help/help' });
}
</script>

<style scoped>
.page-root {
  padding: 0;
  background: var(--card-bg);
  /* 用 100% 贴齐 page 高度；100vh 在桌面手机框内会撑出多余内滚动条 */
  min-height: 100%;
  box-sizing: border-box;
}
.page-body {
  padding: 20rpx 20rpx calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.loading,
.error {
  text-align: center;
  padding: 80rpx 0;
  color: var(--text-subtle);
  font-size: var(--font-size-md);
}
.empty-lines {
  font-size: var(--font-size-body);
  color: var(--text-subtle);
  padding: 12rpx 0;
}
.refresh-banner {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--gap-sm);
  margin-bottom: 20rpx;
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
}
.status-bar {
  display: flex;
  align-items: center;
  background: var(--card-bg);
  border-radius: var(--radius-panel);
  padding: 30rpx;
  margin-bottom: 20rpx;
}
.status-bar.status-paid,
.status-bar.status-completed {
  background: linear-gradient(135deg, var(--brand-soft), var(--white));
}
.status-bar.status-refunded {
  background: linear-gradient(135deg, var(--warning-soft), var(--white));
}
.status-icon {
  width: 60rpx;
  height: 60rpx;
  border-radius: var(--radius-card);
  display: flex;
  align-items: center;
  justify-content: center;
  font-size: var(--font-size-xl);
  font-weight: 700;
  margin-right: 20rpx;
  background: linear-gradient(135deg, var(--brand), var(--brand));
  color: var(--white);
  flex-shrink: 0;
}
.status-bar.status-refunded .status-icon {
  background: var(--accent-orange);
}
.status-title {
  font-size: var(--font-size-xl);
  font-weight: 600;
  display: block;
}
.status-detail {
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  margin-top: 4rpx;
  display: block;
}
.section {
  background: var(--card-bg);
  border-radius: var(--radius-panel);
  padding: var(--gap-md);
  margin-bottom: 20rpx;
}
.section-title {
  font-size: var(--font-size-md);
  font-weight: 600;
  margin-bottom: var(--gap-sm);
  display: block;
  color: var(--text-primary);
}
.item-row {
  display: flex;
  justify-content: space-between;
  align-items: center;
  padding: 14rpx 0;
  border-bottom: 1rpx solid var(--color-border-subtle);
  gap: var(--gap-sm);
}
.item-thumb {
  width: 80rpx;
  height: 80rpx;
  border-radius: var(--radius-control);
  background: var(--brand-soft);
  flex-shrink: 0;
}
/* 演示 SKU 本地图已下线（2026-10-24）：无图商品用首字占位 */
.item-mark {
  display: flex;
  align-items: center;
  justify-content: center;
  color: var(--brand);
  font-size: var(--font-size-md);
  font-weight: 700;
}
.item-info {
  flex: 1;
  min-width: 0;
}
.item-name {
  font-size: var(--font-size-md);
  display: block;
}
.item-qty {
  font-size: var(--font-size-caption);
  color: var(--text-subtle);
  margin-left: 12rpx;
}
.item-unit {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.item-price {
  font-size: var(--font-size-md);
  font-weight: 500;
}
.total-row {
  display: flex;
  justify-content: space-between;
  padding: 20rpx 0 0;
}
.total-row.pay {
  padding-top: 12rpx;
  border-top: 1rpx solid var(--card-border);
  margin-top: var(--gap-xs);
}
/*
 * 金额用色（2026-12-05 用户拍板，CB-095）：合计与实付都用一级文字色，红色只留给真正的警示，
 * 免得与同页的退款入口、「需要关注」提示抢同一个语义；实付是这页用户最该看清的数字，
 * 用最大字号。原先是「合计红、实付青绿、实付反而更小」，层级倒置。
 */
.total-row.pay .total-amount {
  color: var(--text-primary);
  font-size: var(--font-size-display-sm);
}
.total-label {
  font-size: var(--font-size-md);
  font-weight: 600;
}
.total-amount {
  font-size: var(--font-size-h3);
  font-weight: 700;
  color: var(--text-primary);
  font-variant-numeric: tabular-nums;
}
.discount-row {
  display: flex;
  justify-content: space-between;
  padding: var(--gap-xs) 0;
}
.discount-label {
  font-size: var(--font-size-caption);
  color: var(--brand);
}
.discount-amount {
  font-size: var(--font-size-caption);
  color: var(--brand);
}
.discount-hint {
  display: block;
  font-size: var(--font-size-caption);
  color: var(--text-subtle);
  line-height: 1.5;
  padding: var(--gap-xs) 0;
}
.refund-hint {
  text-align: right;
  line-height: 1.5;
}
.info-row {
  display: flex;
  justify-content: space-between;
  /* 值可能是更小字号的等宽字体（订单编号 / 流水号）：按首行基线对齐，标签与值才在同一条线上 */
  align-items: baseline;
  padding: 12rpx 0;
}
.info-label {
  flex-shrink: 0;
  font-size: var(--font-size-body);
  color: var(--text-muted);
}
.info-value {
  font-size: var(--font-size-body);
  color: var(--text-primary);
}
/* 长编号（19～22 位）：右对齐、必要时折行、等宽数字，便于逐位核对 */
.info-value.mono {
  flex: 1;
  min-width: 0;
  margin-left: var(--gap-md);
  text-align: right;
  word-break: break-all;
  font-variant-numeric: tabular-nums;
}
/* 回到用户手里的钱才是正向金额（CB-095） */
.info-value.pos {
  color: var(--color-pos);
  font-weight: 600;
}
.mono {
  font-family: var(--app-font-mono);
  font-size: var(--font-size-sm);
}
.actions {
  display: flex;
  flex-direction: column;
  gap: 20rpx;
  padding: 10rpx 0;
}
.pay-failure {
  display: flex;
  flex-direction: column;
  gap: var(--gap-xs);
  padding: var(--gap-md);
  border-radius: var(--radius-card);
  background: var(--warning-soft);
}
.pay-failure-title {
  font-weight: 650;
  color: var(--color-danger);
}
.pay-failure-detail {
  font-size: var(--font-size-sm);
  color: var(--color-text-primary);
}
.pay-failure-actions {
  display: flex;
  flex-wrap: wrap;
  gap: var(--gap-sm);
  margin-top: var(--gap-xs);
}
.actions-main {
  display: flex;
  flex-direction: column;
  gap: 20rpx;
}
/* 主行动通栏等宽，避免「立即退款」等比「再去本柜购物」短一截 */
.actions-main .app-btn,
.actions-main .btn-outline,
.actions-main .btn-refund {
  width: 100% !important;
  max-width: none !important;
  min-width: 0 !important;
  margin-left: 0 !important;
  margin-right: 0 !important;
  align-self: stretch !important;
  justify-content: center;
  padding-left: 36rpx;
  padding-right: 36rpx;
}
/* 次要入口两列并排：退款 / 申诉 / 开票互斥性弱，并排后首屏只占两行而不是四行 */
.actions-sub {
  display: flex;
  flex-wrap: wrap;
  gap: 20rpx;
}
/* 🔴 2026-12-14 二次修正（微信端实测）：包裹层**不能**用 display:flex。
   给包裹层加 flex 后，app-button 的宿主节点成了 flex item，宽度按内容收缩
   ⇒ 宿主内的 `.app-btn--block { width:100% }` 只能取到宿主的内容宽度，
   实测三格各 180 而按钮只有 105/139/105，看起来像「没生效」。
   去掉 display:flex 后宿主恢复块级、先撑满格子，按钮再 100% 撑满宿主（与 notify 的
   `.bind-action { flex:1; min-width:0 }` 同一写法）。
   min-width 写 88rpx 而非 0：触控棘轮要可证热区（判据只认显式 rpx / 满宽）。 */
.action-cell {
  flex: 1 1 calc(50% - 10rpx);
  min-width: 88rpx;
}
/* 奇数个次要入口时最后一行只有一格（例如只有「申请开票」）：默认 flex-grow 会把它拉成
   与主按钮等宽（层级过高），这里停掉伸展并居中，保持次要权重。 */
.action-cell:last-child:nth-child(odd) {
  flex-grow: 0;
  margin-left: auto;
  margin-right: auto;
}
.btn-outline {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  box-sizing: border-box;
  height: 80rpx;
  line-height: 1.2;
  border: 2rpx solid var(--brand);
  color: var(--brand);
  border-radius: var(--radius-pill);
  background: var(--card-bg);
  font-size: var(--font-size-md);
  font-weight: 600;
}
.btn-outline.danger {
  border-color: var(--color-danger);
  color: var(--color-danger);
}
.btn-refund {
  width: 100%;
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  box-sizing: border-box;
  height: 88rpx;
  line-height: 1.2;
  border: none;
  color: var(--white);
  border-radius: var(--radius-pill);
  background: linear-gradient(135deg, var(--color-danger), var(--color-danger));
  font-size: var(--font-size-md);
  font-weight: 600;
  box-shadow: 0 8rpx 24rpx rgba(239, 68, 68, 0.22);
}
.app-btn::after,
.btn-outline::after,
.btn-refund::after,
.btn-submit::after {
  border: none;
}
.dispute-mask {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.45);
  z-index: 100;
  display: flex;
  align-items: flex-end;
  /* 2026-12-14 热区可证：满屏遮罩补显式两轴 */
  width: 100%;
  min-height: 88rpx;
}
.dispute-panel {
  width: 100%;
  /* 2026-12-14 热区可证（宽度已有，补最小高度） */
  min-height: 88rpx;
  max-height: 90vh;
  overflow-y: auto;
  overscroll-behavior: contain;
  background: var(--card-bg);
  border-radius: var(--radius-card) 24rpx 0 0;
  padding: var(--gap-lg) 28rpx calc(var(--gap-lg) + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.dispute-title {
  font-size: var(--font-size-h3);
  font-weight: 700;
  display: block;
}
.dispute-sub {
  font-size: var(--font-size-caption);
  color: var(--text-subtle);
  display: block;
  margin: 12rpx 0 20rpx;
  line-height: 1.5;
}
.field-label {
  display: block;
  font-size: var(--font-size-caption);
  color: var(--text-subtle);
  margin: 0 0 var(--gap-xs);
}
.chip-row {
  display: flex;
  flex-wrap: wrap;
  /* 2026-12-14 用户「筛选胶囊也等分」：快捷原因改两列等分，不再按文字长短参差 */
  gap: var(--gap-xs);
  margin-bottom: var(--gap-sm);
}
.reason-chip {
  flex: 1 1 calc(50% - 4rpx);
  min-width: 88rpx;
  /* 2026-12-14 热区可证：胶囊实际高度 ~50rpx，补到 88rpx */
  min-height: 88rpx;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  /* 必须 border-box：content-box 时 basis 不含边框 ⇒ 两格放不下，各自被拉成整行 */
  box-sizing: border-box;
  text-align: center;
  padding: 10rpx 0;
  border-radius: var(--radius-pill);
  background: var(--color-border-subtle);
  color: var(--text-primary);
  font-size: var(--font-size-caption);
  border: 1rpx solid transparent;
}
/* 奇数个时最后一个不拉伸，保持半宽 */
.reason-chip:last-child:nth-child(2n + 1) {
  flex-grow: 0;
}
.reason-chip.on {
  background: #f9eded;
  color: var(--color-danger);
  border-color: #f2d6d6;
}
.dispute-input {
  width: 100%;
  min-height: 140rpx;
  background: var(--page-bg);
  border-radius: var(--radius-control);
  padding: 20rpx;
  box-sizing: border-box;
  font-size: var(--font-size-md);
  margin-bottom: var(--gap-sm);
}
.btn-submit {
  width: 100%;
  min-height: 88rpx;
  height: 88rpx;
  line-height: 1.2;
  background: var(--color-danger);
  color: var(--white);
  border-radius: var(--radius-pill);
  font-size: var(--font-size-lg);
  border: none;
  display: flex;
  align-items: center;
  justify-content: center;
  text-align: center;
  box-sizing: border-box;
}
.dispute-actions {
  display: flex;
  align-items: stretch;
  gap: var(--gap-sm);
  width: 100%;
  margin-top: var(--gap-xs);
  box-sizing: border-box;
}
.dispute-actions .btn-outline,
.dispute-actions .app-btn,
.dispute-actions uni-button.btn-outline,
.dispute-actions uni-button.app-btn,
.dispute-actions button.btn-outline,
.dispute-actions button.app-btn,
.dispute-actions .app-btn {
  flex: 1 1 0;
  width: auto !important;
  max-width: none !important;
  min-width: 0 !important;
  margin: 0 !important;
  height: 88rpx;
  line-height: 1.2;
  display: flex;
  align-items: center;
  justify-content: center;
  box-sizing: border-box;
}
.dispute-cancel {
  display: block;
  text-align: center;
  color: var(--text-subtle);
  margin-top: 20rpx;
  font-size: var(--font-size-md);
  padding: var(--gap-xs);
  /* 2026-12-14 热区可证（整行可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.partial-block {
  margin: var(--gap-sm) 0 var(--gap-xs);
}
.refund-scope {
  display: flex;
  gap: 12rpx;
  margin-bottom: 12rpx;
}
.scope-option {
  flex: 1;
  width: 100%;
  min-height: 88rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  box-sizing: border-box;
  border: 1rpx solid var(--color-border);
  border-radius: var(--radius-tag);
  background: var(--card-bg);
  color: var(--text-primary);
  font-size: var(--font-size-body);
}
.hint {
  display: block;
  margin-bottom: var(--gap-xs);
  color: var(--text-subtle);
  font-size: var(--font-size-sm);
  line-height: 1.5;
}
.partial-lines {
  margin-top: 12rpx;
}
.partial-row {
  display: flex;
  align-items: center;
  gap: 12rpx;
  margin-bottom: 12rpx;
}
.partial-name {
  flex: 1;
  font-size: var(--font-size-body);
  color: var(--text-primary);
}
.partial-meta {
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.partial-qty {
  width: 100rpx;
  height: 88rpx;
  box-sizing: border-box;
  border: 1rpx solid var(--color-border);
  border-radius: var(--radius-tag);
  text-align: center;
  font-size: var(--font-size-body);
  background: var(--card-bg);
}
</style>
