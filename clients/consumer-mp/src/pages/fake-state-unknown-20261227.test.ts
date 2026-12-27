import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-27 假状态/假 0 簇回归钉：字段缺失=未知，不得冒充已兑完/积分不足/
 * 无门槛/全柜可用/普通会员/0 张/零元单/没有更多/¥0.00。
 */
const redeem = readFileSync(new URL('./points/redeem.vue', import.meta.url), 'utf8');
const coupons = readFileSync(new URL('./coupons/coupons.vue', import.meta.url), 'utf8');
const member = readFileSync(new URL('./member/index.vue', import.meta.url), 'utf8');
const orders = readFileSync(new URL('./orders/orders.vue', import.meta.url), 'utf8');
const dispute = readFileSync(new URL('./dispute/detail.vue', import.meta.url), 'utf8');

describe('积分兑换未知态', () => {
  it('availableStock 缺失显库存未统计并禁用，不显已兑完', () => {
    expect(redeem).toContain('function stockOf(item: PointsRedeemItemDto): number | null');
    expect(redeem).toContain('库存未统计');
    expect(redeem).not.toContain('return item.availableStock ?? 0;');
    expect(redeem).not.toContain('(item.availableStock ?? 0) <= 0');
  });
  it('availablePoints 缺失显积分未统计，不显积分不足', () => {
    expect(redeem).toContain('function availablePoints(): number | null');
    expect(redeem).toContain('积分未统计');
    expect(redeem).not.toContain('summary?.availablePoints ?? 0');
    expect(redeem).not.toContain('summary.value?.availablePoints ?? 0');
  });
  it('门槛/适用柜机缺失以结算为准', () => {
    expect(redeem).toContain('门槛以结算为准');
    expect(redeem).toContain('适用柜机以结算为准');
  });
});

describe('优惠券未知态', () => {
  it('minSpendCents 缺失不显无门槛，deviceScope 缺失不显全柜可用', () => {
    expect(coupons).toContain('function minSpendText(c: CouponDto)');
    expect(coupons).toContain('门槛以结算为准');
    expect(coupons).toContain('适用柜机以结算为准');
    expect(coupons).not.toContain('(c.minSpendCents ?? 0) > 0');
    expect(coupons).not.toContain("String(scope || 'ALL')");
  });
});

describe('会员中心未知态', () => {
  it('couponCount null 保留未知显 —，levelName 缺失不显普通会员', () => {
    expect(member).toContain("couponCount == null ? '—'");
    expect(member).not.toContain('couponCount.value = Number(count) || 0;');
    expect(member).toContain("profile?.levelName || '—'");
    expect(member).not.toContain("(profile ? '普通会员'");
  });
});

describe('订单列表未知态', () => {
  it('UNPAID 进待支付档', () => {
    expect(orders).toContain("order.status === 'UNPAID'");
    expect(orders).toContain("status === 'UNPAID'");
  });
  it('totalAmountCents 缺失不按零元单过滤藏单', () => {
    expect(orders).toContain('cents != null && Number.isFinite(Number(cents))');
    expect(orders).not.toContain('Number(order.totalAmountCents ?? 0) <= 0');
  });
  it('page.total 缺失按满页推断有更多，不假没有更多', () => {
    expect(orders).toContain('function knownPageTotal');
    expect(orders).toContain('function hasMoreAfterPage');
    expect(orders).toContain('pageItemCount >= PAGE_SIZE');
    expect(orders).not.toContain('Number(page.total ?? 0)');
  });
});

describe('争议详情未知态', () => {
  it('结案后按当前状态重判退款渠道，不被只拉一次钉死', () => {
    expect(dispute).toContain('function refreshRefundChannelText');
    expect(dispute).toContain('orderContextLoaded');
    expect(dispute).toContain('refreshRefundChannelText(found)');
  });
  it('行金额缺失显金额未统计，不假 ¥0.00', () => {
    expect(dispute).toContain('金额未统计');
    expect(dispute).not.toContain('line.lineAmountCents ?? 0');
  });
});
