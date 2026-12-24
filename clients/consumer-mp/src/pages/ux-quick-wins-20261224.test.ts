import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-24 四端体验审查消费者端 S 快赢+M 治理回归钉。
 * 源码断言口径与同目录既有 *-test.ts 一致；真机行为仍需 mp-weixin 验收。
 */
const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const coupons = read('./coupons/coupons.vue');
const points = read('./points/points.vue');
const redeem = read('./points/redeem.vue');
const member = read('./member/index.vue');
const orders = read('./orders/orders.vue');
const pagesJson = read('../pages.json');
const messages = read('./messages/messages.vue');
const mine = read('./mine/mine.vue');
const app = read('../App.vue');

describe('S1-S5 立即修', () => {
  it('券包有效期不用边框色', () => {
    expect(coupons).not.toContain('color: var(--card-border);\n  margin-top: var(--gap-xs)');
    expect(coupons).toContain('.coupon-expire');
  });
  it('积分/兑换/会员失败显示 — 不显示假 0，且去双报', () => {
    expect(points).toContain("summary?.availablePoints ?? '—'");
    expect(redeem).toContain("summary?.availablePoints ?? '—'");
    expect(member).toContain("profile?.availablePoints ?? '—'");
    expect(points).toContain('if (summary.value) showError');
    expect(member).toContain('<list-skeleton v-if="loading && !profile"');
  });
  it('订单 tab 去返回箭头，pages.json 有真实标题', () => {
    expect(orders).toContain('hide-back');
    expect(pagesJson).not.toContain('"navigationBarTitleText": ""');
    expect(pagesJson).toContain('"navigationBarTitleText": "我的订单"');
  });
});

describe('一致性治理', () => {
  it('列表页下拉刷新统一开启', () => {
    for (const src of [coupons, points, redeem, member, messages]) {
      expect(src).toContain('onPullDownRefresh');
    }
  });
  it('筛选记忆与未读红点', () => {
    expect(orders).toContain('consumer_orders_filter');
    expect(messages).toContain('consumer_messages_filter');
    expect(messages).toContain('unread-dot');
    expect(mine).toContain('unread-badge');
  });
  it('对比度令牌与离线 pill', () => {
    expect(app).toContain('--text-subtle: #64748b;');
    expect(orders).toContain('<offline-pill />');
    expect(messages).toContain('<offline-pill />');
  });
});
