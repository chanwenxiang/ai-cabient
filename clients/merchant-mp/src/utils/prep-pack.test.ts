import { describe, expect, it } from 'vitest';
import { prepPackText, prepPackUnitsText, prepQtyText } from './prep-pack';

describe('prepPackText', () => {
  it('整件 + 拆零', () => {
    expect(prepPackText({ cases: 2, remainUnits: 3, unit: '罐' })).toBe('2 件 + 3 罐');
  });

  it('只有整件时不输出 0 单位', () => {
    expect(prepPackText({ cases: 1, remainUnits: 0, unit: '罐' })).toBe('1 件');
  });

  it('只有拆零时不输出 0 件', () => {
    expect(prepPackText({ cases: 0, remainUnits: 6, unit: '罐' })).toBe('6 罐');
  });

  it('全 0 回落 0 单位而不是空白', () => {
    expect(prepPackText({ cases: 0, remainUnits: 0, unit: '罐' })).toBe('0 罐');
  });

  it('缺字段按 0 处理，单位缺省为支', () => {
    expect(prepPackText({})).toBe('0 支');
  });
});

describe('prepPackUnitsText', () => {
  it('24罐/件 下 30 罐 = 1 件 + 6 罐', () => {
    expect(prepPackUnitsText(30, 24, '罐')).toBe('1 件 + 6 罐');
  });

  it('刚好整件不输出 0 单位', () => {
    expect(prepPackUnitsText(48, 24, '罐')).toBe('2 件');
  });

  it('未达整件返回空串（调用方只显示原数量）', () => {
    expect(prepPackUnitsText(6, 24, '罐')).toBe('');
  });

  it('件装数<=1（无箱规）返回空串', () => {
    expect(prepPackUnitsText(30, 1, '罐')).toBe('');
    expect(prepPackUnitsText(30, 0, '罐')).toBe('');
  });

  it('缺字段按 0/无箱规处理', () => {
    expect(prepPackUnitsText(undefined, 24, '罐')).toBe('');
    expect(prepPackUnitsText(30, undefined, '罐')).toBe('');
  });
});

describe('prepQtyText', () => {
  it('有整件换算时带括号', () => {
    expect(prepQtyText(30, 24, '罐')).toBe('30罐（1 件 + 6 罐）');
  });

  it('未达整件/无箱规只显示原数量', () => {
    expect(prepQtyText(6, 24, '罐')).toBe('6罐');
    expect(prepQtyText(30, 1, '罐')).toBe('30罐');
  });

  it('单位缺省为支', () => {
    expect(prepQtyText(24, 24)).toBe('24支（1 件）');
  });
});
