import { beforeEach, describe, expect, it, vi } from 'vitest';

/**
 * AU-149 注销账户失败路径回归（2026-12-08 支付宝真测实锤）：
 * deleteConsumerAccount 原 try/finally 在 409 守卫失败（余额未清零等）时也会
 * 清本地会话 ⇒ 注销被拒却被静默登出，与 mine.vue「409 后留在本页」意图相悖。
 * 判据：409 拒绝 ⇒ 抛服务端守卫文案 + 本地会话（token）必须保留；
 *       成功 ⇒ 会话清理（登出语义）。
 */

const H = vi.hoisted(() => {
  return {
    mpRequest: vi.fn()
  };
});

vi.mock('@aicabinet/shared-uni/request', () => ({
  mpRequest: H.mpRequest,
  createMpApiError: (m: string, s?: number, c?: string) =>
    Object.assign(new Error(m), { status: s, code: c }),
  formatMpRequestError: (m?: string) => m || '',
  isMpAuthFailure: () => false,
  isRetriableMpTransportError: () => false,
  refreshTokenSilently: vi.fn(async () => false)
}));

vi.mock('@/utils/notify', () => ({ showConfirm: vi.fn(async () => true) }));
vi.mock('@aicabinet/shared-dict', () => ({ clearDictOverrides: vi.fn() }));

const TOKEN_KEY = 'consumer_token';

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

async function importModule() {
  return await import('./consumer-api');
}

describe('deleteConsumerAccount 失败路径（409 守卫）', () => {
  let storage: StorageMap;

  beforeEach(() => {
    vi.resetModules();
    storage = installUniMock({});
    storage[TOKEN_KEY] = 'tok-abc';
    storage['consumer_user_id'] = 20;
    H.mpRequest.mockReset();
  });

  // timeout：本用例经 `vi.resetModules()` 重载整个 consumer-api（大模块），
  // 全量并行跑时装载开销会被放大（2026-12-09 复审实测 5s 默认值下 2/2 超时，单跑 489ms）。
  it('409 守卫拒绝 ⇒ 抛服务端文案且本地会话保留（不得静默登出）', async () => {
    const mod = await importModule();
    H.mpRequest.mockRejectedValueOnce(
      Object.assign(new Error('账户余额未清零（含冻结），请先消费或提现到 0 后再注销'), {
        status: 409
      })
    );
    await expect(mod.deleteConsumerAccount()).rejects.toThrow('账户余额未清零');
    expect(storage[TOKEN_KEY]).toBe('tok-abc');
    expect(storage['consumer_user_id']).toBe(20);
  }, 15000);

  it('成功 ⇒ 会话清理（登出语义不变）', async () => {
    const mod = await importModule();
    H.mpRequest.mockResolvedValueOnce(undefined);
    await expect(mod.deleteConsumerAccount()).resolves.toBeUndefined();
    expect(storage[TOKEN_KEY]).toBeUndefined();
    expect(storage['consumer_user_id']).toBeUndefined();
  });
});
