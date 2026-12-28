import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-28 C 面审查回归钉（我的/余额/充值/券/积分/会员/消息）：
 * 金额快照、未知不假 0、失败态不冒充空态、入口档位与文案口径。
 */
const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8');
const recharge = read('./recharge.vue');
const mine = read('../mine/mine.vue');
const coupons = read('../coupons/coupons.vue');
const member = read('../member/index.vue');
const messages = read('../messages/messages.vue');

describe('C 面审查 2026-12-28', () => {
  it('微信充值金额在订阅弹窗前快照，提交前复检上限', () => {
    expect(recharge).toContain('const amountCents = selectedAmountCents.value;');
    expect(recharge).toContain('runWeChatRecharge(amountCents, key)');
    expect(recharge).not.toContain('runWeChatRecharge(selectedAmountCents.value');
    expect(recharge).toContain('function validRechargeAmount(amountCents: number)');
  });

  it('余额未知不显假 ¥0.00（我的/充值）', () => {
    expect(mine).toContain('hasKnownAccountBalance(acc)');
    expect(recharge).toContain('const balanceKnown = hasKnownAccountBalance(acc);');
    expect(recharge).not.toContain('balanceCents');
    expect(recharge).not.toContain("const frozenYuan = ref('¥0.00');");
  });

  it('优惠券过期时间已过不报可使用；会员/我的券入口落可用档', () => {
    expect(coupons).toContain('function isExpiredByTime(c: CouponDto)');
    expect(member).toContain('/pages/coupons/coupons?tab=UNUSED');
    expect(mine).toContain('/pages/coupons/coupons?tab=UNUSED');
  });

  it('消息待支付数/偏好失败是未知态，不假 0 不藏卡', () => {
    expect(messages).toContain('const pendingCount = ref<number | null>(null);');
    expect(messages).toContain('prefsLoadFailed');
    expect(messages).not.toContain("{ count: 0 }, '待支付数'");
  });
});
