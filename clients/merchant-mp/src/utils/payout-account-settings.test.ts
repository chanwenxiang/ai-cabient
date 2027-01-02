import { describe, expect, it } from 'vitest';
import {
  buildPayoutRequestNo,
  channelBalanceSummary,
  payoutAccountLabel,
  payoutAccountMaskTail,
  payoutChannelLabel,
  validatePayoutAccountName,
  validatePayoutAccountNo
} from './payout-account-settings';

describe('payoutAccountMaskTail 只显示尾号', () => {
  it('数字掩码取末 4 位', () => {
    expect(payoutAccountMaskTail('6222****0000')).toBe('0000');
    expect(payoutAccountMaskTail('oX8k***9aBc')).toBe('9aBc');
  });
  it('空掩码不猜明文', () => {
    expect(payoutAccountMaskTail('')).toBe('—');
    expect(payoutAccountMaskTail(null)).toBe('—');
  });
});

describe('payoutAccountLabel 展示', () => {
  it('含渠道/尾号/默认/停用', () => {
    expect(
      payoutAccountLabel({
        accountId: 1,
        accountType: 'PAYEE_TYPE_PERSONAL',
        channel: 'WECHAT',
        accountName: '张三',
        accountNoMask: '1234****5678',
        isDefault: true,
        status: 'ACTIVE'
      })
    ).toBe('微信 · 尾号 5678 · 默认');
    expect(
      payoutAccountLabel({
        accountId: 2,
        accountType: 'PAYEE_TYPE_PERSONAL',
        channel: 'ALIPAY',
        accountName: '张三',
        accountNoMask: '2088****1234',
        isDefault: false,
        status: 'DISABLED'
      })
    ).toBe('支付宝 · 尾号 1234 · 已停用');
    expect(payoutChannelLabel('wechat')).toBe('微信');
  });
});

describe('validatePayoutAccountNo 与后端同口径', () => {
  it('支付宝只认 2088 UID 或 OpenID', () => {
    expect(validatePayoutAccountNo('ALIPAY', '2088000000000001')).toBe('');
    expect(validatePayoutAccountNo('ALIPAY', '13800138000')).toContain('2088');
    expect(validatePayoutAccountNo('ALIPAY', 'a@b.com')).not.toBe('');
    expect(validatePayoutAccountNo('ALIPAY', 'oX8k_aBcDeFgHiJkLmN')).toBe('');
  });
  it('微信认数字或 openid', () => {
    expect(validatePayoutAccountNo('WECHAT', '6222000000000001')).toBe('');
    expect(validatePayoutAccountNo('WECHAT', 'oX8k_aBcDeFgHiJkLmN')).toBe('');
    expect(validatePayoutAccountNo('WECHAT', '12 34')).not.toBe('');
    expect(validatePayoutAccountNo('WECHAT', '')).toContain('请填写');
  });
  it('户名必填且限长', () => {
    expect(validatePayoutAccountName('张三')).toBe('');
    expect(validatePayoutAccountName(' ')).toContain('请填写');
    expect(validatePayoutAccountName('x'.repeat(129))).toContain('128');
  });
});

describe('buildPayoutRequestNo 幂等号形态', () => {
  it('只含字母数字下划线且 8-128 位', () => {
    const no = buildPayoutRequestNo('pa', 'abc123DEF456');
    expect(no).toBe('pa_abc123DEF456');
    expect(no).toMatch(/^[A-Za-z0-9_-]{8,128}$/);
  });
  it('非法字符被清洗且短输入仍补足 ≥8 位（满足后端 8-128 位）', () => {
    expect(buildPayoutRequestNo('p a!', 'x/y:z')).toBe('pa_xyzxyz');
    expect(buildPayoutRequestNo('pa', '')).toMatch(/^[A-Za-z0-9_-]{8,128}$/);
    expect(buildPayoutRequestNo('pa', '1').length).toBeGreaterThanOrEqual(8);
  });
});

describe('channelBalanceSummary 渠道余额拆分', () => {
  it('负值/缺省钳到 0，不出现浮点', () => {
    const s = channelBalanceSummary({
      channel: 'WECHAT',
      availableCents: -100,
      inTransitCents: 2500,
      activeAccountCount: 2,
      defaultAccountMask: '1234****5678'
    });
    expect(s.label).toBe('微信');
    expect(s.availableCents).toBe(0);
    expect(s.inTransitCents).toBe(2500);
    expect(s.activeAccountCount).toBe(2);
    expect(s.defaultMask).toBe('1234****5678');
  });
});

describe('⑤ 提现设置跨文件接线契约（页面注册/权限门/在途入口/幂等号）', () => {
  it('pages.json 注册 wallet-settings，页面与入口满足权限与确认约束', async () => {
    const { readFileSync } = await import('node:fs');
    const { resolve } = await import('node:path');
    const root = resolve(process.cwd(), 'src');
    const pages = JSON.parse(readFileSync(resolve(root, 'pages.json'), 'utf8'));
    const walletSub = (pages.subPackages || []).find(
      (s: { root: string }) => s.root === 'pages/wallet'
    );
    expect(walletSub?.pages?.some((p: { path: string }) => p.path === 'wallet-settings')).toBe(
      true
    );

    const page = readFileSync(resolve(root, 'pages/wallet/wallet-settings.page.css'), 'utf8');
    const vue = readFileSync(resolve(root, 'pages/wallet/wallet-settings.vue'), 'utf8');
    const walletPage = readFileSync(resolve(root, 'components/WalletPage.vue'), 'utf8');

    expect(vue).toContain("hasPerm(me.value, 'merchant:wallet:payout-account')");
    expect(vue).toContain('showConfirm(');
    expect(vue).toContain('showLongError(');
    expect(vue).toContain('clientRequestNo: createRequestNo.value');
    expect(vue).toContain('channelBalanceSummary');
    expect(vue).toContain('style scoped src="./wallet-settings.page.css"');
    expect(page).not.toContain('color: #');
    expect(walletPage).toContain('/pages/wallet/wallet-settings');
    expect(walletPage).toContain('min-height: 88rpx');
  });
});
