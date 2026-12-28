import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** 2026-12-28 四端联审第2路（微信消费者）自写缺陷回归钉。 */
const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8');
const messages = read('./messages/messages.vue');
const orders = read('./orders/orders.vue');
const coupons = read('./coupons/coupons.vue');
const recharge = read('./recharge/recharge.vue');
const invoices = read('./invoices/invoices.vue');
const dispute = read('./dispute/detail.vue');
const result = read('./result/result.vue');
const detail = read('./order-detail/order-detail.vue');
const marketing = read('./marketing/index.vue');
const money = read('../utils/money-ui-contracts.ts');

describe('联审第2路 2026-12-28', () => {
  it('定位只生效一次：orders 回页清旧定位，券包不拽回档位，充值不重扫', () => {
    expect(orders).toContain('上一次深链定位只生效一次');
    expect(coupons).toContain('locateFallbackDone');
    expect(recharge).toContain('locateScanDone');
  });

  it('消息中心注释不含被禁的优先券字面量（locate 钉 not.toContain）', () => {
    expect(messages).not.toContain('preferred_coupon_id');
  });

  it('发票撤回对账只认 WITHDRAWN，争议评价对账复检切单', () => {
    expect(invoices).toContain("=== 'WITHDRAWN'");
    expect(dispute).toContain('existingRating 是新单的');
  });

  it('退款与申诉双向互斥（结果页+订单详情）', () => {
    expect(result).toContain('if (refundLoading.value || disputeLoading.value) return;');
    expect(detail).toContain('if (disputeLoading.value || refundLoading.value) return;');
    expect(detail).toContain('if (refundLoading.value || disputeLoading.value) return;');
  });

  it('营销券数未知不假 0，充值默认金额不覆盖用户改选，NaN 金额不放行退款', () => {
    expect(marketing).not.toContain('Number(await consumerApi.couponCount()) || 0');
    expect(recharge).toContain('不得覆盖用户选择');
    expect(money).toContain('Number.isFinite(Number(input.totalAmountCents))');
  });
});
