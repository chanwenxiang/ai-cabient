#!/usr/bin/env node
/**
 * 门禁：新增的 `CREATE UNIQUE INDEX` 里，**可空列**必须被 `COALESCE(...)` 归一，
 * 或被部分索引的 `WHERE ... IS NOT NULL` 排除。否则 PostgreSQL 唯一索引里 NULL ≠ NULL，
 * 该列为 NULL 的行**完全不参与防重**——索引看起来建好了，实际对主流路径不生效。
 *
 * 防的是 MA-625 / MA-626：
 *   · V552 `uk_wh_movement_ref_business (ref_type, ref_id, bin_id, sku_id, batch_no, movement_type)
 *     WHERE ref_id IS NOT NULL`：bin_id 可空且既无 COALESCE 也不在 WHERE 里，采购收货/出库/盘点
 *     这些 bin_id 为 NULL 的主流路径上索引完全不生效；
 *   · V556 `ux_stocktake_line_stk_sku_batch_bin` 含可空 bin_id ⇒ 未分配货位的行没有防重。
 *   修法：V565 改成只对 `idempotency_key` 非空生效的部分索引；V566 用 `COALESCE(bin_id,-1)`。
 *
 * 判红条件（扫描面 = 相对基线 `origin/dev` 的**新增/改动**迁移文件里的 CREATE UNIQUE INDEX）：
 *   对索引列清单里的每一列：
 *     ① 该列在该表的建表/改表迁移里**可空**（CREATE TABLE 定义里没有 NOT NULL / PRIMARY KEY /
 *        SERIAL / IDENTITY，或 ALTER TABLE ... ADD COLUMN 没带 NOT NULL；ALTER COLUMN
 *        SET|DROP NOT NULL 也算证据；同表多份定义以最新为准）；
 *     ② 且该列在索引表达式里**既没有** `COALESCE(...)` 包裹，**也不在**部分索引的
 *        `WHERE ... IS NOT NULL` 条件里；
 *   ⇒ 红。可空性**查不到证据**（找不到该表/该列的定义）⇒ 同样红（fail-closed），
 *     提示「无法判定可空性，请登记豁免或补证据」。
 *   索引语句解析失败（括号不配平等）⇒ 红（fail-closed）。
 *
 * 豁免：`scripts/unique-index-exemptions.json`，键 = `<迁移文件名>::<索引名>`，值必须带非空 `why`；
 *   条目必须仍存在（文件不在 / 索引已不在该文件里 = 条目漂移 ⇒ 红），防止豁免变成永久遮羞布。
 *
 * 取数：基线默认 `origin/dev`（可用 UNIQUE_INDEX_BASE_REF 覆盖）；基线取不到、git 任一条腿失败、
 * 迁移目录扫空、变更文件读不到、豁免文件读不到/解析失败 —— 一律红，绝不静默放行。
 * 自检用：UNIQUE_INDEX_SCAN_FILES=V563__x.sql,V566__y.sql 把指定迁移**整份当新增**扫一遍
 * （判据一字不改，只换「哪些文件算新增」），用来验判据对某批迁移的判定。
 *
 * 已知盲区（诚实记账）：本门禁吃「相对基线的新增/改动文件」。CI 的 push 事件里 `origin/dev`
 *   往往已含本次推送 ⇒ 变更集为空、本门禁恒真；真正的咬合点是**推送前预检**。
 *
 * 负向验证：`node scripts/check-unique-index-nullable.test.mjs`
 *
 *   node scripts/check-unique-index-nullable.mjs
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { gitAsync } from './lib/async-spawn.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-unique-index-nullable]';
const MIGRATION_DIR = 'services/trade-service/src/main/resources/db/migration';
const EXEMPTION_FILE = 'scripts/unique-index-exemptions.json';
const VERSIONED = /^V([\d._]+)__.+\.sql$/i;

/** 表达式里不该当列名的词（SQL 关键字 / 常见类型名）。 */
const KEYWORDS = new Set([
  'AND',
  'OR',
  'NOT',
  'NULL',
  'IS',
  'TRUE',
  'FALSE',
  'CASE',
  'WHEN',
  'THEN',
  'ELSE',
  'END',
  'CAST',
  'AS',
  'ASC',
  'DESC',
  'NULLS',
  'FIRST',
  'LAST',
  'COLLATE',
  'USING',
  'WHERE',
  'COALESCE',
  'NULLIF',
  'GREATEST',
  'LEAST',
  'LOWER',
  'UPPER',
  'TEXT',
  'VARCHAR',
  'CHAR',
  'INT',
  'INTEGER',
  'BIGINT',
  'SMALLINT',
  'BOOLEAN',
  'NUMERIC',
  'DECIMAL',
  'DATE',
  'TIMESTAMP',
  'TIMESTAMPTZ',
  'JSON',
  'JSONB',
  'UUID',
  'ON',
  'CONFLICT',
  'DO',
  'NOTHING'
]);

const unquote = (s) => (s.startsWith('"') && s.endsWith('"') ? s.slice(1, -1) : s);
const escapeRe = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** 跳过单引号字符串（'' 为转义），返回闭引号下标。 */
function skipString(src, i) {
  let j = i + 1;
  while (j < src.length) {
    if (src[j] === "'") {
      if (src[j + 1] === "'") {
        j += 2;
        continue;
      }
      return j;
    }
    j++;
  }
  return src.length;
}

/** 去注释（`--` 行注释 + 块注释）；字符串字面量整体保留，避免把字面量里的 `--` 当注释。 */
export function stripSqlComments(sql) {
  let out = '';
  let i = 0;
  while (i < sql.length) {
    const c = sql[i];
    const n = sql[i + 1];
    if (c === "'") {
      const end = skipString(sql, i);
      out += sql.slice(i, end + 1);
      i = end + 1;
      continue;
    }
    if (c === '-' && n === '-') {
      while (i < sql.length && sql[i] !== '\n') i++;
      continue;
    }
    if (c === '/' && n === '*') {
      const end = sql.indexOf('*/', i + 2);
      i = end === -1 ? sql.length : end + 2;
      out += ' ';
      continue;
    }
    out += c;
    i++;
  }
  return out;
}

/** 从 openIdx（必须是 `(`）起找配平的 `)`，返回其下标；不配平返回 -1。 */
function matchParen(src, openIdx) {
  let depth = 0;
  for (let i = openIdx; i < src.length; i++) {
    const c = src[i];
    if (c === "'") {
      i = skipString(src, i);
      continue;
    }
    if (c === '"') {
      const j = src.indexOf('"', i + 1);
      i = j === -1 ? src.length : j;
      continue;
    }
    if (c === '(') depth++;
    else if (c === ')') {
      depth--;
      if (depth === 0) return i;
    }
  }
  return -1;
}

/** 按**顶层**逗号切分（认括号与引号）。 */
function splitTopLevel(text) {
  const parts = [];
  let depth = 0;
  let cur = '';
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (c === "'") {
      const end = skipString(text, i);
      cur += text.slice(i, end + 1);
      i = end;
      continue;
    }
    if (c === '"') {
      const j = text.indexOf('"', i + 1);
      const end = j === -1 ? text.length - 1 : j;
      cur += text.slice(i, end + 1);
      i = end;
      continue;
    }
    if (c === '(') depth++;
    else if (c === ')') depth--;
    if (c === ',' && depth === 0) {
      parts.push(cur);
      cur = '';
      continue;
    }
    cur += c;
  }
  if (cur.trim()) parts.push(cur);
  return parts;
}

/** 去掉所有括号组（连同内容），只留外层文本——用于判 NOT NULL 时不被 CHECK(...) 里的 `IS NOT NULL` 骗到。 */
function stripParens(text) {
  let out = '';
  let depth = 0;
  for (let i = 0; i < text.length; i++) {
    const c = text[i];
    if (c === "'") {
      const end = skipString(text, i);
      if (depth === 0) out += text.slice(i, end + 1);
      i = end;
      continue;
    }
    if (c === '(') {
      depth++;
      continue;
    }
    if (c === ')') {
      if (depth > 0) depth--;
      continue;
    }
    if (depth === 0) out += c;
  }
  return out;
}

function skipWs(src, cur) {
  while (cur.i < src.length && /\s/.test(src[cur.i])) cur.i++;
}

function readToken(src, cur) {
  skipWs(src, cur);
  const m = /^("(?:[^"]+)"|[A-Za-z_][\w$]*)/.exec(src.slice(cur.i));
  if (!m) return null;
  cur.i += m[0].length;
  return m[1];
}

function peekToken(src, cur) {
  const save = cur.i;
  const t = readToken(src, cur);
  cur.i = save;
  return t;
}

/** 读（可能带 schema 限定/引号的）名字，取最后一段。 */
function readQualified(src, cur) {
  let t = readToken(src, cur);
  if (!t) return null;
  for (;;) {
    const save = cur.i;
    skipWs(src, cur);
    if (src[cur.i] === '.') {
      cur.i++;
      const next = readToken(src, cur);
      if (!next) return null;
      t = next;
      continue;
    }
    cur.i = save;
    break;
  }
  return t;
}

/** 找下一个顶层分号（认括号与引号）；找不到返回 src.length。 */
function findStatementEnd(src, from) {
  let depth = 0;
  for (let i = from; i < src.length; i++) {
    const c = src[i];
    if (c === "'") {
      i = skipString(src, i);
      continue;
    }
    if (c === '"') {
      const j = src.indexOf('"', i + 1);
      i = j === -1 ? src.length : j;
      continue;
    }
    if (c === '(') depth++;
    else if (c === ')') depth--;
    else if (c === ';' && depth === 0) return i;
  }
  return src.length;
}

/** 列定义是否「不可空」。 */
function isNotNullDef(rest) {
  const outside = stripParens(rest);
  return (
    /\bNOT\s+NULL\b/i.test(outside) ||
    /\bPRIMARY\s+KEY\b/i.test(outside) ||
    /^\s*(?:SMALL|BIG)?SERIAL\b/i.test(outside) ||
    /\bGENERATED\b[\s\S]*\bAS\s+IDENTITY\b/i.test(outside)
  );
}

/**
 * 从一个索引元素（列或表达式）里抽出**列引用**，并标记它是否被 COALESCE(...) 包裹。
 * @returns {{column:string, coalesced:boolean}[]}
 */
export function extractIndexRefs(element) {
  let text = String(element || '');
  text = text.replace(/'(?:[^']|'')*'/g, "''"); // 字符串字面量
  text = text.replace(/::\s*[A-Za-z_][\w$]*(?:\s*\([^)]*\))?/g, ' '); // 类型转换
  text = text.replace(/\s+COLLATE\s+(?:"[^"]+"|[A-Za-z_][\w$]*)/gi, ' ');
  text = text.replace(/\s+NULLS\s+(?:FIRST|LAST)\b/gi, ' ');
  text = text.replace(/\s+(?:ASC|DESC)\b/gi, ' ');

  const spans = [];
  const cre = /\bCOALESCE\s*\(/gi;
  let cm;
  while ((cm = cre.exec(text))) {
    const open = cm.index + cm[0].length - 1;
    const end = matchParen(text, open);
    spans.push([cm.index, end === -1 ? text.length : end]);
  }

  const refs = [];
  const tre = /"[^"]+"|[A-Za-z_][\w$]*/g;
  let tm;
  let prev = '';
  while ((tm = tre.exec(text))) {
    const token = tm[0];
    const start = tm.index;
    const end = start + token.length;
    const after = /^\s*(.)/.exec(text.slice(end))?.[1] ?? '';
    if (after === '.' || after === '(') {
      prev = token; // 限定名前缀 / 函数名
      continue;
    }
    if (token[0] !== '"' && KEYWORDS.has(token.toUpperCase())) {
      prev = token;
      continue;
    }
    if (prev.toUpperCase() === 'AS') {
      prev = token; // CAST(x AS type)
      continue;
    }
    const coalesced = spans.some(([s, e]) => start >= s && end <= e);
    refs.push({ column: unquote(token).toLowerCase(), coalesced });
    prev = token;
  }
  return refs;
}

/** 部分索引 WHERE 里 `col IS NOT NULL` 覆盖到的列。 */
export function whereNotNullColumns(where) {
  const cols = [];
  if (!where) return cols;
  const re =
    /("(?:[^"]+)"|[A-Za-z_][\w$]*)(?:\s*\.\s*("(?:[^"]+)"|[A-Za-z_][\w$]*))?\s+IS\s+NOT\s+NULL/gi;
  let m;
  while ((m = re.exec(where))) {
    const name = unquote(m[2] || m[1]).toLowerCase();
    if (!cols.includes(name)) cols.push(name);
  }
  return cols;
}

/**
 * 解析一份 SQL 里的全部 CREATE UNIQUE INDEX。
 * @returns {{file:string,name:string,table:string|null,elements:string[],whereNotNull:string[],unparsable?:boolean,raw?:string}[]}
 */
export function parseUniqueIndexes(sql, file = '') {
  const body = stripSqlComments(sql);
  const out = [];
  const re = /CREATE\s+UNIQUE\s+INDEX\b/gi;
  let m;
  while ((m = re.exec(body))) {
    const cur = { i: m.index + m[0].length };
    const raw = body.slice(m.index, Math.min(body.length, m.index + 200));
    const optional = (kw) => {
      const t = peekToken(body, cur);
      if (t && t.toUpperCase() === kw) {
        readToken(body, cur);
        return true;
      }
      return false;
    };
    optional('CONCURRENTLY');
    if (optional('IF')) {
      const n = readToken(body, cur);
      const e = readToken(body, cur);
      if (!n || n.toUpperCase() !== 'NOT' || !e || e.toUpperCase() !== 'EXISTS') {
        out.push({
          file,
          name: '(未知)',
          table: null,
          elements: [],
          whereNotNull: [],
          unparsable: true,
          raw
        });
        continue;
      }
    }
    const name = readToken(body, cur);
    const on = readToken(body, cur);
    if (!name || !on || on.toUpperCase() !== 'ON') {
      out.push({
        file,
        name: name ? unquote(name) : '(未知)',
        table: null,
        elements: [],
        whereNotNull: [],
        unparsable: true,
        raw
      });
      continue;
    }
    optional('ONLY');
    const table = readQualified(body, cur);
    if (optional('USING')) readToken(body, cur);
    skipWs(body, cur);
    if (!table || body[cur.i] !== '(') {
      out.push({
        file,
        name: unquote(name),
        table: table ? unquote(table).toLowerCase() : null,
        elements: [],
        whereNotNull: [],
        unparsable: true,
        raw
      });
      continue;
    }
    const close = matchParen(body, cur.i);
    if (close === -1) {
      out.push({
        file,
        name: unquote(name),
        table: unquote(table).toLowerCase(),
        elements: [],
        whereNotNull: [],
        unparsable: true,
        raw
      });
      continue;
    }
    const elements = splitTopLevel(body.slice(cur.i + 1, close))
      .map((s) => s.trim())
      .filter(Boolean);
    const tailEnd = findStatementEnd(body, close + 1);
    const tail = body.slice(close + 1, tailEnd);
    const wm = /^\s*WHERE\b([\s\S]*)$/i.exec(tail);
    out.push({
      file,
      name: unquote(name),
      table: unquote(table).toLowerCase(),
      elements,
      whereNotNull: wm ? whereNotNullColumns(wm[1]) : []
    });
    re.lastIndex = tailEnd;
  }
  return out;
}

/** 索引签名：判断「这条索引在基线版本里是否已经存在」。 */
export function indexSignature(idx) {
  if (idx.unparsable) return `unparsable:${idx.name}`;
  return [
    idx.name,
    idx.table,
    idx.elements.map((e) => e.replace(/\s+/g, ' ').trim()).join(','),
    idx.whereNotNull.join(',')
  ].join('|');
}

/**
 * 由迁移时间线（已按版本升序）建「表 → 列 → 可空性」证据表；同表多份定义以最新为准。
 * @param {{name:string, sql:string}[]} files
 * @returns {Map<string, Map<string, {nullable:boolean, source:string}>>}
 */
export function buildColumnEvidence(files) {
  const tables = new Map();
  const put = (table, column, nullable, source) => {
    if (!tables.has(table)) tables.set(table, new Map());
    tables.get(table).set(column, { nullable, source });
  };
  const markNotNull = (table, colsText, source) => {
    for (const part of splitTopLevel(colsText)) {
      const col = unquote(part.trim()).toLowerCase();
      if (col) put(table, col, false, source);
    }
  };

  for (const f of files) {
    const body = stripSqlComments(f.sql);

    const cre = /CREATE\s+TABLE\b/gi;
    let m;
    while ((m = cre.exec(body))) {
      const cur = { i: m.index + m[0].length };
      if (peekToken(body, cur)?.toUpperCase() === 'IF') {
        readToken(body, cur);
        readToken(body, cur);
        readToken(body, cur);
      }
      const tableRaw = readQualified(body, cur);
      if (!tableRaw) continue;
      const table = unquote(tableRaw).toLowerCase();
      skipWs(body, cur);
      if (body[cur.i] !== '(') continue; // CREATE TABLE ... AS SELECT
      const close = matchParen(body, cur.i);
      if (close === -1) continue;
      for (const part of splitTopLevel(body.slice(cur.i + 1, close))) {
        const def = part.trim();
        if (!def) continue;
        if (
          /^(?:CONSTRAINT\b|PRIMARY\s+KEY\b|UNIQUE\b|FOREIGN\s+KEY\b|CHECK\b|EXCLUDE\b|LIKE\b)/i.test(
            def
          )
        ) {
          const pk =
            /^(?:CONSTRAINT\s+(?:"[^"]+"|[A-Za-z_][\w$]*)\s+)?PRIMARY\s+KEY\s*\(([^)]*)\)/i.exec(
              def
            );
          if (pk) markNotNull(table, pk[1], f.name);
          continue;
        }
        const cm = /^("(?:[^"]+)"|[A-Za-z_][\w$]*)\s+([\s\S]*)$/.exec(def);
        if (!cm) continue;
        put(table, unquote(cm[1]).toLowerCase(), !isNotNullDef(cm[2]), f.name);
      }
      cre.lastIndex = close;
    }

    const are = /ALTER\s+TABLE\b/gi;
    while ((m = are.exec(body))) {
      const cur = { i: m.index + m[0].length };
      if (peekToken(body, cur)?.toUpperCase() === 'IF') {
        readToken(body, cur);
        readToken(body, cur);
      }
      if (peekToken(body, cur)?.toUpperCase() === 'ONLY') readToken(body, cur);
      const tableRaw = readQualified(body, cur);
      if (!tableRaw) continue;
      const table = unquote(tableRaw).toLowerCase();
      const end = findStatementEnd(body, cur.i);
      for (const part of splitTopLevel(body.slice(cur.i, end))) {
        const a = part.trim();
        if (!a) continue;
        let am;
        if (
          (am =
            /^ADD\s+(?:CONSTRAINT\s+(?:"[^"]+"|[A-Za-z_][\w$]*)\s+)?PRIMARY\s+KEY\s*\(([^)]*)\)/i.exec(
              a
            ))
        ) {
          markNotNull(table, am[1], f.name);
          continue;
        }
        if (/^ADD\s+(?:CONSTRAINT|UNIQUE|FOREIGN\s+KEY|CHECK|EXCLUDE)\b/i.test(a)) continue;
        if (/^DROP\s+CONSTRAINT\b/i.test(a)) continue;
        if (
          (am =
            /^ADD\s+(?:COLUMN\s+)?(?:IF\s+NOT\s+EXISTS\s+)?("(?:[^"]+)"|[A-Za-z_][\w$]*)\s+([\s\S]*)$/i.exec(
              a
            ))
        ) {
          put(table, unquote(am[1]).toLowerCase(), !isNotNullDef(am[2]), f.name);
          continue;
        }
        if ((am = /^ALTER\s+(?:COLUMN\s+)?("(?:[^"]+)"|[A-Za-z_][\w$]*)\s+([\s\S]*)$/i.exec(a))) {
          if (/^SET\s+NOT\s+NULL\b/i.test(am[2]))
            put(table, unquote(am[1]).toLowerCase(), false, f.name);
          else if (/^DROP\s+NOT\s+NULL\b/i.test(am[2]))
            put(table, unquote(am[1]).toLowerCase(), true, f.name);
          continue;
        }
        if (
          (am = /^DROP\s+(?:COLUMN\s+)?(?:IF\s+EXISTS\s+)?("(?:[^"]+)"|[A-Za-z_][\w$]*)/i.exec(a))
        ) {
          tables.get(table)?.delete(unquote(am[1]).toLowerCase());
        }
      }
      are.lastIndex = end;
    }
  }
  return tables;
}

/**
 * 纯判定：新增唯一索引 × 可空性证据 × 豁免 ⇒ 违规清单。
 * @param {ReturnType<typeof parseUniqueIndexes>} indexes
 * @param {Map<string, Map<string, {nullable:boolean, source:string}>>} evidence
 * @param {Record<string, {why?:string}>} exemptions 键 = `<迁移文件名>::<索引名>`
 * @returns {{problems:string[], exempted:{key:string, why:string}[]}}
 */
export function judge(indexes, evidence, exemptions = {}) {
  const problems = [];
  const exempted = [];
  for (const idx of indexes) {
    if (idx.unparsable) {
      problems.push(
        `${idx.file}：唯一索引 ${idx.name} 解析失败（括号不配平或语法不在判据内）——fail-closed，请人工核对后重写或登记豁免`
      );
      continue;
    }
    const key = `${idx.file}::${idx.name}`;
    const found = [];
    const cols = evidence.get(idx.table);
    if (!cols) {
      found.push(`表 ${idx.table} 在迁移里找不到定义——无法判定可空性，请登记豁免或补证据`);
    } else {
      /** @type {Map<string, {coalesced:boolean, bare:boolean}>} */
      const byColumn = new Map();
      for (const el of idx.elements) {
        for (const ref of extractIndexRefs(el)) {
          const cur = byColumn.get(ref.column) || { coalesced: false, bare: false };
          if (ref.coalesced) cur.coalesced = true;
          else cur.bare = true;
          byColumn.set(ref.column, cur);
        }
      }
      for (const [column, occ] of byColumn) {
        const info = cols.get(column);
        if (!info) {
          found.push(
            `列 ${idx.table}.${column} 在建表/改表迁移里查不到定义——无法判定可空性，请登记豁免或补证据`
          );
          continue;
        }
        if (!info.nullable) continue;
        if (!occ.bare) continue; // 只以 COALESCE(...) 形式出现
        if (idx.whereNotNull.includes(column)) continue;
        found.push(
          `可空列 ${idx.table}.${column}（${info.source} 定义无 NOT NULL）既没有被 COALESCE(...) 包裹，` +
            `也不在部分索引的 WHERE ... IS NOT NULL 条件里——PG 唯一索引里 NULL ≠ NULL，该列为 NULL 的行没有防重`
        );
      }
    }
    if (found.length === 0) continue;
    const ex = exemptions[key];
    if (ex && typeof ex.why === 'string' && ex.why.trim()) {
      exempted.push({ key, why: ex.why.trim() });
      continue;
    }
    for (const p of found) problems.push(`${idx.file} 索引 ${idx.name}：${p}`);
  }
  return { problems, exempted };
}

/**
 * 豁免卫生：条目必须仍存在（文件在、索引在该文件里），且带非空 why。
 * @param {Record<string, {why?:string}>} exemptions
 * @param {Map<string, Set<string>>} indexNamesByFile 文件名 → 该文件里的唯一索引名集合
 * @returns {string[]} 违规说明（空数组 = 合规）
 */
export function validateExemptions(exemptions, indexNamesByFile) {
  const problems = [];
  for (const [key, entry] of Object.entries(exemptions || {})) {
    if (!entry || typeof entry !== 'object' || typeof entry.why !== 'string' || !entry.why.trim()) {
      problems.push(`豁免条目 ${key} 缺非空 why——fail-closed`);
      continue;
    }
    const sep = key.indexOf('::');
    const file = sep === -1 ? '' : key.slice(0, sep);
    const index = sep === -1 ? '' : key.slice(sep + 2);
    if (!file || !index) {
      problems.push(`豁免条目 ${key} 格式应为 <迁移文件名>::<索引名>`);
      continue;
    }
    const names = indexNamesByFile.get(file);
    if (!names) {
      problems.push(`豁免条目 ${key} 漂移：迁移文件 ${file} 不存在`);
      continue;
    }
    if (!names.has(index)) {
      problems.push(`豁免条目 ${key} 漂移：${file} 里已找不到唯一索引 ${index}`);
    }
  }
  return problems;
}

const isCli =
  process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url));
if (isCli) await main();

async function main() {
  function fail(msg) {
    console.error(`${TAG} FAIL: ${msg}`);
    process.exit(1);
  }

  // ① 基线
  const candidates = [process.env.UNIQUE_INDEX_BASE_REF, 'origin/dev'].filter(Boolean);
  let base = null;
  for (const ref of candidates) {
    const r = await gitAsync(['rev-parse', '--verify', '--quiet', `${ref}^{commit}`], {
      cwd: ROOT
    });
    if (r.ok) {
      base = ref;
      break;
    }
  }
  if (!base) {
    fail(
      `找不到基线 ref（试过 ${candidates.join(', ')}）——无法确定哪些迁移是新增的。` +
        '不要当成「没有新增唯一索引」；请先 fetch 或设置 UNIQUE_INDEX_BASE_REF。'
    );
  }

  async function names(args) {
    const r = await gitAsync(args, { cwd: ROOT });
    if (!r.ok) fail(`git ${args.join(' ')} 失败（${r.spawnError || 'non-zero exit'}）：${r.out}`);
    return (r.out || '')
      .split(/\r?\n/)
      .map((s) => s.trim())
      .filter(Boolean);
  }

  // ② 变更集：base...HEAD ∪ base（工作树/暂存区）∪ 未跟踪（刻意不加 --exclude-standard）
  const changed = new Set([
    ...(await names([
      'diff',
      '--name-only',
      '--diff-filter=AMR',
      `${base}...HEAD`,
      '--',
      MIGRATION_DIR
    ])),
    ...(await names(['diff', '--name-only', '--diff-filter=AMR', base, '--', MIGRATION_DIR])),
    ...(await names(['ls-files', '--others', '--', MIGRATION_DIR]))
  ]);
  // 自检/复核用：显式点名要扫的迁移（逗号分隔文件名），跳过变更集推导。
  // 判据一字不改——只是把「哪些文件算新增」换成人工指定，便于把某批迁移单独拉出来验判据。
  const forced = (process.env.UNIQUE_INDEX_SCAN_FILES || '')
    .split(',')
    .map((s) => s.trim())
    .filter(Boolean)
    .map((f) => `${MIGRATION_DIR}/${f.split('/').pop()}`);
  if (forced.length) {
    changed.clear();
    for (const f of forced) changed.add(f);
  }
  const changedFiles = [...changed].filter((p) => {
    const name = p.split('/').pop();
    return p.replace(/\\/g, '/').startsWith(`${MIGRATION_DIR}/`) && VERSIONED.test(name);
  });

  // ③ 可空性证据：全量迁移目录
  const migDirAbs = join(ROOT, MIGRATION_DIR);
  let allNames;
  try {
    allNames = readdirSync(migDirAbs).filter((f) => VERSIONED.test(f));
  } catch (e) {
    fail(`无法读取迁移目录 ${MIGRATION_DIR}：${e instanceof Error ? e.message : e}`);
  }
  if (allNames.length === 0) fail(`迁移目录 ${MIGRATION_DIR} 扫空（判据退化=假绿）`);
  const sorted = allNames
    .map((f) => ({ file: f, version: VERSIONED.exec(f)[1] }))
    .sort((a, b) => {
      const pa = a.version.split(/[._]+/).filter(Boolean).map(Number);
      const pb = b.version.split(/[._]+/).filter(Boolean).map(Number);
      for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
        const d = (pa[i] ?? 0) - (pb[i] ?? 0);
        if (d !== 0) return d;
      }
      return a.file.localeCompare(b.file);
    });
  const allFiles = [];
  const indexNamesByFile = new Map();
  for (const { file } of sorted) {
    let sql;
    try {
      sql = readFileSync(join(migDirAbs, file), 'utf8');
    } catch (e) {
      fail(`读不到迁移 ${file}：${e instanceof Error ? e.message : e}`);
    }
    allFiles.push({ name: file, sql });
    indexNamesByFile.set(
      file,
      new Set(
        parseUniqueIndexes(sql, file)
          .filter((i) => !i.unparsable)
          .map((i) => i.name)
      )
    );
  }
  const evidence = buildColumnEvidence(allFiles);

  // ④ 豁免
  const exPath = join(ROOT, EXEMPTION_FILE);
  if (!existsSync(exPath)) fail(`豁免文件缺失 ${EXEMPTION_FILE}（fail-closed）`);
  let exemptions;
  try {
    exemptions = JSON.parse(readFileSync(exPath, 'utf8'));
  } catch (e) {
    fail(`豁免文件 ${EXEMPTION_FILE} 解析失败：${e instanceof Error ? e.message : e}`);
  }
  if (!exemptions || typeof exemptions !== 'object' || Array.isArray(exemptions)) {
    fail(`豁免文件 ${EXEMPTION_FILE} 必须是「键 → {why}」对象`);
  }
  const exProblems = validateExemptions(exemptions, indexNamesByFile);

  // ⑤ 变更集里的**新增**唯一索引（基线里已存在同签名的索引不算新增——改了注释不该把存量索引拖出来判红）
  const indexes = [];
  for (const rel of changedFiles) {
    const file = rel.split('/').pop();
    let sql;
    try {
      sql = readFileSync(join(ROOT, rel), 'utf8');
    } catch (e) {
      fail(`读不到变更迁移 ${rel}：${e instanceof Error ? e.message : e}`);
    }
    const current = parseUniqueIndexes(sql, file);
    if (forced.length) {
      // 显式点名模式：这些文件里的**每一条**唯一索引都当新增判（自检判据用，不做基线签名过滤）
      indexes.push(...current);
      continue;
    }
    const atBase = await gitAsync(['show', `${base}:${rel.replace(/\\/g, '/')}`], { cwd: ROOT });
    if (!atBase.ok) {
      // 基线里没有这个文件 = 整份新增（`git show` 失败即路径不在基线；上面的 diff 腿已证明 git 可用）
      indexes.push(...current);
      continue;
    }
    const baseSigs = new Set(parseUniqueIndexes(atBase.out || '', file).map(indexSignature));
    indexes.push(...current.filter((i) => !baseSigs.has(indexSignature(i))));
  }

  const { problems, exempted } = judge(indexes, evidence, exemptions);
  const all = [...exProblems, ...problems];
  if (all.length) {
    for (const p of all) console.error(`${TAG} FAIL ${p}`);
    fail(
      `${all.length} 项违规（扫描 ${allFiles.length} 个迁移做可空性证据，变更集 ${changedFiles.length} 个文件、` +
        `${indexes.length} 个新增唯一索引）。` +
        `\n正解：把可空列改成 COALESCE(col, <哨兵>) 表达式索引，或改成只对非空生效的部分索引` +
        `（WHERE col IS NOT NULL）；确属业务需要则登记 ${EXEMPTION_FILE}（键 <迁移文件名>::<索引名>，带 why）。`
    );
  }

  for (const e of exempted) console.log(`${TAG} 豁免留痕：${e.key} —— 理由：${e.why}`);
  console.log(
    `${TAG} OK：可空性证据覆盖 ${allFiles.length} 个迁移；基线 ${base} 之上变更集 ${changedFiles.length} 个迁移、` +
      `${indexes.length} 个新增唯一索引` +
      (indexes.length === 0
        ? '（无新增唯一索引）'
        : '，可空列均已被 COALESCE(...) 或 WHERE ... IS NOT NULL 覆盖') +
      (exempted.length ? `；另有 ${exempted.length} 处按登记豁免` : '')
  );
}
