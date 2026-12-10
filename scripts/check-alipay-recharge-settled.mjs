#!/usr/bin/env node
/**
 * 门禁：支付宝充值的调用方**必须消费 `settled` 语义**。
 *
 * 🔴 缺陷类（2026-12-10 消费者小程序审查 F4，P1）：
 * `runAlipayMiniRecharge` 在 MP-ALIPAY 下是 `my.tradePay` + **轮询到 PAID 之后**才返回，
 * 即钱已到账；但三处调用方（开门抽屉 / 我的 / 充值页）按「H5 跳收银台、到账靠异步通知」
 * 的旧语义处理 `mode === 'live'`：提示「已跳转支付宝」后直接 `return`，**不刷新余额**。
 * 后果：抽屉 `payReady` 仍 false ⇒ 用户以为没充上会再点一次 ⇒ **重复真实扣款**。
 * 修复是返回值新增 `settled: boolean`，调用方按「已到账」刷新账户/余额/记录。
 *
 * 判据（对**去注释后**的源码执行）：
 *   1. 每个 `await runAlipayRecharge(` 调用点，同一条语句的解构里必须有 `settled`
 *      （`const { mode, settled } = await runAlipayRecharge(...)`）；
 *   2. 调用 `runAlipayRecharge` 的文件里不得再出现 `if (mode === 'live')`
 *      —— 那是旧语义「跳收银台后早退」的形状（`mode === 'live' ? A : B` 的**文案三元**不算）；
 *   3. 调用方必须有「未到账」分支 `if (!settled)`（仅跳转外部收银台时才早退）；
 *   4. 防空转锚点：`await runAlipayRecharge(` 调用点 < {@link MIN_CALL_SITES} 即红
 *      （调用点被改名/搬走时判据会静默变绿）。
 *
 * 用法：node scripts/check-alipay-recharge-settled.mjs
 * 负向夹具：scripts/check-alipay-recharge-settled.test.mjs
 */
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-alipay-recharge-settled]';
const SCAN_DIR = join('clients', 'consumer-mp', 'src');
const MIN_CALL_SITES = 3;
const CALL_RE = /await\s+runAlipayRecharge\s*\(/g;
const SETTLED_DESTRUCTURE_RE =
  /const\s*\{[^}]*\bsettled\b[^}]*\}\s*=\s*await\s+runAlipayRecharge\s*\(/g;
const LEGACY_EARLY_RETURN_RE = /if\s*\(\s*mode\s*===\s*'live'\s*\)/;
const NOT_SETTLED_BRANCH_RE = /if\s*\(\s*!\s*settled\s*\)/;

/** 抹掉注释（保留行号），字符串原样保留。 */
export function maskComments(src) {
  let out = '';
  let i = 0;
  let state = 'code';
  while (i < src.length) {
    const c = src[i];
    const d = src[i + 1];
    if (state === 'code') {
      if (c === '/' && d === '/') {
        state = 'line';
        out += '  ';
        i += 2;
        continue;
      }
      if (c === '/' && d === '*') {
        state = 'block';
        out += '  ';
        i += 2;
        continue;
      }
      // .vue 模板区的 HTML 注释：一并抹掉，避免注释里的旧写法造成假红
      if (c === '<' && src.startsWith('<!--', i)) {
        state = 'html';
        out += '    ';
        i += 4;
        continue;
      }
      if (c === "'" || c === '"' || c === '`') {
        state = c;
        out += c;
        i += 1;
        continue;
      }
      out += c;
      i += 1;
      continue;
    }
    if (state === 'line') {
      if (c === '\n') {
        state = 'code';
        out += '\n';
      } else {
        out += ' ';
      }
      i += 1;
      continue;
    }
    if (state === 'block') {
      if (c === '*' && d === '/') {
        state = 'code';
        out += '  ';
        i += 2;
        continue;
      }
      out += c === '\n' ? '\n' : ' ';
      i += 1;
      continue;
    }
    if (state === 'html') {
      if (c === '-' && d === '-' && src[i + 2] === '>') {
        state = 'code';
        out += '   ';
        i += 3;
        continue;
      }
      out += c === '\n' ? '\n' : ' ';
      i += 1;
      continue;
    }
    if (c === '\\') {
      out += c + (d ?? '');
      i += 2;
      continue;
    }
    if (c === state) state = 'code';
    out += c;
    i += 1;
  }
  return out;
}

/**
 * 纯判据：entries = [{ rel, source }]。
 * @returns {{ failures: string[], callSites: number }}
 */
export function checkRechargeSettled(entries) {
  const failures = [];
  let callSites = 0;

  for (const { rel, source } of entries) {
    const masked = maskComments(String(source));
    const calls = [...masked.matchAll(CALL_RE)];
    if (!calls.length) continue;
    callSites += calls.length;

    const settledDestructures = [...masked.matchAll(SETTLED_DESTRUCTURE_RE)].length;
    if (settledDestructures < calls.length) {
      // 不假定「合规的在前」：直接把本文件全部调用点行号列出来，便于定位
      const lines = calls.map((m) => masked.slice(0, m.index).split('\n').length);
      failures.push(
        `${rel}:${lines.join(',')} 有 ${calls.length} 处 runAlipayRecharge 调用，但只有 ${settledDestructures} 处解构了 settled ⇒ 必须按「是否已到账」刷新余额（否则用户会重复充值）`
      );
    }

    const legacy = masked.match(LEGACY_EARLY_RETURN_RE);
    if (legacy) {
      const line = masked.slice(0, legacy.index).split('\n').length;
      failures.push(
        `${rel}:${line} 仍在用 if (mode === 'live') 早退的旧语义 ⇒ 改为 if (!settled) 早退、其余按已到账刷新`
      );
    }

    if (!NOT_SETTLED_BRANCH_RE.test(masked)) {
      failures.push(
        `${rel} 调用了 runAlipayRecharge 但没有 if (!settled) 分支 ⇒ 「仅跳转外部收银台」的路径会失去提示`
      );
    }
  }

  if (callSites < MIN_CALL_SITES) {
    failures.push(
      `await runAlipayRecharge( 调用点 ${callSites} < ${MIN_CALL_SITES}：调用点可能已改名/搬走（防空转）`
    );
  }

  return { failures, callSites };
}

function walk(dir, out = []) {
  let names;
  try {
    names = readdirSync(dir);
  } catch {
    return out;
  }
  for (const name of names) {
    const full = join(dir, name);
    if (statSync(full).isDirectory()) {
      if (name === 'node_modules' || name === 'dist') continue;
      walk(full, out);
      continue;
    }
    if (!/\.(vue|ts)$/.test(name)) continue;
    if (/\.(test|spec)\.ts$/.test(name)) continue;
    out.push(full);
  }
  return out;
}

function main() {
  const files = walk(join(ROOT, SCAN_DIR));
  const entries = files.map((full) => ({
    rel: relative(ROOT, full).replaceAll('\\', '/'),
    source: readFileSync(full, 'utf8')
  }));
  const { failures, callSites } = checkRechargeSettled(entries);

  if (failures.length > 0) {
    console.error(`${TAG} FAIL：`);
    for (const f of failures) console.error(`  - ${f}`);
    process.exit(1);
  }
  console.log(
    `${TAG} OK：${callSites} 个 runAlipayRecharge 调用点全部消费 settled，且无 mode === 'live' 早退`
  );
}

if (process.argv[1] && process.argv[1].endsWith('check-alipay-recharge-settled.mjs')) {
  main();
}
