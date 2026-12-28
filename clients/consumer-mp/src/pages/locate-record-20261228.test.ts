import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** 2026-12-28「跳转定位当前记录」同类扫回归钉：带参跳转目标页必须消费定位参数。 */
const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8');
const messages = read('./messages/messages.vue');
const coupons = read('./coupons/coupons.vue');
const recharge = read('./recharge/recharge.vue');
const marketing = read('./marketing/index.vue');
const feedback = read('./feedback/feedback.vue');
const orders = read('./orders/orders.vue');
const dispute = read('./dispute/detail.vue');
const login = read('./login/login.vue');

describe('消息中心定位分发', () => {
  it('COUPON 带 couponId 定位，不再写假优先券', () => {
    expect(messages).toContain('/pages/coupons/coupons?tab=UNUSED&couponId=${id}');
    expect(messages).not.toContain('preferred_coupon_id');
    expect(messages).not.toContain('下次开门优先使用');
  });

  it('RECHARGE/CAMPAIGN 带记录 id，FEEDBACK 不再落 default', () => {
    expect(messages).toContain('/pages/recharge/recharge?orderId=${id}');
    expect(messages).toContain('/pages/marketing/index?campaignId=${id}');
    expect(messages).toContain("case 'FEEDBACK':");
    expect(messages).toContain('/pages/feedback/feedback?tab=mine&feedbackId=${id}');
  });

  it('登录回跳带当前消息筛选', () => {
    expect(messages).toContain(
      '/pages/messages/messages?filter=${encodeURIComponent(filter.value)}'
    );
  });
});

describe('目标页消费定位参数', () => {
  it('券包：couponId 高亮滚动，档位不对时拉全部档切档', () => {
    expect(coupons).toContain('locateCouponId.value = parseLocateId(q.couponId)');
    expect(coupons).toContain("scrollToLocateAnchor('locate-coupon')");
    expect(coupons).toContain('consumerApi.myCoupons(undefined)');
  });

  it('充值：orderId 翻页查找且已取消记录也可见', () => {
    expect(recharge).toContain("scrollToLocateAnchor('locate-recharge')");
    expect(recharge).toContain('for (let page = 1; !locateFound.value && page < 10; page++)');
    expect(recharge).toContain('未在最近 200 条充值记录中找到该笔记录');
  });

  it('营销/反馈：campaignId/feedbackId 高亮滚动', () => {
    expect(marketing).toContain("scrollToLocateAnchor('locate-campaign')");
    expect(feedback).toContain("scrollToLocateAnchor('locate-feedback')");
  });

  it('订单深链重置保存筛选并定位 orderId', () => {
    expect(orders).toContain("timeRange.value = 'all';");
    expect(orders).toContain('hideZeroOrders.value = false;');
    expect(orders).toContain("scrollToLocateAnchor('locate-order')");
  });

  it('争议切单清旧单评价/快照', () => {
    expect(dispute).toContain('localRating.value = null;');
    expect(dispute).toContain('const switched =');
  });

  it('登录回跳 tab 页先交接定位意图', () => {
    expect(login).toContain('stashTabPageIntents(redirect.value);');
  });
});
