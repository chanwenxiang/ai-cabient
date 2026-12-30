#!/usr/bin/env node
/**
 * 门禁：盲盘（BLIND）未完成时账面量/差异量不得下发（2026-12-29 修复批落门禁）。
 *
 * 缺陷类：仓库盲盘的意义是盘点人不看账面数实物。若详情/行更新响应把
 * bookQty（账面）或 diffQty/diffLineCount（差异，可反推账面）一并返回，
 * 盲盘退化为明盘，盘点结果失去独立性。
 * 正解形态（WarehouseStocktakeService）：
 *  - blindHidden(st) = BLIND 且状态 DRAFT/IN_PROGRESS（未完成才隐藏）；
 *  - toDto / toLineDto 的 bookQty、diffQty（及汇总 diffLineCount）一律
 *    `hidden ? null : …`，且每处只出现一次（防另一参数位裸传）；
 *  - 行更新响应同样走 toLineDto(line, blindHidden(st))，不另开裸返回；
 *  - DTO 的 bookQty/diffQty/diffLineCount 必须是 Integer（可为 null），
 *    退回 int 即无法表达「隐藏」，掩码会被迫填 0/账面值。
 *
 * 范围刻意窄：只钉 WarehouseStocktakeService + 两个 DTO 的最小锚点，
 * 不扫全仓所有 StocktakeDto 构造点（新构造点不在本门禁判据内，见汇报）。
 * 注释先掩掉；字符串字面量保留（"BLIND" 本身是判据锚点）。
 *
 * fail-closed：文件缺失 / 过小 / 锚点找不到 / 判据不成立 ⇒ 红。
 *
 *   node scripts/check-blind-stocktake-mask.mjs
 *   node scripts/check-blind-stocktake-mask.test.mjs
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-blind-stocktake-mask]';
export const FILES = {
  service:
    'services/trade-service/src/main/java/com/aicabinet/trade/service/WarehouseStocktakeService.java',
  dto: 'services/common/common-core/src/main/java/com/aicabinet/common/dto/StocktakeDto.java',
  lineDto:
    'services/common/common-core/src/main/java/com/aicabinet/common/dto/StocktakeLineDto.java'
};
const MIN_BYTES = { service: 10000, dto: 500, lineDto: 300 };

/** CRLF 归一 + 掩掉注释（保长度与换行）；字符串保留，"BLIND" 是判据锚点。 */
export function stripComments(raw) {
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
        out += '"""';
        i += 2;
        state = 'text';
      } else if (c === '"') {
        out += c;
        state = 'str';
      } else if (c === "'") {
        out += c;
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
        out += '"""';
        i += 2;
        state = 'code';
      } else out += c;
    } else {
      out += c;
      if (c === '\\') {
        out += n;
        i++;
      } else if (c === (state === 'str' ? '"' : "'") || c === '\n') state = 'code';
    }
  }
  return out;
}

/**
 * 掩掉字符串/文本块内容（保长度），仅保留 "BLIND" 字面量锚点。
 * 中危子串假绿：原只剥注释，DRAFT/IN_PROGRESS/getStatus 等判据词藏进
 * 字符串（如日志文案）即可凑绿，真实状态判定删掉也不红。
 */
export function maskStrings(src) {
  return String(src)
    .replace(/"""[\s\S]*?"""/g, (m) => m.replace(/[^\n]/g, ' '))
    .replace(/"(?:\\.|[^"\\\n])*"/g, (m) =>
      m === '"BLIND"' ? m : `"${' '.repeat(Math.max(0, m.length - 2))}"`
    )
    .replace(/'(?:\\.|[^'\\\n])*'/g, (m) => `'${' '.repeat(Math.max(0, m.length - 2))}'`);
}

/** 取签名正则命中的方法体（大括号配平，跳过字符串内括号）；找不到返回 null。 */
export function methodBody(src, signatureRe) {
  const m = signatureRe.exec(src);
  if (!m) return null;
  const open = src.indexOf('{', m.index);
  if (open < 0) return null;
  let depth = 0;
  let inStr = false;
  for (let i = open; i < src.length; i++) {
    const c = src[i];
    if (inStr) {
      if (c === '\\') i++;
      else if (c === '"' || c === '\n') inStr = false;
      continue;
    }
    if (c === '"') inStr = true;
    else if (c === '{') depth++;
    else if (c === '}' && --depth === 0) return src.slice(open, i + 1);
  }
  return null;
}

function count(re, s) {
  return (s.match(re) || []).length;
}

/** 纯判据：入参 {service, dto, lineDto} 原文，返回违规列表（空 = 绿）。 */
export function problemsInSources({ service, dto, lineDto } = {}) {
  const problems = [];
  for (const [k, v] of Object.entries({ service, dto, lineDto })) {
    if (!v || !String(v).trim()) problems.push(`${k} 源码为空（扫描面塌陷，fail-closed）`);
  }
  if (problems.length) return problems;
  const svc = maskStrings(stripComments(service));

  const blindHidden = methodBody(
    svc,
    /\bboolean\s+blindHidden\s*\(\s*WarehouseStocktake\s+\w+\s*\)/
  );
  const toDto = methodBody(svc, /\bStocktakeDto\s+toDto\s*\(\s*WarehouseStocktake\s+\w+\s*\)/);
  const toLineDto = methodBody(
    svc,
    /\bStocktakeLineDto\s+toLineDto\s*\(\s*WarehouseStocktakeLine\s+\w+\s*,\s*boolean\s+\w+\s*\)/
  );
  const doUpdateLine = methodBody(svc, /\bStocktakeLineDto\s+doUpdateLine\s*\(/);
  for (const [name, body] of Object.entries({ blindHidden, toDto, toLineDto, doUpdateLine })) {
    if (!body) problems.push(`找不到方法锚点 ${name}（结构已变，门禁失去判别力）`);
  }
  if (problems.length) return problems;

  // blindHidden 语义：BLIND 且未完成（DRAFT/IN_PROGRESS）才隐藏。
  if (!/"BLIND"\.equals\(\s*\w+\.getMode\(\)\s*\)/.test(blindHidden)) {
    problems.push('blindHidden 未判 "BLIND".equals(mode)（盲盘判定被改）');
  }
  if (/!\s*"BLIND"\.equals/.test(blindHidden) || /&&\s*false\b|\|\|\s*true\b/.test(blindHidden)) {
    problems.push('blindHidden 判定取反或恒假/恒真（盲盘掩码语义被改）');
  }
  for (const [name, body] of Object.entries({ toDto, toLineDto })) {
    if (/\bhidden\s*=\s*false\s*;/.test(body)) {
      problems.push(`${name} 把 hidden 重置为 false（掩码被中途解除，盲盘泄露账面）`);
    }
  }
  if (!/\b\w*DRAFT\b/.test(blindHidden) || !/\b\w*IN_PROGRESS\b/.test(blindHidden)) {
    problems.push('blindHidden 须同时覆盖 DRAFT 与 IN_PROGRESS（未完成阶段缺一即泄露账面）');
  }
  if (!/getStatus\(\)/.test(blindHidden)) {
    problems.push('blindHidden 未判状态（完成与未完成不分，掩码语义漂移）');
  }

  // 汇总 DTO：bookQty/diffQty/diffLineCount 三处 hidden ? null : 且各只出现一次。
  if (!/\bboolean\s+hidden\s*=\s*blindHidden\s*\(/.test(toDto)) {
    problems.push('toDto 未以 blindHidden(st) 计算 hidden');
  }
  for (const getter of ['getBookQty', 'getDiffQty', 'getDiffLineCount']) {
    if (!new RegExp(`hidden\\s*\\?\\s*null\\s*:\\s*\\w+\\.${getter}\\(\\s*\\)`).test(toDto)) {
      problems.push(`toDto 的 ${getter} 未走 hidden ? null : …（盲盘泄露账面/差异）`);
    }
    if (count(new RegExp(`\\.${getter}\\(`, 'g'), toDto) !== 1) {
      problems.push(`toDto 中 ${getter} 出现次数 != 1（疑有另一参数位裸传）`);
    }
  }

  // 行 DTO：bookQty/diffQty 两处 hidden ? null : 且各只出现一次。
  for (const getter of ['getBookQty', 'getDiffQty']) {
    if (!new RegExp(`hidden\\s*\\?\\s*null\\s*:\\s*\\w+\\.${getter}\\(\\s*\\)`).test(toLineDto)) {
      problems.push(`toLineDto 的 ${getter} 未走 hidden ? null : …（盲盘行泄露账面/差异）`);
    }
    if (count(new RegExp(`\\.${getter}\\(`, 'g'), toLineDto) !== 1) {
      problems.push(`toLineDto 中 ${getter} 出现次数 != 1（疑有另一参数位裸传）`);
    }
  }

  // 行更新响应不得另开裸返回：必须 toLineDto(line, blindHidden(st))。
  if (!/\btoLineDto\s*\(\s*\w+\s*,\s*blindHidden\s*\(\s*\w+\s*\)\s*\)/.test(doUpdateLine)) {
    problems.push('doUpdateLine 返回未走 toLineDto(line, blindHidden(st))（更新响应可能裸传账面）');
  }

  // DTO 可空性：record 头部 bookQty/diffQty（及汇总 diffLineCount）须 Integer。
  const dtoHead = maskStrings(stripComments(dto)).split(/\{\s*\n/)[0];
  const lineHead = maskStrings(stripComments(lineDto)).split(/\{\s*\n/)[0];
  for (const field of ['bookQty', 'diffQty', 'diffLineCount']) {
    if (!new RegExp(`\\bInteger\\s+${field}\\b`).test(dtoHead)) {
      problems.push(`StocktakeDto.${field} 不是 Integer（不可为 null，盲盘无法隐藏）`);
    }
  }
  for (const field of ['bookQty', 'diffQty']) {
    if (!new RegExp(`\\bInteger\\s+${field}\\b`).test(lineHead)) {
      problems.push(`StocktakeLineDto.${field} 不是 Integer（不可为 null，盲盘无法隐藏）`);
    }
  }
  return problems;
}

function fail(msg) {
  console.error(`${TAG} FAIL: ${msg}`);
  process.exit(1);
}

function main() {
  const sources = {};
  for (const [k, rel] of Object.entries(FILES)) {
    const file = join(ROOT, rel);
    if (!existsSync(file)) fail(`找不到 ${rel}（扫描面塌陷，fail-closed）`);
    sources[k] = readFileSync(file, 'utf8');
    if (Buffer.byteLength(sources[k], 'utf8') < MIN_BYTES[k]) {
      fail(`${rel} 过小（疑似截断/占位，fail-closed）`);
    }
  }
  const problems = problemsInSources(sources);
  if (problems.length) fail(`${problems.length} 处违规：\n  - ${problems.join('\n  - ')}`);
  console.log(`${TAG} OK：盲盘未完成 bookQty/diffQty/diffLineCount 掩码锚点齐全`);
}

if (import.meta.url === pathToFileURL(process.argv[1] || '').href) {
  main();
}
