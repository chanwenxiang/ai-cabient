import { afterEach, describe, expect, it, vi } from 'vitest';
import { centsToYuanFixed, centsToYuanNumber, yuanText } from '@/utils/display';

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
