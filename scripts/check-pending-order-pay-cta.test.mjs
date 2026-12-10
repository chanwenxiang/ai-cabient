#!/usr/bin/env node
/**
 * `check-pending-order-pay-cta.mjs` 的负向夹具（铁律 4：新门禁必须证明「能红」）。
 *
 * 覆盖：
 *  ① 真实仓库当前必须绿；
 *  ② 模板里删掉「去支付」⇒ 红；
 *  ③ 不引用 use-order-pay（改成散装 payOrder）⇒ 红；
 *  ④ 判据只覆盖 PENDING（漏 UNPAID）⇒ 红；
 *  ⑤ 共享实现被改名（useOrderPay → 别的）⇒ 红；
 *  ⑥ 目标文件缺失 ⇒ 防空转红；
 *  ⑦ 注释里的「去支付」不算（必须真在模板区）。
 *
 *   node scripts/check-pending-order-pay-cta.test.mjs
 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { checkPayCta } from './check-pending-order-pay-cta.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-pending-order-pay-cta.test]';
const CONSUMER = 'clients/consumer-mp/src';
const COMPOSABLE = `${CONSUMER}/composables/use-order-pay.ts`;
const RESULT = `${CONSUMER}/pages/result/result.vue`;
const ORDERS = `${CONSUMER}/pages/orders/orders.vue`;
let checks = 0;

function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

function read(rel) {
  return readFileSync(join(ROOT, rel), 'utf8');
}

function baseSources() {
  return {
    composable: read(COMPOSABLE),
    pages: { [RESULT]: read(RESULT), [ORDERS]: read(ORDERS) }
  };
}

// ① 真实仓库当前必须绿
{
  const failures = checkPayCta(baseSources());
  assert(failures.length === 0, `真实仓库应通过，却报：${failures.join(' | ')}`);
}

// ② 模板里删掉「去支付」⇒ 红
{
  const s = baseSources();
  s.pages[RESULT] = s.pages[RESULT].replaceAll('去支付', '查看详情');
  const failures = checkPayCta(s);
  assert(
    failures.some((f) => f.includes(RESULT) && f.includes('模板区没有「去支付」')),
    `删掉模板「去支付」应报红，实际：${failures.join(' | ') || '（无）'}`
  );
}

// ③ 不引用 use-order-pay ⇒ 红
{
  const s = baseSources();
  s.pages[ORDERS] = s.pages[ORDERS].replaceAll('use-order-pay', 'legacy-order-pay');
  const failures = checkPayCta(s);
  assert(
    failures.some((f) => f.includes(ORDERS) && f.includes('use-order-pay')),
    `不引用 use-order-pay 应报红，实际：${failures.join(' | ') || '（无）'}`
  );
}

// ④ 判据只覆盖 PENDING（漏 UNPAID）⇒ 红
{
  const s = baseSources();
  s.pages[RESULT] = s.pages[RESULT].replaceAll("'UNPAID'", "'PAID'");
  const failures = checkPayCta(s);
  assert(
    failures.some((f) => f.includes(RESULT) && f.includes("'UNPAID'")),
    `漏 UNPAID 应报红，实际：${failures.join(' | ') || '（无）'}`
  );
}

// ⑤ 共享实现被改名 ⇒ 红
{
  const s = baseSources();
  s.composable = s.composable.replace('export function useOrderPay', 'export function usePay');
  const failures = checkPayCta(s);
  assert(
    failures.some((f) => f.includes('未导出 useOrderPay')),
    `共享实现改名应报红，实际：${failures.join(' | ') || '（无）'}`
  );
}

// ⑥ 目标文件缺失 ⇒ 防空转红
{
  const s = baseSources();
  s.pages[ORDERS] = null;
  const failures = checkPayCta(s);
  assert(
    failures.some((f) => f.includes(ORDERS) && f.includes('防空转')),
    `文件缺失应报红，实际：${failures.join(' | ') || '（无）'}`
  );
  const s2 = baseSources();
  s2.composable = null;
  const failures2 = checkPayCta(s2);
  assert(
    failures2.some((f) => f.includes('共享实现不见了')),
    `共享实现缺失应报红`
  );
}

// ⑦ 注释里的「去支付」不算（HTML 注释必须被抹掉，否则「把入口注释掉」会假绿）
{
  const s = baseSources();
  // 先把模板里真文案换掉，再往模板区顶部插一条含「去支付」的 HTML 注释
  s.pages[RESULT] = s.pages[RESULT].replaceAll('去支付', '查看详情').replace(
    '<template>',
    '<template>\n<!-- 去支付（历史入口，已注释） -->\n'
  );
  const failures = checkPayCta(s);
  assert(
    failures.some((f) => f.includes(RESULT) && f.includes('模板区没有「去支付」')),
    `只把「去支付」放进 HTML 注释应报红，实际：${failures.join(' | ') || '（无）'}`
  );
}

console.log(`${TAG} OK：${checks} 项断言全过（真实仓库绿 + 6 种破坏均被点名）`);
