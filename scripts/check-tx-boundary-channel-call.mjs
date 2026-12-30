#!/usr/bin/env node
/**
 * 门禁：渠道 HTTP 不得留在 `@Transactional` 方法体里（F3b）。
 *
 * 为什么需要静态判据：渠道扣款/退款/建单都是**外部事实**——HTTP 返回成功后本地事务仍可能
 * 回滚，于是「钱已动、账没有」。F3a 用 CHARGE_PENDING 痕迹 + after-commit 收口把这条缝变成
 * 可巡检；本门禁负责**不再新增**这类调用形态，存量按 `tx-boundary-channel-call-baseline.json`
 * 带理由登记（棘轮只降不升）。
 *
 * 判据：
 *   R1 `@Transactional` 方法体（含 1 跳同类调用展开：self./this. 前缀与裸调用，
 *      裸调用仅展开同文件内确有定义的方法）出现渠道客户端/资金调用 → 红；
 *      afterCommit 延迟回调（scheduleAfterCommit lambda / 匿名同步 afterCommit）不算事务内执行
 *   R2 基线里登记的方法必须仍真实存在且仍命中 R1（防止修完后忘记摘豁免，变永久免检）
 *   R3 扫描面自检：`@Transactional` 方法数 / 渠道调用数低于下限即报「扫描面塌了」
 *
 * 注意：扫源码前统一 maskComments()（等长空格保行号），否则注释里的示例调用会造假红。
 *
 * 用法：
 *   node scripts/check-tx-boundary-channel-call.mjs
 *   node scripts/check-tx-boundary-channel-call.mjs --self-test
 *   GATE_ROOT=<sandbox> node scripts/check-tx-boundary-channel-call.mjs
 */
import { existsSync, readFileSync, statSync, readdirSync } from 'node:fs';
import { dirname, join, resolve, relative } from 'node:path';
import { fileURLToPath } from 'node:url';

// 扫描根固定仓根（2026-12-30 gate-root-env-ban）：不接受环境变量改根
// （CI 可被改指假树假绿）；夹具走 evaluate(root)/checkBaseline(offenders, root)
// 注入沙箱根，相对路径口径与真仓一致。
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const srcDirOf = (root) => join(root, 'services', 'trade-service', 'src', 'main', 'java');
const baselineOf = (root) => join(root, 'scripts', 'tx-boundary-channel-call-baseline.json');

/** 等长空格覆盖注释和字符串字面量，避免注释里的示例/字面量里的 URL 触发假红。 */
export function maskComments(src) {
  const out = src.split('');
  let i = 0;
  let state = 'code';
  while (i < src.length) {
    const c = src[i];
    const n = src[i + 1];
    if (state === 'code') {
      if (c === '"') state = 'str';
      else if (c === "'") state = 'chr';
      else if (c === '/' && n === '/') {
        state = 'line';
        // 行注释的首个 '/' 必须当场涂掉：下一轮才进 line 分支，漏这一个字符会
        // 让 `// client.fetch()` 残留一个 `client`，判据把注释当真代码（夹具实测）。
        out[i] = ' ';
      } else if (c === '/' && n === '*') {
        state = 'block';
        out[i] = ' ';
        out[i + 1] = ' ';
        i += 2;
        continue;
      }
    } else if (state === 'line') {
      if (c === '\n') state = 'code';
      else out[i] = ' ';
    } else if (state === 'block') {
      if (c === '*' && n === '/') {
        out[i] = ' ';
        out[i + 1] = ' ';
        i += 2;
        state = 'code';
        continue;
      }
      if (c !== '\n') out[i] = ' ';
    } else if (state === 'str') {
      if (c === '\\') {
        out[i] = ' ';
        if (i + 1 < out.length) out[i + 1] = ' ';
        i += 2;
        continue;
      }
      if (c === '"') state = 'code';
      else if (c !== '\n') out[i] = ' ';
    } else if (state === 'chr') {
      if (c === '\\') {
        out[i] = ' ';
        if (i + 1 < out.length) out[i + 1] = ' ';
        i += 2;
        continue;
      }
      if (c === "'") state = 'code';
      else if (c !== '\n') out[i] = ' ';
    }
    i++;
  }
  return out.join('');
}

/** 渠道调用的形态：明确列举，而不是 `.*Client` 通配（通配会把本地 DTO Client 也算进来）。 */
const CHANNEL_METHOD_CALL =
  /\b(?:chargeOrderWithPlan|chargeOrder|submitChannelCharge|refundOrder|refundAmount|completeWechatOrderForSession|createServiceOrder)\s*\(/g;
/** 字段名不一定叫 xxxClient：如 AdRevenueSyncService 的字段就叫 client，须从字段声明反查类型。 */
const CLIENT_FIELD_RE =
  /\b(?:private|protected|public)\s+(?:final\s+)?(?:[A-Za-z0-9_]+\.)*([A-Z][A-Za-z0-9_]*Client)\s+(\w+)\s*[;=]/g;

export function clientFieldNames(src) {
  return [...new Set([...src.matchAll(CLIENT_FIELD_RE)].map((m) => m[2]))];
}

const METHOD_RE =
  /@Transactional\b[\s\S]{0,500}?\b(?:public|private|protected|static|\s)+[\w<>\[\],\s.?]+\s+(\w+)\s*\(([^)]*)\)\s*\{/g;
const SELF_CALL_RE = /\b(?:self|this)\s*\.\s*(\w+)\s*\(/g;
/** 裸调用候选：标识符后直接跟 `(`。是否真展开由 selfCallSites 按同文件定义过滤。 */
const BARE_CALL_RE = /\b([A-Za-z_$][\w$]*)\s*\(/g;
/** 裸调用里不是方法调用的关键字（控制流/构造/断言），永不展开。 */
const NON_CALL_KEYWORDS = new Set([
  'if',
  'for',
  'while',
  'switch',
  'catch',
  'synchronized',
  'return',
  'throw',
  'new',
  'assert',
  'else',
  'do',
  'try',
  'instanceof',
  'super',
  'this'
]);
/** 展开深度上限：只展开 1 跳。被展开的方法体只查直调渠道，不再递归展开，
 *  自递归/互递归因此不会死循环；2 跳链是已知盲区，不靠加深换误报面。 */
const MAX_EXPANSION_HOPS = 1;

function walk(dir, out = []) {
  if (!existsSync(dir)) return out;
  for (const name of readdirSync(dir)) {
    const p = join(dir, name);
    if (statSync(p).isDirectory()) walk(p, out);
    else if (name.endsWith('.java')) out.push(p);
  }
  return out;
}

/** 返回方法体（含大括号配对），以及方法内的 self 调用名。 */
export function methodBody(src, openBraceIndex) {
  let depth = 0;
  for (let i = openBraceIndex; i < src.length; i++) {
    if (src[i] === '{') depth++;
    else if (src[i] === '}') {
      depth--;
      if (depth === 0) return src.slice(openBraceIndex + 1, i);
    }
  }
  return src.slice(openBraceIndex + 1);
}

/** 形参个数（顶层逗号计数，泛型/数组里的逗号不算）；可变参单独标记。 */
export function paramArity(params) {
  const text = (params || '').trim();
  if (!text) return { arity: 0, variadic: false };
  let depth = 0;
  let count = 1;
  for (const c of text) {
    if (c === '<' || c === '(' || c === '[') depth++;
    else if (c === '>' || c === ')' || c === ']') depth--;
    else if (c === ',' && depth === 0) count++;
  }
  return { arity: count, variadic: text.includes('...') };
}

/**
 * 收集某个文件里所有方法的 body，供 1 跳同类展开。
 * 返回 Map<方法名, [{ body, arity, variadic }]>：同名重载保留全部，
 * 展开时按实参个数选重载，避免「调的是无渠道重载、却按有渠道重载判红」。
 * 含包内（无修饰符）方法——裸调用最常见的就是 private/包内 helper，
 * 只认 public/private/protected 会让包内 helper 成为新的盲区。
 */
export function allMethodBodies(src) {
  const map = new Map();
  const seenBrace = new Set();
  const add = (name, params, openBraceIndex) => {
    if (NON_CALL_KEYWORDS.has(name) || seenBrace.has(openBraceIndex)) return;
    seenBrace.add(openBraceIndex);
    const entry = { body: methodBody(src, openBraceIndex), ...paramArity(params) };
    if (!map.has(name)) map.set(name, []);
    map.get(name).push(entry);
  };
  // 带访问修饰符的方法（不限行首，兼容紧凑写法）。
  const withModifier =
    /\b(?:public|private|protected)\s+[\w<>\[\],\s.?]+\s+(\w+)\s*\(([^)]*)\)\s*(?:throws[^{;]+)?\{/g;
  let m;
  while ((m = withModifier.exec(src))) add(m[1], m[2], withModifier.lastIndex - 1);
  // 包内方法：无访问修饰符，必须锚定行首且形参表干净，
  // 否则 `return foo(x -> {`、`else if (x) {` 这类语句会被误认成方法声明。
  const packagePrivate =
    /^[ \t]*(?:@\w+(?:\([^)]*\))?[ \t]*\r?\n[ \t]*)?(?:(?:static|final|synchronized|abstract|native|strictfp|default)\s+)*(?:<[^>{}]+>\s+)?[\w$]+(?:\s*<[^>{}]*>)?(?:\s*\[\s*\])*\s+(\w+)\s*\(([^(){};=]*)\)\s*(?:throws[^{;]+)?\{/gm;
  while ((m = packagePrivate.exec(src))) add(m[1], m[2], packagePrivate.lastIndex - 1);
  return map;
}

export function channelCalls(body, clientFields = []) {
  const hits = [...body.matchAll(CHANNEL_METHOD_CALL)].map((m) => m[0].trim());
  if (clientFields.length) {
    // 类型名直接调用（静态工具）与字段名调用（实例客户端）都要认。
    const re = new RegExp('\\b(?:' + clientFields.join('|') + ')\\s*\\.\\s*\\w+\\s*\\(', 'g');
    hits.push(
      ...[...body.matchAll(re)]
        // 本地能力探测豁免（M-12 收紧）：仅**零参**的 is/has/get/resolve/uses 谓词
        // （如 alipayPayClient.isConfigured()）不发外部动作；带参的 getXxx(id)/
        // resolveXxx(x)/usesXxx(x) 完全可能是远程取数/渠道动作，旧过滤按前缀一律
        // 放行会漏报。与 check-tx-remote-call 的零参探测口径对齐。
        .filter((m) => {
          if (!/\.\s*(?:is|has|get|resolve|uses)[A-Z]\w*\s*\(/.test(m[0])) return true;
          const afterParen = body.slice(m.index + m[0].length);
          return !/^\s*\)/.test(afterParen);
        })
        .map((m) => m[0].trim())
    );
  }
  // 同一个调用可能被「方法名形态」和「字段名形态」各抓一次，按被调用方法名去重。
  const byName = new Map();
  for (const h of hits) {
    const name = h.match(/(\w+)\s*\($/)?.[1] || h;
    if (!byName.has(name)) byName.set(name, h);
  }
  return [...byName.values()];
}

/** 调用点实参个数：从 `(` 起做括号配对，顶层逗号计数；配对失败返回 null（不按个数过滤）。 */
export function argArity(body, openParenIndex) {
  let depth = 0;
  let commas = 0;
  let hasContent = false;
  for (let i = openParenIndex; i < body.length; i++) {
    const c = body[i];
    if (c === '(' || c === '[' || c === '{') depth++;
    else if (c === ')' || c === ']' || c === '}') {
      depth--;
      if (depth === 0) return hasContent ? commas + 1 : 0;
    } else if (depth === 1 && c === ',') commas++;
    else if (depth >= 1 && !/\s/.test(c)) hasContent = true;
  }
  return null;
}

/** 与 openParenIndex 处 `(` 配对的 `)` 下标，找不到返回 -1。 */
export function matchingParen(body, openParenIndex) {
  let depth = 0;
  for (let i = openParenIndex; i < body.length; i++) {
    if (body[i] === '(') depth++;
    else if (body[i] === ')') {
      depth--;
      if (depth === 0) return i;
    }
  }
  return -1;
}

/** 与 openBraceIndex 处 `{` 配对的 `}` 之后一位下标，找不到返回 body.length。 */
function matchingBraceEnd(body, openBraceIndex) {
  let depth = 0;
  for (let i = openBraceIndex; i < body.length; i++) {
    if (body[i] === '{') depth++;
    else if (body[i] === '}') {
      depth--;
      if (depth === 0) return i + 1;
    }
  }
  return body.length;
}

/** afterCommit 延迟注册入口：传给它们的 lambda 在事务提交后才执行，不是事务内调用。 */
const DEFERRAL_CALL_RE =
  /\b(scheduleAfterCommit|registerAfterCommit|runAfterCommit|doAfterCommit|executeAfterCommit|afterTransactionCommit|registerSynchronization)\s*\(/g;

/**
 * 抹掉 afterCommit 延迟回调段（等长空格保行号），避免把正确收口形态误报成事务内调渠道：
 *   ① `scheduleAfterCommit(() -> submitIfPossible(ins))` 的 lambda 体；
 *   ② 匿名 TransactionSynchronization 的 `afterCommit()/afterCompletion()` 方法体。
 * 防冒充：注册器若在同文件有定义，其体里必须真出现同步注册
 * （registerSynchronization/TransactionSynchronization/afterCommit），
 * 否则视为普通立即执行方法、不抹——改个名字不能绕过门禁。
 * 只抹 lambda 段不抹整个实参表：`scheduleAfterCommit(client.fetch(), () -> …)`
 * 里急切求值的 fetch 仍会被抓。先赋值给变量再注册的 lambda 不识别（保守判红）。
 */
export function stripDeferred(body, bodies = new Map()) {
  const chars = body.split('');
  const blank = (start, end) => {
    for (let i = start; i < end && i < chars.length; i++) {
      if (chars[i] !== '\n') chars[i] = ' ';
    }
  };
  const declRe = /\bvoid\s+(?:afterCommit|afterCompletion)\s*\([^)]*\)\s*\{/g;
  for (const m of body.matchAll(declRe)) {
    blank(m.index, matchingBraceEnd(body, m.index + m[0].length - 1));
  }
  for (const m of body.matchAll(DEFERRAL_CALL_RE)) {
    const name = m[1];
    if (
      name !== 'registerSynchronization' &&
      bodies.has(name) &&
      !bodies
        .get(name)
        .some((o) => /registerSynchronization|TransactionSynchronization|afterCommit/.test(o.body))
    ) {
      continue;
    }
    const openParen = m.index + m[0].length - 1;
    const closeParen = matchingParen(body, openParen);
    if (closeParen < 0) continue;
    const args = body.slice(openParen + 1, closeParen);
    let arrow = args.indexOf('->');
    while (arrow >= 0) {
      const start = openParen + 1 + arrow;
      let i = start + 2;
      while (i < closeParen && /\s/.test(body[i])) i++;
      if (body[i] === '{') {
        blank(start, matchingBraceEnd(body, i));
      } else {
        let depth = 0;
        let j = i;
        while (j < closeParen) {
          const c = body[j];
          if (c === '(' || c === '[' || c === '{') depth++;
          else if (c === ')' || c === ']' || c === '}') {
            if (depth === 0) break;
            depth--;
          } else if (c === ',' && depth === 0) break;
          j++;
        }
        blank(start, j);
      }
      arrow = args.indexOf('->', arrow + 2);
    }
  }
  return chars.join('');
}

/**
 * 同类调用点：self./this. 前缀调用 + 裸调用。
 * 裸调用的防误报靠三条：
 *   ① 前面是 `.`/`::` 的是外部对象/类的方法（同名也不展开），`new X(` 是构造器；
 *   ② 传了 knownMethods（同文件方法名集）时，裸调用只认其中确有定义的名字——
 *      继承来的、静态导入的同名方法不在同文件定义，不展开、不误报；
 *   ③ 记录实参个数，展开时只选参数个数匹配的重载。
 * 返回 [{ name, arity, kind: 'self' | 'bare' }]，按 name+arity 去重。
 */
export function selfCallSites(body, knownMethods = null) {
  const sites = [];
  const seen = new Set();
  const push = (name, arity, kind) => {
    const key = `${name}/${arity}`;
    if (seen.has(key)) return;
    seen.add(key);
    sites.push({ name, arity, kind });
  };
  for (const m of body.matchAll(SELF_CALL_RE)) {
    push(m[1], argArity(body, m.index + m[0].length - 1), 'self');
  }
  for (const m of body.matchAll(BARE_CALL_RE)) {
    const name = m[1];
    if (NON_CALL_KEYWORDS.has(name)) continue;
    if (knownMethods && !knownMethods.has(name)) continue;
    // 紧邻前文判定：`obj.name(` / `Class::name(` / `new Name(` 都不是同类裸调用。
    // 注意不能把「前面是单词+空白」一律排除：`return foo();`、`else foo();` 都是真裸调用。
    const before = body.slice(Math.max(0, m.index - 32), m.index);
    if (/\.\s*$/.test(before) || /::\s*$/.test(before) || /\bnew\s+$/.test(before)) continue;
    const openParen = m.index + m[0].length - 1;
    // 方法声明本身（匿名类/局部类里的方法头）不是调用点：配对 `)` 后紧跟
    // （throws …）`{` 的只可能是声明，合法调用语句后面不会直接跟方法体大括号。
    const closeParen = matchingParen(body, openParen);
    if (closeParen >= 0 && /^\s*(?:throws[^{;]+)?\{/.test(body.slice(closeParen + 1))) continue;
    push(name, argArity(body, openParen), 'bare');
  }
  return sites;
}

export function selfCalls(body, knownMethods = null) {
  return [...new Set(selfCallSites(body, knownMethods).map((s) => s.name))];
}

/** 真实树扫描：返回 { offenders, txMethods, channelMethods, methodIndex }。 */
export function evaluate(root = ROOT) {
  const offenders = [];
  const methodIndex = new Map();
  let txMethods = 0;
  let channelMethods = 0;

  for (const file of walk(srcDirOf(root))) {
    const rel = relative(root, file).replace(/\\/g, '/');
    const src = maskComments(readFileSync(file, 'utf8'));
    const bodies = allMethodBodies(src);
    const clientFields = clientFieldNames(src);
    for (const [name, overloads] of bodies) {
      methodIndex.set(`${rel}#${name}`, overloads.map((o) => o.body).join('\n'));
    }

    METHOD_RE.lastIndex = 0;
    let m;
    while ((m = METHOD_RE.exec(src))) {
      txMethods++;
      const name = m[1];
      const selfArity = paramArity(m[2]).arity;
      const body = stripDeferred(methodBody(src, METHOD_RE.lastIndex - 1), bodies);
      let calls = channelCalls(body, clientFields);
      const hops = [];
      // 只展开 MAX_EXPANSION_HOPS(=1) 跳：被展开体只查直调渠道，不再往下展开，
      // 递归调用因此天然终止；同签名自递归的渠道已在直调里计过，跳过免重复报 hop。
      for (let hop = 0; hop < MAX_EXPANSION_HOPS; hop++) {
        for (const site of selfCallSites(body, new Set(bodies.keys()))) {
          if (site.name === name && site.arity === selfArity) continue;
          const overloads = (bodies.get(site.name) || []).filter(
            (o) =>
              site.arity === null ||
              o.arity === site.arity ||
              (o.variadic && site.arity >= o.arity - 1)
          );
          for (const nested of overloads) {
            const nestedCalls = channelCalls(stripDeferred(nested.body, bodies), clientFields);
            if (!nestedCalls.length) continue;
            calls = calls.concat(nestedCalls.map((c) => `${site.name}→${c}`));
            if (!hops.includes(site.name)) hops.push(site.name);
          }
        }
      }
      calls = [...new Set(calls)];
      if (!calls.length) continue;
      channelMethods++;
      offenders.push({
        key: `${rel}#${name}`,
        calls,
        hops,
        line: src.slice(0, m.index).split('\n').length
      });
    }
  }
  return { offenders, txMethods, channelMethods, methodIndex };
}

/** 基线校验：条目必须仍对应一个真实命中的方法（R2 棘轮）。 */
export function checkBaseline(offenders, root = ROOT) {
  const errors = [];
  const BASELINE = baselineOf(root);
  if (!existsSync(BASELINE)) {
    errors.push(`缺少基线文件 ${relative(root, BASELINE)}：首次落地必须显式登记存量，不能静默放行`);
    return errors;
  }
  let baseline;
  try {
    baseline = JSON.parse(readFileSync(BASELINE, 'utf8'));
  } catch (e) {
    return [`基线 JSON 解析失败：${e.message}`];
  }
  const live = new Set(offenders.map((o) => o.key));
  for (const entry of baseline.entries || []) {
    if (!entry.key || !entry.reason) {
      errors.push(`基线条目缺 key 或 reason：${JSON.stringify(entry)}`);
      continue;
    }
    if (!live.has(entry.key)) {
      errors.push(`基线条目已不再命中（修复后请摘掉豁免，防永久免检）：${entry.key}`);
    }
  }
  for (const o of offenders) {
    if (!(baseline.entries || []).some((e) => e.key === o.key)) {
      errors.push(
        `R1 ${o.key}:${o.line} 在 @Transactional 内调渠道 ${o.calls.join(', ')}` +
          (o.hops.length ? `（1 跳同类展开: ${o.hops.join(', ')}）` : '')
      );
    }
  }
  return errors;
}

/** 扫描面自检（R3）：方法数塌了就是正则失配，门禁会假绿。 */
export function scanSanity(txMethods, channelMethods) {
  const errors = [];
  if (txMethods < 100) {
    errors.push(`R3 只识别到 ${txMethods} 个 @Transactional 方法（<100）——扫描面塌了`);
  }
  if (channelMethods < 5) {
    errors.push(`R3 只识别到 ${channelMethods} 个「事务内调渠道」方法（<5）——扫描面塌了`);
  }
  return errors;
}

/** 内联自检：不碰真实树，验解析函数与判据本身。 */
export function selfTest() {
  let assertions = 0;
  const assert = (cond, msg) => {
    assertions++;
    if (!cond) throw new Error(`[check-tx-boundary-channel-call self-test] ${msg}`);
  };
  const masked = maskComments(
    '// client.fetchX();\n@Transactional\nvoid a() { client.fetchX(); String s = "client.fetchY()"; }'
  );
  assert(!/fetchX/.test(masked.split('\n')[0]), '行注释未被遮蔽');
  assert(!/fetchY/.test(masked), '字符串字面量未被遮蔽');
  assert(/fetchX\(\)/.test(masked.split('\n')[2] || masked), '真实代码被误遮蔽');
  const src = 'private final com.x.WeChatPayClient weChatPayClient;\nprivate final Client field2;';
  assert(clientFieldNames(src).includes('weChatPayClient'), '全限定类型字段名未识别');
  const body = 'void a() { if (x) { y(); } } void b() {}';
  assert(/if \(x\)/.test(methodBody(body, body.indexOf('{'))), '大括号配对错误');
  assert(
    channelCalls('client.isConfigured(); client.fetchX();', ['client']).length === 1,
    '能力探测被当成渠道调用'
  );
  // M-12：带参的 get/resolve/uses 不是零参能力探测，必须计入渠道调用
  assert(
    channelCalls('client.getOrder(id); client.resolveChannel(x); client.usesGateway(y);', [
      'client'
    ]).length === 3,
    '带参 get/resolve/uses 被前缀过滤漏报'
  );
  assert(
    channelCalls('client.isConfigured(); client.hasSession(); client.usesMock();', ['client'])
      .length === 0,
    '零参能力探测被误报'
  );
  assert(channelCalls('client.fetchX();', ['client'])[0].includes('fetchX'), '字段调用未识别');
  assert(selfCalls('self.run(); this.go();').join(',') === 'run,go', 'self 调用解析错误');
  // 裸调用展开：同文件有定义才认；外部同名（obj.x）、构造器、关键字不认。
  const known = new Set(['submitIfPossible', 'helper']);
  assert(
    selfCalls('submitIfPossible(ins);', known).join(',') === 'submitIfPossible',
    '裸调用未识别（planForOrder→submitIfPossible 盲区）'
  );
  assert(
    selfCalls('channel.submitIfPossible(ins); new Helper(); if (x) { helper(); }', known).join(
      ','
    ) === 'helper',
    '外部同名/构造器/关键字被误认成裸调用'
  );
  assert(
    selfCalls('return submitIfPossible(ins);', known).join(',') === 'submitIfPossible',
    'return 后的裸调用被误排除'
  );
  assert(
    selfCalls('unknownHelper();', known).length === 0,
    '同文件无定义的裸调用（继承/静态导入）不应展开'
  );
  assert(
    selfCallSites('submitIfPossible(a, f(b, c));', known)[0].arity === 2,
    '实参个数计数错误（嵌套逗号）'
  );
  // 包内方法与重载收集：无修饰符 helper 必须进 bodies，重载按个数分开。
  const collected = allMethodBodies(
    'class A {\n  void pkgHelper() { client.fetchX(); }\n' +
      '  private void over(int a) {}\n  private void over(int a, int b) { client.fetchY(); }\n}\n'
  );
  assert(collected.has('pkgHelper'), '包内方法未收集');
  assert(
    collected.get('over').length === 2 &&
      collected.get('over').some((o) => o.arity === 1) &&
      collected.get('over').some((o) => o.arity === 2),
    '同名重载未按参数个数保留'
  );
  // afterCommit 延迟回调不算事务内执行；同名冒充（体里无同步注册）不豁免。
  const realRegistrar = new Map([
    ['scheduleAfterCommit', [{ body: 'registerSynchronization(x);', arity: 1, variadic: false }]]
  ]);
  const fakeRegistrar = new Map([
    ['scheduleAfterCommit', [{ body: 'action.run();', arity: 1, variadic: false }]]
  ]);
  assert(
    !stripDeferred('scheduleAfterCommit(() -> submitIfPossible(ins));', realRegistrar).includes(
      'submitIfPossible'
    ),
    'afterCommit lambda 未抹掉（正确收口形态会被误报）'
  );
  assert(
    stripDeferred('scheduleAfterCommit(() -> submitIfPossible(ins));', fakeRegistrar).includes(
      'submitIfPossible'
    ),
    '冒充 afterCommit 的立即执行方法被豁免'
  );
  assert(
    stripDeferred('scheduleAfterCommit(client.fetchX(), () -> helper());', realRegistrar).includes(
      'fetchX'
    ),
    '注册器实参里急切求值的渠道调用被误抹'
  );
  console.log(`[check-tx-boundary-channel-call self-test] OK：${assertions} 项断言全过`);
}

export function runCli() {
  if (process.argv.includes('--self-test')) {
    selfTest();
    return;
  }
  const { offenders, txMethods, channelMethods } = evaluate();
  const errors = [...scanSanity(txMethods, channelMethods), ...checkBaseline(offenders)];
  if (errors.length) {
    console.error(`[check-tx-boundary-channel-call] ${errors.length} 项失败：`);
    for (const e of errors) console.error(`  - ${e}`);
    process.exitCode = 1;
  } else {
    console.log(
      `[check-tx-boundary-channel-call] OK：${txMethods} 个事务方法，` +
        `${offenders.length} 处存量已登记（棘轮），无新增`
    );
  }
}

const invokedDirectly =
  process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (invokedDirectly) runCli();
