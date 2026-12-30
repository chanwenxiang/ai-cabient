#!/usr/bin/env node
/**
 * 门禁：资金守卫**可选注入**时缺失必须 fail-closed，禁止「没装配就跳过守卫」。
 *
 * 背景（2026-12-29 修复两例同族）：
 *   - 客服动钱守卫 CsMoneyGuardService 可选注入，缺失时动钱入口直接放行；
 *   - 线长提现备付 gate：PlatformFundService 可选注入，缺失时
 *     `if (platformFundService != null) gate...` 整段跳过 ⇒ 无限额出款。
 * 修法都是显式 `field == null` 分支拦截（保留原状态/抛错），绝不因守卫缺失放行资金。
 *
 * 判据（扫 services/**\/src/main/java，剥注释与字符串后判定）：
 *   R1 可选注入的资金守卫声明（@Autowired(required=false) setter/字段、
 *      ObjectProvider<T>/Optional<T>、@Nullable 字段，T 为资金守卫类型）
 *      至少 MIN_DECLS 处——扫不到即红（声明被改名/扫描面塌陷不假绿）；
 *   R2 禁 skip 形态：`if (field != null) { field.xxx() }` 无 else 拦截分支、
 *      `field != null && field.xxx()` 短路跳过、
 *      `field == null ? <放行值> : field.xxx()` 三元 fail-open；
 *   R3 每个可选守卫字段必须有 fail-closed 出口：同文件存在 `field == null`
 *      显式分支，或存在未被 `!= null` 包裹的直接调用（缺失即 NPE 抛错，
 *      同样 fail-closed）；字段声明了却从不调用也红（死守卫/锚点漂移）。
 *
 * 不纳管：构造器必注入的守卫（缺失启动即失败，天然 fail-closed）；
 * 非资金类型的可选注入（告警/通知等缺失只降级可见性，不放行资金）。
 *
 * 用法：node scripts/check-money-guard-optional-injection-fail-closed.mjs
 * 负向夹具：scripts/check-money-guard-optional-injection-fail-closed.test.mjs
 */
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

// 中危 66 同族清理（2026-12-30）：扫描根固定为仓根，不接受 GATE_ROOT
// 环境变量改根（CI 可被改指假树假绿）；夹具走 evaluate(root) 注入沙箱。
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-money-guard-optional-injection-fail-closed]';
const MIN_DECLS = 2;
const MONEY_TYPE =
  '(?:CsMoneyGuard\\w*|\\w*MoneyGuard\\w*|PlatformFundService|PromotionCostBearerGuard|PointsClawbackGuardService)';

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

function walkJava(dir, out = []) {
  if (!existsSync(dir)) return out;
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) walkJava(p, out);
    else if (name.endsWith('.java') && p.replace(/\\/g, '/').includes('/src/main/java/'))
      out.push(p);
  }
  return out;
}

/** 找可选注入的资金守卫声明，返回 [{type, field}]。 */
export function findOptionalMoneyGuards(code) {
  const decls = [];
  const seen = new Set();
  const add = (type, field) => {
    const key = `${type}:${field}`;
    if (field && !seen.has(key)) {
      seen.add(key);
      decls.push({ type, field });
    }
  };
  // @Autowired(required = false) setter / 字段（注解可带全限定名，中间可夹其它注解）
  const autowired = new RegExp(
    `@(?:[\\w.]+\\.)?Autowired\\s*\\(\\s*required\\s*=\\s*false\\s*\\)[\\s\\S]{0,300}?` +
      `(?:void\\s+set\\w+\\s*\\(\\s*(${MONEY_TYPE})\\s+(\\w+)\\s*\\)|(${MONEY_TYPE})\\s+(\\w+)\\s*[;=])`,
    'g'
  );
  for (const m of code.matchAll(autowired)) add(m[1] || m[3], m[2] || m[4]);
  // ObjectProvider<T> / Optional<T> 字段
  const provider = new RegExp(
    `\\b(?:ObjectProvider|Optional)\\s*<\\s*(${MONEY_TYPE})\\s*>\\s+(\\w+)\\s*[;=]`,
    'g'
  );
  for (const m of code.matchAll(provider)) add(m[1], m[2]);
  // @Nullable T field
  const nullable = new RegExp(
    `@(?:[\\w.]+\\.)?Nullable\\b[\\s\\S]{0,120}?\\b(${MONEY_TYPE})\\s+(\\w+)\\s*[;=]`,
    'g'
  );
  for (const m of code.matchAll(nullable)) add(m[1], m[2]);
  return decls;
}

/** 从 openIdx（指向 `{`）取配平块，返回 [块文本, 结束下标]；不配平返回 [null, -1]。 */
function balancedBlock(code, openIdx) {
  let depth = 0;
  for (let i = openIdx; i < code.length; i++) {
    if (code[i] === '{') depth++;
    else if (code[i] === '}') {
      depth--;
      if (depth === 0) return [code.slice(openIdx, i + 1), i];
    }
  }
  return [null, -1];
}

const esc = (s) => s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
/**
 * 决策类守卫方法：缺失跳过 = 放行资金。清理类（release/markExecuted/record*）
 * 在已 fail-closed 的前提下用 `!= null` 包裹是合法形态（CouponService 实证），不判。
 */
const DECISION_METHOD =
  '(?:gate|reserve|require|check|assert|authorize|validate|ensure|permit|freeze)\\w*';

/** 单文件判据，返回问题列表。 */
export function judgeFile(rel, rawSrc) {
  const code = maskCode(rawSrc);
  const problems = [];
  const decls = findOptionalMoneyGuards(code);
  for (const { type, field } of decls) {
    const f = esc(field);
    const calls = [...code.matchAll(new RegExp(`\\b${f}\\s*\\.\\s*\\w+\\s*\\(`, 'g'))];
    // setter 体内 this.field = field 不是调用；ObjectProvider 的 getIfAvailable 等算调用
    if (calls.length === 0) {
      problems.push(`R3 ${rel}: 可选资金守卫 ${type} ${field} 声明后从不调用——死守卫或锚点漂移`);
      continue;
    }
    // R2a 短路跳过：field != null && field.xxx()
    if (
      new RegExp(
        `\\b${f}\\s*!=\\s*null\\s*&&[^;{}]*\\b${f}\\s*\\.\\s*${DECISION_METHOD}\\s*\\(`
      ).test(code)
    ) {
      problems.push(`R2 ${rel}: ${field} 用 \`!= null && ${field}.…\` 短路跳过守卫（缺失即放行）`);
    }
    // R2d 或短路 fail-open：field == null || field.xxx()（缺失直接放行）
    if (
      new RegExp(
        `\\b${f}\\s*==\\s*null\\s*\\|\\|[^;{}]*\\b${f}\\s*\\.\\s*${DECISION_METHOD}\\s*\\(`
      ).test(code)
    ) {
      problems.push(
        `R2 ${rel}: ${field} 用 \`== null || ${field}.…\` 或短路跳过守卫（缺失即放行）`
      );
    }
    // R2e 缺失返回放行值：if (field == null) return true;
    if (
      new RegExp(
        `\\bif\\s*\\(\\s*${f}\\s*==\\s*null\\b[^)]*\\)\\s*\\{?\\s*return\\s+true\\s*;`
      ).test(code)
    ) {
      problems.push(`R2 ${rel}: ${field} 缺失时 return true 放行——守卫未装配不得判通过`);
    }
    // R2b 三元 fail-open：field == null ? true/Optional.empty()/null/0 : field.xxx()
    if (
      new RegExp(
        `\\b${f}\\s*==\\s*null\\s*\\?\\s*(?:true|Optional\\.empty\\s*\\(\\s*\\)|null|0)\\s*:[^;]*\\b${f}\\s*\\.\\s*${DECISION_METHOD}\\s*\\(`
      ).test(code)
    ) {
      problems.push(`R2 ${rel}: ${field} 三元 \`== null ? 放行值 : ${field}.…\` fail-open`);
    }
    // R2c if (field != null) { field.xxx() } 且无 else 拦截（throw/return）
    let guardedCallIdx = new Set();
    const ifRe = new RegExp(`\\bif\\s*\\(\\s*${f}\\s*!=\\s*null\\b[^)]*\\)`, 'g');
    for (const m of code.matchAll(ifRe)) {
      let i = m.index + m[0].length;
      while (i < code.length && /\s/.test(code[i])) i++;
      let thenText;
      let thenEnd;
      if (code[i] === '{') {
        const [block, end] = balancedBlock(code, i);
        if (block == null) {
          problems.push(`R2 ${rel}: ${field} 的 != null 分支大括号不配平——fail-closed 判红`);
          continue;
        }
        thenText = block;
        thenEnd = end;
      } else {
        const semi = code.indexOf(';', i);
        if (semi < 0) continue;
        thenText = code.slice(i, semi + 1);
        thenEnd = semi;
      }
      const innerCalls = [
        ...thenText.matchAll(new RegExp(`\\b${f}\\s*\\.\\s*${DECISION_METHOD}\\s*\\(`, 'g'))
      ];
      if (innerCalls.length === 0) continue;
      for (const c of calls) {
        if (c.index > m.index && c.index <= thenEnd) guardedCallIdx.add(c.index);
      }
      const after = code.slice(thenEnd + 1, thenEnd + 400);
      const elseMatch = /^\s*else\b/.exec(after);
      let elseBlocks = false;
      if (elseMatch) {
        const elseStart = thenEnd + 1 + elseMatch[0].length;
        let j = elseStart;
        while (j < code.length && /\s/.test(code[j])) j++;
        let elseText = '';
        if (code[j] === '{') {
          const [block] = balancedBlock(code, j);
          elseText = block || '';
        } else {
          const semi = code.indexOf(';', j);
          elseText = semi < 0 ? '' : code.slice(j, semi + 1);
        }
        // else 里 return true 是放行不是拦截（2026-12-30 语义夹具补）
        elseBlocks =
          /\bthrow\b/.test(elseText) ||
          (/\breturn\b/.test(elseText) && !/\breturn\s+true\s*;/.test(elseText));
      }
      if (!elseBlocks) {
        problems.push(
          `R2 ${rel}: \`if (${field} != null) { ${field}.… }\` 无 else 拦截——守卫未装配时整段跳过放行资金`
        );
      }
    }
    // R3 fail-closed 出口：显式 == null 分支，或未被 != null 包裹的直接调用
    const hasNullBranch = new RegExp(`\\b${f}\\s*==\\s*null\\b`).test(code);
    const decisionCalls = calls.filter((c) =>
      new RegExp(`^${f}\\s*\\.\\s*${DECISION_METHOD}\\s*\\(`).test(code.slice(c.index))
    );
    if (decisionCalls.length === 0) {
      problems.push(
        `R3 ${rel}: ${field} 从不调用决策类守卫方法（gate/reserve/require/check…）——守卫不决策等于没装`
      );
    }
    const hasUnguardedCall = decisionCalls.some((c) => !guardedCallIdx.has(c.index));
    if (!hasNullBranch && !hasUnguardedCall) {
      problems.push(
        `R3 ${rel}: ${field} 全部调用都被 != null 包裹且无 == null 拦截分支——缺失即放行`
      );
    }
  }
  return { decls, problems };
}

export function evaluate(root = ROOT) {
  const files = walkJava(join(root, 'services'));
  const problems = [];
  let declCount = 0;
  if (files.length === 0) {
    return [`R1 扫描面为空：${join(root, 'services')} 下无 src/main/java 文件——fail-closed 判红`];
  }
  for (const file of files) {
    const rel = relative(root, file).replace(/\\/g, '/');
    let src;
    try {
      src = readFileSync(file, 'utf8');
    } catch (e) {
      problems.push(`R1 ${rel} 读不到（${e.code || e.message}）——fail-closed 判红`);
      continue;
    }
    const r = judgeFile(rel, src);
    declCount += r.decls.length;
    problems.push(...r.problems);
  }
  if (declCount < MIN_DECLS) {
    problems.push(
      `R1 可选注入资金守卫声明仅 ${declCount} 处（下限 ${MIN_DECLS}）——声明被改名/扫描面塌陷，判据失效判红`
    );
  }
  return problems;
}

const invokedDirectly =
  process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url));
if (invokedDirectly) {
  const problems = evaluate();
  if (problems.length) {
    console.error(`${TAG} FAIL：${problems.length} 项：`);
    for (const p of problems) console.error(`  - ${p}`);
    console.error('  正解：守卫缺失走显式 == null 拦截分支（抛错/保留原状态），或改构造器必注入。');
    process.exit(1);
  }
  console.log(`${TAG} OK：可选注入资金守卫缺失均 fail-closed，无 skip 放行形态`);
}
