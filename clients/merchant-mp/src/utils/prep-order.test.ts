import { describe, expect, it } from 'vitest';
import {
  batchLockTargets,
  prepOrderGeneratedMs,
  prepOrderStatusLabel,
  prepTaskStatusLabel,
  prunePickedPrepIds,
  sortByGeneratedAt,
  sortByGeneratedTime,
  taskTimeMs
} from './prep-order';

const A = { deviceId: 'EG-A', lastTaskAt: '2026-10-30T01:00:00Z' };
const B = { deviceId: 'EG-B', lastTaskAt: '2026-10-29T01:00:00Z' };
const C = { deviceId: 'EG-C', lastTaskAt: '2026-10-30T09:30:00Z' };

describe('sortByGeneratedTime', () => {
  it('倒序=最新在前', () => {
    expect(sortByGeneratedTime([B, A, C], 'desc').map((g) => g.deviceId)).toEqual([
      'EG-C',
      'EG-A',
      'EG-B'
    ]);
  });

  it('正序=最早在前', () => {
    expect(sortByGeneratedTime([C, A, B], 'asc').map((g) => g.deviceId)).toEqual([
      'EG-B',
      'EG-A',
      'EG-C'
    ]);
  });

  it('时间相同按编码兜底，两个方向都稳定', () => {
    const same = [
      { deviceId: 'EG-Z', lastTaskAt: '2026-10-30T01:00:00Z' },
      { deviceId: 'EG-Y', lastTaskAt: '2026-10-30T01:00:00Z' }
    ];
    expect(sortByGeneratedTime(same, 'desc').map((g) => g.deviceId)).toEqual(['EG-Y', 'EG-Z']);
    expect(sortByGeneratedTime(same, 'asc').map((g) => g.deviceId)).toEqual(['EG-Y', 'EG-Z']);
  });

  it('后端没带时间按 0 处理，不抛异常', () => {
    expect(taskTimeMs({ deviceId: 'EG-X' })).toBe(0);
    expect(taskTimeMs({ deviceId: 'EG-X', lastTaskAt: '不是时间' })).toBe(0);
    expect(sortByGeneratedTime([{ deviceId: 'EG-X' }, A], 'desc').map((g) => g.deviceId)).toEqual([
      'EG-A',
      'EG-X'
    ]);
  });

  it('不修改传入数组', () => {
    const input = [B, A];
    sortByGeneratedTime(input, 'desc');
    expect(input.map((g) => g.deviceId)).toEqual(['EG-B', 'EG-A']);
  });
});

describe('sortByGeneratedAt（备货单卡片，按单据生成时间）', () => {
  const older = { deviceId: 'EG-A', generatedAt: '2026-12-15T06:58:00Z' };
  const newer = { deviceId: 'EG-A', generatedAt: '2026-12-15T07:04:00Z' };
  const middle = { deviceId: 'EG-B', generatedAt: '2026-12-15T07:00:00Z' };

  it('倒序=最新在前、正序=最早在前（同柜多张单也按单据时间分列）', () => {
    expect(sortByGeneratedAt([older, middle, newer], 'desc').map(prepOrderGeneratedMs)).toEqual([
      prepOrderGeneratedMs(newer),
      prepOrderGeneratedMs(middle),
      prepOrderGeneratedMs(older)
    ]);
    expect(sortByGeneratedAt([newer, middle, older], 'asc').map(prepOrderGeneratedMs)).toEqual([
      prepOrderGeneratedMs(older),
      prepOrderGeneratedMs(middle),
      prepOrderGeneratedMs(newer)
    ]);
  });

  it('时间相同按柜机编码兜底；两个方向都稳定', () => {
    const same = [
      { deviceId: 'EG-Z', generatedAt: '2026-12-15T07:00:00Z' },
      { deviceId: 'EG-Y', generatedAt: '2026-12-15T07:00:00Z' }
    ];
    expect(sortByGeneratedAt(same, 'desc').map((o) => o.deviceId)).toEqual(['EG-Y', 'EG-Z']);
    expect(sortByGeneratedAt(same, 'asc').map((o) => o.deviceId)).toEqual(['EG-Y', 'EG-Z']);
  });

  it('没带时间按 0 处理，不抛异常', () => {
    expect(prepOrderGeneratedMs({ deviceId: 'EG-X' })).toBe(0);
    expect(prepOrderGeneratedMs({ deviceId: 'EG-X', generatedAt: '不是时间' })).toBe(0);
    expect(
      sortByGeneratedAt([{ deviceId: 'EG-X' }, middle], 'desc').map((o) => o.deviceId)
    ).toEqual(['EG-B', 'EG-X']);
  });

  it('不修改传入数组', () => {
    const input = [older, newer];
    sortByGeneratedAt(input, 'desc');
    expect(input).toEqual([older, newer]);
  });
});

describe('prunePickedPrepIds / batchLockTargets（旧勾选裁剪）', () => {
  const orders = [
    { prepOrderId: 1, deviceId: 'D1', deviceName: '一号柜', status: 'DRAFT' },
    { prepOrderId: 2, deviceId: 'D2', deviceName: '二号柜', status: 'LOCKED' },
    { prepOrderId: 3, deviceId: 'D3', deviceName: '三号柜', status: 'DRAFT' }
  ];
  it('只保留当前仍为 DRAFT 的勾选，去重', () => {
    expect(prunePickedPrepIds([1, 2, 3, 3, 99], orders)).toEqual([1, 3]);
    expect(prunePickedPrepIds([1], [])).toEqual([]);
  });
  it('提交校验列出目标柜与失效 id', () => {
    const r = batchLockTargets([3, 2], orders);
    expect(r.targets.map((o) => o.deviceName)).toEqual(['三号柜']);
    expect(r.staleIds).toEqual([2]);
  });
  it('未知状态不冒充待锁定/待开始', () => {
    expect(prepOrderStatusLabel('DRAFT')).toBe('待锁定');
    expect(prepOrderStatusLabel('WEIRD')).toBe('状态待确认');
    expect(prepOrderStatusLabel(undefined)).toBe('状态待确认');
    expect(prepTaskStatusLabel('PENDING')).toBe('待开始');
    expect(prepTaskStatusLabel('WEIRD')).toBe('状态待确认');
  });
});
