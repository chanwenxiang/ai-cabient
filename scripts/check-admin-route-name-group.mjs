#!/usr/bin/env node
/**
 * 门禁：admin 路由（bizChildren 内的组件页）必须声明 name，且 meta.group ∈ NAV_GROUPS。
 *
 * 🔴 为什么（2026-12-01，补 `settlement-payees` 路由时发现）：
 *   `fd9022bb` 引入 `/settlement-payees` 时只写了 `meta.title`，缺 `name` 与 `meta.group`。
 *   两处都有兜底，所以**没有报错、没有人发现**：
 *     - 缺 name：keep-alive 的 cache key 退化为 path（AdminLayout 的 `name || path`），
 *       页签 key 也走 path ⇒ 页面行为正常，只是 `router.push({ name })` 不可用；
 *     - 缺 meta.group：面包屑优先 `findNavByPath`，该页已在 `menu.ts` 登记「财务商户」
 *       ⇒ 只有未登记时才回退 `meta.group`。
 *   正是「有兜底 ⇒ 不报错 ⇒ 一直漏」的形态。兜底是好设计，但**不能替代声明**：
 *   只要下一个消费点依赖 `name` / `meta.group`，就会踩空，而那时故障点离遗漏点很远。
 *
 * 判据（判结构，不判文案）：
 *   1. bizChildren 内每条**组件**路由（有 component 而非 redirect）必须有 name；
 *   2. name 全局唯一（重名会让 `router.push({ name })` 行为不确定，且 vue-router 只告警不报错）；
 *   3. meta.group 必须存在，且属于 `menu.ts` 的 NAV_GROUPS —— 分组真值**从 menu.ts 解析**，
 *      不在这里复制一份字面量（复制的那份会漂，与铁律「跨语言口径自动对齐」同源）。
 *
 * 扫面边界（刻意不扩大，避免误伤）：
 *   只扫 `bizChildren`（AdminLayout 内的业务页）。layout 外的 `/login`、`/print`、
 *   `/big-screen` 不在此列：`/login` 是公开页、无分组语义；`/print` 与 `/big-screen`
 *   是全屏独立页，本门禁的「侧栏分组」判据对它们不成立。
 *   `not-found` 通配页同样不在 bizChildren 的组件集合里被要求 group。
 *
 * fail-closed：
 *   - 解析到的组件路由数 < MIN_COMPONENT_ROUTES（当前实测 81）视为解析器失效，直接判红
 *     ——「什么都没解析到」必须红，否则改名/改写法就能让门禁静默失效；
 *   - NAV_GROUPS 解析出的分组数 < 3 同样判红。
 *
 * 剥注释用**等长空格**替换（不删字符），保证报错里的行号与源文件一致。
 *
 *   node scripts/check-admin-route-name-group.mjs
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = process.cwd();
const ROUTER_TS = 'clients/admin-vue/src/router/index.ts';
const MENU_TS = 'clients/admin-vue/src/config/menu.ts';
const MIN_COMPONENT_ROUTES = 70;
const MIN_NAV_GROUPS = 3;

/** 行注释替换为等长空格：保住列位置与行号，且注释里的 `path: '/x'` 不会被计入 */
function maskLineComments(src) {
  return src
    .split(/\r?\n/)
    .map((line) => {
      const i = line.indexOf('//');
      return i < 0 ? line : line.slice(0, i) + ' '.repeat(line.length - i);
    })
    .join('\n');
}

/** 从 menu.ts 解析 NAV_GROUPS 真值 */
export function parseNavGroups(menuSource) {
  const masked = maskLineComments(menuSource);
  const start = masked.indexOf('export const NAV_GROUPS');
  if (start < 0) return [];
  const end = masked.indexOf('] as const', start);
  const body = masked.slice(start, end < 0 ? undefined : end);
  return [...body.matchAll(/'([^']+)'/g)].map((m) => m[1]).filter(Boolean);
}

/**
 * 核心判据（纯函数，供 sibling .test.mjs 直接调用 —— 测试与生产用同一份实现）。
 * @param {string} routerSource  router/index.ts 原文
 * @param {string[]} navGroups   menu.ts 的 NAV_GROUPS 真值
 */
export function analyzeRoutes(routerSource, navGroups) {
  const masked = maskLineComments(routerSource);
  const start = masked.indexOf('const bizChildren');
  const end = masked.indexOf('const router = createRouter');
  if (start < 0 || end < 0 || end <= start) {
    return {
      total: 0,
      problems: ['解析锚点缺失（bizChildren / createRouter 未找到）—— 门禁无法生效，判红以防假绿']
    };
  }
  const body = masked.slice(start, end);
  const groupSet = new Set(navGroups);
  const offsets = [...body.matchAll(/path: '/g)].map((m) => m.index);

  const problems = [];
  const seen = new Map(); // name -> path[]
  let total = 0;

  for (let i = 0; i < offsets.length; i++) {
    const seg = body.slice(offsets[i], offsets[i + 1] ?? body.length);
    if (!/component:/.test(seg)) continue; // redirect 不算页
    total++;
    const p = (seg.match(/path: '([^']*)'/) || [])[1] ?? '(未知)';
    const name = (seg.match(/\bname: '([^']*)'/) || [])[1];
    const group = (seg.match(/\bgroup: '([^']*)'/) || [])[1];

    if (!name) {
      problems.push(
        `/${p}: 缺 name —— keep-alive 的 cache key 会退化为 path、router.push({ name }) 不可用`
      );
    } else {
      if (!seen.has(name)) seen.set(name, []);
      seen.get(name).push(`/${p}`);
    }

    if (!group) {
      problems.push(
        `/${p}: 缺 meta.group —— 面包屑只有「menu.ts 未登记」时才回退它，缺了不报错，` +
          '下一个依赖它的消费点会踩空'
      );
    } else if (!groupSet.has(group)) {
      problems.push(
        `/${p}: meta.group='${group}' 不在 NAV_GROUPS 里（合法值：${navGroups.join(' / ')}）`
      );
    }
  }

  for (const [name, paths] of seen) {
    if (paths.length > 1) {
      problems.push(
        `name '${name}' 重复（${paths.join(', ')}）—— router.push({ name }) 行为不确定`
      );
    }
  }

  if (total < MIN_COMPONENT_ROUTES) {
    problems.push(
      `只解析到 ${total} 条组件路由（期望 ≥${MIN_COMPONENT_ROUTES}）—— 解析器可能失效，判红以防假绿`
    );
  }

  return { total, problems };
}

function main() {
  const routerPath = path.join(ROOT, ROUTER_TS);
  const menuPath = path.join(ROOT, MENU_TS);
  for (const f of [routerPath, menuPath]) {
    if (!fs.existsSync(f)) {
      console.error(`[check-admin-route-name-group] FAIL: 找不到 ${path.relative(ROOT, f)}`);
      process.exit(1);
    }
  }

  const navGroups = parseNavGroups(fs.readFileSync(menuPath, 'utf8'));
  if (navGroups.length < MIN_NAV_GROUPS) {
    console.error(
      `[check-admin-route-name-group] FAIL: 从 ${MENU_TS} 只解析到 ${navGroups.length} 个 NAV_GROUPS` +
        `（期望 ≥${MIN_NAV_GROUPS}）—— 解析器失效，判红以防假绿`
    );
    process.exit(1);
  }

  const { total, problems } = analyzeRoutes(fs.readFileSync(routerPath, 'utf8'), navGroups);
  if (problems.length) {
    console.error('[check-admin-route-name-group] FAILED:');
    for (const p of problems) console.error(' -', p);
    console.error(
      `\n  修复：给路由补 name（与 path 同名即可）与 meta.group（取自 ${MENU_TS} 的 NAV_GROUPS）。`
    );
    process.exit(1);
  }

  console.log(
    `[check-admin-route-name-group] OK（组件路由 ${total} 条均有唯一 name 且 meta.group ∈ NAV_GROUPS；分组 ${navGroups.length} 个）`
  );
}

if (
  process.argv[1] &&
  path.resolve(process.argv[1]) === path.resolve(fileURLToPath(import.meta.url))
) {
  main();
}
