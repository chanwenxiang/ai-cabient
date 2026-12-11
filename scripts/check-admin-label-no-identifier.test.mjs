#!/usr/bin/env node
/**
 * `check-admin-label-no-identifier.mjs` 的负向夹具。
 * 判据以「扫描目录可注入」方式测试：临时在扫描面内放一个含 `label="userId"` 的 .vue
 * 应红；含 `label="编号"` / `label="ID"` 的对照应绿——三态同跑，证明判据非恒绿/恒红。
 *
 *   node scripts/check-admin-label-no-identifier.test.mjs
 *
 * 注：用 scripts/lib/async-spawn.mjs 的 runAsync 而非 spawnSync——
 * check-gate-runtime-hygiene 判据 1 禁止 check-*.mjs（含 .test.mjs）使用同步 spawn
 * （2026-12-02 CI mini-programs job 红因）。
 */
import fs from 'node:fs';
import path from 'node:path';
import { runAsync } from './lib/async-spawn.mjs';

const ROOT = process.cwd();
const script = path.join(ROOT, 'scripts/check-admin-label-no-identifier.mjs');
// 🔴 探针必须放在点开头子目录（.gate-probe）而非 views 直下：
//    prettier format:check 的 glob `clients/**/*.vue` 会扫到 views 直下的探针，
//    与 preflight 的 format:check 步骤竞态（2026-12-05 连续 3 次 preflight 假红）。
//    prettier 默认不展开点开头目录，而门禁 walk() 不跳点目录（只跳 node_modules|dist）
//    ⇒ 探针仍在门禁真实扫描面（views 子树）内，判据保真；对 prettier 隐身。
const probeDir = path.join(ROOT, 'clients/admin-vue/src/views/.gate-probe');
fs.mkdirSync(probeDir, { recursive: true });
const probe = path.join(probeDir, '__label_gate_probe__.vue');

let checks = 0;
async function runCase(fileContent, _expectExit) {
  fs.writeFileSync(probe, fileContent, 'utf8');
  const r = await runAsync(process.execPath, [script], { cwd: ROOT, encoding: 'utf8' });
  checks++;
  return { exit: r.status ?? 1, out: (r.stdout || '') + (r.stderr || '') };
}

try {
  // A：合法中文 label → 绿
  let r = await runCase('<template><el-table-column label="编号" /></template>', 0);
  if (r.exit !== 0) throw new Error(`中文 label 应绿，exit=${r.exit}\n${r.out}`);
  // B：全大写缩写 ID → 绿（合法）
  r = await runCase('<template><el-table-column label="ID" /></template>', 0);
  if (r.exit !== 0) throw new Error(`label="ID" 应绿，exit=${r.exit}\n${r.out}`);
  // C：驼峰变量名 → 红（本门禁核心）
  r = await runCase('<template><el-table-column label="userId" /></template>', 1);
  if (r.exit !== 1) throw new Error(`label="userId" 应红，exit=${r.exit}\n${r.out}`);
  if (!/userId/.test(r.out)) throw new Error(`红输出应指名 userId：${r.out}`);

  // D：CrudTable 回退链防回归——页面漏传 sort-field-label 时组件回退不得再用原始 sortProp
  //   （2026-12-02 单点修复：改为列声明反查中文列名 → 「编号」；此处钉住防止回退被改回去。
  //    门禁正文正则扫不到 sort-field-label 漏传（负向后视排除连字符），故只能在此静态钉住）
  const crud = fs.readFileSync(
    path.join(ROOT, 'clients/admin-vue/src/components/CrudTable.vue'),
    'utf8'
  );
  if (/sortFieldLabel\s*\|\|\s*table\.sortProp/.test(crud)) {
    throw new Error(
      'CrudTable 排序标签回退不得直接用 table.sortProp（变量名泄漏起因，见 2026-12-02 修复）'
    );
  }
  if (!/不回退到原始 sortProp|label !== table\.sortProp/.test(crud)) {
    throw new Error('CrudTable 回退链应有「列声明反查 + 安全词兜底」的修复痕迹');
  }
  checks++;
} finally {
  fs.rmSync(probe, { force: true });
}

console.log(
  `[check-admin-label-no-identifier.test] OK：${checks} 例（中文绿 / ID 绿 / 驼峰红 / CrudTable 回退链）`
);
