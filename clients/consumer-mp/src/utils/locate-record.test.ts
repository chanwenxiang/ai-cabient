import { describe, expect, it } from 'vitest';
import { parseLocateId } from './locate-record';

describe('parseLocateId', () => {
  it('正整数 id 正常解析', () => {
    expect(parseLocateId('12')).toBe(12);
    expect(parseLocateId(3)).toBe(3);
    expect(parseLocateId(' 7 ')).toBe(7);
  });

  it('非法/缺失返回 0（无定位，不藏列表）', () => {
    expect(parseLocateId(undefined)).toBe(0);
    expect(parseLocateId('')).toBe(0);
    expect(parseLocateId('abc')).toBe(0);
    expect(parseLocateId('-1')).toBe(0);
    expect(parseLocateId('1.5')).toBe(0);
  });
});
