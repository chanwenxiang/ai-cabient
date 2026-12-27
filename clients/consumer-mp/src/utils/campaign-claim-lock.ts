/**
 * 领券防连点锁：按活动 id 分别上锁。
 * 单槽 claimingId 会被跨券连点冲掉：点 A 后点 B 覆盖锁，A 的 finally
 * 无条件解锁又把 B 的锁解掉，再点 B 即双发领券请求。
 * 释放只释放自己的 id，互不影响。
 */
export function tryAcquireClaimLock(locks: Set<number>, id: number): boolean {
  if (!id || locks.has(id)) return false;
  locks.add(id);
  return true;
}

export function releaseClaimLock(locks: Set<number>, id: number): void {
  locks.delete(id);
}

export function isClaimLocked(locks: Set<number>, id: number): boolean {
  return locks.has(id);
}
