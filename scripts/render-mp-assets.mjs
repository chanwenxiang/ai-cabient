/**
 * 渲染小程序视觉资产（tab 图标 / 菜单图标）。
 *
 * 用法：node scripts/render-mp-assets.mjs
 * 依赖：系统 Chrome（Playwright channel=chrome）；产物为 PNG，覆盖：
 *   clients/consumer-mp/src/static/tab/*.png（含 landing 深底变体 *-darkbg*，配色同 utils/tabbar-skin.ts）
 *   clients/merchant-mp/src/static/tab/*.png
 *   clients/{consumer,merchant}-mp/src/static/menu/*.png
 * 🔴 清单按端拆分（SOLID_TAB_BY_APP / SOLID_MENU_BY_APP）：只生成各端实际引用的图标。
 *   2026-10-24 收敛为「在盘＝被引用」差集——此前单表写两端，谁重跑脚本谁复活 35 个 dead 图标。
 *   两端 pages.json / menuIcon('x') 调用方变更时须同步改这里，改完跑 P 类门禁核对。
 * 🔴 2026-12-13（CB-103 消费者端批）：两端统一面形 A（用户拍板「不要线性套图」），线性清单已留空。
 * 商品演示图（static/sku/*.jpg 及管理端 public/sku-demo）已于 2026-10-24 下线，不再同步；
 *   注意管理端 public/sku-demo 仍被 DemoDataService 种子 URL 引用，属后台跨端引用，别删。
 */
import { chromium } from 'playwright';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');

const GRAY = '#94a3b8';
const TEAL = '#0d9488';

// Reset page margins so the capture matches the SVG canvas exactly
// (the default 8px body margin used to shift every icon toward the top-left).
const RESET_CSS = 'html,body{margin:0;padding:0;overflow:hidden}';

// Render an SVG to a PNG of the exact requested size via a clipped screenshot.
// `size` 可以是数字（正方形，图标）或 { width, height }（横幅）。调用方必须让
// page 的 viewport 不小于该尺寸，否则 clip 会被截断。
async function renderSvgToPng(page, svgHtml, file, size) {
  const width = typeof size === 'number' ? size : size.width;
  const height = typeof size === 'number' ? size : size.height;
  await page.setContent(
    `<!doctype html><html><head><style>${RESET_CSS}</style></head><body>${svgHtml}</body></html>`
  );
  await page.screenshot({
    path: file,
    omitBackground: true,
    clip: { x: 0, y: 0, width, height }
  });
}

/** 精致 tab 图标：144x144（2x），圆角渐变底 + 白色线性图标。 */
const ICON_TEMPLATE = (glyph, active) =>
  active
    ? `<svg xmlns="http://www.w3.org/2000/svg" width="144" height="144" viewBox="0 0 48 48">
  <defs>
    <linearGradient id="g" x1="0" y1="0" x2="1" y2="1">
      <stop offset="0" stop-color="#0f766e"/>
      <stop offset="1" stop-color="#14b8a6"/>
    </linearGradient>
  </defs>
  <rect x="4" y="4" width="40" height="40" rx="13" fill="url(#g)"/>
  <g transform="translate(12,12) scale(1)" fill="none" stroke="#ffffff" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round">${glyph}</g>
</svg>`
    : `<svg xmlns="http://www.w3.org/2000/svg" width="144" height="144" viewBox="0 0 48 48">
  <rect x="4" y="4" width="40" height="40" rx="13" fill="#eef2f1"/>
  <g transform="translate(12,12) scale(1)" fill="none" stroke="${GRAY}" stroke-width="2.1" stroke-linecap="round" stroke-linejoin="round">${glyph}</g>
</svg>`;

const ICONS = {
  home: '<path d="M3 10.5 12 3l9 7.5"/><path d="M5 9.5V21h14V9.5"/><path d="M10 21v-5h4v5"/>',
  orders:
    '<path d="M7 3h10a2 2 0 0 1 2 2v16l-2-1.5-2 1.5-2-1.5-2 1.5-2-1.5L7 21V5a2 2 0 0 1 2-2Z"/><path d="M9 8h6M9 12h6"/>',
  mine: '<circle cx="12" cy="9" r="3.5"/><path d="M5 20a7 7 0 0 1 14 0"/>',
  devices:
    '<rect x="3" y="3" width="18" height="18" rx="2.5"/><path d="M12 3v18"/><path d="M8 9.5h8M8 14.5h8"/>',
  alerts:
    '<path d="M12 4a6 6 0 0 1 6 6v4l2 3H4l2-3v-4a6 6 0 0 1 6-6Z"/><path d="M10 20a2 2 0 0 0 4 0"/>'
};

/** 菜单/快捷项线性图标（Feather 风格，24 视图框；页面以 <image> 展示）
 *  字形定义全集；各端实际生成哪些名字见下方 MENU_ICONS_BY_APP。 */
const MENU_ICONS = {
  orders:
    '<path d="M6 3h12a1 1 0 0 1 1 1v17l-3-2-3 2-3-2-3 2V4a1 1 0 0 1 1-1Z"/><path d="M9 8h6M9 12h6"/>',
  coupons:
    '<path d="M20 8a3 3 0 0 1-3-3H7a3 3 0 0 1-3 3 3 3 0 0 1 0 8 3 3 0 0 1 3 3h10a3 3 0 0 1 3-3 3 3 0 0 1 0-8Z"/><path d="M12 5v14"/>',
  member: '<circle cx="12" cy="8" r="3.5"/><path d="M5 20a7 7 0 0 1 14 0"/>',
  recharge:
    '<rect x="3" y="6" width="18" height="13" rx="2"/><path d="M16 12h5v4h-5a2 2 0 0 1 0-4Z"/>',
  shopping:
    '<circle cx="9" cy="20" r="1.3"/><circle cx="17" cy="20" r="1.3"/><path d="M3 4h2l2.3 11h10.2L20 8H6"/>',
  hot: '<path d="M3 17l6-6 4 4 8-8"/><path d="M15 7h6v6"/>',
  balance:
    '<line x1="12" y1="2" x2="12" y2="22"/><path d="M17 6H9.5a3.5 3.5 0 0 0 0 7h5a3.5 3.5 0 0 1 0 7H6"/>',
  notice:
    '<path d="M18 8a6 6 0 0 0-12 0c0 7-3 9-3 9h18s-3-2-3-9"/><path d="M13.7 21a2 2 0 0 1-3.4 0"/>',
  help: '<circle cx="12" cy="12" r="9"/><path d="M9.4 9a2.6 2.6 0 0 1 5.2 0c0 1.7-2.6 2.1-2.6 3.6"/><path d="M12 17h.01"/>',
  repair:
    '<path d="M14.7 6.3a4 4 0 0 0-5.4 5.4L4 17l3 3 5.3-5.3a4 4 0 0 0 5.4-5.4l-2.6 2.6-2.8-2.8Z"/>',
  feedback: '<path d="M21 11.5a8 8 0 0 1-8 8H4l2-3a8 8 0 1 1 15-5Z"/>',
  agreement:
    '<path d="M14 3H7a2 2 0 0 0-2 2v14a2 2 0 0 0 2 2h10a2 2 0 0 0 2-2V8Z"/><path d="M14 3v5h5"/><path d="M9 13h6M9 17h4"/>',
  privacy: '<path d="M12 3l7 3v6c0 4-3 7-7 9-4-2-7-5-7-9V6Z"/>',
  refund: '<path d="M3 12a9 9 0 1 0 3-6.7"/><path d="M3 4v5h5"/>',
  billing: '<rect x="2" y="5" width="20" height="14" rx="2"/><path d="M2 10h20"/>',
  wechat:
    '<path d="M21 15a6 6 0 0 1-6 6H5l-2 2V10a6 6 0 0 1 6-6h6a6 6 0 0 1 6 6Z"/><path d="M8 12h.01M13 12h.01"/>',
  alipay: '<path d="M13 2 4 14h6l-1 8 9-12h-6Z"/>',
  mock: '<circle cx="12" cy="12" r="9"/><path d="M10 8.5l6 3.5-6 3.5Z"/>',
  phone: '<rect x="6" y="2" width="12" height="20" rx="3"/><path d="M11 18h2"/>',
  logout:
    '<path d="M9 21H5a2 2 0 0 1-2-2V5a2 2 0 0 1 2-2h4"/><path d="M16 17l5-5-5-5"/><path d="M21 12H9"/>',
  replenish: '<path d="M21 8l-9-5-9 5v8l9 5 9-5Z"/><path d="M3 8l9 5 9-5"/><path d="M12 13v8"/>',
  cabinet:
    '<rect x="3" y="3" width="7" height="7" rx="1"/><rect x="14" y="3" width="7" height="7" rx="1"/><rect x="3" y="14" width="7" height="7" rx="1"/><rect x="14" y="14" width="7" height="7" rx="1"/>',
  pending: '<circle cx="12" cy="12" r="9"/><path d="M12 7v5l3 2"/>',
  pricing:
    '<path d="M20.6 13.4 13.4 20.6a2 2 0 0 1-2.8 0L3 13V3h10l7.6 7.6a2 2 0 0 1 0 2.8Z"/><circle cx="7.5" cy="7.5" r="1.1"/>',
  settlements:
    '<rect x="3" y="6" width="18" height="13" rx="2"/><path d="M16 12h5v4h-5a2 2 0 0 1 0-4Z"/>',
  wallet:
    '<rect x="2" y="6" width="20" height="12" rx="2"/><circle cx="12" cy="12" r="2.3"/><path d="M6 12h.01M18 12h.01"/>',
  splits:
    '<circle cx="6" cy="6" r="3"/><circle cx="18" cy="6" r="3"/><circle cx="12" cy="18" r="3"/><path d="M8.5 7.5 11 16M15.5 7.5 13 16"/>',
  'line-wallet':
    '<path d="M10 13a5 5 0 0 0 7.5.5l3-3a5 5 0 0 0-7-7l-1.7 1.7"/><path d="M14 11a5 5 0 0 0-7.5-.5l-3 3a5 5 0 0 0 7 7l1.7-1.7"/>',
  disputes:
    '<path d="M12 3l7 3v6c0 4-3 7-7 9-4-2-7-5-7-9V6Z"/><path d="M12 8v4"/><path d="M12 16h.01"/>',
  business: '<path d="M18 20V10M12 20V4M6 20v-6"/>',
  team: '<path d="M17 21v-2a4 4 0 0 0-4-4H5a4 4 0 0 0-4 4v2"/><circle cx="9" cy="7" r="4"/><path d="M23 21v-2a4 4 0 0 0-3-3.87"/><path d="M16 3.13a4 4 0 0 1 0 7.75"/>',
  gift: '<rect x="3" y="8" width="18" height="4" rx="1"/><path d="M12 8v13"/><path d="M12 8H7a2.5 2.5 0 0 1 0-5c2 0 4 2.5 5 5Zm0 0h5a2.5 2.5 0 0 0 0-5c-2 0-4 2.5-5 5Z"/>',
  'check-circle': '<circle cx="12" cy="12" r="9"/><path d="m8.5 12 2.5 2.5 4.5-5"/>',
  warning: '<path d="M12 3 2 20h20Z"/><path d="M12 10v4"/><path d="M12 17h.01"/>',
  prep: '<rect x="5" y="3" width="14" height="18" rx="2"/><path d="M9 3h6v3H9z"/><path d="M8 11h8M8 15h5"/>'
};

/** 需要特殊配色的线性图标（如退出登录用警示红） */
const MENU_ICON_COLORS = {
  logout: '#ef4444'
};

/**
 * 面形（实心）图标集 —— 两端共用。
 * 2026-12-13（CB-103 图标批）：用户拍板「不要线性套图，看起来不像上线用的」⇒ 选 A「实心 + 镂空细节」。
 * 2026-12-13（同日消费者端批）：用户要求两个消费者小程序「也进行改造优化」并选「也换成面形 A」，
 * ⇒ 消费者端 22 个菜单图标 + 3 个 tab 两态（含 landing 深底变体）一并改面形，线性清单留空。
 *
 * 字段：
 *   fill      主体面形（可含多个子路径；多子路径允许重叠 ⇒ 用 nonzero 合并）
 *   hole      镂空细节：与 fill 拼成同一条 path 后用 evenodd 挖穿（背景透出，不依赖底色）。
 *             🔴 只用于「fill 是单一、不自交轮廓」的图标；多子路径重叠的图标写 hole 会被挖出假空洞
 *   white     主体内部的白色实心细节
 *   line      主体内部的白色描边细节
 *   selfLine  主体之间、与图标同色的连接线
 */
const SOLID_ICONS = {
  // —— tab ——
  home: {
    fill: 'M12 3.4 3.2 10.6a1 1 0 0 0-.3.7V20a1 1 0 0 0 1 1h5.3v-5.6h5.6V21h5.3a1 1 0 0 0 1-1v-8.7a1 1 0 0 0-.3-.7Z'
  },
  devices: {
    fill: 'M4.5 3h15a1.5 1.5 0 0 1 1.5 1.5v15a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 19.5v-15A1.5 1.5 0 0 1 4.5 3Z',
    hole: 'M6.2 6.2h4.9v11.6H6.2Z M12.9 6.2h4.9v11.6h-4.9Z'
  },
  alerts: {
    fill: 'M12 3a6 6 0 0 1 6 6v3.6l1.5 2.3a1 1 0 0 1-.84 1.55H5.34a1 1 0 0 1-.84-1.55L6 12.6V9a6 6 0 0 1 6-6Z M9.9 18.2h4.2a2.1 2.1 0 0 1-4.2 0Z'
  },
  mine: {
    fill: 'M12 4a4 4 0 1 1 0 8 4 4 0 0 1 0-8Z M4.5 20.5a7.5 7.5 0 0 1 15 0Z'
  },
  // —— 菜单 / 快捷项 ——
  billing: {
    fill: 'M4 5h16a1.5 1.5 0 0 1 1.5 1.5v11A1.5 1.5 0 0 1 20 19H4a1.5 1.5 0 0 1-1.5-1.5v-11A1.5 1.5 0 0 1 4 5Z',
    hole: 'M2.5 9h19v2.2h-19Z M6 14.4h3.4v1.6H6Z'
  },
  business: {
    fill: 'M5 20.5v-7a1.2 1.2 0 0 1 1.2-1.2h1.1A1.2 1.2 0 0 1 8.5 13.5v7Z M10.4 20.5V5.7A1.2 1.2 0 0 1 11.6 4.5h.8a1.2 1.2 0 0 1 1.2 1.2v14.8Z M15.8 20.5v-9.3a1.2 1.2 0 0 1 1.2-1.2h1.1a1.2 1.2 0 0 1 1.2 1.2v9.3Z'
  },
  cabinet: {
    fill: 'M4.5 3h15a1.5 1.5 0 0 1 1.5 1.5v15a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 19.5v-15A1.5 1.5 0 0 1 4.5 3Z',
    hole: 'M6.2 6.2h4.9v11.6H6.2Z M12.9 6.2h4.9v11.6h-4.9Z'
  },
  'check-circle': {
    fill: 'M12 3a9 9 0 1 1 0 18 9 9 0 0 1 0-18Z',
    line: '<path d="m8.4 12.2 2.6 2.6 4.6-5.2"/>'
  },
  disputes: {
    fill: 'M12 3l7 2.8v5.4c0 4.3-3 7.5-7 9.3-4-1.8-7-5-7-9.3V5.8Z',
    hole: 'M11 7.8h2v6.2h-2Z M11 15.6h2v2h-2Z'
  },
  help: {
    fill: 'M12 3a9 9 0 1 1 0 18 9 9 0 0 1 0-18Z',
    line: '<path d="M9.6 9.6a2.5 2.5 0 0 1 5 .2c0 1.7-2.6 2-2.6 3.5"/><path d="M12 16.9h.01"/>'
  },
  'line-wallet': {
    fill: 'M4 6h16a1.5 1.5 0 0 1 1.5 1.5v10a1.5 1.5 0 0 1-1.5 1.5H4A1.5 1.5 0 0 1 2.5 17V7.5A1.5 1.5 0 0 1 4 6Z',
    white: '<circle cx="15.2" cy="12.5" r="1.3"/><circle cx="18.6" cy="12.5" r="1.3"/>'
  },
  member: {
    fill: 'M12 4a4 4 0 1 1 0 8 4 4 0 0 1 0-8Z M4.5 20.5a7.5 7.5 0 0 1 15 0Z'
  },
  notice: {
    fill: 'M12 3a6 6 0 0 1 6 6v3.6l1.5 2.3a1 1 0 0 1-.84 1.55H5.34a1 1 0 0 1-.84-1.55L6 12.6V9a6 6 0 0 1 6-6Z M9.9 18.2h4.2a2.1 2.1 0 0 1-4.2 0Z'
  },
  orders: {
    fill: 'M6 3h12a1.5 1.5 0 0 1 1.5 1.5V21l-2.25-1.5L15 21l-3-1.5L9 21l-2.25-1.5L4.5 21V4.5A1.5 1.5 0 0 1 6 3Z',
    hole: 'M8 8h8v1.6H8Z M8 12h8v1.6H8Z'
  },
  pending: {
    fill: 'M12 3a9 9 0 1 1 0 18 9 9 0 0 1 0-18Z',
    line: '<path d="M12 7.2V12l3.2 2"/>'
  },
  prep: {
    fill: 'M6.5 4.5h2.2V3.8A1.3 1.3 0 0 1 10 2.5h4a1.3 1.3 0 0 1 1.3 1.3v.7h2.2A1.5 1.5 0 0 1 19 6v14a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 5 20V6a1.5 1.5 0 0 1 1.5-1.5Z',
    hole: 'M8.5 10h7v1.6h-7Z M8.5 13.6h7v1.6h-7Z M8.5 17.2h4.5v1.6H8.5Z'
  },
  pricing: {
    fill: 'M11.6 3H5.5A2.5 2.5 0 0 0 3 5.5v6.1a2.5 2.5 0 0 0 .73 1.77l7.6 7.6a2.5 2.5 0 0 0 3.54 0l6.1-6.1a2.5 2.5 0 0 0 0-3.54l-7.6-7.6A2.5 2.5 0 0 0 11.6 3Z',
    hole: 'M8 7.2a1.5 1.5 0 1 1 0 3 1.5 1.5 0 0 1 0-3Z'
  },
  replenish: {
    fill: 'M12 2.8 20.5 7.4v9.2L12 21.2 3.5 16.6V7.4Z',
    line: '<path d="M3.5 7.4 12 12l8.5-4.6M12 12v9.2"/>'
  },
  settlements: {
    fill: 'M12 4.5c4.4 0 8 1.6 8 3.5S16.4 11.5 12 11.5 4 9.9 4 8s3.6-3.5 8-3.5Z M4 10.6v3c0 1.9 3.6 3.5 8 3.5s8-1.6 8-3.5v-3c0 1.9-3.6 3.5-8 3.5s-8-1.6-8-3.5Z M4 15.6v3c0 1.9 3.6 3.5 8 3.5s8-1.6 8-3.5v-3c0 1.9-3.6 3.5-8 3.5s-8-1.6-8-3.5Z'
  },
  splits: {
    fill: 'M6 4.5a3.2 3.2 0 1 1 0 6.4 3.2 3.2 0 0 1 0-6.4Z M18 4.5a3.2 3.2 0 1 1 0 6.4 3.2 3.2 0 0 1 0-6.4Z M12 13.8a3.2 3.2 0 1 1 0 6.4 3.2 3.2 0 0 1 0-6.4Z',
    selfLine: '<path d="M8.2 9.8 10.8 14M15.8 9.8 13.2 14"/>'
  },
  team: {
    fill: 'M9 4a3.6 3.6 0 1 1 0 7.2 3.6 3.6 0 0 1 0-7.2Z M2.5 20.2a6.5 6.5 0 0 1 13 0Z M17.8 6a2.6 2.6 0 1 1 0 5.2 2.6 2.6 0 0 1 0-5.2Z M14.6 20.2a4.6 4.6 0 0 1 9.2 0Z'
  },
  wallet: {
    fill: 'M4 6h16a1.5 1.5 0 0 1 1.5 1.5v10a1.5 1.5 0 0 1-1.5 1.5H4A1.5 1.5 0 0 1 2.5 17V7.5A1.5 1.5 0 0 1 4 6Z',
    white: '<circle cx="16.6" cy="12.5" r="1.6"/>'
  },
  // —— 消费者端菜单图标（2026-12-13 CB-103 消费者端批：用户拍板与商家端统一面形 A）——
  agreement: {
    fill: 'M7 2.5h7.1L19.5 8v12.5a1.5 1.5 0 0 1-1.5 1.5H7a1.5 1.5 0 0 1-1.5-1.5v-16A1.5 1.5 0 0 1 7 2.5Z',
    hole: 'M8 11.6h8v1.6H8Z M8 15.2h5.5v1.6H8Z'
  },
  alipay: {
    fill: 'M13.6 2 4.6 13.6h5.5L8.7 22 19.4 9.9h-5.6Z'
  },
  balance: {
    fill: 'M12 2.6a9.4 9.4 0 1 1 0 18.8 9.4 9.4 0 0 1 0-18.8Z',
    line: '<path d="M8.8 7.6 12 11.4l3.2-3.8M12 11.4V17M9.4 12.4h5.2M9.4 14.8h5.2"/>'
  },
  coupons: {
    fill: 'M4.5 5.5h15A1.5 1.5 0 0 1 21 7v2.4a2.6 2.6 0 0 0 0 5.2V17a1.5 1.5 0 0 1-1.5 1.5h-15A1.5 1.5 0 0 1 3 17v-2.4a2.6 2.6 0 0 0 0-5.2V7a1.5 1.5 0 0 1 1.5-1.5Z',
    hole: 'M11.2 8.2h1.6v7.6h-1.6Z'
  },
  feedback: {
    fill: 'M12 3.4c4.7 0 8.5 3.2 8.5 7.2s-3.8 7.2-8.5 7.2c-.9 0-1.8-.1-2.6-.3l-4 2.6.8-3.9c-1.3-1.4-2.2-3.4-2.2-5.6 0-4 3.8-7.2 8.5-7.2Z',
    line: '<path d="M8.6 10h6.8M8.6 13.2h4.4"/>'
  },
  gift: {
    fill:
      'M3.5 8.4h17v3.4h-17Z M5 11.8h14v8.2a1.5 1.5 0 0 1-1.5 1.5h-11A1.5 1.5 0 0 1 5 20Z ' +
      'M8.2 3.2a2.6 2.6 0 1 1 0 5.2 2.6 2.6 0 0 1 0-5.2Z M15.8 3.2a2.6 2.6 0 1 1 0 5.2 2.6 2.6 0 0 1 0-5.2Z',
    line: '<path d="M12 8.8v12.2"/>'
  },
  hot: {
    fill: 'M12.4 2.6c.5 2.7 3 4.2 4.4 6.6 1.5 2.5 1.1 5.7-.8 7.9a6.4 6.4 0 0 1-9.6 0c-1.9-2.2-2.3-5.4-.8-7.9.4 1.3 1.1 2.2 2 2.7-.3-3 .6-6.3 4.8-9.3Z'
  },
  logout: {
    fill: 'M9.6 2.8H5.6a1.8 1.8 0 0 0-1.8 1.8v14.8a1.8 1.8 0 0 0 1.8 1.8h4v-2.2H6V5h3.6Z M12.6 7.3l3.9 3.9-3.9 3.9v-2.6H9.4V9.9h3.2Z'
  },
  mock: {
    fill: 'M12 2.6a9.4 9.4 0 1 1 0 18.8 9.4 9.4 0 0 1 0-18.8Z',
    white: '<path d="M9.8 7.6 16.2 12l-6.4 4.4Z"/>'
  },
  phone: {
    fill: 'M7.5 2h9A1.5 1.5 0 0 1 18 3.5v17a1.5 1.5 0 0 1-1.5 1.5h-9A1.5 1.5 0 0 1 6 20.5v-17A1.5 1.5 0 0 1 7.5 2Z',
    hole: 'M10.4 17.4h3.2v1.5h-3.2Z'
  },
  privacy: {
    fill: 'M12 2.6 19.6 5.5v6.1c0 4.4-3.1 8-7.6 9.8-4.5-1.8-7.6-5.4-7.6-9.8V5.5Z',
    line: '<path d="m8.7 12 2.5 2.5 4.3-5"/>'
  },
  recharge: {
    fill: 'M4 5.5h16a1.5 1.5 0 0 1 1.5 1.5v10a1.5 1.5 0 0 1-1.5 1.5H4A1.5 1.5 0 0 1 2.5 17V7A1.5 1.5 0 0 1 4 5.5Z',
    line: '<path d="M12 8.8v6.4M8.8 12h6.4"/>'
  },
  refund: {
    fill: 'M12 2.6a9.4 9.4 0 1 1 0 18.8 9.4 9.4 0 0 1 0-18.8Z',
    line: '<path d="M8.4 9.6 6.6 11.4l1.8 1.8M6.8 11.4h6a2.8 2.8 0 0 1 0 5.6h-2"/>'
  },
  repair: {
    fill: 'M14.7 6.3a4 4 0 0 0-5.4 5.4L4 17l3 3 5.3-5.3a4 4 0 0 0 5.4-5.4l-2.6 2.6-2.8-2.8Z'
  },
  shopping: {
    fill: 'M2.5 3.5h2.6l.9 3.2h14.4l-1.7 7.4a1.2 1.2 0 0 1-1.17.93H7.6a1.2 1.2 0 0 1-1.17-.93L4.3 5.1H2.5Z M9 17a1.7 1.7 0 1 1 0 3.4A1.7 1.7 0 0 1 9 17Z M16.6 17a1.7 1.7 0 1 1 0 3.4 1.7 1.7 0 0 1 0-3.4Z'
  },
  wechat: {
    fill: 'M12 3.8c4.5 0 8.2 3 8.2 6.7s-3.7 6.7-8.2 6.7c-.8 0-1.6-.1-2.4-.3L5.8 19.6l.7-3.3c-1.6-1.3-2.5-3.4-2.5-5.8 0-3.7 3.6-6.7 8-6.7Z',
    white: '<circle cx="9.4" cy="10.3" r="1.2"/><circle cx="14.6" cy="10.3" r="1.2"/>'
  },
  // 常驻柜星标（从字符「★」并入本套图）：未选=浅灰实心，选中=琥珀实心
  star: {
    fill: 'M12 3.6l2.6 5.3 5.9.9-4.3 4.1 1 5.8L12 17l-5.2 2.7 1-5.8-4.3-4.1 5.9-.9Z'
  },
  'star-on': {
    fill: 'M12 3.6l2.6 5.3 5.9.9-4.3 4.1 1 5.8L12 17l-5.2 2.7 1-5.8-4.3-4.1 5.9-.9Z'
  }
};

/** 面形图标特殊配色（缺省品牌青） */
const SOLID_ICON_COLORS = {
  star: '#cbd5e1',
  'star-on': '#f59e0b',
  logout: '#ef4444'
};

/** tab 面形图标两态配色：与各端 pages.json tabBar 的 color / selectedColor 同源 */
const SOLID_TAB_COLORS_BY_APP = {
  'clients/merchant-mp': { normal: '#64748b', active: TEAL },
  'clients/consumer-mp': { normal: '#86a89a', active: TEAL }
};

/** 消费者端深色落地页皮肤（utils/tabbar-skin.ts 的 landing）：未选中提亮灰绿、选中纯白 */
const SOLID_TAB_DARKBG_COLORS = { normal: '#9cbfb6', active: '#ffffff' };

/** 面形 tab 图标（微信 tabBar 建议 81px）；consumer 额外生成 -darkbg 变体 */
const SOLID_TAB_BY_APP = {
  'clients/merchant-mp': ['home', 'devices', 'alerts', 'mine'],
  'clients/consumer-mp': ['home', 'orders', 'mine']
};
const SOLID_TAB_DARKBG_APPS = ['clients/consumer-mp'];

/** 面形菜单图标（merchant 20 + consumer 22） */
const SOLID_MENU_BY_APP = {
  'clients/merchant-mp/src/static/menu': [
    'billing',
    'business',
    'cabinet',
    'check-circle',
    'disputes',
    'help',
    'line-wallet',
    'member',
    'notice',
    'orders',
    'pending',
    'prep',
    'pricing',
    'replenish',
    'settlements',
    'splits',
    'team',
    'wallet',
    'star',
    'star-on'
  ],
  'clients/consumer-mp/src/static/menu': [
    'agreement',
    'alipay',
    'balance',
    'billing',
    'coupons',
    'disputes',
    'feedback',
    'gift',
    'help',
    'hot',
    'logout',
    'member',
    'mock',
    'notice',
    'orders',
    'phone',
    'privacy',
    'recharge',
    'refund',
    'repair',
    'shopping',
    'wechat'
  ]
};

// tab 图标按端拆分（对齐 2026-10-24 清理后的在盘集）。两端都已改面形套图（见 SOLID_TAB_BY_APP），
// 线性清单留空；ICONS 仍作字形全集，缺字形时 fail-closed 报错。
const TAB_ICONS_BY_APP = {};

// 线性菜单图标按端拆分：两端都已改面形套图（见 SOLID_MENU_BY_APP），线性清单留空。
const MENU_ICONS_BY_APP = {};

const MENU_ICON_TEMPLATE = (
  path,
  color
) => `<svg xmlns="http://www.w3.org/2000/svg" width="96" height="96" viewBox="0 0 24 24">
  <g transform="translate(2.4,2.4) scale(0.8)" fill="none" stroke="${color}" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">${path}</g>
</svg>`;

/** 面形图标模板：24 网格缩到 0.86（实心图标视觉更重，留白比线性套图少一档）。 */
const SOLID_ICON_TEMPLATE = (
  g,
  color,
  size
) => `<svg xmlns="http://www.w3.org/2000/svg" width="${size}" height="${size}" viewBox="0 0 24 24">
  <g transform="translate(1.7,1.7) scale(0.86)">
    ${g.selfLine ? `<g fill="none" stroke="${color}" stroke-width="2" stroke-linecap="round">${g.selfLine}</g>` : ''}
    <path d="${g.hole ? `${g.fill} ${g.hole}` : g.fill}" fill="${color}" fill-rule="${g.hole ? 'evenodd' : 'nonzero'}"/>
    ${g.white ? `<g fill="#ffffff">${g.white}</g>` : ''}
    ${g.line ? `<g fill="none" stroke="#ffffff" stroke-width="2" stroke-linecap="round" stroke-linejoin="round">${g.line}</g>` : ''}
  </g>
</svg>`;

async function main() {
  const browser = await chromium.launch({ channel: 'chrome', headless: true });
  try {
    const tabPage = await browser.newPage({ viewport: { width: 144, height: 144 } });
    for (const [appDir, names] of Object.entries(TAB_ICONS_BY_APP)) {
      for (const name of names) {
        const glyph = ICONS[name];
        if (!glyph) {
          throw new Error(
            `render-mp-assets: TAB_ICONS_BY_APP 引用了 ICONS 里不存在的字形「${name}」`
          );
        }
        for (const [suffix, active] of [
          ['', false],
          ['-active', true]
        ]) {
          const file = path.join(root, `${appDir}/src/static/tab/${name}${suffix}.png`);
          await renderSvgToPng(tabPage, ICON_TEMPLATE(glyph, active), file, 144);
        }
      }
    }
    // 菜单/快捷项线性图标（清单按端拆分，见 MENU_ICONS_BY_APP 头注释）
    const menuPage = await browser.newPage({ viewport: { width: 96, height: 96 } });
    for (const [rel, names] of Object.entries(MENU_ICONS_BY_APP)) {
      for (const name of names) {
        const d = MENU_ICONS[name];
        if (!d) {
          throw new Error(
            `render-mp-assets: MENU_ICONS_BY_APP 引用了 MENU_ICONS 里不存在的字形「${name}」`
          );
        }
        const color = MENU_ICON_COLORS[name] || TEAL;
        const file = path.join(root, `${rel}/${name}.png`);
        await renderSvgToPng(menuPage, MENU_ICON_TEMPLATE(d, color), file, 96);
      }
    }
    // 面形图标（tab + 菜单；2026-12-13 CB-103 用户拍板「实心 + 镂空细节」，两端统一）
    const solidTabPage = await browser.newPage({ viewport: { width: 96, height: 96 } });
    for (const [appDir, names] of Object.entries(SOLID_TAB_BY_APP)) {
      const colors =
        SOLID_TAB_COLORS_BY_APP[appDir] || SOLID_TAB_COLORS_BY_APP['clients/merchant-mp'];
      const withDarkbg = SOLID_TAB_DARKBG_APPS.includes(appDir);
      for (const name of names) {
        const g = SOLID_ICONS[name];
        if (!g) {
          throw new Error(
            `render-mp-assets: SOLID_TAB_BY_APP 引用了 SOLID_ICONS 里不存在的字形「${name}」`
          );
        }
        for (const [suffix, active] of [
          ['', false],
          ['-active', true]
        ]) {
          const file = path.join(root, `${appDir}/src/static/tab/${name}${suffix}.png`);
          await renderSvgToPng(
            solidTabPage,
            SOLID_ICON_TEMPLATE(g, active ? colors.active : colors.normal, 81),
            file,
            81
          );
          if (withDarkbg) {
            const darkFile = path.join(
              root,
              `${appDir}/src/static/tab/${name}-darkbg${suffix}.png`
            );
            await renderSvgToPng(
              solidTabPage,
              SOLID_ICON_TEMPLATE(
                g,
                active ? SOLID_TAB_DARKBG_COLORS.active : SOLID_TAB_DARKBG_COLORS.normal,
                81
              ),
              darkFile,
              81
            );
          }
        }
      }
    }
    for (const [rel, names] of Object.entries(SOLID_MENU_BY_APP)) {
      for (const name of names) {
        const g = SOLID_ICONS[name];
        if (!g) {
          throw new Error(
            `render-mp-assets: SOLID_MENU_BY_APP 引用了 SOLID_ICONS 里不存在的字形「${name}」`
          );
        }
        const color = SOLID_ICON_COLORS[name] || TEAL;
        const file = path.join(root, `${rel}/${name}.png`);
        await renderSvgToPng(menuPage, SOLID_ICON_TEMPLATE(g, color, 96), file, 96);
      }
    }
    await tabPage.close();
    await menuPage.close();
    await solidTabPage.close();

    console.log('render-mp-assets ok（两端面形套图已渲染）');
  } finally {
    await browser.close();
  }
}

main().catch((e) => {
  console.error(e);
  process.exit(1);
});
