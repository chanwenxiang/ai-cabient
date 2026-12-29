import { describe, expect, it } from 'vitest';
import { firstBadRentSplitSegment, rentSplitSegments } from './site-rent-split';

describe('租金分账生效期分段校验（4-1，与后端同口径）', () => {
  it('两期各 100% 可存（全量合计 200% 不再被前端拦）', () => {
    const rules = [
      { sharePct: 60, effectiveTo: '2026-12-31' },
      { sharePct: 40, effectiveTo: '2026-12-31' },
      { sharePct: 50, effectiveFrom: '2027-01-01' },
      { sharePct: 50, effectiveFrom: '2027-01-01' }
    ];
    expect(firstBadRentSplitSegment(rules)).toBeNull();
  });

  it('全量合计 100% 但每期子集不足须拦', () => {
    const rules = [
      { sharePct: 60, effectiveTo: '2026-12-31' },
      { sharePct: 40, effectiveFrom: '2027-01-01' }
    ];
    expect(firstBadRentSplitSegment(rules)?.sumPct).toBe(60);
  });

  it('重叠期双计须拦；INACTIVE 不计入', () => {
    expect(
      firstBadRentSplitSegment([{ sharePct: 100 }, { sharePct: 100, effectiveFrom: '2027-01-01' }])
        ?.sumPct
    ).toBe(200);
    expect(
      firstBadRentSplitSegment([
        { sharePct: 70 },
        { sharePct: 30 },
        { sharePct: 100, status: 'INACTIVE' }
      ])
    ).toBeNull();
  });

  it('空档段放行、无 ACTIVE 规则不合规', () => {
    const gap = rentSplitSegments([{ sharePct: 100, effectiveFrom: '2027-01-01' }]);
    expect(gap[0].covering).toBe(0);
    expect(firstBadRentSplitSegment([{ sharePct: 100, effectiveFrom: '2027-01-01' }])).toBeNull();
    expect(firstBadRentSplitSegment([])).not.toBeNull();
  });
});
