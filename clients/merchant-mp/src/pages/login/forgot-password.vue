<template>
  <view class="fp-wrap">
    <view class="fp-bg-scene" aria-hidden="true">
      <image class="fp-illustration" :src="loginBgUrl" mode="aspectFill" />
    </view>
    <view class="fp-overlay" aria-hidden="true" />
    <view class="fp-content">
      <view class="fp-hero">
        <text class="fp-brand">AI开门柜</text>
        <text class="fp-tagline">补货与运营</text>
      </view>
      <view class="form-card">
        <text class="title">重置登录密码</text>
        <text class="subtitle">短信验证码通过后即可重置，重置后请用新密码登录。</text>

        <view class="field">
          <text class="field-label">手机号</text>
          <input
            v-model="phone"
            class="input"
            type="number"
            maxlength="11"
            aria-label="手机号"
            placeholder="请输入11位手机号…"
            placeholder-class="ph"
            :disabled="submitting || resetDone"
            data-testid="fp-phone"
          />
        </view>
        <view class="field">
          <text class="field-label">短信验证码</text>
          <view class="row">
            <input
              v-model="smsCode"
              class="input"
              type="number"
              maxlength="6"
              aria-label="短信验证码"
              placeholder="6位短信验证码"
              placeholder-class="ph"
              :style="{ flex: '1' }"
              :disabled="submitting || resetDone"
              data-testid="fp-sms"
            />
            <view
              class="code-btn"
              :class="{ 'is-disabled': sending || submitting || resetDone || countdown > 0 }"
              role="button"
              aria-label="获取短信验证码"
              data-testid="fp-send-sms"
              @click="onSendSms"
            >
              <text>{{
                sending ? '发送中…' : countdown > 0 ? `${countdown}s 后重发` : '获取验证码'
              }}</text>
            </view>
          </view>
        </view>
        <view class="field">
          <text class="field-label">新密码</text>
          <input
            v-model="newPassword"
            class="input"
            :password="true"
            maxlength="64"
            aria-label="新密码"
            placeholder="6-64位，须同时含字母和数字"
            placeholder-class="ph"
            :disabled="submitting || resetDone"
            data-testid="fp-new-password"
          />
        </view>
        <view class="field">
          <text class="field-label">确认新密码</text>
          <input
            v-model="confirmPassword"
            class="input"
            :password="true"
            maxlength="64"
            aria-label="确认新密码"
            placeholder="再次输入新密码"
            placeholder-class="ph"
            confirm-type="go"
            :disabled="submitting || resetDone"
            data-testid="fp-confirm-password"
            @confirm="onSubmit"
          />
        </view>

        <app-button
          class="submit"
          size="md"
          shape="pill"
          :loading="submitting"
          :disabled="submitting || resetDone"
          :label="submitting ? '提交中…' : '重置密码'"
          @click="onSubmit"
        />
        <text v-if="err" class="err">{{ err }}</text>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onUnmounted, ref, watch } from 'vue';
import { sendSmsCode, resetMerchantPassword } from '@/utils/merchant-api';
import loginBgUrl from '@/static/bg-vending-night.jpg';

const phone = ref('');
const smsCode = ref('');
const newPassword = ref('');
const confirmPassword = ref('');
const err = ref('');
const sending = ref(false);
const submitting = ref(false);
const countdown = ref(0);
/** 验证码绑定的手机号 + 重置成功锁：改号清码重置冷却，成功后保持禁用至跳转 */
const codePhone = ref('');
const resetDone = ref(false);
let timer: ReturnType<typeof setInterval> | null = null;
let navTimer: ReturnType<typeof setTimeout> | null = null;
/** 各手机号的冷却截止时刻：改号再改回来不得绕过 60s 重发冷却 */
const cooldownUntilByPhone = new Map<string, number>();

function clearTimer() {
  if (timer !== null) {
    clearInterval(timer);
    timer = null;
  }
}
onUnmounted(() => {
  clearTimer();
  // 成功后 800ms 跳转定时器：用户已手动返回时不得再 navigateBack 把登录页也弹掉
  if (navTimer !== null) clearTimeout(navTimer);
});

function syncCountdownForPhone(target: string) {
  clearTimer();
  const remain = Math.ceil(((cooldownUntilByPhone.get(target) || 0) - Date.now()) / 1000);
  countdown.value = remain > 0 ? remain : 0;
  if (countdown.value > 0) startCountdownTimer();
}

watch(phone, (next) => {
  if (codePhone.value && next.trim() !== codePhone.value) {
    smsCode.value = '';
    codePhone.value = '';
  }
  syncCountdownForPhone(next.trim());
});

function startCountdownTimer() {
  clearTimer();
  timer = setInterval(() => {
    countdown.value -= 1;
    if (countdown.value <= 0) {
      countdown.value = 0;
      clearTimer();
    }
  }, 1000);
}

function startCountdown(target: string) {
  cooldownUntilByPhone.set(target, Date.now() + 60_000);
  countdown.value = 60;
  startCountdownTimer();
}

async function onSendSms() {
  err.value = '';
  if (sending.value || submitting.value || resetDone.value || countdown.value > 0) return;
  const target = phone.value.trim();
  if (!/^1\d{10}$/.test(target)) {
    err.value = '请输入正确的11位手机号';
    return;
  }
  sending.value = true;
  try {
    await sendSmsCode(target);
    startCountdown(target);
    // 发送期间用户改了号：验证码仍绑原号，当前号不得冒用；冷却按当前号同步
    if (phone.value.trim() !== target) {
      codePhone.value = '';
      syncCountdownForPhone(phone.value.trim());
      return;
    }
    codePhone.value = target;
    uni.showToast({ title: '若该号码已开通，验证码将发送到该手机', icon: 'none' });
    smsCode.value = '';
  } catch (e) {
    err.value = e instanceof Error ? e.message : '验证码发送失败';
  } finally {
    sending.value = false;
  }
}

async function onSubmit() {
  if (submitting.value || resetDone.value) return;
  err.value = '';
  const target = phone.value.trim();
  if (!/^1\d{10}$/.test(target)) {
    err.value = '请输入正确的11位手机号';
    return;
  }
  if (codePhone.value && target !== codePhone.value) {
    err.value = '手机号已变更，请重新获取验证码';
    smsCode.value = '';
    codePhone.value = '';
    syncCountdownForPhone(target);
    return;
  }
  if (!/^\d{6}$/.test(smsCode.value.trim())) {
    err.value = '请输入6位短信验证码';
    return;
  }
  if (!/^(?=.*[A-Za-z])(?=.*\d).{6,64}$/.test(newPassword.value)) {
    err.value = '新密码须6-64位且同时包含字母和数字';
    return;
  }
  if (newPassword.value !== confirmPassword.value) {
    err.value = '两次输入的新密码不一致';
    return;
  }
  submitting.value = true;
  try {
    await resetMerchantPassword({
      phoneNumber: target,
      smsCode: smsCode.value.trim(),
      newPassword: newPassword.value
    });
    // 成功后保持禁用至跳转，防 800ms 窗口内重复提交同一验证码
    resetDone.value = true;
    uni.showToast({ title: '密码已重置，请登录', icon: 'none' });
    navTimer = setTimeout(() => {
      uni.navigateBack({ fail: () => uni.reLaunch({ url: '/pages/login/login' }) });
    }, 800);
  } catch (e) {
    err.value = e instanceof Error ? e.message : '重置密码失败';
  } finally {
    if (!resetDone.value) submitting.value = false;
  }
}
</script>

<style scoped>
.fp-wrap {
  position: relative;
  display: flex;
  flex-direction: column;
  min-height: 100vh;
  overflow-x: hidden;
  background: var(--login-page-gradient);
  box-sizing: border-box;
}
.fp-bg-scene {
  position: absolute;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  z-index: 0;
  overflow: hidden;
}
.fp-illustration {
  display: block;
  width: 100%;
  height: 100%;
  opacity: 0.62;
}
.fp-overlay {
  position: absolute;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  z-index: 1;
  background: linear-gradient(
    180deg,
    var(--on-deep-glass-bg) 0%,
    var(--on-deep-mask-bg) 42%,
    var(--login-card-bg) 100%
  );
}
.fp-content {
  position: relative;
  z-index: 2;
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  width: 100%;
  padding: var(--gap-lg) var(--page-gutter) calc(var(--gap-md) + env(safe-area-inset-bottom));
  box-sizing: border-box;
}
.fp-hero {
  margin-bottom: var(--gap-md);
  text-align: center;
}
.fp-brand {
  display: block;
  font-size: var(--font-size-h1);
  font-weight: 800;
  letter-spacing: 2rpx;
  color: var(--page-tint);
  text-shadow: 0 4rpx 16rpx var(--mask-bg);
}
.fp-tagline {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-caption);
  letter-spacing: 2rpx;
  color: var(--login-text-subtle);
}
.form-card {
  display: flex;
  flex-direction: column;
  width: 100%;
  max-width: 360px;
  padding: var(--gap-lg) var(--gap-md);
  border-radius: var(--radius-card);
  background: var(--login-card-bg);
  border: 2rpx solid var(--login-card-border);
  box-shadow: 0 16rpx 48rpx var(--mask-bg);
  box-sizing: border-box;
}
.title {
  display: block;
  font-size: var(--font-size-h3);
  font-weight: 700;
  text-align: center;
  color: var(--page-tint);
}
.subtitle {
  display: block;
  font-size: var(--font-size-caption);
  color: var(--login-text-subtle);
  margin: var(--gap-xs) 0 var(--gap-md);
  line-height: 1.5;
  text-align: center;
}
.field {
  margin-bottom: var(--gap-sm);
}
.field-label {
  display: block;
  font-size: var(--font-size-caption);
  font-weight: 500;
  color: var(--brand-tint);
  margin-bottom: var(--gap-xs);
}
.row {
  display: flex;
  align-items: center;
  gap: var(--gap-xs);
}
.input {
  display: block;
  width: 100%;
  height: 88rpx;
  box-sizing: border-box;
  background: var(--login-input-bg);
  border: 2rpx solid var(--login-input-border);
  border-radius: var(--radius-control);
  padding: 0 var(--gap-md);
  font-size: var(--font-size-md);
  color: var(--page-tint);
  line-height: 88rpx;
}
.input:focus {
  border-color: var(--brand-tint);
  background: var(--on-deep-glass-bg);
}
.ph {
  color: var(--login-text-faint);
}
.code-btn {
  flex-shrink: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 88rpx;
  height: 88rpx;
  padding: 0 var(--gap-sm);
  box-sizing: border-box;
  border-radius: var(--radius-pill);
  border: 2rpx solid var(--login-input-border);
  background: var(--login-input-bg);
  color: var(--brand-tint);
  font-size: var(--font-size-caption);
  font-weight: 600;
}
.code-btn.is-disabled {
  opacity: 0.55;
}
.submit {
  margin-top: var(--gap-xs);
  min-width: 88rpx;
  min-height: 88rpx;
}
.err {
  color: var(--color-danger);
  display: block;
  margin-top: var(--gap-sm);
  text-align: center;
  font-size: var(--font-size-body);
}
</style>
