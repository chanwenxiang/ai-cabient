/**
 * 商户端会话过期判定（纯函数；批次A 2026-12-24 审查对齐消费端 consumer-session）。
 * Bearer JWT：本地 expires 到期后不得用于业务请求（getToken 返回空串），
 * 但不清会话——原始票据在服务端宽限期内仍可走 /auth/refresh 换新（同消费端 R15-K5）。
 * Cookie 会话不在此硬清。
 */

/** 解析 Storage 中的过期时间戳（毫秒）；无效/缺失 → 0（不判过期，对齐消费端）。 */
export function parseMerchantExpiresAt(raw: unknown): number {
  const n = Number(raw || 0);
  return Number.isFinite(n) ? n : 0;
}

/** Bearer 本地过期：expiresAt > 0 且 now >= expiresAt。 */
export function isMerchantBearerExpired(expiresAt: number, nowMs = Date.now()): boolean {
  return expiresAt > 0 && nowMs >= expiresAt;
}

/**
 * 登录/刷新响应 → 本地过期时刻（毫秒）。expiresInSeconds 非法/缺失 → null
 *（调用方清掉旧 expires，过期门 fail-open 退回 401 自愈；不抛错——商户端
 * applyLoginSession 同时承接刷新响应，抛错会把已换到的新票据一起丢掉）。
 */
export function merchantExpiresAtMs(
  expiresInSeconds: number | null | undefined,
  nowMs = Date.now()
): number | null {
  const seconds = Number(expiresInSeconds);
  if (expiresInSeconds == null || !Number.isFinite(seconds) || seconds <= 0) return null;
  return nowMs + seconds * 1000;
}
