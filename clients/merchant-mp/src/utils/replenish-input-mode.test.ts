import { describe, expect, it } from 'vitest';
import {
  inputToAddQty,
  lineInputSemantics,
  parseReplenishInputMode,
  qtyInputDisplayValue,
  replenishModeHint
} from './replenish-input-mode';

describe('parseReplenishInputMode', () => {
  it('只认两个合法枚举', () => {
    expect(parseReplenishInputMode('ADD_QTY')).toBe('ADD_QTY');
    expect(parseReplenishInputMode('AFTER_QTY')).toBe('AFTER_QTY');
  });

  it('缺失/非法/空串一律 UNKNOWN，不静默回落 ADD_QTY', () => {
    for (const raw of [undefined, null, '', 'add_qty', 'AFTER', 0, {}]) {
      expect(parseReplenishInputMode(raw)).toBe('UNKNOWN');
    }
  });
});

describe('lineInputSemantics', () => {
  it('配置未知时补货行 BLOCKED，下架行不受影响', () => {
    expect(lineInputSemantics({ mode: 'UNKNOWN', pullOff: false, onShelfQty: 3 })).toEqual({
      kind: 'BLOCKED',
      reason: 'MODE_UNKNOWN'
    });
    expect(lineInputSemantics({ mode: 'UNKNOWN', pullOff: true, onShelfQty: null })).toEqual({
      kind: 'ADD'
    });
  });

  it('AFTER_QTY 无可信在架量时 BLOCKED，不按补充量凑合', () => {
    expect(lineInputSemantics({ mode: 'AFTER_QTY', pullOff: false, onShelfQty: null })).toEqual({
      kind: 'BLOCKED',
      reason: 'ON_SHELF_UNKNOWN'
    });
  });

  it('AFTER_QTY 首铺在架 0 可录，展示=补后总量', () => {
    const sem = lineInputSemantics({ mode: 'AFTER_QTY', pullOff: false, onShelfQty: 0 });
    expect(sem).toEqual({ kind: 'AFTER', onShelfQty: 0 });
    expect(qtyInputDisplayValue(sem, 5)).toBe(5);
    expect(inputToAddQty(sem, 5)).toBe(5);
  });
});

describe('inputToAddQty / qtyInputDisplayValue', () => {
  it('AFTER：展示补后总量，输入换算补充量，少于在架拒绝', () => {
    const sem = lineInputSemantics({ mode: 'AFTER_QTY', pullOff: false, onShelfQty: 8 });
    expect(qtyInputDisplayValue(sem, 4)).toBe(12);
    expect(inputToAddQty(sem, 12)).toBe(4);
    expect(inputToAddQty(sem, 8)).toBe(0);
    expect(inputToAddQty(sem, 7)).toBeNull();
  });

  it('ADD：原样；BLOCKED/非法一律 null', () => {
    const add = lineInputSemantics({ mode: 'ADD_QTY', pullOff: false, onShelfQty: null });
    expect(inputToAddQty(add, 6)).toBe(6);
    const blocked = lineInputSemantics({ mode: 'UNKNOWN', pullOff: false, onShelfQty: 1 });
    expect(inputToAddQty(blocked, 6)).toBeNull();
    expect(inputToAddQty(add, -1)).toBeNull();
  });
});

describe('replenishModeHint', () => {
  it('文案与语义一致，未知时明示暂停', () => {
    expect(replenishModeHint('ADD_QTY', false)).toContain('本次补充量');
    expect(replenishModeHint('AFTER_QTY', false)).toContain('补后总量');
    expect(replenishModeHint('UNKNOWN', false)).toContain('已暂停');
    expect(replenishModeHint('UNKNOWN', true)).toContain('本次下架量');
  });
});
