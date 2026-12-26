/**
 * 作废/取消/停用入口可见性判据（与后端状态守卫对齐，权限由行操作 perm 另行过滤）：
 * - 机器账单：仅 PENDING 可作废/结清，SETTLED 终态与 VOID 已作废无动作；
 * - 月结调整单：仅 PENDING 且 MANUAL 来源可取消，退款/补差自动单是资金冲正不可取消；
 * - 平台资金账户：ACTIVE 可停用，INACTIVE 可启用，其余状态无动作。
 * - 批次2 撤回/作废：公告删除（DRAFT/ARCHIVED）/恢复（ARCHIVED/DELETED）/发布（DRAFT）、
 *   费用台账撤销（PENDING）、押金作废（HELD 且余额=本金）、仓库月结作废（DRAFT）、
 *   采购退货作废（COMPLETED）、商户结算单作废（PENDING）、
 *   库存调整撤回（本人提交的盘盈/盘亏调整单，状态全 PENDING 由后端守卫）。
 */
export function canVoidMachinePayeeBill(status: unknown): boolean {
  return status === 'PENDING';
}

export function canCancelSettlementAdjustment(status: unknown, sourceType: unknown): boolean {
  return status === 'PENDING' && sourceType === 'MANUAL';
}

export function fundAccountToggleAction(status: unknown): 'disable' | 'enable' | null {
  if (status === 'ACTIVE') return 'disable';
  if (status === 'INACTIVE') return 'enable';
  return null;
}

export function canPublishAnnouncement(status: unknown): boolean {
  return status === 'DRAFT';
}

export function canDeleteAnnouncement(status: unknown): boolean {
  return status === 'DRAFT' || status === 'ARCHIVED';
}

export function canRestoreAnnouncement(status: unknown): boolean {
  return status === 'ARCHIVED' || status === 'DELETED';
}

export function canEditAnnouncement(status: unknown): boolean {
  return status === 'DRAFT' || status === 'PUBLISHED';
}

export function canVoidMerchantFeeLedger(status: unknown): boolean {
  return status === 'PENDING';
}

export function canVoidRentalDeposit(
  status: unknown,
  amountCents: unknown,
  balanceCents: unknown
): boolean {
  return (
    status === 'HELD' &&
    typeof amountCents === 'number' &&
    typeof balanceCents === 'number' &&
    balanceCents === amountCents
  );
}

export function canVoidWarehouseCloseSheet(status: unknown): boolean {
  return status === 'DRAFT';
}

export function canVoidPurchaseReturn(status: unknown): boolean {
  return status === 'COMPLETED';
}

export function canVoidMerchantSettlementBill(status: unknown): boolean {
  return status === 'PENDING';
}

/** 库存调整撤回仅提交人本人可操作；待办列表里以 selfSubmitted 标记本人提交。 */
export function canWithdrawInventoryAdjustment(bizType: unknown, selfSubmitted: unknown): boolean {
  return (
    (bizType === 'INVENTORY_ADJUSTMENT' || bizType === 'INVENTORY_LOSS_ADJUSTMENT') &&
    selfSubmitted === true
  );
}
