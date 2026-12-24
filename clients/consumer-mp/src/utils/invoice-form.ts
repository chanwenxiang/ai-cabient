/**
 * 消费者端开票申请表单校验（T-02，V604 企业抬头强制税号）。
 * 纯函数：禁止依赖 uni / consumerApi。
 */
export type InvoiceTitleType = 'PERSONAL' | 'ENTERPRISE';

export type InvoiceFormInput = {
  title: string;
  taxNo?: string;
  email?: string;
  titleType?: InvoiceTitleType;
};

/** 税号格式：15-20 位数字或大写字母（兼容 15 位老税号 / 18 位统一社会信用代码 / 20 位新版编码，与商户端同口径）。 */
const INVOICE_TAX_NO_RE = /^[0-9A-Z]{15,20}$/;

/** 邮箱格式：要求「本地部分@域名.后缀」，前端先拦明显错填；后端 @Email 兜底。 */
const INVOICE_EMAIL_RE = /^[^\s@]+@[^\s@]+\.[^\s@]+$/;

/**
 * 开票表单校验：返回首个错误文案；通过返回 null。
 * 企业抬头税号必填且须合格式；个人抬头税号选填、填了才校验格式（后端同口径兜底）。
 */
export function invoiceFormError(input: InvoiceFormInput): string | null {
  if (!String(input.title || '').trim()) return '请填写发票抬头';
  const taxNo = String(input.taxNo || '').trim();
  if (input.titleType === 'ENTERPRISE' && !taxNo) return '企业抬头必须填写纳税人识别号（税号）';
  if (taxNo && !INVOICE_TAX_NO_RE.test(taxNo)) return '税号应为 15-20 位数字或大写字母';
  const email = String(input.email || '').trim();
  if (email && !INVOICE_EMAIL_RE.test(email)) return '邮箱格式不正确';
  return null;
}
