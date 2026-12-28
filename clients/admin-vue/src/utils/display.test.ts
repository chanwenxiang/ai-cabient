import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  centsToYuanCsv,
  centsToYuanFixed,
  centsToYuanInput,
  centsToYuanNumber,
  durationMsText,
  yuanText,
  yuanToCents
} from '@/utils/display';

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

  it('覆盖价字符串回填：1 分恒为 0.01，不露浮点长尾', () => {
    // 实测缺陷：数值型 model 把 1 分显示成 0.009999999776482582（float32 的 0.01）
    expect(centsToYuanInput(1)).toBe('0.01');
    expect(centsToYuanInput(10)).toBe('0.10');
    expect(centsToYuanInput(29)).toBe('0.29');
    expect(centsToYuanInput(299)).toBe('2.99');
    expect(centsToYuanInput(300)).toBe('3.00');
    expect(centsToYuanInput(null)).toBe('');
    expect(centsToYuanInput(undefined)).toBe('');
    expect(centsToYuanInput('')).toBe('');
    // 上游浮点残留分先归一到整数分再回填
    const warn = vi.spyOn(console, 'warn').mockImplementation(() => {});
    expect(centsToYuanInput(299.999999)).toBe('3.00');
    warn.mockRestore();
    // 字符串回填再写回恒等，且浮点长尾文本写回也归一到 1 分
    for (const cents of [1, 10, 29, 199, 299, 300, 1050, 999999]) {
      expect(yuanToCents(centsToYuanInput(cents))).toBe(cents);
    }
    expect(yuanToCents('0.009999999776482582')).toBe(1);
    expect(yuanToCents('0.01')).toBe(1);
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

/**
 * 购物/识别时长展示：识别时长口径为关门→识别结果落库（后端 recognitionDurationMs），
 * 无结果后端给 null。旧本地格式化有 119.6s→「1m60s」进位 bug，且迟到识别显裸分钟数。
 */
describe('durationMsText 时长展示', () => {
  it('正常秒级与分钟级', () => {
    expect(durationMsText(0)).toBe('0ms');
    expect(durationMsText(850)).toBe('850ms');
    expect(durationMsText(15_600)).toBe('15.6s');
    expect(durationMsText(90_000)).toBe('1m30s');
  });

  it('进位归一，不出现 60s/60.0s', () => {
    expect(durationMsText(59_960)).toBe('1m0s');
    expect(durationMsText(119_600)).toBe('2m0s');
    expect(durationMsText(999.6)).toBe('1.0s');
  });

  it('迟到识别大值用 h/d 呈现', () => {
    expect(durationMsText(26.5 * 3600_000)).toBe('1d2h');
    expect(durationMsText(1608 * 60_000 + 33_000)).toBe('1d2h');
    expect(durationMsText(2 * 3600_000 + 5 * 60_000)).toBe('2h5m');
  });

  it('缺失/负值返回空串显暂无，不钳成 0', () => {
    expect(durationMsText(null)).toBe('');
    expect(durationMsText(undefined)).toBe('');
    expect(durationMsText(-1000)).toBe('');
    expect(durationMsText(Number.NaN)).toBe('');
  });
});

/** 财务假 0：字段缺失=未统计/CSV 空串，真实 0 仍 ¥0.00 / 0.00。 */
describe('金额缺失不假 0', () => {
  it('yuanText 缺失显未统计、真实 0 显 ¥0.00', () => {
    expect(yuanText(undefined)).toBe('未统计');
    expect(yuanText(null)).toBe('未统计');
    expect(yuanText('')).toBe('未统计');
    expect(yuanText(Number.NaN)).toBe('未统计');
    expect(yuanText(0)).toBe('¥0.00');
    expect(yuanText(-150)).toBe('-¥1.50');
  });

  it('CSV 金额缺失导空串、真实 0 导 0.00', () => {
    expect(centsToYuanCsv(undefined)).toBe('');
    expect(centsToYuanCsv(null)).toBe('');
    expect(centsToYuanCsv('')).toBe('');
    expect(centsToYuanCsv(Number.NaN)).toBe('');
    expect(centsToYuanCsv(0)).toBe('0.00');
    expect(centsToYuanCsv(1050)).toBe('10.50');
    expect(centsToYuanFixed(undefined)).toBe('');
    expect(centsToYuanFixed(null)).toBe('');
    expect(centsToYuanFixed(0)).toBe('0.00');
  });
});
