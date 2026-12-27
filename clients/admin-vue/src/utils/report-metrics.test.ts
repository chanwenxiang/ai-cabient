import { describe, expect, it } from 'vitest';
import {
  avgCents,
  basisLabel,
  countPairText,
  sampleRateText,
  reportCountText,
  netRevenueCents,
  positiveTotal,
  reportRateText,
  shareText,
  sumKnown,
  trendCoverageText
} from './report-metrics';

describe('假 0 治理：未知 ≠ 0', () => {
  it('reportCountText 缺失显未统计、真实 0 显 0', () => {
    expect(reportCountText(undefined)).toBe('未统计');
    expect(reportCountText(null)).toBe('未统计');
    expect(reportCountText(Number.NaN)).toBe('未统计');
    expect(reportCountText(0)).toBe('0');
  });

  it('reportRateText 分母为 0/缺失显 —，不显 0.0%', () => {
    expect(reportRateText(0, 0)).toBe('—');
    expect(reportRateText(5, 0)).toBe('—');
    expect(reportRateText(undefined, 100)).toBe('—');
    expect(reportRateText(0, 100)).toBe('0.0%');
    expect(reportRateText(1, 4)).toBe('25.0%');
  });

  it('netRevenueCents 不钳 0：退款跨期大于营收为负', () => {
    expect(netRevenueCents({ revenueCents: 100, refundedCents: 250 })).toBe(-150);
    expect(netRevenueCents({ netRevenueCents: -30, revenueCents: 100 })).toBe(-30);
    expect(netRevenueCents({ revenueCents: 100 })).toBeNull();
    expect(netRevenueCents({})).toBeNull();
  });

  it('avgCents 分母 0/缺失为 null', () => {
    expect(avgCents(1000, 0)).toBeNull();
    expect(avgCents(undefined, 2)).toBeNull();
    expect(avgCents(1000, 4)).toBe(250);
  });

  it('sumKnown 任一未知则整和未知，不低估', () => {
    expect(sumKnown([1, 2, 3])).toBe(6);
    expect(sumKnown([1, undefined])).toBeNull();
    expect(sumKnown([])).toBeNull();
  });

  it('shareText 分母为正值合计，负值不抬高占比', () => {
    const total = positiveTotal([300, 100, -50, undefined]);
    expect(total).toBe(400);
    expect(shareText(300, total)).toBe('75.0%');
    expect(shareText(-50, total)).toBe('0.0%');
    expect(shareText(10, 0)).toBe('—');
  });

  it('trendCoverageText 明示实际覆盖与缺日', () => {
    expect(trendCoverageText(['2026-12-26', '2026-12-27'], 90)).toContain('2/90 天');
    expect(trendCoverageText(['2026-12-27', '2026-12-27'], 1)).toContain('1 天');
    expect(trendCoverageText([], 7)).toBe('暂无趋势数据');
  });

  it('countPairText 未知显未统计，不拼假 0/0', () => {
    expect(countPairText(undefined, undefined)).toBe('未统计');
    expect(countPairText(0, undefined)).toBe('未统计');
    expect(countPairText(3, 4)).toBe('3/4');
    expect(countPairText(0, 0)).toBe('0/0');
  });

  it('sampleRateText 分母 0/未知显 —，真实 0% 照显', () => {
    expect(sampleRateText(0, 0)).toBe('—');
    expect(sampleRateText(0, undefined)).toBe('—');
    expect(sampleRateText(null, 10)).toBe('—');
    expect(sampleRateText(0, 10)).toBe('0.0%');
    expect(sampleRateText(0.25, 4)).toBe('25.0%');
    expect(sampleRateText(1.5, 10)).toBe('数据异常');
    expect(sampleRateText(-0.1, 10)).toBe('数据异常');
  });

  it('basisLabel 以后端为准，未下发明示', () => {
    expect(basisLabel('NET_RECONCILIATION', '净额对账口径')).toBe('净额对账口径');
    expect(basisLabel('GROSS_TREND', '净额对账口径')).toBe('毛额趋势口径');
    expect(basisLabel('DEPLOYED_POINT_IN_TIME_ONLINE', 'x')).toBe('投放柜时点在线率口径');
    expect(basisLabel('SOMETHING_ELSE', 'x')).toBe('口径：SOMETHING_ELSE'); 
    expect(basisLabel(undefined, '净额对账口径')).toContain('后端未标注');
  });
});
