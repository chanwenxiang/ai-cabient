#!/usr/bin/env node
/**
 * 门禁：小程序组件 `defineEmits` 声明的事件必须「真被 emit」且「真被绑定」（2026-12-10 §23 立项）。
 *
 * 🔴 缺陷类（修的是这一类，不是这一处）：
 *   2026-12-10 §23 实测 `HomeCartBar` 声明了 `refresh` / `needHelp` 两个事件，首页也绑着
 *   `@refresh` / `@need-help` —— 但组件**从不 emit** 它们（§3 拍板「不恢复 live 求助/刷新入口」），
 *   于是首页的 `onLiveNeedHelp` / `_contactOps` 成了永不可达的死代码。
 *   这是**双向死代码**：组件白声明 + 父组件白绑定，读代码的人以为功能在。
 *
 * 判据：
 *   R1 死 emit：组件声明的事件，组件自身零 `emit('x')` / `$emit('x')` 调用 → 红。
 *      （§23 原型。只看「声明 vs 绑定」抓不到它 —— 当时两者都在，坏在「从不 emit」。）
 *   R2 死绑定：组件声明的事件，全仓模板零 `@x` / `v-on:x` 绑定 → 红。
 *      🔴 比较前必须**归一化大小写**：本仓组件用 camelCase 声明/emit（`openCart`），
 *      模板用 kebab-case 绑定（`@open-cart`）—— 不归一化会把这三个事件误判成死绑定。
 *   R3 锚点下限：解析出的事件声明总数必须 ≥ 下限（防「正则失效 → 扫到 0 条 → 恒绿」）。
 *
 * 已知边界（刻意声明，避免读成「全覆盖」）：
 *   · 只判「声明 ↔ emit ↔ 绑定」三者的**存在性**，不判事件 payload 形状是否匹配。
 *   · R2 按**事件名全仓匹配**，不做组件标签归属解析 ⇒ 不同组件的同名事件会互相「掩护」
 *     （A 组件的事件恰好与 B 组件同名且 B 被绑定时，A 的死绑定判不出来）。已知漏报。
 *   · 动态绑定（`v-on="handlers"` / `<component :is>`）不解析。
 *   · 范围限 consumer-mp + merchant-mp；admin-vue 的声明含嵌套对象 payload
 *     （`action: [{ key: string; row: any }]`）本解析器会把内层键误当事件名，故不纳入。
 *
 *   node scripts/check-mp-dead-emits.mjs
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { stripComments } from './check-mp-public-config-cache.mjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-mp-dead-emits]';

const APPS = ['clients/consumer-mp/src', 'clients/merchant-mp/src'];

/** 事件声明总数下限（2026-12-10 实测后锁定；正则失效会让计数归零）。 */
export const MIN_DECLARED = 20;

/** camelCase → kebab-case 归一化（`openCart` / `open-cart` / `update:landingError` 视为同一事件）。 */
export function normEvent(name) {
  return name.replace(/([a-z0-9])([A-Z])/g, '$1-$2').toLowerCase();
}

/** 递归收集 .vue（排除 .test.ts / 非组件文件）。 */
export function collectVueFiles(dir) {
  const out = [];
  const walk = (d) => {
    if (!existsSync(d)) return;
    for (const f of readdirSync(d, { withFileTypes: true })) {
      const p = join(d, f.name);
      if (f.isDirectory()) walk(p);
      else if (f.name.endsWith('.vue')) out.push(p);
    }
  };
  walk(dir);
  return out;
}

/**
 * 解析 `defineEmits<{ … }>()` 块内声明的事件名。
 * 支持三种形态：对象键（`close: []` / `'update:x': [v: string]`）与调用签名（`(e: 'done'): void`）。
 */
export function parseDeclaredEmits(text) {
  const names = new Set();
  for (const block of text.matchAll(/defineEmits\s*<\s*\{([\s\S]*?)\}\s*>\s*\(/g)) {
    // 按 { ; 换行 切片段，每片段只取**开头**的键 ⇒ 嵌套 payload 对象里的键不会被当成事件名
    for (const seg of block[1].split(/[{;\n]/)) {
      const m = seg.match(/^\s*(['"]?)([\w:-]+)\1\s*:/);
      if (m) names.add(m[2]);
    }
    for (const m of block[1].matchAll(/\(\s*e\s*:\s*['"]([\w:-]+)['"]/g)) names.add(m[1]);
  }
  return [...names];
}

/** 组件内实际 emit 的事件名（`emit('x')` / `$emit('x')`，含模板里的 `$emit`）。 */
export function parseEmittedNames(text) {
  const names = new Set();
  for (const m of text.matchAll(/\$?emit\s*\(\s*['"`]([^'"`]+)['"`]/g)) names.add(m[1]);
  return [...names];
}

/**
 * 模板里绑定的事件名。
 * 只扫 `<template>` 段 —— 否则 CSS 的 `@media` / `@keyframes` 会污染绑定集合；
 * 模板注释一并剥掉 —— 否则注释里的 `@refresh` 会把死绑定掩护成「有绑定」（§23 留痕注释正是此形态）。
 * 🔴 `v-model:arg` 语法糖隐含 `@update:arg` 绑定，必须认（本仓 HomeLanding 用的是此形态）。
 */
export function parseBoundNames(text) {
  const names = new Set();
  const tpl = (text.match(/<template[\s\S]*?<\/template>/g) || []).join('\n');
  const scope = tpl.replace(/<!--[\s\S]*?-->/g, ' ');
  for (const m of scope.matchAll(/@([\w:-]+)/g)) names.add(m[1]);
  for (const m of scope.matchAll(/\bv-on:([\w:-]+)/g)) names.add(m[1]);
  for (const m of scope.matchAll(/\bv-model(?::([\w-]+))?=/g)) {
    names.add(m[1] ? `update:${m[1]}` : 'update:modelValue');
  }
  return [...names];
}

/** 纯判定：给已收集好的材料，返回 { problems, stats }。 */
export function evaluate({ components, boundNorm, minDeclared }) {
  const problems = [];
  let declaredTotal = 0;

  for (const c of components) {
    const emitted = new Set(c.emitted.map(normEvent));
    for (const name of c.declared) {
      declaredTotal++;
      const n = normEvent(name);
      if (!emitted.has(n)) {
        problems.push(`R1 死 emit：${c.file} 声明了 '${name}' 但组件内零 emit 调用（§23 原型）`);
      }
      if (!boundNorm.has(n)) {
        problems.push(`R2 死绑定：${c.file} 声明了 '${name}' 但全仓模板零 @${name} 绑定`);
      }
    }
  }

  if (declaredTotal < minDeclared) {
    problems.push(
      `R3 锚点：只解析出 ${declaredTotal} 个事件声明（< 下限 ${minDeclared}）—— 正则或扫描范围可能已失效`
    );
  }
  return { problems, stats: { declaredTotal, componentCount: components.length } };
}

function main() {
  const components = [];
  const boundNorm = new Set();
  let vueCount = 0;

  for (const app of APPS) {
    for (const f of collectVueFiles(join(root, app))) {
      vueCount++;
      const text = stripComments(readFileSync(f, 'utf8'));
      const rel = relative(root, f).replace(/\\/g, '/');
      for (const b of parseBoundNames(text)) boundNorm.add(normEvent(b));
      const declared = parseDeclaredEmits(text);
      if (declared.length) {
        components.push({ file: rel, declared, emitted: parseEmittedNames(text) });
      }
    }
  }

  const result = evaluate({ components, boundNorm, minDeclared: MIN_DECLARED });
  if (result.problems.length) {
    console.error(`${TAG} FAIL:\n  ${result.problems.join('\n  ')}\n`);
    process.exit(1);
  }
  const s = result.stats;
  console.log(
    `${TAG} OK：${s.componentCount} 个组件的 ${s.declaredTotal} 个事件声明全部「真被 emit」且「真被绑定」` +
      `（扫描 ${vueCount} 个 .vue，绑定名已做 camel/kebab 归一化）`
  );
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  main();
}
