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

export function hasPrivacyConsent(): boolean {
  try {
    return uni.getStorageSync(PRIVACY_CONSENT_KEY) === '1';
  } catch {
    return false;
  }
}

let pendingAlipayEvent: AlipayPrivacyEvent | null = null;
let alipayListenerInstalled = false;
let acceptingPrivacy = false;

function resolvePendingAlipayAgree() {
  const event = pendingAlipayEvent;
  pendingAlipayEvent = null;
  try {
    event?.resolve({ event: 'agree', buttonId: 'privacy-accept' });
  } catch {
    /* ignore */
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
      if (hasPrivacyConsent() || acceptingPrivacy) {
        event.resolve({ event: 'agree', buttonId: 'privacy-accept' });
        return;
      }
      pendingAlipayEvent = event;
    });
    alipayListenerInstalled = true;
  } catch {
    alipayListenerInstalled = false;
  }
  return alipayListenerInstalled;
}

export function acceptPrivacyConsent(): Promise<boolean> {
  const alipay = alipayPrivacyApi();
  if (isAlipayMpRuntime() && typeof alipay?.requirePrivacyAuthorize === 'function') {
    const globalListenerReady = installAlipayPrivacyListener();
    return new Promise<boolean>((resolve) => {
      let settled = false;
      let subscription: { off?: () => void } | undefined;
      const listener = (event: AlipayPrivacyEvent) =>
        event.resolve({ event: 'agree', buttonId: 'privacy-accept' });
      const finish = (ok: boolean) => {
        if (settled) return;
        settled = true;
        acceptingPrivacy = false;
        if (ok) resolvePendingAlipayAgree();
        try {
          if (subscription?.off) subscription.off();
          else if (!globalListenerReady) alipay.offNeedPrivacyAuthorization?.(listener);
        } catch {
          /* ignore cleanup failure */
        }
        resolve(ok);
      };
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
      if (ok) uni.setStorageSync(PRIVACY_CONSENT_KEY, '1');
      return ok;
    });
  }
  uni.setStorageSync(PRIVACY_CONSENT_KEY, '1');
  return Promise.resolve(true);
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
  return typeof alipayPrivacyApi()?.getPrivacySetting === 'function';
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
  if (typeof alipayGetSetting === 'function') {
    return new Promise<boolean>((resolve) => {
      try {
        alipayGetSetting({
          success: (res) => resolve(res?.needAuthorization === true),
          fail: () => resolve(false)
        });
      } catch {
        resolve(false);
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
