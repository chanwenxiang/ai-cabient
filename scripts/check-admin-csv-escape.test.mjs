#!/usr/bin/env node
/**
 * `check-admin-csv-escape.mjs` 的负向夹具（S8③ 首条夹具）。
 *
 * 覆盖：
 *  ① 合规：20+ 文件扫描面 + 自产 CSV 走共享 escapeCsvCell ⇒ 绿；
 *  ② 违规：手写 replace(/"/g 拼 CSV 且不引用共享转义 ⇒ 红且点名手写形态；
 *  ③ 2026-12-30 gate-root-env-ban 负向：旧 ADMIN_CSV_ESCAPE_ROOT 指空树 /
 *     ADMIN_CSV_ESCAPE_MIN_FILES=1 不得把违规洗绿（仍按沙箱副本仓根判红）；
 *  ④ 还原违规文件 ⇒ 回绿。
 */
import assert from 'node:assert/strict';
import { createSandbox, expectGreen, expectRed, runGateWithEnv } from './lib/gate-sandbox.mjs';

const TAG = '[check-admin-csv-escape.test]';
const GATE = 'check-admin-csv-escape.mjs';
const SRC = 'clients/admin-vue/src';

const sb = createSandbox();
for (let i = 0; i < 20; i++) {
  sb.write(`${SRC}/views/Fake${i}.vue`, `<template><div>row ${i}</div></template>\n`);
}
sb.write(
  `${SRC}/views/GoodExport.vue`,
  `<script setup lang="ts">
import { escapeCsvCell } from '@/utils/csv';
function exportIt(rows: string[][]) {
  const text = rows.map((r) => r.map((c) => escapeCsvCell(c)).join(',')).join('\\n');
  const blob = new Blob([text], { type: 'text/csv' });
  void blob;
}
</script>
`
);
await expectGreen(GATE, sb.root);

const BAD = `${SRC}/views/BadExport.vue`;
sb.write(
  BAD,
  `<script setup lang="ts">
function exportIt(rows: string[][]) {
  const csv = rows.map((r) => r.map((c) => '"' + String(c).replace(/"/g, '""') + '"').join(',')).join('\\n');
  const blob = new Blob([csv], { type: 'text/csv' });
  void blob;
}
</script>
`
);
await expectRed(GATE, sb.root, '手写引号转义');

// 旧 env 改根/降锚点不得把违规洗绿
const envR = await runGateWithEnv(GATE, sb.root, {
  ADMIN_CSV_ESCAPE_ROOT: `${sb.root}/__decoy_missing__`,
  ADMIN_CSV_ESCAPE_MIN_FILES: '1'
});
assert.equal(envR.status, 1, `旧 ADMIN_CSV_ESCAPE_ROOT 不得改扫描根：exit=${envR.status}`);
assert.ok((envR.stderr || '').includes('手写引号转义'), '旧 env 下仍须报手写引号转义');

sb.write(BAD, '<template><div>ok</div></template>\n');
await expectGreen(GATE, sb.root);

console.log(`${TAG} OK：合规绿 / 手写引号转义红 / 旧 env 改根无效 / 还原回绿`);
