<template>
  <view
    v-if="visible"
    class="privacy-mask"
    role="dialog"
    aria-modal="true"
    aria-label="隐私政策提示"
    data-testid="privacy-consent-dialog"
    @touchmove.stop.prevent
  >
    <view class="privacy-card" role="presentation" @click.stop>
      <text class="privacy-title">隐私政策提示</text>
      <text class="privacy-body">
        为向您提供扫码购物、订单与账户服务，我们需要按《隐私政策》处理必要信息。请阅读后继续使用。
      </text>
      <text role="button" class="privacy-link" data-testid="privacy-open-policy" @click="openPolicy"
        >查看隐私政策</text
      >
      <view class="privacy-actions">
        <button
          type="button"
          class="privacy-btn secondary"
          data-testid="privacy-decline"
          @click="onDecline"
        >
          暂不使用
        </button>
        <!--
          微信小程序：官方隐私同意按钮（open-type=agreePrivacyAuthorization）——点击即由基础库
          向微信同步「用户已同意当前版《用户隐私保护指引》」；未注册 onNeedPrivacyAuthorization，
          漏网场景由微信官方默认弹窗兜底，无需 resolve/buttonId。
          其余端（H5）保持普通按钮仅写本地存储（request 层 H5 门禁消费）。
          官方指南：framework/user-privacy/PrivacyAuthorize.html §2
        -->
        <!-- 2026-12-28 mp-alipay 差异面审查：微信专属 open-type 必须条件编译裁剪，
             运行时 v-if 裁不掉属性、会进支付宝 axml（同 login 页 getPhoneNumber 的教训）；
             同意按钮带 id="privacy-accept"，与 privacy-consent.ts resolve 的 buttonId 对应。 -->
        <!-- #ifdef MP-WEIXIN -->
        <button
          id="privacy-accept"
          class="privacy-btn primary"
          data-testid="privacy-accept"
          open-type="agreePrivacyAuthorization"
          @agreeprivacyauthorization="onAccept"
        >
          同意并继续
        </button>
        <!-- #endif -->
        <!-- #ifndef MP-WEIXIN -->
        <button
          id="privacy-accept"
          type="button"
          class="privacy-btn primary"
          data-testid="privacy-accept"
          @click="onAccept"
        >
          同意并继续
        </button>
        <!-- #endif -->
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import {
  acceptPrivacyConsent,
  declinePrivacyConsent
} from '@aicabinet/shared-uni/privacy-consent';
import { showError } from '@aicabinet/shared-uni/notify';

/** 微信端渲染官方隐私同意按钮（open-type=agreePrivacyAuthorization，条件编译裁剪）；其余端普通按钮。 */

const props = defineProps<{
  visible: boolean;
  /** 隐私政策页路径，如 /pages/policy/detail?type=privacy */
  policyUrl: string;
}>();

const emit = defineEmits<{
  accepted: [];
  declined: [];
}>();

function openPolicy() {
  if (!props.policyUrl) return;
  uni.navigateTo({ url: props.policyUrl });
}

async function onAccept() {
  const ok = await acceptPrivacyConsent();
  if (!ok) {
    showError('隐私授权未完成，请重试');
    return;
  }
  emit('accepted');
}

function onDecline() {
  // 拒绝也要 resolve 挂起的支付宝隐私事件（disagree），否则被拦截的接口挂死
  declinePrivacyConsent();
  emit('declined');
}
</script>

<style scoped>
.privacy-mask {
  position: fixed;
  inset: 0;
  z-index: var(--z-modal, 10060);
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 48rpx;
  background: rgba(15, 23, 42, 0.55);
  box-sizing: border-box;
}
.privacy-card {
  width: 100%;
  max-width: 640rpx;
  /* 2026-12-14 热区可证（宽度已有，补最小高度） */
  min-height: 88rpx;
  padding: 40rpx var(--gap-lg) 28rpx;
  border-radius: var(--radius-card, 24rpx);
  background: var(--card-bg, #fff);
  box-shadow: 0 24rpx 48rpx rgba(15, 23, 42, 0.16);
}
.privacy-title {
  display: block;
  font-size: var(--font-size-xl, 32rpx);
  font-weight: 700;
  color: var(--text-primary, #0f172a);
}
.privacy-body {
  display: block;
  margin-top: var(--gap-sm);
  font-size: var(--font-size-body, 26rpx);
  line-height: 1.55;
  color: var(--text-muted, #475569);
}
.privacy-link {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  margin-top: 20rpx;
  color: var(--brand, #0d9488);
  font-size: var(--font-size-body, 26rpx);
  font-weight: 600;
  text-decoration: underline;
  /* 2026-12-14 热区可证（文字链） */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.privacy-actions {
  display: flex;
  gap: var(--gap-sm);
  margin-top: var(--gap-lg);
}
.privacy-btn {
  position: relative;
  /* 热区/视觉分离：视觉尺寸不变，可点范围纵向 ≥88rpx；min-width 让横向可证 */
  min-width: 88rpx;
  flex: 1;
  height: 80rpx;
  line-height: 80rpx;
  border-radius: var(--radius-control, 16rpx);
  font-size: var(--font-size-md, 28rpx);
  border: none;
  padding: 0;
}

.privacy-btn::after {
  content: '';
  position: absolute;
  inset: -4rpx 0;
}
.privacy-btn.secondary {
  background: var(--page-bg, #f8fafc);
  color: var(--text-muted, #64748b);
}
.privacy-btn.primary {
  background: var(--brand, #0d9488);
  color: #fff;
  font-weight: 600;
}
</style>
