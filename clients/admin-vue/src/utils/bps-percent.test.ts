import { describe, expect, it } from 'vitest';
import { bpsText, bpsToPercentNumber, percentToBps } from './display';

describe('bps 百分比单源换算', () => {
  it('125bps 显示 1.25% 不丢精度', () => {
    expect(bpsText(125)).toBe('1.25%');
    expect(bpsToPercentNumber(125)).toBe(1.25);
  });

  it('百分数写回整数 bps 与回填互逆到 1bp', () => {
    expect(percentToBps(1.25)).toBe(125);
    expect(percentToBps(bpsToPercentNumber(333))).toBe(333);
  });

  it('非法值不伪装成真实比率', () => {
    expect(bpsText(null)).toBe('未统计');
    expect(bpsToPercentNumber('x')).toBe(0);
    expect(percentToBps(undefined)).toBe(0);
  });
});
