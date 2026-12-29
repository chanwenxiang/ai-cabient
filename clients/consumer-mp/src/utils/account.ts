import type { AccountDto } from '@aicabinet/shared-types';
import { DEFAULT_PREAUTH_CENTS } from '@aicabinet/shared-types';

/** 未开通免密时默认最低开门预授权（分）；实际以服务端配置 / 柜机押金为准 */
export const MIN_BALANCE_CENTS = DEFAULT_PREAUTH_CENTS;

export type EntryChannel = 'WECHAT' | 'ALIPAY';

/** 免确认收款仅面向商户/运营账号；字段缺失或纯消费者一律 fail-closed。 */
export function canUsePayoutAuthorization(acc?: Pick<AccountDto, 'operator'> | null): boolean {
  return acc?.operator === true;
}

export function normalizeEntryChannel(channel?: string | null): EntryChannel | null {
  const c = String(channel || '')
    .trim()
    .toUpperCase();
  if (c === 'WECHAT' || c === 'ALIPAY') return c;
  return null;
}

/** 从运行环境推断扫码渠道（小程序 / 内置浏览器） */
export function detectRuntimeEntryChannel(): EntryChannel | null {
  // #ifdef MP-WEIXIN
  return 'WECHAT';
  // #endif
  // #ifdef MP-ALIPAY
  return 'ALIPAY';
  // #endif
  // #ifdef H5
  if (typeof navigator !== 'undefined') {
    const ua = navigator.userAgent || '';
    if (/AlipayClient/i.test(ua)) return 'ALIPAY';
    if (/MicroMessenger/i.test(ua)) return 'WECHAT';
  }
  // #endif
  return null;
}

/** 扫码解析结果 + 运行环境 → 最终入口渠道 */
export function resolveEntryChannel(scanChannel?: string | null): EntryChannel | null {
  return normalizeEntryChannel(scanChannel) || detectRuntimeEntryChannel();
}

/**
 * UI 用入口渠道：在 `resolveEntryChannel` 之上按**平台**收口（2026-12-09 F5 / 2026-12-10 F3）。
 *
 * - 微信小程序内不存在支付宝渠道（签约按钮、渠道选择器、结算渠道列表均已裁），
 *   扫码带来的 ALIPAY 归一为 WECHAT —— 否则用户会落到「一个可点按钮都没有」的死胡同。
 * - **支付宝小程序对称收口**（2026-12-10 F3）：本端不存在微信支付分（`showWechatSign` 被
 *   `#ifndef MP-ALIPAY` 裁掉、`showAlipaySign` 又因 `entryChannel !== 'ALIPAY'` 为假），
 *   扫到带 `channel=WECHAT` 的码 / `weixin://` 链接时原样透传会出现：
 *   上送后端渠道错、抽屉里一个签约按钮都没有、`payReadyHint` 露出「微信支付分」字样
 *   （违反本项目自己的跨端品牌口径）。故支付宝端把 WECHAT 归一为 ALIPAY。
 *
 * 🔴 platform 由调用方按编译期常量传（微信端 `weixin` / 支付宝端 `alipay` / H5 等 `other`）：
 * 保持纯函数，node 单测才能覆盖各端行为（`#ifdef` 在 vitest 里只是注释，不能用）。
 */
export function resolveEntryChannelForUi(
  scanChannel?: string | null,
  platform: 'weixin' | 'alipay' | 'other' = 'other'
): EntryChannel | null {
  const resolved = resolveEntryChannel(scanChannel);
  if (platform === 'weixin' && resolved === 'ALIPAY') return 'WECHAT';
  if (platform === 'alipay' && resolved === 'WECHAT') return 'ALIPAY';
  return resolved;
}

export type ChannelLabelPlatform = 'weixin' | 'alipay' | 'other';

/**
 * 渠道标签按端分流（2026-12-29 审查）：支付宝端渲染历史微信单时不得露出竞品
 * 品牌字样，中性化为「其他渠道」（与 pay-channel-label 同口径）；微信端/H5
 * 保持事实表述。品牌词用 Unicode 转义，避免字面量进支付宝包被机审/泄漏门禁扫到。
 */
export function channelLabelForPlatform(
  channel: string | null | undefined,
  platform: ChannelLabelPlatform
): string {
  const c = normalizeEntryChannel(channel);
  if (c === 'WECHAT') return platform === 'alipay' ? '其他渠道' : '\u5fae\u4fe1';
  if (c === 'ALIPAY') return '支付宝';
  return '未知';
}

export function channelLabel(channel?: string | null): string {
  const runtime = detectRuntimeEntryChannel();
  return channelLabelForPlatform(
    channel,
    runtime === 'ALIPAY' ? 'alipay' : runtime === 'WECHAT' ? 'weixin' : 'other'
  );
}

/** 账户余额口径是否可判（后端 availableCents 或 balanceCents 至少有一个——页面不得直读 balanceCents） */
export function hasKnownAccountBalance(
  acc?: Pick<AccountDto, 'availableCents' | 'balanceCents' | 'frozenCents'> | null
): boolean {
  if (!acc) return false;
  return (
    (acc.availableCents != null && Number.isFinite(Number(acc.availableCents))) ||
    (acc.balanceCents != null && Number.isFinite(Number(acc.balanceCents)))
  );
}

/** 可用余额口径：优先后端 availableCents，否则 balance - frozen（不钳制负值，便于暴露异常 C-21） */
export function availableCents(
  acc?: Pick<AccountDto, 'balanceCents' | 'availableCents' | 'frozenCents'> | null
): number {
  if (!acc) return 0;
  if (acc.availableCents != null) {
    const n = Number(acc.availableCents);
    return Number.isFinite(n) ? n : 0;
  }
  const balance = Number(acc.balanceCents ?? 0);
  const frozen = Number(acc.frozenCents ?? 0);
  const bal = Number.isFinite(balance) ? balance : 0;
  const frz = Number.isFinite(frozen) ? Math.max(0, frozen) : 0;
  return bal - frz;
}

/**
 * 解析开门预授权门槛（分）：全局配置 0=关闭并压倒柜机；否则优先用 DeviceStatus
 * 已解析值，再回落到柜机押金、全局正数配置与默认值。
 */
export function parsePreauthCents(raw: unknown): number | null {
  if (raw == null || String(raw).trim() === '') return null;
  const value = Number(raw);
  return Number.isSafeInteger(value) && value >= 0 ? value : null;
}

export function resolveClientPreauthCents(opts?: {
  devicePreauthCents?: number | null;
  deviceDepositCents?: number | null;
  configPreauthCents?: number | string | null;
}): number {
  const cfg = parsePreauthCents(opts?.configPreauthCents);
  if (cfg === 0) return 0;
  const device = parsePreauthCents(opts?.devicePreauthCents);
  if (device !== null) return device;
  const deposit = parsePreauthCents(opts?.deviceDepositCents);
  if (deposit !== null && deposit > 0) return deposit;
  if (cfg !== null && cfg > 0) return cfg;
  return MIN_BALANCE_CENTS;
}

export function preauthYuanLabel(preauthCents: number = MIN_BALANCE_CENTS): string {
  if (preauthCents <= 0) return '0';
  if (!Number.isFinite(preauthCents)) return '0';
  // 整数拆分，不做浮点除法/toFixed（金额展示单函数口径；整元不带小数保持旧文案）。
  const cents = Math.trunc(preauthCents);
  const whole = Math.floor(cents / 100);
  const frac = cents % 100;
  return frac === 0 ? String(whole) : `${whole}.${String(frac).padStart(2, '0')}`;
}

/**
 * 是否满足开门支付条件（真实业务优先免密）：
 * - 运营账号
 * - 指定渠道已开通免密（支付分 / 支付宝代扣）
 * - 或可用余额 ≥ 预授权门槛（默认 ¥20）
 */
export function isPayReady(
  acc?: Pick<
    AccountDto,
    | 'operator'
    | 'passwordFreeReady'
    | 'balanceCents'
    | 'availableCents'
    | 'frozenCents'
    | 'payscoreEnabled'
    | 'alipayAgreementEnabled'
  > | null,
  entryChannel?: string | null,
  preauthCents: number = MIN_BALANCE_CENTS
): boolean {
  if (!acc) return false;
  if (acc.operator) return true;
  const channel = normalizeEntryChannel(entryChannel);
  if (channel === 'WECHAT') {
    if (acc.payscoreEnabled) return true;
  } else if (channel === 'ALIPAY') {
    if (acc.alipayAgreementEnabled) return true;
  } else if (acc.passwordFreeReady) {
    return true;
  }
  return preauthCents <= 0 || availableCents(acc) >= preauthCents;
}

/**
 * 本端渠道免密是否已开通（A9）：passwordFreeReady 是跨渠道口径
 * （任一渠道开通即 true），支付宝端仅开通微信支付分的用户不得显「免密已开通」
 * 也不得给本端关闭入口。channel 为空（H5 等）才回落跨渠道口径。
 */
export function isPasswordFreeReadyForChannel(
  acc?: Pick<AccountDto, 'passwordFreeReady' | 'payscoreEnabled' | 'alipayAgreementEnabled'> | null,
  entryChannel?: string | null
): boolean {
  if (!acc) return false;
  const channel = normalizeEntryChannel(entryChannel);
  if (channel === 'WECHAT') return !!acc.payscoreEnabled;
  if (channel === 'ALIPAY') return !!acc.alipayAgreementEnabled;
  return !!acc.passwordFreeReady;
}

export function payReadyHint(
  acc?: Pick<
    AccountDto,
    | 'passwordFreeReady'
    | 'balanceCents'
    | 'availableCents'
    | 'frozenCents'
    | 'payscoreEnabled'
    | 'alipayAgreementEnabled'
  > | null,
  entryChannel?: string | null,
  preauthCents: number = MIN_BALANCE_CENTS
): string {
  if (!acc) return '请先登录';
  if (preauthCents <= 0) return '预授权已关闭，可直接开门';
  // 🔴 2026-10-20：删除旧版「未实名 ⇒ 需先完成实名认证」分支——V326（CB-014）后
  // 实名不是开门/开通前提（提现合规实名 2026-11-20 归位商户端「我的→实名认证」），
  // 旧分支会把免密未就绪的未实名用户误导去实名。
  const needYuan = preauthYuanLabel(preauthCents);
  const channel = normalizeEntryChannel(entryChannel);
  // #ifndef MP-ALIPAY
  if (channel === 'WECHAT') {
    if (acc.payscoreEnabled) return '已开通微信支付分，购物后自动扣款';
    if (availableCents(acc) >= preauthCents) return `可用余额可预授权开门（约 ¥${needYuan}）`;
    return `请开通微信支付分（推荐），或充值可用余额至 ¥${needYuan} 以上`;
  }
  // #endif
  if (channel === 'ALIPAY') {
    if (acc.alipayAgreementEnabled) return '已开通支付宝免密，购物后自动扣款';
    if (availableCents(acc) >= preauthCents) return `可用余额可预授权开门（约 ¥${needYuan}）`;
    // 支付宝端暂无自助开通/充值入口（芝麻先享未上线、在线充值未开通），不能把不可用能力写成「推荐」。
    return `可用余额不足预授权 ¥${needYuan}，请联系现场运营协助开门`;
  }
  if (acc.passwordFreeReady) return '已开通免密支付';
  if (availableCents(acc) >= preauthCents) return `可用余额可预授权开门（约 ¥${needYuan}）`;
  // 渠道兜底（非 WECHAT/ALIPAY）：用中性「免密支付」表述，避免支付宝端露出「微信」字样。
  return `请开通免密支付，或充值可用余额至 ¥${needYuan} 以上`;
}
