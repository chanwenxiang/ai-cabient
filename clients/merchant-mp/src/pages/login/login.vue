<template>
  <view class="login-wrap">
    <view class="login-bg-scene" aria-hidden="true">
      <image
        class="login-illustration login-illustration-anim"
        :src="loginBgUrl"
        mode="aspectFill"
      />
      <view class="anim-orb anim-orb-a" />
      <view class="anim-orb anim-orb-b" />
      <view class="anim-shimmer" />
    </view>
    <view class="login-overlay" />
    <view class="login-content">
      <view class="hero">
        <text class="brand">AI开门柜</text>
        <text class="tagline">补货与运营</text>
        <view class="badge">
          <text class="badge-text">扫码到柜 · 补货上架 · 经营对账</text>
        </view>
      </view>

      <view class="login-spacer" />

      <view class="form-card">
        <text class="title">
          {{ mustChangeMode ? '修改初始密码' : twoFactorMode ? '双因子验证' : '登录' }}
        </text>
        <text class="subtitle">
          {{
            mustChangeMode
              ? '你正在使用临时密码（管理员设置或系统下发），须修改后才能使用'
              : twoFactorMode
                ? usingRecovery
                  ? '请输入 8 个后备码之一（形如 XXXXX-XXXXX-XXXXX）'
                  : '请打开身份验证器 App，输入当前 6 位动态码'
                : '补货员与商户运营共用入口'
          }}
        </text>

        <view v-if="twoFactorMode">
          <view class="field">
            <text class="field-label">{{ usingRecovery ? '后备码' : '动态码' }}</text>
            <input
              v-model="twoFactorCode"
              class="input"
              maxlength="20"
              aria-label="双因子验证码"
              autocomplete="one-time-code"
              :placeholder="usingRecovery ? 'XXXXX-XXXXX-XXXXX' : '6 位动态码'"
              placeholder-class="ph"
              confirm-type="go"
              data-testid="login-2fa-code"
              @confirm="onSubmitTwoFactor"
            />
          </view>
          <app-button
            class="login-submit"
            data-testid="login-2fa-submit"
            size="md"
            shape="pill"
            :loading="loading"
            :disabled="loading"
            :label="loading ? '验证中…' : '验证并登录'"
            @click="onSubmitTwoFactor"
          />
          <text v-if="err" class="err" data-testid="login-2fa-error">{{ err }}</text>
          <view class="pw-label-row">
            <text class="link" role="button" @click="toggleRecovery">
              {{ usingRecovery ? '改用动态码' : '使用后备码登录' }}
            </text>
            <text class="link" role="button" @click="backToPassword">返回密码登录</text>
          </view>
        </view>

        <view v-else-if="!mustChangeMode">
          <view class="field">
            <text class="field-label">手机号</text>
            <input
              v-model="phone"
              class="input"
              type="number"
              maxlength="11"
              aria-label="手机号"
              autocomplete="username"
              :focus="focusField === 'phone'"
              placeholder="请输入11位手机号…"
              placeholder-class="ph"
              confirm-type="next"
              data-testid="login-phone"
            />
          </view>
          <view class="field">
            <view class="pw-label-row">
              <text class="field-label">密码</text>
              <text
                class="link"
                role="button"
                aria-label="忘记密码，重置登录密码"
                data-testid="login-forgot"
                @click="goForgotPassword"
                >忘记密码？</text
              >
            </view>
            <view class="pw-wrap">
              <input
                v-model="password"
                class="input pw-input"
                :password="!showPassword"
                aria-label="密码"
                autocomplete="current-password"
                :focus="focusField === 'password'"
                placeholder="请输入登录密码…"
                placeholder-class="ph"
                confirm-type="go"
                data-testid="login-password"
                @confirm="onLogin"
              />
              <!-- 2026-12-07 用户要求「眼睛」图标（不是文字），直接复用运营后台同款 Element Plus 图标 -->
              <view
                class="pw-eye"
                :style="{ backgroundImage: showPassword ? eyeOpenIcon : eyeHideIcon }"
                :aria-label="showPassword ? '隐藏密码' : '显示密码'"
                role="button"
                data-testid="login-password-toggle"
                @tap="showPassword = !showPassword"
              />
            </view>
          </view>

          <!-- L2-2：连续登录失败后后端要求图形验证码，按需出现 -->
          <view v-if="captchaRequired" class="field">
            <text class="field-label">图形验证码</text>
            <view :style="{ display: 'flex', gap: '8px', alignItems: 'center' }">
              <input
                v-model="captchaCode"
                class="input"
                aria-label="图形验证码"
                autocomplete="one-time-code"
                :focus="focusField === 'captcha'"
                placeholder="图形验证码"
                placeholder-class="ph"
                :style="{ flex: '1' }"
                data-testid="login-captcha"
                @confirm="onLogin"
              />
              <image
                v-if="captchaImage"
                :src="captchaImage"
                mode="aspectFit"
                aria-label="点击刷新图形验证码"
                data-testid="login-captcha-image"
                :style="{ width: '120px', height: '40px' }"
                @click="loadCaptcha"
              />
              <!--
              2026-12-17 按钮收敛：验证码兜底原是无 class 的裸 <text>（热区仅行高≈30rpx，且是
              图片加载失败后刷验证码的唯一入口）→ app-button text（brand 色 + 64rpx 热区）。
            -->
              <app-button
                v-else
                variant="text"
                :block="false"
                data-testid="login-captcha-placeholder"
                aria-label="点击刷新图形验证码"
                :loading="captchaLoading"
                :label="captchaLoading ? '加载中…' : '点击获取'"
                @click="loadCaptcha"
              />
            </view>
          </view>

          <app-button
            class="login-submit"
            data-testid="login-submit"
            size="md"
            shape="pill"
            :loading="loading"
            :disabled="loading"
            :label="loading ? '登录中…' : '登录'"
            @click="onLogin"
          />
          <text v-if="err" class="err" data-testid="login-error">{{ err }}</text>
          <text v-if="isDev && demoHint" class="hint">{{ demoHint }}</text>
        </view>

        <view v-else>
          <view class="field">
            <text class="field-label">新密码</text>
            <input
              v-model="newPwd"
              class="input"
              :password="true"
              maxlength="64"
              aria-label="新密码"
              placeholder="6-64位，须同时含字母和数字"
              placeholder-class="ph"
              data-testid="mc-new-password"
            />
          </view>
          <view class="field">
            <text class="field-label">确认新密码</text>
            <input
              v-model="confirmPwd"
              class="input"
              :password="true"
              maxlength="64"
              aria-label="确认新密码"
              placeholder="再次输入新密码"
              placeholder-class="ph"
              confirm-type="go"
              data-testid="mc-confirm-password"
              @confirm="onSubmitMustChange"
            />
          </view>
          <app-button
            class="login-submit"
            size="md"
            shape="pill"
            :loading="mcLoading"
            :disabled="mcLoading"
            :label="mcLoading ? '提交中…' : '确认修改并重新登录'"
            @click="onSubmitMustChange"
          />
          <text v-if="mcErr" class="err">{{ mcErr }}</text>
        </view>
      </view>
    </view>
  </view>
  <PrivacyConsentModal
    :visible="showPrivacy"
    policy-url="/pages/policy/privacy"
    @accepted="onPrivacyAccepted"
    @declined="onPrivacyDeclined"
  />
</template>

<script setup lang="ts">
import { ref } from 'vue';
import { onShow } from '@dcloudio/uni-app';
import {
  merchantLogin,
  completeMerchantTwoFactor,
  merchantApi,
  isMerchantLoggedIn,
  changeMerchantPassword,
  clearSession
} from '@/utils/merchant-api';
import { isDevBuildStatic } from '@/utils/runtime-flags';
import PrivacyConsentModal from '@aicabinet/shared-uni/components/privacy-consent-modal.vue';
import { usePrivacyConsentModal } from '@aicabinet/shared-uni/use-privacy-consent';
import loginBgUrl from '@/static/bg-vending-night.jpg';
import { fetchCaptcha } from '@/utils/merchant-api';

const { showPrivacy, refreshPrivacyGate, onPrivacyAccepted, onPrivacyDeclined } =
  usePrivacyConsentModal();

onShow(async () => {
  // MA-559：mp 端 refreshPrivacyGate 是异步的，必须等它落定再判——否则 showPrivacy 仍是
  // 初值 false，未同意隐私即 switchTab 进首页（且 mp 端 request 层不拦，同意前已发请求）。
  await refreshPrivacyGate();
  // 登录页是 pages.json 入口页：冷启动必经这里。已有登录态（含「token 过期但在
  // 7 天宽限内可静默续期」）直接进工作台，请求层会自动续期——否则用户每次重启
  // 都面对登录框重新输密码（2026-10-27 实测：刷新链本身 200 成功，用户却被留在本页）。
  // 隐私弹窗未同意时留在本页先过闸；登出（clearSession）后无 token 照常停在本页。
  // 首登强制改密态：登录成功后 token 已落库但尚未改密，不能被这里直接带进工作台
  if (isMerchantLoggedIn() && !mustChangeMode.value && !twoFactorMode.value && !showPrivacy.value) {
    uni.switchTab({ url: '/pages/home/home' });
  }
});

const PW_STORE_KEY = 'merchant_login_password';

// L2-2：连续登录失败后后端要求图形验证码
const captchaRequired = ref(false);
const captchaId = ref('');
const captchaImage = ref('');
const captchaCode = ref('');
const captchaLoading = ref(false);

let captchaSeq = 0;
async function loadCaptcha() {
  const seq = ++captchaSeq;
  captchaLoading.value = true;
  try {
    const data = await fetchCaptcha();
    if (seq !== captchaSeq) return;
    captchaId.value = data.captchaId || '';
    captchaImage.value = data.imageBase64 || '';
    captchaCode.value = '';
  } catch {
    if (seq !== captchaSeq) return;
    captchaId.value = '';
    captchaImage.value = '';
  } finally {
    if (seq === captchaSeq) captchaLoading.value = false;
  }
}

/** 历史版本曾可逆混淆存密码；启动时一律清除（A6⑥：手机号明文存储已随「记住账号」一并撤销）。 */
function clearStoredPassword() {
  try {
    uni.removeStorageSync(PW_STORE_KEY);
    // 清理老版本「记住账号」残留的手机号与开关标记（PII 最小化）
    uni.removeStorageSync('merchant_login_phone');
    uni.removeStorageSync('merchant_remember_credentials');
  } catch {
    /* ignore */
  }
}
clearStoredPassword();

// demo 提示用 isDevBuildStatic 让生产构建整段死代码消除（体验账号模板字面量不进发布包）
const isDev = isDevBuildStatic;
const demoPhone = isDevBuildStatic ? String(import.meta.env.VITE_DEMO_PHONE || '').trim() : '';
const demoPassword = isDevBuildStatic
  ? String(import.meta.env.VITE_DEMO_PASSWORD || '').trim()
  : '';
const demoHint =
  isDevBuildStatic && demoPhone && demoPassword ? `体验账号：${demoPhone} / ${demoPassword}` : '';

const phone = ref(isDev && demoPhone ? demoPhone : '');
const password = ref(isDev && demoPassword ? demoPassword : '');
const showPassword = ref(false);
// 运营后台同款眼睛图标（Element Plus View / Hide，路径取自后台产物）。内联 base64 避免引字体/图片资源。
const EYE_OPEN_SVG =
  'data:image/svg+xml;base64,PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAxMDI0IDEwMjQiPjxwYXRoIGZpbGw9IiNjY2ZiZjEiIGQ9Ik01MTIgMTYwYzMyMCAwIDUxMiAzNTIgNTEyIDM1MlM4MzIgODY0IDUxMiA4NjQgMCA1MTIgMCA1MTJzMTkyLTM1MiA1MTItMzUybTAgNjRjLTIyNS4yOCAwLTM4NC4xMjggMjA4LjA2NC00MzYuOCAyODggNTIuNjA4IDc5Ljg3MiAyMTEuNDU2IDI4OCA0MzYuOCAyODggMjI1LjI4IDAgMzg0LjEyOC0yMDguMDY0IDQzNi44LTI4OC01Mi42MDgtNzkuODcyLTIxMS40NTYtMjg4LTQzNi44LTI4OG0wIDY0YTIyNCAyMjQgMCAxIDEgMCA0NDggMjI0IDIyNCAwIDAgMSAwLTQ0OG0wIDY0YTE2MC4xOSAxNjAuMTkgMCAwIDAtMTYwIDE2MGMwIDg4LjE5MiA3MS43NDQgMTYwIDE2MCAxNjBzMTYwLTcxLjgwOCAxNjAtMTYwLTcxLjc0NC0xNjAtMTYwLTE2MCIvPjwvc3ZnPg==';
const EYE_HIDE_SVG =
  'data:image/svg+xml;base64,PHN2ZyB4bWxucz0iaHR0cDovL3d3dy53My5vcmcvMjAwMC9zdmciIHZpZXdCb3g9IjAgMCAxMDI0IDEwMjQiPjxwYXRoIGZpbGw9IiNjY2ZiZjEiIGQ9Ik04NzYuOCAxNTYuOGMwLTkuNi0zLjItMTYtOS42LTIyLjRzLTEyLjgtOS42LTIyLjQtOS42LTE2IDMuMi0yMi40IDkuNkw3MzYgMjIwLjhjLTY0LTMyLTEzNy42LTUxLjItMjI0LTYwLjgtMTYwIDE2LTI4OCA3My42LTM3Ny42IDE3NlMwIDQ5NiAwIDUxMnM0OCA3My42IDEzNC40IDE3NmMyMi40IDI1LjYgNDQuOCA0OCA3My42IDY3LjJsLTg2LjQgODkuNmMtNi40IDYuNC05LjYgMTIuOC05LjYgMjIuNHMzLjIgMTYgOS42IDIyLjQgMTIuOCA5LjYgMjIuNCA5LjYgMTYtMy4yIDIyLjQtOS42bDcwNC03MTAuNGMzLjItNi40IDYuNC0xMi44IDYuNC0yMi40bS02NDYuNCA1MjhRMTE1LjIgNTc5LjIgNzYuOCA1MTJxNDMuMi03MiAxNTMuNi0xNzIuOEMzMDQgMjcyIDQwMCAyMzAuNCA1MTIgMjI0YzY0IDMuMiAxMjQuOCAxOS4yIDE3NiA0NC44bC01NC40IDU0LjRDNTk4LjQgMzAwLjggNTYwIDI4OCA1MTIgMjg4Yy02NCAwLTExNS4yIDIyLjQtMTYwIDY0cy02NCA5Ni02NCAxNjBjMCA0OCAxMi44IDg5LjYgMzUuMiAxMjQuOEwyNTYgNzA3LjJjLTkuNi02LjQtMTkuMi0xNi0yNS42LTIyLjRtMTQwLjgtOTZRMzUyIDU1NS4yIDM1MiA1MTJjMC00NC44IDE2LTgzLjIgNDgtMTEyczY3LjItNDggMTEyLTQ4YzI4LjggMCA1NC40IDYuNCA3My42IDE5LjJ6TTg4OS41OTkgMzM2Yy0xMi44LTE2LTI4LjgtMjguOC00MS42LTQxLjZsLTQ4IDQ4YzczLjYgNjcuMiAxMjQuOCAxMjQuOCAxNTAuNCAxNjkuNnEtNDMuMiA3Mi0xNTMuNiAxNzIuOGMtNzMuNiA2Ny4yLTE3Mi44IDEwOC44LTI4NC44IDExNS4yLTUxLjItMy4yLTk5LjItMTIuOC0xNDAuOC0yOC44bC00OCA0OGM1Ny42IDIyLjQgMTE4LjQgMzguNCAxODguOCA0NC44IDE2MC0xNiAyODgtNzMuNiAzNzcuNi0xNzZTMTAyNCA1MjggMTAyNCA1MTJzLTQ4LjAwMS03My42LTEzNC40MDEtMTc2Ii8+PC9zdmc+';
const eyeOpenIcon = `url("${EYE_OPEN_SVG}")`;
const eyeHideIcon = `url("${EYE_HIDE_SVG}")`;
const loading = ref(false);
const err = ref('');
const focusField = ref('');

/** 首登强制改密：临时密码登录后切到改密态（内联，复用内存里的临时密码作旧密码）。 */
const mustChangeMode = ref(false);
/** 双因子：密码通过后切动态码态，challenge 只存内存（不落 storage） */
const twoFactorMode = ref(false);
const twoFactorCode = ref('');
const usingRecovery = ref(false);
let twoFactorChallenge = '';
const newPwd = ref('');
const confirmPwd = ref('');
const mcErr = ref('');
const mcLoading = ref(false);

function focusInput(name: string) {
  focusField.value = name;
}

function persistCredentials() {
  // A6⑥：不再持久化任何登录凭据（手机号/密码均属 PII，明文落 storage 无安全边界）。
  // 会话保持由 token+24h 静默续期承担，见 merchant-api refreshTokenSilently。
  clearStoredPassword();
}

// L2-2：后端连续失败 ≥2 次才强制图形验证码（AuthController.CAPTCHA_AFTER_FAILURES=2，
// 按 redis failureCount 计数）。前端本地同步计数对齐该口径，另以后端验证码类报错兜底
// （多设备/服务端计数领先于本地的场景）——此前任意一次失败就出验证码框，与后端口径不一致
// （2026-10-23 审计 L5）。
const CAPTCHA_AFTER_FAILURES = 2;
let pwFailCount = 0;

/** 验证码类报错：后端要求验证码但请求没带/带错时 verifyOrThrow 的三种文案 */
function isCaptchaRejection(msg: string) {
  return msg.includes('验证码');
}

async function onLogin() {
  if (loading.value) return;
  const phoneNumber = phone.value.trim();
  const pwd = password.value;
  if (!/^1\d{10}$/.test(phoneNumber)) {
    err.value = '请输入11位手机号';
    focusInput('phone');
    return;
  }
  if (!pwd) {
    err.value = '请输入登录密码';
    focusInput('password');
    return;
  }
  if (captchaRequired.value && !captchaCode.value.trim()) {
    err.value = '请输入图形验证码';
    focusInput('captcha');
    return;
  }
  if (captchaRequired.value && !captchaId.value) {
    // 验证码图没拉到就提交只会吃一次必败请求并再计一次失败，先重拉
    err.value = '图形验证码加载失败，请点击重新获取';
    void loadCaptcha();
    return;
  }
  loading.value = true;
  err.value = '';
  try {
    const data = await merchantLogin(
      phoneNumber,
      pwd,
      captchaRequired.value
        ? { captchaId: captchaId.value, captchaCode: captchaCode.value }
        : undefined
    );
    captchaRequired.value = false;
    pwFailCount = 0;
    if (data.twoFactorRequired) {
      // 密码已通过：token 是短时 challenge，输动态码后才算登录
      twoFactorChallenge = data.token;
      twoFactorMode.value = true;
      twoFactorCode.value = '';
      usingRecovery.value = false;
      err.value = '';
      return;
    }
    persistCredentials();
    if (data.mustChangePassword) {
      // 首登强制改密：切到改密态，临时密码留在内存作旧密码
      mustChangeMode.value = true;
      newPwd.value = '';
      confirmPwd.value = '';
      mcErr.value = '';
      err.value = '';
      return;
    }
    await finishLoginFlow();
    uni.switchTab({ url: '/pages/home/home' });
  } catch (e) {
    const msg = e instanceof Error ? e.message : '登录失败';
    // 只计凭据类失败：网络抖动/5xx/限流不是密码错误，计入会让用户无故被要求验证码
    const status = (e as { status?: number })?.status;
    if (status === 400 || status === 401 || isCaptchaRejection(msg)) pwFailCount += 1;
    // L2-2：连续失败后需图形验证码；验证码一次性消费，失败后必须刷新。
    // 触发口径=后端强制阈值（≥2 次失败）或后端明确拒绝验证码（服务端计数可能领先本地）
    if (pwFailCount >= CAPTCHA_AFTER_FAILURES || isCaptchaRejection(msg)) {
      captchaRequired.value = true;
      void loadCaptcha();
    }
    err.value = msg;
    focusInput(captchaRequired.value ? 'captcha' : 'password');
  } finally {
    loading.value = false;
  }
}

function toggleRecovery() {
  usingRecovery.value = !usingRecovery.value;
  twoFactorCode.value = '';
  err.value = '';
}

function backToPassword() {
  twoFactorMode.value = false;
  twoFactorCode.value = '';
  usingRecovery.value = false;
  twoFactorChallenge = '';
  err.value = '';
}

async function onSubmitTwoFactor() {
  if (loading.value) return;
  const code = twoFactorCode.value.replace(/\s/g, '');
  if (!code) {
    err.value = usingRecovery.value ? '请输入后备码' : '请输入动态码';
    return;
  }
  if (!twoFactorChallenge) {
    err.value = '登录状态已失效，请重新登录';
    backToPassword();
    return;
  }
  loading.value = true;
  err.value = '';
  try {
    const data = await completeMerchantTwoFactor(twoFactorChallenge, code, usingRecovery.value);
    twoFactorChallenge = '';
    twoFactorMode.value = false;
    twoFactorCode.value = '';
    persistCredentials();
    if (data.mustChangePassword) {
      mustChangeMode.value = true;
      newPwd.value = '';
      confirmPwd.value = '';
      mcErr.value = '';
      return;
    }
    await finishLoginFlow();
    uni.switchTab({ url: '/pages/home/home' });
  } catch (e) {
    err.value = e instanceof Error ? e.message : '验证失败';
    twoFactorCode.value = '';
  } finally {
    loading.value = false;
  }
}

function goForgotPassword() {
  uni.navigateTo({ url: '/pages/login/forgot-password' });
}

async function onSubmitMustChange() {
  if (mcLoading.value) return;
  if (!/^(?=.*[A-Za-z])(?=.*\d).{6,64}$/.test(newPwd.value)) {
    mcErr.value = '新密码须6-64位且同时包含字母和数字';
    return;
  }
  if (newPwd.value !== confirmPwd.value) {
    mcErr.value = '两次输入的新密码不一致';
    return;
  }
  if (newPwd.value === password.value) {
    mcErr.value = '新密码不能与临时密码相同';
    return;
  }
  mcLoading.value = true;
  mcErr.value = '';
  try {
    // 旧密码＝刚登录用的临时密码（留内存）；改后清会话，用新密码重登拿不带 mc 的干净 token
    await changeMerchantPassword(password.value, newPwd.value);
    clearSession();
    mustChangeMode.value = false;
    password.value = '';
    newPwd.value = '';
    confirmPwd.value = '';
    uni.showToast({ title: '密码已修改，请用新密码登录', icon: 'none' });
  } catch (e) {
    mcErr.value = e instanceof Error ? e.message : '修改失败，请重试';
  } finally {
    mcLoading.value = false;
  }
}

/** 登录成功共用收尾：拉 profile 供工作台直读。 */
async function finishLoginFlow() {
  try {
    const me = await merchantApi.me();
    // 数据最小化（2026-10-24 审计留置④，与 useMerchantMe.refreshMerchantMe 同口径）：
    // 本地缓存不落手机号，离线展示名兜底见 useHomeWorkbench.hydrateFromCache
    const { phoneNumber: _stripped, ...cacheable } = me;
    uni.setStorageSync('merchant_me', cacheable);
  } catch {
    /* 工作台 onShow 会再拉 profile */
  }
}
</script>

<style scoped>
.login-wrap {
  position: relative;
  height: 100%;
  min-height: 100%;
  overflow: hidden;
  background: linear-gradient(180deg, #0b1220 0%, #0e3a46 100%);
}
.login-bg-scene {
  position: absolute;
  top: 0;
  left: 0;
  width: 100%;
  height: 100%;
  z-index: 0;
  overflow: hidden;
}
.login-illustration {
  position: relative;
  display: block;
  width: 100%;
  height: 100%;
}
.login-illustration-anim {
  animation: illusKenBurns 22s ease-in-out infinite alternate;
  transform-origin: center top;
}
.anim-orb {
  position: absolute;
  border-radius: 50%;
  pointer-events: none;
  filter: blur(24rpx);
}
.anim-orb-a {
  top: 10%;
  right: 8%;
  width: 190rpx;
  height: 190rpx;
  background: rgba(45, 212, 191, 0.3);
  animation: orbFloatA 9s ease-in-out infinite;
}
.anim-orb-b {
  top: 36%;
  left: 5%;
  width: 170rpx;
  height: 170rpx;
  background: rgba(56, 189, 248, 0.26);
  animation: orbFloatB 11s ease-in-out infinite;
}
.anim-shimmer {
  position: absolute;
  inset: 0;
  background: linear-gradient(
    115deg,
    transparent 38%,
    rgba(255, 255, 255, 0.16) 50%,
    transparent 62%
  );
  background-size: 220% 220%;
  animation: shimmerSweep 10s ease-in-out infinite;
  pointer-events: none;
}
@keyframes illusKenBurns {
  from {
    transform: scale(1) translateY(0);
  }
  to {
    transform: scale(1.045) translateY(-10rpx);
  }
}
@keyframes orbFloatA {
  0%,
  100% {
    transform: translate(0, 0) scale(1);
    opacity: 0.55;
  }
  50% {
    transform: translate(-14rpx, 18rpx) scale(1.08);
    opacity: 0.85;
  }
}
@keyframes orbFloatB {
  0%,
  100% {
    transform: translate(0, 0) scale(1);
    opacity: 0.45;
  }
  50% {
    transform: translate(18rpx, -12rpx) scale(1.06);
    opacity: 0.75;
  }
}
@keyframes shimmerSweep {
  0%,
  100% {
    background-position: 120% 0;
    opacity: 0.35;
  }
  50% {
    background-position: -20% 0;
    opacity: 0.7;
  }
}
@media (prefers-reduced-motion: reduce) {
  .login-illustration-anim,
  .anim-orb-a,
  .anim-orb-b,
  .anim-shimmer {
    animation: none;
  }
}
.login-overlay {
  position: absolute;
  left: 0;
  top: 0;
  right: 0;
  bottom: 0;
  z-index: 1;
  background: linear-gradient(
    180deg,
    rgba(8, 26, 30, 0.46) 0%,
    rgba(8, 26, 30, 0.18) 36%,
    rgba(8, 26, 30, 0.3) 64%,
    rgba(6, 22, 26, 0.82) 100%
  );
}
.login-content {
  position: relative;
  z-index: 2;
  height: 100%;
  min-height: 0;
  box-sizing: border-box;
  display: flex;
  flex-direction: column;
  justify-content: center;
  align-items: center;
  padding: calc(var(--gap-md) + env(safe-area-inset-top)) var(--page-gutter)
    calc(var(--gap-md) + env(safe-area-inset-bottom));
  overflow-x: hidden;
  overflow-y: auto;
  gap: 0;
}
.hero {
  flex-shrink: 0;
  padding-top: 0;
  text-align: center;
  width: 100%;
  max-width: 320px;
}
.brand {
  font-size: var(--font-size-h1);
  font-weight: 800;
  display: block;
  color: var(--page-tint);
  letter-spacing: 2rpx;
}
.tagline {
  font-size: var(--font-size-body);
  color: var(--text-subtle);
  display: block;
  margin-top: 6rpx;
}
.badge {
  display: inline-flex;
  align-items: center;
  gap: var(--gap-xs);
  margin-top: 12rpx;
  padding: var(--gap-xs) 18rpx;
  border-radius: var(--radius-pill);
  background: rgba(13, 148, 136, 0.18);
}
.badge-text {
  color: var(--text-subtle);
  font-size: var(--font-size-sm);
}
.login-spacer {
  flex: 0 0 auto;
  height: 16rpx;
  min-height: 0;
}
.form-card {
  flex-shrink: 0;
  display: flex;
  flex-direction: column;
  align-items: stretch;
  width: 100%;
  max-width: 320px;
  margin: 0 auto;
  padding: var(--gap-md) 22rpx var(--gap-md);
  border-radius: var(--radius-card);
  background: rgba(8, 24, 30, 0.82);
  border: 2rpx solid rgba(148, 210, 198, 0.22);
  /* 扁平实心卡：去掉玻璃模糊，与主产品风格一致 */
  backdrop-filter: none;
  box-shadow:
    0 -8rpx 40rpx rgba(2, 12, 16, 0.18),
    0 16rpx 48rpx rgba(2, 10, 14, 0.42);
  box-sizing: border-box;
}
.title {
  font-size: var(--font-size-h3);
  font-weight: 700;
  display: block;
  margin-bottom: 6rpx;
  color: var(--page-tint);
  text-align: center;
}
.subtitle {
  font-size: var(--font-size-caption);
  color: rgba(204, 251, 241, 0.74);
  display: block;
  margin-bottom: 20rpx;
  line-height: 1.45;
  text-align: center;
}
.field {
  margin-bottom: 14rpx;
}
.field-label {
  display: block;
  font-size: var(--font-size-caption);
  color: var(--brand-tint, #ccfbf1);
  font-weight: 500;
  margin-bottom: var(--gap-xs);
}
.input {
  display: block;
  width: 100%;
  height: 76rpx;
  box-sizing: border-box;
  background: rgba(8, 24, 30, 0.42);
  border: 2rpx solid rgba(148, 210, 198, 0.3);
  border-radius: var(--radius-control);
  padding: 0 var(--page-gutter);
  font-size: var(--font-size-md);
  color: var(--page-tint);
  line-height: 76rpx;
  backdrop-filter: none;
}
.input:focus {
  border-color: rgba(94, 234, 212, 0.7);
  background: rgba(8, 24, 30, 0.55);
}
.ph {
  color: rgba(204, 251, 241, 0.4);
}
/* 密码框 + 右侧眼睛图标（2026-12-07 用户要求图标形态，不用文字）
 * 🔴 图标纯 CSS 画（与 theme.css 的 .app-icon 同一思路，不引图标字体）：
 *   眼形 = 椭圆描边；瞳孔 = 实心圆；隐藏态 = 斜杠压住整个眼形。 */
.pw-wrap {
  position: relative;
  display: block;
}
/* 右侧留出图标位，避免文字压到眼睛下面 */
.pw-input {
  padding-right: 92rpx;
}
/* 🔴 图标复用运营后台同款（Element Plus View / Hide）：SVG 路径取自后台产物内联，
 * 形态与后台一致；不引图标字体、不新增裸色值（颜色烤进 SVG）。热区 88rpx=44px。 */
.pw-eye {
  position: absolute;
  right: 0;
  top: 50%;
  transform: translateY(-50%);
  /* 热区 88rpx=44px（check:mp-touch-target-ratchet）；图标由 :style 注入，避免第二条
   * 复合选择器被门禁当成「第二个可点类」（实测会 +1 不可验） */
  width: 88rpx;
  height: 88rpx;
  background-repeat: no-repeat;
  background-position: center;
  background-size: 42rpx 42rpx;
}
/* 🔴 不要用 `:deep(.app-btn…)` 改按钮外观 —— 小程序端自定义组件样式隔离使它**永不命中**
 * （实测编译产物为 `.data-v-页面 .app-btn`，而按钮带组件自己的 `data-v-ca006858`）。
 * 详见 packages/shared-uni/src/components/app-button.vue 的 size/shape 说明与 lessons #288。
 * 尺寸/圆角走组件 prop；这里只给宿主节点加间距。 */
.login-submit {
  margin-top: 12rpx;
  /* 2026-12-14 热区可证：app-button 宿主块级，补显式两轴 */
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
.hint {
  color: rgba(204, 251, 241, 0.62);
  font-size: var(--font-size-sm);
  display: block;
  margin-top: 20rpx;
  text-align: center;
  opacity: 0.72;
}
.pw-label-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: var(--gap-sm);
}
.link {
  color: var(--brand-tint);
  font-size: var(--font-size-caption);
  display: inline-flex;
  align-items: center;
  justify-content: flex-end;
  min-width: 88rpx;
  min-height: 88rpx;
  padding: var(--gap-xs) 4rpx;
}
</style>
