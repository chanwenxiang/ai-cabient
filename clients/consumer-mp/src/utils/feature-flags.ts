import { consumerApi } from './consumer-api';

/**
 * C 端「扩展功能」开关的进程内缓存。
 *
 * 背景：后端把开关值随公开配置接口（`SystemConfigService#consumerPublicConfig`，
 * 路径见 ConsumerEndpoints.publicConsumerConfig）一起下发；但该接口原先只在首页被调用、
 * 且只取了客服电话等字段，别的页面拿不到开关。
 * 这里做一次性缓存，任何页面都能同步读取，且不重复请求。
 *
 * 🔴 fail-closed：配置没取到（网络失败 / 字段缺失 / 值不是 true|1）时一律按「关」处理
 * ⇒ 新入口不显示，行为与接入前完全一致。绝不因为「拿不到配置」而把新功能放出来。
 */
let cache: Record<string, string> | null = null;
let inflight: Promise<Record<string, string>> | null = null;
/**
 * 2026-12-11 审阅 P2：缓存原本是**进程内永不失效**（`if (cache) return cache`），而这份
 * 配置里含资金字段（`rechargeMaxCents` / `balanceRefundMax*` / `wechatRechargeEnabled` /
 * `*PayLive`）——运营止血（关微信充值）或调限额后，已热缓存的用户不重启小程序就一直用旧值
 * 展示并发起支付。现加 TTL：过期后下一次读取会重新拉取；失败仍按原口径 fail-closed 回空表。
 *
 * 支付相关页面（充值/结果页）用 `loadConsumerFlags({ force: true })` 主动刷新，
 * 但 10s 内重复调用直接吃缓存，避免 onShow/下拉反复打接口。
 *
 * 🔴 刷新失败时**有旧值回旧值**（2026-12-11 审阅）：TTL 过期后赶上一次网络抖动就回空表，
 * 会让充值页把微信/支付宝入口整体隐藏（展示闪断）。资金字段的真正闸门在服务端
 * （限额/开关会再校验），UI 短暂显示上一版配置不会放行非法支付；只有从没成功拿到过配置
 * 时才回空表，维持 fail-closed。
 */
const CACHE_TTL_MS = 5 * 60_000;
const FORCE_MIN_INTERVAL_MS = 10_000;
let fetchedAt = 0;
/**
 * 2026-10-23 审计残留修复：原先失败也 `cache = {}` 永久钉死 ⇒ 首次拉取赶上网络抖动，
 * 整个进程生命周期的开关全关、再无重试。现失败只记负缓存时间戳：
 * TTL 窗口内直接回空表（fail-closed 不变、不刷接口），窗口过后允许重试。
 */
const FAILURE_RETRY_MS = 30_000;
let lastFailureAt = 0;

function enabled(raw: unknown): boolean {
  return raw === true || raw === 'true' || raw === '1';
}

/** 拉取并缓存公开配置（TTL 内命中；`force` 供支付页强制刷新，10s 内仍复用）。失败不入正缓存，仅 30s 负缓存窗口内免重试。 */
export async function loadConsumerFlags(opts?: {
  force?: boolean;
  /** 用户点「重试」时绕过 30s 负缓存，立即真重试（仅显式重试入口传）。 */
  bypassFailureCache?: boolean;
}): Promise<Record<string, string>> {
  const now = Date.now();
  if (cache) {
    const age = now - fetchedAt;
    const fresh = opts?.force ? age < FORCE_MIN_INTERVAL_MS : age < CACHE_TTL_MS;
    if (fresh) return cache;
  }
  if (!opts?.bypassFailureCache && lastFailureAt && now - lastFailureAt < FAILURE_RETRY_MS)
    return cache ?? {};
  if (inflight) return inflight;
  inflight = consumerApi
    .consumerPublicConfig()
    .then((cfg) => {
      cache = cfg || {};
      fetchedAt = Date.now();
      return cache;
    })
    .catch(() => {
      lastFailureAt = Date.now();
      // 有旧值就回旧值（仅展示；资金闸门在服务端），没有任何成功配置时才回空表
      return cache ?? ({} as Record<string, string>);
    })
    .finally(() => {
      inflight = null;
    });
  return inflight;
}

/**
 * 是否曾成功取到过公开配置。false = 配置状态未知（从未成功/首拉失败），
 * 调用方不得据空表下「未开通」结论，只能显未知+重试（2026-12-27 P1）。
 * 成功回空表也算已加载（cache 非 null），与失败回空表可区分。
 */
export function hasLoadedConsumerFlags(): boolean {
  return cache !== null;
}

/**
 * 用页面里**已经**取到的公开配置预置缓存，避免同一页面为了读开关再发一次请求。
 *
 * 首页（`pages/index/index.vue`）与「我的」（`pages/mine/mine.vue`）本来就会拉
 * 公开配置（ConsumerEndpoints.publicConsumerConfig），让它们把结果顺手喂进来即可。
 *
 * 🔴 只接受成功响应：传 `null`/`undefined`（网络失败）时**不动缓存**，
 * 留给 `loadConsumerFlags()` 重试 —— 否则一次失败会把整个进程的开关永久钉死在「关」。
 */
export function seedConsumerFlags(cfg: Record<string, string> | null | undefined): void {
  if (!cfg) return;
  cache = cfg;
  fetchedAt = Date.now();
}

/**
 * 订单列表关键字搜索入口（`consumer.order_search.enabled`）。**关闭时订单页不渲染搜索框。**
 *
 * 注意：缓存未热（尚未 `loadConsumerFlags()`/`seedConsumerFlags()`）时恒返回 `false`。
 * 需要在首屏就正确显示的场景，调用方应先同步读一次再异步刷新（见 orders.vue）。
 */
export function orderSearchEnabled(): boolean {
  return enabled(cache?.orderSearchEnabled);
}

/**
 * 首页券包入口前置（`consumer.coupon_entry.enabled`）。
 *
 * **开**：首页（落地页）底部显示「我的券包」入口；
 * **关**（默认）：首页不显示，券包入口仍只在「我的」页等既有位置 —— 即接入前行为。
 */
export function couponEntryEnabled(): boolean {
  return enabled(cache?.couponEntryEnabled);
}

/**
 * 本柜商品详情弹层（`consumer.product_detail.enabled`）。
 *
 * **开**：商品卡片出现「详情」入口，点开弹层显示大图/分类/在柜数量/描述；
 * **关**（默认）：商品卡片维持原样（缩略图、名称、价格、分类），即接入前行为。
 */
export function productDetailEnabled(): boolean {
  return enabled(cache?.productDetailEnabled);
}

/**
 * 结算页主动选择支付方式（F6，`consumer.pay_channel_select.enabled`）。
 *
 * **开**：订单详情「去支付」时，若用户有 **≥2 个可用渠道**（账户余额 / 微信免密 / 支付宝免密）
 * 先弹出选择，选定后随补缴请求上送；服务端**只按所选渠道扣款、不降级**（未就绪返回 412）。
 * **关**（默认）：维持原样直接补缴，渠道由服务端自动决策（用户偏好 → 扫码入口 → 已签约渠道 → 余额兜底），
 * 即接入前行为 —— 且**不会多发一次账号查询请求**。
 *
 * ⚠️ 只决定「结算那一刻要不要问用户」；渠道是否就绪由账号状态（`AccountDto`）决定。
 */
export function payChannelSelectEnabled(): boolean {
  return enabled(cache?.payChannelSelectEnabled);
}

/**
 * 首页推广位（S1，`consumer.ad_banner.enabled`）。见 `docs/AD_MONETIZATION_DESIGN.md`。
 *
 * **开**：首页在柜机状态卡下方渲染推广位 —— 按「自有投放 → 腾讯广告 → 占位图」择一渲染；
 * **关**（默认）：首页**不渲染该位置**，即接入前行为（fail-closed）。
 *
 * ⚠️ 与「计量」无关：占位图不上报曝光/点击；自有素材的上报由组件内部按 campaignId 决定。
 */
export function adBannerEnabled(): boolean {
  return enabled(cache?.adBannerEnabled);
}

/**
 * 首页推广位的**腾讯流量主广告**来源（`consumer.wx_ad.enabled`）。
 *
 * 我们是流量主（收腾讯分成），不是媒体主（不向第三方卖广告位）：广告由微信广告平台
 * 投放与结算，我们只负责把广告组件放在页面上。
 *
 * **开**：自有投放为空时渲染微信原生广告组件；
 * **关**（默认）：连广告节点都不渲染 —— 小程序 appid / 流量主开户未就绪时的安全态。
 *
 * ⚠️ 仅表示「允许渲染」，真正渲染还要 `wxAdUnitId()` 非空（见下）。
 */
export function wxAdEnabled(): boolean {
  return enabled(cache?.wxAdEnabled);
}

/**
 * 腾讯流量主广告单元 ID（`consumer.wx_ad.unit_id`，`adunit-` 开头）。
 *
 * 🔴 **空串一律视为「不可渲染」**：开关开了但运营忘了填 ID 时，把空串喂给广告组件
 * 会触发组件报错/占位异常；这里在读取处就收敛掉，调用方只需判空即可。
 * 与 `enabled()` 不同，本函数返回的是**值**，故不做布尔转换，只做 trim。
 */
export function wxAdUnitId(): string {
  const raw = cache?.wxAdUnitId;
  return typeof raw === 'string' ? raw.trim() : '';
}
