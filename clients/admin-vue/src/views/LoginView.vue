<template>
  <div class="login-page">
    <div
      class="login-bg"
      aria-hidden="true"
      :style="{ backgroundImage: `url(${bgVendingNight})` }"
    />
    <div class="login-bg-fx" aria-hidden="true">
      <span class="fx-grid" />
      <span class="fx-scan" />
      <i v-for="p in particles" :key="p.left" class="fx-particle" :style="p.style" />
    </div>
    <div class="login-overlay" aria-hidden="true" />
    <div id="main-content" ref="cardEl" class="login-card" tabindex="-1">
      <div class="card-header">
        <div v-if="brand.logoUrl" class="brand-mark brand-mark--img" aria-hidden="true">
          <img :src="brand.logoUrl" alt="" />
        </div>
        <div v-else class="brand-mark" aria-hidden="true">{{ markChar }}</div>
        <h1>{{ brand.title }}</h1>
        <p class="sub">{{ brand.subtitle }}</p>
      </div>
      <el-form
        v-if="!twoFactorStep && !mustChangeStep"
        label-position="top"
        @submit.prevent="onSubmit"
      >
        <el-form-item label="手机号">
          <el-input
            ref="phoneInput"
            v-model="phone"
            type="tel"
            name="phone"
            maxlength="11"
            inputmode="numeric"
            autocomplete="username"
            spellcheck="false"
            placeholder="请输入11位手机号…"
            size="large"
            :disabled="loading"
            @input="onPhoneInput"
            @keyup.enter="focusPassword"
          />
        </el-form-item>
        <el-form-item label="密码">
          <el-input
            ref="passwordInput"
            v-model="password"
            type="password"
            show-password
            name="password"
            autocomplete="current-password"
            placeholder="请输入登录密码…"
            size="large"
            :disabled="loading"
            @focus="onPasswordFocus"
            @input="onPasswordInput"
            @keyup.enter="focusCaptcha"
          />
        </el-form-item>
        <el-form-item label="验证码">
          <div class="captcha-row">
            <el-input
              ref="captchaInput"
              v-model="captchaCode"
              maxlength="8"
              autocomplete="off"
              spellcheck="false"
              placeholder="图形验证码…"
              size="large"
              :disabled="loading"
              @input="err = ''"
              @keyup.enter="onSubmit"
            />
            <button
              type="button"
              class="captcha-img-btn"
              title="点击刷新验证码"
              aria-label="刷新图形验证码"
              :data-captcha-id="captchaId"
              :disabled="captchaLoading || loading"
              @click="loadCaptcha"
            >
              <img v-if="captchaImage" :src="captchaImage" alt="验证码" width="120" height="40" />
              <span v-else>{{ captchaLoading ? UI_COPY.loading : '点击获取' }}</span>
            </button>
          </div>
        </el-form-item>
        <el-button
          type="primary"
          native-type="submit"
          :loading="loading"
          :disabled="loading"
          class="submit-btn"
          >登录</el-button
        >
        <p v-if="err" class="err" role="alert">{{ err }}</p>
        <div class="login-extras">
          <div class="remember-group">
            <el-checkbox v-model="rememberCredentials" size="small">记住账号</el-checkbox>
          </div>
          <button type="button" class="link-btn" @click="openReset">忘记密码？</button>
        </div>
      </el-form>
      <el-form v-else-if="twoFactorStep" label-position="top" @submit.prevent="onSubmitTwoFactor">
        <div class="twofa-head">
          <p class="twofa-title">双因子验证</p>
          <p class="twofa-sub">
            {{
              usingRecovery
                ? '请输入 8 个后备码之一（形如 XXXXX-XXXXX-XXXXX）'
                : '请打开身份验证器 App，输入当前 6 位动态码'
            }}
          </p>
        </div>
        <el-form-item :label="usingRecovery ? '后备码' : '动态码'">
          <el-input
            ref="twoFactorInput"
            v-model="twoFactorCode"
            maxlength="20"
            :autocomplete="usingRecovery ? 'off' : 'one-time-code'"
            spellcheck="false"
            :placeholder="usingRecovery ? 'XXXXX-XXXXX-XXXXX' : '6 位动态码'"
            size="large"
            :disabled="loading"
            @input="err = ''"
            @keyup.enter="onSubmitTwoFactor"
          />
        </el-form-item>
        <el-button
          type="primary"
          native-type="submit"
          :loading="loading"
          :disabled="loading"
          class="submit-btn"
          >验证并登录</el-button
        >
        <p v-if="err" class="err" role="alert">{{ err }}</p>
        <div class="twofa-extras">
          <button type="button" class="link-btn" @click="toggleRecovery">
            {{ usingRecovery ? '改用动态码' : '使用后备码登录' }}
          </button>
          <button type="button" class="link-btn" @click="backToPassword">返回密码登录</button>
        </div>
      </el-form>
      <el-form v-else label-position="top" @submit.prevent="onSubmitMustChange">
        <div class="twofa-head">
          <p class="twofa-title">修改初始密码</p>
          <p class="twofa-sub">你正在使用系统下发的临时密码，首次登录必须修改后才能进入系统。</p>
        </div>
        <el-form-item label="新密码">
          <el-input
            ref="newPwdInput"
            v-model="newPwd"
            type="password"
            show-password
            maxlength="64"
            autocomplete="new-password"
            placeholder="6-64位，须同时含字母和数字"
            size="large"
            :disabled="mcLoading"
            @input="mcErr = ''"
          />
        </el-form-item>
        <el-form-item label="确认新密码">
          <el-input
            v-model="confirmPwd"
            type="password"
            show-password
            maxlength="64"
            autocomplete="new-password"
            placeholder="再次输入新密码"
            size="large"
            :disabled="mcLoading"
            @keyup.enter="onSubmitMustChange"
          />
        </el-form-item>
        <el-button
          type="primary"
          native-type="submit"
          :loading="mcLoading"
          :disabled="mcLoading"
          class="submit-btn"
          >确认修改并重新登录</el-button
        >
        <p v-if="mcErr" class="err" role="alert">{{ mcErr }}</p>
      </el-form>
      <p v-if="ENABLE_TEST_TOOLS" class="hint">
        内部测试账号（口令见后端 seed，不写回前端）：<br />
        超管 13900000001 · 财务 13900000002 · 运营 13900000003<br />
        补货 13900000004 · 只读 13900000005
      </p>
      <el-dialog
        v-model="resetVisible"
        title="重置登录密码"
        width="420px"
        class="login-reset-dialog"
        :close-on-click-modal="false"
        append-to-body
        @closed="onResetClosed"
      >
        <p class="reset-tip">短信验证码通过后即可重置；重置后请用新密码登录。</p>
        <el-form label-position="top" @submit.prevent="onSubmitReset">
          <el-form-item label="手机号">
            <el-input
              v-model="resetPhone"
              type="tel"
              maxlength="11"
              inputmode="numeric"
              placeholder="请输入11位手机号…"
              :disabled="resetSubmitting"
              @input="onResetPhoneInput"
            />
          </el-form-item>
          <el-form-item label="短信验证码">
            <div class="captcha-row">
              <el-input
                v-model="resetSmsCode"
                maxlength="6"
                inputmode="numeric"
                autocomplete="one-time-code"
                placeholder="6位短信验证码…"
                :disabled="resetSubmitting"
                @input="resetErr = ''"
              />
              <el-button
                :disabled="resetCountdown > 0 || resetSending || resetSubmitting"
                :loading="resetSending"
                @click="onSendSms"
                >{{ resetCountdown > 0 ? `${resetCountdown}s 后重发` : '获取验证码' }}</el-button
              >
            </div>
          </el-form-item>
          <el-form-item label="新密码">
            <el-input
              v-model="resetNewPassword"
              type="password"
              show-password
              maxlength="64"
              autocomplete="new-password"
              placeholder="6-64位，须同时含字母和数字"
              :disabled="resetSubmitting"
            />
          </el-form-item>
          <el-form-item label="确认新密码">
            <el-input
              v-model="resetConfirmPassword"
              type="password"
              show-password
              maxlength="64"
              autocomplete="new-password"
              placeholder="再次输入新密码"
              :disabled="resetSubmitting"
              @keyup.enter="onSubmitReset"
            />
          </el-form-item>
          <p v-if="resetErr" class="err" role="alert">{{ resetErr }}</p>
        </el-form>
        <template #footer>
          <el-button :disabled="resetSubmitting" @click="resetVisible = false">取消</el-button>
          <el-button type="primary" :loading="resetSubmitting" @click="onSubmitReset"
            >重置密码</el-button
          >
        </template>
      </el-dialog>
    </div>
  </div>
</template>

<script setup lang="ts">
import { nextTick, onMounted, onUnmounted, ref } from 'vue';
import { storeToRefs } from 'pinia';
import { useRouter, useRoute } from 'vue-router';
import { type InputInstance, ElMessage } from 'element-plus';
import { useAuthStore } from '@/stores/auth';
import { useBrandStore } from '@/stores/brand';
import { api } from '@/api/client';
import { ENABLE_TEST_TOOLS } from '@/config/feature-flags';
import { safeRedirectPath } from '@/utils/safe-redirect';
import { resolveHomePath } from '@/composables/useNavAccess';
import { findNavByPath } from '@/config/menu';
import bgVendingNight from '@/assets/bg-vending-night.jpg';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';

const brandStore = useBrandStore();
const { brand, markChar } = storeToRefs(brandStore);

/** 登录页动态背景粒子：固定参数，避免每次渲染随机跳动。 */
const particles = Array.from({ length: 16 }, (_, i) => {
  const left = ((i * 6.3 + 2) % 100).toFixed(1);
  const size = 3 + (i % 3) * 2;
  const delay = ((i * 1.37) % 14).toFixed(1);
  const duration = (10 + (i % 6) * 2).toFixed(1);
  return {
    left,
    style: {
      left: `${left}%`,
      width: `${size}px`,
      height: `${size}px`,
      animationDelay: `${delay}s`,
      animationDuration: `${duration}s`
    }
  };
});

const phone = ref(localStorage.getItem('admin_phone') || (ENABLE_TEST_TOOLS ? '13900000001' : ''));

/**
 * 记住账号（MA-020，2026-11-01 审计订正）：应用侧**不再保存登录口令**。
 *
 * 原实现（2026-10-22 拍板「两勾选合并为一个」时沿用）把口令 `btoa` 后写进
 * `localStorage.admin_password`，注释自认「便利性混淆，非安全边界」——但这是管提现、
 * 分账、改价的资金后台：base64 一步可还原，任何 admin 源上的 XSS、任何有 storage 权限的
 * 浏览器扩展、任何能开 devtools 的人都能拿走明文口令并重放登录；且只有「取消勾选」才清，
 * 默认勾选的用户登出后口令仍留机。那次拍板的主题是「两个勾选合并成一个」，并未评估凭据留存面，
 * 故此处按审计推荐档 B 收口：勾选只记手机号，口令交给浏览器密码管理器（体验等价，凭据进 OS 级保管）。
 *
 * 兼容：`admin_password` 键在挂载时与登出时**无条件删除**（清历史明文），开关键
 * `admin_remember_password` 不再读也不写，留着不影响任何判据。
 */
const PW_STORE_KEY = 'admin_password';
const PW_FLAG_KEY = 'admin_remember_password';
const rememberCredentials = ref(localStorage.getItem('admin_remember_phone') !== '0');
/**
 * A-1：不做演示口令预填。
 * 原实现用 `ENABLE_TEST_TOOLS || isDemoPhone(phone.value)` 决定是否预填演示口令——只把门控关了一半：
 * isDemoPhone 只看 localStorage.admin_phone（开发期写过一次就永久留存），
 * 于是生产构建同样会预填口令，等于内置一个可用口令的资金后台入口。
 * 现在一律留空（靠浏览器密码管理器）；内置账号只存在于后端 seed。
 * MA-020 追加：连「用户自己勾过记住密码」这条历史路径也一并关掉（见上方注释），口令框恒初始为空。
 */
const password = ref('');
const captchaCode = ref('');
const captchaId = ref('');
const captchaImage = ref('');
const captchaLoading = ref(false);
const loading = ref(false);
const err = ref('');
const twoFactorStep = ref(false);
const twoFactorCode = ref('');
const usingRecovery = ref(false);

/** 首登强制改密步骤：临时密码登录后进入，改密成功后登出再用新密码登录。 */
const mustChangeStep = ref(false);
const newPwd = ref('');
const confirmPwd = ref('');
const mcErr = ref('');
const mcLoading = ref(false);
const newPwdInput = ref<InputInstance | null>(null);

/**
 * 忘记密码（仅短信验证码）：后端 /auth/admin-password-reset 早已存在，
 * 但登录页一直没有入口，超管忘记密码只能手工调接口。这里只暴露既有能力，不新增后端规则。
 */
const resetVisible = ref(false);
const resetPhone = ref('');
const resetSmsCode = ref('');
const resetNewPassword = ref('');
const resetConfirmPassword = ref('');
const resetErr = ref('');
const resetSending = ref(false);
const resetSubmitting = ref(false);
const resetCountdown = ref(0);
let resetTimer: number | null = null;
const phoneInput = ref<InputInstance | null>(null);
const passwordInput = ref<InputInstance | null>(null);
const captchaInput = ref<InputInstance | null>(null);
const auth = useAuthStore();
const router = useRouter();
const route = useRoute();

let caretFixTimers: number[] = [];
/** 承载原生监听的卡片容器（稳定存在，不随 2FA 分支重建）。 */
const cardEl = ref<HTMLElement | null>(null);
let boundCard: HTMLElement | null = null;

/** 兜底轮询：自动填充可能不派发任何事件，见 startCaretWatch 注释。 */
let caretWatchTimer: number | null = null;
let caretWatchTicks = 0;
const CARET_WATCH_INTERVAL_MS = 400;
/** 0.4s × 15 ≈ 6s，覆盖浏览器自动填充任意晚到的时序；只在登录页停留期间跑。 */
const CARET_WATCH_MAX_TICKS = 15;

/**
 * 用户一旦自己定位过密码框（指针点击 / 键盘移动），就**永久**退出自动 caret 补偿。
 * 语义分界：程序化填入（自动填充、自动聚焦）⇒ 光标落到末尾；用户亲手指定的位置 ⇒ 一律不抢。
 * 缺了这一条，用户点击框中部想改一个字时会被强行弹到末尾。
 */
let caretAssistStopped = false;

function clearCaretFixTimers() {
  for (const id of caretFixTimers) window.clearTimeout(id);
  caretFixTimers = [];
}

function stopCaretWatch() {
  if (caretWatchTimer !== null) {
    window.clearInterval(caretWatchTimer);
    caretWatchTimer = null;
  }
}

function stopCaretAssist() {
  if (caretAssistStopped) return;
  caretAssistStopped = true;
  clearCaretFixTimers();
  stopCaretWatch();
}

const isPasswordInput = (t: EventTarget | null): t is HTMLInputElement =>
  t instanceof HTMLInputElement && t.type === 'password';

/**
 * CSS 早就埋了自动填充钩子（`input:-webkit-autofill { animation-name: onAutoFillStart }`，注释还写着
 * 「便于 JS 在自动填充后把光标挪到末尾」），但**从来没有 JS 监听它**——钩子埋了、线没接。
 * 浏览器静默填值不派发 input 事件，这个动画是唯一可靠的「值刚被填进来」信号。
 */
function onCardAutofill(e: AnimationEvent) {
  if (e.animationName !== 'onAutoFillStart' || !isPasswordInput(e.target)) return;
  placePasswordCaretAtEnd();
}

function onCardPointerDown(e: Event) {
  if (isPasswordInput(e.target)) stopCaretAssist();
}

function onCardKeydown(e: Event) {
  if (isPasswordInput(e.target)) stopCaretAssist();
}

function bindCardAssist() {
  const card = cardEl.value;
  if (!card || boundCard === card) return;
  boundCard = card;
  card.addEventListener('pointerdown', onCardPointerDown, { passive: true });
  card.addEventListener('keydown', onCardKeydown);
  // animationstart 冒泡，故挂容器即可覆盖 v-if 重建出来的密码框
  card.addEventListener('animationstart', onCardAutofill);
}

/**
 * 静默兜底。实测（.tmp/probe/login-caret-timing.mjs）：
 * 自动填充若**不派发 input 事件**且晚于挂载期那次固定轮询窗口到达，caret 会永久停在开头
 * （t≥800ms 的全部样本 NOT_CURED）——正是用户截图所见。
 * 这里用低频轮询补上，判据收得很紧：有值 + 仍聚焦 + caret 恰在 0 + 用户未接管。命中一次即停表。
 */
function startCaretWatch() {
  stopCaretWatch();
  caretWatchTicks = 0;
  const tick = () => {
    if (caretAssistStopped || caretWatchTicks >= CARET_WATCH_MAX_TICKS) {
      stopCaretWatch();
      return;
    }
    caretWatchTicks += 1;
    const el = nativeOf(passwordInput.value);
    if (!el?.value || document.activeElement !== el) return;
    if (el.selectionStart !== 0 || el.selectionEnd !== 0) return;
    placePasswordCaretAtEnd();
    stopCaretWatch();
  };
  caretWatchTimer = window.setInterval(tick, CARET_WATCH_INTERVAL_MS);
  tick();
}

onUnmounted(() => {
  clearCaretFixTimers();
  stopCaretWatch();
  clearResetTimer();
  if (boundCard) {
    boundCard.removeEventListener('pointerdown', onCardPointerDown);
    boundCard.removeEventListener('keydown', onCardKeydown);
    boundCard.removeEventListener('animationstart', onCardAutofill);
    boundCard = null;
  }
});

function nativeOf(input: InputInstance | null | undefined): HTMLInputElement | null {
  const el = input?.input;
  return el instanceof HTMLInputElement ? el : null;
}

/**
 * 保留 type=password 以便浏览器自动填充密码。
 * 填充后可视光标常停在开头：清空再写回 + setSelectionRange 推到末尾。
 * 用户已自行定位过（caretAssistStopped）时直接让位，不再干预。
 */
function placePasswordCaretAtEnd() {
  if (caretAssistStopped) return;
  const el = nativeOf(passwordInput.value);
  if (!el?.value) return;
  const apply = () => {
    if (!el.isConnected || !el.value) return;
    if (password.value !== el.value) password.value = el.value;
    const v = el.value;
    try {
      el.value = '';
      el.value = v;
      if (document.activeElement === el) el.focus({ preventScroll: true });
      el.setSelectionRange(v.length, v.length);
    } catch {
      try {
        el.selectionStart = v.length;
        el.selectionEnd = v.length;
      } catch {
        /* ignore */
      }
    }
  };
  apply();
  for (const ms of [0, 16, 50, 100, 200, 400]) {
    caretFixTimers.push(window.setTimeout(apply, ms));
  }
}

function focusField(input: InputInstance | null | undefined) {
  input?.focus?.();
}

function focusPassword() {
  focusField(passwordInput.value);
  void nextTick(() => placePasswordCaretAtEnd());
}

function onPasswordFocus() {
  if (nativeOf(passwordInput.value)?.value) placePasswordCaretAtEnd();
}

function onPasswordInput() {
  err.value = '';
  const el = nativeOf(passwordInput.value);
  if (el && el.value.length >= 4 && el.selectionStart === 0 && el.selectionEnd === 0) {
    placePasswordCaretAtEnd();
  }
}

function onPhoneInput() {
  phone.value = phone.value.replaceAll(/\D/g, '');
  err.value = '';
}

function focusCaptcha() {
  captchaInput.value?.focus?.();
}

function applyLoginAutofocus() {
  if (!phone.value) {
    focusField(phoneInput.value);
    return;
  }
  focusPassword();
}

async function loadCaptcha() {
  captchaLoading.value = true;
  try {
    const data = await api.fetchCaptcha();
    captchaId.value = data.captchaId;
    captchaImage.value = data.imageBase64;
    captchaCode.value = '';
  } catch (e) {
    err.value = e instanceof Error ? e.message : '验证码加载失败';
  } finally {
    captchaLoading.value = false;
  }
}

function clearResetTimer() {
  if (resetTimer !== null) {
    window.clearInterval(resetTimer);
    resetTimer = null;
  }
}

function startResetCountdown() {
  clearResetTimer();
  resetCountdown.value = 60;
  resetTimer = window.setInterval(() => {
    resetCountdown.value -= 1;
    if (resetCountdown.value <= 0) clearResetTimer();
  }, 1000);
}

function openReset() {
  resetErr.value = '';
  resetPhone.value = phone.value;
  resetSmsCode.value = '';
  resetNewPassword.value = '';
  resetConfirmPassword.value = '';
  resetVisible.value = true;
}

function onResetPhoneInput() {
  resetPhone.value = resetPhone.value.replaceAll(/\D/g, '');
  resetErr.value = '';
}

async function onSendSms() {
  resetErr.value = '';
  const target = resetPhone.value.trim();
  if (!/^1\d{10}$/.test(target)) {
    resetErr.value = '请输入正确的11位手机号';
    return;
  }
  resetSending.value = true;
  try {
    await api.sendAdminSmsCode(target);
    ElMessage.success('短信验证码已发送');
    resetSmsCode.value = '';
    startResetCountdown();
  } catch (e) {
    resetErr.value = e instanceof Error ? e.message : '验证码发送失败';
  } finally {
    resetSending.value = false;
  }
}

async function onSubmitReset() {
  // 同 onSubmit：回车可能同时触发 keyup 与表单 submit，在途早退防双提交
  if (resetSubmitting.value) return;
  resetErr.value = '';
  const target = resetPhone.value.trim();
  if (!/^1\d{10}$/.test(target)) {
    resetErr.value = '请输入正确的11位手机号';
    return;
  }
  if (!resetSmsCode.value.trim()) {
    resetErr.value = '请输入短信验证码';
    return;
  }
  if (!/^(?=.*[A-Za-z])(?=.*\d).{6,64}$/.test(resetNewPassword.value)) {
    resetErr.value = '新密码须6-64位且同时包含字母和数字';
    return;
  }
  if (resetNewPassword.value !== resetConfirmPassword.value) {
    resetErr.value = '两次输入的新密码不一致';
    return;
  }
  resetSubmitting.value = true;
  try {
    await api.resetAdminPassword({
      phoneNumber: target,
      smsCode: resetSmsCode.value.trim(),
      newPassword: resetNewPassword.value
    });
    ElMessage.success('密码已重置，请用新密码登录');
    resetVisible.value = false;
    phone.value = target;
    password.value = '';
    localStorage.removeItem(PW_STORE_KEY);
    await loadCaptcha();
    await nextTick();
    focusPassword();
  } catch (e) {
    resetErr.value = e instanceof Error ? e.message : '重置密码失败';
  } finally {
    resetSubmitting.value = false;
  }
}

function onResetClosed() {
  clearResetTimer();
  resetCountdown.value = 0;
  resetSmsCode.value = '';
  resetNewPassword.value = '';
  resetConfirmPassword.value = '';
  resetErr.value = '';
}

onMounted(async () => {
  // MA-020：打开登录页即抹掉历史版本存的口令（不依赖用户是否登出/是否改勾选）
  localStorage.removeItem(PW_STORE_KEY);
  localStorage.removeItem(PW_FLAG_KEY);
  void brandStore.load();
  await loadCaptcha();
  await nextTick();
  applyLoginAutofocus();
  // 自动填充可能晚于挂载、且不一定派发任何事件：靠「自动填充动画 + 低频轮询」兜底，
  // 两者都在用户接管密码框（caretAssistStopped）或超窗后自动退出。
  bindCardAssist();
  startCaretWatch();
});

async function finishLogin(normalizedPhone: string) {
  // MA-020：只记手机号；`admin_password` 无论勾没勾都删（清掉历史版本留下的可逆明文）
  if (rememberCredentials.value) {
    localStorage.setItem('admin_remember_phone', '1');
    localStorage.setItem('admin_phone', normalizedPhone);
  } else {
    localStorage.removeItem('admin_phone');
    localStorage.setItem('admin_remember_phone', '0');
  }
  localStorage.removeItem(PW_STORE_KEY);
  localStorage.removeItem(PW_FLAG_KEY);
  const home = resolveHomePath(auth);
  const requested = safeRedirectPath(route.query.redirect, home);
  const nav = findNavByPath(requested);
  const ok = !nav?.perm || auth.canAccessNav(nav);
  router.replace(ok ? requested : home);
}

async function onSubmit() {
  // 🔴 验证码框同时绑了 @keyup.enter 与表单 submit ⇒ 回车会双提交；
  // 图形验证码是一次性的（getAndDelete），第二次必 400 并污染错误提示。在途直接早退。
  if (loading.value) return;
  const normalizedPhone = phone.value.trim();
  if (!/^1\d{10}$/.test(normalizedPhone)) {
    err.value = '请输入正确的11位手机号';
    return;
  }
  if (!password.value) {
    err.value = '请输入登录密码';
    return;
  }
  if (!captchaCode.value.trim()) {
    err.value = '请输入图形验证码';
    return;
  }
  if (!captchaId.value) {
    err.value = '验证码未加载，请点击刷新';
    await loadCaptcha();
    return;
  }
  loading.value = true;
  err.value = '';
  try {
    const result = await auth.login(normalizedPhone, password.value, {
      captchaId: captchaId.value,
      captchaCode: captchaCode.value.trim()
    });
    if (result?.twoFactorRequired) {
      twoFactorStep.value = true;
      twoFactorCode.value = '';
      usingRecovery.value = false;
      return;
    }
    if (result?.mustChangePassword) {
      enterMustChangeStep();
      return;
    }
    await finishLogin(normalizedPhone);
  } catch (e) {
    err.value = e instanceof Error ? e.message : '登录失败';
    await loadCaptcha();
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
  twoFactorStep.value = false;
  twoFactorCode.value = '';
  usingRecovery.value = false;
  err.value = '';
  // 返回即放弃本次 challenge，不留 sessionStorage 供后续误用
  auth.cancelTwoFactor();
}

async function onSubmitTwoFactor() {
  if (loading.value) return;
  const code = twoFactorCode.value.replace(/\s/g, '');
  if (!code) {
    err.value = usingRecovery.value ? '请输入后备码' : '请输入动态码';
    return;
  }
  loading.value = true;
  err.value = '';
  try {
    const r = await auth.completeTwoFactor(code, usingRecovery.value);
    if (r?.mustChangePassword) {
      twoFactorStep.value = false;
      enterMustChangeStep();
      return;
    }
    await finishLogin(phone.value.trim());
  } catch (e) {
    err.value = e instanceof Error ? e.message : '验证失败';
    twoFactorCode.value = '';
  } finally {
    loading.value = false;
  }
}

function enterMustChangeStep() {
  mustChangeStep.value = true;
  newPwd.value = '';
  confirmPwd.value = '';
  mcErr.value = '';
  void nextTick(() => newPwdInput.value?.focus?.());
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
  mcLoading.value = true;
  mcErr.value = '';
  try {
    // old = 刚登录用的临时密码；改密走白名单端点，成功后登出用新密码重登拿干净 token
    await auth.changeMyPassword(password.value, newPwd.value);
    await auth.logout();
    mustChangeStep.value = false;
    password.value = '';
    newPwd.value = '';
    confirmPwd.value = '';
    err.value = '';
    ElMessage.success('密码已修改，请使用新密码登录');
    await loadCaptcha();
    await nextTick();
    focusPassword();
  } catch (e) {
    mcErr.value = e instanceof Error ? e.message : '修改失败，请重试';
  } finally {
    mcLoading.value = false;
  }
}
</script>

<style scoped>
.login-page {
  position: relative;
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  overflow: hidden;
  padding: var(--space-6);
}
.login-bg {
  position: absolute;
  inset: 0;
  z-index: 0;
  overflow: hidden;
  background-color: #082f34;
  background-position: center;
  background-size: cover;
  animation: bgKenBurns 28s ease-in-out infinite alternate;
}
@keyframes bgKenBurns {
  from {
    transform: scale(1) translate(0, 0);
  }
  to {
    transform: scale(1.08) translate(-1.2%, -1%);
  }
}
.login-bg-fx {
  position: absolute;
  inset: 0;
  z-index: 1;
  overflow: hidden;
  pointer-events: none;
}
.fx-grid {
  position: absolute;
  inset: -40%;
  background-image:
    linear-gradient(rgba(94, 234, 212, 0.055) 1px, transparent 1px),
    linear-gradient(90deg, rgba(94, 234, 212, 0.055) 1px, transparent 1px);
  background-size: 52px 52px;
  animation: gridDrift 24s linear infinite;
  -webkit-mask-image: radial-gradient(ellipse 78% 72% at 50% 36%, #000 32%, transparent 80%);
  mask-image: radial-gradient(ellipse 78% 72% at 50% 36%, #000 32%, transparent 80%);
}
.fx-scan {
  position: absolute;
  left: 0;
  right: 0;
  height: 2px;
  background: linear-gradient(90deg, transparent, rgba(45, 212, 191, 0.55), transparent);
  box-shadow: 0 0 24px rgba(15, 118, 110, 0.35);
  animation: scanLine 7s linear infinite;
  opacity: 0.7;
}
.fx-particle {
  position: absolute;
  bottom: -14px;
  border-radius: 50%;
  background: rgba(94, 234, 212, 0.6);
  box-shadow: 0 0 10px rgba(45, 212, 191, 0.55);
  animation-name: particleRise;
  animation-timing-function: linear;
  animation-iteration-count: infinite;
}
.login-overlay {
  position: absolute;
  inset: 0;
  z-index: 2;
  background: linear-gradient(
    160deg,
    rgba(4, 25, 30, 0.4) 0%,
    rgba(6, 36, 43, 0.22) 46%,
    rgba(3, 20, 25, 0.5) 100%
  );
}
@keyframes gridDrift {
  from {
    transform: translate(0, 0);
  }
  to {
    transform: translate(48px, 48px);
  }
}
@keyframes particleRise {
  0% {
    transform: translate(0, 0);
    opacity: 0;
  }
  12% {
    opacity: 0.85;
  }
  85% {
    opacity: 0.5;
  }
  100% {
    transform: translate(28px, -108vh);
    opacity: 0;
  }
}
@keyframes scanLine {
  0% {
    top: -2%;
    opacity: 0;
  }
  8% {
    opacity: 0.7;
  }
  92% {
    opacity: 0.7;
  }
  100% {
    top: 102%;
    opacity: 0;
  }
}
@media (prefers-reduced-motion: reduce) {
  .fx-grid,
  .fx-scan,
  .fx-particle,
  .login-bg {
    animation: none;
  }
}
.login-card {
  position: relative;
  z-index: 3;
  width: 100%;
  max-width: 400px;
  padding: 36px var(--space-7) 28px;
  border-radius: 16px;
  border: 1px solid rgba(148, 210, 198, 0.22);
  /* 扁平实心卡：去掉玻璃模糊，与两端小程序登录一致（R3-A01） */
  background: rgba(8, 24, 30, 0.82);
  backdrop-filter: none;
  box-shadow:
    0 24px 64px rgba(2, 10, 14, 0.38),
    inset 0 1px 0 rgba(255, 255, 255, 0.08);
}
.login-card:focus {
  outline: none;
}
.login-card:focus-visible {
  outline: 2px solid #5eead4;
  outline-offset: 3px;
}
.card-header {
  margin-bottom: 28px;
  text-align: center;
}
.brand-mark {
  width: 48px;
  height: 48px;
  margin: 0 auto 14px;
  border-radius: 12px;
  display: grid;
  place-items: center;
  font-size: var(--admin-font-size-display-md);
  font-weight: 700;
  color: #ecfeff;
  background: linear-gradient(145deg, #14b8a6, var(--app-primary, #0f766e));
  box-shadow: 0 10px 24px rgba(15, 118, 110, 0.35);
  overflow: hidden;
}
.brand-mark--img {
  padding: 0;
  background: rgba(8, 24, 30, 0.35);
}
.brand-mark--img img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}
.card-header h1 {
  margin: 0 0 6px;
  font-size: 1.75rem;
  font-weight: 700;
  color: #ecfeff;
  letter-spacing: 0.02em;
  text-shadow: 0 2px 18px rgba(2, 10, 14, 0.75);
}
.sub {
  color: rgba(207, 250, 254, 0.72);
  margin: 0;
  font-size: 0.95rem;
  text-shadow: 0 1px 10px rgba(2, 10, 14, 0.7);
}
.login-card :deep(.el-form-item) {
  margin-bottom: var(--space-5);
}
.login-card :deep(.el-form-item__label) {
  font-weight: 500;
  color: rgba(204, 251, 241, 0.88);
  padding-bottom: 6px;
  line-height: 1.4;
  text-shadow: 0 1px 8px rgba(2, 10, 14, 0.65);
}
.login-card :deep(.el-input__wrapper) {
  border-radius: 10px;
  background: rgba(8, 24, 30, 0.42);
  box-shadow: 0 0 0 1px rgba(148, 210, 198, 0.26) inset;
  padding: var(--space-1) var(--space-3);
  backdrop-filter: none;
}
.login-card :deep(.el-input__inner) {
  color: #f0fdfa;
  /* 覆盖 Chrome 自动填充浅色底，否则会露出浅蓝块盖住输入 wrapper */
  background-color: transparent !important;
  box-shadow: none !important;
  -webkit-text-fill-color: #f0fdfa;
  caret-color: #f0fdfa;
  transition: background-color 99999s ease-out;
}
.login-card :deep(.el-input__inner:-webkit-autofill),
.login-card :deep(.el-input__inner:-webkit-autofill:hover),
.login-card :deep(.el-input__inner:-webkit-autofill:focus),
.login-card :deep(input.el-input__inner:-webkit-autofill) {
  -webkit-text-fill-color: #f0fdfa !important;
  caret-color: #f0fdfa;
  /* 用极大 inset shadow 盖住浏览器默认 autofill 底色 */
  box-shadow: 0 0 0 1000px rgba(8, 24, 30, 0.42) inset !important;
  transition: background-color 99999s ease-out;
  /* 触发 animationstart，便于 JS 在自动填充后把光标挪到末尾 */
  animation-name: onAutoFillStart;
  animation-duration: 0.001s;
}
@keyframes onAutoFillStart {
  from {
    opacity: 0.99;
  }
  to {
    opacity: 1;
  }
}
.login-card :deep(.el-input__inner::placeholder) {
  color: rgba(148, 210, 198, 0.55);
  -webkit-text-fill-color: rgba(148, 210, 198, 0.55);
}
.login-card :deep(.el-input__wrapper:hover) {
  box-shadow: 0 0 0 1px rgba(94, 234, 212, 0.42) inset;
}
.login-card :deep(.el-input__wrapper.is-focus) {
  box-shadow: 0 0 0 2px rgba(45, 212, 191, 0.5) inset;
}
.login-card :deep(.el-input__password) {
  color: rgba(148, 210, 198, 0.72);
}
.submit-btn {
  width: 100%;
  height: 44px;
  margin-top: var(--space-2);
  border-radius: 10px;
  font-size: 1rem;
  font-weight: 600;
}
.captcha-row {
  display: flex;
  gap: 10px;
  width: 100%;
  align-items: stretch;
}
.captcha-row .el-input {
  flex: 1;
}
.captcha-img-btn {
  flex: 0 0 120px;
  height: 40px;
  padding: 0;
  border: 1px solid rgba(148, 210, 198, 0.3);
  border-radius: 10px;
  background: rgba(8, 24, 30, 0.42);
  cursor: pointer;
  overflow: hidden;
  color: rgba(207, 250, 254, 0.8);
  font-size: var(--admin-font-size-sm);
  backdrop-filter: none;
}
.captcha-img-btn:disabled {
  opacity: 0.7;
  cursor: wait;
}
.captcha-img-btn img {
  width: 100%;
  height: 100%;
  object-fit: cover;
  display: block;
}
.err {
  color: #ef4444;
  margin: var(--space-3) 0 0;
  text-align: center;
  font-size: 0.875rem;
}
.twofa-head {
  margin-bottom: var(--space-1);
}
.twofa-title {
  margin: 0;
  font-size: var(--admin-font-size-display-sm);
  font-weight: 700;
  color: #f8fafc;
}
.twofa-sub {
  margin: 6px 0 0;
  font-size: var(--admin-font-size-table);
  color: #cbd5e1;
  line-height: 1.5;
}
.twofa-extras {
  display: flex;
  flex-wrap: wrap;
  gap: var(--space-3);
  margin-top: 10px;
}
.login-extras {
  display: flex;
  align-items: center;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: var(--space-1) var(--space-3);
  margin-top: var(--space-3);
  color: rgba(207, 250, 254, 0.72);
  text-shadow: 0 1px 8px rgba(2, 10, 14, 0.6);
  --el-color-primary: var(--app-primary, #0f766e);
  --el-color-primary-light-3: #5aa89e;
  --el-color-primary-light-5: #9dcfc7;
  --el-color-primary-light-7: #d3ece6;
  --el-color-primary-light-8: #e6f5f1;
  --el-color-primary-light-9: #f2faf8;
  --el-color-primary-dark-2: #0b5c55;
}
.login-extras :deep(.el-checkbox__label) {
  color: rgba(204, 251, 241, 0.82);
  font-size: var(--admin-font-size-table);
}
.remember-group {
  display: flex;
  align-items: center;
  gap: 14px;
  min-width: 0;
}
.link-btn {
  border: none;
  background: transparent;
  color: #5eead4;
  font-size: var(--admin-font-size-table);
  cursor: pointer;
  padding: 2px var(--space-1);
}
.link-btn:hover,
.link-btn:focus-visible {
  color: #99f6e4;
  outline: none;
  text-decoration: underline;
}
.reset-tip {
  margin: 0 0 var(--space-4);
  font-size: var(--admin-font-size-table);
  line-height: 1.5;
  color: #64748b;
}
/* 忘记密码弹窗与登录页同色系（深青绿渐变玻璃卡），append-to-body 后需全局选择器命中 */
:global(.login-reset-dialog) {
  --el-dialog-bg-color: var(--login-dialog-bg-color);
  --el-text-color-primary: var(--login-dialog-title);
  --el-text-color-regular: var(--login-dialog-text);
  border: 1px solid var(--login-dialog-border);
  border-radius: 18px;
  background: var(--login-dialog-bg);
  backdrop-filter: blur(14px);
  box-shadow: var(--login-dialog-shadow), var(--login-dialog-highlight);
}
:global(.login-reset-dialog .el-dialog__header) {
  padding-bottom: var(--admin-space-md);
  border-bottom: 1px solid var(--login-dialog-border-soft);
}
:global(.login-reset-dialog .el-dialog__title) {
  color: var(--login-dialog-title);
  font-size: 17px;
  font-weight: 700;
  letter-spacing: 0.02em;
}
:global(.login-reset-dialog .el-dialog__headerbtn) {
  width: 28px;
  height: 28px;
  border-radius: 8px;
  transition: background-color 0.15s ease;
}
:global(.login-reset-dialog .el-dialog__headerbtn .el-dialog__close) {
  color: var(--login-dialog-muted);
}
:global(.login-reset-dialog .el-dialog__headerbtn:hover) {
  background: var(--login-dialog-close-hover-bg);
}
:global(.login-reset-dialog .el-dialog__headerbtn:hover .el-dialog__close) {
  color: var(--login-dialog-title);
}
:global(.login-reset-dialog .el-form-item__label) {
  color: var(--login-dialog-text);
  font-weight: 500;
  padding-bottom: var(--space-1);
}
:global(.login-reset-dialog .el-input__wrapper) {
  background: var(--login-dialog-input-bg);
  box-shadow: 0 0 0 1px var(--login-dialog-input-border) inset;
  border-radius: 10px;
  transition:
    box-shadow 0.15s ease,
    background-color 0.15s ease;
}
:global(.login-reset-dialog .el-input__wrapper:hover) {
  background: var(--login-dialog-input-hover-bg);
  box-shadow: 0 0 0 1px var(--login-dialog-input-border-strong) inset;
}
:global(.login-reset-dialog .el-input__wrapper.is-focus) {
  background: var(--login-dialog-input-hover-bg);
  box-shadow:
    0 0 0 1px var(--login-dialog-input-border-strong) inset,
    var(--login-dialog-input-glow);
}
:global(.login-reset-dialog .el-input.is-disabled .el-input__wrapper) {
  background: var(--login-dialog-input-bg);
  box-shadow: 0 0 0 1px var(--login-dialog-input-border) inset;
}
:global(.login-reset-dialog .el-input__inner) {
  color: var(--login-dialog-input-text);
  -webkit-text-fill-color: var(--login-dialog-input-text);
}
:global(.login-reset-dialog .el-input.is-disabled .el-input__inner) {
  color: var(--login-dialog-muted);
  -webkit-text-fill-color: var(--login-dialog-muted);
}
:global(.login-reset-dialog .el-input__inner::placeholder) {
  color: var(--login-dialog-placeholder);
  -webkit-text-fill-color: var(--login-dialog-placeholder);
}
:global(.login-reset-dialog .el-dialog__footer) {
  border-top: 1px solid var(--login-dialog-border-soft);
  padding-top: var(--space-4);
}
:global(.login-reset-dialog .el-button:not(.el-button--primary)) {
  --el-button-bg-color: transparent;
  --el-button-border-color: var(--login-dialog-input-border);
  --el-button-text-color: var(--login-dialog-text);
  --el-button-hover-bg-color: var(--login-dialog-input-hover-bg);
  --el-button-hover-border-color: var(--login-dialog-input-border-strong);
  --el-button-hover-text-color: var(--login-dialog-title);
  background: transparent;
  border-color: var(--login-dialog-input-border);
  color: var(--login-dialog-text);
}
:global(.login-reset-dialog .el-button:not(.el-button--primary):hover),
:global(.login-reset-dialog .el-button:not(.el-button--primary):focus-visible) {
  background: var(--login-dialog-input-hover-bg);
  border-color: var(--login-dialog-input-border-strong);
  color: var(--login-dialog-title);
}
:global(.login-reset-dialog .captcha-row .el-button) {
  background: var(--login-dialog-accent-bg);
  border-color: var(--login-dialog-accent-border);
  color: var(--login-dialog-accent);
  font-weight: 600;
}
:global(.login-reset-dialog .captcha-row .el-button:hover),
:global(.login-reset-dialog .captcha-row .el-button:focus-visible) {
  background: var(--login-dialog-accent-bg-hover);
  border-color: var(--login-dialog-accent-border);
  color: var(--login-dialog-title);
}
:global(.login-reset-dialog .el-button:not(.el-button--primary):disabled),
:global(.login-reset-dialog .el-button:not(.el-button--primary).is-disabled) {
  background: var(--login-dialog-input-bg);
  border-color: var(--login-dialog-input-border);
  color: var(--login-dialog-muted);
}
:global(.login-reset-dialog .el-dialog__footer .el-button--primary) {
  background: var(--login-dialog-primary-bg);
  border-color: transparent;
  color: var(--login-dialog-primary-text);
  font-weight: 600;
  box-shadow: var(--login-dialog-primary-shadow);
}
:global(.login-reset-dialog .el-dialog__footer .el-button--primary:hover),
:global(.login-reset-dialog .el-dialog__footer .el-button--primary:focus-visible) {
  filter: brightness(1.08);
}
:global(.login-reset-dialog .el-dialog__footer .el-button--primary:disabled),
:global(.login-reset-dialog .el-dialog__footer .el-button--primary.is-disabled) {
  opacity: 0.65;
}
:global(.login-reset-dialog .reset-tip) {
  color: var(--login-dialog-tip);
  font-size: 13px;
}
.hint {
  color: rgba(207, 250, 254, 0.6);
  font-size: 0.8rem;
  margin: var(--space-5) 0 0;
  text-align: center;
}
</style>
