#!/usr/bin/env node
/**
 * 契约门禁：2026-12-05 四端 UI 审查修复批（MA-502 ~ MA-510）防回潮。
 *
 * 🔴 缺陷类：DuMate《UI_REVIEW_2026-12》报的界面问题按用户拍板修完后（顶栏吸顶、订单金额用色、
 *   退款入口降级 + 确认文案、错误态统一、金额语义色等），每条修复都是「模板/样式里的一行」——
 *   没有任何测试会因为它们被改回去而红，回潮只能等下一轮人工审查才发现。
 *
 * 判据：见 findUiReviewViolations（id ⇒ 文件 ⇒ 字面量 / 条件编译块 / CSS 规则体 / 函数体）。
 *   检查前剥注释（只在注释里写了不算数），但保留 uni-app 条件编译指令行
 *   （#ifdef / #ifndef / #endif）——「哪端生效」本身就是判据（H5 与小程序顶栏定位不同）。
 *
 * 自测（check-ui-review-202612-contracts.test.mjs）：真实源码正向零违例 + 逐条负向夹具
 *   （把修复改回去必须报出对应 MA 号）+ 注释反例。
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-ui-review-202612-contracts]';

export const FILES = {
  navBar: 'packages/shared-uni/src/components/app-nav-bar.vue',
  statusBar: 'packages/shared-uni/src/status-bar.ts',
  appButton: 'packages/shared-uni/src/components/app-button.vue',
  underlineTabs: 'packages/shared-uni/src/components/app-underline-tabs.vue',
  merchantApp: 'clients/merchant-mp/src/App.vue',
  merchantHome: 'clients/merchant-mp/src/pages/home/home.vue',
  merchantDevices: 'clients/merchant-mp/src/pages/devices/devices.vue',
  merchantAlerts: 'clients/merchant-mp/src/pages/alerts/alerts.vue',
  merchantBills: 'clients/merchant-mp/src/pages/bills/bills.vue',
  merchantOrders: 'clients/merchant-mp/src/pages/orders/orders.vue',
  merchantOrderExportScope: 'clients/merchant-mp/src/utils/merchant-p1-guards.ts',
  merchantOrderDetail: 'clients/merchant-mp/src/pages/order-detail/order-detail.vue',
  merchantTally: 'clients/merchant-mp/src/pages/tally-records/tally-records.vue',
  merchantDeviceDetail: 'clients/merchant-mp/src/pages/device-detail/device-detail.vue',
  merchantSettlements: 'clients/merchant-mp/src/pages/settlements/settlements.vue',
  merchantBusiness: 'clients/merchant-mp/src/pages/business/business.page.css',
  contracts: 'clients/consumer-mp/src/utils/money-ui-contracts.ts',
  orderDetail: 'clients/consumer-mp/src/pages/order-detail/order-detail.vue',
  result: 'clients/consumer-mp/src/pages/result/result.vue',
  disputeDetail: 'clients/consumer-mp/src/pages/dispute/detail.vue',
  accountBind: 'clients/consumer-mp/src/pages/messages/official-account-bind.vue',
  mine: 'clients/consumer-mp/src/pages/mine/mine.vue',
  mineCss: 'clients/consumer-mp/src/pages/mine/mine.page.css',
  recharge: 'clients/consumer-mp/src/pages/recharge/recharge.vue',
  marketing: 'clients/consumer-mp/src/pages/marketing/index.vue',
  balance: 'clients/consumer-mp/src/pages/balance/balance.vue',
  member: 'clients/consumer-mp/src/pages/member/index.vue',
  pointsRedeem: 'clients/consumer-mp/src/pages/points/redeem.vue',
  help: 'clients/consumer-mp/src/pages/help/help.vue',
  policy: 'clients/consumer-mp/src/pages/policy/detail.vue',
  // MA-512 后端：预估只读端点（与写侧同源，归属校验防 IDOR）
  orderController:
    'services/trade-service/src/main/java/com/aicabinet/trade/api/OrderController.java',
  orderService: 'services/trade-service/src/main/java/com/aicabinet/trade/service/OrderService.java'
};

/**
 * 条件编译指令行（行注释形态 `// #ifdef X` 或块注释形态的 #ifdef / #ifndef / #endif）：
 * 剥注释时保留，它们决定一段代码在哪端生效。（🔴 本注释里不能写出块注释的结束定界符，否则注释被提前截断。）
 */
const DIRECTIVE_LINE_RE = /^[ \t]*(?:\/\/|\/\*)[ \t]*#(?:ifdef|ifndef|endif)\b.*$/gm;

/** 剥注释；`//` 只在前面不是冒号时才算行注释（与 check-ui-barehex-ratchet 同口径，避免吃掉 url(...) 里的色值）。 */
export function maskComments(source) {
  const directives = [];
  const kept = String(source).replace(DIRECTIVE_LINE_RE, (m) => {
    directives.push(m);
    return `\n\u0000D${directives.length - 1}\u0000\n`;
  });
  const stripped = kept
    .replace(/<!--[\s\S]*?-->/g, ' ')
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/(^|[^:])\/\/[^\n]*/gm, '$1');
  return stripped.replace(/\u0000D(\d+)\u0000/g, (_, i) => directives[Number(i)]);
}

/** 所有 `#ifdef X` / `#ifndef X` … `#endif` 块的内容（支持嵌套）。 */
export function directiveBlocks(masked, startRe) {
  const blocks = [];
  let current = null;
  for (const line of String(masked).split('\n')) {
    const d = /^[ \t]*(?:\/\/|\/\*)[ \t]*#(ifdef|ifndef|endif)\b/.exec(line);
    if (!d) {
      if (current) current.lines.push(line);
      continue;
    }
    if (!current) {
      if (d[1] !== 'endif' && startRe.test(line)) current = { depth: 1, lines: [] };
      continue;
    }
    if (d[1] === 'endif') {
      current.depth -= 1;
      if (current.depth === 0) {
        blocks.push(current.lines.join('\n'));
        current = null;
      }
    } else {
      current.depth += 1;
    }
  }
  if (current) blocks.push(current.lines.join('\n'));
  return blocks;
}

/** 第一条匹配的选择器所在规则的声明体；选择器必须独占一行首（`.total-amount` 不会命中 `.x .total-amount`）。 */
export function ruleBody(css, selector) {
  const escaped = selector.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
  const m = new RegExp(`(^|[}\\n])[ \\t]*${escaped}[ \\t]*\\{`, 'g').exec(String(css));
  if (!m) return null;
  const end = String(css).indexOf('}', m.index + m[0].length);
  return end < 0 ? null : String(css).slice(m.index + m[0].length, end);
}

/**
 * 函数体（花括号配平）。先跳过形参括号再找函数体的 `{`——形参里的对象类型
 * （`extra?: { a: string }`）也带花括号，直接取第一个 `{` 会把类型字面量当成函数体。
 */
export function functionBody(code, signature) {
  const text = String(code);
  const at = text.indexOf(signature);
  if (at < 0) return null;
  const paren = text.indexOf('(', at);
  let bodySearchFrom = at;
  if (paren >= 0 && paren < text.indexOf('{', at)) {
    let depth = 0;
    let i = paren;
    for (; i < text.length; i++) {
      if (text[i] === '(') depth += 1;
      else if (text[i] === ')' && --depth === 0) break;
    }
    bodySearchFrom = i + 1;
  }
  const open = text.indexOf('{', bodySearchFrom);
  if (open < 0) return null;
  let depth = 0;
  for (let i = open; i < text.length; i++) {
    if (text[i] === '{') depth += 1;
    else if (text[i] === '}' && --depth === 0) return text.slice(open + 1, i);
  }
  return null;
}

const count = (text, re) => (String(text).match(re) || []).length;

/** 返回全部违例（空数组 = 通过）。纯函数，便于自测注入负向夹具；`trace` 数组入参会收到每条判据的「id + 说明」（自测用来核对负向夹具覆盖）。 */
export function findUiReviewViolations(sources, trace) {
  const problems = [];
  const src = (key) => maskComments(sources?.[key] ?? '');
  const need = (cond, id, msg) => {
    if (trace) trace.push(`${id} ${msg}`);
    if (!cond) problems.push(`${id} ${msg}`);
  };
  const blocks = (key, re) => directiveBlocks(src(key), re);
  const inBlock = (key, re, test) => blocks(key, re).some((b) => test.test(b));
  const colorOf = (body) => (body ? (/\bcolor:\s*([^;]+);/.exec(body) || [])[1] : undefined);

  // ---------- MA-502 顶栏吸顶常驻（小程序端 fixed + 等高占位；H5 留在文档流）----------
  const navBar = src('navBar');
  need(
    navBar.includes('class="app-nav-holder" :style="holderStyle"'),
    'MA-502',
    'app-nav-bar 顶层必须用 .app-nav-holder（等高占位）包住 .app-nav'
  );
  const holderStyleSrc =
    (/const holderStyle = computed\(\(\) => \(\{[\s\S]*?\}\)\);/.exec(navBar) || [])[0] || '';
  need(
    navBar.includes("import { readNavMetrics } from '@aicabinet/shared-uni/status-bar';") &&
      holderStyleSrc.includes('height: `${nav.total}px`'),
    'MA-502',
    '占位高度必须取 readNavMetrics().total（与顶栏自身高度同源）'
  );
  need(
    holderStyleSrc.includes('background: props.bg') &&
      /const wrapStyle = computed\(\(\) => \(\{\s*background: props\.bg,/.test(navBar),
    'MA-502',
    '占位块底色必须与顶栏同源（都取 props.bg）：下拉刷新时正文整体下移而 fixed 顶栏钉在原地，透明占位会在顶栏与正文之间露出一条页面底色'
  );
  need(
    inBlock('navBar', /#ifndef H5/, /\.app-nav\s*\{[^}]*position:\s*fixed;[^}]*top:\s*0;/),
    'MA-502',
    '小程序端（#ifndef H5）.app-nav 必须 position: fixed; top: 0（原先 relative，长页滚动后顶栏被滚走）'
  );
  need(
    inBlock('navBar', /#ifdef H5/, /\.app-nav-holder\s*\{[^}]*display:\s*contents;/),
    'MA-502',
    'H5 端（#ifdef H5）.app-nav-holder 必须 display: contents（H5 顶栏留在文档流，不重复占高）'
  );
  const holderRule = ruleBody(navBar, '.app-nav-holder');
  need(
    holderRule && /width:\s*100%;/.test(holderRule) && /flex-shrink:\s*0;/.test(holderRule),
    'MA-502',
    '.app-nav-holder 基础规则必须有 width: 100%; flex-shrink: 0'
  );
  const navRule = ruleBody(navBar, '.app-nav');
  need(
    navRule && /min-height:\s*76px;/.test(navRule) && /z-index:\s*20;/.test(navRule),
    'MA-502',
    '.app-nav 基础规则必须有 min-height: 76px（胶囊几何失败时不塌高）与 z-index: 20'
  );
  const statusBar = src('statusBar');
  need(
    statusBar.includes('export const NAV_MIN_HEIGHT_PX = 76;') &&
      /export function readNavMetrics\(\)/.test(statusBar) &&
      statusBar.includes('total: Math.max(NAV_MIN_HEIGHT_PX, paddingTop + rowHeight)'),
    'MA-502',
    'status-bar 必须导出 NAV_MIN_HEIGHT_PX 与 readNavMetrics()（total = max(76, paddingTop + rowHeight)）'
  );
  const merchantApp = src('merchantApp');
  need(
    merchantApp.includes('.page-root > .app-nav-holder,') &&
      merchantApp.includes('.page > .app-nav-holder {'),
    'MA-502',
    '商户端全局样式的直接子选择器必须指向 .app-nav-holder（文档流里占位的是它）'
  );
  need(
    !/>\s*\.app-nav(?![\w-])/.test(merchantApp),
    'MA-502',
    '商户端全局样式不得出现 > .app-nav 直接子选择器（顶栏已 fixed，选它量不到文档流高度）'
  );
  const merchantDevices = src('merchantDevices');
  need(
    merchantDevices.includes('class="filters" :style="filtersStyle"'),
    'MA-502',
    '柜机页筛选栏必须绑定 :style="filtersStyle"'
  );
  need(
    blocks('merchantDevices', /#ifndef H5/).some((b) =>
      b.includes('filtersStyle = { top: `${readNavMetrics().total}px` };')
    ),
    'MA-502',
    '柜机页筛选栏（吸顶）在小程序端的 top 偏移必须取 readNavMetrics().total（贴在固定顶栏下方）'
  );
  need(
    count(merchantDevices, /\b(?:const|let) filtersStyle\b/g) === 1,
    'MA-502',
    '柜机页 filtersStyle 只能声明一次（条件编译对 vue-tsc 不可见，两段各声明一次必红）'
  );
  const merchantHome = src('merchantHome');
  /**
   * 2026-12-14：工作台顶部由「自绘 .dash-top-guard 遮罩」改为共用 app-nav-bar（title=工作台）。
   * 契约内核不变——滚动后正文不得穿进状态栏/胶囊区：fixed + 等高占位 + 不透明底色由
   * app-nav-bar 统一承担（其 fixed/z-index/min-height 断言见上）。这里只锁「工作台必须挂这个组件」。
   */
  need(
    merchantHome.includes('<app-nav-bar title="工作台" hide-back home-url="/pages/home/home" />'),
    'MA-502',
    '商户工作台顶部必须挂 app-nav-bar（title=工作台 + hide-back），不得再裸奔（无顶栏时正文会穿进状态栏/胶囊区）'
  );

  // ---------- MA-505 支付宝端不叠两个返回键（原生导航栏 + 自绘返回键）----------
  need(
    navBar.includes('let nativeBack = false;') &&
      inBlock('navBar', /#ifdef MP-ALIPAY/, /nativeBack = true;/),
    'MA-505',
    'app-nav-bar 必须在 #ifdef MP-ALIPAY 里置 nativeBack = true'
  );
  need(
    navBar.includes('v-if="!hideBack && !nativeBack"'),
    'MA-505',
    '自绘返回键必须 v-if="!hideBack && !nativeBack"（支付宝端用原生返回，不再叠一个）'
  );

  // ---------- MA-503 订单详情金额用色：中性深色为主，正向绿只给正向语义，红只作警示 ----------
  const orderDetail = src('orderDetail');
  const totalAmount = ruleBody(orderDetail, '.total-amount');
  need(
    totalAmount && /color:\s*var\(--text-primary\);/.test(totalAmount),
    'MA-503',
    '订单详情 .total-amount 必须 color: var(--text-primary)（实付金额不是警示）'
  );
  const payAmount = ruleBody(orderDetail, '.total-row.pay .total-amount');
  need(
    payAmount &&
      /color:\s*var\(--text-primary\);/.test(payAmount) &&
      !/var\(--brand\)/.test(payAmount),
    'MA-503',
    '订单详情 .total-row.pay .total-amount 必须 color: var(--text-primary)，不得用品牌色'
  );
  const posValue = ruleBody(orderDetail, '.info-value.pos');
  need(
    posValue && /color:\s*var\(--color-pos\);/.test(posValue),
    'MA-503',
    '订单详情 .info-value.pos 必须 color: var(--color-pos)'
  );
  // 结算结果页是同一笔订单金额的另一入口，口径必须与订单详情一致
  const resultAmount = ruleBody(src('result'), '.amount');
  need(
    resultAmount &&
      /color:\s*var\(--text-primary\);/.test(resultAmount) &&
      !/var\(--brand\)/.test(resultAmount),
    'MA-503',
    '结算结果页 .amount（实付金额）必须 color: var(--text-primary)，不得用品牌色'
  );
  const resultLineAmt = ruleBody(src('result'), '.line-amt');
  need(
    resultLineAmt && /color:\s*var\(--text-primary\);/.test(resultLineAmt),
    'MA-503',
    '结算结果页 .line-amt（商品行金额）必须 color: var(--text-primary)（支出不是入账，不用绿）'
  );

  // ---------- MA-504 退款入口红描边 + 二次确认写金额与去向 ----------
  need(
    /variant="danger-outline"[\s\S]{0,160}:label="refundDone \? displayLabel\('order_status', 'REFUNDED'\) : '立即退款'"/.test(
      orderDetail
    ),
    'MA-504',
    '订单详情「立即退款」必须 variant="danger-outline"（全宽实心红与主按钮并列是审查 P0）'
  );
  const appButton = src('appButton');
  const dangerOutline = ruleBody(appButton, '.app-btn--danger-outline');
  need(
    /'danger-outline'/.test(appButton) &&
      dangerOutline &&
      /background:\s*var\(--card-bg\);/.test(dangerOutline) &&
      /color:\s*var\(--danger\);/.test(dangerOutline) &&
      /border-color:\s*var\(--danger\);/.test(dangerOutline),
    'MA-504',
    'app-button 必须提供 danger-outline（background: var(--card-bg) + color/border-color: var(--danger)）'
  );
  const contracts = src('contracts');
  const routeFn = functionBody(contracts, 'function refundRouteText');
  need(
    routeFn && routeFn.includes('原路退回') && !/微信零钱|余额账户|原支付账户/.test(routeFn),
    'MA-504',
    'refundRouteText 只陈述「按本单支付方式原路退回」，不得在前端推断具体到账账户'
  );
  const amountFn = functionBody(contracts, 'function refundAmountClause');
  need(
    amountFn &&
      amountFn.includes('return `退款金额 ${fmtMoney(refundAmountCents)}，`;') &&
      /refundAmountCents == null[^{]*\{\s*return '';/s.test(amountFn),
    'MA-504',
    'refundAmountClause 必须写「退款金额 X，」，且服务端没给金额时返回空串（不拿 0 去凑）'
  );
  const confirmFn = functionBody(contracts, 'function refundConfirmContent');
  need(
    confirmFn &&
      /\$\{refundAmountClause\(input\.refundAmountCents\)\}将\$\{route\}/.test(confirmFn) &&
      confirmFn.includes('是否继续？'),
    'MA-504',
    'refundConfirmContent 全额分支必须写退款金额与去向，并以「是否继续？」收尾'
  );
  const resultFn = functionBody(contracts, 'function resultRefundConfirmContent');
  need(
    resultFn && /return refundConfirmContent\(\{/.test(resultFn),
    'MA-504',
    'resultRefundConfirmContent 必须委托 refundConfirmContent（详情页/结果页同一份文案）'
  );
  // 2026-12-29：全额也走服务端预估（W-10 净实收剩余），不再拿 order.totalAmountCents 冒充到账额；
  // 全额/按行统一由 orderRefundConfirmContent 传 estimatedCents（失败降级 null ⇒ 不写金额）。
  // 判据同步但仍钉住「前端不自算」——金额必须来自服务端预估接口变量。
  need(
    /refundAmountCents:\s*estimatedCents,/.test(orderDetail) &&
      /const estimate = await consumerApi\.estimateRefund\(/.test(orderDetail) &&
      /estimatedCents\s*=\s*estimate\?\.refundCents\s*\?\?\s*null/.test(orderDetail) &&
      orderDetail.includes('payChannelLabel: refundRouteLabel.value'),
    'MA-504/MA-512',
    '订单详情退款确认：全额/按行均取服务端预估（estimateRefund → estimatedCents，失败降级 null 不写金额；前端不自算），去向走 refundRouteLabel'
  );
  // MA-512 后端同源：只读预估走 OrderService → settlementService 同一方法 + 归属校验（防 IDOR）。
  const orderServiceSrc = src('orderService');
  const orderControllerSrc = src('orderController');
  need(
    orderControllerSrc.includes('/refund/estimate') &&
      orderServiceSrc.includes('@Transactional(readOnly = true)') &&
      /settlementService\.estimatePartialRefundCents\(order, lines\)/.test(orderServiceSrc) &&
      /order\.getUserId\(\)\.equals\(userId\)/.test(orderServiceSrc),
    'MA-512',
    '后端预估端点须只读、走与写侧同源的 estimatePartialRefundCents，并做订单归属校验（防 IDOR）'
  );
  const result = src('result');
  need(
    /resultRefundConfirmContent\(restoreInventory,\s*\{/.test(result) &&
      result.includes('refundAmountCents: order.value?.totalAmountCents,'),
    'MA-504',
    '结果页退款确认必须走 resultRefundConfirmContent 且金额取 order.value?.totalAmountCents'
  );

  // ---------- MA-506 缺参/未登录错误态：不给「重试」，给出口 ----------
  const disputeDetail = src('disputeDetail');
  const merchantTally = src('merchantTally');
  need(
    /<error-state[\s\S]{0,200}:show-retry="!loadNotFound(?:\s*&&\s*!needsLogin)?"/.test(
      orderDetail
    ) &&
      orderDetail.includes('label="返回订单列表"') &&
      /function goOrders\(\)/.test(orderDetail),
    'MA-506',
    '订单详情错误态必须 <error-state :show-retry="!loadNotFound">，缺参给「返回订单列表」'
  );
  need(!/class="err"/.test(orderDetail), 'MA-506', '订单详情不得回退到手写 class="err" 红字');
  need(
    /<error-state[\s\S]{0,200}:show-retry="!missingParam"/.test(disputeDetail) &&
      disputeDetail.includes(`:retry-text="needLogin ? '去登录' : '重试'"`) &&
      disputeDetail.includes(`abortReload('找不到这张审核单', 'param')`),
    'MA-506',
    '审核单详情错误态必须 <error-state :show-retry="!missingParam" :retry-text="needLogin ? \'去登录\' : \'重试\'">'
  );
  need(!/class="err"/.test(disputeDetail), 'MA-506', '审核单详情不得回退到手写 class="err" 红字');
  need(
    /<error-state[\s\S]{0,200}:show-retry="!errorUnrecoverable(?:\s*&&\s*!needsLogin)?"/.test(
      result
    ) &&
      result.includes('@retry="retryLoad"') &&
      result.includes('找不到这笔账单'),
    'MA-506',
    '结果页错误态必须 <error-state :show-retry="!errorUnrecoverable" @retry="retryLoad">'
  );
  need(!/class="err"/.test(result), 'MA-506', '结果页不得回退到手写 class="err" 红字');
  // 模板判据一律用 \s+ 连接属性：prettier 会按行宽把标签折成一行一个属性，单行字面量匹配会在格式化后失配
  need(
    /<error-state\s+title="绑定地址无效"\s+hint="请返回消息中心重新发起绑定"\s+:show-retry="false"\s*\/>/.test(
      src('accountBind')
    ),
    'MA-506',
    '公众号绑定页缺参必须用 <error-state title="绑定地址无效" :show-retry="false">'
  );
  need(
    /<error-state\s+v-if="!deviceId"\s+title="缺少柜机参数"\s+hint="请从柜机详情进入"\s+:show-retry="false"\s*>/.test(
      merchantTally
    ) && /function goBack\(\)/.test(merchantTally),
    'MA-506',
    '盘点记录页缺柜机参数必须 <error-state :show-retry="false"> 并给「返回上一页」'
  );
  need(!/class="err"/.test(merchantTally), 'MA-506', '盘点记录页不得回退到手写 class="err" 红字');

  // ---------- MA-507 审核单详情：超时警示色、空明细整句、联系客服可点标识 ----------
  const overdueDot = ruleBody(disputeDetail, '.tl-dot.overdue');
  need(
    overdueDot && /var\(--warning\)/.test(overdueDot),
    'MA-507',
    '.tl-dot.overdue 必须用 var(--warning)'
  );
  const overdueText = ruleBody(disputeDetail, '.tl-detail.overdue');
  need(
    overdueText && /color:\s*var\(--warning\);/.test(overdueText),
    'MA-507',
    '.tl-detail.overdue 必须 color: var(--warning)'
  );
  need(
    disputeDetail.includes('overdue: reviewStepOverdue(t, resolved)') &&
      disputeDetail.includes(':class="{ overdue: step.overdue }"'),
    'MA-507',
    '审核时间线步骤必须带 overdue（reviewStepOverdue）并绑定到模板'
  );
  need(
    disputeDetail.includes('本次审核结果没有商品明细，最终扣款以下方金额为准') &&
      !disputeDetail.includes('本次未计费商品'),
    'MA-507',
    '审核单无明细时必须是完整句「本次审核结果没有商品明细…」，不得回退成「本次未计费商品」空标题'
  );
  const contactRule = ruleBody(disputeDetail, '.contact-link');
  need(
    contactRule && /min-height:\s*88rpx;/.test(contactRule),
    'MA-507',
    '.contact-link 必须 min-height: 88rpx（可点行热区）'
  );
  need(
    /class="contact-link"[\s\S]{0,300}<text class="app-link-chevron">联系客服/.test(disputeDetail),
    'MA-507',
    '「联系客服」必须带 app-link-chevron 可点标识（箭头类挂内层 text）'
  );
  // V625 起 RESOLVED 超期（cs.dispute.auto_close_days 默认 7 天）自动 CLOSED：归档态也是结案态，
  // 审核结果/最终扣款卡片必须继续展示（曾只判 RESOLVED，归档后整卡消失只剩时间线金额）。
  const isResolvedDecl =
    /(const isResolved\s*=\s*computed\([\s\S]*?\}\s*\);?)\s*\n\s*const suggestedLines/.exec(
      disputeDetail
    )?.[1] || '';
  need(
    isResolvedDecl.includes('RESOLVED') &&
      isResolvedDecl.includes('CLOSED') &&
      /<view v-if="isResolved" class="card">[\s\S]*?<text class="bill-amount">/.test(disputeDetail),
    'MA-507',
    '审核单详情 isResolved 必须同时覆盖 RESOLVED 与 CLOSED 并驱动含 bill-amount 的审核结果卡片'
  );

  // ---------- MA-508 横向标签行溢出提示（右缘渐隐）----------
  const tabs = src('underlineTabs');
  need(
    tabs.includes('class="wx-tabs-shell"') &&
      tabs.includes('class="wx-tabs-edge"') &&
      /function measureEdge\(\)/.test(tabs) &&
      tabs.includes('@scroll="onScroll"'),
    'MA-508',
    'app-underline-tabs 滚动态必须有 .wx-tabs-shell / .wx-tabs-edge 与 measureEdge'
  );
  const edgeRule = ruleBody(tabs, '.wx-tabs-edge');
  need(
    edgeRule && /pointer-events:\s*none;/.test(edgeRule) && /linear-gradient\(/.test(edgeRule),
    'MA-508',
    '.wx-tabs-edge 必须 pointer-events: none + linear-gradient 渐隐'
  );

  // ---------- MA-509 商户端金额语义色 ----------
  const bills = src('merchantBills');
  need(
    bills.includes(':class="{ neg: Number(bill.profitCents ?? 0) < 0 }"'),
    'MA-509',
    '账单利润额必须按符号绑 .neg（零/正利润不标红）'
  );
  const profitNeg = ruleBody(bills, '.kpi-profit .kpi-value.neg');
  need(
    profitNeg && /color:\s*var\(--color-neg\);/.test(profitNeg),
    'MA-509',
    '.kpi-profit .kpi-value.neg 必须 color: var(--color-neg)'
  );
  const kpiValueRule = ruleBody(bills, '.kpi-value');
  need(
    kpiValueRule && !/var\(--color-neg\)|var\(--danger\)/.test(kpiValueRule),
    'MA-509',
    '.kpi-value 基础规则不得无条件标红（红色只给负利润）'
  );
  const dayProfit = ruleBody(bills, '.day-profit');
  need(
    dayProfit &&
      /color:\s*var\(--text-primary\);/.test(dayProfit) &&
      !/var\(--color-neg\)|var\(--danger\)/.test(dayProfit),
    'MA-509',
    '.day-profit 必须 color: var(--text-primary)'
  );
  const dayProfitNeg = ruleBody(bills, '.day-profit.neg');
  need(
    dayProfitNeg && /color:\s*var\(--color-neg\);/.test(dayProfitNeg),
    'MA-509',
    '.day-profit.neg 必须 color: var(--color-neg)'
  );
  const merchantOrderDetail = src('merchantOrderDetail');
  const sumVal = ruleBody(merchantOrderDetail, '.sum-val');
  need(
    sumVal && /color:\s*var\(--text-primary\);/.test(sumVal) && /tabular-nums/.test(sumVal),
    'MA-509',
    '商户订单详情 .sum-val 必须 color: var(--text-primary) + tabular-nums'
  );
  need(
    count(merchantOrderDetail, /class="sum-val"/g) >= 6,
    'MA-509',
    '商户订单详情各合计行必须挂 class="sum-val"'
  );
  const alerts = src('merchantAlerts');
  const alertColor = (selector) => colorOf(ruleBody(alerts, selector));
  need(
    alertColor('.kpi-card.dispute .n') === 'var(--brand)',
    'MA-509',
    '告警统计「待审核」必须品牌色'
  );
  need(
    alertColor('.kpi-card.offline .n') === 'var(--color-neg)',
    'MA-509',
    '告警统计「故障」必须 var(--color-neg)'
  );
  need(
    /^var\(--warning(?:, #[0-9a-fA-F]{6})?\)$/.test(alertColor('.kpi-card.stock .n') || ''),
    'MA-509',
    '告警统计「库存」必须 var(--warning)'
  );
  need(
    alertColor('.kpi-card.expiry .n') === 'var(--text-muted)',
    'MA-509',
    '告警统计「临期」必须 var(--text-muted)'
  );
  // 「四套并存」收口（审查 §9.2）：主数字与钱包/账单/订单详情同为中性深色，层级靠字号字重
  const settleHero = ruleBody(src('merchantSettlements'), '.hero-amount');
  need(
    settleHero && /color:\s*var\(--text-primary\);/.test(settleHero),
    'MA-509',
    '结算对账页主数字 .hero-amount 必须 color: var(--text-primary)'
  );
  const businessHero = ruleBody(src('merchantBusiness'), '.hero-amount');
  need(
    businessHero && /color:\s*var\(--text-primary\);/.test(businessHero),
    'MA-509',
    '经营分析页主数字 .hero-amount 必须 color: var(--text-primary)'
  );

  // ---------- MA-510 文案/层级/主次小项 ----------
  const merchantOrders = src('merchantOrders');
  need(
    merchantOrders.includes('<scroll-view scroll-x :show-scrollbar="false" class="filter-aux">') &&
      merchantOrders.includes('{{ exportScopeText }}') &&
      src('merchantOrderExportScope').includes('不受状态、时间、关键词筛选影响'),
    'MA-510',
    '商户订单页筛选栏必须横向 scroll-view，导出说明必须是用户口径（按所选柜机/组织动态生成且明示不受筛选影响）'
  );
  const merchantDeviceDetail = src('merchantDeviceDetail');
  need(
    merchantDeviceDetail.includes('今日订单量(单)') &&
      count(merchantDeviceDetail, /: '暂无'/g) >= 2,
    'MA-510',
    '柜机详情 KPI 必须带单位「今日订单量(单)」，最近上线/离线无值统一「暂无」'
  );
  need(
    merchantTally.includes("{{ restockLoaded ? `配货（${restockTotal}）` : '配货' }}") &&
      merchantTally.includes("{{ stocktakeLoaded ? `盘点（${stocktakeTotal}）` : '盘点' }}"),
    'MA-510',
    '盘点记录页 tab 标签未加载前不得显示占位数字'
  );
  need(
    !src('mine').includes('profile-bal') && !src('mineCss').includes('profile-bal'),
    'MA-510',
    '我的页资料卡不得重复展示余额（保留下方「可用余额」行）'
  );
  const recharge = src('recharge');
  const recordAt = recharge.indexOf('充值记录');
  const refundAt = recharge.indexOf('class="refund-entry"');
  need(
    recordAt >= 0 && refundAt > recordAt,
    'MA-510',
    '充值页「申请退余额」必须排在「充值记录」之后（退余额不是本页主操作）'
  );
  const refundBlock = recharge.slice(refundAt);
  need(
    /<app-button\s+variant="outline"[\s\S]{0,200}提交申请/.test(refundBlock) &&
      !/variant="danger"/.test(refundBlock),
    'MA-510',
    '充值页「提交申请」（退余额）必须 variant="outline"'
  );
  need(
    /<app-button variant="text" label="返回我的"/.test(recharge),
    'MA-510',
    '充值页「返回我的」必须是 variant="text"（不与支付按钮抢眼）'
  );
  need(
    src('marketing').includes(':indicator-dots="banners.length > 1"'),
    'MA-510',
    '活动页轮播只有一张图时不显示指示点'
  );
  const income = ruleBody(src('balance'), '.log-amount.income');
  need(
    income && /color:\s*var\(--color-pos\);/.test(income),
    'MA-510',
    '余额流水收入/退款入账必须 var(--color-pos)'
  );
  need(
    src('member').includes("return pct > 0 && pct < 2 ? '2%' : `${pct}%`;"),
    'MA-510',
    '会员页进度条极小值必须给最小可见宽度（约 2%）'
  );
  need(
    /<empty-state\s+v-else-if="!items\.length"\s+title="暂无兑换商品"/.test(src('pointsRedeem')),
    'MA-510',
    '积分兑换空态必须用共享 <empty-state>'
  );
  const tipCard = ruleBody(src('help'), '.tip-card');
  need(
    tipCard &&
      /background:\s*var\(--brand-soft\);/.test(tipCard) &&
      !/#[0-9a-fA-F]{3,8}\b/.test(tipCard),
    'MA-510',
    '帮助页 .tip-card 必须 background: var(--brand-soft)（不得裸色）'
  );
  const tipBody = ruleBody(src('help'), '.tip-body');
  need(
    tipBody && /color:\s*var\(--text-muted\);/.test(tipBody) && !/opacity/.test(tipBody),
    'MA-510',
    '帮助页 .tip-body 必须 color: var(--text-muted)，不得用 opacity 淡化'
  );
  const sectionTitle = ruleBody(src('policy'), '.section-title');
  need(
    sectionTitle && /font-size:\s*var\(--font-size-lg\);/.test(sectionTitle),
    'MA-510',
    '政策页 .section-title 必须 font-size: var(--font-size-lg)'
  );
  return problems;
}

function main() {
  const sources = {};
  for (const [key, rel] of Object.entries(FILES)) {
    const full = path.join(ROOT, rel);
    if (!fs.existsSync(full)) {
      console.error(`${TAG} FAIL: 缺少 ${rel}`);
      process.exit(1);
    }
    sources[key] = fs.readFileSync(full, 'utf8');
  }
  const problems = findUiReviewViolations(sources);
  if (problems.length) {
    for (const problem of problems) console.error(`${TAG} FAIL: ${problem}`);
    process.exit(1);
  }
  console.log(`${TAG} OK: MA-502–510 UI 审查修复批静态契约全部在位`);
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) main();
