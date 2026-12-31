/**
 * 平台资金池渠道口径归一（A20 修复）。
 *
 * 背景：后端 `platform_fund_account.channel` 存量值是中文（微信/支付宝/银行），
 * 而界面早先只认 `WECHAT/ALIPAY/BANK` 码值，导致：
 *  1) 列表把两个 ACTIVE 账户显示成「未知渠道（微信）」；
 *  2) `missingChannels` 用显示标签反推集合，中文账户永远对不上，顶部
 *     fail-closed 横幅把「微信、支付宝、银行」全报缺失。
 *
 * 这里统一把码值与中文都归一成规范渠道名（微信/支付宝/银行），未知值保留
 * 「未知渠道（原值）」，且未登记/已停用（非 ACTIVE）通道仍按 fail-closed 报缺。
 */
export const PLATFORM_FUND_CHANNELS = ['微信', '支付宝', '银行'] as const;

const CHANNEL_ALIASES: Record<string, string> = {
  WECHAT: '微信',
  微信: '微信',
  ALIPAY: '支付宝',
  支付宝: '支付宝',
  BANK: '银行',
  银行: '银行'
};

/** 渠道原值 → 规范中文渠道名；无法识别返回 null（不参与「已登记」判定，仍按缺失报）。 */
export function canonicalFundChannel(channel?: string | null): string | null {
  if (channel == null) return null;
  const key = String(channel).trim().toUpperCase();
  if (!key) return null;
  return CHANNEL_ALIASES[key] ?? null;
}

/** 渠道显示名：码值与中文都能显示；未知原值显示「未知渠道（原值）」。 */
export function fundChannelLabel(channel?: string | null): string {
  if (channel == null || String(channel).trim() === '') return '未知渠道';
  return canonicalFundChannel(channel) ?? `未知渠道（${channel}）`;
}

/**
 * 缺失（未登记或全部停用）的渠道清单。
 * 只有 ACTIVE 账户算已就绪：停用/未知渠道原值都不能消除 fail-closed 提示。
 */
export function missingFundChannels(
  accounts: ReadonlyArray<{ channel?: string | null; status?: string | null }>
): string[] {
  const present = new Set<string>();
  for (const r of accounts) {
    if (r?.status !== 'ACTIVE') continue;
    const canonical = canonicalFundChannel(r.channel);
    if (canonical) present.add(canonical);
  }
  return PLATFORM_FUND_CHANNELS.filter((ch) => !present.has(ch));
}
