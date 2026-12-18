import { describe, expect, it } from 'vitest';
import {
  discountBpsToZhe,
  discountZheText,
  zheToDiscountBps
} from '@/utils/display';

/**
 * N1 回归防护（2026-12-18 审查）。
 *
 * 后端权威口径（PromotionPricingService.priceOf）：
 *   price = base * (10000 - discountBps) / 10000
 * 即 discountBps 是「减掉的万分比」：8.5 折（付 85%）⇒ 1500。
 * 历史前端曾按「实付万分比」（8.5 ⇒ 8500）换算，方向相反 → 8.5 折实际按 1.5 折收款。
 */

/** 复刻后端结算公式：给定「折」和原价，返回实付分。 */
function backendPriceCents(zhe: number, baseCents: number): number {
  const bps = zheToDiscountBps(zhe);
  return Math.floor((baseCents * (10_000 - bps)) / 10_000);
}

describe('discount bps ↔ 折（减掉万分比口径）', () => {
  it('8.5 折编码为 1500（减 15%），而非 8500', () => {
    expect(zheToDiscountBps(8.5)).toBe(1500);
  });

  it('1500 显示为 8.5 折', () => {
    expect(discountBpsToZhe(1500)).toBeCloseTo(8.5, 6);
    expect(discountZheText(1500)).toBe('8.5 折');
  });

  it('折 → bps → 折 往返一致', () => {
    for (const zhe of [9.8, 9, 8.5, 7, 5, 3, 1.5]) {
      expect(discountBpsToZhe(zheToDiscountBps(zhe))).toBeCloseTo(zhe, 6);
    }
  });

  it('与后端 priceOf 对拍：8.5 折实付为原价 85%（不是 15%）', () => {
    // 999 分 @8.5 折 → 849（对齐 PromotionPricingServiceTest 钉死的断言）
    expect(backendPriceCents(8.5, 999)).toBe(849);
    // 不是 999*0.15=149（旧 bug 会算出这个）
    expect(backendPriceCents(8.5, 999)).not.toBe(149);
  });

  it('一口价 5 折 = 50%；9.5 折 = 95%（验证方向不再反转）', () => {
    expect(backendPriceCents(5, 1000)).toBe(500);
    expect(backendPriceCents(9.5, 1000)).toBe(950);
    expect(backendPriceCents(0.5, 1000)).toBe(50);
  });
});
