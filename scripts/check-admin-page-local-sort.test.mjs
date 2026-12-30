#!/usr/bin/env node
/**
 * `check-admin-page-local-sort.mjs` 的负向夹具（2026-12-29 服务端分页+本地排序假顺序）。
 *
 *   node scripts/check-admin-page-local-sort.test.mjs
 */
import { existsSync, readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  evaluateLocalSorts,
  MIN_FETCH_PAGE,
  MIN_VIEW_FILES
} from './check-admin-page-local-sort.mjs';

const TAG = '[check-admin-page-local-sort.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const LOW = { minFiles: 1, minFetchPage: 1 };
const page = (fetchBody, extra = '') =>
  [
    '<template><view /></template>',
    '<script setup>',
    'const crud = useCrudTable({',
    '  fetchPage: async (params) => {',
    fetchBody,
    '  }',
    '});',
    extra,
    '</script>'
  ].join('\n');
const problemsOf = (src) => evaluateLocalSorts({ 'x/ListView.vue': src }, LOW).problems;

// 1) 正例：排序透传后端、非行集合排序、fetchPage 外排序都不误报
assert(
  problemsOf(
    page(
      "    const q = new URLSearchParams({ sortProp: params.sortProp || '' });\n" +
        '    const data = await api.request(AdminEndpoints.list(q));\n' +
        '    return { items: data.items || [], total: data.total };'
    )
  ).length === 0,
  '排序透传后端不应红'
);
assert(
  problemsOf(
    page(
      '    const options = dicts.sort((a, b) => a.code - b.code);\n' +
        '    const data = await api.request(AdminEndpoints.list());\n' +
        '    return { items: data.items, total: data.total };'
    )
  ).length === 0,
  'fetchPage 内非行集合排序不应红'
);
assert(
  problemsOf(
    page(
      '    const data = await api.request(AdminEndpoints.list());\n' +
        '    return { items: data.items, total: data.total };',
      'const top = [...ranks.value].sort((a, b) => b.v - a.v).slice(0, 5);'
    )
  ).length === 0,
  'fetchPage 外全量集合排序不应红'
);
assert(
  problemsOf(
    page(
      '    // 旧写法 data.items.sort(...) 已删，排序走后端\n' +
        '    const data = await api.request(AdminEndpoints.list());\n' +
        '    return { items: data.items, total: data.total };'
    )
  ).length === 0,
  '注释里的 .sort( 不应红'
);

// 2) 负例：本页行各种本地排序形态必须红
for (const [label, body] of [
  [
    'data.items.sort',
    '    const data = await api.request(x);\n    data.items.sort((a, b) => a.id - b.id);\n    return { items: data.items, total: data.total };'
  ],
  [
    'rows.sort',
    '    const rows = data.items;\n    rows.sort((a, b) => a.id - b.id);\n    return { items: rows, total: 0 };'
  ],
  [
    '展开拷贝',
    '    const data = await api.request(x);\n    return { items: [...data.items].sort((a, b) => a.id - b.id), total: data.total };'
  ],
  [
    '赋值别名',
    '    const data = await api.request(x);\n    const pageRows = data.items;\n    pageRows.toSorted((a, b) => a.id - b.id);\n    return { items: pageRows, total: data.total };'
  ],
  [
    '链式子集',
    '    const data = await api.request(x);\n    return { items: data.items.filter((r) => r.ok).sort((a, b) => a.id - b.id), total: data.total };'
  ]
]) {
  assert(
    problemsOf(page(body)).some((p) => /本地排序/.test(p)),
    `${label} 本地排序必须红`
  );
}

// 3) fail-closed：锚点不足一律红
assert(evaluateLocalSorts({}).problems.length >= 2, '零文件必须红（文件/fetchPage 锚点）');
assert(
  evaluateLocalSorts({
    'x/ListView.vue': page('    return { items: [], total: 0 };')
  }).problems.some((p) => /只解析到 1 个 fetchPage/.test(p)),
  '默认锚点下单文件必须红（防扫描面缩水假绿）'
);

// 3b) 语义补（2026-12-30）：data.content/records、sortBy 工具函数、方法简写 fetchPage
assert(
  problemsOf(
    page(
      '    const data = await api.request(x);\n    data.content.sort((a, b) => a.id - b.id);\n    return { items: data.content, total: data.total };'
    )
  ).some((p) => /本地排序/.test(p)),
  'data.content 本地排序必须红'
);
assert(
  problemsOf(
    page(
      '    const data = await api.request(x);\n    return { items: _.sortBy(data.items, "id"), total: data.total };'
    )
  ).some((p) => /本地排序/.test(p)),
  '_.sortBy(data.items) 本地排序必须红'
);
assert(
  evaluateLocalSorts(
    {
      'x/ListView.vue':
        '<template><view /></template><script setup>const crud = useCrudTable({' +
        'async fetchPage(params) { const data = await api.request(x);' +
        ' data.items.sort((a, b) => a.id - b.id); return { items: data.items, total: 0 }; }' +
        '});</script>'
    },
    LOW
  ).problems.some((p) => /本地排序/.test(p)),
  '方法简写 fetchPage 内本地排序必须红'
);

// 4) 真实仓面：admin views 当前零本页本地排序且锚点达标
const viewsDir = join(ROOT, 'clients/admin-vue/src/views');
assert(existsSync(viewsDir), 'views 目录应存在');
function walk(dir, out = []) {
  for (const name of readdirSync(dir).sort()) {
    const full = join(dir, name);
    if (statSync(full).isDirectory()) walk(full, out);
    else if (name.endsWith('.vue')) out.push(full);
  }
  return out;
}
const files = {};
for (const full of walk(viewsDir)) {
  files[relative(ROOT, full).replace(/\\/g, '/')] = readFileSync(full, 'utf8');
}
const real = evaluateLocalSorts(files);
assert(
  real.problems.length === 0,
  `真实仓面应零本页本地排序且锚点达标（views≥${MIN_VIEW_FILES}/fetchPage≥${MIN_FETCH_PAGE}）：${real.problems.slice(0, 10).join('; ')}`
);

console.log(
  `${TAG} OK：${checks} 项断言全过（真实仓面 ${real.stats.files} views / ${real.stats.fetchPages} fetchPage）`
);
