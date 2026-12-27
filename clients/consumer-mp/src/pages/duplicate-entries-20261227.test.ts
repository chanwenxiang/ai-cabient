import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-27 小程序重复入口收敛回归钉（消费者端）。
 * 底部 Tab 已常驻首页/订单/我的；「我的」与会员中心不再重复列同目标入口。
 * 路由本身保留在 pages.json，本批只删第二份入口。
 */
const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const mine = read('./mine/mine.vue');
const member = read('./member/index.vue');

describe('消费者重复入口收敛', () => {
  it('「我的」不再重复 Tab 的订单/开门购物，积分只在快捷格一份', () => {
    expect(mine).not.toContain('aria-label="订单"');
    expect(mine).not.toContain('开门购物');
    expect(mine.match(/@click="goPoints"/g)).toHaveLength(1);
  });

  it('已登录充值只留余额行入口，未登录才在快捷格保留', () => {
    expect(mine).toContain('v-if="!authed && !rechargeUnavailable"');
    expect(mine).toContain('class="menu-list wallet-row" role="button" @click="goRecharge"');
  });

  it('会员中心只留会员相关入口，不再重复消息/订单/购物', () => {
    expect(member).toContain('@click="goRedeem"');
    expect(member).toContain('@click="goCoupons"');
    expect(member).toContain('@click="goMarketing"');
    expect(member).not.toContain('@click="goMessages"');
    expect(member).not.toContain('@click="goOrders"');
    expect(member).not.toContain('@click="goShop"');
  });
});
