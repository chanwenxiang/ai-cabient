#!/usr/bin/env node
/**
 * `check-shared-dist-fresh.mjs` 的负向夹具（S8③ 首条夹具）。
 *
 * 在系统临时目录搭一个最小 git 仓（fake tsc 把 src/* 原样产出到 outDir），
 * 覆盖门禁核心判据：
 *  ① 已跟踪 dist 与重新编译结果一致 ⇒ 绿；
 *  ② dist 被改落后 ⇒ 红且点名 dist 落后；
 *  ③ 新增源文件未提交产物 ⇒ 红且点名未被 git 跟踪；
 *  ④ 还原后回绿；临时目录清理 best-effort（不改变已定版结果）。
 */
import assert from 'node:assert/strict';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const GATE = join(ROOT, 'scripts', 'check-shared-dist-fresh.mjs');
const TAG = '[check-shared-dist-fresh.test]';
const sb = mkdtempSync(join(tmpdir(), 'shared-dist-fresh-test-'));

function put(rel, content) {
  const abs = join(sb, rel);
  mkdirSync(dirname(abs), { recursive: true });
  writeFileSync(abs, content, 'utf8');
}

async function git(args) {
  const r = await runAsync('git', args, { cwd: sb });
  if (r.status !== 0) throw new Error(`git ${args.join(' ')} 失败：${r.stderr || r.stdout}`);
  return r.stdout;
}

async function runGate() {
  const r = await runAsync(process.execPath, [join(sb, 'scripts', 'check-shared-dist-fresh.mjs')], {
    cwd: sb
  });
  return { code: r.status, out: `${r.stdout || ''}${r.stderr || ''}` };
}

try {
  put('scripts/check-shared-dist-fresh.mjs', readFileSync(GATE, 'utf8'));
  put(
    'scripts/lib/async-spawn.mjs',
    readFileSync(join(ROOT, 'scripts', 'lib', 'async-spawn.mjs'), 'utf8')
  );
  // fake 包内 tsc：把 src/* 逐文件原样复制到 --outDir（.ts 改 .js）
  put(
    'packages/shared-demo/node_modules/typescript/bin/tsc',
    `const fs=require('fs'),path=require('path');
const out=process.argv[process.argv.indexOf('--outDir')+1];
const src=path.join(process.cwd(),'packages/shared-demo/src');
fs.mkdirSync(out,{recursive:true});
for(const f of fs.readdirSync(src)) fs.copyFileSync(path.join(src,f),path.join(out,f.replace(/\\.ts$/,'.js')));
`
  );
  put('packages/shared-demo/tsconfig.json', '{ "compilerOptions": { "outDir": "dist" } }\n');
  put('packages/shared-demo/src/index.ts', "export const v = 'SRC';\n");
  put('packages/shared-demo/dist/index.js', "export const v = 'SRC';\n");
  await git(['init', '-q']);
  await git(['config', 'user.email', 'selftest@example.invalid']);
  await git(['config', 'user.name', 'selftest']);
  await git(['add', '-A']);
  await git(['commit', '-q', '-m', 'baseline']);

  // ① 基线一致 ⇒ 绿
  const base = await runGate();
  assert.equal(base.code, 0, `基线应绿：${base.out.slice(-300)}`);

  // ② dist 落后（工作树改了已跟踪 dist）⇒ 红
  put('packages/shared-demo/dist/index.js', "export const v = 'STALE';\n");
  const stale = await runGate();
  assert.equal(stale.code, 1, 'dist 落后必须红');
  assert.ok(stale.out.includes('dist 落后'), `红因应指出 dist 落后：${stale.out.slice(-300)}`);
  put('packages/shared-demo/dist/index.js', "export const v = 'SRC';\n");
  const back = await runGate();
  assert.equal(back.code, 0, `还原后应回绿：${back.out.slice(-300)}`);

  // ③ 新增源文件但未提交产物 ⇒ 红
  put('packages/shared-demo/src/extra.ts', 'export const extra = 1;\n');
  const untracked = await runGate();
  assert.equal(untracked.code, 1, '新增源文件未提交产物必须红');
  assert.ok(
    untracked.out.includes('未被 git 跟踪'),
    `红因应指出产物未跟踪：${untracked.out.slice(-300)}`
  );
} finally {
  try {
    rmSync(sb, { recursive: true, force: true });
  } catch (e) {
    console.warn(
      `${TAG} WARN 沙箱清理失败（best-effort，不改变已定版结果）：${sb}（${e?.message ?? e}）`
    );
  }
}

console.log(`${TAG} OK：基线绿 / dist 落后红 / 未跟踪产物红 / 还原绿 / 零残留`);
