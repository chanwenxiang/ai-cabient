#!/usr/bin/env node
/**
 * P3 修复批审计契约门禁（WA-034 / WA-063 / WA-024 / WA-027a / WA-027b）。
 *
 * 五条判据全部基于源码字面（注释剥离后检查代码与字符串字面量；注释契约按原文检查），
 * 不依赖运行时：
 *   A  WA-034：备付重试超限收尾必须走专用 CAS（markFundingRetryExhausted，WHERE
 *      status IN (APPROVED,FAILED)），CAS=1 才释放冻结+发通知，CAS=0 跳过；
 *      绝不能复用 markPayoutFailed（其 WHERE 限 PAYING ⇒ 超限单 0 行 ⇒ 假修复），
 *      finalizeFundingRetryExhausted 体内不得再出现 self.finalizePayout/markPayoutFailed；
 *      收尾消息不得含 NOT_ENOUGH/备付金不足 禁词（isFundingFailure 命中会再排重试）。
 *   B  WA-063：支付层退款通知键必须与终结器同源——有上下文一律复用
 *      context.resumeToken()（PARTIAL 由 partialToken 生成、含 :C:<clientRefundId> per-op 段；
 *      FULL 为 FULL:orderId），无上下文保持 idemKey；不得重新引入已删除的
 *      partialNotificationToken（旧的「行集指纹+本次金额」键）。
 *   C  WA-024：外部渠道声明锁（SETNX）被并发持有必须抛 NotifyClaimBusyException
 *      （三个渠道发送点），dispatchSuccessful 原样上抛（不落 FAILED 日志/不包状态异常），
 *      listener 特殊处理：release 去重槽 + 原样上抛，绝不 markDone。
 *   D  WA-027a：merchant-daily-report-retry 已进 SPRING_RESIDENT_TASK_KEYS，必须在
 *      ScheduleZones.MAX_SILENCE_BY_TASK 同步登记超期阈值（26h，日 09:40 + 2h）。
 *   E  WA-027b：日报补发目标必须是 (商户,操作员) 对粒度（operatorsWithFailedReports +
 *      sendToOperator），商户级判据（任一操作员 SENT 排除整户）会吞掉其他操作员的失败补发。
 *
 *   node scripts/check-p3-audit-contracts.mjs
 */
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { maskJavaComments } from './check-scheduled-task-watched.mjs';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-p3-audit-contracts]';
const TRADE = 'services/trade-service/src/main/java/com/aicabinet/trade';

export const FILES = {
  withdrawService: `${TRADE}/service/MerchantWithdrawService.java`,
  withdrawMapper: `${TRADE}/mapper/MerchantWithdrawRequestMapper.java`,
  orderPayment: `${TRADE}/service/OrderPaymentService.java`,
  settlementPartial: `${TRADE}/service/SettlementPartialRefundService.java`,
  dispatcher: `${TRADE}/service/ExternalNotificationDispatcher.java`,
  listener: `${TRADE}/messaging/NotificationDispatchListener.java`,
  claimException: `${TRADE}/messaging/NotifyClaimBusyException.java`,
  scheduleZones: `${TRADE}/support/ScheduleZones.java`,
  staleMonitor: `${TRADE}/service/ScheduledTaskStaleMonitor.java`,
  dailyReportNotifier: `${TRADE}/service/MerchantDailyReportNotifier.java`,
  dailyReportScheduler: `${TRADE}/service/MerchantDailyIncomeNotifyScheduler.java`
};

/** 从 signature 起做括号配对，返回方法体（含外层大括号）；找不到返回 null。 */
export function methodBody(src, signature) {
  const idx = src.indexOf(signature);
  if (idx === -1) return null;
  const open = src.indexOf('{', idx);
  if (open === -1) return null;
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

function requireAll(problems, tag, source, literals) {
  for (const literal of literals) {
    if (!source.includes(literal)) problems.push(`${tag}: 缺少 ${literal}`);
  }
}

export function findP3AuditViolations(input) {
  const problems = [];
  const masked = {};
  for (const [key, src] of Object.entries(input)) {
    masked[key] = src === undefined ? undefined : maskJavaComments(src);
  }

  // ── 判据 A（WA-034，事务原子版 2026-11-29）：scan 只许逐单代理调用 One；
  //    One 体（@Transactional）内 CAS+释放冻结+通知三锚齐全——中途失败整体回滚，
  //    绝不留「FAILED 但冻结未释/通知丢失」半收尾态。──────────────────────────
  const scanBody = methodBody(
    masked.withdrawService,
    'private void finalizeFundingRetryExhausted()'
  );
  // §04#1（2026-12-06）锁挪出事务后：CAS/解冻/通知三段搬到事务体
  // doFinalizeFundingRetryExhaustedOneTx 内（finalizeFundingRetryExhaustedOne 只剩锁+委托）——锚点随迁，
  // 判据语义不变：三段仍必须在同一事务体（@Transactional）内。
  const oneBody =
    methodBody(
      masked.withdrawService,
      'doFinalizeFundingRetryExhaustedOneTx(MerchantWithdrawRequest stale, Instant now)'
    ) ??
    methodBody(
      masked.withdrawService,
      'finalizeFundingRetryExhaustedOne(MerchantWithdrawRequest stale, Instant now)'
    );
  if (scanBody === null || oneBody === null) {
    problems.push('WA-034: finalizeFundingRetryExhausted/One 方法体缺失（判据锚点失效）');
  } else {
    if (!scanBody.includes('self.finalizeFundingRetryExhaustedOne(')) {
      problems.push(
        'WA-034: scan 不经 self.finalizeFundingRetryExhaustedOne 代理——逐单事务原子性丢失'
      );
    }
    if (
      !oneBody.includes('@Transactional') &&
      !masked.withdrawService.includes('public int finalizeFundingRetryExhaustedOne')
    ) {
      problems.push(
        'WA-034: finalizeFundingRetryExhaustedOne 缺 @Transactional（CAS/解冻/通知须同事务）'
      );
    }
    requireAll(problems, 'WA-034', oneBody, [
      'withdrawMapper.markFundingRetryExhausted(current.getRequestId(), now, closingMessage) == 0',
      'merchantWalletService.releaseFrozen(current.getMerchantId(), current.getAmountCents(),',
      'notifyWithdrawAfterCommit(current, false, closingMessage);'
    ]);
    if (oneBody.includes('self.finalizePayout')) {
      problems.push(
        'WA-034: finalizeFundingRetryExhaustedOne 仍走 self.finalizePayout——markPayoutFailed 的 WHERE 限 PAYING，超限单 0 行 ⇒ 释放/通知被吞（假修复）'
      );
    }
    if (oneBody.includes('markPayoutFailed')) {
      problems.push(
        'WA-034: finalizeFundingRetryExhaustedOne 不得触达 markPayoutFailed（其 CAS 集合是 PAYING，与超限单 APPROVED/FAILED 不相交）'
      );
    }
    requireAll(problems, 'WA-034', masked.withdrawService, [
      '"备付恢复自动重试已达上限，停止自动重试转人工处理"'
    ]);
    for (const banned of ['NOT_ENOUGH', '备付金不足']) {
      if (masked.withdrawService.includes(`closingMessage = "${banned}`)) {
        problems.push(
          `WA-034: 收尾消息命中 isFundingFailure 禁词 ${banned}——会再排下一次重试，收尾永远收不住`
        );
      }
    }
  }
  const exhaustedCasBody = methodBody(
    masked.withdrawMapper,
    'default int markFundingRetryExhausted(long requestId, Instant now, String payoutMessage)'
  );
  if (exhaustedCasBody === null) {
    problems.push(
      'WA-034: mapper 缺少专用 CAS markFundingRetryExhausted(requestId, now, payoutMessage)'
    );
  } else {
    requireAll(problems, 'WA-034', exhaustedCasBody, [
      '.set(MerchantWithdrawRequest::getStatus, "FAILED")',
      '.in(MerchantWithdrawRequest::getStatus, "APPROVED", "FAILED")',
      'MerchantWithdrawRequest::getLastPayoutBlockReason, null',
      'MerchantWithdrawRequest::getNextPayoutRetryAt, null'
    ]);
  }
  const payoutFailedBody = methodBody(
    masked.withdrawMapper,
    'default int markPayoutFailed(long requestId, Instant now, String payoutRef,'
  );
  if (payoutFailedBody === null) {
    problems.push('WA-034: markPayoutFailed 方法体缺失（PAYING 语义判据锚点失效）');
  } else if (!payoutFailedBody.includes('.eq(MerchantWithdrawRequest::getStatus, "PAYING")')) {
    problems.push(
      'WA-034: markPayoutFailed 的 WHERE status=PAYING 语义被改动——finalizePayout 双释放防护依赖它，两个 CAS 状态集合必须互斥'
    );
  }

  // ── 判据 B（WA-063）：支付层退款通知键与终结器同源 ──────────────────────
  const keyBody = methodBody(
    masked.orderPayment,
    'static String refundNotificationKey(OrderRefundPrep prep)'
  );
  if (keyBody === null) {
    problems.push(
      'WA-063: OrderPaymentService 缺少同源键 helper refundNotificationKey(OrderRefundPrep)'
    );
  } else {
    // clientRefundId 版（2026-11-30）：per-op 键由 partialContext 写进 resumeToken，
    // 有上下文一律复用 context.resumeToken() 即与终结器同源；旧「指纹+金额」仅历史回退。
    //
    // 2026-12-01 判据调整：原第 1 条要求源码出现 `"PARTIAL".equals(context.kind())`，
    // 但 clientRefundId 改造后 PARTIAL / FULL 的键表达式已统一为 resumeToken（分叉下沉到
    // partialToken 内部按 cid 生成），两分支返回同一值 ⇒ 该字面串只对应「保留一段死分支」，
    // 与真实约束脱钩，故移除。真正要守的语义改由三条更贴边的判据表达：
    //   ① 无上下文必须仍回到 idemKey（键形态不许被顺手改掉）；
    //   ② 有上下文必须用 context.resumeToken()（不许换回不带 :C: 的 partialToken）；
    //   ③ 不得重新出现已删除的 partialNotificationToken。
    requireAll(problems, 'WA-063', keyBody, ['context.resumeToken()', 'return prep.idemKey();']);
    if (keyBody.includes('partialNotificationToken')) {
      problems.push(
        'WA-063: PARTIAL 分支仍在拼旧「指纹+金额」键——须复用含 :C: per-op 身份的 context.resumeToken()（与终结器同源）'
      );
    }
  }
  const keyCallCount = (masked.orderPayment.match(/refundNotificationKey\(prep\)/g) || []).length;
  if (keyCallCount < 3) {
    problems.push(
      `WA-063: 支付层通知键必须三处（同步 refundOrder / finalize 幂等重放 / finalize 成功）共用 refundNotificationKey(prep)，实际 ${keyCallCount} 处`
    );
  }
  if (masked.orderPayment.includes('prep.refundContext().resumeToken() : prep.idemKey()')) {
    problems.push(
      'WA-063: 仍存在 PARTIAL 用 resumeToken 的旧键（两把持久化幂等键并存 ⇒ 站内信可能双发）'
    );
  }
  // clientRefundId 版：终结器键走 partialToken(id, lines, clientRefundId)（:C: per-op 形态），
  // 同额同行集二轮退不再同键——旧「指纹+金额」仅作历史无 ID 数据回退，不再是主契约。
  requireAll(problems, 'WA-063', masked.settlementPartial, [
    'RefundResumeService.partialToken(orderId, refundLines, clientRefundId)'
  ]);

  // ── 判据 C（WA-024）：声明锁忙不终态吞掉 ────────────────────────────────
  if (!input.claimException || input.claimException.trim().length === 0) {
    problems.push('WA-024: 缺少专用异常 NotifyClaimBusyException');
  } else if (
    !masked.claimException.includes(
      'public class NotifyClaimBusyException extends IllegalStateException'
    )
  ) {
    problems.push('WA-024: NotifyClaimBusyException 类声明缺失（判据锚点失效）');
  }
  const busyThrowCount = (masked.dispatcher.match(/new NotifyClaimBusyException\(/g) || []).length;
  if (busyThrowCount < 3) {
    problems.push(
      `WA-024: 三个渠道发送点（WECHAT_OFFICIAL/WECHAT_SUBSCRIBE/SMS）声明锁拿不到都必须抛 NotifyClaimBusyException，实际 ${busyThrowCount} 处`
    );
  }
  const dispatchBody = methodBody(
    masked.dispatcher,
    'public boolean dispatchSuccessful(NotificationDispatchMessage msg)'
  );
  if (dispatchBody === null) {
    problems.push('WA-024: dispatchSuccessful 方法体缺失（判据锚点失效）');
  } else {
    const catchCount = (dispatchBody.match(/catch \(NotifyClaimBusyException e\)/g) || []).length;
    if (catchCount < 2) {
      problems.push(
        'WA-024: dispatchSuccessful 必须 special-case NotifyClaimBusyException（wechat/sms 两个渠道 catch）并原样上抛'
      );
    } else {
      const catchBodies = dispatchBody.split('catch (NotifyClaimBusyException e)').slice(1);
      for (const [i, fragment] of catchBodies.entries()) {
        const body = fragment.slice(
          0,
          fragment.indexOf('} catch') === -1 ? fragment.length : fragment.indexOf('} catch')
        );
        if (!body.includes('throw e;')) {
          problems.push(
            `WA-024: dispatchSuccessful 第 ${i + 1} 个 NotifyClaimBusyException catch 未原样上抛（throw e;）——被包装后 listener 无法识别`
          );
        }
      }
    }
  }
  const listenerCatchBody = methodBody(masked.listener, 'catch (NotifyClaimBusyException e)');
  if (listenerCatchBody === null) {
    problems.push(
      'WA-024: listener 缺少 NotifyClaimBusyException 特殊处理（release 去重槽 + 原样上抛）'
    );
  } else {
    requireAll(problems, 'WA-024', listenerCatchBody, ['release(key, owner)', 'throw e;']);
    if (listenerCatchBody.includes('markDone(')) {
      problems.push('WA-024: 声明锁忙分支不得 markDone——否则持锁方随后发送失败时该通知被终态吞掉');
    }
  }

  // ── 判据 D（WA-027a）：补跑任务超期阈值登记 ─────────────────────────────
  requireAll(problems, 'WA-027a', masked.scheduleZones, [
    'Map.entry("merchant-daily-report-retry", Duration.ofHours(26))'
  ]);
  if (!masked.staleMonitor.includes('"merchant-daily-report-retry"')) {
    problems.push(
      'WA-027a: SPRING_RESIDENT_TASK_KEYS 中的 merchant-daily-report-retry 消失（判据锚点失效）'
    );
  }

  // ── 判据 E（WA-027b）：日报补发操作员粒度 ───────────────────────────────
  requireAll(problems, 'WA-027b', masked.dailyReportNotifier, [
    'public List<OperatorReportTarget> operatorsWithFailedReports(',
    'public record OperatorReportTarget(String merchantId, Long userId)',
    'public DeliveryResult sendToOperator(MerchantDailyReport report, Long userId)'
  ]);
  if (
    masked.dailyReportNotifier.includes('merchantsWithFailedReports') ||
    masked.dailyReportNotifier.includes('hasSentReport(String merchantId')
  ) {
    problems.push(
      'WA-027b: 仍存在商户级补发判据（任一操作员 SENT 就排除整户，其他操作员永不补发）'
    );
  }
  const retryBody = methodBody(
    masked.dailyReportScheduler,
    'DeliveryResult retryFailedWechatReports'
  );
  if (retryBody === null) {
    problems.push('WA-027b: 调度器补跑主体 retryFailedWechatReports 缺失');
  } else {
    requireAll(problems, 'WA-027b', retryBody, [
      'dailyReportNotifier.operatorsWithFailedReports(bizId)',
      'dailyReportNotifier.sendToOperator('
    ]);
  }

  return problems;
}

function main() {
  const sources = {};
  for (const [key, rel] of Object.entries(FILES)) {
    const full = path.join(ROOT, rel);
    if (!fs.existsSync(full)) {
      console.error(`${TAG} FAIL: 缺少 ${rel}`);
      process.exit(1);
    }
    sources[key] = fs.readFileSync(full, 'utf8');
  }
  const problems = findP3AuditViolations(sources);
  if (problems.length) {
    for (const problem of problems) console.error(`${TAG} FAIL: ${problem}`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK: WA-034 备付超限收尾专用 CAS / WA-063 退款通知键同源 / WA-024 声明锁忙不终态 / WA-027a 补跑阈值登记 / WA-027b 补发操作员粒度（判据 A–E）在位`
  );
}

if (process.argv[1] && path.resolve(process.argv[1]) === fileURLToPath(import.meta.url)) main();
