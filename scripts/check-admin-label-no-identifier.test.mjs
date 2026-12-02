#!/usr/bin/env node
/**
 * `check-admin-label-no-identifier.mjs` 的负向夹具。
 * 判据以「扫描目录可注入」方式测试：临时在扫描面内放一个含 `label="userId"` 的 .vue
 * 应红；含 `label="编号"` / `label="ID"` 的对照应绿——三态同跑，证明判据非恒绿/恒红。
 *
 *   node scripts/check-admin-label-no-identifier.test.mjs
 */
import { spawnSync } from 'node:child_process';
import fs from 'node:fs';
import path from 'node:path';

const ROOT = process.cwd();
const script = path.join(ROOT, 'scripts/check-admin-label-no-identifier.mjs');
const probeDir = path.join(ROOT, 'clients/admin-vue/src/views');
const probe = path.join(probeDir, '__label_gate_probe__.vue');

let checks = 0;
function runCase(fileContent, expectExit) {
  fs.writeFileSync(probe, fileContent, 'utf8');
  const r = spawnSync(process.execPath, [script], { cwd: ROOT, encoding: 'utf8' });
  checks++;
  return { exit: r.status ?? 1, out: (r.stdout || '') + (r.stderr || '') };
}

try {
  // A：合法中文 label → 绿
  let r = runCase('<template><el-table-column label="编号" /></template>', 0);
  if (r.exit !== 0) throw new Error(`中文 label 应绿，exit=${r.exit}\n${r.out}`);
  // B：全大写缩写 ID → 绿（合法）
  r = runCase('<template><el-table-column label="ID" /></template>', 0);
  if (r.exit !== 0) throw new Error(`label="ID" 应绿，exit=${r.exit}\n${r.out}`);
  // C：驼峰变量名 → 红（本门禁核心）
  r = runCase('<template><el-table-column label="userId" /></template>', 1);
  if (r.exit !== 1) throw new Error(`label="userId" 应红，exit=${r.exit}\n${r.out}`);
  if (!/userId/.test(r.out)) throw new Error(`红输出应指名 userId：${r.out}`);
} finally {
  fs.rmSync(probe, { force: true });
}

console.log(`[check-admin-label-no-identifier.test] OK：${checks} 例（中文绿 / ID 绿 / 驼峰红）`);
