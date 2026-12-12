#!/usr/bin/env node
/**
 * 门禁：渠道查单/对账的**终态全集**必须在处理文件里有分支证据。
 *
 * 防的是 MA-617：`WeChatRefundReconciler` 原先只处理 `SUCCESS`/`ABNORMAL`，渠道终态 `CLOSED`
 * （退款单已关闭、钱没退）落进兜底 else ⇒ 退款永久悬挂，每分钟重扫还计数「查单推进 1 笔」，
 * 看起来像在推进。已修为 CLOSED 与 ABNORMAL 同构收口 + 未知终态报去重异常卡点。
 *
 * 判据（登记表 `scripts/channel-terminal-states.json` 的每个 case）：
 *   - `file` 必须存在（读不到 ⇒ 红，fail-closed）；
 *   - `terminals` 与 `nonTerminals` 不得有交集（自相矛盾 ⇒ 红）；
 *   - 源码**剥注释后**，`terminals` 里每个终态都要能找到处理分支证据：
 *       `"XXX".equals(` / `"XXX".equalsIgnoreCase(` / `equals("XXX")` / `equalsIgnoreCase("XXX")` /
 *       `case "XXX"` / 常量引用后跟 equals（`TRADE_SUCCESS.equals(...)` 之类）——
 *       判据落地为「该字符串字面量或该常量名出现在剥注释后的源码里」；
 *     缺任一终态 ⇒ 红并点名缺哪个；
 *   - `nonTerminals`（如 PROCESSING）若找不到显式跳过/continue 证据 ⇒ **只提示不判红**。
 *
 * 为什么判据这么窄（误报比漏报更糟）：本门禁只看「终态字面量/常量是否出现在处理文件里」，
 * 不做控制流分析——它拦的是「终态在代码里根本没出现」这种最粗的漏，而不是「出现了但收口不完整」。
 * 登记制：只登记**确实核实过终态全集**的渠道分支，拿不准的不登记（宁可少覆盖）。
 *
 * 负向验证：`node scripts/check-channel-terminal-coverage.test.mjs`
 *
 *   node scripts/check-channel-terminal-coverage.mjs
 */
import { existsSync, readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-channel-terminal-coverage]';
const REGISTRY = process.env.CHANNEL_TERMINAL_STATES_FILE
  ? resolve(ROOT, process.env.CHANNEL_TERMINAL_STATES_FILE)
  : join(ROOT, 'scripts', 'channel-terminal-states.json');

/** 剥 Java 注释（行 + 块），**保留字符串字面量**——本门禁的证据就是字面量。 */
export function maskJavaComments(src) {
  const out = src.split('');
  let i = 0;
  let st = 'code';
  while (i < src.length) {
    const c = src[i];
    const n = src[i + 1];
    if (st === 'code') {
      if (c === '"' || c === "'") {
        st = c;
      } else if (c === '/' && n === '/') {
        st = 'line';
        out[i] = ' ';
      } else if (c === '/' && n === '*') {
        st = 'block';
        out[i] = ' ';
        out[i + 1] = ' ';
        i += 2;
        continue;
      }
    } else if (st === '"' || st === "'") {
      if (c === '\\') {
        i += 2;
        continue;
      }
      if (c === st) st = 'code';
    } else if (st === 'line') {
      if (c === '\n') st = 'code';
      else out[i] = ' ';
    } else if (st === 'block') {
      if (c === '*' && n === '/') {
        out[i] = ' ';
        out[i + 1] = ' ';
        i += 2;
        st = 'code';
        continue;
      }
      if (c !== '\n') out[i] = ' ';
    }
    i++;
  }
  return out.join('');
}

const escapeRe = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');

/** 标识符里是否含该终态名（按非标识符字符定界：`TRADE_SUCCESS` / `WECHAT_TRADE_SUCCESS` 算，`NOTTRADESUCCESS` 不算）。 */
function tokenHas(token, terminal) {
  return new RegExp(`(?:^|[^A-Za-z0-9_$])${escapeRe(terminal)}(?:$|[^A-Za-z0-9_$])`).test(token);
}

/** 终态在源码里是否有分支证据（字面量出现，或常量引用后跟 equals / case 标签）。 */
export function hasTerminalEvidence(masked, terminal) {
  if (new RegExp(`"${escapeRe(terminal)}"`).test(masked)) return true;
  const receivers = /([A-Za-z_$][\w$]*)\s*\.\s*equals(?:IgnoreCase)?\s*\(/g;
  const args = /equals(?:IgnoreCase)?\s*\(\s*([A-Za-z_$][\w$]*)\s*\)/g;
  const labels = /\bcase\s+([A-Za-z_$][\w$]*)\s*:/g;
  for (const re of [receivers, args, labels]) {
    let m;
    while ((m = re.exec(masked))) {
      if (tokenHas(m[1], terminal)) return true;
    }
  }
  return false;
}

/** 非终态是否有显式跳过/continue 证据（只用于提示，不判红）。 */
export function hasSkipEvidence(masked, nonTerminal) {
  const spots = [];
  const lit = new RegExp(`"${escapeRe(nonTerminal)}"`, 'g');
  let m;
  while ((m = lit.exec(masked))) spots.push(m.index);
  const tok = /[A-Za-z_$][\w$]*/g;
  while ((m = tok.exec(masked))) {
    if (tokenHas(m[0], nonTerminal)) spots.push(m.index);
  }
  return spots.some((i) => /\b(?:continue|return|break)\b/.test(masked.slice(i, i + 400)));
}

/**
 * 纯判定：登记 cases × 源码读取器 ⇒ 违规与提示。
 * @param {object[]} cases 登记表 cases
 * @param {(file:string)=>string|null} readSource 读不到返回 null
 * @returns {{problems:string[], hints:string[], checked:number}}
 */
export function judge(cases, readSource) {
  const problems = [];
  const hints = [];
  if (!Array.isArray(cases) || cases.length === 0) {
    problems.push('登记表 cases 为空或不是数组——扫描面塌了（fail-closed）');
    return { problems, hints, checked: 0 };
  }
  let checked = 0;
  cases.forEach((c, i) => {
    const label = `case#${i + 1} ${c && c.channel ? c.channel : '(未命名渠道)'}`;
    if (!c || typeof c !== 'object') {
      problems.push(`${label}：条目不是对象`);
      return;
    }
    if (
      !c.channel ||
      !c.field ||
      !Array.isArray(c.terminals) ||
      c.terminals.length === 0 ||
      !c.file
    ) {
      problems.push(`${label}：缺 channel / field / terminals（非空数组）/ file`);
      return;
    }
    const terminals = c.terminals.map(String);
    const nonTerminals = Array.isArray(c.nonTerminals) ? c.nonTerminals.map(String) : [];
    const overlap = terminals.filter((t) => nonTerminals.includes(t));
    if (overlap.length) {
      problems.push(`${label}：terminals 与 nonTerminals 自相矛盾（都含 ${overlap.join('、')}）`);
      return;
    }
    const src = readSource(c.file);
    if (typeof src !== 'string') {
      problems.push(`${label}：登记的 file 读不到 ${c.file}（fail-closed）`);
      return;
    }
    checked += 1;
    const masked = maskJavaComments(src);
    const missing = terminals.filter((t) => !hasTerminalEvidence(masked, t));
    if (missing.length) {
      problems.push(
        `${label}：${c.file} 缺渠道终态处理分支证据 —— ${missing.join('、')}` +
          `（终态落进兜底分支 = 该状态永久悬挂）`
      );
    }
    for (const nt of nonTerminals) {
      if (!hasSkipEvidence(masked, nt)) {
        hints.push(
          `${label}：${c.file} 对非终态 ${nt} 没有显式跳过/continue 证据（仅提示，不判红）`
        );
      }
    }
  });
  return { problems, hints, checked };
}

const isCli =
  process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url));
if (isCli) await main();

async function main() {
  function fail(msg) {
    console.error(`${TAG} FAIL: ${msg}`);
    process.exit(1);
  }

  if (!existsSync(REGISTRY)) fail(`登记表缺失 ${REGISTRY}`);
  let registry;
  try {
    registry = JSON.parse(readFileSync(REGISTRY, 'utf8'));
  } catch (e) {
    fail(`登记表解析失败：${e instanceof Error ? e.message : e}`);
  }
  if (!registry || typeof registry !== 'object' || Array.isArray(registry)) {
    fail('登记表必须是 { "cases": [...] } 对象');
  }

  const readSource = (file) => {
    const abs = resolve(ROOT, file);
    if (!existsSync(abs)) return null;
    try {
      return readFileSync(abs, 'utf8');
    } catch {
      return null;
    }
  };

  const { problems, hints, checked } = judge(registry.cases, readSource);
  for (const h of hints) console.warn(`${TAG} 提示 ${h}`);
  if (problems.length) {
    for (const p of problems) console.error(`${TAG} FAIL ${p}`);
    fail(
      `${problems.length} 项违规。` +
        `\n正解：给缺的终态补同构收口分支（落终态 + 告警），别让它落进兜底 else；` +
        `若该渠道分支确实不归本文件处理，则从登记表里删掉这个 case（只登记核实过终态全集的）。`
    );
  }
  console.log(
    `${TAG} OK：登记 ${Array.isArray(registry.cases) ? registry.cases.length : 0} 个渠道 case、` +
      `实扫 ${checked} 个文件，终态分支证据齐全` +
      (hints.length ? `；另有 ${hints.length} 条非终态提示` : '')
  );
}
