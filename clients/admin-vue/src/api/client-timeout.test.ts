import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

/**
 * R18-B：admin 动钱写通道 postJsonKeepErrorData 原先无超时——服务端挂起或
 * 慢滴 body 时 fetch+json 永不 settle，按钮 loading 卡死，运营刷新重提
 * 即重复动钱风险。现 30s 超时覆盖读体，文案明示结果待确认。
 * 负向对照：正常响应仍原样返回 data；业务错误仍带 status/data 抛出。
 */
describe('postJsonKeepErrorData · R18-B 超时', () => {
  beforeEach(() => {
    vi.resetModules();
    (globalThis as Record<string, unknown>).location = {
      origin: 'http://localhost',
      pathname: '/admin/disputes',
      assign: vi.fn()
    };
  });

  afterEach(() => {
    vi.useRealTimers();
    vi.unstubAllGlobals();
  });

  it('fetch 挂起 ⇒ 30s 后抛「结果待确认」，不无限 loading', async () => {
    vi.useFakeTimers();
    vi.stubGlobal(
      'fetch',
      vi.fn(
        (_input: string, init: RequestInit) =>
          new Promise((_resolve, reject) => {
            init.signal?.addEventListener('abort', () =>
              reject(new DOMException('aborted', 'AbortError'))
            );
          })
      )
    );
    const { postJsonKeepErrorData } = await import('./client');
    const pending = postJsonKeepErrorData('/api/v2/ops/refund', { amountCents: 100 });
    const assertion = expect(pending).rejects.toThrow('请求超时，结果待确认');
    await vi.advanceTimersByTimeAsync(30_000);
    await assertion;
  });

  it('响应头已到但 body 慢滴挂起 ⇒ 同样超时（计时覆盖读体）', async () => {
    vi.useFakeTimers();
    vi.stubGlobal(
      'fetch',
      vi.fn(async (_input: string, init: RequestInit) => ({
        status: 200,
        ok: true,
        json: () =>
          new Promise((_resolve, reject) => {
            init.signal?.addEventListener('abort', () =>
              reject(new DOMException('aborted', 'AbortError'))
            );
          })
      }))
    );
    const { postJsonKeepErrorData } = await import('./client');
    const pending = postJsonKeepErrorData('/api/v2/ops/refund', { amountCents: 100 });
    const assertion = expect(pending).rejects.toThrow('请求超时，结果待确认');
    await vi.advanceTimersByTimeAsync(30_000);
    await assertion;
  });

  it('正常响应仍返回 data（负向对照）', async () => {
    vi.stubGlobal(
      'fetch',
      vi.fn(async () => ({
        status: 200,
        ok: true,
        json: async () => ({ code: 0, data: { ok: true } })
      }))
    );
    const { postJsonKeepErrorData } = await import('./client');
    await expect(postJsonKeepErrorData('/api/v2/ops/refund', {})).resolves.toEqual({ ok: true });
  });
});
