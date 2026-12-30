#!/usr/bin/env node
/** `check-todo-type-coverage.mjs` 负向用例（S8③ 销账）：后端新增字典码未进前端快照 ⇒ 红。
 *   node scripts/check-todo-type-coverage.test.mjs */
import { writeFileSync, readFileSync } from 'node:fs';
import { createSandbox, expectGreen, expectRed, runGateWithEnv } from './lib/gate-sandbox.mjs';

const TAG = '[check-todo-type-coverage.test]';
let checks = 0;
try {
  const sb = createSandbox();
  sb.copy('services/trade-service/src/main/java/com/aicabinet/trade/service/SysDictBootstrap.java');
  sb.copy('clients/merchant-mp/src/utils/todo-list.test.ts');
  await expectGreen('check-todo-type-coverage.mjs', sb.root);
  checks++;

  // 注入：后端字典加一个前端快照没有的新码
  const java =
    sb.root +
    '/services/trade-service/src/main/java/com/aicabinet/trade/service/SysDictBootstrap.java';
  let src = readFileSync(java, 'utf8');
  if (!src.includes('"CHARGE_PENDING_STALE"'))
    throw new Error('锚点缺失：CHARGE_PENDING_STALE（快照过期）');
  src = src.replace('"CHARGE_PENDING_STALE"', '"BRAND_NEW_FAKE_TYPE"');
  writeFileSync(java, src);
  await expectRed('check-todo-type-coverage.mjs', sb.root, 'BRAND_NEW_FAKE_TYPE');
  checks++;

  // 2026-12-30 gate-root-env-ban 负向：旧 GATE_ROOT 指空树不得把违规洗绿
  const envR = await runGateWithEnv('check-todo-type-coverage.mjs', sb.root, {
    GATE_ROOT: sb.root + '/__decoy_missing__'
  });
  if (envR.status !== 1 || !(envR.stderr || '').includes('BRAND_NEW_FAKE_TYPE')) {
    throw new Error(
      `旧 GATE_ROOT 不得改扫描根（应仍红并报 BRAND_NEW_FAKE_TYPE）：exit=${envR.status} ${envR.stderr || ''}`
    );
  }
  checks++;
} finally {
  /* 沙箱留给系统清理 */
}
console.log(`${TAG} OK：${checks} 项断言全过`);
