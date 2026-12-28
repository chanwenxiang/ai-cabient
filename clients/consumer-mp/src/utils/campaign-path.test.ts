import { describe, expect, it } from 'vitest';
import { isSafeCampaignPath, tabPageIntents } from './campaign-path';

describe('isSafeCampaignPath', () => {
  it('放行本小程序页面路径（含 query）', () => {
    expect(isSafeCampaignPath('/pages/coupons/coupons')).toBe(true);
    expect(isSafeCampaignPath('/pages/coupons/coupons?from=banner')).toBe(true);
  });

  it('拒绝空值与非页面路径', () => {
    expect(isSafeCampaignPath(undefined)).toBe(false);
    expect(isSafeCampaignPath(null)).toBe(false);
    expect(isSafeCampaignPath('')).toBe(false);
    expect(isSafeCampaignPath('pages/coupons/coupons')).toBe(false);
  });

  it('拒绝外链与协议跳转', () => {
    expect(isSafeCampaignPath('https://evil.example.com/x')).toBe(false);
    expect(isSafeCampaignPath('javascript:alert(1)')).toBe(false);
    expect(isSafeCampaignPath('weixin://open')).toBe(false);
  });

  it('拒绝空白与反斜杠', () => {
    expect(isSafeCampaignPath('/pages/coupons/coupons id=1')).toBe(false);
    expect(isSafeCampaignPath('/pages\\coupons\\coupons')).toBe(false);
  });

  it('两侧空白 trim 后仍可判定', () => {
    expect(isSafeCampaignPath('  /pages/coupons/coupons  ')).toBe(true);
  });
});

describe('tabPageIntents', () => {
  it('orders filter/orderId 翻译为一次性 storage 意图（大小写归一）', () => {
    expect(tabPageIntents('/pages/orders/orders?filter=PENDING')).toEqual([
      { key: 'orders_pending_filter', value: 'pending' }
    ]);
    expect(tabPageIntents('/pages/orders/orders?orderId=abc%201')).toEqual([
      { key: 'orders_locate_order_id', value: 'abc 1' }
    ]);
  });

  it('index deviceId 翻译为 browse 意图，未知键不落盘', () => {
    expect(tabPageIntents('/pages/index/index?deviceId=EG1&foo=bar')).toEqual([
      { key: 'browse_device_id', value: 'EG1' }
    ]);
    expect(tabPageIntents('/pages/mine/mine?section=wallet')).toEqual([]);
    expect(tabPageIntents('/pages/orders/orders')).toEqual([]);
    expect(tabPageIntents(undefined)).toEqual([]);
  });
});
