import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** 外部审查微信消费者 W-4/W-5/W-7/W-10/W-11/W-12/W-13/W-14 前端契约钉（2026-12-29）。 */
const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8');
const api = read('./consumer-api.ts');
const endpoints = read('../api/endpoints.ts');
const recharge = read('./recharge.ts');
const tabBadge = read('./tab-badge.ts');
const member = read('../pages/member/index.vue');
const marketing = read('../pages/marketing/index.vue');
const messages = read('../pages/messages/messages.vue');
const orderDetail = read('../pages/order-detail/order-detail.vue');
const authorization = read('../pages/payout-authorization/authorization.vue');

describe('W批前端契约', () => {
  it('W-5 会员页无残留 }}', () => {
    expect(member).not.toContain('formatYuan(lv.minSpent) }} }}');
  });
  it('W-11 争议评价无不存在的回退端点', () => {
    expect(endpoints).not.toContain('disputeRatingLegacy');
    expect(api).not.toContain('disputeRatingLegacy');
  });
  it('W-12 退出/注销清待确认充值单，403 清脏 pending', () => {
    expect(api).toContain('clearPendingRechargeStorage');
    expect(api).toContain("removeStorageSync('pending_recharge_order_id')");
    expect(recharge).toContain('status === 403');
  });
  it('W-13 消息页未读角标走全量接口', () => {
    expect(messages).toContain('notificationUnreadCount');
    expect(messages).toContain('totalUnread');
  });
  it('W-14 未读请求失败保留上次计数', () => {
    expect(tabBadge).toContain('lastKnownUnread');
    expect(tabBadge).toContain('return lastKnownUnread');
  });
  it('W-4 领券带意图幂等键', () => {
    expect(marketing).toContain('campaign_claim_intent:');
    expect(api).toContain('idempotencyKey');
  });
  it('W-7 免密授权有查询与解约入口', () => {
    expect(endpoints).toContain('wechatPayoutAuthorizationClose');
    expect(api).toContain('closeWechatPayoutAuthorization');
    expect(authorization).toContain('onCloseAuthorization');
    expect(authorization).toContain('loadAuthStatus');
    // W-7 补强：只认返回状态、失败引导微信支付设置、文案不承诺本页必解除。
    expect(authorization).toContain("state === 'CLOSED' || state === 'NOT_FOUND'");
    expect(authorization).toContain('微信支付设置');
    expect(authorization).not.toContain('可随时在本页下方解除授权');
  });
  it('W-10 退款确认金额走预估不取总额', () => {
    expect(orderDetail).toContain('refundAmountCents: estimatedCents');
    expect(orderDetail).not.toContain('refundAmountCents: isPartial');
  });
});
