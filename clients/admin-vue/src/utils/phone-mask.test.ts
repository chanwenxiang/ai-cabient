import { describe, expect, it } from 'vitest';
import {
  isMaskedDisplayValue,
  maskEmailDisplay,
  maskFreeTextDisplay,
  maskNameDisplay,
  maskPhoneDisplay,
  maskTaxNoDisplay
} from '@/utils/phone-mask';

/** 顶栏/全局搜索手机号脱敏：原文不得上屏，后端已脱敏值幂等。 */
describe('maskPhoneDisplay', () => {
  it('11 位手机号只留前 3 后 4', () => {
    expect(maskPhoneDisplay('13800138000')).toBe('138****8000');
  });

  it('+86 前缀与空格分隔同样脱敏', () => {
    expect(maskPhoneDisplay('+8613800138000')).toBe('138****8000');
    expect(maskPhoneDisplay('138 0013 8000')).toBe('138****8000');
  });

  it('后端已脱敏值原样返回，不二次截断', () => {
    expect(maskPhoneDisplay('138****8000')).toBe('138****8000');
  });

  it('自带星号的原文不绕过脱敏', () => {
    expect(maskPhoneDisplay('13800138000*')).toBe('138****8000');
    expect(maskNameDisplay('张三丰*')).toBe('张**');
    expect(maskEmailDisplay('zhangsan*@example.com')).toBe('z***@example.com');
    expect(maskTaxNoDisplay('91310000MA1FL0000X*')).toBe('9131****000X');
  });

  it('空值返回空串，非手机号标识不原样上屏', () => {
    expect(maskPhoneDisplay('')).toBe('');
    expect(maskPhoneDisplay(null)).toBe('');
    expect(maskPhoneDisplay(undefined)).toBe('');
    expect(maskPhoneDisplay('wx123456')).toBe('w****6');
    expect(maskPhoneDisplay('abc')).toBe('****');
  });
});

describe('maskNameDisplay', () => {
  it('姓名只留首字，与后端 SensitiveMask.name 同口径', () => {
    expect(maskNameDisplay('张三丰')).toBe('张**');
    expect(maskNameDisplay('张三')).toBe('张*');
    expect(maskNameDisplay('张')).toBe('*');
  });

  it('后端已脱敏幂等，空值空串', () => {
    expect(maskNameDisplay('张**')).toBe('张**');
    expect(maskNameDisplay('')).toBe('');
    expect(maskNameDisplay(null)).toBe('');
    expect(maskNameDisplay(undefined)).toBe('');
  });
});

describe('maskEmailDisplay / maskTaxNoDisplay', () => {
  it('邮箱只留首字符与域名，税号只留前 4 后 4', () => {
    expect(maskEmailDisplay('zhangsan@example.com')).toBe('z***@example.com');
    expect(maskTaxNoDisplay('91310000MA1FL0000X')).toBe('9131****000X');
  });

  it('已脱敏幂等，空值空串，异常形态不透传原文', () => {
    expect(maskEmailDisplay('z***@example.com')).toBe('z***@example.com');
    expect(maskTaxNoDisplay('9131****000X')).toBe('9131****000X');
    expect(maskEmailDisplay('')).toBe('');
    expect(maskEmailDisplay(null)).toBe('');
    expect(maskTaxNoDisplay(undefined)).toBe('');
    expect(maskEmailDisplay('not-an-email')).toBe('***');
    expect(maskTaxNoDisplay('12345')).toBe('****');
  });

  it('isMaskedDisplayValue 识别掩码回传', () => {
    expect(isMaskedDisplayValue('138****8000')).toBe(true);
    expect(isMaskedDisplayValue('13800138000')).toBe(false);
    expect(isMaskedDisplayValue('')).toBe(false);
    expect(isMaskedDisplayValue(null)).toBe(false);
  });
});

describe('maskFreeTextDisplay', () => {
  it('账单原文：标识/账户/备注 PII 全掩，金额状态保留', () => {
    const raw =
      '`2026-12-26 10:00:00`,`oAbCdEfGhIjKlMnOpQrStUv`,`4200001234202612261234567890`,' +
      '`SUCCESS`,`3.50`,`备注 13800138000 zhangsan@example.com`';
    const masked = maskFreeTextDisplay(raw);
    expect(masked).not.toContain('oAbCdEfGhIjKlMnOpQrStUv');
    expect(masked).not.toContain('4200001234202612261234567890');
    expect(masked).not.toContain('13800138000');
    expect(masked).not.toContain('zhangsan@example.com');
    expect(masked).toContain('138****8000');
    expect(masked).toContain('SUCCESS');
    expect(masked).toContain('3.50');
    expect(maskFreeTextDisplay(masked)).toBe(masked);
  });

  it('URL/密钥整抹，空值空串', () => {
    const masked = maskFreeTextDisplay(
      'download_url=https://example.com/bill?sign=abc123 token=sk-live-123456'
    );
    expect(masked).not.toContain('example.com/bill');
    expect(masked).not.toContain('sk-live-123456');
    expect(maskFreeTextDisplay('')).toBe('');
    expect(maskFreeTextDisplay(null)).toBe('');
  });
});
