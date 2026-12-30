import { afterEach, describe, expect, it, vi } from 'vitest';
import {
  acceptPrivacyConsent,
  isAlipayMpRuntime,
  isWeixinMpRuntime,
  shouldShowMpPrivacyConsent
} from '@aicabinet/shared-uni/privacy-consent';

/**
 * mp 隐私门禁（2026-10-21 隐私合规接入）：
 * - 无 wx（admin/node）→ 非 mp 运行时，恒不弹；
 * - 🔴 uni-app **H5** 运行时也有 globalThis.wx（uni API 别名，无 getPrivacySetting）⇒ 必须判 false，
 *   否则 use-privacy-consent 走 mp 分支不弹首屏窗，而 request 层 H5 门禁照旧拦 ⇒ 整站 H5 死锁
 *   （CI run 933 consumer UAT 的 captcha 请求从不发出，即此因）；
 * - 低版本基础库无 getPrivacySetting → 非 mp 门禁，不弹（微信官方默认弹窗兜底）；
 * - needAuthorization=true（未同步当前版指引）→ 弹；false（已同步）→ 不弹；
 * - 查询抛错/失败 → 不弹不抛。
 */
describe('privacy-consent mp 门禁（官方 getPrivacySetting）', () => {
  const g = globalThis as { wx?: unknown; my?: unknown; uni?: unknown; window?: unknown };
  const prevWx = g.wx;
  const prevMy = g.my;
  const prevUni = g.uni;
  const prevWindow = g.window;

  afterEach(() => {
    g.wx = prevWx;
    g.my = prevMy;
    g.uni = prevUni;
    g.window = prevWindow;
  });

  /**
   * 模拟浏览器 H5 的 DOM 存在性。navigator 不 stub：Node 24 自带只读 globalThis.navigator
   * （赋值会 TypeError），且其 UA 不含 miniProgram，正是 isH5PrivacyRuntime 需要的另一半。
   */
  function asBrowserH5() {
    g.window = {};
  }

  it('无 wx（admin/node）→ 非 mp 运行时且恒不弹', async () => {
    g.wx = undefined;
    expect(isWeixinMpRuntime()).toBe(false);
    await expect(shouldShowMpPrivacyConsent()).resolves.toBe(false);
  });

  it('uni-app H5 的 wx 别名对象（有 uni API、无 getPrivacySetting）→ 判 false，不抢 mp 分支', () => {
    asBrowserH5();
    g.wx = { $emit() {}, addInterceptor() {}, canvasGetImageData() {} };
    expect(isWeixinMpRuntime()).toBe(false);
  });

  it('真 mp 运行时（无 DOM）但低版本基础库无 getPrivacySetting → 判 false', () => {
    g.window = undefined;
    g.wx = {};
    expect(isWeixinMpRuntime()).toBe(false);
  });

  it('浏览器 H5 即使拿到 getPrivacySetting 也判 false（与 request 层 H5 门禁同一判据）', () => {
    asBrowserH5();
    g.wx = { getPrivacySetting: () => {} };
    expect(isWeixinMpRuntime()).toBe(false);
  });

  it('needAuthorization=true（该用户未同意当前版指引）→ 弹', async () => {
    g.wx = {
      getPrivacySetting: (o: {
        success?: (res: { needAuthorization: boolean; privacyContractName?: string }) => void;
      }) => o.success?.({ needAuthorization: true, privacyContractName: '《测试指引》' })
    };
    expect(isWeixinMpRuntime()).toBe(true);
    await expect(shouldShowMpPrivacyConsent()).resolves.toBe(true);
  });

  it('needAuthorization=false（已同步过）→ 不弹', async () => {
    g.wx = {
      getPrivacySetting: (o: { success?: (res: { needAuthorization: boolean }) => void }) =>
        o.success?.({ needAuthorization: false })
    };
    await expect(shouldShowMpPrivacyConsent()).resolves.toBe(false);
  });

  it('查询同步抛错 / 回调 fail → 不弹且不抛', async () => {
    g.wx = {
      getPrivacySetting: () => {
        throw new Error('boom');
      }
    };
    await expect(shouldShowMpPrivacyConsent()).resolves.toBe(false);
    g.wx = {
      getPrivacySetting: (o: { fail?: () => void }) => o.fail?.()
    };
    await expect(shouldShowMpPrivacyConsent()).resolves.toBe(false);
  });

  it('无 my → 非支付宝 mp 运行时', () => {
    g.my = undefined;
    expect(isAlipayMpRuntime()).toBe(false);
  });

  it('浏览器 H5 即使拿到 my.getPrivacySetting 也判 false', () => {
    asBrowserH5();
    g.my = { getPrivacySetting: () => {} };
    expect(isAlipayMpRuntime()).toBe(false);
  });

  it('支付宝 needAuthorization=true → 弹首屏隐私窗', async () => {
    g.my = {
      getPrivacySetting: (o: { success?: (res: { needAuthorization: boolean }) => void }) =>
        o.success?.({ needAuthorization: true })
    };
    expect(isAlipayMpRuntime()).toBe(true);
    await expect(shouldShowMpPrivacyConsent()).resolves.toBe(true);
  });

  it('支付宝同意会调用 requirePrivacyAuthorize 并落本地标记', async () => {
    let listener:
      | ((event: { resolve: (value: { event: string; buttonId: string }) => void }) => void)
      | undefined;
    const setStorageSync = vi.fn();
    g.uni = { setStorageSync };
    g.my = {
      getPrivacySetting: (o: { success?: (res: { needAuthorization: boolean }) => void }) =>
        o.success?.({ needAuthorization: true }),
      onNeedPrivacyAuthorization: (cb: typeof listener) => {
        listener = cb;
        return { off: vi.fn() };
      },
      requirePrivacyAuthorize: (o: { success?: () => void }) => {
        listener?.({ resolve: (value) => expect(value.event).toBe('agree') });
        o.success?.();
      }
    };

    await expect(acceptPrivacyConsent()).resolves.toBe(true);
    expect(setStorageSync).toHaveBeenCalledWith('aicabinet_privacy_consent_v1', '1');
  });

  /**
   * 2026-12-28 mp-alipay 差异面审查：挂起事件排队 + 拒绝 resolve + 旧本地键不自动同意。
   * 旧实现只存单个事件（第二个覆盖第一个、被覆盖调用挂死），拒绝不 resolve（挂死），
   * 且凭本地旧同意键自动 agree（政策更新后替用户同意没看过的新版）。
   * 模块级状态（监听已装/队列）需 resetModules 拿干净实例。
   */
  async function freshPrivacyModule() {
    vi.resetModules();
    return await import('@aicabinet/shared-uni/privacy-consent');
  }

  it('两个挂起事件排队，拒绝时全部 resolve disagree（不挂死、不被覆盖）', async () => {
    const mod = await freshPrivacyModule();
    let listener:
      | ((event: { resolve: (value: { event: string; buttonId?: string }) => void }) => void)
      | undefined;
    // 本地已有旧同意键：监听触发说明平台 needAuthorization，仍不得自动 agree
    g.uni = { getStorageSync: () => '1', setStorageSync: vi.fn() };
    g.my = {
      getPrivacySetting: (o: { success?: (res: { needAuthorization: boolean }) => void }) =>
        o.success?.({ needAuthorization: true }),
      onNeedPrivacyAuthorization: (cb: typeof listener) => {
        listener = cb;
        return { off: vi.fn() };
      }
    };
    expect(mod.installAlipayPrivacyListener()).toBe(true);
    const resolved: string[] = [];
    listener?.({ resolve: (v) => resolved.push(`a:${v.event}`) });
    listener?.({ resolve: (v) => resolved.push(`b:${v.event}`) });
    expect(resolved).toEqual([]);
    mod.declinePrivacyConsent();
    expect(resolved).toEqual(['a:disagree', 'b:disagree']);
  });

  it('同意时队列里全部挂起事件 resolve agree 且带 buttonId', async () => {
    const mod = await freshPrivacyModule();
    let listener:
      | ((event: { resolve: (value: { event: string; buttonId?: string }) => void }) => void)
      | undefined;
    // 落盘须真存：persistPrivacyConsent 写后回读校验，get 恒 '' 的桩会让 accept 返回 false
    const store = new Map<string, string>();
    g.uni = {
      getStorageSync: (k: string) => store.get(k) ?? '',
      setStorageSync: (k: string, v: string) => store.set(k, v)
    };
    g.my = {
      getPrivacySetting: (o: { success?: (res: { needAuthorization: boolean }) => void }) =>
        o.success?.({ needAuthorization: true }),
      onNeedPrivacyAuthorization: (cb: typeof listener) => {
        listener = cb;
        return { off: vi.fn() };
      },
      requirePrivacyAuthorize: (o: { success?: () => void }) => o.success?.()
    };
    expect(mod.installAlipayPrivacyListener()).toBe(true);
    const resolved: string[] = [];
    // 用 | 分隔而非冒号：避免 PermClosureSqlIT 把测试桩字符串误扫成前端权限码
    listener?.({ resolve: (v) => resolved.push(`a|${v.event}|${v.buttonId}`) });
    listener?.({ resolve: (v) => resolved.push(`b|${v.event}|${v.buttonId}`) });
    await expect(mod.acceptPrivacyConsent()).resolves.toBe(true);
    expect(resolved).toEqual(['a|agree|privacy-accept', 'b|agree|privacy-accept']);
    expect(store.get('aicabinet_privacy_consent_v1')).toBe('1');
  });

  it('拒绝后新触发的隐私事件立即 disagree，不排队挂死', async () => {
    const mod = await freshPrivacyModule();
    let listener:
      | ((event: { resolve: (value: { event: string; buttonId?: string }) => void }) => void)
      | undefined;
    g.uni = { getStorageSync: () => '', setStorageSync: vi.fn() };
    g.my = {
      onNeedPrivacyAuthorization: (cb: typeof listener) => {
        listener = cb;
        return { off: vi.fn() };
      }
    };
    expect(mod.installAlipayPrivacyListener()).toBe(true);
    mod.declinePrivacyConsent();
    const resolved: string[] = [];
    listener?.({ resolve: (v) => resolved.push(v.event) });
    expect(resolved).toEqual(['disagree']);
  });

  it('官方同意按钮确认：放行挂起事件并落本地标记，不再 require 二次模拟', async () => {
    const mod = await freshPrivacyModule();
    let listener:
      | ((event: { resolve: (value: { event: string; buttonId?: string }) => void }) => void)
      | undefined;
    const store = new Map<string, string>();
    g.uni = {
      getStorageSync: (k: string) => store.get(k) ?? '',
      setStorageSync: (k: string, v: string) => store.set(k, v)
    };
    const requirePrivacyAuthorize = vi.fn();
    g.my = {
      getPrivacySetting: (o: { success?: (res: { needAuthorization: boolean }) => void }) =>
        o.success?.({ needAuthorization: true }),
      onNeedPrivacyAuthorization: (cb: typeof listener) => {
        listener = cb;
        return { off: vi.fn() };
      },
      requirePrivacyAuthorize
    };
    expect(mod.installAlipayPrivacyListener()).toBe(true);
    const resolved: string[] = [];
    listener?.({ resolve: (v) => resolved.push(`${v.event}|${v.buttonId}`) });
    expect(mod.confirmPrivacyConsentFromAgreeButton()).toBe(true);
    expect(resolved).toEqual(['agree|privacy-accept']);
    expect(store.get('aicabinet_privacy_consent_v1')).toBe('1');
    expect(requirePrivacyAuthorize).not.toHaveBeenCalled();
  });

  it('本地落盘抛错时 confirm 返回 false 不抛，accept 返回 false 不抛', async () => {
    const mod = await freshPrivacyModule();
    g.window = undefined;
    g.my = undefined;
    g.wx = undefined;
    g.uni = {
      getStorageSync: () => '',
      setStorageSync: () => {
        throw new Error('storage full');
      }
    };
    expect(mod.confirmPrivacyConsentFromAgreeButton()).toBe(false);
    await expect(mod.acceptPrivacyConsent()).resolves.toBe(false);
  });

  it('requirePrivacyAuthorize 无回调时 8s 超时返回 false（不再 60s 无反馈）', async () => {
    const mod = await freshPrivacyModule();
    vi.useFakeTimers();
    try {
      g.window = undefined;
      g.uni = { getStorageSync: () => '', setStorageSync: vi.fn() };
      g.my = {
        getPrivacySetting: (o: { success?: (res: { needAuthorization: boolean }) => void }) =>
          o.success?.({ needAuthorization: true }),
        onNeedPrivacyAuthorization: () => ({ off: vi.fn() }),
        requirePrivacyAuthorize: () => {}
      };
      const pending = mod.acceptPrivacyConsent();
      await vi.advanceTimersByTimeAsync(mod.PRIVACY_AUTHORIZE_TIMEOUT_MS);
      await expect(pending).resolves.toBe(false);
      expect(mod.PRIVACY_AUTHORIZE_TIMEOUT_MS).toBeLessThanOrEqual(10_000);
    } finally {
      vi.useRealTimers();
    }
  });

  it('支付宝 getPrivacySetting 失败时按本地同意键兜底弹/不弹', async () => {
    const mod = await freshPrivacyModule();
    g.window = undefined;
    g.my = {
      getPrivacySetting: (o: { fail?: () => void }) => o.fail?.()
    };
    g.uni = { getStorageSync: () => '', setStorageSync: vi.fn() };
    await expect(mod.shouldShowMpPrivacyConsent()).resolves.toBe(true);
    g.uni = { getStorageSync: () => '1', setStorageSync: vi.fn() };
    await expect(mod.shouldShowMpPrivacyConsent()).resolves.toBe(false);
  });

  it('老基础库无 getPrivacySetting 时按本地同意键弹首屏窗', async () => {
    const mod = await freshPrivacyModule();
    g.window = undefined;
    g.uni = { getStorageSync: () => '', setStorageSync: vi.fn() };
    g.my = { requirePrivacyAuthorize: () => {}, onNeedPrivacyAuthorization: () => ({}) };
    expect(mod.isAlipayMpRuntime()).toBe(true);
    await expect(mod.shouldShowMpPrivacyConsent()).resolves.toBe(true);
    g.uni = { getStorageSync: () => '1', setStorageSync: vi.fn() };
    await expect(mod.shouldShowMpPrivacyConsent()).resolves.toBe(false);
  });
});
