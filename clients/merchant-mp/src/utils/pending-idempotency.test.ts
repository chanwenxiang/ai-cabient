import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  clearPendingPurchaseAttempt,
  clearPendingSubmitAttempt,
  clearPendingWithdrawAttempt,
  resolvePendingSubmitKey,
  loadPendingPurchaseAttempt,
  loadPendingPurchaseAttemptState,
  loadPendingWithdrawAttempt,
  loadPendingWithdrawAttemptState,
  parsePendingPurchaseAttempt,
  parsePendingWithdrawAttempt,
  parsePendingWithdrawAttemptState,
  purchaseIntentFingerprint,
  savePendingPurchaseAttempt,
  savePendingWithdrawAttempt
} from './pending-idempotency';

/**
 * 高危 19：提现/采购幂等键只在内存，杀进程后重试生成新键重复提交。
 * 钉住：落盘恢复、按账号隔离、意图指纹、只清本键、超期作废。
 */
const store = new Map<string, unknown>();

beforeEach(() => {
  store.clear();
  store.set('merchant_user_id', '1001');
  vi.stubGlobal('uni', {
    getStorageSync: (k: string) => store.get(k) ?? '',
    setStorageSync: (k: string, v: unknown) => store.set(k, v),
    removeStorageSync: (k: string) => store.delete(k)
  });
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('pending withdraw attempt', () => {
  const attempt = {
    requestNo: 'WD-1',
    role: 'merchant' as const,
    amountCents: 5000,
    merchantId: 'M1',
    payoutAccountId: 7,
    createdAt: Date.now()
  };

  it('落盘后可恢复（杀进程重进）', () => {
    savePendingWithdrawAttempt(attempt);
    expect(loadPendingWithdrawAttempt('merchant')).toEqual(attempt);
  });

  it('角色不符不恢复（商户键不得串到线长钱包）', () => {
    savePendingWithdrawAttempt(attempt);
    expect(loadPendingWithdrawAttempt('line')).toBeNull();
  });

  it('换账号读不到上一账号的键', () => {
    savePendingWithdrawAttempt(attempt);
    store.set('merchant_user_id', '2002');
    expect(loadPendingWithdrawAttempt('merchant')).toBeNull();
  });

  it('只清本键，不误清另一笔意图', () => {
    savePendingWithdrawAttempt(attempt);
    clearPendingWithdrawAttempt('WD-OTHER');
    expect(loadPendingWithdrawAttempt('merchant')).toEqual(attempt);
    clearPendingWithdrawAttempt('WD-1');
    expect(loadPendingWithdrawAttempt('merchant')).toBeNull();
  });

  it('超期 / 字段不全作废', () => {
    expect(
      parsePendingWithdrawAttempt(
        { ...attempt, createdAt: Date.now() - 31 * 24 * 3600 * 1000 },
        'merchant'
      )
    ).toBeNull();
    expect(parsePendingWithdrawAttempt({ ...attempt, amountCents: 0 }, 'merchant')).toBeNull();
    expect(parsePendingWithdrawAttempt(null, 'merchant')).toBeNull();
    expect(parsePendingWithdrawAttempt('junk', 'merchant')).toBeNull();
  });
});

describe('pending purchase attempt', () => {
  const lines = [
    { skuId: 'SKU-B', orderedQty: 2, unitCostCents: 300, packQty: 12 },
    { skuId: 'SKU-A', orderedQty: 1, unitCostCents: 100, packQty: 6 }
  ];

  it('指纹与行顺序无关，数量/备注变化即新意图', () => {
    const fp = purchaseIntentFingerprint(lines, '备注');
    expect(purchaseIntentFingerprint([...lines].reverse(), '备注')).toBe(fp);
    expect(
      purchaseIntentFingerprint(
        lines.map((l) => ({ ...l, orderedQty: l.orderedQty + 1 })),
        '备注'
      )
    ).not.toBe(fp);
    expect(purchaseIntentFingerprint(lines, '改备注')).not.toBe(fp);
  });

  it('落盘恢复 + 只清本键 + 超期作废', () => {
    const attempt = {
      refNo: 'MP-1',
      supplierId: 'S1',
      warehouseId: 'W1',
      fingerprint: purchaseIntentFingerprint(lines),
      createdAt: Date.now()
    };
    savePendingPurchaseAttempt(attempt);
    expect(loadPendingPurchaseAttempt()).toEqual(attempt);
    clearPendingPurchaseAttempt('MP-OTHER');
    expect(loadPendingPurchaseAttempt()).toEqual(attempt);
    clearPendingPurchaseAttempt('MP-1');
    expect(loadPendingPurchaseAttempt()).toBeNull();
    expect(
      parsePendingPurchaseAttempt({
        ...attempt,
        createdAt: Date.now() - 8 * 24 * 3600 * 1000
      })
    ).toBeNull();
  });
});

describe('pending withdraw role isolation', () => {
  it('进另一角色钱包页不删本角色未决意图', () => {
    const attempt = {
      requestNo: 'WD-ROLE-1',
      role: 'merchant' as const,
      amountCents: 5000,
      merchantId: 'M1',
      payoutAccountId: null,
      createdAt: Date.now()
    };
    savePendingWithdrawAttempt(attempt);
    expect(loadPendingWithdrawAttempt('line')).toBeNull();
    expect(loadPendingWithdrawAttempt('merchant')).toEqual(attempt);
  });

  it('高危1：商户与线长各占一槽，后发起不覆盖先前未决键', () => {
    const merchant = {
      requestNo: 'WD-M-1',
      role: 'merchant' as const,
      amountCents: 5000,
      merchantId: 'M1',
      payoutAccountId: null,
      createdAt: Date.now()
    };
    const line = {
      requestNo: 'WD-L-1',
      role: 'line' as const,
      amountCents: 3000,
      merchantId: '',
      payoutAccountId: 9,
      createdAt: Date.now()
    };
    expect(savePendingWithdrawAttempt(merchant)).toBe(true);
    expect(savePendingWithdrawAttempt(line)).toBe(true);
    expect(loadPendingWithdrawAttempt('merchant')).toEqual(merchant);
    expect(loadPendingWithdrawAttempt('line')).toEqual(line);
    clearPendingWithdrawAttempt('WD-M-1', 'merchant');
    expect(loadPendingWithdrawAttempt('merchant')).toBeNull();
    expect(loadPendingWithdrawAttempt('line')).toEqual(line);
  });

  it('旧单槽记录按 role 迁移，另一 role 旧记录不被删', () => {
    const legacy = {
      requestNo: 'WD-LEGACY-L',
      role: 'line',
      amountCents: 3000,
      merchantId: '',
      payoutAccountId: null,
      createdAt: Date.now()
    };
    store.set('merchant_pending_withdraw_attempt_v1:1001', JSON.stringify(legacy));
    expect(loadPendingWithdrawAttempt('merchant')).toBeNull();
    expect(store.has('merchant_pending_withdraw_attempt_v1:1001')).toBe(true);
    expect(loadPendingWithdrawAttempt('line')).toEqual(legacy);
    expect(store.has('merchant_pending_withdraw_attempt_v1:1001')).toBe(false);
  });
});

describe('pending fail-closed / stale / corrupt（中危 39-41）', () => {
  const attempt = {
    requestNo: 'WD-FC-1',
    role: 'merchant' as const,
    amountCents: 5000,
    merchantId: 'M1',
    payoutAccountId: 7,
    createdAt: Date.now()
  };

  it('user_id 缺失时 save 返回 false（调用方中止提交）', () => {
    store.delete('merchant_user_id');
    expect(savePendingWithdrawAttempt(attempt)).toBe(false);
    expect(
      savePendingPurchaseAttempt({
        refNo: 'MP-FC',
        supplierId: 'S1',
        warehouseId: 'W1',
        fingerprint: 'fp',
        createdAt: Date.now()
      })
    ).toBe(false);
  });

  it('存储抛错时 save 返回 false', () => {
    vi.stubGlobal('uni', {
      getStorageSync: (k: string) => store.get(k) ?? '',
      setStorageSync: () => {
        throw new Error('storage full');
      },
      removeStorageSync: (k: string) => store.delete(k)
    });
    expect(savePendingWithdrawAttempt(attempt)).toBe(false);
  });

  it('TTL 到期判 stale 且不自动删键（先核终态）', () => {
    const stale = { ...attempt, createdAt: Date.now() - 31 * 24 * 3600 * 1000 };
    store.set('merchant_pending_withdraw_attempt_v1:merchant:1001', JSON.stringify(stale));
    const state = loadPendingWithdrawAttemptState('merchant');
    expect(state.kind).toBe('stale');
    expect(state.attempt).toEqual(stale);
    expect(loadPendingWithdrawAttempt('merchant')).toBeNull();
    expect(store.has('merchant_pending_withdraw_attempt_v1:merchant:1001')).toBe(true);
  });

  it('payoutAccountId 损坏不降级默认账户，整条 corrupt', () => {
    for (const bad of ['7', 7.5, -1, 0, Number.NaN]) {
      expect(
        parsePendingWithdrawAttemptState({ ...attempt, payoutAccountId: bad }, 'merchant').kind
      ).toBe('corrupt');
    }
    expect(parsePendingWithdrawAttemptState({ ...attempt, merchantId: 123 }, 'merchant').kind).toBe(
      'corrupt'
    );
    expect(
      parsePendingWithdrawAttemptState({ ...attempt, amountCents: '5000' }, 'merchant').kind
    ).toBe('corrupt');
  });

  it('采购 stale 同样不删键', () => {
    const stale = {
      refNo: 'MP-STALE',
      supplierId: 'S1',
      warehouseId: 'W1',
      fingerprint: 'fp',
      createdAt: Date.now() - 8 * 24 * 3600 * 1000
    };
    store.set('merchant_pending_purchase_attempt_v1:1001', JSON.stringify(stale));
    expect(loadPendingPurchaseAttemptState().kind).toBe('stale');
    expect(loadPendingPurchaseAttempt()).toBeNull();
    expect(store.has('merchant_pending_purchase_attempt_v1:1001')).toBe(true);
  });

  it('采购指纹同 SKU 多行互换顺序仍同一意图', () => {
    const lines = [
      { skuId: 'SKU-A', orderedQty: 2, unitCostCents: 100, packQty: 6 },
      { skuId: 'SKU-A', orderedQty: 1, unitCostCents: 200, packQty: 12 },
      { skuId: 'SKU-B', orderedQty: 3, unitCostCents: 50, packQty: 1 }
    ];
    expect(purchaseIntentFingerprint([...lines].reverse())).toBe(purchaseIntentFingerprint(lines));
  });
});

describe('pending submit attempt (V672 repair/writeoff)', () => {
  it('同指纹重试复用同键，异指纹生成新键', () => {
    const first = resolvePendingSubmitKey('merchant_pending_repair:1001', 'fp-a', 'repair');
    expect(first).toBeTruthy();
    expect(resolvePendingSubmitKey('merchant_pending_repair:1001', 'fp-a', 'repair')).toBe(first);
    const second = resolvePendingSubmitKey('merchant_pending_repair:1001', 'fp-b', 'repair');
    expect(second).toBeTruthy();
    expect(second).not.toBe(first);
  });

  it('成功清键后同指纹是新意图新键；只清本键', () => {
    const first = resolvePendingSubmitKey('merchant_pending_writeoff:1001', 'fp-a', 'writeoff');
    clearPendingSubmitAttempt('merchant_pending_writeoff:1001', 'other-key');
    expect(resolvePendingSubmitKey('merchant_pending_writeoff:1001', 'fp-a', 'writeoff')).toBe(
      first
    );
    clearPendingSubmitAttempt('merchant_pending_writeoff:1001', first || undefined);
    expect(resolvePendingSubmitKey('merchant_pending_writeoff:1001', 'fp-a', 'writeoff')).not.toBe(
      first
    );
  });
});
