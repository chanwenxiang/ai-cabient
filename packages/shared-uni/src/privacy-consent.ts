/** H5 与微信/支付宝小程序隐私同意：共用存储键与运行时分派。 */

import { getRuntimeApi } from './runtime-api';

export const PRIVACY_CONSENT_KEY = 'aicabinet_privacy_consent_v1';

export function isH5PrivacyRuntime(): boolean {
  return (
    typeof window !== 'undefined' &&
    typeof navigator !== 'undefined' &&
    !/miniProgram|miniprogram|AlipayClient|AlipayIDE|AliApp/i.test(navigator.userAgent)
  );
}

/**
 * 中危 55：平台已同意但本地落盘失败时，进程内记住已同意，避免弹窗/门禁
 * 与平台状态不一致把用户困住；不伪装已持久化（下次进入可能再提示）。
 */
let sessionPrivacyConsent = false;
let privacyConsentPersisted = false;

export function hasPrivacyConsent(): boolean {
  if (sessionPrivacyConsent) return true;
  try {
    return uni.getStorageSync(PRIVACY_CONSENT_KEY) === '1';
  } catch {
    return false;
  }
}

/** 本地同意标记是否已落盘（false=仅进程内同意，下次进入可能再提示）。 */
export function isPrivacyConsentPersisted(): boolean {
  if (privacyConsentPersisted) return true;
  try {
    return uni.getStorageSync(PRIVACY_CONSENT_KEY) === '1';
  } catch {
    return false;
  }
}

// 2026-12-28 mp-alipay 差异面审查：挂起事件必须排队。旧实现只存单个事件，同意前
// 触发第二个隐私接口（扫码/选图等）会覆盖第一个，被覆盖的调用永不 resolve 而挂死；
// 用户点「暂不使用」时同样没有任何路径 resolve，调用方一直等。
let pendingAlipayEvents: AlipayPrivacyEvent[] = [];
let alipayListenerInstalled = false;
let acceptingPrivacy = false;
// 用户已明确拒绝：此后新触发的隐私事件立即 disagree，不再排队等一个不会再出现的弹窗
// （首屏窗关闭后 refresh 只在入口页 onMounted 跑，排队事件无人 resolve 会挂死接口）。
// 重新同意（accept 成功）时清除。
let privacyDeclined = false;
let acceptInFlight: Promise<boolean> | null = null;

function resolvePendingAlipayAgree() {
  const events = pendingAlipayEvents;
  pendingAlipayEvents = [];
  for (const event of events) {
    try {
      event.resolve({ event: 'agree', buttonId: 'privacy-accept' });
    } catch {
      /* ignore */
    }
  }
}

/**
 * 用户拒绝隐私政策：把所有挂起的支付宝隐私事件 resolve 为 disagree，
 * 让被拦截的隐私接口以失败返回而不是挂死。本地同意键不动（拒绝不等于同意）。
 */
export function declinePrivacyConsent(): void {
  // 置拒绝标志：此后监听器收到的新隐私事件立即 disagree，不能只排空当前队列
  privacyDeclined = true;
  sessionPrivacyConsent = false;
  const events = pendingAlipayEvents;
  pendingAlipayEvents = [];
  for (const event of events) {
    try {
      event.resolve({ event: 'disagree' });
    } catch {
      /* ignore */
    }
  }
}

/**
 * F-14：App 启动即常驻注册支付宝隐私授权监听，不再只在用户点「同意并继续」瞬间注册。
 * 未同意时不替用户 resolve，只把事件挂起，由隐私弹窗按钮触发 acceptPrivacyConsent 后统一同意。
 */
export function installAlipayPrivacyListener(): boolean {
  const alipay = alipayPrivacyApi();
  if (alipayListenerInstalled || typeof alipay?.onNeedPrivacyAuthorization !== 'function') {
    return alipayListenerInstalled;
  }
  try {
    alipay.onNeedPrivacyAuthorization((event) => {
      // 只在「用户正在点同意」时自动 agree。监听被触发本身就说明平台侧
      // needAuthorization=true（未同意或政策已更新），此时凭本地旧同意键自动 agree
      // 等于替用户同意没看过的新版政策（2026-12-28 审查修正）；其余一律排队等弹窗决定。
      if (acceptingPrivacy) {
        event.resolve({ event: 'agree', buttonId: 'privacy-accept' });
        return;
      }
      if (privacyDeclined) {
        event.resolve({ event: 'disagree' });
        return;
      }
      pendingAlipayEvents.push(event);
    });
    alipayListenerInstalled = true;
  } catch {
    alipayListenerInstalled = false;
  }
  return alipayListenerInstalled;
}

/** requirePrivacyAuthorize 无回调超时：旧值 60s 让用户点多次无任何反馈（2026-12-30 实测）。 */
export const PRIVACY_AUTHORIZE_TIMEOUT_MS = 8_000;

function persistPrivacyConsent(): boolean {
  try {
    uni.setStorageSync(PRIVACY_CONSENT_KEY, '1');
    const ok =
      typeof uni.getStorageSync !== 'function' || uni.getStorageSync(PRIVACY_CONSENT_KEY) === '1';
    if (ok) privacyConsentPersisted = true;
    return ok;
  } catch {
    return false;
  }
}

/**
 * 官方同意按钮（open-type=agreePrivacyAuthorization）的 agree 事件回调里调用：
 * 平台已同步同意，只需放行挂起事件 + 落本地标记，不再 requirePrivacyAuthorize 二次模拟。
 * 返回本地标记是否落盘成功（失败时平台侧同意仍有效，调用方提示但不应困住用户）。
 */
export function confirmPrivacyConsentFromAgreeButton(): boolean {
  privacyDeclined = false;
  sessionPrivacyConsent = true;
  resolvePendingAlipayAgree();
  return persistPrivacyConsent();
}

export function acceptPrivacyConsent(): Promise<boolean> {
  // 单飞：连点同意不得并发两轮 require——先落定的一轮会把 acceptingPrivacy 清掉，
  // 后一轮的平台事件被排队、require 永不回调，弹窗挂死。
  if (acceptInFlight) return acceptInFlight;
  acceptInFlight = doAcceptPrivacyConsent().finally(() => {
    acceptInFlight = null;
  });
  return acceptInFlight;
}

function doAcceptPrivacyConsent(): Promise<boolean> {
  const alipay = alipayPrivacyApi();
  // 判据只看 requirePrivacyAuthorize 本身，不再叠 isAlipayMpRuntime 的 getPrivacySetting
  // 要求：老基础库可能只有 require/onNeed 而无 getPrivacySetting，旧判据会落到只写本地键
  // 的分支且不 resolve 挂起事件，被拦截的隐私接口挂死（2026-12-28 审查修正）。
  if (!isH5PrivacyRuntime() && typeof alipay?.requirePrivacyAuthorize === 'function') {
    const globalListenerReady = installAlipayPrivacyListener();
    return new Promise<boolean>((resolve) => {
      let settled = false;
      let subscription: { off?: () => void } | undefined;
      const listener = (event: AlipayPrivacyEvent) =>
        event.resolve({ event: 'agree', buttonId: 'privacy-accept' });
      // 平台既不 success 也不 fail 时（基础库异常/弹窗被系统回收）不得无限等：
      // acceptingPrivacy 若永久为 true，后续隐私事件会被自动 agree（替用户同意）。
      const finish = (ok: boolean) => {
        if (settled) return;
        settled = true;
        if (timer) clearTimeout(timer);
        acceptingPrivacy = false;
        if (ok) {
          privacyDeclined = false;
          resolvePendingAlipayAgree();
        }
        try {
          if (subscription?.off) subscription.off();
          else if (!globalListenerReady) alipay.offNeedPrivacyAuthorization?.(listener);
        } catch {
          /* ignore cleanup failure */
        }
        resolve(ok);
      };
      const timer = setTimeout(() => finish(false), PRIVACY_AUTHORIZE_TIMEOUT_MS);
      try {
        if (!globalListenerReady) {
          subscription = alipay.onNeedPrivacyAuthorization?.(listener);
        } else {
          acceptingPrivacy = true;
        }
        alipay.requirePrivacyAuthorize?.({
          success: () => finish(true),
          fail: () => finish(false)
        });
      } catch {
        finish(false);
      }
    }).then((ok) => {
      if (!ok) return false;
      // 平台已同意：落盘失败只影响下次提示，不得报未完成困住用户（中危 55）
      sessionPrivacyConsent = true;
      persistPrivacyConsent();
      return true;
    });
  }
  const persisted = persistPrivacyConsent();
  if (persisted) privacyDeclined = false;
  // 无 requirePrivacyAuthorize 的兜底路径也要放行已挂起的事件，否则同意了仍挂死。
  if (persisted) resolvePendingAlipayAgree();
  return Promise.resolve(persisted);
}

/** H5 且未同意时需要弹出首屏隐私窗。 */
export function shouldShowPrivacyConsent(): boolean {
  return isH5PrivacyRuntime() && !hasPrivacyConsent();
}

/* ── 微信小程序端（2026-10-21 隐私合规接入）───────────────────────────
 * 背景与取证：官方《小程序隐私协议开发指南》——
 *  1) 2023-10-17 起隐私功能强制启用：仅指引中声明过的接口可调用，未声明直接禁用（errno 112）；
 *  2) 未注册 onNeedPrivacyAuthorization 时，调用隐私接口由**微信官方默认弹窗**兜底（同意→继续/拒绝→报错），
 *     因此「不接入」不会导致接口被拦——接入的价值是首屏主动提示 + 品牌一致 UI（官方推荐姿势）。
 *  3) 主动查询用 wx.getPrivacySetting().needAuthorization；同步同意用
 *     <button open-type="agreePrivacyAuthorization">（见 privacy-consent-modal.vue）。
 * 探测约定沿用本仓「globalThis 运行时探测，不依赖条件编译」（同 use-network-status.ts）。 */

type WxPrivacyApi = {
  getPrivacySetting?: (o: {
    success?: (res: { needAuthorization?: boolean; privacyContractName?: string }) => void;
    fail?: () => void;
  }) => void;
};

function wxPrivacyApi(): WxPrivacyApi | undefined {
  const w = getRuntimeApi('wx');
  return w && typeof w === 'object' ? (w as WxPrivacyApi) : undefined;
}

type AlipayPrivacyEvent = {
  resolve: (value: { event: 'agree'; buttonId: string } | { event: 'disagree' }) => void;
};

type AlipayPrivacyApi = {
  getPrivacySetting?: (o: {
    success?: (res: { needAuthorization?: boolean; privacyContractName?: string }) => void;
    fail?: () => void;
  }) => void;
  requirePrivacyAuthorize?: (o: { success?: () => void; fail?: () => void }) => void;
  onNeedPrivacyAuthorization?: (listener: (event: AlipayPrivacyEvent) => void) => {
    off?: () => void;
  };
  offNeedPrivacyAuthorization?: (listener: (event: AlipayPrivacyEvent) => void) => void;
};

function alipayPrivacyApi(): AlipayPrivacyApi | undefined {
  const m = getRuntimeApi('my');
  return m && typeof m === 'object' ? (m as AlipayPrivacyApi) : undefined;
}

export function isAlipayMpRuntime(): boolean {
  if (isH5PrivacyRuntime()) return false;
  const api = alipayPrivacyApi();
  // 老基础库可能只有 require/onNeed 而无 getPrivacySetting：只认 getPrivacySetting
  // 会让首屏窗永不弹，而常驻监听已把隐私事件排队——被拦截接口挂死。任一隐私 API
  // 存在即按支付宝 mp 处理，shouldShow 再按本地同意键兜底判定。
  return (
    typeof api?.getPrivacySetting === 'function' ||
    typeof api?.requirePrivacyAuthorize === 'function' ||
    typeof api?.onNeedPrivacyAuthorization === 'function'
  );
}

/**
 * 微信小程序运行时判定。
 *
 * 🔴 「有 globalThis.wx」绝不能当 mp 判据：uni-app 的 **H5** 运行时把 uni API 别名挂到
 * `globalThis.wx`（实测键含 `$emit`/`addInterceptor`/`canvasGetImageData`…，但**无**
 * `getPrivacySetting`）。首版只判 wx 存在 ⇒ H5 被判成 mp ⇒ use-privacy-consent 走 mp 分支
 * 永不弹首屏窗，而 request.ts 的 H5 门禁照旧拦（PRIVACY_CONSENT_REQUIRED）⇒ 整站 H5 请求死锁，
 * CI consumer UAT 的 captcha 请求根本没发出（表现为「6 次未取到 2xx」，被文案误报成 429 限流）。
 *
 * 修法的不变量：端判定必须与 request.ts 的门禁**共用同一判据**（先按 H5 排除，再看官方隐私接口），
 * 否则会出现「门禁认为我是 H5、弹窗认为我不是 H5」这种两边各拦一半的死锁。
 * 老基础库无 getPrivacySetting 时判 false，落到的 H5 分支在 mp 因 isH5PrivacyRuntime=false 仍不弹，
 * 结论与改前一致（漏网由微信官方默认弹窗兜底）。
 */
export function isWeixinMpRuntime(): boolean {
  if (isH5PrivacyRuntime()) {
    return false;
  }
  return typeof wxPrivacyApi()?.getPrivacySetting === 'function';
}

/**
 * mp 端是否该弹首屏隐私窗 = 官方 needAuthorization（该用户尚未同意当前版指引）。
 * 无 wx / 低版本基础库无此 API / 查询失败 → 一律 false 不弹（漏网场景由微信官方默认弹窗兜底）。
 */
export function shouldShowMpPrivacyConsent(): Promise<boolean> {
  const alipayGetSetting = alipayPrivacyApi()?.getPrivacySetting;
  if (typeof alipayGetSetting !== 'function' && isAlipayMpRuntime()) {
    // 老基础库无 getPrivacySetting：按本地同意键判定是否弹首屏窗，
    // 否则常驻监听排队的隐私事件永远等不到用户决定。
    return Promise.resolve(!hasPrivacyConsent());
  }
  if (typeof alipayGetSetting === 'function' && isAlipayMpRuntime()) {
    return new Promise<boolean>((resolve) => {
      try {
        alipayGetSetting({
          success: (res) => resolve(res?.needAuthorization === true),
          // 支付宝查询失败不能直接不弹：常驻监听已把隐私事件排队，不弹就无人 resolve；
          // 按本地同意键兜底（已同意不打扰，未同意弹官方同意按钮）。微信端仍走下方官方弹窗兜底。
          fail: () => resolve(!hasPrivacyConsent())
        });
      } catch {
        resolve(!hasPrivacyConsent());
      }
    });
  }
  return new Promise<boolean>((resolve) => {
    const getSetting = wxPrivacyApi()?.getPrivacySetting;
    if (typeof getSetting !== 'function') {
      resolve(false);
      return;
    }
    try {
      getSetting({
        success: (res) => resolve(res?.needAuthorization === true),
        fail: () => resolve(false)
      });
    } catch {
      resolve(false);
    }
  });
}
