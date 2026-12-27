import { beforeEach, describe, expect, it, vi } from 'vitest';

/**
 * V611 录像单独同意 API 契约：GET 查状态 / POST 以 {agreed:true, version} 记录 /
 * POST /withdraw 无 body 撤回（只撤登录态本人）。
 * 版本必须原样回传服务端下发的弹窗文案版本，证据链才对得上。
 */

const H = vi.hoisted(() => ({ mpRequest: vi.fn() }));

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

describe('videoRecordingConsent API（V611）', () => {
  beforeEach(() => {
    vi.resetModules();
    (globalThis as Record<string, unknown>).uni = {
      getStorageSync: () => 'tok-abc',
      setStorageSync: () => undefined,
      removeStorageSync: () => undefined,
      getStorageInfoSync: () => ({ keys: [] })
    };
    H.mpRequest.mockReset();
  });

  it('查状态走 GET /consents/video-recording', async () => {
    const mod = await import('./consumer-api');
    H.mpRequest.mockResolvedValueOnce({ consented: false, version: '2026-12', consentedAt: null });
    const status = await mod.consumerApi.videoRecordingConsentStatus();
    expect(status.consented).toBe(false);
    expect(H.mpRequest).toHaveBeenCalledWith(
      expect.anything(),
      '/api/v2/consents/video-recording',
      'GET',
      undefined,
      true,
      false
    );
  }, 15000);

  it('记录同意走 POST 并回传 agreed+version', async () => {
    const mod = await import('./consumer-api');
    H.mpRequest.mockResolvedValueOnce({
      consented: true,
      version: '2026-12',
      consentedAt: '2026-12-24T01:00:00Z'
    });
    const recorded = await mod.consumerApi.recordVideoRecordingConsent('2026-12');
    expect(recorded.consented).toBe(true);
    expect(H.mpRequest).toHaveBeenCalledWith(
      expect.anything(),
      '/api/v2/consents/video-recording',
      'POST',
      { agreed: true, version: '2026-12' },
      true,
      false
    );
  }, 15000);

  it('撤回走 POST /consents/video-recording/withdraw 且无 body', async () => {
    const mod = await import('./consumer-api');
    H.mpRequest.mockResolvedValueOnce({ consented: false, version: '2026-12', consentedAt: null });
    const withdrawn = await mod.consumerApi.withdrawVideoRecordingConsent();
    expect(withdrawn.consented).toBe(false);
    expect(H.mpRequest).toHaveBeenCalledWith(
      expect.anything(),
      '/api/v2/consents/video-recording/withdraw',
      'POST',
      undefined,
      true,
      false
    );
  }, 15000);
});
