/**
 * 采购单取消入口可见性判据（与后端 POST /purchase-orders/{id}/cancel 对齐）：
 * - 权限 ops:procurement:edit（采购页 canEdit 即该码）；
 * - 仅 PENDING_APPROVAL（待审批，可撤回）与 CREATED（已批准未收货）可取消；
 * - PARTIAL_RECEIVED / RECEIVED 等已收货状态不可取消（走退货/冲正），CANCELLED 已作废不再展示；
 * - 与 approvalPendingForMe 无关：提交人/运营可撤回，不必是当前审批节点处理人。
 */
export function canCancelPurchaseOrder(status: unknown, canEdit: boolean): boolean {
  return canEdit && (status === 'PENDING_APPROVAL' || status === 'CREATED');
}
