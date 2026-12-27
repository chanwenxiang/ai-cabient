/**
 * 商品采集（jiangyi-capture）状态归属守卫。
 * 查状态结果只属于被查询的那个条码：查询 A 后手改成 B，A 的
 * NEED_PHONE/REJECTED 不得放行 B 拍摄/提交（B 可能已 READY/审核中，
 * 且查状态本身会为未采集商品建采集任务，必须由用户对 B 显式触发）。
 */
export function captureStateMatchesBarCode(
  stateForBarCode: string | null | undefined,
  barCode: string | null | undefined
): boolean {
  const queried = String(stateForBarCode ?? '').trim();
  const current = String(barCode ?? '').trim();
  return !!queried && queried === current;
}

/** 仅当前条码已查状态且状态为 NEED_PHONE/REJECTED 时才允许拍摄/提交。 */
export function canCaptureForBarCode(input: {
  stateForBarCode: string | null | undefined;
  barCode: string | null | undefined;
  jiangyiState: string | null | undefined;
}): boolean {
  if (!captureStateMatchesBarCode(input.stateForBarCode, input.barCode)) return false;
  return input.jiangyiState === 'NEED_PHONE' || input.jiangyiState === 'REJECTED';
}
