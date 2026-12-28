/**
 * 打款模式三态（商户提现 / 线长提现共用）。
 *
 * 🔴 未知不得洗成任一确定态：原先两页都是 `mockEnabled ? '记账打款' : '真实出款'`，
 * 接口未返回/字段缺失（mockEnabled=undefined）时默认显示「真实出款」，运营会以为
 * 审核通过就真转账；加载失败又写死 mockEnabled=true 断言「记账打款」。
 * 现在：只有 mockEnabled 严格为 boolean 才给确定标签，其余一律「打款模式未知」
 * 并在审核确认框里明示，逼运营刷新确认后再批。
 */
export interface PayoutModeInfo {
  mockEnabled?: boolean;
  /** 前端本地标记：接口读取失败，模式未知（不是后端字段）。 */
  unknown?: boolean;
  note?: string;
  channelReadiness?: Record<string, { ready?: boolean }>;
}

export type PayoutModeKind = 'mock' | 'real' | 'unknown';

export function payoutModeKind(mode?: PayoutModeInfo | null): PayoutModeKind {
  if (!mode || mode.unknown || typeof mode.mockEnabled !== 'boolean') return 'unknown';
  return mode.mockEnabled ? 'mock' : 'real';
}

export function payoutModeLabel(mode?: PayoutModeInfo | null): string {
  const kind = payoutModeKind(mode);
  return kind === 'mock' ? '记账打款' : kind === 'real' ? '真实出款' : '打款模式未知';
}

/** 审核通过确认框必须带模式口径：未知/记账都不能让运营误以为已真实转账。 */
export function payoutModeConfirmText(mode?: PayoutModeInfo | null): string {
  const kind = payoutModeKind(mode);
  if (kind === 'mock') return '当前为记账打款：通过仅标记成功，不向渠道真实转账。';
  if (kind === 'real') return '当前为真实出款：通过后将向所选渠道真实转账，操作不可撤销。';
  return '⚠ 当前打款模式未知（接口未返回或读取失败）：无法确认通过后是真实转账还是仅记账，请先刷新页面确认模式再审核。';
}
