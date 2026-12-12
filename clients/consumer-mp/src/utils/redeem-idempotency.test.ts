import { beforeEach, describe, expect, it } from 'vitest';

/**
 * 积分兑换客户端幂等键（2026-12-10 审查 P2）。
 *
 * 要守住的三件事：
 *  1. 同一兑换项的**同一意图**多次取键 ⇒ 同一个键（重试不换键，否则去重失效）；
 *  2. 兑换成功后清键 ⇒ 下一次兑换是新意图（新键）；
 *  3. 存储有界：键索引超上限按最早写入淘汰，且首次访问扫掉历史孤儿键。
 */
type StorageMap = Record<string, unknown>;

function installUniMock(storage: StorageMap) {
  (globalThis as Record<string, unknown>).uni = {
    getStorageSync: (key: string) => storage[key],
    setStorageSync: (key: string, value: unknown) => {
      storage[key] = value;
    },
    removeStorageSync: (key: string) => {
      delete storage[key];
    },
    getStorageInfoSync: () => ({ keys: Object.keys(storage) })
  };
  return storage;
}

async function loadModule() {
  return import('./redeem-idempotency');
}

describe('redeem-idempotency', () => {
  let storage: StorageMap;

  beforeEach(() => {
    storage = installUniMock({});
  });

  it('同一意图多次取键返回同一个键（重试不换键）', async () => {
    const mod = await loadModule();
    const first = mod.ensureRedeemIdempotencyKey(7);
    const second = mod.ensureRedeemIdempotencyKey(7);

    expect(second).toBe(first);
    expect(first.length).toBeGreaterThanOrEqual(8);
    expect(first.length).toBeLessThanOrEqual(32);
  });

  it('不同兑换项各持一个键', async () => {
    const mod = await loadModule();
    const a = mod.ensureRedeemIdempotencyKey(7);
    const b = mod.ensureRedeemIdempotencyKey(8);

    expect(a).not.toBe(b);
    expect(storage['points_redeem_request:7']).toBe(a);
    expect(storage['points_redeem_request:8']).toBe(b);
  });

  it('兑换成功后清键 ⇒ 下一次是新意图（新键）', async () => {
    const mod = await loadModule();
    const first = mod.ensureRedeemIdempotencyKey(7);
    mod.clearRedeemIdempotencyKey(7);

    expect(storage['points_redeem_request:7']).toBeUndefined();
    const second = mod.ensureRedeemIdempotencyKey(7);
    expect(second).not.toBe(first);
  });

  it('清键后索引同步摘除（不留孤儿索引项）', async () => {
    const mod = await loadModule();
    mod.ensureRedeemIdempotencyKey(7);
    mod.ensureRedeemIdempotencyKey(8);
    mod.clearRedeemIdempotencyKey(7);

    expect(storage['points_redeem_request__index']).toEqual(['8']);
  });

  it('索引超上限按最早写入淘汰，并删掉被淘汰的键', async () => {
    const mod = await loadModule();
    for (let i = 1; i <= 22; i += 1) mod.ensureRedeemIdempotencyKey(i);

    const index = storage['points_redeem_request__index'] as string[];
    expect(index.length).toBe(20);
    expect(index[0]).toBe('3');
    expect(storage['points_redeem_request:1']).toBeUndefined();
    expect(storage['points_redeem_request:2']).toBeUndefined();
    expect(storage['points_redeem_request:22']).toBeDefined();
  });

  it('索引存在时扫掉历史孤儿键（不在索引里的旧键）', async () => {
    storage['points_redeem_request__index'] = ['1'];
    storage['points_redeem_request:1'] = 'kept-key-1234567890';
    storage['points_redeem_request:999'] = 'orphan-key-1234567890';
    const mod = await loadModule();

    mod.ensureRedeemIdempotencyKey(7);

    expect(storage['points_redeem_request:999']).toBeUndefined();
    expect(storage['points_redeem_request:1']).toBe('kept-key-1234567890');
  });

  /**
   * 2026-12-12：索引丢失/读失败时**不得清扫**。
   *
   * <p>{@code readIndex()} 读失败返回 {@code []}，此时按空索引清扫会把**全部在途键**当孤儿删掉
   * ⇒ 用户重试换新键 ⇒ 服务端幂等失效（重复扣积分发券）。
   */
  it('索引丢失时不清扫：在途键不会被别的兑换项新建键删掉', async () => {
    storage['points_redeem_request:7'] = 'inflight-key-1234567890';
    // 索引写失败/丢失：键还在，索引没了
    const mod = await loadModule();

    mod.ensureRedeemIdempotencyKey(8);

    expect(storage['points_redeem_request:7']).toBe('inflight-key-1234567890');
  });

  it('命中已存键会补写索引：索引丢失后新建别的键也不会把它当孤儿删掉', async () => {
    const mod = await loadModule();
    const key7 = mod.ensureRedeemIdempotencyKey(7);
    // 模拟索引写失败 / 部分丢失（键仍在，索引没了）
    delete storage['points_redeem_request__index'];

    expect(mod.ensureRedeemIdempotencyKey(7)).toBe(key7); // 命中即自愈索引
    expect(storage['points_redeem_request__index']).toEqual(['7']);

    mod.ensureRedeemIdempotencyKey(8); // 新建键会触发孤儿清扫
    expect(storage['points_redeem_request:7']).toBe(key7);
  });

  it('存量键长度不合法 ⇒ 重新生成（不让服务端 400 卡死兑换）', async () => {
    storage['points_redeem_request:7'] = 'short';
    const mod = await loadModule();

    const key = mod.ensureRedeemIdempotencyKey(7);

    expect(key).not.toBe('short');
    expect(key.length).toBeGreaterThanOrEqual(8);
  });
});
