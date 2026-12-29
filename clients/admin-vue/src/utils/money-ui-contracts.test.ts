import { describe, expect, it } from 'vitest';
import { AdminEndpoints } from '@/api/endpoints';
import {
  buildDisputeResolveBody,
  buildDisputeVideoAck,
  buildLineWithdrawReviewBody,
  buildMerchantWithdrawReviewBody,
  buildOrderRefundBody,
  canCancelFailedLineWithdraw,
  canCancelFailedMerchantWithdraw,
  canRefundOrderStatus,
  canReviewLineWithdraw,
  canReviewMerchantWithdraw,
  canRetryLineWithdrawPayout,
  canRetryMerchantWithdrawPayout,
  refundReasonCodeLabel,
  refundReasonMappedRestore,
  refundResponsibilityLabel,
  runFundReviewBatch
} from './money-ui-contracts';

describe('money-ui-contracts · 订单退款', () => {
  it('仅 PAID/COMPLETED/DISPUTED/PARTIAL_REFUNDED 可退', () => {
    expect(canRefundOrderStatus('PAID')).toBe(true);
    expect(canRefundOrderStatus('COMPLETED')).toBe(true);
    expect(canRefundOrderStatus('DISPUTED')).toBe(true);
    expect(canRefundOrderStatus('PARTIAL_REFUNDED')).toBe(true);
    expect(canRefundOrderStatus('PENDING')).toBe(false);
    expect(canRefundOrderStatus('REFUNDED')).toBe(false);
    expect(canRefundOrderStatus(undefined)).toBe(false);
  });

  it('退款请求体含 reason + restoreInventory + responsibilityParty + reasonCode', () => {
    expect(
      buildOrderRefundBody({
        reason: '错识别',
        restoreInventory: true,
        responsibilityParty: 'PLATFORM',
        reasonCode: 'MISRECOGNITION'
      })
    ).toEqual({
      reason: '错识别',
      restoreInventory: true,
      responsibilityParty: 'PLATFORM',
      reasonCode: 'MISRECOGNITION'
    });
    // 破损强制不回库：显式 restoreInventory=true 也被归一化为 false
    expect(
      buildOrderRefundBody({
        reason: '商品破损',
        restoreInventory: true,
        responsibilityParty: 'MERCHANT',
        reasonCode: 'DAMAGED'
      })
    ).toEqual({
      reason: '商品破损',
      restoreInventory: false,
      responsibilityParty: 'MERCHANT',
      reasonCode: 'DAMAGED'
    });
  });

  it('原因代码映射压过显式回库开关（订单侧与争议侧同口径）', () => {
    expect(refundReasonMappedRestore('NOT_TAKEN')).toBe(true);
    expect(refundReasonMappedRestore('KEPT_GOODS')).toBe(false);
    expect(refundReasonMappedRestore('EXPIRED')).toBe(false);
    expect(refundReasonMappedRestore('OTHER')).toBeNull();
    expect(refundReasonMappedRestore('NOPE')).toBeNull();
    expect(refundReasonMappedRestore(undefined)).toBeNull();
    // 代码说已拿走不回库、开关勾回库 ⇒ 下发 false；代码说未拿走回库、开关关 ⇒ 下发 true
    expect(
      buildOrderRefundBody({
        reason: '已拿走',
        restoreInventory: true,
        responsibilityParty: 'MERCHANT',
        reasonCode: 'KEPT_GOODS'
      }).restoreInventory
    ).toBe(false);
    expect(
      buildOrderRefundBody({
        reason: '未拿走',
        restoreInventory: false,
        responsibilityParty: 'PLATFORM',
        reasonCode: 'NOT_TAKEN'
      }).restoreInventory
    ).toBe(true);
    // OTHER 无映射结论 ⇒ 用显式开关
    expect(
      buildOrderRefundBody({
        reason: '其他原因',
        restoreInventory: true,
        responsibilityParty: 'MERCHANT',
        reasonCode: 'OTHER'
      }).restoreInventory
    ).toBe(true);
    expect(refundResponsibilityLabel('PLATFORM')).toBe('平台');
    expect(refundReasonCodeLabel('DAMAGED')).toContain('强制不回库');
  });

  it('退款端点落在订单 refund 动作', () => {
    expect(AdminEndpoints.orderRefund('ORD-1')).toBe('/api/v2/ops/admin/orders/ORD-1/refund');
  });
});

describe('money-ui-contracts · 争议结案', () => {
  it('ADJUST/CONFIRM 带 items；KEEP/WAIVE 强制空 items', () => {
    const items = [{ skuId: 'S1', quantity: 1 }];
    const party = { responsibilityParty: 'PLATFORM', reasonCode: 'MISRECOGNITION' } as const;
    expect(
      buildDisputeResolveBody({ resolutionType: 'ADJUST', restoreInventory: true, items, ...party })
    ).toEqual({
      resolutionType: 'ADJUST',
      restoreInventory: true,
      items,
      ...party
    });
    // MISRECOGNITION 映射的有效回库结论胜出（与后端 RefundInventoryPolicy 同口径），
    // 即便请求未显式传 restoreInventory 也下发映射后的 true
    expect(buildDisputeResolveBody({ resolutionType: 'CONFIRM', items, ...party })).toEqual({
      resolutionType: 'CONFIRM',
      restoreInventory: true,
      items,
      ...party
    });
    expect(
      buildDisputeResolveBody({
        resolutionType: 'KEEP',
        items: [{ skuId: 'ignored', quantity: 9 }],
        responsibilityParty: 'CONSUMER',
        reasonCode: 'OTHER'
      })
    ).toEqual({
      resolutionType: 'KEEP',
      restoreInventory: undefined,
      items: [],
      responsibilityParty: 'CONSUMER',
      reasonCode: 'OTHER'
    });
    // 过期强制不回库
    expect(
      buildDisputeResolveBody({
        resolutionType: 'WAIVE',
        restoreInventory: true,
        responsibilityParty: 'MERCHANT',
        reasonCode: 'EXPIRED'
      })
    ).toEqual({
      resolutionType: 'WAIVE',
      restoreInventory: false,
      items: [],
      responsibilityParty: 'MERCHANT',
      reasonCode: 'EXPIRED'
    });
  });

  it('驳回理由字段名对齐后端 ResolveDisputeRequest.rejectReason（非 reason）', () => {
    const party = { responsibilityParty: 'CONSUMER', reasonCode: 'OTHER' } as const;
    expect(
      buildDisputeResolveBody({
        resolutionType: 'KEEP',
        rejectReason: '  经核实维持原账单  ',
        ...party
      })
    ).toEqual({
      resolutionType: 'KEEP',
      restoreInventory: undefined,
      items: [],
      ...party,
      rejectReason: '经核实维持原账单'
    });
    // 空/纯空白不下发，避免空串覆盖后端默认文案
    expect(
      buildDisputeResolveBody({ resolutionType: 'KEEP', rejectReason: '   ', ...party })
    ).toEqual({
      resolutionType: 'KEEP',
      restoreInventory: undefined,
      items: [],
      ...party
    });
  });

  it('结案端点落在 disputes resolve', () => {
    expect(AdminEndpoints.disputeResolve('T-99')).toBe('/api/v2/ops/disputes/T-99/resolve');
  });

  it('录像核验互斥：有录像只发 videoReviewed，无录像只发 noVideoAck', () => {
    expect(
      buildDisputeVideoAck({ hasVideo: true, videoReviewed: true, noVideoAck: false })
    ).toEqual({ videoReviewed: true });
    expect(
      buildDisputeVideoAck({ hasVideo: false, videoReviewed: false, noVideoAck: true })
    ).toEqual({ noVideoAck: true });
    // 旧 UI 双勾残留也不得同时下发两字段（后端 400 录像核验冲突）
    expect(buildDisputeVideoAck({ hasVideo: true, videoReviewed: true, noVideoAck: true })).toEqual(
      { videoReviewed: true }
    );
    expect(
      buildDisputeVideoAck({ hasVideo: false, videoReviewed: true, noVideoAck: true })
    ).toEqual({ noVideoAck: true });
    // 未按对应要求勾选 ⇒ fail-closed
    expect(
      buildDisputeVideoAck({ hasVideo: true, videoReviewed: false, noVideoAck: true })
    ).toBeNull();
    expect(
      buildDisputeVideoAck({ hasVideo: false, videoReviewed: true, noVideoAck: false })
    ).toBeNull();
  });
});

describe('money-ui-contracts · 商户提现审核', () => {
  it('审核/重试/取消解冻按状态+权限双条件', () => {
    expect(canReviewMerchantWithdraw('PENDING_REVIEW', true)).toBe(true);
    expect(canReviewMerchantWithdraw('PENDING_REVIEW', false)).toBe(false);
    expect(canReviewMerchantWithdraw('APPROVED', true)).toBe(false);

    expect(canRetryMerchantWithdrawPayout('APPROVED', true)).toBe(true);
    expect(canRetryMerchantWithdrawPayout('FAILED', true)).toBe(true);
    expect(canRetryMerchantWithdrawPayout('PENDING_REVIEW', true)).toBe(false);
    expect(canRetryMerchantWithdrawPayout('FAILED', false)).toBe(false);

    expect(canCancelFailedMerchantWithdraw('FAILED', true)).toBe(true);
    expect(canCancelFailedMerchantWithdraw('APPROVED', true)).toBe(false);
  });

  it('审核请求体 approve + 固定 remark（含批量）', () => {
    expect(buildMerchantWithdrawReviewBody(true)).toEqual({
      approve: true,
      remark: '审核通过'
    });
    expect(buildMerchantWithdrawReviewBody(false)).toEqual({
      approve: false,
      remark: '审核驳回'
    });
    expect(buildMerchantWithdrawReviewBody(true, { batch: true })).toEqual({
      approve: true,
      remark: '批量审核通过'
    });
    expect(buildMerchantWithdrawReviewBody(false, { batch: true })).toEqual({
      approve: false,
      remark: '批量审核驳回'
    });
  });

  it('提现审核端点落在 merchant-withdraws review', () => {
    expect(AdminEndpoints.merchantWithdrawReview(42)).toBe(
      '/api/v2/ops/admin/merchant-withdraws/42/review'
    );
  });
});

describe('money-ui-contracts · 线长提现（审计 P2-15 契约单点化）', () => {
  it('canReviewLineWithdraw 与商户版同语义（PENDING_REVIEW + 权限）', () => {
    expect(canReviewLineWithdraw('PENDING_REVIEW', true)).toBe(true);
    expect(canReviewLineWithdraw('PENDING_REVIEW', false)).toBe(false);
    expect(canReviewLineWithdraw('APPROVED', true)).toBe(false);
  });

  it('canRetryLineWithdrawPayout 仅 APPROVED/FAILED 可重试', () => {
    expect(canRetryLineWithdrawPayout('APPROVED', true)).toBe(true);
    expect(canRetryLineWithdrawPayout('FAILED', true)).toBe(true);
    expect(canRetryLineWithdrawPayout('PENDING_REVIEW', true)).toBe(false);
    expect(canRetryLineWithdrawPayout('FAILED', false)).toBe(false);
  });

  it('canCancelFailedLineWithdraw 仅 FAILED 可取消', () => {
    expect(canCancelFailedLineWithdraw('FAILED', true)).toBe(true);
    expect(canCancelFailedLineWithdraw('APPROVED', true)).toBe(false);
  });

  it('buildLineWithdrawReviewBody 与商户版同文案（单条/批量）', () => {
    expect(buildLineWithdrawReviewBody(true)).toEqual({ approve: true, remark: '审核通过' });
    expect(buildLineWithdrawReviewBody(false)).toEqual({ approve: false, remark: '审核驳回' });
    expect(buildLineWithdrawReviewBody(true, { batch: true })).toEqual({
      approve: true,
      remark: '批量审核通过'
    });
    expect(buildLineWithdrawReviewBody(false, { batch: true })).toEqual({
      approve: false,
      remark: '批量审核驳回'
    });
  });
});

describe('money-ui-contracts · 资金审核批量执行必须串行（2026-10-20 决策 C）', () => {
  it('并发度恒为 1：前一条 settle 后才发下一条', async () => {
    const trace: string[] = [];
    let inFlight = 0;
    let maxInFlight = 0;
    const targets = [{ id: 'A' }, { id: 'B' }, { id: 'C' }];
    const res = await runFundReviewBatch(
      targets,
      (row) => row.id,
      async (row) => {
        inFlight += 1;
        maxInFlight = Math.max(maxInFlight, inFlight);
        trace.push(`start:${row.id}`);
        await Promise.resolve(); // 让出事件循环：并发实现会在这里交错
        if (row.id === 'B') {
          inFlight -= 1;
          throw new Error('该提现单已有出款在进行中');
        }
        trace.push(`end:${row.id}`);
        inFlight -= 1;
      }
    );
    expect(maxInFlight).toBe(1);
    // 串行顺序 + 失败不中断后续条目（B 只有 start 没有 end）
    expect(trace).toEqual(['start:A', 'end:A', 'start:B', 'start:C', 'end:C']);
    expect(res).toEqual({
      total: 3,
      ok: 2,
      failures: ['B：该提现单已有出款在进行中']
    });
  });

  it('全成功 ⇒ failures 空数组（View 据此决定 success/warning 文案）', async () => {
    const res = await runFundReviewBatch(
      [{ id: 'A' }, { id: 'B' }],
      (row) => row.id,
      async () => undefined
    );
    expect(res.ok).toBe(2);
    expect(res.failures).toEqual([]);
  });

  it('非 Error 抛错也要记名（不能只留「操作失败」这种无主文案）', async () => {
    const res = await runFundReviewBatch(
      [{ id: 'R-001' }],
      (row) => row.id,
      async () => {
        throw '审核服务繁忙';
      }
    );
    expect(res.ok).toBe(0);
    expect(res.failures).toEqual(['R-001：审核服务繁忙']);
    // 非中文技术抛错净化为兜底文案，但仍带行标识记名
    const enRes = await runFundReviewBatch(
      [{ id: 'R-002' }],
      (row) => row.id,
      async () => {
        throw 'boom';
      }
    );
    expect(enRes.failures).toEqual(['R-002：审核请求失败']);
  });
});
