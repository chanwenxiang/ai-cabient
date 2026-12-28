<script setup lang="ts">
import { watch } from 'vue';
import { onLaunch } from '@dcloudio/uni-app';
import { ensureConsumerAuth, isConsumerLoggedIn } from '@/utils/consumer-api';
import { loadRuntimeDict } from '@/utils/dict-runtime';
// 全局兜底（三端统一 shared-uni 模块）：JS 异常落 console、坏码/失效链接回首页、新版本更新提示
// 🔴 shared-uni 无 @dcloudio/uni-app 依赖，钩子在此导入后注入（见 app-guards.ts 注释）
import { installAlipayPrivacyListener } from '@aicabinet/shared-uni/privacy-consent';
import { installAppGuards } from '@aicabinet/shared-uni/app-guards';
import { createErrorReporter, createUniRequestTransport } from '@aicabinet/shared-uni/error-report';
import { installUpdatePrompt } from '@aicabinet/shared-uni/update-prompt';
import { useNetworkStatus } from '@aicabinet/shared-uni/use-network-status';
import { onError, onPageNotFound, onUnhandledRejection } from '@dcloudio/uni-app';

// 前端异常可观测性：全局异常入本地队列（上限/去重/采样/脱敏，见 error-report.ts）。
// 🔴 后端 POST /api/client-errors 尚不存在：未配置 VITE_CLIENT_ERROR_REPORT_URL
//    （全地址，如 https://<域名>/api/client-errors）时只入队不发请求，不臆造已通。
const errorReporter = createErrorReporter({
  app: 'consumer-mp',
  transport: createUniRequestTransport(import.meta.env.VITE_CLIENT_ERROR_REPORT_URL),
  getRoute: () => {
    try {
      const pages = getCurrentPages();
      return pages[pages.length - 1]?.route;
    } catch {
      return undefined;
    }
  }
});

installAppGuards(
  { onError, onUnhandledRejection, onPageNotFound },
  {
    homePath: '/pages/index/index',
    report: (err, kind) => {
      errorReporter.capture(err, kind);
    }
  }
);
installUpdatePrompt();

// R18-B：断网全局监听对齐 merchant-mp/admin-vue。此前消费者端只有开门落地页
// 接了 useNetworkStatus，充值/订单/结果等页断网无任何主动提示，用户点支付
// 只能干等 12s 请求超时。App 级启动、引用计数与落地页共存；首帧不播报。
const { offline: netOffline, startNetworkWatch } = useNetworkStatus();
startNetworkWatch();
watch(netOffline, (down) => {
  uni.showToast({
    title: down ? '网络已断开，请检查手机网络' : '网络已恢复',
    icon: 'none',
    duration: 2400
  });
});

onLaunch(async () => {
  installAlipayPrivacyListener();
  try {
    await ensureConsumerAuth();
    if (isConsumerLoggedIn()) {
      await loadRuntimeDict();
    }
  } catch {
    // 冷启动鉴权/字典失败不得变成未处理拒绝：各页 onShow 会再 ensure，字典有内置兜底。
  }
});
</script>

<style>
@import '@aicabinet/shared-uni/theme.css';

/* H5：html/body 与 page 同源字体，避免壳层落成浏览器默认 Noto */
html,
body,
#app {
  font-family: var(--app-font);
  font-size: var(--app-font-size-root);
}

/* 微信小程序 page 节点标准：height 100% 供 tabBar 页 flex 一屏布局 */
page,
uni-page-body {
  /* 与 shared-uni / merchant / admin 统一主色 var(--brand) */
  --brand: #0d9488;
  --brand-2: #0d9488;
  --brand-deep: #115e59;
  --brand-ink: #0f3f3c;
  --brand-wx: #07c160;
  --brand-wx-light: #06ae56;
  --brand-wx-shadow: rgba(7, 193, 96, 0.28);
  --brand-soft: #f0fdfa;
  --brand-mist: #ccfbf1;

  /* —— 2026-12-10：与 theme.css 同步补齐（消费端收编的 6 个真令牌，原为未声明 + 生效兜底）—— */
  --text-secondary: #6b7280;
  --bg-page: #f5f6f8;
  --bg-card: #ffffff;
  --border-color: #eef2f6;
  --text-danger: #d4380d;
  --text-success: #389e0d;

  /* —— 语义色 + 间距阶（theme.css Phase 1 同步兜底）—— */
  --color-pos: #16a34a;
  --color-neg: #b91c1c;
  --gap-xs: 8rpx;
  --gap-sm: 16rpx;
  --gap-md: 24rpx;
  --gap-lg: 32rpx;
  /*
   * 令牌兜底：theme.css 把令牌声明在 :root 上。
   * WebView 渲染器（本项目 app.json 未开 skyline）下 :root 命中 <html>，可正常继承；
   * 但 Skyline 的官方「选择器支持」表列出的伪类只有 :first-child/:last-child/:not/
   * :only-child/:empty/:nth-child，不含 :root（CSS 变量本身是支持的），届时 :root 上的声明会静默失效。
   * 故在 page 上把页面实际用到的令牌补齐。值须与 theme.css 逐字一致，改一处必须同步另一处。
   */
  --white: #ffffff;
  --card-bg: #ffffff;
  --surface-muted: #f4f7f5;
  --success: #16a34a;
  --warning: #b45309;
  --danger: #b91c1c;
  --mask-bg: rgba(15, 23, 42, 0.62);
  --app-font:
    'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei UI', 'Microsoft YaHei', 'Noto Sans SC',
    'Source Han Sans SC', sans-serif;
  --on-deep-opacity-50: 0.5;
  --on-deep-opacity-78: 0.78;
  --on-deep-opacity-88: 0.88;
  --on-deep-opacity-92: 0.92;
  --on-deep-opacity-95: 0.95;
  --on-deep-glass-bg: rgba(4, 31, 26, 0.62);
  --on-deep-mask-bg: rgba(4, 31, 26, 0.42);
  --on-deep-border: rgba(255, 255, 255, 0.22);
  --on-deep-border-soft: rgba(255, 255, 255, 0.16);
  --on-deep-fill: rgba(255, 255, 255, 0.14);
  --on-deep-fill-soft: rgba(255, 255, 255, 0.12);
  --on-deep-track: rgba(255, 255, 255, 0.2);
  --on-deep-text-78: rgba(255, 255, 255, 0.78);
  /* 自定义导航栏（AppNavBar）在消费端的提亮底色 */
  --nav-bar-bg: #0d9488;
  --color-primary: var(--brand);
  --color-primary-deep: var(--brand-deep);
  --color-primary-soft: var(--brand-soft);
  /* 绿字用 brand-deep（brand 白底 3.74:1 不达标） */
  --color-link: var(--brand-deep);
  --color-danger: var(--danger);
  --color-link-secondary: #576b95;
  --color-text-primary: var(--text-primary);
  --color-text-secondary: var(--text-muted);
  --color-text-muted: var(--text-subtle);
  --color-bg-page: var(--page-bg);
  --page-bg: #f5f6f8;
  --z-modal: 10060;
  --page-gutter: 24rpx;
  --spacing-sm: 12rpx;
  --spacing-md: 16rpx;
  --spacing-lg: 24rpx;
  /* 2026-12-13 CB-103 消费者端批：与商家端同口径（原为 none，卡片全靠灰底区分、没有层次） */
  --shadow-card: 0 2rpx 12rpx rgba(15, 23, 42, 0.04);
  --radius-btn: 16rpx;
  --font-size-xs: 20rpx;
  --font-size-sm: 22rpx;
  --font-size-caption: 24rpx;
  --font-size-body: 26rpx;
  --font-size-md: 28rpx;
  --font-size-lg: 30rpx;
  --font-size-xl: 32rpx;
  --font-size-h3: 34rpx;
  --font-size-h2: 40rpx;
  --font-size-h1: 44rpx;
  --font-size-display-sm: 36rpx;
  --font-size-display: 48rpx;
  --text-muted: #64748b;
  /* 2026-12-24 体验审查 M25：subtle 原 #94a3b8 白底 2.56:1 却被用于正文级信息；
     加深至与 muted 同档（4.76:1），subtle 只保留语义层级不再牺牲可读性。
     ⚠️ shared-uni/theme.css 同名令牌需同步（不在 consumer-mp 范围，已上报）。 */
  --text-subtle: #64748b;
  /* 小程序圆角用 rpx，对齐共享 4 档 token；2026-12-13 CB-103 与商家端同口径卡片 24rpx */
  --radius-pill: 999rpx;
  --radius-card: 24rpx;
  --radius-panel: 16rpx;
  --radius-control: 16rpx;
  --radius-tag: 8rpx;
  --card-radius: var(--radius-card);
  --text-primary: #14201b;
  /* —— 令牌兜底（值同 shared-uni/theme.css :root，逐字复制；勿只改一侧）—— */
  --app-font-mono:
    'SF Mono', 'Cascadia Mono', 'Consolas', 'Sarasa Mono SC', ui-monospace, monospace;
  --el-font-family: var(--app-font);
  --app-font-size-root: 14px;
  --brand-alipay: #1677ff;
  --brand-alipay-light: #4096ff;
  --brand-alipay-shadow: rgba(22, 119, 255, 0.28);
  --accent-orange: #c2410c;
  --info: #0369a1;
  --info-soft: #e0f2fe;
  --warning-soft: #fff7ed;
  --danger-soft: #fef2f2;
  --success-soft: #e8f8ef;
  --accent-rose: #be185d;
  --accent-rose-soft: #fce7f3;
  --page-tint: #f0fdfa;
  --chart-1: #2dd4bf;
  --chart-2: #60a5fa;
  --chart-3: #fbbf24;
  --chart-4: #a78bfa;
  --chart-5: #f97316;
  --color-white: var(--white);
  --card-border: #e2e8f0;
  --section-gap: 20rpx;
  --font-weight-regular: 400;
  --font-weight-medium: 500;
  --font-weight-semibold: 600;
  --font-weight-bold: 700;
  --line-height-tight: 1.25;
  --line-height-body: 1.5;
  --color-success: var(--success);
  --color-warning: var(--warning);
  --color-info: var(--info);
  --color-bg-card: var(--card-bg);
  --color-border: var(--card-border);
  --color-border-subtle: #f3f4f6;
  height: 100%;
  /* 默认白底；首页沉浸绿由 pages.json backgroundColor + 页内样式覆盖 */
  background-color: var(--page-bg);
  font-family: var(--app-font);
  font-size: 28rpx;
  color: var(--text-primary);
  box-sizing: border-box;
  overflow-x: hidden;
  scrollbar-width: none;
  -ms-overflow-style: none;
}
page::-webkit-scrollbar,
uni-page-body::-webkit-scrollbar {
  width: 0;
  height: 0;
  display: none;
}

.page-root {
  min-height: 100%;
  box-sizing: border-box;
  overflow-x: hidden;
  background: var(--page-bg);
}

/* 自定义顶栏：与系统 uni-page-head（48px）对齐，禁止负 margin 顶穿圆角 */

/* 底栏/粘性条：隔离层，避免列表内容盖住或透视 */
.cart-bar,
.app-footer-bar {
  isolation: isolate;
  background-clip: padding-box;
}

.filter-chip {
  display: inline-flex;
  align-items: center;
  padding: 10rpx 22rpx;
  border-radius: var(--radius-pill);
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  background: var(--white);
  border: 1rpx solid rgba(13, 148, 136, 0.12);
  white-space: nowrap;
}
.filter-chip.active {
  color: var(--white);
  background: var(--brand);
  border-color: var(--brand);
  font-weight: 600;
}

.tabs-pill {
  display: flex;
  flex-wrap: wrap;
  gap: 12rpx;
  margin-bottom: 20rpx;
}

.info-row {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--gap-sm);
  padding: 12rpx 0;
  font-size: 26rpx;
}
.info-row .lbl,
.info-label {
  color: var(--text-muted);
  flex-shrink: 0;
}
.info-row .val,
.info-value {
  color: var(--text-primary);
  text-align: right;
  word-break: break-all;
}

.empty-title {
  display: block;
  font-size: 32rpx;
  font-weight: 650;
  color: var(--text-primary);
  margin-bottom: var(--gap-xs);
}
.empty-desc {
  display: block;
  font-size: 26rpx;
  color: var(--text-muted);
  line-height: 1.45;
  margin-bottom: var(--gap-md);
}

button::after {
  border: none !important;
}

button,
uni-button {
  display: inline-flex !important;
  align-items: center !important;
  justify-content: center !important;
  text-align: center !important;
  line-height: 1.2 !important;
}

/* 微信/H5 input：真机仅靠 padding 易被压扁，需显式高度 */
input {
  box-sizing: border-box;
  min-height: 88rpx;
  height: 88rpx;
  font-size: 28rpx;
  line-height: 1.4;
  padding: 0 var(--page-gutter);
}

/*
 * M02 布局模型：水平 gutter 由 .page-body / 页面 padding 承担；.card 仅纵向间距。
 * 与 merchant App.vue 保持同一语义（勿改回四边 page-gutter）。
 */
.card {
  background: var(--white);
  border-radius: var(--radius-card);
  padding: var(--gap-lg);
  margin: 0 0 var(--gap-sm);
  width: auto;
  max-width: 100%;
  box-sizing: border-box;
  border: none;
  /* 2026-12-13 CB-103：改走令牌（原先写死 none，页面各自再覆写一套阴影 ⇒ 同一张卡三套深度） */
  box-shadow: var(--shadow-card);
}

.wx-cells {
  margin: var(--gap-sm) 0 0;
  background: #fff;
  overflow: hidden;
}
.wx-cell {
  position: relative;
  padding: var(--gap-lg);
  background: #fff;
  box-sizing: border-box;
}
.wx-cell + .wx-cell::before {
  content: '';
  position: absolute;
  left: 32rpx;
  right: 0;
  top: 0;
  height: 1rpx;
  background: rgba(0, 0, 0, 0.1);
  transform: scaleY(0.5);
  transform-origin: 0 0;
}
.wx-cell-hover {
  background: #ececec !important;
}
.wx-dot {
  width: 16rpx;
  height: 16rpx;
  border-radius: 16rpx;
  background: #fa5151;
  flex-shrink: 0;
}

.page-body {
  /* 2026-10-28：补顶部留白——此前仅有左右 gutter，内容直接贴住导航栏/筛选区（与 .page 的 24rpx 对齐） */
  padding: var(--gap-md) var(--page-gutter) 0;
  box-sizing: border-box;
}

.meta {
  color: var(--text-subtle);
  font-size: 26rpx;
}

/*
 * 2026-12-17 按钮收敛：原 `.cart-cta, .app-btn--primary` / `.app-btn--outline` /
 * `.btn-block, .app-btn--block` 三条把 app-button 的 BEM 类在全局又声明了一套。
 * app-button 未设 styleIsolation（默认 isolated），全局选择器穿不进组件 ⇒ 这三处
 * `.app-btn--*` 本就是死规则，却是「第二份真相」：`.app-btn--outline` 把背景写死 #fff、
 * `.app-btn--block` 的 `min-width:0 !important` 会抵消组件声明的 88rpx 横向热区下限。
 * 一旦组件改 apply-shared 就会立刻咬人。删掉 `.app-btn--*`，只留页面级 `.cart-cta` /
 * `.btn-block`；app-button 外观一律以组件自身定义为准。
 */
.cart-cta {
  background: var(--brand);
  color: var(--white);
  border: none;
  border-radius: var(--radius-btn, 16rpx);
  display: flex;
  align-items: center;
  justify-content: center;
  font-weight: 500;
  box-shadow: none;
  box-sizing: border-box;
}

.btn-block {
  width: 100% !important;
  max-width: none !important;
  min-width: 0 !important;
  align-self: stretch !important;
}

/* 卡片 / 纵向操作区：AppButton 通栏 */
.card .app-btn,
.actions > .app-btn,
.btn-stack > .app-btn,
.detail-actions > .app-btn,
.footer-actions > .app-btn,
.error-card > .app-btn,
.landing-sheet > .app-btn,
.drawer-body > .app-btn,
.empty-actions > .app-btn,
.actions > uni-button,
.btn-stack > uni-button,
.detail-actions > uni-button,
.footer-actions > uni-button,
.error-card > uni-button,
.landing-sheet > uni-button,
.landing-sheet > button,
.drawer-body > uni-button,
.drawer-body > button,
.empty-actions > uni-button {
  width: 100% !important;
  max-width: none !important;
  min-width: 0 !important;
  margin-left: 0 !important;
  margin-right: 0 !important;
  align-self: stretch !important;
  display: flex !important;
  align-items: center !important;
  justify-content: center !important;
  text-align: center !important;
  box-sizing: border-box !important;
}

.actions,
.btn-stack,
.detail-actions,
.footer-actions,
.error-card,
.landing-sheet,
.drawer-body {
  display: flex;
  flex-direction: column;
  align-items: stretch;
}

.actions > .app-btn + .app-btn,
.btn-stack > .app-btn + .app-btn,
.detail-actions > .app-btn + .app-btn,
.footer-actions > .app-btn + .app-btn,
.error-card > .app-btn + .app-btn,
.drawer-body > .app-btn + .app-btn,
.actions > uni-button + uni-button,
.actions > button + button,
.btn-stack > uni-button + uni-button,
.btn-stack > button + button,
.detail-actions > uni-button + uni-button,
.detail-actions > button + button,
.footer-actions > uni-button + uni-button,
.footer-actions > button + button,
.error-card > uni-button + uni-button,
.error-card > button + button {
  margin-top: var(--gap-sm) !important;
}

.action-row > .app-btn,
.action-row > .action-btn,
.btn-inline {
  flex: 1 1 0;
  width: 0;
  min-width: 0;
  max-width: none;
  margin: 0;
  align-self: stretch;
  padding-left: var(--gap-sm);
  padding-right: var(--gap-sm);
}

.empty-actions {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: var(--gap-sm);
  width: 100%;
}

.empty-actions > .app-btn + .app-btn,
.empty-actions > uni-button + uni-button,
.empty-actions > button + button {
  margin-top: var(--gap-md) !important;
}

button,
.app-btn,
.menu-cell,
.filter-chip,
.scan-btn,
.cart-cta {
  transition:
    transform 0.18s ease,
    opacity 0.18s ease,
    box-shadow 0.18s ease;
}
button:active,
.app-btn:active,
.menu-cell:active,
.filter-chip:active,
.cart-cta:active {
  transform: scale(0.985);
  opacity: 0.88;
}

@media (prefers-reduced-motion: reduce) {
  button,
  .app-btn,
  .menu-cell,
  .filter-chip,
  .scan-btn,
  .cart-cta {
    transition: none;
  }
  button:active,
  .app-btn:active,
  .menu-cell:active,
  .filter-chip:active,
  .cart-cta:active {
    transform: none;
    opacity: 1;
  }
}

/* 桌面手机框：居中真机比例；消掉导航双占位；底栏贴框底（仅 H5；WXSS 不支持 ~ 等选择器） */
/* #ifdef H5 */
/*
 * 桌面手机框内 rpx 按「框宽」计 rem，勿按浏览器窗口宽。
 * uni 默认 32rpx=1rem 且按 window 宽度换算；框宽 430 / 窗宽 900 时会把图标撑到 ~2 倍导致挤切。
 */
@media (min-width: 600px) {
  html {
    font-size: calc(clamp(360px, 100vw - 48px, 430px) * 32 / 750) !important;
  }
}
@media (min-width: 1100px) {
  html {
    font-size: calc(clamp(390px, 100vw - 80px, 480px) * 32 / 750) !important;
  }
}
@media (min-width: 600px) {
  html,
  body,
  #app,
  uni-app {
    height: 100%;
    overflow: hidden;
    background: var(--color-border-subtle);
  }
  uni-app {
    position: relative;
    /* 桌面预览：随视口缩放，避免死锁 390；大屏略加宽仍保持手机比例 */
    --phone-w: clamp(360px, calc(100vw - 48px), 430px);
    --phone-h: min(780px, calc(100vh - 48px));
    --phone-inset: max(0px, calc((100vh - var(--phone-h)) / 2));
  }
  uni-page {
    position: absolute !important;
    top: 50% !important;
    left: 50% !important;
    bottom: auto !important;
    transform: translate(-50%, -50%) !important;
    width: var(--phone-w) !important;
    height: var(--phone-h) !important;
    max-height: calc(100vh - 48px) !important;
    margin: 0 !important;
    border-radius: 28px !important;
    overflow: hidden !important;
    display: flex !important;
    flex-direction: column !important;
    box-shadow: 0 22px 70px rgba(15, 23, 42, 0.14);
    /* 内容区统一白底；顶栏绿色由 app-nav 自己铺，勿再把整壳染成深绿 */
    background-color: var(--white);
    box-sizing: border-box;
    /* 导航改文档流后，清掉 uni 为 fixed 预留的顶栏偏移 */
    --window-top: 0px !important;
  }
  uni-page-head,
  .uni-page-head {
    flex: 0 0 auto !important;
    width: 100% !important;
    max-width: 100% !important;
    margin: 0 !important;
    position: relative !important;
    left: 0 !important;
    right: 0 !important;
    top: auto !important;
    height: 48px !important;
    min-height: 48px !important;
    /* 与自定义顶栏：44px 状态栏占位 + 48px 行 */
    padding: 44px 8px 0 !important;
    box-sizing: content-box !important;
    z-index: 2 !important;
    flex-shrink: 0 !important;
    display: flex !important;
    align-items: center !important;
    border-radius: 0 !important;
    background-clip: border-box !important;
  }
  /* 自定义导航页：禁止把已隐藏的系统头强行 display:flex，否则会出现错位叠层绿条 */
  uni-page-head:not([uni-page-head-type='default']),
  .uni-page-head:not([uni-page-head-type='default']),
  uni-page-head[style*='display: none'],
  .uni-page-head[style*='display: none'] {
    display: none !important;
    height: 0 !important;
    min-height: 0 !important;
    max-height: 0 !important;
    padding: 0 !important;
    margin: 0 !important;
    border: none !important;
    overflow: hidden !important;
    visibility: hidden !important;
    pointer-events: none !important;
  }
  /* 保证系统返回键不被挤没 */
  .uni-page-head-hd,
  .uni-page-head .uni-page-head-btn,
  .uni-page-head-btn {
    flex: 0 0 auto !important;
    flex-shrink: 0 !important;
    min-width: 44px !important;
    height: 48px !important;
    display: flex !important;
    align-items: center !important;
    justify-content: center !important;
    visibility: visible !important;
    opacity: 1 !important;
    overflow: visible !important;
  }
  .uni-page-head-bd {
    flex: 1 1 auto !important;
    min-width: 0 !important;
    top: 50% !important;
    transform: translateY(-50%) !important;
    height: auto !important;
    line-height: 1.2 !important;
  }
  .uni-page-head__title {
    line-height: 48px !important;
  }
  /* 自定义顶栏：勿覆盖组件内状态栏占位与内联样式 */
  .page-nav {
    /* 状态栏占位由组件/页面 border-top 负责，这里只锁行高 */
    height: 48px !important;
    min-height: 48px !important;
    box-sizing: content-box !important;
    align-items: center !important;
  }
  .app-nav-row {
    height: 48px !important;
  }
  .app-nav-title,
  .nav-title,
  .app-nav-chevron {
    line-height: 48px !important;
  }
  .app-nav-back,
  .app-nav-side,
  .nav-back,
  .nav-side {
    height: 48px !important;
    width: 44px !important;
  }
  /* 关键原因：head 已 relative，占位条再占 44px → 标题下大块空白 */
  .uni-page-head ~ .uni-placeholder,
  uni-page-head ~ .uni-placeholder {
    display: none !important;
    height: 0 !important;
    max-height: 0 !important;
    margin: 0 !important;
    padding: 0 !important;
    overflow: hidden !important;
  }
  uni-page-head[uni-page-head-type='default'] ~ uni-page-wrapper {
    height: 0 !important;
    flex: 1 1 0 !important;
    min-height: 0 !important;
  }
  uni-page-wrapper {
    flex: 1 1 0 !important;
    width: 100% !important;
    min-height: 0 !important;
    height: 0 !important;
    max-height: 100% !important;
    display: flex !important;
    flex-direction: column !important;
    position: relative !important;
    overflow: hidden !important;
    background: var(--white) !important;
    padding-top: 0 !important;
  }
  /* 桌面手机框：一律隐藏滚动条，保留滑动 */
  #app,
  uni-app,
  uni-page,
  uni-page-wrapper,
  uni-page-body,
  uni-page * {
    scrollbar-width: none !important;
    -ms-overflow-style: none !important;
  }
  #app::-webkit-scrollbar,
  uni-app::-webkit-scrollbar,
  uni-page::-webkit-scrollbar,
  uni-page-wrapper::-webkit-scrollbar,
  uni-page-body::-webkit-scrollbar,
  uni-page *::-webkit-scrollbar {
    width: 0 !important;
    height: 0 !important;
    display: none !important;
    background: transparent !important;
  }
  uni-page-body {
    position: relative !important;
    left: auto !important;
    bottom: auto !important;
    transform: none !important;
    flex: 1 1 0 !important;
    width: 100% !important;
    height: 100% !important;
    min-height: 0 !important;
    max-height: 100% !important;
    margin: 0 !important;
    padding-top: 0 !important;
    border-radius: 0 !important;
    overflow-x: hidden !important;
    overflow-y: auto !important;
    -webkit-overflow-scrolling: touch;
    overscroll-behavior: contain;
    display: flex !important;
    flex-direction: column !important;
    box-shadow: none !important;
    box-sizing: border-box;
    background-color: var(--white);
    scrollbar-width: none !important;
    -ms-overflow-style: none !important;
  }
  /*
   * 长页默认仍交给 page-body；.page-fill 用于一屏 flex / 内嵌 scroll-view。
   */
  .page-root:not(.page-fill),
  .page:not(.page-fill) {
    height: auto !important;
    min-height: 100% !important;
    flex: 1 0 auto !important;
    max-height: none !important;
    overflow: visible !important;
  }
  .page-fill {
    position: relative !important;
    height: 100% !important;
    max-height: 100% !important;
    overflow: hidden !important;
    display: flex !important;
    flex-direction: column !important;
    flex: 1 1 0 !important;
    min-height: 0 !important;
    width: 100% !important;
  }
  /* 内嵌滚动：flex 占满剩余高度，勿用 absolute 顶死顶栏 */
  .page-fill > .page-scroll {
    position: relative !important;
    top: auto !important;
    left: auto !important;
    right: auto !important;
    bottom: auto !important;
    flex: 1 1 0 !important;
    height: 0 !important;
    min-height: 0 !important;
    max-height: none !important;
    overflow-x: hidden !important;
    overflow-y: auto !important;
    -webkit-overflow-scrolling: touch !important;
    overscroll-behavior: contain;
    scrollbar-width: none !important;
    -ms-overflow-style: none !important;
  }
  .page-fill > .page-scroll::-webkit-scrollbar {
    width: 0 !important;
    height: 0 !important;
    display: none !important;
  }
  .mine-page {
    height: 100% !important;
    max-height: 100% !important;
    overflow-x: hidden !important;
    overflow-y: auto !important;
    scrollbar-width: none !important;
    -ms-overflow-style: none !important;
  }
  .page-fill::-webkit-scrollbar,
  .mine-page::-webkit-scrollbar {
    width: 0 !important;
    height: 0 !important;
    display: none !important;
  }
  uni-page-body::-webkit-scrollbar,
  .list::-webkit-scrollbar,
  uni-scroll-view::-webkit-scrollbar,
  .uni-scroll-view::-webkit-scrollbar,
  .uni-scroll-view-content::-webkit-scrollbar {
    width: 0 !important;
    height: 0 !important;
    display: none !important;
  }
  .uni-tabbar,
  .uni-tabbar-bottom,
  uni-tabbar {
    max-width: var(--phone-w) !important;
    width: var(--phone-w) !important;
    left: 0 !important;
    right: 0 !important;
    margin-left: auto !important;
    margin-right: auto !important;
    bottom: var(--phone-inset) !important;
    border-radius: 0 !important;
  }
}
@media (min-width: 1100px) {
  uni-app {
    --phone-w: clamp(390px, calc(100vw - 80px), 480px);
  }
}
/* #endif */
</style>
