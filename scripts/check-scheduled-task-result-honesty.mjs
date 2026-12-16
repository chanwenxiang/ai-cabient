#!/usr/bin/env node
/**
 * 门禁：调度任务结果诚实性（“有失败可能，就不能只报 SUCCESS”）。
 *
 * 背景（2026-12-15 审查）：充值超时取消、退款重试、工作台待办推送、争议 SLA、
 * 过期券等任务此前把逐条失败吞掉后仍 finish(SUCCESS)，运维台看到假绿。
 * 现要求：任务 action 方法体内只要出现 catch / 失败计数（failures++ / failed = true），
 * finish 参数必须出现 FAILED / RESULT_FAILED 分支。
 *
 * 只扫 ScheduledTaskRegistry 登记过的任务 action（被看护边界）。
 *
 *   node scripts/check-scheduled-task-result-honesty.mjs
 */
import { readFileSync, readdirSync, existsSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-scheduled-task-result-honesty]';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TRADE_MAIN = 'services/trade-service/src/main/java';
const REGISTRY =
  'services/trade-service/src/main/java/com/aicabinet/trade/service/ScheduledTaskRegistry.java';

function stripComments(src) {
  return src.replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/(^|[^:])\/\/[^\n]*/g, '$1');
}

/** 从注册表构造器解析字段名 → 类型（含 ObjectProvider<X>）。 */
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

/** 解析 register(...) 中的 task key 与 bean::method 引用。 */
export function parseRegisteredActions(registrySrc) {
  const clean = stripComments(registrySrc);
  const out = [];
  const re = /register\(\s*"([^"]+)"[\s\S]*?,\s*(\w+)(?:\.get\(\))?::(\w+)\s*\)/g;
  for (const m of clean.matchAll(re)) {
    out.push({ key: m[1], bean: m[2], method: m[3] });
  }
  return out;
}

/** 按类名找 Java 文件，并抽取指定方法体（花括号匹配）。 */
export function extractMethodBody(javaSrc, methodName) {
  const clean = stripComments(javaSrc);
  const re = new RegExp(
    `(?:public|protected|private)\\s+[^;{}()]*\\b${methodName}\\s*\\([^)]*\\)\\s*(?:throws[^{]+)?\\{`
  );
  const m = re.exec(clean);
  if (!m) return null;
  const open = clean.indexOf('{', m.index);
  let depth = 0;
  for (let i = open; i < clean.length; i++) {
    if (clean[i] === '{') depth++;
    else if (clean[i] === '}') {
      depth--;
      if (depth === 0) return clean.slice(open + 1, i);
    }
  }
  return null;
}

/** 纯判定：返回问题列表。tasks: [{key, file, body}] */
export function evaluate(tasks) {
  const problems = [];
  for (const t of tasks) {
    if (!t.body) {
      problems.push(`任务 ${t.key} 找不到 action 方法体（${t.file}），请同步本门禁解析器`);
      continue;
    }
    const hasFinish = /\bfinish\s*\(/.test(t.body);
    if (!hasFinish) continue;
    const catchesOrCounts =
      /\bcatch\s*\(/.test(t.body) ||
      /\bfailures\s*\+\+/.test(t.body) ||
      /\bfailed\s*=\s*true/.test(t.body) ||
      /\b\w*[Ff]ail\w*\s*\+\+/.test(t.body);
    if (!catchesOrCounts) continue;
    const mentionsFailed = /\bRESULT_FAILED\b|["']FAILED["']/.test(t.body);
    if (!mentionsFailed) {
      problems.push(
        `任务 ${t.key} 有 catch/失败计数却只 finish(SUCCESS)（${t.file}）⇒ 逐条失败被吞成假绿，` +
          `须按失败结果记 RESULT_FAILED`
      );
    }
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
  const javaFiles = walkJava(join(ROOT, TRADE_MAIN));
  const byClass = new Map();
  for (const f of javaFiles) {
    const base = f
      .replace(/\\/g, '/')
      .split('/')
      .pop()
      .replace(/\.java$/, '');
    if (!byClass.has(base)) byClass.set(base, f);
  }
  const tasks = [];
  const unresolved = [];
  for (const a of actions) {
    let type = fieldTypes[a.bean];
    if (!type) {
      // 条件装配的局部变量：OpsFeeBillJob feeBillJob = opsFeeBillJobProvider.getIfAvailable();
      const local = registrySrc.match(
        new RegExp(`([A-Z]\\w*)\\s+${a.bean}\\s*=\\s*\\w+\\.getIfAvailable\\(\\)`)
      );
      if (local) type = local[1];
    }
    const f = type ? byClass.get(type) : null;
    if (!f) {
      unresolved.push(`${a.key} (${a.bean}::${a.method}, type=${type || '?'})`);
      continue;
    }
    const body = extractMethodBody(readFileSync(f, 'utf8'), a.method);
    tasks.push({ key: a.key, file: relative(ROOT, f), body });
  }
  if (unresolved.length) {
    console.error(
      `${TAG} FAIL：以下注册任务无法定位 action 源码（可能是 ObjectProvider/lambda 新写法，请同步解析器）：\n  ` +
        unresolved.join('\n  ')
    );
    process.exit(1);
  }
  const problems = evaluate(tasks);
  if (problems.length) {
    for (const p of problems) console.error(`${TAG} FAIL ${p}`);
    console.error(`${TAG} 共 ${problems.length} 个任务结果不诚实`);
    process.exit(1);
  }
  console.log(`${TAG} OK：${tasks.length} 个登记任务的失败分支均能落到 FAILED/RESULT_FAILED`);
}

const invokedDirectly =
  process.argv[1] && fileURLToPath(import.meta.url) === resolve(process.argv[1]);
if (invokedDirectly) run();
