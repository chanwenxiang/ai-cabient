#!/usr/bin/env node
/** `check-open-timeout-contract.mjs` 负向用例（S8③ 销账）：纯函数用例（门禁自带 main 守卫，导入安全）。
 *   node scripts/check-open-timeout-contract.test.mjs */
import { parseBackendSeconds, parseFrontendSeconds } from './check-open-timeout-contract.mjs';

const TAG = '[check-open-timeout-contract.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

// 1) 后端秒数解析：${ENV:默认值} 形态（门禁正则只认这个）
{
  const v = parseBackendSeconds('    opening-seconds: ${SESSION_OPENING_EXPIRE_SECONDS:60}');
  assert(v === 60, `后端默认值应解析 60，实际 ${v}`);
  assert(parseBackendSeconds('opening-seconds: 60') === null, '裸数值形态应不匹配（fail-closed）');
}

// 2) 前端秒数解析
{
  const v = parseFrontendSeconds('const OPENING_EXPIRE_SECONDS = 10;');
  assert(v === 10, `前端解析应出 10，实际 ${v}`);
}

// 3) 真实仓面：门禁本体绿（自带 main 守卫，spawn 全量）
{
  const { runAsync } = await import('./lib/async-spawn.mjs');
  const { _join, dirname, resolve } = await import('node:path');
  const { fileURLToPath } = await import('node:url');
  const r = await runAsync(process.execPath, [
    resolve(dirname(fileURLToPath(import.meta.url)), 'check-open-timeout-contract.mjs')
  ]);
  assert(r.status === 0, `真实树应绿：${(r.stderr || '').slice(-300)}`);
}

// 4) 2026-12-30 gate-root-env-ban：旧 GATE_ROOT 指空树不得改扫描根（仍按固定仓根判绿）
{
  const { runAsync } = await import('./lib/async-spawn.mjs');
  const { dirname, resolve } = await import('node:path');
  const { fileURLToPath } = await import('node:url');
  const dir = dirname(fileURLToPath(import.meta.url));
  const r = await runAsync(process.execPath, [resolve(dir, 'check-open-timeout-contract.mjs')], {
    env: { ...process.env, GATE_ROOT: resolve(dir, '__decoy_missing__') }
  });
  assert(r.status === 0, `旧 GATE_ROOT 改根不得生效（应仍绿）：${(r.stderr || '').slice(-200)}`);
}

console.log(`${TAG} OK：${checks} 项断言全过`);
