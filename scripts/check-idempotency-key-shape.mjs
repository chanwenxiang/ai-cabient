#!/usr/bin/env node
/**
 * 门禁：后端**构造**的幂等键 / 外部幂等标识（client_msg_id 等）必须是**定长构造**，
 * 不得明文拼接 —— 防 MA-616。
 *
 * 背景（MA-616，2026-12-12 生产实锤）：MerchantDailyReportNotifier 把幂等键明文拼成
 * `merchant-daily-report:<12位商户号>:<28位openid>:<日期>` = 74 字符 >
 * `notification_log.client_msg_id` varchar(64) ⇒ 每日 07:30 日报必失败，且异常被吞成零告警。
 * 已改为 `buildClientMsgId`（`mdr:<日期>:<sha256 前 32 位>`，恒 47 字符）。
 *
 * 判据刻意窄（误报比漏报更糟）：只看登记表 `scripts/idempotency-key-sites.json` 里登记的
 * 「文件 + 标识符」——即**后端构造**并写入定长列的幂等键。客户端传入的 requestNo、内部账本键
 * 一律不登记（那是前端门禁的事）。对每个 site：
 *   1. 读文件（读不到 ⇒ 红，fail-closed）；先屏蔽注释与字符串字面量（注释里的旧键写法不算赋值）；
 *   2. 找出对该标识符的**所有赋值**：`identifier = …` 与 `setXxx(…)`；一个都找不到 ⇒ 红（登记漂移）；
 *   3. 逐个右值判：
 *        - 顶层字符串拼接（含 `+` 且含变量）⇒ 红；
 *        - 来自未登记的工厂方法 ⇒ 红；
 *        - 命中 `allowed` 里的构造调用 / 带显式截断（substring、hash、sha256…）/
 *          同名取值访问（`msg.clientMsgId()`，纯透传）⇒ 绿；
 *        - 认不出的形状 ⇒ 红（fail-closed，不猜）。
 *
 * 登记表为空 / 缺字段 / 文件读不到 / 右值边界找不到 ⇒ 一律红，绝不静默绿。
 *
 * 负向验证：`node scripts/check-idempotency-key-shape.test.mjs`
 *
 *   node scripts/check-idempotency-key-shape.mjs
 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-idempotency-key-shape]';
const REGISTRY_FILE = join(ROOT, 'scripts', 'idempotency-key-sites.json');

const JAVA_IDENT = /^[A-Za-z_$][\w$]*$/;
/** 显式截断/哈希：长度可证的构造方式。 */
const TRUNCATION = /substring\s*\(|hash|sha-?256|messagedigest|hexformat/i;
const CALL = /[A-Za-z_$][\w$]*\s*\(/;
const PLAIN = /^(?:this\s*\.\s*)?[A-Za-z_$][\w$]*(?:\s*\.\s*[A-Za-z_$][\w$]*)*$/;
const STRING_LITERAL = /^"(?:[^"\\]|\\.)*"$/;
const KEYWORD_CONST = new Set(['null', 'true', 'false']);
const IDENT_TOKEN = /[A-Za-z_$][\w$]*/g;

const escapeRe = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/**
 * 把注释与字符串/字符字面量的**内容**替换成空格（保留引号、换行与整体长度 ⇒ 偏移量不变）。
 * 这样：注释里的旧键写法、字符串里的 `clientMsgId=` 都不会被当成赋值，也不会让 `+`/`;` 误判。
 */
export function maskSource(src) {
  const out = src.split('');
  const n = src.length;
  let state = 'code';
  let i = 0;
  while (i < n) {
    const c = src[i];
    const next = src[i + 1];
    if (state === 'code') {
      if (c === '/' && next === '/') {
        out[i] = ' ';
        out[i + 1] = ' ';
        state = 'line';
        i += 2;
        continue;
      }
      if (c === '/' && next === '*') {
        out[i] = ' ';
        out[i + 1] = ' ';
        state = 'block';
        i += 2;
        continue;
      }
      if (c === '"' && src.startsWith('"""', i)) {
        state = 'textblock';
        i += 3;
        continue;
      }
      if (c === '"') {
        state = 'string';
        i++;
        continue;
      }
      if (c === "'") {
        state = 'char';
        i++;
        continue;
      }
      i++;
      continue;
    }
    if (state === 'line') {
      if (c === '\n') state = 'code';
      else out[i] = ' ';
      i++;
      continue;
    }
    if (state === 'block') {
      if (c === '*' && next === '/') {
        out[i] = ' ';
        out[i + 1] = ' ';
        state = 'code';
        i += 2;
        continue;
      }
      if (c !== '\n') out[i] = ' ';
      i++;
      continue;
    }
    if (state === 'textblock') {
      if (c === '"' && src.startsWith('"""', i)) {
        state = 'code';
        i += 3;
        continue;
      }
      if (c !== '\n') out[i] = ' ';
      i++;
      continue;
    }
    // string / char
    const quote = state === 'string' ? '"' : "'";
    if (c === '\\') {
      out[i] = ' ';
      if (i + 1 < n && src[i + 1] !== '\n') out[i + 1] = ' ';
      i += 2;
      continue;
    }
    if (c === quote) {
      state = 'code';
      i++;
      continue;
    }
    if (c === '\n') {
      // 未闭合字面量：按行复位，避免吞掉整份文件（后续判据仍 fail-closed）
      state = 'code';
      i++;
      continue;
    }
    out[i] = ' ';
    i++;
  }
  return out.join('');
}

function lineOf(masked, idx) {
  let line = 1;
  for (let i = 0; i < idx && i < masked.length; i++) if (masked[i] === '\n') line++;
  return line;
}

/** 从 start 扫到深度 0 的 `;`；找不到（语句未闭合）⇒ null，调用方 fail-closed。 */
function readStatement(masked, start) {
  let depth = 0;
  for (let i = start; i < masked.length; i++) {
    const c = masked[i];
    if (c === '(' || c === '[' || c === '{') depth++;
    else if (c === ')' || c === ']' || c === '}') {
      depth--;
      if (depth < 0) return null;
    } else if (c === ';' && depth === 0) {
      return masked.slice(start, i);
    }
  }
  return null;
}

/** openIdx 指向 `(`，取配平的括号内文；不配平 ⇒ null。 */
function readBalanced(masked, openIdx) {
  let depth = 0;
  for (let i = openIdx; i < masked.length; i++) {
    const c = masked[i];
    if (c === '(') depth++;
    else if (c === ')') {
      depth--;
      if (depth === 0) return masked.slice(openIdx + 1, i);
    }
  }
  return null;
}

/** 找出对 identifier 的全部赋值点（声明/普通赋值 + setter），右值取到语句结束。 */
function findAssignments(masked, identifier) {
  const esc = escapeRe(identifier);
  const out = [];
  const seen = new Set();
  const assignRe = new RegExp(
    `(?<![\\w$])(?:[A-Za-z_$][\\w$]*\\s*\\.\\s*)*${esc}\\s*(\\+?=)(?!=)`,
    'g'
  );
  for (const m of masked.matchAll(assignRe)) {
    const eqIdx = m.index + m[0].length - m[1].length;
    if (seen.has(eqIdx)) continue;
    seen.add(eqIdx);
    const op = m[1];
    out.push({
      kind: op === '+=' ? 'compound' : 'assign',
      line: lineOf(masked, m.index),
      rhs: op === '+=' ? null : readStatement(masked, m.index + m[0].length)
    });
  }
  const setter = `set${identifier[0].toUpperCase()}${identifier.slice(1)}`;
  const setterRe = new RegExp(`(?<![\\w$])${escapeRe(setter)}\\s*\\(`, 'g');
  for (const m of masked.matchAll(setterRe)) {
    const open = m.index + m[0].length - 1;
    out.push({ kind: 'setter', line: lineOf(masked, m.index), rhs: readBalanced(masked, open) });
  }
  return out.sort((a, b) => a.line - b.line);
}

function indexTopLevel(s, ch) {
  let depth = 0;
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (c === '(' || c === '[' || c === '{') depth++;
    else if (c === ')' || c === ']' || c === '}') depth--;
    else if (c === ch && depth === 0) {
      if (ch === ':' && (s[i + 1] === ':' || s[i - 1] === ':')) continue; // 方法引用 ::
      return i;
    }
  }
  return -1;
}

function splitTopLevel(s, ch) {
  const parts = [];
  let depth = 0;
  let buf = '';
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (c === '(' || c === '[' || c === '{') depth++;
    else if (c === ')' || c === ']' || c === '}') depth--;
    if (c === ch && depth === 0 && !(ch === ':' && (s[i + 1] === ':' || s[i - 1] === ':'))) {
      parts.push(buf);
      buf = '';
      continue;
    }
    buf += c;
  }
  parts.push(buf);
  return parts;
}

/**
 * 右值的「取值来源」：三元表达式按顶层 `?`/`:` 拆成分支（条件不是取值来源），嵌套三元递归。
 * 不是三元 ⇒ 整体就是一个取值来源。
 */
export function valueSources(expr) {
  const s = (expr || '').trim();
  if (!s) return [];
  const q = indexTopLevel(s, '?');
  if (q < 0) return [s];
  const out = [];
  for (const branch of splitTopLevel(s.slice(q + 1), ':')) out.push(...valueSources(branch));
  return out;
}

function hasTopLevelPlus(s) {
  let depth = 0;
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    if (c === '(' || c === '[' || c === '{') depth++;
    else if (c === ')' || c === ']' || c === '}') depth--;
    else if (c === '+' && depth === 0) {
      if (s[i + 1] === '+' || s[i - 1] === '+') continue;
      return true;
    }
  }
  return false;
}

function hasVariable(s) {
  const tokens = s.match(IDENT_TOKEN) || [];
  return tokens.some((t) => !KEYWORD_CONST.has(t));
}

/** `msg.clientMsgId()` / `msg.clientMsgId().trim()`：同名取值访问，纯透传，不构造新键。 */
function sameNameAccessor(s, identifier) {
  const re = new RegExp(
    `^[A-Za-z_$][\\w$]*(?:\\s*\\.\\s*[A-Za-z_$][\\w$]*)*\\s*\\.\\s*${escapeRe(identifier)}\\s*\\(\\s*\\)` +
      `(?:\\s*\\.\\s*(?:trim|strip)\\s*\\(\\s*\\))?$`
  );
  return re.test(s);
}

/** 单个取值来源的判据。返回 { ok, reason }。 */
function classifySource(raw, identifier, allowed) {
  const s = (raw || '').trim();
  if (!s) return { ok: false, reason: '右值为空，无法判定（fail-closed）' };
  if (hasTopLevelPlus(s) && hasVariable(s)) {
    return { ok: false, reason: '明文拼接：右值含 `+` 且含变量，长度不受控' };
  }
  if (CALL.test(s)) {
    if (allowed.some((a) => s.includes(a))) return { ok: true, reason: '命中登记的构造调用' };
    if (TRUNCATION.test(s)) return { ok: true, reason: '显式截断/哈希' };
    if (sameNameAccessor(s, identifier)) return { ok: true, reason: '同名取值访问（透传）' };
    return { ok: false, reason: '来自未登记的工厂方法' };
  }
  if (STRING_LITERAL.test(s) || KEYWORD_CONST.has(s) || PLAIN.test(s)) {
    return { ok: true, reason: '字面量/变量透传' };
  }
  if (!hasVariable(s)) return { ok: true, reason: '纯常量表达式' };
  return { ok: false, reason: '无法识别的右值形状（fail-closed）' };
}

function validateSite(site) {
  if (!site || typeof site !== 'object') return 'site 不是对象';
  if (typeof site.file !== 'string' || !site.file.trim()) return '缺 file';
  if (!site.file.endsWith('.java')) return 'file 必须是后端 .java 源文件';
  if (typeof site.identifier !== 'string' || !JAVA_IDENT.test(site.identifier)) {
    return 'identifier 不是合法 Java 标识符';
  }
  if (!Array.isArray(site.allowed) || site.allowed.length === 0) {
    return 'allowed 必须是非空数组';
  }
  if (site.allowed.some((a) => typeof a !== 'string' || !a.trim())) return 'allowed 含空项';
  if (typeof site.why !== 'string' || !site.why.trim()) return '缺 why（必须写清为什么受控）';
  return null;
}

/** 读登记表；读不到/格式错/空 ⇒ 不 ok（调用方 fail-closed）。 */
export function loadRegistry(file) {
  let raw;
  try {
    raw = readFileSync(file, 'utf8');
  } catch (e) {
    return { ok: false, error: `读不到登记表 ${file}（${e.code || e.message}）` };
  }
  let parsed;
  try {
    parsed = JSON.parse(raw);
  } catch (e) {
    return { ok: false, error: `登记表不是合法 JSON：${e.message}` };
  }
  if (!parsed || typeof parsed !== 'object' || !Array.isArray(parsed.sites)) {
    return { ok: false, error: '登记表缺 sites 数组' };
  }
  if (parsed.sites.length === 0) {
    return { ok: false, error: '登记表 sites 为空——门禁会静默放行，按 fail-closed 判红' };
  }
  return { ok: true, sites: parsed.sites };
}

/**
 * 纯判据：sites = 登记表条目；sourceOf(file) ⇒ { ok, source } | { ok:false, error }。
 * 返回 { ok, problems:[{file,identifier,line,reason,snippet}], checked:[{file,identifier,assignments}] }。
 */
export function judge(sites, sourceOf) {
  const problems = [];
  const checked = [];
  if (!Array.isArray(sites) || sites.length === 0) {
    return {
      ok: false,
      problems: [
        {
          file: '(登记表)',
          identifier: '(无)',
          line: 0,
          reason: '登记表为空或不是数组——门禁会静默放行，按 fail-closed 判红',
          snippet: ''
        }
      ],
      checked
    };
  }
  for (const site of sites) {
    const bad = validateSite(site);
    if (bad) {
      problems.push({
        file: typeof site?.file === 'string' ? site.file : '(未知文件)',
        identifier: typeof site?.identifier === 'string' ? site.identifier : '(未知标识符)',
        line: 0,
        reason: `登记条目不合法：${bad}`,
        snippet: ''
      });
      continue;
    }
    const got = sourceOf(site.file);
    if (!got || got.ok === false || typeof got.source !== 'string') {
      problems.push({
        file: site.file,
        identifier: site.identifier,
        line: 0,
        reason: `读不到源文件（fail-closed）：${got?.error || '未知原因'}`,
        snippet: ''
      });
      continue;
    }
    const lines = got.source.split(/\r?\n/);
    const masked = maskSource(got.source);
    const assigns = findAssignments(masked, site.identifier);
    if (assigns.length === 0) {
      problems.push({
        file: site.file,
        identifier: site.identifier,
        line: 0,
        reason: '登记漂移：该文件里找不到对该标识符的任何赋值点（登记已失效或标识符被改名）',
        snippet: ''
      });
      continue;
    }
    checked.push({ file: site.file, identifier: site.identifier, assignments: assigns.length });
    for (const a of assigns) {
      const snippet = (lines[a.line - 1] || '').trim();
      if (a.kind === 'compound') {
        problems.push({
          file: site.file,
          identifier: site.identifier,
          line: a.line,
          reason: '累加拼接（`+=`）：长度不受控',
          snippet
        });
        continue;
      }
      if (a.rhs === null) {
        problems.push({
          file: site.file,
          identifier: site.identifier,
          line: a.line,
          reason: '无法确定右值边界（语句未闭合）——fail-closed',
          snippet
        });
        continue;
      }
      const sources = valueSources(a.rhs);
      if (sources.length === 0) {
        problems.push({
          file: site.file,
          identifier: site.identifier,
          line: a.line,
          reason: '右值拆不出取值来源——fail-closed',
          snippet
        });
        continue;
      }
      for (const src of sources) {
        const v = classifySource(src, site.identifier, site.allowed);
        if (!v.ok) {
          problems.push({
            file: site.file,
            identifier: site.identifier,
            line: a.line,
            reason: `${v.reason}（右值：${src.trim().replace(/\s+/g, ' ').slice(0, 160)}）`,
            snippet
          });
        }
      }
    }
  }
  return { ok: problems.length === 0, problems, checked };
}

const isCli =
  process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url));
if (isCli) await main();

async function main() {
  const reg = loadRegistry(REGISTRY_FILE);
  if (!reg.ok) {
    console.error(`${TAG} FAIL：登记表不可用（fail-closed）：${reg.error}`);
    process.exit(1);
  }
  const sourceOf = (file) => {
    const abs = resolve(ROOT, file);
    if (abs !== ROOT && !abs.startsWith(ROOT + sep)) {
      return { ok: false, error: '登记路径越出仓库根目录' };
    }
    try {
      return { ok: true, source: readFileSync(abs, 'utf8') };
    } catch (e) {
      return { ok: false, error: e.code || e.message };
    }
  };
  const r = judge(reg.sites, sourceOf);
  if (!r.ok) {
    console.error(`${TAG} FAIL：发现 ${r.problems.length} 处不受控的幂等键构造：`);
    for (const p of r.problems) {
      console.error(
        `  - ${p.file}:${p.line} [${p.identifier}] ${p.reason}${p.snippet ? `\n      ${p.snippet}` : ''}`
      );
    }
    console.error(
      '  正解：改回登记表 allowed 里的定长构造（哈希 + 截断），或核实长度可控后更新 scripts/idempotency-key-sites.json。'
    );
    process.exit(1);
  }
  const total = r.checked.reduce((n, c) => n + c.assignments, 0);
  console.log(
    `${TAG} OK：${r.checked.length} 个登记 site、${total} 处赋值点全部受控` +
      `（定长构造 / 显式截断 / 透传）：${r.checked.map((c) => `${c.file.split('/').pop()}[${c.assignments}]`).join(', ')}`
  );
}
