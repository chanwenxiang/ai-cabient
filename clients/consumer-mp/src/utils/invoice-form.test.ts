import { describe, expect, it } from 'vitest';
import { invoiceFormError } from './invoice-form';

describe('invoice-form · T-02', () => {
  it('抬头必填；个人税号/邮箱选填，企业税号必填（V604）', () => {
    expect(invoiceFormError({ title: '   ' })).toBe('请填写发票抬头');
    expect(invoiceFormError({ title: '张三' })).toBeNull();
    expect(invoiceFormError({ title: '张三', titleType: 'PERSONAL', taxNo: '  ' })).toBeNull();
    expect(invoiceFormError({ title: '甲公司', titleType: 'ENTERPRISE', taxNo: '  ' })).toBe(
      '企业抬头必须填写纳税人识别号（税号）'
    );
    expect(
      invoiceFormError({ title: '甲公司', titleType: 'ENTERPRISE', taxNo: '91330100MA27X8BJ0X' })
    ).toBeNull();
  });

  it('税号填了须为 15-20 位数字或大写字母', () => {
    expect(invoiceFormError({ title: '甲', taxNo: '123456789012345' })).toBeNull();
    expect(invoiceFormError({ title: '甲', taxNo: '91330100MA27X8BJ0X' })).toBeNull();
    expect(invoiceFormError({ title: '甲', taxNo: '12345678901234567890' })).toBeNull();
    expect(invoiceFormError({ title: '甲', taxNo: 'T1' })).toBe('税号应为 15-20 位数字或大写字母');
    expect(invoiceFormError({ title: '甲', taxNo: '91330100ma27x8bj0x' })).toBe(
      '税号应为 15-20 位数字或大写字母'
    );
    expect(invoiceFormError({ title: '甲', taxNo: '9133-0100-MA27' })).toBe(
      '税号应为 15-20 位数字或大写字母'
    );
  });

  it('邮箱填了须为合法格式', () => {
    expect(invoiceFormError({ title: '甲', email: 'finance@example.com' })).toBeNull();
    expect(invoiceFormError({ title: '甲', email: 'not-an-email' })).toBe('邮箱格式不正确');
    expect(invoiceFormError({ title: '甲', email: 'a@b' })).toBe('邮箱格式不正确');
    expect(invoiceFormError({ title: '甲', email: 'a b@example.com' })).toBe('邮箱格式不正确');
  });
});
