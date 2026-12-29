<template>
  <view class="page-root page-fill" :class="{ 'is-landing': showLanding }" :style="alipayRootStyle">
    <view v-if="showLanding" class="landing-host">
      <HomeLanding
        v-model:landing-error="landingError"
        v-model:show-manual="showManual"
        v-model:device-input="deviceInput"
        :landing-bg-url="landingBgUrl"
        :landing-head-style="landingHeadStyle"
        :landing-error-kind="landingErrorKind"
        :landing-error-title="landingErrorTitle"
        :offline="netOffline"
        :last-failed-device-id="lastFailedDeviceId"
        :coupon-entry-visible="couponEntryVisible"
        :show-manual-entry="showManualEntry"
        :auth-prompt-visible="authPromptVisible"
        :opening="opening"
        :entering-flow="enteringFlow"
        :pending-payment="pendingPaymentBlock"
        :paying-pending="payingPendingDebt"
        :recharge-unavailable="rechargeUnavailable"
        :pay-score-slogan-visible="payScoreSloganVisible"
        @scan="onScan"
        @retry="retryLastOpen"
        @recharge="goRechargeFromError"
        @pay-pending="payPendingAndReopen"
        @orders="goOrders"
        @coupons="goCoupons"
        @mine="goMine"
        @login="goLoginFromScan"
        @dismiss-auth-prompt="dismissAuthPrompt"
        @confirm="confirmDevice"
      />
    </view>

    <!-- 购物页：开门后展示参考价目 -->
    <view v-if="scanned" class="shop">
      <!-- 沉浸顶栏：状态在上、柜名在下，水平居中白字，与胶囊同行 -->
      <view class="shop-nav" :style="shopNavWrapStyle">
        <view class="shop-nav-row" :style="shopNavRowStyle">
          <view class="shop-nav-center" :style="shopNavTitleStyle">
            <text v-if="deviceStatusText" class="shop-nav-status">{{ deviceStatusText }}</text>
            <text class="shop-nav-title">{{ deviceName || deviceId }}</text>
          </view>
        </view>
      </view>

      <!--
        首页推广位（S1，扩展功能 `consumer.ad_banner.enabled`）。
        默认关 ⇒ 整块不渲染，与接入前逐字节一致（fail-closed）。
        开启后由组件按优先级择一渲染：自有投放 → 腾讯流量主广告 → 占位图。
        ⚠️ 本开关只管「位置可见性」；广告收益对账/入账属 F4 后续切片，不在其语义内。
      -->
      <!--
        CB-082：营销轮播位优先（活动展示位 banner + MINI_PROGRAM 渠道投放，真图）。
        设备投放位只在本槽位没有营销内容时兜底 —— 两者仍互斥，避免同屏双轮播。
        :device-id 供 SPECIFIC 范围过滤（无柜码时只出 ALL 范围）。
      -->
      <MarketingAdBanner :device-id="deviceId" @slot-visible="marketingSlotVisible = $event" />
      <DeviceAdBanner
        v-if="deviceId && adBannerVisible && !marketingSlotVisible"
        :device-id="deviceId"
      />

      <SettlementReviewCard
        v-if="reviewSessionId && !sessionActive"
        :copy="reviewCopy"
        @detail="goReviewDetail"
        @orders="goOrders"
        @dismiss="dismissReview"
      />

      <view v-if="shoppingBannerVisible" class="shopping-banner" :class="stateTone">
        <text class="shopping-banner-title">{{ shoppingBannerTitle }}</text>
        <text class="shopping-banner-sub">{{ shoppingBannerSub }}</text>
      </view>
      <view v-if="catalogNotice" class="catalog-notice">
        <text>{{ catalogNotice }}</text>
      </view>

      <!-- 微信 scroll-view 专属属性平台门控（仅 isMpWeixin 启用；起始标签内不能放条件编译注释，prettier 解析失败。支付宝 axml 仍带该属性=false，未知属性被忽略，非条件编译隔离） -->
      <scroll-view
        scroll-y
        class="product-scroll"
        :show-scrollbar="false"
        :enable-flex="isMpWeixin"
        :enhanced="isMpWeixin"
      >
        <view v-if="products.length" class="catalog-tools">
          <view class="search-box">
            <input
              v-model="searchKeyword"
              class="search-input"
              placeholder="搜索本柜商品"
              placeholder-class="search-placeholder"
              confirm-type="search"
            />
            <text
              v-if="searchKeyword"
              role="button"
              class="search-clear"
              @click="clearSearchKeyword"
              >×</text
            >
          </view>
          <!-- 2026-10-22 用户拍板：只有一个分类时「全部/分类名」是噪音，隐藏整行 -->
          <scroll-view
            v-if="productCategories.length > 1"
            scroll-x
            class="category-row"
            :show-scrollbar="false"
          >
            <view
              role="button"
              class="category-chip"
              :class="{ active: !activeCategory }"
              @click="clearCategory"
              >全部</view
            >
            <view
              v-for="cat in productCategories"
              role="button"
              :key="cat"
              class="category-chip"
              :class="{ active: activeCategory === cat }"
              :data-cat="cat"
              @click="onCategoryChipTap"
              >{{ cat }}</view
            >
          </scroll-view>
        </view>
        <view v-if="productsLoading" class="card loading-card"
          ><text class="meta">{{ loadingLabel('商品') }}</text></view
        >
        <view v-else-if="!products.length" class="card loading-card catalog-empty">
          <!-- 加载失败 ≠ 售空：失败时不得宣称补货中，给重试入口 -->
          <empty-state
            v-if="catalogLoadFailed"
            compact
            title="商品加载失败"
            hint="网络或服务异常，暂未获取本柜商品，请重试"
          >
            <view class="catalog-empty-actions">
              <text role="button" class="empty-link" @click="retryCatalogLoad">重新加载</text>
            </view>
          </empty-state>
          <empty-state
            v-else
            compact
            title="本柜商品已售空"
            hint="正在补货中，暂不可开门；请稍后再试或换一台柜机"
          />
        </view>
        <view v-else-if="!filteredProducts.length" class="card loading-card catalog-empty">
          <empty-state compact title="未找到匹配商品" hint="换个关键词或分类试试">
            <view class="catalog-empty-actions">
              <text role="button" class="empty-link" @click="resetCatalogFilter">查看全部商品</text>
            </view>
          </empty-state>
        </view>
        <view v-else class="product-grid">
          <view
            v-for="p in filteredProducts"
            :key="p.skuId"
            class="product-cell"
            :class="{ selected: (selected[p.skuId] || 0) > 0 }"
            :role="productCellInteractive ? 'button' : undefined"
            :aria-label="productCellInteractive ? `选择 ${p.skuName}` : undefined"
            :data-sku-id="p.skuId"
            @click="onProductCellTap"
          >
            <view class="product-cell-inner">
              <view
                class="product-thumb"
                :class="'cat-' + thumbTone(p)"
                @longpress="onCellLongPress(p)"
              >
                <image
                  v-if="showThumb(p)"
                  class="product-img"
                  :src="productThumb(p)"
                  mode="aspectFill"
                  lazy-load
                  @error="onThumbError(p.skuId)"
                />
                <text v-else class="product-mark">{{ productGlyph(p) }}</text>
                <text
                  v-if="sessionActive && state === 'SHOPPING' && mockEnabled && selectedQty(p) > 0"
                  class="product-badge"
                  >{{ selectedQty(p) }}</text
                >
              </view>
              <text class="product-name">{{ p.skuName }}</text>
              <!-- 规格去重（2026-10-22）：商品名本身含规格（如「…330ml」+ spec=330ml）时不再重复显示 -->
              <text v-if="!specRedundant(p.skuName, p.spec)" class="product-spec">{{
                p.spec
              }}</text>
              <!-- CB-082：命中活动价的商品打「活动价」标并回显原价 -->
              <view v-if="activityPriceOf(p)" class="product-activity">
                <text class="product-activity-tag">活动价</text>
                <text class="product-origin-price">原价 {{ fmtMoney(p.priceCents) }}</text>
              </view>
              <!--
                微信支付分品牌标签（CB-067 /《微信支付分合作品牌线上应用规范》P14）：
                商品展示页的标签用于「强调权益感知、驱动开通决策」。
                🔴 只在**该渠道免密已就绪**时展示——标签承诺的是「先取后付」权益，
                未就绪时挂标签等于虚假承诺（用户开通失败即投诉，CB-012 同行投诉形态）。
                素材为官方 PDF 切图，logo 不可重绘/改色/拉伸。
              -->
              <!-- #ifndef MP-ALIPAY -->
              <pay-score-tag
                v-if="showPayScoreTag"
                class="product-score-tag"
                variant="label"
                biz="先取后付"
              />
              <!-- #endif -->
              <!-- 2026-10-22 用户拍板：金额放加号旁；浏览态无步进器时价格居中（真机反馈） -->
              <view
                class="product-footer"
                :class="{ 'has-stepper': sessionActive && state === 'SHOPPING' && mockEnabled }"
              >
                <text class="product-price">{{ productPriceLabel(p) }}</text>
                <view
                  v-if="sessionActive && state === 'SHOPPING' && mockEnabled"
                  class="product-stepper"
                  :class="{ 'is-empty': selectedQty(p) <= 0 }"
                  role="group"
                  aria-label="数量选择"
                  @click.stop="noop"
                >
                  <text
                    v-if="selectedQty(p) > 0"
                    class="stepper-btn minus"
                    role="button"
                    :aria-label="`减少 ${p.skuName}`"
                    :data-testid="`product-step-minus-${p.skuId}`"
                    :data-sku-id="p.skuId"
                    @click.stop="onRemoveProductTap"
                    >−</text
                  >
                  <text v-if="selectedQty(p) > 0" class="stepper-qty">{{ selectedQty(p) }}</text>
                  <text
                    class="stepper-btn plus"
                    :class="{ disabled: !canAddProduct(p) }"
                    role="button"
                    :aria-disabled="!canAddProduct(p) ? 'true' : 'false'"
                    :aria-label="`增加 ${p.skuName}`"
                    :data-testid="`product-step-plus-${p.skuId}`"
                    :data-sku-id="p.skuId"
                    @click.stop="onAddProductTap"
                    >+</text
                  >
                </view>
              </view>
              <!--
                2026-12-17：「详情」是导航链接（Type C 纯链接），不收敛到 app-button——
                app-button text 会丢掉刻意的浅灰药丸底，且 brand 色在浅底对比度(3.7:1)反低于原 text-muted(4.4:1)。
                只修真正的问题：字号 20rpx 过小（→var(--font-size-sm)）+ 圆角写死 999rpx（→var(--radius-pill)）。
              -->
              <text
                v-if="detailVisible"
                role="button"
                class="product-detail-btn"
                :aria-label="`查看 ${p.skuName} 详情`"
                :data-testid="`product-detail-${p.skuId}`"
                :data-sku-id="p.skuId"
                @click.stop="onProductDetailTap"
                >详情</text
              >
            </view>
          </view>
        </view>
        <view class="list-bottom" />
      </scroll-view>

      <!--
        🔴 故障报修 / 换一台 —— **常态入口**（2026-10-08 用户澄清）。
        成因是我上一轮把需求读反了：用户说的不是「两处重复所以删一个」，而是
        「底部那组常驻条**难看**，空态那组才是要的，把它做成常态」。
        ⇒ 这组从「只在空态卡内出现」提升为「页面常驻」；同时**换掉旧的常驻形态**。
        为什么这两个操作值得常驻：报修与换柜是「设备出问题时的唯一自救路径」，
        没有它们用户就只能找客服电话；而 `resetDevice` 全仓仅此一处入口
        （报修另有 help/orders/mine 三处），降级到空态等于让正常状态下无法换柜。

        形态取舍：旧常驻条是 描边胶囊 + 大字（font-weight 650 + 32rpx 横向内边距），
        视觉重量和 HomeCartBar 同级 ⇒ 两组控件在底部互相打架，这是「难看」的真正来源。
        现降为**一行小字辅助操作**：无描边、弱色、居中，字号仅 --font-size-caption。
        它是「兜底能力」不是「主操作」，就该用主次分明的层级，而不是抢注意力。
      -->
      <!--
        🔴 故障报修 / 换一台 —— 落地态保留（2026-10-08 用户澄清：常态入口，resetDevice
        全仓仅此一处）；**购物态隐藏**（2026-12-08 用户拍板）：门已开会话进行中，
        「换一台」必然被拒、报修也不合时宜，购物态下属于矛盾操作；设备异常自救
        仍可走错误卡「换一台」与订单页报修入口。
      -->
      <!-- 购物态弱化「遇到问题」入口：会话进行中或已进 SHOPPING 均不展示，避免与取货/关门主流程抢注意力 -->
      <view v-if="!sessionActive && state !== 'SHOPPING'" class="support-tools">
        <text role="button" class="support-link" @click="goReport">故障报修</text>
        <text class="support-sep" aria-hidden="true">·</text>
        <text role="button" class="support-link" @click="resetDevice">换一台</text>
      </view>

      <HomeCartBar
        above-tab-bar
        :shopping="sessionActive && state === 'SHOPPING'"
        :mock-enabled="mockEnabled"
        :session-active="sessionActive"
        :can-reopen="canReopen"
        :opening="opening"
        :cart-badge-text="cartBadgeText"
        :shopping-cart-label="shoppingCartLabel"
        :shopping-cart-amount="shoppingCartAmount"
        :shopping-cart-qty="shoppingCartQty"
        :cart-bar-hint="cartBarHint"
        :cart-bar-sub="cartBarSub"
        :cart-bar-action="cartBarAction"
        :state-tone="stateTone"
        @open-cart="openCartSheet"
        @clear-cart="clearSelectedCart"
        @reopen="reopenShop"
      />
    </view>

    <LiveCartSheet
      :visible="cartSheetVisible"
      :items="shoppingCartLines"
      :mock-mode="mockEnabled"
      :closing-door="closingDoor"
      :pay-score-ready="!!prepAccount?.payscoreEnabled"
      :pay-channel-text="cartPayChannelText"
      @close="cartSheetVisible = false"
      @settle="onCartSheetSettle"
    />

    <!-- 全屏开门/结算状态（竞品 openDoor 页） -->
    <FlowOverlay
      v-if="flowOverlayVisible"
      :tone="stateTone"
      :pulse="flowOverlayPulse"
      :title="flowOverlayTitle"
      :hint="flowOverlayHint"
      :device-label="deviceId ? deviceName || deviceId : ''"
      :device-sub-label="
        deviceId && deviceName && deviceName !== deviceId ? `柜机编号 ${deviceId}` : ''
      "
      :poll-capped="pollCapped"
      :poll-error="pollError"
      :show-refresh="!!((pollError || pollCapped) && sessionId)"
      :refresh-label="pollCapped ? '继续刷新' : '刷新会话状态'"
      :poll-refreshing="pollRefreshing"
      :show-orders="!!(pollCapped && sessionId)"
      :show-cancel="state === 'CREATED' || state === 'OPENING' || (opening && !sessionId)"
      :cancelling="cancelling"
      :cancel-disabled="openCreateInFlight && !sessionId"
      :cancel-label="openCreateInFlight && !sessionId ? '开门确认中…' : '取消本次开门'"
      :recognition-slow="recognitionSlow"
      @refresh="refreshSessionNow"
      @orders="goOrders"
      @cancel="cancelOpening"
      @defer="deferRecognitionWait"
    />

    <OpenPrepDrawer
      v-if="showPrepDrawer"
      :account="prepAccount"
      :entry-channel="entryChannel"
      :device-preauth-cents="devicePreauthCents"
      :device-id="deviceId"
      @done="onPrepDone"
      @cancel="onPrepCancel"
    />

    <!-- A1/A4：欠款补缴选渠道 / 支付失败恢复（本页直达，不绕道订单详情） -->
    <PayChannelSheet
      :visible="showPayChannelSheet"
      :options="payChannelOptions"
      :paying="payingPendingDebt"
      :failure-message="payFailure?.message || ''"
      :show-recharge="!!payFailure && /余额不足/.test(payFailure.message) && !rechargeUnavailable"
      @select="payWithChannel"
      @retry="retryPay"
      @recharge="goRechargeFromError"
      @close="closeChannelSheet"
    />

    <!-- 扩展功能：本柜商品详情弹层（consumer.product_detail.enabled，关时不渲染入口） -->
    <view
      v-if="detailProduct"
      role="button"
      aria-label="关闭商品详情"
      class="landing-mask"
      data-testid="product-detail-mask"
      @click="closeProductDetail"
    >
      <view
        role="button"
        class="landing-sheet"
        data-testid="product-detail-sheet"
        @click.stop="noop"
      >
        <text class="landing-sheet-title">{{ detailProduct.skuName }}</text>
        <view
          class="detail-hero"
          role="button"
          aria-label="查看商品大图"
          @click.stop="onDetailImageTap"
        >
          <image
            v-if="showThumb(detailProduct)"
            class="detail-img"
            :src="productThumb(detailProduct)"
            mode="aspectFill"
          />
          <text v-else class="detail-mark">{{ productGlyph(detailProduct) }}</text>
        </view>
        <view class="detail-rows">
          <view class="detail-row">
            <text class="detail-k">价格</text>
            <text class="detail-v">{{ productPriceLabel(detailProduct) }}</text>
          </view>
          <view v-if="!specRedundant(detailProduct.skuName, detailProduct.spec)" class="detail-row">
            <text class="detail-k">规格</text>
            <text class="detail-v">{{ detailProduct.spec }}</text>
          </view>
          <view v-if="detailProduct.category" class="detail-row">
            <text class="detail-k">分类</text>
            <text class="detail-v">{{ detailProduct.category }}</text>
          </view>
          <view class="detail-row">
            <text class="detail-k">在柜</text>
            <text class="detail-v"
              >{{ stockOf(detailProduct) }} {{ productUnit(detailProduct) }}</text
            >
          </view>
        </view>
        <text v-if="detailProduct.description" class="detail-desc">{{
          detailProduct.description
        }}</text>
        <view class="landing-sheet-actions">
          <!-- 转发给好友（open-type=share 走 onShareAppMessage，带商品图卡片）；微信/支付宝双端，H5 条件编译裁掉 -->
          <!-- #ifdef MP-WEIXIN || MP-ALIPAY -->
          <button class="detail-share-btn" open-type="share" :disabled="false">转发给好友</button>
          <!-- #endif -->
          <!--
            2026-12-17 按钮收敛：landing-sheet-btn（关闭）手写 <text> → app-button ghost。
            · 深色 sheet 上原 brand-ink 深底药丸；app-button 无 brand-ink 变体，用 ghost（浅底青绿字）保证可读。
            · 默认 block=true：本区 flex 行，与分享按钮等分（原 flex:1 1 0）。
          -->
          <app-button variant="ghost" label="关闭" @click="closeProductDetail" />
        </view>
      </view>
    </view>

    <!-- CB-082：开门前活动弹窗（运营配置，二选一位置；同活动当天只弹一次） -->
    <view
      v-if="popupVisible && beforeOpenPopup"
      class="promo-popup-mask"
      data-testid="promo-popup-before-open"
      role="button"
      aria-label="关闭活动弹窗"
      @click="closeBeforeOpenPopup"
    >
      <view class="promo-popup-card" role="presentation" @click.stop="noop">
        <image
          v-if="popupImageUrl"
          class="promo-popup-img"
          :src="popupImageUrl"
          mode="widthFix"
          role="button"
          aria-label="查看活动详情"
          @load="popupImageLoaded = true"
          @error="onBeforeOpenPopupImageError"
          @click="onBeforeOpenPopupTap"
        />
        <text
          role="button"
          class="promo-popup-close"
          aria-label="关闭活动弹窗"
          @click="closeBeforeOpenPopup"
          >×</text
        >
      </view>
    </view>

    <PrivacyConsentModal
      :visible="showPrivacy"
      policy-url="/pages/policy/detail?type=privacy"
      @accepted="onPrivacyAccepted"
      @declined="onPrivacyDeclined"
    />

    <!-- V611 首次开门录像单独同意：未勾选同意不放行开门（服务端同步门禁） -->
    <VideoConsentModal
      :visible="showVideoConsent"
      @accepted="onVideoConsentAccepted"
      @declined="onVideoConsentDeclined"
    />
  </view>
</template>

<script setup lang="ts">
import {
  onHide,
  onLoad,
  onReady,
  onShareAppMessage,
  onShareTimeline,
  onShow,
  onUnload
} from '@dcloudio/uni-app';
import { computed, ref, watch } from 'vue';
import OpenPrepDrawer from '@/components/open-prep-drawer.vue';
import PayChannelSheet from '@/components/pay-channel-sheet.vue';
import { useOrderPay } from '@/composables/use-order-pay';
import { buildRechargeUrl, isPendingPaymentBlock, payableOrderIds } from '@/utils/open-funnel';
import DeviceAdBanner from '@/components/device-ad-banner.vue';
import HomeLanding from '@/components/HomeLanding.vue';
import HomeCartBar from '@/components/HomeCartBar.vue';
import SettlementReviewCard from '@/components/SettlementReviewCard.vue';
import FlowOverlay from '@/components/FlowOverlay.vue';
import MarketingAdBanner from '@/components/marketing-ad-banner.vue';
import LiveCartSheet, { type LiveCartSheetLine } from '@/components/live-cart-sheet.vue';
import PrivacyConsentModal from '@aicabinet/shared-uni/components/privacy-consent-modal.vue';
import VideoConsentModal from '@/components/video-consent-modal.vue';
import { usePrivacyConsentModal } from '@aicabinet/shared-uni/use-privacy-consent';
import {
  clearOpenAttempt,
  consumerApi,
  ensureConsumerAuth,
  isConsumerLoggedIn,
  type MarketingPopup
} from '@/utils/consumer-api';
import { parseCabinetScan, parseLaunchOptions } from '@aicabinet/shared-uni/qrcode';
import { entrySignature, readEntryOptions, type EntryOptionsApi } from '@/utils/entry-options';
import { applyTabBarSkin } from '@/utils/tabbar-skin';
import { safeScanCodeWithReason, scanCodeErrorMessage } from '@aicabinet/shared-uni/safe-uni-call';
import {
  getBelowCapsulePadPx,
  getCapsuleRightGutterPx,
  getStatusBarPadPx
} from '@aicabinet/shared-uni/status-bar';
import landingBgUrl from '@/static/bg-shop-indoor.jpg';
import {
  sessionStateHint,
  sessionStateLabel,
  sessionStateTone
} from '@aicabinet/shared-uni/session-labels';
import {
  classifyOpenError,
  formatError,
  fmtMoney,
  type OpenErrorKind
} from '@aicabinet/shared-uni/format';
import {
  ACTIVE_SESSION_KEY,
  ORPHAN_ADOPT_BACKOFF_MS,
  ORPHAN_GRACE_MS,
  OPEN_TIMEOUT_MS,
  POLL_FAIL_WARN_AT,
  REVIEW_SESSION_KEY,
  SESSION_ACTIVE_STATES,
  SESSION_POLL_MS,
  abortSessionFallbackHint,
  beginCabinetEntryGate,
  blockedDeviceLandingError,
  classifyPollSessionState,
  concurrentEntryDecision,
  deviceStatusLabel,
  isAdoptableSession,
  isCabinetSoldOut,
  isEndedSessionReplayConflict,
  isTerminalSessionState,
  normalizeCabinetId,
  parseDeviceAvailability,
  sessionOpenDecision,
  settleWithin,
  shouldResumeSessionPolling,
  sleep,
  withTimeout,
  type DeviceAvailability
} from '@/utils/landing-session';
import { parseQuery } from '@aicabinet/shared-uni/query';
import { UI_COPY, loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import { useNetworkStatus } from '@aicabinet/shared-uni/use-network-status';
import { resumePendingRechargeIfAny } from '@/utils/recharge';
import { resolveMockEnabled } from '@/utils/runtime-flags';
import {
  adBannerEnabled,
  couponEntryEnabled,
  loadConsumerFlags,
  productDetailEnabled
} from '@/utils/feature-flags';
import { isRechargeAvailable, RECHARGE_UNAVAILABLE_HINT } from '@/utils/recharge-availability';
import {
  isPayReady,
  parsePreauthCents,
  resolveEntryChannelForUi,
  type EntryChannel
} from '@/utils/account';
import { absoluteImageUrl, productGlyph, productThumb } from '@/utils/product-thumb';
import { isSafeCampaignPath, openCampaignPath } from '@/utils/campaign-path';
import { consumerDisputeReviewCopy } from '@/utils/dispute-copy';
import { resolveSessionBill } from '@/utils/session-bill';
import { refreshMineTabBadge } from '@/utils/tab-badge';
import { createPopupSeenStore, todayKey } from '@/utils/popup-seen';
import {
  delay,
  showBillToast,
  showDisputeResolvedToast,
  showError,
  showSuccess,
  showConfirm,
  requestOrderSubscribe,
  showSubscribeFeedback,
  readSubscribeAck,
  markSubscribeAck,
  showLongError
} from '@/utils/notify';
import { useHomeCatalog } from '@/composables/use-home-catalog';
import { useSessionPoll } from '@/composables/use-session-poll';
import type {
  AccountDto,
  DeviceProduct,
  DisputeTicketDto,
  SessionDto
} from '@aicabinet/shared-types';

const { showPrivacy, refreshPrivacyGate, onPrivacyAccepted, onPrivacyDeclined } =
  usePrivacyConsentModal();

/**
 * V611 首次开门录像单独同意：开门前查服务端同意状态，未同意弹勾选窗；
 * 勾选后先落服务端证据（版本+时刻）才放行。查询/记录失败一律不放行
 * （宁可让用户重试，也不能在无同意证据时开门录像；服务端 createSession 同步门禁兜底）。
 */
const showVideoConsent = ref(false);
let videoConsentVersion = '';
let videoConsentResolve: ((ok: boolean) => void) | null = null;

let videoConsentRetryUsed = false;
let videoConsentPromise: Promise<boolean> | null = null;

async function ensureVideoRecordingConsent(
  prefetched?: PromiseSettledResult<{ consented: boolean; version: string }>,
  force = false
): Promise<boolean> {
  let status: { consented: boolean; version: string };
  try {
    // A2：状态已与柜状态/商品/账户并行预取，这里只消费结果（弹勾选窗仍在判柜可用之后）
    if (prefetched?.status === 'rejected') throw prefetched.reason;
    status = prefetched?.value ?? (await consumerApi.videoRecordingConsentStatus());
  } catch (e) {
    setLandingError('录像同意状态确认失败，请检查网络后重试。', 'other');
    showError(formatError(e));
    return false;
  }
  if (status.consented && !force) return true;
  if (videoConsentPromise) return videoConsentPromise;
  videoConsentVersion = status.version;
  showVideoConsent.value = true;
  videoConsentPromise = new Promise<boolean>((resolve) => {
    videoConsentResolve = (ok: boolean) => {
      videoConsentPromise = null;
      resolve(ok);
    };
  });
  return videoConsentPromise;
}

async function onVideoConsentAccepted() {
  showVideoConsent.value = false;
  try {
    const recorded = await consumerApi.recordVideoRecordingConsent(videoConsentVersion);
    videoConsentResolve?.(recorded.consented === true);
    if (!recorded.consented) showError('录像同意记录失败，请重试');
  } catch (e) {
    showError(formatError(e));
    videoConsentResolve?.(false);
  } finally {
    videoConsentResolve = null;
  }
}

/** 服务端门禁兜底拒绝（状态预取与建会话间版本/账号变化等）：识别后弹勾选窗自愈，不让用户对着错误码重试死循环。 */
function isVideoConsentRequired(e: unknown): boolean {
  const err = e as { code?: string; message?: string } | null;
  return (
    err?.code === 'VIDEO_CONSENT_REQUIRED' ||
    String(err?.message || '').includes('VIDEO_CONSENT_REQUIRED')
  );
}

function onVideoConsentDeclined() {
  showVideoConsent.value = false;
  setLandingError('未同意开门录像告知，暂无法开门购物。', 'other');
  videoConsentResolve?.(false);
  videoConsentResolve = null;
}

// 支付宝端真机复测（2026-12-08 15:56 截图实锤）：page-root{height:100vh} 模拟器生效、
// 真机 webview 失效——vh/百分比链/样式隔离在支付宝端逐层被实测不可靠。
// 内联 windowHeight(px) 是 orders/marketing 已用的终版方案：绝对单位，不依赖任何高度链。
// 非 MP-ALIPAY 端保持空对象（样式零改动）。
const alipayRootStyle = ref<Record<string, string>>({});
// #ifdef MP-ALIPAY
try {
  alipayRootStyle.value = {
    height: (uni.getSystemInfoSync().windowHeight || 0) + 'px'
  };
} catch {
  /* 取不到系统高度时维持 CSS 现状 */
}
// #endif

/** 真机：标题从微信胶囊下方起排，避免顶穿状态栏 */
const landingHeadStyle = ref({
  paddingTop: getBelowCapsulePadPx(28) + 'px'
});
/** 自定义顶栏：用胶囊 top/height 对齐，禁止再套一层 padding */
function readShopNavMetrics() {
  let paddingTop = getStatusBarPadPx();
  let rowHeight = 32;
  try {
    if (typeof uni.getMenuButtonBoundingClientRect === 'function') {
      const menu = uni.getMenuButtonBoundingClientRect();
      const top = Number(menu?.top) || 0;
      const height = Number(menu?.height) || 0;
      if (top > 0 && height > 0) {
        paddingTop = Math.ceil(top);
        rowHeight = Math.max(Math.ceil(height), 44);
      }
    }
  } catch {
    /* 用状态栏回退 */
  }
  const gutter = getCapsuleRightGutterPx();
  return { paddingTop, rowHeight, gutter };
}

function refreshLandingPad() {
  landingHeadStyle.value = {
    paddingTop: getBelowCapsulePadPx(28) + 'px'
  };
  applyShopNavMetrics();
}

function applyShopNavMetrics() {
  const m = readShopNavMetrics();
  shopNavWrapStyle.value = { paddingTop: `${m.paddingTop}px` };
  shopNavRowStyle.value = { height: `${m.rowHeight}px` };
  shopNavTitleStyle.value = {
    paddingLeft: `${m.gutter}px`,
    paddingRight: `${m.gutter}px`
  };
}

const shopNavWrapStyle = ref({ paddingTop: '0px' });
const shopNavRowStyle = ref({ height: '44px' });
const shopNavTitleStyle = ref({
  paddingLeft: '96px',
  paddingRight: '96px'
});
applyShopNavMetrics();

/** H5 无可靠扫码时提供手输；微信小程序主路径仅扫码（对齐竞品，不展示开发入口） */
const isH5 = ref(false);
// #ifdef H5
isH5.value = true;
// #endif
const showManualEntry = computed(() => isH5.value);

const deviceInput = ref('');
const deviceId = ref('');
const deviceName = ref('');
const entryChannel = ref<EntryChannel | null>(null);
const scanned = ref(false);
const enteringFlow = ref(false);
const showManual = ref(false);
const products = ref<DeviceProduct[]>([]);

// P3-3 切二：目录检索/分类/过滤逻辑收口 useHomeCatalog（datasetOf 供其余事件委托 handler 共用）
const {
  searchKeyword,
  activeCategory,
  productCategories,
  filteredProducts,
  resetCatalogFilter,
  clearSearchKeyword,
  clearCategory,
  datasetOf,
  onCategoryChipTap
} = useHomeCatalog(products);
const productsLoading = ref(false);
/** 商品目录加载失败（与售空严格区分，失败不得渲染「已售空/补货中」） */
const catalogLoadFailed = ref(false);
let catalogLoadSeq = 0;
const deviceStatusText = ref('');
const deviceOffline = ref(false);
/** 本柜开门预授权门槛（分），来自 DeviceStatus.preauthCents */
const devicePreauthCents = ref<number | null>(null);
const sessionId = ref('');
const state = ref('');
const stateLabel = ref('');
const stateHint = ref('');
const stateTone = ref('idle');
const opening = ref(false);
const cancelling = ref(false);
/**
 * M25：createSession 在途标记。HTTP 请求无法中止——本地「取消」清掉 opening/loading 后，
 * 后端仍会建会话并真实开门（仅靠服务端开门超时（默认 60s）清扫兜底）。因此在途期间必须禁用取消，
 * 只允许会话落号（sessionId 有值）后走取消接口，或等请求自然超时失败。
 */
const openCreateInFlight = ref(false);
const landingError = ref('');
const landingErrorKind = ref<OpenErrorKind>('other');
/**
 * 手机断网状态（shared-uni 三端统一监听，uni.onNetworkStatusChange 实时下发）。
 * 断网时落地页显示常驻提示，且开门入口直接拦截——与其让用户等开门请求
 * 超时（默认 60s），不如第一句话告诉他「没网」。恢复联网由监听自动更新，无需刷新。
 */
const { offline: netOffline, startNetworkWatch, stopNetworkWatch } = useNetworkStatus();
const lastFailedDeviceId = ref('');
const lastFailedChannel = ref<string | null>(null);
/** A1：409 待支付拦截标记（错误卡主动作「去支付」，付完自动续开 lastFailedDeviceId） */
const pendingPaymentBlock = ref(false);
/** 开门流程代际：并行预取窗口内取消开门后，迟到结果不得再继续建会话 */
let openFlowGeneration = 0;
const {
  paying: payingPendingDebt,
  payChannelOptions,
  showChannelSheet: showPayChannelSheet,
  payFailure,
  payNow: payPendingOrder,
  payWithChannel,
  retryPay,
  closeChannelSheet
} = useOrderPay();
const reviewSessionId = ref(String(uni.getStorageSync(REVIEW_SESSION_KEY) || ''));

function setActiveSession(id: string) {
  sessionId.value = id;
  uni.setStorageSync(ACTIVE_SESSION_KEY, id);
}

function clearActiveSession() {
  sessionId.value = '';
  try {
    uni.removeStorageSync(ACTIVE_SESSION_KEY);
  } catch {
    /* ignore */
  }
}

function setReviewSession(id: string) {
  reviewSessionId.value = id;
  uni.setStorageSync(REVIEW_SESSION_KEY, id);
}

function clearReviewSession() {
  reviewSessionId.value = '';
  try {
    uni.removeStorageSync(REVIEW_SESSION_KEY);
  } catch {
    /* ignore */
  }
}

const reviewTicket = ref<DisputeTicketDto | null>(null);
const reviewCopy = computed(() => consumerDisputeReviewCopy(reviewTicket.value));
const subscribeTmplId = ref('');
/**
 * 首页券包入口（扩展功能 `consumer.coupon_entry.enabled`）。
 * fail-closed：默认 false ⇒ 首页不渲染入口，与接入前完全一致。
 */
const couponEntryVisible = ref(false);
/** 支付分标语仅在签约渠道已启用时展示，未接通不承诺权益 */
const payScoreSloganVisible = ref(false);
/** 扩展功能：商品详情入口/弹层（`consumer.product_detail.enabled`，默认关 ⇒ 入口不渲染）。 */
const detailVisible = ref(false);
/**
 * 首页广告位（扩展功能 `consumer.ad_banner.enabled`）。
 * fail-closed：默认 false ⇒ 首页不渲染广告位，与接入前完全一致。
 */
const adBannerVisible = ref(false);
/** 营销轮播位是否已有内容（有则不再渲染设备投放位，避免双轮播） */
const marketingSlotVisible = ref(false);

/**
 * CB-082：开门前活动弹窗。运营在后台按活动配置（与关门后弹窗互斥）；
 * 同一活动每天最多弹一次（本地存储记日期），失败静默不打扰开门主流程。
 */
const beforeOpenPopup = ref<MarketingPopup | null>(null);
const popupVisible = ref(false);
const popupImageUrl = computed(() => absoluteImageUrl(beforeOpenPopup.value?.imageUrl));
const POPUP_SEEN_PREFIX = 'promoPopupSeen:';
/**
 * R2-C6：弹窗「今天已看过」标记原先是**一个活动一个 storage 键**（`promoPopupSeen:<id>`），
 * 只写不删 ⇒ 活动越多键越多，永久占着 storage。改为单个有界 map（落地在 utils/popup-seen.ts，
 * 与关门后弹窗共用一份实现），并顺手把历史遗留的前缀键迁移进来后删掉。
 */
const popupSeen = createPopupSeenStore(POPUP_SEEN_PREFIX);

let popupChecked = false;

// MA-579：日期键统一由 utils/popup-seen 的 todayKey 提供（东八区，且与写入侧同一份实现）

const popupImageLoaded = ref(false);
async function maybeShowBeforeOpenPopup() {
  if (popupChecked || !showLanding.value || showPrivacy.value) return;
  try {
    const list = await consumerApi.marketingPopups(
      'POPUP_BEFORE_OPEN',
      deviceId.value || undefined
    );
    popupChecked = true;
    const popup = (list || [])[0];
    if (!popup?.imageUrl) return;
    if (popupSeen.seenDay(popup.activityId) === todayKey()) return;
    beforeOpenPopup.value = popup;
    popupImageLoaded.value = false;
    popupVisible.value = true;
    reportPopup('POPUP_BEFORE_OPEN', popup.activityId, 'IMPRESSION');
  } catch {
    // 弹窗失败静默：不得阻塞扫码开门
  }
}

function reportPopup(
  position: 'POPUP_BEFORE_OPEN' | 'POPUP_AFTER_CLOSE',
  activityId: number,
  eventType: 'IMPRESSION' | 'CLICK'
) {
  // 打点失败只留痕、不打断弹窗体验。走队列：首屏弹窗展示早于微信静默登录完成，
  // 未登录时先暂存，登录成功后补发（直连端点必产 401，2026-11-11 实证）。
  consumerApi.reportPlacementEvent({ position, activityId, eventType });
}

function closeBeforeOpenPopup() {
  // 图片没加载出来就关掉 ≠ 已看过，不落「今日已看」标记
  if (beforeOpenPopup.value && popupImageLoaded.value) {
    popupSeen.markSeen(beforeOpenPopup.value.activityId);
  }
  popupVisible.value = false;
}

function onBeforeOpenPopupImageError() {
  popupVisible.value = false;
}

function onBeforeOpenPopupTap() {
  const target = beforeOpenPopup.value?.ctaPath;
  const navigable = !!target && isSafeCampaignPath(target);
  if (navigable && beforeOpenPopup.value) {
    reportPopup('POPUP_BEFORE_OPEN', beforeOpenPopup.value.activityId, 'CLICK');
  }
  closeBeforeOpenPopup();
  if (navigable && target) openCampaignPath(target);
}

/** 当前打开详情的商品（null = 弹层关闭）。 */
const detailProduct = ref<DeviceProduct | null>(null);
/**
 * 开门等待上限（秒）。必须与后端 `application.yml` 的 `SESSION_OPENING_EXPIRE_SECONDS`
 * （默认 60）保持一致：后端到点即判开门超时并清扫会话，前端若还显示「已等待 N 秒、可安全取消」
 * 就是在骗用户。R19-P3-7（2026-11-12）：此前前端硬编码 90，比后端多 30 秒。
 * 跨端一致性由 `scripts/check-open-timeout-contract.mjs`（check:open-timeout-contract）看守。
 */
const OPENING_EXPIRE_SECONDS = 60;
const openingSeconds = ref(OPENING_EXPIRE_SECONDS);
const brokenThumbs = ref<Record<string, boolean>>({});
const authPromptVisible = ref(false);
const showPrepDrawer = ref(false);
const prepAccount = ref<AccountDto | null>(null);
const recognitionDeferred = ref(false);
const recognitionElapsedSec = ref(0);
/** 演示点选：skuId -> 件数；实际扣款仍以关门识别为准 */
const selected = ref<Record<string, number>>({});
const mockEnabled = ref(false);
const closingDoor = ref(false);
const finishingSession = ref(false);
let recognitionTimer: ReturnType<typeof setInterval> | null = null;
/** 会话轮询进行中：弱网下 getSession 超时会超过 interval，跳过堆积请求 */
/** 连续轮询失败次数；达到阈值后升级弱网提示 */
let devicePollTimer: ReturnType<typeof setInterval> | null = null;
let countdownTimer: ReturnType<typeof setInterval> | null = null;
let prepResolve: ((ok: boolean) => void) | null = null;
/** 设备状态去抖：避免 2s 会话轮询期间重复请求 /devices/{id}/status */
let lastDeviceStatusRefreshAt = 0;
let lastDeviceStatusRefreshDevice = '';

/**
 * 识别/结算阶段的「慢」提示阈值——**与开门超时（OPENING_EXPIRE_SECONDS）不是一回事**。
 * A7 快赢（2026-12-24）：「稍后再看」出口提前到 25s 出现——识别慢时先给用户离开的
 * 选择，而不是钉在遮罩前等满 90s；识别本身照常在后台推进，账单仍进订单页。
 */
const recognitionSlow = computed(
  () =>
    ['RECOGNIZING', 'WAITING_UPLOAD', 'SETTLING'].includes(state.value) &&
    recognitionElapsedSec.value >= 25
);

const sessionActive = computed(
  () => !!sessionId.value && SESSION_ACTIVE_STATES.includes(state.value)
);

const showLanding = computed(() => !scanned.value && !enteringFlow.value);

/*
 * 2026-10-22 用户拍板（替代 2026-10-21 的「开过门永久记忆」方案）：
 * - 落地页（未扫码且未进入开门流程）⇒ **每次**都全屏沉浸、无底栏，
 *   不区分首触/老用户，不做任何 storage 记忆——「开过门显示底栏」
 *   只在单次购物流程（购物页）内成立，重新扫码进落地页即回到沉浸态；
 * - 购物页（扫码后）⇒ 显示底栏，可自由切订单/我的。
 * 旧实现（consumer_opened_once_v1 永久置位导致老用户落地页常驻底栏）已废弃删除。
 */

/*
 * F3 原生分享（竞品标配，本仓此前两端 0 命中）。
 * 刻意「不带 deviceId」：parseLaunchOptions 只要见到 deviceId 就把 autoOpen 判为 true
 * （shared-uni/qrcode.ts:199-202 用的是 `||` 短路，无法用 autoOpen=0 关掉），
 * 好友点开会被直接拽进开门流程 —— 而好友显然不在柜机前。
 * 故只分享首页入口：先把分享量数据拿到手，再谈「分享领券」那一档。
 */
const SHARE_TITLE = 'AI开门柜 · 扫码开门，拿了就走';
const SHARE_PATH = '/pages/index/index';

// onShareAppMessage 微信/支付宝双端恢复（支付宝端同样支持好友分享卡片，商品图保留）；
// 朋友圈 onShareTimeline 为微信专属，单独条件编译隔离。
onShareAppMessage(() => {
  // 商品详情弹层打开时分享该商品（带图卡片，获客直达）；否则默认首页入口
  if (detailProduct.value) {
    return {
      title: `${detailProduct.value.skuName} · AI开门柜`,
      path: SHARE_PATH,
      imageUrl: productThumb(detailProduct.value) || undefined
    };
  }
  return { title: SHARE_TITLE, path: SHARE_PATH, imageUrl: '/static/share-card.jpg' };
});
// #ifdef MP-WEIXIN
onShareTimeline(() => ({ title: SHARE_TITLE }));
// #endif

/** 仅微信小程序：启用右上角菜单的「发送给朋友/分享到朋友圈」（需 onShareTimeline 已注册）。编译期平台判定，替代已弃用的 getSystemInfoSync().uniPlatform 运行时探测 */
let isMpWeixin = false;
// #ifdef MP-WEIXIN
isMpWeixin = true;
// #endif

/** 仅支付宝小程序：入口渠道收口用（2026-12-10 F3：本端无微信支付分，WECHAT 需归一为 ALIPAY）。 */
let isMpAlipay = false;
// #ifdef MP-ALIPAY
isMpAlipay = true;
// #endif

/**
 * 入口渠道收口用的平台口径（见 utils/account 的 resolveEntryChannelForUi）。
 * 🔴 必须按编译期常量分三档：微信端把 ALIPAY→WECHAT，支付宝端把 WECHAT→ALIPAY，
 * H5 等 `other` 保持原样（两端小程序各自没有对方渠道的签约/扣款能力）。
 */
const uiPlatform: 'weixin' | 'alipay' | 'other' = isMpWeixin
  ? 'weixin'
  : isMpAlipay
    ? 'alipay'
    : 'other';

/** 2026-12-24 支付宝审查：支付未开通时开门余额不足不引导充值死路，改客服/敬请期待。 */
const alipayPayLive = ref(false);
const configLoaded = ref(false);
const rechargeUnavailable = computed(
  () =>
    isMpAlipay &&
    configLoaded.value &&
    !isRechargeAvailable({ alipayPayLive: String(alipayPayLive.value) }, 'alipay', {
      devMockAvailable: mockEnabled.value
    })
);

/**
 * 商品图大图预览（2026-10-14 审计补齐：争议/补货凭证早有 previewImage，卖的商品反而没有）。
 * 入口：① 商品格**长按**缩略图（长按后 tap 不触发，不会误加购）；② 详情弹层点大图。
 * 预览集=当前筛选下所有有图商品，定位到触发项。
 */
function previewProductImages(current?: DeviceProduct | null) {
  const urls = filteredProducts.value
    .filter((p) => showThumb(p))
    .map((p) => String(productThumb(p) || ''))
    .filter(Boolean);
  if (!urls.length) return;
  const cur = current ? String(productThumb(current) || '') : '';
  uni.previewImage({ urls, current: cur && urls.includes(cur) ? cur : urls[0] });
}

function onCellLongPress(p: DeviceProduct) {
  previewProductImages(p);
}

function onDetailImageTap() {
  previewProductImages(detailProduct.value);
}

/** 对齐扫码开门竞品：落地页全屏沉浸隐藏底栏；进入柜机流程后再显示 */
let hideTabBarTries = 0;
function hideLandingTabBar() {
  uni.hideTabBar({
    animation: false,
    fail: () => {
      if (hideTabBarTries >= 6) return;
      hideTabBarTries += 1;
      setTimeout(hideLandingTabBar, 80);
    },
    success: () => {
      hideTabBarTries = 0;
    }
  });
}

function showTabBarSafe() {
  uni.showTabBar({
    animation: false,
    fail: () => {
      /* 报修等非 Tab 页会报 fail not TabBar page */
    }
  });
}

function syncLandingTabBar() {
  // 2026-10-22 拍板：落地页一律沉浸（每次扫码进入都无底栏），不再区分开过门与否
  const immersiveLanding = showLanding.value;
  if (immersiveLanding) {
    hideTabBarTries = 0;
    hideLandingTabBar();
    // 隐藏底栏后视口底部安全区「窗口底色」改品牌深色，消落地页白条。
    // 仅微信小程序有此 API；H5 无实现 → 直接调用会抛 TypeError，拖垮 e2e TC-QUAL-001。
    // backgroundColorTop/Bottom：安卓手势条区域底色由 pages.json 页面级
    // backgroundColorBottom 兜底（动态 API 部分 ROM 不生效，2026-09-30 实测）。
    if (typeof uni.setBackgroundColor === 'function') {
      uni.setBackgroundColor({
        backgroundColor: '#115e59',
        backgroundColorTop: '#115e59',
        backgroundColorBottom: '#115e59'
      });
    }
  } else {
    // 购物页：显示底栏，可自由去订单/我的（落地页沉浸策略见上方 2026-10-22 注释）
    showTabBarSafe();
    applyTabBarSkin(showLanding.value);
    if (typeof uni.setBackgroundColor === 'function') {
      uni.setBackgroundColor({
        backgroundColor: showLanding.value ? '#115e59' : '#ffffff',
        backgroundColorTop: showLanding.value ? '#115e59' : '#ffffff',
        backgroundColorBottom: showLanding.value ? '#115e59' : '#ffffff'
      });
    }
  }
}

watch(showLanding, () => syncLandingTabBar(), { immediate: true });

const landingErrorTitle = computed(() => {
  if (pendingPaymentBlock.value) return '有待支付账单';
  switch (landingErrorKind.value) {
    case 'balance':
      return '余额不足';
    case 'device_not_found':
      return '柜机不存在';
    case 'device_paused':
      return '柜机暂停营业';
    case 'device_gathering':
      return '柜机采集上新中';
    case 'device_busy':
      return '柜机正忙';
    case 'rate_limit':
      return '开门过于频繁';
    default:
      return '暂时无法开门';
  }
});

const canReopen = computed(
  () =>
    scanned.value &&
    !!deviceId.value &&
    !sessionActive.value &&
    !opening.value &&
    !enteringFlow.value
);

const flowOverlayVisible = computed(() => {
  if (showPrepDrawer.value) return false;
  if (
    recognitionDeferred.value &&
    ['RECOGNIZING', 'WAITING_UPLOAD', 'SETTLING'].includes(state.value)
  ) {
    return false;
  }
  if (enteringFlow.value && !scanned.value) return true;
  if (opening.value && !sessionId.value) return true;
  if (['OPENING', 'CREATED', 'RECOGNIZING', 'WAITING_UPLOAD', 'SETTLING'].includes(state.value))
    return true;
  return false;
});

const flowOverlayPulse = computed(
  () =>
    ['OPENING', 'CREATED', 'RECOGNIZING', 'SETTLING', 'WAITING_UPLOAD'].includes(state.value) ||
    opening.value
);

const flowOverlayTitle = computed(() => {
  if (opening.value && !sessionId.value) return '正在开门';
  if (recognitionSlow.value) return '识别时间较长';
  if (stateLabel.value && stateLabel.value !== '-') return stateLabel.value;
  return '准备中';
});

const flowOverlayHint = computed(() => {
  if (state.value === 'OPENING' || state.value === 'CREATED') {
    const elapsed = Math.max(0, OPENING_EXPIRE_SECONDS - openingSeconds.value);
    return `已等待 ${elapsed} 秒，柜门无响应时可安全取消本次开门`;
  }
  if (recognitionSlow.value) {
    return `已识别 ${recognitionElapsedSec.value} 秒，结果出来后会生成账单，也可稍后再看`;
  }
  if (stateHint.value) return stateHint.value;
  if (opening.value) return '正在连接柜机并验证开门资格…';
  return '请稍候';
});

/** SHOPPING 态隐藏大 banner：设备栏「门已开·购物中」已表达同义信息，页面上半部留白给商品列表（真机反馈信息过多） */
const shoppingBannerVisible = computed(() => state.value !== 'SHOPPING');

const shoppingBannerTitle = computed(() => {
  if (state.value === 'SHOPPING') return '柜门已开，请取货';
  if (state.value === 'OPENING' || state.value === 'CREATED') return '正在开门，请稍候';
  if (['RECOGNIZING', 'WAITING_UPLOAD', 'SETTLING'].includes(state.value)) return '正在识别结算';
  if (canReopen.value) return '本柜价目（浏览）';
  return '选好商品后请关好柜门';
});

const shoppingBannerSub = computed(() => {
  if (state.value === 'SHOPPING') {
    // 2026-11-10：不再暗示「点一下就能关门结算」（真机是物理关门+自动结算），统一说清真实行为。
    return '取货后关好柜门，自动识别结算';
  }
  if (['RECOGNIZING', 'WAITING_UPLOAD', 'SETTLING'].includes(state.value)) {
    return '可先离开，账单会在「订单」中展示';
  }
  if (canReopen.value) return '上一单已结束，再买请再次开门';
  return '取走商品后关门，账单自动生成并扣款';
});

const catalogNotice = computed(() => {
  // 2026-12-24 体验批：购物态必须明示结算口径——以关门后识别结果为准，
  // 页面选数量/清单仅供参考，避免用户以为点选数量就是扣款数量。
  if (state.value === 'SHOPPING') {
    return mockEnabled.value
      ? '演示点选仅供参考；正式购物以关门后识别结果为准结算'
      : '以关门后识别结果为准结算，页面数量与清单仅供参考';
  }
  // 浏览态绿 banner 副标题已是「上一单已结束，再买请再次开门」，橙色提示不再复读
  // （2026-10-22 真机截图实锤同屏两行一字不差），改为展示价目口径这条有用信息。
  return '价目即结算价，按实际取走数量计费';
});

const cartBarHint = computed(() => {
  if (!sessionActive.value) return '浏览价目无需开门';
  return '以关门识别为准结算，选数量仅供参考';
});

const cartBarSub = computed(() => {
  if (!sessionActive.value) return '可先看看本柜有什么';
  return '';
});

const cartBarAction = computed(() => {
  if (state.value === 'SHOPPING') return '请关门';
  if (state.value === 'OPENING' || state.value === 'CREATED') return '开门中';
  if (state.value === 'RECOGNIZING' || state.value === 'WAITING_UPLOAD') return '识别中';
  if (state.value === 'SETTLING') return '结算中';
  return '进行中';
});

function payReady(acc: AccountDto) {
  // 门槛 0 = 预授权关闭，必须原样传（|| 会把 0 吞成默认门槛误拦）
  return isPayReady(acc, entryChannel.value, devicePreauthCents.value ?? undefined);
}

/**
 * 商品展示页是否挂微信支付分标签（CB-067 规范 P14：标签用于驱动开通决策）。
 *
 * 🔴 判据：**该渠道免密已就绪**才展示。
 * - 微信入口 → `payscoreEnabled`（微信支付分已开通）
 * - 支付宝入口 → `alipayAgreementEnabled`（支付宝先享后付已开通）
 * - 渠道未知 → 任意渠道就绪即展示（用户可能从任一端进来）
 *
 * 未就绪时挂标签 = 虚假承诺「先取后付」⇒ 用户开通失败即投诉（CB-012 记录的同行投诉形态）。
 * 🔴 标签只挂**微信支付分**品牌标识——支付宝侧是「芝麻先享/信用代扣」，品牌体系不同，
 * 不得套用微信支付分 logo（评审会判「支付渠道标识错用」）。
 */
const showPayScoreTag = computed(() => {
  const acc = prepAccount.value;
  if (!acc) return false;
  const channel = entryChannel.value;
  if (channel === 'WECHAT') return !!acc.payscoreEnabled;
  if (channel === 'ALIPAY') return false;
  // A2：渠道未解析时支付宝包内不得挂竞品品牌标签
  if (isMpAlipay) return false;
  return !!acc.payscoreEnabled;
});

/**
 * 购物车抽屉里的支付方式文案（CB-067 规范 P11：订单提交页须含「支付方式」）。
 * 微信支付分已开通时由 `pay-score-tag` 渲染品牌标识，此处只兜底非支付分渠道。
 */
const cartPayChannelText = computed(() => {
  const acc = prepAccount.value;
  if (!acc) return '账户余额';
  // C-07：与 showPayScoreTag 同口径，先看本次入口渠道，避免支付宝端把微信支付分当自己的支付方式。
  // #ifndef MP-ALIPAY
  if (entryChannel.value === 'WECHAT') return acc.payscoreEnabled ? '微信支付分' : '账户余额';
  // #endif
  if (entryChannel.value === 'ALIPAY') {
    return acc.alipayAgreementEnabled ? '支付宝先享后付' : '账户余额';
  }
  // A2：渠道未解析时支付宝包内不得渲染竞品品牌支付方式（字面量条件编译排除，不进支付宝包）
  // #ifndef MP-ALIPAY
  if (acc.payscoreEnabled && !isMpAlipay) return '微信支付分';
  // #endif
  if (acc.alipayAgreementEnabled) return '支付宝先享后付';
  if (acc.payscoreEnabled && isMpAlipay) return '账户余额';
  return '账户余额';
});

function readEntryOptionsCompat() {
  return readEntryOptions(uni as unknown as EntryOptionsApi);
}

async function applyExternalLaunch(launch: ReturnType<typeof parseLaunchOptions>) {
  if (launch.channel) {
    entryChannel.value = resolveEntryChannelForUi(launch.channel, uiPlatform);
  }
  if (!launch.deviceId) return;
  if (launch.autoOpen || !isH5.value) {
    // 微信主路径：柜号深链直接进购物流；H5 无 autoOpen 时仍可手输确认
    await startShoppingFlow(launch.deviceId, launch.channel);
  } else {
    deviceInput.value = launch.deviceId;
    showManual.value = true;
  }
}

/** 最近一次已处理的外部进入签名（防 onShow 重复触发同一入口；冷启动由 onLoad 初始化）。 */
let lastEntrySignature = '';

/**
 * 热启动扫码（2026-12-15 审查 P3）：小程序在后台时再扫柜门码不会重新 onLoad，
 * 只有 onShow；这里读 `getEnterOptionsSync` 的本次入口 query，签名变化才处理，
 * 避免每次切回前台都重放同一入口。
 */
async function applyEnterOptionsIfChanged(): Promise<boolean> {
  const entry = readEntryOptionsCompat();
  const sig = entrySignature(entry);
  if (!sig || sig === lastEntrySignature) return false;
  lastEntrySignature = sig;
  const query = entry.query;
  if (!query || typeof query !== 'object') return false;
  const launch = parseLaunchOptions(query as Record<string, string>);
  if (!launch.deviceId) return false;
  await applyExternalLaunch(launch);
  return true;
}

onLoad(async (opts) => {
  // 断网监听：落地页提示 + 开门拦截都依赖 netOffline（onUnload 摘除）
  startNetworkWatch();
  // 分享菜单：开启「发送给朋友/分享到朋友圈」原生入口（微信端；朋友圈分享已在 onShareTimeline 注册）
  // 成因注释：基础库 3.3.5 起 callback 风格 API 无回调时返回 Promise，测试号/未发布
  // appid 无分享权限会 fail no permission → 未处理 Promise 拒绝刷红控制台；失败无碍
  // 页面自身 onShareAppMessage/onShareTimeline，静默兜底即可
  if (isMpWeixin && typeof uni.showShareMenu === 'function') {
    uni.showShareMenu({ menus: ['shareAppMessage', 'shareTimeline'], fail: () => {} });
  }
  refreshLandingPad();
  const initialEntry = readEntryOptionsCompat();
  lastEntrySignature = entrySignature(initialEntry);
  let launch = parseLaunchOptions((opts || {}) as Record<string, string>);
  // 支付宝「关联普通链接二维码」的码值只进 App 启动参数，**页面 onLoad 拿不到**
  // （微信的 q 会透传到页面 query，支付宝不会）⇒ 不用启动参数兜底就会「扫进来停在首页」。
  if (!launch.deviceId) {
    const entryQuery = initialEntry.query;
    if (entryQuery && typeof entryQuery === 'object') {
      const fromEntry = parseLaunchOptions(entryQuery as Record<string, string>);
      if (fromEntry.deviceId) launch = fromEntry;
    }
  }
  // H5：兼容 ?deviceId= / hash 查询（柜门二维码 deep link）
  if (!launch.deviceId && typeof globalThis !== 'undefined') {
    try {
      const fromSearchMap = parseQuery(globalThis.location.search);
      const fromSearch = parseLaunchOptions(fromSearchMap);
      if (fromSearch.deviceId) {
        launch = fromSearch;
      } else if (globalThis.location.hash.includes('deviceId=')) {
        const hashQuery = globalThis.location.hash.split('?')[1] || '';
        const fromHash = parseLaunchOptions(parseQuery(hashQuery));
        if (fromHash.deviceId) launch = fromHash;
      }
    } catch {
      /* ignore */
    }
  }
  await applyExternalLaunch(launch);
});

onReady(() => {
  refreshLandingPad();
  syncLandingTabBar();
});

async function resumeReopenDeviceFlow(): Promise<boolean> {
  const reopen = uni.getStorageSync('reopen_device_id');
  if (!reopen) return false;
  uni.removeStorageSync('reopen_device_id');
  const ch = uni.getStorageSync('reopen_entry_channel');
  if (ch) {
    uni.removeStorageSync('reopen_entry_channel');
    entryChannel.value = resolveEntryChannelForUi(ch, uiPlatform);
  }
  await startShoppingFlow(reopen, ch || undefined);
  return true;
}

async function resumeBrowseDeviceFlow() {
  const browse = uni.getStorageSync('browse_device_id');
  if (!browse) return;
  uni.removeStorageSync('browse_device_id');
  await showDeviceCatalog(String(browse));
}

async function onAuthenticatedShow() {
  // C-P2-10：结算跳转争议页期间禁止 reopen/restore 抢导航
  if (finishingSession.value) return;
  // 充值待确认是后台核对，不该阻塞首屏恢复（内部有 8×1.5s 轮询，P1-7）
  void resumePendingRechargeIfAny();
  await refreshReviewState();
  if (scanned.value && deviceId.value) refreshDeviceStatus();
  // 首页是 tabBar 常驻页且 disableScroll、无下拉刷新：切去订单/我的再回来时，
  // 此前只刷设备状态、不重拉商品目录，价目/库存（分/件）停在扫码那一刻。
  // 浏览态（无进行中会话、未在开门）回访必须静默重拉；会话中价格已锁定不打扰，
  // reopen/browse 交接键在场时由下方流程负责加载，避免同一次 onShow 双拉。
  if (
    scanned.value &&
    deviceId.value &&
    !sessionActive.value &&
    !opening.value &&
    !enteringFlow.value &&
    !uni.getStorageSync('reopen_device_id') &&
    !uni.getStorageSync('browse_device_id')
  ) {
    void loadDeviceAndProducts({ silent: true });
  }
  if (await resumeReopenDeviceFlow()) return;
  await resumeBrowseDeviceFlow();
  restoreActiveSession();
}

let showSeq = 0;

onShow(async () => {
  const seq = ++showSeq;
  refreshPrivacyGate();
  syncLandingTabBar();
  refreshLandingPad();
  await loadConsumerConfig();
  if (seq !== showSeq) return;
  void maybeShowBeforeOpenPopup();
  await ensureConsumerAuth();
  if (seq !== showSeq) return;
  // 热启动再扫柜门码：onLoad 不会重跑，由本次进入参数变化触发开门流程。
  await applyEnterOptionsIfChanged();
  if (seq !== showSeq) return;
  if (isConsumerLoggedIn()) {
    // C-13：登录成功后复位「请先登录」提示，避免回到落地页仍残留上一轮鉴权提示。
    authPromptVisible.value = false;
    // tabBar「我的」未读角标：进首页即同步（mine 页 onShow 还会再刷）
    void refreshMineTabBadge();
    // 🔴 2026-12-10 P2：从微信支付分授权页返回时抽屉必须重拉账户（见 refreshPrepAccount）
    if (showPrepDrawer.value) void refreshPrepAccount();
    await onAuthenticatedShow();
  }
  if (seq !== showSeq) return;
  // C-1：onHide 已 stopPoll()，而 sessionId 非空时 restoreActiveSession() 会提前 return，
  // 因此返回首页时必须在此兜底重启轮询，否则关门永不被识别（不弹账单、不跳结果页）。
  // onAuthenticatedShow 内部还有 reopen/browse 等提前 return 分支，放在它之后才不会被跳过。
  resumeSessionPollingIfActive();
  // 设备状态轮询依赖登录态：/devices/{id}/status 在网关侧默认拒绝（未登录必 401）。
  // 未登录时不启动轮询，否则控制台无限刷 401、首页状态被钉成登录错误；
  // 静默建档成功（微信登录生效）后下一次 onShow 再启动。
  if (isConsumerLoggedIn()) {
    startDevicePoll();
  }
});

onHide(() => {
  stopDevicePoll();
  stopPoll();
  stopRecognitionTimer();
  // 开门倒计时切后台停表（返回时 onShow→轮询→applySessionView 按 createdAt 重启）
  stopOpeningCountdown();
  // 切到订单/我的时务必显示底栏（hideTabBar 是全局的）
  showTabBarSafe();
});
onUnload(() => {
  stopNetworkWatch();
  stopPoll();
  stopDevicePoll();
  stopOpeningCountdown();
  stopRecognitionTimer();
  showTabBarSafe();
});

/** 规格去重（2026-10-22）：商品名本身已含规格串（忽略空格/大小写）⇒ 规格行不重复显示。 */
function specRedundant(skuName: string, spec?: string | null): boolean {
  if (!spec) return false;
  const norm = (s: string) => s.replace(/\s+/g, '').toLowerCase();
  return norm(skuName).includes(norm(spec));
}

function thumbTone(p: DeviceProduct) {
  const c = p.category || '';
  if (c.includes('饮料')) return 'drink';
  if (c.includes('零食')) return 'snack';
  if (c.includes('乳品')) return 'dairy';
  if (c.includes('方便')) return 'food';
  return 'default';
}

function onThumbError(skuId: string) {
  brokenThumbs.value[skuId] = true;
}

function showThumb(p: DeviceProduct) {
  return productThumb(p) && !brokenThumbs.value[p.skuId];
}

/**
 * 价目即结算价 ⇒ 卡片按「¥3.50/罐」渲染：unit 取商品档案计价单位，
 * 缺省「件」（与后端 `SkuCatalog.unit` 默认值一致，不能留空成「¥3.50/」）。
 */
/** 商品计价单位：优先商品档案 unit（瓶/罐/件…），缺省「件」 */
function productUnit(p: DeviceProduct) {
  return (p.unit || '').trim() || '件';
}

function productPriceLabel(p: DeviceProduct) {
  return `${fmtMoney(effectivePriceCents(p))}/${productUnit(p)}`;
}

/** CB-082：活动价（分）；无活动或活动价不低于原价时按原价。 */
function effectivePriceCents(p: DeviceProduct) {
  const activity = Number(p.activityPriceCents);
  if (Number.isSafeInteger(activity) && activity > 0 && activity < p.priceCents) {
    return activity;
  }
  return p.priceCents;
}

function activityPriceOf(p: DeviceProduct) {
  const activity = Number(p.activityPriceCents);
  return Number.isSafeInteger(activity) && activity > 0 && activity < p.priceCents ? activity : 0;
}

async function resetDevice() {
  if (sessionActive.value) {
    await showConfirm({
      title: '购物进行中',
      content: '请先关闭柜门完成结算，或等待当前购物流程结束',
      showCancel: false,
      confirmText: '我知道了'
    });
    return;
  }
  stopPoll();
  catalogLoadSeq += 1;
  catalogLoadFailed.value = false;
  clearSessionUi();
  scanned.value = false;
  enteringFlow.value = false;
  showManual.value = false;
  deviceId.value = '';
  deviceName.value = '';
  deviceStatusText.value = '';
  devicePreauthCents.value = null;
  pendingPaymentBlock.value = false;
  products.value = [];
  resetCatalogFilter();
}

function applyDeviceAvailability(
  status: Awaited<ReturnType<typeof consumerApi.deviceStatus>>
): DeviceAvailability {
  const avail = parseDeviceAvailability(status);
  deviceOffline.value = !avail.online;
  deviceStatusText.value = deviceStatusLabel(status, {
    offline: UI_COPY.offline,
    paused: UI_COPY.paused,
    replenishing: UI_COPY.replenishing,
    inUse: UI_COPY.inUse,
    onlineReady: UI_COPY.onlineReady
  });
  return avail;
}

function markOpenFailed(cabinetId: string) {
  catalogLoadSeq += 1;
  catalogLoadFailed.value = false;
  scanned.value = false;
  deviceId.value = '';
  // 🔴 2026-12-10 P3：回到落地页时把上一台柜机的目录清掉——否则下一次开门若商品接口失败，
  // 购物页会先渲染出**上一台柜机**的价目（applyProductsResult 失败分支已清，但设备状态/名称仍残留）。
  deviceName.value = '';
  deviceStatusText.value = '';
  products.value = [];
  // C-11：失败收口必须同时清空已选数量——此前只清 products，selected 残留导致购物车件数/金额
  // 与商品列表脱节（被拒设备或异常退出后再开另一台柜时，同 skuId 的旧数量还会被沿用）。
  selected.value = {};
  resetCatalogFilter();
  lastFailedDeviceId.value = cabinetId;
  lastFailedChannel.value = entryChannel.value;
}

function rejectBlockedDevice(cabinetId: string, avail: DeviceAvailability): boolean {
  if (!avail.blocked) return false;
  markOpenFailed(cabinetId);
  const err = blockedDeviceLandingError(avail.online, avail.reason, deviceStatusText.value);
  // 同上：错误卡已带完整动作按钮，不再叠加原生 toast（双弹窗去重）。
  setLandingError(err.msg, err.kind);
  return true;
}

function applyProductsResult(result: PromiseSettledResult<DeviceProduct[]>) {
  if (result.status === 'fulfilled') {
    catalogLoadFailed.value = false;
    products.value = normalizeProducts(result.value);
    clampSelectionToStock();
    return;
  }
  catalogLoadFailed.value = true;
  products.value = [];
  resetCatalogFilter();
  // C-11：商品加载失败必须同步清掉已选数量，否则购物车件数与金额脱节（演示态会提交空车）。
  clampSelectionToStock();
  showError(formatError(result.reason));
}

/** 接管服务端会话：写入活动会话、同步视图并启动轮询。 */
function adoptSession(s: SessionDto) {
  lastFailedDeviceId.value = '';
  lastFailedChannel.value = null;
  pendingPaymentBlock.value = false;
  setActiveSession(s.sessionId);
  applySessionView(s);
  startPoll();
}

/**
 * C-2：开门请求「超时」不等于失败。
 * withTimeout 只放弃等待，底层 createSession 仍在途（request 层 12s 超时 + 内部 600ms 重试，
 * 最长约 24.6s），而服务端按 idempotencyKey 幂等回放同一会话。因此这里先给在途请求一段宽限期，
 * 再退避轮询 /sessions/active，最后才判失败——否则会出现「柜门已开、订单可能已产生、客户端毫无感知」
 * 的幽灵会话（唯一可能造成用户不知情被扣款的路径）。
 */
async function adoptOrphanSession(
  cabinetId: string,
  options: { pendingCreate?: Promise<SessionDto>; delays?: readonly number[] } = {}
): Promise<boolean> {
  const { pendingCreate, delays = ORPHAN_ADOPT_BACKOFF_MS } = options;
  if (pendingCreate) {
    const late = await settleWithin(pendingCreate, ORPHAN_GRACE_MS);
    if (late && isAdoptableSession(late, cabinetId)) {
      adoptSession(late);
      showSuccess('已恢复开门会话');
      return true;
    }
  }
  for (const delay of delays) {
    if (delay > 0) await sleep(delay);
    // 其它路径（轮询/恢复）已接管时无需重复查询
    if (sessionId.value) return true;
    try {
      const s = await consumerApi.activeSession();
      if (isAdoptableSession(s, cabinetId)) {
        adoptSession(s as SessionDto);
        showSuccess('已恢复开门会话');
        return true;
      }
    } catch {
      /* 查询失败：继续退避重试，全部失败才走原失败路径 */
    }
  }
  return false;
}

async function handleSessionOpenResult(
  cabinetId: string,
  sessionResult: PromiseSettledResult<SessionDto>,
  pendingCreate?: Promise<SessionDto>
): Promise<boolean> {
  let staleKey = false;
  if (sessionOpenDecision(sessionResult.status) === 'adopt_fulfilled') {
    const fulfilled = (sessionResult as PromiseFulfilledResult<SessionDto>).value;
    if (isAdoptableSession(fulfilled, cabinetId)) {
      adoptSession(fulfilled);
      return true;
    }
    // 后端回放状态闸（SessionService.validateIdempotentReplay，2026-11-10 审计 P0-4）：
    // COMPLETED/CANCELLED/DISPUTED 已改回 409（走下方 else-if）；FAILED 有意原样放行，
    // 客户端可展示失败原因或换新键重开——本端选择后者。终态判据在此是第二道防线。
    staleKey = true;
  } else if (
    sessionResult.status === 'rejected' &&
    isEndedSessionReplayConflict(sessionResult.reason)
  ) {
    // P0-4 残留（2026-11-10）：旧键命中已结束会话、后端回 409「会话已结束」。
    // 必须作废旧键换新键真开一次，否则 TTL（≤2min）内重扫同柜会反复撞 409。
    staleKey = true;
  }
  if (staleKey) {
    clearOpenAttempt();
    try {
      const reopened = await withTimeout(
        consumerApi.createSession(cabinetId, entryChannel.value),
        OPEN_TIMEOUT_MS,
        '开门请求超时，请检查网络后重试'
      );
      if (isAdoptableSession(reopened, cabinetId)) {
        adoptSession(reopened);
        return true;
      }
      // 新键仍非可接管态：交给孤儿会话查询兜底，不在这里直接判死
      pendingCreate = Promise.resolve(reopened);
    } catch {
      /* 换键重开失败（业务拒绝/超时）：继续孤儿查询，失败文案走原有降级路径 */
    }
  }
  if (await adoptOrphanSession(cabinetId, { pendingCreate })) return true;
  // VIDEO_CONSENT_REQUIRED 自愈：强制弹勾选窗，同意落证据后只重试建会话一次。
  if (
    sessionResult.status === 'rejected' &&
    isVideoConsentRequired(sessionResult.reason) &&
    !videoConsentRetryUsed
  ) {
    videoConsentRetryUsed = true;
    if (await ensureVideoRecordingConsent(undefined, true)) {
      try {
        const reopened = await withTimeout(
          consumerApi.createSession(cabinetId, entryChannel.value),
          OPEN_TIMEOUT_MS,
          '开门请求超时，请检查网络后重试'
        );
        if (isAdoptableSession(reopened, cabinetId)) {
          adoptSession(reopened);
          return true;
        }
      } catch {
        /* 重试仍失败：落下方错误卡 */
      }
    }
  }
  markOpenFailed(cabinetId);
  const failReason =
    sessionResult.status === 'rejected' ? sessionResult.reason : new Error('开门失败');
  const kind = classifyOpenError(failReason);
  // 同上：只出错误卡，不再叠加原生 toast（双弹窗去重，2026-12-08 支付宝真测）。
  // A1：409 待支付拦截 ⇒ 错误卡给「去支付」直达补缴（重试开门必然再 409，是死胡同）
  setLandingError(formatError(failReason), kind, isPendingPaymentBlock(failReason));
  return false;
}

function resetDeviceOnOpenFailure(cabinetId: string) {
  if (sessionId.value) return;
  scanned.value = false;
  deviceId.value = '';
  deviceName.value = '';
  deviceStatusText.value = '';
  products.value = [];
  resetCatalogFilter();
  lastFailedDeviceId.value = cabinetId;
  lastFailedChannel.value = entryChannel.value;
}

/**
 * C-3：已有进行中会话时禁止再次开门。
 * 服务端 ensureNoBlockingSession 只拦「同一柜机被占用」，跨柜机的用户级并发会话拦不住；
 * 若放行，开门失败的错误会展示在新柜机的落地页，而本地 sessionId/ACTIVE_SESSION_KEY 已被覆盖，
 * 原柜机的轮询彻底失联（叠加 C-1 后不可自愈），原账单只能靠订单页事后发现。
 * canReopen 要求 !sessionActive，因此「再次开门」按钮不会被本拦截误伤。
 */
function rejectEntryWhenSessionActive(cabinetId: string): boolean {
  const decision = concurrentEntryDecision(sessionActive.value, deviceId.value || '', cabinetId);
  if (decision === 'allow') return false;
  if (decision === 'same_cabinet') {
    showError('当前柜机购物进行中，请先完成结算', 2400);
    return true;
  }
  setLandingError('你有一笔未完成的购物单，请先完成或取消后再开门。', 'device_busy');
  void showConfirm({
    title: '有未完成的购物单',
    content: '请先关闭当前柜门完成结算，或取消当前会话后再扫其他柜机。',
    confirmText: '查看订单',
    cancelText: '继续当前'
  }).then((ok) => {
    if (ok) goOrders();
  });
  return true;
}

function beginCabinetEntry(cabinetId: string, scanChannel?: string | null): boolean {
  const concurrent = concurrentEntryDecision(sessionActive.value, deviceId.value || '', cabinetId);
  const gate = beginCabinetEntryGate({
    cabinetId,
    opening: opening.value,
    enteringFlow: enteringFlow.value,
    concurrent
  });
  if (gate === 'busy') return false;
  if (gate === 'concurrent_blocked') {
    rejectEntryWhenSessionActive(cabinetId);
    return false;
  }
  if (gate === 'invalid_cabinet_id') {
    // 2026-10-16 编号规则定稿 EG+12 位：手输/扫码白名单已收紧（isCabinetIdInvalid），不再认字母夹具形态。
    setLandingError('柜机编号无效，请扫描柜门二维码或核对编号后重试。', 'device_not_found');
    lastFailedDeviceId.value = '';
    showError('柜机编号无效');
    return false;
  }
  const resolved = resolveEntryChannelForUi(scanChannel, uiPlatform) || entryChannel.value;
  if (resolved) entryChannel.value = resolved;
  return true;
}

async function ensureAuthForOpen(cabinetId: string): Promise<boolean> {
  if (await ensureConsumerAuth()) return true;
  uni.setStorageSync('reopen_device_id', cabinetId);
  if (entryChannel.value) {
    uni.setStorageSync('reopen_entry_channel', entryChannel.value);
  }
  authPromptVisible.value = true;
  return false;
}

type OpenPrefetch = {
  statusResult: PromiseSettledResult<Awaited<ReturnType<typeof consumerApi.deviceStatus>>>;
  productsResult: PromiseSettledResult<DeviceProduct[]>;
  accountResult: PromiseSettledResult<AccountDto>;
  videoResult: PromiseSettledResult<{ consented: boolean; version: string }>;
};

/**
 * A2 开门前置链并行化：鉴权后柜状态 / 商品 / 账户 / 录像同意状态四路并行预取，
 * 不再串行等四次往返。交互顺序：先判柜可用（含整柜售空），再弹录像同意窗与
 * 开通抽屉——柜不可用时不让用户先走开通流程。门槛只认本次柜状态（残值已清）。
 */
async function prefetchOpenData(cabinetId: string): Promise<OpenPrefetch> {
  opening.value = true;
  deviceId.value = cabinetId;
  productsLoading.value = true;
  const [statusResult, productsResult, accountResult, videoResult] = await Promise.allSettled([
    consumerApi.deviceStatus(cabinetId),
    withTimeout(consumerApi.deviceProducts(cabinetId), OPEN_TIMEOUT_MS, '商品加载超时，请重试'),
    consumerApi.account(),
    consumerApi.videoRecordingConsentStatus()
  ]);
  return { statusResult, productsResult, accountResult, videoResult } as OpenPrefetch;
}

async function prepareDeviceForOpen(cabinetId: string, prefetch: OpenPrefetch): Promise<boolean> {
  if (prefetch.statusResult.status === 'rejected') throw prefetch.statusResult.reason;
  const status = prefetch.statusResult.value;
  deviceName.value = status.deviceName || cabinetId;
  devicePreauthCents.value = parsePreauthCents(status.preauthCents);
  const avail = applyDeviceAvailability(status);
  // C-2 收口：柜机被占用时，若占用会话本身就是当前用户的（超时后落库的幽灵会话），
  // 直接接管继续轮询，而不是把用户挡在「柜机正在被使用」外面——否则他既进不去也退不出。
  // 此处没有在途请求，只需单次查询，不做退避以免拖慢「柜机正忙」的正常报错。
  if (avail.reason === 'SESSION' && (await adoptOrphanSession(cabinetId, { delays: [0] }))) {
    scanned.value = true;
    return false;
  }
  if (rejectBlockedDevice(cabinetId, avail)) return false;
  // 整柜售空禁止开门：商品已并行预取，售空闸在录像窗/开通抽屉之前判；
  // 商品接口失败/库存未知时不误拦（isCabinetSoldOut=false）。
  const productsResult = prefetch.productsResult;
  if (productsResult.status === 'fulfilled' && isCabinetSoldOut(productsResult.value)) {
    products.value = normalizeProducts(productsResult.value);
    clampSelectionToStock();
    markOpenFailed(cabinetId);
    setLandingError(
      '本柜商品已售空，正在补货中，暂不可开门。请稍后再试或换一台柜机。',
      'device_busy'
    );
    return false;
  }
  return true;
}

async function openDeviceSession(cabinetId: string, prefetch: OpenPrefetch) {
  scanned.value = true;
  // M25：createSession 即将发出，进入「取消不可用」窗口直至请求有结论
  openCreateInFlight.value = true;
  // C-2：先留下 createSession 的 promise 引用——超时只代表「放弃等待」，它仍可能在途并最终成功
  const createSessionPromise = consumerApi.createSession(cabinetId, entryChannel.value);
  const sessionResult = await withTimeout(
    createSessionPromise,
    OPEN_TIMEOUT_MS,
    '开门请求超时，请检查网络后重试'
  ).then(
    (value) => ({ status: 'fulfilled', value }) as PromiseSettledResult<SessionDto>,
    (reason) => ({ status: 'rejected', reason }) as PromiseSettledResult<SessionDto>
  );
  await handleSessionOpenResult(cabinetId, sessionResult, createSessionPromise);
  openCreateInFlight.value = false;
  applyProductsResult(prefetch.productsResult);
}

let openSubscribeBusy = false;
/**
 * 开门顺带请求账单订阅。触发点核实（2026-12-24）：已挂在扫码 onScan / 手输确认
 * confirmDevice / 重试 retryLastOpen 三个点击手势入口同步调用——微信
 * requestSubscribeMessage 必须在用户点击上下文内才稳定弹窗，移到「开门成功」
 * 异步回调后会静默失败，故不后移；开门失败时多订一次无害（一次性订阅按单消耗）。
 */
function requestOpenSubscribe() {
  // 平台硬门控：订阅消息为微信专属能力，仅 MP-WEIXIN 执行；支付宝/H5 直接返回，
  // 不得走到 requestOrderSubscribe（支付宝端无此 API，误调只会报错/弹错）。
  // #ifdef MP-WEIXIN
  if (openSubscribeBusy) return;
  const tmpl = subscribeTmplId.value;
  // 2026-12-09 真机反馈「每次开门都弹账单提醒已开启」：一次性订阅每单都要重订（请求不能省），
  // 但用户勾选「总是允许」后微信不再弹授权框、静默 accept——此时若仍弹成功 toast 就是纯骚扰。
  // 已授权过的模板 → 请求照发、成功静默；仅首次授权弹一次并落已授权标记。
  if (tmpl && readSubscribeAck(tmpl)) {
    void requestOrderSubscribe([tmpl]).catch(() => {
      /* 后台续订失败不打扰用户；下次开门会再请求 */
    });
    return;
  }
  openSubscribeBusy = true;
  // 必须在点击/扫码手势内同步进入 wrapper；提示异步返回，不阻塞开门编排。
  void requestOrderSubscribe(tmpl ? [tmpl] : undefined)
    .then((result) => {
      showSubscribeFeedback(result, '账单提醒已开启');
      if (tmpl && result.items.some((item) => item.tmplId === tmpl && item.status === 'accept')) {
        markSubscribeAck(tmpl);
      }
    })
    .catch(() => showError('提醒授权失败，请重试'))
    .finally(() => {
      openSubscribeBusy = false;
    });
  // #endif
}

async function startShoppingFlow(id: string, scanChannel?: string | null) {
  // 断网拦截：开门/商品接口全部不可用，直接给可读文案，不等请求超时。
  // 放在 beginCabinetEntry 之前，避免污染「已进入流程」的页面状态。
  if (netOffline.value) {
    setLandingError('当前手机没有网络，请检查 Wi-Fi 或移动数据后重试。', 'other');
    showError('网络未连接，请检查网络后重试');
    return;
  }
  const cabinetId = normalizeCabinetId(id);
  if (!beginCabinetEntry(cabinetId, scanChannel)) return;

  enteringFlow.value = true;
  landingError.value = '';
  landingErrorKind.value = 'other';
  pendingPaymentBlock.value = false;
  // A2：预授权门槛不用上一台柜残值——先清，prepareDeviceForOpen 按当前柜状态重算后
  // 才判 payReady / 开抽屉（旧顺序抽屉在柜状态之前，必然吃残值）。
  devicePreauthCents.value = null;
  prepAccount.value = null;

  videoConsentRetryUsed = false;
  const generation = ++openFlowGeneration;
  try {
    if (!(await ensureAuthForOpen(cabinetId))) return;
    const prefetch = await prefetchOpenData(cabinetId);
    if (generation !== openFlowGeneration) return;
    if (!(await prepareDeviceForOpen(cabinetId, prefetch))) return;
    if (!(await ensureVideoRecordingConsent(prefetch.videoResult))) return;
    if (generation !== openFlowGeneration) return;
    if (!(await ensureCanOpenDoor(prefetch.accountResult))) return;
    if (generation !== openFlowGeneration) return;
    await openDeviceSession(cabinetId, prefetch);
  } catch (e) {
    resetDeviceOnOpenFailure(cabinetId);
    // 开门失败只出错误卡（带「重试开门/换一台」动作），不再叠加原生 toast——
    // 2026-12-08 支付宝真测：双弹窗同一文案提示两遍，toast 还遮挡页面中段。
    setLandingError(formatError(e), 'other');
  } finally {
    if (generation === openFlowGeneration) {
      productsLoading.value = false;
      opening.value = false;
      enteringFlow.value = false;
      // M25：兜底复位，防止 openDeviceSession 异常退出时残留「取消不可用」状态
      openCreateInFlight.value = false;
    }
  }
}

function setLandingError(message: string, kind: OpenErrorKind = 'other', pendingPayment = false) {
  landingError.value = message;
  landingErrorKind.value = kind;
  pendingPaymentBlock.value = pendingPayment;
}

function goRechargeFromError() {
  if (rechargeUnavailable.value) {
    // 未开通：不跳充值死路，客服/敬请期待引导（错误卡保留，用户可换柜/重试）
    void showConfirm({
      title: '在线充值暂未开通',
      content: RECHARGE_UNAVAILABLE_HINT,
      showCancel: false
    });
    return;
  }
  landingError.value = '';
  closeChannelSheet();
  // A3：带回流意图（原柜 + 当前柜门槛 + 渠道），充值页按差额给默认金额，成功自动续开
  uni.navigateTo({
    url: buildRechargeUrl({
      deviceId: lastFailedDeviceId.value || deviceId.value,
      thresholdCents: devicePreauthCents.value,
      entryChannel: lastFailedChannel.value || entryChannel.value
    })
  });
}

/**
 * A1 欠款拦截「去支付」：复用订单列表补缴机制（useOrderPay）逐笔付清待支付单，
 * 全部付清后自动续开原柜，不重扫。待支付单可能不在订单首屏，按页扫描（上限 10 页）。
 * 选渠道 / 支付失败走本页弹层恢复，onPaid 链保留，恢复成功仍自动续开。
 */
let payPendingInFlight = false;
async function payPendingAndReopen() {
  const cabinetId = lastFailedDeviceId.value;
  // R18-B：paying 闩只在真正扣款阶段置位，扫描待支付单（弱网最长 10 页）
  // 与多单确认阶段双击可穿透 ⇒ 两轮扫描/两个确认框、付清后第二轮再对
  // 已支付单发起补缴。全程自带闩，finally 复位。
  if (!cabinetId || payingPendingDebt.value || payPendingInFlight) return;
  payPendingInFlight = true;
  try {
    await payPendingAndReopenInner(cabinetId);
  } finally {
    payPendingInFlight = false;
  }
}

async function payPendingAndReopenInner(cabinetId: string) {
  const payable: Array<{ orderId: string; totalAmountCents: number | null }> = [];
  const seenOrderIds = new Set<string>();
  try {
    for (let page = 0; page < 10; page++) {
      const data = await consumerApi.listOrders(page, 20);
      const items = data?.items ?? [];
      const ids = new Set(payableOrderIds(items));
      for (const o of items) {
        // 分页期间列表漂移会重复同一单，去重防付清后对已支付单再补缴
        if (!ids.has(o.orderId) || seenOrderIds.has(o.orderId)) continue;
        seenOrderIds.add(o.orderId);
        const cents = Number(o.totalAmountCents);
        payable.push({
          orderId: o.orderId,
          totalAmountCents: Number.isSafeInteger(cents) && cents >= 0 ? cents : null
        });
      }
      // total 缺失/非法时不得当 0 提前停扫（会漏掉后面的待支付单）
      const total = Number(data?.total);
      if (items.length < 20) break;
      if (Number.isSafeInteger(total) && total >= 0 && (page + 1) * 20 >= total) break;
    }
  } catch (e) {
    showError(formatError(e) || '待支付账单加载失败，请重试');
    return;
  }
  if (!payable.length) {
    // 已无可补缴单（刚付清 / 状态已变）：直接续开，不让用户困在错误卡
    pendingPaymentBlock.value = false;
    landingError.value = '';
    void startShoppingFlow(cabinetId, lastFailedChannel.value);
    return;
  }
  if (payable.length > 1) {
    const amountsKnown = payable.every((o) => o.totalAmountCents != null);
    const totalCents = payable.reduce((sum, o) => sum + (o.totalAmountCents ?? 0), 0);
    const confirmed = await showConfirm({
      title: '支付待支付账单',
      content: amountsKnown
        ? `共有 ${payable.length} 笔待支付账单，合计 ${fmtMoney(totalCents)}，支付后将自动继续开门。`
        : `共有 ${payable.length} 笔待支付账单，支付后将自动继续开门。`,
      confirmText: '去支付'
    });
    if (!confirmed) return;
  }
  const queue = [...payable];
  const payNext = async (): Promise<void> => {
    const next = queue.shift();
    if (!next) {
      pendingPaymentBlock.value = false;
      landingError.value = '';
      await startShoppingFlow(cabinetId, lastFailedChannel.value);
      return;
    }
    await payPendingOrder(next.orderId, { onPaid: payNext });
  };
  await payNext();
}

/** 扩展功能：首页券包入口前置（`consumer.coupon_entry.enabled`）。 */
function goCoupons() {
  uni.navigateTo({ url: '/pages/coupons/coupons' });
}

function retryLastOpen() {
  requestOpenSubscribe();
  const id = lastFailedDeviceId.value;
  if (!id) return;
  landingError.value = '';
  startShoppingFlow(id, lastFailedChannel.value);
}

function dismissAuthPrompt() {
  authPromptVisible.value = false;
}

function goLoginFromScan() {
  authPromptVisible.value = false;
  uni.navigateTo({
    url: '/pages/login/login?redirect=' + encodeURIComponent('/pages/index/index')
  });
}

function goOrders() {
  uni.switchTab({ url: '/pages/orders/orders' });
}

function goMine() {
  uni.switchTab({ url: '/pages/mine/mine' });
}

/**
 * 2026-12-10 §22 P3：原先这里还有 `_contactOps` 与 `onLiveNeedHelp` 两个函数 ——
 * 后者只挂在 HomeCartBar 的 `@need-help` 上，而该组件从不 emit（§3 拍板「不恢复 live 求助/刷新入口」），
 * 前者零调用方 ⇒ 均为死代码，已连同 `servicePhone` ref 与 `safeMakePhoneCall` 导入一并删除。
 */
async function loadConsumerConfig() {
  // 2026-12-10 §22 P3：改走 loadConsumerFlags() 进程内缓存（命中即零请求；失败回空表 ⇒
  // 开关全关 fail-closed；缓存由 loadConsumerFlags 自己填，不再需要 seedConsumerFlags）
  const cfg = await loadConsumerFlags();
  subscribeTmplId.value = String(cfg?.wechatSubscribeTemplateId || '').trim();
  mockEnabled.value = resolveMockEnabled(cfg?.mockEnabled);
  alipayPayLive.value = cfg?.alipayPayLive === 'true';
  payScoreSloganVisible.value = cfg?.payScoreSignEnabled === 'true';
  configLoaded.value = true;
  couponEntryVisible.value = couponEntryEnabled();
  detailVisible.value = productDetailEnabled();
  adBannerVisible.value = adBannerEnabled();
}

async function refreshReviewState() {
  const sid = String(uni.getStorageSync(REVIEW_SESSION_KEY) || '');
  if (!sid || !isConsumerLoggedIn()) {
    clearReviewSession();
    reviewTicket.value = null;
    return;
  }
  try {
    const disputes = await consumerApi.listMyDisputes();
    const ticket = disputes.find((d) => d.sessionId === sid);
    if (!ticket || ticket.status !== 'OPEN') {
      clearReviewSession();
      reviewTicket.value = null;
      if (ticket?.status === 'RESOLVED') {
        showDisputeResolvedToast(ticket);
      }
      return;
    }
    setReviewSession(sid);
    reviewTicket.value = ticket;
  } catch {
    // 弱网不造假票，避免误显示「审核中」；保留 storage 供下次 onShow 重试
    reviewSessionId.value = '';
    reviewTicket.value = null;
  }
}

function dismissReview() {
  clearReviewSession();
  reviewTicket.value = null;
}

function goReviewDetail() {
  const sid = reviewSessionId.value || String(uni.getStorageSync(REVIEW_SESSION_KEY) || '');
  const tid = reviewTicket.value?.ticketId || '';
  const q = [
    tid ? `ticketId=${encodeURIComponent(tid)}` : '',
    sid ? `sessionId=${encodeURIComponent(sid)}` : ''
  ]
    .filter(Boolean)
    .join('&');
  if (!q) {
    goOrders();
    return;
  }
  uni.navigateTo({ url: `/pages/dispute/detail?${q}` });
}

function ensureCanOpenDoor(prefetched?: PromiseSettledResult<AccountDto>): Promise<boolean> {
  // A2：账户已并行预取；payReady 在此按当前柜门槛（devicePreauthCents）判定
  const accountPromise =
    prefetched?.status === 'fulfilled'
      ? Promise.resolve(prefetched.value)
      : prefetched?.status === 'rejected'
        ? Promise.reject(prefetched.reason)
        : consumerApi.account();
  return accountPromise
    .then((acc) => {
      // 🔴 V326（CB-014）语义：实名**不是**开门前提，开门只看免密/余额就绪。
      //   旧条件 `acc.verified && payReady(acc)` 会让「未实名但免密就绪」的用户
      //   掉进开通抽屉死局——抽屉内部只判 payReady ⇒ ✓ 态藏掉全部按钮且不自动关闭
      //   （2026-10-20 真机实证：✓ 圆圈被当成按钮点，毫无反应）。
      // 🔴 2026-12-10 P2：prepAccount 必须**无条件**赋值。原实现只在「未就绪」分支赋值，
      // 已开通免密的用户直接 return ⇒ 商品页的支付分标签（showPayScoreTag）与购物车
      // 支付方式文案（cartPayChannelText）永远拿到 null，退回「账户余额」，
      // 用户看不到自己已开通的先享后付。
      prepAccount.value = acc;
      if (acc.operator || payReady(acc)) return true;
      showPrepDrawer.value = true;
      return new Promise<boolean>((resolve) => {
        prepResolve = resolve;
      });
    })
    .catch((e) => {
      showError(formatError(e) || '账户信息加载失败');
      return false;
    });
}

/**
 * 抽屉可见时重拉账户（失败保留上一次结果：不能把抽屉打回「未就绪」）。
 *
 * 🔴 2026-12-10 P2：用户从微信支付分授权页（`wx.openBusinessView`）返回时页面 onShow 触发，
 * 此时必须重拉 —— 抽屉自己只在拉起授权页后短轮询，页面侧再刷一次作双保险；
 * prepAccount 变更会经 props 同步进抽屉。
 */
async function refreshPrepAccount() {
  try {
    prepAccount.value = await consumerApi.account();
  } catch {
    /* keep last */
  }
}

function onPrepDone(channel?: EntryChannel | null) {
  if (channel) entryChannel.value = channel;
  showPrepDrawer.value = false;
  prepResolve?.(true);
  prepResolve = null;
}

function onPrepCancel() {
  showPrepDrawer.value = false;
  prepResolve?.(false);
  prepResolve = null;
}

/**
 * 相机权限被拒时给一条能自救的路径（去设置页开权限 / 改手动输入），
 * 而不是只弹一句「扫码失败」。
 *
 * 🔴 2026-12-10 P2：原实现用 `safeScanCode()`，它把 cancel / denied / failed / unsupported
 * 全部压成 `null` ⇒ 相机权限被拒与用户主动取消长得一模一样，用户无从下手。
 * 口径与 `showSubscribeRejectGuide` 同族：有 `uni.openSetting` 才弹「去设置」。
 */
/**
 * A6 快赢（2026-12-24）：扫码失败的手动输柜号兜底。打开手输弹层并预填上次柜号
 * （本地 `last_device_id`，扫码成功/手输确认时写入），用户核对或改号即可，
 * 不必对着柜门抄编号。已有输入不覆盖。
 */
function openManualEntry() {
  if (!deviceInput.value.trim()) {
    const last = String(uni.getStorageSync('last_device_id') || '').trim();
    if (last) deviceInput.value = last;
  }
  showManual.value = true;
}

async function guideCameraPermission() {
  if (typeof uni.openSetting !== 'function') {
    showError(scanCodeErrorMessage({ result: null, status: 'denied' }));
    openManualEntry();
    return;
  }
  const go = await showConfirm({
    title: '需要相机权限',
    content: '扫码开门需要使用相机，请在小程序设置中允许后重试。',
    confirmText: '去设置',
    cancelText: '手动输入'
  });
  if (!go) {
    openManualEntry();
    return;
  }
  try {
    uni.openSetting({
      fail: () => {
        showError('打开设置失败，请手动输入柜机编号');
        openManualEntry();
      }
    });
  } catch {
    showError('打开设置失败，请手动输入柜机编号');
    openManualEntry();
  }
}

let scanInFlight = false;
async function onScan() {
  if (scanInFlight || opening.value || enteringFlow.value) return;
  scanInFlight = true;
  try {
    await onScanInner();
  } finally {
    scanInFlight = false;
  }
}

async function onScanInner() {
  requestOpenSubscribe();
  // C9：H5 无扫码实现，降级手动输入；其余平台必须保留失败原因（取消 / 拒权 / 失败 / 不支持）
  const outcome = await safeScanCodeWithReason();
  const raw = outcome.result?.trim() || '';
  if (!raw) {
    if (isH5.value || outcome.status === 'unsupported') {
      openManualEntry();
      showError(isH5.value ? '浏览器请手动输入柜机编号' : scanCodeErrorMessage(outcome));
      return;
    }
    if (outcome.status === 'denied') {
      await guideCameraPermission();
      return;
    }
    showError(scanCodeErrorMessage(outcome));
    // A6：扫码真失败（非用户主动取消）直接给手输兜底并预填上次柜号；
    // 取消是用户自己的选择，只提示、不弹层打扰。
    if (outcome.status !== 'cancelled') openManualEntry();
    return;
  }
  const parsed = parseCabinetScan(raw);
  if (parsed.alipayOnly) {
    // alipays:// 柜门码无柜号、须由支付宝扫一扫拉起；已在支付宝小程序内时不得再说「请使用支付宝扫码」。
    showError(isMpAlipay ? '请退出小程序，用支付宝扫一扫扫描柜门码' : '请使用支付宝扫码');
    return;
  }
  if (!parsed.deviceId) {
    landingError.value = '无法识别柜机二维码，请扫描柜门上的专用码。';
    landingErrorKind.value = 'device_not_found';
    // A6：识别不出柜号同样给手输兜底（原先仅 H5 打开弹层，小程序只剩一句提示）
    openManualEntry();
    showError('无法识别柜机二维码，请对准柜门专用码重试或手动输入柜机编号');
    return;
  }
  uni.setStorageSync('last_device_id', parsed.deviceId);
  startShoppingFlow(parsed.deviceId, parsed.channel);
}

function confirmDevice() {
  requestOpenSubscribe();
  let raw = deviceInput.value;
  // #ifdef H5
  if (!raw.trim() && typeof document !== 'undefined') {
    const el = document.querySelector(
      '.sheet-input, .uni-input-input, input'
    ) as HTMLInputElement | null;
    if (el?.value) raw = el.value;
  }
  // #endif
  deviceInput.value = raw;
  const parsed = parseCabinetScan(raw);
  const id = parsed.deviceId || raw.trim().toUpperCase();
  if (!id) {
    landingError.value = '请输入柜机编号。';
    landingErrorKind.value = 'device_not_found';
    showError('请输入柜机编号');
    return;
  }
  // 无效编号不落 last_device_id，避免下次手输预填一个必然被拒的号
  if (/^(?:EG[0-9]{12}|[0-9]{6,12})$/.test(id)) uni.setStorageSync('last_device_id', id);
  startShoppingFlow(id, parsed.channel);
}

function retryCatalogLoad() {
  void loadDeviceAndProducts();
}

async function loadDeviceAndProducts(opts?: { silent?: boolean }) {
  // F3 门闩前置（2026-10-24 缺陷类门禁）：ensureConsumerAuth 握手窗口内可二次进入，
  // 与 feedback.vue 修后形态一致——先置位，鉴权失败走 finally 复位。
  // silent（onShow 回访重载）：已有目录时不闪 loading、失败不弹 toast，保留旧目录。
  const silent = opts?.silent === true && products.value.length > 0;
  const targetDeviceId = deviceId.value;
  const seq = ++catalogLoadSeq;
  if (!silent) productsLoading.value = true;
  try {
    if (!(await ensureConsumerAuth())) return;
    // A13：柜状态与商品并行（状态只查一次，refreshDeviceStatus 内部即 deviceStatus）
    const [, list] = await Promise.all([
      refreshDeviceStatus(),
      consumerApi.deviceProducts(targetDeviceId)
    ]);
    if (seq !== catalogLoadSeq || targetDeviceId !== deviceId.value) return;
    catalogLoadFailed.value = false;
    products.value = normalizeProducts(list);
    clampSelectionToStock();
  } catch (e) {
    if (seq !== catalogLoadSeq || targetDeviceId !== deviceId.value) return;
    if (!silent) {
      catalogLoadFailed.value = products.value.length === 0;
      showError(formatError(e));
    }
  } finally {
    if (seq === catalogLoadSeq) productsLoading.value = false;
  }
}

function normalizeProducts(list: DeviceProduct[] | null | undefined): DeviceProduct[] {
  // 用 for-of 而非 map+filter：`filter((p): p is DeviceProduct => ...)` 会因
  // `DeviceProduct.quantity` 可选而报 TS2677（谓词类型必须是入参类型的子类型）。
  const normalized: DeviceProduct[] = [];
  for (const p of list || []) {
    // quantity/priceCents 缺失时 Number(null)=0 会造假售空/假 ¥0.00，整行丢弃
    if (p.quantity == null || p.priceCents == null) continue;
    const n = Number(p.quantity);
    const price = Number(p.priceCents);
    if (!Number.isFinite(n) || !Number.isSafeInteger(price) || price < 0) continue;
    normalized.push({ ...p, priceCents: price, quantity: Math.max(0, Math.floor(n)) });
  }
  return normalized;
}

function clampSelectionToStock() {
  let changed = false;
  const next: Record<string, number> = { ...selected.value };
  for (const [skuId, qty] of Object.entries(next)) {
    const p = products.value.find((x) => x.skuId === skuId);
    const max = p ? stockOf(p) : 0;
    const want = Math.max(0, qty || 0);
    const capped = Math.min(want, max);
    if (capped !== want) {
      changed = true;
      if (capped > 0) next[skuId] = capped;
      else delete next[skuId];
    }
  }
  if (changed) selected.value = next;
}

async function refreshDeviceStatus() {
  // 设备状态接口（ConsumerEndpoints.deviceStatus）在网关侧默认拒绝（WebConfig 白名单
  // 未放行动态状态接口），未登录调用必定 401。未登录时直接返回：
  // 既不发起请求，也不把登录错误钉在首页状态文案上（否则控制台无限刷 401）。
  if (!isConsumerLoggedIn()) {
    stopDevicePoll();
    return;
  }
  const targetDeviceId = deviceId.value;
  try {
    const s = await consumerApi.deviceStatus(targetDeviceId);
    if (targetDeviceId !== deviceId.value) return;
    deviceName.value = s.deviceName || targetDeviceId;
    // 门槛 0 = 预授权关闭，必须原样保留（>0 判据会把 0 吞成默认门槛误拦）
    devicePreauthCents.value = parsePreauthCents(s.preauthCents);
    const online = s.online === true || (s.onlineStatus || '').toUpperCase() === 'ONLINE';
    const reason = String(s.busyReason || '').toUpperCase();
    const unavailable = s.available === false;
    const remoteState = String(s.activeSessionState || '').toUpperCase();
    // 设备侧会话已进购物时，纠正本地仍停在开门中的文案
    if (
      remoteState === 'SHOPPING' &&
      (state.value === 'OPENING' || state.value === 'CREATED' || !state.value)
    ) {
      state.value = 'SHOPPING';
      stateLabel.value = sessionStateLabel('SHOPPING');
      stateHint.value = sessionStateHint('SHOPPING');
      stateTone.value = sessionStateTone('SHOPPING');
      stopOpeningCountdown();
    }
    // 仅真正离线视为 offline；暂停营业/占用走业务错误，避免误报「离线」
    deviceOffline.value = !online;
    if (!online) {
      deviceStatusText.value = UI_COPY.offline;
    } else if (state.value === 'SHOPPING' || remoteState === 'SHOPPING') {
      deviceStatusText.value = UI_COPY.doorOpenShopping;
    } else if (state.value === 'CREATED' || state.value === 'OPENING') {
      deviceStatusText.value = UI_COPY.opening;
    } else if (unavailable && reason === 'LOCKED') {
      deviceStatusText.value = UI_COPY.paused;
    } else if (unavailable && reason === 'REPLENISHMENT') {
      deviceStatusText.value = UI_COPY.replenishing;
    } else if (unavailable || s.busy || reason === 'SESSION') {
      deviceStatusText.value = UI_COPY.inUse;
    } else {
      deviceStatusText.value = UI_COPY.onlineReady;
    }
  } catch (e) {
    if (targetDeviceId !== deviceId.value) return;
    const kind = classifyOpenError(e);
    // 401：handleUnauthorized 已清会话（getConsumerToken 到期同样清会话），
    // 此时继续 30s 轮询 = 控制台无限刷 401、首页状态被钉成登录错误。停止轮询，
    // 等 onShow 重新完成静默建档后再由 enabled 路径恢复，不改动既有文案。
    if (!isConsumerLoggedIn()) {
      stopDevicePoll();
      return;
    }
    // 采集上新 ≠ 柜机离线：与停业/忙碌一样按「在线但暂不可开」展示
    if (kind === 'device_paused' || kind === 'device_gathering' || kind === 'device_busy') {
      deviceOffline.value = false;
      deviceStatusText.value = formatError(e);
    } else if (state.value === 'SHOPPING') {
      // 购物中状态查询弱网失败：保留「门已开」已知事实，不把柜机误报离线/错误
      deviceStatusText.value = UI_COPY.doorOpenShopping;
      deviceOffline.value = false;
    } else if (!deviceStatusText.value) {
      deviceStatusText.value = formatError(e);
    }
    // 其余瞬时失败保留上次已知状态文案，不造假离线
  }
}

/** 设备状态去抖：仅在设备变化或距上次刷新 ≥30s 时拉取，避免会话轮询重复请求 */
function refreshDeviceStatusThrottled(device: string) {
  const now = Date.now();
  const changed = device !== lastDeviceStatusRefreshDevice;
  const expired = now - lastDeviceStatusRefreshAt >= 30000;
  if (!changed && !expired) return;
  lastDeviceStatusRefreshDevice = device;
  lastDeviceStatusRefreshAt = now;
  void refreshDeviceStatus();
}

async function reopenShop() {
  if (!deviceId.value) return;
  requestOpenSubscribe();
  await startShoppingFlow(deviceId.value);
}

/** 只展示本柜价目，不创建会话、不开门（结果页「浏览价目」次要入口走这里；主动作已改再次开门直达）。 */
async function showDeviceCatalog(id: string) {
  const cabinetId = id.trim().toUpperCase();
  if (!cabinetId || sessionActive.value || opening.value || enteringFlow.value) return;
  // F3 门禁：目录加载门闩必须在静默建档（ensureConsumerAuth）await 之前置位。
  // 门闩晚于鉴权 await 会让握手窗口内按钮不置灰、可二次点开；置位后由 try 的失败分支复位。
  productsLoading.value = true;
  const seq = ++catalogLoadSeq;
  try {
    // 设备目录接口（status + products）在网关侧要求登录：先做一次静默建档，
    // 失败则不置 scanned/deviceId，避免首页后续轮询继续打 401。
    if (!(await ensureConsumerAuth())) return;
    if (seq !== catalogLoadSeq) return;
    deviceId.value = cabinetId;
    scanned.value = true;
    // A13：柜状态与商品并行，且柜状态只查一次（旧实现 deviceStatus 后又 refreshDeviceStatus 重查）
    const [status, list] = await Promise.all([
      consumerApi.deviceStatus(cabinetId),
      consumerApi.deviceProducts(cabinetId)
    ]);
    if (seq !== catalogLoadSeq || deviceId.value !== cabinetId) return;
    catalogLoadFailed.value = false;
    deviceName.value = status.deviceName || cabinetId;
    devicePreauthCents.value = parsePreauthCents(status.preauthCents);
    applyDeviceAvailability(status);
    products.value = normalizeProducts(list);
    clampSelectionToStock();
    uni.setStorageSync('last_device_id', cabinetId);
    uni.setStorageSync('last_device_name', deviceName.value);
  } catch (e) {
    if (seq !== catalogLoadSeq) return;
    // 🔴 2026-12-10 P3：失败必须**回退落地页**。原实现只 toast 报错，
    // 但此时 scanned/deviceId 已置位 ⇒ 页面停在购物页空态，且 30s 设备轮询继续打这台柜机。
    // 会话进行中不回退（那属于另一条链路，由轮询 / 错误卡收口）。
    if (!sessionActive.value && !opening.value && !enteringFlow.value) {
      scanned.value = false;
      deviceId.value = '';
      deviceName.value = '';
      deviceStatusText.value = '';
      products.value = [];
      resetCatalogFilter();
      stopDevicePoll();
    }
    showError(formatError(e));
  } finally {
    if (seq === catalogLoadSeq) productsLoading.value = false;
  }
}

async function cancelOpening() {
  if (cancelling.value) return;
  // M25：createSession 在途时取消必然「前端放弃、后端仍建会话并开门」（HTTP 无法中止，
  // 仅靠后端开门超时（默认 60s）清扫兜底），故在途且会话未落号时直接忽略取消；
  // 会话已落号则走下方取消接口正常关闭。
  if (openCreateInFlight.value && !sessionId.value) return;
  // 尚无 session：仅取消本地开门等待
  if (!sessionId.value) {
    openFlowGeneration += 1;
    catalogLoadSeq += 1;
    opening.value = false;
    enteringFlow.value = false;
    scanned.value = false;
    deviceId.value = '';
    deviceName.value = '';
    deviceStatusText.value = '';
    devicePreauthCents.value = null;
    catalogLoadFailed.value = false;
    selected.value = {};
    products.value = [];
    resetCatalogFilter();
    showSuccess('已取消开门');
    return;
  }
  const confirmed = await showConfirm({
    title: '取消开门',
    content: '确定取消本次开门吗？已创建的会话将被关闭。',
    confirmText: '取消开门',
    cancelText: '继续等待'
  });
  if (!confirmed) return;
  // 确认期间柜门可能已开（SHOPPING）：不得再对购物中会话发取消
  if (state.value !== 'CREATED' && state.value !== 'OPENING') {
    showError('柜门已开，请取货后关门结算', 2400);
    return;
  }
  cancelling.value = true;
  try {
    const s = await consumerApi.cancelSession(sessionId.value);
    applySessionView(s);
    stopPoll();
    clearActiveSession();
    clearOpenAttempt();
    clearSessionUi();
    scanned.value = false;
    deviceId.value = '';
    deviceName.value = '';
    deviceStatusText.value = '';
    devicePreauthCents.value = null;
    catalogLoadFailed.value = false;
    products.value = [];
    resetCatalogFilter();
    showSuccess('已取消本次开门');
  } catch (e) {
    showError(formatError(e));
  } finally {
    cancelling.value = false;
  }
}

function goReport() {
  // 2026-12-10 §22 轻微：柜号为空时不再带空的 deviceId= 参数
  const id = deviceId.value || '';
  uni.navigateTo({
    url: id ? `/pages/report/report?deviceId=${encodeURIComponent(id)}` : '/pages/report/report'
  });
}

function clearSessionUi() {
  clearActiveSession();
  state.value = '';
  stateLabel.value = '';
  stateHint.value = '';
  stateTone.value = 'idle';
  recognitionDeferred.value = false;
  selected.value = {};
  liveCartQty.value = 0;
  liveCartAmountCents.value = 0;
  liveCartItems.value = [];
  cartSheetVisible.value = false;
  stopRecognitionTimer();
}

function productBySkuId(skuId: string): DeviceProduct | undefined {
  return products.value.find((p) => p.skuId === skuId);
}

function onProductCellTap(e: unknown) {
  const skuId = datasetOf(e, 'skuId');
  const p = productBySkuId(skuId);
  if (p) addProduct(p);
}

/** 扩展功能：打开商品详情弹层（`consumer.product_detail.enabled`）。入口不存在时不会触发。 */
function onProductDetailTap(e: unknown) {
  const skuId = datasetOf(e, 'skuId');
  const p = productBySkuId(skuId);
  if (p) detailProduct.value = p;
}

function closeProductDetail() {
  detailProduct.value = null;
}

function onAddProductTap(e: unknown) {
  onProductCellTap(e);
}

function onRemoveProductTap(e: unknown) {
  const skuId = datasetOf(e, 'skuId');
  const p = productBySkuId(skuId);
  if (p) removeProduct(p);
}

function noop() {
  /* 阻止步进器点击冒泡到商品卡片 */
}

function selectedQty(p: DeviceProduct) {
  return selected.value[p.skuId] || 0;
}

/** 柜内可售库存；缺字段按 0，禁止演示默认放宽到 9。 */
function stockOf(p: DeviceProduct) {
  const raw = Number(p.quantity);
  if (Number.isFinite(raw) && raw >= 0) return Math.floor(raw);
  return 0;
}

function canAddProduct(p: DeviceProduct) {
  return selectedQty(p) < stockOf(p);
}

/**
 * 商品卡是否可点（2026-12-10 P3）。
 *
 * 🔴 只有 **mock 演示态**才有步进器：live 态点选不改变任何可见状态（步进器被
 * `mockEnabled` 藏掉、底部购物车走 liveCart），原先商品卡仍带 `role="button"` 与
 * 「选择 X」读屏名 ⇒ 用户与读屏都被告知「可点」，点了却毫无反馈。
 * 现按可点性收口：不可点时不给 role/aria-label，加购也直接短路（不留隐形状态）。
 */
const productCellInteractive = computed(
  () => sessionActive.value && state.value === 'SHOPPING' && mockEnabled.value
);

function addProduct(p: DeviceProduct) {
  if (!productCellInteractive.value) return;
  const max = stockOf(p);
  const cur = selected.value[p.skuId] || 0;
  if (max <= 0) {
    showError('该商品暂无可选库存');
    return;
  }
  if (cur >= max) {
    showError('已达可购上限，无法再加');
    return;
  }
  selected.value = { ...selected.value, [p.skuId]: cur + 1 };
}

function removeProduct(p: DeviceProduct) {
  if (!productCellInteractive.value) return;
  const next = Math.max(0, (selected.value[p.skuId] || 0) - 1);
  selected.value = { ...selected.value, [p.skuId]: next };
}

const selectedCount = computed(() => Object.values(selected.value).reduce((sum, q) => sum + q, 0));

const liveCartQty = ref(0);
const liveCartAmountCents = ref(0);
const liveCartItems = ref<LiveCartSheetLine[]>([]);
const cartSheetVisible = ref(false);

const selectedAmountCents = computed(() => {
  const byId = new Map(products.value.map((p) => [p.skuId, p]));
  let total = 0;
  for (const [skuId, qty] of Object.entries(selected.value)) {
    const p = byId.get(skuId);
    if (p) total += effectivePriceCents(p) * qty;
  }
  return total;
});

const selectedLines = computed<LiveCartSheetLine[]>(() => {
  const byId = new Map(products.value.map((p) => [p.skuId, p]));
  const lines: LiveCartSheetLine[] = [];
  for (const [skuId, qty] of Object.entries(selected.value)) {
    if (!qty) continue;
    const p = byId.get(skuId);
    if (!p) continue;
    lines.push({
      skuId,
      skuName: p.skuName,
      quantity: qty,
      unit: productUnit(p),
      unitPriceCents: effectivePriceCents(p),
      lineAmountCents: effectivePriceCents(p) * qty,
      imageUrl: productThumb(p),
      glyph: productGlyph(p)
    });
  }
  return lines;
});

const shoppingCartQty = computed(() =>
  mockEnabled.value ? selectedCount.value : liveCartQty.value
);
const shoppingCartAmountCents = computed(() =>
  mockEnabled.value ? selectedAmountCents.value : liveCartAmountCents.value
);
const shoppingCartAmount = computed(() => fmtMoney(shoppingCartAmountCents.value));
const shoppingCartLines = computed(() =>
  mockEnabled.value ? selectedLines.value : liveCartItems.value
);
const cartBadgeText = computed(() => {
  const qty = shoppingCartQty.value;
  if (qty > 99) return '99+';
  return String(qty);
});
/** 购物车单位：全是同单位商品用该单位（罐），混单位退回「件商品」 */
const shoppingCartUnit = computed(() => {
  const units = new Set(shoppingCartLines.value.map((line) => (line.unit || '').trim() || '件'));
  return units.size === 1 ? ([...units][0] ?? '件') : '件商品';
});
const shoppingCartLabel = computed(() =>
  shoppingCartQty.value > 0 ? `已选 ${shoppingCartQty.value} ${shoppingCartUnit.value}` : '查看清单'
);

function openCartSheet() {
  if (state.value !== 'SHOPPING') return;
  cartSheetVisible.value = true;
}

function onCartSheetSettle() {
  cartSheetVisible.value = false;
  closeDoorDemo();
}

async function refreshLiveCart(expectedSessionId?: string) {
  const sid = expectedSessionId || sessionId.value;
  if (!sid || state.value !== 'SHOPPING' || mockEnabled.value) {
    return;
  }
  try {
    const cart = await consumerApi.getLiveCart(sid);
    // C-01 同族：迟到响应不得写进新会话的购物车视图
    if (sid !== sessionId.value || state.value !== 'SHOPPING') return;
    const totalQty = Number(cart?.totalQty);
    const totalAmount = Number(cart?.totalAmountCents);
    // 总量/金额缺失或非法 = 未知，保留上次已知值，不得假 0
    if (!Number.isSafeInteger(totalQty) || totalQty < 0) return;
    if (!Number.isSafeInteger(totalAmount) || totalAmount < 0) return;
    const lines: LiveCartSheetLine[] = [];
    for (const it of cart?.items || []) {
      const qty = Number(it.quantity);
      const unitPrice = Number(it.unitPriceCents);
      const lineAmount = Number(it.lineAmountCents);
      if (!Number.isSafeInteger(qty) || qty <= 0) continue;
      if (!Number.isSafeInteger(unitPrice) || unitPrice < 0) continue;
      if (!Number.isSafeInteger(lineAmount) || lineAmount < 0) continue;
      const skuId = String(it.skuId);
      const p = products.value.find((row) => row.skuId === skuId);
      lines.push({
        skuId,
        skuName: it.skuName,
        quantity: qty,
        unit: p ? productUnit(p) : '件',
        unitPriceCents: unitPrice,
        lineAmountCents: lineAmount,
        imageUrl: p ? productThumb(p) : '',
        glyph: p ? productGlyph(p) : String(it.skuName || '品').slice(0, 1)
      });
    }
    liveCartQty.value = totalQty;
    liveCartAmountCents.value = totalAmount;
    liveCartItems.value = lines;
  } catch {
    // 识别推送未就绪时忽略
  }
}

/** 清空本次点选清单（演示模式才有「点选」概念；真实识别模式不可清）。 */
function clearSelectedCart() {
  if (!selectedCount.value) return;
  uni.showModal({
    title: '清空购物车',
    content: '将移除本次已点选的全部商品',
    confirmText: '清空',
    cancelText: '取消',
    success: (r) => {
      if (r.confirm) {
        selected.value = {};
        uni.showToast({ title: '已清空', icon: 'none' });
      }
    }
  });
}

/** 演示关门：先把点选同步到会话购物车，再触发关门结算（后端 mockEnabled 才放行）。 */
async function closeDoorDemo() {
  if (!sessionId.value || closingDoor.value) return;
  closingDoor.value = true;
  const sid = sessionId.value;
  try {
    const byId = new Map(products.value.map((p) => [p.skuId, p]));
    let clamped = false;
    const items = Object.entries(selected.value)
      .map(([skuId, qty]) => {
        const p = byId.get(skuId);
        const max = p ? stockOf(p) : 0;
        const want = Math.max(0, qty || 0);
        const next = Math.min(want, max);
        if (next !== want) clamped = true;
        return { skuId, qty: next };
      })
      .filter((it) => it.qty > 0);
    if (clamped) {
      const nextSel: Record<string, number> = {};
      for (const it of items) nextSel[it.skuId] = it.qty;
      selected.value = nextSel;
      showSuccess('已按库存调整数量');
    }
    // 始终同步点选（含空列表），避免上次点选残留导致误扣/进审单
    await consumerApi.updateSessionCart(sid, { items });
    const s = await consumerApi.demoCloseSession(sid);
    applySessionView(s);
    if (s.state === 'COMPLETED' || s.state === 'DISPUTED') {
      stopPoll();
      await finishSession(s.state, sid);
      return;
    }
    if (['FAILED', 'CANCELLED'].includes(s.state)) {
      stopPoll();
      clearActiveSession();
      clearOpenAttempt();
      clearSessionUi();
      showError(sessionStateHint(s.state) || '购物未完成', 2800);
      return;
    }
    startPoll();
    showSuccess('已关门，结算中…');
  } catch (e) {
    showLongError(e, '关门失败，请重试');
  } finally {
    closingDoor.value = false;
  }
}

function startRecognitionTimer(since?: string) {
  stopRecognitionTimer();
  const started = since ? new Date(since).getTime() : Date.now();
  const tick = () => {
    recognitionElapsedSec.value = Math.max(0, Math.floor((Date.now() - started) / 1000));
  };
  tick();
  recognitionTimer = setInterval(tick, 1000);
}

function stopRecognitionTimer() {
  if (recognitionTimer) clearInterval(recognitionTimer);
  recognitionTimer = null;
  recognitionElapsedSec.value = 0;
}

function deferRecognitionWait() {
  recognitionDeferred.value = true;
  showSuccess('可稍后在订单页查看');
}

async function finishSession(sessionState: string, sid: string) {
  if (finishingSession.value) return;
  finishingSession.value = true;
  try {
    clearActiveSession();
    clearOpenAttempt();
    if (sessionState === 'COMPLETED') {
      if (deviceId.value) {
        uni.setStorageSync('last_device_id', deviceId.value);
        uni.setStorageSync('last_device_name', deviceName.value || deviceId.value);
      }
      clearSessionUi();
      // null = 金额未知（查询失败），不能当 0 元说「本次未消费」（P1-6）
      let totalCents: number | null = null;
      let pendingOrderStatus: string | null = null;
      try {
        const order = await consumerApi.getSessionOrder(sid);
        // MA-321：订单未落单/金额缺失 ⇒ null（未知），不能 `?? 0` 误报「本次未消费」
        const bill = resolveSessionBill(order);
        totalCents = bill.totalCents;
        pendingOrderStatus = bill.status;
      } catch {
        /* 零元单或查询失败：保持 null，提示走「账单已生成，正在打开」 */
      }
      // 账单通知订阅已移到结果页「订阅账单通知」按钮（tap 上下文才稳定弹窗，
      // 异步链上部分基础库版本静默失败——2026-10-24 第五轮审计留置②收口）
      // R4-C2：带上订单状态 —— 待补缴单不报「已扣款」
      showBillToast(totalCents, pendingOrderStatus);
      // A7 快赢（2026-12-24）：去掉人为 1.2s 延迟，账单提示后立即进结果页；
      // 仍只在停留首页时跳转，用户已离开（去订单 / 我的）则不抢当前页。
      const pages = getCurrentPages();
      const cur = pages[pages.length - 1] as { route?: string } | undefined;
      if (cur?.route && !cur.route.includes('pages/index/index')) return;
      const resultUrl = `/pages/result/result?sessionId=${encodeURIComponent(sid)}`;
      uni.redirectTo({
        url: resultUrl,
        fail: () =>
          uni.navigateTo({
            url: resultUrl,
            fail: () => showError('账单已生成，请在「订单」查看', 2800)
          })
      });
      return;
    }
    clearSessionUi();
    if (sessionState === 'DISPUTED') {
      try {
        const order = await consumerApi.getSessionOrder(sid);
        if (order?.orderId) {
          uni.redirectTo({
            url: `/pages/result/result?sessionId=${encodeURIComponent(sid)}&orderId=${encodeURIComponent(order.orderId)}`
          });
          return;
        }
      } catch {
        /* 争议单可能尚未生成订单 */
      }
      setReviewSession(sid);
      void refreshReviewState();
      // 争议通知订阅已收敛到结果页按钮/消息页横幅（tap 上下文才稳定弹窗），
      // 异步链调用部分基础库版本静默失败（2026-10-24 与留置②同类收口）
      showError('识别完成，账单待人工确认');
      // C-P2-10：在 finishingSession 仍为 true 时完成导航，避免 onShow 与 600ms 定时器竞态
      await delay(400);
      await new Promise<void>((resolve) => {
        uni.navigateTo({
          url: `/pages/dispute/detail?sessionId=${encodeURIComponent(sid)}`,
          complete: () => resolve(),
          fail: () => resolve()
        });
      });
    }
  } finally {
    finishingSession.value = false;
  }
}

function applySessionView(s: SessionDto) {
  state.value = s.state;
  stateLabel.value = sessionStateLabel(s.state);
  stateHint.value = sessionStateHint(s.state);
  stateTone.value = sessionStateTone(s.state);
  if (s.deviceName) {
    deviceName.value = s.deviceName;
  }
  if (s.deviceId && !deviceId.value) {
    deviceId.value = s.deviceId;
  }
  if (s.state === 'OPENING' || s.state === 'CREATED') startOpeningCountdown(s.createdAt);
  else stopOpeningCountdown();
  if (['RECOGNIZING', 'WAITING_UPLOAD', 'SETTLING'].includes(s.state)) {
    startRecognitionTimer(s.closeTime || s.createdAt);
  } else {
    stopRecognitionTimer();
    recognitionDeferred.value = false;
  }
  // 离开等待开门态（含 FAILED/CANCELLED 终态）就必须清 opening，否则按钮停在「开门中…」
  if (s.state !== 'OPENING' && s.state !== 'CREATED') {
    opening.value = false;
  }
  // 状态一变就立刻改顶栏文案；勿走 30s 节流，否则会卡在「正在开门」
  if (s.state === 'SHOPPING') {
    deviceStatusText.value = UI_COPY.doorOpenShopping;
    deviceOffline.value = false;
  } else if (s.deviceId && deviceId.value) {
    refreshDeviceStatusThrottled(s.deviceId);
  }
}

function startOpeningCountdown(createdAt?: string) {
  stopOpeningCountdown();
  const started = createdAt ? new Date(createdAt).getTime() : Date.now();
  const tick = () => {
    openingSeconds.value = Math.max(
      0,
      OPENING_EXPIRE_SECONDS - Math.floor((Date.now() - started) / 1000)
    );
  };
  tick();
  countdownTimer = setInterval(tick, 1000);
}

function stopOpeningCountdown() {
  if (countdownTimer) clearInterval(countdownTimer);
  countdownTimer = null;
  openingSeconds.value = OPENING_EXPIRE_SECONDS;
}

/**
 * C-1：恢复前台时重启会话轮询。
 * onHide 会 stopPoll()，而 restoreActiveSession() 在 sessionId 非空时提前 return，
 * 导致「SHOPPING 中跳帮助页/切 Tab 再返回」后轮询永久停摆、关门不再被识别。
 * startPoll() 自身先 stopPoll()，重复调用只是重启定时器，幂等安全。
 */
function resumeSessionPollingIfActive(): boolean {
  if (!shouldResumeSessionPolling(sessionId.value, state.value)) return false;
  startPoll();
  return true;
}

async function restoreActiveSession() {
  const saved = uni.getStorageSync(ACTIVE_SESSION_KEY);
  if (sessionId.value) {
    // C-1：本地已有进行中会话，只需恢复被 onHide 关掉的轮询，不必重新查询
    resumeSessionPollingIfActive();
    return;
  }
  try {
    const s = saved ? await consumerApi.getSession(saved) : await consumerApi.activeSession();
    if (!s) {
      // 后端 activeSession 只查非终态（null = 会话已结束/不存在）。
      // 旧键不清的后果：下次扫码复用旧幂等键 → 后端回放终态会话 → 柜门不开还被带进上一笔账单（P0-4）。
      clearActiveSession();
      clearOpenAttempt();
      return;
    }
    if (isTerminalSessionState(s.state)) {
      clearActiveSession();
      clearOpenAttempt();
      if (s.state === 'DISPUTED') {
        setReviewSession(s.sessionId);
        // 争议通知订阅已收敛到结果页按钮/消息页横幅（tap 上下文），异步链调用删（同②）
      }
      return;
    }
    setActiveSession(s.sessionId);
    if (s.deviceId) {
      deviceId.value = s.deviceId;
      scanned.value = true;
      await loadDeviceAndProducts();
    }
    applySessionView(s);
    startPoll();
  } catch (e) {
    // 404/已失效：本地会话已不存在，清掉避免每次进首页都白查；
    // 弱网或服务短暂不可用时保留，下次 onShow 继续恢复。
    const status = (e as { status?: number } | null)?.status;
    if (status === 404) {
      clearActiveSession();
      clearOpenAttempt();
    }
  }
}

// C13 切四：轮询调度壳搬入 useSessionPoll（单窗口/C2 上限/防并发/失败连击）；
// onTick = 会话状态机 + 购物车联动 + finish/abort 处理（资金语义不搬，抛错=本次失败由壳记账）。
const { pollError, pollCapped, pollRefreshing, startPoll, stopPoll, refreshSessionNow } =
  useSessionPoll({
    getSessionId: () => sessionId.value || null,
    onTick: async () => {
      // C-01：请求时快照会话 id；迟到响应与当前会话代际不一致时整拍作废，
      // 禁止旧会话状态覆盖新会话，也禁止用旧终态清理新会话的本地指针。
      const sid = sessionId.value;
      if (!sid) return;
      const s = await consumerApi.getSession(sid);
      if (sid !== sessionId.value) return;
      applySessionView(s);
      const outcome = classifyPollSessionState(s.state);
      if (outcome.kind === 'shopping') {
        await refreshLiveCart(sid);
      } else {
        liveCartQty.value = 0;
        liveCartAmountCents.value = 0;
        liveCartItems.value = [];
        cartSheetVisible.value = false;
      }
      if (outcome.kind === 'finish') {
        stopPoll();
        await finishSession(outcome.state, sid);
      } else if (outcome.kind === 'abort') {
        stopPoll();
        // 2026-11-12：后端超时判杀现在写 failReason（「设备响应超时，本次开门已取消」），
        // 优先展示比笼统的「会话已取消」更能定位问题；无 failReason 时退回状态提示
        const hint =
          s.failReason ||
          sessionStateHint(outcome.state) ||
          abortSessionFallbackHint(outcome.state);
        clearActiveSession();
        clearOpenAttempt();
        clearSessionUi();
        showError(hint, 2800);
      }
    },
    pollMs: SESSION_POLL_MS,
    failWarnAt: POLL_FAIL_WARN_AT,
    onCapped: () => showError('状态更新较慢，请稍后在「订单」查看', 2800),
    onRefreshOk: () => showSuccess('状态已更新')
  });

function startDevicePoll() {
  stopDevicePoll();
  devicePollTimer = setInterval(() => {
    if (!opening.value && scanned.value && deviceId.value && isConsumerLoggedIn())
      refreshDeviceStatusThrottled(deviceId.value);
  }, 30000);
}

function stopDevicePoll() {
  if (devicePollTimer) {
    clearInterval(devicePollTimer);
    devicePollTimer = null;
  }
}
</script>

<style scoped>
.page-root {
  height: 100%;
  max-height: 100%;
  min-height: 0;
  display: flex;
  flex-direction: column;
  box-sizing: border-box;
  overflow: hidden;
  /* 2026-12-08 用户反馈「背景太白」+ 竞品对标（CB-018）：品牌浅色衬底，
     商品卡白底自背景浮出；is-landing 态由下方规则覆盖为深色。 */
  background: var(--brand-soft);
  position: relative;
}
.page-root.is-landing {
  background: var(--brand-deep);
}
.landing-host {
  flex: 1;
  min-height: 0;
  height: 100%;
  width: 100%;
  display: flex;
  flex-direction: column;
  overflow: hidden;
}
/* mp 自定义组件默认包一层不撑高，背景图只铺上半、下面剩青绿空底 */
.landing-host home-landing {
  flex: 1;
  min-height: 0;
  height: 100%;
  width: 100%;
  display: flex;
  flex-direction: column;
}

.shop {
  flex: 1;
  min-height: 0;
  display: flex;
  flex-direction: column;
}
.shop-nav {
  flex-shrink: 0;
  /* 2026-10-22：直接用品牌青绿——--nav-bar-bg 是其他页 AppNavBar 的提亮白底，
     借用过来会把这里的白字顶栏衬成白底白字（真机截图实锤「顶部没内容」） */
  background: var(--brand);
}
.shop-nav-row {
  position: relative;
  display: flex;
  align-items: center;
  box-sizing: border-box;
  width: 100%;
}
.shop-nav-center {
  position: absolute;
  left: 0;
  top: 0;
  width: 100%;
  height: 100%;
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  pointer-events: none;
}
.shop-nav-status {
  font-size: 20rpx;
  color: var(--white);
  opacity: 0.78;
  line-height: 1.15;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  max-width: 100%;
  text-align: center;
}
.shop-nav-title {
  max-width: 100%;
  font-size: 30rpx;
  font-weight: 600;
  color: var(--white);
  line-height: 1.2;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  text-align: center;
}
.shopping-banner {
  margin: 12rpx var(--page-gutter) 0;
  padding: 22rpx var(--page-gutter);
  border-radius: var(--radius-card);
  background: linear-gradient(135deg, var(--brand-soft), var(--brand-soft));
  border: 1rpx solid var(--brand-mist);
}
.shopping-banner.wait {
  background: #f9f1eb;
  border-color: #eacfba;
}
.shopping-banner-title {
  display: block;
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--brand-deep);
  text-align: center;
}
.shopping-banner.wait .shopping-banner-title {
  color: var(--warning);
}
.shopping-banner-sub {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-caption);
  color: var(--brand);
  line-height: 1.4;
  text-align: center;
}
.shopping-banner.wait .shopping-banner-sub {
  color: var(--warning);
}
.catalog-notice {
  margin: 14rpx 20rpx 0;
  padding: 18rpx 20rpx;
  background: #f9f1eb;
  border: 1rpx solid #eacfba;
  border-radius: var(--radius-control);
  font-size: var(--font-size-caption);
  color: var(--warning);
  line-height: 1.4;
}

.catalog-tools {
  padding: 0 var(--page-gutter) 4rpx;
}
.search-box {
  position: relative;
  display: flex;
  align-items: center;
  height: 64rpx;
  padding: 0 28rpx;
  border-radius: var(--radius-card);
  background: var(--card-bg);
  border: 1rpx solid var(--color-border);
  box-shadow: 0 4rpx 16rpx rgba(13, 148, 136, 0.06);
}
.search-input {
  flex: 1;
  min-width: 0;
  /* 2026-12-08 支付宝端审查器实锤：原生 input 自带白底（rgb(255,255,255)）且默认
     高度 45.76px 超出 search-box 容器（64rpx≈32px），白底向下溢出一截横贯成「白带」。
     显式透明背景 + 归零原生 padding + 与容器同高的显式高度，三端行为拉齐。 */
  height: 64rpx;
  line-height: 64rpx;
  background: transparent;
  border: none;
  padding: 0;
  font-size: var(--font-size-body);
  color: var(--text-primary);
}
.search-placeholder {
  color: var(--text-subtle);
}
.search-clear {
  /* 2026-12-14 热区可证：视觉不变，基础尺寸 + ::after 外扩合计 ≥88rpx */
  min-width: 52rpx;
  min-height: 52rpx;
  padding: 6rpx 4rpx 6rpx var(--gap-sm);
  color: var(--text-subtle);
  font-size: var(--font-size-h3);
  line-height: 1;
  /* 热区扩展：视觉不变，触控 ≥88rpx */
  position: relative;
}
.search-clear::after {
  content: '';
  position: absolute;
  inset: -18rpx -20rpx -18rpx -16rpx;
}
.category-row {
  display: flex;
  flex-wrap: nowrap;
  white-space: nowrap;
  margin-top: 12rpx;
  width: 100%;
  height: 60rpx;
  box-sizing: border-box;
}
.category-chip {
  /* 热区/视觉分离：视觉尺寸不变，可点范围纵向 ≥88rpx；min-width 让横向可证 */
  min-width: 88rpx;
  display: inline-flex;
  align-items: center;
  height: 52rpx;
  padding: 0 22rpx;
  margin-right: 12rpx;
  border-radius: var(--radius-card);
  background: var(--color-border-subtle);
  color: var(--text-muted);
  font-size: var(--font-size-caption);
  font-weight: 600;
  flex-shrink: 0;
  /* 热区扩展：只上下外扩（横向外扩会压到相邻 chip），触控 ≥88rpx */
  position: relative;
}

/* 2026-12-10 §22 轻微：原先这里连着声明了两份等价的 ::after（后者覆盖前者），已去重 */
.category-chip::after {
  content: '';
  position: absolute;
  inset: -18rpx 0;
}
.category-chip.active {
  background: var(--brand);
  color: var(--white);
}

.product-scroll {
  flex: 1;
  height: 0;
  min-height: 0;
  margin-top: var(--gap-xs);
}
.list-bottom {
  height: 16rpx;
}

.loading-card {
  text-align: center;
  padding: 48rpx;
  margin: 0 var(--gap-sm);
}
.catalog-empty-actions {
  display: flex;
  justify-content: center;
}
.catalog-empty .empty-link {
  /* 2026-12-14 热区可证：空态「查看全部商品」是唯一出口，补两轴 */
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
  font-size: var(--font-size-body);
  color: var(--brand);
  font-weight: 650;
}

/*
 * 常驻的「故障报修 / 换一台」辅助操作条（2026-10-08）。
 * 层级刻意压到最低：无描边、弱色、caption 字号。
 * 旧常驻形态是描边胶囊 + 32rpx 内边距 + font-weight 650，视觉重量与 HomeCartBar 同级，
 * 两组控件在页面底部互相争抢注意力 —— 这才是用户说「不好看」的成因，不是「重复」。
 */
.support-tools {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 4rpx;
  padding: 10rpx var(--page-gutter) 12rpx;
}
.support-link {
  font-size: var(--font-size-caption);
  /* 弱化「遇到问题」入口：用 subtle 弱色，不与购物/开门主流程抢注意力（热区保留） */
  color: var(--text-subtle);
  opacity: 0.85;
  line-height: 1.4;
  /* 纯文字可点区域太窄，真机难点中：补内边距而不改视觉 */
  padding: var(--gap-xs) var(--page-gutter);
  /* 2026-12-14 热区可证：两轴补到 88rpx（底部客服/帮助链接行） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.support-link:active {
  opacity: 0.6;
}
.support-sep {
  font-size: var(--font-size-caption);
  color: var(--text-subtle);
}

.product-grid {
  display: flex;
  flex-direction: row;
  flex-wrap: wrap;
  width: 100%;
  box-sizing: border-box;
  padding: 0 12rpx 12rpx;
}
.product-cell {
  flex: 0 0 33.333%;
  max-width: 33.333%;
  width: 33.333%;
  box-sizing: border-box;
  padding: 6rpx;
  background: transparent;
  border: none;
  border-radius: 0;
  display: flex;
  flex-direction: column;
  align-items: stretch;
}
.product-cell-inner {
  flex: 1;
  min-width: 0;
  background: var(--card-bg);
  border-radius: var(--radius-control);
  padding: 12rpx 12rpx 14rpx;
  box-sizing: border-box;
  border: 2rpx solid var(--color-border-subtle);
  display: flex;
  flex-direction: column;
  align-items: stretch;
}
.product-cell.selected .product-cell-inner {
  border-color: var(--brand);
  background: var(--brand-soft);
}
.product-thumb {
  width: 100%;
  height: 148rpx;
  flex-shrink: 0;
  border-radius: var(--radius-control);
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  position: relative;
}
.product-body {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: var(--gap-xs);
}
.product-thumb.cat-drink {
  background: linear-gradient(135deg, var(--info-soft), var(--info-soft));
}
.product-thumb.cat-snack {
  background: linear-gradient(135deg, var(--warning-soft), var(--warning-soft));
}
.product-thumb.cat-dairy {
  background: linear-gradient(135deg, #f9f0ff, #d3adf7);
}
.product-thumb.cat-food {
  background: linear-gradient(135deg, #fff2e8, #ffbb96);
}
.product-thumb.cat-default {
  background: var(--color-border-subtle);
}
.product-img {
  width: 100%;
  height: 100%;
}
.product-mark {
  width: 64rpx;
  height: 64rpx;
  border-radius: var(--radius-panel);
  background: rgba(255, 255, 255, 0.72);
  color: var(--brand);
  font-size: var(--font-size-md);
  font-weight: 800;
  line-height: 64rpx;
  text-align: center;
}
.product-badge {
  position: absolute;
  top: 6rpx;
  right: 6rpx;
  min-width: 32rpx;
  height: 32rpx;
  padding: 0 var(--gap-xs);
  border-radius: var(--radius-panel);
  background: var(--brand-wx);
  color: var(--white);
  font-size: var(--font-size-xs);
  font-weight: 700;
  line-height: 32rpx;
  text-align: center;
  box-shadow: 0 4rpx 12rpx rgba(7, 193, 96, 0.35);
}
.product-name {
  font-size: var(--font-size-sm);
  color: var(--text-primary);
  line-height: 1.3;
  font-weight: 600;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  min-height: 58rpx;
  margin-top: var(--gap-xs);
  text-align: center;
}
.product-spec {
  font-size: var(--font-size-xs);
  color: var(--text-secondary);
  line-height: 1.2;
  margin-top: 2rpx;
  text-align: center;
  overflow: hidden;
  white-space: nowrap;
  text-overflow: ellipsis;
}

/*
 * 微信支付分品牌标签（CB-067 规范 P14）：
 * 规范要求标签「颜色、大小、风格与支付分 logo 协调且不影响 logo 自身的识别性」。
 * ⇒ 标签用**白底 + 浅灰描边胶囊**（与官方样例一致），文字色 #07C160；
 * 不加投影/渐变（规范 P6：不可加投影、不可做模糊/羽化/渐变处理）。
 */
.product-score-tag {
  margin-top: 4rpx;
  align-self: center;
}
.product-price {
  font-size: var(--font-size-body);
  color: var(--brand);
  font-weight: 700;
}
/*
 * 2026-10-22 用户拍板：金额放加号旁 —— 卡片底部一行。
 * 浏览态（无步进器）：价格居中（真机反馈「¥3.50/罐 没居中」）；
 * 购物态（has-stepper）：价格靠左、步进器靠右（电商标准卡面）。
 * min-height 与步进器等高，保证各卡片价格基线对齐。
 */
.product-footer {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 12rpx;
  margin-top: 10rpx;
  min-height: 48rpx;
}
.product-footer.has-stepper {
  justify-content: space-between;
}
.product-detail-btn {
  /* 2026-12-14 热区可证：视觉不变，基础尺寸 + ::after(40/56) 合计 ≥88rpx */
  min-width: 32rpx;
  min-height: 48rpx;
  box-sizing: border-box;
  margin: 6rpx auto 0;
  padding: 2rpx 14rpx;
  /* 2026-12-17：圆角改走令牌（原写死 999rpx） */
  border-radius: var(--radius-pill);
  background: var(--color-border-subtle);
  color: var(--text-muted);
  /* 2026-12-17：字号 20rpx(≈10px) 远低于可读下限 → var(--font-size-sm) */
  font-size: var(--font-size-sm);
  line-height: 1.6;
  /* 热区扩展：视觉不变，触控 ≥88rpx */
  position: relative;
}
.product-detail-btn::after {
  content: '';
  position: absolute;
  inset: -20rpx -28rpx;
}
.detail-hero {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 320rpx;
  /* 2026-12-14 热区可证（高度已有，补宽度） */
  min-width: 88rpx;
  margin: var(--gap-sm) 0;
  border-radius: var(--radius-card);
  background: var(--page-bg);
  overflow: hidden;
}
.detail-img {
  width: 100%;
  height: 100%;
}
/*
 * landing-mask/landing-sheet/landing-sheet-title 只在 HomeLanding.vue（scoped）内定义，
 * 本页详情弹层拿不到 ⇒ 遮罩不固定、弹层无底色（真机白底 inline）。
 * 按 HomeLanding 授权弹层设计语言补齐：深色底 + 白字 + 居中遮罩。
 */
.landing-mask {
  position: fixed;
  inset: 0;
  z-index: 90;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 48rpx;
  box-sizing: border-box;
  /* 2026-12-14 热区可证：满屏遮罩补显式两轴（height:% 判据不认，用 min-height） */
  width: 100%;
  min-height: 88rpx;
  background: var(--on-deep-mask-bg);
}
.landing-sheet {
  width: 100%;
  max-width: 560rpx;
  /* 2026-12-14 热区可证（宽度已有，补最小高度） */
  min-height: 88rpx;
  padding: 28rpx var(--gap-md) var(--gap-md);
  border-radius: var(--radius-card);
  background: var(--brand-deep);
  border: 1rpx solid var(--on-deep-border-soft);
  box-sizing: border-box;
}
.landing-sheet-title {
  display: block;
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--white);
  text-align: center;
}
/*
 * 商品详情弹层操作行（2026-10-14 加「转发给好友」时补样式）：
 * landing-sheet-* 此前只在 HomeLanding.vue（scoped）内定义，index 页详情弹层
 * 的「关闭」按钮实际处于无样式状态；本条按 HomeLanding 授权弹层的设计语言补齐
 * 横排布局 + 按钮化（scoped 只作用于本页，不影响 HomeLanding）。
 */
.landing-sheet-actions {
  display: flex;
  align-items: stretch;
  gap: var(--gap-sm);
  margin-top: var(--gap-md);
}
/* 关闭（app-button）恢复原 .landing-sheet-btn 的 flex:1 1 0，与同排 .detail-share-btn（原生 button，
   仍 flex:1 1 0）等分；支付宝端分享隐藏时关闭也满宽。tag 选择器不新增 class。 */
.landing-sheet-actions app-button {
  flex: 1 1 0;
}
/* 2026-12-17：.landing-sheet-btn 已随「关闭」收敛到 app-button ghost 删除（模板无引用）。 */
/* 转发给好友（open-type=share 原生 button）：去默认边框/底色，品牌色实底 */
.detail-share-btn {
  flex: 1 1 0;
  min-width: 0;
  margin: 0;
  padding: 18rpx var(--gap-sm);
  border: none;
  border-radius: var(--radius-pill);
  background: var(--brand);
  color: var(--white);
  font-size: var(--font-size-body);
  line-height: 1.2;
  text-align: center;
}
.detail-share-btn::after {
  border: none;
}
.detail-mark {
  font-size: 96rpx;
  color: var(--text-muted);
}
.detail-row {
  display: flex;
  justify-content: space-between;
  padding: var(--gap-xs) 0;
}
.detail-k {
  color: var(--on-deep-text-78);
}
.detail-v {
  color: var(--white);
}
.detail-desc {
  display: block;
  margin-top: 12rpx;
  color: var(--on-deep-text-78);
  line-height: 1.6;
}
.product-stepper {
  display: flex;
  align-items: center;
  gap: 14rpx;
  margin-left: auto;
  /*
   * 热区/视觉分离（2026-12-15 回归修正）：本容器是**点击吸收器**（@click.stop="noop"，
   * 防止冒泡到商品卡触发加购），本体必须保持 44rpx——卡片行高由 .product-footer 的 48rpx 决定，
   * 上一版直接补 min-height:88rpx 把每个商品卡撑高 40rpx。
   * 触控盒用 min-height:88rpx + 上下各 -22rpx 外边距撑到 88rpx，占位仍是 44rpx。
   * 🔴 不用 ::after：容器的 ::after 在 DOM 末尾、绘制在内部 +/- 按钮之上，会盖住按钮热区。
   */
  min-width: 88rpx;
  min-height: 88rpx;
  margin-top: -22rpx;
  margin-bottom: -22rpx;
}
.product-stepper.is-empty {
  justify-content: flex-end;
}
.stepper-btn {
  width: 44rpx;
  height: 44rpx;
  border-radius: 50%;
  font-size: 28rpx;
  font-weight: 500;
  line-height: 42rpx;
  text-align: center;
  box-sizing: border-box;
  /* 热区扩展（微信官方 ≥88rpx）：视觉保持 44rpx，透明 ::after 外扩 */
  position: relative;
}
.stepper-btn::after {
  content: '';
  position: absolute;
  inset: -22rpx;
}
.stepper-btn.minus {
  background: var(--page-bg);
  color: var(--text-primary);
  border: 1.5rpx solid var(--text-subtle);
}
.stepper-btn.plus {
  background: var(--brand);
  color: var(--white);
  border: 1rpx solid var(--brand);
}
.stepper-btn.plus.disabled {
  opacity: 0.35;
  pointer-events: none;
}
.stepper-qty {
  flex: 1;
  min-width: 0;
  text-align: center;
  font-size: 26rpx;
  font-weight: 600;
  color: var(--text-primary);
  line-height: 44rpx;
}

/* CB-082 活动价标（商品卡） */
.product-activity {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 4rpx;
  margin-top: 4rpx;
  line-height: 1.4;
}
.product-activity-tag {
  padding: 2rpx 10rpx;
  border-radius: var(--radius-pill);
  background: #fef3c7;
  color: #b45309;
  font-size: var(--font-size-xs);
  font-weight: 700;
  line-height: 1.4;
}
.product-origin-price {
  font-size: var(--font-size-xs);
  color: var(--text-subtle);
  text-decoration: line-through;
  white-space: nowrap;
}

/* CB-082 开门前活动弹窗 */
.promo-popup-mask {
  position: fixed;
  inset: 0;
  z-index: 900;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(17, 24, 39, 0.55);
  padding: 60rpx 48rpx;
  box-sizing: border-box;
  /* 2026-12-14 热区可证：满屏遮罩补显式两轴（height:% 判据不认，用 min-height） */
  width: 100%;
  min-height: 88rpx;
}
.promo-popup-card {
  position: relative;
  width: 100%;
  max-width: 640rpx;
  /* 2026-12-14 热区可证（宽度已有，补最小高度） */
  min-height: 88rpx;
  border-radius: var(--radius-card);
  overflow: hidden;
  background: var(--card-bg);
}
.promo-popup-img {
  display: block;
  width: 100%;
  /* 2026-12-14 热区可证（图片高度由宽高比撑开，补下限让判据可算） */
  min-height: 88rpx;
}
.promo-popup-close {
  position: absolute;
  top: 12rpx;
  right: 16rpx;
  width: 48rpx;
  height: 48rpx;
  line-height: 44rpx;
  text-align: center;
  border-radius: 50%;
  background: rgba(17, 24, 39, 0.45);
  color: #ffffff;
  font-size: 32rpx;
}
/* 热区/视觉分离：本体 48rpx，可点范围扩到 92rpx（门禁口径 88rpx） */
.promo-popup-close::after {
  content: '';
  position: absolute;
  inset: -22rpx;
}
</style>

<style>
/* 安卓真机已知基础库 bug：tab 页 hideTabBar 后底部残留区域显示 tabBar 默认白底；
   json 的 backgroundColor/backgroundColorBottom 管不到 page 元素（2026-09-30 真机复验仍白）。
   page 级背景与落地页同色兜底；购物态由 .page-root 白底、底栏区域由原生 tabBar 覆盖，不受影响。 */
page {
  background: #115e59;
}
.landing-host,
.landing-host home-landing {
  flex: 1;
  min-height: 0;
  height: 100%;
  width: 100%;
  display: flex;
  flex-direction: column;
}
/* #ifdef MP-ALIPAY */
/* 支付宝端 page 高度不参与百分比链，page-root 的 height:100% 撑不满视口：
   落地页撑不满、购物态更糟——下方漏出 page 兜底青底（#115e59）一大块
   （2026-12-08 支付宝模拟器真测实锤）。整个 page-root 显式 100vh，落地/购物两态都盖满。 */
.page-root {
  height: 100vh;
}
/* #endif */
</style>
