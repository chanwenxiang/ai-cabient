#!/usr/bin/env node
/**
 * `check-admin-write-perm-codes.mjs` 的负向夹具（S8③ 首条夹具）。
 *
 * 覆盖：
 *  ① 合规：查看/写码不构成前缀包含（['ops:a:edit','ops:a:delete']）⇒ 绿；
 *  ② 违规：查看码 ops:feedback 与写码 ops:feedback:reply 同处 OR ⇒ 红并点名查看码；
 *  ③ 2026-12-30 gate-root-env-ban 负向：旧 ADMIN_WRITE_PERM_ROOT /
 *     ADMIN_WRITE_PERM_BACKEND / ADMIN_WRITE_PERM_MIN_FILES 不得改根/降锚洗绿；
 *  ④ 还原违规文件 ⇒ 回绿。
 */
import assert from 'node:assert/strict';
import { createSandbox, expectGreen, expectRed, runGateWithEnv } from './lib/gate-sandbox.mjs';

const TAG = '[check-admin-write-perm-codes.test]';
const GATE = 'check-admin-write-perm-codes.mjs';
const SRC = 'clients/admin-vue/src';

const sb = createSandbox();
for (let i = 0; i < 20; i++) {
  sb.write(`${SRC}/views/Fake${i}.vue`, `<template><div>row ${i}</div></template>\n`);
}
// 后端必须能解析到至少一组显式 OR 注解（否则门禁判解析退化红）
sb.write(
  'services/demo/src/main/java/demo/DemoController.java',
  `package demo;
public class DemoController {
  @RequiresPermissions(value = {"ops:rbac:assign", "ops:rbac:assign:device"}, logical = RequiresPermissions.Logical.OR)
  public void assign() {}
}
`
);
sb.write(
  `${SRC}/views/Good.vue`,
  `<template><el-button v-hasPermi="['ops:a:edit', 'ops:a:delete']">ok</el-button></template>\n`
);
await expectGreen(GATE, sb.root);

const BAD = `${SRC}/views/Bad.vue`;
sb.write(
  BAD,
  `<template><el-button v-hasPermi="['ops:feedback', 'ops:feedback:reply']">del</el-button></template>\n`
);
await expectRed(GATE, sb.root, 'ops:feedback');

// 旧 env 改根/降锚点不得洗绿
const envR = await runGateWithEnv(GATE, sb.root, {
  ADMIN_WRITE_PERM_ROOT: `${sb.root}/__decoy_missing__`,
  ADMIN_WRITE_PERM_BACKEND: `${sb.root}/__decoy_missing__`,
  ADMIN_WRITE_PERM_MIN_FILES: '1'
});
assert.equal(envR.status, 1, `旧 ADMIN_WRITE_PERM_ROOT 不得改扫描根：exit=${envR.status}`);
assert.ok((envR.stderr || '').includes('ops:feedback'), '旧 env 下仍须点名查看码');

sb.write(BAD, '<template><div>ok</div></template>\n');
await expectGreen(GATE, sb.root);

console.log(`${TAG} OK：合规绿 / 查看码当写码红 / 旧 env 改根无效 / 还原回绿`);
