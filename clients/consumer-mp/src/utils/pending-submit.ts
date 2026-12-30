/**
 * 通用提交幂等键（V672 争议补充/故障报修）：键+意图指纹落 uni 本地存储，
 * 传输未知/杀进程后同指纹重试复用同键走后端回放，成功/业务拒绝清键；
 * 指纹变化是新意图生成新键。storageKey 由调用方拼好（争议按 ticketId）。
 * 落盘失败返回 null，调用方必须中止提交（fail-closed，不得退回内存键）。
 */
export interface PendingSubmitAttempt {
  key: string;
  fingerprint: string;
}

export function parsePendingSubmitAttempt(raw: unknown): PendingSubmitAttempt | null {
  if (raw == null || raw === '') return null;
  let value: unknown = raw;
  if (typeof raw === 'string') {
    try {
      value = JSON.parse(raw);
    } catch {
      return null;
    }
  }
  if (!value || typeof value !== 'object') return null;
  const r = value as Record<string, unknown>;
  const key = typeof r.key === 'string' ? r.key.trim() : '';
  const fingerprint = typeof r.fingerprint === 'string' ? r.fingerprint : '';
  if (!key || key.length > 64 || !fingerprint) return null;
  return { key, fingerprint };
}

export function newSubmitIdempotencyKey(prefix: string): string {
  const rand = () => Math.random().toString(36).slice(2, 10);
  return `${prefix}-${Date.now().toString(36)}-${rand()}${rand()}`.slice(0, 64);
}

function readRaw(storageKey: string): unknown {
  try {
    return uni.getStorageSync(storageKey) ?? null;
  } catch {
    return null;
  }
}

/** 同指纹复用已落盘键；否则生成新键落盘。null=落盘失败，调用方中止提交。 */
export function resolvePendingSubmitKey(
  storageKey: string,
  fingerprint: string,
  prefix: string
): string | null {
  if (!storageKey || !fingerprint) return null;
  const existing = parsePendingSubmitAttempt(readRaw(storageKey));
  if (existing && existing.fingerprint === fingerprint) return existing.key;
  const attempt: PendingSubmitAttempt = {
    key: newSubmitIdempotencyKey(prefix),
    fingerprint
  };
  try {
    const text = JSON.stringify(attempt);
    uni.setStorageSync(storageKey, text);
    // 回读校验：存储层静默丢弃/截断时不得假报落盘成功
    return uni.getStorageSync(storageKey) === text ? attempt.key : null;
  } catch {
    return null;
  }
}

/** 只清属于本键的记录，避免误清随后发起的另一笔意图。 */
export function clearPendingSubmitAttempt(storageKey: string, key?: string): void {
  if (!storageKey) return;
  if (key) {
    const existing = parsePendingSubmitAttempt(readRaw(storageKey));
    if (!existing || existing.key !== key) return;
  }
  try {
    uni.removeStorageSync(storageKey);
  } catch {
    /* 清键失败时旧键仍在，下次同指纹重试走后端回放，不产生新意图 */
  }
}
