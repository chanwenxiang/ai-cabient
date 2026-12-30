#!/usr/bin/env node
/**
 * `check-dispute-video-gate.mjs` 的负向夹具（S8③：判据改动必须同批给可执行用例）。
 * 门禁尾部有 main 守卫，import 不会扫真实树。
 *
 *   node scripts/check-dispute-video-gate.test.mjs
 */
import { mkdtempSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import {
  checkDisputeService,
  checkOpsExceptionService,
  REQUIRED_GATE
} from './check-dispute-video-gate.mjs';

const TAG = '[check-dispute-video-gate.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

const dir = mkdtempSync(join(tmpdir(), 'dispute-video-gate-'));
function fixture(name, lines) {
  const p = join(dir, name);
  writeFileSync(p, lines.join('\n'));
  return p;
}

try {
  // 1) 文件不存在 ⇒ missing（run 侧判红，不能静默绿）
  {
    const r = checkDisputeService(join(dir, 'NotExists.java'));
    assert(r.missing === true, '缺失文件应标记 missing');
  }

  // 2) resolve 方法未调 gate ⇒ 1 条失败
  {
    const r = checkDisputeService(
      fixture('Bad.java', [
        'public class DisputeService {',
        '  public void prepareResolveTicket(Session s, Req r) {',
        '    doResolveTicket(s, r);',
        '  }',
        '}'
      ])
    );
    assert(r.failures.length === 1, `应判 1 条失败，实际 ${r.failures.length}`);
  }

  // 3) 两个 resolve 入口都调 gate ⇒ 0 条失败
  {
    const r = checkDisputeService(
      fixture('Good.java', [
        'public class DisputeService {',
        '  public void prepareResolveTicket(Session s, Req r) {',
        `    ${REQUIRED_GATE}(s, r);`,
        '    doResolveTicket(s, r);',
        '  }',
        '  public void prepareResolveAsMerchant(Session s, Req r) {',
        `    ${REQUIRED_GATE}(s, r);`,
        '  }',
        '}'
      ])
    );
    assert(r.failures.length === 0, `双入口都过闸不应失败：${JSON.stringify(r.failures)}`);
  }

  // 4) gate 只出现在注释里 ⇒ 仍须判红（注释即豁免是假绿）
  {
    const r = checkDisputeService(
      fixture('CommentOnly.java', [
        'public class DisputeService {',
        '  public void prepareResolveTicket(Session s, Req r) {',
        `    // ${REQUIRED_GATE} 以后再补`,
        '    doResolveTicket(s, r);',
        '  }',
        '}'
      ])
    );
    assert(r.failures.length === 1, `注释里的 gate 不应算过闸，实际失败 ${r.failures.length}`);
  }

  // 5) 非 prepareResolve* 的 public 方法不在判据内（只盯入口层）
  {
    const r = checkDisputeService(
      fixture('Other.java', [
        'public class DisputeService {',
        '  public void prepareSomethingElse(Session s) {',
        '    doResolve(s);',
        '  }',
        '}'
      ])
    );
    assert(r.failures.length === 0, `非 resolve 入口不应判红：${JSON.stringify(r.failures)}`);
  }

  // 6) 异常中心 manualResolve 未调 gate ⇒ 1 条失败
  {
    const r = checkOpsExceptionService(
      fixture('OpsExceptionServiceBad.java', [
        'public class OpsExceptionService {',
        '  public OpsExceptionDto manualResolve(Long operatorId, String exceptionId) {',
        '    return applyManualResolution();',
        '  }',
        '}'
      ])
    );
    assert(r.failures.length === 1, `异常中心漏闸应判 1 条失败，实际 ${r.failures.length}`);
  }

  // 7) 异常中心 manualResolve 调了 gate ⇒ 0 条失败
  {
    const r = checkOpsExceptionService(
      fixture('OpsExceptionServiceGood.java', [
        'public class OpsExceptionService {',
        '  public OpsExceptionDto manualResolve(Long operatorId, String exceptionId) {',
        `    DisputeService.${REQUIRED_GATE}(session, videoReviewed, noVideoAck);`,
        '    return applyManualResolution();',
        '  }',
        '}'
      ])
    );
    assert(r.failures.length === 0, `异常中心过闸不应失败：${JSON.stringify(r.failures)}`);
  }

  // 8) 异常中心 gate 只在注释里 / 方法缺失 ⇒ 判红（不可静默绿）
  {
    const commentOnly = checkOpsExceptionService(
      fixture('OpsExceptionServiceComment.java', [
        'public class OpsExceptionService {',
        '  public OpsExceptionDto manualResolve(Long operatorId, String exceptionId) {',
        `    // ${REQUIRED_GATE} 以后补`,
        '    return applyManualResolution();',
        '  }',
        '}'
      ])
    );
    assert(commentOnly.failures.length === 1, '注释里的 gate 不应算过闸');
    const missingMethod = checkOpsExceptionService(
      fixture('OpsExceptionServiceNoMethod.java', [
        'public class OpsExceptionService {',
        '  public void somethingElse() {}',
        '}'
      ])
    );
    assert(missingMethod.failures.length === 1, '未找到 manualResolve 必须判红（防改名绕过）');
    const missingFile = checkOpsExceptionService(join(dir, 'NoOpsExceptionService.java'));
    assert(missingFile.missing === true, '缺失 OpsExceptionService 应标记 missing');
  }
} finally {
  try {
    rmSync(dir, { recursive: true, force: true });
  } catch (e) {
    console.warn(
      `${TAG} WARN 沙箱清理失败（best-effort，不改变已定版结果）：${dir}（${e?.message ?? e}）`
    );
  }
}

console.log(`${TAG} OK：${checks} 条断言通过`);
