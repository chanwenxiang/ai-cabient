import { describe, expect, it } from 'vitest';
import {
  canCancelSettlementAdjustment,
  canDeleteAnnouncement,
  canEditAnnouncement,
  canPublishAnnouncement,
  canRestoreAnnouncement,
  canVoidMachinePayeeBill,
  canVoidMerchantFeeLedger,
  canVoidMerchantSettlementBill,
  canVoidPurchaseReturn,
  canVoidRentalDeposit,
  canVoidWarehouseCloseSheet,
  canWithdrawInventoryAdjustment,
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

describe('批次2 公告删除/恢复/发布/编辑', () => {
  it('仅草稿可发布，已发布不可直接删除', () => {
    expect(canPublishAnnouncement('DRAFT')).toBe(true);
    for (const s of ['PUBLISHED', 'ARCHIVED', 'DELETED']) {
      expect(canPublishAnnouncement(s)).toBe(false);
    }
    expect(canDeleteAnnouncement('DRAFT')).toBe(true);
    expect(canDeleteAnnouncement('ARCHIVED')).toBe(true);
    expect(canDeleteAnnouncement('PUBLISHED')).toBe(false);
    expect(canDeleteAnnouncement('DELETED')).toBe(false);
  });

  it('仅已归档/已删除可恢复，已归档/已删除不可编辑', () => {
    expect(canRestoreAnnouncement('ARCHIVED')).toBe(true);
    expect(canRestoreAnnouncement('DELETED')).toBe(true);
    expect(canRestoreAnnouncement('DRAFT')).toBe(false);
    expect(canRestoreAnnouncement('PUBLISHED')).toBe(false);
    expect(canEditAnnouncement('DRAFT')).toBe(true);
    expect(canEditAnnouncement('PUBLISHED')).toBe(true);
    expect(canEditAnnouncement('ARCHIVED')).toBe(false);
    expect(canEditAnnouncement('DELETED')).toBe(false);
  });
});

describe('批次2 费用/押金/月结/退货/结算单作废', () => {
  it('费用台账仅待结清可撤销', () => {
    expect(canVoidMerchantFeeLedger('PENDING')).toBe(true);
    for (const s of ['SETTLED', 'VOIDED', '', null]) {
      expect(canVoidMerchantFeeLedger(s)).toBe(false);
    }
  });

  it('押金仅冻结中且余额等于本金可作废', () => {
    expect(canVoidRentalDeposit('HELD', 10000, 10000)).toBe(true);
    expect(canVoidRentalDeposit('HELD', 10000, 9000)).toBe(false);
    expect(canVoidRentalDeposit('SETTLED', 10000, 10000)).toBe(false);
    expect(canVoidRentalDeposit('VOIDED', 0, 0)).toBe(false);
    expect(canVoidRentalDeposit('HELD', undefined, undefined)).toBe(false);
  });

  it('仓库月结仅草稿、采购退货仅已完成、结算单仅待确认可作废', () => {
    expect(canVoidWarehouseCloseSheet('DRAFT')).toBe(true);
    expect(canVoidWarehouseCloseSheet('APPROVED')).toBe(false);
    expect(canVoidWarehouseCloseSheet('VOIDED')).toBe(false);
    expect(canVoidPurchaseReturn('COMPLETED')).toBe(true);
    expect(canVoidPurchaseReturn('VOIDED')).toBe(false);
    expect(canVoidMerchantSettlementBill('PENDING')).toBe(true);
    expect(canVoidMerchantSettlementBill('CONFIRMED')).toBe(false);
    expect(canVoidMerchantSettlementBill('VOIDED')).toBe(false);
  });
});

describe('批次2 库存调整撤回', () => {
  it('仅本人提交的盘盈/盘亏调整单可撤回', () => {
    expect(canWithdrawInventoryAdjustment('INVENTORY_ADJUSTMENT', true)).toBe(true);
    expect(canWithdrawInventoryAdjustment('INVENTORY_LOSS_ADJUSTMENT', true)).toBe(true);
    expect(canWithdrawInventoryAdjustment('INVENTORY_ADJUSTMENT', false)).toBe(false);
    expect(canWithdrawInventoryAdjustment('INVENTORY_ADJUSTMENT', undefined)).toBe(false);
    expect(canWithdrawInventoryAdjustment('PURCHASE_ORDER', true)).toBe(false);
  });
});
