import { consumerApi, getConsumerUserId } from '@/utils/consumer-api';
import { getRuntimeApi } from '@aicabinet/shared-uni/runtime-api';
import { showError, showSuccess } from '@/utils/notify';

const PENDING_RECHARGE_KEY = 'pending_recharge_order_id';

/**
 * 充值幂等 attempt（与退余额 refundIdemKey 同口径，补齐充值侧）：
 *
 * <p>旧实现三处入口每次点击都生成新 key。预下单超时（服务端可能已建单）、收银台结果未知、
 * 到账轮询超时后用户再点一次 = 新 key = 新单 + 再拉一次收银台 ⇒ 同一意图可能付两次。
 * 现把「本次意图」落 storage：同渠道同金额、TTL 内重试复用同一 key，服务端按 key 重放同一单；
 * 成功到账 / 用户取消 / 明确未发起 / 终态取消关闭时清 attempt（下一次点击是新意图，换新 key）；
 * 结果未知（确认中/轮询超时/预下单网络失败）保留 attempt。改金额或渠道视为新意图。
 * attempt 绑定发起用户 userId：切账号后同渠道同额不得复用旧账号的 key——服务端按
 * key 查到他人订单整单 409（INVALID_REQUEST），旧实现 attempt 不清、TTL 30 分钟内
 * 一直失败。无 userId 的存量 attempt 在当前用户已知时同样不复用（归属不可证）。
 * TTL 对齐服务端待支付自动取消默认 30 分钟：过期后点击按新意图处理。
 */
const PENDING_ATTEMPT_KEY = 'pending_recharge_attempt';
const RECHARGE_ATTEMPT_TTL_MS = 30 * 60 * 1000;

type RechargeAttempt = {
  key: string;
  channel: string;
  amountCents: number;
  createdAt: number;
  /** 发起用户（consumer_user_id）；存量 attempt 无此字段，当前用户已知时不复用。 */
  userId?: string;
  orderId?: string;
};

function readRechargeAttempt(): RechargeAttempt | null {
  try {
    const raw = uni.getStorageSync(PENDING_ATTEMPT_KEY);
    if (!raw) return null;
    const parsed = (typeof raw === 'string' ? JSON.parse(raw) : raw) as Partial<RechargeAttempt>;
    if (
      typeof parsed?.key !== 'string' ||
      !parsed.key ||
      typeof parsed.channel !== 'string' ||
      typeof parsed.amountCents !== 'number' ||
      typeof parsed.createdAt !== 'number'
    ) {
      return null;
    }
    return parsed as RechargeAttempt;
  } catch {
    return null;
  }
}

export function resolveRechargeAttemptKey(
  channel: 'WECHAT' | 'ALIPAY',
  amountCents: number,
  freshKey: string,
  nowMs: number = Date.now(),
  userId: string = getConsumerUserId()
): string {
  const stored = readRechargeAttempt();
  if (
    stored &&
    // 归属必须同人：存量无 userId 且当前已知 ⇒ 不可证是本人，按新意图换 key；
    // 两边都未知（旧会话/H5 cookie 未落 userId）维持旧口径复用，避免同人重试新建单。
    (stored.userId ?? '') === userId &&
    stored.channel === channel &&
    stored.amountCents === amountCents &&
    nowMs - stored.createdAt >= 0 &&
    nowMs - stored.createdAt <= RECHARGE_ATTEMPT_TTL_MS
  ) {
    return stored.key;
  }
  const attempt: RechargeAttempt = {
    key: freshKey,
    channel,
    amountCents,
    createdAt: nowMs,
    userId
  };
  uni.setStorageSync(PENDING_ATTEMPT_KEY, JSON.stringify(attempt));
  return freshKey;
}

/** 只清属于本 attempt 的记录，避免误清用户随后发起的另一笔意图。 */
export function clearRechargeAttempt(key: string): void {
  if (readRechargeAttempt()?.key === key) uni.removeStorageSync(PENDING_ATTEMPT_KEY);
}

/** 预下单拿到 orderId 后绑定 attempt：进页恢复确认该单终态时可连 attempt 一起清。 */
function bindRechargeAttemptOrder(key: string, orderId: string): void {
  const stored = readRechargeAttempt();
  if (stored?.key === key && orderId) {
    uni.setStorageSync(PENDING_ATTEMPT_KEY, JSON.stringify({ ...stored, orderId }));
  }
}

/**
 * 终态错误：本意图已确定不会到账，清 attempt 让下一次点击换新 key 建新单。
 *
 * 中危（2026-12-30）：原宽泛子串 /取消|关闭|404|不存在/ 会误清 attempt——
 * 「取消失败请重试」「活动已关闭」「金额 4040 分」这类非终态文案一旦命中，
 * 下一次点击换新 key，旧单若其实已建/已付就可能重复充值。现收紧为：
 * - 结构化优先：status=404 或 code=NOT_FOUND/CANCELLED/REFUNDED；
 * - 文案只认锚定的终态短语（已取消支付/订单已取消/订单已关闭/已退款/订单不存在），
 *   且带否定/失败后缀（取消失败/未取消/关闭失败）不算终态。
 * 拿不准一律保留 attempt（结果未知同口径，宁可回放旧单不可新键重付）。
 */
export function isTerminalRechargeError(e: unknown): boolean {
  if (!(e instanceof Error)) return false;
  const err = e as Error & { status?: number; code?: string };
  const code = String(err.code || '')
    .trim()
    .toUpperCase();
  if (err.status === 404 || code === 'NOT_FOUND' || code === 'CANCELLED' || code === 'REFUNDED') {
    return true;
  }
  const msg = err.message || '';
  if (/取消失败|未取消|关闭失败|未关闭|退款失败|取消中|关闭中/.test(msg)) return false;
  return /已取消支付|订单已取消|充值已取消|订单已关闭|充值已关闭|已退款|订单不存在|充值单不存在|\bCANCELLED\b|\bREFUNDED\b|\bNOT_FOUND\b/i.test(
    msg
  );
}

export function savePendingRechargeOrder(orderId: string) {
  uni.setStorageSync(PENDING_RECHARGE_KEY, orderId);
}

export function peekPendingRechargeOrder(): string {
  return String(uni.getStorageSync(PENDING_RECHARGE_KEY) || '');
}

export function clearPendingRechargeOrder() {
  uni.removeStorageSync(PENDING_RECHARGE_KEY);
}

export function takePendingRechargeOrder(): string {
  const id = peekPendingRechargeOrder();
  if (id) forgetPendingRecharge(id);
  return id;
}

/**
 * 清 pending 时**必须**连「已轻提示过」标记一起清（R2-C6）。
 *
 * <p>`recharge_resume_soft_<orderId>` 原先只写不删，每个出过异常的单号都会在 storage 里
 * 永久留一个键（单号唯一 ⇒ 键只增不减）。标记本身只是「这单别再弹一次」，
 * pending 一旦消失它就失去意义。
 */
function forgetPendingRecharge(orderId: string): void {
  // R3-C-R3-3：键归属校验 —— resume 轮询 A 期间用户发起了 B（单键已被 B 覆盖），
  // A 的终态回调不得把 B 的 pending 清掉（B「支付成功但到账慢」会失去自动恢复兜底）。
  // pending 为空或就是本单时照常清；softKey 永远清本单自己的。
  const pending = peekPendingRechargeOrder();
  if (!pending || pending === orderId) clearPendingRechargeOrder();
  // 该单已终态收口（到账/取消/不存在）：绑定的 attempt 一并清，
  // 否则下一次同额充值会复用旧 key 命中 PAID 重放、假成功而不真正充值。
  if (readRechargeAttempt()?.orderId === orderId) uni.removeStorageSync(PENDING_ATTEMPT_KEY);
  const softKey = `recharge_resume_soft_${orderId}`;
  if (uni.getStorageSync(softKey)) uni.removeStorageSync(softKey);
}

/** 查单错误的结构化字段（MpApiError：status=HTTP/业务码，code=传输/鉴权语义码）。 */
type RechargeQueryError = Error & { status?: number; code?: string };

/** 订单不存在（脏 pending 的终态）：404 / NOT_FOUND / 文案「不存在」。 */
function isRechargeOrderNotFound(e: unknown): boolean {
  if (!(e instanceof Error)) return false;
  const err = e as RechargeQueryError;
  return (
    err.status === 404 ||
    String(err.code || '').toUpperCase() === 'NOT_FOUND' ||
    // 文案只认锚定短语：裸「404/不存在」子串会把金额/其它对象不存在误判订单终态
    /订单不存在|充值单不存在|\bNOT_FOUND\b/i.test(err.message)
  );
}

/**
 * 查单失败是否只是瞬态（值得下一拍重试）：传输层超时/断网、408/429、5xx。
 * 其余（404 订单不存在、401/403 登录失效、其它 4xx 业务驳回）都是终态——
 * 再轮询多少拍结果都一样，只会白等并把脏 pending 一直留着。
 */
function isTransientRechargeQueryError(e: unknown): boolean {
  if (!(e instanceof Error)) return false;
  const err = e as RechargeQueryError;
  const code = String(err.code || '').toUpperCase();
  if (code === 'MP_TRANSPORT_TIMEOUT' || code === 'MP_TRANSPORT_NETWORK') return true;
  if (typeof err.status === 'number') {
    return err.status === 408 || err.status === 429 || err.status >= 500;
  }
  // 无结构化状态码的旧路径错误：只认明确的网络/超时文案，其余按终态抛。
  return /超时|timeout|无法连接|网络|request:fail/i.test(err.message);
}

/**
 * 充值订单状态归一：预下单重放判 PAID 时做了 toUpperCase、查单轮询却精确匹配，
 * 后端回小写/混合大小写时一处认到账一处不认（2026-12-29 不对称收口）。
 */
export function normalizeRechargeStatus(status: unknown): string {
  return String(status || '')
    .trim()
    .toUpperCase();
}
export function isRechargePaidStatus(status: unknown): boolean {
  return normalizeRechargeStatus(status) === 'PAID';
}
export function isRechargeTerminalStatus(status: unknown): boolean {
  const s = normalizeRechargeStatus(status);
  return s === 'CANCELLED' || s === 'REFUNDED';
}

export async function pollRechargePaid(orderId: string, attempts = 30, intervalMs = 2000) {
  for (let i = 0; i < attempts; i++) {
    try {
      const order = await consumerApi.getRechargeOrder(orderId);
      if (isRechargePaidStatus(order.status)) return order;
      if (isRechargeTerminalStatus(order.status)) {
        throw new Error('充值订单已取消或关闭');
      }
    } catch (e) {
      // R18-B：弱网下单次查单失败（超时/断网）不得打死整个到账轮询——
      // 旧写法第一次网络抖动即 abort，用户被告知失败而钱可能已到账，
      // 易诱发重复充值。次数耗尽仍抛确认超时，pending 保留由进页恢复兜底。
      // 🔴 M-05：但只容忍瞬态错误；404/401/403 等终态原样抛出——旧写法把它们
      // 一并吞掉继续轮询，脏 pending 永不清、每次进「我的」白等 8×1.5s，
      // 且 doResumePendingRecharge 的 404 清理分支永远命中不了。
      if (!isTransientRechargeQueryError(e)) throw e;
    }
    if (i < attempts - 1) await delay(intervalMs);
  }
  throw new Error('充值结果确认超时，请稍后在「我的」页刷新余额');
}

/**
 * 收银台结果未知（非用户取消的 fail）时的收口，与支付宝 F-08 同口径：
 * 先查单——已 PAID 按到账返回并清 pending；已取消/关闭清 pending 抛错；
 * 仍待支付或查单本身失败 ⇒ 保留 pending 抛「确认中」，交给进页恢复，
 * 绝不直接判未支付诱导重复付款。
 */
export async function settleUnknownRechargeOutcome(orderId: string): Promise<'paid'> {
  try {
    const latest = await consumerApi.getRechargeOrder(orderId);
    if (isRechargePaidStatus(latest?.status)) {
      forgetPendingRecharge(orderId);
      return 'paid';
    }
    if (isRechargeTerminalStatus(latest?.status)) {
      forgetPendingRecharge(orderId);
      throw new Error('充值订单已取消或关闭');
    }
  } catch (e) {
    if (e instanceof Error && /取消|关闭/.test(e.message)) throw e;
    // M-05：订单不存在是终态——清脏 pending 并原样抛，不再伪装「确认中」；
    // 401/403 等非瞬态同样原样抛（pending 保留，重新登录后进页恢复接着确认）。
    if (isRechargeOrderNotFound(e)) {
      forgetPendingRecharge(orderId);
      throw e;
    }
    if (!isTransientRechargeQueryError(e)) throw e;
    // 瞬态查单失败 = 结果仍未知：保留 pending
  }
  throw new Error('支付结果确认中，请稍后在「我的」页刷新余额');
}

function delay(ms: number) {
  return new Promise<void>((resolve) => setTimeout(resolve, ms));
}

/**
 * 进页自动恢复：单飞包装。
 * 🔴 2026-11-10 审计 P1-7：本函数内部要跑 8×1.5s 的短轮询，原先由页面 `await` 串在
 * onShow 恢复链最前面 ⇒ 有残留 pending 时每次进页都先卡约 12 秒。
 * 现由调用方 `void`（不阻塞其它恢复），并用模块级 in-flight 闩防止每次进页叠加并发轮询。
 */
let resumeInflight: Promise<boolean> | null = null;

export function resumePendingRechargeIfAny(): Promise<boolean> {
  if (resumeInflight) return resumeInflight;
  resumeInflight = doResumePendingRecharge().finally(() => {
    resumeInflight = null;
  });
  return resumeInflight;
}

async function doResumePendingRecharge(): Promise<boolean> {
  const orderId = peekPendingRechargeOrder();
  if (!orderId) return false;
  try {
    // 短轮询：覆盖沙箱收银台回跳后的短暂延迟；未支付则静默保留 pending
    await pollRechargePaid(orderId, 8, 1500);
    forgetPendingRecharge(orderId);
    showSuccess('充值已到账');
    return true;
  } catch (e) {
    const msg = e instanceof Error ? e.message : '充值确认失败';
    // 未完成支付 / 网络抖动：保留 pending，不弹干扰 toast
    if (/超时|timeout|无法连接|网络|request:fail/i.test(msg)) {
      return false;
    }
    // 已取消/关闭/不存在：清掉 pending，避免每次进「我的」都弹错误。
    // 必须走锚定终态判据：宽泛子串会把「取消失败/活动已关闭/金额4040」误判终态，
    // forgetPendingRecharge 连绑定 attempt 一起清，下一次点击换新 key 可能重复充值。
    if (isTerminalRechargeError(e) || isRechargeOrderNotFound(e)) {
      forgetPendingRecharge(orderId);
      return false;
    }
    // W-12：403=当前账号无权查此单（多为换号残留的他人单），清脏 pending 防持续轮询；
    // 401 登录失效才保留（重新登录后进页恢复接着确认）。
    const status = e instanceof Error ? (e as RechargeQueryError).status : undefined;
    const code = e instanceof Error ? String((e as RechargeQueryError).code || '') : '';
    if (status === 403 || /FORBIDDEN/i.test(code)) {
      forgetPendingRecharge(orderId);
      return false;
    }
    if (status === 401 || /UNAUTHORIZED/i.test(code)) {
      return false;
    }
    // 开发阶段：避免反复弹错误；仅保留一次轻提示并可手动清理
    const softKey = `recharge_resume_soft_${orderId}`;
    if (!uni.getStorageSync(softKey)) {
      uni.setStorageSync(softKey, '1');
      showError('有一笔充值待确认，稍后刷新余额即可', 2500);
    }
    return false;
  }
}

type WxPayLike = {
  timeStamp?: string;
  timestamp?: string;
  nonceStr?: string;
  packageValue?: string;
  package?: string;
  signType?: string;
  paySign?: string;
  debugInfo?: Record<string, string>;
};

function wxPayMode(prepay: { debugInfo?: Record<string, string>; wxPay?: WxPayLike }) {
  return String(prepay.debugInfo?.mode || prepay.wxPay?.debugInfo?.mode || '').toLowerCase();
}

/**
 * 微信收银台 fail 是否**明确未发起**（L-09）：环境不支持、参数/签名被收银台
 * 在扣款前驳回——这类失败不可能已扣款，保留 pending 只会让进页恢复白轮询
 * 并把真实原因吞成「确认中」。其余（system error/网络/未知文案）一律按
 * 结果未知处理，绝不凭文案猜测未扣款。
 */
export function isWxPayDefinitelyNotInitiated(message: string): boolean {
  // 条件编译真排除：竞品品牌短语只进非支付宝产物（转义字面量已被泄漏门禁解码判红）；
  // 支付宝端不调微信收银台、该短语不会出现，中性兜底不改变其余判据。
  let brandPattern = '仅支持本应用小程序';
  // #ifndef MP-ALIPAY
  brandPattern = '仅支持微信小程序';
  // #endif
  return new RegExp(
    `${brandPattern}|当前环境不支持|not supported|unsupported|参数(错误|缺失|无效)|parameter|missing parameter|invalid (total_fee|parameter|sign|appid|mch|nonce|package|timestamp)|签名(错误|无效)|sign error|access denied|permission denied|未开通`,
    'i'
  ).test(message);
}

/** 调起微信收银台（仅小程序 live 可用） */
export function invokeWxRequestPayment(wxPay: WxPayLike): Promise<void> {
  return new Promise((resolve, reject) => {
    // #ifdef MP-WEIXIN
    const pkg = wxPay.packageValue || wxPay.package || '';
    uni.requestPayment({
      provider: 'wxpay',
      timeStamp: String(wxPay.timeStamp || wxPay.timestamp || ''),
      nonceStr: String(wxPay.nonceStr || ''),
      package: pkg,
      signType: (wxPay.signType as 'RSA' | 'MD5' | undefined) || 'RSA',
      paySign: String(wxPay.paySign || ''),
      success: (res) => {
        // 与支付宝 tradePay 只认 resultCode 9000 同口径：success 回调也须核 errMsg，
        // 非 :ok 按结果未知 reject，上层查单收口，不凭回调名假定已付。
        const msg = String((res as { errMsg?: string })?.errMsg || '');
        if (!msg || /:ok$/i.test(msg.trim())) {
          resolve();
          return;
        }
        reject(new Error(msg));
      },
      fail: (err) => {
        // 用户主动取消不是错误：微信返回 requestPayment:fail cancel 原文（英文平台串，
        // 绕过 notify 封装的中文口径）。转成中文提示，pending 单仍保留由上层兜底续跑。
        const msg = String(err?.errMsg || '');
        if (/cancel/i.test(msg)) {
          reject(new Error('已取消支付'));
          return;
        }
        reject(new Error(msg || '微信支付失败'));
      }
    });
    // #endif
    // #ifndef MP-WEIXIN
    reject(new Error('当前环境不支持该支付方式，请在对应应用内重试'));
    // #endif
  });
}

/**
 * 微信充值：
 * - live + 小程序：requestPayment + 轮询到账
 * - mock / H5：预下单后 mock-success 即时到账（本地可测）
 */
export async function runWeChatRecharge(
  amountCents: number,
  idempotencyKey: string
): Promise<{
  orderId: string;
  mode: 'mock' | 'live';
}> {
  const key = resolveRechargeAttemptKey('WECHAT', amountCents, idempotencyKey);
  let prepay: Awaited<ReturnType<typeof consumerApi.createRechargePrepay>>;
  try {
    prepay = await consumerApi.createRechargePrepay('WECHAT', amountCents, key);
    bindRechargeAttemptOrder(key, prepay.orderId);
  } catch (e) {
    // 终态（同 key 单已取消/关闭）清 attempt；网络/超时等未知结果保留，同意图重试复用同 key
    if (isTerminalRechargeError(e)) clearRechargeAttempt(key);
    throw e;
  }
  // 服务端终态重放：同 key 单已 PAID ⇒ 已到账，不拉收银台、不调 mock 确认
  if (isRechargePaidStatus(prepay.debugInfo?.status)) {
    forgetPendingRecharge(prepay.orderId);
    clearRechargeAttempt(key);
    return { orderId: prepay.orderId, mode: 'live' };
  }
  const rawMode = wxPayMode(prepay);
  // 审计 P2-16：mock 必须是后端显式声明（后端恒发 debugInfo.mode）。mode 缺失且无收银台签名、
  // 或声明 live 却缺签名时一律 fail-closed 报错——歧义落到 mock 确认接口在生产是事故面。
  if (rawMode === 'mock') {
    try {
      await consumerApi.confirmMockRecharge(prepay.orderId);
    } catch (e) {
      if (isTerminalRechargeError(e)) clearRechargeAttempt(key);
      throw e;
    }
    clearRechargeAttempt(key);
    return { orderId: prepay.orderId, mode: 'mock' };
  }
  if (!prepay.wxPay) {
    throw new Error('支付参数缺失：预下单未返回收银台签名，请稍后重试');
  }
  savePendingRechargeOrder(prepay.orderId);
  try {
    await invokeWxRequestPayment(prepay.wxPay as WxPayLike);
  } catch (e) {
    // 用户取消收银台：这笔不会到账，立即清 pending（2026-11-10 审计 P1-7：
    // 不清则之后每次进首页/我的都要白等一轮 8×1.5s 恢复轮询）。
    if (e instanceof Error && /已取消支付/.test(e.message)) {
      forgetPendingRecharge(prepay.orderId);
      clearRechargeAttempt(key);
      throw e;
    }
    // L-09：明确未发起（环境不支持/参数被驳回）不可能已扣款——清 pending
    // 并抛原始原因，不伪装「确认中」让用户白等恢复轮询。
    if (e instanceof Error && isWxPayDefinitelyNotInitiated(e.message)) {
      forgetPendingRecharge(prepay.orderId);
      clearRechargeAttempt(key);
      throw e;
    }
    // R18-B：其余非取消 fail（弱网/客户端异常）结果未知——对齐支付宝 F-08
    // 先查单再决定，旧写法一律清 pending 判失败，可能已扣款却诱导重复充值。
    // 「确认中」时 attempt 必须保留：用户再点同意图复用同 key，不新建单重复扣款。
    try {
      await settleUnknownRechargeOutcome(prepay.orderId);
    } catch (settleError) {
      if (isTerminalRechargeError(settleError)) clearRechargeAttempt(key);
      throw settleError;
    }
    clearRechargeAttempt(key);
    return { orderId: prepay.orderId, mode: 'live' };
  }
  try {
    await pollRechargePaid(prepay.orderId, 20, 1500);
  } catch (e) {
    // 轮询超时=结果未知，保留 attempt+pending；终态取消/关闭才清 attempt
    if (isTerminalRechargeError(e)) clearRechargeAttempt(key);
    throw e;
  }
  forgetPendingRecharge(prepay.orderId);
  clearRechargeAttempt(key);
  return { orderId: prepay.orderId, mode: 'live' };
}

/**
 * 支付宝充值：
 * - live：跳转表单/链接（沙箱进件）
 * - mock：预下单后走统一 mock-success 即时到账（无真实进件）
 */
/**
 * 支付宝小程序收银台：`my.tradePay({ tradeNO })`。
 *
 * 🔴 不能走 `uni.requestPayment`：uni 在支付宝端的 requestPayment 需要传入
 * `orderStr`/`tradeNO` 等支付宝字段，而本仓微信分支传的是 timeStamp/package/paySign
 * （微信 JSAPI 形状）——原样搬过来必定 `-100` 参数错误，且报错文案是英文平台串。
 * 因此单独封装，且 resultCode 按支付宝官方码表翻译成中文。
 */
/**
 * `my.tradePay` 的结果分类。
 *
 * 🔴 2026-12-10 P2：8000（处理中）/ 6002（网络异常）**不是失败**——支付宝官方码表里这两种
 * 都表示「订单可能已付款，结果待确认」。原实现把它们与 6001（用户取消）一起 reject，
 * 调用方随即 `forgetPendingRecharge` 清掉 pending 并抛错 ⇒ 用户丢了「支付成功但到账慢」
 * 的自动恢复兜底（之后进页不再自动轮询，只能自己想起来去刷新余额）。
 */
export type AlipayTradePayOutcome = 'paid' | 'pending' | 'cancelled' | 'failed';

export function invokeAlipayTradePay(tradeNo: string): Promise<AlipayTradePayOutcome> {
  return new Promise((resolve, reject) => {
    const myApi = getRuntimeApi('my') as
      | {
          tradePay?: (options: {
            tradeNO?: string;
            success?: (res: { resultCode?: string; memo?: string }) => void;
            fail?: () => void;
          }) => void;
        }
      | undefined;
    const tradePay = myApi?.tradePay;
    if (typeof tradePay !== 'function') {
      reject(new Error('当前环境不支持支付宝支付'));
      return;
    }
    tradePay({
      tradeNO: tradeNo,
      success(res) {
        const code = String(res?.resultCode || '');
        if (code === '9000') {
          resolve('paid');
          return;
        }
        // 6001=用户中途取消；99=用户点「忘记密码」退出收银台（iOS）：均未完成付款
        if (code === '6001' || code === '99') {
          resolve('cancelled');
          return;
        }
        // 8000=处理中、6002=网络异常、6004=处理结果未知（有可能已成功）：
        // 结果未知 ⇒ 必须保留 pending 走轮询兜底，不得当失败清掉（2026-12-28 补 6004）
        if (code === '8000' || code === '6002' || code === '6004') {
          resolve('pending');
          return;
        }
        // 其余（4000=订单处理失败、4=无权限调用、未知码）：归 failed，调用方先查一次单
        // 再决定去留——明确失败码也不直接清 pending，避免与服务端异步到账竞态误判未支付
        resolve('failed');
      },
      // API 调用本身失败（客户端异常/网络）：按未完成处理，不保留 pending
      //（与 2026-11-10 审计 P1-7「不留脏 pending」同口径）。
      fail() {
        resolve('failed');
      }
    });
  });
}

/**
 * 支付宝小程序充值（live）：trade.create 拿 tradeNo → my.tradePay → 轮询到账。
 * 与 H5 分支的区别只有「怎么拉起收银台」：这里服务端必须收到 payScene=MINI_APP，
 * 否则会返回 wap 表单（小程序里表单会被支付宝客户端拦掉）。
 */
/**
 * 支付宝充值结果。
 *
 * 🔴 2026-12-10 F4：`settled` 才是调用方该关心的语义——MP-ALIPAY 下 live 分支是
 * `my.tradePay` **拉起收银台并轮询到 PAID 之后**才返回，即钱已到账；
 * 旧调用方按「H5 跳收银台、到账靠异步通知」处理（提示“已跳转支付宝”并直接 return），
 * 导致抽屉/我的/充值页余额与记录都不刷新，用户会以为没充上而重复充值。
 */
export type AlipayRechargeResult = {
  orderId: string;
  mode: 'mock' | 'live';
  /** 返回时是否已确认到账（false = 仅跳转外部收银台，到账靠异步通知）。 */
  settled: boolean;
};

async function runAlipayMiniRecharge(
  amountCents: number,
  idempotencyKey: string
): Promise<AlipayRechargeResult> {
  const key = resolveRechargeAttemptKey('ALIPAY', amountCents, idempotencyKey);
  let prepay: Awaited<ReturnType<typeof consumerApi.createRechargePrepay>>;
  try {
    prepay = await consumerApi.createRechargePrepay('ALIPAY', amountCents, key, 'MINI_APP');
    bindRechargeAttemptOrder(key, prepay.orderId);
  } catch (e) {
    if (isTerminalRechargeError(e)) clearRechargeAttempt(key);
    throw e;
  }
  // 服务端终态重放：同 key 单已 PAID ⇒ 已到账，不拉收银台、不调 mock 确认
  if (isRechargePaidStatus(prepay.debugInfo?.status)) {
    forgetPendingRecharge(prepay.orderId);
    clearRechargeAttempt(key);
    return { orderId: prepay.orderId, mode: 'live', settled: true };
  }
  const rawMode = String(prepay.debugInfo?.mode || '').toLowerCase();
  if (rawMode !== 'live' && rawMode !== 'mock') {
    throw new Error('支付参数缺失：预下单未声明支付模式，请稍后重试');
  }
  if (rawMode === 'mock') {
    try {
      await consumerApi.confirmMockRecharge(prepay.orderId);
    } catch (e) {
      if (isTerminalRechargeError(e)) clearRechargeAttempt(key);
      throw e;
    }
    clearRechargeAttempt(key);
    return { orderId: prepay.orderId, mode: 'mock', settled: true };
  }
  const tradeNo = prepay.alipayPay?.tradeNo;
  if (!tradeNo) {
    throw new Error('未获取到支付宝交易号，请稍后重试');
  }
  savePendingRechargeOrder(prepay.orderId);
  let outcome: AlipayTradePayOutcome;
  try {
    outcome = await invokeAlipayTradePay(tradeNo);
  } catch (e) {
    // L-09 同类：环境不支持（无 my.tradePay）明确未发起，清 pending 抛原始原因；
    // 此前裸抛把 pending 留下，进页恢复对一笔不可能到账的单白轮询。
    forgetPendingRecharge(prepay.orderId);
    clearRechargeAttempt(key);
    throw e;
  }
  if (outcome === 'cancelled') {
    // 用户取消：这一笔不会自动到账，清 pending 避免每次进页白等一轮轮询
    forgetPendingRecharge(prepay.orderId);
    clearRechargeAttempt(key);
    throw new Error('已取消支付');
  }
  if (outcome === 'failed') {
    // F-08：tradePay 的 fail 回调/未知码可能是收银台已扣款但客户端异常。
    // 先查一次订单状态再决定，不能一律判未支付并清 pending（会诱导用户重复支付）。
    try {
      const latest = await consumerApi.getRechargeOrder(prepay.orderId);
      if (isRechargePaidStatus(latest?.status)) {
        forgetPendingRecharge(prepay.orderId);
        clearRechargeAttempt(key);
        return { orderId: prepay.orderId, mode: 'live', settled: true };
      }
      if (isRechargeTerminalStatus(latest?.status)) {
        forgetPendingRecharge(prepay.orderId);
        clearRechargeAttempt(key);
        throw new Error('充值订单已取消或关闭');
      }
    } catch (e) {
      if (e instanceof Error && e.message === '充值订单已取消或关闭') throw e;
      // M-05 同类：订单不存在清脏 pending 原样抛；其它非瞬态（401/403）原样抛保留 pending
      if (isRechargeOrderNotFound(e)) {
        forgetPendingRecharge(prepay.orderId);
        clearRechargeAttempt(key);
        throw e;
      }
      if (!isTransientRechargeQueryError(e)) throw e;
      // 瞬态查单失败属于结果未知：保留 pending+attempt，交给进页恢复/同意图重试兜底
    }
    throw new Error('支付结果确认中，请稍后在「我的」页刷新余额');
  }
  // 🔴 2026-12-10 P2：paid 与 pending（8000/6002）都走轮询兜底；pending 时轮询超时
  // 会抛错且 **不清 pending**，下次进页由 resumePendingRechargeIfAny 接着确认。
  try {
    await pollRechargePaid(prepay.orderId, 20, 1500);
  } catch (e) {
    if (isTerminalRechargeError(e)) clearRechargeAttempt(key);
    throw e;
  }
  forgetPendingRecharge(prepay.orderId);
  clearRechargeAttempt(key);
  // 到这一步已经轮询到 PAID ⇒ settled=true（见 AlipayRechargeResult 注释）
  return { orderId: prepay.orderId, mode: 'live', settled: true };
}

export async function runAlipayRecharge(
  amountCents: number,
  idempotencyKey: string
): Promise<AlipayRechargeResult> {
  // #ifdef MP-ALIPAY
  return runAlipayMiniRecharge(amountCents, idempotencyKey);
  // #endif
  // #ifndef MP-ALIPAY
  throw new Error('支付宝充值仅支持支付宝小程序');
  // #endif
}

/**
 * 体验（mock）充值统一入口：与 live 同 attempt 口径。
 * confirm 超时后重试复用同 key 同单，服务端 PAID 重放直接回 status=PAID，
 * 不再换新 key 新建一单重复发放体验余额。
 */
export async function runMockRecharge(
  amountCents: number,
  idempotencyKey: string,
  // A5：渠道必填、无默认值——原默认 WECHAT 使支付宝端 dev 体验充值落成微信渠道
  // 充值腿，后续退余额分配/记录渠道全错位。调用方按本端平台显式传。
  channel: 'WECHAT' | 'ALIPAY'
): Promise<{ orderId: string }> {
  const key = resolveRechargeAttemptKey(channel, amountCents, idempotencyKey);
  try {
    const prepay = await consumerApi.createMockRecharge(amountCents, key, channel);
    bindRechargeAttemptOrder(key, prepay.orderId);
    if (!isRechargePaidStatus(prepay.debugInfo?.status)) {
      await consumerApi.confirmMockRecharge(prepay.orderId);
    }
    clearRechargeAttempt(key);
    return { orderId: prepay.orderId };
  } catch (e) {
    if (isTerminalRechargeError(e)) clearRechargeAttempt(key);
    throw e;
  }
}
