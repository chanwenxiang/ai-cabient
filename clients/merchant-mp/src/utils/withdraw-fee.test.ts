import { describe, expect, it } from 'vitest';
import { withdrawFeePreview } from './withdraw-fee';

describe('withdrawFeePreview（B13，与后端 WithdrawFeeCalculator 同式）', () => {
  it('固定分 + 万分比向下取整', () => {
    expect(withdrawFeePreview(10_000, { flatFeeCents: 100, feeBps: 50, feeCapCents: 0 })).toEqual({
      feeCents: 150,
      netCents: 9_850
    });
  });

  it('单笔封顶', () => {
    expect(
      withdrawFeePreview(1_000_000, { flatFeeCents: 0, feeBps: 50, feeCapCents: 2_500 })
    ).toEqual({
      feeCents: 2_500,
      netCents: 997_500
    });
  });

  it('免手续费', () => {
    expect(withdrawFeePreview(5_000, { flatFeeCents: 0, feeBps: 0, feeCapCents: 0 })).toEqual({
      feeCents: 0,
      netCents: 5_000
    });
  });

  it('参数缺失/非法/手续费不小于金额时不预览', () => {
    expect(withdrawFeePreview(5_000, null)).toBeNull();
    expect(withdrawFeePreview(0, { flatFeeCents: 0, feeBps: 0, feeCapCents: 0 })).toBeNull();
    expect(
      withdrawFeePreview(1_000, { flatFeeCents: 1_500, feeBps: 0, feeCapCents: 0 })
    ).toBeNull();
    expect(withdrawFeePreview(5_000, { flatFeeCents: -1, feeBps: 0, feeCapCents: 0 })).toBeNull();
  });
});
