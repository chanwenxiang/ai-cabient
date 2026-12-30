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
          :disabled="accepting"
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
        <!-- 2026-12-30 支付宝隐私弹窗实测修复：支付宝与微信一样，同意必须点官方
             <button open-type="agreePrivacyAuthorization"> 才会向平台同步同意；此前支付宝端
             是普通 @click 按钮 + requirePrivacyAuthorize，resolve 的 buttonId 对应不上官方
             同意按钮，平台不回调 success，弹窗点多次无反馈、订单/我的进不去。
             支付宝开发者工具模拟器不支持隐私协议预览（官方文档），真机为准。
             同意按钮带 id="privacy-accept"，与 privacy-consent.ts resolve 的 buttonId 对应。 -->
        <!-- #ifdef MP-WEIXIN -->
        <button
          id="privacy-accept"
          class="privacy-btn primary"
          data-testid="privacy-accept"
          open-type="agreePrivacyAuthorization"
          :disabled="accepting"
          @agreeprivacyauthorization="onAccept"
        >
          {{ accepting ? '处理中…' : '同意并继续' }}
        </button>
        <!-- #endif -->
        <!-- #ifdef MP-ALIPAY -->
        <button
          id="privacy-accept"
          class="privacy-btn primary"
          data-testid="privacy-accept"
          open-type="agreePrivacyAuthorization"
          @click="onAlipayAcceptTap"
          @agreeprivacyauthorization="onAccept"
        >
          {{ accepting ? '处理中…' : '同意并继续' }}
        </button>
        <!-- #endif -->
        <!-- #ifndef MP-WEIXIN -->
        <!-- #ifndef MP-ALIPAY -->
        <button
          id="privacy-accept"
          type="button"
          class="privacy-btn primary"
          data-testid="privacy-accept"
          :disabled="accepting"
          @click="onAccept"
        >
          {{ accepting ? '处理中…' : '同意并继续' }}
        </button>
        <!-- #endif -->
        <!-- #endif -->
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';
import {
  acceptPrivacyConsent,
  confirmPrivacyConsentFromAgreeButton,
  declinePrivacyConsent,
  isAlipayMpRuntime,
  isPrivacyConsentPersisted
} from '@aicabinet/shared-uni/privacy-consent'; 
import { showError, showLongError } from '@aicabinet/shared-uni/notify';

/** 微信/支付宝端渲染官方隐私同意按钮（open-type=agreePrivacyAuthorization，条件编译裁剪）；其余端普通按钮。 */

const accepting = ref(false);
let agreeEventFired = false;
let alipayTapPending = false;
let alipayTapFallbackTimer: ReturnType<typeof setTimeout> | null = null;

const props = defineProps<{
  visible: boolean;
  /** 隐私政策页路径，如 /pages/policy/detail?type=privacy */
  policyUrl: string;
}>();

const emit = defineEmits<{
  accepted: [];
  declined: [];
}>();

/** 中危 54：弹窗复用时每次开/关都复位 agree 状态，旧状态不得挡住下一次同意。 */
function resetAgreeState() {
  agreeEventFired = false;
  alipayTapPending = false;
  accepting.value = false;
  if (alipayTapFallbackTimer) {
    clearTimeout(alipayTapFallbackTimer);
    alipayTapFallbackTimer = null;
  }
}
watch(
  () => props.visible,
  () => resetAgreeState()
); 

function openPolicy() {
  if (!props.policyUrl) return;
  uni.navigateTo({ url: props.policyUrl });
}

async function onAccept() {
  // 官方同意事件已到：平台已同步同意，不要再调 requirePrivacyAuthorize 二次模拟
  // （那正是旧普通按钮路径挂死的原因）。先 resolve 挂起事件（按钮还在渲染树里，
  // buttonId 校验才成立），再通知父级关弹窗。
  agreeEventFired = true;
  alipayTapPending = false;
  if (alipayTapFallbackTimer) {
    clearTimeout(alipayTapFallbackTimer);
    alipayTapFallbackTimer = null;
  }
  if (accepting.value && !isAlipayMpRuntime()) return;
  accepting.value = true;
  try {
    if (isAlipayMpRuntime()) {
      const persisted = confirmPrivacyConsentFromAgreeButton();
      if (!persisted) {
        // 平台侧已同意（下次进入按 getPrivacySetting 不再弹），本地标记失败只提示不困住用户
        showError('已同意隐私政策，但本地记录保存失败，下次进入可能再次提示');
      }
      emit('accepted');
      return;
    }
    const ok = await acceptPrivacyConsent();
    if (!ok) {
      showError('隐私授权未完成，请重试');
      return;
    }
    if (!isPrivacyConsentPersisted()) {
      showError('已同意隐私政策，但本地记录保存失败，下次进入可能再次提示');
    }
    emit('accepted');
  } catch {
    showError('隐私授权未完成，请重试');
  } finally {
    accepting.value = false;
  }
} 

/**
 * 支付宝端点击兜底：正常真机先到 agree 事件（onAccept 立即关窗）；
 * 若 1.2s 内 agree 事件没到（模拟器不支持隐私预览/基础库异常），
 * 走 requirePrivacyAuthorize 路径并在超时后明确报错，不再点多次无反馈。
 */
function onAlipayAcceptTap() {
  if (accepting.value || agreeEventFired || alipayTapPending) return;
  // 不立即置 accepting/disabled：点击后立刻改按钮状态可能取消平台官方同意动作，
  // 等 agree 事件窗口过了再进入处理中态。
  alipayTapPending = true;
  alipayTapFallbackTimer = setTimeout(() => {
    alipayTapFallbackTimer = null;
    alipayTapPending = false;
    if (agreeEventFired) return;
    accepting.value = true;
    void (async () => {
      try {
        const ok = await acceptPrivacyConsent();
        if (agreeEventFired) return;
        if (!ok) {
          showError('隐私授权未完成：请在支付宝真机重试（模拟器不支持隐私协议预览）');
          return;
        }
        emit('accepted');
      } catch {
        if (!agreeEventFired) showError('隐私授权未完成，请重试');
      } finally {
        if (!agreeEventFired) accepting.value = false;
      }
    })();
  }, 1200);
}

function onDecline() {
  if (accepting.value || alipayTapPending) return;
  // 拒绝也要 resolve 挂起的支付宝隐私事件（disagree），否则被拦截的接口挂死。
  // 去向：留在当前页、弹窗关闭；订单/我的等需同意后才能用，下次进入入口页会再提示。
  declinePrivacyConsent();
  showLongError('未同意隐私政策，订单与账户功能暂不可用；再次进入时会重新提示', '未同意隐私政策');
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
