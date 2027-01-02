#!/usr/bin/env node
/**
 * check-stocktake-chain 同批负向夹具（S8③ / 2027-01-02 盘点闭环 V690）。
 *
 * 主门禁 `--selftest` 内嵌判据自检（含 2026-12-31 新增三条柜机详情「去盘点」入口判据：
 * 带 deviceId 放行 / 不带 deviceId 判红 / 详情页直调 openStocktakeDoor 判红）；
 * 本 sibling 夹具把「判据会红且不假绿」钉进 gate-test-coupling 可对账的执行链：
 *   ① 主门禁 --selftest 全部用例通过且标明含负向；
 *   ② --selftest 输出覆盖本批新增的三条柜机详情判据（防只删新用例假通过）；
 *   ③ 主门禁在真实仓面通过（fail-closed 锚点齐全）。
 *
 * 子进程必须走 lib/async-spawn 的 runAsync（同步 spawnSync 在 WorkBuddy 下 EBUSY，
 * check:gate-runtime-hygiene 判红）。
 *
 *   node scripts/check-stocktake-chain.test.mjs
 */
import assert from 'node:assert/strict';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';

const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const GATE = join(ROOT, 'scripts', 'check-stocktake-chain.mjs');
const TAG = '[check-stocktake-chain.test]';
let checks = 0;

function check(name, fn) {
  fn();
  checks += 1;
  console.log(`  ✓ ${name}`);
}

async function run(args) {
  const r = await runAsync(process.execPath, [GATE, ...args], { cwd: ROOT });
  assert.equal(r.spawnError, null, `子进程起不来：${r.spawnError}`);
  return r;
}

const selftest = await run(['--selftest']);

check('--selftest 全用例通过且含负向', () => {
  assert.equal(selftest.status, 0, selftest.stderr || selftest.stdout);
  assert.match(selftest.stdout, /--selftest 通过（\d+ 例，含负向）/);
});

check('--selftest 覆盖本批新增三条柜机详情判据（防删用例假绿）', () => {
  const out = `${selftest.stdout}\n${selftest.stderr}`;
  assert.ok(out.includes('柜机详情「去盘点」'), '缺柜机详情入口判据说明');
  assert.ok(out.includes('不带当前 deviceId'), '缺「不带 deviceId 判红」负向用例');
  assert.ok(out.includes('openStocktakeDoor'), '缺「详情页直调开门判红」负向用例');
});

const live = await run([]);

check('主门禁在真实仓面绿（锚点齐全）', () => {
  assert.equal(live.status, 0, live.stderr || live.stdout);
  assert.ok(
    `${live.stdout}${live.stderr}`.includes('OK'),
    `主门禁输出缺 OK：${live.stdout}${live.stderr}`
  );
});

console.log(`${TAG} OK：${checks} 项断言全过`);
