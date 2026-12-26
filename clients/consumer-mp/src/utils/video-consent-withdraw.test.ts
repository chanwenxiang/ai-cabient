import { describe, expect, it } from 'vitest';
import {
  canWithdrawVideoConsent,
  isVideoConsentWithdrawn,
  videoConsentEntryVisible,
  videoConsentStatusDesc,
  videoConsentWithdrawConfirm
} from './video-consent-withdraw';

describe('开门录像同意撤回入口判据', () => {
  it('入口仅登录后可见', () => {
    expect(videoConsentEntryVisible(true)).toBe(true);
    expect(videoConsentEntryVisible(false)).toBe(false);
  });

  it('仅已确认同意且空闲时可撤回', () => {
    const base = { authed: true, busy: false, loading: false };
    expect(canWithdrawVideoConsent({ ...base, status: { consented: true } })).toBe(true);
    expect(canWithdrawVideoConsent({ ...base, status: { consented: false } })).toBe(false);
    expect(canWithdrawVideoConsent({ ...base, status: null })).toBe(false);
    expect(
      canWithdrawVideoConsent({ ...base, authed: false, status: { consented: true } })
    ).toBe(false);
    expect(canWithdrawVideoConsent({ ...base, busy: true, status: { consented: true } })).toBe(
      false
    );
    expect(
      canWithdrawVideoConsent({ ...base, loading: true, status: { consented: true } })
    ).toBe(false);
  });

  it('副标题如实呈现状态，未知/失败不假报', () => {
    const base = { busy: false, loading: false, loadFailed: false };
    expect(videoConsentStatusDesc({ ...base, status: { consented: true } })).toContain('已同意');
    expect(videoConsentStatusDesc({ ...base, status: { consented: false } })).toContain('未同意');
    expect(videoConsentStatusDesc({ ...base, loading: true, status: null })).toContain('确认');
    const failed = videoConsentStatusDesc({ ...base, loadFailed: true, status: null });
    expect(failed).toContain('失败');
    expect(failed).not.toContain('已同意');
    expect(videoConsentStatusDesc({ ...base, status: null })).not.toContain('已同意');
    expect(videoConsentStatusDesc({ ...base, busy: true, status: { consented: true } })).toBe(
      '撤回中…'
    );
  });

  it('二次确认明示撤回后开门需重新同意', () => {
    const copy = videoConsentWithdrawConfirm();
    expect(copy.title).toContain('撤回');
    expect(copy.content).toContain('重新');
    expect(copy.content).toContain('无法开门');
    expect(copy.confirmText).toBe('确认撤回');
  });

  it('撤回成功只认服务端回包 consented=false', () => {
    expect(isVideoConsentWithdrawn({ consented: false })).toBe(true);
    expect(isVideoConsentWithdrawn({ consented: true })).toBe(false);
    expect(isVideoConsentWithdrawn(null)).toBe(false);
    expect(isVideoConsentWithdrawn(undefined)).toBe(false);
  });
});
