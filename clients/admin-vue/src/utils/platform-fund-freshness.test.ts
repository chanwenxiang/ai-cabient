/**
 * 备付余额新鲜度回归测试：陈旧余额不得与新鲜余额同等展示。
 * 验收样本：余额 ¥0.00、更新时间 2026-11-24、查看日 2026-12-28 ⇒ 标红。
 */
import { describe, expect, it } from 'vitest';
import { fundBalanceFreshness } from './platform-fund-freshness';

const NOW = new Date('2026-12-28T09:00:00+08:00');

describe('fundBalanceFreshness', () => {
  it('一个多月未更新标红并报天数', () => {
    const f = fundBalanceFreshness('2026-11-24T09:00:00+08:00', NOW);
    expect(f.level).toBe('danger');
    expect(f.ageDays).toBe(34);
    expect(f.label).toContain('34 天');
  });

  it('超 2 天未超 7 天标黄', () => {
    const f = fundBalanceFreshness('2026-12-24T09:00:00+08:00', NOW);
    expect(f.level).toBe('warn');
    expect(f.ageDays).toBe(4);
  });

  it('2 天内为新鲜、不打标签（每日对账正常推进的账户）', () => {
    expect(fundBalanceFreshness('2026-12-27T10:30:00+08:00', NOW)).toMatchObject({
      level: 'fresh',
      label: ''
    });
    expect(fundBalanceFreshness('2026-12-26T09:00:00+08:00', NOW).level).toBe('fresh');
  });

  it('更新时间缺失/非法标未知，不假装新鲜', () => {
    expect(fundBalanceFreshness(undefined, NOW).level).toBe('unknown');
    expect(fundBalanceFreshness('', NOW).level).toBe('unknown');
    expect(fundBalanceFreshness('not-a-date', NOW).level).toBe('unknown');
  });

  it('标签颜色：unknown 中性 info，不与超 7 天 danger 同等标红', () => {
    expect(fundBalanceFreshness(undefined, NOW).tagType).toBe('info');
    expect(fundBalanceFreshness('2026-11-24T09:00:00+08:00', NOW).tagType).toBe('danger');
    expect(fundBalanceFreshness('2026-12-24T09:00:00+08:00', NOW).tagType).toBe('warning');
  });
});
