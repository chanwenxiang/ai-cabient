import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { insufficientBalanceHint } from '../utils/recharge-availability';

/**
 * 2026-12-28 支付宝差异面 B（页面文案/功能入口）回归钉：
 * 微信专属（支付分/客服/订阅/公众号/免密收款）不得在支付宝端误显，
 * 支付宝免密（芝麻先享）未开通状态不得被文案承诺成可开通/可重开，
 * 支付宝在线充值未开通时不得引导「去充值」死路。
 */
const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8');
const mine = read('./mine/mine.vue');
const verify = read('./verify/verify.vue');
const drawer = read('../components/open-prep-drawer.vue');
const recharge = read('./recharge/recharge.vue');
const authorization = read('./payout-authorization/authorization.vue');
const index = read('./index/index.vue');
const sheet = read('../components/pay-channel-sheet.vue');
const orderDetail = read('./order-detail/order-detail.vue');

function alipayTemplateBlocks(src: string) {
  return [...src.matchAll(/<!-- #ifdef MP-ALIPAY -->([\s\S]*?)<!-- #endif -->/g)]
    .map((m) => m[1])
    .join('\n');
}

describe('支付宝文案入口面 B', () => {
  it('mine 按本端渠道判就绪：跨渠道 passwordFreeReady 不得在支付宝端报可开门', () => {
    expect(mine).toContain('isPayReady(account.value, platformChannel, preauthCents.value)');
    expect(mine).toContain('payReadyHint(account.value, platformChannel, preauthCents.value)');
    expect(mine).not.toContain('isPayReady(account.value, null');
    expect(mine).not.toContain('payReadyHint(account.value, null');
  });

  it('mine 关闭免密：支付宝端不承诺可随时重新开通', () => {
    expect(alipayTemplateBlocks(mine)).toContain('关闭后购物将改用余额预授权');
    expect(mine).toContain('关闭后暂无法在本端重新开通');
  });

  it('open-prep 抽屉标题支付宝端不以开通为前提，recharge 不引导开通免密找运营', () => {
    expect(alipayTemplateBlocks(drawer)).toContain('余额预授权开门');
    expect(recharge).toContain('支付宝免密（芝麻先享）暂未开通，开门走余额预授权');
    expect(recharge).not.toContain('充值或开通免密请联系现场运营');
  });

  it('余额不足文案：支付宝充值可用时也不说开通免密', () => {
    const hint = insufficientBalanceHint({ alipayPayLive: 'true' }, 'alipay', '10.00');
    expect(hint).toContain('请先充值后再开门');
    expect(hint).not.toContain('开通免密');
    expect(insufficientBalanceHint({ wechatPayLive: 'true' }, 'wechat', '10.00')).toContain(
      '开通免密'
    );
  });

  it('免密收款页支付宝端标题不承诺开通；扫码 alipayOnly 支付宝内提示退出用扫一扫', () => {
    expect(alipayTemplateBlocks(authorization)).toContain('提现授权说明');
    expect(index).toContain('请退出小程序，用支付宝扫一扫扫描柜门码');
  });

  it('去充值死路守卫：支付弹层/订单详情/verify 均按支付宝充值开通状态收口', () => {
    expect(sheet).toContain('showRecharge && !rechargeUnavailable');
    expect(sheet).toContain('在线充值暂未开通，敬请期待');
    expect(orderDetail).toContain('/余额不足/.test(payFailureMessage) && !rechargeUnavailable');
    expect(verify).toContain('在线充值暂未开通，查看说明');
    expect(verify).toContain('rechargeUnavailable');
  });
});
