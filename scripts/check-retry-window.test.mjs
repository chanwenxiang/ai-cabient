#!/usr/bin/env node
/** S8③ 配套夹具：F6 重试窗口 R1/R2/R3 负向验证。 */
import assert from 'node:assert/strict';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(join(dirname(fileURLToPath(import.meta.url)), '..'));
const gate = await import(pathToFileURL(join(ROOT, 'scripts', 'check-retry-window.mjs')).href);
const base = {
  'services/trade-service/src/main/java/com/aicabinet/trade/service/RefundRetryScheduler.java':
    'class R { private int[] exhaustOverdue() { String s = queryInitiatedRefundStatus(t); if ("UNKNOWN".equals(s)) continue; markRefundFailed(t, "x"); } }',
  'services/trade-service/src/main/java/com/aicabinet/trade/service/SessionService.java':
    'class S { private void cancelPayScoreOrdersQuietly(ShoppingSession session) { findByOutOrderNo(session.getSessionId()); } }',
  'infra/xxl-job/seed_aicabinet_jobs.sql':
    "'profitSharingRetryJob', '', 'SERIAL_EXECUTION', 900, 0, 'BEAN'\n'merchantDailyIncomeNotifyJob', '', 'SERIAL_EXECUTION', 1800, 0, 'BEAN'"
};
const read =
  (over = {}) =>
  (rel) =>
    over[rel] ?? base[rel] ?? '';
assert.deepEqual(gate.evaluate(read()), [], '基线应绿');

const r1 = gate.evaluate(
  read({
    'services/trade-service/src/main/java/com/aicabinet/trade/service/RefundRetryScheduler.java':
      'class R { private int[] exhaustOverdue() { markRefundFailed(t, "x"); } }'
  })
);
assert.ok(
  r1.some((e) => e.includes('R1')),
  'R1 未判红'
);
// R0 负向：签名结构漂移（如退回旧 int 返回签名）必须判「扫描面塌了」而非静默空跑
const r0 = gate.evaluate(
  read({
    'services/trade-service/src/main/java/com/aicabinet/trade/service/RefundRetryScheduler.java':
      'class R { private int legacyExhaustOverdue() { String s = queryInitiatedRefundStatus(t); markRefundFailed(t, "x"); } }'
  })
);
assert.ok(
  r0.some((e) => e.includes('R0')),
  'R0 方法锚点缺失未判扫描面塌'
);
const r2 = gate.evaluate(
  read({
    'services/trade-service/src/main/java/com/aicabinet/trade/service/SessionService.java':
      'class S { private void cancelPayScoreOrdersQuietly(ShoppingSession session) { findByOrderId(session.getOrderId()); } }'
  })
);
assert.ok(
  r2.some((e) => e.includes('R2')),
  'R2 未判红'
);
const r3 = gate.evaluate(
  read({
    'infra/xxl-job/seed_aicabinet_jobs.sql': base['infra/xxl-job/seed_aicabinet_jobs.sql'].replace(
      ", 0, 'BEAN'",
      ", 2, 'BEAN'"
    )
  })
);
assert.ok(
  r3.some((e) => e.includes('R3')),
  'R3 未判红'
);

// 2026-12-30 gate-root-env-ban 负向：旧 GATE_ROOT 指空树不得改扫描根（仍按固定仓根判绿）
{
  const { runAsync } = await import('./lib/async-spawn.mjs');
  const envR = await runAsync(process.execPath, [join(ROOT, 'scripts', 'check-retry-window.mjs')], {
    env: { ...process.env, GATE_ROOT: join(ROOT, '__decoy_missing__') }
  });
  assert.equal(
    envR.status,
    0,
    `旧 GATE_ROOT 改根不得生效（应仍绿）：${(envR.stderr || '').slice(-200)}`
  );
}

console.log('[check-retry-window.test] OK：5 项断言全过（R0–R3 负向）');
