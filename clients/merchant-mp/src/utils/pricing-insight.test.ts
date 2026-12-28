import { describe, expect, it } from 'vitest';
import {
  avgDailySalesText,
  buildOnboardingTasks,
  cabinetCoverText,
  sellThroughText,
  coverDays,
  coverLevel,
  coverText,
  marginLevel,
  marginRateText,
  onboardingProgress,
  sortCabinetRows,
  sortRankRows,
  sortSlowRows,
  unitMarginCents
} from './pricing-insight';

describe('pricing-insight · 第六轮路B', () => {
  it('毛利：整数分，成本未录不按 0 算', () => {
    expect(unitMarginCents(500, 300)).toBe(200);
    expect(unitMarginCents(500, null)).toBeNull();
    expect(marginRateText(500, 375)).toBe('25.0%');
    expect(marginRateText(0, 100)).toBe('—');
    expect(marginLevel(300, 300)).toBe('loss');
    expect(marginLevel(320, 300)).toBe('low');
    expect(marginLevel(500, 300)).toBe('high');
    expect(marginLevel(500, undefined)).toBe('unknown');
  });

  it('覆盖：滞销 / 超保质期 / 偏高 / 缺货', () => {
    expect(coverDays(20, 2)).toBe(10);
    expect(coverDays(20, 0)).toBeNull();
    expect(coverLevel({ quantity: 0, avgDailySales: 1 })).toBe('oos');
    expect(coverLevel({ quantity: 5, avgDailySales: 0 })).toBe('stagnant');
    expect(coverLevel({ quantity: 60, avgDailySales: 1, shelfLifeDays: 30 })).toBe('over-shelf');
    expect(coverLevel({ quantity: 60, avgDailySales: 1, shelfLifeDays: null })).toBe('high');
    expect(coverLevel({ quantity: 10, avgDailySales: 2, shelfLifeDays: 30 })).toBe('ok');
    expect(coverText({ quantity: 5, avgDailySales: 0 })).toContain('滞销');
    expect(coverText({ quantity: 60, avgDailySales: 1, shelfLifeDays: 30 })).toContain('超保质期');
    // 覆盖分母是有销量日均，文案须标注口径，不能让商户按自然日均核对
    expect(coverText({ quantity: 10, avgDailySales: 2 })).toBe('覆盖 5.0 天（按有销量日）');
  });

  it('有销量日均：缺失不假 0/NaN，未统计不判滞销', () => {
    expect(avgDailySalesText(2)).toBe('2.0 件');
    expect(avgDailySalesText(0)).toBe('0.0 件');
    expect(avgDailySalesText(null)).toBe('未统计');
    expect(avgDailySalesText(undefined)).toBe('未统计');
    expect(avgDailySalesText(Number.NaN)).toBe('未统计');
    expect(coverLevel({ quantity: 5, avgDailySales: null })).toBe('unknown');
    expect(coverText({ quantity: 5, avgDailySales: null })).toContain('动销未统计');
  });

  it('榜单：毛利额/毛利率排序与慢销升序', () => {
    const rows = [
      { skuId: 'a', qtySold: 10, revenueCents: 1000, grossMarginCents: 100 },
      { skuId: 'b', qtySold: 2, revenueCents: 500, grossMarginCents: 300 },
      { skuId: 'c', qtySold: 0, revenueCents: 0, grossMarginCents: 0 }
    ];
    expect(sortRankRows(rows, 'margin').map((r) => r.skuId)).toEqual(['b', 'a', 'c']);
    expect(sortRankRows(rows, 'marginRate').map((r) => r.skuId)).toEqual(['b', 'a', 'c']);
    expect(sortRankRows(rows, 'revenue').map((r) => r.skuId)).toEqual(['a', 'b', 'c']);
    expect(sortSlowRows(rows).map((r) => r.skuId)).toEqual(['c', 'b', 'a']);
  });

  it('柜间对比排序：收入/毛利/毛利率/订单', () => {
    const rows = [
      { dimKey: 'd1', revenueCents: 1000, marginCents: 100, orderCount: 9 },
      { dimKey: 'd2', revenueCents: 800, marginCents: 400, orderCount: 3 },
      { dimKey: 'd3', revenueCents: 0, marginCents: 0, orderCount: 0 }
    ];
    expect(sortCabinetRows(rows, 'revenue')[0].dimKey).toBe('d1');
    expect(sortCabinetRows(rows, 'margin')[0].dimKey).toBe('d2');
    expect(sortCabinetRows(rows, 'marginRate')[0].dimKey).toBe('d2');
    expect(sortCabinetRows(rows, 'orders')[0].dimKey).toBe('d1');
  });

  it('柜间对比动销/覆盖排序与文案：null 不假 0', () => {
    const rows = [
      { dimKey: 'd1', revenueCents: 1000, sellThroughRate: 0.5, coverDays: 10 },
      { dimKey: 'd2', revenueCents: 800, sellThroughRate: 0.9, coverDays: null },
      { dimKey: 'd3', revenueCents: 0, sellThroughRate: null, coverDays: 60 }
    ];
    // 动销降序、null 置后；覆盖降序、null（零销量压仓）置前，与后端一致
    expect(sortCabinetRows(rows, 'sellThrough').map((r) => r.dimKey)).toEqual(['d2', 'd1', 'd3']);
    expect(sortCabinetRows(rows, 'cover').map((r) => r.dimKey)).toEqual(['d2', 'd3', 'd1']);
    expect(sellThroughText({ sellThroughRate: null })).toBe('动销 —');
    expect(sellThroughText({ sellThroughRate: 0.5, soldSkuCount: 3, onShelfSkuCount: 6 })).toBe(
      '动销 50%（3/6 SKU）'
    );
    expect(cabinetCoverText({ coverDays: null, stockQty: 20 })).toContain('窗口零销量');
    expect(cabinetCoverText({ coverDays: 12.4, stockQty: 20 })).toBe('覆盖 12 天 · 库存 20 件');
  });

  it('新手任务：未知信号不冒充完成', () => {
    const empty = buildOnboardingTasks({});
    expect(onboardingProgress(empty)).toEqual({ done: 0, total: 5 });
    const done = buildOnboardingTasks({
      notifyBound: true,
      deviceCount: 2,
      onlineDeviceCount: 1,
      pricingHistoryCount: 3,
      prepCount: 1,
      settlementVisited: true
    });
    expect(onboardingProgress(done)).toEqual({ done: 5, total: 5 });
    const offline = buildOnboardingTasks({ deviceCount: 2, onlineDeviceCount: 0 });
    expect(offline.find((t) => t.key === 'cabinet')?.done).toBe(false);
  });
});
