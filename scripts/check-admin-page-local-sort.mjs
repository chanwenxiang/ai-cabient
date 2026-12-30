#!/usr/bin/env node
/**
 * 门禁：admin 列表取数（`fetchPage`）里禁止对「本页行」做客户端 `.sort(`。
 *
 * 缺陷类（2026-12-29 实锤）：服务端分页只回当前页，fetchPage 里再对本页行
 * 本地排序，页面呈现的是「假顺序」——翻页后顺序跳变、升降序切换只重排
 * 本页，用户以为在看全局排序。与 check-list-filter-server-side 的本页
 * `.filter(` 是同族（跨页漏数据 vs 跨页假顺序），那条门禁只判 filter，
 * sort 一直是盲区。正确形态：排序参数（sortProp/sortDir）透传后端，
 * 由 SQL 全局排序后再分页（useCrudTable 的 mode:'server'）。
 *
 * 判据（纯静态、零白名单）：
 *   1. 扫 clients/admin-vue/src/views 下全部 .vue 里
 *      `fetchPage: async (…) => { … }` 方法体（注释/字符串先掩码，
 *      注释里写 .sort( 不误报）；
 *   2. 方法体内对本页行集合调 `.sort(` / `.toSorted(` ⇒ 红。行集合认：
 *      items / rows / list（含 .value）、data.items / data.rows / data.list、
 *      上述的展开拷贝 `[...rows].sort(`、以及块内由 data.items 等赋值的
 *      局部变量（const pageRows = data.items 后 pageRows.sort(）；
 *   3. 锚点：views 文件数 / 解析到的 fetchPage 数低于下限 ⇒ 红
 *      （解析器退化时「零命中」是假绿；fetchPage 下限与
 *      check-list-filter-server-side 同口径）。
 *
 * 不判（明确边界，避免误伤合法形态）：
 *   - useCrudTable 的 `sort: { mode: 'local', pinned }` 配置——那是设计内
 *     的页内主键排序/置顶分组，存量清单需先盘点再棘轮，不在本门禁内；
 *   - fetchPage 之外对全量集合的排序（下拉选项、大屏 Top-N、图表序列）；
 *   - fetchPage 内对非行集合（选项/字典/分组键）的排序。
 *
 *   node scripts/check-admin-page-local-sort.mjs
 */
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-admin-page-local-sort]';
const VIEWS_DIR = 'clients/admin-vue/src/views';
// 2026-12-29 实测：views 下 89 个 .vue；fetchPage 下限与
// check-list-filter-server-side 的 MIN_FETCH_PAGE 同口径。
export const MIN_VIEW_FILES = 50;
export const MIN_FETCH_PAGE = 15;
const ROW_VARS = ['items', 'rows', 'list', 'content', 'records'];

/**
 * 掩码注释与字符串/模板串为等长空格（保留换行与行号），判据只认代码。
 * 模板串的 ${…} 表达式一并掩掉——取数里在模板表达式中排序行集合
 * 不是已知形态，宁可漏判也不让路径模板里的字面量误报。
 */
export function maskCommentsAndStrings(rawSource) {
  const src = String(rawSource)
    .replace(/^\uFEFF/, '')
    .replace(/\r\n?/g, '\n');
  const out = [...src];
  const blank = (from, to) => {
    for (let k = from; k < to && k < out.length; k++) if (out[k] !== '\n') out[k] = ' ';
  };
  let i = 0;
  while (i < src.length) {
    const c = src[i];
    if (src.startsWith('//', i)) {
      const end = src.indexOf('\n', i);
      blank(i, end === -1 ? src.length : end);
      i = end === -1 ? src.length : end;
    } else if (src.startsWith('/*', i)) {
      const end = src.indexOf('*/', i + 2);
      const stop = end === -1 ? src.length : end + 2;
      blank(i, stop);
      i = stop;
    } else if (c === "'" || c === '"') {
      let j = i + 1;
      while (j < src.length && src[j] !== c && src[j] !== '\n') {
        if (src[j] === '\\') j++;
        j++;
      }
      blank(i, Math.min(j + 1, src.length));
      i = j + 1;
    } else if (c === '`') {
      let j = i + 1;
      let depth = 0;
      while (j < src.length) {
        if (src[j] === '\\') j += 2;
        else if (depth === 0 && src[j] === '`') {
          j++;
          break;
        } else if (src.startsWith('${', j)) {
          depth++;
          j += 2;
        } else if (depth > 0 && src[j] === '}') {
          depth--;
          j++;
        } else j++;
      }
      blank(i, j);
      i = j;
    } else i++;
  }
  return out.join('');
}

/** 从 `fetchPage:` 起截取方法体（与 check-list-filter-server-side 同口径）。 */
export function extractFetchPageBlocks(maskedSource) {
  const blocks = [];
  // 箭头形态 fetchPage: async (…) => { 与方法简写 async fetchPage(…) { 都认
  const re = /(?:fetchPage\s*:\s*async\s*\([^)]*\)\s*=>|async\s+fetchPage\s*\([^)]*\))\s*\{/g;
  let m;
  while ((m = re.exec(maskedSource))) {
    const start = m.index + m[0].length - 1; // 指向 '{'
    let depth = 0;
    let i = start;
    for (; i < maskedSource.length; i++) {
      const ch = maskedSource[i];
      if (ch === '{') depth++;
      else if (ch === '}') {
        depth--;
        if (depth === 0) break;
      }
    }
    blocks.push({
      start,
      end: Math.min(i + 1, maskedSource.length),
      body: maskedSource.slice(start, i + 1)
    });
  }
  return blocks;
}

/** 找出块内对本页行的本地排序；返回 [{ offset, receiver }]（offset 相对块首）。 */
export function findLocalRowSorts(body) {
  // 块内由服务端行集合赋值的局部变量也算行集合：
  // const pageRows = data.items / let xs = [...data.rows] / const ys = rows
  const rowVars = new Set(ROW_VARS);
  const assignRe =
    /\b(?:const|let|var)\s+([A-Za-z_$][\w$]*)\s*=\s*(?:\[\s*\.\.\.\s*)?(?:data\s*\.\s*)?(items|rows|list|content|records)\b/g;
  let am;
  while ((am = assignRe.exec(body))) rowVars.add(am[1]);

  const names = [...rowVars].join('|');
  const patterns = [
    // items.sort( / rows.value.toSorted( / data.items.sort(
    new RegExp(
      `(?:^|[^\\w$.])((?:data\\s*\\.\\s*)?(?:${names})(?:\\s*\\.\\s*value)?)\\s*\\.\\s*(?:sort|toSorted)\\s*\\(`,
      'g'
    ),
    // [...rows].sort( / [...data.items].toSorted(
    new RegExp(
      `\\[\\s*\\.\\.\\.\\s*((?:data\\s*\\.\\s*)?(?:${names})(?:\\s*\\.\\s*value)?)\\s*\\]\\s*\\.\\s*(?:sort|toSorted)\\s*\\(`,
      'g'
    ),
    // rows.slice().sort( / items.filter(...).sort( —— 链式调用后仍是本页子集
    new RegExp(
      `(?:^|[^\\w$.])((?:data\\s*\\.\\s*)?(?:${names})(?:\\s*\\.\\s*value)?)\\s*\\.\\s*(?:slice|filter|map)\\s*\\((?:[^()]|\\([^()]*\\))*\\)\\s*\\.\\s*(?:sort|toSorted)\\s*\\(`,
      'g'
    )
  ];
  patterns.push(
    // _.sortBy(data.items) / sortBy(rows) / orderBy(items) —— 工具函数本地排序同罪
    new RegExp(
      `(?:^|[^\\w$.])(?:_\\s*\\.\\s*)?(?:sortBy|orderBy)\\s*\\(\\s*((?:data\\s*\\.\\s*)?(?:${names})(?:\\s*\\.\\s*value)?)\\b`,
      'g'
    )
  );
  const hits = [];
  const seenAt = new Set();
  for (const re of patterns) {
    let m;
    while ((m = re.exec(body))) {
      const offset = m.index + m[0].indexOf(m[1]);
      if (seenAt.has(offset)) continue;
      seenAt.add(offset);
      hits.push({ offset, receiver: m[1].replace(/\s+/g, '') });
    }
  }
  return hits.sort((a, b) => a.offset - b.offset);
}

/**
 * 纯判定：files 为 { 相对路径: 文本 }。
 * opts 可下调锚点（仅供夹具单测）；默认锚点即真实仓面 fail-closed 下限。
 */
export function evaluateLocalSorts(files, opts = {}) {
  const minFiles = opts.minFiles ?? MIN_VIEW_FILES;
  const minFetchPage = opts.minFetchPage ?? MIN_FETCH_PAGE;
  const problems = [];
  let fetchPages = 0;
  let sorts = 0;
  for (const rel of Object.keys(files).sort()) {
    const masked = maskCommentsAndStrings(files[rel]);
    for (const block of extractFetchPageBlocks(masked)) {
      fetchPages++;
      for (const hit of findLocalRowSorts(block.body)) {
        sorts++;
        const line = masked.slice(0, block.start + hit.offset).split('\n').length;
        problems.push(
          `${rel}:${line} fetchPage 内对本页行 ${hit.receiver} 本地排序：服务端分页下这是假顺序（翻页跳变、升降序只重排本页），排序须透传后端全局排序后再分页`
        );
      }
    }
  }
  const fileCount = Object.keys(files).length;
  if (fileCount < minFiles) {
    problems.push(`只扫到 ${fileCount} 个 views .vue（< ${minFiles}）——扫描面缩水，零命中是假绿`);
  }
  if (fetchPages < minFetchPage) {
    problems.push(
      `只解析到 ${fetchPages} 个 fetchPage（< ${minFetchPage}）——解析器退化或取数形态变了，零命中不可信`
    );
  }
  return { problems, stats: { files: fileCount, fetchPages, sorts } };
}

function walk(dir, out = []) {
  for (const name of readdirSync(dir).sort()) {
    const full = join(dir, name);
    if (statSync(full).isDirectory()) walk(full, out);
    else if (name.endsWith('.vue')) out.push(full);
  }
  return out;
}

function main() {
  const abs = join(ROOT, VIEWS_DIR);
  if (!existsSync(abs)) {
    console.error(`${TAG} FAIL: 扫描目录不存在 ${VIEWS_DIR}——路径改错时不能静默绿`);
    process.exit(1);
  }
  const files = {};
  for (const full of walk(abs)) {
    files[relative(ROOT, full).replace(/\\/g, '/')] = readFileSync(full, 'utf8');
  }
  const { problems, stats } = evaluateLocalSorts(files);
  if (problems.length) {
    console.error(`${TAG} FAIL:\n  - ${problems.join('\n  - ')}`);
    console.error(
      "修法：sortProp/sortDir 进 query 由后端排序（useCrudTable mode:'server'），不要在 fetchPage 里排本页。"
    );
    process.exit(1);
  }
  console.log(
    `${TAG} OK：${stats.files} 个 views / ${stats.fetchPages} 个 fetchPage，零本页本地排序`
  );
}

if (import.meta.url === pathToFileURL(process.argv[1] || '').href) main();
