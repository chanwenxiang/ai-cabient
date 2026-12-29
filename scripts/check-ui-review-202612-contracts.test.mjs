import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  FILES,
  directiveBlocks,
  findUiReviewViolations,
  functionBody,
  maskComments,
  ruleBody
} from './check-ui-review-202612-contracts.mjs';

const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const readSources = () =>
  Object.fromEntries(
    Object.entries(FILES).map(([key, rel]) => [key, fs.readFileSync(path.join(root, rel), 'utf8')])
  );

const sources = readSources();
assert.deepEqual(
  findUiReviewViolations(sources),
  [],
  '真实源码必须满足全部契约（MA-502 ~ MA-510）'
);

/**
 * 负向夹具：[MA 号, 文件键, 改坏函数]。每条对应门禁里的一条 need()——把修复改回去必须报出对应 MA 号。
 * mutator 若没改动源码（字面量漂移）测试直接失败，避免「改了个寂寞」的假绿。
 */
const negativeCases = [
  // ---------- MA-502 顶栏吸顶 ----------
  [
    'MA-502',
    'navBar',
    (s) => s.replace('class="app-nav-holder" :style="holderStyle"', 'class="app-nav-holder"')
  ],
  [
    'MA-502',
    'navBar',
    (s) =>
      s.replace(
        /const holderStyle = computed\(\(\) => \(\{[\s\S]*?\}\)\);/,
        'const holderStyle = computed(() => ({}));'
      )
  ],
  // 只去掉占位底色（高度仍在）→ 只应报「底色同源」：下拉刷新时顶栏与正文之间会露出页面底色
  ['MA-502', 'navBar', (s) => s.replace('px`, background: props.bg }));', 'px` }));')],
  // 占位高度写死、不再取 nav.total → 只应报「高度同源」
  [
    'MA-502',
    'navBar',
    (s) =>
      s.replace(
        'height: `${nav.total}px`, background: props.bg',
        'height: `82px`, background: props.bg'
      )
  ],
  [
    'MA-502',
    'navBar',
    (s) => s.replace(/(#ifndef H5 \*\/\s*\.app-nav \{\s*)position: fixed;/, '$1position: relative;')
  ],
  [
    'MA-502',
    'navBar',
    (s) => s.replace(/(\.app-nav-holder \{\s*width: 100%;)\s*flex-shrink: 0;/, '$1')
  ],
  ['MA-502', 'navBar', (s) => s.replace('min-height: 76px;', 'min-height: 0px;')],
  [
    'MA-502',
    'navBar',
    (s) =>
      s.replace(
        /(#ifdef H5 \*\/\s*\.app-nav-holder \{[^}]*?)display: contents;/,
        '$1display: block;'
      )
  ],
  [
    'MA-502',
    'statusBar',
    (s) =>
      s.replace(
        'total: Math.max(NAV_MIN_HEIGHT_PX, paddingTop + rowHeight)',
        'total: paddingTop + rowHeight'
      )
  ],
  [
    'MA-502',
    'merchantApp',
    (s) => s.replace('.page-root > .app-nav-holder,', '.page-root > .app-nav,')
  ],
  [
    'MA-502',
    'merchantApp',
    (s) => s.replace(/\n<\/style>\s*$/, '\n.page-root > .app-nav { margin-top: 8px; }\n</style>\n')
  ],
  [
    'MA-502',
    'merchantDevices',
    (s) => s.replace('class="filters" :style="filtersStyle"', 'class="filters"')
  ],
  [
    'MA-502',
    'merchantDevices',
    (s) =>
      s.replace(
        'filtersStyle = { top: `${readNavMetrics().total}px` };',
        "filtersStyle = { top: '76px' };"
      )
  ],
  [
    'MA-502',
    'merchantDevices',
    (s) => s.replace('filtersStyle = { top:', 'let filtersStyle = {}; filtersStyle = { top:')
  ],
  [
    'MA-502',
    'merchantHome',
    (s) => s.replace('<app-nav-bar title="工作台" hide-back home-url="/pages/home/home" />', '')
  ],
  // ---------- MA-505 支付宝双返回键 ----------
  ['MA-505', 'navBar', (s) => s.replace('nativeBack = true;', 'nativeBack = false;')],
  ['MA-505', 'navBar', (s) => s.replace('v-if="!hideBack && !nativeBack"', 'v-if="!hideBack"')],
  // ---------- MA-503 订单金额用色 ----------
  [
    'MA-503',
    'orderDetail',
    (s) =>
      s.replace(
        /(\n\.total-amount \{[^}]*?)color: var\(--text-primary\);/,
        '$1color: var(--danger);'
      )
  ],
  [
    'MA-503',
    'orderDetail',
    (s) =>
      s.replace(
        /(\.total-row\.pay \.total-amount \{[^}]*?)color: var\(--text-primary\);/,
        '$1color: var(--brand);'
      )
  ],
  [
    'MA-503',
    'orderDetail',
    (s) =>
      s.replace(
        /(\.info-value\.pos \{[^}]*?)color: var\(--color-pos\);/,
        '$1color: var(--text-muted);'
      )
  ],
  [
    'MA-503',
    'result',
    (s) => s.replace(/(\.amount \{[^}]*?)color: var\(--text-primary\);/, '$1color: var(--brand);')
  ],
  [
    'MA-503',
    'result',
    (s) =>
      s.replace(
        /(\.line-amt \{[^}]*?)color: var\(--text-primary\);/,
        '$1color: var(--brand-wx, #07c160);'
      )
  ],
  // ---------- MA-504 退款入口与确认文案 ----------
  ['MA-504', 'orderDetail', (s) => s.replace('variant="danger-outline"', 'variant="danger"')],
  [
    'MA-504',
    'appButton',
    (s) =>
      s.replace(
        /(\.app-btn--danger-outline \{[^}]*?)background: var\(--card-bg\);/,
        '$1background: var(--danger);'
      )
  ],
  ['MA-504', 'contracts', (s) => s.replace("'按本单支付方式原路退回'", "'将退回微信零钱'")],
  [
    'MA-504',
    'contracts',
    (s) => s.replace('return `退款金额 ${fmtMoney(refundAmountCents)}，`;', 'return ``;')
  ],
  [
    'MA-504',
    'contracts',
    (s) =>
      s.replace(
        "  if (refundAmountCents == null || !Number.isFinite(Number(refundAmountCents))) {\n    return '';\n  }",
        '  if (false) {\n    return "";\n  }'
      )
  ],
  ['MA-504', 'contracts', (s) => s.replace('return refundConfirmContent({', 'return ({')],
  [
    'MA-504',
    'contracts',
    (s) =>
      s.replace(
        'const head = `${refundAmountClause(input.refundAmountCents)}将${route}`;',
        'const head = `将${route}`;'
      )
  ],
  [
    'MA-504',
    'orderDetail',
    (s) => s.replace('refundAmountCents: estimatedCents,', 'refundAmountCents: 0,')
  ],
  // 2026-12-29：全额/按行统一取服务端预估；把预估来源换成本地总额 ⇒ 必须报红
  [
    'MA-504',
    'orderDetail',
    (s) => s.replace('estimatedCents = estimate?.refundCents ?? null;', 'estimatedCents = 0;')
  ],
  // MA-512 后端：把同源调用改掉 ⇒ 必须报红（门禁能红才算门禁）
  [
    'MA-512',
    'orderService',
    (s) =>
      s.replace(
        'settlementService.estimatePartialRefundCents(order, lines)',
        'order.getTotalAmountCents()'
      )
  ],
  [
    'MA-504',
    'result',
    (s) => s.replace('refundAmountCents: order.value?.totalAmountCents,', 'refundAmountCents: 0,')
  ],
  // ---------- MA-506 错误态 ----------
  [
    'MA-506',
    'orderDetail',
    (s) => s.replace(':show-retry="!loadNotFound && !needsLogin"', ':show-retry="true"')
  ],
  ['MA-506', 'orderDetail', (s) => s.replace('<error-state', '<view class="err"><error-state')],
  [
    'MA-506',
    'disputeDetail',
    (s) => s.replace(':show-retry="!missingParam"', ':show-retry="true"')
  ],
  ['MA-506', 'disputeDetail', (s) => s.replace('<error-state', '<view class="err"><error-state')],
  [
    'MA-506',
    'result',
    (s) => s.replace(':show-retry="!errorUnrecoverable && !needsLogin"', ':show-retry="true"')
  ],
  ['MA-506', 'result', (s) => s.replace('<error-state', '<view class="err"><error-state')],
  [
    'MA-506',
    'accountBind',
    (s) =>
      s.replace(
        /(title="绑定地址无效"\s+hint="请返回消息中心重新发起绑定"\s+):show-retry="false"/,
        '$1:show-retry="true"'
      )
  ],
  [
    'MA-506',
    'merchantTally',
    (s) =>
      s.replace(
        /(<error-state\s+v-if="!deviceId"[^>]*?):show-retry="false"/,
        '$1:show-retry="true"'
      )
  ],
  ['MA-506', 'merchantTally', (s) => s.replace('<error-state', '<view class="err"><error-state')],
  // ---------- MA-507 审核单详情 ----------
  [
    'MA-507',
    'disputeDetail',
    (s) =>
      s.replace(
        /(\.tl-dot\.overdue \{[^}]*?)background: var\(--warning\);/,
        '$1background: var(--brand);'
      )
  ],
  [
    'MA-507',
    'disputeDetail',
    (s) =>
      s.replace(
        /(\.tl-detail\.overdue \{[^}]*?)color: var\(--warning\);/,
        '$1color: var(--text-muted);'
      )
  ],
  [
    'MA-507',
    'disputeDetail',
    (s) => s.replace('overdue: reviewStepOverdue(t, resolved)', 'overdue: false')
  ],
  [
    'MA-507',
    'disputeDetail',
    (s) => s.replace(':class="{ overdue: step.overdue }"', ':class="{}"')
  ],
  [
    'MA-507',
    'disputeDetail',
    (s) => s.replace('本次审核结果没有商品明细，最终扣款以下方金额为准', '本次未计费商品')
  ],
  [
    'MA-507',
    'disputeDetail',
    (s) => s.replace(/(\.contact-link \{[^}]*?)min-height: 88rpx;/, '$1min-height: 44rpx;')
  ],
  [
    'MA-507',
    'disputeDetail',
    // 批次B 增加了「无配置电话→意见反馈」第二条 contact-link：两处箭头都必须剥掉才算负向
    (s) => s.replaceAll('<text class="app-link-chevron">联系客服', '<text>联系客服')
  ],
  [
    'MA-507',
    'disputeDetail',
    (s) => s.replace("return s === 'RESOLVED' || s === 'CLOSED';", "return s === 'RESOLVED';")
  ],
  [
    'MA-507',
    'disputeDetail',
    (s) => s.replace('<view v-if="isResolved" class="card">', '<view class="card">')
  ],
  // ---------- MA-508 标签渐隐 ----------
  ['MA-508', 'underlineTabs', (s) => s.replace('class="wx-tabs-edge"', 'class="wx-tabs-edge-x"')],
  [
    'MA-508',
    'underlineTabs',
    (s) => s.replace('function measureEdge()', 'function measureEdgeRemoved()')
  ],
  ['MA-508', 'underlineTabs', (s) => s.replace('pointer-events: none;', 'pointer-events: auto;')],
  // ---------- MA-509 商户金额语义色 ----------
  [
    'MA-509',
    'merchantBills',
    (s) =>
      s.replace(':class="{ neg: Number(bill.profitCents ?? 0) < 0 }"', ':class="{ neg: true }"')
  ],
  [
    'MA-509',
    'merchantBills',
    (s) =>
      s.replace(
        /(\.kpi-profit \.kpi-value\.neg \{[^}]*?)color: var\(--color-neg\);/,
        '$1color: var(--brand);'
      )
  ],
  [
    'MA-509',
    'merchantBills',
    (s) =>
      s.replace(
        /(\.kpi-value \{[^}]*?font-variant-numeric: tabular-nums;)/,
        '$1\n  color: var(--color-neg);'
      )
  ],
  [
    'MA-509',
    'merchantBills',
    (s) =>
      s.replace(
        /(\.day-profit \{[^}]*?)color: var\(--text-primary\);/,
        '$1color: var(--color-neg);'
      )
  ],
  [
    'MA-509',
    'merchantBills',
    (s) =>
      s.replace(/(\.day-profit\.neg \{[^}]*?)color: var\(--color-neg\);/, '$1color: var(--brand);')
  ],
  [
    'MA-509',
    'merchantOrderDetail',
    (s) => s.replace(/(\.sum-val \{[^}]*?)color: var\(--text-primary\);/, '$1color: var(--brand);')
  ],
  ['MA-509', 'merchantOrderDetail', (s) => s.replaceAll('class="sum-val"', 'class="sum-amount"')],
  [
    'MA-509',
    'merchantAlerts',
    (s) =>
      s.replace(
        /(\.kpi-card\.dispute \.n \{[^}]*?)color: var\(--brand\);/,
        '$1color: var(--color-neg);'
      )
  ],
  [
    'MA-509',
    'merchantAlerts',
    (s) =>
      s.replace(
        /(\.kpi-card\.offline \.n \{[^}]*?)color: var\(--color-neg\);/,
        '$1color: var(--brand);'
      )
  ],
  [
    'MA-509',
    'merchantAlerts',
    (s) =>
      s.replace(
        /(\.kpi-card\.stock \.n \{[^}]*?)color: var\(--warning\);/,
        '$1color: var(--color-neg);'
      )
  ],
  [
    'MA-509',
    'merchantAlerts',
    (s) =>
      s.replace(
        /(\.kpi-card\.expiry \.n \{[^}]*?)color: var\(--text-muted\);/,
        '$1color: var(--color-neg);'
      )
  ],
  [
    'MA-509',
    'merchantSettlements',
    (s) =>
      s.replace(
        /(\.hero-amount \{[^}]*?)color: var\(--text-primary\);/,
        '$1color: var(--brand-deep);'
      )
  ],
  [
    'MA-509',
    'merchantBusiness',
    (s) =>
      s.replace(
        /(\.hero-amount \{[^}]*?)color: var\(--text-primary\);/,
        '$1color: var(--brand-deep, var(--brand));'
      )
  ],
  // ---------- MA-510 文案/层级/主次 ----------
  [
    'MA-510',
    'merchantOrders',
    (s) =>
      s.replace(
        '<scroll-view scroll-x :show-scrollbar="false" class="filter-aux">',
        '<scroll-view scroll-x class="filter-aux">'
      )
  ],
  ['MA-510', 'merchantOrders', (s) => s.replace('{{ exportScopeText }}', '导出全部订单')],
  [
    'MA-510',
    'merchantOrderExportScope',
    (s) => s.replace('不受状态、时间、关键词筛选影响', '不受任何筛选影响')
  ],
  ['MA-510', 'merchantDeviceDetail', (s) => s.replace('今日订单量(单)', '今日订单量')],
  ['MA-510', 'merchantDeviceDetail', (s) => s.replaceAll(": '暂无'", ": '无'")],
  [
    'MA-510',
    'merchantTally',
    (s) =>
      s.replace(
        "{{ restockLoaded ? `配货（${restockTotal}）` : '配货' }}",
        '配货（{{ restockTotal }}）'
      )
  ],
  ['MA-510', 'mine', (s) => s.replace('class="wallet-amt"', 'class="wallet-amt profile-bal"')],
  // 批次B 充值页有两处 refund-entry（notice/else-if 两分支），两处都已改才构成负向
  ['MA-510', 'recharge', (s) => s.replaceAll('class="refund-entry"', 'class="refund-entry-old"')],
  [
    'MA-510',
    'recharge',
    (s) =>
      s.replace(
        /<app-button\s+variant="outline"\s+compact/,
        '<app-button\n            variant="danger"\n            compact'
      )
  ],
  [
    'MA-510',
    'recharge',
    (s) =>
      s.replace(
        '<app-button variant="text" label="返回我的"',
        '<app-button variant="ghost" label="返回我的"'
      )
  ],
  [
    'MA-510',
    'marketing',
    (s) => s.replace(':indicator-dots="banners.length > 1"', ':indicator-dots="true"')
  ],
  [
    'MA-510',
    'balance',
    (s) =>
      s.replace(
        /(\.log-amount\.income \{[^}]*?)color: var\(--color-pos\);/,
        '$1color: var(--brand);'
      )
  ],
  [
    'MA-510',
    'member',
    (s) => s.replace("return pct > 0 && pct < 2 ? '2%' : `${pct}%`;", 'return `${pct}%`;')
  ],
  ['MA-510', 'pointsRedeem', (s) => s.replace('title="暂无兑换商品"', 'title="暂无商品"')],
  [
    'MA-510',
    'help',
    (s) =>
      s.replace(/(\.tip-card \{[^}]*?)background: var\(--brand-soft\);/, '$1background: #f0fdfa;')
  ],
  [
    'MA-510',
    'help',
    (s) =>
      s.replace(
        /(\.tip-body \{[^}]*?)color: var\(--text-muted\);/,
        '$1color: var(--text-primary);\n  opacity: 0.7;'
      )
  ],
  [
    'MA-510',
    'policy',
    (s) =>
      s.replace(
        /(\.section-title \{[^}]*?)font-size: var\(--font-size-lg\);/,
        '$1font-size: var(--font-size-md);'
      )
  ]
];

const hit = new Set();
for (const [id, key, mutate] of negativeCases) {
  const changed = mutate(sources[key]);
  assert.notEqual(changed, sources[key], `${id} ${key} 负向夹具没有改动到源码（字面量漂移？）`);
  const problems = findUiReviewViolations({ ...sources, [key]: changed });
  assert.ok(
    problems.some((problem) => problem.startsWith(id)),
    `${id} ${key} 负向夹具必须报错（实得 ${problems.map((x) => x.slice(0, 40)).join('|')}）`
  );
  problems.forEach((problem) => hit.add(problem));
}

// 注释反例：修复只在注释里「留着」不算数（门禁剥注释后判据必须落空）。
const commentDecoys = [
  [
    'MA-502',
    'navBar',
    (s) =>
      s.replace(/(#ifndef H5 \*\/\s*\.app-nav \{\s*)position: fixed;/, '$1/* position: fixed; */')
  ],
  [
    'MA-504',
    'orderDetail',
    (s) => s.replace('variant="danger-outline"', '<!-- variant="danger-outline" -->')
  ],
  [
    'MA-504',
    'contracts',
    (s) => s.replace('return refundConfirmContent({', '/* return refundConfirmContent({ */')
  ],
  [
    'MA-502',
    'merchantDevices',
    (s) =>
      s.replace(
        'filtersStyle = { top: `${readNavMetrics().total}px` };',
        '// filtersStyle = { top: `${readNavMetrics().total}px` };'
      )
  ],
  [
    'MA-507',
    'disputeDetail',
    (s) =>
      s.replace(
        "return s === 'RESOLVED' || s === 'CLOSED';",
        "// return s === 'RESOLVED' || s === 'CLOSED';"
      )
  ]
];
for (const [id, key, mutate] of commentDecoys) {
  const changed = mutate(sources[key]);
  assert.notEqual(changed, sources[key], `${id} ${key} 注释反例没有改动到源码`);
  const problems = findUiReviewViolations({ ...sources, [key]: changed });
  assert.ok(
    problems.some((problem) => problem.startsWith(id)),
    `${id} ${key} 注释里的字面量不能冒充真实修复`
  );
}
// 格式稳健性：prettier 会把标签折成一行一个属性，模板判据不得因此失配（首跑就被 tally-records 的折行打过脸）。
const wrappedAccountBind = {
  ...sources,
  accountBind: sources.accountBind.replace(
    /<error-state\s+title="绑定地址无效"\s+hint="请返回消息中心重新发起绑定"\s+:show-retry="false"\s*\/>/,
    '<error-state\n  title="绑定地址无效"\n  hint="请返回消息中心重新发起绑定"\n  :show-retry="false"\n/>'
  )
};
assert.notEqual(wrappedAccountBind.accountBind, sources.accountBind, '折行夹具没有改动到源码');
assert.deepEqual(
  findUiReviewViolations(wrappedAccountBind).filter((problem) => problem.startsWith('MA-506')),
  [],
  '标签被 prettier 折成多行后，模板判据不得失配'
);

// 覆盖核对：门禁里每一条判据都必须至少被一个负向夹具命中过（写了却验不到的判据 = 假防线）。
const trace = [];
findUiReviewViolations(sources, trace);
const uncovered = [...new Set(trace)].filter((message) => !hit.has(message));
assert.deepEqual(uncovered, [], `这些判据没有负向夹具能命中：${uncovered.join(' | ')}`);
console.log(`门禁判据 ${new Set(trace).size} 条，负向夹具全部命中`);

// ---------- 取值函数自检（防判据函数自己坏掉 ⇒ 全部 need 恒真/恒假）----------
const fixture = [
  '<template>',
  '  <!-- 注释里的 .app-nav { position: fixed; } 不算 -->',
  '  <view class="app-nav" />',
  '</template>',
  '<style>',
  '/* #ifndef H5 */',
  '.app-nav {',
  '  position: fixed; /* 行尾注释 */',
  '}',
  '/* #ifdef MP-WEIXIN */',
  '.app-nav { left: 0; }',
  '/* #endif */',
  '/* #endif */',
  '.x .app-nav { color: #fff; }',
  '.app-nav-holder {',
  '  background: url(https://cdn.example.com/a.png) #ffffff;',
  '}',
  'export function f(extra?: { a: string }): string { return extra.a; }',
  '</style>'
].join('\n');
const masked = maskComments(fixture);
assert.ok(!masked.includes('注释里的'), 'HTML 注释必须被剥掉');
assert.ok(
  masked.includes('/* #ifndef H5 */') && masked.includes('/* #endif */'),
  '条件编译指令行必须保留'
);
assert.ok(
  /position: fixed;/.test(masked) && !masked.includes('行尾注释'),
  '行尾注释剥掉、代码保留'
);
assert.ok(
  masked.includes('url(https://cdn.example.com/a.png) #ffffff'),
  'url(...) 里的 // 不得当行注释起点'
);
const blocks = directiveBlocks(masked, /#ifndef H5/);
assert.equal(blocks.length, 1, '#ifndef H5 块应恰好一个（嵌套的 #ifdef MP-WEIXIN 不另起块）');
assert.ok(
  blocks[0].includes('position: fixed;') && blocks[0].includes('left: 0;'),
  '条件块内容应含嵌套块'
);
assert.ok(
  /^\n  position: fixed;\s*\n$/.test(ruleBody(masked, '.app-nav')),
  '取第一条独占行首的规则（.x .app-nav 不算）'
);
assert.ok(ruleBody(masked, '.app-nav-holder').includes('#ffffff'), '规则体应取到声明');
assert.equal(
  functionBody(masked, 'function f'),
  ' return extra.a; ',
  '函数体必须跳过形参里的对象类型'
);
const emptyReport = findUiReviewViolations({});
for (const id of [
  'MA-502',
  'MA-503',
  'MA-504',
  'MA-505',
  'MA-506',
  'MA-507',
  'MA-508',
  'MA-509',
  'MA-510'
]) {
  assert.ok(
    emptyReport.some((problem) => problem.startsWith(id)),
    `缺源码时 ${id} 必须报错，而不是静默通过`
  );
}

console.log(
  `check-ui-review-202612-contracts.test: 1 正向 + ${negativeCases.length} 负向 + ${commentDecoys.length} 注释反例 + 取值函数自检通过`
);
