import { describe, expect, it } from 'vitest';
import {
  isMerchantBearerExpired,
  merchantExpiresAtMs,
  parseMerchantExpiresAt
} from './merchant-session';

/**
 * 商户端 token 过期门（批次A 2026-12-24 审查：此前商户端不落 expires、
 * getToken 不判过期，与消费端 consumer-session 不对称）。
 */
describe('merchant-session 过期门', () => {
  it('parseMerchantExpiresAt：数字串可解析，无效/缺失 → 0（不判过期）', () => {
    expect(parseMerchantExpiresAt('1794379812000')).toBe(1794379812000);
    expect(parseMerchantExpiresAt('')).toBe(0);
    expect(parseMerchantExpiresAt(null)).toBe(0);
    expect(parseMerchantExpiresAt(undefined)).toBe(0);
    expect(parseMerchantExpiresAt('not-a-number')).toBe(0);
  });

  it('isMerchantBearerExpired：expiresAt=0 不判过期，到期（含恰好到期）判过期', () => {
    expect(isMerchantBearerExpired(0, 1_000_000)).toBe(false);
    expect(isMerchantBearerExpired(2_000_000, 1_000_000)).toBe(false);
    expect(isMerchantBearerExpired(1_000_000, 1_000_000)).toBe(true);
    expect(isMerchantBearerExpired(999_999, 1_000_000)).toBe(true);
  });

  it('merchantExpiresAtMs：合法秒数换算毫秒时刻，非法/缺失 → null（fail-open）', () => {
    expect(merchantExpiresAtMs(1800, 1_000_000)).toBe(1_000_000 + 1800_000);
    expect(merchantExpiresAtMs(undefined, 1_000_000)).toBeNull();
    expect(merchantExpiresAtMs(null, 1_000_000)).toBeNull();
    expect(merchantExpiresAtMs(0, 1_000_000)).toBeNull();
    expect(merchantExpiresAtMs(-5, 1_000_000)).toBeNull();
    expect(merchantExpiresAtMs(Number.NaN, 1_000_000)).toBeNull();
  });
});
