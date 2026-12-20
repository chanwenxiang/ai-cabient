<template>
  <view class="fp-wrap">
    <view class="fp-content">
      <view class="form-card">
        <text class="title">重置登录密码</text>
        <text class="subtitle">短信验证码 + 图形验证码通过后即可重置；重置后请用新密码登录。</text>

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
            data-testid="fp-phone"
          />
        </view>
        <view class="field">
          <text class="field-label">图形验证码</text>
          <view class="row">
            <input
              v-model="captchaCode"
              class="input"
              aria-label="图形验证码"
              placeholder="图形验证码"
              placeholder-class="ph"
              :style="{ flex: '1' }"
              data-testid="fp-captcha"
            />
            <image
              v-if="captchaImage"
              :src="captchaImage"
              mode="aspectFit"
              aria-label="点击刷新图形验证码"
              :style="{ width: '120px', height: '40px' }"
              @click="loadCaptcha"
            />
            <app-button
              v-else
              variant="text"
              :block="false"
              :loading="captchaLoading"
              :label="captchaLoading ? '加载中…' : '点击获取'"
              @click="loadCaptcha"
            />
          </view>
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
              data-testid="fp-sms"
            />
            <app-button
              :block="false"
              variant="secondary"
              :disabled="countdown > 0 || sending || submitting"
              :loading="sending"
              :label="countdown > 0 ? `${countdown}s` : '获取验证码'"
              @click="onSendSms"
            />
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
            data-testid="fp-confirm-password"
            @confirm="onSubmit"
          />
        </view>

        <app-button
          class="submit"
          size="md"
          shape="pill"
          :loading="submitting"
          :disabled="submitting"
          :label="submitting ? '提交中…' : '重置密码'"
          @click="onSubmit"
        />
        <text v-if="err" class="err">{{ err }}</text>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onUnmounted, ref } from 'vue';
import { fetchCaptcha, sendSmsCode, resetMerchantPassword } from '@/utils/merchant-api';

const phone = ref('');
const captchaId = ref('');
const captchaImage = ref('');
const captchaCode = ref('');
const captchaLoading = ref(false);
const smsCode = ref('');
const newPassword = ref('');
const confirmPassword = ref('');
const err = ref('');
const sending = ref(false);
const submitting = ref(false);
const countdown = ref(0);
let timer: ReturnType<typeof setInterval> | null = null;

function clearTimer() {
  if (timer !== null) {
    clearInterval(timer);
    timer = null;
  }
}
onUnmounted(clearTimer);

async function loadCaptcha() {
  captchaLoading.value = true;
  try {
    const data = await fetchCaptcha();
    captchaId.value = data.captchaId || '';
    captchaImage.value = data.imageBase64 || '';
    captchaCode.value = '';
  } catch {
    captchaId.value = '';
    captchaImage.value = '';
  } finally {
    captchaLoading.value = false;
  }
}
void loadCaptcha();

function startCountdown() {
  clearTimer();
  countdown.value = 60;
  timer = setInterval(() => {
    countdown.value -= 1;
    if (countdown.value <= 0) clearTimer();
  }, 1000);
}

async function onSendSms() {
  err.value = '';
  const target = phone.value.trim();
  if (!/^1\d{10}$/.test(target)) {
    err.value = '请输入正确的11位手机号';
    return;
  }
  if (!captchaCode.value.trim()) {
    err.value = '请先输入图形验证码';
    return;
  }
  sending.value = true;
  try {
    await sendSmsCode(target, {
      captchaId: captchaId.value,
      captchaCode: captchaCode.value.trim()
    });
    uni.showToast({ title: '短信验证码已发送', icon: 'none' });
    smsCode.value = '';
    // 图形验证码一次一用：发短信已消耗，换一张供提交重置使用
    await loadCaptcha();
    startCountdown();
  } catch (e) {
    err.value = e instanceof Error ? e.message : '验证码发送失败';
    await loadCaptcha();
  } finally {
    sending.value = false;
  }
}

async function onSubmit() {
  if (submitting.value) return;
  err.value = '';
  const target = phone.value.trim();
  if (!/^1\d{10}$/.test(target)) {
    err.value = '请输入正确的11位手机号';
    return;
  }
  if (!smsCode.value.trim()) {
    err.value = '请输入短信验证码';
    return;
  }
  if (!captchaCode.value.trim()) {
    err.value = '请输入图形验证码';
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
      captchaId: captchaId.value,
      captchaCode: captchaCode.value.trim(),
      newPassword: newPassword.value
    });
    uni.showToast({ title: '密码已重置，请登录', icon: 'none' });
    setTimeout(() => uni.navigateBack(), 800);
  } catch (e) {
    err.value = e instanceof Error ? e.message : '重置密码失败';
    await loadCaptcha();
  } finally {
    submitting.value = false;
  }
}
</script>

<style scoped>
.fp-wrap {
  position: relative;
  min-height: 100%;
  background: var(--login-page-gradient);
}
.fp-content {
  display: flex;
  justify-content: center;
  align-items: flex-start;
  padding: calc(var(--gap-md) + env(safe-area-inset-top)) var(--page-gutter)
    calc(var(--gap-md) + env(safe-area-inset-bottom));
}
.form-card {
  display: flex;
  flex-direction: column;
  width: 100%;
  max-width: 360px;
  margin-top: 40rpx;
  padding: var(--gap-md) 22rpx;
  border-radius: var(--radius-card);
  background: var(--login-card-bg);
  border: 2rpx solid var(--login-card-border);
}
.title {
  font-size: var(--font-size-h3);
  font-weight: 700;
  text-align: center;
  color: var(--page-tint);
}
.subtitle {
  font-size: var(--font-size-caption);
  color: var(--login-text-subtle);
  margin: 10rpx 0 20rpx;
  line-height: 1.45;
  text-align: center;
}
.field {
  margin-bottom: 14rpx;
}
.field-label {
  display: block;
  font-size: var(--font-size-caption);
  color: var(--brand-tint);
  margin-bottom: var(--gap-xs);
}
.row {
  display: flex;
  gap: 8px;
  align-items: center;
}
.input {
  display: block;
  width: 100%;
  height: 76rpx;
  box-sizing: border-box;
  background: var(--login-input-bg);
  border: 2rpx solid var(--login-input-border);
  border-radius: var(--radius-control);
  padding: 0 var(--page-gutter);
  font-size: var(--font-size-md);
  color: var(--page-tint);
  line-height: 76rpx;
}
.ph {
  color: var(--login-text-faint);
}
.submit {
  margin-top: var(--gap-sm);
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
