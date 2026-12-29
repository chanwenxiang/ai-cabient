<template>
  <view class="mine-page">
    <app-nav-bar title="我的" hide-back home-url="/pages/index/index" />
    <offline-pill />
    <view
      class="profile-cell"
      hover-class="wx-cell-hover"
      role="button"
      :aria-label="authed ? '设置昵称' : '去登录'"
      @click="onProfileTap"
    >
      <view class="avatar">
        <text class="avatar-text">{{ avatarText }}</text>
      </view>
      <view class="profile-mid">
        <text class="hello">{{ authed ? displayName : '未登录' }}</text>
        <text class="hello-sub">{{ profileSub }}</text>
        <view v-if="authed && !accountLoading && account" class="tags">
          <!-- 2026-11-20：实名采集已归位商户端；消费者购物无需实名，「待实名」标签一并撤除。 -->
          <text class="tag" :class="payReady ? 'ok' : 'warn'">{{
            payReady ? '可开门' : '待开通支付'
          }}</text>
        </view>
      </view>
      <!-- 2026-12-05 UI 审查：资料卡点按是设昵称/登录，不承担余额入口；右上余额与下方
           「可用余额」行（带冻结额 + 充值入口）重复，撤除纯展示的那一份。 -->
      <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
    </view>

    <view v-if="authed" class="menu-list wallet-row" role="button" @click="goRecharge">
      <view class="menu-cell">
        <view class="menu-text">
          <text class="menu-title">可用余额</text>
          <text v-if="frozenYuan !== '¥0.00'" class="menu-desc">冻结 {{ frozenYuan }}</text>
        </view>
        <text class="wallet-amt">{{ balanceYuan }}</text>
        <text class="wallet-go">{{ rechargeUnavailable ? '充值暂未开通' : '充值' }}</text>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>

    <view v-if="!authed" role="button" class="setup-banner" @click="goLogin">
      <view class="setup-text">
        <!-- #ifdef MP-ALIPAY -->
        <text class="setup-title">支付宝授权登录</text>
        <!-- #endif -->
        <!-- #ifndef MP-ALIPAY -->
        <text class="setup-title">微信授权登录</text>
        <!-- #endif -->
        <text class="setup-desc">扫码开门前需完成授权</text>
      </view>
      <view class="setup-arrow">
        <text>去登录</text>
        <view class="app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>
    <view v-else-if="needsSetup" role="button" class="setup-banner" @click="goVerify()">
      <view class="setup-text">
        <text class="setup-title">完成开门准备</text>
        <text class="setup-desc">{{ setupHint }}</text>
      </view>
      <view class="setup-arrow">
        <text>去设置</text>
        <view class="app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>

    <!-- G9：免密代扣的用户自助解约入口。没有它，用户只能等渠道侧通知才能撤回授权。 -->
    <view v-if="authed && passwordFreeReady" class="menu-list pay-pref-block">
      <view class="pay-pref-inner">
        <text class="pay-pref-title">免密支付</text>
        <text class="pay-pref-hint">已开通；关闭后购物将改用余额或当场付款</text>
        <view class="pay-pref-unsign-row">
          <text
            role="button"
            class="pay-pref-unsign"
            :class="{ busy: payBusy }"
            aria-label="关闭免密支付"
            @click="onUnsignPayContract"
            >关闭免密支付</text
          >
          <!-- 支付宝免密（芝麻先享）暂未开通，本端关闭后无法重新开通，不得承诺「可随时重新开通」 -->
          <!-- #ifdef MP-ALIPAY -->
          <text class="pay-pref-unsign-hint">关闭后购物将改用余额预授权</text>
          <!-- #endif -->
          <!-- #ifndef MP-ALIPAY -->
          <text class="pay-pref-unsign-hint">关闭后可随时重新开通</text>
          <!-- #endif -->
        </view>
      </view>
    </view>

    <!-- 重复入口收敛（2026-12-27）：订单/首页已在底部 Tab 常驻，本页不再重复；
         已登录充值只留上方余额行一个入口，未登录无余额行才在快捷格保留。 -->
    <view class="quick-grid">
      <view role="button" class="quick-item" aria-label="优惠券" @click="goCoupons">
        <image class="quick-icon" :src="menuIcon('coupons')" mode="aspectFit" aria-hidden="true" />
        <text class="quick-label">优惠券</text>
      </view>
      <view role="button" class="quick-item" aria-label="会员" @click="goMember">
        <image class="quick-icon" :src="menuIcon('member')" mode="aspectFit" aria-hidden="true" />
        <text class="quick-label">会员</text>
      </view>
      <view role="button" class="quick-item" aria-label="积分中心" @click="goPoints">
        <image class="quick-icon" :src="menuIcon('member')" mode="aspectFit" aria-hidden="true" />
        <text class="quick-label">积分</text>
      </view>
      <view
        v-if="!authed && !rechargeUnavailable"
        role="button"
        class="quick-item"
        aria-label="充值"
        @click="goRecharge"
      >
        <image class="quick-icon" :src="menuIcon('recharge')" mode="aspectFit" aria-hidden="true" />
        <text class="quick-label">充值</text>
      </view>
    </view>

    <!-- 2026-12-09 用户拍板：菜单按心智分组（购物与资产/消息公告/帮助支持/服务协议），
         此前 13 项平铺一列显得分散。 -->
    <view class="menu-group-label">购物与资产</view>
    <view class="menu-list">
      <view role="button" class="menu-cell" @click="goMarketing">
        <image class="menu-icon" :src="menuIcon('hot')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">热门活动</text>
          <text class="menu-desc">满减 · 新客礼 · 限时活动</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <!-- 分组归位（2026-12-24 体验审查）：余额/免密收款属资产，不再挂「消息与公告」 -->
      <view v-if="authed" role="button" class="menu-cell" @click="goBalance">
        <image class="menu-icon" :src="menuIcon('balance')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">余额明细</text>
          <text class="menu-desc">购物扣款、退款与充值记录</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <view v-if="authed" role="button" class="menu-cell" @click="goInvoices">
        <image class="menu-icon" :src="menuIcon('billing')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">我的发票</text>
          <text class="menu-desc">已申请发票与交付进度</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <!-- 免密收款为微信免密收款授权，支付宝端无需/不支持，入口条件编译隔离 -->
      <!-- #ifdef MP-WEIXIN -->
      <view
        v-if="authed && canUsePayoutAuthorization"
        role="button"
        class="menu-cell"
        @click="goPayoutAuthorization"
      >
        <image class="menu-icon" :src="menuIcon('balance')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">开通免密收款</text>
          <text class="menu-desc">商户提现自动到账，无需逐笔确认</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <!-- #endif -->
    </view>
    <view class="menu-group-label">消息与公告</view>
    <view class="menu-list">
      <view role="button" class="menu-cell" @click="goMessages">
        <image class="menu-icon" :src="menuIcon('notice')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">消息中心</text>
          <text class="menu-desc">订单支付 · 充值到账 · 售后提醒</text>
        </view>
        <!-- 2026-12-09：未读数字从 tabBar 移到真正的消息入口（用户拍板） -->
        <text v-if="unreadCount > 0" class="menu-badge unread-badge">{{
          unreadCount > 99 ? '99+' : unreadCount
        }}</text>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <view role="button" class="menu-cell" @click="goAnnouncements">
        <image class="menu-icon" :src="menuIcon('billing')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">通知公告</text>
          <text class="menu-desc">平台维护、活动与规则变更</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>
    <!-- A5：绑手机号恢复正式菜单。此前只有 dev 区「手机号验证（兜底）」跳登录页，
         生产包无入口；且已登录用户进登录页会被 onShow 直接送回本页，根本绑不了。 -->
    <view v-if="authed && account" class="menu-group-label">账号与安全</view>
    <view v-if="authed && account" class="menu-list">
      <view v-if="!maskedPhone" role="button" class="menu-cell" @click="openPhoneBind">
        <image class="menu-icon" :src="menuIcon('phone')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">绑定手机号</text>
          <text class="menu-desc">未绑定 · 绑定后可用手机号登录</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <view v-else role="button" class="menu-cell" @click="openPhoneRebind">
        <image class="menu-icon" :src="menuIcon('phone')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">更换手机号</text>
          <text class="menu-desc">当前 {{ maskedPhone }}，换绑后旧设备会话将失效</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>
    <view class="menu-group-label">帮助与支持</view>
    <view class="menu-list">
      <view role="button" class="menu-cell" @click="goHelp">
        <image class="menu-icon" :src="menuIcon('help')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">帮助与客服</text>
          <text class="menu-desc">常见问题、热线与账单申诉说明</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <view role="button" class="menu-cell" @click="goReport">
        <image class="menu-icon" :src="menuIcon('repair')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">故障报修</text>
          <text class="menu-desc">打不开门、关不上门等</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <view role="button" class="menu-cell" @click="goFeedback">
        <image class="menu-icon" :src="menuIcon('feedback')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">意见反馈</text>
          <text class="menu-desc">投诉、建议或表扬</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>
    <view class="menu-group-label">服务协议</view>
    <view class="menu-list">
      <view role="button" class="menu-cell" @click="goPolicy('agreement')">
        <image class="menu-icon" :src="menuIcon('agreement')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">用户协议</text>
          <text class="menu-desc">服务条款与使用规则</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <view role="button" class="menu-cell" @click="goPolicy('privacy')">
        <image class="menu-icon" :src="menuIcon('privacy')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">隐私政策</text>
          <text class="menu-desc">信息收集、使用与保护</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <!-- 录像单独同意撤回：状态只认服务端查询，未登录无可撤回同意故不展示 -->
      <view
        v-if="videoConsentVisible"
        role="button"
        class="menu-cell"
        data-testid="video-consent-withdraw-entry"
        aria-label="开门录像同意"
        @click="onVideoConsentEntry"
      >
        <image class="menu-icon" :src="menuIcon('privacy')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">开门录像同意</text>
          <text class="menu-desc">{{ videoConsentDesc }}</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <view role="button" class="menu-cell" @click="goPolicy('refund')">
        <image class="menu-icon" :src="menuIcon('refund')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">退款规则</text>
          <text class="menu-desc">自助退款与人工申诉</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
      <view role="button" class="menu-cell" @click="goPolicy('billing')">
        <image class="menu-icon" :src="menuIcon('billing')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">账单说明</text>
          <text class="menu-desc">订单构成与余额明细</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>

    <!-- 体验充值：仅 DEV 构建可见，生产包不打包展示 -->
    <view v-if="devTools && authed" class="dev-section">
      <text class="dev-label">体验充值</text>
      <view class="menu-list">
        <!-- #ifndef MP-ALIPAY -->
        <view
          v-if="wechatRechargeEnabled"
          role="button"
          class="menu-cell highlight"
          :class="{ disabled: rechargeLoading }"
          @click="onWeChatRecharge"
        >
          <image class="menu-icon" :src="menuIcon('wechat')" mode="aspectFit" />
          <view class="menu-text">
            <text class="menu-title">{{ wechatPayLive ? '微信支付充值' : '微信充值' }}</text>
            <text class="menu-desc">{{ wechatPayLive ? '调起微信支付' : '体验到账 ¥20' }}</text>
          </view>
          <text class="menu-badge">{{ rechargeLoading ? '处理中…' : '充 ¥20' }}</text>
        </view>
        <!-- #endif -->
        <!-- #ifdef MP-ALIPAY -->
        <view
          v-if="alipayRechargeEnabled"
          role="button"
          class="menu-cell highlight"
          :class="{ disabled: rechargeLoading }"
          @click="onAlipayRecharge"
        >
          <image class="menu-icon" :src="menuIcon('alipay')" mode="aspectFit" />
          <view class="menu-text">
            <text class="menu-title">支付宝充值</text>
            <text class="menu-desc">{{
              mockRechargeEnabled ? '体验到账 ¥20' : '小程序支付充 ¥20'
            }}</text>
          </view>
          <text class="menu-badge">{{ rechargeLoading ? '处理中…' : '充 ¥20' }}</text>
        </view>
        <!-- #endif -->
        <!-- A6：支付宝端已有支付宝充值入口时不再重复列体验入口（同额同结果） -->
        <view
          v-if="mockRechargeEnabled && !(isMpAlipay && alipayRechargeEnabled)"
          role="button"
          class="menu-cell highlight"
          :class="{ disabled: rechargeLoading }"
          @click="onMockRecharge"
        >
          <image class="menu-icon" :src="menuIcon('mock')" mode="aspectFit" />
          <view class="menu-text">
            <text class="menu-title">余额充值</text>
            <text class="menu-desc">体验到账 ¥20，不真实扣款</text>
          </view>
          <text class="menu-badge">{{ rechargeLoading ? '处理中…' : '充 ¥20' }}</text>
        </view>
        <view role="button" class="menu-cell" @click="goLogin">
          <image class="menu-icon" :src="menuIcon('phone')" mode="aspectFit" />
          <view class="menu-text">
            <text class="menu-title">手机号验证（兜底）</text>
            <text class="menu-desc">短信 / 密码登录</text>
          </view>
          <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
        </view>
      </view>
    </view>

    <view v-if="showPhoneBind" class="rebind-mask" role="button" @click="showPhoneBind = false">
      <view class="rebind-panel" role="button" @click.stop>
        <text class="rebind-title">绑定手机号</text>
        <text class="rebind-sub">绑定后可用手机号登录；号码已被其他账号占用时请联系客服合并</text>
        <!-- #ifdef MP-WEIXIN -->
        <button
          class="bind-wx-btn"
          open-type="getPhoneNumber|agreePrivacyAuthorization"
          :disabled="bindBusy"
          @getphonenumber="onBindWxPhone"
        >
          使用本机号码一键绑定
        </button>
        <!-- #endif -->
        <input
          v-model="bindPhoneNum"
          class="rebind-input"
          type="number"
          maxlength="11"
          placeholder="手机号"
        />
        <view class="rebind-row">
          <input
            v-model="bindCode"
            class="rebind-input"
            type="number"
            maxlength="6"
            placeholder="短信验证码"
          />
          <text role="button" class="rebind-send" @click="sendBindCode">{{
            bindSending ? '发送中…' : bindCodeCooldown > 0 ? bindCodeCooldown + 's' : '获取验证码'
          }}</text>
        </view>
        <view class="rebind-actions">
          <text role="button" class="rebind-cancel" @click="showPhoneBind = false">取消</text>
          <text role="button" class="rebind-submit" @click="submitPhoneBind">{{
            bindBusy ? '绑定中…' : '确认绑定'
          }}</text>
        </view>
      </view>
    </view>

    <view v-if="showPhoneRebind" class="rebind-mask" role="button" @click="showPhoneRebind = false">
      <view class="rebind-panel" role="button" @click.stop>
        <text class="rebind-title">更换手机号</text>
        <text class="rebind-sub"
          >先验证旧手机号，再验证新手机号；新号已被占用时请联系客服合并账号</text
        >
        <view class="rebind-row">
          <input
            v-model="rebindOldCode"
            class="rebind-input"
            type="number"
            maxlength="6"
            placeholder="旧手机号验证码"
          />
          <text role="button" class="rebind-send" @click="sendRebindCode('OLD')">{{
            rebindOldCooldown > 0 ? rebindOldCooldown + 's' : '获取验证码'
          }}</text>
        </view>
        <input
          v-model="rebindNewPhone"
          class="rebind-input"
          type="number"
          maxlength="11"
          placeholder="新手机号"
        />
        <view class="rebind-row">
          <input
            v-model="rebindNewCode"
            class="rebind-input"
            type="number"
            maxlength="6"
            placeholder="新手机号验证码"
          />
          <text role="button" class="rebind-send" @click="sendRebindCode('NEW')">{{
            rebindNewCooldown > 0 ? rebindNewCooldown + 's' : '获取验证码'
          }}</text>
        </view>
        <view class="rebind-actions">
          <text role="button" class="rebind-cancel" @click="showPhoneRebind = false">取消</text>
          <text role="button" class="rebind-submit" @click="submitPhoneRebind">
            {{ rebindBusy ? '换绑中…' : '确认换绑' }}
          </text>
        </view>
      </view>
    </view>

    <view v-if="authed" class="menu-list">
      <view role="button" class="menu-cell" @click="onDeleteAccount">
        <image class="menu-icon" :src="menuIcon('help')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title">注销账户</text>
          <text class="menu-desc">删除个人信息，余额需先清零</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>
    <!--
      2026-10-21 真机反馈「退出登录还是贴着」：此前 1d7e2f83 只把间距 12→24rpx，
      真机上与上方白卡视觉仍然粘连。彻底拆卡——退出登录独立一张白卡（危险操作
      与普通菜单分离，也是支付/账户类 App 的通行做法）。
    -->
    <view v-if="authed" class="menu-list logout-standalone">
      <view role="button" class="menu-cell danger-cell" @click="onLogout">
        <image class="menu-icon" :src="menuIcon('logout')" mode="aspectFit" />
        <view class="menu-text">
          <text class="menu-title danger">退出登录</text>
        </view>
        <view class="menu-arrow app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onShow, onUnload, onPullDownRefresh } from '@dcloudio/uni-app';
import OfflinePill from '@/components/offline-pill.vue';
import { showError, showSuccess, showConfirm, showLongError } from '@/utils/notify';
import { computed, ref } from 'vue';
import type { AccountDto } from '@aicabinet/shared-types';
import {
  consumerApi,
  deleteConsumerAccount,
  ensureConsumerAuth,
  isConsumerLoggedIn,
  logoutConsumerSession
} from '@/utils/consumer-api';
import { fmtMoney } from '@aicabinet/shared-uni/format';
import { getRuntimeApi } from '@aicabinet/shared-uni/runtime-api';
import { menuIcon } from '@/utils/menu-icon';
import { loadConsumerFlags } from '@/utils/feature-flags';
import { isRechargeAvailable } from '@/utils/recharge-availability';
import {
  availableCents,
  canUsePayoutAuthorization as canAccessPayoutAuthorization,
  hasKnownAccountBalance,
  isPasswordFreeReadyForChannel,
  isPayReady,
  parsePreauthCents,
  payReadyHint,
  resolveClientPreauthCents
} from '@/utils/account';
import {
  resumePendingRechargeIfAny,
  runAlipayRecharge,
  runMockRecharge,
  runWeChatRecharge
} from '@/utils/recharge';
import { refreshMineTabBadge } from '@/utils/tab-badge';
import { applyTabBarSkin } from '@/utils/tabbar-skin';
import {
  MINE_DEV_RECHARGE_CENTS,
  mineAlipayRechargeConfirm,
  mineMockRechargeConfirm,
  mineRechargeIdempotencyKey,
  mineWechatRechargeConfirm
} from '@/utils/mine-recharge-copy';
import {
  canWithdrawVideoConsent,
  isVideoConsentWithdrawn,
  videoConsentEntryVisible,
  videoConsentStatusDesc,
  videoConsentWithdrawConfirm,
  type VideoConsentStatusView
} from '@/utils/video-consent-withdraw';
import {
  resolveMockEnabled,
  resolveSandboxRecharge,
  resolveWechatRechargeVisible,
  showDevTools
} from '@/utils/runtime-flags';

/** Tab「我的」：资料行点进去设昵称或登录 */

const devTools = showDevTools();

const balanceYuan = ref('--');
const authed = ref(false);
// 消息中心未读数（tabBar 只亮红点，数字显示在消息中心菜单行）
const unreadCount = ref(0);
const account = ref<AccountDto | null>(null);
const accountLoading = ref(false);
const rechargeLoading = ref(false);
const payBusy = ref(false);
const mockRechargeEnabled = ref(false);
const alipayRechargeEnabled = ref(false);
const wechatRechargeEnabled = ref(false);
const wechatPayLive = ref(false);
const alipayPayLive = ref(false);
const configLoaded = ref(false);
// 开门录像同意：状态只认服务端查询（前端无本地同意缓存，开门链每次查服务端）
const videoConsentStatus = ref<VideoConsentStatusView | null>(null);
const videoConsentLoading = ref(false);
const videoConsentBusy = ref(false);
const videoConsentLoadFailed = ref(false);
let videoConsentSeq = 0;
const videoConsentVisible = computed(() => videoConsentEntryVisible(authed.value));
const videoConsentDesc = computed(() =>
  videoConsentStatusDesc({
    busy: videoConsentBusy.value,
    loading: videoConsentLoading.value,
    loadFailed: videoConsentLoadFailed.value,
    status: videoConsentStatus.value
  })
);

function resetVideoConsentState() {
  videoConsentSeq += 1;
  videoConsentStatus.value = null;
  videoConsentLoading.value = false;
  videoConsentBusy.value = false;
  videoConsentLoadFailed.value = false;
}

/** 查服务端同意状态；失败只标 loadFailed，不假报状态。并发/退出后的旧响应按 seq 丢弃。 */
async function refreshVideoConsentStatus(): Promise<boolean> {
  if (!authed.value) return false;
  const seq = ++videoConsentSeq;
  videoConsentLoading.value = true;
  try {
    const status = await consumerApi.videoRecordingConsentStatus();
    if (seq !== videoConsentSeq) return false;
    videoConsentStatus.value = status;
    videoConsentLoadFailed.value = false;
    return true;
  } catch {
    if (seq !== videoConsentSeq) return false;
    videoConsentLoadFailed.value = true;
    return false;
  } finally {
    if (seq === videoConsentSeq) videoConsentLoading.value = false;
  }
}

/**
 * 撤回入口：状态未知/上次查询失败先重查；未同意只提示不调撤回；
 * 已同意经二次确认后调撤回接口，只认回包 consented=false 报成功。
 * 无本地同意缓存可清——下次开门查服务端判未同意，自然弹勾选窗重新同意。
 */
async function onVideoConsentEntry() {
  if (!authed.value || videoConsentBusy.value || videoConsentLoading.value) return;
  if (!videoConsentStatus.value || videoConsentLoadFailed.value) {
    const ok = await refreshVideoConsentStatus();
    if (!ok) {
      showError('同意状态确认失败，请重试');
      return;
    }
  }
  if (!videoConsentStatus.value?.consented) {
    showError('当前未同意，无需撤回');
    return;
  }
  if (
    !canWithdrawVideoConsent({
      authed: authed.value,
      busy: videoConsentBusy.value,
      loading: videoConsentLoading.value,
      status: videoConsentStatus.value
    })
  ) {
    return;
  }
  const confirmed = await showConfirm(videoConsentWithdrawConfirm());
  if (!confirmed) return;
  videoConsentBusy.value = true;
  try {
    const result = await consumerApi.withdrawVideoRecordingConsent();
    // 作废可能在途的状态查询，避免旧的已同意响应覆盖撤回结果
    videoConsentSeq += 1;
    videoConsentLoading.value = false;
    videoConsentStatus.value = result;
    videoConsentLoadFailed.value = false;
    if (!isVideoConsentWithdrawn(result)) {
      showLongError('撤回未生效，请稍后重试', '撤回失败，请稍后重试');
      return;
    }
    showSuccess('录像同意已撤回');
  } catch (e) {
    // 失败保留原已同意状态，不假报已撤回
    showLongError(e, '撤回失败，请稍后重试');
  } finally {
    videoConsentBusy.value = false;
  }
}
let isMpAlipay = false;
// #ifdef MP-ALIPAY
isMpAlipay = true;
// #endif
/** 2026-12-24 支付宝审查：支付未开通时充值入口隐藏/改客服引导，不引导死路。 */
const rechargeAvailable = computed(() =>
  isRechargeAvailable(
    {
      alipayPayLive: String(alipayPayLive.value),
      wechatPayLive: String(wechatPayLive.value),
      wechatRechargeEnabled: String(wechatRechargeEnabled.value)
    },
    isMpAlipay ? 'alipay' : 'wechat',
    { devMockAvailable: devTools && (mockRechargeEnabled.value || alipayRechargeEnabled.value) }
  )
);
const rechargeUnavailable = computed(
  () => isMpAlipay && configLoaded.value && !rechargeAvailable.value
);
const configPreauthCents = ref<number | null>(null);

const preauthCents = computed(() =>
  resolveClientPreauthCents({ configPreauthCents: configPreauthCents.value })
);
// 冻结额缺失/非法是未知，不按 ¥0.00 隐藏（与余额页同口径，显「冻结 暂无」）
const frozenYuan = computed(() => {
  const frozen = account.value?.frozenCents;
  if (frozen == null || !Number.isFinite(Number(frozen)) || Number(frozen) < 0) return '暂无';
  return fmtMoney(Number(frozen));
});
// 按本端渠道判就绪（与 verify.vue 同口径）：passwordFreeReady 是跨渠道口径，
// 仅开通微信支付分的用户在支付宝端不得显「可开门」（芝麻先享未开通，本端只能余额预授权）。
let platformChannel: 'WECHAT' | 'ALIPAY' | null = null;
// #ifdef MP-WEIXIN
platformChannel = 'WECHAT';
// #endif
// #ifdef MP-ALIPAY
platformChannel = 'ALIPAY';
// #endif
const payReady = computed(() => isPayReady(account.value, platformChannel, preauthCents.value));
/**
 * 🔴 2026-11-20：消费者端实名入口整体撤除（实名采集归位商户端）。
 * 2026-10-20 已去掉 !verified 条件；这次连标签也删掉——普通顾客不该看到「待实名」，
 * 开门只看免密/余额（V326/CB-014），没有任何消费者侧步骤依赖 user.verified。
 */
const needsSetup = computed(
  () => !accountLoading.value && account.value !== null && !payReady.value
);
const displayName = computed(
  () => account.value?.nickname || account.value?.name || maskedPhone.value || '我的账户'
);
const avatarText = computed(() => displayName.value.slice(0, 1) || '我');
/**
 * 手机号掩码（138****8000）。
 * 🔴 A5：wechatUser 只表示「有 openid」，已绑真实号的微信账号同样为 true——
 * 原先据此一律返回空串，已绑用户也看不到脱敏号与换绑入口。占位号是
 * wx{id}/ali{id}，非 11 位纯数字即未绑定（与 verify.vue displayPhone 同口径）。
 */
const maskedPhone = computed(() => {
  if (!account.value) return '';
  const p = String(account.value.phoneNumber || '');
  return /^1\d{10}$/.test(p) ? `${p.slice(0, 3)}****${p.slice(7)}` : '';
});
/**
 * 微信建档账号的副标题。
 *
 * 🔴 2026-12-10 P3：支付宝端一律不写渠道名（账号可能是微信建档后迁移过来的，
 * 写「微信登录」是品牌泄漏，写「支付宝登录」又与事实不符）⇒ 用中性文案。
 *
 * 🔴 2026-12-10 续（产物级收口）：原先写成 `isMpAlipay ? 中性 : 微信` 的运行时三元，
 * 微信字面量仍会打进**支付宝包**（死分支，运行时不会渲染，但包里留着竞品字样）。
 * 改为条件编译赋值：支付宝产物里连字面量都不存在。
 * 用「赋值」而不是「两个 return」——后者会给 vue-tsc 造出不可达代码告警。
 */
let wechatUserSub = '已登录';
// #ifndef MP-ALIPAY
wechatUserSub = '微信登录';
// #endif

const profileSub = computed(() => {
  if (!authed.value) return '登录后可查看订单与余额';
  if (accountLoading.value) return '登录确认中…';
  if (!account.value) return '账户暂不可用';
  // 「可扫码开门」只在支付条件确已就绪时才说，未就绪由下方横幅引导开通，不假报可开门
  const readySuffix = payReady.value ? ' · 可扫码开门' : '';
  if (maskedPhone.value) return maskedPhone.value + readySuffix;
  if (account.value.wechatUser) return wechatUserSub + readySuffix;
  return '已登录' + readySuffix;
});
const nicknameBusy = ref(false);
/** 昵称自助编辑（L2-身份展示）：弹窗输入，保存后整份刷新账户。 */
async function onEditNickname() {
  if (!authed.value || nicknameBusy.value) return;
  let confirmed = false;
  let nickname = '';
  // #ifdef MP-ALIPAY
  // 支付宝端 uni.showModal 不支持 editable（弹不出输入框），改用 my.prompt（带输入框对话框）。
  // 用 getRuntimeApi 安全取 my（与 consumer-api.ts 的 alipayAuthCode 同规范），避免直接引用全局对象。
  const myApi = getRuntimeApi('my') as
    | {
        prompt?: (o: {
          title?: string;
          message?: string;
          placeholder?: string;
          okButtonText?: string;
          cancelButtonText?: string;
          success?: (r: { ok?: boolean; inputValue?: string }) => void;
          fail?: () => void;
        }) => void;
      }
    | undefined;
  let promptUnavailable = false;
  const alipayRes = await new Promise<{ ok?: boolean; inputValue?: string }>((resolve) => {
    const prompt = myApi?.prompt;
    if (typeof prompt !== 'function') {
      promptUnavailable = true;
      resolve({ ok: false });
      return;
    }
    prompt({
      title: '设置昵称',
      message: '1-20 个字符',
      placeholder: '1-20 个字符',
      okButtonText: '保存',
      cancelButtonText: '取消',
      success: resolve,
      fail: () => resolve({ ok: false })
    });
  });
  if (promptUnavailable) {
    showError('当前版本不支持修改昵称，请升级支付宝后重试');
    return;
  }
  confirmed = !!alipayRes.ok;
  nickname = String(alipayRes.inputValue || '').trim();
  // #endif
  // #ifndef MP-ALIPAY
  const res = await new Promise<UniApp.ShowModalRes>((resolve) => {
    uni.showModal({
      title: '设置昵称',
      editable: true,
      placeholderText: '1-20 个字符',
      content: account.value?.nickname || '',
      success: resolve,
      fail: () => resolve({ confirm: false, cancel: true, content: '' } as UniApp.ShowModalRes)
    });
  });
  confirmed = res.confirm;
  nickname = String(res.content || '').trim();
  // #endif
  if (!confirmed) return;
  // 预填 untouched-confirm 原生弹窗可能回空：不再静默无操作，明示需填写（不清原昵称）
  if (!nickname) {
    showError('昵称不能为空');
    return;
  }
  // 2026-12-10 §22 轻微：长度与后端 AccountService.updateNickname 同判据（1-20），超长直接拦
  if (nickname.length > 20) {
    showError('昵称需为 1-20 个字符');
    return;
  }
  nicknameBusy.value = true;
  try {
    await consumerApi.updateNickname(nickname);
    await refreshAccountBestEffort();
    showSuccess('昵称已更新');
  } catch (e) {
    showLongError(e, '昵称保存失败');
  } finally {
    nicknameBusy.value = false;
  }
}

function onProfileTap() {
  if (!authed.value) {
    goLogin();
    return;
  }
  void onEditNickname();
}
/**
 * G9/A9：本端渠道免密是否已开通——决定是否显示「免密已开通/关闭免密支付」。
 * passwordFreeReady 是跨渠道口径：仅开通另一渠道时本端不得误报已开通。
 */
const passwordFreeReady = computed(() =>
  isPasswordFreeReadyForChannel(account.value, platformChannel)
);
const canUsePayoutAuthorization = computed(() => canAccessPayoutAuthorization(account.value));
// 🔴 2026-11-20：实名入口归位商户端，消费者端只保留支付开通提示。
// 横幅只在 !payReady 时出现（needsSetup 已同步收窄），提示语统一走 payReadyHint。
// 传本端渠道：传 null 会走中性兜底「请开通免密支付，或充值…」，支付宝端两样都暂不可用，属误导。
const setupHint = computed(() => payReadyHint(account.value, platformChannel, preauthCents.value));

/**
 * G9：用户主动解约（关闭免密代扣）。
 *
 * 后端返回**刷新后的账户** ⇒ 直接整份替换，避免「按钮点完了、状态还显示已开通」的前后端漂移；
 * 提示文案按调用前后的 `passwordFreeReady` 差异决定，不在后端再写一套 UI 判断。
 */
async function onUnsignPayContract() {
  if (!authed.value || payBusy.value) return;
  const confirmed = await showConfirm({
    title: '关闭免密支付',
    // 支付宝端芝麻先享暂未开通，关闭后本端无法重新开通，确认文案不得承诺可随时重开。
    content: isMpAlipay
      ? '关闭后购物将改用余额预授权。支付宝免密暂未开通，关闭后暂无法在本端重新开通。'
      : '关闭后购物将改用余额或当场付款，可随时重新开通。若本页关闭未生效，请在微信支付设置（支付分/免密支付）中关闭授权，并以页面返回状态为准。',
    confirmText: '确认关闭'
  });
  if (!confirmed) return;
  const wasReady = passwordFreeReady.value;
  payBusy.value = true;
  try {
    account.value = await consumerApi.unsignPayContract();
    syncBalanceDisplay(account.value);
    // lane B：以后端返回的刷新后账户为准，仍开通时不得报「已关闭」。
    if (passwordFreeReady.value) {
      showLongError('关闭未生效，请稍后重试', '关闭失败，请稍后重试');
    } else {
      showSuccess(wasReady ? '免密支付已关闭' : '当前没有已开通的免密支付');
    }
  } catch (e) {
    showLongError(e, '关闭失败，请稍后重试');
  } finally {
    payBusy.value = false;
  }
}

function syncBalanceDisplay(acc: AccountDto | null) {
  // 余额字段缺失/非法是未知：availableCents() 会回落 0，页面不得把未知显成 ¥0.00
  if (!acc || !hasKnownAccountBalance(acc)) {
    balanceYuan.value = '--';
    return;
  }
  balanceYuan.value = fmtMoney(availableCents(acc));
}

/** 2026-12-10 §22 P3：onShow 链的代际守卫 —— 并发 onShow 时旧链的响应不得覆盖新链的账户。 */
let showSeq = 0;

async function loadMine() {
  const seq = ++showSeq;
  uni.showTabBar({ animation: false });
  // tabBar 皮肤是持久设置（首页落地页会换成深绿），切到本页必须显式套回浅色
  applyTabBarSkin(false);
  accountLoading.value = true;
  try {
    await ensureConsumerAuth();
    if (seq !== showSeq) return;
    authed.value = isConsumerLoggedIn();
    // 录像同意状态并行查（不阻塞账户加载）；未登录清掉上一账号状态防串号展示
    if (authed.value) void refreshVideoConsentStatus();
    else resetVideoConsentState();
    // tabBar「我的」未读角标：登录态下同步消息未读数（0/未登录清除）
    void refreshMineTabBadge().then((n) => {
      if (seq === showSeq) unreadCount.value = n;
    });
    // 2026-12-10 §22 P3：公开配置改走 loadConsumerFlags() 进程内缓存（命中即零请求；
    // 失败回空表 ⇒ 各开关 fail-closed，与原 catch 分支同口径）
    const cfg = await loadConsumerFlags();
    if (seq !== showSeq) return;
    mockRechargeEnabled.value = resolveMockEnabled(cfg?.mockEnabled);
    alipayRechargeEnabled.value = resolveSandboxRecharge(cfg?.alipayRechargeEnabled);
    wechatPayLive.value = cfg?.wechatPayLive === 'true';
    alipayPayLive.value = cfg?.alipayPayLive === 'true';
    configLoaded.value = true;
    wechatRechargeEnabled.value = resolveWechatRechargeVisible({
      wechatRechargeEnabled: cfg?.wechatRechargeEnabled,
      wechatPayLive: cfg?.wechatPayLive
    });
    configPreauthCents.value = parsePreauthCents(cfg?.preauthCents);
    if (!authed.value) {
      syncBalanceDisplay(null);
      account.value = null;
      return;
    }
    try {
      const acc = await consumerApi.account();
      if (seq !== showSeq) return;
      account.value = acc;
      syncBalanceDisplay(acc);
    } catch (e) {
      if (seq !== showSeq) return;
      syncBalanceDisplay(null);
      account.value = null;
      authed.value = isConsumerLoggedIn();
      if (!authed.value) {
        showError('登录已失效，请重新登录');
        return;
      }
      showLongError(e, '账户加载失败');
    }
    const resumed = await resumePendingRechargeIfAny();
    if (resumed && seq === showSeq) {
      try {
        const acc = await consumerApi.account();
        if (seq !== showSeq) return;
        account.value = acc;
        syncBalanceDisplay(acc);
      } catch {
        /* keep previous snapshot */
      }
    }
  } finally {
    if (seq === showSeq) accountLoading.value = false;
  }
}

onShow(() => {
  void loadMine();
});

onPullDownRefresh(() => loadMine().finally(() => uni.stopPullDownRefresh()));

async function refreshAccount() {
  account.value = await consumerApi.account();
  syncBalanceDisplay(account.value);
}

/** 主操作已成功后的账户刷新：刷新失败不得把已成功的操作报成失败（诱发重复充值/重复绑号）。 */
async function refreshAccountBestEffort() {
  try {
    await refreshAccount();
  } catch {
    /* 保留旧快照，下次 onShow/下拉再刷新 */
  }
}

async function onWeChatRecharge() {
  if (rechargeLoading.value) return;
  const confirmed = await showConfirm(mineWechatRechargeConfirm(wechatPayLive.value));
  if (!confirmed) return;
  rechargeLoading.value = true;
  try {
    const key = mineRechargeIdempotencyKey('wechat');
    await runWeChatRecharge(MINE_DEV_RECHARGE_CENTS, key);
    await refreshAccountBestEffort();
    showSuccess('充值成功');
  } catch (error) {
    showLongError(error, '充值失败');
  } finally {
    rechargeLoading.value = false;
  }
}

async function onAlipayRecharge() {
  if (rechargeLoading.value) return;
  const isMock = mockRechargeEnabled.value;
  const confirmed = await showConfirm(mineAlipayRechargeConfirm(isMock));
  if (!confirmed) return;
  rechargeLoading.value = true;
  try {
    const key = mineRechargeIdempotencyKey('alipay');
    const { mode, settled } = await runAlipayRecharge(MINE_DEV_RECHARGE_CENTS, key);
    if (!settled) {
      // 仅跳转外部收银台（到账靠异步通知）时走这里：MP-ALIPAY 当前不会命中
      uni.showToast({ title: '请在支付宝完成支付', icon: 'none' });
      return;
    }
    // 🔴 2026-12-10 F4：MP 内 live 已轮询到 PAID ⇒ 必须刷新余额（旧实现直接 return，余额不更新）
    await refreshAccountBestEffort();
    showSuccess(mode === 'live' ? '充值成功' : '余额已到账');
  } catch (error) {
    showLongError(error, '充值失败');
  } finally {
    rechargeLoading.value = false;
  }
}

async function onMockRecharge() {
  if (rechargeLoading.value) return;
  const confirmed = await showConfirm(mineMockRechargeConfirm());
  if (!confirmed) return;
  rechargeLoading.value = true;
  try {
    const key = mineRechargeIdempotencyKey('mock');
    await runMockRecharge(MINE_DEV_RECHARGE_CENTS, key, isMpAlipay ? 'ALIPAY' : 'WECHAT');
    await refreshAccountBestEffort();
    showSuccess('余额已到账');
  } catch (error) {
    showLongError(error, '充值失败');
  } finally {
    rechargeLoading.value = false;
  }
}

function goVerify() {
  // 2026-12-10 §22 轻微：原先的 channel 形参无任何调用方传值（死参数）⇒ 去掉
  uni.navigateTo({ url: '/pages/verify/verify' });
}

function goLogin() {
  uni.navigateTo({ url: '/pages/login/login?redirect=' + encodeURIComponent('/pages/mine/mine') });
}

function goCoupons() {
  // 入口语义是看可用券：带 tab，避免落在上次记忆的已使用/已过期档
  uni.navigateTo({ url: '/pages/coupons/coupons?tab=UNUSED' });
}

function goMember() {
  uni.navigateTo({ url: '/pages/member/index' });
}

function goMarketing() {
  uni.navigateTo({ url: '/pages/marketing/index' });
}

function goPoints() {
  uni.navigateTo({ url: '/pages/points/points' });
}

function goBalance() {
  uni.navigateTo({ url: '/pages/balance/balance' });
}

function goInvoices() {
  uni.navigateTo({ url: '/pages/invoices/invoices' });
}

/** MA-407：开通微信免密收款授权（一次性，之后提现免逐笔确认）。 */
function goPayoutAuthorization() {
  // 平台守卫（与模板入口同口径）：免密收款仅微信端，支付宝/H5 直接提示不跳转。
  // #ifndef MP-WEIXIN
  showError('免密收款仅支持在微信小程序中开通');
  // #endif
  // #ifdef MP-WEIXIN
  if (!canUsePayoutAuthorization.value) {
    showError('仅商户或运营账号可开通免密收款');
    return;
  }
  uni.navigateTo({ url: '/pages/payout-authorization/authorization' });
  // #endif
}

function goMessages() {
  uni.navigateTo({ url: '/pages/messages/messages' });
}

function goRecharge() {
  uni.navigateTo({ url: '/pages/recharge/recharge' });
}

function goReport() {
  const id = uni.getStorageSync('last_device_id') || '';
  uni.navigateTo({
    url: id ? `/pages/report/report?deviceId=${encodeURIComponent(id)}` : '/pages/report/report'
  });
}

function goAnnouncements() {
  uni.navigateTo({ url: '/pages/announcements/announcements' });
}

function goHelp() {
  uni.navigateTo({ url: '/pages/help/help' });
}

function goFeedback() {
  const id = uni.getStorageSync('last_device_id') || '';
  uni.navigateTo({
    url: id
      ? `/pages/feedback/feedback?deviceId=${encodeURIComponent(id)}`
      : '/pages/feedback/feedback'
  });
}

function goPolicy(type: 'agreement' | 'privacy' | 'refund' | 'billing') {
  uni.navigateTo({ url: `/pages/policy/detail?type=${type}` });
}

// A5 首次绑定手机号（短信验证码，或 mp-weixin 本机号码一键绑定走后端 wxPhoneCode 换号）
const showPhoneBind = ref(false);
const bindBusy = ref(false);
const bindSending = ref(false);
const bindPhoneNum = ref('');
const bindCode = ref('');
const bindCodeCooldown = ref(0);
let bindCodeTimer: ReturnType<typeof setInterval> | null = null;

function clearBindCodeTimer() {
  if (bindCodeTimer) {
    clearInterval(bindCodeTimer);
    bindCodeTimer = null;
  }
}

onUnload(clearBindCodeTimer);

function openPhoneBind() {
  bindPhoneNum.value = '';
  bindCode.value = '';
  showPhoneBind.value = true;
}

async function sendBindCode() {
  if (bindSending.value || bindCodeCooldown.value > 0) return;
  const phone = bindPhoneNum.value.trim();
  if (!/^1\d{10}$/.test(phone)) {
    showError('请填写正确的手机号');
    return;
  }
  bindSending.value = true;
  try {
    await consumerApi.sendPhoneBindCode(phone);
    showSuccess('验证码已发送');
    clearBindCodeTimer();
    bindCodeCooldown.value = 60;
    bindCodeTimer = setInterval(() => {
      bindCodeCooldown.value -= 1;
      if (bindCodeCooldown.value <= 0) clearBindCodeTimer();
    }, 1000);
  } catch (e) {
    showLongError(e, '验证码发送失败');
  } finally {
    bindSending.value = false;
  }
}

async function finishPhoneBind() {
  showPhoneBind.value = false;
  showSuccess('手机号已绑定');
  await refreshAccountBestEffort();
}

async function submitPhoneBind() {
  if (bindBusy.value) return;
  const phone = bindPhoneNum.value.trim();
  if (!/^1\d{10}$/.test(phone)) {
    showError('请填写正确的手机号');
    return;
  }
  if (!bindCode.value.trim()) {
    showError('请填写短信验证码');
    return;
  }
  bindBusy.value = true;
  try {
    await consumerApi.bindPhone({ phone, code: bindCode.value.trim() });
    await finishPhoneBind();
  } catch (e) {
    showLongError(e, '绑定失败，请稍后重试');
  } finally {
    bindBusy.value = false;
  }
}

/** mp-weixin 一键绑定：授权码交后端换号（不信客户端明文）；拒绝授权则留在面板走短信。 */
async function onBindWxPhone(e: unknown) {
  if (bindBusy.value) return;
  const detail = (e as { detail?: { code?: string } } | null)?.detail || {};
  if (!detail.code) {
    showError('未授权本机号码，可改用短信验证码绑定');
    return;
  }
  bindBusy.value = true;
  try {
    await consumerApi.bindPhone({ wxPhoneCode: detail.code });
    await finishPhoneBind();
  } catch (err) {
    showLongError(err, '绑定失败，请稍后重试');
  } finally {
    bindBusy.value = false;
  }
}

// V604 手机号换绑（旧号验证码 + 新号验证码；微信授权路径由后端 wxPhoneCode 支持，本页先走双短信）
const showPhoneRebind = ref(false);
const rebindBusy = ref(false);
const rebindOldCode = ref('');
const rebindNewPhone = ref('');
const rebindNewCode = ref('');
// 换绑双短信与绑号同口径防连发：发送中占位 + 60s 冷却（旧实现连点可连发多条短信）
const rebindSending = ref<'OLD' | 'NEW' | null>(null);
const rebindOldCooldown = ref(0);
const rebindNewCooldown = ref(0);
let rebindCodeTimer: ReturnType<typeof setInterval> | null = null;
function startRebindCooldown(target: 'OLD' | 'NEW') {
  if (target === 'OLD') rebindOldCooldown.value = 60;
  else rebindNewCooldown.value = 60;
  if (rebindCodeTimer) return;
  rebindCodeTimer = setInterval(() => {
    if (rebindOldCooldown.value > 0) rebindOldCooldown.value -= 1;
    if (rebindNewCooldown.value > 0) rebindNewCooldown.value -= 1;
    if (rebindOldCooldown.value <= 0 && rebindNewCooldown.value <= 0 && rebindCodeTimer) {
      clearInterval(rebindCodeTimer);
      rebindCodeTimer = null;
    }
  }, 1000);
}

onUnload(() => {
  if (rebindCodeTimer) {
    clearInterval(rebindCodeTimer);
    rebindCodeTimer = null;
  }
});

function openPhoneRebind() {
  rebindOldCode.value = '';
  rebindNewPhone.value = '';
  rebindNewCode.value = '';
  showPhoneRebind.value = true;
}

async function sendRebindCode(target: 'OLD' | 'NEW') {
  if (rebindSending.value) return;
  if (target === 'OLD' && rebindOldCooldown.value > 0) return;
  if (target === 'NEW' && rebindNewCooldown.value > 0) return;
  const newPhone = rebindNewPhone.value.trim();
  if (target === 'NEW' && !/^1\d{10}$/.test(newPhone)) {
    showError('请先填写正确的新手机号');
    return;
  }
  rebindSending.value = target;
  try {
    await consumerApi.sendPhoneRebindCode(target === 'NEW' ? { target, newPhone } : { target });
    showSuccess('验证码已发送');
    startRebindCooldown(target);
  } catch (e) {
    showLongError(e, '验证码发送失败');
  } finally {
    rebindSending.value = null;
  }
}

async function submitPhoneRebind() {
  if (rebindBusy.value) return;
  const newPhone = rebindNewPhone.value.trim();
  if (!/^1\d{10}$/.test(newPhone)) {
    showError('请填写正确的新手机号');
    return;
  }
  if (!rebindOldCode.value.trim() || !rebindNewCode.value.trim()) {
    showError('请填写旧号与新号验证码');
    return;
  }
  rebindBusy.value = true;
  try {
    await consumerApi.rebindPhone({
      oldCode: rebindOldCode.value.trim(),
      newPhone,
      newCode: rebindNewCode.value.trim()
    });
    showPhoneRebind.value = false;
    showSuccess('手机号已换绑，旧设备会话已失效');
    await refreshAccountBestEffort();
  } catch (e) {
    showLongError(e, '换绑失败，请稍后重试');
  } finally {
    rebindBusy.value = false;
  }
}

let sessionBusy = false;
async function onLogout() {
  if (sessionBusy) return;
  sessionBusy = true;
  try {
    await onLogoutInner();
  } finally {
    sessionBusy = false;
  }
}
async function onLogoutInner() {
  const confirmed = await showConfirm({
    title: '退出登录',
    content: '确定退出当前账户吗？',
    confirmText: '退出'
  });
  if (!confirmed) return;
  await logoutConsumerSession();
  authed.value = false;
  account.value = null;
  balanceYuan.value = '--';
  resetVideoConsentState();
  // 2026-12-10 §22 轻微：退出后消息中心行的未读数也要清（原先留到下次 onShow 才刷新）
  unreadCount.value = 0;
  showSuccess('已退出');
}

/**
 * AU-149：自助注销账户。二次确认 + 不可恢复警示（CB-059 监管口径：自助闭环是硬要求）。
 * 服务端 409（余额未清/协议未解除/退款进行中）由 showError 呈现后留在本页。
 */
async function onDeleteAccount() {
  if (sessionBusy) return;
  sessionBusy = true;
  try {
    await onDeleteAccountInner();
  } finally {
    sessionBusy = false;
  }
}
async function onDeleteAccountInner() {
  const confirmed = await showConfirm({
    title: '注销账户',
    content:
      '注销后个人信息将被删除或匿名化，且不可恢复。请确认：余额已清零、免密协议已解除。确定继续吗？',
    confirmText: '注销'
  });
  if (!confirmed) return;
  try {
    await deleteConsumerAccount();
    authed.value = false;
    account.value = null;
    balanceYuan.value = '--';
    unreadCount.value = 0;
    resetVideoConsentState();
    showSuccess('账户已注销');
  } catch (e) {
    // 409 守卫文案（余额未清/协议未解除/退款进行中）由服务端 message 直出
    showLongError(e, '注销失败，请稍后重试');
  }
}
</script>

<style scoped src="./mine.page.css"></style>
