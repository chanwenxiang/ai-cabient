/**
 * 筛选条件记忆（第四轮 B2/B15）：退出页面再回来不重置筛选。
 *
 * 只存非敏感的 UI 筛选（柜机 id / 状态 / 关键词），走 uni 本地存储；
 * 读写全程 try/catch 兜底——存储不可用时退化为「不记忆」，绝不阻断页面。
 * 深链参数（onLoad query）优先级高于记忆，由各页面自行决定覆盖顺序。
 */

export function parseFilterMemory<T extends Record<string, string>>(raw: unknown): Partial<T> {
  if (!raw || typeof raw !== 'object') return {};
  const out: Record<string, string> = {};
  for (const [key, value] of Object.entries(raw as Record<string, unknown>)) {
    if (typeof value === 'string') out[key] = value;
  }
  return out as Partial<T>;
}

/**
 * 按账号隔离（与 org-filter/preferred-device 同口径）：筛选里含柜机 id/关键词，
 * 共用手机换账号后不得把上一账号的筛选带进新账号（列表被藏空/关键词残留）。
 * 有 userId 时旧版无账号键一律作废删除；未登录不读不写。
 */
function scopedKey(storageKey: string): string {
  try {
    const uid = String(uni.getStorageSync('merchant_user_id') || '').trim();
    if (!uid) return '';
    uni.removeStorageSync(storageKey);
    return `${storageKey}:${uid}`;
  } catch {
    return '';
  }
}

export function readFilterMemory<T extends Record<string, string>>(storageKey: string): Partial<T> {
  try {
    const key = scopedKey(storageKey);
    if (!key) return {};
    return parseFilterMemory<T>(uni.getStorageSync(key));
  } catch {
    return {};
  }
}

export function writeFilterMemory(storageKey: string, value: Record<string, string>): void {
  try {
    const key = scopedKey(storageKey);
    if (key) uni.setStorageSync(key, value);
  } catch {
    /* 存储不可用：不记忆即可 */
  }
}

export function clearFilterMemory(storageKey: string): void {
  try {
    const key = scopedKey(storageKey);
    if (key) uni.removeStorageSync(key);
  } catch {
    /* 同上 */
  }
}
