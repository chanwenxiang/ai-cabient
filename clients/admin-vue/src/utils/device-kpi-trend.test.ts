import { describe, expect, it } from 'vitest';
import { trendDates, trendSeriesValues, type TrendRange } from './device-kpi-trend';

describe('trendDates', () => {
  it('current 档只有当天一个点', () => {
    expect(trendDates('current', '2026-12-17')).toEqual(['2026-12-17']);
  });

  it('7 天档含当天共 7 个点，升序', () => {
    const dates = trendDates('7d', '2026-12-17');
    expect(dates).toHaveLength(7);
    expect(dates[0]).toBe('2026-12-11');
    expect(dates[6]).toBe('2026-12-17');
  });

  it('30 天档跨月正确', () => {
    const dates = trendDates('30d', '2026-12-17');
    expect(dates).toHaveLength(30);
    expect(dates[0]).toBe('2026-11-18');
    expect(dates[29]).toBe('2026-12-17');
  });

  it('闰年跨 2 月不漏日', () => {
    const dates = trendDates('7d', '2024-03-01');
    expect(dates).toEqual([
      '2024-02-24',
      '2024-02-25',
      '2024-02-26',
      '2024-02-27',
      '2024-02-28',
      '2024-02-29',
      '2024-03-01'
    ]);
  });

  it('未知档位回落 current（fail-closed，不产生空轴）', () => {
    expect(trendDates('bogus' as TrendRange, '2026-12-17')).toEqual(['2026-12-17']);
  });
});

describe('trendSeriesValues', () => {
  const dates = ['2026-12-15', '2026-12-16', '2026-12-17'];

  it('正常行按字段取值', () => {
    const rows = new Map([
      ['2026-12-15', { offlineEvents: 2, autoLockCount: 1 }],
      ['2026-12-16', { offlineEvents: 0, autoLockCount: 3 }],
      ['2026-12-17', { offlineEvents: 5, autoLockCount: 0 }]
    ]);
    expect(trendSeriesValues(dates, rows, 'offlineEvents')).toEqual([2, 0, 5]);
    expect(trendSeriesValues(dates, rows, 'autoLockCount')).toEqual([1, 3, 0]);
  });

  it('🔴 请求失败的日期必须是 null 断线，不是 0（负向对照：0 有真实业务含义）', () => {
    const rows = new Map<string, unknown>([
      ['2026-12-15', { offlineEvents: 2 }],
      // 12-16 请求失败 → Map 里没有该键
      ['2026-12-17', { offlineEvents: 0 }] // 12-17 真实为 0，用于区分「没数据」和「真是 0」
    ]);
    expect(trendSeriesValues(dates, rows, 'offlineEvents')).toEqual([2, null, 0]);
  });

  it('显式 null 行同样断线', () => {
    const rows = new Map<string, unknown>([
      ['2026-12-15', null],
      ['2026-12-16', { offlineEvents: 1 }],
      ['2026-12-17', undefined]
    ]);
    expect(trendSeriesValues(dates, rows, 'offlineEvents')).toEqual([null, 1, null]);
  });

  it('字段缺失 / 非有限数 / 负数一律 null', () => {
    const rows = new Map<string, unknown>([
      ['2026-12-15', { autoLockCount: null }],
      ['2026-12-16', { autoLockCount: NaN }],
      ['2026-12-17', { autoLockCount: -1 }]
    ]);
    expect(trendSeriesValues(dates, rows, 'autoLockCount')).toEqual([null, null, null]);
  });

  it('注入非零存量值验证取值不被 0 覆盖（防「恒绿」对照）', () => {
    const rows = new Map([['2026-12-16', { offlineEvents: 7 }]]);
    expect(trendSeriesValues(dates, rows, 'offlineEvents')).toEqual([null, 7, null]);
  });
});
