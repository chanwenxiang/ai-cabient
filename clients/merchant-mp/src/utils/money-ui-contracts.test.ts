import { describe, expect, it } from 'vitest';
import {
  buildMerchantDisputeResolveBody,
  buildWalletWithdrawBody,
  buildWalletWithdrawRequestNo,
  canReplyMerchantDispute,
  canResolveMerchantDispute,
  canSubmitMerchantDisputeResolve,
  classifyWithdrawSubmitError,
  isTerminalDisputeStatus,
  isTerminalWithdrawStatus,
  isWithdrawPayoutPending,
  shouldRequireWithdrawMerchantId,
  validateWalletWithdrawAmount,
  validateWalletWithdrawMerchant
} from './money-ui-contracts';

describe('money-ui-contracts · 钱包提现', () => {
  it('金额校验：非法 / 超额', () => {
    expect(validateWalletWithdrawAmount({ amountCents: null, availableCents: 100 })).toBe(
      'INVALID_AMOUNT'
    );
    expect(validateWalletWithdrawAmount({ amountCents: 0, availableCents: 100 })).toBe(
      'INVALID_AMOUNT'
    );
    expect(validateWalletWithdrawAmount({ amountCents: -1, availableCents: 100 })).toBe(
      'INVALID_AMOUNT'
    );
    expect(validateWalletWithdrawAmount({ amountCents: 101, availableCents: 100 })).toBe(
      'EXCEEDS_AVAILABLE'
    );
    expect(validateWalletWithdrawAmount({ amountCents: 50, availableCents: 100 })).toBeNull();
    // 非整数分 / 可用余额未知不得假放行
    expect(validateWalletWithdrawAmount({ amountCents: 50.5, availableCents: 100 })).toBe(
      'INVALID_AMOUNT'
    );
    expect(validateWalletWithdrawAmount({ amountCents: 50, availableCents: Number.NaN })).toBe(
      'EXCEEDS_AVAILABLE'
    );
  });

  it('仅商户角色且绑定数>1 必须选商户', () => {
    expect(shouldRequireWithdrawMerchantId({ role: 'merchant', boundMerchantCount: 2 })).toBe(true);
    expect(shouldRequireWithdrawMerchantId({ role: 'merchant', boundMerchantCount: 1 })).toBe(
      false
    );
    expect(shouldRequireWithdrawMerchantId({ role: 'line', boundMerchantCount: 9 })).toBe(false);
    expect(
      validateWalletWithdrawMerchant({
        role: 'merchant',
        boundMerchantCount: 2,
        merchantId: ''
      })
    ).toBe('MERCHANT_REQUIRED');
    expect(
      validateWalletWithdrawMerchant({
        role: 'merchant',
        boundMerchantCount: 2,
        merchantId: 'M1'
      })
    ).toBeNull();
  });

  it('requestNo = 纯数字 nowMs + 数字后缀', () => {
    expect(
      buildWalletWithdrawRequestNo({ prefix: 'MW-', nowMs: 1700000000000, randomSuffix: 'abc12' })
    ).toBe('1700000000000000012');
    expect(buildWalletWithdrawRequestNo({ nowMs: 1700000000000, randomSuffix: '99' })).toBe(
      '1700000000000000099'
    );
  });

  it('提现体：多商户带 merchantId；单商户/线长不带', () => {
    expect(
      buildWalletWithdrawBody({
        role: 'merchant',
        amountCents: 100,
        requestNo: 'MW-1',
        merchantId: 'M1',
        boundMerchantCount: 2
      })
    ).toEqual({ amountCents: 100, requestNo: 'MW-1', merchantId: 'M1' });
    expect(
      buildWalletWithdrawBody({
        role: 'merchant',
        amountCents: 100,
        requestNo: 'MW-1',
        merchantId: 'M1',
        boundMerchantCount: 1
      })
    ).toEqual({ amountCents: 100, requestNo: 'MW-1' });
    expect(
      buildWalletWithdrawBody({
        role: 'line',
        amountCents: 50,
        requestNo: 'MP-1',
        boundMerchantCount: 0
      })
    ).toEqual({ amountCents: 50, requestNo: 'MP-1' });
  });

  it('提现终态：PAID/REJECTED/FAILED', () => {
    expect(isTerminalWithdrawStatus('PAID')).toBe(true);
    expect(isTerminalWithdrawStatus('rejected')).toBe(true);
    expect(isTerminalWithdrawStatus('FAILED')).toBe(true);
    expect(isTerminalWithdrawStatus('PENDING_REVIEW')).toBe(false);
  });

  it('MA-514：在途判定——未终态单存在即禁止再次发起', () => {
    expect(isWithdrawPayoutPending([])).toBe(false);
    expect(isWithdrawPayoutPending([{ status: 'PAID' }, { status: 'FAILED' }])).toBe(false);
    // PAYING / APPROVED / PENDING_REVIEW / 未知状态都算在途
    expect(isWithdrawPayoutPending([{ status: 'PAID' }, { status: 'PAYING' }])).toBe(true);
    expect(isWithdrawPayoutPending([{ status: 'PENDING_REVIEW' }])).toBe(true);
    expect(isWithdrawPayoutPending([{ status: 'APPROVED' }])).toBe(true);
    expect(isWithdrawPayoutPending([{ status: undefined }])).toBe(true);
  });

  it('MA-514：提交失败分类——202 必须保留幂等键', () => {
    expect(classifyWithdrawSubmitError({ status: 202 })).toBe('PAYOUT_PENDING');
    // 传输层结果未知（无 status）不能被当成业务失败清键
    expect(classifyWithdrawSubmitError({ status: undefined, retriableTransport: true })).toBe(
      'RETRYABLE_TRANSPORT'
    );
    expect(classifyWithdrawSubmitError({ status: 500 })).toBe('RETRYABLE_TRANSPORT');
    expect(classifyWithdrawSubmitError({ status: 502, retriableTransport: false })).toBe(
      'RETRYABLE_TRANSPORT'
    );
    // 业务驳回（余额不足/超限/409）服务端必然未受理 ⇒ 换新键
    expect(classifyWithdrawSubmitError({ status: 409 })).toBe('BUSINESS_REJECTED');
    expect(classifyWithdrawSubmitError({ status: 400 })).toBe('BUSINESS_REJECTED');
    expect(classifyWithdrawSubmitError({})).toBe('BUSINESS_REJECTED');
  });
});

describe('money-ui-contracts · 争议结案', () => {
  it('MA-513：结案体必须带录像核验字段（有录像⇒videoReviewed，无录像⇒noVideoAck）', () => {
    expect(
      buildMerchantDisputeResolveBody({
        resolutionType: 'KEEP',
        videoReviewRequired: true,
        acknowledged: true
      })
    ).toEqual({ resolutionType: 'KEEP', videoReviewed: true });
    expect(
      buildMerchantDisputeResolveBody({
        resolutionType: 'CONFIRM',
        videoReviewRequired: false,
        acknowledged: true
      })
    ).toEqual({ resolutionType: 'CONFIRM', noVideoAck: true });
    expect(
      buildMerchantDisputeResolveBody({
        resolutionType: 'WAIVE',
        videoReviewRequired: true,
        acknowledged: true
      })
    ).toEqual({ resolutionType: 'WAIVE', restoreInventory: false, videoReviewed: true });
    // 互斥：两个字段绝不同时出现
    const body = buildMerchantDisputeResolveBody({
      resolutionType: 'KEEP',
      videoReviewRequired: true,
      acknowledged: true
    });
    expect(body?.noVideoAck).toBeUndefined();
  });

  it('M-3：按确认清单结案必须带 items（过滤空/0 数量行）', () => {
    const body = buildMerchantDisputeResolveBody({
      resolutionType: 'CONFIRM',
      videoReviewRequired: true,
      acknowledged: true,
      items: [
        { skuId: 'SKU-1', quantity: 2 },
        { skuId: ' ', quantity: 1 },
        { skuId: 'SKU-2', quantity: 0 }
      ]
    });
    expect(body).toEqual({
      resolutionType: 'CONFIRM',
      videoReviewed: true,
      items: [{ skuId: 'SKU-1', quantity: 2 }]
    });
  });

  it('MA-513：未勾选 / 判据未知 ⇒ 不可提交（fail-closed，反假绿）', () => {
    // 旧实现只发 resolutionType，测试还把它断言成正确——正是这条假绿让 100% 400 的缺陷溜过去
    expect(buildMerchantDisputeResolveBody({ resolutionType: 'KEEP' })).toBeNull();
    expect(
      buildMerchantDisputeResolveBody({
        resolutionType: 'WAIVE',
        videoReviewRequired: true,
        acknowledged: false
      })
    ).toBeNull();
    expect(
      buildMerchantDisputeResolveBody({
        resolutionType: 'KEEP',
        videoReviewRequired: null,
        acknowledged: true
      })
    ).toBeNull();
    expect(
      buildMerchantDisputeResolveBody({
        resolutionType: 'KEEP',
        videoReviewRequired: undefined,
        acknowledged: true
      })
    ).toBeNull();

    expect(canSubmitMerchantDisputeResolve({ videoReviewRequired: true, acknowledged: true })).toBe(
      true
    );
    expect(
      canSubmitMerchantDisputeResolve({ videoReviewRequired: false, acknowledged: true })
    ).toBe(true);
    expect(
      canSubmitMerchantDisputeResolve({ videoReviewRequired: true, acknowledged: false })
    ).toBe(false);
    expect(canSubmitMerchantDisputeResolve({ videoReviewRequired: null, acknowledged: true })).toBe(
      false
    );
    expect(canSubmitMerchantDisputeResolve({})).toBe(false);
  });

  it('回复/结案门闩与 API 覆盖', () => {
    expect(canReplyMerchantDispute({ status: 'OPEN', hasReplyPerm: true })).toBe(true);
    expect(canReplyMerchantDispute({ status: 'RESOLVED', hasReplyPerm: true })).toBe(false);
    expect(canReplyMerchantDispute({ status: 'OPEN', hasReplyPerm: false })).toBe(false);

    expect(
      canResolveMerchantDispute({ status: 'OPEN', hasResolvePerm: true, canResolveFromApi: null })
    ).toBe(true);
    expect(
      canResolveMerchantDispute({
        status: 'CLOSED',
        hasResolvePerm: true,
        canResolveFromApi: true
      })
    ).toBe(true);
    expect(
      canResolveMerchantDispute({ status: 'OPEN', hasResolvePerm: false, canResolveFromApi: true })
    ).toBe(false);
  });

  it('争议终态：RESOLVED/CLOSED', () => {
    expect(isTerminalDisputeStatus('RESOLVED')).toBe(true);
    expect(isTerminalDisputeStatus('closed')).toBe(true);
    expect(isTerminalDisputeStatus('OPEN')).toBe(false);
  });
});
