import { describe, expect, it } from 'vitest';
import { isClaimLocked, releaseClaimLock, tryAcquireClaimLock } from './campaign-claim-lock';

describe('campaign-claim-lock 跨券连点', () => {
  it('A 在途时点 B 不冲掉 A 的锁，A 完成不解锁 B', () => {
    const locks = new Set<number>();
    expect(tryAcquireClaimLock(locks, 1)).toBe(true);
    expect(tryAcquireClaimLock(locks, 1)).toBe(false);
    expect(tryAcquireClaimLock(locks, 2)).toBe(true);
    releaseClaimLock(locks, 1);
    expect(isClaimLocked(locks, 1)).toBe(false);
    // B 仍在途：再点 B 必须被拦（旧单槽锁此处会双发）
    expect(isClaimLocked(locks, 2)).toBe(true);
    expect(tryAcquireClaimLock(locks, 2)).toBe(false);
    releaseClaimLock(locks, 2);
    expect(tryAcquireClaimLock(locks, 2)).toBe(true);
  });

  it('无效 id 不上锁', () => {
    const locks = new Set<number>();
    expect(tryAcquireClaimLock(locks, 0)).toBe(false);
    expect(locks.size).toBe(0);
  });
});
