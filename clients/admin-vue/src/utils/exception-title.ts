/**
 * 异常中心标题展示归一化。
 *
 * 标题由后端各 report 站点拼接后落库（ops_exception.title），存量行与个别站点
 * 曾把英文枚举直接拼进标题（如死信状态 DEAD、类型码 NOTIFICATION_DEAD），
 * 前端直显即裸露英文。后端 OpsExceptionService.normalizeTitle 已在写入侧
 * 做同口径归一化；本函数兜住存量行与部署窗口内的旧数据。
 * 只替换独立出现的已知状态枚举 token，不动 SKU/SLA 等正常英文缩写与编号。
 * OPEN/CLOSED/OFFLINE/ONLINE 是通用英文词（OPEN API、ONLINE 支付等专名/短语），
 * 与后端同口径不入替换集，避免把正常标题改写成「待处理 API」之类。
 * 两份词表由 scripts/check-exception-type-dict.mjs 逐项对账（有序序列 +
 * 通用词禁入），改词表必须前后端同批改，否则门禁红。
 */

/** 完整类型码 → 中文（与 exception_type 字典同文案）。 */
const TITLE_CODE_LABELS: Record<string, string> = {
  NOTIFICATION_DEAD: '通知重试达上限未送达',
  DEVICE_EVENT_OUTBOX_DEAD: '设备事件投递死信'
};

/** 独立状态枚举 token → 中文。 */
const TITLE_TOKEN_LABELS: Record<string, string> = {
  DEAD: '死信（重试超限）',
  FAILED: '失败',
  PENDING: '待处理',
  SENT: '已投递',
  PROCESSING: '处理中',
  RESOLVED: '已解决',
  ARCHIVED: '已归档',
  TIMEOUT: '超时'
};

export function normalizeExceptionTitle(
  title: string | null | undefined,
  fallback = '暂无'
): string {
  const raw = (title ?? '').trim();
  if (!raw) return fallback;
  let text = raw;
  for (const [code, label] of Object.entries(TITLE_CODE_LABELS)) {
    text = text.replace(new RegExp(`\\b${code}\\b`, 'g'), label);
  }
  // 其余 *_DEAD / DEAD_* 复合码（如 OUTBOX_DEAD）统一收敛为「死信」
  text = text.replace(/\b[A-Z][A-Z0-9]*_DEAD\b/g, '死信');
  text = text.replace(/\bDEAD_[A-Z][A-Z0-9]*\b/g, '死信');
  for (const [token, label] of Object.entries(TITLE_TOKEN_LABELS)) {
    text = text.replace(new RegExp(`\\b${token}\\b`, 'g'), label);
  }
  return text;
}
