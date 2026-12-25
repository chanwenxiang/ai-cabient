#!/usr/bin/env node
/**
 * check-p2-audit-contracts.mjs — P2 审计修复批回归契约门禁（2026-11-29）。
 *
 * 背景：P2×7（WA-001/003/004/005/060/061/062）修复后，把「修复一旦被回退/抄错就自动抓住」的
 * 关键行为判据固化成静态契约。判据全部基于源码文本锚点（方法体提取+关键词），负例由
 * 兄弟 .test.mjs 与 --self-test 双路钉住。
 *
 * 判据组：
 *   A WA-001 提现回调收口必须经 Spring 代理（self.）——自调用事务失效曾造成冻结悬挂窗口
 *   B WA-060 冻结闸只许住在冲正路径：debitIfAbsentAllowNegative 恢复挂账语义、
 *           reverseCreditAllowNegativeIfPresent 保留冻结闸 + 专用 WalletFrozenGuardException
 *   C WA-062 定时巡检方法体必须 try/catch 全包（scheduleWithFixedDelay 抛异常=永久自杀）
 *   D WA-003 Kafka DLT 必须有消费者（messaging 包内 @KafkaListener 与 DLT 同文件）
 *   E WA-004 服务号 token 失效（40001/42001）必须逐出重试
 *   F WA-005 explicitEmpty 零结后的二次上报必须升级人工（escalate/dispute）
 *
 *   node scripts/check-p2-audit-contracts.mjs
 *   node scripts/check-p2-audit-contracts.mjs --self-test
 */
import { readFileSync, existsSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-p2-audit-contracts]';

const FILES = {
  withdraw: join(
    ROOT,
    'services/trade-service/src/main/java/com/aicabinet/trade/service/MerchantWithdrawService.java'
  ),
  walletEngine: join(
    ROOT,
    'services/trade-service/src/main/java/com/aicabinet/trade/service/wallet/WalletEngine.java'
  ),
  frozenGuard: join(
    ROOT,
    'services/trade-service/src/main/java/com/aicabinet/trade/service/wallet/WalletFrozenGuardException.java'
  ),
  revenueSplit: join(
    ROOT,
    'services/trade-service/src/main/java/com/aicabinet/trade/service/RevenueSplitService.java'
  ),
  commandTracker: join(
    ROOT,
    'services/device-service/src/main/java/com/aicabinet/device/service/DeviceCommandTracker.java'
  ),
  officialClient: join(
    ROOT,
    'services/trade-service/src/main/java/com/aicabinet/trade/wechat/WeChatOfficialAccountClient.java'
  ),
  recognition: join(
    ROOT,
    'services/trade-service/src/main/java/com/aicabinet/trade/service/SettlementRecognitionService.java'
  ),
  messagingDir: join(ROOT, 'services/trade-service/src/main/java/com/aicabinet/trade/messaging')
};

/** 按「方法名(」定位声明行，再从其后的第一个 { 起做花括号配平提取方法体。 */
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

/** A：回调/查单收口对 @Transactional 写方法的调用必须走 self.（定义行与 javadoc 除外）。 */
export function checkWithdrawProxyCalls(src) {
  const problems = [];
  const lines = src.split('\n');
  lines.forEach((line, idx) => {
    if (!line.includes('finalizeFromChannel(')) return;
    if (line.includes('public boolean finalizeFromChannel')) return; // 定义行
    if (line.includes('{@link')) return; // javadoc 引用
    if (line.includes('private') && line.includes('finalizeFromChannel(')) return; // 定义行变体
    if (!line.includes('self.finalizeFromChannel(')) {
      problems.push(
        `A: MerchantWithdrawService:${idx + 1} 对 @Transactional finalizeFromChannel 裸调用（必须 self. 前缀）`
      );
    }
  });
  return problems;
}

/** B：冻结闸归属契约（WA-060/061 复核版：预检+三态返回值，无异常穿事务）。 */
export function checkWalletFreezeContract(engineSrc, revenueSrc, hasGuardClass) {
  const problems = [];
  const debit = extractMethodBody(engineSrc, 'debitIfAbsentAllowNegative');
  const reverse = extractMethodBody(engineSrc, 'reverseCreditAllowNegativeIfPresent');
  const guarded = extractMethodBody(engineSrc, 'debitIfAbsentGuarded');
  if (!debit || !reverse || !guarded) {
    problems.push(
      'B: WalletEngine 三个关键方法（debitIfAbsentAllowNegative/reverseCreditAllowNegativeIfPresent/debitIfAbsentGuarded）未全部找到'
    );
    return problems;
  }
  if (debit.includes('FROZEN_DEFERRED') || debit.includes('requireBalanceNotBelowFrozen')) {
    problems.push(
      'B: debitIfAbsentAllowNegative 含冻结逻辑——挂账原语（日扣费/佣金冲正/租赁）必须无闸（WA-060）'
    );
  }
  // 2026-12-24：冻结预检在锁内事务体 txReverseCreditAllowNegativeIfPresent（public 入口只包锁/代理）；
  // 两处任一含 FROZEN_DEFERRED 即满足，且入口链必须真实转发到事务体。
  const reverseTx = extractMethodBody(engineSrc, 'txReverseCreditAllowNegativeIfPresent');
  if (
    !reverse.includes('FROZEN_DEFERRED') &&
    !(
      reverseTx &&
      reverseTx.includes('FROZEN_DEFERRED') &&
      reverse.includes('txReverseCreditAllowNegativeIfPresent(')
    )
  ) {
    problems.push(
      'B: reverseCreditAllowNegativeIfPresent 缺 FROZEN_DEFERRED 预检——冲正扣回不得击穿提现冻结（WA-061）'
    );
  }
  if (hasGuardClass) {
    problems.push(
      'B: WalletFrozenGuardException.java 仍存在——异常穿事务代理即 rollback-only，本设计已废（WA-061 复核）'
    );
  }
  if (!revenueSrc.includes('FROZEN_DEFERRED')) {
    problems.push(
      'B: RevenueSplitService 未处理 FROZEN_DEFERRED——撞冻结不转人工会拖垮退款 finalize（WA-061）'
    );
  }
  return problems;
}

/** C：巡检任务防自杀——方法体顶层必须整体包进 try/catch（局部 try 不够，异常仍会逃逸杀死调度）。 */
export function checkTrackerSelfGuard(src) {
  const body = extractMethodBody(src, 'expireCommands');
  if (!body) return ['C: DeviceCommandTracker.expireCommands 方法体未找到'];
  const inner = body
    .slice(1, -1)
    .replace(/\/\*[\s\S]*?\*\//g, '')
    .replace(/\/\/[^\n]*/g, '')
    .trim();
  if (!inner.startsWith('try') || !body.includes('catch')) {
    return [
      'C: expireCommands 方法体顶层未整体包 try/catch——scheduleWithFixedDelay 任务抛异常即被 JDK 永久取消（WA-062）'
    ];
  }
  return [];
}

/** D：DLT 必须有消费者。 */
export function checkDltConsumer(messagingDir) {
  if (!existsSync(messagingDir)) return ['D: messaging 目录不存在'];
  const files = readdirJava(messagingDir);
  for (const f of files) {
    const src = readFileSync(f, 'utf8');
    if (src.includes('@KafkaListener') && src.toUpperCase().includes('DLT')) return [];
  }
  return ['D: messaging 包内没有任何 @KafkaListener 消费 DLT topic——进死信即永久丢失（WA-003）'];
}

/** E：token 失效逐出。 */
export function checkTokenEviction(src) {
  const problems = [];
  if (!src.includes('40001') && !src.includes('42001')) {
    problems.push(
      'E: WeChatOfficialAccountClient 未处理 40001/42001 token 失效——毒化 token 最长 2h 服务号全灭（WA-004）'
    );
  }
  return problems;
}

/** F：explicitEmpty 二次上报必须升级人工——扫全部重载体，含 existingOrder 早退的体必须带升级关键词。 */
export function checkLateUploadEscalation(src) {
  const bodies = extractAllMethodBodies(src, 'processRecognitionResultUnlocked');
  if (!bodies.length)
    return ['F: SettlementRecognitionService.processRecognitionResultUnlocked 方法体未找到'];
  const escalation = /escalateToDispute|DisputeTicket|createDispute|buildDispute/;
  const withEarlyReturn = bodies.filter((b) => b.includes('existingOrder'));
  if (!withEarlyReturn.length) {
    // 无 existingOrder 早退形态（实现重构）：任一重载体含人工升级即放行
    if (!bodies.some((b) => escalation.test(b))) {
      return [
        'F: 二次上报处理未含人工升级（escalate/dispute）——「先 [] 后有货」会被静默忽略（WA-005）'
      ];
    }
    return [];
  }
  if (!withEarlyReturn.some((b) => escalation.test(b))) {
    return [
      'F: existingOrder 早退分支未含人工升级（escalate/dispute）——「先 [] 后有货」会被静默忽略（WA-005）'
    ];
  }
  return [];
}

/** 提取同名方法（含重载）的全部方法体。 */
export function extractAllMethodBodies(src, methodName) {
  const bodies = [];
  let from = 0;
  for (;;) {
    const decl = src.indexOf(methodName + '(', from);
    if (decl < 0) break;
    from = decl + methodName.length;
    const open = src.indexOf('{', decl);
    if (open < 0) break;
    let depth = 0;
    let end = -1;
    for (let i = open; i < src.length; i++) {
      if (src[i] === '{') depth++;
      else if (src[i] === '}') {
        depth--;
        if (depth === 0) {
          end = i;
          break;
        }
      }
    }
    if (end < 0) break;
    bodies.push(src.slice(open, end + 1));
    from = end;
  }
  return bodies;
}

function readdirJava(dir) {
  const out = [];
  const stack = [dir];
  while (stack.length) {
    const cur = stack.pop();
    for (const entry of readdirSafe(cur)) {
      const full = join(cur, entry);
      if (statIsDir(full)) stack.push(full);
      else if (entry.endsWith('.java')) out.push(full);
    }
  }
  return out;
}
import { readdirSync, statSync } from 'node:fs';
function readdirSafe(dir) {
  try {
    return readdirSync(dir);
  } catch {
    return [];
  }
}
function statIsDir(p) {
  try {
    return statSync(p).isDirectory();
  } catch {
    return false;
  }
}

export function evaluateAll() {
  const problems = [];
  const withdrawSrc = readOrNull(FILES.withdraw);
  if (!withdrawSrc) return ['致命：MerchantWithdrawService.java 不存在'];
  problems.push(...checkWithdrawProxyCalls(withdrawSrc));
  const engineSrc = readOrNull(FILES.walletEngine);
  const revenueSrc = readOrNull(FILES.revenueSplit);
  if (!engineSrc || !revenueSrc) {
    problems.push('B: WalletEngine/RevenueSplitService 不存在');
  } else {
    problems.push(
      ...checkWalletFreezeContract(engineSrc, revenueSrc, existsSync(FILES.frozenGuard))
    );
  }
  const trackerSrc = readOrNull(FILES.commandTracker);
  if (!trackerSrc) problems.push('C: DeviceCommandTracker.java 不存在');
  else problems.push(...checkTrackerSelfGuard(trackerSrc));
  problems.push(...checkDltConsumer(FILES.messagingDir));
  const clientSrc = readOrNull(FILES.officialClient);
  if (!clientSrc) problems.push('E: WeChatOfficialAccountClient.java 不存在');
  else problems.push(...checkTokenEviction(clientSrc));
  const recognitionSrc = readOrNull(FILES.recognition);
  if (!recognitionSrc) problems.push('F: SettlementRecognitionService.java 不存在');
  else problems.push(...checkLateUploadEscalation(recognitionSrc));
  return problems;
}

function readOrNull(p) {
  try {
    return readFileSync(p, 'utf8');
  } catch {
    return null;
  }
}

function fail(msg) {
  console.error(`${TAG} FAIL: ${msg}`);
  process.exit(1);
}

if (process.argv.includes('--self-test')) {
  // ── 负例/正例夹具（判据函数本体自证）────────────────────────────
  const okProxy = 'self.finalizeFromChannel(requestId, true, bill, "ok");';
  const badProxy = 'finalizeFromChannel(requestId, true, bill, "bad");';
  if (checkWithdrawProxyCalls(`x\n    ${okProxy}\n    ${badProxy}\n`).length !== 1) {
    fail('selfTest: 代理判据未抓出裸调用');
  }
  const engineOk = `
    public void debitIfAbsentAllowNegative() { adjust(); }
    public WalletMutationOutcome reverseCreditAllowNegativeIfPresent() {
      return WalletMutationOutcome.FROZEN_DEFERRED;
    }
    public WalletMutationOutcome debitIfAbsentGuarded() { return WalletMutationOutcome.FROZEN_DEFERRED; }
  `;
  if (
    checkWalletFreezeContract(engineOk, 'WalletMutationOutcome.FROZEN_DEFERRED', false).length !== 0
  ) {
    fail('selfTest: 冻结契约正例误报');
  }
  const engineBad = engineOk.replace(
    'public void debitIfAbsentAllowNegative() { adjust(); }',
    'public void debitIfAbsentAllowNegative() { return WalletMutationOutcome.FROZEN_DEFERRED; }'
  );
  if (checkWalletFreezeContract(engineBad, 'no outcome', false).length !== 2) {
    fail('selfTest: 冻结契约负例漏抓（期望 debit 闸 + revenue 未处理各一条）');
  }
  if (
    checkTrackerSelfGuard(
      'void expireCommands() { store.expire(); throw new IllegalStateException("x"); }'
    ).length !== 1
  ) {
    fail('selfTest: 巡检自杀负例未抓出');
  }
  if (
    checkTrackerSelfGuard(
      'void expireCommands() { int local = 1; try { store.expire(); } catch (Exception e) { } }'
    ).length !== 1
  ) {
    fail('selfTest: 巡检局部 try 负例未抓出（顶层必须整体包裹）');
  }
  if (
    checkTrackerSelfGuard(
      'void expireCommands() { try { store.expire(); } catch (Exception e) { log.warn("x", e); } }'
    ).length !== 0
  ) {
    fail('selfTest: 巡检正例误报');
  }
  if (checkTokenEviction('if (errcode == 40001) { evict(); retry(); }').length !== 0) {
    fail('selfTest: token 逐出正例误报');
  }
  if (checkTokenEviction('log.warn("errcode={}", code); return false;').length !== 1) {
    fail('selfTest: token 逐出负例未抓出');
  }
  if (
    checkLateUploadEscalation(
      'void processRecognitionResultUnlocked() { existingOrder(); escalateToDispute(session); }'
    ).length !== 0
  ) {
    fail('selfTest: 二次上报正例误报');
  }
  if (
    checkLateUploadEscalation(
      'void processRecognitionResultUnlocked() { if (existingOrder.isPresent()) return; }'
    ).length !== 1
  ) {
    fail('selfTest: 二次上报负例未抓出');
  }
  console.log(`${TAG} self-test OK：8 组正负例全过`);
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
  console.log(`${TAG} OK：P2 审计修复批 6 组回归契约全过（WA-001/060/061/062/003/004/005）`);
}
