import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** 2026-12-27 小程序深扫（消费者端）回归钉。 */
const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8');
const coupons = read('../pages/coupons/coupons.vue');
const redeem = read('../pages/points/redeem.vue');
const member = read('../pages/member/index.vue');
const balance = read('../pages/balance/balance.vue');
const orders = read('../pages/orders/orders.vue');
const dispute = read('../pages/dispute/detail.vue');

describe('优惠券/兑换/会员独立落数与错位防护', () => {
  it('切 tab 失败清旧列表，鉴权前 watch 不发请求', () => {
    expect(coupons).toContain('loadedTab !== requestedTab');
    expect(coupons).toContain('if (authReady) void load()');
  });
  it('兑换与会员 Promise.allSettled，兑换确认期占位且失败对账', () => {
    expect(redeem).toContain('Promise.allSettled');
    expect(redeem).toContain('redeemConfirming');
    expect(redeem).toContain('兑换结果未确认');
    expect(member).toContain('Promise.allSettled');
  });
});

describe('余额/订单/争议', () => {
  it('余额 total 未知满页可继续翻页，弱网不抹旧余额', () => {
    expect(balance).toContain('total == null || transactions.value.length < total');
    expect(balance).toContain('if (account.value)');
  });
  it('订单与争议独立落数，分页状态成功后才重置', () => {
    expect(orders).toContain('Promise.allSettled');
    expect(orders).toContain('mine != null && lastSid');
    expect(orders).not.toContain('pageIndex.value = 0;\n  hasMore.value = false;');
  });
  it('评价失败先对账', () => {
    expect(dispute).toContain('await reload();');
    expect(dispute).toContain('if (existingRating.value) showSuccess');
  });
});
