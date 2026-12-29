/**
 * 大屏品类构成占比回归测试。
 * 旧口径 slice(0,6) 后以前 6 和为分母，>6 个品类时占比虚高且合计恒 100%。
 */
import { describe, expect, it } from 'vitest';
import { buildCategoryParts, categoryTitle } from './bigscreen-category';

const row = (dimLabel: string, revenueCents: number) => ({ dimLabel, revenueCents });

describe('buildCategoryParts', () => {
  it('超过 6 个品类：分母为全量，Top6 之外合并为其余品类', () => {
    // 8 个品类各 100 分：全量 800，Top6 每项 12.5%（旧口径会算成 16.7%），其余 200 = 25.0%
    const rows = Array.from({ length: 8 }, (_, i) => row(`品类${i + 1}`, 100));
    const parts = buildCategoryParts(rows);
    expect(parts).toHaveLength(7);
    expect(parts.slice(0, 6).map((p) => p.pct)).toEqual(Array(6).fill('12.5%'));
    expect(parts[6]).toMatchObject({ label: '其余品类', value: 200, pct: '25.0%', isOther: true });
  });

  it('未排序输入先按营收降序，Top6 是真 Top6', () => {
    const rows = [row('小', 10), row('大', 700), row('中', 100), row('次大', 200)];
    const parts = buildCategoryParts(rows, 2);
    expect(parts.map((p) => p.label)).toEqual(['大', '次大', '其余品类']);
    // 全量 1010：大 69.3%，其余 110 = 10.9%
    expect(parts[0].pct).toBe('69.3%');
    expect(parts[2]).toMatchObject({ value: 110, pct: '10.9%' });
  });

  it('不超过 6 个品类：不加其余档，占比以全量为分母', () => {
    const parts = buildCategoryParts([row('饮料', 300), row('零食', 100)]);
    expect(parts).toEqual([
      { label: '饮料', value: 300, isOther: false, pct: '75.0%' },
      { label: '零食', value: 100, isOther: false, pct: '25.0%' }
    ]);
  });

  it('零/负营收品类不进构成也不进分母', () => {
    const parts = buildCategoryParts([row('饮料', 100), row('退款冲销', -50), row('无销售', 0)]);
    expect(parts).toEqual([{ label: '饮料', value: 100, isOther: false, pct: '100.0%' }]);
  });

  it('空/全非正输入返回空数组（视图走空态）', () => {
    expect(buildCategoryParts([])).toEqual([]);
    expect(buildCategoryParts([row('x', 0), row('y', -1)])).toEqual([]);
  });
});

describe('categoryTitle', () => {
  it('超过 6 个正营收品类时标题明示 Top6 + 其余', () => {
    const rows = Array.from({ length: 7 }, (_, i) => row(`品类${i}`, 100));
    expect(categoryTitle(rows)).toBe('品类销售构成（近 30 天 · Top6 + 其余 · 销售额未扣退款）');
  });

  it('不超过 6 个时标题不带 Top 标注（零营收不计数）', () => {
    const rows = [...Array.from({ length: 6 }, (_, i) => row(`品类${i}`, 100)), row('零', 0)];
    expect(categoryTitle(rows)).toBe('品类销售构成（近 30 天 · 销售额未扣退款）');
  });
});
