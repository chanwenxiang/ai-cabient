import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 开通免密页登录手机号脱敏回归钉：原文掩码、接口回掩码原样展示（不误判未绑定）、
 * wx/ali 占位符仍按未绑定。源码契约判据（同 verify-alipay-sign.test.ts 口径）。
 */
const source = readFileSync(new URL('./verify.vue', import.meta.url), 'utf8');

describe('verify.vue · 登录手机号脱敏', () => {
  it('展示走 displayPhone，不直出 account.phoneNumber', () => {
    expect(source).toContain('displayPhone(account?.phoneNumber)');
    expect(source).not.toContain('{{ account?.phoneNumber }}');
  });

  it('已脱敏号原样展示，+86 原文统一掩码', () => {
    expect(source).toContain('/^\\d{3}\\*{4}\\d{4}$/');
    expect(source).toContain('86(?=1\\d{10}$)');
  });
});
