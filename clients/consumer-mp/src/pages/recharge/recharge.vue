<template>
  <view class="page-root">
    <app-nav-bar title="余额充值" />
    <view class="page-body">
      <view class="balance-card">
        <!-- 2026-12-10 §22 轻微：口径与余额页 / 抽屉 / 我的页统一为「可用余额」，冻结额另起一行 -->
        <text class="bal-label">可用余额</text>
        <text class="bal-amount">{{ balanceYuan }}</text>
        <text v-if="frozenYuan !== '¥0.00'" class="bal-frozen">冻结 {{ frozenYuan }}</text>
      </view>

      <!-- A3 回流意图：从开门链来，差额已预选，充值成功自动续开原柜不重扫 -->
      <view v-if="rechargeIntent" class="intent-hint">
        <text v-if="(intentShortfallCents ?? 0) > 0 && configLoaded && !rechargeAvailable">
          开门还差 {{ fmtMoney(intentShortfallCents ?? 0) }}。{{ RECHARGE_UNAVAILABLE_HINT }}
        </text>
        <text v-else-if="(intentShortfallCents ?? 0) > 0">
          开门还差
          {{ fmtMoney(intentShortfallCents ?? 0) }}，已为你选好充值金额；充值成功后自动继续开门。
        </text>
        <!-- U-F6：门槛未知（null）不报已达、不给直接开门；只有确知差额为 0 才报已达 -->
        <text v-else-if="intentShortfallCents === 0">可用余额已达到开门门槛，可直接继续开门。</text>
        <text v-else>开门门槛暂未确认，充值成功后将自动继续开门。</text>
        <app-button
          v-if="intentShortfallCents === 0"
          variant="ghost"
          label="直接继续开门"
          @click="continueOpenAfterRecharge"
        />
      </view>

      <view class="amount-grid">
        <view
          v-for="item in amounts"
          role="button"
          :key="item.value"
          class="amount-card"
          :class="{ selected: selectedAmountCents === item.value }"
          @click="selectAmount(item.value)"
        >
          <text class="amount-value">{{ fmtMoney(item.value) }}</text>
        </view>
      </view>

      <view class="custom-row">
        <text class="custom-label">自定义金额（元）</text>
        <input
          class="custom-input"
          type="digit"
          :value="customAmountYuan"
          placeholder="如 33.5"
          maxlength="8"
          @input="onCustomAmount"
        />
        <text v-if="customAmountError" class="custom-error">{{ customAmountError }}</text>
      </view>

      <!--
      「返回我的」上移到充值按钮**之前**（2026-10-08 用户指位置不对）：
      原先夹在「支付按钮组」与「充值记录」之间，读起来像**第三个支付操作**；
      位置维持「金额选择 → 返回我的 → 支付按钮」的约定。
      2026-12-05 UI 审查：ghost 描边形态仍比支付按钮抢眼，降为文字按钮 `variant="text"`。
    -->
      <view class="btn-slot btn-slot--back">
        <app-button variant="text" label="返回我的" @click="goBack" />
      </view>

      <!--
        🔴 相邻按钮必须各自包一层块级 view：小程序自定义组件默认 inline 级，
        而 .app-btn--block 宽度 100% ⇒ 两个 app-button 会各自独占一行且**零间距贴死**
        （真机实测 top/bottom 相接）。间距不能靠组件自身 margin —— 组件的内部节点
        选不中，兄弟选择器也跨不过组件边界。
      -->
      <!-- #ifndef MP-ALIPAY -->
      <view v-if="wechatPayLive || wechatRechargeEnabled" class="btn-slot">
        <app-button
          variant="wechat"
          :disabled="!selectedAmountCents || loading"
          :loading="loading"
          :label="
            loading
              ? '处理中…'
              : selectedAmountCents
                ? `${wechatPayLive ? '微信支付' : '微信充值'} ${fmtMoney(selectedAmountCents)}`
                : '微信充值'
          "
          @click="onWeChatRecharge"
        />
      </view>
      <!-- #endif -->
      <!--
        🔴 「体验充值」按钮的文案必须与「微信支付」明确区分（2026-10-08 用户反馈两个按钮看不明白）。
        成因：本按钮仅 `devTools && mockEnabled`（开发构建 + 后端 mock）才渲染，
        但它与上面真实「微信支付」按钮**视觉形态完全一致**、且原文案「确认充值 X 元」
        与「微信支付 X 元」句式几乎相同 ⇒ 在 dev 构建的页面上并排出现时，
        用户分不清哪个是真付款、哪个是联调模拟。
        改法：文案加「体验」前缀（`mock-recharge` 类名同步），并让 label 显式带上「联调」二字。
        ⚠️ 生产构建下本按钮**不渲染**（`isDevBuild=false` ⇒ `devTools=false`），
           不是漏删入口 —— 见 packages/shared-uni/src/runtime-flags.ts:10-16。
      -->
      <!-- A6：支付宝端已有支付宝充值按钮时不重复列体验按钮（同额同结果） -->
      <view
        v-if="devTools && mockEnabled && !(isMpAlipay && alipayRechargeEnabled)"
        class="btn-slot mock-recharge"
      >
        <app-button
          :disabled="!selectedAmountCents || loading"
          :loading="loading"
          :label="
            loading
              ? '体验充值中…'
              : selectedAmountCents
                ? `体验充值 ${fmtMoney(selectedAmountCents)}`
                : '请选择金额'
          "
          @click="onRecharge"
        />
      </view>
      <!-- 支付宝充值仅保留在支付宝小程序；网页应用与 H5 充值已退役。 -->
      <!-- #ifdef MP-ALIPAY -->
      <view v-if="alipayPayLive || (devTools && alipayRechargeEnabled)" class="btn-slot">
        <app-button
          variant="alipay"
          :disabled="!selectedAmountCents || loading"
          :loading="loading"
          :label="
            loading
              ? '处理中…'
              : selectedAmountCents
                ? `${alipayPayLive ? '支付宝支付' : '支付宝充值'} ${fmtMoney(selectedAmountCents)}`
                : alipayPayLive
                  ? '支付宝支付'
                  : '支付宝充值'
          "
          @click="onAlipayRecharge"
        />
      </view>
      <!-- #endif -->

      <view v-if="configLoadFailed" class="channel-hint">
        <text>充值配置加载失败，暂无法确认是否开通在线充值。</text>
        <text role="button" class="cleanup" @click="retryLoadConfig">点击重试</text>
      </view>
      <view v-else-if="!configLoaded" class="channel-hint">
        <text>正在加载充值配置…</text>
      </view>
      <view
        v-else-if="
          !wechatPayLive &&
          !wechatRechargeEnabled &&
          !alipayPayLive &&
          !(devTools && (mockEnabled || alipayRechargeEnabled))
        "
        class="channel-hint"
      >
        <!-- #ifdef MP-ALIPAY -->
        <text>{{ RECHARGE_UNAVAILABLE_HINT }}</text>
        <!-- #endif -->
        <!-- #ifndef MP-ALIPAY -->
        <text>暂未开通在线充值，请联系现场运营或开通微信支付分后免密开门。</text>
        <!-- #endif -->
      </view>
      <view v-else-if="devTools" class="channel-hint">
        <text v-if="paymentModeHint">{{ paymentModeHint }}</text>
        <!-- #ifdef MP-ALIPAY -->
        <text v-else-if="alipayPayLive">已配置支付宝支付商户。</text>
        <!-- #endif -->
        <!-- #ifndef MP-ALIPAY -->
        <text v-else-if="wechatPayLive">已配置微信支付商户。</text>
        <text v-else-if="wechatRechargeEnabled">微信通道为体验到账。</text>
        <!-- #endif -->
        <text v-if="mockEnabled"> 体验充值仅用于联调验证。</text>
      </view>
      <view v-else class="channel-hint">
        <!-- #ifdef MP-ALIPAY -->
        <text>支付宝免密（芝麻先享）暂未开通，开门走余额预授权；如需协助请联系现场运营。</text>
        <!-- #endif -->
        <!-- #ifndef MP-ALIPAY -->
        <text>余额可用于未开通免密时的开门兜底；推荐优先开通微信支付分。</text>
        <!-- #endif -->
      </view>

      <view class="recharge-list">
        <view class="section-head">
          <text class="section-title">充值记录</text>
          <text v-if="showPendingCleanup" role="button" class="cleanup" @click="cancelPendings">{{
            pendingCount ? `清理 ${pendingCount} 笔待支付` : '清理待支付'
          }}</text>
        </view>
        <view v-if="recordsLoading && !visibleRecords.length" class="empty">
          {{ UI_COPY.loading }}
        </view>
        <empty-state
          v-else-if="recordsLoadFailed && !visibleRecords.length"
          compact
          title="充值记录加载失败"
          hint="暂无法确认是否有充值记录，请重试"
        />
        <view
          v-if="recordsLoadFailed && !visibleRecords.length"
          role="button"
          class="empty cleanup"
          @click="loadRecords()"
        >
          点击重试
        </view>
        <view v-else-if="recordsLoadFailed && visibleRecords.length" class="list-caption">
          记录刷新失败，以下为上次加载的记录
        </view>
        <empty-state
          v-else-if="!visibleRecords.length"
          compact
          title="暂无充值记录"
          hint="充值成功后，到账明细会出现在这里"
        />
        <text v-if="locateOrderId && locateScanned && !locateFound" class="list-caption"
          >未在最近 200 条充值记录中找到该笔记录</text
        >
        <view
          v-for="r in visibleRecords"
          :key="r.orderId"
          :id="r.orderId === locateOrderId ? 'locate-recharge' : undefined"
          class="record-row"
          :style="
            r.orderId === locateOrderId
              ? 'outline:3rpx solid var(--brand);outline-offset:-3rpx;border-radius:16rpx'
              : ''
          "
        >
          <view>
            <text class="record-amount">{{ fmtMoney(r.amountCents) }}</text>
            <view class="record-meta">
              <text class="record-channel">{{ channelText(r.channel) }}</text>
              <text class="record-id">{{ displayBizNo(r.orderId) }}</text>
              <text class="record-time">{{ formatTime(r.createdAt) }}</text>
              <text v-if="r.paidAt && r.status === 'PAID'" class="record-time"
                >到账 {{ formatTime(r.paidAt) }}</text
              >
            </view>
          </view>
          <view class="record-right">
            <text class="record-status" :class="r.status">{{ statusText(r.status) }}</text>
            <text
              v-if="r.status === 'PENDING'"
              role="button"
              aria-label="取消"
              class="cancel-link"
              @click="cancelOne(r.orderId)"
              >取消</text
            >
          </view>
        </view>
        <!-- G 静默截断提示（2026-10-24 缺陷类门禁）：visibleRecords 只取最近 20 条，
             与销售明细/消息中心同口径明示，避免用户以为看到全量 -->
        <view
          v-if="locateFound || visibleRecords.length >= RECORDS_PAGE_SIZE"
          class="list-caption"
          >{{ locateFound ? '已定位到该笔充值记录' : '仅展示最近 20 条充值记录' }}</view
        >
      </view>

      <!--
        2026-12-05 UI 审查：本页主题是充值，「申请退余额」从首屏主区块整体挪到页面底部，
        降为次要入口（提交按钮 danger → outline）；微信/支付宝支付按钮仍是本页唯一实心主动作。
      -->
      <!--
        2026-12-24 支付宝审查：退余额入口与协议对齐，不再支付宝端无条件隐藏。
        支付宝支付未开通时余额尚无可原路退回的充值腿 ⇒ 展示说明（开通后可用/走客服），
        不给注定被服务端拒的表单；开通后（及微信端）展示申请表单。
      -->
      <!-- 消息定位退余额申请时即使本端未开通申请，也必须能看到已有申请记录，只藏表单 -->
      <view
        v-if="configLoaded && refundMode === 'notice' && !locateRefundRequestNo"
        class="refund-entry"
      >
        <text class="refund-title">申请退余额</text>
        <text class="refund-hint">{{ BALANCE_REFUND_UNAVAILABLE_HINT }}</text>
      </view>
      <view v-else-if="!isMpAlipay || alipayPayLive || locateRefundRequestNo" class="refund-entry">
        <text class="refund-title">申请退余额</text>
        <!-- A7：后端按可退充值腿逐笔分配（跨渠道），文案不得承诺只退本端渠道 -->
        <text v-if="refundMode === 'notice'" class="refund-hint">{{
          BALANCE_REFUND_UNAVAILABLE_HINT
        }}</text>
        <text v-else class="refund-hint"
          >仅可退回仍对应本人充值的可用余额；审核通过后按原充值渠道逐笔原路退回（可能退回原充值账户），一般
          1–7 个工作日到账。</text
        >
        <view v-if="refundMode !== 'notice'" class="refund-row">
          <input
            class="refund-input"
            type="digit"
            :value="refundYuan"
            placeholder="退款金额（元）"
            maxlength="8"
            @input="onRefundYuan"
          />
          <app-button
            variant="outline"
            compact
            :block="false"
            :disabled="refundBusy || !refundAmountCents"
            :loading="refundBusy"
            :label="refundBusy ? '提交中…' : '提交申请'"
            @click="onApplyRefund"
          />
        </view>
        <text v-if="refundError" class="custom-error">{{ refundError }}</text>
        <text v-if="refundLimitHint" class="refund-hint">{{ refundLimitHint }}</text>
        <text
          v-if="refundLoadFailed"
          role="button"
          class="refund-hint refund-hint--action"
          @click="loadRefundRequests()"
        >
          退余额申请加载失败，暂无法确认申请记录，点击重试
        </text>
        <text
          v-if="locateRefundRequestNo && locateRefundScanned && !locateRefundFound"
          class="list-caption"
          >未找到该笔退余额申请，可能已超出记录范围</text
        >
        <view v-if="refundRequests.length" class="refund-list">
          <view
            v-for="r in visibleRefundRequests"
            :key="r.requestId"
            :id="r.requestNo === locateRefundRequestNo ? 'locate-balance-refund' : undefined"
            class="refund-item"
            :style="
              r.requestNo === locateRefundRequestNo
                ? 'outline:3rpx solid var(--brand);outline-offset:-3rpx;border-radius:16rpx'
                : ''
            "
          >
            <view>
              <text class="refund-amt">{{ fmtMoney(r.amountCents) }}</text>
              <text class="refund-meta"
                >{{ refundStatusLabel(r.status)
                }}{{ r.requestNo ? ` · ${displayBizNo(r.requestNo)}` : '' }}</text
              >
              <text v-if="r.reason" class="refund-remark">申请原因：{{ r.reason }}</text>
              <text v-if="r.reviewRemark" class="refund-remark"
                >审核说明：{{ r.reviewRemark }}</text
              >
              <text v-if="r.failReason" class="refund-remark">失败原因：{{ r.failReason }}</text>
            </view>
            <view class="refund-right">
              <text class="refund-time">{{ formatRefundTime(r.createdAt) }}</text>
              <text v-if="r.reviewedAt" class="refund-time"
                >审核 {{ formatRefundTime(r.reviewedAt) }}</text
              >
              <text v-if="r.refundedAt" class="refund-time done"
                >到账 {{ formatRefundTime(r.refundedAt) }}</text
              >
              <!-- 批次2 退余额撤回：仅待审核，撤回释放冻结 -->
              <app-button
                v-if="canWithdrawBalanceRefund(r.status)"
                :loading="withdrawingRefundId === r.requestId"
                label="撤回申请"
                @click="onWithdrawRefund(r)"
              />
            </view>
          </view>
        </view>
        <text v-if="refundRequests.length > REFUND_LIST_CAP" class="list-caption"
          >仅显示最近 {{ REFUND_LIST_CAP }} 条退余额申请</text
        >
      </view>

      <view v-if="devTools" class="note">体验充值不会产生真实扣款。</view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import {
  showError,
  showSuccess,
  showLongError,
  showConfirm,
  requestOrderSubscribe,
  subscribeFeedbackText,
  showSubscribeFeedbackWithGuide,
  type SubscribeRequestResult
} from '@/utils/notify';
import { onLoad, onShow } from '@dcloudio/uni-app';
import {
  buildRechargeUrl,
  defaultRechargeAmountCents,
  parseRechargeIntent,
  rechargeShortfallCents,
  type RechargeIntent
} from '@/utils/open-funnel';
import { consumerApi, ensureConsumerAuth } from '@/utils/consumer-api';
import {
  resumePendingRechargeIfAny,
  runAlipayRecharge,
  runMockRecharge,
  runWeChatRecharge
} from '@/utils/recharge';
import { secureRandomToken } from '@/utils/secure-id';
import {
  displayBizNo,
  formatDateTimeMinute,
  fmtMoney,
  yuanToCents
} from '@aicabinet/shared-uni/format';
import { displayLabel } from '@aicabinet/shared-dict';
import { payChannelLabel } from '@/utils/pay-channel-label';
import { hasLoadedConsumerFlags, loadConsumerFlags } from '@/utils/feature-flags';
import {
  BALANCE_REFUND_UNAVAILABLE_HINT,
  balanceRefundMode,
  isRechargeAvailable,
  RECHARGE_UNAVAILABLE_HINT
} from '@/utils/recharge-availability';
import type { RechargeOrderDto, BalanceRefundRequestDto } from '@aicabinet/shared-types';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import { buildBalanceRefundBody } from '@/utils/money-ui-contracts';
import { scrollToLocateAnchor } from '@/utils/locate-record';
import { canWithdrawBalanceRefund } from '@/utils/withdraw-entries';
import { availableCents, hasKnownAccountBalance, parsePreauthCents } from '@/utils/account';
import {
  resolveMockEnabled,
  resolveSandboxRecharge,
  resolveWechatRechargeVisible,
  showDevTools
} from '@/utils/runtime-flags';

const devTools = showDevTools();
let isMpAlipay = false;
// #ifdef MP-ALIPAY
isMpAlipay = true;
// #endif

// 2026-12-10 §22 轻微：原先每项还带一个从未使用的 text 字段（死字段）⇒ 去掉
const amounts = [
  { value: 1000 },
  { value: 2000 },
  { value: 5000 },
  { value: 10000 },
  { value: 20000 }
];

// 首载/失败显示 —，不显示假 0（与余额页/我的页同口径）
const balanceYuan = ref('—');
const frozenYuan = ref('暂无'); // 加载前/未知不假 ¥0.00
/** 现有默认金额规则：无回流意图时默认 ¥20；有意图时按差额向上取整到档位（见 applyIntentDefaultAmount） */
const DEFAULT_RECHARGE_CENTS = 2000;
const selectedAmountCents = ref(DEFAULT_RECHARGE_CENTS);
/** A3 回流意图（开门链带入）：充值成功自动续开原柜 */
const rechargeIntent = ref<RechargeIntent | null>(null);
/** U-F6：null = 门槛/差额未知（未加载或查不到），不得当 0 报已达门槛 */
const intentShortfallCents = ref<number | null>(null);
let intentDefaultApplied = false;
let amountTouchedByUser = false;

const locateOrderId = ref('');
/** 退余额消息定位（bizType=BALANCE_REFUND、bizId=requestNo）：高亮滚动到该笔申请。 */
const locateRefundRequestNo = ref('');
const locateRefundFound = ref(false);
const locateRefundScanned = ref(false);
let locateRefundScanDone = false;
const locateFound = ref(false);
const locateScanned = ref(false);
/** 定位逐页扫描只做一次（成功后）：否则每次回页/充值后刷新都重扫 10 页并滚动抢位。 */
let locateScanDone = false;

onLoad((options) => {
  rechargeIntent.value = parseRechargeIntent(options as Record<string, string | undefined>);
  locateOrderId.value = String(
    (options as Record<string, string | undefined> | undefined)?.orderId || ''
  ).trim();
  locateRefundRequestNo.value = String(
    (options as Record<string, string | undefined> | undefined)?.refundRequestNo || ''
  ).trim();
});
const customAmountYuan = ref('');
const customAmountError = ref('');
const loading = ref(false);
const recordsLoading = ref(false);
const cancelling = ref(false);
const records = ref<RechargeOrderDto[]>([]);
const alipayRechargeEnabled = ref(false);
const wechatRechargeEnabled = ref(false);
const wechatPayLive = ref(false);
const alipayPayLive = ref(false);
const paymentModeHint = ref('');
const subscribeTmplId = ref('');
const mockEnabled = ref(false);
/** 公开配置是否已取到：未取到前不下「未开通」结论，避免入口闪隐。 */
const configLoaded = ref(false);
/** 配置从未成功取到（接口失败）：显未知+重试，与真「未开通」区分。 */
const configLoadFailed = ref(false);
const recordsLoadFailed = ref(false);
const refundLoadFailed = ref(false);
const rechargeAvailable = computed(() =>
  isRechargeAvailable(
    {
      alipayPayLive: String(alipayPayLive.value),
      wechatPayLive: String(wechatPayLive.value),
      wechatRechargeEnabled: String(wechatRechargeEnabled.value)
    },
    isMpAlipay ? 'alipay' : 'wechat',
    { devMockAvailable: devTools && (mockEnabled.value || alipayRechargeEnabled.value) }
  )
);
const refundMode = computed(() =>
  balanceRefundMode(
    { alipayPayLive: String(alipayPayLive.value) },
    isMpAlipay ? 'alipay' : 'wechat'
  )
);
const refundYuan = ref('');
const refundAmountCents = ref(0);
const refundError = ref('');
const refundBusy = ref(false);
// 退款下限由后端公开配置下发；null=未取到，客户端不预检，交服务端裁决。
const refundMinCents = ref<number | null>(null);
// V343 幂等键：金额变化即视为新意图 ⇒ 重新生成；提交失败保留原键（重试=同一意图，服务端按
// (userId, idemKey) 重放去重），提交成功后金额清零触发 watch 自然换新键
const refundIdemKey = ref<string | null>(null);
watch(refundAmountCents, () => {
  refundIdemKey.value = secureRandomToken();
});
const refundRequests = ref<BalanceRefundRequestDto[]>([]);
/** 2026-12-10 §22 轻微：接口无分页，前端只展示最近 50 条并明示（与券列表同做法） */
const REFUND_LIST_CAP = 50;
const visibleRefundRequests = computed(() => {
  const rows = refundRequests.value.slice(0, REFUND_LIST_CAP);
  // 定位的退余额申请即使排在最近 50 条之外也必须可见，否则消息点进来找不到那一笔
  const located = locateRefundRequestNo.value
    ? refundRequests.value.find((r) => r.requestNo === locateRefundRequestNo.value)
    : undefined;
  if (located && !rows.some((r) => r.requestId === located.requestId)) rows.push(located);
  return rows;
});
// 上限由后端下发；0/非法值由后端回落默认，前端使用同一正数上限口径。
const rechargeMaxCents = ref(500_000);
const refundMaxCents = ref(500_000);
const refundLimitHint = computed(() => {
  if (!configLoaded.value) return '单次申请限额以提交时校验为准';
  const min = refundMinCents.value;
  if (min == null) return `单次申请不超过 ${fmtMoney(refundMaxCents.value)}`;
  return `单次申请 ${fmtMoney(min)}–${fmtMoney(refundMaxCents.value)}`;
});

/**
 * 2026-12-15 审查 P2：入口不能只按首屏 20 条统计——待支付单排在 20 条之外时
 * 「清理 N 笔待支付」会整条消失（cancelPendings 自己明明能全量扫出来）。
 * 首屏满页即视为「后面可能还有」，入口照常出现；真实数量由点开后的全量扫描确认。
 */
const RECORDS_PAGE_SIZE = 20;
const pendingCount = computed(() => records.value.filter((r) => r.status === 'PENDING').length);
const mayHaveMorePendings = computed(() => records.value.length >= RECORDS_PAGE_SIZE);
const showPendingCleanup = computed(() => pendingCount.value > 0 || mayHaveMorePendings.value);
const visibleRecords = computed(() => {
  const rows = records.value.filter((r) => r.status !== 'CANCELLED').slice(0, RECORDS_PAGE_SIZE);
  // 定位记录即使已取消/排在首屏 20 条之外也必须可见，否则消息点进来找不到那一笔
  const located = locateOrderId.value
    ? records.value.find((r) => r.orderId === locateOrderId.value)
    : undefined;
  if (located && !rows.some((r) => r.orderId === located.orderId)) rows.push(located);
  return rows;
});

/**
 * 2026-12-10 §22 P3：`onShow` 链的代际守卫 —— 反复切页时旧链的响应不得覆盖新链的结果，
 * `recordsLoading` 也只由最新一代收口。
 */
let pageSeq = 0;

onShow(async () => {
  const seq = ++pageSeq;
  // 登录守卫（2026-10-23 审计 B1）：此前丢弃 ensureConsumerAuth 返回值，
  // 主动退出过的用户进本页余额显示「--」、点支付才 401；若 loadConfig 也失败
  // 会误显「暂未开通在线充值」——把「未登录」报成「渠道未开通」。
  if (!(await ensureConsumerAuth())) {
    // 登录回跳保留回流意图与定位单号，不在登录后丢成普通充值页
    const base = rechargeIntent.value
      ? buildRechargeUrl(rechargeIntent.value)
      : '/pages/recharge/recharge';
    let target = locateOrderId.value
      ? `${base}${base.includes('?') ? '&' : '?'}orderId=${encodeURIComponent(locateOrderId.value)}`
      : base;
    if (locateRefundRequestNo.value) {
      target = `${target}${target.includes('?') ? '&' : '?'}refundRequestNo=${encodeURIComponent(locateRefundRequestNo.value)}`;
    }
    uni.navigateTo({
      url: '/pages/login/login?redirect=' + encodeURIComponent(target)
    });
    return;
  }
  await loadConfig(seq);
  if (seq !== pageSeq) return;
  await Promise.all([loadBalance(seq), loadRecords(seq), loadRefundRequests(seq)]);
  const paid = await resumePendingRechargeIfAny();
  if (paid && seq === pageSeq) {
    await Promise.all([loadBalance(seq), loadRecords(seq)]);
    continueOpenAfterRecharge();
  }
});

function refundStatusLabel(status?: string) {
  // MA-146 同款：兜底不能写「处理中」——未知/空状态会被洗成看似正常的进度。
  // 状态文案统一走字典（含 PROCESSING / PARTIAL）；字典外的大写枚举码 displayLabel 回落
  // 「未知」，本页再收成中性占位「—」，不露出裸码也不伪造进度。
  const label = displayLabel('balance_refund_status', String(status || '').toUpperCase(), '—');
  return label === '未知' ? '—' : label;
}

function formatRefundTime(v?: string) {
  return formatDateTimeMinute(v, '');
}

function onRefundYuan(e: unknown) {
  const raw = String(
    (e as { detail?: { value?: unknown }; target?: { value?: unknown } })?.detail?.value ??
      (e as { target?: { value?: unknown } })?.target?.value ??
      ''
  ).trim();
  refundYuan.value = raw;
  refundError.value = '';
  if (!raw) {
    refundAmountCents.value = 0;
    return;
  }
  // 审查 §14（2026-12-18）：金额只换算一次、复用同一结果做正数/min/max 校验与存储，
  // 消除「预检用 Math.round(yuan*100)、存储用 yuanToCents、后者不再复检边界」的双重换算不一致；
  // yuanToCents 自带科学计数法/溢出拒绝，比 Number()+*100 稳。
  const cents = yuanToCents(raw);
  if (cents == null) {
    refundAmountCents.value = 0;
    refundError.value = '请输入有效金额';
    return;
  }
  if (cents <= 0) {
    refundAmountCents.value = 0;
    refundError.value = '请输入大于 0 的金额';
    return;
  }
  if (refundMinCents.value != null && cents < refundMinCents.value) {
    refundAmountCents.value = 0;
    refundError.value = `单次申请不低于 ${fmtMoney(refundMinCents.value)}`;
    return;
  }
  if (cents > refundMaxCents.value) {
    refundAmountCents.value = 0;
    refundError.value = `单次申请不超过 ${fmtMoney(refundMaxCents.value)}`;
    return;
  }
  refundAmountCents.value = cents;
}

async function loadRefundRequests(seq = pageSeq) {
  try {
    const list = (await consumerApi.listBalanceRefunds()) || [];
    if (seq !== pageSeq) return;
    refundRequests.value = list;
    refundLoadFailed.value = false;
    if (locateRefundRequestNo.value && !locateRefundScanDone) {
      locateRefundFound.value = list.some((r) => r.requestNo === locateRefundRequestNo.value);
      locateRefundScanned.value = true;
      // 低危：未命中不锁死，下次刷新/登录回跳后重扫（记录可能刚生成）
      locateRefundScanDone = locateRefundFound.value;
      if (locateRefundFound.value) scrollToLocateAnchor('locate-balance-refund');
    }
  } catch {
    if (seq !== pageSeq) return;
    refundLoadFailed.value = true;
  }
}

const withdrawingRefundId = ref<number | string | null>(null);

async function onWithdrawRefund(r: BalanceRefundRequestDto) {
  if (withdrawingRefundId.value != null || !canWithdrawBalanceRefund(r.status)) return;
  // 弹窗前占位防连点开多个确认框
  withdrawingRefundId.value = r.requestId;
  const confirmed = await showConfirm({
    title: '撤回退余额申请',
    content: `确认撤回 ${fmtMoney(r.amountCents)} 的退余额申请？冻结金额将释放回可用余额。`,
    confirmText: '确认撤回'
  });
  if (!confirmed) {
    withdrawingRefundId.value = null;
    return;
  }
  try {
    await consumerApi.withdrawBalanceRefund(r.requestId);
    showSuccess('已撤回，冻结已释放');
    await Promise.all([loadBalance(), loadRefundRequests()]);
  } catch (e) {
    showLongError(e, '撤回失败');
    await loadRefundRequests();
  } finally {
    withdrawingRefundId.value = null;
  }
}

async function onApplyRefund() {
  if (!refundAmountCents.value || refundBusy.value) return;
  // 弹窗前占位防连点；金额快照防确认期间输入变化导致确认额与提交额不一致
  // 提交前按当前限额复检：配置刷新改限额后，旧输入不得绕过 min/max
  if (refundMinCents.value != null && refundAmountCents.value < refundMinCents.value) {
    refundError.value = `单次申请不低于 ${fmtMoney(refundMinCents.value)}`;
    return;
  }
  if (refundAmountCents.value > refundMaxCents.value) {
    refundError.value = `单次申请不超过 ${fmtMoney(refundMaxCents.value)}`;
    return;
  }
  refundBusy.value = true;
  const amountSnapshot = refundAmountCents.value;
  const confirmed = await showConfirm({
    title: '提交退余额申请',
    // A7：分配按可退充值腿跨渠道逐笔进行，不得承诺只退本端渠道
    content: `申请退回 ${fmtMoney(amountSnapshot)}。审核通过后按原充值渠道逐笔原路退回（可能退回原充值账户），申请中金额将冻结。`,
    confirmText: '提交'
  });
  if (!confirmed) {
    refundBusy.value = false;
    return;
  }
  refundError.value = '';
  try {
    const body = buildBalanceRefundBody({
      amountCents: amountSnapshot,
      idemKey: refundIdemKey.value ?? secureRandomToken()
    });
    refundIdemKey.value = body.idemKey ?? null;
    const applied = await consumerApi.applyBalanceRefund(
      body.amountCents,
      body.reason,
      body.idemKey
    );
    // 自动审批/幂等重放时状态可能已是已退款/处理中/已驳回，不得一律报「已提交审核」
    showSuccess(
      applied?.status && applied.status !== 'PENDING_REVIEW'
        ? `申请状态：${refundStatusLabel(applied.status)}`
        : '已提交审核'
    );
    refundYuan.value = '';
    refundAmountCents.value = 0;
    await Promise.all([loadBalance(), loadRefundRequests()]);
  } catch (e) {
    refundError.value = e instanceof Error ? e.message : '提交失败';
    showError(refundError.value);
  } finally {
    refundBusy.value = false;
  }
}

function goBack() {
  const pages = getCurrentPages();
  if (pages.length > 1) {
    uni.navigateBack({
      fail: () => uni.switchTab({ url: '/pages/mine/mine' })
    });
    return;
  }
  uni.switchTab({ url: '/pages/mine/mine' });
}

function selectAmount(value: number) {
  amountTouchedByUser = true;
  customAmountYuan.value = '';
  customAmountError.value = '';
  selectedAmountCents.value = value;
}

function onCustomAmount(e: unknown) {
  const raw = String(
    (e as { detail?: { value?: unknown }; target?: { value?: unknown } })?.detail?.value ??
      (e as { target?: { value?: unknown } })?.target?.value ??
      ''
  ).trim();
  amountTouchedByUser = true;
  customAmountYuan.value = raw;
  customAmountError.value = '';
  if (!raw) {
    selectedAmountCents.value = 0;
    return;
  }
  // 审查 §14：同 onRefundYuan——只换算一次、复用同一结果做校验与存储（含科学计数法/溢出拒绝）。
  const cents = yuanToCents(raw);
  if (cents == null) {
    selectedAmountCents.value = 0;
    customAmountError.value = '请输入有效金额';
    return;
  }
  if (cents <= 0) {
    selectedAmountCents.value = 0;
    customAmountError.value = '请输入大于 0 的金额';
    return;
  }
  if (cents > rechargeMaxCents.value) {
    selectedAmountCents.value = 0;
    customAmountError.value = `单次充值不超过 ${fmtMoney(rechargeMaxCents.value)}`;
    return;
  }
  selectedAmountCents.value = cents;
}

function resolveLimitCents(raw: string | undefined, fallback: number): number {
  const n = Number(raw);
  return Number.isSafeInteger(n) && n > 0 ? n : fallback;
}

function resolveRefundMinCents(raw: string | undefined): number | null {
  const n = Number(raw);
  return Number.isSafeInteger(n) && n > 0 ? n : null;
}

async function retryLoadConfig() {
  await loadConfig(pageSeq, true);
}

async function loadConfig(seq = pageSeq, bypassFailureCache = false) {
  // 2026-12-10 §22 P3：改走 loadConsumerFlags() 共享缓存（命中即零请求；失败回空表 ⇒
  // 各字段回落默认，fail-closed 与原 catch 分支同口径）
  // 2026-12-11 审阅 P2：本页读的是资金口径（限额/开关/payLive），必须**每次进入都取新鲜值**
  // ——运营止血（关微信充值）或调限额后不重启小程序也要生效。force 自带 10s 节流。
  const cfg = await loadConsumerFlags({ force: true, bypassFailureCache });
  if (seq !== pageSeq) return;
  mockEnabled.value = resolveMockEnabled(cfg?.mockEnabled);
  rechargeMaxCents.value = resolveLimitCents(cfg?.rechargeMaxCents, 500_000);
  refundMaxCents.value = resolveLimitCents(cfg?.balanceRefundMaxCents, 500_000);
  refundMinCents.value = resolveRefundMinCents(cfg?.balanceRefundMinCents);
  alipayRechargeEnabled.value = resolveSandboxRecharge(cfg?.alipayRechargeEnabled);
  wechatPayLive.value = cfg?.wechatPayLive === 'true';
  alipayPayLive.value = cfg?.alipayPayLive === 'true';
  // #ifndef MP-ALIPAY
  alipayRechargeEnabled.value = false;
  alipayPayLive.value = false;
  // #endif
  paymentModeHint.value = cfg?.paymentModeHint || '';
  subscribeTmplId.value = String(cfg?.wechatSubscribeTemplateId || '').trim();
  wechatRechargeEnabled.value = resolveWechatRechargeVisible({
    wechatRechargeEnabled: cfg?.wechatRechargeEnabled,
    wechatPayLive: cfg?.wechatPayLive
  });
  // #ifdef MP-ALIPAY
  // R21-支付宝：对称清零微信变量（对齐上方 #ifndef MP-ALIPAY 清支付宝变量的写法）。
  // 支付宝端微信支付按钮已被 #ifndef MP-ALIPAY 编掉，wechatPayLive 留着只会污染
  // 「暂未开通在线充值」提示的跨端判断（!wechatPayLive 恒 false ⇒ 有金额却无按钮）。
  wechatPayLive.value = false;
  wechatRechargeEnabled.value = false;
  // #endif
  // loadConsumerFlags 失败回空表：只有曾成功取到才算已加载，否则未知态（不下未开通结论）。
  configLoaded.value = hasLoadedConsumerFlags();
  configLoadFailed.value = !configLoaded.value;
}

/**
 * A3：按差额（门槛 − 可用余额）给默认金额，向上取整到可选档位；
 * 超过最大档位走自定义金额（向上取整到元）。只在首次加载且用户未改金额时应用，
 * 不覆盖用户选择。门槛未带入时查当前柜状态补齐（不臆造）。
 */
async function applyIntentDefaultAmount(available: number) {
  const intent = rechargeIntent.value;
  if (!intent || intentDefaultApplied || amountTouchedByUser) return;
  let threshold = intent.thresholdCents;
  if (threshold == null) {
    try {
      const status = await consumerApi.deviceStatus(intent.deviceId);
      threshold = parsePreauthCents(status.preauthCents);
      if (threshold != null) intent.thresholdCents = threshold;
    } catch {
      /* 查不到门槛：保持现有默认金额，充值成功仍自动续开 */
    }
  }
  // await 查门槛期间用户已改选金额/意图已消费：不得覆盖用户选择
  if (rechargeIntent.value !== intent || intentDefaultApplied || amountTouchedByUser) return;
  intentShortfallCents.value = rechargeShortfallCents(threshold, available);
  const presetCents = amounts.map((a) => a.value);
  const chosen = defaultRechargeAmountCents({
    // 门槛未知时默认金额保持现有规则（fallback），但差额状态仍为未知不报已达
    shortfallCents: intentShortfallCents.value ?? 0,
    presetCents,
    fallbackCents: DEFAULT_RECHARGE_CENTS,
    maxCents: rechargeMaxCents.value
  });
  selectedAmountCents.value = chosen.amountCents;
  customAmountYuan.value = chosen.isPreset ? '' : String(chosen.amountCents / 100);
  intentDefaultApplied = true;
}

/** A3：充值成功自动续开原柜（复用首页 reopen_device_id 自动续开机制，不重扫）。 */
function continueOpenAfterRecharge() {
  const intent = rechargeIntent.value;
  if (!intent) return false;
  rechargeIntent.value = null;
  uni.setStorageSync('reopen_device_id', intent.deviceId);
  if (intent.entryChannel) uni.setStorageSync('reopen_entry_channel', intent.entryChannel);
  uni.switchTab({ url: '/pages/index/index' });
  return true;
}

async function loadBalance(seq = pageSeq) {
  try {
    const acc = await consumerApi.account();
    if (seq !== pageSeq) return;
    // 可用余额（不含冻结）；字段缺失/非法是未知，availableCents() 回落 0 不得显 ¥0.00，
    // 也不得拿假 0 算开门差额（会把差额报满、默认金额选错）
    const balanceKnown = hasKnownAccountBalance(acc);
    balanceYuan.value = balanceKnown ? fmtMoney(availableCents(acc)) : '—';
    const frozen = acc?.frozenCents;
    frozenYuan.value =
      frozen != null && Number.isFinite(Number(frozen)) && Number(frozen) >= 0
        ? fmtMoney(Number(frozen))
        : '暂无';
    if (balanceKnown) await applyIntentDefaultAmount(availableCents(acc));
  } catch {
    if (seq !== pageSeq) return;
    balanceYuan.value = '--';
    frozenYuan.value = '—';
  }
}

async function loadRecords(seq = pageSeq) {
  recordsLoading.value = true;
  try {
    const data = await consumerApi.listRecharges(0, 20);
    if (seq !== pageSeq) return;
    records.value = data?.items ?? [];
    recordsLoadFailed.value = false;
    if (locateOrderId.value && !locateScanDone) {
      // 定位单不在首屏 20 条时逐页查找（上限 10 页/200 条，与待支付扫描同口径），
      // 不得只扫首屏就宣称未找到；触顶未命中由模板明示范围。
      locateScanned.value = false;
      locateFound.value = records.value.some((r) => r.orderId === locateOrderId.value);
      for (let page = 1; !locateFound.value && page < 10; page++) {
        const next = await consumerApi.listRecharges(page, 20);
        if (seq !== pageSeq) return;
        const rows = next?.items ?? [];
        if (!rows.length) break;
        records.value = records.value.concat(rows);
        locateFound.value = rows.some((r) => r.orderId === locateOrderId.value);
        if (rows.length < 20) break;
      }
      locateScanned.value = true;
      locateScanDone = locateFound.value;
      if (locateFound.value) scrollToLocateAnchor('locate-recharge');
    }
  } catch {
    if (seq !== pageSeq) return;
    // 失败≠暂无记录：保留上次记录并显失败态，不清空伪装真空态。
    recordsLoadFailed.value = true;
  } finally {
    if (seq === pageSeq) recordsLoading.value = false;
  }
}

function formatTime(t?: string) {
  return formatDateTimeMinute(t, '');
}

function statusText(s: string) {
  return displayLabel('recharge_status', s, '未知状态');
}

function channelText(channel?: string) {
  return payChannelLabel(channel, '未知渠道');
}

async function cancelOne(orderId: string) {
  if (cancelling.value) return;
  // 确认框前占位：连点不得叠多个确认框（与清理待支付同口径）
  cancelling.value = true;
  const confirmed = await showConfirm({
    title: '取消充值',
    content: '确定取消这笔待支付充值单吗？',
    confirmText: '取消订单',
    cancelText: '保留'
  });
  if (!confirmed) {
    cancelling.value = false;
    return;
  }
  try {
    await consumerApi.cancelRecharge(orderId);
    showSuccess('已取消');
    await loadRecords();
  } catch (e) {
    showLongError(e, '取消失败');
  } finally {
    cancelling.value = false;
  }
}

/**
 * 「清理待支付」的分页扫描（2026-12-10 §24）。
 *
 * 原先只看首屏 20 条（`listRecharges(0, 20)`）⇒ 「清理 N 笔」的 N 可能少于实际，排在后面的
 * 待支付单永远清不掉。`recharges(page, size)` 本身已分页，这里按页扫全量 PENDING，
 * 上限 10 页 × 20 条 = 200 条；触顶时由调用方在确认文案里明示。
 */
const PENDING_SCAN_PAGE_SIZE = 20;
const PENDING_SCAN_MAX_PAGES = 10;

async function loadAllPendingOrders(): Promise<{ items: RechargeOrderDto[]; truncated: boolean }> {
  const items: RechargeOrderDto[] = [];
  let truncated = false;
  for (let p = 0; p < PENDING_SCAN_MAX_PAGES; p++) {
    const data = await consumerApi.listRecharges(p, PENDING_SCAN_PAGE_SIZE);
    const rows = data?.items ?? [];
    items.push(...rows.filter((r) => r.status === 'PENDING'));
    if (rows.length < PENDING_SCAN_PAGE_SIZE) break;
    const total = Number(data?.total ?? 0);
    if (total > 0 && (p + 1) * PENDING_SCAN_PAGE_SIZE >= total) break;
    if (p === PENDING_SCAN_MAX_PAGES - 1) truncated = true;
  }
  return { items, truncated };
}

async function cancelPendings() {
  if (cancelling.value || !showPendingCleanup.value) return;
  cancelling.value = true;
  try {
    // 先拉全量 PENDING 再确认：确认文案里的 N 才是真实数量（原先用首屏条数）
    const { items: pendings, truncated } = await loadAllPendingOrders();
    if (!pendings.length) {
      await loadRecords();
      showSuccess('没有待支付的充值单');
      return;
    }
    const confirmed = await showConfirm({
      title: '清理待支付',
      content: `将取消 ${pendings.length} 笔未完成的充值单${
        truncated ? '（仅处理最近 200 条记录内的待支付单）' : ''
      }`
    });
    if (!confirmed) return;
    // 2026-12-10 §22 P3：原先逐笔失败被吞掉、最后无条件弹「已清理」⇒ 部分失败时给假成功。
    // 现统计成败并如实提示（失败带单号，便于用户单独重试）。
    const failed: string[] = [];
    for (const r of pendings) {
      try {
        await consumerApi.cancelRecharge(r.orderId);
      } catch {
        failed.push(displayBizNo(r.orderId));
      }
    }
    await loadRecords();
    if (!failed.length) {
      showSuccess(`已清理 ${pendings.length} 笔待支付`);
      return;
    }
    const ok = pendings.length - failed.length;
    showLongError(
      `已清理 ${ok} 笔，${failed.length} 笔失败（${failed.slice(0, 3).join('、')}${
        failed.length > 3 ? ' 等' : ''
      }），可稍后重试`,
      '清理待支付'
    );
  } catch (e) {
    showLongError(e, '清理待支付失败，请稍后重试');
  } finally {
    cancelling.value = false;
  }
}

/** 提交前复检上限：配置刷新下调上限后，旧的档位/自定义选择不得超限提交。 */
function validRechargeAmount(amountCents: number): boolean {
  if (!Number.isSafeInteger(amountCents) || amountCents <= 0) return false;
  if (amountCents > rechargeMaxCents.value) {
    showError(`单次充值不超过 ${fmtMoney(rechargeMaxCents.value)}`);
    return false;
  }
  return true;
}

async function onRecharge() {
  const amountCents = selectedAmountCents.value;
  if (!amountCents || loading.value || !validRechargeAmount(amountCents)) return;
  if (!mockEnabled.value) {
    showError('体验充值未开启');
    return;
  }
  loading.value = true;
  try {
    const key = `recharge-${Date.now()}-${secureRandomToken(6)}`;
    await runMockRecharge(amountCents, key, isMpAlipay ? 'ALIPAY' : 'WECHAT');
    showSuccess('充值成功');
    await loadBalance();
    await loadRecords();
    continueOpenAfterRecharge();
  } catch (e) {
    showLongError(e, '充值失败');
  } finally {
    loading.value = false;
  }
}

async function onWeChatRecharge() {
  // 金额快照：订阅弹窗 await 期间用户改选金额，不得改变本次点击要付的金额
  const amountCents = selectedAmountCents.value;
  if (!amountCents || loading.value || !validRechargeAmount(amountCents)) return;
  loading.value = true;
  let subscribe: SubscribeRequestResult | null = null;
  try {
    subscribe = await requestOrderSubscribe(
      subscribeTmplId.value ? [subscribeTmplId.value] : undefined
    );
    const key = `wechat-recharge-${Date.now()}-${secureRandomToken(6)}`;
    const { mode } = await runWeChatRecharge(amountCents, key);
    const rechargeText = mode === 'live' ? '充值已到账' : '充值成功';
    if (subscribe.status === 'ok') showSuccess(`${rechargeText}，提醒已开启`);
    else showSubscribeFeedbackWithGuide(subscribe, `${rechargeText}，提醒已开启`);
    await loadBalance();
    await loadRecords();
    continueOpenAfterRecharge();
  } catch (e) {
    const reason = e instanceof Error ? e.message : '微信充值失败';
    if (subscribe) showLongError(`${subscribeFeedbackText(subscribe)}；${reason}`, '微信充值失败');
    else showError(reason);
  } finally {
    loading.value = false;
  }
}

async function onAlipayRecharge() {
  const amountCents = selectedAmountCents.value;
  if (!amountCents || loading.value || !validRechargeAmount(amountCents)) return;
  loading.value = true;
  try {
    const key = `alipay-recharge-${Date.now()}-${secureRandomToken(6)}`;
    const { mode, settled } = await runAlipayRecharge(amountCents, key);
    if (!settled) {
      // 仅跳转外部收银台（到账靠异步通知）时走这里：MP-ALIPAY 当前不会命中
      showSuccess('已跳转支付宝，完成支付后自动到账');
      return;
    }
    // 🔴 2026-12-10 F4：MP 内 live 已轮询到 PAID ⇒ 刷新余额与记录（旧实现直接 return）
    showSuccess(mode === 'live' ? '支付宝充值成功' : '支付宝体验充值成功');
    await loadBalance();
    await loadRecords();
    continueOpenAfterRecharge();
  } catch (e) {
    showLongError(e, '支付宝下单失败');
  } finally {
    loading.value = false;
  }
}
</script>

<style scoped src="./recharge.page.css"></style>
