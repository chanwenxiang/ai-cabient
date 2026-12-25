import { describe, expect, it, vi } from 'vitest';
import {
  createErrorReporter,
  createFetchTransport,
  createUniRequestTransport,
  installBrowserErrorHandlers,
  sanitizeErrorText,
  sanitizeRoute,
  type ClientErrorReportPayload
} from '@aicabinet/shared-uni/error-report';

describe('sanitizeErrorText / sanitizeRoute（脱敏铁律）', () => {
  it('scrub token / Bearer / JWT / 手机号 / 邮箱 / URL query', () => {
    const jwt = 'eyJhbGciOiJIUzI1NiJ9.eyJzdWIiOiIxMjM0NTY3ODkwIn0.signaturepart';
    const out = sanitizeErrorText(
      `fail token=abc123 Authorization: Bearer xyz789 phone 13800138000 mail a@b.com jwt ${jwt} url https://x.example/api?a=1&token=zzz`,
      500
    );
    expect(out).not.toContain('abc123');
    expect(out).not.toContain('xyz789');
    expect(out).not.toContain('13800138000');
    expect(out).not.toContain('a@b.com');
    expect(out).not.toContain(jwt);
    expect(out).not.toContain('a=1');
    expect(out).toContain('[redacted');
  });

  it('截断超长文本', () => {
    expect(sanitizeErrorText('x'.repeat(100), 10)).toHaveLength(10 + '…[truncated]'.length);
  });

  it('route 只留 path', () => {
    expect(sanitizeRoute('/pages/order/order?id=1&token=abc')).toBe('/pages/order/order');
    expect(sanitizeRoute(undefined)).toBeUndefined();
    expect(sanitizeRoute('')).toBeUndefined();
  });
});

describe('createErrorReporter（队列/去重/采样/上限）', () => {
  it('同指纹去重窗口内只入队一条并累计 count', async () => {
    const sent: ClientErrorReportPayload[] = [];
    const reporter = createErrorReporter({
      app: 'consumer-mp',
      transport: async (p) => {
        sent.push(p);
        return true;
      },
      flushIntervalMs: 0
    });
    const err = new Error('boom');
    expect(reporter.capture(err, 'uni-onError')).toBe(true);
    expect(reporter.capture(err, 'uni-onError')).toBe(false);
    expect(reporter.size()).toBe(1);
    await reporter.flush();
    expect(sent).toHaveLength(1);
    expect(sent[0].schemaVersion).toBe(1);
    expect(sent[0].app).toBe('consumer-mp');
    expect(sent[0].events[0].count).toBe(2);
    expect(sent[0].events[0].kind).toBe('uni-onError');
    reporter.dispose();
  });

  it('队列满丢最旧并计 dropped', () => {
    const reporter = createErrorReporter({ app: 't', maxQueue: 2, flushIntervalMs: 0 });
    reporter.capture(new Error('e1'));
    reporter.capture(new Error('e2'));
    reporter.capture(new Error('e3'));
    expect(reporter.size()).toBe(2);
    expect(reporter.dropped()).toBe(1);
    reporter.dispose();
  });

  it('采样率 0 全丢、采样命中才入队', () => {
    const none = createErrorReporter({ app: 't', sampleRate: 0, flushIntervalMs: 0 });
    expect(none.capture(new Error('x'))).toBe(false);
    expect(none.dropped()).toBe(1);
    const half = createErrorReporter({
      app: 't',
      sampleRate: 0.5,
      random: () => 0.1,
      flushIntervalMs: 0
    });
    expect(half.capture(new Error('x'))).toBe(true);
    none.dispose();
    half.dispose();
  });

  it('capture 入队内容已脱敏且 route 无 query', async () => {
    const sent: ClientErrorReportPayload[] = [];
    const reporter = createErrorReporter({
      app: 'admin-vue',
      transport: async (p) => {
        sent.push(p);
        return true;
      },
      getRoute: () => '/admin/orders?token=secret1',
      flushIntervalMs: 0
    });
    reporter.capture(new Error('call 13800138000 token=secret2'), 'vue', 'render function');
    await reporter.flush();
    const ev = sent[0].events[0];
    expect(ev.message).not.toContain('13800138000');
    expect(ev.message).not.toContain('secret2');
    expect(ev.route).toBe('/admin/orders');
    expect(ev.info).toBe('render function');
    reporter.dispose();
  });
});

describe('flush（失败不阻塞业务）', () => {
  it('无 transport 时 flush 为 no-op、队列保留', async () => {
    const reporter = createErrorReporter({ app: 't', flushIntervalMs: 0 });
    reporter.capture(new Error('x'));
    await expect(reporter.flush()).resolves.toBeUndefined();
    expect(reporter.size()).toBe(1);
    reporter.dispose();
  });

  it('transport 抛错时有限重试后整批丢弃、flush 不抛', async () => {
    const transport = vi.fn(async () => {
      throw new Error('network down');
    });
    const reporter = createErrorReporter({
      app: 't',
      transport,
      maxAttempts: 2,
      flushIntervalMs: 0
    });
    reporter.capture(new Error('x'));
    await expect(reporter.flush()).resolves.toBeUndefined();
    expect(transport).toHaveBeenCalledTimes(2);
    expect(reporter.size()).toBe(0);
    expect(reporter.dropped()).toBe(1);
    reporter.dispose();
  });

  it('按 batchSize 分批上报', async () => {
    const sizes: number[] = [];
    const reporter = createErrorReporter({
      app: 't',
      batchSize: 2,
      transport: async (p) => {
        sizes.push(p.events.length);
        return true;
      },
      flushIntervalMs: 0
    });
    reporter.capture(new Error('e1'));
    reporter.capture(new Error('e2'));
    reporter.capture(new Error('e3'));
    await reporter.flush();
    expect(sizes).toEqual([2, 1]);
    reporter.dispose();
  });
});

describe('installBrowserErrorHandlers / transports', () => {
  it('window error + unhandledrejection 均入队，卸载后不再入队', () => {
    const listeners = new Map<string, (ev: unknown) => void>();
    const target = {
      addEventListener: (t: string, cb: (ev: unknown) => void) => listeners.set(t, cb),
      removeEventListener: (t: string) => listeners.delete(t)
    };
    const reporter = createErrorReporter({ app: 'admin-vue', flushIntervalMs: 0 });
    const uninstall = installBrowserErrorHandlers(reporter, target);
    listeners.get('error')?.({ error: new Error('win boom') });
    listeners.get('unhandledrejection')?.({ reason: new Error('rej boom') });
    expect(reporter.size()).toBe(2);
    uninstall();
    expect(listeners.size).toBe(0);
    reporter.dispose();
  });

  it('无 addEventListener 的 target 安全 no-op（小程序）', () => {
    const reporter = createErrorReporter({ app: 't', flushIntervalMs: 0 });
    expect(() => installBrowserErrorHandlers(reporter, {})()).not.toThrow();
    reporter.dispose();
  });

  it('fetch/uni transport 未配置 url 时返回 undefined（只入队不上报）', () => {
    expect(createFetchTransport(undefined)).toBeUndefined();
    expect(createUniRequestTransport(undefined, null)).toBeUndefined();
  });

  it('uni transport 不带 Authorization、2xx 才算成功', async () => {
    let seenHeader: Record<string, string> = {};
    const uniApi = {
      request: (opts: {
        header: Record<string, string>;
        success: (res: { statusCode?: number }) => void;
      }) => {
        seenHeader = opts.header;
        opts.success({ statusCode: 204 });
      }
    };
    const transport = createUniRequestTransport(
      'https://x.example/api/client-errors',
      uniApi as never
    );
    const ok = await transport?.({
      schemaVersion: 1,
      app: 'consumer-mp',
      sentAt: new Date(0).toISOString(),
      events: []
    });
    expect(ok).toBe(true);
    expect(Object.keys(seenHeader).map((k) => k.toLowerCase())).not.toContain('authorization');
  });
});
