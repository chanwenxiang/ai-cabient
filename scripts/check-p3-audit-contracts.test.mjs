#!/usr/bin/env node
/**
 * `check-p3-audit-contracts.mjs` 的负向用例（S8④ 自证）。
 *
 *   node scripts/check-p3-audit-contracts.test.mjs
 */
import { runAsync } from './lib/async-spawn.mjs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  checkExhaustedMessagePurity,
  checkRefundNotificationKeyDimension,
  checkSeedStatusExclusion,
  checkOutboxDeadCap,
  checkWatchlist,
  checkRealReasonParam
} from './check-p3-audit-contracts.mjs';

const TAG = '[check-p3-audit-contracts.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const withdrawOk = `
  private void finalizeFundingRetryExhausted() { self.finalizePayout(1, PayoutResult.failure("W", null, "已达上限")); }
  private void notifyWithdrawOperators(Object r, boolean ok, String reason) { params.put("failureReason", trim(reason)); }
`;
assert(checkExhaustedMessagePurity(withdrawOk).length === 0, 'A 正例放行');
assert(
  checkExhaustedMessagePurity(withdrawOk.replace('"已达上限"', '"NOT_ENOUGH 已达上限"')).length ===
    1,
  'A 禁词必报'
);
assert(checkRealReasonParam(withdrawOk).length === 0, 'F 正例放行');
assert(
  checkRealReasonParam(withdrawOk.replace('trim(reason)', 'normalizeWithdrawFailureReason(reason)'))
    .length === 1,
  'F 归一化必报'
);

assert(
  checkRefundNotificationKeyDimension(
    'public static String partialNotificationToken(String id, List<L> l, int refundCents) {'
  ).length === 0,
  'B 正例放行'
);
assert(
  checkRefundNotificationKeyDimension(
    'public static String partialNotificationToken(String id, List<L> l) {'
  ).length === 1,
  'B 缺金额必报'
);

assert(
  checkSeedStatusExclusion('ON CONFLICT (k) DO UPDATE SET title = EXCLUDED.title;').length === 0,
  'C 正例放行'
);
assert(
  checkSeedStatusExclusion('ON CONFLICT (k) DO UPDATE SET status = EXCLUDED.status;').length === 1,
  'C status 覆盖必报'
);

assert(
  checkOutboxDeadCap('void markDead() {} static final int MAX_RETRY = 10;').length === 0,
  'D 正例放行'
);
assert(checkOutboxDeadCap('void markFailed() {}').length === 2, 'D 双负例必报');

assert(checkWatchlist('"merchant-daily-report-retry",').length === 0, 'E 正例放行');
assert(checkWatchlist('"charge-pending-reconcile"').length === 1, 'E 缺项必报');

// 🔴 必须异步 execFile：WorkBuddy 环境下 spawnSync 一律 EBUSY（铁律 43），改用 lib/async-spawn
const selfTest = await runAsync(
  process.execPath,
  [resolve(dirname(fileURLToPath(import.meta.url)), 'check-p3-audit-contracts.mjs'), '--self-test'],
  { cwd: resolve(dirname(fileURLToPath(import.meta.url)), '..') }
);
assert(selfTest.status === 0, `门禁 --self-test 须绿：${selfTest.stderr || selfTest.stdout}`);

console.log(`${TAG} OK：${checks} 条断言全过`);
