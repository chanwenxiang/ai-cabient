/**
 * 手机号展示脱敏（顶栏 / 全局搜索等常驻或易被截图的位置）。
 *
 * 背景：顶栏此前直接渲染 `auth.phone` 原文且 hover `title` 也是原文，
 * 全局搜索用户命中同样以接口返回的 `phoneNumber` 为标题——接口若已脱敏则
 * 无事、若回原文则明文上屏，口径不能押在每个接口上。展示层统一过这里：
 * - 11 位手机号 → 前 3 后 4（与后端 PhoneMask 同口径）；
 * - 幂等只认确切掩码形态（前 3 + `****` + 后 4 / 首尾各 1 字 + `****` / `****`）：
 *   原先「含 `*` 即原样」会让 `13800138000*` 这类自带星号的原文整串上屏，
 *   非确切掩码先剥 `*` 再脱敏；
 * - `+86` / `86` 前缀先剥再判；
 * - 非手机号形态的账号标识不原样上屏，只留首尾各 1 字（短值整抹）。
 * 空值返回空串，由调用方决定「暂无」等占位文案。
 */
export function maskPhoneDisplay(value?: string | null): string {
  const trimmed = String(value ?? '').trim();
  if (!trimmed) return '';
  if (/^.{3}\*{4}.{4}$/.test(trimmed) || /^.\*{4}.$/.test(trimmed) || trimmed === '****') {
    return trimmed;
  }
  const raw = trimmed.replace(/\*/g, '');
  if (!raw) return '****';
  const digits = raw.replace(/[\s-]/g, '').replace(/^\+?86(?=1\d{10}$)/, '');
  if (/^1\d{10}$/.test(digits)) {
    return `${digits.slice(0, 3)}****${digits.slice(7)}`;
  }
  if (raw.length <= 4) return '****';
  return `${raw.slice(0, 1)}****${raw.slice(-1)}`;
}

/**
 * 姓名展示脱敏（用户分析表/导出）：只留首字，其余 *，与后端 SensitiveMask.name 同口径。
 * 幂等只认确切掩码形态（首字 + 全星号）；含星号的原文先剥星号再脱敏。单字整抹。
 * 空值返回空串，由调用方决定占位文案。
 */
export function maskNameDisplay(value?: string | null): string {
  const trimmed = String(value ?? '').trim();
  if (!trimmed) return '';
  if (/^.\*+$/.test(trimmed) || trimmed === '*') return trimmed;
  const raw = trimmed.replace(/\*/g, '');
  if (!raw) return '*';
  if (raw.length === 1) return '*';
  return `${raw.slice(0, 1)}${'*'.repeat(raw.length - 1)}`;
}

/** 是否已是掩码值（含 *）：编辑表单回传前必须拦截，禁止把掩码写回覆盖原值。 */
export function isMaskedDisplayValue(value?: string | null): boolean {
  return String(value ?? '').includes('*');
}

/**
 * 邮箱展示脱敏（开票/个人中心/导出）：只留首字符与域名，与后端 SensitiveMask.email 同口径。
 * 幂等只认确切掩码形态（首字符 + `***@` + 域名）；含星号的原文先剥星号再脱敏。
 * 无 @ 的自由文本整抹，不把原文当邮箱透传。空值返回空串。
 */
export function maskEmailDisplay(value?: string | null): string {
  const trimmed = String(value ?? '').trim();
  if (!trimmed) return '';
  if (/^.\*{3}@[^@]+$/.test(trimmed) || trimmed === '***') return trimmed;
  const raw = trimmed.replace(/\*/g, '');
  if (!raw) return '***';
  const at = raw.indexOf('@');
  if (at <= 0 || at === raw.length - 1) return '***';
  return `${raw.slice(0, 1)}***${raw.slice(at)}`;
}

/**
 * 税号展示脱敏（开票列表/导出）：只留前 4 后 4，与后端 SensitiveMask.taxNo 同口径。
 * 幂等只认确切掩码形态（前 4 + `****` + 后 4）；含星号的原文先剥星号再脱敏。
 * 过短整抹。空值返回空串，由调用方显「未填」。
 */
export function maskTaxNoDisplay(value?: string | null): string {
  const trimmed = String(value ?? '').trim();
  if (!trimmed) return '';
  if (/^.{4}\*{4}.{4}$/.test(trimmed) || trimmed === '****') return trimmed;
  const raw = trimmed.replace(/\*/g, '');
  if (!raw) return '****';
  if (raw.length < 9) return '****';
  return `${raw.slice(0, 4)}****${raw.slice(-4)}`;
}

/**
 * 自由文本展示脱敏（对账账单原文等整段文本）：与后端 SensitiveMask.freeText 同口径的
 * 展示层兜底——后端已脱敏则幂等不变，后端回原文也不明文上屏/title。
 * URL 与密钥类 key=value 整抹；邮箱只留首字符与域名；手机号前 3 后 4；
 * 长数字串（卡号/流水号）只留后 4；长字母数字标识（openid/appid/税号）只留首 3 后 4。
 * 金额/日期/状态/中文商品名保留，供肉眼比对。空值返回空串。
 */
export function maskFreeTextDisplay(value?: string | null): string {
  const raw = String(value ?? '');
  if (!raw.trim()) return '';
  return raw
    .replace(/https?:\/\/[^\s"'<>]+/gi, '***')
    .replace(
      /\b(secret|token|access_token|password|passwd|api[_-]?key|access[_-]?key|private[_-]?key|webhook[_-]?url|download_url|bill_download_url|authorization|signature)("?\s*[:=]\s*"?)[^\s,;"']+/gi,
      '$1$2***'
    )
    .replace(/[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}/g, (m) => maskEmailDisplay(m))
    .replace(/\d{12,}/g, (m) => `****${m.slice(-4)}`)
    .replace(/(?:\+?86[ -]?)?1[3-9]\d(?:[ -]?\d{4}){2}/g, (m) => maskPhoneDisplay(m))
    .replace(/[A-Za-z0-9_-]{16,}/g, (m) =>
      (/[A-Za-z]/.test(m) && /\d/.test(m)) || m.length >= 20
        ? `${m.slice(0, 3)}****${m.slice(-4)}`
        : m
    );
}
