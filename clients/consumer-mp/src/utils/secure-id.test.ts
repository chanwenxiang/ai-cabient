import { afterEach, describe, expect, it, vi } from 'vitest';
import { secureRandomToken } from './secure-id';

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('secureRandomToken', () => {
  it('默认 8 字节产出 16 位小写十六进制', () => {
    expect(secureRandomToken()).toMatch(/^[0-9a-f]{16}$/);
  });

  it('长度跟随 byteLen（用于幂等键/请求号，长度不能漂）', () => {
    expect(secureRandomToken(1)).toMatch(/^[0-9a-f]{2}$/);
    expect(secureRandomToken(4)).toMatch(/^[0-9a-f]{8}$/);
    expect(secureRandomToken(16)).toMatch(/^[0-9a-f]{32}$/);
  });

  it('连续调用不重复（幂等键相撞会被服务端判为重放）', () => {
    const tokens = new Set(Array.from({ length: 200 }, () => secureRandomToken()));
    expect(tokens.size).toBe(200);
  });

  it('无 Web Crypto 的运行时走兜底实现，仍是合法 hex 且不重复', () => {
    vi.stubGlobal('crypto', undefined);
    const first = secureRandomToken(8);
    const second = secureRandomToken(8);
    expect(first).toMatch(/^[0-9a-f]{16}$/);
    expect(second).toMatch(/^[0-9a-f]{16}$/);
    expect(first).not.toBe(second);
    const fallbackTokens = new Set(Array.from({ length: 50 }, () => secureRandomToken()));
    expect(fallbackTokens.size).toBe(50);
  });

  // ── 2026-12-10 P3：小程序端平台 CSPRNG 池（微信 wx.getRandomValues / 支付宝 my.getSecureRandom）──
  // 两端 API 都是异步回调，而 secureRandomToken 是同步的 ⇒ 模块加载预取一段池。
  // 判据用「已知字节模式」钉死：取到池里的字节 = 平台熵，而不是时间戳兜底。

  it('微信端：wx.getRandomValues 的熵预取进池后同步可用（不再落时间戳兜底）', async () => {
    vi.resetModules();
    vi.stubGlobal('crypto', undefined);
    let calls = 0;
    vi.stubGlobal('wx', {
      getRandomValues: (options: {
        length: number;
        success?: (res: { randomValues: ArrayBuffer }) => void;
      }) => {
        calls += 1;
        options.success?.({ randomValues: new Uint8Array(options.length).fill(0xab).buffer });
      }
    });
    const mod = await import('./secure-id');
    await new Promise((resolve) => setTimeout(resolve, 0)); // 等模块加载时的预取落池
    expect(mod.secureRandomToken(4)).toBe('abababab');
    expect(calls).toBeGreaterThan(0);
  });

  it('支付宝端：my.getSecureRandom 的熵同样进池（无 wx 时优先它）', async () => {
    vi.resetModules();
    vi.stubGlobal('crypto', undefined);
    vi.stubGlobal('wx', undefined);
    vi.stubGlobal('my', {
      getSecureRandom: (options: {
        length: number;
        success?: (res: { data: number[] }) => void;
      }) => {
        options.success?.({ data: new Array(options.length).fill(0xcd) });
      }
    });
    const mod = await import('./secure-id');
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(mod.secureRandomToken(2)).toBe('cdcd');
  });

  it('平台随机接口失败（fail 回调）⇒ 仍走时间戳兜底，不抛错不阻塞', async () => {
    vi.resetModules();
    vi.stubGlobal('crypto', undefined);
    vi.stubGlobal('wx', {
      getRandomValues: (options: { fail?: () => void }) => options.fail?.()
    });
    const mod = await import('./secure-id');
    await new Promise((resolve) => setTimeout(resolve, 0));
    expect(mod.secureRandomToken(8)).toMatch(/^[0-9a-f]{16}$/);
  });
});
