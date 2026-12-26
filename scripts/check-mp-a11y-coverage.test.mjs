#!/usr/bin/env node
/**
 * `check-mp-a11y-coverage.mjs` 的正/负向夹具（S8③/S8④）。
 *
 * 钉三件事：
 *  1. `packages/shared-uni/src` 在扫描根内——只有共享组件目录放违规可点元素时门禁必须判红
 *     （防退回只扫两端、把共享组件剔除出视野）；
 *  2. 三目录合规时门禁 exit 0 且输出真实计数；
 *  3. icon 缺 aria 的样本上报封顶 12 条、不错误拦截主流程（覆盖率只报告不设阈值口径）。
 *
 * 子进程统一走 scripts/lib/async-spawn.mjs（禁 spawnSync：WorkBuddy EBUSY 会把「没跑」记成全红）。
 */
import { mkdtempSync, mkdirSync, writeFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join, resolve, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';

const ROOT = resolve(dirname(fileURLToPath(import.meta.url)), '..');
const GATE = resolve(ROOT, 'scripts/check-mp-a11y-coverage.mjs');

let pass = 0;
function assert(cond, msg) {
  pass++;
  if (!cond) throw new Error(`[check-mp-a11y-coverage.test] 断言失败：${msg}`);
}

async function runInFixture(files) {
  const dir = mkdtempSync(join(tmpdir(), 'mp-a11y-gate-'));
  try {
    for (const sub of [
      'clients/consumer-mp/src',
      'clients/merchant-mp/src',
      'packages/shared-uni/src'
    ]) {
      mkdirSync(join(dir, sub), { recursive: true });
    }
    for (const [rel, content] of Object.entries(files)) {
      const abs = join(dir, rel);
      mkdirSync(dirname(abs), { recursive: true });
      writeFileSync(abs, content, 'utf8');
    }
    const r = await runAsync(process.execPath, [GATE], { cwd: dir, shell: false });
    return { code: r.spawnError ? 1 : r.status, out: `${r.stdout || ''}${r.stderr || ''}` };
  } finally {
    try {
      rmSync(dir, { recursive: true, force: true, maxRetries: 3 });
    } catch {
      // 清理失败不覆盖断言结论（临时目录在系统 temp，不入仓）
    }
  }
}

const okView = '<template><view @click="a" role="button" aria-label="提交">x</view></template>\n';
const badView = '<template><view @click="a">x</view></template>\n';

// 1) 正向：两端各 1 合规 + shared-uni 1 合规 ⇒ 3/3 (100%) 通过，证明 shared-uni 被计入分母/分子
const pos = await runInFixture({
  'clients/consumer-mp/src/pages/a.vue': okView,
  'clients/merchant-mp/src/pages/b.vue': okView,
  'packages/shared-uni/src/components/c.vue': okView
});
assert(pos.code === 0 && pos.out.includes('3/3 (100%)'), `正向用例应 3/3 通过：${pos.out}`);

// 2) 负向：违规可点只在 packages/shared-uni（两端全合规）⇒ 2/3 (66.7%) < 95%，门禁必须 exit 1
const neg = await runInFixture({
  'clients/consumer-mp/src/pages/a.vue': okView,
  'clients/merchant-mp/src/pages/b.vue': okView,
  'packages/shared-uni/src/components/c.vue': badView
});
assert(
  neg.code === 1 && neg.out.includes('2/3 (66.7%)') && neg.out.includes('[mp-a11y] FAIL'),
  `shared-uni 违规必须判红（证明共享根未被漏扫）：${neg.out}`
);

// 3) icon 样本：14 个缺 aria 的 app-icon 只打 12 条 icon-sample，且不影响 role 通过率（exit 0）
const icons = `<template>\n${Array.from({ length: 14 }, (_, i) => `<view app-icon="i${i}"></view>`).join('\n')}\n</template>\n`;
const iconCase = await runInFixture({
  'packages/shared-uni/src/components/icons.vue': icons
});
const sampleLines = iconCase.out.split(/\r?\n/).filter((l) => l.trim().startsWith('icon-sample'));
assert(
  iconCase.code === 0 && sampleLines.length === 12 && iconCase.out.includes('0/14 (0%)'),
  `icon 样本应封顶 12 条且不拦截主流程：code=${iconCase.code} samples=${sampleLines.length}`
);

console.log(`[check-mp-a11y-coverage.test] OK：${pass} 项断言全过`);
