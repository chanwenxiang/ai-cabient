#!/usr/bin/env node
/**
 * `check-alipay-shell-hygiene.mjs` 的负向用例。
 *
 *   node scripts/check-alipay-shell-hygiene.test.mjs
 */
import { evaluateHygiene } from './check-alipay-shell-hygiene.mjs';

const TAG = '[check-alipay-shell-hygiene.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

function goodFiles() {
  return {
    'app.js': 'App({});',
    'app.json': JSON.stringify({ pages: ['pages/orders/orders', 'pages/about/about'] }),
    'app.acss': '.page { color: #333; }',
    'mini.project.json': JSON.stringify({
      app_id: '2021007118617439',
      setting: { urlCheck: false }
    }),
    'README.md': '严禁出现微信品牌字样',
    'pages/orders/orders.axml': '<view>订单查询入口</view>',
    'pages/orders/orders.js': 'Page({});',
    'pages/orders/orders.json': '{}',
    'pages/about/about.axml': '<view>先享后付服务说明</view>',
    'pages/about/about.js': 'Page({});',
    'pages/about/about.json': '{}'
  };
}

// 1) 基线绿
assert(evaluateHygiene(goodFiles()).length === 0, '合规静态壳应放行');

// 2) .axml 泄漏微信字样必须红
{
  const f = goodFiles();
  f['pages/orders/orders.axml'] = '<view>微信支付分订单</view>';
  const p = evaluateHygiene(f);
  assert(
    p.some((x) => x.includes('微信')),
    'axml 泄漏必须红'
  );
}

// 3) .json / .js 字符串泄漏必须红；.js 注释里的说明不算
{
  const f = goodFiles();
  f['pages/about/about.js'] = 'Page({ data: { title: "微信" } });';
  assert(
    evaluateHygiene(f).some((x) => x.includes('about.js')),
    'js 字符串泄漏必须红'
  );

  const ok = goodFiles();
  ok['pages/about/about.js'] = '// 注意：不得出现微信字样\nPage({});';
  assert(evaluateHygiene(ok).length === 0, 'js 注释不应当误伤');
}

// 4) 网络请求面 + urlCheck:false 必红；打开 urlCheck 放行
{
  const f = goodFiles();
  f['pages/orders/orders.js'] = 'Page({ load() { my.request({ url: "/api" }); } });';
  const p = evaluateHygiene(f);
  assert(
    p.some((x) => x.includes('urlCheck')),
    '有网络面但 urlCheck=false 必须红'
  );

  const fixed = goodFiles();
  fixed['pages/orders/orders.js'] = 'Page({ load() { my.request({ url: "/api" }); } });';
  fixed['mini.project.json'] = JSON.stringify({
    app_id: '2021007118617439',
    setting: { urlCheck: true }
  });
  assert(evaluateHygiene(fixed).length === 0, '网络面 + urlCheck=true 应放行');
}

// 5) 页面文件缺失 / app_id 为空必须红
{
  const missing = goodFiles();
  delete missing['pages/about/about.axml'];
  assert(
    evaluateHygiene(missing).some((x) => x.includes('pages/about/about') && x.includes('.axml')),
    '缺页面文件必须红'
  );

  const noAppId = goodFiles();
  noAppId['mini.project.json'] = JSON.stringify({ app_id: '  ', setting: { urlCheck: false } });
  assert(
    evaluateHygiene(noAppId).some((x) => x.includes('app_id')),
    'app_id 为空必须红'
  );
}

// 6) 空扫/坏 JSON 必须红
{
  assert(
    evaluateHygiene({}).some((x) => x.includes('文件')),
    '空目录应红'
  );
  const bad = goodFiles();
  bad['app.json'] = '{not json';
  assert(
    evaluateHygiene(bad).some((x) => x.includes('JSON')),
    '坏 app.json 必须红'
  );
}

// 7) A-3 死绑定：axml 绑 callService 但同页 js 无实现必须红（壳已弃用，不补拨号）
{
  const f = goodFiles();
  f['pages/about/about.axml'] = '<view onTap="callService">客服电话 点击拨打</view>';
  const p = evaluateHygiene(f);
  assert(
    p.some((x) => x.includes('callService') && x.includes('死绑定')),
    'callService 死绑定必须红'
  );
  const ok = goodFiles();
  ok['pages/orders/orders.axml'] = '<view onTap="goAbout">了解</view>';
  ok['pages/orders/orders.js'] = 'Page({ goAbout() {} });';
  assert(evaluateHygiene(ok).length === 0, '有实现的处理函数应放行');
}

console.log(`${TAG} OK：${checks} 项断言全过`);
