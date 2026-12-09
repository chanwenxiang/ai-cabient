import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { mpRequest } from '@aicabinet/shared-uni/request';
import { ConsumerEndpoints } from '@/api/endpoints';

/**
 * 2026-12-08 X-Error-Mode 端到端契约（支付宝 IDE 非 2xx 丢 body 的兼容还原）：
 * 服务端把业务驳回（412/409/429/422/400）包装为 HTTP 200 + body.code=原状态码 + message；
 * mpRequest 请求头统一带 X-Error-Mode: 200-json；success 分支按 code!=0 还原为
 * 带 status=原状态码的错误对象 —— classifyOpenError/formatError 拿到真实文案。
 */
type ReqArgs = {
  url: string;
  header: Record<string, string>;
  success: (res: { statusCode: number; data: unknown }) => void;
  fail: (err: unknown) => void;
};

const pendingReqs: ReqArgs[] = [];

const uniStub: Record<string, unknown> = {
  request(options: ReqArgs) {
    pendingReqs.push(options);
  },
  getStorageSync: () => '',
  setStorageSync: vi.fn(),
  removeStorageSync: vi.fn()
};

(globalThis as unknown as { uni: unknown }).uni = uniStub;

function session(overrides: Record<string, unknown> = {}) {
  return {
    baseUrl: 'https://cabinet.example.com',
    getToken: () => 'tok',
    handleUnauthorized: (m?: string) =>
      Object.assign(new Error(m || 'unauthorized'), { status: 401 }),
    clearSession: vi.fn(),
    applyRefreshedToken: vi.fn(),
    ...overrides
  } as unknown as Parameters<typeof mpRequest>[0];
}

beforeEach(() => {
  pendingReqs.length = 0;
  uniStub.setStorageSync = vi.fn();
});

afterEach(() => {
  vi.restoreAllMocks();
});

async function respond(statusCode: number, data: unknown) {
  const promise = mpRequest(session(), ConsumerEndpoints.sessions, 'POST', { deviceId: 'x' });
  const req = pendingReqs[0];
  expect(req).toBeTruthy();
  req.success({ statusCode, data });
  return promise;
}

describe('X-Error-Mode 端到端契约', () => {
  it('请求头必须带 X-Error-Mode: 200-json', async () => {
    const p = mpRequest(session(), ConsumerEndpoints.sessions, 'POST', {});
    expect(pendingReqs[0].header['X-Error-Mode']).toBe('200-json');
    pendingReqs[0].success({ statusCode: 200, data: { code: 0, data: null } });
    await p;
  });

  it('200 + code=412 还原为 status=412 且服务端文案直出', async () => {
    await expect(
      respond(200, {
        code: 412,
        message: '可用余额不足，开门需预授权冻结 ¥0.10（可用 ¥3.00）'
      })
    ).rejects.toMatchObject({
      status: 412,
      message: expect.stringContaining('¥0.10')
    });
  });

  it('200 + code=429 还原为 status=429（限流文案）', async () => {
    await expect(
      respond(200, { code: 429, message: '开门过于频繁，请稍后再试' })
    ).rejects.toMatchObject({ status: 429, message: expect.stringContaining('频繁') });
  });

  it('200 + code=0 正常 resolve（成功路径不受影响）', async () => {
    await expect(respond(200, { code: 0, data: { sessionId: 's1' } })).resolves.toEqual({
      sessionId: 's1'
    });
  });

  it('401 仍保持真实状态码（auth 链路不包装）', async () => {
    const promise = respond(401, { code: 401, message: '登录已失效' });
    // 刷新请求也会进来：同样回 401（票据真失效），让 auth 链走完 handleUnauthorized
    await new Promise<void>((r) => setTimeout(r, 0));
    for (const extra of pendingReqs.slice(1)) {
      extra.success({ statusCode: 401, data: { code: 401, message: '登录已失效' } });
    }
    await expect(promise).rejects.toMatchObject({ status: 401 });
  });
});
