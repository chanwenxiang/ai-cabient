import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  getOrgFilter,
  reconcileOrgFilter,
  resolveExportMerchantId,
  setOrgFilter
} from './org-filter';

const storage = new Map<string, unknown>();
beforeEach(() => {
  storage.clear();
  storage.set('merchant_user_id', '42');
  vi.stubGlobal('uni', {
    getStorageSync: (key: string) => (storage.has(key) ? storage.get(key) : ''),
    setStorageSync: (key: string, value: unknown) => storage.set(key, value),
    removeStorageSync: (key: string) => storage.delete(key)
  });
});
afterEach(() => vi.unstubAllGlobals());

describe('org-filter 账号隔离', () => {
  it('按账号存取，换账号读不到，旧键作废', () => {
    setOrgFilter('M1');
    expect(getOrgFilter()).toBe('M1');
    expect(storage.get('merchant_org_filter:42')).toBe('M1');
    storage.set('merchant_user_id', '43');
    expect(getOrgFilter()).toBe('');
    storage.set('merchant_org_filter', 'M-LEGACY');
    expect(getOrgFilter()).toBe('');
    expect(storage.has('merchant_org_filter')).toBe(false);
  });
  it('不可见组织自动清，空集不可知不清', () => {
    setOrgFilter('M1');
    expect(reconcileOrgFilter([])).toBe('M1');
    expect(reconcileOrgFilter(['M2'])).toBe('');
    expect(getOrgFilter()).toBe('');
    setOrgFilter('M2');
    expect(reconcileOrgFilter(['M2', 'M3'])).toBe('M2');
  });
  it('未登录不读不写', () => {
    storage.delete('merchant_user_id');
    setOrgFilter('M1');
    expect(getOrgFilter()).toBe('');
  });
});

describe('resolveExportMerchantId 导出与列表同范围（高危 20）', () => {
  it('列表按组织收窄（订单/柜机）时导出缺省跟随组织', () => {
    expect(resolveExportMerchantId('org', undefined, 'M1')).toBe('M1');
    expect(resolveExportMerchantId('org', undefined, '')).toBeUndefined();
  });
  it('列表恒全量（结算/分账/销售报表）时导出缺省不得按组织收窄', () => {
    expect(resolveExportMerchantId('all', undefined, 'M1')).toBeUndefined();
  });
  it('显式 merchantId 一律尊重，空串=明确全部不回落组织', () => {
    expect(resolveExportMerchantId('all', 'M2', 'M1')).toBe('M2');
    expect(resolveExportMerchantId('org', '', 'M1')).toBeUndefined();
  });
});
