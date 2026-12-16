import { describe, expect, it } from 'vitest';
import { packQtyText, packUnitsText } from './pack-qty';

describe('packUnitsText', () => {
  it('24罐/件 下 30 罐 = 1 件 + 6 罐', () => {
    expect(packUnitsText(30, 24, '罐')).toBe('1 件 + 6 罐');
  });

  it('刚好整件不输出 0 单位', () => {
    expect(packUnitsText(48, 24, '罐')).toBe('2 件');
  });

  it('未达整件返回空串', () => {
    expect(packUnitsText(6, 24, '罐')).toBe('');
  });

  it('件装数<=1 返回空串', () => {
    expect(packUnitsText(30, 1, '罐')).toBe('');
    expect(packUnitsText(30, 0, '罐')).toBe('');
  });
});

describe('packQtyText', () => {
  it('有整件换算时带括号', () => {
    expect(packQtyText(30, 24, '罐')).toBe('30 罐（1 件 + 6 罐）');
  });

  it('未达整件/无箱规只显示原数量', () => {
    expect(packQtyText(6, 24, '罐')).toBe('6 罐');
    expect(packQtyText(30, 1, '罐')).toBe('30 罐');
  });

  it('单位缺省为件', () => {
    expect(packQtyText(24, 24)).toBe('24 件（1 件）');
  });
});
