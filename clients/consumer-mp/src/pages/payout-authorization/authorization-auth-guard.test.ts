import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-10 §21 P3 回归钉：免密收款授权页两处修复。
 * ① 补登录守卫 —— 入口在「我的」有 `authed && canUsePayoutAuthorization` 双门控，
 *    但深链 / 扫码直达本页时未登录只会拿到后端 401 文案，不引导登录；
 * ② 文档口径 —— 后端 `WechatPayoutAuthorizationController` 的类注释仍写
 *    「用微信 JSAPI（`wx.openBusinessView`）拉起授权页」，本页实际用 `wx.requestMerchantTransfer`；
 *    本批拍板不动后端，故在客户端注释里把差异写明。
 */
const source = readFileSync(new URL('./authorization.vue', import.meta.url), 'utf8');
const script = source.slice(source.indexOf('<script setup'), source.indexOf('</script>'));

describe('authorization.vue · §21 修复', () => {
  it('🔴 补登录守卫：未登录跳登录页并带 redirect', () => {
    expect(script).toContain('onShow(async () => {');
    expect(script).toContain('await ensureConsumerAuth()');
    expect(script).toContain("encodeURIComponent('/pages/payout-authorization/authorization')");
  });

  it('文档口径：注明后端注释仍写 wx.openBusinessView，本页以 requestMerchantTransfer 为准', () => {
    expect(source).toContain('wx.openBusinessView');
    expect(source).toContain('requestMerchantTransfer');
    expect(source).toContain('后端注释本轮未改');
  });
});
