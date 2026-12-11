import { describe, expect, it } from 'vitest';
import { promiseFinallyPolyfill, stringReplaceAllPolyfill } from '@aicabinet/shared-uni/polyfills';

/**
 * `shared-uni/polyfills` 的两条垫片判据（2026-12-10 审查 §11 P3）。
 *
 * node 有原生 `Promise.prototype.finally` / `String.prototype.replaceAll`，垫片**不会**被安装，
 * 所以直接验导出的纯实现：
 *  - `finally`：回调返回 thenable 时必须等它 settle 再透传（回调 reject ⇒ 链 reject）；
 *  - `replaceAll`：非全局正则必须抛 `TypeError`（不得静默只替第一处）。
 */

describe('promiseFinallyPolyfill · 规范语义', () => {
  it('回调同步返回 undefined ⇒ 透传原值', async () => {
    await expect(promiseFinallyPolyfill(Promise.resolve(1), () => undefined)).resolves.toBe(1);
  });

  it('回调返回 promise ⇒ 必须等它 settle 后才透传（顺序可见）', async () => {
    const order: string[] = [];
    const p = promiseFinallyPolyfill(
      Promise.resolve('v'),
      () =>
        new Promise<void>((resolve) =>
          setTimeout(() => {
            order.push('finally');
            resolve();
          }, 10)
        )
    ).then((v) => {
      order.push('then');
      return v;
    });
    await expect(p).resolves.toBe('v');
    expect(order).toEqual(['finally', 'then']);
  });

  it('回调返回 rejected promise ⇒ 之后的链跟着 reject（原值被丢弃）', async () => {
    const boom = new Error('boom');
    await expect(
      promiseFinallyPolyfill(Promise.resolve('v'), () => Promise.reject(boom))
    ).rejects.toBe(boom);
  });

  it('原 promise reject ⇒ 回调仍执行，且透传**原**异常', async () => {
    const reason = new Error('orig');
    let ran = 0;
    await expect(
      promiseFinallyPolyfill(Promise.reject(reason), () => {
        ran += 1;
      })
    ).rejects.toBe(reason);
    expect(ran).toBe(1);
  });

  it('原 promise reject + 回调自己 reject ⇒ 以回调的异常为准', async () => {
    const orig = new Error('orig');
    const fromFinally = new Error('from-finally');
    await expect(
      promiseFinallyPolyfill(Promise.reject(orig), () => Promise.reject(fromFinally))
    ).rejects.toBe(fromFinally);
  });

  it('回调不是函数（null / undefined）⇒ 纯透传，不抛', async () => {
    await expect(promiseFinallyPolyfill(Promise.resolve(2), null)).resolves.toBe(2);
    await expect(promiseFinallyPolyfill(Promise.resolve(3))).resolves.toBe(3);
    const reason = new Error('r');
    await expect(promiseFinallyPolyfill(Promise.reject(reason), null)).rejects.toBe(reason);
  });

  it('回调同步抛错 ⇒ 之后的链 reject', async () => {
    const boom = new Error('sync-boom');
    await expect(
      promiseFinallyPolyfill(Promise.resolve('v'), () => {
        throw boom;
      })
    ).rejects.toBe(boom);
  });
});

describe('stringReplaceAllPolyfill · 规范语义', () => {
  it('全局正则 ⇒ 替换全部', () => {
    expect(stringReplaceAllPolyfill('a-b-c', /-/g, '+')).toBe('a+b+c');
  });

  it('非全局正则 ⇒ 必须抛 TypeError（不得静默只替第一处）', () => {
    expect(() => stringReplaceAllPolyfill('a-b-c', /-/, '+')).toThrow(TypeError);
  });

  it('字符串搜索 ⇒ 替换全部，且按字面量匹配（正则元字符不生效）', () => {
    expect(stringReplaceAllPolyfill('a.b.c', '.', '-')).toBe('a-b-c');
    expect(stringReplaceAllPolyfill('a+b+a+b', '+', '-')).toBe('a-b-a-b');
  });

  it('replacement 里的 $ 模式仍按原生语义生效', () => {
    expect(stringReplaceAllPolyfill('ab', 'b', '[$&]')).toBe('a[b]');
  });

  it('无命中 ⇒ 原样返回', () => {
    expect(stringReplaceAllPolyfill('abc', 'x', 'y')).toBe('abc');
  });
});
