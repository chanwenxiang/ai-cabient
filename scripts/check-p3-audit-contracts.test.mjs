#!/usr/bin/env node
/**
 * check-p3-audit-contracts 的负向夹具：真树必须绿；每个判据至少一条破坏性注入必须红。
 *
 *   node scripts/check-p3-audit-contracts.test.mjs
 */
import assert from 'node:assert/strict';
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { FILES, findP3AuditViolations } from './check-p3-audit-contracts.mjs';

const TAG = '[check-p3-audit-contracts.test]';
const root = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
// 行尾归一化到 LF：负向注入的锚点按 LF 书写；仓面 CRLF 由 check:line-endings 单独把守。
const real = Object.fromEntries(
  Object.entries(FILES).map(([key, rel]) => [
    key,
    fs.readFileSync(path.join(root, rel), 'utf8').replace(/\r\n/g, '\n')
  ])
);

// 真树必须绿
assert.deepEqual(findP3AuditViolations(real), [], '真实源码必须满足全部 P3 审计契约');

let checks = 1; // 真树绿算第一项

/** 注入一个破坏并断言判据 tag 变红。 */
function inject(tag, key, mutate, label) {
  const mutated = { ...real, [key]: mutate(real[key]) };
  assert.notStrictEqual(mutated[key], real[key], `注入锚点找不到：${label}`);
  const problems = findP3AuditViolations(mutated);
  assert.ok(
    problems.some((p) => p.includes(tag)),
    `注入「${label}」后必须判红（tag=${tag}），实际：${JSON.stringify(problems)}`
  );
  checks++;
}

// ── 判据 A（WA-034） ────────────────────────────────────────────────────
inject(
  'WA-034',
  'withdrawService',
  (s) =>
    s.replace(
      'withdrawMapper.markFundingRetryExhausted(current.getRequestId(), now, closingMessage) == 0',
      'withdrawMapper.markFundingRetryExhausted(current.getRequestId(), now, closingMessage) == 1'
    ),
  '收尾 CAS 丢失竞态分支被反转'
);
inject(
  'WA-034',
  'withdrawService',
  (s) =>
    s.replace(
      'notifyWithdrawAfterCommit(current, false, closingMessage);',
      'merchantWalletService.releaseFrozen(current.getMerchantId(), current.getAmountCents(), WITHDRAW, "0", "重复释放");'
    ),
  '收尾成功后重复释放冻结不发通知'
);
inject(
  'WA-034',
  'withdrawService',
  (s) =>
    s.replace(
      'String closingMessage = "备付恢复自动重试已达上限，停止自动重试转人工处理";',
      'String closingMessage = "备付金不足（NOT_ENOUGH）重试超限";'
    ),
  '收尾消息带 isFundingFailure 禁词'
);
inject(
  'WA-034',
  'withdrawMapper',
  (s) =>
    s.replace(
      '.in(MerchantWithdrawRequest::getStatus, "APPROVED", "FAILED"));\n    }\n\n    /** 指定状态且 updatedAt 早于 cutoff',
      '.in(MerchantWithdrawRequest::getStatus, "PAYING"));\n    }\n\n    /** 指定状态且 updatedAt 早于 cutoff'
    ),
  '专用 CAS 状态集合被改成 PAYING（与 markPayoutFailed 相交）'
);
inject(
  'WA-034',
  'withdrawMapper',
  (s) =>
    s.replace(
      '.setSql(blockReason != null,\n                        "payout_retry_count = COALESCE(payout_retry_count, 0) + 1")\n                .eq(MerchantWithdrawRequest::getRequestId, requestId)\n                .eq(MerchantWithdrawRequest::getStatus, "PAYING"));',
      // 2026-12-02：锚点改「保留 setSql 行、只拆 WHERE PAYING」——原替换串连带删掉方法尾与后继方法名，
      // markChannelRejected 插入后已不匹配（旧串会误伤无关文本）
      '.setSql(blockReason != null,\n                        "payout_retry_count = COALESCE(payout_retry_count, 0) + 1")\n                .eq(MerchantWithdrawRequest::getRequestId, requestId));'
    ),
  'markPayoutFailed 的 WHERE PAYING 被拆掉（双释放防护失效）'
);

// ── 判据 B（WA-063） ────────────────────────────────────────────────────
inject(
  'WA-063',
  'orderPayment',
  (s) =>
    s.replace(
      'static String refundNotificationKey(OrderRefundPrep prep) {',
      'static String refundNotificationKeyUnused(OrderRefundPrep prep) {'
    ),
  '同源键 helper 被改名弃用'
);
inject(
  'WA-063',
  'orderPayment',
  (s) =>
    s.replace(
      'return context.resumeToken();',
      'return RefundResumeService.partialNotificationToken(prep.orderId(), null, 0);'
    ),
  '有上下文键换回已删除的旧「指纹+金额」partialNotificationToken（clientRefundId 禁入判据）'
);
inject(
  'WA-063',
  'orderPayment',
  (s) =>
    s.replace(
      'refundNotificationKey(prep));',
      'prep.refundContext() != null\n                        ? prep.refundContext().resumeToken() : prep.idemKey());'
    ),
  '同步 refundOrder 路径退回旧双键写法'
);
inject(
  'WA-063',
  'settlementPartial',
  (s) =>
    s.replace(
      'return RefundResumeService.partialToken(orderId, refundLines, clientRefundId);',
      'return RefundResumeService.partialToken(orderId, refundLines);'
    ),
  '终结器退回不带 clientRefundId 键（两侧不同源）'
);

// ── 判据 C（WA-024） ────────────────────────────────────────────────────
inject(
  'WA-024',
  'dispatcher',
  (s) => s.replace('throw new NotifyClaimBusyException(', 'throw new IllegalStateException('),
  '声明锁忙退回通用异常（listener 无法识别）'
);
inject(
  'WA-024',
  'dispatcher',
  (s) => s.replace('throw new NotifyClaimBusyException(', 'return false; // 跳过', 1),
  'WECHAT_OFFICIAL 声明锁忙静默跳过'
);
inject(
  'WA-024',
  'listener',
  (s) => s.replace('} catch (NotifyClaimBusyException e) {', '} catch (Exception e) {'),
  'listener 特殊处理被摘掉'
);
inject(
  'WA-024',
  'listener',
  (s) => {
    const start = s.indexOf('catch (NotifyClaimBusyException e) {');
    assert.ok(start !== -1, '注入锚点 listener catch 块找不到');
    const end = s.indexOf('} catch (Exception e) {', start);
    assert.ok(end !== -1, '注入锚点 catch 块结束找不到');
    return (
      s.slice(0, start) +
      'catch (NotifyClaimBusyException e) {\n            markDone(key, owner);\n            return;\n        ' +
      s.slice(end)
    );
  },
  'claim busy 分支被改成 markDone 终态化'
);
inject('WA-024', 'claimException', () => '', '专用异常文件被清空');

// ── 判据 D（WA-027a） ───────────────────────────────────────────────────
inject(
  'WA-027a',
  'scheduleZones',
  (s) =>
    s.replace(
      'Map.entry("merchant-daily-report-retry", Duration.ofHours(26)),',
      'Map.entry("merchant-daily-report-retry2", Duration.ofHours(26)),'
    ),
  '补跑任务阈值条目被改名（登记失效）'
);

// ── 判据 E（WA-027b） ───────────────────────────────────────────────────
inject(
  'WA-027b',
  'dailyReportNotifier',
  (s) =>
    s.replace(
      'public List<OperatorReportTarget> operatorsWithFailedReports(String bizId)',
      'public List<String> merchantsWithFailedReports(String bizId)'
    ),
  '补发目标退回商户级判据'
);
inject(
  'WA-027b',
  'dailyReportScheduler',
  (s) => s.replace('dailyReportNotifier.sendToOperator(', 'dailyReportNotifier.send('),
  '补跑退回整户重发'
);

console.log(`${TAG} OK：${checks} 项断言全过（真树绿 / 判据 A–E 破坏性注入全部判红）`);
