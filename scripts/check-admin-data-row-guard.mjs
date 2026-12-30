#!/usr/bin/env node
/**
 * 门禁：通用数据管理（AdminDataManageService）按行操作三条不变量不得回退
 * （2026-12-29 外部审查修复批落门禁）。
 *
 * 缺陷类：
 *  1. 复合主键只按首列定位：API 只传单个 id 时，rowDetail/updateRow/deleteRow
 *     若只取主键第一列做 WHERE，会命中同首列的多行（多行误改/误删/串读）。
 *     正解是 primaryKey() 全量查主键列、复合主键 fail-closed 抛错；
 *     findPrimaryKey()（只取首列）仅许 insertRow 取审计定位键。
 *  2. 删除未查写保护：deleteRow 此前只查 deleteProtectedTables（资金账本
 *     子集），WRITE_PROTECTED 的余额/金额主表可经删除通道整行删掉，
 *     绕过 update/insert 同口径的 requireWritable。
 *  3. 派生列整行回写覆盖：rowDetail 若回吐派生列、update/insert 若不排除
 *     派生列，编辑保存会用界面读到的旧值覆盖派生列、与集合打架。
 *     正解是 rowDetail 读侧排除 + excludedForWrite 写侧排除（含派生列）。
 *
 * 判据刻意只钉这一个类的最小锚点（方法存在性 + 调用顺序 + 禁用形态），
 * 不扫全仓、不猜其它类的等价实现。注释与字符串字面量先掩掉再匹配，
 * 修复处注释里引用旧写法当反例不会把自己打红。
 *
 * fail-closed：文件缺失 / 过小 / 任一方法锚点找不到 / 判据不成立 ⇒ 红。
 *
 *   node scripts/check-admin-data-row-guard.mjs
 *   node scripts/check-admin-data-row-guard.test.mjs
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-admin-data-row-guard]';
const REL =
  'services/trade-service/src/main/java/com/aicabinet/trade/service/AdminDataManageService.java';
const MIN_BYTES = 10000;

/** CRLF 归一 + 掩掉注释与字符串/字符字面量（保长度与换行，行号不漂）。 */
export function stripCommentsAndStrings(raw) {
  const src = String(raw).replace(/\r\n?/g, '\n');
  let out = '';
  let state = 'code';
  for (let i = 0; i < src.length; i++) {
    const c = src[i];
    const n = src[i + 1] || '';
    if (state === 'code') {
      if (c === '/' && n === '/') {
        out += '  ';
        i++;
        state = 'line';
      } else if (c === '/' && n === '*') {
        out += '  ';
        i++;
        state = 'block';
      } else if (c === '"' && src.slice(i, i + 3) === '"""') {
        out += '   ';
        i += 2;
        state = 'text';
      } else if (c === '"') {
        out += ' ';
        state = 'str';
      } else if (c === "'") {
        out += ' ';
        state = 'char';
      } else out += c;
    } else if (state === 'line') {
      out += c === '\n' ? '\n' : ' ';
      if (c === '\n') state = 'code';
    } else if (state === 'block') {
      if (c === '*' && n === '/') {
        out += '  ';
        i++;
        state = 'code';
      } else out += c === '\n' ? '\n' : ' ';
    } else if (state === 'text') {
      if (src.slice(i, i + 3) === '"""') {
        out += '   ';
        i += 2;
        state = 'code';
      } else out += c === '\n' ? '\n' : ' ';
    } else {
      const end = state === 'str' ? '"' : "'";
      if (c === '\\') {
        out += '  ';
        i++;
      } else if (c === end || c === '\n') {
        out += c === '\n' ? '\n' : ' ';
        state = 'code';
      } else out += ' ';
    }
  }
  return out;
}

/** 取签名正则命中的方法体（大括号配平，入参须已掩注释/字符串）；找不到返回 null。 */
export function methodBody(src, signatureRe) {
  const m = signatureRe.exec(src);
  if (!m) return null;
  const open = src.indexOf('{', m.index);
  if (open < 0) return null;
  let depth = 0;
  for (let i = open; i < src.length; i++) {
    if (src[i] === '{') depth++;
    else if (src[i] === '}' && --depth === 0) return src.slice(open, i + 1);
  }
  return null;
}

const METHODS = {
  rowDetail: /\browDetail\s*\(\s*String\s+table\s*,\s*String\s+id\s*\)/,
  deleteRow: /\bdeleteRow\s*\(\s*Long\s+operatorId\s*,\s*String\s+table\s*,\s*String\s+id\s*\)/,
  updateRow: /\bupdateRow\s*\(\s*Long\s+operatorId\s*,\s*String\s+table\s*,\s*String\s+id\s*,/,
  insertRow: /\binsertRow\s*\(\s*Long\s+operatorId\s*,\s*String\s+table\s*,/,
  primaryKey: /\bPkColumn\s+primaryKey\s*\(\s*String\s+table\s*\)/,
  excludedForWrite: /\bexcludedForWrite\s*\(\s*String\s+table\s*,\s*String\s+pkColumn\s*\)/,
  derivedColumns: /\bderivedColumns\s*\(\s*String\s+table\s*\)\s*\{/
};

/** 纯判据：入参为 AdminDataManageService.java 原文，返回违规列表（空 = 绿）。 */
export function problemsInSource(raw) {
  const problems = [];
  if (!raw || !String(raw).trim()) return ['源码为空（扫描面塌陷，fail-closed）'];
  const src = stripCommentsAndStrings(raw);
  const bodies = {};
  for (const [name, re] of Object.entries(METHODS)) {
    bodies[name] = methodBody(src, re);
    if (!bodies[name]) problems.push(`找不到方法锚点 ${name}（结构已变，门禁失去判别力）`);
  }
  if (!/\bDERIVED_COLUMNS\b/.test(src)) {
    problems.push('找不到 DERIVED_COLUMNS 派生列登记（派生列排除失去依据）');
  }
  // 子串假绿收紧：登记表必须被 derivedColumns 方法体真正读取，
  // 只留一个未被引用的 DERIVED_COLUMNS 常量（或 derivedColumns 恒空）不算排除。
  if (bodies.derivedColumns && !/\bDERIVED_COLUMNS\b/.test(bodies.derivedColumns)) {
    problems.push('derivedColumns 未读取 DERIVED_COLUMNS 登记（派生列排除空转）');
  }
  // 读了登记表却不回传登记结果（恒空集）/ 守卫塞进 if(false) 死分支
  // = 锚点在场不执行。空表名早退 return Set.of() 合法，只认回传形态。
  if (bodies.derivedColumns && !/\breturn\b[^;]*\bDERIVED_COLUMNS\b/.test(bodies.derivedColumns)) {
    problems.push('derivedColumns 未回传 DERIVED_COLUMNS 登记结果（派生列排除空转）');
  }
  for (const [name, body] of Object.entries(bodies)) {
    if (body && /\bif\s*\(\s*false\s*\)/.test(body)) {
      problems.push(`${name} 含 if(false) 死分支（守卫锚点在场但永不执行）`);
    }
  }
  if (problems.length) return problems;

  // 1) 复合主键 fail-closed：primaryKey 必须全量查列并对 >1 抛错，不得退回首列。
  const pk = bodies.primaryKey;
  if (!/\bfindPrimaryKeys\s*\(/.test(pk)) {
    problems.push('primaryKey 未调用 findPrimaryKeys 全量查主键列（可能只按首列定位）');
  }
  if (!/\.size\(\)\s*>\s*1/.test(pk) || !/\bthrow\b/.test(pk)) {
    problems.push('primaryKey 缺复合主键（size()>1）fail-closed 抛错');
  }
  if (/\.get\(\s*0\s*\)/.test(pk) && !/\.size\(\)\s*>\s*1/.test(pk)) {
    problems.push('primaryKey 直接 get(0) 取首列且无复合主键拦截');
  }
  for (const name of ['rowDetail', 'deleteRow', 'updateRow']) {
    if (!/\bprimaryKey\s*\(\s*table\s*\)/.test(bodies[name])) {
      problems.push(`${name} 未经 primaryKey(table) 定位行（复合主键拦截被绕过）`);
    }
    if (/\bfindPrimaryKey\s*\(/.test(bodies[name])) {
      problems.push(`${name} 调用了 findPrimaryKey（只取首列）定位行，复合主键会命中多行`);
    }
  }

  // 2) 删除写保护：requireManaged → requireWritable 必须在删保护判定与实际删除之前。
  const del = bodies.deleteRow;
  const iManaged = del.search(/\brequireManaged\s*\(\s*table\s*\)/);
  const iWritable = del.search(/\brequireWritable\s*\(\s*table\s*\)/);
  const iDeleteProtected = del.search(/\bdeleteProtectedTables\s*\(/);
  const iJdbc = del.search(/\bjdbc\.update\s*\(/);
  if (iWritable < 0) {
    problems.push('deleteRow 未调用 requireWritable(table)（写保护表可经删除通道整行删掉）');
  } else {
    if (iManaged < 0 || iManaged > iWritable) {
      problems.push('deleteRow 的 requireWritable 须在 requireManaged 之后');
    }
    if (iDeleteProtected >= 0 && iWritable > iDeleteProtected) {
      problems.push(
        'deleteRow 的 requireWritable 须在 deleteProtectedTables 判定之前（同 update/insert 口径）'
      );
    }
    if (iJdbc >= 0 && iWritable > iJdbc) {
      problems.push('deleteRow 的 requireWritable 出现在实际删除之后（等于没查）');
    }
  }

  // 3) 派生列：读侧 rowDetail 排除（SELECT 跳过 + 回吐删键 ≥2 处），
  //    写侧 excludedForWrite 含派生列且 update/insert 都经它过滤。
  const derivedInDetail = (bodies.rowDetail.match(/\bderivedColumns\s*\(\s*table\s*\)/g) || [])
    .length;
  if (derivedInDetail < 2) {
    problems.push(
      `rowDetail 派生列排除只有 ${derivedInDetail} 处（须 SELECT 跳过 + 回吐删键两道，防整行回写覆盖派生列）`
    );
  }
  if (!/\bderivedColumns\s*\(\s*table\s*\)/.test(bodies.excludedForWrite)) {
    problems.push('excludedForWrite 未包含 derivedColumns(table)（写侧可覆盖派生列）');
  }
  for (const name of ['updateRow', 'insertRow']) {
    if (!/\brequireWritable\s*\(\s*table\s*\)/.test(bodies[name])) {
      problems.push(`${name} 未调用 requireWritable(table)`);
    }
    if (!/\bexcludedForWrite\s*\(\s*table\s*,/.test(bodies[name])) {
      problems.push(`${name} 未经 excludedForWrite(table, …) 过滤列（派生列/主键可被整行回写）`);
    }
  }
  return problems;
}

function fail(msg) {
  console.error(`${TAG} FAIL: ${msg}`);
  process.exit(1);
}

function main() {
  const file = join(ROOT, REL);
  if (!existsSync(file)) fail(`找不到 ${REL}（扫描面塌陷，fail-closed）`);
  const raw = readFileSync(file, 'utf8');
  if (Buffer.byteLength(raw, 'utf8') < MIN_BYTES) {
    fail(
      `${REL} 只有 ${Buffer.byteLength(raw, 'utf8')} 字节 < ${MIN_BYTES}（疑似截断/占位，fail-closed）`
    );
  }
  const problems = problemsInSource(raw);
  if (problems.length) {
    fail(`${problems.length} 处违规：\n  - ${problems.join('\n  - ')}`);
  }
  console.log(`${TAG} OK：复合主键 fail-closed / 删除写保护 / 派生列读写排除三锚点齐全`);
}

if (import.meta.url === pathToFileURL(process.argv[1] || '').href) {
  main();
}
