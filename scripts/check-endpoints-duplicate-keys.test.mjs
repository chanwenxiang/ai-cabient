#!/usr/bin/env node
/**
 * `check-endpoints-duplicate-keys.mjs` 的负向夹具（2026-12-29 endpoints 重复键）。
 *
 *   node scripts/check-endpoints-duplicate-keys.test.mjs
 */
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  evaluateEndpoints,
  scanEndpointsSource,
  MIN_FILES,
  MIN_KEYS,
  MIN_OBJECTS
} from './check-endpoints-duplicate-keys.mjs';

const TAG = '[check-endpoints-duplicate-keys.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const LOW = { minFiles: 1, minObjects: 1, minKeys: 1 };
const problemsOf = (src) => evaluateEndpoints({ 'x/endpoints.ts': src }, LOW).problems;

// 1) 正例：箭头函数值、模板串插值、参数类型对象、函数体块都不误报
const good = [
  'export const DemoEndpoints = {',
  '  list: (q: string) => `/api/list?${q}`,',
  '  detail: (id: string, opts?: { tab?: string }) => `/api/${encodeURIComponent(id)}`,',
  '  exportRows: (tab: string) => {',
  '    const qs = new URLSearchParams({ tab });',
  '    return `/api/export?${qs.toString()}`;',
  '  },',
  "  nested: { inner: '/api/inner' }",
  '} as const;'
].join('\n');
assert(problemsOf(good).length === 0, `正例不应红：${problemsOf(good).join('; ')}`);

// 2) 负例：同层重复键必须红，且报出两次行号
const dup = "export const E = {\n  account: '/a',\n  other: '/b',\n  account: '/c'\n};";
const dupProblems = problemsOf(dup);
assert(
  dupProblems.some((p) => /键 "account" 重复登记/.test(p)),
  '重复键必须红'
);
assert(
  dupProblems.some((p) => /首次 L2/.test(p) && /再次 L4/.test(p)),
  '重复键须报两次行号'
);

// 3) 负例：字符串键与标识符键同名也算重复；嵌套分组内重复同样红
assert(
  problemsOf("export const E = { 'a-b': '/x', \"a-b\": '/y' };").some((p) => /重复登记/.test(p)),
  '字符串键重复必须红'
);
assert(
  problemsOf("export const E = { g: { a: '/x', a: '/y' } };").some((p) => /E\.g/.test(p)),
  '嵌套分组内重复键必须红'
);

// 4) 负例：展开与计算键（键集静态不可核对）必须红
assert(
  problemsOf("export const E = { ...Other, a: '/x' };").some((p) => /展开/.test(p)),
  '展开必须红'
);
assert(
  problemsOf("export const E = { [key]: '/x' };").some((p) => /计算键/.test(p)),
  '计算键必须红'
);

// 5) 负例：注释/字符串里的假重复不算（判据只认代码）
const commented = [
  'export const E = {',
  "  // account: '/old',",
  "  account: '/a',",
  "  note: 'account: /fake'",
  '};'
].join('\n');
assert(problemsOf(commented).length === 0, '注释/字符串里的假键不应红');

// 6) fail-closed：空扫描面 / 无对象 / 锚点不足一律红，不许静默绿
assert(evaluateEndpoints({}).problems.length >= 3, '零文件必须红（文件/对象/键三锚点）');
assert(
  problemsOf('export const X = 1;').some((p) => /未解析到任何/.test(p)),
  '文件里解析不到对象必须红'
);
assert(
  evaluateEndpoints({ 'x/endpoints.ts': good }).problems.some((p) => /只扫到 1 个/.test(p)),
  '默认锚点下单文件必须红（防扫描面缩水假绿）'
);
const scan = scanEndpointsSource(good);
assert(
  scan.objects === 2 && scan.keys === 5,
  `正例应解析 2 对象 5 键，实际 ${scan.objects}/${scan.keys}`
);

// 6b) 语义补（2026-12-30）：方法简写/数字键与字符串键/getter 重复同样红
assert(
  problemsOf('export const E = { a() { return 1; }, a() { return 2; } };').some((p) =>
    /重复登记/.test(p)
  ),
  '方法简写重复键必须红'
);
assert(
  problemsOf("export const E = { 1: '/a', '1': '/b' };").some((p) => /重复登记/.test(p)),
  '数字键与字符串键同名必须红'
);
assert(
  problemsOf('export const E = { get a() { return 1; }, get a() { return 2; } };').length > 0,
  'getter 重复必须红（解析不可信也红，不静默放行）'
);

// 7) 真实仓面：三端 api/*endpoints*.ts 当前零重复且锚点达标
const files = {};
for (const dir of [
  'clients/admin-vue/src/api',
  'clients/consumer-mp/src/api',
  'clients/merchant-mp/src/api'
]) {
  const abs = join(ROOT, dir);
  assert(existsSync(abs), `扫描目录应存在 ${dir}`);
  for (const name of readdirSync(abs)) {
    if (!/endpoints.*\.ts$/.test(name) || name.endsWith('.test.ts')) continue;
    const full = join(abs, name);
    if (statSync(full).isFile()) {
      files[relative(ROOT, full).replace(/\\/g, '/')] = readFileSync(full, 'utf8');
    }
  }
}
const real = evaluateEndpoints(files);
assert(
  real.problems.length === 0,
  `真实仓面应零重复且锚点达标（文件≥${MIN_FILES}/对象≥${MIN_OBJECTS}/键≥${MIN_KEYS}）：${real.problems.join('; ')}`
);

console.log(
  `${TAG} OK：${checks} 项断言全过（真实仓面 ${real.stats.files} 文件 / ${real.stats.objects} 对象 / ${real.stats.keys} 键）`
);
