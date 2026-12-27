/**
 * 补货数量录入口径（P1 补货口径修复）。
 *
 * ADD_QTY = 输入「本次补充量」；AFTER_QTY = 输入「补后总量」，提交前减在架量换算。
 * 配置拉取失败/缺失/非法值一律 UNKNOWN（fail-closed）：绝不静默回落 ADD_QTY——
 * 商户若已配置 AFTER_QTY，回落会把补后总量当补充量入账，账实双错。
 * UNKNOWN 时页面暂停改量与确认清单，下架行不受影响（下架恒为本次下架量）。
 */

export type ReplenishInputMode = 'ADD_QTY' | 'AFTER_QTY' | 'UNKNOWN';

/** 解析 ops-config 下发的 replenishInputType；只有两个合法枚举才认，其余 UNKNOWN。 */
export function parseReplenishInputMode(raw: unknown): ReplenishInputMode {
  const v = String(raw ?? '').trim();
  if (v === 'ADD_QTY' || v === 'AFTER_QTY') return v;
  return 'UNKNOWN';
}

export type LineInputSemantics =
  | { kind: 'ADD' }
  | { kind: 'AFTER'; onShelfQty: number }
  | { kind: 'BLOCKED'; reason: 'MODE_UNKNOWN' | 'ON_SHELF_UNKNOWN' };

/**
 * 单行录入语义。
 * - 下架行恒 ADD（本次下架量），与配置无关；
 * - AFTER_QTY 必须有可信在架量：onShelfQty=null 表示台账/可补量都没取到 ⇒ BLOCKED，
 *   不得按补充量凑合录入；台账已加载且该 SKU 无行时调用方传 0（首铺在架为 0）。
 */
export function lineInputSemantics(opts: {
  mode: ReplenishInputMode | string | null | undefined;
  pullOff: boolean;
  onShelfQty: number | null;
}): LineInputSemantics {
  if (opts.pullOff) return { kind: 'ADD' };
  const mode = parseReplenishInputMode(opts.mode);
  if (mode === 'UNKNOWN') return { kind: 'BLOCKED', reason: 'MODE_UNKNOWN' };
  if (mode === 'ADD_QTY') return { kind: 'ADD' };
  if (opts.onShelfQty == null || !Number.isFinite(Number(opts.onShelfQty))) {
    return { kind: 'BLOCKED', reason: 'ON_SHELF_UNKNOWN' };
  }
  return { kind: 'AFTER', onShelfQty: Math.max(0, Math.trunc(Number(opts.onShelfQty))) };
}

/** 输入框展示值：AFTER 显示补后总量（在架+本次补充），其余显示本次量。 */
export function qtyInputDisplayValue(sem: LineInputSemantics, addQty: number): number {
  const add = Math.max(0, Math.trunc(Number(addQty) || 0));
  return sem.kind === 'AFTER' ? sem.onShelfQty + add : add;
}

/**
 * 输入值换算为本次补充量。AFTER 且输入 < 在架量返回 null（调用方提示并恢复，
 * 不静默钳成 0 把该行取消）；BLOCKED 返回 null。
 */
export function inputToAddQty(sem: LineInputSemantics, input: number): number | null {
  if (!Number.isSafeInteger(input) || input < 0) return null;
  if (sem.kind === 'ADD') return input;
  if (sem.kind === 'AFTER') return input < sem.onShelfQty ? null : input - sem.onShelfQty;
  return null;
}

/** 页面级口径提示文案（与实际换算同源，避免标注与计算不一致）。 */
export function replenishModeHint(mode: ReplenishInputMode, pullOff: boolean): string {
  if (pullOff) return '数量为本次下架量（最小单位）';
  if (mode === 'ADD_QTY') return '数量为本次补充量（最小单位，非补后总量）';
  if (mode === 'AFTER_QTY') return '数量为补后总量，系统自动换算本次补充量';
  return '补货输入口径未确认，已暂停改量与确认清单，请重试';
}
