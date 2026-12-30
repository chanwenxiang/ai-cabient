import { ApiClient } from '@aicabinet/shared-api';
import {
  applyLoginSessionStorage,
  clearAuthStorage,
  clearBearerToken,
  getBearerToken,
  getStoredUserId as readStoredUserId,
  isCookieAuthMode,
  isLoggedIn as readIsLoggedIn,
  isSessionSoftExpired as readIsSessionSoftExpired,
  migrateLegacyTokenStorage,
  setBearerToken,
  setStoredUserMeta
} from './auth-storage';
import { AuthEndpoints } from './endpoints';

migrateLegacyTokenStorage();

/** 主动退出中：抑制在途请求 401 触发的「请先登录」提示与重复跳转。 */
let loggingOut = false;
let endLogoutTimer: ReturnType<typeof setTimeout> | undefined;

export function beginLogout() {
  loggingOut = true;
  if (endLogoutTimer !== undefined) {
    clearTimeout(endLogoutTimer);
    endLogoutTimer = undefined;
  }
}

export function endLogout() {
  loggingOut = false;
  if (endLogoutTimer !== undefined) {
    clearTimeout(endLogoutTimer);
    endLogoutTimer = undefined;
  }
}

export function isLoggingOut() {
  return loggingOut;
}

function getBaseUrl() {
  return (import.meta.env.VITE_API_BASE || '').replace(/\/$/, '') || globalThis.location.origin;
}

export function clearSession() {
  clearAuthStorage();
}

/**
 * 401 跳登录必须带回跳深链（中危：此前 assign('/admin/login') 把当前页+筛选全丢，
 * 重新登录落首页，运营找不到刚才那条记录）。redirect 口径与 router 守卫一致：
 * SPA 内路径（剥 /admin 前缀）+ query，登录页 safeRedirectPath 再校验同源。
 */
export function redirectToLoginPreservingDeepLink() {
  const { pathname, search } = globalThis.location;
  if (pathname.includes('/login')) return;
  const spaPath = pathname.replace(/^\/admin(?=\/|$)/, '') || '/dashboard';
  const redirect = `${spaPath}${search || ''}`;
  globalThis.location.assign(`/admin/login?redirect=${encodeURIComponent(redirect)}`);
}

/** Cookie 会话或 Bearer：统一鉴权头（写操作必须带 X-Requested-With）。 */
export function authHeaders(extra: Record<string, string> = {}): Record<string, string> {
  const headers: Record<string, string> = {
    'X-Requested-With': 'XMLHttpRequest',
    ...extra
  };
  const token = getBearerToken();
  if (token) {
    headers.Authorization = `Bearer ${token}`;
  }
  return headers;
}

/** 同源带 Cookie 的 fetch，供上传/下载等非 JSON ApiClient 路径使用。调用方自带 signal 管超时。 */
export function authFetch(input: string, init: RequestInit = {}): Promise<Response> {
  const mergedHeaders = {
    ...authHeaders(),
    ...(init.headers as Record<string, string> | undefined)
  };
  return fetch(input, {
    ...init,
    credentials: 'same-origin',
    headers: mergedHeaders
  });
}

export const api = new ApiClient({
  baseUrl: getBaseUrl(),
  getToken: () => getBearerToken(),
  hasSession: isLoggedIn,
  setToken: (token: string, userId: string, expiresInSeconds?: number) => {
    // HttpOnly Cookie：refresh 也不要把 JWT 写入任何 Storage。
    if (isCookieAuthMode()) {
      clearBearerToken();
      setStoredUserMeta(userId, expiresInSeconds);
      return;
    }
    // A-P2-006：生产构建禁止 Bearer 回退持久化
    if (import.meta.env.PROD) {
      console.error(
        '[auth] production build requires cookie session; refusing to persist JWT on refresh. Check AUTH_COOKIE_ENABLED.'
      );
      clearAuthStorage();
      return;
    }
    setBearerToken(token);
    setStoredUserMeta(userId, expiresInSeconds);
  },
  clearSession,
  onUnauthorized: () => {
    if (loggingOut) return;
    redirectToLoginPreservingDeepLink();
  }
});

export function getStoredUserId() {
  return readStoredUserId();
}

/**
 * 应用登录会话。生产且 cookieEnabled=false 时抛错（fail-closed）。
 * Cookie 模式不落 JWT；dev 非 Cookie 仅用 sessionStorage。
 */
export function applyLoginSession(data: {
  token: string;
  userId: string;
  expiresInSeconds?: number;
  cookieEnabled?: boolean;
}) {
  const ok = applyLoginSessionStorage(data);
  if (!ok) {
    throw new Error('生产环境必须启用 Cookie 会话（AUTH_COOKIE_ENABLED），无法持久化 JWT');
  }
}

/** 登录态判定：sessionStorage Bearer 或 HttpOnly Cookie 会话标记。 */
export function isLoggedIn() {
  return readIsLoggedIn();
}

/** True when a local expiry was recorded and has passed (soft-expired; refresh may still work). */
export function isSessionSoftExpired() {
  return readIsSessionSoftExpired();
}

/** 登出：先通知服务端清除会话 Cookie，再清理本地状态（服务端调用失败不阻塞）。 */
export async function logoutSession() {
  beginLogout();
  try {
    await api.request<unknown>(AuthEndpoints.logout, 'POST', undefined, false);
  } catch {
    // 网络异常时 Cookie 仍会随过期时间失效；本地会话照常清理。
  } finally {
    clearSession();
    // A-P2-001：无论从哪条路径 logout，都必须在收尾窗口后放开抑制，避免长期吞 401 Toast
    if (typeof window !== 'undefined') {
      if (endLogoutTimer !== undefined) clearTimeout(endLogoutTimer);
      endLogoutTimer = setTimeout(() => endLogout(), 2500);
    } else {
      endLogout();
    }
  }
}

/** Compatibility helpers for views that expect `{ data }` wrappers. */
export async function get<T = unknown>(path: string): Promise<{ data: T }> {
  const data = await api.request<T>(path, 'GET');
  return { data };
}

export async function post<T = unknown>(path: string, body?: unknown): Promise<{ data: T }> {
  const data = await api.request<T>(path, 'POST', body);
  return { data };
}

/**
 * 动钱写请求专用：保留错误响应体。
 *
 * shared-api 的 ApiHttpError 只带 message+status，会吞掉后端 409 的
 * approvalRequired/requestId（超额度转审批）⇒ 客服只看到「请求失败」。
 * 本函数走 authFetch 原样解析 ApiResponse，失败时把 data 挂到 Error 上
 * （status/data/approvalRequired/requestId），供 utils/dispute-support.extractApproval 提取。
 * 401 先静默刷新重放一次，与 downloadAuthFile 同口径；刷新明确拒绝才清会话跳登录。
 */
export async function postJsonKeepErrorData<T = unknown>(
  path: string,
  body?: unknown,
  retried = false
): Promise<T> {
  // R18-B：原先无超时——服务端挂起/慢滴 body 时 fetch+json 永不 settle，
  // 动钱按钮 loading 卡死，运营刷新重提即重复动钱风险。与 ApiClient 默认
  // 30s 同口径，计时覆盖读体；超时文案明示结果待确认，不诱导直接重试。
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 30_000);
  let res: Response;
  let json: { code?: number; message?: string; data?: unknown };
  try {
    res = await authFetch(`${getBaseUrl()}${path}`, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json' },
      body: body == null ? undefined : JSON.stringify(body),
      signal: controller.signal
    });
    json = (await res.json().catch(() => ({}))) as {
      code?: number;
      message?: string;
      data?: unknown;
    };
    if (controller.signal.aborted) {
      throw new Error('请求超时，结果待确认，请刷新核对后再重试');
    }
  } catch (e) {
    if (controller.signal.aborted) {
      throw new Error('请求超时，结果待确认，请刷新核对后再重试');
    }
    throw e;
  } finally {
    clearTimeout(timer);
  }
  if (res.status === 401 && !retried) {
    const outcome = await api.refreshWithOutcome();
    if (outcome.kind === 'ok') return postJsonKeepErrorData<T>(path, body, true);
    if (outcome.kind === 'invalid') {
      clearSession();
      redirectToLoginPreservingDeepLink();
      throw new Error(json.message || '登录已失效');
    }
    throw new Error(json.message || '请先登录');
  }
  if (!res.ok || (json.code != null && json.code !== 0)) {
    const data =
      json.data && typeof json.data === 'object' ? (json.data as Record<string, unknown>) : {};
    const err = new Error(json.message || `请求失败 (${res.status})`) as Error & {
      status: number;
      data: unknown;
      approvalRequired?: unknown;
      requestId?: unknown;
    };
    err.status = res.status;
    err.data = json.data;
    err.approvalRequired = data.approvalRequired;
    err.requestId = data.requestId;
    throw err;
  }
  return json.data as T;
}

export async function put<T = unknown>(path: string, body?: unknown): Promise<{ data: T }> {
  const data = await api.request<T>(path, 'PUT', body);
  return { data };
}

export async function del<T = unknown>(path: string): Promise<{ data: T }> {
  const data = await api.request<T>(path, 'DELETE');
  return { data };
}

/** 下载通道超时（毫秒）。与 MP 端下载口径一致：60s 内无完整响应即失败。 */
const DOWNLOAD_TIMEOUT_MS = 60_000;

/** 后端 ExportGuardAspect 的导出元信息响应头（行数/是否截断）。 */
export interface ExportDownloadResult {
  rows: number | null;
  truncated: boolean;
}

export function parseExportHeaders(headers: {
  get(name: string): string | null;
}): ExportDownloadResult {
  const rawRows = headers.get('X-Export-Rows');
  const rows = rawRows != null && /^\d+$/.test(rawRows.trim()) ? Number(rawRows.trim()) : null;
  return { rows, truncated: headers.get('X-Export-Truncated') === 'true' };
}

/**
 * Download authenticated CSV/binary endpoints (not JSON ApiResponse).
 * 返回导出元信息供调用方明示范围/截断；忽略返回值的旧调用方不受影响。
 */
export async function downloadAuthFile(
  path: string,
  fallbackName: string,
  retried = false
): Promise<ExportDownloadResult> {
  // P3-r19-8（2026-11-12）：原先无超时。连接建立后服务器零字节挂起时 fetch 永不 settle，
  // 调用方（DeviceDetailView 的 qrDownloading 等）只在 finally 复位 ⇒ 按钮永久转圈。
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), DOWNLOAD_TIMEOUT_MS);
  try {
    return await downloadAuthFileWithSignal(path, fallbackName, retried, controller);
  } catch (e) {
    if (controller.signal.aborted) throw new Error('下载超时，请检查网络后重试');
    throw e;
  } finally {
    clearTimeout(timer);
  }
}

async function downloadAuthFileWithSignal(
  path: string,
  fallbackName: string,
  retried: boolean,
  controller: AbortController
): Promise<ExportDownloadResult> {
  const res = await authFetch(`${getBaseUrl()}${path}`, { signal: controller.signal });
  if (res.status === 401 && !retried) {
    // R15-K6：与 mp 端下载通道同口径——401 先静默刷新重放一次；只有刷新端点明确拒绝
    // 才清会话跳登录，瞬态失败（429/5xx/网络）保会话按普通错误抛出。
    const outcome = await api.refreshWithOutcome();
    if (outcome.kind === 'ok')
      return downloadAuthFileWithSignal(path, fallbackName, true, controller);
    if (outcome.kind === 'invalid') {
      clearSession();
      redirectToLoginPreservingDeepLink();
      throw new Error('登录已失效');
    }
    throw new Error('下载失败，请稍后重试');
  }
  if (res.status === 401) {
    clearSession();
    redirectToLoginPreservingDeepLink();
    throw new Error('登录已失效');
  }
  if (res.status === 403) {
    throw new Error('权限不足');
  }
  if (!res.ok) {
    const err = await res.json().catch(() => ({}) as { message?: string });
    throw new Error(err.message || `下载失败 (${res.status})`);
  }
  const blob = await res.blob();
  const cd = res.headers.get('Content-Disposition') || '';
  const match = /filename\*?=(?:UTF-8''|")?([^";]+)/i.exec(cd);
  const rawName = match ? decodeURIComponent(match[1].replaceAll('"', '')) : fallbackName;
  // Strip path segments / traversal so download attribute cannot escape intended name.
  const filename =
    rawName
      .replace(/[/\\]/g, '_')
      .replace(/\.\./g, '_')
      .replace(/[^\w.\u4e00-\u9fff\-()[\]]+/g, '_')
      .replace(/^\.+/, '')
      .slice(0, 180) || fallbackName;
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = filename;
  a.click();
  URL.revokeObjectURL(url);
  return parseExportHeaders(res.headers);
}
