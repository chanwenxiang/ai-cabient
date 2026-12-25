import { describe, expect, it } from 'vitest';
import {
  canCancelSettlementAdjustment,
  canVoidMachinePayeeBill,
  fundAccountToggleAction
} from './void-entries';

describe('canVoidMachinePayeeBill', () => {
  it('仅未结清可作废，已结清/已作废不可', () => {
    expect(canVoidMachinePayeeBill('PENDING')).toBe(true);
    for (const s of ['SETTLED', 'VOID', '', null, undefined]) {
      expect(canVoidMachinePayeeBill(s)).toBe(false);
    }
  });
});

describe('canCancelSettlementAdjustment', () => {
  it('仅待审批人工单可取消', () => {
    expect(canCancelSettlementAdjustment('PENDING', 'MANUAL')).toBe(true);
  });

  it('退款/补差自动单与终态不可取消', () => {
    expect(canCancelSettlementAdjustment('PENDING', 'REFUND')).toBe(false);
    expect(canCancelSettlementAdjustment('PENDING', 'SUPPLEMENT')).toBe(false);
    expect(canCancelSettlementAdjustment('APPROVED', 'MANUAL')).toBe(false);
    expect(canCancelSettlementAdjustment('REJECTED', 'MANUAL')).toBe(false);
    expect(canCancelSettlementAdjustment('CANCELLED', 'MANUAL')).toBe(false);
  });
});

describe('fundAccountToggleAction', () => {
  it('启用可停用、停用可启用、未知状态无动作', () => {
    expect(fundAccountToggleAction('ACTIVE')).toBe('disable');
    expect(fundAccountToggleAction('INACTIVE')).toBe('enable');
    expect(fundAccountToggleAction('')).toBeNull();
    expect(fundAccountToggleAction(null)).toBeNull();
    expect(fundAccountToggleAction(undefined)).toBeNull();
  });
});
