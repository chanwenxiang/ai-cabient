/**
 * 提现 / 采购提交幂等键持久化（2026-12-30 高危 19；同日复审高危 1 + 中危 39-41）。
 *
 * 原实现键只存在页面内存（WalletPage 的 let 变量、purchase 的 ref）：
 * 请求超时（服务端可能已受理）后杀进程 / 小程序被回收，键即丢失，
 * 重新进入再提交会生成新键，穿透后端去重造成第二笔提现 / 第二张采购单。
 *
 * 这里把「键 + 意图快照」按账号隔离落 uni 本地存储：
 * - 键生成后、发请求**之前**先落盘（杀进程窗口只剩落盘前的一瞬，且此时请求未发）；
 * - 重进页面恢复键与意图并保持锁定，只许原样重试（后端幂等回放）或刷新核对；
 * - 成功 / 业务性拒绝 / 终态核对后清键，下一次才是新意图；
 * - 按 merchant_user_id 拼键：共用手机换账号读不到上一账号的键（与 org-filter 同口径）；
 * - 提现再按 role 分槽（高危 1）：商户钱包与线长钱包共用单槽时，后发起的一笔
 *   会覆盖先前未决键，先前那笔杀进程后无键可恢复、重提即第二笔；
 * - 落盘失败 fail-closed（中危 39）：user_id 缺失 / 存储异常时 save 返回 false，
 *   调用方必须中止提交，不得退回内存键静默提交；
 * - TTL 到期不自动删键（中危 40）：过期只标记 stale 交页面先核终态，
 *   核对确认无此单/已终态后才由页面显式清键；损坏记录同样不自动删；
 * - 字段严格校验（中危 41）：payoutAccountId 非正整数等损坏字段整条判 corrupt，
 *   不得降级成默认账户/默认商户改变资金意图；
 * - 意图指纹不一致不得复用旧键（金额/商户/账户/供应商/仓库/行明细任一变化都是新意图，
 *   但结果未知时改意图必须先核对旧单，页面层负责拦截，这里只提供判据）。
 */

const WITHDRAW_KEY = 'merchant_pending_withdraw_attempt_v1';
const PURCHASE_KEY = 'merchant_pending_purchase_attempt_v1';
const USER_KEY = 'merchant_user_id';

/** 提现审核/打款可能跨天，键保留 30 天；超期视为陈旧意图，交页面核终态后处置。 */
export const PENDING_WITHDRAW_TTL_MS = 30 * 24 * 60 * 60 * 1000;
/** 采购单回放窗口 7 天足够覆盖超时重试与隔日重进。 */
export const PENDING_PURCHASE_TTL_MS = 7 * 24 * 60 * 60 * 1000;
/** createdAt 允许的时钟超前量；超此视为损坏记录，不当新鲜意图恢复。 */
const MAX_FUTURE_SKEW_MS = 5 * 60 * 1000;

export type PendingWithdrawRole = 'merchant' | 'line';

export interface PendingWithdrawAttempt {
  requestNo: string;
  role: PendingWithdrawRole;
  amountCents: number;
  merchantId: string;
  payoutAccountId: number | null;
  createdAt: number;
}

export interface PendingPurchaseAttempt {
  refNo: string;
  supplierId: string;
  warehouseId: string;
  /** 行明细 + 备注指纹（见 purchaseIntentFingerprint） */
  fingerprint: string;
  createdAt: number;
}

/**
 * 待恢复意图状态：none=无记录；fresh=可原样重试；stale=超 TTL（先核终态再处置，
 * 不得自动删键后当新意图重提）；corrupt=字段损坏（同样先核对，不得降级恢复）。
 */
export type PendingAttemptState<T> =
  | { kind: 'none'; attempt: null }
  | { kind: 'fresh' | 'stale'; attempt: T }
  | { kind: 'corrupt'; attempt: null };

function currentUserId(): string {
  try {
    return String(uni.getStorageSync(USER_KEY) || '').trim();
  } catch {
    return '';
  }
}

function scopedKey(base: string, slot?: string): string {
  const uid = currentUserId();
  if (!uid) return '';
  return slot ? `${base}:${slot}:${uid}` : `${base}:${uid}`;
}

function readRawByKey(key: string): unknown {
  if (!key) return null;
  try {
    const raw = uni.getStorageSync(key);
    if (typeof raw === 'string') {
      if (!raw) return null;
      try {
        return JSON.parse(raw);
      } catch {
        return { __corrupt: true };
      }
    }
    return raw ?? null;
  } catch {
    return { __corrupt: true };
  }
}

function writeRawByKey(key: string, value: unknown): boolean {
  if (!key) return false;
  try {
    const text = JSON.stringify(value);
    uni.setStorageSync(key, text);
    // 回读校验：存储层静默丢弃/截断时不得假报落盘成功
    return uni.getStorageSync(key) === text;
  } catch {
    return false;
  }
}

function removeRawByKey(key: string): void {
  if (!key) return;
  try {
    uni.removeStorageSync(key);
  } catch {
    /* 清键失败时旧键仍在，下次恢复会再核对，不产生新意图 */
  }
}

type Freshness = 'fresh' | 'stale' | 'corrupt';

function freshnessOf(createdAt: unknown, ttlMs: number, now: number): Freshness {
  const t = Number(createdAt);
  if (!Number.isFinite(t) || t <= 0) return 'corrupt';
  if (t - now > MAX_FUTURE_SKEW_MS) return 'corrupt';
  return now - t <= ttlMs ? 'fresh' : 'stale';
}

/**
 * 纯解析（供单测）：字段严格校验，任一损坏整条判 corrupt（不降级改意图）；
 * 超 TTL 判 stale 并保留 attempt 供页面核终态。role 不符判 corrupt 形态的
 * 「本槽无此意图」由调用方按槽位区分（分槽后正常不会串槽）。
 */
export function parsePendingWithdrawAttemptState(
  raw: unknown,
  role: PendingWithdrawRole,
  now = Date.now()
): PendingAttemptState<PendingWithdrawAttempt> {
  if (raw == null || raw === '') return { kind: 'none', attempt: null };
  if (typeof raw !== 'object') return { kind: 'corrupt', attempt: null };
  const r = raw as Record<string, unknown>;
  if (r.__corrupt) return { kind: 'corrupt', attempt: null };
  const requestNo = typeof r.requestNo === 'string' ? r.requestNo.trim() : '';
  const amountCents = r.amountCents;
  if (!requestNo || r.role !== role) return { kind: 'corrupt', attempt: null };
  if (typeof amountCents !== 'number' || !Number.isInteger(amountCents) || amountCents <= 0) {
    return { kind: 'corrupt', attempt: null };
  }
  // merchantId：必须是字符串（空串=单商户交后端自动解析的合法意图，
  // 多商户时页面校验保证非空）。类型不对即损坏，不得 String() 强转后
  // 落到默认商户改变资金意图。
  if (typeof r.merchantId !== 'string') return { kind: 'corrupt', attempt: null };
  const merchantId = r.merchantId.trim();
  // payoutAccountId：null=默认账户是合法意图；非 null 必须是正整数，
  // 非数字/小数/负数判损坏，绝不降级成 null（默认账户）改变收款意图。
  let payoutAccountId: number | null;
  if (r.payoutAccountId === null) {
    payoutAccountId = null;
  } else if (
    typeof r.payoutAccountId === 'number' &&
    Number.isInteger(r.payoutAccountId) &&
    r.payoutAccountId > 0
  ) {
    payoutAccountId = r.payoutAccountId;
  } else {
    return { kind: 'corrupt', attempt: null };
  }
  const freshness = freshnessOf(r.createdAt, PENDING_WITHDRAW_TTL_MS, now);
  if (freshness === 'corrupt') return { kind: 'corrupt', attempt: null };
  return {
    kind: freshness,
    attempt: {
      requestNo,
      role,
      amountCents,
      merchantId,
      payoutAccountId,
      createdAt: Number(r.createdAt)
    }
  };
}

/** 兼容旧调用：只恢复 fresh 意图；stale/corrupt 返回 null 且**不删键**。 */
export function parsePendingWithdrawAttempt(
  raw: unknown,
  role: PendingWithdrawRole,
  now = Date.now()
): PendingWithdrawAttempt | null {
  const state = parsePendingWithdrawAttemptState(raw, role, now);
  return state.kind === 'fresh' ? state.attempt : null;
}

function withdrawSlotKey(role: PendingWithdrawRole): string {
  return scopedKey(WITHDRAW_KEY, role);
}

/**
 * 读本 role 槽位；槽位为空时兼容迁移旧单槽记录：旧记录 role 与本槽一致才
 * 搬入分槽并删旧键，另一 role 的旧记录原样保留等其钱包页来迁移，绝不覆盖/删除。
 */
export function loadPendingWithdrawAttemptState(
  role: PendingWithdrawRole
): PendingAttemptState<PendingWithdrawAttempt> {
  const key = withdrawSlotKey(role);
  if (!key) return { kind: 'corrupt', attempt: null };
  const raw = readRawByKey(key);
  if (raw != null && raw !== '') return parsePendingWithdrawAttemptState(raw, role);
  const legacyKey = scopedKey(WITHDRAW_KEY);
  const legacyRaw = readRawByKey(legacyKey);
  if (legacyRaw == null || legacyRaw === '') return { kind: 'none', attempt: null };
  const legacy = parsePendingWithdrawAttemptState(legacyRaw, role);
  if (legacy.kind === 'fresh' || legacy.kind === 'stale') {
    if (writeRawByKey(key, legacy.attempt)) removeRawByKey(legacyKey);
    return legacy;
  }
  // 旧单槽是另一 role 或已损坏：本槽视为无意图，旧记录不动（另一 role 还要恢复）
  return { kind: 'none', attempt: null };
}

export function loadPendingWithdrawAttempt(
  role: PendingWithdrawRole
): PendingWithdrawAttempt | null {
  const state = loadPendingWithdrawAttemptState(role);
  return state.kind === 'fresh' ? state.attempt : null;
}

/**
 * 落盘待确认提现意图。返回 false = 未落盘（无 user_id / 存储异常 / 意图字段非法），
 * 调用方必须中止提交（fail-closed），不得退回内存键。
 */
export function savePendingWithdrawAttempt(attempt: PendingWithdrawAttempt): boolean {
  const state = parsePendingWithdrawAttemptState(attempt, attempt.role);
  if (state.kind !== 'fresh') return false;
  return writeRawByKey(withdrawSlotKey(attempt.role), state.attempt);
}

/**
 * 只清属于本键的记录，避免误清随后发起的另一笔意图。role 已知时只动本槽；
 * 未知时逐槽比对 requestNo 后清命中槽（旧单槽一并比对）。
 */
export function clearPendingWithdrawAttempt(requestNo?: string, role?: PendingWithdrawRole): void {
  const keys = role
    ? [withdrawSlotKey(role)]
    : [withdrawSlotKey('merchant'), withdrawSlotKey('line'), scopedKey(WITHDRAW_KEY)];
  for (const key of keys) {
    if (!key) continue;
    if (requestNo) {
      const stored = readRawByKey(key) as { requestNo?: unknown } | null;
      if (!stored || String(stored.requestNo || '') !== requestNo) continue;
    }
    removeRawByKey(key);
  }
}

export interface PurchaseIntentLine {
  skuId: string;
  orderedQty: number;
  unitCostCents?: number | null;
  packQty?: number | null;
}

/**
 * 采购意图指纹：行顺序无关——按 sku/数量/单价/件装数全序排序，同 SKU 多行
 * 互换顺序也是同一意图（只按 sku 排序时同 SKU 行序敏感，误判新意图换键）。
 * 数量/单价/件装数/备注任一变化即新意图。只用于「能否复用旧 refNo」的判据。
 */
export function purchaseIntentFingerprint(
  lines: readonly PurchaseIntentLine[],
  notes?: string | null
): string {
  const norm = [...lines]
    .map((l) => ({
      skuId: String(l.skuId || ''),
      orderedQty: Number(l.orderedQty) || 0,
      unitCostCents: l.unitCostCents == null ? null : Number(l.unitCostCents),
      packQty: l.packQty == null ? null : Number(l.packQty)
    }))
    .sort(
      (a, b) =>
        a.skuId.localeCompare(b.skuId) ||
        a.orderedQty - b.orderedQty ||
        (a.unitCostCents ?? -1) - (b.unitCostCents ?? -1) ||
        (a.packQty ?? -1) - (b.packQty ?? -1)
    );
  return JSON.stringify({ lines: norm, notes: String(notes || '').trim() });
}

export function parsePendingPurchaseAttemptState(
  raw: unknown,
  now = Date.now()
): PendingAttemptState<PendingPurchaseAttempt> {
  if (raw == null || raw === '') return { kind: 'none', attempt: null };
  if (typeof raw !== 'object') return { kind: 'corrupt', attempt: null };
  const r = raw as Record<string, unknown>;
  if (r.__corrupt) return { kind: 'corrupt', attempt: null };
  const refNo = typeof r.refNo === 'string' ? r.refNo.trim() : '';
  const supplierId = typeof r.supplierId === 'string' ? r.supplierId.trim() : '';
  const warehouseId = typeof r.warehouseId === 'string' ? r.warehouseId.trim() : '';
  const fingerprint = typeof r.fingerprint === 'string' ? r.fingerprint : '';
  if (!refNo || !supplierId || !warehouseId || !fingerprint) {
    return { kind: 'corrupt', attempt: null };
  }
  const freshness = freshnessOf(r.createdAt, PENDING_PURCHASE_TTL_MS, now);
  if (freshness === 'corrupt') return { kind: 'corrupt', attempt: null };
  return {
    kind: freshness,
    attempt: { refNo, supplierId, warehouseId, fingerprint, createdAt: Number(r.createdAt) }
  };
}

export function parsePendingPurchaseAttempt(
  raw: unknown,
  now = Date.now()
): PendingPurchaseAttempt | null {
  const state = parsePendingPurchaseAttemptState(raw, now);
  return state.kind === 'fresh' ? state.attempt : null;
}

export function loadPendingPurchaseAttemptState(): PendingAttemptState<PendingPurchaseAttempt> {
  const key = scopedKey(PURCHASE_KEY);
  if (!key) return { kind: 'corrupt', attempt: null };
  return parsePendingPurchaseAttemptState(readRawByKey(key));
}

/** 只恢复 fresh 意图；stale/corrupt 返回 null 且不删键（页面先核终态）。 */
export function loadPendingPurchaseAttempt(): PendingPurchaseAttempt | null {
  const state = loadPendingPurchaseAttemptState();
  return state.kind === 'fresh' ? state.attempt : null;
}

/** 落盘采购意图；false=未落盘，调用方必须中止提交（同提现口径）。 */
export function savePendingPurchaseAttempt(attempt: PendingPurchaseAttempt): boolean {
  const state = parsePendingPurchaseAttemptState(attempt);
  if (state.kind !== 'fresh') return false;
  return writeRawByKey(scopedKey(PURCHASE_KEY), state.attempt);
}

export function clearPendingPurchaseAttempt(refNo?: string): void {
  const key = scopedKey(PURCHASE_KEY);
  if (!key) return;
  if (refNo) {
    const stored = readRawByKey(key) as { refNo?: unknown } | null;
    if (!stored || String(stored.refNo || '') !== refNo) return;
  }
  removeRawByKey(key);
}

/**
 * 通用提交幂等键（V672 维修创建/商户报损）：键+意图指纹落盘，
 * 传输未知/杀进程后同指纹重试复用同键走后端回放，成功/业务拒绝清键；
 * 指纹变化是新意图生成新键。storageKey 由调用方按账号拼好。
 * 落盘失败返回 null，调用方必须中止提交（fail-closed，同提现口径）。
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

/** 同指纹复用已落盘键；否则生成新键落盘。null=落盘失败，调用方中止提交。 */
export function resolvePendingSubmitKey(
  storageKey: string,
  fingerprint: string,
  prefix: string
): string | null {
  if (!storageKey || !fingerprint) return null;
  const existing = parsePendingSubmitAttempt(readRawByKey(storageKey));
  if (existing && existing.fingerprint === fingerprint) return existing.key;
  const attempt: PendingSubmitAttempt = {
    key: newSubmitIdempotencyKey(prefix),
    fingerprint
  };
  return writeRawByKey(storageKey, attempt) ? attempt.key : null;
}

/** 只清属于本键的记录，避免误清随后发起的另一笔意图。 */
export function clearPendingSubmitAttempt(storageKey: string, key?: string): void {
  if (!storageKey) return;
  if (key) {
    const existing = parsePendingSubmitAttempt(readRawByKey(storageKey));
    if (!existing || existing.key !== key) return;
  }
  removeRawByKey(storageKey);
}
