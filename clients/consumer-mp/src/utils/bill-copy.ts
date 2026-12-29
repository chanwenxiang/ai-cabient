/**
 * 账单/退款展示文案纯函数（2026-12-24 文案合规+体验批）。
 *
 * 数据面约束：OrderDetailDto 只有 member/activity/coupon 三档优惠金额，
 * 没有「优惠未用原因 / 券门槛 / 临期价 / 积分抵扣」字段。前端只能按已有字段
 * 推导可证结论：活动与券不可叠加（shared-types 注释明示）；全档为 0 时只能
 * 列举可能原因，不得断言具体是未满门槛还是范围/有效期问题。
 */

export interface DiscountFields {
  grossCents?: number | null;
  totalCents?: number | null;
  memberDiscountCents?: number | null;
  activityDiscountCents?: number | null;
  couponDiscountCents?: number | null;
}

function cents(v: number | null | undefined): number {
  const n = Number(v ?? 0);
  return Number.isFinite(n) && n > 0 ? n : 0;
}

/** 优惠未用/未叠加解释行；无可解释情形返回空串（不占行）。 */
export function discountUnusedHint(d: DiscountFields): string {
  const member = cents(d.memberDiscountCents);
  const activity = cents(d.activityDiscountCents);
  const coupon = cents(d.couponDiscountCents);
  if (activity > 0 && coupon === 0) {
    return '本单已享活动优惠，活动价与优惠券不可叠加，优惠券未在本单使用';
  }
  if (member === 0 && activity === 0 && coupon === 0 && cents(d.grossCents) > 0) {
    return '本单未使用优惠：未命中活动价/会员价/临期价，或优惠券未满足使用条件（如未满门槛、适用范围或有效期）';
  }
  return '';
}

/**
 * 退款渠道 + 预计到账口径；payChannel 为原支付渠道（BALANCE/WECHAT/ALIPAY）。
 * 支付宝包内不得渲染竞品品牌（历史微信单在支付宝端也可能被查到）：
 * platform='alipay' 时微信渠道一律中性表述为「原支付渠道原路退回」。
 */
export function refundChannelHint(
  payChannel: string | null | undefined,
  platform: 'wechat' | 'alipay' | 'other' = 'other'
): string {
  const ch = String(payChannel || '').toUpperCase();
  if (ch === 'BALANCE') return '退款渠道：账户余额 · 即时到账';
  if (ch === 'WECHAT' && platform === 'alipay')
    return '退款渠道：原支付渠道原路退回 · 预计 1-7 个工作日到账（以原渠道处理为准）';
  // #ifndef MP-ALIPAY
  if (ch === 'WECHAT') return '退款渠道：微信原路退回 · 预计 1-7 个工作日到账（以微信处理为准）';
  // #endif
  if (ch === 'ALIPAY')
    return '退款渠道：支付宝原路退回 · 预计 1-7 个工作日到账（以支付宝处理为准）';
  return '退款渠道：原支付渠道原路退回 · 渠道退款预计 1-7 个工作日到账，余额退款即时到账';
}
