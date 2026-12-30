import { describe, expect, it } from 'vitest';
import {
  payChannelLabelForPlatform,
  payChannelLabelPlatformForUserAgent
} from './pay-channel-label';

describe('pay-channel-label · A2 字典驱动竞品字样收口', () => {
  it('支付宝端：微信/支付分渠道中性化，不渲染竞品品牌', () => {
    expect(payChannelLabelForPlatform('WECHAT', 'alipay')).toBe('其他渠道');
    expect(payChannelLabelForPlatform('PAYSCORE', 'alipay')).toBe('免密支付');
    expect(payChannelLabelForPlatform('wechat', 'alipay')).not.toContain('微信');
  });

  it('支付宝端：本端/余额渠道保持字典标签', () => {
    expect(payChannelLabelForPlatform('ALIPAY', 'alipay')).toBe('支付宝');
    expect(payChannelLabelForPlatform('BALANCE', 'alipay')).toBe('余额');
  });

  it('微信端/H5：保持字典事实标签', () => {
    expect(payChannelLabelForPlatform('WECHAT', 'wechat')).toBe('微信');
    expect(payChannelLabelForPlatform('PAYSCORE', 'other')).toBe('微信支付分');
  });

  it('支付宝 H5 UA 识别为 alipay 并中性化（中危 56）', () => {
    const platform = payChannelLabelPlatformForUserAgent(
      'Mozilla/5.0 (iPhone) AppleWebKit AlipayClient/10.5 AliApp(AP/10.5)'
    );
    expect(platform).toBe('alipay');
    expect(payChannelLabelForPlatform('WECHAT', platform)).toBe('其他渠道');
    expect(payChannelLabelPlatformForUserAgent('Mozilla MicroMessenger/8.0')).toBe('wechat');
    expect(payChannelLabelPlatformForUserAgent('Mozilla/5.0 Safari')).toBe('other');
  });

  it('未知/空渠道走 fallback', () => {
    expect(payChannelLabelForPlatform('', 'alipay', '')).toBe('');
    expect(payChannelLabelForPlatform('NOPE', 'alipay')).toBe('未知'); // displayLabel 既有兜底
  });
});
