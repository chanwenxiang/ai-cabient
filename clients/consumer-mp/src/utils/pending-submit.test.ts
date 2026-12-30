import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  clearPendingSubmitAttempt,
  parsePendingSubmitAttempt,
  resolvePendingSubmitKey
} from './pending-submit';

/** V672 争议补充/故障报修幂等键：同指纹复用、异指纹新键、成功清键。 */
const store = new Map<string, unknown>();

beforeEach(() => {
  store.clear();
  vi.stubGlobal('uni', {
    getStorageSync: (k: string) => store.get(k) ?? '',
    setStorageSync: (k: string, v: unknown) => store.set(k, v),
    removeStorageSync: (k: string) => store.delete(k)
  });
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('pending submit attempt', () => {
  it('同指纹重试复用同键（杀进程重进）', () => {
    const first = resolvePendingSubmitKey('consumer_pending_fault_report', 'fp-a', 'fault-report');
    expect(first).toBeTruthy();
    expect(resolvePendingSubmitKey('consumer_pending_fault_report', 'fp-a', 'fault-report')).toBe(
      first
    );
  });

  it('异指纹生成新键', () => {
    const first = resolvePendingSubmitKey(
      'consumer_pending_dispute_supplement:DT-1',
      'fp-a',
      'dispute-supplement'
    );
    const second = resolvePendingSubmitKey(
      'consumer_pending_dispute_supplement:DT-1',
      'fp-b',
      'dispute-supplement'
    );
    expect(second).toBeTruthy();
    expect(second).not.toBe(first);
  });

  it('成功清键后同指纹是新意图；只清本键', () => {
    const first = resolvePendingSubmitKey('consumer_pending_fault_report', 'fp-a', 'fault-report');
    clearPendingSubmitAttempt('consumer_pending_fault_report', 'other-key');
    expect(resolvePendingSubmitKey('consumer_pending_fault_report', 'fp-a', 'fault-report')).toBe(
      first
    );
    clearPendingSubmitAttempt('consumer_pending_fault_report', first || undefined);
    expect(
      resolvePendingSubmitKey('consumer_pending_fault_report', 'fp-a', 'fault-report')
    ).not.toBe(first);
  });

  it('旧指纹字符串/损坏记录不误认作键', () => {
    expect(parsePendingSubmitAttempt('{"deviceId":"EG-1"}')).toBeNull();
    expect(parsePendingSubmitAttempt('not-json')).toBeNull();
    expect(parsePendingSubmitAttempt({ key: 'k', fingerprint: 'fp' })).toEqual({
      key: 'k',
      fingerprint: 'fp'
    });
  });
});
