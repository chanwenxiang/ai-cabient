#!/usr/bin/env node
/**
 * `check-p2-audit-contracts.mjs` 的负向用例（S8④ 自证）。
 *
 *   node scripts/check-p2-audit-contracts.test.mjs
 */
import { runAsync } from './lib/async-spawn.mjs';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import {
  checkWithdrawProxyCalls,
  checkWalletFreezeContract,
  checkTrackerSelfGuard,
  checkTokenEviction,
  checkLateUploadEscalation
} from './check-p2-audit-contracts.mjs';

const TAG = '[check-p2-audit-contracts.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

// ── A 代理判据：裸调用抓出、self. 放行、定义行豁免 ──
assert(checkWithdrawProxyCalls('self.finalizeFromChannel(a, b);').length === 0, 'self. 调用不得报');
assert(checkWithdrawProxyCalls('finalizeFromChannel(a, b);').length === 1, '裸调用必须报');
assert(
  checkWithdrawProxyCalls('public boolean finalizeFromChannel(long a, boolean b) {').length === 0,
  '定义行豁免'
);
assert(
  checkWithdrawProxyCalls(' * 走的是同一套终态语义（{@link #finalizeFromChannel}）。').length === 0,
  'javadoc 豁免'
);

// ── B 冻结契约（复核版：预检+三态返回值，无异常穿事务）──
const engineBad = `
  public void debitIfAbsentAllowNegative() { requireBalanceNotBelowFrozen(a, b); }
  public WalletMutationOutcome reverseCreditAllowNegativeIfPresent() { return WalletMutationOutcome.APPLIED; }
  public WalletMutationOutcome debitIfAbsentGuarded() { return WalletMutationOutcome.APPLIED; }
`;
const b = checkWalletFreezeContract(engineBad, 'nothing', false);
assert(
  b.length === 3,
  `冻结契约负例应 3 条（debit 闸/reverse 缺预检/revenue 未处理），实际 ${b.length}`
);
const engineGood = `
  public void debitIfAbsentAllowNegative() { adjust(); }
  public WalletMutationOutcome reverseCreditAllowNegativeIfPresent() {
    return WalletMutationOutcome.FROZEN_DEFERRED;
  }
  public WalletMutationOutcome debitIfAbsentGuarded() { return WalletMutationOutcome.FROZEN_DEFERRED; }
`;
assert(
  checkWalletFreezeContract(engineGood, 'WalletMutationOutcome.FROZEN_DEFERRED', false).length ===
    0,
  '冻结契约正例不得报'
);
assert(
  checkWalletFreezeContract(engineGood, 'WalletMutationOutcome.FROZEN_DEFERRED', true).length === 1,
  '异常类残留必须报'
);

// 2026-12-24：预检下移到 txReverseCreditAllowNegativeIfPresent 形态——入口必须真实转发事务体
const engineTxDelegate = `
  public void debitIfAbsentAllowNegative() { adjust(); }
  public WalletMutationOutcome reverseCreditAllowNegativeIfPresent() {
    return runWithWalletLock(d, o, () -> tx().txReverseCreditAllowNegativeIfPresent(d, o));
  }
  public WalletMutationOutcome txReverseCreditAllowNegativeIfPresent() {
    return WalletMutationOutcome.FROZEN_DEFERRED;
  }
  public WalletMutationOutcome debitIfAbsentGuarded() { return WalletMutationOutcome.FROZEN_DEFERRED; }
`;
assert(
  checkWalletFreezeContract(engineTxDelegate, 'WalletMutationOutcome.FROZEN_DEFERRED', false)
    .length === 0,
  'FROZEN_DEFERRED 在事务体且入口转发到事务体 ⇒ 合规'
);
const engineTxOrphan = engineTxDelegate.replace(
  'tx().txReverseCreditAllowNegativeIfPresent(d, o)',
  'WalletMutationOutcome.APPLIED'
);
const orphanProblems = checkWalletFreezeContract(
  engineTxOrphan,
  'WalletMutationOutcome.FROZEN_DEFERRED',
  false
);
assert(
  orphanProblems.length === 1 && orphanProblems[0].includes('WA-061'),
  `事务体有 FROZEN_DEFERRED 但入口未转发 ⇒ 必须报 WA-061，实际 ${JSON.stringify(orphanProblems)}`
);

// ── C 巡检 ──
assert(
  checkTrackerSelfGuard('void expireCommands() { try { run(); } catch (Exception e) {} }')
    .length === 0,
  'try/catch 放行'
);
assert(
  checkTrackerSelfGuard('void expireCommands() { run(); }').length === 1,
  '无 try/catch 必须报'
);

// ── E token ──
assert(checkTokenEviction('handle(40001); handle(42001);').length === 0, '40001/42001 放行');
assert(checkTokenEviction('handle(40004);').length === 1, '无逐出必须报');

// ── F 二次上报 ──
assert(
  checkLateUploadEscalation('void processRecognitionResultUnlocked() { escalateToDispute(s); }')
    .length === 0,
  '升级放行'
);
assert(
  checkLateUploadEscalation('void processRecognitionResultUnlocked() { return; }').length === 1,
  '静默忽略必须报'
);

// ── A2 空输入与带前缀赋值不误报 ──
assert(checkWithdrawProxyCalls('').length === 0, '空源码不得误报');
assert(
  checkWithdrawProxyCalls('boolean x = self.finalizeFromChannel(a, b);').length === 0,
  '含 self. 前缀（即使赋值形态）不得报'
);

// ── 门禁本体可执行且 self-test 过 ──
// 🔴 必须异步 execFile：WorkBuddy 环境下 spawnSync 一律 EBUSY（铁律 43），改用 lib/async-spawn
const selfTest = await runAsync(
  process.execPath,
  [resolve(dirname(fileURLToPath(import.meta.url)), 'check-p2-audit-contracts.mjs'), '--self-test'],
  { cwd: resolve(dirname(fileURLToPath(import.meta.url)), '..') }
);
assert(selfTest.status === 0, `门禁 --self-test 须绿：${selfTest.stderr || selfTest.stdout}`);

console.log(`${TAG} OK：${checks} 条断言全过`);
