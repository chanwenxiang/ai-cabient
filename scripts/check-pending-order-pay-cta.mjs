#!/usr/bin/env node
/**
 * 门禁：待支付单**必须有「去支付」入口**（结果页 + 订单列表）。
 *
 * 🔴 缺陷类（2026-12-10 消费者小程序审查 P2-2）：
 * 关门结算出「待支付」单时，toast 已提示「待支付 ¥x」，但结果页只有
 * 「返回本柜 / 查看订单 / 帮助」、订单列表卡片只有「查看详情」——用户**找不到付款入口**，
 * 只能自己想办法绕到订单详情页。修复是抽 `use-order-pay`（与订单详情页同源：
 * 开关关或可用渠道 < 2 直接补缴；≥2 渠道跳详情页选渠道，不替用户决定扣款渠道），
 * 并在结果页给主按钮、订单卡给「去支付」。
 *
 * 判据（对**去注释后**的源码执行）：
 *   1. `src/composables/use-order-pay.ts` 必须存在、导出 `useOrderPay`、且调用 `payOrder`
 *      （共享实现不许被改成「直接调 payOrder 的散装副本」）；
 *   2. `pages/result/result.vue` 与 `pages/orders/orders.vue` 必须：
 *      a. 引用 `@/composables/use-order-pay`；
 *      b. **模板区**出现「去支付」（用户可见文案，不是只在注释/脚本里）；
 *      c. 脚本区调用 `payNow`（含 `payNow: xxx` 解构别名）；
 *      d. 判据里同时出现 `'PENDING'` 与 `'UNPAID'`（两类应付单都要给入口）；
 *   3. 防空转：任一目标文件缺失即红。
 *
 * 用法：node scripts/check-pending-order-pay-cta.mjs
 * 负向夹具：scripts/check-pending-order-pay-cta.test.mjs
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-pending-order-pay-cta]';
// 🔴 用 POSIX 风格常量（不用 join）：Windows 下 join 会产出反斜杠，
// 判据的 key 与报错文案必须与夹具/文档里写的路径一致，否则会假「文件缺失」。
const CONSUMER = 'clients/consumer-mp/src';
const COMPOSABLE = `${CONSUMER}/composables/use-order-pay.ts`;
const PAGES = [`${CONSUMER}/pages/result/result.vue`, `${CONSUMER}/pages/orders/orders.vue`];

/** 抹掉注释（保留行号），字符串原样保留。 */
export function maskComments(src) {
  let out = '';
  let i = 0;
  let state = 'code';
  while (i < src.length) {
    const c = src[i];
    const d = src[i + 1];
    if (state === 'code') {
      if (c === '/' && d === '/') {
        state = 'line';
        out += '  ';
        i += 2;
        continue;
      }
      if (c === '/' && d === '*') {
        state = 'block';
        out += '  ';
        i += 2;
        continue;
      }
      // 模板区的 HTML 注释：必须一并抹掉，否则「把入口注释掉」会被判成仍在位（假绿）
      if (c === '<' && src.startsWith('<!--', i)) {
        state = 'html';
        out += '    ';
        i += 4;
        continue;
      }
      if (c === "'" || c === '"' || c === '`') {
        state = c;
        out += c;
        i += 1;
        continue;
      }
      out += c;
      i += 1;
      continue;
    }
    if (state === 'line') {
      if (c === '\n') {
        state = 'code';
        out += '\n';
      } else {
        out += ' ';
      }
      i += 1;
      continue;
    }
    if (state === 'block') {
      if (c === '*' && d === '/') {
        state = 'code';
        out += '  ';
        i += 2;
        continue;
      }
      out += c === '\n' ? '\n' : ' ';
      i += 1;
      continue;
    }
    if (state === 'html') {
      if (c === '-' && d === '-' && src[i + 2] === '>') {
        state = 'code';
        out += '   ';
        i += 3;
        continue;
      }
      out += c === '\n' ? '\n' : ' ';
      i += 1;
      continue;
    }
    if (c === '\\') {
      out += c + (d ?? '');
      i += 2;
      continue;
    }
    if (c === state) state = 'code';
    out += c;
    i += 1;
  }
  return out;
}

/** 模板区 = `<script` 之前的部分（去注释后）。 */
export function templateOf(masked) {
  const idx = masked.indexOf('<script');
  return idx < 0 ? masked : masked.slice(0, idx);
}

/**
 * 纯判据：sources = { composable, pages: { [rel]: source } }（缺失用 null 表示）。
 * @returns {string[]} failures
 */
export function checkPayCta(sources) {
  const failures = [];

  const composable = sources.composable;
  if (composable == null) {
    failures.push(`缺少 ${COMPOSABLE}：待支付补缴的共享实现不见了（防空转）`);
  } else {
    const masked = maskComments(composable);
    if (!/export\s+function\s+useOrderPay\b/.test(masked)) {
      failures.push(`${COMPOSABLE} 未导出 useOrderPay：共享实现被改名/改形态（防空转）`);
    }
    if (!/\bpayOrder\s*\(/.test(masked)) {
      failures.push(`${COMPOSABLE} 没有调用 payOrder：补缴链路被改成了别的东西`);
    }
  }

  for (const rel of PAGES) {
    const source = sources.pages?.[rel];
    if (source == null) {
      failures.push(`缺少 ${rel}（防空转）`);
      continue;
    }
    const masked = maskComments(source);
    const tpl = templateOf(masked);
    if (!/use-order-pay/.test(masked)) {
      failures.push(`${rel} 未引用 @/composables/use-order-pay：补缴口径会与订单详情页漂移`);
    }
    if (!tpl.includes('去支付')) {
      failures.push(`${rel} 模板区没有「去支付」：待支付单用户看不到付款入口`);
    }
    if (!/\bpayNow\b/.test(masked)) {
      failures.push(`${rel} 没有调用 payNow：入口可能是哑的`);
    }
    if (!/'PENDING'/.test(masked) || !/'UNPAID'/.test(masked)) {
      failures.push(`${rel} 判据里必须同时覆盖 'PENDING' 与 'UNPAID'（两类应付单都要给入口）`);
    }
  }

  return failures;
}

function main() {
  const composablePath = join(ROOT, COMPOSABLE);
  const sources = {
    composable: existsSync(composablePath) ? readFileSync(composablePath, 'utf8') : null,
    pages: {}
  };
  for (const rel of PAGES) {
    const full = join(ROOT, rel);
    sources.pages[rel] = existsSync(full) ? readFileSync(full, 'utf8') : null;
  }

  const failures = checkPayCta(sources);
  if (failures.length > 0) {
    console.error(`${TAG} FAIL：`);
    for (const f of failures) console.error(`  - ${f}`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：结果页与订单列表均有「去支付」入口，且统一走 use-order-pay（与订单详情页同源）`
  );
}

if (process.argv[1] && process.argv[1].endsWith('check-pending-order-pay-cta.mjs')) {
  main();
}
