#!/usr/bin/env node
/**
 * 门禁：定时日批「逐条隔离」——方法级 @Transactional + 清扫循环不能裸奔。
 *
 * 背景（2026-12-15 审查）：SessionExpireService / DisputeSlaScheduler / CouponService
 * 原先把「查列表 → for 逐条处理」放在方法级 @Transactional 里且循环无 try/catch，
 * 单条抛错会把前面已处理的记录一起回滚、整批下一轮重演。现统一改为：
 * 外层无事务；循环内逐条 try/catch；单条事务体经 `self.` 代理调用。
 *
 * 判据：对 ScheduledTaskRegistry 登记的任务 action 方法：
 *   - 若带方法级 @Transactional 且方法体内有循环（for/while/forEach），
 *     循环体必须含 try/catch 或调用 *Safely/*safe* 包装方法；
 *   - 否则判红（存量已人工复核的安全项进 ALLOWLIST）。
 *
 *   node scripts/check-scheduled-batch-isolation.mjs
 */
import { readFileSync, readdirSync, existsSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-scheduled-batch-isolation]';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TRADE_MAIN = 'services/trade-service/src/main/java';
const REGISTRY =
  'services/trade-service/src/main/java/com/aicabinet/trade/service/ScheduledTaskRegistry.java';

/**
 * 存量逐条复核过的安全项：事务内有循环但逐条失败已被隔离/幂等可重入，故不判红。
 * 新增强制逐条 try/catch + self 事务，不要再往这里加。
 */
const ALLOWLIST = {
  'DevicePresenceService#markStaleDevicesOffline':
    'presence 标记为幂等 UPDATE，单条失败整批可重入，不影响其他设备；非资金/非提醒',
  'ReplenishmentTimeoutScheduler#expireStaleCheckedInTasks':
    '循环调用 expireStaleTaskSafely(task)，内部逐条 try/catch 隔离',
  'RiskAutoDispositionService#runScheduled':
    '每事件走分布式锁 + findByIdForUpdate 条件更新，单条异常回滚可重入；非资金'
};

function stripComments(src) {
  return src.replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/(^|[^:])\/\/[^\n]*/g, '$1');
}

export function parseRegistryFieldTypes(registrySrc) {
  const clean = stripComments(registrySrc);
  const ctorStart = clean.indexOf('public ScheduledTaskRegistry(');
  const ctorEnd = ctorStart >= 0 ? clean.indexOf(') {', ctorStart) : -1;
  if (ctorStart < 0 || ctorEnd < 0) return {};
  const params = clean.slice(ctorStart + 'public ScheduledTaskRegistry('.length, ctorEnd);
  const map = {};
  for (const raw of params.split(',')) {
    const p = raw.trim().replace(/\s+/g, ' ');
    const provider = p.match(/^ObjectProvider<([A-Z]\w*)>\s+(\w+)$/);
    if (provider) {
      map[provider[2]] = provider[1];
      continue;
    }
    const m = p.match(/^([A-Z]\w*)\s+(\w+)$/);
    if (m) map[m[2]] = m[1];
  }
  return map;
}

export function parseRegisteredActions(registrySrc) {
  const clean = stripComments(registrySrc);
  const out = [];
  const re = /register\(\s*"([^"]+)"[\s\S]*?,\s*(\w+)(?:\.get\(\))?::(\w+)\s*\)/g;
  for (const m of clean.matchAll(re)) {
    out.push({ key: m[1], bean: m[2], method: m[3] });
  }
  return out;
}

/** 抽取方法声明前的注解串与方法体。 */
export function extractMethodInfo(javaSrc, methodName) {
  const clean = stripComments(javaSrc);
  const re = new RegExp(
    `((?:@\\w+(?:\\([^)]*\\))?\\s*)*(?:public|protected|private)\\s+[^;{}()]*\\b${methodName}\\s*\\([^)]*\\)\\s*(?:throws[^{]+)?)\\{`
  );
  const m = re.exec(clean);
  if (!m) return null;
  const annotations = m[1];
  const open = clean.indexOf('{', m.index);
  let depth = 0;
  let body = null;
  for (let i = open; i < clean.length; i++) {
    if (clean[i] === '{') depth++;
    else if (clean[i] === '}') {
      depth--;
      if (depth === 0) {
        body = clean.slice(open + 1, i);
        break;
      }
    }
  }
  return { annotations, body };
}

function matchClosingParen(src, openIdx) {
  let depth = 0;
  for (let i = openIdx; i < src.length; i++) {
    if (src[i] === '(') depth++;
    else if (src[i] === ')') {
      depth--;
      if (depth === 0) return i;
    }
  }
  return -1;
}

function matchClosingBrace(src, openIdx) {
  let depth = 0;
  for (let i = openIdx; i < src.length; i++) {
    if (src[i] === '{') depth++;
    else if (src[i] === '}') {
      depth--;
      if (depth === 0) return i;
    }
  }
  return -1;
}

/** 返回方法体中「未隔离的循环」数量。 */
export function countUnisolatedLoops(body) {
  if (!body) return 0;
  let loopRe;
  let count = 0;
  const visit = (text) => {
    let m;
    loopRe = /(\bfor\s*\(|\bwhile\s*\(|\.forEach\s*\()/g;
    while ((m = loopRe.exec(text))) {
      let segment = '';
      if (m[0].startsWith('.forEach')) {
        const openParen = text.indexOf('(', m.index);
        const closeParen = matchClosingParen(text, openParen);
        if (closeParen < 0) {
          count++;
          continue;
        }
        segment = text.slice(openParen + 1, closeParen);
      } else {
        const openParen = m.index + m[0].length - 1;
        const closeParen = matchClosingParen(text, openParen);
        if (closeParen < 0) {
          count++;
          continue;
        }
        let i = closeParen + 1;
        while (i < text.length && /\s/.test(text[i])) i++;
        if (text[i] === '{') {
          const closeBrace = matchClosingBrace(text, i);
          segment = closeBrace < 0 ? text.slice(i) : text.slice(i + 1, closeBrace);
        } else {
          const semi = text.indexOf(';', i);
          segment = semi < 0 ? text.slice(i) : text.slice(i, semi);
        }
      }
      const isolated =
        /\btry\s*\{/.test(segment) ||
        /\bcatch\s*\(/.test(segment) ||
        /\b\w*[Ss]afely\w*\s*\(/.test(segment) ||
        /\b\w*safe\w*\s*\(/i.test(segment);
      if (!isolated) count++;
    }
  };
  visit(body);
  // 只扫一层文本（嵌套循环若外层已逐条 try/catch，内层自然也被包住）
  return count;
}

/** 纯判定：entries=[{taskKey,classKey,annotations,body}] */
export function evaluate(entries, allowlist = ALLOWLIST) {
  const problems = [];
  for (const e of entries) {
    if (!e.body) {
      problems.push(`任务 ${e.taskKey} 找不到 action 方法体，请同步解析器`);
      continue;
    }
    const methodTx = /@Transactional\b/.test(e.annotations || '');
    if (!methodTx) continue;
    // 方法级事务 + 任何循环一律判红：即使循环内写了 try/catch，内层 REQUIRED 事务抛错
    // 仍会把外层事务标成 rollback-only（二轮反假绿），逐条隔离必须靠外层无事务 + self 事务体。
    if (!/\bfor\s*\(|\bwhile\s*\(|\.forEach\s*\(/.test(e.body)) continue;
    if (allowlist[e.classKey]) continue;
    problems.push(
      `任务 ${e.taskKey}（${e.classKey}）仍是「方法级 @Transactional + 循环」：` +
        `单条抛错会整批回滚、下一轮重演（循环内 try/catch 也救不了 rollback-only）⇒ ` +
        `按 SessionExpireService 范式去方法级事务 + 逐条 self 事务 + 逐条 catch`
    );
  }
  return problems;
}

function walkJava(dir, out = []) {
  if (!existsSync(dir)) return out;
  for (const ent of readdirSync(dir, { withFileTypes: true })) {
    const p = join(dir, ent.name);
    if (ent.isDirectory()) {
      if (['node_modules', 'target'].includes(ent.name)) continue;
      walkJava(p, out);
    } else if (ent.name.endsWith('.java')) out.push(p);
  }
  return out;
}

function run() {
  const registrySrc = readFileSync(join(ROOT, REGISTRY), 'utf8');
  const fieldTypes = parseRegistryFieldTypes(registrySrc);
  const actions = parseRegisteredActions(registrySrc);
  if (actions.length === 0) {
    console.error(`${TAG} FAIL：解析器未从 ${REGISTRY} 读到任何任务`);
    process.exit(1);
  }
  const byClass = new Map();
  for (const f of walkJava(join(ROOT, TRADE_MAIN))) {
    const base = f
      .replace(/\\/g, '/')
      .split('/')
      .pop()
      .replace(/\.java$/, '');
    if (!byClass.has(base)) byClass.set(base, f);
  }
  const entries = [];
  const unresolved = [];
  for (const a of actions) {
    let type = fieldTypes[a.bean];
    if (!type) {
      const local = registrySrc.match(
        new RegExp(`([A-Z]\\w*)\\s+${a.bean}\\s*=\\s*\\w+\\.getIfAvailable\\(\\)`)
      );
      if (local) type = local[1];
    }
    const f = type ? byClass.get(type) : null;
    if (!f) {
      unresolved.push(`${a.key} (${a.bean}::${a.method})`);
      continue;
    }
    const info = extractMethodInfo(readFileSync(f, 'utf8'), a.method);
    entries.push({
      taskKey: a.key,
      classKey: `${type}#${a.method}`,
      file: relative(ROOT, f),
      annotations: info?.annotations || '',
      body: info?.body || null
    });
  }
  if (unresolved.length) {
    console.error(`${TAG} FAIL：无法定位任务 action 源码：\n  ` + unresolved.join('\n  '));
    process.exit(1);
  }
  const problems = evaluate(entries);
  if (problems.length) {
    for (const p of problems) console.error(`${TAG} FAIL ${p}`);
    console.error(
      `${TAG} 共 ${problems.length} 个任务缺少逐条隔离（确属安全可入 ALLOWLIST 并写明理由）`
    );
    process.exit(1);
  }
  const txCount = entries.filter((e) => /@Transactional\b/.test(e.annotations || '')).length;
  console.log(
    `${TAG} OK：${entries.length} 个登记任务中 ${txCount} 个仍为方法级事务，均满足逐条隔离或在白名单`
  );
}

const invokedDirectly =
  process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1]);
if (invokedDirectly) run();
