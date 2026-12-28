import { describe, expect, it } from 'vitest';
import {
  buildSaveTaxProfileBody,
  canSaveTaxProfile,
  emptyTaxProfileForm,
  mapTaxProfileToForm,
  taxProfileFormError
} from './business-tax';

describe('business-tax · M6c', () => {
  it('空表单与 API 投影', () => {
    expect(emptyTaxProfileForm()).toEqual({
      companyName: '',
      taxNo: '',
      address: '',
      phone: ''
    });
    expect(
      mapTaxProfileToForm({
        companyName: '甲公司',
        taxNo: 'T1',
        address: null,
        phone: undefined
      })
    ).toEqual({ companyName: '甲公司', taxNo: 'T1', address: '', phone: '' });
  });

  it('必填校验', () => {
    expect(taxProfileFormError(emptyTaxProfileForm())).toBe('请填写公司名与税号');
    expect(taxProfileFormError({ companyName: '  ', taxNo: 'x', address: '', phone: '' })).toBe(
      '请填写公司名与税号'
    );
    expect(
      taxProfileFormError({
        companyName: '甲',
        taxNo: '91330100MA27X8BJ0X',
        address: '',
        phone: ''
      })
    ).toBeNull();
  });

  it('税号须为 15-20 位数字或大写字母（兼容老税号与统一社会信用代码）', () => {
    expect(taxProfileFormError({ companyName: '甲', taxNo: 'T1', address: '', phone: '' })).toBe(
      '税号应为 15-20 位数字或大写字母'
    );
    // 15 位老税号
    expect(
      taxProfileFormError({ companyName: '甲', taxNo: '123456789012345', address: '', phone: '' })
    ).toBeNull();
    // 18 位统一社会信用代码
    expect(
      taxProfileFormError({
        companyName: '甲',
        taxNo: '91330100MA27X8BJ0X',
        address: '',
        phone: ''
      })
    ).toBeNull();
    // 小写不通过
    expect(
      taxProfileFormError({
        companyName: '甲',
        taxNo: '91330100ma27x8bj0x',
        address: '',
        phone: ''
      })
    ).not.toBeNull();
  });

  it('保存 body 去空白并显式发送空选填（让后端真正清空）', () => {
    expect(
      buildSaveTaxProfileBody('m1', {
        companyName: ' 甲 ',
        taxNo: ' T1 ',
        address: '  ',
        phone: '138'
      })
    ).toEqual({
      merchantId: 'm1',
      companyName: '甲',
      taxNo: 'T1',
      address: '',
      phone: '138'
    });
  });
});

describe('canSaveTaxProfile（加载失败禁保存空表单）', () => {
  const ok = {
    merchantId: 'm1',
    loadedMerchantId: 'm1',
    loading: false,
    saving: false,
    loadFailed: false
  };
  it('成功加载当前商户后才可保存', () => {
    expect(canSaveTaxProfile(ok)).toBe(true);
    expect(canSaveTaxProfile({ ...ok, loadFailed: true })).toBe(false);
    expect(canSaveTaxProfile({ ...ok, loadedMerchantId: '' })).toBe(false);
    expect(canSaveTaxProfile({ ...ok, loadedMerchantId: 'm2' })).toBe(false);
    expect(canSaveTaxProfile({ ...ok, loading: true })).toBe(false);
    expect(canSaveTaxProfile({ ...ok, saving: true })).toBe(false);
  });
});
