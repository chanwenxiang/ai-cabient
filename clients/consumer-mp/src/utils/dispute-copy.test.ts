import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import {
  consumerDisputeReviewCopy,
  disputeAmountDiffNote,
  disputeWithdrawCopy
} from './dispute-copy';

/**
 * Phase 2.1（2026-11-03）C 端降噪钉测：后端 reason 会拼「｜设备原文：…」运维尾巴，
 * 消费端卡片必须只显示人话段（完整记录在争议详情/运营后台可见）。
 */
describe('consumerDisputeReviewCopy 设备原文剥离', () => {
  it('剥掉「｜设备原文：」及之后的运维细节（非 timeout 类 reason 兜底原样返回场景）', () => {
    const copy = consumerDisputeReviewCopy({
      reason:
        '识别上报的 classId 无法解析到我方 SKU（1 条）｜设备原文：再次确认｜开门后回调未确认:cam=1,reason=settle_budget;原图证据不足，保留复核',
      status: 'OPEN',
      billedAmountCents: 243,
      refundedAmountCents: 0,
      consumerReviewTitle: null,
      consumerReviewDetail: null
    } as never);
    expect(copy.detail).toBe('有 1 件商品暂未匹配到商品信息，工作人员正在核对，本次暂未扣款');
    expect(copy.detail).not.toContain('设备原文');
    expect(copy.detail).not.toContain('cam=1');
    expect(copy.detail).not.toContain('classId');
    expect(copy.detail).not.toContain('SKU');
    expect(copy.detail).not.toContain('我方');
  });

  it('后端派生字段含 classId / 我方 SKU 时同样脱敏', () => {
    const copy = consumerDisputeReviewCopy({
      reason: 'whatever',
      status: 'OPEN',
      billedAmountCents: 0,
      refundedAmountCents: 0,
      consumerReviewTitle: '账单审核中',
      consumerReviewDetail: '识别上报的 classId 无法解析到我方 SKU（2 条）｜设备原文：cam=1'
    } as never);
    expect(copy.detail).toBe('有 2 件商品暂未匹配到商品信息，工作人员正在核对，本次暂未扣款');
    expect(copy.detail).not.toContain('classId');
    expect(copy.detail).not.toContain('SKU');
  });

  it('timeout 类 reason 统一为固定用户文案（既有行为顺带钉住）', () => {
    const copy = consumerDisputeReviewCopy({
      reason: '识别超时（设备上报异常订单），已转人工审核，本次暂未扣款｜设备原文：cam=1',
      status: 'OPEN',
      billedAmountCents: 150,
      refundedAmountCents: 0,
      consumerReviewTitle: null,
      consumerReviewDetail: null
    } as never);
    expect(copy.detail).toBe('识别超时，本次暂未扣款，工作人员正在核对账单。');
    expect(copy.detail).not.toContain('设备原文');
  });

  it('后端派生字段优先级不受剥离影响', () => {
    const copy = consumerDisputeReviewCopy({
      reason: 'whatever',
      status: 'OPEN',
      billedAmountCents: 100,
      refundedAmountCents: 0,
      consumerReviewTitle: '账单审核中',
      consumerReviewDetail: '工作人员正在核对，完成后会通知你'
    } as never);
    expect(copy.title).toBe('账单审核中');
    expect(copy.detail).toBe('工作人员正在核对，完成后会通知你');
  });

  it('🔴 后端派生字段带设备原文尾巴时也必须剥掉（订单页真机回归）', () => {
    const copy = consumerDisputeReviewCopy({
      reason: 'whatever',
      status: 'OPEN',
      billedAmountCents: 0,
      refundedAmountCents: 0,
      consumerReviewTitle: '账单审核中',
      consumerReviewDetail:
        '识别超时（映射未按柜机当前模型人工复核，暂停结算），已转人工审核，本次暂未扣款｜设备原文：classesVersion=null verifiedVersion=null'
    } as never);
    expect(copy.title).toBe('账单审核中');
    expect(copy.detail).not.toContain('设备原文');
    expect(copy.detail).not.toContain('classesVersion');
    expect(copy.detail).not.toContain('verifiedVersion');
    expect(copy.detail).toContain('识别超时');
  });
});

/**
 * 2026-12-10 §17 观察 / §19 修复：
 * ① `resolvedConsumerDetail` 的第三支 `if (refunded > 0)` 不可达（前两支已全覆盖），已删；
 * ② `sumLineAmountCents` 遇非数字 `lineAmountCents` 得 `NaN`（`Math.max(0, NaN)` 仍是 NaN），
 *    会污染整条求和并让文案退化成「识别参考 —」——非有限值按 0 计。
 */
const source = readFileSync(new URL('./dispute-copy.ts', import.meta.url), 'utf8');

describe('dispute-copy · 已结案文案与金额求和（§17 观察）', () => {
  it('不可达的「已结案：已退款」分支已删', () => {
    expect(source).not.toContain('已结案：已退款');
  });

  it('已结案三分支语义不变（免单退款 / 扣款+退款 / 纯扣款）', () => {
    const base = {
      reason: '',
      status: 'RESOLVED',
      consumerReviewTitle: null,
      consumerReviewDetail: null
    };
    expect(
      consumerDisputeReviewCopy({
        ...base,
        billedAmountCents: 0,
        refundedAmountCents: 500
      } as never).detail
    ).toBe('已结案：已免单退款 ¥5.00');
    expect(
      consumerDisputeReviewCopy({
        ...base,
        billedAmountCents: 300,
        refundedAmountCents: 100
      } as never).detail
    ).toBe('已结案：扣款 ¥3.00，已退 ¥1.00');
    expect(
      consumerDisputeReviewCopy({
        ...base,
        billedAmountCents: 300,
        refundedAmountCents: 0
      } as never).detail
    ).toBe('已结案：最终扣款 ¥3.00');
  });

  it('🔴 suggestedItems 全是非数字金额 ⇒ 归零（不出「识别参考 —」的退化文案）', () => {
    const note = disputeAmountDiffNote({
      claimedAmountCents: 0,
      billedAmountCents: 0,
      suggestedItems: [{ lineAmountCents: 'abc' }, { lineAmountCents: null }]
    } as never);
    expect(note).toBe('');
  });

  it('🔴 混合合法与非数字金额 ⇒ 只累加合法值，不出现 NaN / 占位符', () => {
    const note = disputeAmountDiffNote({
      claimedAmountCents: 0,
      billedAmountCents: 0,
      suggestedItems: [{ lineAmountCents: 'abc' }, { lineAmountCents: 100 }]
    } as never);
    expect(note).toContain('¥1.00');
    expect(note).not.toContain('NaN');
    expect(note).not.toContain('—');
  });
});

describe('disputeWithdrawCopy · 撤回二次确认（已付/未付）', () => {
  it('已付：撤回不动钱，文案明示不再扣款或退款', () => {
    const copy = disputeWithdrawCopy({
      status: 'OPEN',
      billPaid: true,
      withdrawChargeAmountCents: 0
    });
    expect(copy?.canWithdraw).toBe(true);
    expect(copy?.paid).toBe(true);
    expect(copy?.content).toContain('不会再扣款或退款');
    expect(copy?.confirmText).toBe('确认撤回');
  });

  it('未付：确认框明示扣款金额与结案后果', () => {
    const copy = disputeWithdrawCopy({
      status: 'OPEN',
      billPaid: false,
      withdrawChargeAmountCents: 1234
    });
    expect(copy?.canWithdraw).toBe(true);
    expect(copy?.paid).toBe(false);
    expect(copy?.chargeAmountCents).toBe(1234);
    expect(copy?.content).toContain('尚未付款');
    expect(copy?.content).toContain('¥12.34');
    expect(copy?.content).toContain('争议随即结案');
    expect(copy?.confirmText).toBe('确认撤回并扣款');
  });

  it('billPaid 缺失/金额未知不给入口；非 OPEN 不展示撤回区', () => {
    expect(disputeWithdrawCopy({ status: 'OPEN' })?.canWithdraw).toBe(false);
    expect(
      disputeWithdrawCopy({ status: 'OPEN', billPaid: false, withdrawChargeAmountCents: 0 })
        ?.canWithdraw
    ).toBe(false);
    expect(disputeWithdrawCopy({ status: 'RESOLVED', billPaid: true })).toBeNull();
    expect(disputeWithdrawCopy(null)).toBeNull();
  });
});
