#!/usr/bin/env node
/**
 * `check-scheduled-task-result-honesty.mjs` 的负向用例。
 *
 *   node scripts/check-scheduled-task-result-honesty.test.mjs
 */
import {
  evaluate,
  extractMethodBody,
  parseRegisteredActions,
  parseRegistryFieldTypes,
  resolveActionBody
} from './check-scheduled-task-result-honesty.mjs';

const TAG = '[check-scheduled-task-result-honesty.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

// 1) 注册表解析：构造器字段类型 + 任务 action
{
  const src = `
    public ScheduledTaskRegistry(RechargeOrderScheduler rechargeOrderScheduler,
                                 ObjectProvider<OpsFeeBillJob> opsFeeBillJobProvider,
                                 ObjectProvider<RestartCatchupJob> restartCatchupJobProvider) {}
    register("recharge-cancel", "充值超时取消", "TRADE", "每 60 秒", 600,
        rechargeOrderScheduler::autoCancelExpiredPending);
    register("ops-fee-bill-monthly", "运营费月账单", "FINANCE", "每月 1 日", 1800,
        opsFeeBillJobProvider.get()::runMonthly);
    register("restart-catchup", "重启补跑", "FINANCE", "启动后补跑", 600,
        () -> restartCatchupJobProvider.getIfAvailable().runOnce());
  `;
  const types = parseRegistryFieldTypes(src);
  assert(types.rechargeOrderScheduler === 'RechargeOrderScheduler', '应解析普通字段类型');
  assert(types.opsFeeBillJobProvider === 'OpsFeeBillJob', '应解析 ObjectProvider 内层类型');
  const actions = parseRegisteredActions(src);
  assert(
    actions.length === 3 &&
      actions[0].key === 'recharge-cancel' &&
      actions[0].bean === 'rechargeOrderScheduler' &&
      actions[0].method === 'autoCancelExpiredPending',
    '应解析 register 里的 bean::method'
  );
  assert(
    actions[2].key === 'restart-catchup' &&
      actions[2].bean === 'restartCatchupJobProvider' &&
      actions[2].method === 'runOnce',
    '应解析 register 里的 lambda 注册'
  );
}

// 2) 方法体抽取 + 单跳委托跟进
{
  const body = extractMethodBody(
    `public class X { public void run() { if (x) { y(); } } private void other() {} }`,
    'run'
  );
  assert(body && body.includes('y()') && !body.includes('other'), '应只抽 run 方法体');
  const delegated = resolveActionBody(
    `public class X {
       public void runOnce() { scheduledCatchup(); }
       public void scheduledCatchup() { finish("x", "FAILED", "", 1); }
     }`,
    'runOnce'
  );
  assert(
    delegated && delegated.includes('finish('),
    'runOnce 委托给 scheduledCatchup 时应跟进抽其方法体'
  );
}

// 3) 绿：catch 分支 + RESULT_FAILED / FAILED
{
  const green = evaluate([
    {
      key: 'a',
      file: 'A.java',
      body: 'try { work(); } catch (Exception e) { failures++; finish("a", RESULT_FAILED, "x", 1); } finally { finish("a", failures > 0 ? RESULT_FAILED : RESULT_SUCCESS, "", 1); }'
    }
  ]);
  assert(green.length === 0, '带 FAILED 分支应放行');
  const greenLiteral = evaluate([
    {
      key: 'b',
      file: 'B.java',
      body: 'try { work(); } catch (Exception e) { failed = true; finish("b", "FAILED", "", 1); }'
    }
  ]);
  assert(greenLiteral.length === 0, '字符串 FAILED 也应放行');
}

// 4) 红：有 catch/失败计数但 finish 只有 SUCCESS
{
  const red1 = evaluate([
    {
      key: 'bad-catch',
      file: 'Bad.java',
      body: 'try { work(); } catch (Exception e) { log.error("x", e); } finish("bad-catch", RESULT_SUCCESS, "", 1);'
    }
  ]);
  assert(red1.length === 1 && red1[0].includes('bad-catch'), 'catch 后只报 SUCCESS 必须红');
  const red2 = evaluate([
    {
      key: 'bad-count',
      file: 'Bad2.java',
      body: 'for (x : xs) { if (!doIt(x)) failures++; } finish("bad-count", RESULT_SUCCESS, "失败 " + failures, 1);'
    }
  ]);
  assert(red2.length === 1 && red2[0].includes('bad-count'), '有 failures++ 却只报 SUCCESS 必须红');
  const noCatch = evaluate([
    { key: 'simple', file: 'Simple.java', body: 'finish("simple", RESULT_SUCCESS, "ok", 1);' }
  ]);
  assert(noCatch.length === 0, '无 catch/计数不应误伤');
}

console.log(`${TAG} OK：${checks} 项断言全过`);
