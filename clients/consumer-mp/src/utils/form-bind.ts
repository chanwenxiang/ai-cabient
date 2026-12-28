/** uni-app 表单取值 / H5 兜底，避免 v-model 与自动化填表不同步。 */

export function eventInputValue(e: unknown): string {
  const ev = e as { detail?: { value?: unknown }; target?: { value?: unknown } };
  const raw = ev?.detail?.value ?? ev?.target?.value ?? '';
  if (typeof raw === 'string') return raw;
  if (typeof raw === 'number' || typeof raw === 'boolean' || typeof raw === 'bigint') {
    return String(raw);
  }
  return '';
}

function readInputValue(el: Element | null, trim = true): string {
  if (el instanceof HTMLInputElement || el instanceof HTMLTextAreaElement) {
    // 密码首尾空格是密码的一部分，H5 兜底读取不得 trim 改写凭据。
    return trim ? el.value.trim() : el.value;
  }
  return '';
}

/**
 * 仅 H5：从原生 input/textarea 读取当前值（提交前兜底）。
 * @param scope 可选的容器选择器：页面上有多个 input 时必须限定，否则取到的是第一个 input
 *              （2026-12-14 报修页把「柜机编号」移到最后后，原先的「取第一个 input」会读到联系电话）
 */
export function readDomFieldValue(
  kind: 'input' | 'textarea' | 'password' = 'input',
  scope = ''
): string {
  // #ifdef H5
  if (typeof document === 'undefined') return '';
  const root = scope ? document.querySelector(scope) : null;
  const pick = (sel: string): Element | null =>
    root ? root.querySelector(sel) : document.querySelector(sel);
  if (kind === 'textarea') {
    return readInputValue(pick('textarea'));
  }
  if (kind === 'password') {
    return readInputValue(pick('input[type="password"]'), false);
  }
  return readInputValue(pick('.uni-input-input') || pick('uni-input input') || pick('input'));
  // #endif
  // #ifndef H5
  return '';
  // #endif
}

export function readDomPassword(): string {
  return readDomFieldValue('password');
}

export function readDomTextarea(): string {
  return readDomFieldValue('textarea');
}
