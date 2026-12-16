#!/usr/bin/env node
/**
 * 门禁：admin-vue 写操作门闩禁止「菜单可见性兜底」。
 *
 * 背景（2026-12-15 审查）：StockHealthView 行操作门闩曾写成
 * `auth.hasPerm('ops:replenishment:edit') || canAccessPath('/replenishment')`，
 * 只要菜单可见（只读角色）就放出写操作按钮。写门闩只能认写权限码。
 *
 * 判据：`hasPerm(...) || canAccessPath(...)` 或反向并列（未取反）即判红。
 * 注意合法写法 `if (!hasPerm(...) || !canAccessPath(...)) return` 是「两者缺一不可」，
 * 带 `!` 不会命中。
 *
 *   node scripts/check-admin-write-gate-no-menu-fallback.mjs
 */
import { readFileSync, readdirSync, existsSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-admin-write-gate-no-menu-fallback]';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const ADMIN_SRC = 'clients/admin-vue/src';

function stripCommentsAndCollapse(src) {
  return src
    .replace(/<!--[\s\S]*?-->/g, ' ')
    .replace(/\/\*[\s\S]*?\*\//g, ' ')
    .replace(/(^|[^:])\/\/[^\n]*/g, '$1')
    .replace(/\s+/g, ' ');
}

/**
 * 找出「写权限 OR 菜单路径」并列门闩。
 * @param {string} src
 * @returns {string[]} 命中的表达式片段
 */
export function findMenuFallbackGates(src) {
  const clean = stripCommentsAndCollapse(src);
  const hits = [];
  const re1 = /\b(?:auth\.)?hasPerm\s*\([^)]*\)\s*\|\|\s*(?:auth\.)?canAccessPath\s*\(/g;
  const re2 = /\b(?:auth\.)?canAccessPath\s*\([^)]*\)\s*\|\|\s*(?:auth\.)?hasPerm\s*\(/g;
  for (const re of [re1, re2]) {
    for (const m of clean.matchAll(re)) {
      const from = Math.max(0, m.index - 25);
      hits.push(clean.slice(from, m.index + m[0].length + 35).trim());
    }
  }
  return hits;
}

function walk(dir, out = []) {
  if (!existsSync(dir)) return out;
  for (const ent of readdirSync(dir, { withFileTypes: true })) {
    const p = join(dir, ent.name);
    if (ent.isDirectory()) {
      if (['node_modules', 'dist'].includes(ent.name)) continue;
      walk(p, out);
    } else if (/\.(vue|ts|tsx)$/.test(ent.name)) out.push(p);
  }
  return out;
}

function run() {
  const files = walk(join(ROOT, ADMIN_SRC));
  const problems = [];
  let scanned = 0;
  for (const f of files) {
    const src = readFileSync(f, 'utf8');
    if (!src.includes('hasPerm') || !src.includes('canAccessPath')) continue;
    scanned++;
    const hits = findMenuFallbackGates(src);
    if (hits.length) {
      problems.push(`${relative(ROOT, f)}: ${hits.join(' | ')}`);
    }
  }
  if (problems.length) {
    console.error(
      `${TAG} FAIL：发现写操作门闩用菜单可见性 canAccessPath 兜底（写操作只能认写权限码）：`
    );
    for (const p of problems) console.error(`  ✗ ${p}`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：扫描 ${files.length} 个前端文件（含 hasPerm+canAccessPath 的 ${scanned} 个），无菜单可见性兜底写门闩`
  );
}

const invokedDirectly =
  process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1]);
if (invokedDirectly) run();
