/**
 * 商户争议队列模式 + 回复模板（第四轮 B12）。
 *
 * 队列：结案/回复后自动打开下一条未终态工单，省掉「关抽屉→找下一条→再打开」。
 * 模板：点选预填回复框（仍可编辑后再发），不直接发送——涉钱承诺必须经人确认。
 */

export const DISPUTE_REPLY_TEMPLATES: { label: string; text: string }[] = [
  {
    label: '已核对录像',
    text: '您好，我们已核对购物录像与扣款记录，正在为您处理，请稍候。'
  },
  {
    label: '识别有误致歉',
    text: '您好，经核对本次识别有误，给您带来不便十分抱歉，差额将按流程退回。'
  },
  {
    label: '请补充信息',
    text: '您好，为便于核对，请补充说明实际取走的商品名称与数量，谢谢配合。'
  },
  {
    label: '维持原账单',
    text: '您好，经核对录像与取货记录，本次扣款与实际取货一致，如仍有疑问可继续留言。'
  }
];

/**
 * 队列下一条：在当前列表顺序里找 currentTicketId 之后第一条未终态工单；
 * 当前不在列表（如深链打开）时取第一条未终态；没有则 null（队列处理完）。
 */
export function nextDisputeInQueue<T extends { ticketId?: string; status?: string }>(
  list: T[],
  currentTicketId: string | undefined,
  isTerminal: (status?: string) => boolean
): T | null {
  const start = currentTicketId ? list.findIndex((t) => t.ticketId === currentTicketId) : -1;
  for (let i = start + 1; i < list.length; i++) {
    if (!isTerminal(list[i].status)) return list[i];
  }
  return null;
}

/** 队列进度文案：第 x / 共 y 条待处理（只数未终态）。 */
export function disputeQueueProgress<T extends { ticketId?: string; status?: string }>(
  list: T[],
  currentTicketId: string | undefined,
  isTerminal: (status?: string) => boolean
): string {
  const open = list.filter((t) => !isTerminal(t.status));
  if (!open.length) return '';
  const idx = open.findIndex((t) => t.ticketId === currentTicketId);
  return idx >= 0 ? `队列第 ${idx + 1} / ${open.length} 条待处理` : `共 ${open.length} 条待处理`;
}
