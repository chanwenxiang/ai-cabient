import { describe, expect, it } from 'vitest';
import { discountUnusedHint, refundChannelHint } from './bill-copy';

describe('bill-copy', () => {
  it('活动已享且券为 0：解释不可叠加', () => {
    expect(discountUnusedHint({ grossCents: 1000, activityDiscountCents: 200 })).toContain(
      '不可叠加'
    );
  });

  it('全档为 0 且有毛额：列举可能原因，不断言具体门槛', () => {
    const hint = discountUnusedHint({ grossCents: 1000, totalCents: 1000 });
    expect(hint).toContain('未满门槛');
    expect(hint).toContain('或');
  });

  it('已用券/会员或零毛额：不占行', () => {
    expect(discountUnusedHint({ grossCents: 1000, couponDiscountCents: 100 })).toBe('');
    expect(discountUnusedHint({ grossCents: 1000, memberDiscountCents: 100 })).toBe('');
    expect(discountUnusedHint({ grossCents: 0 })).toBe('');
  });

  it('退款渠道与预计到账按原渠道区分', () => {
    expect(refundChannelHint('BALANCE')).toContain('即时到账');
    expect(refundChannelHint('WECHAT')).toContain('微信原路退回');
    expect(refundChannelHint('ALIPAY')).toContain('支付宝原路退回');
    expect(refundChannelHint('')).toContain('原支付渠道');
    expect(refundChannelHint('WECHAT')).toContain('1-7 个工作日');
  });

  it('A2：支付宝端历史微信单退款提示不渲染竞品品牌', () => {
    const hint = refundChannelHint('WECHAT', 'alipay');
    expect(hint).toContain('原支付渠道原路退回');
    expect(hint).not.toContain('微信');
    expect(refundChannelHint('ALIPAY', 'alipay')).toContain('支付宝原路退回');
  });
});
