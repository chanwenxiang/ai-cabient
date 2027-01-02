import { describe, expect, it } from 'vitest';
import {
  computeBatchPricingOutcome,
  findMerchantScope,
  formatBatchFailureText,
  offShelfConfirmContent,
  onShelfConfirmContent,
  shelfResultToast,
  storeOffShelfOptionLabel,
  type ShelfDeviceItem
} from './pricing-shelf';

const devices: ShelfDeviceItem[] = [
  { deviceId: 'D1', merchantId: 'M1' },
  { deviceId: 'D2', merchantId: 'M1' },
  { deviceId: 'D3', merchantId: 'M2' }
];

describe('pricing-shelf STORE 范围与 merchantId 缺失口径', () => {
  it('有 merchantId 时按同商户可见柜机计数，文案明确可见范围', () => {
    expect(findMerchantScope(devices, 'D1')).toEqual({ merchantId: 'M1', count: 2 });
    expect(storeOffShelfOptionLabel(devices, 'D1')).toBe('全店（可见 2 台）');
    const text = offShelfConfirmContent(
      { deviceId: 'D1', skuName: '可乐' },
      '柜1',
      'STORE',
      devices
    );
    expect(text).toContain('可见范围');
    expect(text).toContain('2 台');
  });

  it('merchantId 缺失时不报任何台数，也不拿全部可见柜机数冒充', () => {
    const noMerchant: ShelfDeviceItem[] = [
      { deviceId: 'D1', merchantId: undefined },
      { deviceId: 'D2', merchantId: 'M1' },
      { deviceId: 'D3', merchantId: 'M1' }
    ];
    expect(findMerchantScope(noMerchant, 'D1')).toBeNull();
    expect(storeOffShelfOptionLabel(noMerchant, 'D1')).not.toMatch(/\d+\s*台/);
    const off = offShelfConfirmContent(
      { deviceId: 'D1', skuName: '可乐' },
      '柜1',
      'STORE',
      noMerchant
    );
    const on = onShelfConfirmContent(
      { deviceId: 'D1', skuName: '可乐' },
      '柜1',
      'STORE',
      noMerchant
    );
    expect(off).not.toMatch(/\d+\s*台/);
    expect(on).not.toMatch(/\d+\s*台/);
    expect(off).not.toContain('3 台');
  });
});

describe('shelfResultToast 带 affectedCount 与 scopeLimited', () => {
  it('后端文案未写台数时补 affectedCount，scopeLimited 追加可见范围提示', () => {
    const t = shelfResultToast(
      { changed: true, affectedCount: 2, message: '已下架「可乐」', scopeLimited: true },
      'OFF_SHELF'
    );
    expect(t).toContain('2 台');
    expect(t).toContain('可见');
  });

  it('后端文案已写明 N 台时不重复拼接台数，保留档案非在售提示', () => {
    const t = shelfResultToast(
      {
        changed: true,
        affectedCount: 3,
        message: '已在本店可见范围内 3 台柜机恢复上架「可乐」；注意：该商品档案当前非在售状态',
        scopeLimited: false
      },
      'ON_SHELF'
    );
    expect(t).toContain('3 台');
    expect(t).toContain('档案当前非在售状态');
    expect(t.match(/3\s*台/g)?.length).toBe(1);
  });
});

describe('批量改价 firstFailure 不被 skipped 串话 + 混合批', () => {
  it('混合批（成功 + 已下架跳过 + 真失败）：firstFailure 取真失败原因，计数三分', () => {
    const outcome = computeBatchPricingOutcome(
      {
        results: [
          { success: false, skipped: true, message: '商品已下架，已跳过改价' },
          { success: true, skipped: false, pricing: { priceCents: 500 } },
          { success: false, skipped: false, message: '价格不能高于最高限价' }
        ],
        failureCount: 1
      },
      3
    );
    expect(outcome.successCount).toBe(1);
    expect(outcome.skippedCount).toBe(1);
    expect(outcome.failureCount).toBe(1);
    expect(outcome.firstFailure).toBe('价格不能高于最高限价');
    const text = formatBatchFailureText(outcome, 3);
    expect(text).toContain('成功 1 条，失败 1 条，已下架跳过 1 条');
    expect(text).toContain('价格不能高于最高限价');
    // 汇总正文里跳过说明只在「已下架跳过 1 条」处出现一次，失败原因处不重复串话
    expect(text.split('商品已下架').length - 1).toBe(0);
  });

  it('仅有跳过与成功（无失败）时 skippedCount 正确且 failureCount=0', () => {
    const outcome = computeBatchPricingOutcome(
      {
        results: [
          { success: false, skipped: true, message: '商品已下架，已跳过改价' },
          { success: true, skipped: false, pricing: {} }
        ],
        failureCount: 0
      },
      2
    );
    expect(outcome.failureCount).toBe(0);
    expect(outcome.skippedCount).toBe(1);
    expect(outcome.firstFailure).toBe('');
  });

  it('跳过行排在失败行之前时也不抢占 firstFailure（模拟原实现顺序陷阱）', () => {
    const outcome = computeBatchPricingOutcome(
      {
        results: [
          { success: false, skipped: true, message: '商品已下架，已跳过改价' },
          { success: false, skipped: false, message: '版本冲突，请刷新后重试' }
        ],
        failureCount: 1
      },
      2
    );
    expect(outcome.firstFailure).toBe('版本冲突，请刷新后重试');
  });
});
