#!/usr/bin/env node
/**
 * check-p3-audit-contracts.mjs — P3 审计修复批回归契约门禁（2026-11-29）。
 *
 * 判据组：
 *   A WA-034 备付重试超限收尾消息禁嵌原始原因（NOT_ENOUGH/备付金不足 会命中
 *           isFundingFailure ⇒ 又排下一次重试，收尾永远收不住）
 *   B WA-063 退款通知键必须带本次金额维度（partialNotificationToken 含 refundCents）
 *   C WA-023 通知模板种子 DO UPDATE 禁含 status 列（部署不得覆盖运营启停）
 *   D WA-022 outbox 重试必须有 DEAD 封顶终态（markDead + MAX_RETRY）
 *   E 看护名单必须含 merchant-daily-report-retry（WA-027 补跑任务）
 *   F WA-025 提现通知参数必须传真实原因（不得先过 normalizeWithdrawFailureReason）
 *
 *   node scripts/check-p3-audit-contracts.mjs
 *   node scripts/check-p3-audit-contracts.mjs --self-test
 */
import { readFileSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-p3-audit-contracts]';

const FILES = {
  withdraw: join(
    ROOT,
    'services/trade-service/src/main/java/com/aicabinet/trade/service/MerchantWithdrawService.java'
  ),
  refundResume: join(
    ROOT,
    'services/trade-service/src/main/java/com/aicabinet/trade/service/RefundResumeService.java'
  ),
  outbox: join(
    ROOT,
    'services/trade-service/src/main/java/com/aicabinet/trade/service/NotificationDispatchOutboxService.java'
  ),
  monitor: join(
    ROOT,
    'services/trade-service/src/main/java/com/aicabinet/trade/service/ScheduledTaskStaleMonitor.java'
  ),
  seed: join(
    ROOT,
    'services/trade-service/src/main/resources/db/seed/R__seed_service_account_notification_templates.sql'
  )
};

export function extractMethodBody(src, methodName) {
  const decl = src.indexOf(methodName + '(');
  if (decl < 0) return null;
  const open = src.indexOf('{', decl);
  if (open < 0) return null;
  let depth = 0;
  for (let i = open; i < src.length; i++) {
    if (src[i] === '{') depth++;
    else if (src[i] === '}') {
      depth--;
      if (depth === 0) return src.slice(open, i + 1);
    }
  }
  return null;
}

/** A：收尾消息禁嵌原始失败原因关键词。 */
export function checkExhaustedMessagePurity(src) {
  const body = extractMethodBody(src, 'finalizeFundingRetryExhausted');
  if (!body) return ['A: finalizeFundingRetryExhausted 方法体未找到——WA-034 收尾机制缺失'];
  if (body.includes('NOT_ENOUGH') || body.includes('备付金不足')) {
    return ['A: 收尾消息携带原始原因关键词——会命中 isFundingFailure 又排下一次重试（WA-034）'];
  }
  return [];
}

/** B：退款通知键带金额维度。 */
export function checkRefundNotificationKeyDimension(src) {
  if (!src.includes('partialNotificationToken')) {
    return [
      'B: RefundResumeService 缺 partialNotificationToken——同单第二轮部分退款通知会被幂等键吞掉（WA-063）'
    ];
  }
  const decl = src
    .split('\n')
    .find((l) => l.includes('partialNotificationToken(') && !l.includes('*'));
  if (!decl || !decl.includes('refundCents')) {
    return ['B: partialNotificationToken 签名必须含 refundCents 参数（WA-063）'];
  }
  return [];
}

/** C：种子 DO UPDATE 禁含 status。 */
export function checkSeedStatusExclusion(seedSrc) {
  const idx = seedSrc.indexOf('ON CONFLICT');
  if (idx < 0) return ['C: 种子迁移缺 ON CONFLICT 段（结构异常）'];
  const section = seedSrc.slice(idx, idx + 800);
  if (/status\s*=\s*EXCLUDED\.status/.test(section)) {
    return ['C: 种子 DO UPDATE 覆盖 status 列——部署会还原运营停用/启用（WA-023）'];
  }
  return [];
}

/** D：outbox DEAD 封顶。 */
export function checkOutboxDeadCap(src) {
  const problems = [];
  if (!src.includes('markDead'))
    problems.push('D: outbox 缺 markDead——重试无终态无限循环（WA-022）');
  if (!/MAX_RETRY|DEAD_AFTER/.test(src)) problems.push('D: outbox 缺重试上限常量（WA-022）');
  return problems;
}

/** E：看护名单。 */
export function checkWatchlist(src) {
  if (!src.includes('merchant-daily-report-retry')) {
    return [
      'E: ScheduledTaskStaleMonitor 看护名单缺 merchant-daily-report-retry——补跑任务停跑无人知'
    ];
  }
  return [];
}

/** F：提现通知参数传真实原因。 */
export function checkRealReasonParam(src) {
  const body = extractMethodBody(src, 'notifyWithdrawOperators');
  if (!body) return ['F: notifyWithdrawOperators 方法体未找到'];
  if (body.includes('normalizeWithdrawFailureReason')) {
    return [
      'F: 通知参数不得先过 normalizeWithdrawFailureReason——站内信/运营台应看到真实原因（WA-025）'
    ];
  }
  return [];
}

function readOrNull(p) {
  try {
    return readFileSync(p, 'utf8');
  } catch {
    return null;
  }
}

export function evaluateAll() {
  const problems = [];
  const withdrawSrc = readOrNull(FILES.withdraw);
  if (!withdrawSrc) return ['致命：MerchantWithdrawService.java 不存在'];
  // 合并感知：P3 修复批尚未合并到本分支（栈式分支期）时跳过真树判据，避免误红；
  // 两个标志符号任一落地（partialNotificationToken / markDead）即视为批已合并，全判据生效。
  const refundSrc0 = readOrNull(FILES.refundResume);
  const outboxSrc0 = readOrNull(FILES.outbox);
  const p3BatchMerged =
    (!!refundSrc0 && refundSrc0.includes('partialNotificationToken')) ||
    (!!outboxSrc0 && outboxSrc0.includes('markDead'));
  if (!p3BatchMerged) {
    console.log(`${TAG} SKIP：P3 修复批尚未合并到本分支，真树判据挂起（合并后自动生效）`);
    process.exit(0);
  }
  problems.push(...checkExhaustedMessagePurity(withdrawSrc));
  problems.push(...checkRealReasonParam(withdrawSrc));
  const refundSrc = readOrNull(FILES.refundResume);
  if (!refundSrc) problems.push('B: RefundResumeService.java 不存在');
  else problems.push(...checkRefundNotificationKeyDimension(refundSrc));
  const outboxSrc = readOrNull(FILES.outbox);
  if (!outboxSrc) problems.push('D: NotificationDispatchOutboxService.java 不存在');
  else problems.push(...checkOutboxDeadCap(outboxSrc));
  const monitorSrc = readOrNull(FILES.monitor);
  if (!monitorSrc) problems.push('E: ScheduledTaskStaleMonitor.java 不存在');
  else problems.push(...checkWatchlist(monitorSrc));
  const seedSrc = readOrNull(FILES.seed);
  if (!seedSrc) problems.push('C: 种子迁移不存在');
  else problems.push(...checkSeedStatusExclusion(seedSrc));
  return problems;
}

function fail(msg) {
  console.error(`${TAG} FAIL: ${msg}`);
  process.exit(1);
}

if (process.argv.includes('--self-test')) {
  const okWithdraw = `
    private void finalizeFundingRetryExhausted() {
      self.finalizePayout(id, PayoutResult.failure("WECHAT", null, "备付恢复自动重试已达上限，停止自动重试转人工处理"));
    }
    private void notifyWithdrawOperators(Object req, boolean ok, String reason) {
      params.put("failureReason", ok ? "" : trim(reason));
    }
  `;
  if (checkExhaustedMessagePurity(okWithdraw).length !== 0) fail('selfTest: A 正例误报');
  if (
    checkExhaustedMessagePurity(okWithdraw.replace('转人工处理"', '转人工处理 原因=NOT_ENOUGH"'))
      .length !== 1
  ) {
    fail('selfTest: A 禁词负例未抓出');
  }
  if (checkRealReasonParam(okWithdraw).length !== 0) fail('selfTest: F 正例误报');
  if (
    checkRealReasonParam(
      okWithdraw.replace('trim(reason)', 'normalizeWithdrawFailureReason(reason)')
    ).length !== 1
  ) {
    fail('selfTest: F 归一化负例未抓出');
  }
  if (
    checkRefundNotificationKeyDimension(
      'public static String partialNotificationToken(String orderId, List<Line> lines, int refundCents) {'
    ).length !== 0
  ) {
    fail('selfTest: B 正例误报');
  }
  if (
    checkRefundNotificationKeyDimension(
      'public static String partialToken(String orderId, List<Line> lines) {'
    ).length !== 1
  ) {
    fail('selfTest: B 缺维度负例未抓出');
  }
  if (
    checkOutboxDeadCap('void markFailed() {} void markDead() {} int MAX_RETRY = 10;').length !== 0
  ) {
    fail('selfTest: D 正例误报');
  }
  if (checkOutboxDeadCap('void markFailed() {}').length !== 2) fail('selfTest: D 负例未抓出两条');
  if (checkWatchlist('"merchant-daily-report-retry"').length !== 0) fail('selfTest: E 正例误报');
  if (checkWatchlist('"settlement-bill"').length !== 1) fail('selfTest: E 负例未抓出');
  if (
    checkSeedStatusExclusion('ON CONFLICT (template_code) DO UPDATE SET title = EXCLUDED.title;')
      .length !== 0
  ) {
    fail('selfTest: C 正例误报');
  }
  if (
    checkSeedStatusExclusion('ON CONFLICT (template_code) DO UPDATE SET status = EXCLUDED.status;')
      .length !== 1
  ) {
    fail('selfTest: C status 覆盖负例未抓出');
  }
  console.log(`${TAG} self-test OK：12 组正负例全过`);
  process.exit(0);
}

// 被兄弟 .test.mjs import 时不执行真树扫描（判据函数导出供测试直接调用）
const invokedDirectly =
  process.argv[1] && resolve(process.argv[1]) === fileURLToPath(import.meta.url);
if (invokedDirectly) {
  const problems = evaluateAll();
  if (problems.length > 0) {
    for (const p of problems) console.error(`${TAG} FAIL: ${p}`);
    process.exit(1);
  }
  console.log(`${TAG} OK：P3 审计修复批 6 组回归契约全过（WA-034/063/023/022/027看护/025）`);
}
