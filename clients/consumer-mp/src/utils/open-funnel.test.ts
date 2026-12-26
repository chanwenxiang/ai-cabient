import { describe, expect, it } from 'vitest';
import {
  buildRechargeUrl,
  defaultRechargeAmountCents,
  isPendingPaymentBlock,
  payableOrderIds,
  parseRechargeIntent,
  rechargeShortfallCents
} from './open-funnel';

const PRESETS = [1000, 2000, 5000, 10000, 20000];

describe('isPendingPaymentBlock（A1 欠款拦截）', () => {
  it('409 + 待支付账单文案 ⇒ 命中', () => {
    expect(isPendingPaymentBlock({ status: 409, message: '您有 1 笔待支付账单，请先支付' })).toBe(
      true
    );
  });
  it('409 会话已结束回放 ⇒ 不命中（应换键重开，不是去付款）', () => {
    expect(isPendingPaymentBlock({ status: 409, message: '该开门请求对应的会话已结束' })).toBe(
      false
    );
  });
  it('非 409 的待支付提示 ⇒ 不命中', () => {
    expect(isPendingPaymentBlock({ status: 412, message: '订单待支付' })).toBe(false);
  });
  it('无 status 的强文案 ⇒ 命中；空错误 ⇒ 不命中', () => {
    expect(isPendingPaymentBlock(new Error('您有待支付账单未结清'))).toBe(true);
    expect(isPendingPaymentBlock(null)).toBe(false);
  });
});

describe('payableOrderIds', () => {
  it('只取 PENDING/UNPAID 且去重，PROCESSING 不可补缴', () => {
    expect(
      payableOrderIds([
        { orderId: 'A', status: 'PENDING' },
        { orderId: 'B', status: 'PROCESSING' },
        { orderId: 'C', status: 'UNPAID' },
        { orderId: 'A', status: 'PENDING' },
        { orderId: '', status: 'PENDING' }
      ])
    ).toEqual(['A', 'C']);
  });
});

describe('差额充值默认金额（A3）', () => {
  it('差额 = 门槛 − 可用余额（整数分，下限 0）', () => {
    expect(rechargeShortfallCents(2000, 350)).toBe(1650);
    expect(rechargeShortfallCents(2000, 2500)).toBe(0);
  });
  it('U-F6 门槛未知/非法或余额未知 ⇒ null，不误报已达门槛（0）', () => {
    expect(rechargeShortfallCents(null, 0)).toBeNull();
    expect(rechargeShortfallCents(undefined, 999999)).toBeNull();
    expect(rechargeShortfallCents(0, 0)).toBeNull();
    expect(rechargeShortfallCents(2000, null)).toBeNull();
    expect(rechargeShortfallCents(2000, undefined)).toBeNull(); 
  });
  it('无差额 ⇒ 现有默认 ¥20', () => {
    expect(
      defaultRechargeAmountCents({ shortfallCents: 0, presetCents: PRESETS, fallbackCents: 2000 })
    ).toEqual({ amountCents: 2000, isPreset: true, shortfallCents: 0 });
  });
  it('差额向上取整到最小够用档位', () => {
    expect(
      defaultRechargeAmountCents({
        shortfallCents: 1650,
        presetCents: PRESETS,
        fallbackCents: 2000
      }).amountCents
    ).toBe(2000);
    expect(
      defaultRechargeAmountCents({
        shortfallCents: 2001,
        presetCents: PRESETS,
        fallbackCents: 2000
      }).amountCents
    ).toBe(5000);
    expect(
      defaultRechargeAmountCents({ shortfallCents: 1, presetCents: PRESETS, fallbackCents: 2000 })
        .amountCents
    ).toBe(1000);
  });
  it('差额超过最大档位 ⇒ 自定义金额向上取整到元并受上限钳制', () => {
    expect(
      defaultRechargeAmountCents({
        shortfallCents: 25050,
        presetCents: PRESETS,
        fallbackCents: 2000,
        maxCents: 500000
      })
    ).toEqual({ amountCents: 25100, isPreset: false, shortfallCents: 25050 });
  });
});

describe('充值回流意图', () => {
  it('build/parse 往返一致，金额整数分', () => {
    const url = buildRechargeUrl({
      deviceId: 'eg123456789012',
      thresholdCents: 2000,
      entryChannel: 'WECHAT'
    });
    expect(url).toContain('reopenDeviceId=EG123456789012');
    expect(url).toContain('preauthCents=2000');
    expect(
      parseRechargeIntent({
        reopenDeviceId: 'EG123456789012',
        preauthCents: '2000',
        entryChannel: 'WECHAT'
      })
    ).toEqual({ deviceId: 'EG123456789012', thresholdCents: 2000, entryChannel: 'WECHAT' });
  });
  it('非法柜号 / 非整数门槛丢弃，不臆造回流', () => {
    expect(parseRechargeIntent({ reopenDeviceId: 'CAB-1' })).toBeNull();
    expect(
      parseRechargeIntent({ reopenDeviceId: 'EG123456789012', preauthCents: '20.5' })
        ?.thresholdCents
    ).toBeNull();
    expect(buildRechargeUrl({})).toBe('/pages/recharge/recharge');
  });
});
