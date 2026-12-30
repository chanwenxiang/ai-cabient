#!/usr/bin/env node
/**
 * 门禁：admin 后台 UI 标签不得泄漏代码变量名。
 *
 * 背景（2026-12-01 用户截图）：「机器账单」排序控件显示「按billId」——CrudTable 的
 * sort-field-label 缺省回退用字段名（billId），而页面漏传中文标签；同批排查出
 * 列头 label="userId"、表单 label="userId"/"websocket" 等共 9 处（LineRoutesView、
 * MachinePayeeBillsView、MerchantFeeLedgerView、SettlementPayeesView、
 * SystemConfigView、growth 三页的「按ID」）。
 *
 * 判据：`clients/admin-vue/src/views` 与 `.../components` 下所有 .vue 里静态
 *   `label="X"`（el-table-column / el-form-item）的 X 为 **camelCase 标识符形态**
 *   （首段小写 + 至少一个驼峰段，如 userId/userName/billId）⇒ 红。
 *   中文、全大写缩写（ID/URL）、纯小写单词（websocket 等，多为技术名词）不命中；
 *   动态 `:label="…"`（运行时字典值）不扫。
 *
 * A/B 已验证：注入 label="userId" 红；label="编号"/label="ID" 绿。
 *
 * 用法：node scripts/check-admin-label-no-identifier.mjs
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

// 扫描根固定仓根（2026-12-30 gate-root-env-ban）：不接受环境变量改根
// （CI 可被改指假树假绿），也不再依赖 cwd；负向夹具把门禁复制进沙箱
// scripts/ 后 spawn（探针仍只写沙箱，避免与并行真门禁竞态，2026-12-25
// CI ENOENT 教训不变）。
const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const SCAN_DIRS = [
  path.join(ROOT, 'clients/admin-vue/src/views'),
  path.join(ROOT, 'clients/admin-vue/src/components')
];

// 🔴 只匹配静态 label="…"：:label="…（动态绑定）的值是变量名是合法的，
//    必须用负向后视排除，否则 15 处动态绑定的计算标签全部误报（首轮实测）。
const CAMEL_RE = /(?<![:\w.-])label="([a-z]+(?:[A-Z][a-z0-9]+)+)"/g;

function walk(dir, acc = []) {
  if (!fs.existsSync(dir)) return acc;
  for (const ent of fs.readdirSync(dir, { withFileTypes: true })) {
    const p = path.join(dir, ent.name);
    if (ent.isDirectory()) {
      if (/node_modules|dist/.test(ent.name)) continue;
      walk(p, acc);
    } else if (/\.vue$/.test(ent.name)) acc.push(p);
  }
  return acc;
}

const hits = [];
let files = 0;
for (const dir of SCAN_DIRS) {
  for (const abs of walk(dir)) {
    files++;
    const rel = path.relative(ROOT, abs).replace(/\\/g, '/');
    const src = fs.readFileSync(abs, 'utf8');
    for (const m of src.matchAll(CAMEL_RE)) {
      const line = src.slice(0, m.index).split('\n').length;
      hits.push({ rel, line, label: m[1] });
    }
  }
}

if (hits.length) {
  console.error(`[check-admin-label-no-identifier] FAIL：${hits.length} 处 label 泄漏代码变量名：`);
  for (const h of hits) console.error(`  ${h.rel}:${h.line}  label="${h.label}"`);
  console.error('  修复：改为业务中文（列名/表单项名与排序标签 sort-field-label 一致）。');
  process.exit(1);
}
console.log(`[check-admin-label-no-identifier] OK：${files} 个 .vue 无变量名泄漏`);
