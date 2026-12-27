import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** 2026-12-27 P3 回归钉：pointsCost 缺失按积分未知禁用，不按 0 可兑换。 */
const redeem = readFileSync(new URL('./redeem.vue', import.meta.url), 'utf8');

describe('积分兑换 pointsCost 缺失', () => {
  it('costOf 缺失/非法返回 null，按钮禁用并显积分未知', () => {
    expect(redeem).toContain('function costOf(item: PointsRedeemItemDto): number | null');
    expect(redeem).toContain('costOf(item) == null');
    expect(redeem).toContain('积分未知');
    expect(redeem).not.toContain('return item.pointsCost ?? 0;');
  });
  it('redeem 入口缺失直接拒绝，确认面用校验后 cost', () => {
    expect(redeem).toContain('该兑换项积分信息缺失，暂不可兑换');
    expect(redeem).toContain('将消耗 ${cost} 积分');
  });
});
