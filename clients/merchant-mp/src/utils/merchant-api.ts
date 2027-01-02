import { API_BASE_URL } from '@/config/api';
import { showError } from '@/utils/notify';
import { clearDictOverrides, displayLabel } from '@aicabinet/shared-dict';
import { matchPermission } from '@aicabinet/shared-rbac';
import { loadRuntimeDict as sharedLoadRuntimeDict } from '@aicabinet/shared-uni/dict-runtime';
import { localizeApiMessage } from '@aicabinet/shared-uni/format';
import { withQuery } from '@aicabinet/shared-uni/query';
import { clearPreferredDeviceId } from '@/utils/preferred-device';
import { clearFilterMemory } from '@/utils/filter-memory';
import { PRICING_FILTER_KEY } from '@/utils/pricing-shelf';
import { getOrgFilter, resolveExportMerchantId, setOrgFilter } from '@/utils/org-filter';
import {
  mpRequest,
  createMpApiError,
  ensureFreshSession,
  refreshTokenSilently,
  FormUrlEncoded,
  type MpApiSession,
  type MpRefreshData
} from '@aicabinet/shared-uni/request';
import type {
  LoginResponse,
  OpenApiNotificationDto,
  OpenApiReplenishmentSuggestDto,
  OpenApiMerchantReplenishmentEfficiencyDto,
  OpenApiUpdateMerchantProfileRequest,
  OpenApiDisputeTicketDto,
  OpenApiMerchantDisputeSummaryDto
} from '@aicabinet/shared-types';
import {
  exceptionPageCount,
  mergeExceptionRowsById,
  OPEN_EXCEPTIONS_DEFAULT_MAX_PAGES
} from '@/utils/exception-pages';
import { AuthEndpoints, MerchantEndpoints } from '@/api/endpoints';
import {
  isMerchantBearerExpired,
  merchantExpiresAtMs,
  parseMerchantExpiresAt
} from '@/utils/merchant-session';
import { setAlertsTabBadge, setMessagesTabBadge } from '@/utils/todo-badge';
import { ALERTS_KPI_HANDOFF_KEY } from '@/utils/alerts-kpi-handoff';

/** 相对 MerchantEndpoints 路径 → 绝对 URL（上传/下载/导出）。 */
function merchantAbsUrl(path: string): string {
  return `${API_BASE_URL.replace(/\/$/, '')}${path}`;
}

const TOKEN_KEY = 'merchant_token';
const USER_KEY = 'merchant_user_id';
const EXPIRES_KEY = 'merchant_token_expires';
const COOKIE_AUTH_KEY = 'merchant_cookie_auth';

function isMerchantH5Runtime() {
  return (
    typeof window !== 'undefined' &&
    typeof navigator !== 'undefined' &&
    !/miniProgram|miniprogram/i.test(navigator.userAgent)
  );
}

export function isMerchantCookieAuth() {
  return isMerchantH5Runtime() && uni.getStorageSync(COOKIE_AUTH_KEY) === '1';
}

/** 登录态：本地 JWT（含已过期——宽限期内仍可静默续期）或 H5 Cookie 会话标记。
 * 批次A（2026-12-24 审查）对齐消费端 R15-K5：过期不清会话、不踢登录，
 * 「过期 JWT 不得用于业务请求」由 getToken 返回空串保证。 */
export function isMerchantLoggedIn() {
  return Boolean(getMerchantRawToken()) || isMerchantCookieAuth();
}

/** 原始票据（不过期门）：仅 /auth/refresh 通道与登录态判定使用。 */
function getMerchantRawToken() {
  return uni.getStorageSync(TOKEN_KEY) || '';
}

export function getToken() {
  const token = getMerchantRawToken();
  if (!token) return '';
  // 过期门（对齐消费端 C3）：本地 expires 到期后业务请求不再带过期票
  //（返回空串，请求照 401→静默续期链路）；此处不清会话，宽限期内仍可换新。
  const expiresAt = parseMerchantExpiresAt(uni.getStorageSync(EXPIRES_KEY));
  if (isMerchantBearerExpired(expiresAt)) {
    return '';
  }
  return token;
}

/** 当前登录商户的 userId（登录时落 storage）；未登录/解析失败返回 null。 */
export function getMerchantUserId(): number | null {
  const raw = uni.getStorageSync(USER_KEY);
  if (raw === '' || raw == null) return null;
  const n = Number(raw);
  return Number.isFinite(n) ? n : null;
}

/** 免登录页路径（登录/忘记密码/隐私政策，去 query / 前后斜杠后比对）。
 * 隐私政策必须免登录可达：登录页隐私弹窗点开政策时若被导航守卫弹回登录，
 * 用户永远看不到政策全文也就无法知情同意。 */
export function isMerchantLoginPath(url: string): boolean {
  const path = String(url || '')
    .split('?')[0]
    .replace(/^\/+/, '')
    .replace(/\/+$/, '');
  return (
    path === 'pages/login/login' ||
    path.endsWith('/pages/login/login') ||
    path === 'pages/login/forgot-password' ||
    path.endsWith('/pages/login/forgot-password') ||
    path === 'pages/policy/privacy' ||
    path.endsWith('/pages/policy/privacy')
  );
}

function applyLoginSession(data: Partial<LoginResponse> & MpRefreshData) {
  const prevUserId = String(uni.getStorageSync(USER_KEY) || '');
  if (isMerchantH5Runtime() && (data.cookieEnabled || isMerchantCookieAuth())) {
    uni.removeStorageSync(TOKEN_KEY);
    uni.setStorageSync(COOKIE_AUTH_KEY, '1');
  } else if (data.token) {
    uni.setStorageSync(TOKEN_KEY, data.token);
    uni.removeStorageSync(COOKIE_AUTH_KEY);
  } else {
    // 响应既无 token 也无 Cookie 会话（畸形 200）：不得保留上一账号的票据，
    // 否则新账号登录后业务请求仍带旧 token、资料缓存仍是旧账号。
    uni.removeStorageSync(TOKEN_KEY);
    uni.removeStorageSync(COOKIE_AUTH_KEY);
  }
  if (data.userId != null) {
    // 换账号（未走登出直接覆盖登录）：旧账号资料缓存立即作废，
    // 否则 finishLoginFlow 拉 me 失败时首页会展示上一账号名称/商户。
    if (prevUserId && prevUserId !== String(data.userId)) {
      uni.removeStorageSync('merchant_me');
      // 备货页签交接无账号隔离：旧账号生成后未进列表就换号，新账号会被带到「已生成」页签
      uni.removeStorageSync('prep_list_focus_tab');
      disputeEvidenceLocalCache.clear();
      setAlertsTabBadge(0);
      setMessagesTabBadge(0);
      // 内存单例（useMerchantMe 的 meRef/inflight）只在 clearSession 时清：直接覆盖登录
      // 不触发 hooks 的话，旧账号 me 请求晚到会在新账号登录后回写旧资料/缓存。
      sessionClearHooks.forEach((fn) => {
        try {
          fn();
        } catch {
          /* ignore hook errors */
        }
      });
    }
    uni.setStorageSync(USER_KEY, String(data.userId));
  }
  // 批次A：落本地过期时刻供 getToken 过期门使用（此前商户端从不落 expires）。
  // 响应缺失/非法时清掉旧值，过期门 fail-open 退回 401 自愈，不误杀新票据。
  const expiresAtMs = merchantExpiresAtMs(data.expiresInSeconds);
  if (expiresAtMs != null) {
    uni.setStorageSync(EXPIRES_KEY, String(expiresAtMs));
  } else {
    uni.removeStorageSync(EXPIRES_KEY);
  }
}

const mpApiSession: MpApiSession = {
  baseUrl: API_BASE_URL,
  timeoutMs: 20_000,
  getToken,
  // 刷新凭原始票据（过期票在宽限内可换新；本地过期门只管业务请求，同消费端 R15-K5）
  getRefreshToken: getMerchantRawToken,
  hasSession: isMerchantLoggedIn,
  useCookieAuth: isMerchantCookieAuth,
  clearSession,
  applyRefreshedToken: (data) => applyLoginSession(data),
  handleUnauthorized
};

/**
 * 冷启动续期：本地 JWT 临期/已过期时先换新票据，避免「明知会 401 还先发业务请求」。
 *
 * 2026-11-11 实证：商户端字典运行时端点（`MerchantEndpoints.dictsRuntime`）是 `App.onLaunch` 里
 * 唯一「启动即发」的
 * 带鉴权请求，token 过期时必然先吃一个 401（随后静默刷新重放 200）。网关日志 `401 81B` 紧跟
 * `200 91KB` 即此链路。控制台红字无法由 JS 抑制（开发者工具原生打印 4xx），只能在源头不发那次必败请求。
 * 判据与兜底：解析不出 exp（异构/旧 token）时不动作，退回原有 401 自愈路径。
 */
export function ensureSessionFresh() {
  return ensureFreshSession(mpApiSession);
}

export function clearSession() {
  // 按账号隔离的偏好（常驻柜/组织）以 merchant_user_id 拼键：必须在删 USER_KEY
  // 之前清，否则 clearPreferredDeviceId/setOrgFilter 拼不出键、清了个寂寞，
  // 同账号重登仍带旧组织/常驻柜（与下方注释的清理意图不符）。
  try {
    clearPreferredDeviceId();
  } catch {
    /* ignore */
  }
  try {
    setOrgFilter('');
  } catch {
    /* ignore */
  }
  try {
    // 定价页筛选（柜机/关键词/上下架状态）同样按 merchant_user_id 拼键，须在删 USER_KEY 前清
    clearFilterMemory(PRICING_FILTER_KEY);
  } catch {
    /* ignore */
  }
  uni.removeStorageSync(TOKEN_KEY);
  uni.removeStorageSync(USER_KEY);
  uni.removeStorageSync(EXPIRES_KEY);
  uni.removeStorageSync(COOKIE_AUTH_KEY);
  uni.removeStorageSync('merchant_me');
  uni.removeStorageSync(ALERTS_KPI_HANDOFF_KEY);
  // 同 alerts KPI 交接：备货页签交接无账号隔离/TTL，登出不清会串到下一账号
  uni.removeStorageSync('prep_list_focus_tab');
  // Tab 角标是上一账号的计数：登出/401 后不清，新账号首屏会看到旧未读/待办数
  setAlertsTabBadge(0);
  setMessagesTabBadge(0);
  clearDictOverrides();
  // 修复 2026-10-14：换账号/登出清掉上一账号的客户端偏好与本地缓存
  // （补货员共用手机场景：常驻柜筛选、任务门态、争议证据下载缓存）。
  try {
    clearPreferredDeviceId();
  } catch {
    /* ignore */
  }
  // 2026-12-15 审查 P1-4：组织筛选（merchant_org_filter）此前**没**跟着清 —— 共用手机换账号后，
  // 柜机/订单/告警/补货任务仍按上一账号的组织收窄，新账号看到的全是空列表，现场判「坏了」。
  // mine 页虽有「所选组织不在可见树里就清空」的兜底，但它要进过 mine 页才生效，挡不住首屏。
  try {
    setOrgFilter('');
  } catch {
    /* ignore */
  }
  try {
    const info = uni.getStorageInfoSync();
    for (const key of info.keys || []) {
      if (key.startsWith('replenish_door_')) uni.removeStorageSync(key);
    }
  } catch {
    /* ignore */
  }
  disputeEvidenceLocalCache.clear();
  // M-P2-5：运行时挂钩清 useMerchantMe 内存（避免与 composable 循环依赖）
  sessionClearHooks.forEach((fn) => {
    try {
      fn();
    } catch {
      /* ignore hook errors */
    }
  });
}

const sessionClearHooks = new Set<() => void>();

/**
 * R15-K3：登出——先尽力通知服务端吊销会话，本地清理保持无条件先行收尾。
 * 背景：此前 merchant 登出只清本地，服务端 JWT 仍有效 30 分钟且 7 天宽限内可续，
 * 与「补货员共用手机」威胁模型直接冲突（admin/consumer 均先 POST /auth/logout 吊销）。
 * 吊销失败（网络抖动/已过期）不阻塞登出，避免卡在坏会话。
 */
export async function logoutMerchantSession() {
  try {
    if (isMerchantLoggedIn()) {
      await request<void>(AuthEndpoints.logout, 'POST', null, true);
    }
  } catch {
    /* 吊销失败仍清本地，避免卡在坏会话 */
  } finally {
    clearSession();
  }
}

/** 注册登出/401 时的额外清理（如模块单例 me）。 */
export function registerMerchantSessionClearHook(fn: () => void): void {
  sessionClearHooks.add(fn);
}

let unauthorizedHandling = false;
let navGuardInstalled = false;

/**
 * 统一导航守卫：无登录态时拦截业务跳转并 reLaunch 登录。
 * 冷启动深链仍依赖 App.onLaunch；本拦截覆盖运行期 navigate/redirect/reLaunch/switchTab。
 */
export function installMerchantNavGuard() {
  if (navGuardInstalled) return;
  navGuardInstalled = true;
  const guard = {
    invoke(args: { url?: string }) {
      const url = String(args?.url || '');
      if (isMerchantLoginPath(url)) return true;
      if (isMerchantLoggedIn()) return true;
      if (!unauthorizedHandling) {
        unauthorizedHandling = true;
        uni.reLaunch({
          url: '/pages/login/login',
          complete: () => {
            setTimeout(() => {
              unauthorizedHandling = false;
            }, 800);
          }
        });
      }
      return false;
    }
  };
  for (const api of ['navigateTo', 'redirectTo', 'reLaunch', 'switchTab'] as const) {
    uni.addInterceptor(api, guard);
  }
}

/** 401 时清会话并跳转登录（M-10：防抖 + 精确匹配登录页） */
export function handleUnauthorized(message?: string) {
  clearSession();
  const pages = getCurrentPages();
  const route = String(pages[pages.length - 1]?.route || '');
  const onLogin = isMerchantLoginPath(route);
  if (!onLogin && !unauthorizedHandling) {
    unauthorizedHandling = true;
    uni.reLaunch({
      url: '/pages/login/login',
      complete: () => {
        setTimeout(() => {
          unauthorizedHandling = false;
        }, 800);
      }
    });
  }
  return createMpApiError(
    localizeApiMessage(message, '登录已失效，请重新登录'),
    401,
    'UNAUTHORIZED'
  );
}

/**
 * 带鉴权的文件下载（导出/证据等）。
 * 成功返回 tempFilePath；失败抛错。
 * 接口层审计（2026-10-20）H3：401 原直接登出踢回登录页——现场导出/下载证据时 token
 * 过期（默认 30 分钟，`JWT_EXPIRATION_SECONDS=1800`）会被硬中断。对齐 JSON 请求层：静默刷新后重试一次，仍失败才登出。
 */
export function downloadAuthedFile(url: string, timeoutMs = 60_000): Promise<string> {
  return downloadAuthedFileOnce(url, timeoutMs).catch(async (e) => {
    if (e instanceof Error && e.message === 'DOWNLOAD_AUTH_EXPIRED') {
      const ok = await refreshTokenSilently(mpApiSession).catch(() => false);
      if (ok) {
        // 重试仍 401 也不让哨兵码漏到页面（与 uploadMerchantAuthedFile 同口径）
        return downloadAuthedFileOnce(url, timeoutMs).catch((retryErr) => {
          if (retryErr instanceof Error && retryErr.message === 'DOWNLOAD_AUTH_EXPIRED') {
            throw handleUnauthorized();
          }
          throw retryErr;
        });
      }
      throw handleUnauthorized();
    }
    throw e;
  });
}

function downloadAuthedFileOnce(url: string, timeoutMs: number): Promise<string> {
  return new Promise((resolve, reject) => {
    if (!isMerchantLoggedIn()) {
      reject(new Error('请先登录'));
      return;
    }
    const header: Record<string, string> = { 'X-Requested-With': 'XMLHttpRequest' };
    const token = getToken();
    if (token) header.Authorization = 'Bearer ' + token;
    uni.downloadFile({
      url,
      header,
      // #ifdef H5
      withCredentials: true,
      // #endif
      timeout: timeoutMs,
      success(res) {
        if (res.statusCode === 401) {
          reject(new Error('DOWNLOAD_AUTH_EXPIRED'));
          return;
        }
        if (res.statusCode >= 200 && res.statusCode < 300 && res.tempFilePath) {
          resolve(res.tempFilePath);
          return;
        }
        reject(new Error(`下载失败 (${res.statusCode})`));
      },
      fail() {
        // 不带原始 errMsg（第五轮门禁类 D）：同 consumer-api 口径
        reject(new Error('下载失败'));
      }
    });
  });
}

/**
 * 打开已下载的导出文件；H5 上 openDocument 常失败，回退为触发浏览器下载。
 */
export function openExportedFile(tempFilePath: string, fileName = 'export.xlsx'): Promise<void> {
  return new Promise((resolve) => {
    uni.openDocument({
      filePath: tempFilePath,
      showMenu: true,
      success() {
        resolve();
      },
      fail() {
        if (typeof document !== 'undefined') {
          const a = document.createElement('a');
          a.href = tempFilePath;
          a.download = fileName;
          a.rel = 'noopener';
          document.body.appendChild(a);
          a.click();
          a.remove();
          resolve();
          return;
        }
        showError('文件已下载，请从文件管理打开');
        resolve();
      }
    });
  });
}

export function request<T>(
  path: string,
  method: 'GET' | 'POST' | 'PUT' | 'PATCH' | 'DELETE' = 'GET',
  data?: unknown,
  auth = true,
  retried = false
): Promise<T> {
  return mpRequest<T>(
    mpApiSession,
    path,
    method as UniApp.RequestOptions['method'],
    data,
    auth,
    retried
  );
}

/** L2-2：图形验证码（连续登录失败后后端强制校验）。 */
export function fetchCaptcha() {
  return request<{ captchaId: string; imageBase64: string }>(
    AuthEndpoints.captcha,
    'GET',
    null,
    false
  );
}

export function merchantLogin(
  phone: string,
  password: string,
  // L2-2：连续失败后后端要求图形验证码
  captcha?: { captchaId: string; captchaCode: string }
) {
  return request<LoginResponse>(
    AuthEndpoints.merchantPasswordLogin,
    'POST',
    { phoneNumber: phone, password, ...(captcha ?? {}) },
    false
  ).then(async (data) => {
    // 已启用双因子：data.token 只是短时 challenge，不是会话，不得落库/拉字典，
    // 交登录页输动态码后走 completeMerchantTwoFactor
    if (data.twoFactorRequired) {
      return data;
    }
    applyLoginSession(data);
    // 首登强制改密：业务接口此时被服务端 403 拦，跳过字典预拉（改密重登后再加载），避免无谓失败请求
    if (!data.mustChangePassword) {
      // 字典预拉失败不得把已成功的登录报成失败（会话已落库，用户重试只会困惑）；
      // 编译期字典兜底，App.onLaunch/下次登录再补拉。
      await sharedLoadRuntimeDict({
        getToken: getToken,
        fetchRuntime: () => request(MerchantEndpoints.dictsRuntime, 'GET')
      }).catch(() => undefined);
    }
    return data;
  });
}

/** 双因子完成登录：动态码或后备码换正式会话（challenge 一次性，成功后服务端吊销）。 */
export function completeMerchantTwoFactor(challengeToken: string, code: string, recovery: boolean) {
  return request<LoginResponse>(
    recovery ? AuthEndpoints.adminTwoFactorRecovery : AuthEndpoints.adminTwoFactorVerify,
    'POST',
    recovery ? { challengeToken, recoveryCode: code } : { challengeToken, code },
    false
  ).then(async (data) => {
    // 服务端若仍要求双因子，data.token 只是 challenge，不得当正式会话落库
    if (data.twoFactorRequired) {
      throw new Error('双因子验证未完成，请重新登录');
    }
    applyLoginSession(data);
    if (!data.mustChangePassword) {
      await sharedLoadRuntimeDict({
        getToken: getToken,
        fetchRuntime: () => request(MerchantEndpoints.dictsRuntime, 'GET')
      }).catch(() => undefined);
    }
    return data;
  });
}

/** 忘记密码：发送短信验证码（仅短信验证码，不要求图形验证码）。手机号是 PII，走表单体不进 query。 */
export function sendSmsCode(phoneNumber: string) {
  return request<void>(
    AuthEndpoints.smsCode,
    'POST',
    new FormUrlEncoded({
      phoneNumber
    }),
    false
  );
}

/** 忘记密码：短信验证码重置密码（后端 adminResetPassword，覆盖商户号）。 */
export function resetMerchantPassword(payload: {
  phoneNumber: string;
  smsCode: string;
  newPassword: string;
}) {
  return request<void>(AuthEndpoints.passwordReset, 'POST', payload, false);
}

/** 首登强制改密 / 个人中心改密（带旧密码，需登录态；改后服务端清 must_change 标记）。 */
export function changeMerchantPassword(oldPassword: string, newPassword: string) {
  return request<void>(MerchantEndpoints.passwordChange, 'POST', { oldPassword, newPassword });
}

/** 上传响应 data 须为有效附件（M-19） */
function parseFileAttachmentDto(
  data: unknown
): import('@aicabinet/shared-types').FileAttachmentDto | null {
  if (!data || typeof data !== 'object') return null;
  const row = data as Record<string, unknown>;
  const fileId = Number(row.fileId);
  if (!Number.isFinite(fileId) || fileId <= 0) return null;
  const out: import('@aicabinet/shared-types').FileAttachmentDto = { fileId };
  if (row.fileName != null) out.fileName = String(row.fileName);
  if (row.contentType != null) out.contentType = String(row.contentType);
  if (row.fileSize != null && Number.isFinite(Number(row.fileSize))) {
    out.fileSize = Number(row.fileSize);
  }
  if (row.url != null) out.url = String(row.url);
  return out;
}

/**
 * @deprecated 请从 `@/utils/soft-fallback` 导入；此处 re-export 兼容旧引用。
 */
export { softFallback } from '@/utils/soft-fallback';

/** 鉴权 multipart 上传；两处凭证上传共用，避免重复 try/catch 解析。
 *  接口层审计（2026-10-20）H3：401 对齐 JSON 层——静默刷新后重试一次，仍失败才登出。 */
function uploadMerchantAuthedFile(
  url: string,
  filePath: string,
  formData?: Record<string, string>
): Promise<import('@aicabinet/shared-types').FileAttachmentDto> {
  return uploadMerchantAuthedFileOnce(url, filePath, formData).catch(async (e) => {
    if (e instanceof Error && e.message === 'UPLOAD_AUTH_EXPIRED') {
      const ok = await refreshTokenSilently(mpApiSession).catch(() => false);
      if (ok) {
        // R2-B11：重试仍 401（如账号被禁）也不让哨兵码漏到页面；对齐 uploadJiangyiCapturePhoto
        return uploadMerchantAuthedFileOnce(url, filePath, formData).catch((retryErr) => {
          if (retryErr instanceof Error && retryErr.message === 'UPLOAD_AUTH_EXPIRED') {
            throw handleUnauthorized();
          }
          throw retryErr;
        });
      }
      throw handleUnauthorized();
    }
    throw e;
  });
}

function uploadMerchantAuthedFileOnce(
  url: string,
  filePath: string,
  formData?: Record<string, string>
): Promise<import('@aicabinet/shared-types').FileAttachmentDto> {
  return new Promise((resolve, reject) => {
    if (!isMerchantLoggedIn()) {
      reject(new Error('请先登录'));
      return;
    }
    const header: Record<string, string> = {
      'X-Requested-With': 'XMLHttpRequest',
      // R18 接缝：上传不走 mpRequest，不带此头则后端 413/400 不包装为 200+code，
      // 非 2xx 在部分 mp 运行时走 fail 丢 body，超限话术变「网络错误」。
      'X-Error-Mode': '200-json'
    };
    const token = getToken();
    if (token) header.Authorization = 'Bearer ' + token;
    uni.uploadFile({
      url,
      filePath,
      name: 'file',
      formData,
      header,
      // #ifdef H5
      withCredentials: true,
      // #endif
      timeout: 30_000,
      success(res) {
        try {
          const body = JSON.parse(String(res.data || '{}')) as {
            code?: number;
            message?: string;
            data?: unknown;
          };
          // R18 接缝：X-Error-Mode 包装后 HTTP 恒 200，真实状态在 body.code，
          // 401 须还原成哨兵走静默刷新重试（与消费端同口径），否则变「上传失败 (200)」
          if (res.statusCode === 401 || body?.code === 401) {
            reject(new Error('UPLOAD_AUTH_EXPIRED'));
            return;
          }
          const attachment = parseFileAttachmentDto(body?.data);
          if (res.statusCode >= 200 && res.statusCode < 300 && body?.code === 0 && attachment) {
            resolve(attachment);
            return;
          }
          reject(new Error(localizeApiMessage(body?.message, `上传失败 (${res.statusCode})`)));
        } catch {
          // 非 JSON 的真 401 同样走刷新重试，不降级成解析失败
          reject(new Error(res.statusCode === 401 ? 'UPLOAD_AUTH_EXPIRED' : '上传响应解析失败'));
        }
      },
      fail() {
        // 不带原始 errMsg（第五轮门禁类 D）：uploadFile:fail 类英文平台串不上浮
        reject(new Error('网络错误'));
      }
    });
  });
}

export function uploadReplenishmentEvidenceFile(
  taskId: number,
  filePath: string
): Promise<import('@aicabinet/shared-types').FileAttachmentDto> {
  return uploadMerchantAuthedFile(
    merchantAbsUrl(MerchantEndpoints.replenishmentTaskEvidence(taskId)),
    filePath
  );
}

/** 盘点现场照片上传（V349，refType=STOCKTAKE）。 */
export function uploadStocktakeEvidenceFile(
  stocktakeId: number,
  filePath: string
): Promise<import('@aicabinet/shared-types').FileAttachmentDto> {
  return uploadMerchantAuthedFile(
    merchantAbsUrl(MerchantEndpoints.warehouseStocktakeEvidence(stocktakeId)),
    filePath
  );
}

/** 营业执照照片上传（资质提交前置）：返回站内私有媒体 url，回填资质提交。 */
export function uploadBusinessLicenseFile(
  merchantId: string,
  filePath: string
): Promise<import('@aicabinet/shared-types').FileAttachmentDto> {
  return uploadMerchantAuthedFile(
    merchantAbsUrl(MerchantEndpoints.qualificationBusinessLicense),
    filePath,
    { merchantId }
  );
}

/**
 * 营业执照照片预览本地路径：站内私有媒体须带 Bearer 下载（image 标签不能），
 * 外链直用。失败返回 ''，展示层回退「已上传」文案。
 */
export async function downloadBusinessLicenseFile(url?: string | null): Promise<string> {
  const value = String(url || '').trim();
  if (!value) return '';
  if (isAbsoluteHttpUrl(value)) return value;
  try {
    return await downloadAuthedFile(merchantAbsUrl(value));
  } catch {
    return '';
  }
}

/** Auth-aware download for evidence stream URLs (image tags cannot send Bearer). */
export function downloadReplenishmentEvidenceFile(taskId: number, fileId: number): Promise<string> {
  return downloadAuthedFile(
    merchantAbsUrl(MerchantEndpoints.replenishmentTaskEvidenceFile(taskId, fileId))
  );
}

/** 盘点照片鉴权下载（image 标签无法携带 Bearer）。 */
export function downloadStocktakeEvidenceFile(
  stocktakeId: number,
  fileId: number
): Promise<string> {
  return downloadAuthedFile(
    merchantAbsUrl(MerchantEndpoints.warehouseStocktakeEvidenceFile(stocktakeId, fileId))
  );
}

/**
 * 争议证据本地临时路径缓存：FIFO 上限 50（2026-10-23 第四轮审计，
 * 同 C 端 BoundedFifoCache 口径）。Map 保持插入序，超限逐出最旧——
 * 此前无上限，长会话浏览争议图会无界增长；临时文件被系统回收后
 * 展示层 image error 会回退占位，不影响正确性。
 */
const DISPUTE_EVIDENCE_CACHE_MAX = 50;
const disputeEvidenceLocalCache = new Map<string, string>();

function cacheDisputeEvidence(key: string, local: string) {
  disputeEvidenceLocalCache.set(key, local);
  while (disputeEvidenceLocalCache.size > DISPUTE_EVIDENCE_CACHE_MAX) {
    const oldest = disputeEvidenceLocalCache.keys().next().value;
    if (oldest === undefined) break;
    disputeEvidenceLocalCache.delete(oldest);
  }
}

function isAbsoluteHttpUrl(url: string): boolean {
  return url.startsWith('http://') || url.startsWith('https://');
}

/** 预签名 URL 自带鉴权：不加 Bearer（避免与对象存储签名冲突），直接下载。 */
function downloadPlainFile(url: string, timeoutMs = 60_000): Promise<string> {
  return new Promise((resolve, reject) => {
    uni.downloadFile({
      url,
      timeout: timeoutMs,
      success(res) {
        if (res.statusCode >= 200 && res.statusCode < 300 && res.tempFilePath) {
          resolve(res.tempFilePath);
          return;
        }
        reject(new Error(`下载失败 (${res.statusCode})`));
      },
      fail() {
        reject(new Error('下载失败'));
      }
    });
  });
}

/**
 * 争议证据图：下载到本地临时路径（image 标签无法携带 Bearer）。
 * 失败/无 url 返回 ''，由展示层回退占位——不把 token 拼进 URL（防泄露，对齐 C 端 dispute-evidence）。
 *
 * MA-R3-1：MinIO 部署下后端 `toMerchantEvidenceDto` 下发的是**绝对预签名 URL**（自带鉴权），
 * 不能再拼 API 基址（否则变成 `https://api…/https://minio…` 必失败、证据图静默空白）；
 * 只有本地 file:// 存储才回落相对路径，需拼基址并带 Bearer。
 */
export async function downloadDisputeEvidence(img: {
  fileId?: number;
  url?: string;
}): Promise<string> {
  const url = String(img?.url || '').trim();
  if (!url) return '';
  const cacheKey = String(img.fileId ?? url);
  const cached = disputeEvidenceLocalCache.get(cacheKey);
  if (cached) return cached;
  try {
    const local = isAbsoluteHttpUrl(url)
      ? await downloadPlainFile(url)
      : await downloadAuthedFile(merchantAbsUrl(url));
    cacheDisputeEvidence(cacheKey, local);
    return local;
  } catch {
    return '';
  }
}

/** 柜间对比行（GET /merchant/analytics/device-compare，第六轮收口）。金额整数分；
 * sellThroughRate 在架为 0 时 null，coverDays 窗口零销量时 null，均不得按 0 展示。 */
export interface MerchantDeviceCompareRow {
  deviceId: string;
  deviceName?: string;
  onlineStatus?: string;
  salesLocked?: boolean;
  windowDays?: number;
  revenueCents: number;
  cogsCents?: number;
  grossMarginCents: number;
  grossMarginRate?: number | null;
  orderCount: number;
  avgOrderCents?: number;
  itemQty?: number;
  onShelfSkuCount?: number;
  soldSkuCount?: number;
  sellThroughRate?: number | null;
  stockQty?: number;
  coverDays?: number | null;
}

/** P0 离线/停售告警活跃行（GET /merchant/incident-alerts，含 ACKED）。
 * status: PENDING=待送达补报中，SENT=已推送待确认，ACKED=已确认（停补报/短信兜底）。 */
export interface MerchantIncidentAlert {
  id?: number;
  deviceId: string;
  alertType: string;
  status: string;
  title?: string;
  detail?: string;
  firstSeenAt?: string;
  merchantSentAt?: string | null;
  ackedAt?: string | null;
  ackedByUserId?: number | null;
  smsCount?: number;
}

/**
 * 开门柜盘点提交请求：shared-types 的 MerchantDoorStocktakeRequest（OpenAPI 生成物）
 * 尚未包含后端 DTO 已收的 deviceId/clientRequestNo/responsibleParty 三字段，
 * 在此交叉声明补齐（与 MerchantDoorStocktakeRequest.java 同口径，均为可选：
 * deviceId 防串柜绑定、clientRequestNo 提交意图幂等键、responsibleParty 盘亏责任方）。
 * OpenAPI regen 后生成物带上三字段时删本交叉声明、直接用生成类型。
 */
export type MerchantDoorStocktakeSubmitRequest =
  import('@aicabinet/shared-types').MerchantDoorStocktakeRequest & {
    deviceId?: string;
    clientRequestNo?: string;
    responsibleParty?: 'MERCHANT' | 'SUPPLIER' | 'LOGISTICS' | 'NONE' | 'UNDETERMINED';
  };

export const merchantApi = {
  me: () => request<import('@aicabinet/shared-types').MerchantMe>(MerchantEndpoints.me),
  /** 提现实名状态（同一 user 账号；运营号段会返回业务错误，调用方需软失败） */
  account: () => request<import('@aicabinet/shared-types').AccountDto>(MerchantEndpoints.account),
  verifyIdentity: (body: import('@aicabinet/shared-types').VerifyIdentityRequest) =>
    request<import('@aicabinet/shared-types').AccountDto>(
      MerchantEndpoints.accountVerify,
      'POST',
      body
    ),
  stats: () =>
    request<import('@aicabinet/shared-types').OpenApiMerchantDashboardStatsDto>(
      MerchantEndpoints.stats
    ),
  trend: (days = 7) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantTrendDto>(
      MerchantEndpoints.trend(days)
    ),
  devices: () =>
    request<import('@aicabinet/shared-types').MerchantDeviceInfo[]>(MerchantEndpoints.devices),
  /** CB-050：柜机完整详情（DeviceDetailDto=device+metrics+slots+inventory） */
  deviceDetail: (id: string) =>
    request<import('@aicabinet/shared-types').OpenApiDeviceDetailDto>(
      MerchantEndpoints.deviceDetail(id)
    ),
  deviceSettings: (id: string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantDeviceSettingsDto>(
      MerchantEndpoints.deviceSettings(id)
    ),
  updateDeviceSettings: (
    id: string,
    body: import('@aicabinet/shared-types').OpenApiUpdateMerchantDeviceSettingsRequest
  ) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantDeviceSettingsDto>(
      MerchantEndpoints.deviceSettings(id),
      'PATCH',
      body
    ),
  /** CB-050 扩展：柜机盘点凭证上传（返回附件含 url，回填盘点请求 photoEvidenceUrl） */
  uploadDeviceStocktakeEvidenceFile: (deviceId: string, filePath: string) =>
    uploadMerchantAuthedFile(
      merchantAbsUrl(MerchantEndpoints.deviceStocktakeEvidence(deviceId)),
      filePath
    ),
  /** 盘点开门（2026-10-28）：仅开门柜；先扫码选中柜机（人在柜边）再调用 */
  openStocktakeDoor: (id: string) =>
    request<import('@aicabinet/shared-types').SessionDto>(
      MerchantEndpoints.deviceStocktakeDoor(id),
      'POST'
    ),
  /** 开门柜盘点提交：逐商品实盘覆盖式调账，返回逐行差值 */
  submitDoorStocktake: (id: string, body: MerchantDoorStocktakeSubmitRequest) =>
    request<import('@aicabinet/shared-types').MerchantDoorStocktakeResult>(
      MerchantEndpoints.deviceDoorStocktake(id),
      'POST',
      body
    ),
  /** CB-050 扩展：理货记录-配货（补货任务行粒度） */
  deviceTallyRecords: (id: string, page = 0, size = 20, days = 30) =>
    request<import('@aicabinet/shared-types').OpenApiPageResultTallyRecordRowDto>(
      MerchantEndpoints.deviceTallyRecords(id, page, size, days)
    ),
  /** CB-050 扩展：理货记录-盘点（AISLE_AUDIT 事件流） */
  deviceStocktakeEvents: (id: string, page = 0, size = 20) =>
    request<import('@aicabinet/shared-types').OpenApiPageResultDeviceOpsEventDto>(
      MerchantEndpoints.deviceStocktakeEvents(id, page, size)
    ),
  /** CB-050 扩展：可切换组织列表（绑定商户 + 下级树） */
  orgs: () => request<import('@aicabinet/shared-types').MerchantOrgDto[]>(MerchantEndpoints.orgs),

  /** CB-050：柜机详情 KPI 汇总（今日销售额/今日订单量/本月销售额） */
  deviceSalesSummary: (id: string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantDeviceSalesSummaryDto>(
      MerchantEndpoints.deviceSalesSummary(id)
    ),
  /** CB-050：设备控制指令（merchant:device:control，白名单 LOCK/UNLOCK/REBOOT） */
  deviceCommand: (id: string, body: { command: string; reason?: string }) =>
    request<import('@aicabinet/shared-types').OpenApiDeviceOpsCommandResultDto>(
      MerchantEndpoints.deviceCommand(id),
      'POST',
      body
    ),
  /** CB-077：设备侧故障单（固件自报，如摄像头打开失败），reported_at 降序 */
  deviceFaultOrders: (id: string, limit = 20) =>
    request<DeviceFaultOrderItem[]>(MerchantEndpoints.deviceFaultOrders(id, limit)),
  /** 将邑绑定判定（开门柜判据：盘点/补货/柜机详情共用）；旧采集模式进出已退场 */
  jiangyiGatherStatus: (id: string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantGatherStatusDto>(
      MerchantEndpoints.jiangyiGatherStatus(id)
    ),
  pricing: (deviceId?: string) => {
    const path = deviceId
      ? MerchantEndpoints.pricingSkusByDevice(deviceId)
      : MerchantEndpoints.pricingSkus;
    return request<import('@aicabinet/shared-types').MerchantSkuPricing[]>(path);
  },
  updatePricing: (
    skuId: string,
    body: { deviceId: string; priceCents: number | null; expectedVersion?: number | null }
  ) =>
    request<import('@aicabinet/shared-types').MerchantSkuPricing>(
      MerchantEndpoints.pricingSku(skuId),
      'PATCH',
      body
    ),
  /** V677：商户端商品下架（scope=CABINET 仅本柜 / STORE 全店；deviceId 为锚点柜机） */
  offShelfPricing: (skuId: string, body: { scope: 'CABINET' | 'STORE'; deviceId: string }) =>
    request<import('@aicabinet/shared-types').MerchantSkuShelfResult>(
      MerchantEndpoints.pricingSkuOffShelf(skuId),
      'POST',
      body
    ),
  /** V677：商户端商品上架/恢复（STORE 只恢复全店下架带走的柜机，不复活此前单柜下架的柜） */
  onShelfPricing: (skuId: string, body: { scope: 'CABINET' | 'STORE'; deviceId: string }) =>
    request<import('@aicabinet/shared-types').MerchantSkuShelfResult>(
      MerchantEndpoints.pricingSkuOnShelf(skuId),
      'POST',
      body
    ),
  /** 第四轮 B2：勾选多柜同价批量保存，逐条回结果（单条失败不整批回滚） */
  batchUpdatePricing: (
    items: {
      deviceId: string;
      skuId: string;
      priceCents: number | null;
      expectedVersion?: number | null;
    }[]
  ) =>
    request<import('@aicabinet/shared-types').BatchMerchantSkuPriceResult>(
      MerchantEndpoints.pricingSkuBatch,
      'POST',
      { items }
    ),
  workbench: () =>
    request<import('@aicabinet/shared-types').MerchantWorkbench>(MerchantEndpoints.workbench),
  opsConfig: (merchantId?: string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantOpsConfigDto>(
      merchantId
        ? `${MerchantEndpoints.opsConfig}?merchantId=${encodeURIComponent(merchantId)}`
        : MerchantEndpoints.opsConfig
    ),
  saveOpsConfig: (
    body: import('@aicabinet/shared-types').OpenApiMerchantOpsConfigDto,
    merchantId?: string
  ) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantOpsConfigDto>(
      merchantId
        ? `${MerchantEndpoints.opsConfig}?merchantId=${encodeURIComponent(merchantId)}`
        : MerchantEndpoints.opsConfig,
      'PUT',
      body
    ),
  listAnnouncements: () =>
    request<import('@aicabinet/shared-types').AnnouncementDto[]>(MerchantEndpoints.announcements),
  getAnnouncement: (id: number) =>
    request<import('@aicabinet/shared-types').AnnouncementDto>(MerchantEndpoints.announcement(id)),
  teamUsers: () =>
    request<import('@aicabinet/shared-types').MerchantUserDto[]>(MerchantEndpoints.teamUsers),
  teamRoles: () =>
    request<import('@aicabinet/shared-types').MerchantTeamRoleDto[]>(MerchantEndpoints.teamRoles),
  createTeamUser: (body: {
    phoneNumber: string;
    password: string;
    displayName?: string;
    roleKey?: string;
    merchantId?: string;
  }) =>
    request<import('@aicabinet/shared-types').MerchantUserDto>(
      MerchantEndpoints.teamUsers,
      'POST',
      // M15：邀请只绑当前组织商户（未切组织且多商户时后端 400 引导先切换）
      { ...body, merchantId: body.merchantId ?? (getOrgFilter() || undefined) }
    ),
  updateTeamUser: (userId: number, body: { displayName?: string; roleKey?: string }) =>
    request<import('@aicabinet/shared-types').MerchantUserDto>(
      MerchantEndpoints.teamUser(userId),
      'PATCH',
      body
    ),
  disableTeamUser: (userId: number) =>
    request<import('@aicabinet/shared-types').MerchantUserDto>(
      MerchantEndpoints.teamUserDisable(userId),
      'POST'
    ),
  enableTeamUser: (userId: number) =>
    request<import('@aicabinet/shared-types').MerchantUserDto>(
      MerchantEndpoints.teamUserEnable(userId),
      'POST'
    ),
  resetTeamUserPassword: (userId: number, password: string) =>
    request<import('@aicabinet/shared-types').MerchantUserDto>(
      MerchantEndpoints.teamUserResetPassword(userId),
      'POST',
      { password }
    ),
  /** owner 转让：仅商户管理员可转给同商户在职成员，转让者降为店员（后端校验兜底） */
  transferTeamOwnership: (userId: number) =>
    request<import('@aicabinet/shared-types').MerchantUserDto>(
      MerchantEndpoints.teamUserTransferOwnership(userId),
      'POST'
    ),
  /** 账户状态（资质/退出/进件）自助只读，范围为绑定商户集 */
  accountStatus: () => request<MerchantAccountStatus>(MerchantEndpoints.accountStatus),
  /** 商户意见反馈：提交（idempotencyKey 防连点重复落单）/ 我的列表 / 撤回 / 满意度评价 */
  submitFeedback: (body: {
    feedbackType: string;
    content: string;
    contactInfo?: string;
    idempotencyKey?: string;
  }) => request<MerchantFeedbackRow>(MerchantEndpoints.feedback, 'POST', body),
  myFeedback: () => request<MerchantFeedbackRow[]>(MerchantEndpoints.feedbackMine),
  withdrawFeedback: (feedbackId: number) =>
    request<MerchantFeedbackRow>(MerchantEndpoints.feedbackWithdraw(feedbackId), 'POST'),
  rateFeedback: (feedbackId: number, rating: number, comment?: string) =>
    request<MerchantFeedbackRow>(MerchantEndpoints.feedbackRating(feedbackId), 'POST', {
      rating,
      comment: comment || undefined
    }),
  notifyPrefs: () =>
    request<import('@aicabinet/shared-types').OpenApiMerchantNotifyPrefDto>(
      MerchantEndpoints.notifyPrefs
    ),
  notifyWxBind: (code: string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantNotifyPrefDto>(
      MerchantEndpoints.notifyWxBind,
      'POST',
      {
        code
      }
    ),
  notifySubscribe: (alertTypes: string[]) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantNotifyPrefDto>(
      MerchantEndpoints.notifySubscribe,
      'POST',
      {
        alertTypes
      }
    ),
  notifyOfficialAccountBindTicket: () =>
    request<import('@aicabinet/shared-types').OpenApiWeChatOfficialBindTicketDto>(
      MerchantEndpoints.notifyOfficialAccountBindTicket,
      'POST'
    ),
  notifyWxUnbind: () =>
    request<import('@aicabinet/shared-types').OpenApiMerchantNotifyPrefDto>(
      MerchantEndpoints.notifyWxUnbind,
      'POST'
    ),
  notifyOfficialAccountUnbind: () =>
    request<void>(MerchantEndpoints.notifyOfficialAccountUnbind, 'POST'),
  notifyOfficialAccountStatus: () =>
    request<import('@aicabinet/shared-types').OpenApiWeChatOfficialBindingStatusDto>(
      MerchantEndpoints.notifyOfficialAccountStatus
    ),
  exceptions: (status = 'OPEN', page = 0, size = 100) =>
    request<
      import('@aicabinet/shared-types').PageResult<
        import('@aicabinet/shared-types').OpenApiOpsExceptionDto
      >
    >(MerchantEndpoints.exceptions(status, page, size)),
  /** OPEN + PROCESSING；默认最多各拉 3 页；首页可传 maxPages=1 降扇出（M4） */
  openExceptions: async (pageSize = 100, options?: { maxPages?: number }) => {
    type ExRow = import('@aicabinet/shared-types').OpenApiOpsExceptionDto;
    const size = Number.isFinite(pageSize) ? Math.min(Math.max(Math.floor(pageSize), 1), 100) : 100;
    const maxPages = options?.maxPages ?? OPEN_EXCEPTIONS_DEFAULT_MAX_PAGES;
    const mergePages = async (status: string) => {
      const first = await merchantApi.exceptions(status, 0, size);
      const items: ExRow[] = [...(first.items || [])];
      const total = first.total ?? items.length;
      const pages = exceptionPageCount({ total, pageSize: size, maxPages });
      let partialFailure = false;
      if (pages > 1) {
        // 后续页单页失败保留已拉到的页并明示部分失败，不得整侧归零少报待办
        const rest = await Promise.allSettled(
          Array.from({ length: pages - 1 }, (_, i) => merchantApi.exceptions(status, i + 1, size))
        );
        for (const next of rest) {
          if (next.status === 'fulfilled') items.push(...(next.value.items || []));
          else partialFailure = true;
        }
      }
      // 分页预算截断（total 超出 maxPages×size）与请求失败是两回事：单独标记，
      // 页面角标据此托底（首页只拉 1 页、待办页拉 3 页，不标记两页角标来回跳/少报）
      const truncated = total > pages * size;
      return { items, total, partialFailure, truncated };
    };
    // M-P2-11：允许单侧失败保留另一侧；双侧失败向上抛，由页面 softFallback/展示错误
    const settled = await Promise.allSettled([mergePages('OPEN'), mergePages('PROCESSING')]);
    const open =
      settled[0].status === 'fulfilled'
        ? settled[0].value
        : { items: [] as ExRow[], total: 0, partialFailure: true, truncated: false };
    const processing =
      settled[1].status === 'fulfilled'
        ? settled[1].value
        : { items: [] as ExRow[], total: 0, partialFailure: true, truncated: false };
    if (settled[0].status === 'rejected' && settled[1].status === 'rejected') {
      const reason = settled[0].reason;
      throw reason instanceof Error ? reason : new Error('异常列表加载失败');
    }
    const mergedItems = mergeExceptionRowsById(open.items, processing.items);
    return {
      items: mergedItems,
      // M-18 诚实口径：total=服务端两状态总数，shown=去重后实际已加载条数，
      // truncated=分页预算封顶。页面据此明示「仅显示最近 shown 条（共 total）」。
      shown: mergedItems.length,
      statusTotals: { OPEN: open.total || 0, PROCESSING: processing.total || 0 },
      total: (open.total || 0) + (processing.total || 0),
      // 单侧失败保留另一侧时必须明示部分失败，页面据此提示+角标不下降
      partialFailure:
        settled.some((r) => r.status === 'rejected') ||
        open.partialFailure ||
        processing.partialFailure,
      truncated: open.truncated || processing.truncated
    };
  },
  resolveInventoryException: (id: string, resolution: string) =>
    request(MerchantEndpoints.exceptionResolve(id), 'POST', {
      resolution
    }),
  analytics: (days = 30, deviceId?: string) =>
    request<import('@aicabinet/shared-types').MerchantAnalyticsOverview>(
      withQuery(MerchantEndpoints.analyticsOverview, { days, deviceId })
    ),
  salesReports: (dim = 'PRODUCT', fromDate?: string, toDate?: string, deviceId?: string) =>
    request<import('@aicabinet/shared-types').OpenApiSalesReportRowDto[]>(
      withQuery(MerchantEndpoints.analyticsSalesReports, { dim, fromDate, toDate, deviceId })
    ),
  /** 柜间对比专用接口（与经营分析 overview 同口径）；sort=revenue|margin|orders|sellThrough|cover */
  deviceCompare: (days = 30, sort?: string) =>
    request<MerchantDeviceCompareRow[]>(
      withQuery(MerchantEndpoints.analyticsDeviceCompare, { days, sort })
    ),
  /** P0 告警活跃列表（含已确认 ACKED，调用方过滤未确认）；需 merchant:alerts:view */
  incidentAlerts: () => request<MerchantIncidentAlert[]>(MerchantEndpoints.incidentAlerts),
  /** 确认 P0 告警（幂等）：acked=false 表示已恢复/无活跃行，调用方须明示并刷新，不得假成功 */
  ackIncidentAlert: (deviceId: string, alertType: string) =>
    request<{ acked: boolean }>(MerchantEndpoints.incidentAlertAck(deviceId, alertType), 'POST'),
  /**
   * 商户端公开配置（只含非敏感 UI 开关，如经营分析图表）。
   * 走匿名端点，故 `auth=false`。
   */
  merchantPublicConfig: () =>
    request<Record<string, string>>(MerchantEndpoints.publicMerchantConfig, 'GET', null, false),
  skuSales: (days = 30, deviceId?: string) =>
    request<import('@aicabinet/shared-types').MerchantSkuSales[]>(
      withQuery(MerchantEndpoints.analyticsSkuSales, { days, deviceId })
    ),
  skuVelocity: (deviceId: string) =>
    request<import('@aicabinet/shared-types').MerchantSkuVelocity[]>(
      MerchantEndpoints.analyticsVelocity(deviceId)
    ),
  aiInsight: (days = 30, deviceId?: string) =>
    request<import('@aicabinet/shared-types').MerchantAiInsight>(
      withQuery(MerchantEndpoints.analyticsAiInsight, { days, deviceId })
    ),
  expirySummary: () =>
    request<import('@aicabinet/shared-types').MerchantExpirySummary>(
      MerchantEndpoints.analyticsExpirySummary
    ),
  deviceTemperatureHistory: (deviceId: string, hours = 24) =>
    request<import('@aicabinet/shared-types').DeviceTemperatureReading[]>(
      MerchantEndpoints.deviceTemperatureHistory(deviceId, hours)
    ),
  pricingHistory: (deviceId?: string, skuId?: string) =>
    request<import('@aicabinet/shared-types').MerchantSkuPriceChange[]>(
      withQuery(MerchantEndpoints.pricingHistory, { deviceId, skuId })
    ),
  settlements: () =>
    request<import('@aicabinet/shared-types').MerchantSettlementOverview>(
      MerchantEndpoints.settlementsOverview
    ),
  lineWallet: () =>
    request<import('@aicabinet/shared-types').OpenApiLineWalletOverviewDto>(
      MerchantEndpoints.lineWallet
    ),
  lineWalletWithdraw: (body: { amountCents: number; requestNo?: string }) =>
    request(MerchantEndpoints.lineWalletWithdraw, 'POST', body),
  /** 多商户绑定时可指定 merchantId（后端 merchantOverview 校验归属） */
  wallet: (merchantId?: string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantWalletOverviewDto>(
      withQuery(MerchantEndpoints.wallet, { merchantId })
    ),
  /** 多商户绑定时必须显式带 merchantId，否则后端 400「请指定提现商户」（H53） */
  walletWithdraw: (body: { amountCents: number; requestNo?: string; merchantId?: string }) =>
    request(MerchantEndpoints.walletWithdraw, 'POST', body),
  /** 批次2 提现撤回：仅待审核可撤，冻结金额释放回可用余额 */
  walletWithdrawWithdraw: (requestId: number | string) =>
    request(MerchantEndpoints.walletWithdrawWithdraw(requestId), 'POST'),
  /** ⑤ 提现设置：收款账户列表（仅掩码） */
  walletPayoutAccounts: (merchantId?: string) =>
    request<import('@/utils/payout-account-settings').PayoutAccountItem[]>(
      withQuery(MerchantEndpoints.walletPayoutAccounts, { merchantId })
    ),
  walletPayoutAccountCreate: (body: {
    merchantId?: string;
    accountType: string;
    channel: string;
    accountName: string;
    accountNo: string;
    asDefault?: boolean;
    clientRequestNo: string;
  }) =>
    request<import('@/utils/payout-account-settings').PayoutAccountItem>(
      MerchantEndpoints.walletPayoutAccounts,
      'POST',
      body
    ),
  walletPayoutAccountUpdate: (
    accountId: number | string,
    body: {
      merchantId?: string;
      accountType: string;
      channel: string;
      accountName: string;
      accountNo?: string;
      expectedVersion: number;
    }
  ) =>
    request<import('@/utils/payout-account-settings').PayoutAccountItem>(
      MerchantEndpoints.walletPayoutAccount(accountId),
      'PUT',
      body
    ),
  walletPayoutAccountSetDefault: (
    accountId: number | string,
    body: { merchantId?: string; expectedVersion?: number }
  ) => request(MerchantEndpoints.walletPayoutAccountDefault(accountId), 'POST', body),
  walletPayoutAccountDisable: (
    accountId: number | string,
    body: { merchantId?: string; expectedVersion?: number }
  ) => request(MerchantEndpoints.walletPayoutAccountDisable(accountId), 'POST', body),
  /** 线长提现撤回：仅待审核可撤（与商户同构） */
  lineWalletWithdrawWithdraw: (requestId: number | string) =>
    request(MerchantEndpoints.lineWalletWithdrawWithdraw(requestId), 'POST'),
  /** 租赁押金商户只读 + 事件 */
  rentalDeposits: () => request<MerchantRentalDeposit[]>(MerchantEndpoints.rentalDeposits),
  rentalDepositEvents: (depositId: number | string) =>
    request<MerchantRentalDepositEvent[]>(MerchantEndpoints.rentalDepositEvents(depositId)),
  /** 报损/临期下架发起（责任方待认定，走分级审批） */
  deviceWriteOff: (
    deviceId: string,
    body: {
      skuId: string;
      quantity: number;
      batchNo?: string;
      reasonCode: string;
      note?: string;
      /** V671/V672 幂等键：同键同载荷回放原单防重复扣库存 */
      idempotencyKey?: string;
    }
  ) =>
    request<{ docNo: string; pendingApproval: boolean; totalCostCents: number }>(
      MerchantEndpoints.deviceWriteOff(deviceId),
      'POST',
      body
    ),
  /** 调拨单（调入仓在本人范围）+ 逐行收货 */
  warehouseTransfers: (status?: string) =>
    request<MerchantWarehouseTransfer[]>(
      withQuery(MerchantEndpoints.warehouseTransfers, { status })
    ),
  warehouseTransferReceive: (
    transferId: number | string,
    lines: Array<{
      lineId: number;
      receivedQty: number;
      lossQty: number;
      returnedQty: number;
      lossReason?: string;
    }>
  ) =>
    request<MerchantWarehouseTransfer>(
      MerchantEndpoints.warehouseTransferReceive(transferId),
      'POST',
      { lines }
    ),
  /** 线长推广任务本人只读 */
  linePromoTasks: (status?: string) =>
    request<{ items: MerchantLinePromoTask[]; total: number }>(
      withQuery(MerchantEndpoints.linePromoTasks, { status, page: 0, size: 50 })
    ),
  /** 资质提交/重提（落 PENDING 待运营审核） */
  qualificationSubmit: (body: {
    merchantId: string;
    legalPerson: string;
    businessLicenseUrl: string;
  }) => request<MerchantAccountStatusRow>(MerchantEndpoints.qualificationSubmit, 'POST', body),
  /** 进件自助建单/重提（强制提交审批，仅登记） */
  onboardingSubmit: (body: {
    merchantId: string;
    channel: string;
    externalMchId?: string;
    externalRef?: string;
    note?: string;
  }) => request(MerchantEndpoints.onboardingSubmit, 'POST', body),
  dailySettlements: (from: string, to: string) =>
    request<import('@aicabinet/shared-types').MerchantDailySettlement[]>(
      MerchantEndpoints.settlementsDaily(from, to)
    ),
  settlementBatches: (from: string, to: string) =>
    request<import('@aicabinet/shared-types').MerchantSettlementBatch[]>(
      MerchantEndpoints.settlementsBatches(from, to)
    ),
  /** 商户月度结算单（V330 CB-020）：from/to 为 yyyy-MM，可省略走后端默认近 12 个月 */
  monthlySettlementBills: (from?: string, to?: string) =>
    request<import('@aicabinet/shared-types').MerchantSettlementBillDto[]>(
      withQuery(MerchantEndpoints.settlementsMonthlyBills, { from, to })
    ),
  /** 商户管理员确认月结单：回传页面商户分成合计（分）二次确认，幂等 */
  confirmSettlementBill: (billNo: string, expectedMerchantCents: number) =>
    request<{ billNo: string; status: string; confirmedAt?: string | null }>(
      MerchantEndpoints.settlementBillConfirm(billNo),
      'POST',
      { expectedMerchantCents }
    ),
  /** 商户管理员提出结算异议：进争议队列不自动改账，重复提出返回同一处理单 */
  objectSettlementBill: (billNo: string, reason: string) =>
    request<{
      billNo: string;
      status: string;
      exceptionId?: string | null;
      alreadyOpen: boolean;
    }>(MerchantEndpoints.settlementBillObjection(billNo), 'POST', { reason }),
  /** 商户账单（图4 对照，2026-10-15）：销售报表口径，month=yyyy-MM，deviceId 空=全部设备 */
  monthlyBill: (month: string, deviceId?: string) =>
    request<import('@aicabinet/shared-types').MerchantMonthlyBill>(
      MerchantEndpoints.settlementsMonthlyBill(month, deviceId)
    ),
  revenueSplits: (page = 0, size = 50, status?: string, from?: string, to?: string) =>
    request<
      import('@aicabinet/shared-types').PageResult<import('@aicabinet/shared-types').RevenueSplit>
    >(withQuery(MerchantEndpoints.revenueSplits, { page, size, status, from, to })),
  // 导出与列表同范围（高危 20，判据见 org-filter.resolveExportMerchantId）：
  // 订单列表带 merchantId、柜机列表按组织过滤 ⇒ 导出缺省跟随组织（'org'）；
  // 结算/分账列表后端不接受 merchantId、恒全量 ⇒ 导出缺省不得按组织收窄（'all'），
  // 否则看着全量列表导出却只有所选组织。显式传 merchantId 一律尊重。
  exportSettlementsUrl: (from: string, to: string, merchantId?: string) =>
    merchantAbsUrl(
      MerchantEndpoints.settlementsExport(
        from,
        to,
        resolveExportMerchantId('all', merchantId, getOrgFilter())
      )
    ),
  exportOrdersUrl: (deviceId?: string, merchantId?: string) =>
    merchantAbsUrl(
      MerchantEndpoints.ordersExport(
        deviceId,
        resolveExportMerchantId('org', merchantId, getOrgFilter())
      )
    ),
  exportSplitsUrl: (status?: string, from?: string, to?: string, merchantId?: string) =>
    merchantAbsUrl(
      MerchantEndpoints.splitsExport(
        status,
        from,
        to,
        resolveExportMerchantId('all', merchantId, getOrgFilter())
      )
    ),
  exportDeviceReportsUrl: (merchantId?: string) =>
    merchantAbsUrl(
      MerchantEndpoints.deviceReportsExport(
        resolveExportMerchantId('org', merchantId, getOrgFilter())
      )
    ),
  // 2026-12-09：带 deviceId——导出与页面当前货柜保持一致（此前恒为全部柜）
  exportSalesReportsUrl: (
    dim = 'PRODUCT',
    fromDate?: string,
    toDate?: string,
    deviceId?: string,
    merchantId?: string
  ) =>
    merchantAbsUrl(
      withQuery(MerchantEndpoints.analyticsSalesReportsExport, {
        dim,
        fromDate,
        toDate,
        deviceId,
        // 经营分析/销售报表列表恒全量（后端不接受 merchantId），导出同口径不按组织收窄
        merchantId: resolveExportMerchantId('all', merchantId, getOrgFilter())
      })
    ),
  replenishmentSuggestions: (deviceId: string) =>
    request<OpenApiReplenishmentSuggestDto[]>(MerchantEndpoints.replenishmentSuggestions(deviceId)),
  replenishmentWarehouseStock: (deviceId: string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantWarehouseStockDto[]>(
      MerchantEndpoints.replenishmentWarehouseStock(deviceId)
    ),
  getTaxProfile: (merchantId: string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantTaxProfileDto>(
      MerchantEndpoints.taxProfileByMerchant(merchantId)
    ),
  saveTaxProfile: (body: import('@aicabinet/shared-types').OpenApiMerchantTaxProfileDto) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantTaxProfileDto>(
      MerchantEndpoints.taxProfile,
      'PUT',
      body
    ),
  myReplenishmentEfficiency: () =>
    request<OpenApiMerchantReplenishmentEfficiencyDto>(MerchantEndpoints.replenishmentEfficiency),
  /** 缺货巡柜聚合：货道级统一口径（与 admin 缺货看板同源），后端已按缺口排序取前 5 */
  shortageSummary: () =>
    request<import('@aicabinet/shared-types').OpenApiMerchantShortageSummaryDto[]>(
      MerchantEndpoints.replenishmentShortageSummary
    ),
  /** 自主补货：直接生成补货任务并领货上柜（无审批） */
  selfInitiateReplenishment: (
    body: import('@aicabinet/shared-types').OpenApiMerchantSelfReplenishRequest
  ) =>
    request<import('@aicabinet/shared-types').OpenApiReplenishmentTaskDto>(
      MerchantEndpoints.replenishmentSelfInitiate,
      'POST',
      body
    ),
  replenishmentTasks: (status?: string, page?: number, size?: number) => {
    const path = withQuery(MerchantEndpoints.replenishmentTasks, {
      status,
      page,
      size
    });
    return request<import('@aicabinet/shared-types').OpenApiReplenishmentTaskDto[]>(path);
  },
  /** 首页备货清单（CB-072/073）：按柜机分模块；数量口径=支，cases/remainUnits 由 pack_qty 换算 */
  replenishmentPrepList: () =>
    request<import('@aicabinet/shared-types').OpenApiMerchantPrepGroupDto[]>(
      MerchantEndpoints.replenishmentPrepList
    ),
  /**
   * 备货单预览（A 方案，2026-10-29）：逐柜「补满」建议（上限−实际−已领未上柜），事前规划视图。
   * includeZero=true ⇒ 柜内全量在架商品（手动生成页，建议量 0 也列）；默认只列有缺口的行（备货单页）。
   */
  replenishmentPrepPreview: (includeZero = false) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantPrepPreviewGroupDto[]>(
      includeZero
        ? `${MerchantEndpoints.replenishmentPrepPreview}?includeZero=true`
        : MerchantEndpoints.replenishmentPrepPreview
    ),
  /** 商品库/模板导出（CB-109）：返回绝对 URL，交给 downloadAuthedFile 鉴权下载；query 为 toQuery 纯字符串（不传 page/size） */
  productLibraryItemsExportUrl: (query: string = '') =>
    merchantAbsUrl(MerchantEndpoints.productLibraryExport(query)),
  distributionTemplatesExportUrl: (query: string = '') =>
    merchantAbsUrl(MerchantEndpoints.distributionTemplatesExport(query)),
  /** 备货单列表（CB-104）：status=DRAFT 待锁定 / LOCKED 已锁定；返回信封带 total/truncated */
  prepOrders: (status?: string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantPrepOrderListDto>(
      status ? MerchantEndpoints.prepOrdersByStatus(status) : MerchantEndpoints.prepOrders
    ),
  /** 一键生成（按柜）：同柜已有 DRAFT 时幂等返回原单 */
  generatePrepOrder: (deviceId: string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantPrepOrderDetailDto>(
      MerchantEndpoints.prepOrderGenerate(deviceId),
      'POST'
    ),
  prepOrderDetail: (id: number | string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantPrepOrderDetailDto>(
      MerchantEndpoints.prepOrder(id)
    ),
  /** 保存（全量）：改确认值 / 加品 / 批量移除 */
  savePrepOrderItems: (
    id: number | string,
    // M21/M-6：expectedItemsVersion 明细乐观令牌、remark 备货备注（生成类型待 openapi 同步，先拓宽）
    body: import('@aicabinet/shared-types').OpenApiMerchantPrepOrderSaveRequest & {
      expectedItemsVersion?: string;
      remark?: string;
    }
  ) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantPrepOrderDetailDto>(
      MerchantEndpoints.prepOrderItems(id),
      'PUT',
      body
    ),
  /** 锁定：建补货任务与出库（后端幂等，重复锁定回放同一任务） */
  /** B5 批量锁定备货单：逐单结果，失败不连坐 */
  batchLockPrepOrders: (prepOrderIds: number[]) =>
    request<{ id: number; ok: boolean; message: string }[]>(
      MerchantEndpoints.prepOrdersBatchLock,
      'POST',
      { prepOrderIds }
    ),
  lockPrepOrder: (id: number | string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantPrepOrderDetailDto>(
      MerchantEndpoints.prepOrderLock(id),
      'POST'
    ),
  /** 撤销：DRAFT 直接作废；LOCKED 先取消未开始的补货任务 */
  cancelPrepOrder: (id: number | string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantPrepOrderDetailDto>(
      MerchantEndpoints.prepOrderCancel(id),
      'POST'
    ),
  /** 跨单按商品汇总（CB-104「汇总」）：全部未撤销单按 SKU 合并；merchantId 非空时按所选组织收窄 */
  prepOrderSummary: (merchantId?: string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantPrepSummaryDto>(
      MerchantEndpoints.prepOrderSummary(merchantId)
    ),
  /** 扫码柜机归属校验：须在当前账号 FIELD 管辖范围 */
  assertReplenishmentDeviceAccess: (deviceId: string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantReplenishmentDeviceAccessDto>(
      MerchantEndpoints.replenishmentDeviceAccess(deviceId)
    ),
  /** 补货开门状态：以服务端会话为准 */
  replenishmentDoorSession: (taskId: number) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantReplenishmentDoorSessionDto>(
      MerchantEndpoints.replenishmentDoorSession(taskId)
    ),
  replenishmentTaskLines: (taskId: number) =>
    request<import('@aicabinet/shared-types').OpenApiReplenishmentTaskLineDto[]>(
      MerchantEndpoints.replenishmentTaskLines(taskId)
    ),
  /** D28-A5：开门柜可补量下发（空数组=不设限：货道柜或台账未配容量） */
  replenishmentTaskHeadroom: (taskId: number) =>
    request<import('@aicabinet/shared-types').OpenApiReplenishmentHeadroomDto[]>(
      MerchantEndpoints.replenishmentTaskHeadroom(taskId)
    ),
  checkInReplenishmentTask: (
    taskId: number,
    body?: import('@aicabinet/shared-types').OpenApiReplenishmentCheckInRequest
  ) =>
    request<import('@aicabinet/shared-types').OpenApiReplenishmentTaskDto>(
      MerchantEndpoints.replenishmentTaskCheckIn(taskId),
      'POST',
      body || {}
    ),
  /** 补货员开门：签到后调用，绑定补货任务，不产生消费者账单 */
  openReplenishmentDoor: (taskId: number) =>
    request<import('@aicabinet/shared-types').OpenApiSessionDto>(
      MerchantEndpoints.replenishmentTaskOpenDoor(taskId),
      'POST'
    ),
  confirmReplenishmentLines: (
    taskId: number,
    lines: import('@aicabinet/shared-types').OpenApiReplenishmentTaskLineDto[]
  ) =>
    request<import('@aicabinet/shared-types').OpenApiReplenishmentTaskLineDto[]>(
      MerchantEndpoints.replenishmentTaskLines(taskId),
      'POST',
      { lines } satisfies import('@aicabinet/shared-types').OpenApiSubmitReplenishmentLinesRequest
    ),
  completeReplenishmentTask: (
    taskId: number,
    /** CB-050 收尾：可选定位（证明到场，与盘点凭证定位同语义；后端写入完成审计） */
    location?: { latitude?: number; longitude?: number }
  ) =>
    request<import('@aicabinet/shared-types').OpenApiReplenishmentTaskDto>(
      MerchantEndpoints.replenishmentTaskComplete(taskId),
      'POST',
      location && (location.latitude != null || location.longitude != null) ? location : undefined
    ),
  /** CB-038 任务级取消：仅无已上架明细时可取消，已领未上柜的货由后端回仓 */
  cancelReplenishmentTask: (taskId: number) =>
    request<import('@aicabinet/shared-types').OpenApiReplenishmentTaskDto>(
      MerchantEndpoints.replenishmentTaskCancelEmpty(taskId),
      'POST'
    ),
  listReplenishmentEvidence: (taskId: number) =>
    request<import('@aicabinet/shared-types').FileAttachmentDto[]>(
      MerchantEndpoints.replenishmentTaskEvidence(taskId)
    ),
  uploadReplenishmentEvidence: (taskId: number, filePath: string) =>
    uploadReplenishmentEvidenceFile(taskId, filePath),
  downloadReplenishmentEvidence: (taskId: number, fileId: number) =>
    downloadReplenishmentEvidenceFile(taskId, fileId),
  // ── 仓库盘点（V349：仅本人负责的分仓，服务端二次校验） ──
  warehouseStocktakes: (query?: string) =>
    request<import('@aicabinet/shared-types').OpenApiPageResultStocktakeDto>(
      MerchantEndpoints.warehouseStocktakes(query)
    ),
  warehouseStocktakeCreate: (body: { mode: string; notes?: string }) =>
    request<import('@aicabinet/shared-types').OpenApiStocktakeDto>(
      MerchantEndpoints.warehouseStocktakeCreate,
      'POST',
      body
    ),
  warehouseStocktake: (stocktakeId: number) =>
    request<import('@aicabinet/shared-types').OpenApiStocktakeDto>(
      MerchantEndpoints.warehouseStocktake(stocktakeId)
    ),
  warehouseStocktakeUpdateLine: (
    stocktakeId: number,
    lineId: number,
    body: { countedQty: number | null; notes: string; diffReason: string | null }
  ) =>
    request<import('@aicabinet/shared-types').OpenApiStocktakeLineDto>(
      MerchantEndpoints.warehouseStocktakeLine(stocktakeId, lineId),
      'PUT',
      body
    ),
  /** 盘盈加行：账外实物补录（空仓建单后入口） */
  warehouseStocktakeSurplusLine: (
    stocktakeId: number,
    body: {
      skuId: string;
      batchNo: string;
      binId: number;
      countedQty: number;
      productionDate: string | null;
      expiryDate: string;
      diffReason: string | null;
      notes: string | null;
    }
  ) =>
    request<import('@aicabinet/shared-types').OpenApiStocktakeLineDto>(
      MerchantEndpoints.warehouseStocktakeSurplusLine(stocktakeId),
      'POST',
      body
    ),
  /** 盘盈加行可选货位（本人负责分仓启用货位） */
  warehouseStocktakeBins: (stocktakeId: number) =>
    request<Array<{ binId: number; binCode?: string; binName?: string; status?: string }>>(
      MerchantEndpoints.warehouseStocktakeBins(stocktakeId)
    ),
  warehouseStocktakeComplete: (stocktakeId: number) =>
    request<import('@aicabinet/shared-types').OpenApiStocktakeDto>(
      MerchantEndpoints.warehouseStocktakeComplete(stocktakeId),
      'POST'
    ),
  warehouseStocktakeCompleteAndAdjust: (stocktakeId: number) =>
    request<import('@aicabinet/shared-types').OpenApiStocktakeDto>(
      MerchantEndpoints.warehouseStocktakeCompleteAndAdjust(stocktakeId),
      'POST'
    ),
  warehouseStocktakeCancel: (stocktakeId: number) =>
    request<import('@aicabinet/shared-types').OpenApiStocktakeDto>(
      MerchantEndpoints.warehouseStocktakeCancel(stocktakeId),
      'POST'
    ),
  warehouseStocktakeEvidenceList: (stocktakeId: number) =>
    request<import('@aicabinet/shared-types').FileAttachmentDto[]>(
      MerchantEndpoints.warehouseStocktakeEvidence(stocktakeId)
    ),
  uploadStocktakeEvidence: (stocktakeId: number, filePath: string) =>
    uploadStocktakeEvidenceFile(stocktakeId, filePath),
  downloadStocktakeEvidence: (stocktakeId: number, fileId: number) =>
    downloadStocktakeEvidenceFile(stocktakeId, fileId),
  expiryAlerts: () =>
    request<import('@aicabinet/shared-types').OpenApiPullOffTaskDto[]>(
      MerchantEndpoints.expiryAlerts
    ),
  deviceReports: () =>
    request<import('@aicabinet/shared-types').OpenApiMerchantDeviceReportDto[]>(
      MerchantEndpoints.deviceReports
    ),
  updateMerchantProfile: (body: OpenApiUpdateMerchantProfileRequest) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantDto[]>(
      MerchantEndpoints.profile,
      'PATCH',
      body
    ),
  disputes: (status?: string, page = 0, size = 50) =>
    request<
      import('@aicabinet/shared-types').PageResult<
        import('@aicabinet/shared-types').OpenApiMerchantDisputeSummaryDto
      >
    >(withQuery(MerchantEndpoints.disputes, { page, size, status })),
  /** 维修申请：提交报修工单（merchant:repair:request） */
  createRepairRequest: (body: MerchantRepairCreateBody) =>
    request<MerchantRepairTicket>(MerchantEndpoints.repairRequests, 'POST', body),
  /** 维修申请列表：status 筛选 + merchantId 组织收窄（服务端分页，total 与列表同口径） */
  repairRequests: (status?: string, merchantId?: string, page = 0, size = 50) =>
    request<import('@aicabinet/shared-types').PageResult<MerchantRepairTicket>>(
      withQuery(MerchantEndpoints.repairRequests, {
        status: status || undefined,
        merchantId: merchantId || undefined,
        page,
        size
      })
    ),
  /** 维修申请取消：仅商户自报 OPEN、创建人或商户管理员可取消（merchant:repair:request） */
  cancelRepairRequest: (ticketId: string, reason: string) =>
    request<MerchantRepairTicket>(MerchantEndpoints.repairRequestCancel(ticketId), 'POST', {
      reason
    }),
  orders: (
    opts: {
      deviceId?: string;
      status?: string;
      from?: string;
      to?: string;
      keyword?: string;
      excludeZero?: boolean | number | string;
      page?: number;
      size?: number;
      /** CB-050 收尾：切换组织上下文——按所选商户收窄订单（后端按其设备集过滤） */
      merchantId?: string;
    } = {}
  ) => {
    const {
      deviceId,
      status,
      from,
      to,
      keyword,
      excludeZero,
      page = 0,
      size = 50,
      merchantId
    } = opts;
    return request<
      import('@aicabinet/shared-types').PageResult<
        import('@aicabinet/shared-types').OpenApiOrderReadModelMerchant
      >
    >(
      withQuery(MerchantEndpoints.orders, {
        page,
        size,
        deviceId,
        status,
        from,
        to,
        keyword,
        excludeZero: excludeZero ? 1 : undefined,
        merchantId: merchantId || undefined
      })
    );
  },
  orderDetail: (orderId: string) =>
    request<import('@aicabinet/shared-types').OpenApiOrderReadModelMerchant>(
      MerchantEndpoints.orderDetail(orderId)
    ),
  disputeDetail: (ticketId: string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantDisputeDetailDto>(
      MerchantEndpoints.disputeDetail(ticketId)
    ),
  disputeReply: (ticketId: string, body: string) =>
    request<import('@aicabinet/shared-types').OpenApiMerchantDisputeDetailDto>(
      MerchantEndpoints.disputeReply(ticketId),
      'POST',
      { body }
    ),
  disputeResolve: (
    ticketId: string,
    body: {
      resolutionType: 'KEEP' | 'WAIVE' | 'CONFIRM';
      restoreInventory?: boolean;
      items?: { skuId: string; quantity: number }[];
      /** MA-513：录像核验闸——有录像必须 true；与 noVideoAck 互斥，缺一个即 400 */
      videoReviewed?: boolean;
      /** MA-513：无录像仍结案确认——与 videoReviewed 互斥 */
      noVideoAck?: boolean;
    }
  ) =>
    request<{ message?: string; resolutionType?: string }>(
      MerchantEndpoints.disputeResolve(ticketId),
      'POST',
      body
    ),
  disputeClaim: (ticketId: string) =>
    request<import('@aicabinet/shared-types').OpenApiDisputeTicketDto>(
      MerchantEndpoints.disputeClaim(ticketId),
      'POST'
    ),
  // M5：消息范围跟随当前组织（getOrgFilter 空=全部绑定商户聚合，后端校验归属）
  notifications: (limit = 50) =>
    request<OpenApiNotificationDto[]>(
      MerchantEndpoints.notifications(limit, getOrgFilter() || undefined)
    ),
  notificationUnreadCount: () =>
    request<{ count: number }>(
      MerchantEndpoints.notificationsUnreadCount(getOrgFilter() || undefined)
    ),
  // M5 补：标记已读不带组织过滤——列表拉取后切组织再点旧消息不应误 403；
  // 后端仍以全部绑定商户集校验归属，范围不放大。
  markNotificationRead: (id: number) =>
    request<void>(MerchantEndpoints.notificationRead(id), 'POST'),
  /** 费用明细（租金/流量费逐条，只读最近 200 条）。 */
  settlementFeeLedgers: (params?: { status?: string; feeType?: string }) =>
    request<{
      items: {
        ledgerId?: number;
        feeDate?: string;
        feeType?: string;
        amountCents?: number;
        status?: string;
        settledAt?: string;
        remark?: string;
      }[];
      // 2026-12-09 复审 #29：后端改为 PageResult，带 total 才能准确判断「是否被截断」。
      total: number;
      page?: number;
      size?: number;
    }>(withQuery(MerchantEndpoints.settlementFeeLedgers(), params || {})),
  /** 月结调整记录（只读，商户可核对结算金额变动原因）。 */
  settlementAdjustments: (params?: { fromMonth?: string; toMonth?: string }) =>
    request<{
      items: {
        adjustmentNo?: string;
        billNo?: string;
        periodMonth?: string;
        sourceType?: string;
        merchantDeltaCents?: number;
        reason?: string;
        status?: string;
        createdAt?: string;
        reviewedAt?: string;
        reviewRemark?: string;
      }[];
      total: number;
      page?: number;
      size?: number;
    }>(withQuery(MerchantEndpoints.settlementAdjustments(), params || {})),
  satelliteWarehouse: () =>
    request<{
      warehouseId: string;
      warehouseName: string;
      address?: string;
      status?: string;
    }>(MerchantEndpoints.satelliteWarehouse),
  satellitePurchaseSuppliers: () =>
    request<{ supplierId: string; supplierName: string; status?: string }[]>(
      MerchantEndpoints.satellitePurchaseSuppliers
    ),
  satellitePurchaseSkus: () =>
    request<
      {
        skuId: string;
        skuName: string;
        unitCostCents: number;
        basePriceCents?: number;
        imageUrl?: string;
        /** 计量单位（件/支/罐…） */
        unit?: string;
        /** 件装数（CB-061）：每件的单位数，1=无箱规 */
        packQty?: number;
      }[]
    >(MerchantEndpoints.satellitePurchaseSkus),
  satellitePurchaseOrders: () =>
    request<
      {
        purchaseOrderId: number;
        supplierId: string;
        supplierName?: string;
        warehouseId: string;
        warehouseName?: string;
        status: string;
        refNo?: string;
        notes?: string;
        /** 单据日期（创建时间，ISO 字符串） */
        createdAt?: string;
        receivedAt?: string;
        /** 审批进度（后端 PurchaseOrderDto 同名字段；此前类型漏声明，页面无从展示） */
        approvalCurrentNodeName?: string | null;
        approvalPendingForMe?: boolean | null;
        approvalPendingAssigneeNames?: string[] | null;
        approvalSelfSubmitted?: boolean | null;
        /** 审批驳回原因（REJECTED 时回填） */
        approvalRejectReason?: string | null;
        lines?: {
          lineId?: number;
          skuId: string;
          skuName?: string;
          imageUrl?: string;
          /** 计量单位（罐/瓶…） */
          unit?: string;
          orderedQty: number;
          receivedQty?: number;
          /** 每件采购单价（整数分） */
          unitCostCents?: number;
          returnedQty?: number;
          packQty?: number;
          batchNo?: string;
          productionDate?: string;
          expiryDate?: string;
        }[];
      }[]
    >(MerchantEndpoints.satellitePurchaseOrders),
  createSatellitePurchaseOrder: (body: {
    supplierId: string;
    warehouseId?: string;
    /**
     * R2-B14：客户端幂等键（后端按「仓库 + refNo」回放）。**成功后才能换新键**——
     * 否则超时重试会在服务端生成第二张采购单。
     */
    refNo?: string;
    notes?: string;
    lines: {
      skuId: string;
      orderedQty: number;
      unitCostCents: number;
      /** 件装数快照（CB-061）：后端收货按 件×packQty 换算库存单位 */
      packQty?: number;
    }[];
  }) =>
    request<{ purchaseOrderId: number; status: string; warehouseId: string }>(
      MerchantEndpoints.satellitePurchaseOrders,
      'POST',
      body
    ),
  receiveSatellitePurchaseOrder: (
    purchaseOrderId: number,
    body: {
      lines: {
        lineId?: number;
        skuId: string;
        batchNo: string;
        expiryDate: string;
        receivedQty: number;
      }[];
    }
  ) =>
    request<{ purchaseOrderId: number; status: string }>(
      MerchantEndpoints.satellitePurchaseReceive(purchaseOrderId),
      'POST',
      body
    ),
  /** 批次2 采购撤回：仅本人提交且待审核/待收货未收货 */
  withdrawSatellitePurchaseOrder: (purchaseOrderId: number) =>
    request<{ purchaseOrderId: number; status: string }>(
      MerchantEndpoints.satellitePurchaseWithdraw(purchaseOrderId),
      'POST'
    )
};

/**
 * 争议列表行视图：摘要契约 + 前端可选投影（lastMessage / canReply 非 OpenAPI 字段）。
 */
export type MerchantDisputeTicket = OpenApiMerchantDisputeSummaryDto & {
  lastMessage?: string;
  canReply?: boolean;
};

/**
 * 争议详情弹层视图：契约工单 + 前端从 messages 拼出的最近一条文案。
 */
export type MerchantDisputeDetailView = OpenApiDisputeTicketDto & {
  lastMessage?: string;
};

/** CB-077：设备侧故障单行（固件自报）。openapi 生成类型就绪后可换 OpenApi 别名。 */
export interface DeviceFaultOrderItem {
  id: number;
  deviceId: string;
  identifier?: string | null;
  orderNo?: string | null;
  errorCode?: string | null;
  errorMsg?: string | null;
  reportedAt: string;
}

/**
 * 商户维修工单（提交/列表/取消共用行）。本地 interface 先行，
 * OpenAPI 生成类型就绪后可换 OpenApi 别名（同 DeviceFaultOrderItem 先例）。
 * 字段全可选容错：后端未下发/为空时页面走兜底文案，不崩。
 */
export interface MerchantRepairTicket {
  /** 后端 Long 数字；容错 string 以防生成类型切换时页面崩。 */
  ticketId: string | number;
  deviceId?: string | null;
  deviceName?: string | null;
  merchantId?: string | null;
  merchantName?: string | null;
  title?: string | null;
  faultType?: string | null;
  status?: string | null;
  assignee?: string | null;
  priority?: string | null;
  remark?: string | null;
  createdBy?: string | number | null;
  createdAt?: string | null;
  updatedAt?: string | null;
  closedAt?: string | null;
  source?: string | null;
  /** 后端按查看人下发：创建人本人或商户管理员且商户自报 OPEN 时 true（取消限创建人） */
  canCancel?: boolean | null;
}

/** 账户状态自助只读行（资质/退出，本地 interface 先行，同 MerchantRepairTicket 先例）。 */
export interface MerchantAccountStatusRow {
  merchantId: string;
  merchantName?: string | null;
  merchantStatus?: string | null;
  qualificationStatus?: string | null;
  qualificationRejectReason?: string | null;
  qualificationGraceUntil?: string | null;
  exitStatus?: string | null;
  exitObservationEndsAt?: string | null;
  legalPerson?: string | null;
  businessLicenseUrl?: string | null;
}

export interface MerchantRentalDeposit {
  depositId: number;
  deviceId: string;
  merchantId: string;
  amountCents?: number | null;
  balanceCents?: number | null;
  status?: string | null;
  chargeMode?: string | null;
  monthlyRefundCents?: number | null;
  refundStartMonth?: number | null;
  expireRewardCents?: number | null;
  contractYears?: number | null;
  settledAt?: string | null;
  createdAt?: string | null;
}

export interface MerchantRentalDepositEvent {
  eventId: number;
  eventType?: string | null;
  amountCents?: number | null;
  reason?: string | null;
  createdAt?: string | null;
}

export interface MerchantWarehouseTransferLine {
  lineId: number;
  skuId: string;
  batchNo?: string | null;
  expiryDate?: string | null;
  quantity: number;
  receivedQty: number;
  lossQty: number;
  returnedQty: number;
  inTransitQty: number;
}

export interface MerchantWarehouseTransfer {
  transferId: number;
  transferNo?: string | null;
  fromWarehouseId: string;
  toWarehouseId: string;
  status: string;
  notes?: string | null;
  shippedAt?: string | null;
  receivedAt?: string | null;
  createdAt?: string | null;
  lines: MerchantWarehouseTransferLine[];
}

export interface MerchantLinePromoTask {
  taskId: number;
  managerId: number;
  title: string;
  routeCode?: string | null;
  targetQty: number;
  doneQty: number;
  bountyCents: number;
  status: string;
  dueDate?: string | null;
  updatedAt?: string | null;
}

/** 支付进件状态自助只读行（渠道/状态/驳回原因）。 */
export interface MerchantOnboardingStatusRow {
  merchantId: string;
  merchantName?: string | null;
  channel?: string | null;
  status?: string | null;
  rejectReason?: string | null;
  updatedAt?: string | null;
}

export interface MerchantAccountStatus {
  merchants: MerchantAccountStatusRow[];
  onboarding: MerchantOnboardingStatusRow[];
}

/** 商户意见反馈行（通用反馈链 UserFeedbackDto 的商户端子集）。 */
export interface MerchantFeedbackRow {
  feedbackId: number;
  feedbackType?: string | null;
  content?: string | null;
  status?: string | null;
  reply?: string | null;
  handledAt?: string | null;
  createdAt?: string | null;
  messages?: Array<{
    messageId?: number | null;
    authorType?: string | null;
    body?: string | null;
    createdAt?: string | null;
  }> | null;
  satisfactionRating?: number | null;
  satisfactionComment?: string | null;
}

/** 维修申请提交 body（remark 空时省略，不发空串）。 */
export interface MerchantRepairCreateBody {
  deviceId: string;
  title: string;
  faultType: string;
  priority: string;
  remark?: string;
  /** V672 幂等键：同键同载荷回放原单 */
  idempotencyKey?: string;
}

export function canEditPricing(me: import('@aicabinet/shared-types').MerchantMe | null) {
  if (!me?.merchants?.length) return false;
  return me.merchants.some((m) => m.allowMerchantPricingEdit);
}

/** 若依风格：精确码或分段通配 merchant:replenishment:*（@aicabinet/shared-rbac） */
export function hasPerm(
  me: import('@aicabinet/shared-types').MerchantMe | null | undefined,
  code: string
) {
  return matchPermission(me?.permissions, code);
}

export function alertTypeLabel(type: string) {
  return displayLabel('merchant_alert_type', type, '告警');
}

export function merchantAlertTitle(_type: string, title: string) {
  return String(title || '').replaceAll('设备', '柜机');
}

// ---------- 将邑第七章：手机采集（V16 2026-10-24） ----------

export interface JiangyiCapturePolicy {
  shotCount: number;
  shotHints: string[];
}

/** 厂商侧商品状态快照（落在我方挂接行上）。 */
export interface JiangyiCaptureState {
  barCode: string | null;
  jiangyiState: string | null;
  nextAction: string | null;
  rejectCause: string | null;
}

export function fetchJiangyiCapturePolicy(): Promise<JiangyiCapturePolicy> {
  return request<JiangyiCapturePolicy>(MerchantEndpoints.jiangyiCapturePolicy, 'GET');
}

/** §7.5 查状态（有写副作用：首次查询会为未采集商品建采集任务，只限用户显式点击）。 */
export function fetchJiangyiCaptureState(barCode: string): Promise<JiangyiCaptureState | null> {
  return request<JiangyiCaptureState | null>(MerchantEndpoints.jiangyiCaptureState(barCode), 'GET');
}

/** §7.9 提交（地址必须全部来自 uploadJiangyiCapturePhoto 的返回值）。 */
export function submitJiangyiPhoneCapture(
  barCode: string,
  imageUrls: string[]
): Promise<JiangyiCaptureState | null> {
  return request<JiangyiCaptureState | null>(
    MerchantEndpoints.jiangyiCaptureSubmit(barCode),
    'POST',
    { imageUrls }
  );
}

/** §7.8 单张上传，返回厂商地址。
 *  2026-11-10 审计 §7#2：401 对齐 H3 口径（uploadMerchantAuthedFile 同款）——
 *  静默刷新后重试一次，仍失败才登出；此前裸 reject 让英文串 UPLOAD_AUTH_EXPIRED
 *  经 jiangyi-capture 页 error.value=e.message 直出给商户。 */
export function uploadJiangyiCapturePhoto(barCode: string, filePath: string): Promise<string> {
  return uploadJiangyiCapturePhotoOnce(barCode, filePath).catch(async (e) => {
    if (e instanceof Error && e.message === 'UPLOAD_AUTH_EXPIRED') {
      const ok = await refreshTokenSilently(mpApiSession).catch(() => false);
      if (ok) {
        // 重试仍 401（如账号被禁）也不让哨兵码漏到页面
        return uploadJiangyiCapturePhotoOnce(barCode, filePath).catch((retryErr) => {
          if (retryErr instanceof Error && retryErr.message === 'UPLOAD_AUTH_EXPIRED') {
            throw handleUnauthorized();
          }
          throw retryErr;
        });
      }
      throw handleUnauthorized();
    }
    throw e;
  });
}

function uploadJiangyiCapturePhotoOnce(barCode: string, filePath: string): Promise<string> {
  return new Promise((resolve, reject) => {
    if (!isMerchantLoggedIn()) {
      reject(new Error('请先登录'));
      return;
    }
    // R18 接缝：同 uploadMerchantAuthedFileOnce，带 X-Error-Mode 让 413/400 包装回 body。
    const header: Record<string, string> = {
      'X-Requested-With': 'XMLHttpRequest',
      'X-Error-Mode': '200-json'
    };
    const token = getToken();
    if (token) header.Authorization = 'Bearer ' + token;
    uni.uploadFile({
      url: merchantAbsUrl(MerchantEndpoints.jiangyiCapturePhoto(barCode)),
      filePath,
      name: 'file',
      header,
      timeout: 30_000,
      success(res) {
        try {
          const body = JSON.parse(String(res.data || '{}')) as {
            code?: number;
            message?: string;
            data?: unknown;
          };
          // 同 uploadMerchantAuthedFileOnce：包装后 401 在 body.code，须还原哨兵
          if (res.statusCode === 401 || body?.code === 401) {
            reject(new Error('UPLOAD_AUTH_EXPIRED'));
            return;
          }
          if (
            res.statusCode >= 200 &&
            res.statusCode < 300 &&
            body?.code === 0 &&
            typeof body.data === 'string'
          ) {
            resolve(body.data);
            return;
          }
          reject(new Error(localizeApiMessage(body?.message, `上传失败 (${res.statusCode})`)));
        } catch {
          reject(new Error(res.statusCode === 401 ? 'UPLOAD_AUTH_EXPIRED' : '上传响应解析失败'));
        }
      },
      fail() {
        reject(new Error('网络错误'));
      }
    });
  });
}

// ---------- MA-407 确认收款（商家转账 · 用户确认收款模式） ----------

/**
 * 「去确认收款」票据（服务端 25h TTL；丢了只影响体验，不影响资金正确性）。
 *
 * 🔴 mchId/appId 必须用服务端下发的，**不要**拿 `wx.getAccountInfoSync()` 猜：
 * 这笔提现的收款 openid 来自消费者端授权，而 `wx.requestMerchantTransfer` 的 appId
 * 必须与「创建转账单据时的 appid」一致，否则微信拉不起确认页（商户端小程序自己的 appId 未必是那个）。
 */
export interface WithdrawConfirmTicket {
  requestId: number;
  packageInfo: string;
  expireAt: string;
  amountCents?: number;
  payChannel?: string;
  mchId: string;
  appId: string;
}

/**
 * 取确认收款票据。后端顺带查单自愈：
 * 已到账 → 409（前端刷新即可），票据过期/已用 → 404（提示刷新后重试，不要反复弹确认页）。
 */
export function fetchWithdrawConfirmTicket(
  requestId: number | string
): Promise<WithdrawConfirmTicket> {
  return request<WithdrawConfirmTicket>(
    MerchantEndpoints.walletWithdrawConfirmTicket(requestId),
    'GET'
  );
}

/** 线长提现确认收款票据（与商户同构，mchId/appId 服务端下发）。 */
export function fetchLineWithdrawConfirmTicket(
  requestId: number | string
): Promise<WithdrawConfirmTicket> {
  return request<WithdrawConfirmTicket>(
    MerchantEndpoints.lineWalletWithdrawConfirmTicket(requestId),
    'GET'
  );
}
