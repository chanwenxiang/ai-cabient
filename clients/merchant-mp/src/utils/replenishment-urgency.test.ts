import { describe, expect, it } from 'vitest';
import {
  allocationShortfallText,
  coverageText,
  groupTasksByRoute,
  maskLongDeviceCodeInLabel,
  sortPrepItems,
  sortTasksByUrgency,
  taskUrgencyLabel
} from './replenishment-urgency';
import { businessBridge, monthlyBillBridge, PROFIT_PAGE_DIFFERENCE_NOTES } from './profit-bridge';

const NOW = new Date('2026-12-24T08:00:00Z').getTime();

describe('replenishment-urgency · 第六轮路C', () => {
  it('任务排序：售空 > 逾期 > 常规 > 已结束，同档截止早优先', () => {
    const rows = [
      { taskId: 1, status: 'PENDING', priority: 'NORMAL', createdAt: '2026-12-24T01:00:00Z' },
      { taskId: 2, status: 'COMPLETED', priority: 'HIGH', createdAt: '2026-12-23T01:00:00Z' },
      {
        taskId: 3,
        status: 'PENDING',
        priority: 'NORMAL',
        dueAt: '2026-12-24T07:00:00Z',
        createdAt: '2026-12-24T02:00:00Z'
      },
      { taskId: 4, status: 'PENDING', priority: 'HIGH', createdAt: '2026-12-24T03:00:00Z' },
      {
        taskId: 5,
        status: 'IN_PROGRESS',
        priority: 'NORMAL',
        dueAt: '2026-12-24T06:00:00Z',
        createdAt: '2026-12-24T04:00:00Z'
      }
    ];
    expect(sortTasksByUrgency(rows, { now: NOW }).map((t) => t.taskId)).toEqual([4, 5, 3, 1, 2]);
    expect(taskUrgencyLabel(rows[3], NOW)).toBe('售空');
    expect(taskUrgencyLabel(rows[2], NOW)).toBe('已逾期');
  });

  it('后端下发 urgencyRank 时以服务端为准', () => {
    const rows = [
      { taskId: 1, status: 'PENDING', urgencyRank: 4, urgencyLabel: '常规' },
      { taskId: 2, status: 'PENDING', urgencyRank: 1, urgencyLabel: '临界库存' }
    ];
    expect(sortTasksByUrgency(rows, { now: NOW }).map((t) => t.taskId)).toEqual([2, 1]);
    expect(taskUrgencyLabel(rows[1], NOW)).toBe('临界库存');
  });

  it('出车单按线路编码分组，组内紧急度序，未归线最后', () => {
    const rows = [
      { taskId: 1, status: 'PENDING', priority: 'NORMAL', routeCode: 'B线' },
      { taskId: 2, status: 'PENDING', priority: 'HIGH', routeCode: 'A线' },
      { taskId: 3, status: 'PENDING', priority: 'NORMAL', routeCode: 'A线' },
      { taskId: 4, status: 'PENDING', priority: 'NORMAL' }
    ];
    const sections = groupTasksByRoute(rows, NOW);
    expect(sections.map((s) => s.routeLabel)).toEqual(['线路 A线', '线路 B线', '未归线']);
    expect(sections[0].tasks.map((t) => t.taskId)).toEqual([2, 3]);
  });

  it('分组标题长柜机号截断脱敏：只改展示，分组键保留原文', () => {
    const rows = [
      {
        taskId: 1,
        status: 'PENDING',
        priority: 'NORMAL',
        routeName: '建议-EG858564255060-2026-11-24'
      },
      {
        taskId: 2,
        status: 'PENDING',
        priority: 'NORMAL',
        routeCode: '建议-EG123456789012-2026-11-25'
      }
    ];
    const sections = groupTasksByRoute(rows, NOW);
    // 同档按 routeKey 排序：EG12… 组在 EG85… 组之前
    expect(sections.map((s) => s.routeLabel)).toEqual([
      '线路 建议-EG12…9012-2026-11-25',
      '建议-EG85…5060-2026-11-24'
    ]);
    expect(sections.map((s) => s.routeKey)).toEqual([
      '建议-EG123456789012-2026-11-25',
      '建议-EG858564255060-2026-11-24'
    ]);
    expect(sections[1].routeLabel).not.toContain('EG858564255060');
  });

  it('脱敏不误伤短线路码与日期', () => {
    expect(maskLongDeviceCodeInLabel('A线')).toBe('A线');
    expect(maskLongDeviceCodeInLabel('R20261224')).toBe('R20261224');
    expect(maskLongDeviceCodeInLabel('2026-11-24 线路')).toBe('2026-11-24 线路');
    expect(maskLongDeviceCodeInLabel('柜 858564255060')).toBe('柜 8585…5060');
  });

  it('拣货行排序与覆盖/短缺文案', () => {
    const items = [
      { skuId: 'a', urgencyRank: 4, coverageDays: 9, suggestQty: 2 },
      { skuId: 'b', urgencyRank: 0, coverageDays: 0, suggestQty: 5 },
      { skuId: 'c', urgencyRank: 1, coverageDays: 1.5, suggestQty: 3 }
    ];
    expect(sortPrepItems(items).map((i) => i.skuId)).toEqual(['b', 'c', 'a']);
    expect(coverageText({ coverageDays: 1.5 })).toBe('约可卖 1.5 天');
    expect(coverageText({ coverageDays: null })).toBe('');
    expect(coverageText({ coverageDays: 0 })).toBe('已售空');
    expect(
      allocationShortfallText({ allocationShortfallQty: 6, warehouseAvailableQty: 10, unit: '支' })
    ).toContain('还缺 6支');
    expect(allocationShortfallText({ allocationShortfallQty: 0 })).toBe('');
  });
});

describe('profit-bridge · 第六轮路C', () => {
  it('经营桥：净额−成本=毛利', () => {
    const lines = businessBridge({ revenueCents: 10000, cogsCents: 6000 });
    expect(lines[lines.length - 1].cents).toBe(4000);
  });

  it('月账单桥：退款展示额不进公式（防双减）', () => {
    const lines = monthlyBillBridge({
      salesCents: 10000,
      cogsCents: 6000,
      dataFeeCents: 300,
      merchantCouponCostCents: 200,
      instantRefundCents: 1000,
      balanceRefundCents: 500
    });
    const profit = lines.find((l) => l.label === '利润额');
    expect(profit?.cents).toBe(3500);
    const sum = lines.filter((l) => !l.total && !l.displayOnly).reduce((s, l) => s + l.cents, 0);
    expect(sum).toBe(3500);
    expect(lines.find((l) => l.displayOnly)?.cents).toBe(1500);
    expect(PROFIT_PAGE_DIFFERENCE_NOTES.length).toBe(4);
  });
});
