import type { LoginResponse } from '@aicabinet/shared-types';
import { clearDictOverrides } from '@aicabinet/shared-dict';
import { localizeApiMessage } from '@aicabinet/shared-uni/format';
import { parseQuery, queryGet, toQuery } from '@aicabinet/shared-uni/query';
import { getRuntimeApi } from '@aicabinet/shared-uni/runtime-api';
import { loadRuntimeDict as sharedLoadRuntimeDict } from '@aicabinet/shared-uni/dict-runtime';
import {
  createMpApiError,
  formatMpRequestError,
  isMpAuthFailure,
  isRetriableMpTransportError,
  mpRequest,
  refreshTokenSilently as sharedRefreshToken,
  type MpApiSession
} from '@aicabinet/shared-uni/request';
import { buildRechargePrepayBody, type RechargePayScene } from '@/utils/money-ui-contracts';
import { API_BASE_URL } from '@/config/api';
import { isDevBuild } from '@/utils/runtime-flags';
import { showConfirm } from '@/utils/notify';
import { isConsumerBearerExpired, parseConsumerExpiresAt } from '@/utils/consumer-session';
import {
  alipayLoginBody,
  passwordLoginBody,
  planTokenSessionApply,
  smsLoginBody,
  wxH5LoginBody,
  wxLoginBody
} from '@/utils/consumer-auth-session';
import { AuthEndpoints, ConsumerEndpoints } from '@/api/endpoints';
import { clearOpenAttempt, getOrCreateOpenAttempt } from '@/utils/consumer-open-attempt';
import { buildBearerDownloadHeader, classifyDownloadResult } from '@/utils/consumer-download';
import {
  createAdPlayEventQueue,
  createPlacementEventQueue,
  type AdPlayEventBody,
  type PlacementEventBody
} from '@/utils/placement-event-queue';
import { createSessionReadyBus } from '@/utils/session-ready';

export { clearOpenAttempt, getOrCreateOpenAttempt } from '@/utils/consumer-open-attempt';

const BASE_URL = API_BASE_URL;

function formatRequestError(errMsg: string | undefined, path: string) {
  return formatMpRequestError(errMsg, path, isDevBuild, BASE_URL);
}
const TOKEN_KEY = 'consumer_token';
const USER_KEY = 'consumer_user_id';
const EXPIRES_KEY = 'consumer_token_expires';
/** H5：服务端已写 HttpOnly Cookie 时的本地会话标记（不落 JWT） */
const COOKIE_AUTH_KEY = 'consumer_cookie_auth';
/** 用户主动退出后禁止静默微信建档，直到再次点登录 */
const SKIP_SILENT_AUTH_KEY = 'consumer_skip_silent_auth';
const REQUEST_TIMEOUT_MS = 12_000;

function isConsumerH5Runtime() {
  return (
    typeof window !== 'undefined' &&
    typeof navigator !== 'undefined' &&
    !/miniProgram|miniprogram|AlipayClient|AlipayIDE|AliApp/i.test(navigator.userAgent)
  );
}

export function isConsumerCookieAuth() {
  return isConsumerH5Runtime() && uni.getStorageSync(COOKIE_AUTH_KEY) === '1';
}

/** 登录态：本地 JWT（含已过期——宽限期内仍可静默续期）或 H5 Cookie 会话标记。
 * R15-K5：过期不清会话——清了 hasSession 就恒 false，7 天服务端宽限对 bearer 永不可达；
 * 「过期 JWT 不得用于业务请求」由 getConsumerToken 返回空串保证，清会话收敛到
 * 刷新端点明确拒绝（401/403 → handleUnauthorized）这一收口。 */
export function isConsumerLoggedIn() {
  return Boolean(uni.getStorageSync(TOKEN_KEY)) || isConsumerCookieAuth();
}

const mpApiSession: MpApiSession = {
  baseUrl: BASE_URL,
  isDevBuild,
  timeoutMs: REQUEST_TIMEOUT_MS,
  getToken: getConsumerToken,
  // R15-K5：刷新凭原始票据（过期票在 7 天宽限内可换新；本地过期门只管业务请求）
  getRefreshToken: getConsumerRawToken,
  hasSession: isConsumerLoggedIn,
  useCookieAuth: isConsumerCookieAuth,
  clearSession: clearConsumerSession,
  applyRefreshedToken: (data) => applyTokenSession(data as LoginResponse),
  handleUnauthorized: (message) => {
    clearConsumerSession();
    return createMpApiError(localizeApiMessage(message, '登录已失效'), 401, 'UNAUTHORIZED');
  }
};

/** 原始票据（不过期门）：仅 /auth/refresh 通道使用。 */
function getConsumerRawToken() {
  return uni.getStorageSync(TOKEN_KEY) || '';
}

/** 当前登录用户 id（登录/续期时 applyTokenSession 落 storage）；未登录/旧会话无记录返回 ''。 */
export function getConsumerUserId(): string {
  const raw = uni.getStorageSync(USER_KEY);
  return raw == null ? '' : String(raw);
}

export function getConsumerToken() {
  const token = uni.getStorageSync(TOKEN_KEY) || '';
  if (!token) return '';
  // C3：Bearer 路径必须读 expires；**过期不得用于业务请求**（返回空串，请求照 401→静默续期链路）。
  // R15-K5：此处不再 clearConsumerSession——本地硬清会堵死服务端 7 天宽限（过期票据本可
  // /auth/refresh 换新）；清会话统一收敛到刷新明确失败（handleUnauthorized）。
  const expiresAt = parseConsumerExpiresAt(uni.getStorageSync(EXPIRES_KEY));
  if (isConsumerBearerExpired(expiresAt)) {
    return '';
  }
  return token;
}

/** 带鉴权下载到本地临时路径（小程序 video/导出等无法带 Authorization 的场景）。
 * R15-K6：与 merchant 下载通道同口径——401 先静默刷新重放一次，仍失败才清会话登出
 *（旧写法下载 401 直接 clearConsumerSession，token 临期下载被硬杀）。 */
export function downloadAuthedFile(url: string, timeoutMs = 60_000): Promise<string> {
  return downloadAuthedFileOnce(url, timeoutMs).catch(async (e) => {
    if (e instanceof Error && e.message === 'DOWNLOAD_AUTH_EXPIRED') {
      const ok = await refreshTokenSilently().catch(() => false);
      if (ok) return downloadAuthedFileOnce(url, timeoutMs);
      throw mpApiSession.handleUnauthorized();
    }
    throw e;
  });
}

function downloadAuthedFileOnce(url: string, timeoutMs: number): Promise<string> {
  return new Promise((resolve, reject) => {
    if (!isConsumerLoggedIn()) {
      reject(new Error('请先登录'));
      return;
    }
    const header = buildBearerDownloadHeader(getConsumerToken());
    uni.downloadFile({
      url,
      header,
      // #ifdef H5
      withCredentials: true,
      // #endif
      timeout: timeoutMs,
      success(res) {
        const classified = classifyDownloadResult(res.statusCode, Boolean(res.tempFilePath));
        if (classified.unauthorized) {
          // 不在此清会话：交给刷新重放链路收口（重放仍 401 → handleUnauthorized）
          reject(new Error('DOWNLOAD_AUTH_EXPIRED'));
          return;
        }
        if (classified.ok && res.tempFilePath) {
          resolve(res.tempFilePath);
          return;
        }
        reject(new Error(classified.message || `下载失败 (${res.statusCode})`));
      },
      fail(_err) {
        // 不带原始 errMsg（第五轮门禁类 D）：downloadFile:fail cancel 类英文平台串
        // 不得进入 Error message——多数调用方 catch 后兜底，少数会直弹给用户
        reject(new Error('下载失败'));
      }
    });
  });
}

export function clearPendingRechargeStorage() {
  const pendingId = String(uni.getStorageSync('pending_recharge_order_id') || '');
  uni.removeStorageSync('pending_recharge_order_id');
  uni.removeStorageSync('pending_recharge_attempt');
  if (pendingId) uni.removeStorageSync('recharge_resume_soft_' + pendingId);
}

export function clearConsumerSession() {
  uni.removeStorageSync(TOKEN_KEY);
  uni.removeStorageSync(USER_KEY);
  uni.removeStorageSync(EXPIRES_KEY);
  uni.removeStorageSync(COOKIE_AUTH_KEY);
  uni.removeStorageSync('consumer_server_boot');
  uni.removeStorageSync('active_session_id');
  clearOpenAttempt();
  // 未补发的打点属于上一账号：清会话时一并丢弃，避免下一账号登录后
  // applyTokenSession flush 把曝光/点击归因到新账号名下。
  placementQueue?.clear();
  adPlayQueue?.clear();
  clearDictOverrides();
  // 2026-12-15 审查 P2：清会话后下一次 ensure 必须真的跑一遍 bootstrap（节流窗口作废）
  lastBootstrapOkAt = 0;
}

function applyTokenSession(data: LoginResponse) {
  const plan = planTokenSessionApply(data, {
    isH5: isConsumerH5Runtime(),
    alreadyCookieAuth: isConsumerCookieAuth()
  });
  uni.removeStorageSync(SKIP_SILENT_AUTH_KEY);
  if (plan.mode === 'cookie') {
    uni.removeStorageSync(TOKEN_KEY);
    uni.setStorageSync(COOKIE_AUTH_KEY, '1');
  } else {
    uni.setStorageSync(TOKEN_KEY, plan.token);
    uni.removeStorageSync(COOKIE_AUTH_KEY);
  }
  if (plan.userId) {
    uni.setStorageSync(USER_KEY, plan.userId);
  }
  uni.setStorageSync(EXPIRES_KEY, String(plan.expiresAtMs));
  if (plan.serverBootEpoch != null) {
    uni.setStorageSync('consumer_server_boot', plan.serverBootEpoch);
  }
  void sharedLoadRuntimeDict({
    getToken: getConsumerToken,
    fetchRuntime: () => request(ConsumerEndpoints.dictsRuntime, 'GET')
  });
  // 登录/续期落定：① 补发首屏「静默登录完成前」攒下的打点（游客态发出去就是 401，
  // 只能等票据到手再发）；② 广播「会话已就绪」——拉内容的组件（screen-content 投放清单）
  // 不能补发几秒前的快照，必须重拉一次。
  void placementEvents().flush();
  void adPlayEvents().flush();
  consumerSessionReady.emit();
}

async function refreshTokenSilently(): Promise<boolean> {
  return sharedRefreshToken(mpApiSession);
}

export function request<T>(
  path: string,
  method: UniApp.RequestOptions['method'] = 'GET',
  data?: unknown,
  auth = true,
  retried = false
): Promise<T> {
  return mpRequest<T>(mpApiSession, path, method, data, auth, retried);
}

/** 展示位打点的底层发送：只在「当前确实有可用凭证」时被调用（见 canSendTrackedEventsNow）。 */
function sendPlacementEvent(body: PlacementEventBody) {
  return request<void>(ConsumerEndpoints.marketingPlacementEvent, 'POST', body, true);
}

let placementQueue: ReturnType<typeof createPlacementEventQueue> | null = null;

/**
 * 打点队列专用守卫：有「当前可用」的凭证才直发，否则入队等补发。
 *
 * <p>与 `isConsumerLoggedIn` 的差别在**过期票**：后者对过期 JWT 恒真（R15-K5 有意
 * 保留，保 7 天服务端刷新宽限可达），但过期票按 C3 规则拿不到 bearer
 * （`getConsumerToken` 返空串）——直发就是无凭证 401。对打点来说「过期票」与
 * 「游客态」同构：都是暂时没有可用主体，正确动作都是先攒着，等
 * `applyTokenSession`（刷新/登录落定）触发 flush 补发。</p>
 *
 * <p>2026-11-12 实证：隔夜过期票冷启动，网关日志每次都是
 * `POST /marketing/placement-events 401 60B` → 1s 内 `200 48B`（401→静默续期→重放）。
 * 事件没丢，但每次冷启动控制台都留一条 401 噪音；收紧守卫后该路径不再发生。</p>
 */
function canSendTrackedEventsNow() {
  return isConsumerCookieAuth() || Boolean(getConsumerToken());
}

function placementEvents() {
  if (!placementQueue) {
    placementQueue = createPlacementEventQueue({
      isLoggedIn: canSendTrackedEventsNow,
      send: sendPlacementEvent,
      onSendError: (body, err) =>
        console.warn(
          '[marketing] placement event dropped:',
          body.position,
          body.eventType,
          body.campaignId ?? body.activityId ?? '',
          String(err)
        )
    });
  }
  return placementQueue;
}

/**
 * 批次 S 展示位打点（首页 banner / 开门前弹窗 / 关门后弹窗共用一条口）。
 *
 * <p>🔴 打点接口要求登录（后端从登录态取主体，防匿名刷量），但首屏渲染**早于**
 * `App.onLaunch` 的 `ensureConsumerAuth()` —— 2026-11-11 实证：首页弹窗 `popups`
 * 走公开白名单，游客拿到数据就立即上报 ⇒ `POST /marketing/placement-events` 必然
 * `401 60B`（「请先登录」），而且是两条（旧请求层在无会话时也重放一次）。
 * 故这里统一走队列：未登录先暂存，登录成功后由 `applyTokenSession` 触发补发。
 * 调用方一律用这个函数，**禁止**直接 `request(...marketingPlacementEvent...)` 绕过队列。</p>
 *
 * <p>守卫口径见 `canSendTrackedEventsNow`：**过期票同样入队**（2026-11-12 实证，
 * 隔夜票冷启动直发 = 401 噪音 + 静默续期重放；守卫收紧后直发仅发生在票确实可用时）。</p>
 */
export function reportMarketingPlacementEvent(body: PlacementEventBody) {
  placementEvents().report(body);
}

/** 设备推广位打点的底层发送：只在「当前确实有登录态」时被调用（见 adPlayEvents）。 */
function sendAdPlayEvent(body: AdPlayEventBody) {
  return request<null>(ConsumerEndpoints.deviceAdPlay(body.deviceId), 'POST', {
    campaignId: body.campaignId,
    assetId: body.assetId,
    eventType: body.eventType
  });
}

let adPlayQueue: ReturnType<typeof createAdPlayEventQueue> | null = null;

function adPlayEvents() {
  if (!adPlayQueue) {
    adPlayQueue = createAdPlayEventQueue({
      isLoggedIn: canSendTrackedEventsNow,
      send: sendAdPlayEvent,
      onSendError: (body, err) =>
        console.warn(
          '[marketing] ad-play event dropped:',
          body.eventType,
          body.campaignId,
          body.assetId,
          String(err)
        )
    });
  }
  return adPlayQueue;
}

/**
 * 开门页设备推广位打点（`/devices/{id}/ad-play`，MA-150 起主体取登录态）。
 *
 * <p>同展示位打点的成因：`/api/v2/**` 默认拒绝，游客扫码进柜时组件若已渲染就上报，
 * 必然 401。设备投放位现在改为「未登录不拉内容、登录后重拉」（见 device-ad-banner.vue），
 * 正常路径不会在游客态上报；队列是第二道保险 —— token 恰在打点瞬间到期时，
 * 事件不会丢，续期成功后补发。</p>
 */
export function reportDeviceAdPlay(body: AdPlayEventBody) {
  adPlayEvents().report(body);
}

/** 会话就绪总线：首屏「只能登录后再做」的取数（如 screen-content）挂在这里。 */
export const consumerSessionReady = createSessionReadyBus();

/** 注册「登录已就绪」回调；返回取消函数。 */
export function onConsumerSessionReady(listener: () => void) {
  return consumerSessionReady.on(listener);
}

export function uploadDisputeEvidenceFile(
  filePath: string
): Promise<import('@aicabinet/shared-types').FileAttachmentDto> {
  // 接口层审计（2026-10-20）中-7：上传通道原 401 直接报错不自愈——token 过期时用户上传
  // 争议凭证必然失败。对齐 JSON 请求层口径：静默刷新后重试一次，仍 401 再明确报错。
  return uploadDisputeEvidenceOnce(filePath).catch(async (e) => {
    // R2-C1：判据原为 `message.includes('(401)')` —— 后端 401 走
    // GlobalExceptionHandler → ApiResponse.error(401, 中文)，消息是「请先登录/登录已失效」，
    // 永远不含 "(401)" ⇒ 静默刷新分支是死代码，token 过期后上传凭证必失败。
    // 结构化 status 才是真判据；字符串判断留作网关层非 JSON 响应的兜底。
    const status = (e as { status?: unknown } | null)?.status;
    const unauthorized = status === 401 || (e instanceof Error && e.message.includes('(401)'));
    if (unauthorized) {
      const ok = await sharedRefreshToken(mpApiSession).catch(() => false);
      if (ok) return uploadDisputeEvidenceOnce(filePath);
      throw new Error('登录已失效，请重新登录后重试');
    }
    throw e;
  });
}

function uploadDisputeEvidenceOnce(
  filePath: string
): Promise<import('@aicabinet/shared-types').FileAttachmentDto> {
  return new Promise((resolve, reject) => {
    if (!isConsumerLoggedIn()) {
      reject(new Error('请先登录'));
      return;
    }
    const header: Record<string, string> = {
      'X-Requested-With': 'XMLHttpRequest',
      // R18 接缝：上传通道不走 mpRequest，不带此头则后端 413/400 业务驳回不包装，
      // 非 2xx 在部分 mp 运行时走 fail 丢 body，超限话术变「网络错误」。
      'X-Error-Mode': '200-json'
    };
    const token = getConsumerToken();
    if (token) header.Authorization = 'Bearer ' + token;
    uni.uploadFile({
      url: BASE_URL + ConsumerEndpoints.disputesEvidence,
      filePath,
      name: 'file',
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
            data?: import('@aicabinet/shared-types').FileAttachmentDto;
          };
          if (res.statusCode >= 200 && res.statusCode < 300 && body?.code === 0 && body.data) {
            resolve(body.data);
            return;
          }
          // R3-C-R3-1：R2-C1 修复只改了判断侧（读 e.status），构造侧仍是裸 Error ⇒ 判据死代码。
          // 401 必须以结构化 status 到达 catch（对齐同文件下载通道与商户端哨兵式）。
          // R18 接缝：X-Error-Mode 包装后 HTTP 恒 200，真实状态在 body.code（413 等），须还原。
          const upStatus =
            res.statusCode === 401 || body?.code === 401
              ? 401
              : body?.code && body.code !== 0
                ? body.code
                : res.statusCode;
          reject(
            createMpApiError(
              localizeApiMessage(body?.message, `上传失败 (${res.statusCode})`),
              upStatus,
              // R5-A6/C1a：code 只在真 401 挂 —— 500 携 UNAUTHORIZED 会被 isMpAuthFailure 误判
              upStatus === 401 ? 'UNAUTHORIZED' : undefined
            )
          );
        } catch {
          // R5-C1b：非 JSON 响应也带 status —— 判断侧的 401 兜底才对它声称的场景可达
          reject(createMpApiError('上传响应解析失败', res.statusCode));
        }
      },
      fail(err) {
        reject(new Error(formatRequestError(err.errMsg, ConsumerEndpoints.disputesEvidence)));
      }
    });
  });
}

/**
 * 最近一次 bootstrap 成功（会话仍有效）的时间戳。
 *
 * <p>2026-12-15 审查 P2：每个页面的 `onShow` 都会跑一遍 `ensureConsumerAuth`
 * ⇒ `server-boot` + `refresh` 两个请求，快速切页极易撞后端 5r/s 频控（订单页早已自行
 * 做过 60s 节流，这里把它下沉成公共口径）。窗口内直接放行：401 自愈由 request 层单飞刷新
 * 兜底，服务重启的 boot-epoch 探测最多晚 60s——与订单页既有节流的取舍完全一致。
 */
let lastBootstrapOkAt = 0;
const BOOTSTRAP_THROTTLE_MS = 60_000;

export async function bootstrapConsumerSession() {
  if (!isConsumerLoggedIn()) return false;
  if (Date.now() - lastBootstrapOkAt < BOOTSTRAP_THROTTLE_MS) {
    return true;
  }
  let bootEpoch: number | string | undefined;
  try {
    const boot = await request<{ serverBootEpoch?: number }>(
      AuthEndpoints.serverBoot,
      'GET',
      undefined,
      false
    );
    bootEpoch = boot.serverBootEpoch;
  } catch {
    // 仅网关/服务短暂不可达：不清会话（不等于服务已重启）
    lastBootstrapOkAt = Date.now();
    return isConsumerLoggedIn();
  }

  const saved = uni.getStorageSync('consumer_server_boot');
  // 服务重启会换 boot epoch → 必须清会话，要求重新登录
  if (saved !== '' && saved != null && bootEpoch != null && String(saved) !== String(bootEpoch)) {
    clearConsumerSession();
    return false;
  }

  try {
    const ok = await refreshTokenSilently();
    if (ok && bootEpoch != null) {
      uni.setStorageSync('consumer_server_boot', bootEpoch);
    }
    if (ok) {
      lastBootstrapOkAt = Date.now();
    }
    return ok;
  } catch (e) {
    // token 过期/鉴权失败清会话；瞬时网络错误保留本地 token
    if (isMpAuthFailure(e)) {
      clearConsumerSession();
      return false;
    }
    lastBootstrapOkAt = Date.now();
    return isConsumerLoggedIn();
  }
}

export function consumerPasswordLogin(
  phone: string,
  password: string,
  // P2：连续失败后后端要求图形验证码
  captcha?: { captchaId: string; captchaCode: string }
) {
  return request<LoginResponse>(
    AuthEndpoints.passwordLogin,
    'POST',
    passwordLoginBody(phone, password, captcha),
    false
  ).then((data) => {
    applyTokenSession(data);
    return data;
  });
}

export function consumerSmsLogin(phone: string, code: string) {
  return request<LoginResponse>(AuthEndpoints.login, 'POST', smsLoginBody(phone, code), false).then(
    (data) => {
      applyTokenSession(data);
      return data;
    }
  );
}

export function consumerWxLogin(code: string, phoneNumber?: string, phoneCode?: string) {
  return request<LoginResponse>(
    AuthEndpoints.wxLogin,
    'POST',
    wxLoginBody(code, phoneNumber, phoneCode),
    false
  ).then((data) => {
    applyTokenSession(data);
    return data;
  });
}

export function consumerAlipayLogin(authCode: string) {
  return request<LoginResponse>(
    AuthEndpoints.alipayLogin,
    'POST',
    alipayLoginBody(authCode),
    false
  ).then((data) => {
    applyTokenSession(data);
    return data;
  });
}

/** H5 微信网页授权登录（公众号 OAuth code）。 */
export function consumerWxH5Login(code: string) {
  return request<LoginResponse>(AuthEndpoints.wxH5Login, 'POST', wxH5LoginBody(code), false).then(
    (data) => {
      applyTokenSession(data);
      return data;
    }
  );
}

function readQueryParam(name: string): string {
  try {
    if (typeof globalThis === 'undefined') return '';
    const fromSearch = queryGet(globalThis.location.search, name);
    if (fromSearch) return fromSearch;
    const hash = globalThis.location.hash || '';
    const q = hash.includes('?') ? hash.split('?')[1] : '';
    if (q) return queryGet(q, name);
  } catch {
    /* ignore */
  }
  return '';
}

function stripAuthCodeFromUrl() {
  try {
    if (typeof globalThis === 'undefined' || !globalThis.history?.replaceState) return;
    const url = new URL(globalThis.location.href);
    url.searchParams.delete('auth_code');
    url.searchParams.delete('authCode');
    url.searchParams.delete('app_id');
    url.searchParams.delete('source');
    url.searchParams.delete('code');
    url.searchParams.delete('state');
    if (url.hash.includes('?')) {
      const [path, qs] = url.hash.split('?');
      const sp = parseQuery(qs);
      delete sp.auth_code;
      delete sp.authCode;
      delete sp.app_id;
      delete sp.source;
      delete sp.code;
      delete sp.state;
      const next = Object.entries(sp)
        .map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(v)}`)
        .join('&');
      url.hash = next ? `${path}?${next}` : path;
    }
    globalThis.history.replaceState({}, '', url.toString());
  } catch {
    /* ignore */
  }
}

function wxLoginCode(): Promise<string> {
  // 条件编译真排除：竞品品牌文案只进非支付宝产物（转义字面量已被泄漏门禁解码判红）
  let failText = '授权失败';
  // #ifndef MP-ALIPAY
  failText = '微信授权失败';
  // #endif
  return new Promise((resolve, reject) => {
    uni.login({
      provider: 'weixin',
      success(res) {
        if (res.code) resolve(res.code);
        else reject(new Error(failText));
      },
      fail(_err) {
        // 不带原始 errMsg（第五轮门禁类 D）：login:fail cancel 类英文平台串不上浮
        reject(new Error(failText));
      }
    });
  });
}

/**
 * 支付宝小程序静默授权码。
 *
 * 🔴 不用 `uni.login({provider:'alipay'})`：uni 在支付宝端的返回字段是 `authCode`
 * （`my.getAuthCode` 原生契约），而微信端是 `code`——同一段 `success(res)` 里按
 * `res.code` 取会永远得到 undefined，表现为「扫码进来停在登录页、且没有任何报错」。
 * 这里直接调 `my.getAuthCode` 并用 `authCode` 取值，只走一条确定路径。
 *
 * scopes 用 auth_base（静默、不弹授权框、只换 user_id），符合「扫码即建档」的
 * 竞品口径；需要手机号时再走短信登录（支付宝的 getPhoneNumber 需企业主体单独申请）。
 */
function alipayAuthCode(): Promise<string> {
  return new Promise((resolve, reject) => {
    const myApi = getRuntimeApi('my') as
      | {
          getAuthCode?: (options: {
            scopes?: string;
            success?: (res: { authCode?: string }) => void;
            fail?: () => void;
          }) => void;
        }
      | undefined;
    const getAuthCode = myApi?.getAuthCode;
    if (typeof getAuthCode !== 'function') {
      reject(new Error('支付宝授权不可用'));
      return;
    }
    getAuthCode({
      scopes: 'auth_base',
      success(res) {
        const code = res?.authCode;
        if (code) resolve(code);
        else reject(new Error('支付宝授权失败'));
      },
      fail() {
        // 同 wxLoginCode：不把平台英文 errMsg 上浮给用户
        reject(new Error('支付宝授权失败'));
      }
    });
  });
}

export function markConsumerExplicitLogout() {
  uni.setStorageSync(SKIP_SILENT_AUTH_KEY, '1');
}

function shouldSkipSilentAuth() {
  return uni.getStorageSync(SKIP_SILENT_AUTH_KEY) === '1';
}

let ensureAuthInFlight: Promise<boolean> | null = null;
let ensureAuthInFlightForce = false;

/** 竞品式静默登录：扫码进小程序即完成建档，无需先填手机号。主动退出后不再静默重建。 */
export function ensureConsumerAuth(opts?: { force?: boolean }): Promise<boolean> {
  if (ensureAuthInFlight) {
    // force 调用（用户主动点授权登录）不得被在途的非 force 结果吞掉：
    // 非 force 可能因「主动退出后禁止静默建档」直接回 false，force 须在其落定后再真跑一遍。
    if (opts?.force && !ensureAuthInFlightForce) {
      return ensureAuthInFlight.then(
        (ok) => ok || ensureConsumerAuth(opts),
        () => ensureConsumerAuth(opts)
      );
    }
    return ensureAuthInFlight;
  }
  ensureAuthInFlightForce = Boolean(opts?.force);
  const pending = ensureConsumerAuthOnce(opts).finally(() => {
    ensureAuthInFlight = null;
    ensureAuthInFlightForce = false;
  });
  ensureAuthInFlight = pending;
  return pending;
}

async function ensureConsumerAuthOnce(opts?: { force?: boolean }): Promise<boolean> {
  if (isConsumerLoggedIn()) {
    const ok = await bootstrapConsumerSession();
    if (ok) return true;
    // bootstrap clears stale token; fall through to silent wx login on MP.
  }
  // #ifdef H5
  try {
    const channel = (
      readQueryParam('channel') ||
      readQueryParam('entryChannel') ||
      ''
    ).toUpperCase();
    const authCode = readQueryParam('auth_code') || readQueryParam('authCode');
    if (authCode) {
      await consumerAlipayLogin(authCode);
      stripAuthCodeFromUrl();
      return true;
    }
    // 微信网页授权回跳：state=wechat + code
    const state = (readQueryParam('state') || '').toLowerCase();
    const wxCode = readQueryParam('code');
    if (wxCode && (state === 'wechat' || channel === 'WECHAT')) {
      await consumerWxH5Login(wxCode);
      stripAuthCodeFromUrl();
      return true;
    }
    if (channel === 'ALIPAY') {
      // 生产 H5 不允许 mock 建档：真实渠道必须走支付宝授权回跳（authCode）
      if (!isDevBuild) return false;
      // mock / 无授权回跳时：用稳定本地标识完成建档，便于联调开门
      const mockId = uni.getStorageSync('mock_alipay_user_id') || `mock_h5_${Date.now()}`;
      uni.setStorageSync('mock_alipay_user_id', mockId);
      await consumerAlipayLogin(String(mockId));
      return true;
    }
  } catch {
    return false;
  }
  return false;
  // #endif
  // #ifdef MP-WEIXIN
  if (!opts?.force && shouldSkipSilentAuth()) return false;
  try {
    const code = await wxLoginCode();
    await consumerWxLogin(code);
    return true;
  } catch {
    return false;
  }
  // #endif
  // #ifdef MP-ALIPAY
  // 支付宝端：静默授权换 user_id 建档（服务端 /auth/alipay/login 走
  // alipay.system.oauth.token）。🔴 必须排在下面 #ifndef MP-WEIXIN 之前——
  // 那个块对支付宝同样成立，会把这里变成永不执行的死代码。
  if (!opts?.force && shouldSkipSilentAuth()) return false;
  try {
    const code = await alipayAuthCode();
    await consumerAlipayLogin(code);
    return true;
  } catch {
    return false;
  }
  // #endif
  // #ifndef MP-WEIXIN
  // #ifndef H5
  return false;
  // #endif
  // #endif
}

/** 当前页完整路径（含 query，如订单 id）；401 登录回跳用，导出供各页 goLogin 复用。 */
export function currentPagePath(): string {
  try {
    const pages = getCurrentPages();
    const cur = pages[pages.length - 1] as
      { route?: string; options?: Record<string, string> } | undefined;
    if (!cur?.route) return '/pages/index/index';
    const base = '/' + cur.route;
    const opts = cur.options || {};
    const qs = Object.keys(opts)
      .filter((k) => opts[k] != null && opts[k] !== '')
      .map((k) => `${encodeURIComponent(k)}=${encodeURIComponent(String(opts[k]))}`)
      .join('&');
    return qs ? `${base}?${qs}` : base;
  } catch {
    return '/pages/index/index';
  }
}

/**
 * A14 快赢（2026-12-24）：调用方传的 redirect 常是裸路径（如 `/pages/order-detail/order-detail`），
 * 直接用会把当前页参数（订单 id 等）丢掉，登录后回原页却查不到单。
 * redirect 与当前页同路由时，把当前 query 中缺失的键合并进去（已有键以 redirect 为准）。
 */
function withCurrentPageParams(redirect: string): string {
  const current = currentPagePath();
  const [curBase, curQs] = current.split('?');
  if (!curQs) return redirect;
  const [base, qs] = redirect.split('?');
  if (base !== curBase) return redirect;
  if (!qs) return current;
  const existing = new Set(qs.split('&').map((p) => p.split('=')[0]));
  const extra = curQs.split('&').filter((p) => !existing.has(p.split('=')[0]));
  return extra.length ? `${redirect}&${extra.join('&')}` : redirect;
}

export function requireConsumerAuth(message = '请先登录', redirect?: string): Promise<boolean> {
  return ensureConsumerAuth().then(async (ok) => {
    if (!ok) {
      const target = redirect ? withCurrentPageParams(redirect) : currentPagePath();
      const confirmed = await showConfirm({
        title: '需要登录',
        content: message,
        confirmText: '去登录'
      });
      if (confirmed) {
        uni.navigateTo({
          url: '/pages/login/login?redirect=' + encodeURIComponent(target)
        });
      }
    }
    return ok;
  });
}

export function fetchCaptcha() {
  return request<{ captchaId: string; imageBase64: string }>(
    AuthEndpoints.captcha,
    'GET',
    null,
    false
  );
}

export function sendSmsCode(phone: string, captchaId?: string, captchaCode?: string) {
  // 铁律 40 家族：mp 运行时无 URLSearchParams（修复 2026-10-14 短信登录真机 ReferenceError）。
  // A5：purpose=consumer 必须带——后端无 purpose 且无图形码的请求走运营重置发码
  // （静默成功不发码）；图形验证码仅失败达阈值后才传，平时不带。
  const params: Record<string, string> = { phoneNumber: phone, purpose: 'consumer' };
  if (captchaId && captchaCode) {
    params.captchaId = captchaId;
    params.captchaCode = captchaCode;
  }
  const q = toQuery(params);
  return request<void>(AuthEndpoints.smsCode(q), 'POST', null, false);
}

/** 登出：服务端吊销 JWT（失败也清本地会话）。 */
export async function logoutConsumerSession() {
  try {
    if (isConsumerLoggedIn()) {
      await request<void>(AuthEndpoints.logout, 'POST', null, true);
    }
  } catch {
    /* 吊销失败仍清本地，避免卡在坏会话 */
  } finally {
    clearConsumerSession();
    clearPendingRechargeStorage();
    markConsumerExplicitLogout();
  }
}

/**
 * AU-149：自助注销账户（服务端匿名化 + 拒绝续期）。
 * 守卫未过（余额未清/协议未解除/退款进行中）服务端回 409，错误文案由 showError 呈现。
 * 无论服务端结果如何，成功路径都清本地会话（与登出同口径）。
 */
export async function deleteConsumerAccount() {
  // 2026-12-08：原 try/finally 在 409 守卫失败（余额未清/协议未解除/退款进行中）
  // 时也会清本地会话 ⇒ 注销被拒却被静默登出，与 mine.vue「409 后留在本页」意图相悖。
  // 改为仅在请求成功后清理；失败把服务端守卫文案（409 message）抛给 showError 直出。
  await request<void>(ConsumerEndpoints.accountDelete, 'POST', null, true);
  clearConsumerSession();
  clearPendingRechargeStorage();
  markConsumerExplicitLogout();
}

/**
 * 售后满意度评价双口兼容：主路径 404/405（灰度/回滚到无此口的旧后端）时
 * 回退旧口再试一次。404/405 表示请求未被处理，不会重复评价；
 * 其它错误（已评价 409、参数 400 等）直接抛给页面呈现，不回退、不假成功。
 * 反馈：主 /feedback/{id}/rating（2026-12-28 新增）→ 旧 /consumer/feedback/{id}/rating
 * （2026-12-24 起存在，仅 HANDLED/CLOSED）；争议：主 /consumer/disputes/{id}/rating。
 */
async function postSatisfactionRating(
  primaryPath: string,
  legacyPath: string,
  body: { rating: number; comment?: string }
): Promise<unknown> {
  try {
    return await request<unknown>(primaryPath, 'POST', body);
  } catch (e) {
    const status = (e as { status?: unknown } | null)?.status;
    if (status === 404 || status === 405) {
      return request<unknown>(legacyPath, 'POST', body);
    }
    throw e;
  }
}

export const consumerApi = {
  account: () => request<import('@aicabinet/shared-types').AccountDto>(ConsumerEndpoints.account),
  createRechargePrepay: (
    channel: 'WECHAT' | 'ALIPAY',
    amountCents: number,
    idempotencyKey: string,
    /** 支付宝小程序内支付必须显式声明：服务端据此走 alipay.trade.create 而非 wap 表单 */
    payScene?: RechargePayScene
  ) =>
    request<import('@aicabinet/shared-types').RechargePrepayResponse>(
      ConsumerEndpoints.rechargePrepay,
      'POST',
      buildRechargePrepayBody({ channel, amountCents, idempotencyKey, payScene })
    ),
  getRechargeOrder: (orderId: string) =>
    request<import('@aicabinet/shared-types').RechargeOrderDto>(
      ConsumerEndpoints.rechargeOrder(orderId)
    ),
  createMockRecharge: (
    amountCents: number,
    idempotencyKey: string,
    // A5：渠道必填——探测不到时默认微信会让支付宝端 dev 充值落错渠道腿
    channel: 'WECHAT' | 'ALIPAY'
  ) =>
    request<import('@aicabinet/shared-types').RechargePrepayResponse>(
      ConsumerEndpoints.rechargePrepay,
      'POST',
      // 支付宝充值后端只接受小程序场景（网页已下线），mock 入口同样要带 payScene
      buildRechargePrepayBody({
        channel,
        amountCents,
        idempotencyKey,
        payScene: channel === 'ALIPAY' ? 'MINI_APP' : undefined
      })
    ),
  confirmMockRecharge: (orderId: string) =>
    request<import('@aicabinet/shared-types').RechargeOrderDto>(
      ConsumerEndpoints.mockRechargeSuccess(orderId),
      'POST'
    ),
  cancelRecharge: (orderId: string) =>
    request<import('@aicabinet/shared-types').RechargeOrderDto>(
      ConsumerEndpoints.rechargeCancel(orderId),
      'POST'
    ),
  /** C-P2-4：充值记录统一走 consumerApi，禁止页面裸 get 路径。 */
  listRecharges: (page = 0, size = 20) =>
    request<
      import('@aicabinet/shared-types').PageResult<
        import('@aicabinet/shared-types').RechargeOrderDto
      >
    >(ConsumerEndpoints.recharges(page, size)),
  balanceTransactions: (page = 0, size = 20) =>
    request<
      import('@aicabinet/shared-types').PageResult<
        import('@aicabinet/shared-types').BalanceTransactionDto
      >
    >(ConsumerEndpoints.accountTransactions(page, size)),
  signPayScore: () =>
    request<import('@aicabinet/shared-types').PayContractDto>(
      ConsumerEndpoints.payscoreSign,
      'POST'
    ),
  signAlipayAgreement: () =>
    request<import('@aicabinet/shared-types').PayContractDto>(
      ConsumerEndpoints.alipayAgreementSign,
      'POST'
    ),
  /**
   * MA-407：发起微信免确认收款授权。返回 packageInfo 供 JSAPI 拉起微信授权页，
   * 用户在微信点同意后长期有效（以后提现打款免逐笔确认）。
   */
  requestWechatPayoutAuthorization: (displayName?: string) =>
    request<{
      outAuthorizationNo: string;
      packageInfo: string;
      state: string;
      mchId: string;
    }>(ConsumerEndpoints.wechatPayoutAuthorization, 'POST', { displayName }),
  wechatPayoutAuthorizationStatus: () =>
    request<{ outAuthorizationNo: string; packageInfo?: string; state: string; mchId: string }>(
      ConsumerEndpoints.wechatPayoutAuthorization,
      'GET'
    ),
  closeWechatPayoutAuthorization: () =>
    request<{ outAuthorizationNo: string; packageInfo?: string; state: string; mchId: string }>(
      ConsumerEndpoints.wechatPayoutAuthorizationClose,
      'POST'
    ),
  /**
   * G9：用户主动解约（关闭免密代扣）。幂等 —— 没有已开通合约时同样返回 200。
   * 返回刷新后的 `AccountDto`（与签约端点同款），前端整份替换即可。
   */
  unsignPayContract: () =>
    request<import('@aicabinet/shared-types').AccountDto>(
      ConsumerEndpoints.payContractUnsign,
      'POST'
    ),
  /** L2-身份展示：自助设置微信昵称（1-20 字符，后端校验；仅能改本人）。 */
  updateNickname: (nickname: string) =>
    request<void>(ConsumerEndpoints.accountNickname, 'PUT', { nickname }),
  listBalanceRefunds: () =>
    request<import('@aicabinet/shared-types').BalanceRefundRequestDto[]>(
      ConsumerEndpoints.balanceRefunds
    ),
  applyBalanceRefund: (amountCents: number, reason?: string, idemKey?: string) =>
    request<import('@aicabinet/shared-types').BalanceRefundRequestDto>(
      ConsumerEndpoints.balanceRefunds,
      'POST',
      {
        amountCents,
        reason,
        // V343：服务端幂等键——同一提交意图重试/重放返回原单，不重复冻结/退款
        ...(idemKey ? { idemKey } : {})
      }
    ),
  /** 批次2 退余额撤回：仅待审核，冻结释放 */
  withdrawBalanceRefund: (requestId: number | string) =>
    request<import('@aicabinet/shared-types').BalanceRefundRequestDto>(
      ConsumerEndpoints.balanceRefundWithdraw(requestId),
      'POST'
    ),
  deviceStatus: (deviceId: string) =>
    request<import('@aicabinet/shared-types').DeviceStatusDto>(
      ConsumerEndpoints.deviceStatus(deviceId)
    ),
  deviceProducts: (deviceId: string) =>
    request<import('@aicabinet/shared-types').DeviceProduct[]>(
      ConsumerEndpoints.deviceProducts(deviceId)
    ),
  screenContent: (deviceId: string) =>
    request<import('@aicabinet/shared-types').ScreenContentDto>(
      ConsumerEndpoints.deviceScreenContent(deviceId)
    ),
  /**
   * 开门页设备推广位打点。**走队列**（未登录先暂存、续期后补发），
   * 不要改成直连端点：游客态直连必产 401，且会把一次上报变成两次（见 request.ts 的 401 分档）。
   */
  reportAdPlay: (
    deviceId: string,
    body: { campaignId: number; assetId: number; eventType: 'IMPRESSION' | 'COMPLETE' | 'CLICK' }
  ): Promise<null> => {
    reportDeviceAdPlay({ deviceId, ...body });
    return Promise.resolve(null);
  },
  createSession: async (deviceId: string, entryChannel?: string | null) => {
    const attempt = getOrCreateOpenAttempt(deviceId);
    const body: {
      deviceId: string;
      idempotencyKey: string;
      entryChannel?: string;
    } = {
      deviceId: attempt.deviceId,
      idempotencyKey: attempt.idempotencyKey
    };
    const channel = String(entryChannel || '')
      .trim()
      .toUpperCase();
    if (channel === 'WECHAT' || channel === 'ALIPAY') {
      body.entryChannel = channel;
    }
    // 券包「设为优先使用」已下线：不再读 preferred_coupon_id 残留，结算自动择优。
    try {
      uni.removeStorageSync('preferred_coupon_id');
    } catch {
      /* ignore */
    }
    try {
      return await request<import('@aicabinet/shared-types').SessionDto>(
        ConsumerEndpoints.sessions,
        'POST',
        body
      );
    } catch (firstError) {
      // C1：仅超时/网络层错误才重试；余额不足、柜机忙、频控等确定性业务错误直接抛出，
      // 避免对 POST /sessions 二次提交（有 idempotencyKey 兜底，但仍会触发频控/风控）
      if (!isRetriableMpTransportError(firstError)) {
        throw firstError;
      }
      await new Promise((resolve) => setTimeout(resolve, 600));
      try {
        return await request<import('@aicabinet/shared-types').SessionDto>(
          ConsumerEndpoints.sessions,
          'POST',
          body
        );
      } catch {
        throw firstError;
      }
    }
  },
  activeSession: () =>
    request<import('@aicabinet/shared-types').SessionDto | null>(ConsumerEndpoints.sessionsActive),
  getSession: (sessionId: string) =>
    request<import('@aicabinet/shared-types').SessionDto>(ConsumerEndpoints.session(sessionId)),
  cancelSession: (sessionId: string) =>
    request<import('@aicabinet/shared-types').SessionDto>(
      ConsumerEndpoints.sessionCancel(sessionId),
      'POST'
    ),
  updateSessionCart: (
    sessionId: string,
    body: import('@aicabinet/shared-types').SessionCartRequest
  ) =>
    request<import('@aicabinet/shared-types').SessionDto>(
      ConsumerEndpoints.sessionCart(sessionId),
      'PUT',
      body
    ),
  /** 演示关门结算：无柜机硬件时模拟关门（后端 mockEnabled 才放行）。 */
  demoCloseSession: (sessionId: string) =>
    request<import('@aicabinet/shared-types').SessionDto>(
      ConsumerEndpoints.sessionDemoClose(sessionId),
      'POST'
    ),
  getSessionOrder: (sessionId: string) =>
    request<import('@aicabinet/shared-types').OrderDetailDto>(
      ConsumerEndpoints.sessionOrder(sessionId)
    ),
  getLiveCart: (sessionId: string) =>
    request<{
      sessionId: string;
      items: Array<{
        skuId: string;
        skuName?: string;
        quantity: number;
        unitPriceCents: number;
        lineAmountCents: number;
      }>;
      totalQty: number;
      totalAmountCents: number;
    }>(ConsumerEndpoints.sessionLiveCart(sessionId)),
  listOrders: (page = 0, size = 20) =>
    request<
      import('@aicabinet/shared-types').PageResult<import('@aicabinet/shared-types').OrderSummary>
    >(ConsumerEndpoints.orders(page, size)),
  /** C-P2-9：待补缴角标，勿拉整页订单再 filter。 */
  pendingOrderCount: () => request<{ count: number }>(ConsumerEndpoints.ordersPendingCount),
  getOrder: (orderId: string) =>
    request<import('@aicabinet/shared-types').OrderDetailDto>(
      ConsumerEndpoints.orderDetail(orderId)
    ),
  /**
   * 补缴待支付订单。
   *
   * @param channel F6：结算页**显式选择**的支付方式（BALANCE / WECHAT / ALIPAY）。
   *                不传 ⇒ 服务端按既有规则自动决策（与接入前一致）。
   *                传了 ⇒ 服务端只按该渠道扣款、**不降级**；渠道未就绪返回 412。
   */
  payOrder: (orderId: string, channel?: string) =>
    request<import('@aicabinet/shared-types').OrderDetailDto>(
      ConsumerEndpoints.orderPay(orderId),
      'POST',
      channel ? { channel } : undefined
    ),
  fileDispute: (body: import('@aicabinet/shared-types').FileDisputeRequest) =>
    request<import('@aicabinet/shared-types').DisputeTicketDto>(
      ConsumerEndpoints.disputes,
      'POST',
      body
    ),
  listMyDisputes: () =>
    request<import('@aicabinet/shared-types').DisputeTicketDto[]>(ConsumerEndpoints.disputesMine),
  getMyDispute: (opts: { ticketId?: string; sessionId?: string }) => {
    const q = [
      opts.ticketId ? `ticketId=${encodeURIComponent(opts.ticketId)}` : '',
      opts.sessionId ? `sessionId=${encodeURIComponent(opts.sessionId)}` : ''
    ]
      .filter(Boolean)
      .join('&');
    const path = ConsumerEndpoints.disputesMineDetail(q || undefined);
    return request<import('@aicabinet/shared-types').DisputeTicketDto>(path);
  },
  uploadDisputeEvidence: (filePath: string) => uploadDisputeEvidenceFile(filePath),
  /** 争议补充证据/说明：仅本人 OPEN 工单，附图总量后端守 5 张 */
  supplementDisputeEvidence: (
    ticketId: string,
    body: {
      evidenceFileIds?: number[];
      note?: string;
      /** V672 幂等键：同键同载荷回放不重复追加 */
      idempotencyKey?: string;
    }
  ) =>
    request<import('@aicabinet/shared-types').DisputeTicketDto>(
      ConsumerEndpoints.disputeSupplementEvidence(ticketId),
      'POST',
      body
    ),
  /** 争议撤回：仅本人 OPEN；已付不动钱，未付按确认账单扣款（金额以后端 billPaid 口径为准） */
  withdrawDispute: (ticketId: string) =>
    request<import('@aicabinet/shared-types').DisputeTicketDto>(
      ConsumerEndpoints.disputeWithdraw(ticketId),
      'POST'
    ),
  /** 争议结案满意度评价。W-11：旧回退端点后端不存在、回退必然再404，已删，只走主端点。 */
  rateDispute: (ticketId: string, body: { rating: number; comment?: string }) =>
    request<unknown>(ConsumerEndpoints.disputeRating(ticketId), 'POST', body),
  refundOrder: (orderId: string, body: import('@aicabinet/shared-types').OrderRefundRequest) =>
    request<import('@aicabinet/shared-types').OrderRefundResultDto>(
      ConsumerEndpoints.orderRefund(orderId),
      'POST',
      body
    ),
  /** MA-512：按行退款金额只读预估；失败/无返回由调用方降级为「不写金额」文案 */
  estimateRefund: (orderId: string, body: import('@aicabinet/shared-types').OrderRefundRequest) =>
    request<{ refundCents: number }>(ConsumerEndpoints.orderRefundEstimate(orderId), 'POST', body),
  applyInvoice: (
    orderId: string,
    body: { title: string; taxNo?: string; email?: string; titleType?: 'PERSONAL' | 'ENTERPRISE' }
  ) =>
    request<{
      invoiceId: number;
      status: string;
      statusLabel?: string;
      promisedDeliverAt?: string;
      promiseWorkingDays?: number;
    }>(ConsumerEndpoints.orderInvoice(orderId), 'POST', body),
  /** A5 首次绑定手机号发码（占位号账号；已占用号后端不发码） */
  sendPhoneBindCode: (phone: string) =>
    request<void>(ConsumerEndpoints.accountPhoneBindSendCode, 'POST', { phone }),
  /** A5 首次绑定手机号：短信验证码或微信授权码二选一；不换会话，成功后刷新账户 */
  bindPhone: (body: { phone?: string; code?: string; wxPhoneCode?: string }) =>
    request<void>(ConsumerEndpoints.accountPhoneBind, 'POST', body),
  /** V604 手机号换绑发码：OLD 当前号 / NEW 新号 */
  sendPhoneRebindCode: (body: { target: 'OLD' | 'NEW'; newPhone?: string }) =>
    request<void>(ConsumerEndpoints.accountPhoneRebindSendCode, 'POST', body),
  /** V604 手机号换绑：成功作废全部旧会话，返回新 token（调用方须替换本地会话） */
  rebindPhone: (body: {
    oldCode?: string;
    wxPhoneCode?: string;
    newPhone: string;
    newCode: string;
  }) =>
    request<LoginResponse>(ConsumerEndpoints.accountPhoneRebind, 'POST', body).then((data) => {
      applyTokenSession(data);
      return data;
    }),
  // ⚠️ 以下三个方法当前页面未调用，但均对应真实后端端点（AccountController /invoices、
  // PublicConfigController /policies、ConsumerNotificationController /read-all）——
  // API client 层「有后端无调用方」不算死代码，2026-10-23 曾误删后恢复（教训：删前必须核后端端点存在性）
  listMyInvoices: () =>
    request<
      Array<{
        invoiceId: number;
        orderId: string;
        title: string;
        amountCents: number;
        status: string;
        statusLabel?: string;
        titleType?: string;
        promisedDeliverAt?: string;
        promiseWorkingDays?: number;
        deliveredAt?: string;
        // 后端 InvoiceRequestDto 本就回带，旧类型丢弃导致驳回理由/接收邮箱/红冲额
        // 消费者看不到（后台驳回了只显示「已驳回」不知原因）。
        rejectReason?: string;
        email?: string;
        createdAt?: string;
        issuedAt?: string;
        redFlushRefundCents?: number | null;
      }>
    >(ConsumerEndpoints.accountInvoices),
  /** 批次2 开票撤回：仅待开票 */
  withdrawInvoice: (invoiceId: number | string) =>
    request<{ invoiceId: number; status: string }>(
      ConsumerEndpoints.accountInvoiceWithdraw(invoiceId),
      'POST'
    ),
  consumerPublicConfig: () =>
    request<Record<string, string>>(ConsumerEndpoints.publicConsumerConfig, 'GET', null, false),
  // 2026-12-24 支付宝审查：远端协议按渠道分版，支付宝端必须带 channel=alipay，
  // 否则远端默认版（含微信/OpenID/财付通）会覆盖内置支付宝稿。
  consumerPublicPolicies: (channel: 'wechat' | 'alipay' = 'wechat') =>
    request<
      {
        type: string;
        title: string;
        version: string;
        updatedAt: string;
        sections: { title: string; paragraphs: string[] }[];
      }[]
    >(`${ConsumerEndpoints.publicPolicies}?channel=${channel}`, 'GET', null, false),
  reportDeviceFault: (
    deviceId: string,
    body: import('@aicabinet/shared-types').DeviceFaultReportRequest
  ) =>
    request<{ reportId: string; message: string }>(
      ConsumerEndpoints.deviceFaultReport(deviceId),
      'POST',
      body
    ),
  /** V666 本人报修进度（状态/处理结果，最近 50 条） */
  listMyFaultReports: () =>
    request<
      Array<{
        reportId: number;
        deviceId: string;
        issueType: string;
        issueTypeLabel?: string;
        description?: string;
        status: string;
        statusLabel?: string;
        handleNote?: string;
        handledAt?: string;
        createdAt?: string;
      }>
    >(ConsumerEndpoints.deviceFaultReportsMine),
  /** V666 撤回报修：仅待处理 */
  withdrawFaultReport: (reportId: number | string) =>
    request<{ reportId: number; status: string; statusLabel?: string }>(
      ConsumerEndpoints.deviceFaultReportWithdraw(reportId),
      'POST'
    ),
  /** V611 录像单独同意状态（首次开门前查询；consented=false 须弹勾选窗）。 */
  videoRecordingConsentStatus: () =>
    request<{ consented: boolean; version: string; consentedAt?: string | null }>(
      ConsumerEndpoints.videoRecordingConsent
    ),
  /** V611 记录录像单独同意（勾选后调用；失败不得放行开门）。 */
  recordVideoRecordingConsent: (version: string) =>
    request<{ consented: boolean; version: string; consentedAt?: string | null }>(
      ConsumerEndpoints.videoRecordingConsent,
      'POST',
      { agreed: true, version }
    ),
  /** 撤回录像单独同意（POST 无 body；成功回包 consented=false，下次开门须重新同意）。 */
  withdrawVideoRecordingConsent: () =>
    request<{ consented: boolean; version: string; consentedAt?: string | null }>(
      ConsumerEndpoints.videoRecordingConsentWithdraw,
      'POST'
    ),
  submitFeedback: (body: import('@aicabinet/shared-types').SubmitFeedbackRequest) =>
    request<import('@aicabinet/shared-types').UserFeedbackDto>(
      ConsumerEndpoints.feedback,
      'POST',
      body
    ),
  listMyFeedback: () =>
    request<import('@aicabinet/shared-types').UserFeedbackDto[]>(ConsumerEndpoints.feedbackMine),
  /** 批次2 反馈撤回：仅待处理 */
  withdrawFeedback: (feedbackId: number | string) =>
    request<import('@aicabinet/shared-types').UserFeedbackDto>(
      ConsumerEndpoints.feedbackWithdraw(feedbackId),
      'POST'
    ),
  /** 反馈追问：仅已回复，追问后回待处理重新排队 */
  followUpFeedback: (feedbackId: number | string, content: string) =>
    request<import('@aicabinet/shared-types').UserFeedbackDto>(
      ConsumerEndpoints.feedbackFollowUp(feedbackId),
      'POST',
      { content }
    ),
  /**
   * 反馈已回复/已处理后满意度评价：主路径 ConsumerEndpoints.feedbackRating
   * （2026-12-28 新增，HANDLED/REPLIED）；灰度/回滚旧后端无此口时 404/405 回退
   * ConsumerEndpoints.feedbackRatingLegacy（2026-12-24 起存在，仅 HANDLED/CLOSED，
   * REPLIED 在旧后端会 409 如实报错）。两口回包形状不同（DTO / RatingView），
   * 调用方不得依赖回包，成功后以本地/重拉列表为准。
   */
  rateFeedback: (feedbackId: string, body: { rating: number; comment?: string }) =>
    postSatisfactionRating(
      ConsumerEndpoints.feedbackRating(feedbackId),
      ConsumerEndpoints.feedbackRatingLegacy(feedbackId),
      body
    ),

  memberProfile: () =>
    request<import('@aicabinet/shared-types').OpenApiMemberProfileDto>(
      ConsumerEndpoints.memberProfile
    ),
  memberPoints: () =>
    request<import('@aicabinet/shared-types').OpenApiMemberPointsSummaryDto>(
      ConsumerEndpoints.memberPoints
    ),
  memberPointsLog: (limit = 50) =>
    request<import('@aicabinet/shared-types').OpenApiMemberPointsLogDto[]>(
      ConsumerEndpoints.memberPointsLog(limit)
    ),
  redeemItems: () =>
    request<import('@aicabinet/shared-types').OpenApiPointsRedeemItemDto[]>(
      ConsumerEndpoints.memberRedeemItems
    ),
  /**
   * 积分兑换（2026-12-10 审查 P2：补幂等凭据）。
   *
   * `idempotencyKey` 可空 —— 不传即老口径（服务端按非幂等路径处理）。
   * 传了则同一意图的重试由服务端去重（复用 `user_coupon.source_ref` 幂等发券口径），
   * 不会重复扣积分 / 重复发券。键由 `utils/redeem-idempotency` 按兑换项落盘复用。
   */
  redeemPoints: (itemId: number, idempotencyKey?: string) =>
    request<import('@aicabinet/shared-types').OpenApiCouponDto>(
      ConsumerEndpoints.memberRedeem,
      'POST',
      idempotencyKey ? { itemId, idempotencyKey } : { itemId }
    ),
  notifications: (limit = 50) =>
    request<import('@aicabinet/shared-types').OpenApiNotificationDto[]>(
      ConsumerEndpoints.memberNotifications(limit)
    ),
  notificationUnreadCount: () =>
    request<{ count: number }>(ConsumerEndpoints.memberNotificationsUnreadCount),
  markNotificationRead: (id: number) =>
    request<void>(ConsumerEndpoints.memberNotificationRead(id), 'POST'),
  markAllNotificationsRead: () =>
    request<void>(ConsumerEndpoints.memberNotificationsReadAll, 'POST'),
  notifyPrefs: () =>
    request<import('@aicabinet/shared-types').OpenApiNotifyPrefDto[]>(
      ConsumerEndpoints.memberNotificationPrefs
    ),
  updateNotifyPref: (category: string, enabled: boolean) =>
    request<import('@aicabinet/shared-types').OpenApiNotifyPrefDto>(
      ConsumerEndpoints.memberNotificationPrefs,
      'PUT',
      {
        category,
        enabled
      }
    ),
  wechatOfficialBindTicket: () =>
    request<import('@aicabinet/shared-types').OpenApiWeChatOfficialBindTicketDto>(
      ConsumerEndpoints.memberOfficialAccountBindTicket,
      'POST'
    ),
  wechatOfficialUnbind: () => request<void>(ConsumerEndpoints.memberOfficialAccountUnbind, 'POST'),
  wechatOfficialStatus: () =>
    request<import('@aicabinet/shared-types').OpenApiWeChatOfficialBindingStatusDto>(
      ConsumerEndpoints.memberOfficialAccountStatus
    ),
  marketingBanners: (deviceId?: string) =>
    request<import('@aicabinet/shared-types').OpenApiMarketingBannerDto[]>(
      deviceId
        ? `${ConsumerEndpoints.marketingBanners}?deviceId=${encodeURIComponent(deviceId)}`
        : ConsumerEndpoints.marketingBanners,
      'GET',
      undefined,
      false
    ),
  /** P3-6：小程序轮播位曝光/点击留痕（须登录；服务端 60s 窗口去重） */
  marketingAdEvent: (campaignId: number, assetId: number, eventType: 'IMPRESSION' | 'CLICK') =>
    request<void>(
      ConsumerEndpoints.marketingAdEvent(campaignId),
      'POST',
      { assetId, eventType },
      true
    ),
  /**
   * 批次 S：展示位打点。banner 位带 campaignId（AdCampaign），弹窗位带 activityId（PromotionActivity）
   * ——两个 id 不塞同一列，所以参数是可选的。
   *
   * 🔴 必须走 `reportMarketingPlacementEvent`（未登录先入队、登录后补发），
   * 不要在这里直连端点：首屏渲染早于微信静默登录，直连必产 401（2026-11-11 实证）。
   */
  reportPlacementEvent: (body: PlacementEventBody) => reportMarketingPlacementEvent(body),
  /** CB-082 活动弹窗：position=POPUP_BEFORE_OPEN / POPUP_AFTER_CLOSE，最多 1 条 */
  marketingPopups: (position: 'POPUP_BEFORE_OPEN' | 'POPUP_AFTER_CLOSE', deviceId?: string) =>
    request<MarketingPopup[]>(ConsumerEndpoints.marketingPopups(position, deviceId), 'GET'),
  // auth=true：有 token 时带上，后端可返回「已领取/查看券包」；无 token 仍可游客浏览
  marketingCampaigns: () =>
    request<import('@aicabinet/shared-types').OpenApiMarketingCampaignDto[]>(
      ConsumerEndpoints.marketingCampaignsActive,
      'GET',
      undefined,
      true
    ),
  claimCampaign: (activityId: number, idempotencyKey?: string) =>
    request<import('@aicabinet/shared-types').OpenApiCouponDto>(
      ConsumerEndpoints.marketingCampaignClaim(activityId),
      'POST',
      idempotencyKey ? { idempotencyKey } : undefined
    ),
  myCoupons: (status?: string) =>
    request<import('@aicabinet/shared-types').OpenApiCouponDto[]>(
      ConsumerEndpoints.coupons(status)
    ),
  couponCount: () => request<number>(ConsumerEndpoints.couponsCount),
  listAnnouncements: () =>
    request<import('@aicabinet/shared-types').AnnouncementDto[]>(
      ConsumerEndpoints.announcements,
      'GET',
      undefined,
      false
    ),
  getAnnouncement: (id: number) =>
    request<import('@aicabinet/shared-types').AnnouncementDto>(
      ConsumerEndpoints.announcement(id),
      'GET',
      undefined,
      false
    )
};

/**
 * 兼容别名（2026-10-23 复核：9 个均有调用方导入，非死代码；逐步迁移到 OpenApiXxx 后再删）。
 * 已删除的真死代码：get/post 薄包装、consumerPublicHelp（零调用，见本日审计清理）。
 */
/** @deprecated 使用 OpenApiMemberProfileDto */
export type MemberProfileDto = import('@aicabinet/shared-types').OpenApiMemberProfileDto;

/** @deprecated 使用 OpenApiMemberPointsSummaryDto */
export type MemberPointsSummaryDto =
  import('@aicabinet/shared-types').OpenApiMemberPointsSummaryDto;

/** @deprecated 使用 OpenApiMemberPointsLogDto */
export type MemberPointsLogDto = import('@aicabinet/shared-types').OpenApiMemberPointsLogDto;

/** @deprecated 使用 OpenApiPointsRedeemItemDto */
export type PointsRedeemItemDto = import('@aicabinet/shared-types').OpenApiPointsRedeemItemDto;

/** @deprecated 使用 OpenApiNotificationDto */
export type NotificationDto = import('@aicabinet/shared-types').OpenApiNotificationDto;

/** @deprecated 使用 OpenApiNotifyPrefDto */
export type NotifyPrefDto = import('@aicabinet/shared-types').OpenApiNotifyPrefDto;

/** CB-082 活动弹窗（后端 MarketingPopupDto）；无对应 shared-types 别名，就地声明 */
export interface MarketingPopup {
  activityId: number;
  title?: string;
  description?: string;
  position: 'POPUP_BEFORE_OPEN' | 'POPUP_AFTER_CLOSE' | string;
  imageUrl?: string;
  ctaPath?: string;
  imageWidth?: number | null;
  imageHeight?: number | null;
}

/** @deprecated 使用 OpenApiMarketingBannerDto */
export type MarketingBannerDto = import('@aicabinet/shared-types').OpenApiMarketingBannerDto;

/** @deprecated 使用 OpenApiMarketingCampaignDto */
export type MarketingCampaignDto = import('@aicabinet/shared-types').OpenApiMarketingCampaignDto;

/** @deprecated 使用 OpenApiCouponDto */
export type CouponDto = import('@aicabinet/shared-types').OpenApiCouponDto;
