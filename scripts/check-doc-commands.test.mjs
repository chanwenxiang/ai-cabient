#!/usr/bin/env node
/** S8③ 配套夹具：排障文档/失败退出判据的 R1–R4 负向验证。 */
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';

const ROOT = resolve(join(dirname(fileURLToPath(import.meta.url)), '..'));
const gate = await import(pathToFileURL(join(ROOT, 'scripts', 'check-doc-commands.mjs')).href);
const base = {
  'docs/TROUBLESHOOTING_GUIDE.md':
    'pg_restore -d aicabinet backup.dump\n# PITR: WAL restore_command',
  'scripts/devops/flyway-repair/ValidateCheck.java':
    'catch(Exception e){ print("VALIDATE=FAIL"); System.exit(1); }',
  'scripts/deploy-staging.ps1': 'check-env.ps1\ndocker compose up\nif (-not $up) { exit 1 }'
};
const read =
  (over = {}) =>
  (rel) =>
    over[rel] ?? base[rel] ?? '';

assert.deepEqual(gate.evaluate(read()), [], '基线应绿');
assert.ok(
  gate
    .evaluate(read({ 'docs/TROUBLESHOOTING_GUIDE.md': 'pg_restore -d ai_cabinet' }))
    .some((e) => e.includes('R1')),
  'R1 未判红'
);
assert.ok(
  gate
    .evaluate(read({ 'docs/TROUBLESHOOTING_GUIDE.md': 'pg_restore --time="x"' }))
    .some((e) => e.includes('R2')),
  'R2 未判红'
);
assert.ok(
  gate
    .evaluate(
      read({ 'scripts/devops/flyway-repair/ValidateCheck.java': 'print("VALIDATE=FAIL");' })
    )
    .some((e) => e.includes('R3')),
  'R3 未判红'
);
assert.ok(
  gate
    .evaluate(
      read({
        'scripts/deploy-staging.ps1': 'docker compose up\ncheck-env.ps1\nif (-not $up) { exit 1 }'
      })
    )
    .some((e) => e.includes('R4')),
  'R4 顺序未判红'
);
assert.ok(
  gate
    .evaluate(read({ 'scripts/deploy-staging.ps1': 'check-env.ps1\ndocker compose up' }))
    .some((e) => e.includes('R4')),
  'R4 超时未判红'
);

// 2026-12-30 gate-root-env-ban：旧 GATE_ROOT 指空树不得改扫描根（仍按固定仓根判绿）
{
  const src = readFileSync(join(ROOT, 'scripts', 'check-doc-commands.mjs'), 'utf8');
  assert.ok(!/GATE_ROOT/.test(src), '门禁不得再读 GATE_ROOT（改根假绿口子）');
  const r = await runAsync(process.execPath, [join(ROOT, 'scripts', 'check-doc-commands.mjs')], {
    env: { ...process.env, GATE_ROOT: join(ROOT, '__decoy_missing__') }
  });
  assert.equal(r.status, 0, `旧 GATE_ROOT 改根不得生效（应仍绿）：${(r.stderr || '').slice(-200)}`);
}

console.log('[check-doc-commands.test] OK：6 项断言全过（R1–R4 负向）');
