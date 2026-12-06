<template>
  <!-- 导航条必须在带横向 padding 的 .page 之外，否则绿条两侧漏白底（真机实锤） -->
  <view class="page-outer">
    <app-nav-bar title="帮助中心" />

    <view class="page">
      <view class="card">
        <text class="card-title">联系客服</text>
        <view
          v-if="supportPhoneDisplay"
          class="support-row"
          role="button"
          aria-label="拨打客服热线"
          hover-class="support-row-hover"
          @click="callSupport"
        >
          <view class="support-icon support-icon--phone" aria-hidden="true" />
          <view class="support-main">
            <text class="support-label">客服热线</text>
            <text class="support-value">{{ supportPhoneDisplay }}</text>
          </view>
          <view class="support-action">拨打</view>
        </view>
        <!--
          在线客服（微信原生客服会话，CB-039）：open-type=contact 唤起微信客服，
          无需自建 IM。🔴 前置条件：小程序管理后台「功能-客服」已开通并绑定客服人员
          （企业主体小程序；个人主体不支持）。session-from 标记来源；
          send-message-* + show-message-card 让用户可把「帮助中心」卡片发给客服定位场景。
          🔴 H5 无此能力 ⇒ isMpWeixin 隐藏（同 M-P2-14 口径）。
        -->
        <!-- #ifdef MP-WEIXIN -->
        <button
          v-if="isMpWeixin"
          class="support-row support-row--contact"
          hover-class="support-row-hover"
          open-type="contact"
          session-from="mp_help"
          send-message-title="AI开门柜 · 问题咨询"
          send-message-path="/pages/help/help"
          show-message-card
        >
          <view class="support-icon support-icon--chat" aria-hidden="true" />
          <view class="support-main">
            <text class="support-label">在线客服</text>
            <text class="support-value">微信内实时沟通（推荐）</text>
          </view>
          <view class="support-action">进入会话</view>
        </button>
        <!-- #endif -->
        <view
          v-if="supportEmail"
          class="support-row"
          role="button"
          aria-label="复制客服邮箱"
          hover-class="support-row-hover"
          @click="copySupportEmail"
        >
          <view class="support-icon support-icon--mail" aria-hidden="true" />
          <view class="support-main">
            <text class="support-label">客服邮箱</text>
            <text class="support-value">{{ supportEmail }}</text>
          </view>
          <view class="support-action">复制</view>
        </view>
        <view
          class="support-row"
          role="button"
          aria-label="查看平台公告"
          hover-class="support-row-hover"
          @click="goAnnouncements"
        >
          <view class="support-icon support-icon--notice" aria-hidden="true" />
          <view class="support-main">
            <text class="support-label">平台公告</text>
            <text class="support-value">维护通知、活动与规则变更</text>
          </view>
          <view class="support-action">去查看</view>
        </view>
        <view
          class="support-row"
          role="button"
          aria-label="在线留言反馈"
          hover-class="support-row-hover"
          @click="goFeedback"
        >
          <view class="support-icon support-icon--chat" aria-hidden="true" />
          <view class="support-main">
            <text class="support-label">在线留言</text>
            <text class="support-value">意见反馈，运营将跟进回复</text>
          </view>
          <view class="support-action">去反馈</view>
        </view>
        <view
          class="support-row"
          role="button"
          aria-label="报修柜机故障"
          hover-class="support-row-hover"
          @click="goReport"
        >
          <view class="support-icon support-icon--wrench" aria-hidden="true" />
          <view class="support-main">
            <text class="support-label">柜机故障</text>
            <text class="support-value">打不开门、关不上门等</text>
          </view>
          <view class="support-action">去报修</view>
        </view>
        <view
          class="support-row"
          role="button"
          aria-label="打开消息中心"
          hover-class="support-row-hover"
          @click="goMessages"
        >
          <view class="support-icon support-icon--bell" aria-hidden="true" />
          <view class="support-main">
            <text class="support-label">消息中心</text>
            <text class="support-value">订单、售后与优惠提醒</text>
          </view>
          <view class="support-action">去查看</view>
        </view>
      </view>

      <view class="card">
        <text class="card-title">常见问题</text>
        <view
          v-for="(item, idx) in faqs"
          :key="item.q"
          class="faq-item"
          role="button"
          :aria-expanded="openIdx === idx ? 'true' : 'false'"
          :aria-label="item.q"
          @click="toggle(idx)"
        >
          <view class="faq-head">
            <text class="faq-q">{{ item.q }}</text>
            <view class="faq-toggle" :class="{ 'is-down': openIdx === idx }" aria-hidden="true" />
          </view>
          <text v-if="openIdx === idx" class="faq-a">{{ item.a }}</text>
        </view>
      </view>

      <view class="card tip-card">
        <text class="tip-title">账单有疑问？</text>
        <text class="tip-body"
          >可在「订单详情」或购物结果页提交申诉。审核通过后会退回余额或原支付渠道，通常 24
          小时内处理。</text
        >
        <app-button
          class="tip-card-cta"
          variant="outline"
          label="查看我的订单"
          aria-label="查看我的订单"
          @click="goOrders"
        />
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onShow } from '@dcloudio/uni-app';
import { safeMakePhoneCall, safeSetClipboardData } from '@aicabinet/shared-uni/safe-uni-call';
import { ref } from 'vue';
import { consumerApi } from '@/utils/consumer-api';
import { showError, showSuccess } from '@/utils/notify';

// 2026-10-27 用户拍板：客服电话不写死——从 consumer.service_phone 配置下发，未配置=整行不渲染
const supportPhoneDisplay = ref('');
const supportPhoneDial = ref('');
const supportEmail = ref('');
const openIdx = ref<number | null>(0);

/**
 * 仅微信小程序展示在线客服入口（open-type=contact 为微信特有）。
 * 与 messages.vue 的 isMpWeixin 同口径：编译期平台判定，替代已弃用的 getSystemInfoSync().uniPlatform 运行时探测。
 */
let isMpWeixin = false;
// #ifdef MP-WEIXIN
isMpWeixin = true;
// #endif
let isMpAlipay = false;
// #ifdef MP-ALIPAY
isMpAlipay = true;
// #endif

const faqs = [
  {
    q: '怎么开门购物？',
    a: '扫描柜门二维码，开通免密支付（或余额充足）后即可开门。取完商品关上门，系统自动识别并扣款。'
  },
  {
    q: '如何扣款？会不会多扣？',
    a: isMpAlipay
      ? '优先使用支付宝免密；未开通时可使用账户余额兜底。关门后识别取走商品并结算；若有疑问可提交账单申诉申请退款。'
      : '优先使用微信/支付宝免密；未开通时可使用账户余额兜底。关门后识别取走商品并结算；若有疑问可提交账单申诉申请退款。'
  },
  {
    q: '如何申请退款？',
    a: '进入「我的订单」→ 订单详情。若该柜机开启自助退款，可点「立即退款」；否则请点「申请退款/申诉」，运营核对录像通过后原路或退回余额。'
  },
  {
    q: '余额怎么充值？',
    a: isMpAlipay
      ? '支付宝小程序暂未开通在线充值，请联系现场运营或使用账户余额。'
      : '在「我的」或「账户充值」选择微信充值；支付宝小程序内可选择支付宝充值。'
  },
  {
    q: '柜机打不开或关不上怎么办？',
    a: '可先重试扫码；仍异常请使用「故障报修」提交柜机编号与问题描述，或拨打客服热线。'
  },
  {
    q: '优惠券怎么用？',
    a: '购物结算时系统会自动选用可用优惠券。券面会标注门槛、有效期与适用柜范围；即将过期的券会在「我的优惠券」中提示。'
  },
  {
    q: '积分怎么获得和兑换？',
    a: '支付成功后按会员等级倍率返积分。可在「积分明细」查看有效期，在「积分兑换」换券时注意门槛与适用柜说明。'
  },
  {
    q: '附近没有柜机怎么办？',
    a: '可直接扫描柜门上的二维码开门购物；如遇到离线或停售的柜，请换一台在线可开门的柜。'
  }
];

onShow(async () => {
  try {
    const cfg = await consumerApi.consumerPublicConfig();
    const phone = String(cfg?.servicePhone || cfg?.['consumer.service_phone'] || '').trim();
    if (phone) {
      supportPhoneDisplay.value = phone;
      supportPhoneDial.value = phone.replaceAll(/[^\d+]/g, '');
    }
    const email = String(cfg?.supportEmail || cfg?.['ops.support_email'] || '').trim();
    if (email) supportEmail.value = email;
  } catch {
    /* keep defaults */
  }
});

function toggle(idx: number) {
  openIdx.value = openIdx.value === idx ? null : idx;
}

function callSupport() {
  if (!safeMakePhoneCall(supportPhoneDial.value)) {
    showError(`请拨打 ${supportPhoneDisplay.value}`);
  }
}

function copySupportEmail() {
  const email = supportEmail.value;
  if (!email) return;
  if (!safeSetClipboardData(email, () => showSuccess('邮箱已复制'))) {
    showError(email);
  }
}

function goAnnouncements() {
  uni.navigateTo({ url: '/pages/announcements/announcements' });
}

function goFeedback() {
  uni.navigateTo({ url: '/pages/feedback/feedback' });
}

function goReport() {
  uni.navigateTo({ url: '/pages/report/report' });
}

function goMessages() {
  uni.navigateTo({ url: '/pages/messages/messages' });
}

function goOrders() {
  uni.switchTab({ url: '/pages/orders/orders' });
}
</script>

<style scoped>
.page-outer {
  min-height: 100%;
  /* 2026-10-23 全局样式统一（用户拍板以开通支付页为准）：白底直铺，弃灰底白卡对比 */
  background: var(--card-bg, #ffffff);
}
.page {
  min-height: 100%;
  padding: var(--gap-md) var(--page-gutter) calc(48rpx + env(safe-area-inset-bottom));
  box-sizing: border-box;
  background: transparent;
}
.card {
  background: var(--card-bg, #ffffff);
  border-radius: 16rpx;
  padding: var(--gap-md);
  margin: 0 0 var(--gap-sm);
  width: 100%;
  max-width: 100%;
  box-sizing: border-box;
  box-shadow: none;
}
.card-title {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 700;
  color: var(--text-primary, #14201b);
  margin-bottom: var(--gap-xs);
}
.support-row {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
  padding: 22rpx 0;
  border-bottom: 1rpx solid var(--color-border-subtle, #f3f4f6);
  box-sizing: border-box;
  width: 100%;
}
.support-row:last-child {
  border-bottom: none;
}
/* 原生 button（open-type=contact）复用行样式：去默认边框/底色，左对齐、行内布局一致 */
.support-row--contact {
  margin: 0;
  width: 100%;
  background: transparent;
  border: none;
  border-radius: 0;
  text-align: left;
  line-height: inherit;
  font-size: inherit;
  color: inherit;
}
.support-row--contact::after {
  border: none;
}
/*
 * 真机（非开发者工具）的 button 组件会把内容按 `text-align:center` 排，
 * 只给外层设 left 不够（框架 button 选择器更具体），必须显式落到中间列与文字。
 */
.support-row--contact .support-main,
.support-row--contact .support-label,
.support-row--contact .support-value {
  text-align: left;
}
.support-row-hover {
  opacity: 0.85;
}
.support-icon {
  flex: 0 0 64rpx;
  width: 64rpx;
  height: 64rpx;
  border-radius: 50%;
  background: var(--brand-soft, #f0fdfa);
  color: var(--brand, #0d9488);
  position: relative;
  box-sizing: border-box;
}
.support-icon::before {
  content: '';
  position: absolute;
  inset: 0;
  margin: auto;
  background-color: currentColor;
  -webkit-mask-repeat: no-repeat;
  mask-repeat: no-repeat;
  -webkit-mask-position: center;
  mask-position: center;
  -webkit-mask-size: 28rpx 28rpx;
  mask-size: 28rpx 28rpx;
}
.support-icon--phone::before {
  -webkit-mask-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='black' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='M22 16.92v3a2 2 0 0 1-2.18 2 19.79 19.79 0 0 1-8.63-3.07 19.5 19.5 0 0 1-6-6A19.79 19.79 0 0 1 2.12 4.18 2 2 0 0 1 4.11 2h3a2 2 0 0 1 2 1.72c.13.81.36 1.6.7 2.35a2 2 0 0 1-.45 2.11L8.09 9.91a16 16 0 0 0 6 6l1.27-1.27a2 2 0 0 1 2.11-.45c.75.34 1.54.57 2.35.7A2 2 0 0 1 22 16.92z'/%3E%3C/svg%3E");
  mask-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='black' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='M22 16.92v3a2 2 0 0 1-2.18 2 19.79 19.79 0 0 1-8.63-3.07 19.5 19.5 0 0 1-6-6A19.79 19.79 0 0 1 2.12 4.18 2 2 0 0 1 4.11 2h3a2 2 0 0 1 2 1.72c.13.81.36 1.6.7 2.35a2 2 0 0 1-.45 2.11L8.09 9.91a16 16 0 0 0 6 6l1.27-1.27a2 2 0 0 1 2.11-.45c.75.34 1.54.57 2.35.7A2 2 0 0 1 22 16.92z'/%3E%3C/svg%3E");
}
.support-icon--mail::before {
  -webkit-mask-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='black' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Crect x='2' y='4' width='20' height='16' rx='2'/%3E%3Cpath d='m22 7-10 7L2 7'/%3E%3C/svg%3E");
  mask-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='black' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Crect x='2' y='4' width='20' height='16' rx='2'/%3E%3Cpath d='m22 7-10 7L2 7'/%3E%3C/svg%3E");
}
.support-icon--notice::before {
  -webkit-mask-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='black' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='M4 22h16'/%3E%3Cpath d='M15 2H9v12h6V2z'/%3E%3Cpath d='M9 14h6v8H9z'/%3E%3C/svg%3E");
  mask-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='black' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='M4 22h16'/%3E%3Cpath d='M15 2H9v12h6V2z'/%3E%3Cpath d='M9 14h6v8H9z'/%3E%3C/svg%3E");
}
.support-icon--chat::before {
  -webkit-mask-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='black' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z'/%3E%3C/svg%3E");
  mask-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='black' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='M21 15a2 2 0 0 1-2 2H7l-4 4V5a2 2 0 0 1 2-2h14a2 2 0 0 1 2 2z'/%3E%3C/svg%3E");
}
.support-icon--wrench::before {
  -webkit-mask-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='black' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='M14.7 6.3a1 1 0 0 0 0 1.4l1.6 1.6a1 1 0 0 0 1.4 0l3.77-3.77a6 6 0 0 1-7.94 7.94l-6.91 6.91a2.12 2.12 0 0 1-3-3l6.91-6.91a6 6 0 0 1 7.94-7.94l-3.76 3.76z'/%3E%3C/svg%3E");
  mask-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='black' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='M14.7 6.3a1 1 0 0 0 0 1.4l1.6 1.6a1 1 0 0 0 1.4 0l3.77-3.77a6 6 0 0 1-7.94 7.94l-6.91 6.91a2.12 2.12 0 0 1-3-3l6.91-6.91a6 6 0 0 1 7.94-7.94l-3.76 3.76z'/%3E%3C/svg%3E");
}
.support-icon--bell::before {
  -webkit-mask-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='black' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='M18 8A6 6 0 0 0 6 8c0 7-3 9-3 9h18s-3-2-3-9'/%3E%3Cpath d='M13.73 21a2 2 0 0 1-3.46 0'/%3E%3C/svg%3E");
  mask-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='black' stroke-width='2' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='M18 8A6 6 0 0 0 6 8c0 7-3 9-3 9h18s-3-2-3-9'/%3E%3Cpath d='M13.73 21a2 2 0 0 1-3.46 0'/%3E%3C/svg%3E");
}
.support-main {
  /* 0 基准 + 可伸缩：避免 H5/小程序里内容宽度把中间列压成「客…」 */
  flex: 1 1 0%;
  min-width: 0;
  max-width: 100%;
}
.support-label {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary, #14201b);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}
.support-value {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted, #64748b);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.support-action {
  flex: 0 0 auto;
  color: var(--color-link, var(--brand, #0d9488));
  font-size: var(--font-size-body);
  font-weight: 600;
  text-align: right;
  white-space: nowrap;
}
.support-row:active .support-action {
  opacity: 0.72;
}
.faq-item {
  padding: 20rpx 0;
  border-bottom: 1rpx solid var(--color-border-subtle, #f3f4f6);
}
.faq-item:last-child {
  border-bottom: none;
}
.faq-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: var(--gap-sm);
  width: 100%;
  box-sizing: border-box;
}
.faq-q {
  flex: 1 1 0;
  min-width: 0;
  font-size: var(--font-size-md);
  color: var(--text-primary, #14201b);
  font-weight: 600;
  line-height: 1.4;
}
/* FAQ 展开箭头：用 SVG 遮罩画（与客服图标同技术）。
   原因：旋转方盒（.app-icon--chevron）只画两边，朝下的 v 视觉宽≈2 倍、扁而宽，
   和全 App 的朝右箭头永远不同形；遮罩图标朝下/朝右同一形状，尺寸完全一致 */
.faq-toggle {
  flex: 0 0 28rpx;
  width: 28rpx;
  height: 28rpx;
  background-color: var(--color-link, var(--brand, #0d9488));
  -webkit-mask-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='black' stroke-width='2.4' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='M6 9l6 6 6-6'/%3E%3C/svg%3E");
  mask-image: url("data:image/svg+xml,%3Csvg xmlns='http://www.w3.org/2000/svg' viewBox='0 0 24 24' fill='none' stroke='black' stroke-width='2.4' stroke-linecap='round' stroke-linejoin='round'%3E%3Cpath d='M6 9l6 6 6-6'/%3E%3C/svg%3E");
  -webkit-mask-repeat: no-repeat;
  mask-repeat: no-repeat;
  -webkit-mask-position: center;
  mask-position: center;
  -webkit-mask-size: 100% 100%;
  mask-size: 100% 100%;
  /* 收起=朝右、展开=朝下：同一形状旋转，视觉尺寸不随状态变化 */
  transform: rotate(-90deg);
  transition: transform 0.18s ease;
}
.faq-toggle.is-down {
  transform: rotate(0deg);
}
.faq-a {
  display: block;
  margin-top: 14rpx;
  font-size: var(--font-size-caption);
  color: var(--text-muted, #64748b);
  line-height: 1.6;
}
/* 账单疑问提示卡（2026-12-05 UI 审查）：原为米黄底 + 橙字的硬编码配色，游离在品牌色体系之外；
   改回品牌浅底 + 中性文字色，动作与上方各行同为「非实心」形态。 */
.tip-card {
  background: var(--brand-soft);
  border: 1rpx solid var(--color-border);
}
.tip-title {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 700;
  color: var(--text-primary);
}
.tip-body {
  display: block;
  margin-top: 10rpx;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  line-height: 1.55;
}
/* 🔴 原 `.tip-card :deep(.app-btn)` 在小程序端永不命中（组件样式隔离，lessons #288）。
 * 间距改加在宿主节点上。 */
.tip-card-cta {
  margin-top: 20rpx;
}
</style>
