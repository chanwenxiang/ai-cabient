#!/usr/bin/env node
/**
 * `check-mp-deeplink-params.mjs` 的负向用例（防恒真 / 恒假）。
 *
 *   node scripts/check-mp-deeplink-params.test.mjs
 */
import {
  MIN_STATIC_LINKS,
  evaluate,
  extractNavUrls,
  pageConsumes,
  parseUrl
} from './check-mp-deeplink-params.mjs';

const TAG = '[check-mp-deeplink-params.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

// 1) extractNavUrls：单行 / 多行 / 模板字符串 / 拼接 四种形态都要抓到
{
  assert(
    extractNavUrls("uni.navigateTo({ url: '/pages/recharge/recharge' });").length === 1,
    '单行字面量必须抓到'
  );
  assert(
    extractNavUrls("uni.navigateTo({\n  url: '/pages/help/help',\n  fail: () => {}\n});").length ===
      1,
    '多行对象形态必须抓到'
  );
  assert(
    extractNavUrls('uni.navigateTo({ url: `/pages/policy/detail?type=${kind}` });').length === 1,
    '模板字符串形态必须抓到'
  );
  assert(
    extractNavUrls(
      "uni.navigateTo({ url: '/pages/login/login?redirect=' + encodeURIComponent(x) });"
    ).length === 1,
    '字符串拼接形态必须抓到（取引号内部分）'
  );
  assert(
    extractNavUrls('uni.redirectTo({ url: `/pages/result/result?sid=${s}` });').length === 1,
    'redirectTo 同样要抓到'
  );
}

// 2) extractNavUrls：变量 url 不得被当成字面量（否则会拿变量名去查目标页）
{
  assert(
    extractNavUrls('uni.navigateTo({ url: raw, fail: () => {} });').length === 0,
    '变量 url 不得被抓成字面量'
  );
}

// 3) parseUrl：路径 / 键 / 动态标记
{
  const a = parseUrl('/pages/order-detail/order-detail?orderId=123');
  assert(a.path === '/pages/order-detail/order-detail', '路径应截到 ? 之前');
  assert(a.keys.length === 1 && a.keys[0] === 'orderId', '应提取出 orderId');
  assert(!a.dynamicPath && !a.dynamicQuery, '纯静态 url 不应标动态');

  const b = parseUrl('/pages/coupons/coupons?tab=UNUSED&from=x');
  assert(b.keys.join(',') === 'tab,from', '多键应全部提取');

  const c = parseUrl('/pages/recharge/recharge');
  assert(c.keys.length === 0, '无 query 时键为空');
}

// 4) parseUrl：动态路径 / 动态 query 必须被标记（判不了 ≠ 没问题）
{
  // 单引号：${} 保持字面，才能测到 parseUrl 对动态路径的标记
  const dyn = parseUrl('/pages/${name}/index?a=1');
  assert(dyn.dynamicPath, '路径含 ${} 必须标 dynamicPath');

  const dq = parseUrl('/pages/dispute/detail?${q}');
  assert(dq.keys.length === 0 && dq.dynamicQuery, 'query 整体动态必须标 dynamicQuery 且键为空');

  const mixed = parseUrl('/pages/policy/detail?type=${kind}');
  assert(
    !mixed.dynamicQuery && mixed.keys[0] === 'type',
    '值动态但键静态时，键仍应提取（不能误标 dynamicQuery）'
  );
}

// 5) pageConsumes：多种消费形态都算命中
{
  assert(pageConsumes('const id = opts.orderId;', 'orderId'), 'opts.key 形态必须算消费');
  assert(pageConsumes('const { orderId } = opt;', 'orderId'), '解构形态必须算消费');
  assert(pageConsumes("const v = q['orderId'];", 'orderId'), "q['key'] 形态必须算消费");
  assert(
    pageConsumes('const m = { ...cur, ...opt }; m.orderId || m.id', 'orderId'),
    'getCurrentPages 合并 + 别名形态必须算消费'
  );
}

// 6) pageConsumes：注释里的字样不算消费（§27 coupons 的 fromMsg 正是此形态）
{
  const src = '// 原先还读 fromMsg 写进 ref ⇒ 死状态已删\nconst x = 1;';
  assert(!pageConsumes(src, 'fromMsg'), '注释里的键名不得算消费（否则漏报死参数）');
  assert(!pageConsumes('/* fromMsg 历史 */\nconst y = 2;', 'fromMsg'), '块注释里的键名不得算消费');
}

// 7) evaluate：R2 死参数必须报（§23 修的三处正是此形态）
{
  const { problems } = evaluate({
    links: [
      {
        file: 'messages.vue',
        parsed: parseUrl('/pages/recharge/recharge?orderId=1')
      }
    ],
    pageTextOf: () => 'const x = 1;',
    pageExists: () => true,
    minLinks: 1
  });
  assert(
    problems.some((p) => p.includes('R2') && p.includes('orderId')),
    '目标页未消费该键时必须报 R2'
  );
}

// 8) evaluate：R1 悬空深链必须报
{
  const { problems } = evaluate({
    links: [{ file: 'a.vue', parsed: parseUrl('/pages/ghost/ghost') }],
    pageTextOf: () => '',
    pageExists: () => false,
    minLinks: 1
  });
  assert(
    problems.some((p) => p.includes('R1')),
    '目标页不存在必须报 R1'
  );
}

// 9) evaluate：R1 路径形态异常必须报（非 /pages/ 开头）
{
  const { problems } = evaluate({
    links: [{ file: 'a.vue', parsed: parseUrl('/other/x') }],
    pageTextOf: () => '',
    pageExists: () => true,
    minLinks: 1
  });
  assert(
    problems.some((p) => p.includes('R1')),
    '非 /pages/ 开头必须报 R1'
  );
}

// 10) evaluate：R3 锚点不足必须报（防「正则失效 → 扫到 0 条 → 恒绿」）
{
  const { problems } = evaluate({
    links: [],
    pageTextOf: () => '',
    pageExists: () => true,
    minLinks: 40
  });
  assert(
    problems.some((p) => p.includes('R3')),
    '扫到 0 条必须报 R3 锚点'
  );
}

// 11) evaluate：动态路径跳过，不得误报（判不了 ≠ 有问题）
{
  const { problems, stats } = evaluate({
    links: [{ file: 'a.vue', parsed: parseUrl('/pages/${n}/index') }],
    pageTextOf: () => '',
    pageExists: () => false,
    minLinks: 1
  });
  assert(!problems.some((p) => p.includes('R1')), '动态路径不得误报 R1');
  assert(stats.dynamicSkipped === 1, '动态路径应计入 dynamicSkipped');
}

// 12) evaluate：干净 + 锚点满足 → 不得报任何问题（防恒红）
{
  const { problems, stats } = evaluate({
    links: [{ file: 'a.vue', parsed: parseUrl('/pages/coupons/coupons?tab=UNUSED') }],
    pageTextOf: () => "const t = String(q.tab || '');",
    pageExists: () => true,
    minLinks: 1
  });
  assert(problems.length === 0, '干净时不得报任何问题（防恒红）');
  assert(stats.keysChecked === 1, '应统计到 1 个被检查的键');
}

// 13) 锚点常量不得被悄悄改小（否则 R3 形同虚设）
{
  assert(MIN_STATIC_LINKS >= 40, `锚点下限不得低于 40（实测 70），当前 ${MIN_STATIC_LINKS}`);
}

console.log(`${TAG} OK：${checks} 项断言全过`);
