import { afterEach, describe, expect, it, vi } from 'vitest';
import { installMerchantNavGuard, isMerchantLoginPath } from './merchant-api';

/**
 * 登录页与忘记密码页都属于免登录页：未登录时导航守卫不能把忘记密码跳转拦截回登录页
 * （实测登录页点「忘记密码？」被守卫 reLaunch 回原页，永远进不去）。
 */
describe('merchant login path / nav guard', () => {
  afterEach(() => {
    delete (globalThis as unknown as { uni?: unknown }).uni;
  });

  it('登录页与忘记密码页都识别为免登录路径', () => {
    expect(isMerchantLoginPath('/pages/login/login')).toBe(true);
    expect(isMerchantLoginPath('pages/login/forgot-password?from=login')).toBe(true);
    expect(isMerchantLoginPath('/pages/login/forgot-password')).toBe(true);
    expect(isMerchantLoginPath('/pages/home/home')).toBe(false);
  });

  it('未登录跳转忘记密码页不被守卫拦截', () => {
    const interceptors: Record<string, { invoke: (args: { url?: string }) => boolean }> = {};
    const reLaunch = vi.fn();
    (globalThis as unknown as { uni: unknown }).uni = {
      addInterceptor: (api: string, guard: { invoke: (args: { url?: string }) => boolean }) => {
        interceptors[api] = guard;
      },
      getStorageSync: () => '',
      reLaunch
    };

    installMerchantNavGuard();

    expect(interceptors.navigateTo.invoke({ url: '/pages/login/forgot-password' })).toBe(true);
    expect(reLaunch).not.toHaveBeenCalled();
  });
});
