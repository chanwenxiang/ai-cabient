import { describe, expect, it } from 'vitest';
import {
  canWithdrawBalanceRefund,
  canWithdrawFeedback,
  canWithdrawInvoice
} from './withdraw-entries';

describe('批次2 消费者撤回判据', () => {
  it('退余额仅待审核可撤回', () => {
    expect(canWithdrawBalanceRefund('PENDING_REVIEW')).toBe(true);
    for (const s of [
      'PROCESSING',
      'PARTIAL',
      'REFUNDED',
      'REJECTED',
      'FAILED',
      'WITHDRAWN',
      '',
      null
    ]) {
      expect(canWithdrawBalanceRefund(s)).toBe(false);
    }
  });

  it('开票仅待开票可撤回', () => {
    expect(canWithdrawInvoice('PENDING')).toBe(true);
    for (const s of ['ISSUED', 'DELIVERED', 'REJECTED', 'RED_FLUSHED', 'WITHDRAWN', '', null]) {
      expect(canWithdrawInvoice(s)).toBe(false);
    }
  });

  it('反馈仅待处理可撤回', () => {
    expect(canWithdrawFeedback('PENDING')).toBe(true);
    for (const s of ['HANDLED', 'CLOSED', 'WITHDRAWN', '', null]) {
      expect(canWithdrawFeedback(s)).toBe(false);
    }
  });
});
