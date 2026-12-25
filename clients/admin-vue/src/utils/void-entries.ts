/**
 * 作废/取消/停用入口可见性判据（与后端状态守卫对齐，权限由行操作 perm 另行过滤）：
 * - 机器账单：仅 PENDING 可作废/结清，SETTLED 终态与 VOID 已作废无动作；
 * - 月结调整单：仅 PENDING 且 MANUAL 来源可取消，退款/补差自动单是资金冲正不可取消；
 * - 平台资金账户：ACTIVE 可停用，INACTIVE 可启用，其余状态无动作。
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
