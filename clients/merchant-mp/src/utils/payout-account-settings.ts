/**
 * 提现设置（⑤）纯函数：收款账户展示/校验/幂等号。
 * 页面与单测共用，禁止在页面里散落裸规则。
 */
export interface PayoutAccountItem {
  accountId: number;
  accountType: string;
  channel: string;
  accountName: string;
  accountNoMask: string;
  isDefault?: boolean | null;
  status?: string | null;
  version?: number | null;
}

export interface PayoutChannelBalanceItem {
  channel: string;
  availableCents?: number | null;
  inTransitCents?: number | null;
  activeAccountCount?: number | null;
  defaultAccountMask?: string | null;
}

const CHANNEL_LABEL: Record<string, string> = {
  WECHAT: '微信',
  ALIPAY: '支付宝'
};

export function payoutChannelLabel(channel?: string | null): string {
  const code = String(channel || '')
    .trim()
    .toUpperCase();
  return CHANNEL_LABEL[code] || code || '未知渠道';
}

/** 账号只展示后端下发的掩码尾号，永不拼明文。 */
export function payoutAccountMaskTail(mask?: string | null): string {
  const raw = String(mask || '').trim();
  if (!raw) return '—';
  const digits = raw.replace(/\D/g, '');
  if (digits.length >= 4) return digits.slice(-4);
  return raw.slice(-4);
}

export function payoutAccountLabel(item: PayoutAccountItem): string {
  const tail = payoutAccountMaskTail(item.accountNoMask);
  const def = item.isDefault ? ' · 默认' : '';
  const disabled = String(item.status || '').toUpperCase() === 'DISABLED' ? ' · 已停用' : '';
  return `${payoutChannelLabel(item.channel)} · 尾号 ${tail}${def}${disabled}`;
}

const WECHAT_ACCOUNT_RE = /^([0-9]{6,32}|(?=.*[A-Za-z_-])[A-Za-z0-9_-]{16,128})$/;
const ALIPAY_UID_RE = /^2088[0-9]{12}$/;
const ALIPAY_OPENID_RE = /^(?=.*[A-Za-z_-])[A-Za-z0-9_-]{16,128}$/;

/** 与后端 PayoutAccountService.validateFields 同口径（fail-closed：前端先拦，服务端仍复核）。 */
export function validatePayoutAccountNo(channel: string, accountNo: string): string {
  const no = String(accountNo || '').trim();
  if (!no) return '请填写收款账号';
  const code = String(channel || '')
    .trim()
    .toUpperCase();
  if (code === 'ALIPAY') {
    if (!ALIPAY_UID_RE.test(no) && !ALIPAY_OPENID_RE.test(no)) {
      return '支付宝收款账号须为 2088 开头的 16 位用户 ID 或 OpenID';
    }
    return '';
  }
  if (!WECHAT_ACCOUNT_RE.test(no)) {
    return '收款账号格式不正确（微信应为 openid，不含空格）';
  }
  return '';
}

export function validatePayoutAccountName(name: string): string {
  const v = String(name || '').trim();
  if (!v) return '请填写收款户名';
  if (v.length > 128) return '户名不超过 128 字';
  return '';
}

/** 幂等请求号：前端生成、写请求原样回传；重复提交复用同一号（防连点/超时重试）。恒满足后端 8-128 位契约。 */
export function buildPayoutRequestNo(prefix: string, randomToken: string): string {
  const safePrefix =
    String(prefix || 'PA')
      .replace(/[^A-Za-z0-9_-]/g, '')
      .slice(0, 12) || 'PA';
  const token = String(randomToken || '')
    .replace(/[^A-Za-z0-9]/g, '')
    .slice(0, 32);
  const raw = `${safePrefix}_${token}`;
  // 极端短 token 输入时也保证 ≥8 位（追加 token 后补 0），不产出不满足后端 @Size 的 6 位串
  const out = raw.length >= 8 ? raw : (raw + token).padEnd(8, '0');
  return out.slice(0, 128);
}

/** 渠道余额拆分文案数据（金额展示交给页面统一 fmtMoney，避免浮点运算）。 */
export function channelBalanceSummary(item: PayoutChannelBalanceItem): {
  label: string;
  availableCents: number;
  inTransitCents: number;
  activeAccountCount: number;
  defaultMask: string;
} {
  return {
    label: payoutChannelLabel(item.channel),
    availableCents: Math.max(0, Number(item.availableCents ?? 0) || 0),
    inTransitCents: Math.max(0, Number(item.inTransitCents ?? 0) || 0),
    activeAccountCount: Math.max(0, Number(item.activeAccountCount ?? 0) || 0),
    defaultMask: String(item.defaultAccountMask || '').trim()
  };
}
