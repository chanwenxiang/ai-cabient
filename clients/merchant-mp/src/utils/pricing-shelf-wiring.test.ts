import { readFileSync } from 'node:fs';
import { afterEach, describe, expect, it } from 'vitest';
import { clearSession } from './merchant-api';
import { PRICING_FILTER_KEY } from './pricing-shelf';

/**
 * 登出清定价筛选键（真函数调用）+ pricing.vue 门闩/互斥/全店入口接线断言。
 */

function sliceBetween(source: string, startMarker: string, endMarker: string): string {
  const start = source.indexOf(startMarker);
  const end = source.indexOf(endMarker, start + startMarker.length);
  if (start < 0 || end < 0) throw new Error(`slice marker not found: ${startMarker}`);
  return source.slice(start, end);
}

describe('clearSession 清理定价筛选记忆', () => {
  afterEach(() => {
    delete (globalThis as unknown as { uni?: unknown }).uni;
  });

  it('在删 merchant_user_id 之前按当前账号清掉筛选键，不串其他账号', () => {
    const store = new Map<string, unknown>([
      ['merchant_user_id', 'u-100'],
      ['merchant_token', 'tok'],
      [`${PRICING_FILTER_KEY}:u-100`, { deviceId: 'D9', shelf: 'off' }],
      [`${PRICING_FILTER_KEY}:u-200`, { deviceId: 'D8', shelf: 'on' }],
      [PRICING_FILTER_KEY, { deviceId: 'LEGACY' }]
    ]);
    const removed: string[] = [];
    (globalThis as unknown as { uni: unknown }).uni = {
      getStorageSync: (k: string) => store.get(k) ?? '',
      setStorageSync: (k: string, v: unknown) => store.set(k, v),
      removeStorageSync: (k: string) => {
        removed.push(k);
        store.delete(k);
      },
      getStorageInfoSync: () => ({ keys: [...store.keys()] }),
      removeTabBarBadge: () => undefined,
      setTabBarBadge: () => undefined
    };

    clearSession();

    const userIdx = removed.indexOf('merchant_user_id');
    const filterIdx = removed.indexOf(`${PRICING_FILTER_KEY}:u-100`);
    expect(filterIdx).toBeGreaterThanOrEqual(0);
    expect(userIdx).toBeGreaterThan(filterIdx);
    expect(store.has(`${PRICING_FILTER_KEY}:u-100`)).toBe(false);
    expect(store.has(PRICING_FILTER_KEY)).toBe(false);
    // 其他账号隔离键不被误删
    expect(store.has(`${PRICING_FILTER_KEY}:u-200`)).toBe(true);
  });
});

describe('pricing.vue 上下架/批量改价门闩与入口接线', () => {
  const page = readFileSync(new URL('../pages/pricing/pricing.vue', import.meta.url), 'utf8');

  it('askOffShelf 在弹 ActionSheet 之前占门闩，fail 释放门闩', () => {
    const fn = sliceBetween(page, 'function askOffShelf(', 'function askStoreOffShelf(');
    const acquireIdx = fn.indexOf('tryAcquireShelfBusy(p)');
    const sheetIdx = fn.indexOf('uni.showActionSheet(');
    expect(acquireIdx).toBeGreaterThanOrEqual(0);
    expect(sheetIdx).toBeGreaterThan(acquireIdx);
    expect(fn).toContain('fail: () => releaseShelfBusy(p)');
    expect(fn).toContain("void doOffShelf(p, res.tapIndex === 1 ? 'STORE' : 'CABINET', true)");
  });

  it('STORE askOnShelf 同样在 ActionSheet 前置位门闩', () => {
    const fn = sliceBetween(page, 'function askOnShelf(', 'async function doOnShelf(');
    expect(fn.indexOf('tryAcquireShelfBusy(p)')).toBeLessThan(fn.indexOf('uni.showActionSheet('));
    expect(fn).toContain('fail: () => releaseShelfBusy(p)');
  });

  it('上下架与批量改价双向互斥（tryAcquire 拦 batchSaving，saveBatch 拦 shelfBusyKey）', () => {
    const acquire = sliceBetween(
      page,
      'function tryAcquireShelfBusy(',
      'function reconcileShelfAfterError('
    );
    expect(acquire).toContain('batchSaving.value');
    const saveBatch = sliceBetween(page, 'async function saveBatch(', '\n</script>');
    expect(saveBatch).toContain('if (shelfBusyKey.value)');
    expect(page).toContain(':disabled="batchSaving || !!shelfBusyKey"');
    expect(page).toContain(':disabled="!selectedRows.length || !!shelfBusyKey"');
  });

  it('失败对账 load(true)、chip 计数共用搜索过滤、已下架行提供全店下架入口', () => {
    const doOff = sliceBetween(page, 'async function doOffShelf(', '/** 上架：');
    expect(doOff).toContain('reconcileShelfAfterError(p)');
    expect(doOff).toContain('shelfResultToast(result');
    const saveBatch = sliceBetween(page, 'async function saveBatch(', '\n</script>');
    expect(saveBatch).not.toContain('let firstFailure');
    expect(saveBatch).toContain('computeBatchPricingOutcome(result');
    const chip = sliceBetween(
      page,
      'const shelfFilterOptions = computed(',
      'function setShelfFilter('
    );
    expect(chip).toContain('matchesKeyword(p, kw)');
    expect(page).toContain("p.offShelf && p.offShelfScope !== 'STORE' && canOffShelf");
    expect(page).toContain('@click="askStoreOffShelf(p)"');
  });
});
