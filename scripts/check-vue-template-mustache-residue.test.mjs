#!/usr/bin/env node
/**
 * `check-vue-template-mustache-residue.mjs` 的负向夹具（2026-12-29 会员页 `}}` 残留）。
 *
 *   node scripts/check-vue-template-mustache-residue.test.mjs
 */
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  evaluateTemplates,
  SCAN_AREAS,
  MIN_INTERPOLATIONS,
  MIN_TEMPLATES
} from './check-vue-template-mustache-residue.mjs';

const TAG = '[check-vue-template-mustache-residue.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const LOW = { minTemplates: 1, minInterpolations: 0 };
const vueProblems = (templateInner) =>
  evaluateTemplates(
    { 'x/Page.vue': `<template>\n${templateInner}\n</template>\n<script>const a = '}}';</script>` },
    LOW
  ).problems;
const axmlProblems = (src) => evaluateTemplates({ 'x/page.axml': src }, LOW).problems;

// 1) 正例：普通插值、对象字面量、字符串里的 }}、多行三元、属性花括号不误报
assert(vueProblems('<view>{{ amount }} 元</view>').length === 0, '普通插值不应红');
assert(vueProblems('<view>{{ { a: 1 }.a }}</view>').length === 0, '对象字面量插值不应红');
assert(vueProblems("<view>{{ x ? '}}' : '' }}</view>").length === 0, '字符串里的 }} 不应红');
assert(vueProblems("<view>{{\n  ok ? '毛额' : '净额'\n}}</view>").length === 0, '多行插值不应红');
assert(
  vueProblems('<view :style="{ color: c }" placeholder="如 {{name}}">{{ label }}</view>').length ===
    0,
  'Vue 属性值花括号不应红'
);
assert(
  vueProblems('<!-- 旧文案 }} --><view>{{ a }}</view>').length === 0,
  'HTML 注释里的 }} 不应红'
);
assert(
  vueProblems('<view v-pre>{{ literal }} }}</view><view>{{ a }}</view>').length === 0,
  'v-pre 子树字面量不应红'
);
assert(
  vueProblems('<template v-if="a > 0"><view>{{ a }}</view></template>').length === 0,
  '嵌套 template 属性含 > 不应红'
);

// 2) 负例：孤立 }}（会员页原样）必须红并报行号
const residue = vueProblems('<view>会员价 {{ price }}</view>\n<text>元 }}</text>');
assert(
  residue.some((p) => /孤立 \}\}/.test(p)),
  '孤立 }} 必须红'
);
assert(
  residue.some((p) => /Page\.vue:3/.test(p)),
  '孤立 }} 须报正确行号'
);

// 3) 负例：空插值、未闭合、插值内孤立单 } 必须红
assert(
  vueProblems('<view>{{}}</view>').some((p) => /空插值/.test(p)),
  '空插值必须红'
);
assert(
  vueProblems('<view>{{ }}</view>').some((p) => /空插值/.test(p)),
  '空白插值必须红'
);
assert(
  vueProblems('<view>{{ amount </view>').some((p) => /未闭合/.test(p)),
  '未闭合插值必须红'
);
assert(
  vueProblems('<view>{{ a } b }}</view>').some((p) => /孤立单/.test(p)),
  '插值内孤立单 } 必须红'
);

// 4) AXML：属性绑定合法，属性/文本残留必须红
assert(
  axmlProblems('<view class="{{cls}}">{{ title }}</view>').length === 0,
  'AXML 属性绑定不应红'
);
assert(
  axmlProblems('<view class="{{cls}}">标题 }}</view>').some((p) => /孤立 \}\}/.test(p)),
  'AXML 文本孤立 }} 必须红'
);
assert(
  axmlProblems('<view class="x}}">{{ title }}</view>').some((p) => /属性值里孤立/.test(p)),
  'AXML 属性孤立 }} 必须红'
);
assert(
  axmlProblems('<view class="{{cls">{{ title }}</view>').some((p) => /未闭合/.test(p)),
  'AXML 属性未闭合必须红'
);

// 5) fail-closed：锚点不足一律红
assert(evaluateTemplates({}).problems.length >= 2, '零文件必须红（模板/插值锚点）');
assert(
  evaluateTemplates({ 'x/Page.vue': '<template><view>{{ a }}</view></template>' }).problems.some(
    (p) => /只解析到 1 个模板段/.test(p)
  ),
  '默认锚点下单文件必须红（防扫描面缩水假绿）'
);

// 5b) 语义补（2026-12-30）：v-pre 不得泄漏到兄弟节点、嵌套 template 内残留、注释未闭合
assert(
  vueProblems('<view v-pre>{{ literal }}</view><view>尾巴 }}</view>').some((p) =>
    /孤立 \}\}/.test(p)
  ),
  'v-pre 兄弟节点残留必须红'
);
assert(
  vueProblems('<template v-if="ok"><view>尾巴 }}</view></template>').some((p) =>
    /孤立 \}\}/.test(p)
  ),
  '嵌套 template 内残留必须红'
);
assert(
  vueProblems('<!-- 未闭合注释 <view>{{ a }}</view>').some((p) => /注释未闭合/.test(p)),
  'HTML 注释未闭合必须红'
);

// 6) 真实仓面：三端 .vue 当前零残留且锚点达标
function walk(dir, ext, out = []) {
  for (const name of readdirSync(dir).sort()) {
    const full = join(dir, name);
    const st = statSync(full);
    if (st.isDirectory()) {
      if (name === 'node_modules' || name === 'dist') continue;
      walk(full, ext, out);
    } else if (name.endsWith(ext)) out.push(full);
  }
  return out;
}
const files = {};
const areaCounts = {};
for (const area of SCAN_AREAS) {
  const abs = join(ROOT, area.dir);
  assert(existsSync(abs), `扫描目录应存在 ${area.dir}`);
  const found = walk(abs, area.ext);
  areaCounts[area.dir] = found.length;
  for (const full of found) {
    files[relative(ROOT, full).replace(/\\/g, '/')] = readFileSync(full, 'utf8');
  }
}
const real = evaluateTemplates(files, { areaCounts });
assert(
  real.problems.length === 0,
  `真实仓面应零残留且锚点达标（模板≥${MIN_TEMPLATES}/插值≥${MIN_INTERPOLATIONS}）：${real.problems.slice(0, 10).join('; ')}`
);

console.log(
  `${TAG} OK：${checks} 项断言全过（真实仓面 ${real.stats.files} 文件 / ${real.stats.templates} 模板段 / ${real.stats.interpolations} 插值）`
);
