import { afterEach, describe, expect, it, vi } from 'vitest';
import { centsToYuanFixed, centsToYuanNumber, yuanText, yuanToCents } from '@/utils/display';

/**
 * 金额小数分静默截断的 dev warn（P3）：展示值保持旧截断行为，
 * 但非整数分必须在 dev 下 warn 点名（vitest 下 import.meta.env.DEV 为 true）。
 */
describe('金额格式化小数分 warn', () => {
  afterEach(() => vi.restoreAllMocks());

  it('整数分不 warn，展示不变', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    expect(yuanText(1050)).toBe('¥10.50');
    expect(centsToYuanNumber(1050)).toBe(10.5);
    expect(centsToYuanFixed(1050)).toBe('10.50');
    expect(warn).not.toHaveBeenCalled();
  });

  it('小数分仍截断展示，但 dev warn 点名函数与原值', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    expect(yuanText(1050.9)).toBe('¥10.50');
    expect(centsToYuanFixed(-1050.9)).toBe('-10.50');
    const messages = warn.mock.calls.map((c) => String(c[0]));
    expect(messages.some((m) => m.includes('[yuanText]') && m.includes('1050.9'))).toBe(true);
    expect(messages.some((m) => m.includes('[centsToYuanFixed]'))).toBe(true);
  });
});

/**
 * 覆盖价浮点边界：回填（分→元数值）与写回（元→分）必须互逆且在边界归一到整数分。
 * 旧实现 `Math.trunc(cents)/100` 把浮点残留 299.999999 分回填成 2.99 元（少 1 分）；
 * 旧 `yuanToCents` 经 toFixed(2) 把 2.675 元落成 267 分（应四舍五入 268 分）。
 */
describe('覆盖价元/分转换浮点边界', () => {
  it('回填先四舍五入到分，不截断浮点残留', () => {
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    expect(centsToYuanNumber(299.999999)).toBe(3);
    expect(centsToYuanNumber(29)).toBe(0.29);
    expect(centsToYuanNumber(299)).toBe(2.99);
    warn.mockRestore();
  });

  it('整数分回填再写回恒等（覆盖价不漂移）', () => {
    for (const cents of [1, 10, 29, 199, 299, 300, 1050, 999999]) {
      expect(yuanToCents(centsToYuanNumber(cents))).toBe(cents);
    }
  });

  it('元→分按十进制四舍五入到分（半分进位）', () => {
    expect(yuanToCents('2.675')).toBe(268);
    expect(yuanToCents(2.675)).toBe(268);
    expect(yuanToCents('1.005')).toBe(101);
    expect(yuanToCents('0.29')).toBe(29);
    expect(yuanToCents(2.99999999)).toBe(300);
    expect(yuanToCents('.5')).toBe(50);
    expect(yuanToCents('-2.675')).toBe(-268);
    expect(yuanToCents('1e3')).toBeNull();
  });
});
