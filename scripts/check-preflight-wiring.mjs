#!/usr/bin/env node
/**
 * 门禁：推送前预检必须**真的执行**两端小程序 type-check 与三端前端单测，不得退化成「打印提示」。
 *
 * 背景（真实事故，2026-09-26）：CI 的 `mini-programs` job 会跑
 * `Consumer MP type-check` / `Merchant MP type-check` 两步；而
 * `scripts/pre-push-ci-preflight.mjs` 当时只在 `--full` 下 `console.log`
 * 一句「请本机另跑 …」——**并不执行**。结果 2026-09-25 23:41 → 09-26 11:22
 * 连续 20 个 run 挂在 Consumer type-check 上，只能靠每轮约 6 分钟的 CI 反馈才发现。
 *
 * 教训：**预检里「写了」不等于「跑了」**；只打印提示的检查点等于没有检查点。
 *
 * 判据一律判**结构**、不判文案句子（合理改写不该红）：
 *   1. `clients/` 下每个 `*-mp` 端，都必须在预检脚本里有 `runMpTypeCheck('<端>')` 调用；
 *   2. `runMpTypeCheck` 的函数体必须真的执行子进程（含 `run(` 调用 + vue-tsc bin），
 *      只剩 `console.log` 一律判红；
 *   3. 这些调用不得落在 `if (full) { … }` 块内 —— 默认档必须跑（挪进 --full 等于没跑）；
 *   4. 同类缺口 2026-12-28 再犯：三端 vitest 单测不在预检里 ⇒ admin 陈旧断言推上 dev 才红。
 *      凡 `clients/<端>/package.json` 声明了 vitest 的端，必须有 `runClientUnitTests('<端>')`
 *      调用，函数体须含 `run(` + `vitest.mjs` + `'run'` 子命令，且不在 `if (full)` 内。
 *
 * 注释一律先剥离：写在注释里的调用语句不算数（否则注释能骗过门禁）。
 *
 * 判据逻辑抽成纯函数 evaluatePreflightWiring 供 sibling 负向夹具
 * `check-preflight-wiring.test.mjs` 直接 import 断言（S8③ 判据改动必须同批带夹具）。
 *
 *   node scripts/check-preflight-wiring.mjs
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-preflight-wiring]';
const TARGET = 'scripts/pre-push-ci-preflight.mjs';

function fail(msg) {
  console.error(`${TAG} FAIL: ${msg}`);
  process.exit(1);
}

/**
 * 简易 JS 注释剥离：跟踪单/双引号与模板字符串，再删块注释与行注释。
 * 门禁读源码文本时若不剥离注释，注释里的调用语句会让它恒绿（假绿）。
 */
export function stripComments(src) {
  let out = '';
  let i = 0;
  let quote = null;
  while (i < src.length) {
    const c = src[i];
    const next = src[i + 1];
    if (quote) {
      out += c;
      if (c === '\\') {
        out += next ?? '';
        i += 2;
        continue;
      }
      if (c === quote) quote = null;
      i += 1;
      continue;
    }
    if (c === '"' || c === "'" || c === '`') {
      quote = c;
      out += c;
      i += 1;
      continue;
    }
    if (c === '/' && next === '*') {
      const end = src.indexOf('*/', i + 2);
      i = end === -1 ? src.length : end + 2;
      out += ' ';
      continue;
    }
    if (c === '/' && next === '/') {
      const end = src.indexOf('\n', i);
      i = end === -1 ? src.length : end;
      out += ' ';
      continue;
    }
    out += c;
    i += 1;
  }
  return out;
}

/** 从 `needle` 之后第一个 `{` 起做花括号配对，返回 [start, end)；找不到返回 null */
function braceRange(src, needle) {
  const at = src.indexOf(needle);
  if (at === -1) return null;
  const open = src.indexOf('{', at);
  if (open === -1) return null;
  let depth = 0;
  for (let i = open; i < src.length; i += 1) {
    const c = src[i];
    // 括号在字符串里的情况在本脚本的判据范围内可忽略（判据只读函数名与调用名）
    if (c === '{') depth += 1;
    else if (c === '}') {
      depth -= 1;
      if (depth === 0) return [open, i + 1];
    }
  }
  return null;
}

/**
 * 纯判据：给定预检脚本源码（未剥注释）与两端清单，返回违规说明列表（空数组=合规）。
 *
 * @param {object} input
 * @param {string} input.src            pre-push-ci-preflight.mjs 源码原文
 * @param {string[]} input.mpDirs       clients/ 下的 `*-mp` 目录名
 * @param {string[]} input.vitestClients clients/ 下声明了 vitest 依赖的端目录名
 * @returns {string[]}
 */
export function evaluatePreflightWiring({ src: rawSrc, mpDirs, vitestClients }) {
  const problems = [];
  const src = stripComments(rawSrc);

  // ── 判据 1：每个 *-mp 端都要有 runMpTypeCheck('<端>') 调用 ────────────────
  const calls = [...src.matchAll(/runMpTypeCheck\(\s*['"]([^'"]+)['"]\s*\)/g)].map((m) => ({
    name: m[1],
    index: m.index ?? 0
  }));
  for (const mp of mpDirs) {
    if (!calls.some((c) => c.name === mp)) {
      problems.push(
        `${TARGET} 缺少 \`runMpTypeCheck('${mp}')\` 调用 —— CI 的 mini-programs job 会跑该端 ` +
          `type-check，预检不跑就只能等 CI 反馈`
      );
    }
  }

  // ── 判据 2：runMpTypeCheck 函数体必须真执行（run( + vue-tsc），不是只打印 ──
  const body = braceRange(src, 'function runMpTypeCheck');
  if (!body) {
    problems.push(`${TARGET} 里找不到 \`function runMpTypeCheck\`，预检不再执行任何端 type-check`);
  } else {
    const text = src.slice(body[0], body[1]);
    if (!/\brun\(/.test(text)) {
      problems.push(
        'runMpTypeCheck 函数体里没有 run( 调用 —— 退化成只打印提示（2026-09-26 20 连 CI 红就是这个形态）'
      );
    }
    if (!/vue-tsc/.test(text)) {
      problems.push('runMpTypeCheck 函数体里没有 vue-tsc —— 与 CI type-check 不同源，等于没查');
    }
  }

  // ── 判据 3：调用点不得被挪进 if (full) { … } ───────────────────────────────
  const fullBlock = braceRange(src, 'if (full)');
  if (fullBlock) {
    const [blockStart, blockEnd] = fullBlock;
    for (const c of calls) {
      if (c.index >= blockStart && c.index < blockEnd) {
        problems.push(
          `runMpTypeCheck('${c.name}') 被挪进 \`if (full)\` 块 —— 默认档不再跑，等于没跑`
        );
      }
    }
  }

  // ── 判据 4：三端前端单测（vitest）也必须在预检默认档真跑 ─────────────────────
  // 2026-12-28 实红：admin `config-discoverability` 断言旧文案，预检不跑三端 vitest ⇒
  // 本地全绿推上 dev，CI mini-programs job 才红。覆盖面自动跟随：clients/<端> 里凡是
  // package.json 声明了 vitest 的端都必须有 runClientUnitTests('<端>') 调用。
  const unitCalls = [...src.matchAll(/runClientUnitTests\(\s*['"]([^'"]+)['"]\s*\)/g)].map((m) => ({
    name: m[1],
    index: m.index ?? 0
  }));
  for (const client of vitestClients) {
    if (!unitCalls.some((c) => c.name === client)) {
      problems.push(
        `${TARGET} 缺少 \`runClientUnitTests('${client}')\` 调用 —— CI 的 mini-programs job 会跑该端 ` +
          `vitest，预检不跑就只能等 CI 反馈（2026-12-28 admin 单测红即此形态）`
      );
    }
  }

  const unitBody = braceRange(src, 'function runClientUnitTests');
  if (!unitBody) {
    problems.push(`${TARGET} 里找不到 \`function runClientUnitTests\`，预检不再执行任何端单测`);
  } else {
    const text = src.slice(unitBody[0], unitBody[1]);
    if (!/\brun\(/.test(text)) {
      problems.push('runClientUnitTests 函数体里没有 run( 调用 —— 退化成只打印提示');
    }
    if (!/vitest\.mjs/.test(text)) {
      problems.push('runClientUnitTests 函数体里没有 vitest.mjs —— 与 CI vitest 不同源，等于没查');
    }
    if (!/['"]run['"]/.test(text)) {
      problems.push('runClientUnitTests 函数体里没传 run 子命令 —— vitest 会进 watch 挂住');
    }
  }

  if (fullBlock) {
    const [blockStart, blockEnd] = fullBlock;
    for (const c of unitCalls) {
      if (c.index >= blockStart && c.index < blockEnd) {
        problems.push(
          `runClientUnitTests('${c.name}') 被挪进 \`if (full)\` 块 —— 默认档不再跑，等于没跑`
        );
      }
    }
  }

  return problems;
}

function main() {
  const targetPath = join(ROOT, TARGET);
  if (!existsSync(targetPath)) fail(`找不到 ${TARGET}（预检脚本被改名/删除，门禁已失效）`);
  const src = readFileSync(targetPath, 'utf8');

  const clientsDir = join(ROOT, 'clients');
  const mpDirs = existsSync(clientsDir)
    ? readdirSync(clientsDir, { withFileTypes: true })
        .filter((d) => d.isDirectory() && /-mp$/.test(d.name))
        .map((d) => d.name)
        .sort()
    : [];
  if (mpDirs.length === 0) fail('clients/ 下没有 *-mp 目录，锚点可能已被重写');

  const vitestClients = existsSync(clientsDir)
    ? readdirSync(clientsDir, { withFileTypes: true })
        .filter((d) => d.isDirectory())
        .map((d) => d.name)
        .filter((name) => {
          const pkgPath = join(clientsDir, name, 'package.json');
          if (!existsSync(pkgPath)) return false;
          try {
            const pkg = JSON.parse(readFileSync(pkgPath, 'utf8'));
            return Boolean(
              (pkg.devDependencies && pkg.devDependencies.vitest) ||
              (pkg.dependencies && pkg.dependencies.vitest)
            );
          } catch {
            return false;
          }
        })
        .sort()
    : [];
  if (vitestClients.length === 0) fail('clients/ 下没有声明 vitest 的端，锚点可能已被重写');

  const problems = evaluatePreflightWiring({ src, mpDirs, vitestClients });
  if (problems.length) {
    fail(`\n  ${problems.join('\n  ')}\n`);
  }

  console.log(
    `${TAG} OK：${TARGET} 默认档真跑 ${mpDirs.length} 端 type-check（${mpDirs.join(', ')}）` +
      `与 ${vitestClients.length} 端单测（${vitestClients.join(', ')}），` +
      `两个函数体均确认执行（vue-tsc / vitest.mjs run），且调用点均在 if (full) 之外`
  );
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  main();
}
