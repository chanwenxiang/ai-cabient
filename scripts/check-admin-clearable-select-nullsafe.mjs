#!/usr/bin/env node
/**
 * admin-vue 静态门禁：clearable 的 el-select / el-cascader 清空后模型值会变成 undefined，
 * 禁止再对它直接调用字符串方法（trim/toLowerCase/...）。
 *
 * 背景（2026-12-16 实测）：Element Plus 的 select/cascader 在 clearable 下点「×」时
 * emit(UPDATE_MODEL_EVENT, valueOnClear.value)，未配置 value-on-clear 时默认是 undefined
 * （element-plus/es/hooks/use-empty-values/index.mjs DEFAULT_VALUE_ON_CLEAR = void 0）。
 * 于是 `scopeFilter.value.trim()` 直接抛
 * `Cannot read properties of undefined (reading 'trim')`。
 * el-input 的 clear 不同：它 emit ''（input.vue 源码 clear()），所以本门禁只看 select/cascader。
 *
 * 判据：文件里每个带 clearable 的 <el-select>/<el-cascader> 的 v-model 表达式 M，
 * 只要同文件出现 `M.trim(`、`M.value.trim(`（或其它字符串方法）就算违例；
 * 正确写法是先归一：`(M.value ?? '').trim()` / `(M ?? '').trim()`。
 * 已知盲区（写在明处）：把 M.value 先赋给局部变量再调方法、或是经函数参数传入，静态扫描抓不到。
 *
 *   node scripts/check-admin-clearable-select-nullsafe.mjs
 *   node scripts/check-admin-clearable-select-nullsafe.mjs --selftest
 */
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-admin-clearable-select-nullsafe]';
const STRING_METHODS = [
  'trim',
  'toLowerCase',
  'toUpperCase',
  'startsWith',
  'endsWith',
  'split',
  'slice',
  'substring',
  'replace',
  'includes'
];

function escapeRe(s) {
  return s.replace(/[.*+?^${}()|[\]\\]/g, '\\$&');
}

/**
 * 扫描单份 Vue 源码。
 * @returns {{ model: string, line: number, text: string }[]}
 */
export function findViolations(source) {
  const models = new Set();
  const tagRe = /<(el-select|el-cascader)[\s\S]*?>/g;
  let m;
  while ((m = tagRe.exec(source))) {
    const tag = m[0];
    if (!/\bclearable\b/.test(tag)) continue;
    const vm = tag.match(/\bv-model(?::[\w-]+)?\s*=\s*(?:"([^"]+)"|'([^']+)')/);
    if (vm) models.add((vm[1] ?? vm[2]).trim());
  }
  const hits = [];
  const lines = source.split(/\r?\n/);
  for (const model of models) {
    const re = new RegExp(
      `(^|[^?\\w.])${escapeRe(model)}\\s*\\.\\s*(?:value\\s*\\.\\s*)?(${STRING_METHODS.join('|')})\\s*\\(`
    );
    for (let i = 0; i < lines.length; i++) {
      if (re.test(lines[i])) {
        hits.push({ model, line: i + 1, text: lines[i].trim() });
      }
    }
  }
  return hits;
}

function walkVue(dir, out = []) {
  for (const name of readdirSync(dir)) {
    const full = join(dir, name);
    const st = statSync(full);
    if (st.isDirectory()) walkVue(full, out);
    else if (name.endsWith('.vue')) out.push(full);
  }
  return out;
}

function selfTest() {
  const cases = [
    {
      why: 'clearable select + 裸 .value.trim() 必须抓',
      src: `<template><el-select v-model="scopeFilter" clearable /></template>\n<script setup>\nif (scopeFilter.value.trim()) {}\n</script>`,
      want: 1
    },
    {
      why: 'clearable select + 括号归一后安全',
      src: `<template><el-select v-model="scopeFilter" clearable /></template>\n<script setup>\nif ((scopeFilter.value ?? '').trim()) {}\n</script>`,
      want: 0
    },
    {
      why: '非 clearable select 不抓',
      src: `<template><el-select v-model="scopeFilter" /></template>\n<script setup>\nconst x = scopeFilter.value.trim();\n</script>`,
      want: 0
    },
    {
      why: '成员路径 v-model（form.brand）裸 .trim() 必须抓',
      src: `<template><el-select v-model="form.brand" clearable /></template>\n<script setup>\nform.brand.trim();\n</script>`,
      want: 1
    },
    {
      why: 'toUpperCase 等字符串方法同样算违例',
      src: `<template><el-select v-model="statusFilter" clearable /></template>\n<script setup>\nstatusFilter.value.toUpperCase();\n</script>`,
      want: 1
    },
    {
      why: 'el-cascader clearable 同样会 clear 成 undefined',
      src: `<template><el-cascader v-model="codes" clearable /></template>\n<script setup>\ncodes.value.trim();\n</script>`,
      want: 1
    },
    {
      why: '只在被测切片外出现的干扰文本不计',
      src: `<template><el-select v-model="other" clearable /></template>\n<script setup>\nconst s = field.trim();\n</script>`,
      want: 0
    },
    {
      why: '单引号 v-model 的 clearable select 同样要抓',
      src: `<template><el-select v-model='scopeFilter' clearable /></template>\n<script setup>\nscopeFilter.value.trim();\n</script>`,
      want: 1
    }
  ];
  let bad = 0;
  for (const c of cases) {
    const got = findViolations(c.src).length;
    const ok = got === c.want;
    if (!ok) bad++;
    console.log(`  [${ok ? 'ok' : 'BAD'}] ${c.why} ⇒ got ${got}, want ${c.want}`);
  }
  if (bad) {
    console.error(`${TAG} --selftest FAIL (${bad} case(s))`);
    process.exit(1);
  }
  console.log(`${TAG} --selftest ok (${cases.length} cases)`);
}

if (process.argv.includes('--selftest')) {
  selfTest();
  process.exit(0);
}

const adminSrc = join(root, 'clients', 'admin-vue', 'src');
const files = walkVue(adminSrc);
let total = 0;
for (const file of files) {
  const hits = findViolations(readFileSync(file, 'utf8'));
  for (const h of hits) {
    total++;
    console.error(
      `${TAG} FAIL: ${relative(root, file).replace(/\\/g, '/')}:${h.line} ` +
        `[v-model=${h.model}] clearable 清空为 undefined 后直接调用字符串方法 ⇒ ${h.text}`
    );
  }
}
if (total > 0) {
  console.error(`${TAG} 共 ${total} 处；改为 (X ?? '').trim() 之类的空值安全写法`);
  process.exit(1);
}
console.log(`${TAG} ok（扫描 ${files.length} 个 Vue 文件，0 处违例）`);
