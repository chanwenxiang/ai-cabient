import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-25 consumer-mp 关键信息缺失审查回归钉。
 * 字段均已由后端 DTO 下发（DisputeTicketDto/CouponDto/BalanceTransactionDto 等），
 * 本批只补前端展示与假 0；源码断言口径与同目录既有 *-test.ts 一致。
 */
const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const orders = read('./orders/orders.vue');
const orderDetail = read('./order-detail/order-detail.vue');
const dispute = read('./dispute/detail.vue');
const balance = read('./balance/balance.vue');
const coupons = read('./coupons/coupons.vue');
const points = read('./points/points.vue');
const redeem = read('./points/redeem.vue');
const recharge = read('./recharge/recharge.vue');
const member = read('./member/index.vue');
const marketing = read('./marketing/index.vue');
const feedback = read('./feedback/feedback.vue');
const result = read('./result/result.vue');

describe('订单/争议关键信息', () => {
  it('订单列表活动优惠有标签，争议卡带柜机名/金额/SLA', () => {
    expect(orders).toContain('活动减{{ fmtMoney(o.activityDiscountCents) }}');
    expect(orders).toContain('disputeMetaText(d)');
    expect(orders).toContain('d.deviceName || String(d.deviceId)');
    expect(orders).toContain('d.slaDueAt');
  });
  it('争议详情柜机名优先、关联订单/参考金额/已退/SLA 可见，不露裸 skuId', () => {
    expect(dispute).toContain('ticket.deviceName || ticket.deviceId');
    expect(dispute).toContain('ticket.claimedAmountCents');
    expect(dispute).toContain('ticket.refundedAmountCents');
    expect(dispute).toContain('ticket.slaDueAt');
    expect(dispute).not.toContain('line.skuName || line.skuId');
    expect(dispute).not.toContain('fmtMoney(ticket.billedAmountCents ?? 0)');
  });
  it('争议时间线结案文案括号防 || 吞标签（2026-12-27 审查）', () => {
    expect(dispute).toContain(
      '(t.billedAmountCents != null ? `最终扣款 ${fmtMoney(t.billedAmountCents)}`'
    );
    expect(dispute).not.toContain(
      't.consumerStatusLabel || t.consumerReviewDetail || t.billedAmountCents != null'
    );
  });
  it('订单详情下单/扣款分开、商户/余额变动/发票状态可见', () => {
    expect(orderDetail).toContain('下单时间');
    expect(orderDetail).not.toContain('order?.paidAt || order?.payTime || order?.createdAt');
    expect(orderDetail).toContain('order.merchantName');
    expect(orderDetail).toContain('order.balanceBeforeCents');
    expect(orderDetail).toContain('consumerApi.listMyInvoices()');
    expect(orderDetail).toContain('invoiceInfoText');
  });
  it('结果页商品图/商户/下单时间', () => {
    expect(result).toContain('absoluteImageUrl(line.imageUrl)');
    expect(result).toContain('order.merchantName');
    expect(result).toContain('order.createdAt');
  });
});

describe('钱包/券/积分关键信息与假 0', () => {
  it('余额流水带 reason，冻结时带总余额（可用+冻结派生，不直读账面 balanceCents）', () => {
    expect(balance).toContain('item.reason');
    expect(balance).toContain('totalCents');
    expect(balance).toContain('availableCents(acc) + frozen');
    expect(balance).not.toMatch(/fmtMoney\([^)]*\bbalanceCents\b/);
  });
  it('优惠券使用/领取时间与状态徽标', () => {
    expect(coupons).toContain('c.usedAt');
    expect(coupons).toContain('c.receivedAt');
    expect(coupons).toContain('可使用');
  });
  it('积分倍率/明细分不伪造，兑换带限兑与券名', () => {
    expect(points).not.toContain('summary.pointsRate ?? 1');
    expect(points).toContain("l.points == null ? '—'");
    expect(redeem).toContain('item.perUserLimit');
    expect(redeem).toContain('item.couponName');
    expect(redeem).not.toContain('{{ costOf(item) }} 积分');
  });
  it('充值余额首载不假 0，退余额带原因/审核时间', () => {
    expect(recharge).toContain("const balanceYuan = ref('—')");
    expect(recharge).toContain('r.reason');
    expect(recharge).toContain('r.reviewedAt');
  });
  it('会员/活动券数未知不假 0，会员带累计积分/入会/minPoints', () => {
    expect(member).toContain('ref<number | null>(null)');
    expect(member).toContain('profile.totalPoints');
    expect(member).toContain('profile.createdAt');
    expect(member).toContain('lv.minPoints');
    expect(marketing).toContain('ref<number | null>(null)');
    expect(marketing).not.toContain('couponCount.value = 0');
  });
  it('反馈带处理时间', () => {
    expect(feedback).toContain('item.handledAt');
  });
});
