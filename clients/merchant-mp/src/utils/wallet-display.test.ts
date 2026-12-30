import { describe, expect, it } from 'vitest';
import {
  canWithdrawMerchantWithdraw,
  isWithdrawNoArrivalStatus,
  walletLedgerRefText,
  walletLedgerRemark,
  walletLedgerTitle,
  withdrawExpectedNetCents,
  withdrawNetCents
} from './wallet-display';

describe('withdrawNetCents 到账金额', () => {
  it('手续费未知不按全额算到账', () => {
    expect(withdrawNetCents('PAID', 10000, null)).toBeNull();
    expect(withdrawNetCents('PAID', 10000, undefined)).toBeNull();
    expect(withdrawNetCents('PAID', null, 10)).toBeNull();
    expect(withdrawNetCents('PAID', 10000, '')).toBeNull();
  });

  it('FAILED/REJECTED/CANCELLED 不显到账', () => {
    for (const s of ['FAILED', 'REJECTED', 'CANCELLED', 'failed']) {
      expect(isWithdrawNoArrivalStatus(s)).toBe(true);
      expect(withdrawNetCents(s, 10000, 10)).toBeNull();
    }
  });

  it('正常单到账 = 金额 - 手续费（含免收 0）', () => {
    expect(withdrawNetCents('PAID', 10000, 10)).toBe(9990);
    expect(withdrawNetCents('PAID', 10000, 0)).toBe(10000);
    expect(withdrawNetCents('paid', 10000, 10)).toBe(9990);
  });

  it('在途/未知状态不显已到账，在途只算预计到账', () => {
    for (const s of ['PENDING_REVIEW', 'APPROVED', 'PAYING']) {
      expect(withdrawNetCents(s, 10000, 10)).toBeNull();
      expect(withdrawExpectedNetCents(s, 10000, 10)).toBe(9990);
    }
    for (const s of ['SOMETHING_NEW', '', null, undefined]) {
      expect(withdrawNetCents(s, 10000, 10)).toBeNull();
      expect(withdrawExpectedNetCents(s, 10000, 10)).toBeNull();
    }
    expect(withdrawExpectedNetCents('PAID', 10000, 10)).toBeNull();
    expect(withdrawExpectedNetCents('FAILED', 10000, 10)).toBeNull();
  });

  it('手续费大于金额/负数是数据异常，不钳成 ¥0.00', () => {
    expect(withdrawNetCents('PAID', 100, 200)).toBeNull();
    expect(withdrawExpectedNetCents('PAYING', 100, 200)).toBeNull();
    expect(withdrawNetCents('PAID', 10000, -1)).toBeNull();
    expect(withdrawNetCents('PAID', -10000, 0)).toBeNull();
    expect(withdrawNetCents('PAID', 100, 100)).toBe(0);
  });
});

describe('walletLedgerTitle', () => {
  it('分账入账/冲正不再显示未知', () => {
    expect(walletLedgerTitle('SPLIT_CREDIT')).toBe('分账入账');
    expect(walletLedgerTitle('SPLIT_PARTIAL_CREDIT')).toBe('分账增额入账');
    expect(walletLedgerTitle('SPLIT_REVERSE')).toBe('分账冲正');
    expect(walletLedgerTitle('SPLIT_PARTIAL_REVERSE')).toBe('分账增额冲正');
  });

  it('字典没有时用备注中文头', () => {
    expect(walletLedgerTitle('NO_SUCH_TYPE', '分账冲正 17906')).toBe('分账冲正');
  });
});

describe('walletLedgerRefText', () => {
  it('关联类型中文，不露 SPLIT_REV', () => {
    expect(walletLedgerRefText('SPLIT_REV', '1790688195291986926106')).toMatch(/^分账冲正 /);
    expect(walletLedgerRefText('SPLIT_REV', '1790688195291986926106')).not.toContain('SPLIT');
  });
});

describe('walletLedgerRemark', () => {
  it('与标题重复的备注不展示', () => {
    expect(walletLedgerRemark('分账冲正 17906', '分账冲正')).toBe('');
  });
});

describe('提现撤回', () => {
  it('商户/线长钱包待审核均可撤回，其余状态不可', () => {
    expect(canWithdrawMerchantWithdraw('merchant', 'PENDING_REVIEW')).toBe(true);
    expect(canWithdrawMerchantWithdraw('line', 'PENDING_REVIEW')).toBe(true);
    for (const s of ['APPROVED', 'PAYING', 'PAID', 'REJECTED', 'CANCELLED', '', null]) {
      expect(canWithdrawMerchantWithdraw('merchant', s)).toBe(false);
      expect(canWithdrawMerchantWithdraw('line', s)).toBe(false);
    }
  });
});
