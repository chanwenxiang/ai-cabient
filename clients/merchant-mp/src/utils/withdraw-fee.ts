/**
 * 提现手续费预览（第四轮 B13）。
 *
 * 口径与后端 WithdrawFeeCalculator 同式：固定分 + 万分比（向下取整）叠加，再受单笔封顶；
 * 金额恒整数分。费率参数由公开配置下发（merchant-config），个别商户有覆盖费率时
 * 预览只是预估——页面文案必须标「预估/以实际到账为准」，不得承诺到账额。
 */
export interface WithdrawFeeParams {
  flatFeeCents: number;
  feeBps: number;
  /** 单笔封顶（分）；<=0 不封顶 */
  feeCapCents: number;
}

export interface WithdrawFeePreview {
  feeCents: number;
  netCents: number;
}

/** 参数任一缺失/非法 ⇒ null（不展示预览，交给后端裁决，禁止前端编费率）。 */
export function withdrawFeePreview(
  amountCents: number | null | undefined,
  params: WithdrawFeeParams | null | undefined
): WithdrawFeePreview | null {
  if (amountCents == null || !Number.isSafeInteger(amountCents) || amountCents <= 0) return null;
  if (!params) return null;
  const flat = params.flatFeeCents;
  const bps = params.feeBps;
  const cap = params.feeCapCents;
  if (![flat, bps, cap].every((n) => Number.isSafeInteger(n) && n >= 0)) return null;
  let feeCents = flat + Math.floor((amountCents * bps) / 10_000);
  if (cap > 0) feeCents = Math.min(feeCents, cap);
  // 与后端同判：手续费 >= 提现额时后端必拒，预览不给「到账 0」的假承诺
  if (feeCents >= amountCents) return null;
  return { feeCents, netCents: amountCents - feeCents };
}
