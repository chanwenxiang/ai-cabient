import { secureRandomToken } from '@/utils/secure-id';

/**
 * 积分兑换的客户端幂等键（2026-12-10 审查 P2）。
 *
 * 背景：兑换接口原先只发 `itemId`，服务端无幂等键、无唯一约束 —— 「响应丢失 → 用户看到失败
 * → 再点一次」会**重复扣积分 + 重复发券**。修法是客户端带 `idempotencyKey`、服务端按
 * `(userId, itemId, key)` 去重（复用 `user_coupon.source_ref` 幂等发券口径）。
 *
 * 🔴 关键在于「同一个意图必须复用同一个键」：用户点「立即兑换」后看到失败再点一次，
 * 是**同一次意图的重试**，不是新意图。所以键按 `itemId` 落盘，直到**兑换成功**才清：
 *  - 服务端只在成功时记录该键 ⇒ 失败后复用同一个键是安全的（服务端没记录，等于新请求）；
 *  - 成功后清键 ⇒ 同一兑换项的**下一次**兑换才是新意图（库存允许时可以再兑）。
 *
 * 存储有界（与 `order-detail.vue` 的按行退款幂等键同族）：只保留最近
 * {@link REDEEM_INDEX_MAX} 个兑换项的键，超出按最早写入淘汰；首次访问顺手扫掉历史孤儿键。
 *
 * 键长度固定 32（`secureRandomToken(16)` 的 hex）：服务端要求 8–32，且拼上
 * `REDEEM:<itemId>:` 前缀后仍须落在 `user_coupon.source_ref VARCHAR(64)` 内。
 */
const KEY_PREFIX = 'points_redeem_request:';
const INDEX_KEY = 'points_redeem_request__index';
const REDEEM_INDEX_MAX = 20;
const KEY_BYTES = 16; // 32 hex 字符

function storageKey(itemId: string) {
  return `${KEY_PREFIX}${itemId}`;
}

function readIndex(): string[] {
  try {
    const raw = uni.getStorageSync(INDEX_KEY);
    return Array.isArray(raw) ? raw.filter((v): v is string => typeof v === 'string' && !!v) : [];
  } catch {
    return [];
  }
}

function writeIndex(list: string[]) {
  try {
    uni.setStorageSync(INDEX_KEY, list);
  } catch {
    /* 索引写失败不影响主流程：最坏是键不被淘汰 */
  }
}

/**
 * 扫掉「不在索引里」的遗留键。
 *
 * 🔴 keep 必须是**已含本次新增项**的索引：否则会把刚刚写进 storage 的那个键当孤儿删掉
 * （首次实现踩过：先写键再按旧索引清扫 ⇒ 第二次取键拿不到同一个键，幂等失效）。
 */
function sweepOrphans(index: string[]) {
  try {
    const keys = (uni.getStorageInfoSync?.()?.keys || []) as string[];
    const keep = new Set(index);
    for (const key of keys) {
      if (!key.startsWith(KEY_PREFIX)) continue;
      const id = key.slice(KEY_PREFIX.length);
      if (!keep.has(id)) uni.removeStorageSync(key);
    }
  } catch {
    /* 读不到存储信息就跳过：只影响清理，不影响幂等语义 */
  }
}

function trackKey(itemId: string) {
  const index = readIndex();
  const next = [...index.filter((id) => id !== itemId), itemId];
  // 先把本次项放进 keep 再清扫：刚写入的键不能被当孤儿删掉。
  // 🔴 2026-12-12：索引读不到/为空时**不清扫**——readIndex() 读失败返回 []，
  // 此时清扫会把全部在途键当孤儿删掉 ⇒ 用户重试换新键 ⇒ 服务端幂等失效（重复扣积分发券）。
  if (index.length > 0) sweepOrphans(next);
  while (next.length > REDEEM_INDEX_MAX) {
    const evicted = next.shift();
    if (evicted) {
      try {
        uni.removeStorageSync(storageKey(evicted));
      } catch {
        /* ignore */
      }
    }
  }
  writeIndex(next);
}

/**
 * 命中已有键时把该项补进索引（**不做孤儿清扫**）。
 *
 * 2026-12-11 审阅 P3：原实现命中即 return、不维护索引；而 `sweepOrphans` 会删掉「不在索引里」
 * 的键。一旦索引写失败/部分丢失，一个仍在途的意图键会在**别的兑换项**新建键时被清扫掉
 * ⇒ 用户重试拿到新键 ⇒ 服务端幂等失效 ⇒ 重复扣积分发券（资损）。
 * 这里只追加、不清扫：索引读失败时也绝不会把其他在途键当孤儿删掉。
 */
function ensureIndexed(itemId: string) {
  const index = readIndex();
  if (index.includes(itemId)) return;
  const next = [...index, itemId];
  while (next.length > REDEEM_INDEX_MAX) {
    const evicted = next.shift();
    if (evicted) {
      try {
        uni.removeStorageSync(storageKey(evicted));
      } catch {
        /* ignore */
      }
    }
  }
  writeIndex(next);
}

/**
 * 取该兑换项**当前意图**的幂等键：已有则复用，没有（或长度不合法）则新建并落盘。
 * 同一意图的多次调用返回同一个键。
 */
export function ensureRedeemIdempotencyKey(itemId: number | string): string {
  const id = String(itemId);
  try {
    const saved = uni.getStorageSync(storageKey(id));
    if (typeof saved === 'string' && saved.length >= 8 && saved.length <= 32) {
      // 命中也补写索引：避免索引缺失时被 sweepOrphans 当孤儿删掉（见 ensureIndexed 注释）
      ensureIndexed(id);
      return saved;
    }
  } catch {
    /* 读失败按新建处理 */
  }
  const created = secureRandomToken(KEY_BYTES);
  try {
    uni.setStorageSync(storageKey(id), created);
  } catch {
    /* 写失败仍返回本次键：本次请求内仍然幂等，只是重试拿不到同一个键 */
  }
  trackKey(id);
  return created;
}

/** 兑换成功后清键：同一兑换项的下一次兑换是新意图。 */
export function clearRedeemIdempotencyKey(itemId: number | string): void {
  const id = String(itemId);
  try {
    uni.removeStorageSync(storageKey(id));
  } catch {
    /* ignore */
  }
  writeIndex(readIndex().filter((v) => v !== id));
}
