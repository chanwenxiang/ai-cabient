import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-10 §24 回归钉：券列表有界上限的客户端明示。
 *
 * 后端 `CouponService.LIST_MAX = 200` 给「我的券」列表查询加了 LIMIT（原先无上限，券多的用户
 * 每次切页签都是整库拉取）；前端在条数达到上限时必须明示截断（缺陷类门禁 G「静默截断」口径），
 * 否则用户以为看到的是全量。
 */
const source = readFileSync(new URL('./coupons.vue', import.meta.url), 'utf8');

describe('coupons.vue · §24 列表有界明示', () => {
  it('上限常量与后端 LIST_MAX 对齐', () => {
    expect(source).toContain('const COUPON_LIST_CAP = 200;');
    expect(source).toContain('CouponService.LIST_MAX');
  });

  it('达到上限时渲染截断提示', () => {
    expect(source).toContain('v-if="list.length >= COUPON_LIST_CAP"');
    expect(source).toContain('仅显示最近 {{ COUPON_LIST_CAP }} 张优惠券');
    expect(source).toContain('.list-caption');
  });
});
