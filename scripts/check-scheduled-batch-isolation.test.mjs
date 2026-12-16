#!/usr/bin/env node
/**
 * `check-scheduled-batch-isolation.mjs` 的负向用例。
 *
 *   node scripts/check-scheduled-batch-isolation.test.mjs
 */
import {
  countUnisolatedLoops,
  evaluate,
  extractMethodInfo
} from './check-scheduled-batch-isolation.mjs';

const TAG = '[check-scheduled-batch-isolation.test]';
let checks = 0;
function assert(cond, message) {
  checks++;
  if (!cond) throw new Error(`${TAG} 断言失败：${message}`);
}

// 1) 方法体与注解抽取
{
  const info = extractMethodInfo(
    `
    @Scheduled(fixedRate = 1000)
    @Transactional
    public void run() { for (X x : xs) { work(x); } }
    `,
    'run'
  );
  assert(info && /@Transactional/.test(info.annotations), '应识别方法级 @Transactional');
  assert(info.body.includes('for (X x : xs)'), '应抽到循环体');
}

// 2) 循环隔离识别
{
  assert(countUnisolatedLoops('for (X x : xs) { work(x); }') === 1, '裸循环应算未隔离');
  assert(
    countUnisolatedLoops(
      'for (X x : xs) { try { self.work(x); } catch (Exception e) { n++; } }'
    ) === 0,
    '循环内 try/catch 应算隔离'
  );
  assert(
    countUnisolatedLoops('for (X x : xs) { if (expireSafely(x)) n++; }') === 0,
    '*Safely 包装应算隔离'
  );
  assert(
    countUnisolatedLoops('list.forEach(x -> doIt(x));') === 1,
    'lambda forEach 无 try/catch 应算未隔离'
  );
}

// 3) 纯判定：非事务方法放行；事务+裸循环红；白名单放行
{
  const entries = [
    {
      taskKey: 'safe-no-tx',
      classKey: 'A#run',
      annotations: '@Scheduled(fixedRate = 1000)',
      body: 'for (X x : xs) { work(x); }'
    },
    {
      taskKey: 'bad-tx-loop',
      classKey: 'B#run',
      annotations: '@Scheduled(cron = "0 0 2 * * *")\n@Transactional',
      body: 'for (X x : xs) { work(x); }'
    },
    {
      taskKey: 'bad-tx-catch-still-rollback-only',
      classKey: 'E#run',
      annotations: '@Transactional',
      body: 'for (X x : xs) { try { self.work(x); } catch (Exception e) { failures++; } }'
    },
    {
      taskKey: 'allowlisted',
      classKey: 'D#run',
      annotations: '@Transactional',
      body: 'for (X x : xs) { work(x); }'
    }
  ];
  const problems = evaluate(entries, { 'D#run': '已复核安全' });
  assert(problems.length === 2, '事务+循环两条都应红（含循环内 try/catch 的假隔离）');
  assert(
    problems.some((p) => p.includes('bad-tx-loop')),
    '应红事务+裸循环'
  );
  assert(
    problems.some((p) => p.includes('bad-tx-catch-still-rollback-only')),
    '方法级事务下循环内 try/catch 仍会 rollback-only，必须红'
  );
  assert(problems[0].includes('SessionExpireService'), '错误提示应给出范式指引');
}

console.log(`${TAG} OK：${checks} 项断言全过`);
