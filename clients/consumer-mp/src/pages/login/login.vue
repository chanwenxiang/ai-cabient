<template>
  <view class="login-wrap" :class="{ 'phone-open': showPhoneForm }">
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
    <view class="login-content" :style="loginPadStyle">
      <view class="hero">
        <text class="brand">AI开门柜</text>
        <text class="tagline">扫码开门 · 拿了就走</text>
        <view class="badge">
          <text class="badge-icon">✓</text>
          <text class="badge-text">关门自动结算</text>
        </view>
      </view>

      <view class="form-card">
        <text class="title">登录后继续</text>
        <text class="subtitle">{{ authSubtitle }}</text>

        <!--
          微信一键登录（CB-040 待补编号；企业主体解锁能力前置就绪）：
          原生 button open-type=getPhoneNumber —— 授权后 e.detail.code 即手机号授权码，
          随 wx.login 的 code 一并 POST /auth/wx-login（phoneCode 字段，服务端
          getuserphonenumber 服务端换取，C13 不信客户端明文），首次登录即绑手机号。
          用户拒绝授权 → 回退纯微信登录（openId 通道）；非微信端/H5 走原 .btn-wx 视图。
          🔴 仅企业主体小程序可用：小程序注册审核通过后无需改代码，直接生效。
          2026-10-21 隐私合规：open-type 耦合 agreePrivacyAuthorization（官方指南 §2 推荐写法）——
          未同步同意隐私协议的用户点此按钮即弹「勾选隐私协议 + 授权手机号」耦合窗，一次点击同时
          完成两件事；已同步用户行为不变。无需 bindagreeprivacyauthorization 额外处理。
        -->
        <!-- 微信专属 open-type 条件编译隔离：不得进支付宝 axml（运行时 v-if 裁不掉属性） -->
        <!-- #ifdef MP-WEIXIN -->
        <button
          class="btn-wx btn-wx--native"
          :class="{ disabled: loading }"
          data-testid="login-wx"
          open-type="getPhoneNumber|agreePrivacyAuthorization"
          :disabled="loading"
          @getphonenumber="onWxPhoneLogin"
        >
          {{ loading && wxMode ? '授权中…' : wxBtnLabel }}
        </button>
        <!-- #endif -->
        <!-- #ifndef MP-WEIXIN -->
        <!-- A1：支付宝授权已确认未开通时不展示必失败的授权按钮，手机号表单已展开 -->
        <view
          v-if="!alipayAuthUnavailable"
          class="btn-wx"
          role="button"
          data-testid="login-wx"
          :class="{ disabled: loading }"
          @click="onWxLogin"
        >
          {{ loading && wxMode ? '授权中…' : wxBtnLabel }}
        </view>
        <!-- #endif -->

        <view class="divider" role="separator" aria-hidden="true">
          <view class="divider-line" />
          <view
            class="divider-toggle"
            role="button"
            :aria-expanded="showPhoneForm ? 'true' : 'false'"
            :aria-label="showPhoneForm ? '收起' : '其他方式登录'"
            data-testid="login-other-method"
            @click="showPhoneForm = !showPhoneForm"
          >
            <text class="divider-text">
              {{ showPhoneForm ? '收起' : '其他方式' }}
            </text>
          </view>
          <view class="divider-line" />
        </view>

        <view v-if="showPhoneForm">
          <view class="tabs">
            <view
              :class="['tab-item', mode === 'sms' ? 'on' : '']"
              role="tab"
              :aria-selected="mode === 'sms' ? 'true' : 'false'"
              data-testid="login-tab-sms"
              @click="mode = 'sms'"
              >验证码</view
            >
            <view
              :class="['tab-item', mode === 'password' ? 'on' : '']"
              role="tab"
              :aria-selected="mode === 'password' ? 'true' : 'false'"
              data-testid="login-tab-password"
              @click="mode = 'password'"
              >密码</view
            >
          </view>

          <view class="field">
            <text class="field-label">手机号</text>
            <input
              class="input"
              type="number"
              maxlength="11"
              :value="phone"
              aria-label="手机号"
              autocomplete="username"
              :focus="focusField === 'phone'"
              placeholder="请输入11位手机号"
              placeholder-class="ph"
              @input="phone = eventInputValue($event)"
            />
          </view>

          <view v-if="mode === 'password'" class="field field-auth">
            <text class="field-label">密码</text>
            <input
              class="input"
              password
              :value="password"
              aria-label="密码"
              autocomplete="current-password"
              :focus="focusField === 'password'"
              placeholder="请输入登录密码"
              placeholder-class="ph"
              @input="password = eventInputValue($event)"
            />
          </view>
          <!-- P2：连续登录失败后后端要求图形验证码（拦撞库），仅在密码模式按需出现 -->
          <view v-if="mode === 'password' && captchaRequired" class="field field-auth">
            <text class="field-label">图形验证码</text>
            <view class="row">
              <input
                class="input flex"
                maxlength="8"
                :value="captchaCode"
                aria-label="图形验证码"
                autocomplete="one-time-code"
                :focus="focusField === 'captcha'"
                placeholder="图形验证码"
                placeholder-class="ph"
                @input="captchaCode = eventInputValue($event)"
              />
              <view
                class="btn-captcha"
                role="button"
                aria-label="刷新图形验证码"
                @click="loadCaptcha"
              >
                <image
                  v-if="captchaImage"
                  class="captcha-img"
                  :src="captchaImage"
                  mode="aspectFit"
                />
                <text v-else class="captcha-placeholder">{{
                  captchaLoading ? UI_COPY.loading : '点击获取'
                }}</text>
              </view>
            </view>
          </view>
          <!--
            2026-10-22 修复：v-else → v-else-if="mode === 'sms'"。
            原 `<template v-else>` 只排除了「密码模式且后端要求图形验证码」，
            密码模式但未触发验证码要求（captchaRequired=false）时也落进此分支，
            把短信登录的「图形验证码+短信验证码」错渲染进密码表单（真机截图实锤）。
          -->
          <template v-else-if="mode === 'sms'">
            <!-- A5：短信发码不再无条件强制图形验证码；登录失败累计达阈值
                 （后端同口径 2 次）或后端明确要求后才出现，防刷靠发码频控兜底。 -->
            <view v-if="smsCaptchaRequired" class="field field-auth">
              <text class="field-label">图形验证码</text>
              <view class="row">
                <input
                  class="input flex"
                  maxlength="8"
                  :value="captchaCode"
                  aria-label="图形验证码"
                  autocomplete="one-time-code"
                  :focus="focusField === 'captcha'"
                  placeholder="图形验证码"
                  placeholder-class="ph"
                  @input="captchaCode = eventInputValue($event)"
                />
                <view
                  class="btn-captcha"
                  role="button"
                  aria-label="刷新图形验证码"
                  @click="loadCaptcha"
                >
                  <image
                    v-if="captchaImage"
                    class="captcha-img"
                    :src="captchaImage"
                    mode="aspectFit"
                  />
                  <text v-else class="captcha-placeholder">{{
                    captchaLoading ? UI_COPY.loading : '点击获取'
                  }}</text>
                </view>
              </view>
            </view>
            <view class="field field-auth">
              <text class="field-label">验证码</text>
              <view class="row">
                <input
                  class="input flex"
                  type="number"
                  maxlength="6"
                  :value="code"
                  aria-label="短信验证码"
                  autocomplete="one-time-code"
                  :focus="focusField === 'code'"
                  placeholder="请输入验证码"
                  placeholder-class="ph"
                  @input="code = eventInputValue($event)"
                />
                <view
                  role="button"
                  class="btn-code"
                  :class="{ disabled: !!codeCooldown || sendingCode }"
                  @click="onSendCode"
                >
                  {{ sendingCode ? '发送中…' : codeCooldown ? codeCooldown + 's' : '获取验证码' }}
                </view>
              </view>
            </view>
          </template>

          <view class="login-submit">
            <app-button
              data-testid="login-submit"
              size="md"
              shape="pill"
              :loading="loading && !wxMode"
              :disabled="loading"
              :label="loading && !wxMode ? '验证中…' : '验证并继续'"
              @click="onLogin"
            />
          </view>
          <!-- A-1：未注册手机号验码通过即自动建档（支付宝新用户降级路径），须明示 -->
          <text v-if="mode === 'sms'" class="dev-hint">未注册的手机号验证后将自动创建账号</text>
          <text v-if="isDev && demoHint" class="dev-hint">{{ demoHint }}</text>
        </view>

        <text v-if="err" class="err">{{ err }}</text>
        <!-- 返回用轻量文字链，不再占一整条 pill（真机截图反馈：双 pill 叠排视觉重） -->
        <view
          class="login-back"
          role="button"
          aria-label="返回"
          hover-class="login-back-hover"
          :hover-stay-time="80"
          @click="goBack"
          >返回</view
        >
        <view class="legal-row">
          <text role="button" class="legal-link" @click="goPolicy('agreement')">用户协议</text>
          <text class="legal-dot">·</text>
          <text role="button" class="legal-link" @click="goPolicy('privacy')">隐私政策</text>
          <text class="legal-dot">·</text>
          <text role="button" class="legal-link" @click="goPolicy('refund')">退款规则</text>
        </view>
      </view>
    </view>
  </view>
  <PrivacyConsentModal
    :visible="showPrivacy"
    policy-url="/pages/policy/detail?type=privacy"
    @accepted="onPrivacyAccepted"
    @declined="onPrivacyDeclined"
  />
</template>

<script setup lang="ts">
import { onLoad, onReady, onShow, onHide, onUnload } from '@dcloudio/uni-app';
import { showError, showSuccess } from '@/utils/notify';
import { computed, ref, watch } from 'vue';
import { getBelowCapsulePadPx } from '@aicabinet/shared-uni/status-bar';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import PrivacyConsentModal from '@aicabinet/shared-uni/components/privacy-consent-modal.vue';
import { usePrivacyConsentModal } from '@aicabinet/shared-uni/use-privacy-consent';
import {
  consumerPasswordLogin,
  consumerSmsLogin,
  consumerWxH5Login,
  consumerWxLogin,
  ensureConsumerAuth,
  fetchCaptcha,
  isConsumerLoggedIn,
  sendSmsCode
} from '@/utils/consumer-api';
import { loadConsumerFlags } from '@/utils/feature-flags';
import { stashTabPageIntents } from '@/utils/campaign-path';
import { eventInputValue, readDomFieldValue, readDomPassword } from '@/utils/form-bind';
import { isDevBuild, isDevBuildStatic, showDevTools } from '@/utils/runtime-flags';
import loginBgUrl from '@/static/bg-cooler.jpg';

const { showPrivacy, refreshPrivacyGate, onPrivacyAccepted, onPrivacyDeclined } =
  usePrivacyConsentModal();

const redirect = ref('/pages/index/index');
/**
 * 手机号表单默认收起（2026-10-20 真机反馈「默认应该收起，太丑」）：
 * 小程序主路径就是微信一键授权，长表单默认摊开把主按钮挤到屏下方。
 * 🔴 仅 H5 例外默认展开——H5 无法微信静默授权，收起会让用户多点一次。
 * （vue-tsc 对原始源码做类型检查，#ifdef 双声明会 TS2451——沿用 index.vue 的
 *   「声明一次 + 条件编译内赋值」惯用法）
 */
const showPhoneForm = ref(false);
// #ifdef H5
showPhoneForm.value = true;
// #endif
/** 编译期平台判定：支付宝端授权通道与按钮文案不同。 */
let isMpAlipay = false;
// #ifdef MP-ALIPAY
isMpAlipay = true;
// #endif
// 条件编译真排除：竞品品牌文案只进非支付宝产物（转义字面量已被泄漏门禁解码判红）；
// 支付宝端各使用点走 isMpAlipay 分支或本端不可达，空串兜底不冒充品牌。
let WX_LABEL = '';
// #ifndef MP-ALIPAY
WX_LABEL = '微信';
// #endif
const wxBtnLabel = computed(() => (isMpAlipay ? '支付宝授权登录' : `${WX_LABEL}授权登录`));
/**
 * A1：后端 alipayAuthLive=false（证书未配/授权未开通）时授权必失败，
 * 登录页直接展开手机号验证码降级路径并改文案，新用户不撞死胡同。
 * 配置未拉到/拉取失败时保持未知（false），不误伤已开通环境。
 */
const alipayAuthUnavailable = ref(false);
/** 平台文案：支付宝端不能出现「微信授权」字样（跨端混用会被支付宝审核驳回）。 */
const authSubtitle = computed(() =>
  isMpAlipay
    ? alipayAuthUnavailable.value
      ? '支付宝授权暂未开通，请用手机号验证码登录'
      : '支付宝授权即可开门购物；手机号仅作备用验证'
    : `${WX_LABEL}授权即可开门购物；手机号仅作备用验证`
);
const isDev = showDevTools();
// 2026-12-27 P1：demo 账号/万能码只许 dev 构建读取——用可静态折叠的 isDevBuildStatic
// （不含 String/toLowerCase 调用），生产构建 Rollup 死代码消除，连「体验账号：」模板字面量
// 也不进包；构建门禁 validate-miniapp-env 另在 production 发现非空 VITE_DEMO_* 直接失败。
const demoPhone = isDevBuildStatic ? String(import.meta.env.VITE_DEMO_PHONE || '').trim() : '';
const demoPassword = isDevBuildStatic
  ? String(import.meta.env.VITE_DEMO_PASSWORD || '').trim()
  : '';
// 演示账号主路径是短信万能码；密码页仍可选手动切。避免 H5 默认停在密码导致「获取验证码」不可见。
const mode = ref<'password' | 'sms'>('sms');
const demoHint = computed(() => {
  if (!isDevBuildStatic) return '';
  if (mode.value === 'password' && demoPhone && demoPassword) {
    return `体验账号：${demoPhone} / ${demoPassword}`;
  }
  if (mode.value === 'sms' && demoPassword) {
    return `体验验证码：先点「获取验证码」，可用 ${demoPassword}`;
  }
  return '';
});
const phone = ref(isDev && demoPhone ? demoPhone : '');
const password = ref(isDev && demoPassword ? demoPassword : '');
const code = ref('');
const captchaId = ref('');
const captchaImage = ref('');
const captchaCode = ref('');
// P2：连续登录失败后后端要求图形验证码（拦撞库）
const captchaRequired = ref(false);
// A5：短信模式图形验证码同样失败后才要求（阈值与后端 CAPTCHA_AFTER_FAILURES=2 对齐；
// 后端按手机号跨端累计，本机计数只是提前展示，后端要求时由发码错误兜底点亮）
const smsCaptchaRequired = ref(false);
const smsLoginFailures = ref(0);
const SMS_CAPTCHA_AFTER_FAILURES = 2;
const captchaLoading = ref(false);
const loading = ref(false);
const sendingCode = ref(false);
const wxMode = ref(false);
const err = ref('');
const focusField = ref('');
const codeCooldown = ref(0);
/** 验证码绑定的手机号：改号即清码+重置冷却，旧号的码不得用到新号上 */
const codePhone = ref('');
const loginPadStyle = ref({ paddingTop: getBelowCapsulePadPx(10) + 'px' });
function refreshLoginPad() {
  loginPadStyle.value = { paddingTop: getBelowCapsulePadPx(10) + 'px' };
}
let codeTimer: ReturnType<typeof setInterval> | null = null;

async function loadCaptcha() {
  captchaLoading.value = true;
  try {
    const data = await fetchCaptcha();
    captchaId.value = data.captchaId || '';
    captchaImage.value = data.imageBase64 || '';
    captchaCode.value = '';
  } catch (e) {
    captchaId.value = '';
    captchaImage.value = '';
    err.value = e instanceof Error ? e.message : '图形验证码加载失败';
  } finally {
    captchaLoading.value = false;
  }
}

watch(
  () =>
    showPhoneForm.value &&
    ((mode.value === 'sms' && smsCaptchaRequired.value) ||
      (mode.value === 'password' && captchaRequired.value)),
  (need) => {
    if (need && !captchaImage.value && !captchaLoading.value) {
      void loadCaptcha();
    }
  },
  { immediate: true }
);

function clearCodeTimer() {
  if (codeTimer) {
    clearInterval(codeTimer);
    codeTimer = null;
  }
}

watch(phone, (next) => {
  if (codePhone.value && next.trim() !== codePhone.value) {
    code.value = '';
    codePhone.value = '';
    codeCooldown.value = 0;
    clearCodeTimer();
  }
});

onLoad((opts) => {
  refreshLoginPad();
  if (opts?.redirect) redirect.value = decodeRedirectParam(String(opts.redirect));
  // A1：支付宝授权未开通时直接展开手机号表单（降级路径前置，不等用户撞失败）
  if (isMpAlipay) {
    void loadConsumerFlags()
      .then((cfg) => {
        if (cfg && cfg.alipayAuthLive === 'false') {
          alipayAuthUnavailable.value = true;
          showPhoneForm.value = true;
        }
      })
      .catch(() => {});
  }
});

/** 已登录时不应停留在 login URL（IMP-004） */
onShow(async () => {
  refreshPrivacyGate();
  // 验证码倒计时切后台停表（onHide），回前台按剩余冷却续跑
  if (codeCooldown.value > 0 && !codeTimer) {
    codeTimer = setInterval(() => {
      codeCooldown.value -= 1;
      if (codeCooldown.value <= 0) clearCodeTimer();
    }, 1000);
  }
  if (!isConsumerLoggedIn()) return;
  try {
    const ok = await ensureConsumerAuth();
    if (ok) finishLogin();
  } catch {
    /* 保留登录页供手动重试 */
  }
});

// 验证码 60s 冷却切后台停表：保留 codeCooldown 值，onShow 按 >0 续跑
onHide(() => clearCodeTimer());

onReady(() => refreshLoginPad());

onUnload(() => clearCodeTimer());

/** uni-app H5 可能对 query 二次编码，循环解码直到稳定 */
function decodeRedirectParam(raw: string) {
  let cur = String(raw || '').trim();
  for (let i = 0; i < 3; i++) {
    try {
      const next = decodeURIComponent(cur);
      if (next === cur) break;
      cur = next;
    } catch {
      break;
    }
  }
  if (!cur.startsWith('/')) cur = '/' + cur.replace(/^\/+/, '');
  // redirect 只认本小程序页面：//外链、非 /pages/ 路径、以及回跳登录页自身
  // （redirect 套 redirect 会在登录成功后再次落回登录页）一律回首页。
  const pathOnly = cur.split('?')[0];
  if (!pathOnly.startsWith('/pages/') || pathOnly === '/pages/login/login') {
    return '/pages/index/index';
  }
  return cur;
}

function finishLogin() {
  const target = redirect.value.split('?')[0];
  if (
    target === '/pages/index/index' ||
    target === '/pages/orders/orders' ||
    target === '/pages/mine/mine'
  ) {
    // switchTab 不能带 query：定位参数（orders filter/orderId、index deviceId）
    // 先交接为目标页一次性 storage 意图，禁止整段剥掉落默认页
    stashTabPageIntents(redirect.value);
    uni.switchTab({ url: target });
  } else {
    uni.redirectTo({
      url: redirect.value,
      fail: () => uni.switchTab({ url: '/pages/index/index' })
    });
  }
}

/**
 * 「返回」一律回首页，**不再 navigateBack**（2026-12-15 审查 P1-7）。
 *
 * <p>原实现 navigateBack 回到上一页；而余额/卡券/订单/充值等十余个页面在 onShow 里
 * 「未登录就 navigateTo 登录页」，于是「返回 → 上一页 onShow → 再跳登录页」无限循环，
 * 用户被锁死在登录页（只能登录或杀掉小程序）。这些页面在未登录时本来就无内容可看，
 * 回首页是唯一走得通的动作。
 */
function goBack() {
  uni.switchTab({ url: '/pages/index/index' });
}

function goPolicy(kind: 'agreement' | 'privacy' | 'refund') {
  uni.navigateTo({ url: `/pages/policy/detail?type=${kind}` });
}

/** H5 微信 OAuth 跳转域名白名单（2026-10-23 第五轮审计）：仅放行 open.weixin.qq.com 系 */
function isAllowedWechatOauthUrl(raw: string): boolean {
  try {
    const u = new URL(raw);
    if (u.protocol !== 'https:') return false;
    const host = u.hostname;
    return host === 'open.weixin.qq.com' || host.endsWith('.weixin.qq.com');
  } catch {
    return false;
  }
}

async function tryH5WechatOauth(): Promise<boolean> {
  // #ifdef H5
  try {
    // 2026-12-10 §22 P3：公开配置改走 loadConsumerFlags() 进程内缓存（命中即零请求）
    const cfg = await loadConsumerFlags();
    const oauthUrl = String(cfg?.wechatH5OauthUrl || '').trim();
    // 域名白名单（2026-10-23 第五轮审计，对齐 recharge.ts isAllowedAlipayAction 口径）：
    // 该 URL 来自管理端公开配置，配置被篡改时不得把用户带去任意站点
    if (oauthUrl && !isAllowedWechatOauthUrl(oauthUrl)) {
      showError('微信登录地址配置异常，请联系客服');
      return false;
    }
    if (oauthUrl) {
      globalThis.location.href = oauthUrl;
      return true;
    }
    // 审计 P2-18：假授权码登录仅限 dev 构建——生产包不得仅凭公开配置开关触发
    // （wechatH5OauthEnabled 是匿名可读的 public 配置，误置 true 时安全押在后端拒绝假 code 上）
    if (isDevBuild && cfg?.wechatH5OauthEnabled === 'true') {
      loading.value = true;
      wxMode.value = true;
      err.value = '';
      await consumerWxH5Login('dev-mock-web-code');
      finishLogin();
      return true;
    }
  } catch {
    /* fall through to phone login */
  }
  showPhoneForm.value = true;
  err.value = '当前环境未配置微信网页授权，请使用手机号登录';
  return true;
  // #endif
  return false;
}

async function runMiniProgramWxLogin() {
  loading.value = true;
  wxMode.value = true;
  err.value = '';
  try {
    const ok = await ensureConsumerAuth({ force: true });
    if (!ok) {
      showPhoneForm.value = true;
      err.value = isMpAlipay
        ? '当前环境无法支付宝授权，请使用手机号登录'
        : `当前环境无法${WX_LABEL}授权，请使用手机号登录`;
      return;
    }
    finishLogin();
  } catch (error_) {
    err.value = caughtErrorMessage(error_, isMpAlipay ? '支付宝授权失败' : `${WX_LABEL}授权失败`);
    showPhoneForm.value = true;
  } finally {
    loading.value = false;
    wxMode.value = false;
  }
}

async function onWxLogin() {
  if (loading.value || alipayAuthUnavailable.value) return;
  if (await tryH5WechatOauth()) return;
  await runMiniProgramWxLogin();
}

/**
 * 一键登录：getPhoneNumber 授权码 + wx.login code 一起走 /auth/wx-login（phoneCode）。
 * 🔴 用户拒绝手机号授权（detail.code 为空）⇒ 回退纯微信登录——登录本身不因拒绝绑号而失败；
 * 手机号也可后续在「我的」里走短信绑定。
 */
async function onWxPhoneLogin(e: unknown) {
  if (loading.value) return;
  const detail = (e as { detail?: { code?: string; errMsg?: string } } | null)?.detail || {};
  if (!detail.code) {
    await onWxLogin();
    return;
  }
  loading.value = true;
  wxMode.value = true;
  err.value = '';
  try {
    const wxCode = await new Promise<string>((resolve, reject) => {
      uni.login({
        provider: 'weixin',
        success: (r) => (r.code ? resolve(r.code) : reject(new Error(`${WX_LABEL}登录失败`))),
        fail: () => reject(new Error(`${WX_LABEL}登录失败`))
      });
    });
    await consumerWxLogin(wxCode, undefined, detail.code);
    finishLogin();
  } catch (error_) {
    err.value = caughtErrorMessage(error_, `${WX_LABEL}一键登录失败`);
    showPhoneForm.value = true;
  } finally {
    loading.value = false;
    // wxMode 不复位会让随后手机号登录的按钮文案/loading 态错位（提交键不显验证中）。
    wxMode.value = false;
  }
}

function caughtErrorMessage(error: unknown, fallback: string) {
  if (error instanceof Error) return error.message;
  return fallback;
}

async function onSendCode() {
  if (codeCooldown.value || sendingCode.value) return;
  let phoneNum = phone.value.trim();
  if (!phoneNum) phoneNum = readDomFieldValue('input');
  phone.value = phoneNum;
  if (!/^1\d{10}$/.test(phoneNum)) {
    err.value = '请输入11位有效手机号';
    focusInput('phone');
    return;
  }
  if (smsCaptchaRequired.value && (!captchaId.value || !captchaCode.value.trim())) {
    err.value = '请先填写图形验证码';
    if (!captchaImage.value) void loadCaptcha();
    focusInput('captcha');
    return;
  }
  sendingCode.value = true;
  err.value = '';
  try {
    await sendSmsCode(
      phoneNum,
      smsCaptchaRequired.value ? captchaId.value : undefined,
      smsCaptchaRequired.value ? captchaCode.value.trim() : undefined
    );
    codePhone.value = phoneNum;
    code.value = '';
    clearCodeTimer();
    codeCooldown.value = 60;
    codeTimer = setInterval(() => {
      codeCooldown.value -= 1;
      if (codeCooldown.value <= 0) clearCodeTimer();
    }, 1000);
    showSuccess('验证码已发送');
    // 图形验证码一次性消费：仅已点亮时才刷新下一张
    if (smsCaptchaRequired.value) void loadCaptcha();
  } catch (e) {
    const message = e instanceof Error ? e.message : '发送失败';
    if (message.includes('图形验证码')) {
      // 后端按手机号累计失败已达阈值（可能来自其他端）：点亮图形码后由用户填好重发
      smsCaptchaRequired.value = true;
      err.value = '失败次数较多，请填写图形验证码后重新获取';
      void loadCaptcha();
      focusInput('captcha');
    } else {
      err.value = message;
      if (smsCaptchaRequired.value) void loadCaptcha();
    }
  } finally {
    sendingCode.value = false;
  }
}

function focusInput(name: string) {
  focusField.value = name;
}

function resolvePhoneInput(): string | null {
  let phoneNum = phone.value.trim();
  if (!phoneNum) phoneNum = readDomFieldValue('input');
  phone.value = phoneNum;
  if (!/^1\d{10}$/.test(phoneNum)) {
    err.value = '请输入11位有效手机号';
    focusInput('phone');
    return null;
  }
  return phoneNum;
}

function validateLoginCredentials(): boolean {
  if (mode.value === 'password') {
    let pwd = password.value;
    if (!pwd) pwd = readDomPassword();
    password.value = pwd;
    if (!pwd) {
      err.value = '请输入登录密码';
      focusInput('password');
      return false;
    }
    return true;
  }
  let sms = code.value.trim();
  if (codePhone.value && phone.value.trim() !== codePhone.value) {
    err.value = '手机号已变更，请重新获取验证码';
    code.value = '';
    codePhone.value = '';
    codeCooldown.value = 0;
    clearCodeTimer();
    focusInput('code');
    return false;
  }
  if (!sms) {
    err.value = '请输入验证码';
    focusInput('code');
    return false;
  }
  if (!/^\d{4,6}$/.test(sms)) {
    err.value = '请输入4-6位验证码';
    focusInput('code');
    return false;
  }
  code.value = sms;
  return true;
}

/**
 * 🔴 2026-12-10 消费者端审查 F1（P0）：**手机号登录后禁止再发一次微信登录请求**。
 *
 * 原实现（`bindWeixinIfPossible`）在短信/密码登录成功后用 `uni.login` 取 code 再调
 * `consumerWxLogin(wxCode)`——**不带 phoneCode / phoneNumber**。后端
 * `AuthService.loginOrCreateByOpenId(openId, null)` 在无手机号时的语义是：
 * openid 已存在 ⇒ 返回**该 openid 账号**的 token；不存在 ⇒ `createWxConsumer` **新建游客号**。
 * 客户端 `applyTokenSession` 随即覆盖 `consumer_token` / `consumer_user_id`，
 * 于是「用有余额、有订单的手机号账号登录」的用户被静默切到另一个账号（游客号或他人 openid 账号），
 * 余额/订单/券在界面上消失，且异常被 `catch {}` 吞掉，用户与客服都看不到任何提示。
 *
 * 绑定 openid 必须由服务端可信手机号驱动（`phoneCode` → `bindAuthorizedPhone`），
 * 客户端只带 code 做不到「绑定」，只会「切号」。故整段删除：
 * 微信侧的一键登录仍走 `onWxPhoneLogin`（带 `phoneCode`），手机号与 openid 的关联由那条路径完成。
 * 回归由 `src/pages/login/login-phone-login.test.ts` 钉住。
 */
async function performPhoneLogin(phoneNum: string) {
  if (mode.value === 'password') {
    try {
      await consumerPasswordLogin(
        phoneNum,
        password.value,
        captchaRequired.value
          ? { captchaId: captchaId.value, captchaCode: captchaCode.value }
          : undefined
      );
    } catch (e) {
      // P2：连续失败后后端要求验证码；且验证码一次性消费，失败后必须刷新
      captchaRequired.value = true;
      void loadCaptcha();
      focusInput('captcha');
      throw e;
    }
  } else {
    try {
      await consumerSmsLogin(phoneNum, code.value.trim());
    } catch (e) {
      smsLoginFailures.value += 1;
      if (smsLoginFailures.value >= SMS_CAPTCHA_AFTER_FAILURES && !smsCaptchaRequired.value) {
        smsCaptchaRequired.value = true;
        void loadCaptcha();
      }
      throw e;
    }
  }
  finishLogin();
}

async function onLogin() {
  if (loading.value) return;
  const phoneNum = resolvePhoneInput();
  if (!phoneNum || !validateLoginCredentials()) return;
  loading.value = true;
  wxMode.value = false;
  err.value = '';
  try {
    await performPhoneLogin(phoneNum);
  } catch (e) {
    err.value = e instanceof Error ? e.message : '验证失败';
    focusInput(captchaRequired.value ? 'captcha' : 'password');
  } finally {
    loading.value = false;
  }
}
</script>

<style scoped src="./login.page.css"></style>
