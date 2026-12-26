#!/usr/bin/env node
/**
 * `run-python-fixture.mjs` 的负向自测：证明 drift.py 报错时退出码真传导为红，
 * 而不是被执行器吞掉（夹具接线后最怕「跑了但红不出来」）。
 *
 *   node scripts/run-python-fixture.test.mjs
 *
 * 接线：package.json `check:audit-gates-wiring` 链内（与 run-audit-gates.test
 * 同列，串行独占组），聚合链 / CI / preflight 由此覆盖。
 */
import assert from 'node:assert/strict';
import { rmSync, writeFileSync } from 'node:fs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';
import { pythonCandidates, resolveFixtureTarget } from './run-python-fixture.mjs';

const TAG = '[run-python-fixture.test]';
const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const WRAPPER = resolve(ROOT, 'scripts/run-python-fixture.mjs');
let checks = 0;
function check(cond, message) {
  checks++;
  assert.ok(cond, `${TAG} ${message}`);
}

// ── 候选解释器排序：Windows 先 python/py，Linux 先 python3 ──
check(pythonCandidates('win32')[0].cmd === 'python', 'win32 首选 python');
check(
  pythonCandidates('win32').some((c) => c.cmd === 'py' && c.args.join() === '-3'),
  'win32 含 py -3 启动器候选'
);
check(pythonCandidates('linux')[0].cmd === 'python3', 'linux 首选 python3');

// ── 目标路径只认 scripts/devops/*.py，越界/错形态 fail-closed ──
check(
  resolveFixtureTarget('scripts/devops/verify-x-drift.py')?.rel ===
    'scripts/devops/verify-x-drift.py',
  'devops 下 .py 应放行'
);
check(resolveFixtureTarget('scripts/check-x.mjs') === null, '非 devops/.py 形态须拒绝');
check(
  resolveFixtureTarget('scripts/devops/../../etc/probe.py') === null,
  '.. 越界路径须拒绝'
);
check(resolveFixtureTarget('') === null && resolveFixtureTarget(undefined) === null, '无参数须拒绝');

async function runWrapper(args) {
  return runAsync(process.execPath, [WRAPPER, ...args], { cwd: ROOT });
}

// ── 退出码传导：夹具 exit 3 ⇒ 执行器 exit 3（门禁红）；exit 0 ⇒ 0 ──
// 临时夹具必须落在 scripts/devops/（执行器只认该目录），唯一名 + finally 清理；
// 本测试在聚合链串行独占组内跑，不与其它门禁并发，不会污染它们的扫描面。
const probeRel = `scripts/devops/verify-python-fixture-probe-${process.pid}.py`;
const probeAbs = resolve(ROOT, probeRel);
try {
  writeFileSync(probeAbs, 'import sys\nprint("probe-red")\nsys.exit(3)\n');
  const red = await runWrapper([probeRel]);
  check(red.status === 3, `夹具 exit 3 须传导为 3，实得 ${red.status}（${red.stderr}）`);
  check(red.stdout.includes('probe-red'), '夹具 stdout 须透传');

  writeFileSync(probeAbs, 'print("probe-green")\n');
  const green = await runWrapper([probeRel]);
  check(green.status === 0, `夹具 exit 0 须传导为 0，实得 ${green.status}（${green.stderr}）`);
} finally {
  rmSync(probeAbs, { force: true });
}

// ── 缺失/越界目标 exit 2，不许当成绿 ──
const missing = await runWrapper(['scripts/devops/verify-no-such-fixture.py']);
check(missing.status === 2, `夹具文件缺失须 exit 2，实得 ${missing.status}`);
const outside = await runWrapper(['scripts/check-line-endings.mjs']);
check(outside.status === 2, `非 devops .py 目标须 exit 2，实得 ${outside.status}`);

console.log(`${TAG} OK：${checks} 项断言通过`);
