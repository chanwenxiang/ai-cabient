/** 原始错误文案（仅供分类判断，不直接展示）。 */
function rawErrorMessage(error: unknown): string {
  if (error instanceof Error && error.message) return error.message;
  if (typeof error === 'string' && error) return error;
  if (error && typeof error === 'object' && 'message' in error) {
    const msg = (error as { message?: unknown }).message;
    if (typeof msg === 'string' && msg) return msg;
  }
  return '';
}

/**
 * 从 unknown 提取可读错误文案（Element Plus / 业务 Error）。
 * 接口错误已在 shared-api 层本地化；这里再兜一层：纯英文技术文案
 * （TypeError / 英文异常 / 错误码）不直接弹给运营，回落中文 fallback，
 * 避免「Cannot read properties of undefined…」这类话术上屏。
 * 含中文的业务文案原样保留，只剥掉可能跟在后面的堆栈帧。
 */
export function errorMessage(error: unknown, fallback = '操作失败，请重试或联系管理员'): string {
  const raw = rawErrorMessage(error).trim();
  if (!raw || !/[\u4e00-\u9fff]/.test(raw)) return fallback;
  return raw.split(/\n\s*at\s/)[0].trim() || fallback;
}

/** 会话失效类错误（退出登录在途请求常见）。用原始文案判，英文错误码不被展示净化吃掉。 */
export function isSessionAuthError(error: unknown): boolean {
  return /请先登录|登录已失效|登录状态已失效|未授权|INVALID_TOKEN|MISSING_TOKEN/i.test(
    rawErrorMessage(error)
  );
}

/** MessageBox 取消/关闭不提示。 */
export function isUserDismiss(error: unknown): boolean {
  return error === 'cancel' || error === 'close';
}

/** HTTP 状态码（shared-api 的 ApiHttpError 携带）；本地/网络类错误返回 undefined。 */
export function httpStatus(error: unknown): number | undefined {
  if (error && typeof error === 'object' && 'status' in error) {
    const status = (error as { status?: unknown }).status;
    if (typeof status === 'number') return status;
  }
  return undefined;
}
