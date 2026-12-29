/**
 * 充值开通状态与协议渠道的**纯函数判据**（2026-12-24 支付宝审查修复）。
 *
 * 背景：支付宝支付商户尚未开通（后端公开配置 `alipayPayLive=false`，源头是
 * `SystemConfigService#consumerPublicConfig` 的 `alipayProperties.isConfigured()
 * && alipayMiniProperties.isConfigured()`，未配置默认 false）。此前各入口无条件
 * 引导「去充值」，用户点进去才发现无按钮（死路）；退余额区块又在支付宝端被
 * 条件编译无条件隐藏，与协议「本人充值余额可原路退回」的承诺矛盾。
 *
 * 这里收敛三件事，页面只负责渲染：
 * ① 当前平台请求远端协议时带哪个 `channel`；
 * ② 当前平台在线充值是否可用（未开通 ⇒ 入口隐藏/改客服·敬请期待引导）；
 * ③ 退余额入口形态（可用 ⇒ 申请表单；支付宝未开通 ⇒ 说明原路退回开通后可用/走客服，
 *    不再无条件隐藏，也不给注定被服务端拒的表单）。
 *
 * 🔴 fail-closed 只针对「已确认未开通」：配置未取到（null/字段缺失）时支付宝按
 * 未开通处理（与 feature-flags 同口径）；微信端维持既有判据，不因本文件改变行为。
 */

export type RechargePlatform = 'wechat' | 'alipay' | 'other';

export type PolicyChannel = 'wechat' | 'alipay';

/** 远端 `/public/policies` 的渠道参数：支付宝端 alipay，其余 wechat（默认版）。 */
export function policyChannelForPlatform(platform: RechargePlatform): PolicyChannel {
  return platform === 'alipay' ? 'alipay' : 'wechat';
}

function flagOn(raw: unknown): boolean {
  return raw === true || raw === 'true' || raw === '1';
}

/**
 * 当前平台在线充值是否可用。
 * - 支付宝：只看 `alipayPayLive`（真实商户开通）；沙箱/体验充值由页面以
 *   `devMockAvailable` 显式传入（dev 构建），生产恒 false。
 * - 微信：`wechatPayLive` 或既有 `wechatRechargeEnabled`（体验到账）任一。
 * - other（H5 等）：任一渠道可用即可（维持接入前展示）。
 */
export function isRechargeAvailable(
  cfg: Record<string, string> | null | undefined,
  platform: RechargePlatform,
  opts?: { devMockAvailable?: boolean }
): boolean {
  if (opts?.devMockAvailable) return true;
  const alipay = flagOn(cfg?.alipayPayLive);
  const wechat = flagOn(cfg?.wechatPayLive) || flagOn(cfg?.wechatRechargeEnabled);
  if (platform === 'alipay') return alipay;
  if (platform === 'wechat') return wechat;
  return alipay || wechat;
}

/** 未开通时的统一引导：不引导去充值死路，改客服/敬请期待。 */
export const RECHARGE_UNAVAILABLE_HINT =
  '在线充值暂未开通，敬请期待；如需协助开门或处理余额，请联系客服。';

/** 开门余额不足拦截文案（按开通状态同步，未开通不说「请先充值」）。 */
export function insufficientBalanceHint(
  cfg: Record<string, string> | null | undefined,
  platform: RechargePlatform,
  needYuan: string,
  opts?: { devMockAvailable?: boolean }
): string {
  const base = `可用余额不足 ¥${needYuan}（开门冻结额度）`;
  if (!isRechargeAvailable(cfg, platform, opts)) {
    return `${base}。在线充值暂未开通，敬请期待；请联系客服或现场运营协助开门。`;
  }
  // 支付宝免密（芝麻先享）暂未开通，本端不得把「开通免密」写成可选出路。
  return platform === 'alipay'
    ? `${base}，请先充值后再开门`
    : `${base}，请先充值或开通免密后再开门`;
}

/**
 * 退余额入口形态：
 * - `form`：可提交原路退回申请（微信端恒定；支付宝支付开通后）；
 * - `notice`：支付宝支付未开通——余额尚无可原路退回的充值腿，展示说明而非表单，
 *   与协议承诺对齐（开通后可原路退回，此前走客服）。
 */
export function balanceRefundMode(
  cfg: Record<string, string> | null | undefined,
  platform: RechargePlatform
): 'form' | 'notice' {
  if (platform === 'alipay' && !flagOn(cfg?.alipayPayLive)) return 'notice';
  return 'form';
}

export const BALANCE_REFUND_UNAVAILABLE_HINT =
  '本人充值形成的可用余额可申请按原充值渠道逐笔原路退回（可能退回原充值账户）。支付宝在线充值暂未开通，本端原路退回申请将在开通后可用；如需处理现有余额，请联系客服。';
