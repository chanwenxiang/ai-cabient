import { describe, expect, it } from 'vitest';
import {
  needsPerCaseCostConfirm,
  perUnitCostText,
  purchaseLineSubtotalCents,
  purchaseOrderTotalText,
  purchaseQtyText,
  purchaseUnitCostText
} from './purchase-cost-display';

describe('perUnitCostText', () => {
  it('每件成本折合每罐：¥48.00/件 ÷ 24 罐 = ¥2.00/罐', () => {
    expect(perUnitCostText(4800, 24, '罐')).toBe('折合 ¥2.00/罐');
  });

  it('除不尽保留万分位，不冒充精确到分：¥50.00/件 ÷ 24 罐', () => {
    expect(perUnitCostText(5000, 24, '罐')).toBe('折合 ¥2.0833/罐');
  });

  it('件装数 1 或缺失时折合等于每件成本，单位缺省为件', () => {
    expect(perUnitCostText(350, 1, '支')).toBe('折合 ¥3.50/支');
    expect(perUnitCostText(350, undefined)).toBe('折合 ¥3.50/件');
  });

  it('成本为空/非法不展示', () => {
    expect(perUnitCostText(null, 24, '罐')).toBe('');
    expect(perUnitCostText(undefined, 24, '罐')).toBe('');
    expect(perUnitCostText('', 24, '罐')).toBe('');
    expect(perUnitCostText(-100, 24, '罐')).toBe('');
  });
});

describe('needsPerCaseCostConfirm', () => {
  it('件装数>1 且每件成本低于单支售价（疑似误填每罐成本）须确认', () => {
    // 24 罐/件、售价 ¥3.50/罐，却把每罐成本 ¥2.00 填进每件成本
    expect(needsPerCaseCostConfirm({ packQty: 24, purchaseCostCents: 200, priceCents: 350 })).toBe(
      true
    );
  });

  it('每件成本恰等于单支售价也须确认（边界含等号）', () => {
    expect(needsPerCaseCostConfirm({ packQty: 24, purchaseCostCents: 350, priceCents: 350 })).toBe(
      true
    );
  });

  it('每件成本高于单支售价不提醒', () => {
    expect(needsPerCaseCostConfirm({ packQty: 24, purchaseCostCents: 4800, priceCents: 350 })).toBe(
      false
    );
    expect(needsPerCaseCostConfirm({ packQty: 24, purchaseCostCents: 351, priceCents: 350 })).toBe(
      false
    );
  });

  it('无箱规（件装数<=1）不提醒', () => {
    expect(needsPerCaseCostConfirm({ packQty: 1, purchaseCostCents: 200, priceCents: 350 })).toBe(
      false
    );
    expect(
      needsPerCaseCostConfirm({ packQty: undefined, purchaseCostCents: 200, priceCents: 350 })
    ).toBe(false);
  });

  it('成本未填不提醒；显式填 0 须确认', () => {
    expect(
      needsPerCaseCostConfirm({ packQty: 24, purchaseCostCents: undefined, priceCents: 350 })
    ).toBe(false);
    expect(needsPerCaseCostConfirm({ packQty: 24, purchaseCostCents: 0, priceCents: 350 })).toBe(
      true
    );
  });
});

describe('purchaseQtyText', () => {
  it('采购数带件与最小单位换算：1 件（24 罐）', () => {
    expect(purchaseQtyText(1, 24, '罐')).toBe('1 件（24 罐）');
    expect(purchaseQtyText(2, 12, '瓶')).toBe('2 件（24 瓶）');
  });

  it('0 件不附换算；无箱规只标件', () => {
    expect(purchaseQtyText(0, 24, '罐')).toBe('0 件');
    expect(purchaseQtyText(3, 1, '瓶')).toBe('3 件');
    expect(purchaseQtyText(3, undefined, undefined)).toBe('3 件');
  });

  it('单位缺失回落通用支，单位为件时不重复', () => {
    expect(purchaseQtyText(1, 24, null)).toBe('1 件（24 支）');
    expect(purchaseQtyText(1, 24, '件')).toBe('1 件（24 支）');
  });

  it('数量缺失/非法显示暂无，不冒充 0 件', () => {
    expect(purchaseQtyText(null, 24, '罐')).toBe('暂无');
    expect(purchaseQtyText(undefined, 24, '罐')).toBe('暂无');
    expect(purchaseQtyText(-1, 24, '罐')).toBe('暂无');
  });
});

describe('purchaseUnitCostText', () => {
  it('单价标元/件并附折合每罐', () => {
    expect(purchaseUnitCostText(4800, 24, '罐')).toBe('¥48.00/件（折合 ¥2.00/罐）');
  });

  it('无箱规只标元/件；单位缺失折合回落支', () => {
    expect(purchaseUnitCostText(350, 1, '支')).toBe('¥3.50/件');
    expect(purchaseUnitCostText(4800, 24, null)).toBe('¥48.00/件（折合 ¥2.00/支）');
  });

  it('单价缺失/未填显示暂无', () => {
    expect(purchaseUnitCostText(null, 24, '罐')).toBe('暂无');
    expect(purchaseUnitCostText(0, 24, '罐')).toBe('暂无');
    expect(purchaseUnitCostText(undefined, 24, '罐')).toBe('暂无');
  });
});

describe('purchaseLineSubtotalCents', () => {
  it('行小计 = 采购数（件）× 单价（分/件）', () => {
    expect(purchaseLineSubtotalCents({ orderedQty: 10, unitCostCents: 4800 })).toBe(48000);
  });

  it('单价或数量缺失/非正返回 null，不冒充 0 元小计', () => {
    expect(purchaseLineSubtotalCents({ orderedQty: 10, unitCostCents: null })).toBeNull();
    expect(purchaseLineSubtotalCents({ orderedQty: 10, unitCostCents: 0 })).toBeNull();
    expect(purchaseLineSubtotalCents({ orderedQty: 0, unitCostCents: 4800 })).toBeNull();
    expect(purchaseLineSubtotalCents({})).toBeNull();
  });
});

describe('purchaseOrderTotalText', () => {
  it('整单合计累加各行小计', () => {
    expect(
      purchaseOrderTotalText([
        { orderedQty: 10, unitCostCents: 4800 },
        { orderedQty: 2, unitCostCents: 1500 }
      ])
    ).toBe('¥510.00');
  });

  it('有行单价未填全时标注不完整，不冒充整单金额', () => {
    expect(
      purchaseOrderTotalText([
        { orderedQty: 10, unitCostCents: 4800 },
        { orderedQty: 2, unitCostCents: null }
      ])
    ).toBe('¥480.00（单价未填全）');
  });

  it('无行显示暂无', () => {
    expect(purchaseOrderTotalText([])).toBe('暂无');
    expect(purchaseOrderTotalText(null)).toBe('暂无');
    expect(purchaseOrderTotalText(undefined)).toBe('暂无');
  });
});
