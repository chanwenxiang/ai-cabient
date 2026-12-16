#!/usr/bin/env node
/**
 * 门禁：admin-vue CSV 导入必须逐行隔离 + 失败明细回显 + 视图页显式 importPerm。
 *
 * 背景（2026-12-15 审查）：
 *   ① 仓储/供应商导入原先一行抛错整批中断，且失败无汇总 ⇒ 现在 onImportRows 必须
 *      逐行 try/catch 汇总 { ok, failed, errors }（useListCsv 会弹出失败明细）；
 *   ② CrudTable 的 csv 选项原先允许漏传 importPerm，导入按钮会按菜单码放行 ⇒
 *      视图页定义 onImportRows 时必须显式写 importPerm。
 *
 * 存量未做逐行隔离的旧导入页进 LEGACY_ALLOWLIST（棘轮：只减不增）。
 *
 *   node scripts/check-admin-csv-import-isolation.mjs
 */
import { readFileSync, readdirSync, existsSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-admin-csv-import-isolation]';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const ADMIN_SRC = 'clients/admin-vue/src';

/** 存量旧导入页：整批抛错语义尚未改造，明确豁免；新增页面不得再进此表。 */
const LEGACY_ALLOWLIST = {
  'views/announcements/AnnouncementsView.vue': '存量单批导入（后端逐行校验），未接部分失败明细',
  'views/promotions/PromotionsView.vue': '存量单批导入，未接部分失败明细',
  'views/skus/SkuListView.vue': '存量单批导入，未接部分失败明细',
  'views/promotions/CouponsView.vue':
    '存量单批导入：范围不可识别行车有 rejected 汇总，但 API 失败仍整批中断'
};

function stripComments(src) {
  return src.replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/(^|[^:])\/\/[^\n]*/g, '$1');
}

/** 抽取 onImportRows 的函数体（支持 `onImportRows: async (rows) => { ... }`）。 */
export function extractImportBody(src) {
  const clean = stripComments(src);
  const m = /onImportRows\s*:/.exec(clean);
  if (!m) return null;
  const arrow = /onImportRows\s*:\s*(?:async\s*)?(?:\([^)]*\)|\w+)\s*=>\s*\{/.exec(clean);
  if (!arrow) {
    // 兜底：函数引用写法（onImportRows: importRows），取到语句分号前
    const semi = clean.indexOf(';', m.index);
    return clean.slice(m.index, semi < 0 ? m.index + 400 : semi);
  }
  const open = clean.indexOf('{', arrow.index + arrow[0].length - 1);
  let depth = 0;
  for (let i = open; i < clean.length; i++) {
    if (clean[i] === '{') depth++;
    else if (clean[i] === '}') {
      depth--;
      if (depth === 0) return clean.slice(open + 1, i);
    }
  }
  return null;
}

/**
 * 纯判定：files=[{path, content}]（path 相对 clients/admin-vue/src，正斜杠）
 * @returns {string[]} 问题列表
 */
export function evaluate(files, allowlist = LEGACY_ALLOWLIST) {
  const problems = [];
  for (const f of files) {
    if (!/\bonImportRows\s*:/.test(f.content)) continue;
    const isVueView = f.path.endsWith('.vue');
    if (isVueView && !/\bimportPerm\s*:/.test(f.content)) {
      problems.push(
        `${f.path}: 视图页定义 onImportRows 但没传 importPerm ⇒ CrudTable 导入按钮会按菜单码放行`
      );
    }
    if (allowlist[f.path]) continue;
    const body = extractImportBody(f.content);
    if (!body) {
      problems.push(`${f.path}: 找不到 onImportRows 函数体（解析器漂移）`);
      continue;
    }
    const hasTryCatch = /\btry\s*\{/.test(body) && /\bcatch\s*\(/.test(body);
    const reportsFailures =
      /\berrors\b/.test(body) || /\bfailed\b/.test(body) || /\bfailures\b/.test(body);
    if (!hasTryCatch || !reportsFailures) {
      problems.push(
        `${f.path}: onImportRows 缺少逐行 try/catch 或失败汇总（errors/failed）⇒ ` +
          `单行失败会中断整批且无明细（可返回 { ok, failed, errors }，由 useListCsv 弹窗展示）`
      );
    }
  }
  return problems;
}

function walk(dir, out = []) {
  if (!existsSync(dir)) return out;
  for (const ent of readdirSync(dir, { withFileTypes: true })) {
    const p = join(dir, ent.name);
    if (ent.isDirectory()) {
      if (['node_modules', 'dist'].includes(ent.name)) continue;
      walk(p, out);
    } else if (/\.(vue|ts)$/.test(ent.name)) out.push(p);
  }
  return out;
}

function run() {
  const absRoot = join(ROOT, ADMIN_SRC);
  const files = walk(absRoot)
    .map((abs) => ({
      path: relative(absRoot, abs).replace(/\\/g, '/'),
      content: readFileSync(abs, 'utf8')
    }))
    // components/CrudTable.vue 是配置接口定义本身，不是导入实现
    .filter((f) => !f.path.startsWith('components/'));
  const withImport = files.filter((f) => /\bonImportRows\s*:/.test(f.content));
  if (withImport.length === 0) {
    console.error(`${TAG} FAIL：扫描不到任何 onImportRows 定义（扫描路径/解析器漂移）`);
    process.exit(1);
  }
  const problems = evaluate(files);
  if (problems.length) {
    for (const p of problems) console.error(`${TAG} FAIL ${p}`);
    console.error(`${TAG} 共 ${problems.length} 处 CSV 导入隔离/权限问题`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：${withImport.length} 处 CSV 导入均满足逐行隔离/失败汇总；视图页均显式传 importPerm（存量豁免 ${Object.keys(LEGACY_ALLOWLIST).length} 处）`
  );
}

const invokedDirectly =
  process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1]);
if (invokedDirectly) run();
