/**
 * Grafana iframe 失败判定：iframe 的 load 事件在 401、落回后台 SPA、
 * Grafana 登录页时同样触发，只看 load 会把坏框当正常看板。
 * 同源时读 iframe 当前路径与文档特征分类；跨源读不到则报 unknown，不假装正常。
 */
export type GrafanaFrameState =
  'loading' | 'ok' | 'admin-fallback' | 'login' | 'blank' | 'unknown' | 'timeout';

export function classifyGrafanaFrame(input: {
  /** iframe 当前路径（同源可读），跨源/未加载为 null */
  pathname: string | null;
  /** 文档标题，跨源为 null */
  title: string | null;
  /** 是否存在 Grafana 面板/应用根节点 */
  hasGrafanaRoot: boolean;
  /** 文档正文是否近乎空白 */
  bodyBlank: boolean;
}): GrafanaFrameState {
  const { pathname, title, hasGrafanaRoot, bodyBlank } = input;
  if (pathname == null) return 'unknown';
  const path = pathname.toLowerCase();
  if (path.startsWith('/admin') || path === '/' || path.startsWith('/login')) {
    return 'admin-fallback';
  }
  if (path.includes('/login') || (title || '').toLowerCase().includes('login')) {
    return 'login';
  }
  if (hasGrafanaRoot) return 'ok';
  if (bodyBlank) return 'blank';
  return 'unknown';
}

export function grafanaFrameMessage(state: GrafanaFrameState): string {
  switch (state) {
    case 'admin-fallback':
      return '看板入口未生效：框内落回了后台页面而非 Grafana，请联系运维确认网关路由，不要在框内重复登录';
    case 'login':
      return 'Grafana 要求登录：请使用运维开通的看板账号，或联系运维确认匿名查看与网关认证配置';
    case 'blank':
      return '看板框内为空白：Grafana 可能未启动、被网关拦截或入口未生效，请联系运维确认';
    case 'timeout':
      return '看板加载超时：Grafana 或网关可能不可达，请刷新重试或联系运维确认';
    case 'unknown':
      return '看板状态无法确认（跨源或内容未识别），如框内异常请联系运维确认入口配置';
    default:
      return '';
  }
}

/** 从 iframe 元素采样判定输入；跨源访问抛错时返回 unknown 输入。 */
export function probeGrafanaFrame(frame: HTMLIFrameElement): GrafanaFrameState {
  try {
    const win = frame.contentWindow;
    const doc = frame.contentDocument;
    if (!win || !doc) return 'unknown';
    const hasGrafanaRoot = Boolean(
      doc.querySelector('[data-panelid], [class*="grafana"], #reactRoot')
    );
    const bodyText = (doc.body?.innerText || '').trim();
    return classifyGrafanaFrame({
      pathname: win.location.pathname,
      title: doc.title || null,
      hasGrafanaRoot,
      bodyBlank: bodyText.length === 0
    });
  } catch {
    return 'unknown';
  }
}
