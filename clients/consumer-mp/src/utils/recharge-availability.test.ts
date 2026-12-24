import { describe, expect, it } from 'vitest';
import {
  BALANCE_REFUND_UNAVAILABLE_HINT,
  balanceRefundMode,
  insufficientBalanceHint,
  isRechargeAvailable,
  policyChannelForPlatform,
  RECHARGE_UNAVAILABLE_HINT
} from './recharge-availability';

/**
 * 2026-12-24 支付宝审查：充值未开通时不得引导死路，退余额不得与协议矛盾。
 */
describe('policyChannelForPlatform', () => {
  it('支付宝端请求 alipay 版协议，其余请求 wechat 默认版', () => {
    expect(policyChannelForPlatform('alipay')).toBe('alipay');
    expect(policyChannelForPlatform('wechat')).toBe('wechat');
    expect(policyChannelForPlatform('other')).toBe('wechat');
  });
});

describe('isRechargeAvailable', () => {
  it('支付宝未开通（alipayPayLive 缺失/false）⇒ 不可用，fail-closed', () => {
    expect(isRechargeAvailable({}, 'alipay')).toBe(false);
    expect(isRechargeAvailable({ alipayPayLive: 'false' }, 'alipay')).toBe(false);
    expect(isRechargeAvailable(null, 'alipay')).toBe(false);
    // 微信开通不能替支付宝端放行
    expect(isRechargeAvailable({ wechatPayLive: 'true' }, 'alipay')).toBe(false);
  });

  it('支付宝开通后可用；dev mock 显式传入才可用', () => {
    expect(isRechargeAvailable({ alipayPayLive: 'true' }, 'alipay')).toBe(true);
    expect(isRechargeAvailable({}, 'alipay', { devMockAvailable: true })).toBe(true);
  });

  it('微信端维持既有判据', () => {
    expect(isRechargeAvailable({ wechatPayLive: 'true' }, 'wechat')).toBe(true);
    expect(isRechargeAvailable({ wechatRechargeEnabled: 'true' }, 'wechat')).toBe(true);
    expect(isRechargeAvailable({}, 'wechat')).toBe(false);
  });
});

describe('insufficientBalanceHint（开门余额不足拦截）', () => {
  it('支付宝未开通 ⇒ 不说「请先充值」，改客服/敬请期待', () => {
    const hint = insufficientBalanceHint({}, 'alipay', '10.00');
    expect(hint).toContain('可用余额不足 ¥10.00');
    expect(hint).not.toContain('请先充值');
    expect(hint).toContain('敬请期待');
    expect(hint).toContain('客服');
  });

  it('开通后恢复充值引导', () => {
    expect(insufficientBalanceHint({ alipayPayLive: 'true' }, 'alipay', '10.00')).toContain(
      '请先充值'
    );
  });
});

describe('balanceRefundMode（退余额入口与协议对齐）', () => {
  it('支付宝未开通 ⇒ notice 说明（不再无条件隐藏，也不给必拒表单）', () => {
    expect(balanceRefundMode({}, 'alipay')).toBe('notice');
    expect(BALANCE_REFUND_UNAVAILABLE_HINT).toContain('原路退回');
    expect(BALANCE_REFUND_UNAVAILABLE_HINT).toContain('开通后可用');
    expect(BALANCE_REFUND_UNAVAILABLE_HINT).toContain('客服');
  });

  it('支付宝开通后 / 微信端 ⇒ 申请表单', () => {
    expect(balanceRefundMode({ alipayPayLive: 'true' }, 'alipay')).toBe('form');
    expect(balanceRefundMode({}, 'wechat')).toBe('form');
  });
});

it('未开通引导文案含敬请期待与客服，不含去充值', () => {
  expect(RECHARGE_UNAVAILABLE_HINT).toContain('敬请期待');
  expect(RECHARGE_UNAVAILABLE_HINT).toContain('客服');
  expect(RECHARGE_UNAVAILABLE_HINT).not.toContain('去充值');
});
