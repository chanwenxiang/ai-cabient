/**
 * 支付宝签约表单提交（2026-12-30 中危：H5 同源执行）。
 *
 * 原实现把后端返回的 signFormHtml 做成 Blob URL 后 location.href 跳转：
 * Blob URL 继承当前页面 origin，表单 HTML 里的任何脚本都在本站同源下执行，
 * 可读 localStorage 会话并冒充用户发请求（后端/渠道内容一旦被污染即同源 XSS）。
 *
 * 现只解析表单的 action + 隐藏字段，用原生 form 直提支付宝网关：
 * - action 必须是 https 且域名为 alipay.com 或其子域，否则拒绝提交；
 * - 不执行 signFormHtml 里的任何脚本/事件属性，字段值只作 input value。
 */

export interface AlipaySignForm {
  action: string;
  method: 'GET' | 'POST';
  fields: { name: string; value: string }[];
}

function decodeHtmlEntities(text: string): string {
  return text
    .replace(/&quot;/g, '"')
    .replace(/&#39;|&apos;/g, "'")
    .replace(/&lt;/g, '<')
    .replace(/&gt;/g, '>')
    .replace(/&amp;/g, '&');
}

function attr(tag: string, name: string): string {
  // 中危 53：属性名必须位于空白后完整匹配，data-action/data-name 等
  // 带连字符前缀的属性不得冒充 action/name/value/method。
  const m = new RegExp(`\\s${name}\\s*=\\s*(?:"([^"]*)"|'([^']*)'|([^\\s>]+))`, 'i').exec(tag);
  return decodeHtmlEntities(m?.[1] ?? m?.[2] ?? m?.[3] ?? '');
}

export function isAllowedAlipaySignAction(action: string): boolean {
  try {
    const url = new URL(action);
    return (
      url.protocol === 'https:' &&
      (url.hostname === 'alipay.com' || url.hostname.endsWith('.alipay.com'))
    );
  } catch {
    return false;
  }
}

/** 解析签约表单；无 form / action 不在支付宝域名白名单 / 无字段时返回 null（fail-closed）。 */
export function parseAlipaySignForm(html: string): AlipaySignForm | null {
  const src = String(html || '');
  const formMatch = /<form\b(?:[^>"']|"[^"]*"|'[^']*')*>/i.exec(src);
  if (!formMatch) return null;
  const action = attr(formMatch[0], 'action').trim();
  if (!isAllowedAlipaySignAction(action)) return null;
  const method = attr(formMatch[0], 'method').trim().toUpperCase() === 'GET' ? 'GET' : 'POST';
  const fields: { name: string; value: string }[] = [];
  for (const m of src.matchAll(/<input\b(?:[^>"']|"[^"]*"|'[^']*')*>/gi)) {
    const name = attr(m[0], 'name').trim();
    if (!name) continue;
    fields.push({ name, value: attr(m[0], 'value') });
  }
  if (!fields.length) return null;
  return { action, method, fields };
}

/**
 * H5 直提签约表单（跨域 POST 到支付宝网关）。解析/白名单不过返回 false，
 * 调用方按「暂未开通/请重试」兜底，绝不回退 Blob 同源执行。
 */
export function submitAlipaySignForm(html: string): boolean {
  const parsed = parseAlipaySignForm(html);
  if (!parsed || typeof document === 'undefined') return false;
  const form = document.createElement('form');
  form.method = parsed.method;
  form.action = parsed.action;
  form.style.display = 'none';
  for (const field of parsed.fields) {
    const input = document.createElement('input');
    input.type = 'hidden';
    input.name = field.name;
    input.value = field.value;
    form.appendChild(input);
  }
  document.body.appendChild(form);
  form.submit();
  return true;
}
