#!/usr/bin/env node
/**
 * 门禁：消费者端余额展示口径 —— 可用余额必须走 `availableCents()`，且必须同时展示冻结
 * （2026-12-10 消费者端审查 §27 立项）。
 *
 * 🔴 缺陷类（修的是这一类，不是这一处）：
 *   2026-12-10 §27 实测 `recharge` 页把「当前余额」直接展示成 `balanceCents`（账面总额），
 *   与余额页 / 抽屉 / 我的页的「可用余额」口径不一致 —— 用户在充值页看到的数字与其它页对不上，
 *   且冻结中的钱被算进「可用」。修法：改用 `availableCents()`（优先后端 availableCents，
 *   否则 balance - frozen），冻结额另起一行。
 *
 * 判据（仅 consumer-mp；merchant-mp 口径**不同且是有意的**，见下）：
 *   R1 禁直读账面：`pages/` 与 `components/` 里不得出现 `balanceCents` —— 展示余额必须走
 *      `availableCents()`（`utils/account.ts` 是唯一工具层，天然不在扫描范围）。
 *   R2 冻结不可缺：凡用 `availableCents(` 展示余额的文件，必须同时出现冻结口径
 *      （`frozenCents` / `frozenYuan`）—— 只给可用余额不给冻结，用户无法解释差额。
 *   R3 锚点下限：扫描文件数与命中 `availableCents(` 的文件数都必须 ≥ 下限
 *      （防「路径/正则失效 → 扫到 0 条 → 恒绿」）。
 *
 * 🔴 范围刻意只含 consumer-mp：merchant-mp 的 `WalletPage.vue` **有意**同时展示
 *   可用 / 账面 / 冻结三个数字（CB-086「欠款可见」：后端 availableCents 按 0 钳制，
 *   负余额只在账面数字里），直读 `balanceCents` 是正确做法 —— 纳入本门禁会误报。
 *
 * 已知边界：只判「字段口径 + 冻结是否同现」，不判文案措辞与布局位置。
 *
 *   node scripts/check-consumer-balance-display.mjs
 */
import { existsSync, readFileSync, readdirSync } from 'node:fs';
import { dirname, join, relative, resolve } from 'node:path';
import { fileURLToPath } from 'node:url';
import { stripComments } from './check-mp-public-config-cache.mjs';

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const TAG = '[check-consumer-balance-display]';

const APP = 'clients/consumer-mp';
const SCAN_DIRS = ['pages', 'components'];
const SCAN_EXT = ['.vue', '.ts'];

/** 锚点下限（2026-12-10 实测：扫描 32 文件、5 个文件用 availableCents）。 */
export const MIN_FILES = 25;
export const MIN_BALANCE_FILES = 4;

/** 递归收集 pages / components 下的 .vue / .ts（排除 .test.ts）。 */
export function collectFiles(dir) {
  const out = [];
  const walk = (d) => {
    if (!existsSync(d)) return;
    for (const f of readdirSync(d, { withFileTypes: true })) {
      const p = join(d, f.name);
      if (f.isDirectory()) walk(p);
      else if (SCAN_EXT.some((e) => f.name.endsWith(e)) && !f.name.endsWith('.test.ts'))
        out.push(p);
    }
  };
  for (const d of SCAN_DIRS) walk(join(dir, 'src', d));
  return out;
}

/** 纯判定：给已收集好的材料，返回 { problems, stats }。 */
export function evaluate({ files, minFiles, minBalanceFiles }) {
  const problems = [];
  let balanceFiles = 0;

  for (const { file, text } of files) {
    if (/\bbalanceCents\b/.test(text)) {
      problems.push(
        `R1 直读账面：${file} 出现 balanceCents —— 展示余额必须走 availableCents()（可用口径）`
      );
    }
    if (/\bavailableCents\s*\(/.test(text)) {
      balanceFiles++;
      if (!/\b(frozenCents|frozenYuan)\b/.test(text)) {
        problems.push(
          `R2 缺冻结：${file} 展示了可用余额却没有任何冻结口径（frozenCents / frozenYuan）`
        );
      }
    }
  }

  if (files.length < minFiles) {
    problems.push(
      `R3 锚点：只扫到 ${files.length} 个文件（< 下限 ${minFiles}）—— 扫描路径可能已失效`
    );
  }
  if (balanceFiles < minBalanceFiles) {
    problems.push(
      `R3 锚点：只有 ${balanceFiles} 个文件命中 availableCents(（< 下限 ${minBalanceFiles}）—— 口径工具可能已改名`
    );
  }
  return { problems, stats: { fileCount: files.length, balanceFiles } };
}

function main() {
  const files = collectFiles(join(root, APP)).map((f) => ({
    file: relative(root, f).replace(/\\/g, '/'),
    text: stripComments(readFileSync(f, 'utf8'))
  }));

  const result = evaluate({
    files,
    minFiles: MIN_FILES,
    minBalanceFiles: MIN_BALANCE_FILES
  });

  if (result.problems.length) {
    console.error(`${TAG} FAIL:\n  ${result.problems.join('\n  ')}\n`);
    process.exit(1);
  }
  const s = result.stats;
  console.log(
    `${TAG} OK：${s.fileCount} 个文件零直读 balanceCents，` +
      `${s.balanceFiles} 个余额展示点全部同时给出冻结口径`
  );
}

if (process.argv[1] && resolve(process.argv[1]) === resolve(fileURLToPath(import.meta.url))) {
  main();
}
