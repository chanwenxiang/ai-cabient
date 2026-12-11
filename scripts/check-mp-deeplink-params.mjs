#!/usr/bin/env node
/**
 * 门禁：小程序深链 query 参数必须被目标页消费（2026-12-10 消费者端审查 §23 立项）。
 *
 * 🔴 缺陷类（修的是这一类，不是这一处）：
 *   2026-12-10 §23 实测 `messages` 有 3 处深链带着目标页**根本不读**的参数：
 *   `recharge?orderId=` / `marketing?campaignId=` / `coupons&fromMsg=1`。
 *   危害：① 死参数（目标页不消费，代码读起来却像「有定位能力」）；
 *   ② 给用户错误的交互预期（以为点进去会定位到那笔单 / 那个活动）。
 *   修法是去掉无人消费的参数（真要定位需另做高亮交互）。
 *
 * 判据：
 *   R1 悬空深链：静态可解析的 `uni.(navigateTo|redirectTo|reLaunch)({ url: '…' })`，
 *      其路径 `/pages/x/y` 对应的 `src/pages/x/y.vue` 必须存在。
 *   R2 死参数：路径后 query 里的每个静态键 `key=`，目标页源码（**剥注释后**）
 *      必须出现该键名作为标识符（`opts.key` / `const { key }` / `q['key']` / 别名合并都算）。
 *      剥注释是必要的：`coupons.vue` 的注释里就留着「fromMsg 已删」的说明，
 *      不剥注释会把注释当成消费证据（漏报）。
 *   R3 锚点下限：静态可解析的深链数必须 ≥ 下限（防「正则写错 → 扫到 0 条 → 恒绿」）。
 *
 * 已知边界（刻意声明，避免读成「全覆盖」）：
 *   · **动态形态不判**：`url: raw`（变量）、路径含 `${}`、query 整体动态（`?${q}`）
 *     静态解析不出键，一律跳过并在输出里计数 —— 判不了不等于没问题。
 *   · **只判「读没读」，不判「读了有没有用」**：目标页读了键但只写进死 ref
 *     （§27 `coupons` 的 `fromMsg` 曾是此形态）静态判不出来，属已知漏报。
 *   · 间接消费（storage 传递）会被判成死参数 —— 目前 consumer-mp 无此形态，
 *     若将来引入需在此门禁加白名单机制。
 *
 *   node scripts/check-mp-deeplink-params.mjs
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { stripComments } from './check-mp-public-config-cache.mjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-mp-deeplink-params]';

const APP = 'clients/consumer-mp';
const SRC = join(root, APP, 'src');
const NAV_RE =
  /uni\.(?:navigateTo|redirectTo|reLaunch)\s*\(\s*\{[\s\S]{0,400}?\burl\s*:\s*(['"`])([^'"`]+)\1/g;

/** 静态可解析的深链数下限（2026-12-10 实测后锁定；正则失效会让计数归零）。 */
export const MIN_STATIC_LINKS = 40;

/** 递归收集 src 下的 .vue / .ts（排除 .test.ts）。 */
export function collectSources(dir) {
  const out = [];
  const walk = (d) => {
    if (!existsSync(d)) return;
    for (const f of readdirSync(d, { withFileTypes: true })) {
      const p = join(d, f.name);
      if (f.isDirectory()) walk(p);
      else if ((f.name.endsWith('.vue') || f.name.endsWith('.ts')) && !f.name.endsWith('.test.ts'))
        out.push(p);
    }
  };
  walk(dir);
  return out;
}

/** 从源码里抽出所有 `uni.(navigateTo|redirectTo|reLaunch)({ url: '…' })` 的 url 字面量。 */
export function extractNavUrls(text) {
  const urls = [];
  for (const m of text.matchAll(NAV_RE)) urls.push(m[2]);
  return urls;
}

/**
 * 解析 url 字面量。
 * @returns {{path:string, keys:string[], dynamicPath:boolean, dynamicQuery:boolean}}
 */
export function parseUrl(raw) {
  const qIdx = raw.indexOf('?');
  const path = qIdx >= 0 ? raw.slice(0, qIdx) : raw;
  const query = qIdx >= 0 ? raw.slice(qIdx + 1) : '';
  const dynamicPath = path.includes('${');
  const keys = [...query.matchAll(/([A-Za-z_]\w*)\s*=/g)].map((m) => m[1]);
  const dynamicQuery = query.includes('${') && keys.length === 0;
  return { path, keys, dynamicPath, dynamicQuery };
}

/** 目标页是否消费了该键（剥注释后，键名作为标识符出现即算）。 */
export function pageConsumes(pageText, key) {
  const re = new RegExp(`\\b${key}\\b`);
  return re.test(stripComments(pageText));
}

/** 纯判定：给已收集好的材料，返回 { problems, stats }。 */
export function evaluate({ links, pageTextOf, pageExists, minLinks }) {
  const problems = [];
  let staticCount = 0;
  let dynamicSkipped = 0;
  let keysChecked = 0;

  for (const link of links) {
    const { path, keys, dynamicPath, dynamicQuery } = link.parsed;
    if (dynamicPath) {
      dynamicSkipped++;
      continue;
    }
    staticCount++;
    if (!path.startsWith('/pages/')) {
      problems.push(`R1 路径形态异常（应以 /pages/ 开头）：${link.file} -> ${path}`);
      continue;
    }
    if (!pageExists(path)) {
      problems.push(`R1 悬空深链：${link.file} -> ${path}（目标页不存在）`);
      continue;
    }
    if (dynamicQuery || keys.length === 0) continue;
    const pageText = pageTextOf(path);
    for (const key of keys) {
      keysChecked++;
      if (!pageConsumes(pageText, key)) {
        problems.push(`R2 死参数：${link.file} -> ${path}?${key}=…（目标页未消费该键）`);
      }
    }
  }

  if (staticCount < minLinks) {
    problems.push(
      `R3 锚点：只解析出 ${staticCount} 条静态深链（< 下限 ${minLinks}）—— 正则或扫描范围可能已失效`
    );
  }
  return { problems, stats: { staticCount, dynamicSkipped, keysChecked } };
}

function main() {
  const links = [];
  let navCalls = 0;
  for (const f of collectSources(SRC)) {
    const text = readFileSync(f, 'utf8');
    const rel = relative(root, f).replace(/\\/g, '/');
    navCalls += (text.match(/uni\.(?:navigateTo|redirectTo|reLaunch)\s*\(/g) || []).length;
    for (const raw of extractNavUrls(text)) {
      links.push({ file: rel, raw, parsed: parseUrl(raw) });
    }
  }
  // 非字面量 url（`url: raw` 变量、动态拼接）压根进不了 links —— 必须如实计数，
  // 否则输出「0 条动态跳过」会让人误读成全覆盖。
  const nonLiteral = Math.max(0, navCalls - links.length);

  const pageFile = (path) => join(SRC, `${path}.vue`);
  const result = evaluate({
    links,
    pageTextOf: (path) => readFileSync(pageFile(path), 'utf8'),
    pageExists: (path) => existsSync(pageFile(path)),
    minLinks: MIN_STATIC_LINKS
  });

  if (result.problems.length) {
    console.error(`${TAG} FAIL:\n  ${result.problems.join('\n  ')}\n`);
    process.exit(1);
  }
  const s = result.stats;
  console.log(
    `${TAG} OK：${s.staticCount} 条静态深链全部可达、${s.keysChecked} 个 query 键均被目标页消费` +
      `（未覆盖：${nonLiteral} 处非字面量 url 调用 + ${s.dynamicSkipped} 条路径含 \${} 的深链，静态判不了）`
  );
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  main();
}
