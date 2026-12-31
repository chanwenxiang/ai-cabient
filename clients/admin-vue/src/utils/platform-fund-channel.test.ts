import { describe, expect, it } from 'vitest';
import {
  canonicalFundChannel,
  fundChannelLabel,
  missingFundChannels
} from './platform-fund-channel';

describe('platform-fund-channel（A20 平台资金池渠道口径）', () => {
  it('中文存量的渠道值显示为规范中文标签，不再出现未知渠道', () => {
    expect(fundChannelLabel('微信')).toBe('微信');
    expect(fundChannelLabel('支付宝')).toBe('支付宝');
    expect(fundChannelLabel('银行')).toBe('银行');
  });

  it('码值 WECHAT / ALIPAY / BANK 与中文等价归一', () => {
    expect(canonicalFundChannel('WECHAT')).toBe('微信');
    expect(canonicalFundChannel('ALIPAY')).toBe('支付宝');
    expect(canonicalFundChannel('BANK')).toBe('银行');
    expect(fundChannelLabel('WECHAT')).toBe('微信');
    expect(fundChannelLabel(' alipay ')).toBe('支付宝');
  });

  it('真未登记渠道原值保留未知标注，且不会被计入已登记', () => {
    expect(fundChannelLabel('DOUYIN')).toBe('未知渠道（DOUYIN）');
    expect(canonicalFundChannel('DOUYIN')).toBeNull();
    expect(fundChannelLabel('')).toBe('未知渠道');
    expect(fundChannelLabel(undefined)).toBe('未知渠道');
  });

  it('中文 ACTIVE 账户（微信+支付宝）只缺银行，不再误报三条渠道', () => {
    expect(
      missingFundChannels([
        { channel: '微信', status: 'ACTIVE' },
        { channel: '支付宝', status: 'ACTIVE' }
      ])
    ).toEqual(['银行']);
  });

  it('码值 ACTIVE 账户与中文账户同口径', () => {
    expect(
      missingFundChannels([
        { channel: 'WECHAT', status: 'ACTIVE' },
        { channel: 'ALIPAY', status: 'ACTIVE' }
      ])
    ).toEqual(['银行']);
    expect(
      missingFundChannels([
        { channel: 'WECHAT', status: 'ACTIVE' },
        { channel: 'ALIPAY', status: 'ACTIVE' },
        { channel: 'BANK', status: 'ACTIVE' }
      ])
    ).toEqual([]);
  });

  it('停用（非 ACTIVE）渠道仍按 fail-closed 报缺；未知渠道不顶替任何已登记渠道', () => {
    expect(
      missingFundChannels([
        { channel: '微信', status: 'INACTIVE' },
        { channel: '支付宝', status: 'ACTIVE' }
      ])
    ).toEqual(['微信', '银行']);
    expect(
      missingFundChannels([
        { channel: '微信', status: 'ACTIVE' },
        { channel: 'DOUYIN', status: 'ACTIVE' }
      ])
    ).toEqual(['支付宝', '银行']);
  });

  it('无账户时三条渠道全报缺失（真未登记 fail-closed）', () => {
    expect(missingFundChannels([])).toEqual(['微信', '支付宝', '银行']);
  });
});
