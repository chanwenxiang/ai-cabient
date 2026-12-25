<script setup lang="ts">
import { watch } from 'vue';
import { onLaunch } from '@dcloudio/uni-app';
import { loadRuntimeDict } from '@/utils/dict-runtime';
import {
  installMerchantNavGuard,
  isMerchantLoginPath,
  isMerchantLoggedIn
} from '@/utils/merchant-api';
// M-P2-5：尽早注册 session clear hook（登出/401 清 me 内存态）
import '@/composables/useMerchantMe';
import { useNetworkStatus } from '@aicabinet/shared-uni/use-network-status';
// 全局兜底（三端统一 shared-uni 模块）：JS 异常落 console、坏码/失效链接回首页、新版本更新提示
// 🔴 shared-uni 无 @dcloudio/uni-app 依赖，钩子在此导入后注入（见 app-guards.ts 注释）
import { installAppGuards } from '@aicabinet/shared-uni/app-guards';
import { createErrorReporter, createUniRequestTransport } from '@aicabinet/shared-uni/error-report';
import { installUpdatePrompt } from '@aicabinet/shared-uni/update-prompt';
import { onError, onPageNotFound, onUnhandledRejection } from '@dcloudio/uni-app';

// 前端异常可观测性：同 consumer-mp（见 shared-uni/error-report.ts）。
// 🔴 后端 POST /api/client-errors 尚不存在：未配置 VITE_CLIENT_ERROR_REPORT_URL
//    时只入本地队列不发请求。
const errorReporter = createErrorReporter({
  app: 'merchant-mp',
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
    homePath: '/pages/home/home',
    report: (err, kind) => {
      errorReporter.capture(err, kind);
    }
  }
);
installUpdatePrompt();

// 断网全局监听（三端统一实现）：断开/恢复时 toast 告知，请求层失败文案不变。
// App 级启动、生命周期与小程序一致，无需摘除；首帧状态不播报（watch 非 immediate）。
const { offline: netOffline, startNetworkWatch } = useNetworkStatus();
startNetworkWatch();
watch(netOffline, (down) => {
  uni.showToast({
    title: down ? '网络已断开，请检查手机网络' : '网络已恢复',
    icon: 'none',
    duration: 2400
  });
});

/** H5 / 微信小程序通用：当前是否登录页（避免无 token 深链先闪业务页）。 */
function isLoginLaunch(options?: { path?: string }): boolean {
  const launchPath = String(options?.path || '');
  if (isMerchantLoginPath(launchPath) || launchPath.includes('pages/login/login')) {
    return true;
  }
  if (typeof location !== 'undefined') {
    const href = String(location.href || '');
    if (href.includes('/pages/login/login')) return true;
  }
  try {
    const pages = getCurrentPages();
    const route = String(pages[pages.length - 1]?.route || '');
    if (isMerchantLoginPath(route)) return true;
  } catch {
    /* launch 早期可能尚无页面栈 */
  }
  return false;
}

onLaunch((options) => {
  installMerchantNavGuard();
  if (!isMerchantLoggedIn() && !isLoginLaunch(options)) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  if (!isMerchantLoggedIn()) return;
  void loadRuntimeDict();
});
</script>

<style>
@import '@aicabinet/shared-uni/theme.css';

/* H5：html/body 与 page 同源字体，根字号与消费者对齐（28rpx @ 375） */
html,
body,
#app {
  font-family: var(--app-font);
  font-size: var(--app-font-size-root);
}

page,
uni-page-body {
  --brand: #0d9488;
  --brand-deep: #115e59;
  --brand-soft: #f0fdfa;
  --brand-tint: #ccfbf1;
  --brand-mist: #ccfbf1;

  /* —— 2026-12-10：与 theme.css 同步补齐（消费端收编的 6 个令牌，商户端未使用，仅满足
     check-mp-css-token-fallback 的「theme ⊆ page 块」判据）—— */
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
  --color-primary: var(--brand);
  --color-primary-deep: var(--brand-deep);
  --color-primary-soft: var(--brand-soft);
  --color-link: var(--brand);
  --color-danger: var(--danger);
  --color-link-secondary: #576b95;
  --color-text-primary: var(--text-primary);
  --color-text-secondary: var(--text-muted);
  --color-text-muted: var(--text-subtle);
  --color-bg-page: var(--page-bg);
  --page-tint: #f5f6f8;
  --page-bg: #f5f6f8;
  --z-modal: 10060;
  --nav-bar-bg: #0d9488;
  --page-gutter: 24rpx;
  --spacing-sm: 12rpx;
  --spacing-md: 16rpx;
  --spacing-lg: 24rpx;
  --shadow-card: 0 2rpx 12rpx rgba(15, 23, 42, 0.04);
  /* 2026-12-24 体验审查：信息字下限 22rpx（原 20rpx 强光现场读不出），xs 与 sm 同档 */
  --font-size-xs: 22rpx;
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
  /* 2026-12-24 体验审查：灰字对齐/加深于消费者端（muted #64748b=4.76:1、subtle #94a3b8=2.56:1 不达标）。
     商户端强光现场使用，两档都须 ≥4.5:1：muted #475569（≈7.5:1）、subtle #64748b（4.76:1）。 */
  --text-muted: #475569;
  --text-subtle: #64748b;
  /* 圆角四档（2026-12-13 CB-103 收口）：卡片 24 / 面板 16 / 控件 16 / 标签 8，胶囊只留给红点与 chip。
     🔴 此前本块写 16rpx，而全局 .card 与首页/柜机详情各自硬写 24rpx、经营分析写 18rpx ——
     同一张卡片在四套圆角之间漂移，这就是「手画感」的度量来源。现在四档只在这一处声明。 */
  --radius-pill: 999rpx;
  --radius-btn: 16rpx;
  --radius-card: 24rpx;
  --radius-panel: 16rpx;
  --radius-control: 16rpx;
  --radius-tag: 8rpx;
  --card-radius: var(--radius-card);
  --card-border: #e2e8f0;
  /*
   * 🔴 令牌兜底（2026-10-24 补齐）：theme.css 把全部令牌声明在 `:root` 上，
   * 但 **WXSS 只支持 element / #id / .class / ::after / ::before + `page`**——
   * `:root` 在小程序端**不命中**，⇒ theme.css 的 :root 令牌在小程序端整体失效。
   * 若 page 上也不声明，引用它的 `var(--x)` 会**整条声明失效**：
   *   · `color: var(--white)`        → 回落继承 page 的 `var(--text-primary)`
   *                                    ⇒ 青绿底按钮变「深板岩底深字」（登录页「登录」按钮）
   *   · `background: linear-gradient(135deg, var(--brand-wx), …)` → 整条失效 ⇒ 按钮全透明
   * 以上两条正是 2026-10-24 用户报「商户端按钮字体都看不了」的**真因**（截图实证）。
   *
   * 下面补齐 theme.css :root 中本端缺失的令牌，**值须与 theme.css 逐字一致**，
   * 改一处必须同步另一处（消费端 consumer-mp/App.vue 同口径）。
   * 上方已有的同名声明是本端的**刻意覆写**（WeUI 风），保留不动。
   */
  --app-font:
    'PingFang SC', 'Hiragino Sans GB', 'Microsoft YaHei UI', 'Microsoft YaHei', 'Noto Sans SC',
    'Source Han Sans SC', sans-serif;
  --app-font-mono:
    'SF Mono', 'Cascadia Mono', 'Consolas', 'Sarasa Mono SC', ui-monospace, monospace;
  --el-font-family: var(--app-font);
  --app-font-size-root: 14px;
  --brand-2: #0d9488;
  --brand-wx: #07c160;
  --brand-wx-light: #06ae56;
  --brand-wx-shadow: rgba(7, 193, 96, 0.28);
  --brand-alipay: #1677ff;
  --brand-alipay-light: #4096ff;
  --brand-alipay-shadow: rgba(22, 119, 255, 0.28);
  --success: #16a34a;
  --danger: #b91c1c;
  --warning: #b45309;
  --accent-orange: #c2410c;
  --info: #0369a1;
  --info-soft: #e0f2fe;
  --warning-soft: #fff7ed;
  --danger-soft: #fef2f2;
  --success-soft: #e8f8ef;
  --accent-rose: #be185d;
  --accent-rose-soft: #fce7f3;
  --surface-muted: #f4f7f5;
  --text-primary: #0f172a;
  --card-bg: #ffffff;
  --white: #ffffff;
  --color-white: var(--white);
  /* 登录 / 忘记密码深色玻璃页共用（2026-12-20：页面只引用令牌，不新增裸色值） */
  --login-page-gradient: linear-gradient(180deg, #0b1220 0%, #0e3a46 100%);
  --login-card-bg: rgba(8, 24, 30, 0.82);
  --login-card-border: rgba(148, 210, 198, 0.22);
  --login-input-bg: rgba(8, 24, 30, 0.42);
  --login-input-border: rgba(148, 210, 198, 0.3);
  --login-text-subtle: rgba(204, 251, 241, 0.74);
  --login-text-faint: rgba(204, 251, 241, 0.4);
  --section-gap: 20rpx;
  --mask-bg: rgba(15, 23, 42, 0.62);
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
  /* 数据可视化色板（图表专用，勿当业务状态色） */
  --chart-1: #2dd4bf;
  --chart-2: #60a5fa;
  --chart-3: #fbbf24;
  --chart-4: #a78bfa;
  --chart-5: #f97316;
  height: 100%;
  background: var(--page-bg);
  font-family: var(--app-font);
  font-size: 28rpx;
  color: var(--text-primary);
  overflow-x: hidden;
  box-sizing: border-box;
}

.page-root {
  min-height: 100%;
  box-sizing: border-box;
  overflow-x: hidden;
  padding: 0;
  background: var(--page-bg);
}

/* 顶栏通栏：不再用负 margin 抵消页面 padding；内容区用 .page-body
   （小程序端顶栏自身 fixed 定位，文档流里占位的是 .app-nav-holder） */
.page-root > .app-nav-holder,
.page > .app-nav-holder {
  margin: 0;
  width: 100%;
  box-sizing: border-box;
}

/* 粘性筛选/底栏：不透明底 + 隔离层，避免列表内容透视/盖住 */
.filters,
.action-dock,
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
  background: var(--card-bg);
  border: 1rpx solid var(--card-border);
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
  margin-bottom: var(--section-gap);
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

.banner-err {
  color: var(--danger);
  font-size: 26rpx;
}

/* uni-app button 默认 1px 边框 */
button::after {
  border: none !important;
}

/* H5/微信：原生 button 文案居中（theme.css 可能被 uni 默认 display 覆盖） */
button,
uni-button {
  display: inline-flex !important;
  align-items: center !important;
  justify-content: center !important;
  text-align: center !important;
  line-height: 1.2 !important;
}

/* 微信/H5 input：避免仅靠 padding 导致占位符被裁切 */
input {
  box-sizing: border-box;
  min-height: 72rpx;
  font-size: 28rpx;
  line-height: 1.4;
}

/*
 * 与 consumer 对齐（M02）：水平 gutter 由 .page-body / 页面自管；
 * .card 只留纵向间距，避免「page-body 已有 padding + card 四边 gutter」双缩进。
 */
.card {
  background: var(--color-bg-card);
  border-radius: var(--radius-card);
  padding: var(--gap-lg);
  margin: 0 0 var(--gap-sm);
  width: auto;
  max-width: 100%;
  box-sizing: border-box;
  box-shadow: var(--shadow-card);
  border: none;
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

/*
 * 2026-12-17 按钮收敛：原 `.app-btn--primary` / `.app-btn--outline` / `.btn-block, .app-btn--block`
 * 三条把 app-button 的 BEM 类在全局又声明了一套。app-button 未设 styleIsolation（默认 isolated），
 * 全局选择器穿不进组件 ⇒ 这三处 `.app-btn--*` 本就是死规则，却是「第二份真相」：
 * `.app-btn--outline` 把背景写死 #fff、`.app-btn--block` 的 `min-width:0 !important` 会抵消组件
 * 声明的 88rpx 横向热区下限。删掉 `.app-btn--*`，只留页面级 `.btn-block`；
 * app-button 外观一律以组件自身定义为准。
 */
.btn-block {
  width: 100% !important;
  max-width: none !important;
  min-width: 0 !important;
  align-self: stretch !important;
}

/* 底部面板 / 弹层内的按钮统一撑满宽度。
   🔴 `AppSheet` 重构前的类名是 `.sheet` / `.detail-panel`，两条选择器一直留在这里没人清理，
   而重构后**再也没有元素带这两个类**（全仓 0 次）⇒ 这两条规则是死的、按钮没撑满；
   更糟的是它们把 `sheet` 塞进了 `scripts/check-uat-selectors.mjs` 的"可用类名"集合，
   让该门禁**永远抓不到** UAT 里 `querySelector('.sheet')` 这种恒假选择器。
   统一改用当前组件类名 `.app-sheet`。 */
.card .app-btn,
.action-card .app-btn,
.app-sheet .app-btn,
.detail-actions .app-btn,
.actions > .app-btn,
.btn-stack > .app-btn,
.empty-actions > .app-btn,
/* .empty-actions-row 不进这条：补货页空态用它做横向同排按钮（block=false 内容宽），
   塞进来会把三枚按钮各拉成 100% 再压成三等分挤满整行（2026-12-21 用户实机截图）。 */
.actions > uni-button,
.btn-stack > uni-button,
.detail-actions > uni-button {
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
.detail-actions {
  display: flex;
  flex-direction: column;
  align-items: stretch;
}

.action-row > .app-btn,
.action-row > .app-btn-flex,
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

.empty-actions > .app-btn + .app-btn,
.empty-actions > uni-button + uni-button,
.empty-actions > button + button {
  margin-top: var(--gap-md) !important;
}

.app-btn:active {
  opacity: 0.9;
  transform: scale(0.985);
}

.meta {
  color: var(--text-muted);
  font-size: var(--font-size-caption);
}
.slot-grid {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12rpx;
}
.slot-cell {
  min-width: 0;
  border: 1px solid var(--card-border);
  border-radius: 8px;
  padding: 10rpx;
  font-size: 22rpx;
  background: var(--white);
  box-sizing: border-box;
}

/* H5：系统弹窗/遮罩用不透明底，避免背后列表文字透视 */
.uni-mask,
.uni-modal {
  background-color: rgba(15, 23, 42, 0.62) !important;
}
.uni-modal__bd,
.uni-modal .uni-modal__hd,
.uni-modal .uni-modal__ft {
  background-color: var(--white) !important;
}
.uni-modal .uni-modal__bd {
  color: var(--text-primary) !important;
}

/* 桌面手机框：居中真机比例；消掉导航双占位；底栏贴框底（仅 H5；WXSS 不支持 ~ 等选择器） */
/* #ifdef H5 */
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
    /* 内容区统一白底；顶栏绿色由 app-nav 自己铺 */
    background: var(--white);
    box-sizing: border-box;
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
    /* 44px 状态栏占位 + 48px 导航行 */
    padding: 44px 8px 0 !important;
    box-sizing: content-box !important;
    z-index: 2 !important;
    flex-shrink: 0 !important;
    display: flex !important;
    align-items: center !important;
    border-radius: 0 !important;
    /* 顶栏通栏铺色，避免两侧露白 */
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
  /* 自定义顶栏：padding-top 由组件内联设置，这里不要 padding:0 覆盖 */
  .app-nav-row {
    height: 48px !important;
  }
  .app-nav-title,
  .app-nav-chevron {
    line-height: 48px !important;
  }
  .app-nav-back,
  .app-nav-side {
    height: 48px !important;
    width: 44px !important;
  }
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
    background: var(--white);
    box-sizing: border-box;
    scrollbar-width: none !important;
    -ms-overflow-style: none !important;
  }
  /* 桌面手机框：隐藏系统滚动条 */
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
  uni-page *::-webkit-scrollbar,
  uni-scroll-view::-webkit-scrollbar,
  .uni-scroll-view::-webkit-scrollbar {
    width: 0 !important;
    height: 0 !important;
    display: none !important;
    background: transparent !important;
  }
  /* 长页交给 page-body 滚；一屏 flex 页用 .page-fill */
  .page-root:not(.page-fill),
  .page:not(.page-fill) {
    height: auto !important;
    min-height: 100% !important;
    flex: 1 0 auto !important;
    max-height: none !important;
    overflow: visible !important;
  }
  .page-fill {
    height: 100% !important;
    max-height: 100% !important;
    overflow-x: hidden !important;
    overflow-y: auto !important;
  }
  .page-root,
  .page-fill {
    scrollbar-width: none !important;
    -ms-overflow-style: none !important;
  }
  .page-root::-webkit-scrollbar,
  .page-fill::-webkit-scrollbar {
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

/* 全局基底：分区标题字重（卡片几何已收口到上方唯一的 .card 规则，别再在这里开第二份） */
.section {
  font-weight: 600;
}

/*
 * 顶栏返回箭头（2026-12-13 CB-103 打磨批）：共享组件 app-nav-bar 把 `.app-nav-arrow`
 * 写死成 #0f172a（深色）——那是给**白底顶栏**准备的，而商家端顶栏是品牌绿（--nav-bar-bg），
 * 深色箭头压绿底对比度只有 3.4:1，看起来像没做完。
 * 组件是 styleIsolation: 'apply-shared'，页面样式能覆盖它；这里只改商家端，不动共享组件
 * （消费者端顶栏是白底，深色箭头是对的）。
 */
.app-nav-arrow {
  color: #ffffff;
}
</style>
