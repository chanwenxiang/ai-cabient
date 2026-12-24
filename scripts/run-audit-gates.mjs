#!/usr/bin/env node
/**
 * 聚合门禁链执行器：`pnpm check:audit-gates` 与 preflight 的统一入口。
 *
 * 链定义仍在 package.json：`check:audit-gates:serial` =
 * `pnpm check:audit-gates:part1 && pnpm check:audit-gates:part2`（旧串行入口保留作对照，
 * 也是本执行器解析的唯一事实源——不增删门禁、不改单个门禁语义，新门禁仍按既有纪律
 * 追加到 part1/part2 尾部）。本执行器递归展开子链得到叶子门禁，按原顺序分级执行：
 *
 *   - 串行独占组：可能写文件/改工作树/依赖共享状态的门禁（devops/verify-* 负向注入、
 *     --self-test、run-bash、git 状态类、接线元门禁等，见 classifyGate）。它们作为
 *     屏障：先等此前并行组全部结束，再单独跑，跑完才继续后面的并行组。
 *   - 并行组：其余只读静态检查，有界并发池执行（默认 min(8, CPU 核数)）。
 *
 * 任一失败不短路：全部跑完后汇总所有失败项，exit 非 0。引用未定义 script 同样判失败
 * （与 CI 的 ERR_PNPM_RECURSIVE_EXEC_FIRST_FAIL 语义一致，且断点后的门禁照样执行、
 * 一并汇报，不再出现「断点之后从未执行」）。
 *
 * 历史背景（为什么不用 shell 串行链）：聚合链曾是 8733 字符单行命令超 Windows cmd
 * 8191 上限；spawnSync 在 WorkBuddy 环境 EBUSY 假红 ⇒ 一律走 lib/async-spawn 异步 spawn。
 *
 *   node scripts/run-audit-gates.mjs [--concurrency N] [--serial] [--only <子串>]... [--list]
 */
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { cpus } from 'node:os';
import { dirname, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');

/** 从一条 `pnpm a && pnpm b …` 链命令里按序提取 pnpm 引用名。 */
export function parseChainRefs(chain) {
  return [...String(chain || '').matchAll(/pnpm\s+(?:run\s+)?([A-Za-z0-9:_-]+)/g)].map((m) => m[1]);
}

/**
 * 展开嵌套子链 → 叶子门禁列表（有序、去重）。
 * 子链判定与旧执行器一致：命令以 pnpm 开头且含 pnpm 引用 ⇒ 递归展开；
 * 未定义 script 保留为 cmd=null 的叶子，执行期判失败（fail-closed，不静默跳过）。
 */
export function expandChain(scripts, seedNames) {
  const leaves = [];
  const seen = new Set();
  const visit = (name) => {
    if (seen.has(name)) return;
    seen.add(name);
    const cmd = scripts?.[name];
    if (!cmd) {
      leaves.push({ name, cmd: null });
      return;
    }
    const inner = parseChainRefs(cmd);
    if (inner.length > 0 && /^\s*pnpm\s/.test(cmd)) {
      inner.forEach(visit);
      return;
    }
    leaves.push({ name, cmd });
  };
  seedNames.forEach(visit);
  return leaves;
}

/**
 * 分级：'serial' = 串行独占（屏障），'parallel' = 只读可并行。
 * 判据宁可保守（多串行只是慢，误并行会假红/假绿）：
 *   - devops/verify-*：负向注入类，会临时改工作树再还原，必须独占；
 *   - --self-test/--selftest：自测常建临时夹具/改文件，独占；
 *   - run-bash：shell 脚本自测，共享状态不明，独占；
 *   - 接线元门禁（audit-gates-wiring/preflight-wiring/script-table-set）：读全链定义，
 *     放最前独占，先确认链本身没断；
 *   - git 状态类（untracked/htpasswd/target-orphans）：读索引/工作树状态，
 *     与注入类并发会互相污染判定，独占；
 *   - shared-dist/shared-component-sync/gate-runtime-hygiene：涉及构建产物/同步状态，独占。
 */
const SERIAL_PATTERNS = [
  /scripts\/devops\/verify-/,
  /--self-?test\b/,
  /scripts\/run-bash\.mjs/,
  /check-audit-gates-wiring/,
  /check-preflight-wiring/,
  /check-script-table-set/,
  /check-untracked-sources/,
  /check-no-committed-htpasswd/,
  /check-target-orphans/,
  /check-shared-dist-/,
  /sync-shared-uni-components/,
  /style-full-audit/,
  /check-gate-runtime-hygiene/
];

export function classifyGate(gate) {
  if (!gate.cmd) return 'serial';
  return SERIAL_PATTERNS.some((re) => re.test(gate.cmd)) ? 'serial' : 'parallel';
}

/**
 * 按原顺序执行：并行组攒批并发，遇串行门禁先排空并行组再独占执行。
 * runOne(gate) 须返回 {status, stdout, stderr, spawnError}；注入以便单测用假命令。
 * onResult(gate, result, durationMs) 完成即回调（输出进度）。
 * 返回全部结果（原顺序），失败不短路。
 */
export async function runGates(gates, { concurrency = 4, runOne, onResult } = {}) {
  const limit = Math.max(1, Math.floor(concurrency) || 1);
  const results = new Array(gates.length);
  let batch = []; // [{gate, index}]

  const execOne = async ({ gate, index }) => {
    const started = Date.now();
    let result;
    if (!gate.cmd) {
      result = {
        status: 1,
        stdout: '',
        stderr: 'package.json 未定义该 script（CI 会 ERR_PNPM_RECURSIVE_EXEC_FIRST_FAIL）',
        spawnError: null
      };
    } else {
      try {
        result = await runOne(gate);
      } catch (e) {
        result = {
          status: 1,
          stdout: '',
          stderr: '',
          spawnError: e instanceof Error ? e.message : String(e)
        };
      }
    }
    const durationMs = Date.now() - started;
    results[index] = { gate, result, durationMs };
    onResult?.(gate, result, durationMs);
  };

  const flushBatch = async () => {
    const items = batch;
    batch = [];
    let cursor = 0;
    const workers = Array.from({ length: Math.min(limit, items.length) }, async () => {
      while (cursor < items.length) {
        const item = items[cursor++];
        await execOne(item);
      }
    });
    await Promise.all(workers);
  };

  for (let i = 0; i < gates.length; i++) {
    const gate = gates[i];
    if (classifyGate(gate) === 'serial' || limit === 1) {
      await flushBatch();
      await execOne({ gate, index: i });
    } else {
      batch.push({ gate, index: i });
    }
  }
  await flushBatch();
  return results;
}

export function parseArgs(argv) {
  const opts = { concurrency: null, only: [], list: false, serial: false };
  for (let i = 0; i < argv.length; i++) {
    const arg = argv[i];
    if (arg === '--list') opts.list = true;
    else if (arg === '--serial') opts.serial = true;
    else if (arg === '--only') {
      const value = argv[++i];
      if (!value) throw new Error('--only 需要一个子串参数');
      opts.only.push(...value.split(',').filter(Boolean));
    } else if (arg.startsWith('--only=')) {
      opts.only.push(...arg.slice('--only='.length).split(',').filter(Boolean));
    } else if (arg === '--concurrency') {
      const value = Number(argv[++i]);
      if (!Number.isInteger(value) || value < 1) throw new Error('--concurrency 需要正整数');
      opts.concurrency = value;
    } else if (arg.startsWith('--concurrency=')) {
      const value = Number(arg.slice('--concurrency='.length));
      if (!Number.isInteger(value) || value < 1) throw new Error('--concurrency 需要正整数');
      opts.concurrency = value;
    } else {
      throw new Error(
        `未知参数：${arg}（支持 --concurrency N / --serial / --only <子串> / --list）`
      );
    }
  }
  return opts;
}

function writeFailureLog(gate, result) {
  try {
    // .tmp 是 gitignore 的 ⇒ 新 clone / 干净 CI runner 上不存在，必须先建目录，
    // 否则恰好在最需要诊断日志的机器上静默丢日志（2026-10-24 复核发现）。
    const logDir = resolve(root, '.tmp');
    mkdirSync(logDir, { recursive: true });
    // 文件名禁冒号：Windows NTFS 会把 `a:b.log` 当备用数据流（ADS）写进 `a`。
    const logName = `gate-failure-${gate.name.replace(/:/g, '_')}.log`;
    writeFileSync(
      resolve(logDir, logName),
      `exit=${result.status}\n--- stdout ---\n${result.stdout || ''}\n--- stderr ---\n${result.stderr || ''}`
    );
    return `.tmp/${logName}`;
  } catch (e) {
    return `完整输出落盘失败：${e instanceof Error ? e.message : e}`;
  }
}

async function main() {
  let opts;
  try {
    opts = parseArgs(process.argv.slice(2));
  } catch (e) {
    console.error(`[run-audit-gates] ${e.message}`);
    process.exit(2);
  }

  const pkg = JSON.parse(readFileSync(resolve(root, 'package.json'), 'utf8'));
  const scripts = pkg.scripts || {};
  // 链定义事实源：check:audit-gates:serial（旧串行入口）；缺失时回退旧聚合链字面量，
  // 两者都没有 = 链已断，fail-closed。
  const chainName = scripts['check:audit-gates:serial']
    ? 'check:audit-gates:serial'
    : 'check:audit-gates';
  const chain = scripts[chainName];
  if (!chain) {
    console.error(
      '[run-audit-gates] package.json 里没有 check:audit-gates:serial / check:audit-gates'
    );
    process.exit(1);
  }
  const seedNames = parseChainRefs(chain);
  if (seedNames.length === 0) {
    console.error(`[run-audit-gates] 未能从 ${chainName} 解析出任何 pnpm 引用，链定义可能已被重写`);
    process.exit(1);
  }

  let gates = expandChain(scripts, seedNames);
  if (opts.only.length > 0) {
    gates = gates.filter((g) => opts.only.some((s) => g.name.includes(s)));
    if (gates.length === 0) {
      console.error(`[run-audit-gates] --only ${opts.only.join(',')} 未匹配任何门禁`);
      process.exit(1);
    }
  }

  const concurrency = opts.serial
    ? 1
    : (opts.concurrency ?? Math.min(8, Math.max(1, cpus().length)));
  const serialCount = gates.filter((g) => classifyGate(g) === 'serial').length;

  if (opts.list) {
    for (const gate of gates) {
      console.log(`${classifyGate(gate) === 'serial' ? '串行' : '并行'}  ${gate.name}`);
    }
    console.log(
      `\n[run-audit-gates] 共 ${gates.length} 个门禁（串行独占 ${serialCount}，并行 ${gates.length - serialCount}），并发上限 ${concurrency}`
    );
    return;
  }

  console.log(
    `[run-audit-gates] ${gates.length} 个门禁（串行独占 ${serialCount}，并行 ${gates.length - serialCount}），并发上限 ${concurrency}`
  );
  const startedAll = Date.now();
  const results = await runGates(gates, {
    concurrency,
    // 门禁命令是含 && 的命令行串，必须 shell 解析；走异步 spawn 防 EBUSY 假红。
    runOne: (gate) => runAsync(gate.cmd, [], { cwd: root, inheritStdio: false, shell: true }),
    onResult: (gate, result, durationMs) => {
      const secs = (durationMs / 1000).toFixed(1);
      if (result.status === 0) {
        console.log(`✓ ${gate.name} (${secs}s)`);
      } else {
        const tail = `${result.stdout || ''}${result.stderr || ''}`
          .trim()
          .split('\n')
          .slice(-3)
          .join(' / ');
        const why = result.spawnError ? ` (spawn failed: ${result.spawnError})` : '';
        console.log(`✗ ${gate.name} exit=${result.status} (${secs}s)${why} :: ${tail}`);
        console.log(`  （完整输出：${writeFailureLog(gate, result)}）`);
      }
    }
  });

  const failures = results.filter(({ result }) => result.status !== 0);
  const totalSecs = ((Date.now() - startedAll) / 1000).toFixed(1);
  console.log(
    `\n[run-audit-gates] ${gates.length} 个门禁，失败 ${failures.length} 个，总耗时 ${totalSecs}s`
  );
  if (failures.length > 0) {
    console.log('失败清单：');
    for (const { gate, result, durationMs } of failures) {
      console.log(`  ✗ ${gate.name} exit=${result.status} (${(durationMs / 1000).toFixed(1)}s)`);
    }
  }
  process.exit(failures.length === 0 ? 0 : 1);
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  await main();
}
