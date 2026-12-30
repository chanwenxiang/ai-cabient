#!/usr/bin/env node
/**
 * 门禁：退款责任方 responsibilityParty / 原因代码 reasonCode 必须全链传播，
 * 不得在批量层或幂等重放时被丢弃/改写。
 *
 * 背景（2026-12-29 修复，V661）：平台责任退款此前责任方/reasonCode 未下发，
 * 成本被记到商户头上；批量退款落库不存两字段、逐单透传丢失；幂等指纹不含
 * 责任方，同键重放可改写成本归属。修法：批量落库两字段 + 逐单透传 +
 * 重放异参比对（同键异参 409）+ 单笔首次上下文指纹比对。
 *
 * 判据（剥注释与字符串后判定，命名文件缺失即红）：
 *   BatchRefundService：
 *     B1 落库：setResponsibilityParty( 与 setReasonCode( 均存在；
 *     B2 重放异参比对：Objects.equals(…responsibilityParty()…getResponsibilityParty())
 *        与 reasonCode 同型比对均存在；
 *     B3 逐单透传：同一语句内同时出现 getResponsibilityParty() 与 getReasonCode()；
 *     B4 reasonCode 归一：normalizeReasonCode 走 RefundReasonCode.parse 且未知码 throw。
 *   SettlementPartialRefundService：
 *     S1 指纹入口签名同时带 responsibilityParty 与 reasonCode 参数；
 *     S2 重放异参校验：两字段各自与首次上下文 ctx 比对且不一致 throw；
 *     S3 成本归属下游：adjustSplitAfterPartialRefund 调用带 responsibilityParty。
 *   R0 锚点下限：以上 7 组锚点缺一即红（方法改名/传播链被拆不静默绿）。
 *
 * 不判：责任方取值的业务正确性（谁该担责是产品口径，归单测/验收）；
 * 本门禁只钉「字段不丢、不被重放改写」的传播形状。
 *
 * 用法：node scripts/check-refund-responsibility-reasoncode-propagation.mjs
 * 负向夹具：scripts/check-refund-responsibility-reasoncode-propagation.test.mjs
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

// 中危 66 同族清理（2026-12-30）：扫描根固定为仓根，不接受 GATE_ROOT
// 环境变量改根（CI 可被改指假树假绿）；夹具走 evaluate(root) 注入沙箱。
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-refund-responsibility-reasoncode-propagation]';
const BATCH_FILE =
  'services/trade-service/src/main/java/com/aicabinet/trade/service/BatchRefundService.java';
const SETTLE_FILE =
  'services/trade-service/src/main/java/com/aicabinet/trade/service/SettlementPartialRefundService.java';

/** 剥注释与字符串/字符字面量（等长，保行号）；CRLF 先归一。 */
export function maskCode(src) {
  const s = src.replace(/\r\n?/g, '\n');
  const out = s.split('');
  let state = 'code';
  for (let i = 0; i < s.length; i++) {
    const c = s[i];
    const n = s[i + 1];
    if (state === 'code') {
      if (c === '/' && n === '/') {
        out[i] = out[i + 1] = ' ';
        state = 'line';
        i++;
      } else if (c === '/' && n === '*') {
        out[i] = out[i + 1] = ' ';
        state = 'block';
        i++;
      } else if (c === '"' && s.startsWith('"""', i)) {
        state = 'text';
        i += 2;
      } else if (c === '"') state = 'string';
      else if (c === "'") state = 'char';
    } else if (state === 'line') {
      if (c === '\n') state = 'code';
      else out[i] = ' ';
    } else if (state === 'block') {
      if (c === '*' && n === '/') {
        out[i] = out[i + 1] = ' ';
        state = 'code';
        i++;
      } else if (c !== '\n') out[i] = ' ';
    } else if (state === 'text') {
      if (c === '"' && s.startsWith('"""', i)) {
        state = 'code';
        i += 2;
      } else if (c !== '\n') out[i] = ' ';
    } else {
      const q = state === 'string' ? '"' : "'";
      if (c === '\\') {
        out[i] = ' ';
        if (n && n !== '\n') {
          out[i + 1] = ' ';
          i++;
        }
      } else if (c === q || c === '\n') state = 'code';
      else out[i] = ' ';
    }
  }
  return out.join('');
}

function methodBody(code, nameRe) {
  const m = nameRe.exec(code);
  if (!m) return null;
  const open = code.indexOf('{', m.index);
  if (open < 0) return null;
  let depth = 0;
  for (let i = open; i < code.length; i++) {
    if (code[i] === '{') depth++;
    else if (code[i] === '}') {
      depth--;
      if (depth === 0) return code.slice(open, i + 1);
    }
  }
  return null;
}

export function judgeBatch(rel, rawSrc) {
  const code = maskCode(rawSrc);
  const problems = [];
  if (!/\.setResponsibilityParty\s*\(/.test(code)) {
    problems.push(`B1 ${rel}: 批量落库缺 setResponsibilityParty——责任方不落库，成本归属丢失`);
  }
  if (!/\.setReasonCode\s*\(/.test(code)) {
    problems.push(`B1 ${rel}: 批量落库缺 setReasonCode——原因代码不落库，回库口径丢失`);
  }
  // setter 锚点在场但传 null/空串 = 没落库（2026-12-30 语义夹具补）
  for (const setter of ['setResponsibilityParty', 'setReasonCode']) {
    if (new RegExp(`\\.${setter}\\s*\\(\\s*(?:null|"")\\s*\\)`).test(code)) {
      problems.push(`B1 ${rel}: ${setter}(null/空串)——锚点在场但字段未落库，成本归属丢失`);
    }
  }
  if (
    !/Objects\.equals\s*\([^;]*responsibilityParty\s*\(\s*\)[^;]*getResponsibilityParty\s*\(\s*\)/.test(
      code
    )
  ) {
    problems.push(`B2 ${rel}: 幂等重放未比对 responsibilityParty——同键可改写成本归属`);
  }
  if (!/Objects\.equals\s*\([^;]*reasonCode\s*\(\s*\)[^;]*getReasonCode\s*\(\s*\)/.test(code)) {
    problems.push(`B2 ${rel}: 幂等重放未比对 reasonCode——同键可改写回库/成本口径`);
  }
  // 比对必须取反拦截（!equals 才 throw）；正形态 equals 进 throw 分支 = 同参被拦、异参放行
  for (const field of ['responsibilityParty', 'reasonCode']) {
    const getter = field === 'responsibilityParty' ? 'getResponsibilityParty' : 'getReasonCode';
    const hasEquals = new RegExp(
      `Objects\\.equals\\s*\\([^;]*${field}\\s*\\(\\s*\\)[^;]*${getter}\\s*\\(\\s*\\)`
    ).test(code);
    const hasNegated = new RegExp(
      `!\\s*(?:[\\w.]+\\.)?Objects\\.equals\\s*\\([^;]*${field}\\s*\\(\\s*\\)[^;]*${getter}\\s*\\(\\s*\\)`
    ).test(code);
    if (hasEquals && !hasNegated) {
      problems.push(
        `B2 ${rel}: ${field} 重放比对未取反拦截（须 !Objects.equals 异参才 throw）——同参被拦、异参改写放行`
      );
    }
  }
  const statements = code.split(';');
  if (
    !statements.some(
      (st) =>
        !/Objects\.equals\s*\(/.test(st) &&
        /getResponsibilityParty\s*\(\s*\)/.test(st) &&
        /getReasonCode\s*\(\s*\)/.test(st)
    )
  ) {
    problems.push(
      `B3 ${rel}: 无同一语句同时透传 getResponsibilityParty()+getReasonCode()——逐单透传丢失`
    );
  }
  const normalize = methodBody(code, /\bnormalizeReasonCode\s*\(\s*String\s+\w+\s*\)/);
  if (!normalize) {
    problems.push(`B4 ${rel}: 找不到 normalizeReasonCode——reasonCode 归一入口被删判红`);
  } else {
    if (!/RefundReasonCode\.parse\s*\(/.test(normalize)) {
      problems.push(`B4 ${rel}: normalizeReasonCode 未走 RefundReasonCode.parse 单源校验`);
    }
    if (!/(?:\bthrow\b|\borElseThrow\s*\()/.test(normalize)) {
      problems.push(`B4 ${rel}: normalizeReasonCode 未知码不 throw/orElseThrow——脏码静默落库`);
    }
  }
  return problems;
}

export function judgeSettle(rel, rawSrc) {
  const code = maskCode(rawSrc);
  const problems = [];
  if (
    !/\bString\s+responsibilityParty\s*,\s*String\s+reasonCode\s*\)/.test(code) &&
    !/\bString\s+reasonCode\s*,\s*String\s+responsibilityParty\s*\)/.test(code)
  ) {
    problems.push(
      `S1 ${rel}: 无同时带 responsibilityParty+reasonCode 参数的指纹入口签名——传播链断裂`
    );
  }
  const respCheck =
    /responsibilityParty[^;{}]*equalsIgnoreCase\s*\(\s*ctx\.responsibilityParty\s*\(\s*\)/.test(
      code
    );
  const reasonCheck = /reasonCode[^;{}]*equalsIgnoreCase\s*\(\s*ctx\.reasonCode\s*\(\s*\)/.test(
    code
  );
  if (!respCheck) {
    problems.push(`S2 ${rel}: 重放未与首次上下文比对 responsibilityParty——同键可改写成本归属`);
  }
  if (!reasonCheck) {
    problems.push(`S2 ${rel}: 重放未与首次上下文比对 reasonCode——同键可改写回库/成本口径`);
  }
  if ((respCheck || reasonCheck) && !/\bthrow\b/.test(code)) {
    problems.push(`S2 ${rel}: 异参比对后无 throw——比对不拦截等于没比`);
  }
  // 比对须取反（!equalsIgnoreCase 异参才 throw）；正形态 = 同参被拦、异参放行
  for (const field of ['responsibilityParty', 'reasonCode']) {
    const hasCheck = field === 'responsibilityParty' ? respCheck : reasonCheck;
    const hasNegated = new RegExp(
      `!\\s*${field}[^;{}]*equalsIgnoreCase\\s*\\(\\s*ctx\\.${field}\\s*\\(\\s*\\)`
    ).test(code);
    if (hasCheck && !hasNegated) {
      problems.push(
        `S2 ${rel}: ${field} 重放比对未取反拦截（须 !equalsIgnoreCase 异参才 throw）——同参被拦、异参改写放行`
      );
    }
  }
  const adjust = /adjustSplitAfterPartialRefund\s*\(([^;]*?)\)\s*;/.exec(code);
  if (!adjust) {
    problems.push(`S3 ${rel}: 找不到 adjustSplitAfterPartialRefund 调用——成本归属下游锚点漂移判红`);
  } else if (!/responsibilityParty/.test(adjust[1])) {
    problems.push(
      `S3 ${rel}: adjustSplitAfterPartialRefund 未带 responsibilityParty——平台责任成本记到商户`
    );
  }
  return problems;
}

export function evaluate(root = ROOT) {
  const problems = [];
  const batchAbs = join(root, BATCH_FILE);
  if (!existsSync(batchAbs))
    problems.push(`R0 ${BATCH_FILE} 不存在——锚点文件缺失 fail-closed 判红`);
  else problems.push(...judgeBatch(BATCH_FILE, readFileSync(batchAbs, 'utf8')));
  const settleAbs = join(root, SETTLE_FILE);
  if (!existsSync(settleAbs))
    problems.push(`R0 ${SETTLE_FILE} 不存在——锚点文件缺失 fail-closed 判红`);
  else problems.push(...judgeSettle(SETTLE_FILE, readFileSync(settleAbs, 'utf8')));
  return problems;
}

const invokedDirectly =
  process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url));
if (invokedDirectly) {
  const problems = evaluate();
  if (problems.length) {
    console.error(`${TAG} FAIL：${problems.length} 项：`);
    for (const p of problems) console.error(`  - ${p}`);
    console.error('  正解：责任方/reasonCode 落库、逐单透传、重放异参比对三环齐全，不许单环删除。');
    process.exit(1);
  }
  console.log(`${TAG} OK：退款责任方/reasonCode 落库、透传、重放比对三环齐`);
}
