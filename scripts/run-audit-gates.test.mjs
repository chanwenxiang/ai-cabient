#!/usr/bin/env node
/**
 * `run-audit-gates.mjs` 并行执行器的配对测试（假命令，不跑真实门禁）。
 *
 *   node scripts/run-audit-gates.test.mjs
 *
 * 覆盖：链展开（嵌套子链/未定义 script 保留判失败）、分级判据、失败不短路且
 * 全部汇总、并发上限、串行屏障语义（串行门禁独占且不与并行组重叠、顺序不乱）、
 * 参数解析。
 */
import assert from 'node:assert/strict';
import {
  classifyGate,
  expandChain,
  parseArgs,
  parseChainRefs,
  runGates
} from './run-audit-gates.mjs';

const TAG = '[run-audit-gates.test]';
let checks = 0;
function check(cond, message) {
  checks++;
  assert.ok(cond, `${TAG} ${message}`);
}
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

// ── 链解析与展开 ─────────────────────────────────────────────────────────────
check(
  JSON.stringify(parseChainRefs('pnpm check:a && pnpm run check:b')) ===
    JSON.stringify(['check:a', 'check:b']),
  'parseChainRefs 按序提取 pnpm 引用'
);
{
  const scripts = {
    'check:audit-gates:serial': 'pnpm check:audit-gates:part1 && pnpm check:audit-gates:part2',
    'check:audit-gates:part1': 'pnpm check:one && pnpm check:two',
    'check:audit-gates:part2': 'pnpm check:three && pnpm check:missing',
    'check:one': 'node scripts/check-one.mjs',
    'check:two': 'node scripts/check-two.test.mjs && node scripts/check-two.mjs',
    'check:three': 'node scripts/check-three.mjs'
  };
  const leaves = expandChain(scripts, parseChainRefs(scripts['check:audit-gates:serial']));
  check(
    JSON.stringify(leaves.map((g) => g.name)) ===
      JSON.stringify(['check:one', 'check:two', 'check:three', 'check:missing']),
    'expandChain 递归展开子链且保序'
  );
  check(leaves[3].cmd === null, '未定义 script 保留为 cmd=null 叶子（执行期判失败，不静默跳过）');
  const dup = expandChain(scripts, ['check:one', 'check:one']);
  check(dup.length === 1, 'expandChain 去重');
}

// ── 分级判据 ─────────────────────────────────────────────────────────────────
check(
  classifyGate({ name: 'x', cmd: 'node scripts/devops/verify-foo-gate.mjs' }) === 'serial',
  'devops/verify-* 负向注入类必须串行独占'
);
check(
  classifyGate({ name: 'x', cmd: 'node scripts/check-foo.mjs --self-test' }) === 'serial',
  '--self-test 必须串行独占'
);
check(
  classifyGate({
    name: 'x',
    cmd: 'node scripts/run-python-fixture.mjs scripts/devops/verify-foo-drift.py && node scripts/check-foo.mjs'
  }) === 'serial',
  'Python drift 夹具（真注入改工作树）必须串行独占，不得与并行门禁并发'
);
check(
  classifyGate({ name: 'x', cmd: 'node scripts/run-bash.mjs scripts/check-foo.sh --self-test' }) ===
    'serial',
  'run-bash 必须串行独占'
);
check(
  classifyGate({ name: 'x', cmd: 'node scripts/check-untracked-sources.mjs' }) === 'serial',
  'git 状态类必须串行独占'
);
check(
  classifyGate({
    name: 'x',
    cmd: 'node scripts/check-foo.test.mjs && node scripts/check-foo.mjs'
  }) === 'parallel',
  '普通只读检查可并行'
);
check(
  classifyGate({ name: 'x', cmd: null }) === 'serial',
  '未定义 script 按串行处理（立即判失败）'
);

// ── 参数解析 ─────────────────────────────────────────────────────────────────
{
  const opts = parseArgs(['--concurrency', '3', '--only', 'foo,bar', '--only=baz', '--list']);
  check(opts.concurrency === 3 && opts.list === true, 'parseArgs 解析 concurrency/list');
  check(
    JSON.stringify(opts.only) === JSON.stringify(['foo', 'bar', 'baz']),
    'parseArgs 解析 --only 逗号与等号形态'
  );
  assert.throws(() => parseArgs(['--concurrency', '0']), /正整数/);
  checks++;
  assert.throws(() => parseArgs(['--nope']), /未知参数/);
  checks++;
}

// ── 失败不短路 + 全部汇总 ────────────────────────────────────────────────────
{
  const gates = [
    { name: 'check:ok1', cmd: 'fake ok1' },
    { name: 'check:bad1', cmd: 'fake bad1' },
    { name: 'check:missing', cmd: null },
    { name: 'check:bad2', cmd: 'fake bad2' },
    { name: 'check:ok2', cmd: 'fake ok2' }
  ];
  const ran = [];
  const results = await runGates(gates, {
    concurrency: 2,
    runOne: async (gate) => {
      ran.push(gate.name);
      await sleep(1);
      return {
        status: gate.name.includes('bad') ? 1 : 0,
        stdout: '',
        stderr: gate.name.includes('bad') ? 'boom' : '',
        spawnError: null
      };
    }
  });
  check(ran.length === 4, '失败不短路：除未定义外全部执行');
  const failures = results.filter(({ result }) => result.status !== 0).map(({ gate }) => gate.name);
  check(
    JSON.stringify(failures) === JSON.stringify(['check:bad1', 'check:missing', 'check:bad2']),
    '全部失败项汇总且保原顺序（含未定义 script）'
  );
  check(
    results.every(({ durationMs }) => typeof durationMs === 'number'),
    '每项都有耗时记录'
  );
}

// ── 并发上限 ─────────────────────────────────────────────────────────────────
{
  const gates = Array.from({ length: 12 }, (_, i) => ({
    name: `check:p${i}`,
    cmd: 'node scripts/check-p.mjs'
  }));
  let inFlight = 0;
  let maxInFlight = 0;
  await runGates(gates, {
    concurrency: 3,
    runOne: async () => {
      inFlight++;
      maxInFlight = Math.max(maxInFlight, inFlight);
      await sleep(10);
      inFlight--;
      return { status: 0, stdout: '', stderr: '', spawnError: null };
    }
  });
  check(maxInFlight === 3, `并发上限生效（实测最大并发 ${maxInFlight}，期望 3）`);
}

// ── 串行屏障语义 ─────────────────────────────────────────────────────────────
{
  const gates = [
    { name: 'check:a', cmd: 'node scripts/check-a.mjs' },
    { name: 'check:b', cmd: 'node scripts/check-b.mjs' },
    { name: 'check:inject', cmd: 'node scripts/devops/verify-inject-gate.mjs' },
    { name: 'check:c', cmd: 'node scripts/check-c.mjs' },
    { name: 'check:d', cmd: 'node scripts/check-d.mjs' }
  ];
  const events = [];
  let inFlight = 0;
  await runGates(gates, {
    concurrency: 4,
    runOne: async (gate) => {
      inFlight++;
      events.push({ type: 'start', name: gate.name, inFlight });
      await sleep(gate.name === 'check:a' ? 30 : 5);
      events.push({ type: 'end', name: gate.name, inFlight });
      inFlight--;
      return { status: 0, stdout: '', stderr: '', spawnError: null };
    }
  });
  const injectStart = events.findIndex((e) => e.type === 'start' && e.name === 'check:inject');
  const injectEnd = events.findIndex((e) => e.type === 'end' && e.name === 'check:inject');
  check(events[injectStart].inFlight === 1, '串行门禁启动时无其他门禁在跑（独占）');
  check(
    events.slice(0, injectStart).every((e) => e.name !== 'check:c' && e.name !== 'check:d'),
    '串行屏障之后的并行组不提前启动'
  );
  check(
    events
      .slice(0, injectStart)
      .filter((e) => e.type === 'end')
      .map((e) => e.name)
      .sort()
      .join(',') === 'check:a,check:b',
    '屏障前的并行组全部结束后才跑串行门禁'
  );
  check(injectEnd > injectStart, '串行门禁完整执行');
}

// ── --serial 等价（concurrency=1 全串行保序）─────────────────────────────────
{
  const gates = Array.from({ length: 5 }, (_, i) => ({
    name: `check:s${i}`,
    cmd: 'node scripts/check-s.mjs'
  }));
  const order = [];
  await runGates(gates, {
    concurrency: 1,
    runOne: async (gate) => {
      order.push(gate.name);
      await sleep(1);
      return { status: 0, stdout: '', stderr: '', spawnError: null };
    }
  });
  check(
    JSON.stringify(order) === JSON.stringify(gates.map((g) => g.name)),
    'concurrency=1 时严格按原顺序串行'
  );
}

console.log(`${TAG} OK：${checks} 项断言通过`);
