import { ref, onMounted } from 'vue';
import {
  declinePrivacyConsent,
  isAlipayMpRuntime,
  isH5PrivacyRuntime,
  isWeixinMpRuntime,
  shouldShowMpPrivacyConsent,
  shouldShowPrivacyConsent
} from '@aicabinet/shared-uni/privacy-consent';

/** 页面级隐私首屏：挂到首页/登录等入口即可（H5 与微信小程序共用）。 */
export function usePrivacyConsentModal() {
  const showPrivacy = ref(false);

  function refreshPrivacyGate(): Promise<void> {
    if (isWeixinMpRuntime() || isAlipayMpRuntime()) {
      // mp：官方同步状态异步查询——该用户尚未同意当前版《用户隐私保护指引》时弹首屏窗；
      // 查询失败 / 低版本基础库 → 不弹（调用隐私接口时由微信官方默认弹窗兜底）。
      // 注意 mp 端同意后不重载：request 层拦截仅 H5（request.ts:232 isH5PrivacyRuntime 分支）。
      // MA-559：返回 Promise——调用方必须 await 后再读 showPrivacy，否则异步未落定、
      // showPrivacy 仍是初值 false，入口页会误判「未弹窗」直接放行。
      return shouldShowMpPrivacyConsent()
        .then((need) => {
          showPrivacy.value = need;
        })
        .catch(() => {
          // 查询失败/低版本：不弹（微信官方默认弹窗兜底）
        });
    }
    showPrivacy.value = shouldShowPrivacyConsent();
    return Promise.resolve();
  }

  onMounted(refreshPrivacyGate);

  function onPrivacyAccepted() {
    showPrivacy.value = false;
    // 同意前所有请求被 request 层拦下（合规收口，仅 H5），同意后整页重载让入口页的数据拉取自然发生。
    // 判据用 isH5PrivacyRuntime 而非 typeof window：小程序运行时也可能有 window 全局，
    // 误判会让 mp 端同意后整页重载、丢页面状态（2026-12-28 审查修正）。
    if (isH5PrivacyRuntime()) {
      window.location.reload();
    }
  }

  function onPrivacyDeclined() {
    // 放行挂起的支付宝隐私事件（disagree），避免被拦截接口挂死
    declinePrivacyConsent();
    showPrivacy.value = false;
  }

  return {
    showPrivacy,
    refreshPrivacyGate,
    onPrivacyAccepted,
    onPrivacyDeclined
  };
}
