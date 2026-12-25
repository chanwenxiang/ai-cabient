import { describe, expect, it } from 'vitest';
import { parseFilterMemory } from './filter-memory';

describe('parseFilterMemory（B2/B15 筛选记忆）', () => {
  it('只保留字符串字段', () => {
    expect(parseFilterMemory({ deviceId: 'CAB-1', keyword: '可乐', n: 3, ok: true })).toEqual({
      deviceId: 'CAB-1',
      keyword: '可乐'
    });
  });

  it('脏数据回空对象', () => {
    expect(parseFilterMemory(null)).toEqual({});
    expect(parseFilterMemory('x')).toEqual({});
    expect(parseFilterMemory(undefined)).toEqual({});
  });
});
