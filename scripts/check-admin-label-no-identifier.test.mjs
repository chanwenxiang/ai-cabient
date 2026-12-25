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
import os from 'node:os';
import path from 'node:path';
import { runAsync } from './lib/async-spawn.mjs';

const ROOT = process.cwd();
const script = path.join(ROOT, 'scripts/check-admin-label-no-identifier.mjs');
// 🔴 2026-12-25：探针移出仓库、放进 os.tmpdir() 沙箱（GATE_ROOT 传给门禁），不再写真实
//    clients/admin-vue/src/views/.gate-probe。旧方案与并行执行的真实门禁
//    check:admin-label-no-identifier 竞态：真门禁 walk 到探针后、readFileSync 前探针被删
//    ⇒ 未捕获 ENOENT（CI mini-programs run 51696882744 实测），或误扫到 userId 探针假红。
//    沙箱内目录结构保持 clients/admin-vue/src/{views,components} 不变 ⇒ 门禁判据完全保真。
const sandbox = fs.mkdtempSync(path.join(os.tmpdir(), 'aicabinet-label-gate-'));
const probeDir = path.join(sandbox, 'clients/admin-vue/src/views/.gate-probe');
fs.mkdirSync(probeDir, { recursive: true });
const probe = path.join(probeDir, '__label_gate_probe__.vue');

let checks = 0;
async function runCase(fileContent, _expectExit) {
  fs.writeFileSync(probe, fileContent, 'utf8');
  const r = await runAsync(process.execPath, [script], {
    cwd: ROOT,
    encoding: 'utf8',
    env: { ...process.env, GATE_ROOT: sandbox }
  });
  checks++;
  return { exit: r.status ?? 1, out: (r.stdout || '') + (r.stderr || '') };
}

try {
  // A：合法中文 label → 绿
  let r = await runCase('<template><el-table-column label="编号" /></template>', 0);
  if (r.exit !== 0) throw new Error(`中文 label 应绿，exit=${r.exit}\n${r.out}`);
  if (!r.out.includes('1 个 .vue'))
    throw new Error(`沙箱必须真扫到 1 个探针文件（防空目录假绿）：${r.out}`);
  checks++;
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
  fs.rmSync(sandbox, { recursive: true, force: true });
}

console.log(
  `[check-admin-label-no-identifier.test] OK：${checks} 例（中文绿 / ID 绿 / 驼峰红 / CrudTable 回退链）`
);
