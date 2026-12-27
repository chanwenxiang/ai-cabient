#!/usr/bin/env node
/**
 * Python 负向夹具（scripts/devops/verify-*-drift.py）的跨平台执行器。
 *
 * 背景（2026-12-26 第 18 轮 C 面）：5 个 verify-*-drift.py 只登记在
 * gate-fixture-registry.json 的 fixtureMap 里，package.json / CI / preflight
 * 全无引用 —— 登记不等于会跑，锚点漂移也无人发现（metric-names 夹具实证）。
 * 本执行器把它们接进对应 check:* 脚本（夹具先行、门禁随后），聚合链
 * check:audit-gates 由此覆盖 CI（mini-programs job 的 pnpm check:audit-gates）
 * 与 preflight（run-audit-gates）；命令里含 scripts/devops/verify- 路径，
 * run-audit-gates 的 classifyGate 会把这类「真注入漂移、改工作树再还原」的
 * 夹具判为串行独占屏障，不与并行只读门禁并发（夹具头注释的并发警告由此满足）。
 *
 * 为什么不直接在 package.json 里写 python / python3：
 *   - Windows 本机通常只有 `python`（或 py 启动器），`python3` 可能是
 *     Microsoft Store 占位 stub；Linux CI 则只有 `python3` 有保证。
 *   - 写 `python3 x.py || python x.py` 会在夹具真红时把注入再跑一遍，
 *     失败传导含糊。故在此逐个探测候选解释器（--version 须报 Python 3），
 *     一个都不可用即 fail-closed 红，绝不静默跳过夹具。
 *   - 子进程强制 PYTHONUTF8：夹具输出含 ✓/✗ 与中文，Windows 控制台默认
 *     代码页下 print 可能 UnicodeEncodeError —— 那是执行器的问题，不该让
 *     夹具以假红形态失败。
 *   - 一律走 lib/async-spawn（同步子进程在 WorkBuddy 环境 EBUSY 假红，
 *     见该模块头注释）；夹具退出码原样传导，夹具红 ⇒ check:* 红。
 *
 * 只允许执行 scripts/devops/*.py（fixtureMap 登记形态），路径越界/不存在
 * 一律 exit 2，避免本执行器被当成任意脚本入口绕过接线判据。
 *
 *   node scripts/run-python-fixture.mjs scripts/devops/verify-xxx-drift.py
 */
import { existsSync } from 'node:fs';
import { dirname, relative, resolve, sep } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[run-python-fixture]';

/** 候选解释器（按平台排序）；py 启动器须带 -3 才保证 Python 3。 */
export function pythonCandidates(platform = process.platform) {
  return platform === 'win32'
    ? [
        { cmd: 'python', args: [] },
        { cmd: 'py', args: ['-3'] },
        { cmd: 'python3', args: [] }
      ]
    : [
        { cmd: 'python3', args: [] },
        { cmd: 'python', args: [] }
      ];
}

/** 只认仓库内 scripts/devops/<name>.py；越界/形态不对返回 null（fail-closed）。 */
export function resolveFixtureTarget(arg, base = root) {
  if (!arg) return null;
  const abs = resolve(base, arg);
  const rel = relative(base, abs).split(sep).join('/');
  if (!/^scripts\/devops\/[A-Za-z0-9_.-]+\.py$/.test(rel)) return null;
  return { abs, rel };
}

async function probe(candidate) {
  const r = await runAsync(candidate.cmd, [...candidate.args, '--version'], { cwd: root });
  return !r.spawnError && r.status === 0 && /Python 3\./.test(`${r.stdout}${r.stderr}`);
}

async function main() {
  const [targetArg, ...rest] = process.argv.slice(2);
  const target = resolveFixtureTarget(targetArg);
  if (!target) {
    console.error(
      `${TAG} FAIL: 用法 node scripts/run-python-fixture.mjs scripts/devops/<verify-*.py> ` +
        `（实得 ${targetArg ?? '无参数'}，只允许 scripts/devops/*.py）`
    );
    process.exit(2);
  }
  if (!existsSync(target.abs)) {
    console.error(`${TAG} FAIL: 夹具文件不存在：${target.rel}（fixtureMap 登记已漂移）`);
    process.exit(2);
  }
  let chosen = null;
  for (const candidate of pythonCandidates()) {
    if (await probe(candidate)) {
      chosen = candidate;
      break;
    }
  }
  if (!chosen) {
    const tried = pythonCandidates()
      .map((c) => [c.cmd, ...c.args].join(' '))
      .join(' / ');
    console.error(
      `${TAG} FAIL: 找不到可用的 Python 3（试过 ${tried}），${target.rel} 未执行 —— ` +
        `夹具跑不起来必须红，不许静默跳过`
    );
    process.exit(1);
  }
  const r = await runAsync(chosen.cmd, [...chosen.args, target.abs, ...rest], {
    cwd: root,
    inheritStdio: true,
    env: { PYTHONUTF8: '1', PYTHONIOENCODING: 'utf-8' }
  });
  if (r.spawnError) {
    console.error(`${TAG} FAIL: ${target.rel} 启动失败（${r.spawnError}）`);
    process.exit(1);
  }
  process.exit(r.status);
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  await main();
}
