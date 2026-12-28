/**
 * 营销位 ctaPath 统一校验与打开（2026-10-23 审计 M3）。
 *
 * 背景：marketing/index.vue 的 openPath 与 marketing-ad-banner 的 onTap 各写一套跳转，
 * banner 侧无路径校验且 fail 静默吞掉，坏配置在两处表现不一致。抽此处统一口径。
 */

/** 仅允许本小程序页面路径：/pages/ 前缀、禁止外链 / 协议跳转 / 空白与反斜杠 */
export function isSafeCampaignPath(path?: string | null): boolean {
  if (!path) return false;
  const raw = String(path).trim();
  if (!raw.startsWith('/pages/') || /[\s\\]/.test(raw) || raw.includes('://')) return false;
  return true;
}

/** tabBar 页面（navigateTo 不支持，须 switchTab）；只认三张 tab 页本身，
 * 同目录下的非 tab 子页（如 /pages/index/xxx）必须走 navigateTo。 */
const TAB_PAGES = ['/pages/index/index', '/pages/orders/orders', '/pages/mine/mine'];

function isTabPage(pathOnly: string): boolean {
  return TAB_PAGES.includes(pathOnly);
}

export interface TabPageIntent {
  key: string;
  value: string;
}

const ORDER_FILTERS = ['all', 'paid', 'pending', 'issue', 'refunded', 'cancelled'];

/**
 * tabBar 页 switchTab 不能带 query：把定位参数翻译成目标页已消费的一次性 storage 意图，
 * 否则 `/pages/orders/orders?filter=pending`、`/pages/index/index?deviceId=...`
 * 这类深链会在 switchTab 时被整段剥掉，落到默认筛选/默认首页（定位失效）。
 * 只翻译目标页确实消费的键，未知键不落盘（不发明契约）。
 */
export function tabPageIntents(path?: string | null): TabPageIntent[] {
  if (!path) return [];
  const raw = String(path).trim();
  const [pathOnly, query = ''] = raw.split('?');
  if (!query) return [];
  const params = new Map<string, string>();
  for (const pair of query.split('&')) {
    const idx = pair.indexOf('=');
    if (idx <= 0) continue;
    try {
      params.set(pair.slice(0, idx), decodeURIComponent(pair.slice(idx + 1)));
    } catch {
      params.set(pair.slice(0, idx), pair.slice(idx + 1));
    }
  }
  const intents: TabPageIntent[] = [];
  if (pathOnly === '/pages/orders/orders') {
    const filter = String(params.get('filter') || params.get('status') || '')
      .trim()
      .toLowerCase();
    if (ORDER_FILTERS.includes(filter)) {
      intents.push({ key: 'orders_pending_filter', value: filter });
    }
    const orderId = String(params.get('orderId') || '').trim();
    if (orderId) intents.push({ key: 'orders_locate_order_id', value: orderId });
  }
  if (pathOnly === '/pages/index/index') {
    const deviceId = String(params.get('deviceId') || '').trim();
    if (deviceId) intents.push({ key: 'browse_device_id', value: deviceId });
  }
  return intents;
}

/** 把 tab 页定位意图落盘（目标页 onShow 一次性消费）；登录回跳与营销位跳转共用。 */
export function stashTabPageIntents(path?: string | null): void {
  for (const intent of tabPageIntents(path)) {
    try {
      uni.setStorageSync(intent.key, intent.value);
    } catch {
      /* ignore */
    }
  }
}

/**
 * 打开营销位跳转路径。非法路径静默返回（营销位失败不打扰主流程，与列表加载静默口径一致）；
 * tabBar 页走 switchTab（定位参数先经 stashTabPageIntents 交接），其余走 navigateTo。
 */
export function openCampaignPath(path?: string | null): void {
  if (!isSafeCampaignPath(path)) return;
  const raw = String(path).trim();
  const pathOnly = raw.split('?')[0] || raw;
  if (isTabPage(pathOnly)) {
    stashTabPageIntents(raw);
    uni.switchTab({ url: pathOnly });
    return;
  }
  uni.navigateTo({ url: raw, fail: () => {} });
}
