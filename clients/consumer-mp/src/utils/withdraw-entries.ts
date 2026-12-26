/**
 * 批次2 消费者撤回入口可见性判据（与后端状态守卫对齐）：
 * - 退余额：仅 PENDING_REVIEW（待审核）可撤回，已进入渠道处理不可撤；
 * - 开票：仅 PENDING（待开票）可撤回，已开票/已交付不可撤；
 * - 反馈：仅 PENDING（待处理）可撤回，已处理/已关闭不可撤。
 * 归属（本人单据）由后端校验，列表本身即本人数据。
 */
export function canWithdrawBalanceRefund(status?: string | null): boolean {
  return (
    String(status || '')
      .trim()
      .toUpperCase() === 'PENDING_REVIEW'
  );
}

export function canWithdrawInvoice(status?: string | null): boolean {
  return (
    String(status || '')
      .trim()
      .toUpperCase() === 'PENDING'
  );
}

export function canWithdrawFeedback(status?: string | null): boolean {
  return (
    String(status || '')
      .trim()
      .toUpperCase() === 'PENDING'
  );
}
