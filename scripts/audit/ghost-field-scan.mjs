#!/usr/bin/env node
/**
 * B 判据「幽灵字段」扫描：前端模板引用的字段，在后端契约 / 数据库列 / 前端自有类型里**都不存在**
 * ⇒ 该字段永远 undefined，列恒空或恒走兜底文案。
 *
 * 与 D2 的分工：
 *   D2 是「运行时对比」（列字段 vs 该接口真实响应 key），能发现字段名写错；
 *   B 是「静态跨语言对比」，**不依赖运行态和造数**，能发现「后端根本没有这个字段」——
 *   这正是 D2 的盲区：前端有 `|| 兜底` 时 D2 会放过，但若后端从来没提供过该字段，
 *   那列永远只显示兜底值（如 balance-refunds.userName 曾经的 `用户12345`）。
 *
 * 真值集合（三源合并，宁宽勿窄 —— 误报会淹没结论，漏报可以靠 D2 兜）：
 *   ① `packages/shared-types/src/generated/openapi.ts`：运行时抓的 API 契约，最权威；
 *   ② 数据库所有表列名转驼峰（`contact_name` → `contactName`）；
 *   ③ 各端源码里自己声明的字段（`interface X { … }` / `type X = { … }` / 常量对象字面量）。
 *
 * 扫描面（四端）：admin-vue、consumer-mp（含支付宝条件编译）、merchant-mp、alipay-mp-shell。
 *
 * 用法：
 *   node scripts/audit/ghost-field-scan.mjs [--only 关键字] [--json 路径]
 */
import fs from 'node:fs';
import path from 'node:path';
import { execFileSync } from 'node:child_process';

const ROOT = process.cwd();
const argv = process.argv;
const ONLY = argv.includes('--only') ? argv[argv.indexOf('--only') + 1] : '';

const CLIENTS = [
  { key: 'admin', label: '管理系统', dirs: ['clients/admin-vue/src'] },
  { key: 'consumer', label: '消费者小程序(含支付宝)', dirs: ['clients/consumer-mp/src'] },
  { key: 'merchant', label: '商户小程序', dirs: ['clients/merchant-mp/src'] },
  { key: 'alipay', label: '支付宝壳', dirs: ['clients/alipay-mp-shell'] }
];

/** 不是「数据行字段」的常见成员名 */
const NOISE = new Set([
  'index',
  '$index',
  'length',
  'toString',
  'valueOf',
  'value',
  'label',
  'key',
  'name',
  'id',
  'type',
  'map',
  'filter',
  'find',
  'some',
  'every',
  'slice',
  'split',
  'join',
  'replace',
  'trim',
  'toFixed',
  'includes',
  'push',
  'forEach',
  'reduce',
  'sort',
  'concat',
  'flat',
  'at',
  'then',
  'catch',
  'finally'
]);

function walk(dir, acc = []) {
  if (!fs.existsSync(dir)) return acc;
  for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, ent.name);
    if (ent.isDirectory()) {
      if (/node_modules|dist|\.git/.test(ent.name)) continue;
      walk(p, acc);
    } else if (/\.(vue|ts|js|axml)$/.test(ent.name)) acc.push(p);
  }
  return acc;
}

const maskComments = (src) =>
  src.replace(/\/\*[\s\S]*?\*\//g, ' ').replace(/(^|[^:])\/\/[^\n]*/g, '$1 ');

// ── 真值 ①：openapi.ts 契约里的所有属性名 ─────────────────────────────
const truth = new Set();
const openapiPath = path.join(ROOT, 'packages/shared-types/src/generated/openapi.ts');
if (fs.existsSync(openapiPath)) {
  const src = fs.readFileSync(openapiPath, 'utf8');
  for (const m of src.matchAll(/^\s{4,}([A-Za-z_$][\w$]*)\??\s*:/gm)) truth.add(m[1]);
}
const openapiCount = truth.size;

// ── 真值 ②：数据库列名转驼峰 ──────────────────────────────────────────
const DOCKER = process.env.DOCKER_BIN || 'docker';
let dbCount = 0;
try {
  const out = execFileSync(
    DOCKER,
    [
      'exec',
      '-i',
      'ai-cabinet-postgres-1',
      'psql',
      '-U',
      'aicabinet',
      '-d',
      'aicabinet',
      '-tA',
      '-c',
      "SELECT column_name FROM information_schema.columns WHERE table_schema='public'"
    ],
    { encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'], timeout: 30000 }
  );
  for (const col of out
    .split(/\r?\n/)
    .map((s) => s.trim())
    .filter(Boolean)) {
    const camel = col.replace(/_([a-z0-9])/g, (_, c) => c.toUpperCase());
    truth.add(camel);
    truth.add(col);
  }
  dbCount = out.split(/\r?\n/).filter(Boolean).length;
} catch {
  console.log('! 数据库列未纳入真值（docker 不可用），漏报率会上升');
}

// ── 真值 ③：源码里自己声明的字段（interface / type / 对象字面量） ──────
const localDecls = new Set();
for (const c of CLIENTS) {
  for (const rel of c.dirs) {
    for (const abs of walk(path.join(ROOT, rel))) {
      const raw = fs.readFileSync(abs, 'utf8');
      const src = maskComments(raw);
      for (const m of src.matchAll(
        /\b(?:interface|type)\s+[A-Za-z_$][\w$]*[^={]*[={]([\s\S]{0,3000}?)\n\s*[})]/g
      )) {
        for (const f of m[1].matchAll(/(?:^|\n)\s*([A-Za-z_$][\w$]*)\??\s*:/g))
          localDecls.add(f[1]);
      }
      for (const f of src.matchAll(/(?:^|[\s{,{])([A-Za-z_$][\w$]*)\s*:\s*[^:,}\n]{1,80}[,}]/g)) {
        if (f[1].length <= 30) localDecls.add(f[1]);
      }
    }
  }
}

// ── 扫前端模板里的行字段引用 ───────────────────────────────────────────
const findings = [];
let scannedFiles = 0;

for (const c of CLIENTS) {
  for (const rel of c.dirs) {
    for (const abs of walk(path.join(ROOT, rel))) {
      scannedFiles++;
      const relPath = path.relative(ROOT, abs).replace(/\\/g, '/');
      if (ONLY && !relPath.includes(ONLY)) continue;
      const src = maskComments(fs.readFileSync(abs, 'utf8'));

      const hits = new Map(); // field -> first line

      // 🔴 只扫**模板表达式**，不扫整个文件：
      // 第一版直接全文件匹配 `row.X`，结果 10 条候选全是模板里的英文单词
      // （`is`、`each`、`strong`、`four`…被当成字段名）——误报会淹没报告。
      // 真正的数据绑定只出现在 {{ }} 与 v-if/:xxx 等属性值内部。
      const exprs = [];
      for (const m of src.matchAll(/\{\{([\s\S]{0,400}?)\}\}/g))
        exprs.push({ text: m[1], at: m.index });
      for (const m of src.matchAll(
        /\b(?:v-if|v-else-if|v-show|v-for|v-model|:[\w.-]+)="([^"]{0,400})"/g
      ))
        exprs.push({ text: m[1], at: m.index });

      for (const e of exprs) {
        const exprLine = src.slice(0, e.at).split('\n').length;
        // 只认数据行变量：row / item / scope.row / detail / record（去掉 it —— 太短，会撞 printf 等）
        for (const m of e.text.matchAll(
          /\b(?:row|item|scope\.row|detail|record)\.([A-Za-z_$][\w$]*)/g
        )) {
          const field = m[1];
          if (NOISE.has(field)) continue;
          if (!hits.has(field)) hits.set(field, exprLine);
        }
      }
      // prop="X"（Element 表格列）
      for (const m of src.matchAll(/\bprop="([A-Za-z_$][\w$]*)"/g)) {
        if (!hits.has(m[1])) hits.set(m[1], src.slice(0, m.index).split('\n').length);
      }

      for (const [field, line] of hits) {
        if (truth.has(field) || localDecls.has(field)) continue;
        findings.push({ client: c.label, file: relPath, field, line });
      }
    }
  }
}

// ── 输出 ────────────────────────────────────────────────────────────────
const byClient = {};
const byField = new Map();
for (const f of findings) {
  byClient[f.client] = (byClient[f.client] || 0) + 1;
  if (!byField.has(f.field)) byField.set(f.field, []);
  byField.get(f.field).push(`${f.client}:${f.file}:${f.line}`);
}

console.log(
  `真值集合：openapi 属性 ${openapiCount} + 数据库列 ${dbCount}（合并非重复后 ${truth.size}）+ 本地声明 ${localDecls.size}`
);
console.log(
  `扫描 ${scannedFiles} 个前端文件；幽灵字段候选 ${findings.length} 处（涉及 ${byField.size} 个不同字段）\n`
);

const sorted = [...byField.entries()].sort((a, b) => b[1].length - a[1].length);
for (const [field, places] of sorted.slice(0, 40)) {
  console.log(`  ${field}  ×${places.length}`);
  places.slice(0, 3).forEach((p) => console.log(`      ${p}`));
  if (places.length > 3) console.log(`      … 另 ${places.length - 3} 处`);
}
if (!sorted.length) console.log('  （无）');

const outPath = argv.includes('--json')
  ? argv[argv.indexOf('--json') + 1]
  : '.tmp/ghost-field-result.json';
fs.mkdirSync(path.dirname(outPath), { recursive: true });
fs.writeFileSync(
  outPath,
  JSON.stringify(
    {
      openapiCount,
      dbCount,
      truthSize: truth.size,
      localDecls: localDecls.size,
      byClient,
      findings
    },
    null,
    2
  ),
  'utf8'
);
console.log(`\n明细已写 ${outPath}`);
