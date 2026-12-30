import { localizeApiMessage } from './format';
import { hasPrivacyConsent, isH5PrivacyRuntime } from './privacy-consent';

/** 刷新接口返回的会话数据（服务端 /api/v2/auth/refresh 的 data 字段）。 */
export interface MpRefreshData {
  token: string;
  userId?: string;
  expiresInSeconds?: number;
  serverBootEpoch?: number;
  cookieEnabled?: boolean;
}

/** 带 HTTP/业务语义的请求错误，避免调用方靠文案 includes 判断鉴权失败。 */
export type MpApiError = Error & {
  status?: number;
  code?: string;
};

export function createMpApiError(message: string, status?: number, code?: string): MpApiError {
  const err = new Error(message) as MpApiError;
  if (status != null) err.status = status;
  if (code) err.code = code;
  return err;
}

/** 401/403 或显式 UNAUTHORIZED/FORBIDDEN 码 */
export function isMpAuthFailure(err: unknown): boolean {
  if (!err || typeof err !== 'object') return false;
  const e = err as MpApiError;
  // H5 隐私门禁借 403 表达「未同意」，不是登录失效：不得触发清会话/跳登录。
  if (String(e.code || '').toUpperCase() === 'PRIVACY_CONSENT_REQUIRED') return false;
  if (e.status === 401 || e.status === 403) return true;
  const code = String(e.code || '').toUpperCase();
  return code === 'UNAUTHORIZED' || code === 'FORBIDDEN';
}

/**
 * 401 刷新后能否自动重放原请求（2026-12-30 中危）。
 *
 * 401 多数来自鉴权拦截器（业务未执行），但并非所有路径都保证如此：
 * 可选鉴权/网关后置校验等场景下首请求可能已落库，盲目重放非幂等 POST
 * 会重复建单/重复扣款。只重放：
 * - 只读方法 GET/HEAD/OPTIONS；
 * - 已登记的全量替换 PUT 端点（IDEMPOTENT_PUT_PATHS）；DELETE 不重放；
 * - POST/PATCH 且请求体带客户端幂等键、且端点已登记服务端按 key 回放
 *   （IDEMPOTENT_WRITE_PATHS；字段名存在本身不证明去重）。
 * 其余写请求刷新成功后不重放，抛 AUTH_REFRESHED_RETRY 让用户重新提交
 * （会话已续期，二次提交不会再撞 401）。
 */
const IDEMPOTENCY_KEY_FIELDS = ['requestNo', 'refNo', 'idempotencyKey', 'clientRequestId'];

/**
 * 中危 43：字段名存在不证明服务端去重——只有登记过「服务端按该键回放」的
 * 端点才允许带键重放；新增带键端点必须在此登记并核后端去重实现。
 */
const IDEMPOTENT_WRITE_PATHS: RegExp[] = [
  /\/merchant\/wallet\/withdraw$/,
  /\/merchant\/line-wallet\/withdraw$/,
  /\/merchant\/satellite-purchase\/orders$/,
  /\/feedback$/,
  /\/payment\/recharge\/prepay$/,
  /\/member\/redeem$/,
  /\/marketing\/campaigns\/[^/]+\/claim$/
];

/**
 * PUT 全量替换/绝对值写入的已核端点：同 body 重放结果一致。
 * 未登记的 PUT/DELETE 不凭方法名放行（DELETE 暂无已核端点）。
 */
const IDEMPOTENT_PUT_PATHS: RegExp[] = [
  /\/account\/nickname$/,
  /\/merchant\/ops-config$/,
  /\/merchant\/tax-profile$/,
  /\/merchant\/prep-orders\/[^/]+\/items$/,
  /\/merchant\/warehouse\/stocktakes\/[^/]+\/lines\/[^/]+$/,
  /\/sessions\/[^/]+\/cart$/,
  /\/member\/notifications\/prefs$/
];

function hasIdempotencyKey(data?: unknown): boolean {
  if (data && typeof data === 'object') {
    const body = data as Record<string, unknown>;
    return IDEMPOTENCY_KEY_FIELDS.some((f) => {
      const v = body[f];
      return typeof v === 'string' ? v.trim() !== '' : v != null && v !== '';
    });
  }
  if (typeof data === 'string') {
    return IDEMPOTENCY_KEY_FIELDS.some((f) => new RegExp(`(^|&)${f}=[^&]+`).test(data));
  }
  return false;
}

export function is401ReplaySafe(
  method: string | undefined,
  data?: unknown,
  path?: string
): boolean {
  const m = String(method || 'GET').toUpperCase();
  if (m === 'GET' || m === 'HEAD' || m === 'OPTIONS') return true;
  const cleanPath = String(path || '').split('?')[0];
  if (m === 'PUT') return IDEMPOTENT_PUT_PATHS.some((re) => re.test(cleanPath));
  if (m === 'DELETE') return false;
  if (!hasIdempotencyKey(data)) return false;
  return IDEMPOTENT_WRITE_PATHS.some((re) => re.test(cleanPath));
}

/** 小程序端会话能力：由各客户端注入存储键与登录跳转策略。 */
export interface MpApiSession {
  baseUrl: string;
  isDevBuild?: boolean;
  timeoutMs?: number;
  /** GET/HEAD 超时/网络错误额外重试次数（不含首次），默认 2 */
  getRetryCount?: number;
  refreshPath?: string;
  getToken(): string;
  /** R15-K5：刷新专用取票——过期票据也要带上（服务端 7 天宽限换新）；缺省用 getToken。 */
  getRefreshToken?(): string;
  /** 是否已登录（含 H5 HttpOnly Cookie 会话标记） */
  hasSession?(): boolean;
  /** H5 Cookie 优先：不落 JWT、请求凭 Cookie */
  useCookieAuth?(): boolean;
  clearSession(): void;
  applyRefreshedToken(data: MpRefreshData): void;
  /** 登录失效：清理会话并返回错误（可按端决定是否跳转登录页）。 */
  handleUnauthorized(message?: string): Error;
}

let refreshInFlight: Promise<boolean> | null = null;

/** 冷启动预刷新的提前量（秒）：token 剩余寿命不足该值即视为「临期」。 */
export const DEFAULT_REFRESH_SKEW_SECONDS = 120;

const B64_ALPHABET = 'ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/';

/**
 * 小程序安全的 base64url 解码（**不用 atob**：微信小程序基础库对 atob 的支持随端而异，
 * 且 shared-uni 要同时跑 H5/小程序/App 三端）。JWT payload 是 UTF-8 JSON，
 * 这里只保证 ASCII 正确——非 ASCII（中文 claim）会乱码，调用方只从中抠 `exp` 数字，不受影响。
 */
function base64UrlDecodeToString(input: string): string {
  const s = String(input || '')
    .replace(/-/g, '+')
    .replace(/_/g, '/')
    .replace(/=+$/, '');
  let out = '';
  let buffer = 0;
  let bits = 0;
  for (let i = 0; i < s.length; i++) {
    const idx = B64_ALPHABET.indexOf(s[i]);
    if (idx < 0) return '';
    buffer = ((buffer << 6) | idx) & 0xffffff;
    bits += 6;
    if (bits >= 8) {
      bits -= 8;
      out += String.fromCharCode((buffer >> bits) & 0xff);
    }
  }
  return out;
}

/**
 * 解析 JWT 的 exp（**秒**，UTC epoch）。非 JWT / 缺 exp / 解码失败一律返回 null。
 *
 * <p>用途：冷启动时判断本地会话是否已过期，避免「明知会 401 还先发一次业务请求」
 * ——2026-11-11 实证：商户端 `GET /api/v2/dicts/runtime` 每次冷启动必留一条红色 401，
 * 实为「401 → 静默刷新 → 重放 200」的第一次握手（网关日志 `401 81B` 紧跟 `200 91KB`）。
 * 判据必须 fail-open：解析不出 exp 时返回 null，调用方退回原有的 401 自愈路径。</p>
 */
export function decodeJwtExpirySeconds(token: string): number | null {
  const parts = String(token || '').split('.');
  if (parts.length < 2) return null;
  const payload = base64UrlDecodeToString(parts[1]);
  if (!payload) return null;
  const m = /"exp"\s*:\s*(\d+)/.exec(payload);
  if (!m) return null;
  const exp = Number(m[1]);
  return Number.isFinite(exp) && exp > 0 ? exp : null;
}

/** 本地 JWT 是否已过期或将在 `skewSeconds` 内过期（解析不出 exp 时返回 false，交给 401 自愈）。 */
export function isTokenExpiringSoon(token: string, skewSeconds = DEFAULT_REFRESH_SKEW_SECONDS) {
  const exp = decodeJwtExpirySeconds(token);
  if (exp == null) return false;
  return exp * 1000 - Date.now() <= skewSeconds * 1000;
}

/**
 * 冷启动续期：本地 JWT 临期/已过期时**先**换新票据，再发业务请求。
 *
 * <p>语义边界：只在「有本地 JWT 且能解出 exp」时下手。H5 Cookie 会话（无本地 JWT）
 * 不在此处理——它本来就没有可判断的 exp，且每次启动多打一次 refresh 属于净损耗。</p>
 *
 * <p>失败处理：静默吞掉。续期失败不代表会话失效（可能是限流/弱网），后续业务请求若真的
 * 401 会走 `mpRequestOnce` 的分档逻辑；在这里登出会把仍有效的会话误杀。</p>
 */
export async function ensureFreshSession(
  opts: MpApiSession,
  skewSeconds = DEFAULT_REFRESH_SKEW_SECONDS
): Promise<boolean> {
  // 批次A（2026-12-24 审查）：判临期必须看原始票据。商户端 getToken 已加本地过期门
  //（过期返回空串），若仍走 getToken，已过期会话会被误判「无 JWT」而跳过冷启动预刷新，
  // 退回业务请求先撞 401 的旧链路。getRefreshToken 缺省时行为与旧版一致。
  const token = (opts.getRefreshToken ?? opts.getToken)();
  if (!token) return false;
  if (!isTokenExpiringSoon(token, skewSeconds)) return false;
  try {
    return await refreshTokenSilently(opts);
  } catch {
    return false;
  }
}

function isH5Runtime() {
  return (
    typeof window !== 'undefined' &&
    typeof navigator !== 'undefined' &&
    !/miniProgram|miniprogram|AlipayClient|AlipayIDE|AliApp/i.test(navigator.userAgent)
  );
}

/** 本机/局域网调试地址：即使正式包也给出可操作提示。 */
function isLocalDebugApi(baseUrl: string): boolean {
  return /localhost|127\.0\.0\.1|192\.168\.|10\.|172\.(1[6-9]|2\d|3[01])\./i.test(baseUrl);
}

/** uni.request fail 的传输层错误类别：TIMEOUT=超时，NETWORK=网络层失败（request:fail）。 */
export type MpTransportKind = 'TIMEOUT' | 'NETWORK';

/**
 * 传输层失败的结构化分类（2026-10-23 审计残留修复）：
 * 分类逻辑只写在这一处，formatMpRequestError（文案）与
 * isRetriableMpTransportError（重试判定）共用，杜绝文案改动悄悄改变重试语义。
 */
export function classifyMpTransportError(errMsg: string | undefined): MpTransportKind | null {
  const raw = String(errMsg || '');
  if (!raw) return null;
  if (raw.includes('timeout')) return 'TIMEOUT';
  if (raw.includes('request:fail')) return 'NETWORK';
  return null;
}

/**
 * 域名白名单拒绝的特征串（支付宝 `my.request` 实测原文：
 * 「[API `my.request` 未配置域名白名单] 域名白名单中不包含 "xxx"。无权访问域名」）。
 *
 * <p>为什么要单独判：这类失败**请求根本没发出**（Network 面板空白、服务端零访问日志），
 * 但平台只回 `request:fail`，被笼统归到「网络不太稳定」——把**配置故障**伪装成**网络抖动**，
 * 让排查方向直接跑偏（2026-12-05 实测：IDE 内订单页全部加载失败，真因是白名单）。</p>
 */
const DOMAIN_WHITELIST_HINTS = [
  '白名单',
  '无权访问',
  '域名不合法',
  'domain whitelist',
  'not allowed domain'
];

function isDomainWhitelistRejection(raw: string): boolean {
  const lower = raw.toLowerCase();
  return DOMAIN_WHITELIST_HINTS.some((hint) => lower.includes(hint.toLowerCase()));
}

/** 从 baseUrl 取 host，仅用于提示文案。 */
function hostOf(baseUrl: string): string {
  return String(baseUrl || '')
    .replace(/^https?:\/\//i, '')
    .split('/')[0];
}

/** 请求失败文案：区分 request:fail（网络层）、timeout、以及服务端消息。 */
export function formatMpRequestError(
  errMsg: string | undefined,
  path: string,
  isDevBuild = false,
  baseUrl = ''
): string {
  const raw = errMsg || '网络错误';
  const verbose = isDevBuild || isLocalDebugApi(baseUrl);
  const apiHint = verbose && baseUrl ? `（当前 API：${baseUrl}）` : '';
  // 域名白名单必须先判：它也可能带 `request:fail` 前缀，落到下面只会得到「网络不太稳定」。
  if (isDomainWhitelistRejection(raw)) {
    const host = hostOf(baseUrl);
    if (verbose) {
      return (
        `请求被域名白名单拦截（${host || '未知域名'}）：请在小程序后台「开发管理 → 服务器域名」把它加入 HTTP 请求域名白名单；` +
        '本地联调可先在开发者工具「详情 → 项目配置」勾选「忽略 HTTP 请求域名合法性检查」' +
        apiHint
      );
    }
    // 生产包同样会被拦，但这是配置故障而非网络抖动，文案不能诱导用户无限重试。
    return '服务暂时不可用，请稍后重试';
  }
  if (raw === 'request:fail' || raw.includes('request:fail')) {
    // 开发期提示（localhost / VITE_API_BASE_URL / 局域网 IP 示例）只在开发构建保留。
    // 判据必须用调用方传进来的 isDevBuild（runtime-flags 的 isDevBuild() 同时认 MODE===development），
    // 不能用 import.meta.env.DEV：两端 dev 构建都是 `uni build --mode development`，该模式下 DEV 仍为 false，
    // 会把提示从「基址正是 localhost」的 dev 包里剥掉——恰是它唯一有用的场景。
    // release 侧无需额外判据：基址由 validate-miniapp-env 强制为线上 https，pointsToLoopback 恒 false。
    const pointsToLoopback = /localhost|127\.0\.0\.1/i.test(baseUrl);
    if (isDevBuild && !isH5Runtime() && pointsToLoopback) {
      return (
        (verbose
          ? '真机访问不了电脑的 localhost。请把 VITE_API_BASE_URL 改成电脑局域网 IP（如 http://192.168.1.8），手机与电脑同一 WiFi，并重新编译'
          : '网络不太稳定，请稍后再试') + apiHint
      );
    }
    if (isH5Runtime()) {
      return (
        (verbose
          ? `网络不太稳定（${path}），请确认本机服务已启动后重试`
          : '网络不太稳定，请稍后再试') + apiHint
      );
    }
    // 真机 / 开发者工具常见：未勾选「不校验合法域名」，或防火墙/访客 WiFi 隔离
    if (verbose) {
      if (isLocalDebugApi(baseUrl)) {
        return (
          '请求失败：请确认 ① 开发者工具勾选「不校验合法域名、web-view、TLS」② 手机与电脑同一 WiFi（勿用访客网络）③ 管理员运行 scripts/open-lan-api-firewall.ps1 放行 80/18080 ④ 本机网关已启动' +
          apiHint
        );
      }
      // 2026-10-20：公网域名场景的旧 LAN 提示（同 WiFi/防火墙/18080）全部不适用——
      // 真机连不上公网 API 的真因是**合法域名校验**（开发版需开调试，正式版需后台配置域名）。
      // 2026-12-08：原生 toast 文案压缩到一行内（长文案换行成三大块黑窗遮挡列表，
      // 位置是原生居中改不了）；完整排查指引改走 console.warn。
      const fullHint =
        '请求失败（网络层）。排查：① 开发者工具勾选「忽略 HTTP 域名合法性校验」' +
        '（详情→本地设置）② 真机请点右上角「···」打开「开发调试」' +
        '③ 正式版需在小程序后台「开发管理→服务器域名」加入当前域名' +
        '④ 确认设备网络可达当前 API：' +
        (baseUrl || '未知') +
        '（当前请求：' +
        path +
        '）';

      console.warn('[mp-request] ' + fullHint);
      return '请求失败：网络不通或域名未放行，详见控制台';
    }
    return '网络不太稳定，请稍后再试';
  }
  if (raw.includes('timeout')) {
    return '请求超时，请稍后重试' + apiHint;
  }
  return localizeApiMessage(raw, '网络错误，请稍后重试');
}

/** 401 时静默刷新 token（单飞）；刷新失败由调用方决定如何收尾。 */
export async function refreshTokenSilently(opts: MpApiSession): Promise<boolean> {
  const hasAuth = opts.hasSession?.() ?? Boolean(opts.getToken());
  if (!hasAuth) return false;
  if (refreshInFlight) return refreshInFlight;
  const refreshPath = opts.refreshPath ?? '/api/v2/auth/refresh';
  const pending = new Promise<boolean>((resolve, reject) => {
    const header: Record<string, string> = {
      'Content-Type': 'application/json',
      // Cookie 会话写请求 CSRF 双保险（与 admin/shared-api 对齐）
      'X-Requested-With': 'XMLHttpRequest'
    };
    // R15-K5：刷新走 getRefreshToken（原始票据）——本地过期门的语义是「过期票不得用于
    // 业务请求」，不代表票据失效：宽限期内仍可凭过期票 /auth/refresh 换新。
    const token = (opts.getRefreshToken ?? opts.getToken)();
    if (token) header.Authorization = 'Bearer ' + token;
    uni.request({
      url: opts.baseUrl + refreshPath,
      method: 'POST',
      header,
      withCredentials: isH5Runtime(),
      timeout: opts.timeoutMs ?? 20_000,
      success(res) {
        const body = res.data as { code?: number; message?: string; data?: MpRefreshData };
        const okBody = res.statusCode === 200 && body?.code === 0;
        if (okBody && body.data?.token) {
          // R15-K4：applyRefreshedToken（写 storage 等）若在 success 回调内抛错，
          // Promise 既不 resolve 也不 reject ⇒ refreshInFlight 永不落定 = 全应用刷新死锁
          //（后续所有 401 都挂在单飞 Promise 上，原请求随之悬挂）。必须收口为 reject。
          try {
            opts.applyRefreshedToken(body.data);
          } catch (e) {
            reject(
              createMpApiError(
                `登录状态续期失败：${e instanceof Error ? e.message : '写本地会话异常'}`,
                undefined,
                'REFRESH_FAILED'
              )
            );
            return;
          }
          resolve(true);
          return;
        }
        // Cookie 会话刷新可能只续 Cookie、不回传 token
        if (okBody && opts.useCookieAuth?.()) {
          try {
            if (body.data) opts.applyRefreshedToken(body.data);
          } catch (e) {
            reject(
              createMpApiError(
                `登录状态续期失败：${e instanceof Error ? e.message : '写本地会话异常'}`,
                undefined,
                'REFRESH_FAILED'
              )
            );
            return;
          }
          resolve(true);
          return;
        }
        if (res.statusCode === 401 || res.statusCode === 403) {
          // CB-070：刷新被拒时后端已按成因分档（超宽限/被下线/纪元重置）。旧写法一律压成
          // 「登录已失效」，补货员只能反复输密码却不知道是哪种成因——这里的 message 会经
          // handleUnauthorized 落到提示。
          reject(
            createMpApiError(
              localizeApiMessage(body?.message, '登录已失效'),
              res.statusCode,
              'UNAUTHORIZED'
            )
          );
          return;
        }
        // 🔴 2026-11-11 修正：此前这里**无条件**把任何非 (200 & code=0) 压成 `401 UNAUTHORIZED`。
        // 网关 `auth_ratelimit`（5r/s）返回 429、上游 5xx、契约异常（200 但没 token）都被压成
        // 「会话失效」⇒ 调用方 `isMpAuthFailure` 判真 ⇒ clearSession + 踢回登录页。
        // 限流/抖动本不该登出：这类失败按**普通错误**回抛，保持登录态、让用户重试。
        const status = res.statusCode;
        reject(
          createMpApiError(
            localizeApiMessage(
              body?.message,
              status ? `刷新登录状态失败 (${status})` : '刷新登录状态失败'
            ),
            status,
            status === 429 ? 'REFRESH_RATE_LIMITED' : 'REFRESH_FAILED'
          )
        );
      },
      fail(err) {
        reject(
          createMpApiError(
            formatMpRequestError(err.errMsg, refreshPath, opts.isDevBuild, opts.baseUrl)
          )
        );
      }
    });
  }).finally(() => {
    refreshInFlight = null;
  });
  refreshInFlight = pending;
  return pending;
}

/**
 * 以 {@code application/x-www-form-urlencoded} 提交的请求体（后端 @RequestParam / 表单绑定可用）。
 *
 * <p>小程序运行时没有 URLSearchParams，手工编码；undefined 字段跳过。PII 走请求体不进 query。</p>
 */
export class FormUrlEncoded {
  constructor(private readonly fields: Record<string, string | undefined>) {}

  toString(): string {
    const parts: string[] = [];
    for (const [key, value] of Object.entries(this.fields)) {
      if (value === undefined) continue;
      parts.push(`${encodeURIComponent(key)}=${encodeURIComponent(String(value))}`);
    }
    return parts.join('&');
  }
}

/**
 * 统一请求：拼 baseUrl、带鉴权头、401 静默刷新重试、403/业务码/网络错误本地化文案。
 * GET/HEAD 在超时/网络错误时额外最多重试 2 次（指数退避）；写操作不自动重试。
 * 与各端原有 request 签名保持一致（path, method, data, auth, retried）。
 */
export function mpRequest<T>(
  opts: MpApiSession,
  path: string,
  method: UniApp.RequestOptions['method'] = 'GET',
  data?: unknown,
  auth = true,
  retried = false
): Promise<T> {
  const methodUpper = String(method || 'GET').toUpperCase();
  const canRetry = methodUpper === 'GET' || methodUpper === 'HEAD';
  if (!canRetry) {
    return mpRequestOnce<T>(opts, path, method, data, auth, retried);
  }
  const maxAttempts = 1 + (opts.getRetryCount ?? 2);
  return (async () => {
    let lastError: unknown;
    for (let attempt = 0; attempt < maxAttempts; attempt++) {
      try {
        return await mpRequestOnce<T>(opts, path, method, data, auth, retried);
      } catch (err) {
        lastError = err;
        if (!isRetriableMpTransportError(err) || attempt >= maxAttempts - 1) {
          throw err;
        }
        await sleep(200 * 2 ** attempt);
      }
    }
    throw lastError instanceof Error ? lastError : createMpApiError('网络错误，请稍后重试');
  })();
}

function sleep(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

/**
 * 低危：语义拆分——本函数判的是「结果未知」（传输失败/5xx，服务端可能已落库），
 * 调用方应保留幂等键/锁定意图先核对，**不是**「可安全自动重试」。
 * 新代码用 isMpOutcomeUnknown；自动重试判定用 isMpAutoRetryableTransportError。
 */
export function isMpOutcomeUnknown(err: unknown): boolean {
  return isRetriableMpTransportError(err);
}

/** 仅传输层失败（超时/网络）才可自动重试；5xx 结果未知不在此列。 */
export function isMpAutoRetryableTransportError(err: unknown): boolean {
  if (!(err instanceof Error) || isMpAuthFailure(err)) return false;
  const code = String((err as MpApiError).code || '').toUpperCase();
  if (code === 'MP_TRANSPORT_TIMEOUT' || code === 'MP_TRANSPORT_NETWORK') return true;
  const st = (err as MpApiError).status;
  if (typeof st === 'number') return false;
  const msg = err.message || '';
  return msg.includes('请求超时') || msg.includes('网络不太稳定') || msg.includes('timeout');
}

export function isRetriableMpTransportError(err: unknown): boolean {
  if (!(err instanceof Error)) return false;
  // 鉴权失败不重试；仅超时/网络层
  if (isMpAuthFailure(err)) return false;
  // 结构化 code 优先（mpRequestOnce fail 通道写入；文案可改，语义不变）
  const code = String((err as MpApiError).code || '').toUpperCase();
  if (code === 'MP_TRANSPORT_TIMEOUT' || code === 'MP_TRANSPORT_NETWORK') return true;
  // R5-B8：HTTP 5xx（含网关 502/504）=「服务端是否已落库未知」——幂等键必须保留，
  // 与「传输未知保留」同一语义；4xx 业务失败（409 等）不在此列，照旧返回 false。
  const st = (err as MpApiError).status;
  if (typeof st === 'number' && st >= 500) return true;
  // 兜底：直构 Error 的旧路径（如上传通道 fail 后 new Error(格式化文案)）仍按文案识别
  const msg = err.message || '';
  return (
    msg.includes('请求超时') ||
    msg.includes('网络不太稳定') ||
    msg.includes('网络错误') ||
    msg.includes('timeout')
  );
}

function mpRequestOnce<T>(
  opts: MpApiSession,
  path: string,
  method: UniApp.RequestOptions['method'] = 'GET',
  data?: unknown,
  auth = true,
  retried = false
): Promise<T> {
  return new Promise((resolve, reject) => {
    // P2 合规收口：H5 首屏隐私弹窗未同意前不发任何网络请求（政策详情页为纯静态，无死锁风险）。
    // 小程序端由微信平台 requirePrivacyAuthorize 机制管控，不走此分支。
    if (isH5PrivacyRuntime() && !hasPrivacyConsent()) {
      reject(createMpApiError('请先阅读并同意隐私政策', 403, 'PRIVACY_CONSENT_REQUIRED'));
      return;
    }
    const isFormBody = data instanceof FormUrlEncoded;
    // X-Requested-With：H5 Cookie 会话的写请求需同源标记（后端 AuthInterceptor CSRF 双保险）
    const header: Record<string, string> = {
      'Content-Type': isFormBody
        ? 'application/x-www-form-urlencoded;charset=UTF-8'
        : 'application/json',
      'X-Requested-With': 'XMLHttpRequest',
      // mp 兼容错误模式：业务驳回（412/409/429/422/400/413）服务端包装为 200+code=原状态码
      // —— 支付宝 IDE 模拟器对非 2xx 走 fail 回调丢 body（2026-12-08 真测定性），
      // 带此头才能在 success 分支还原服务端真实文案。401/403/404/5xx 不包装。
      'X-Error-Mode': '200-json'
    };
    if (auth && opts.getToken()) header.Authorization = 'Bearer ' + opts.getToken();
    uni.request({
      url: opts.baseUrl + path,
      method,
      data: (isFormBody ? data.toString() : data) as UniApp.RequestOptions['data'],
      header,
      withCredentials: isH5Runtime(),
      timeout: opts.timeoutMs ?? 20_000,
      success(res) {
        const body = res.data as { code?: number; message?: string; data?: T };
        if (res.statusCode === 401) {
          // 匿名接口（auth=false，如 server-boot/public-config）收到 401 属网关/路由异常，
          // 绝不能清已登录用户的会话（2026-10-20 接口层审计）：按普通错误 reject。
          if (!auth) {
            reject(
              createMpApiError(
                localizeApiMessage(body?.message, '请求失败 (401)'),
                401,
                'UNAUTHORIZED'
              )
            );
            return;
          }
          // 已经用刷新换来的新票据重放过、仍收到 401 ⇒ 会话确实失效，才允许登出。
          if (retried) {
            reject(opts.handleUnauthorized(body?.message));
            return;
          }
          refreshTokenSilently(opts)
            .then((refreshed) => {
              // 无会话可续（游客 / getToken 因到期已清票）：`refreshTokenSilently` 用 resolve(false)
              // 表示「没什么可刷的」，但旧写法不看返回值照样重放 —— 重放必再 401，且第二次会带着
              // retried=true 落到 handleUnauthorized，把「游客态」当「登录已失效」。
              // 2026-11-11 实证：消费者端首页弹窗打点早于微信静默登录完成，一次打点变成**两条** 401
              //（网关 `POST /marketing/placement-events 401 60B` × 2，60B = 后端「请先登录」）。
              if (!refreshed) {
                reject(
                  createMpApiError(
                    localizeApiMessage(body?.message, '请先登录'),
                    401,
                    'UNAUTHORIZED'
                  )
                );
                return;
              }
              // 中危：非幂等 POST/PATCH 不自动重放（首请求可能已落库），
              // 会话已刷新，提示用户重新提交；带幂等键的写请求照常回放。
              if (!is401ReplaySafe(method, data, path)) {
                reject(createMpApiError('登录状态已刷新，请重新提交', 401, 'AUTH_REFRESHED_RETRY'));
                return;
              }
              mpRequestOnce<T>(opts, path, method, data, auth, true).then(resolve, reject);
            })
            .catch((refreshErr) => {
              // 只有刷新端点「明确 401」才判会话失效走登出（2026-10-23 审计）：
              // 刷新请求自身网络失败/超时（弱网）不代表票据无效，旧代码无条件
              // handleUnauthorized 会把仍有效的会话误杀。此时按普通失败 reject，
              // 用户重试即可，会话保持登录态。
              // CB-070 提示分档：登出时用刷新端点自己的成因（超宽限 / 被下线 / 纪元重置），
              // 旧写法一律压成「登录已失效」，补货员反复输密码也不知道卡在哪一条。
              if (isMpAuthFailure(refreshErr)) {
                const deny = (refreshErr as MpApiError).message || body?.message;
                reject(opts.handleUnauthorized(deny));
                return;
              }
              reject(
                refreshErr instanceof Error
                  ? refreshErr
                  : createMpApiError('网络不稳定，请稍后再试')
              );
            });
          return;
        }
        if (res.statusCode === 403) {
          // 首登强制改密：mc 会话打业务端点回 403「首次登录须先修改密码」→ 统一清会话跳登录
          // （重登时再触发强制改密），区别于普通「权限不足」403。文案与后端 ApiMessages 同源。
          if (body?.message === '首次登录须先修改密码') {
            reject(opts.handleUnauthorized(body.message));
            return;
          }
          reject(createMpApiError(localizeApiMessage(body?.message, '权限不足'), 403, 'FORBIDDEN'));
          return;
        }
        if (res.statusCode >= 200 && res.statusCode < 300 && body?.code === 0) {
          resolve(body.data as T);
          return;
        }
        // X-Error-Mode 包装还原：服务端把业务驳回（412/409/429/422/400/413）包装成
        // HTTP 200 + code=原状态码 + message——此处按 code!=0 还原为带原状态码的
        // 错误对象，下游 classifyOpenError/formatError 语义不变（真实文案直出）。
        if (
          res.statusCode >= 200 &&
          res.statusCode < 300 &&
          body &&
          typeof body.code === 'number' &&
          body.code !== 0
        ) {
          reject(
            createMpApiError(
              localizeApiMessage(body?.message, `请求失败 (${body.code})`),
              body.code
            )
          );
          return;
        }
        const err = createMpApiError(
          localizeApiMessage(body?.message, `请求失败 (${res.statusCode})`),
          res.statusCode
        );
        reject(err);
      },
      fail(err) {
        const kind = classifyMpTransportError(err.errMsg);
        reject(
          createMpApiError(
            formatMpRequestError(err.errMsg, path, opts.isDevBuild, opts.baseUrl),
            undefined,
            kind === 'TIMEOUT'
              ? 'MP_TRANSPORT_TIMEOUT'
              : kind === 'NETWORK'
                ? 'MP_TRANSPORT_NETWORK'
                : undefined
          )
        );
      }
    });
  });
}
