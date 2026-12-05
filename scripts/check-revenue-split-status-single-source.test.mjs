#!/usr/bin/env node
/**
 * `check-revenue-split-status-single-source.mjs` 负向夹具（S8③ 销账）。
 *
 * 背景（教训 #326 第三例 / P1-38）：`order_revenue_split` 冲正（全额退款）只把 `status` 改成
 * `VOIDED`、**金额列保留原值**。于是任何一条漏排冲正行的 `SUM(merchant_cents)` 都会把已退给
 * 用户的钱继续算成商户收益 —— 隔离环境实测：无过滤 1050 分 vs 结算单 550 分，
 * 虚高 500 = 两张全额退款单。
 *
 * 本夹具复用门禁自带的 `--self-test`（内置三份坏样本：无状态谓词的 sum、EARNED 含冲正态、
 * workbench 直调已下线入口），断言「坏样本至少命中 4 条」。
 *
 * 为什么不自己再写一份沙箱注入：门禁的 XML 判据是按 `<select id="sum*"` 整块解析的，
 * 外部注入写法稍有差异就会「注入后仍绿」——把真假红绿混在一起反而看不清。
 * 判据本身已有自检逻辑时，夹具的职责是钉住这个自检还在跑且仍能抓到坏样本。
 *
 * 注：用 scripts/lib/async-spawn.mjs 的 runAsync 而非 execFileSync ——
 * Windows 下同步子进程在 WorkBuddy 环境会遇到 EBUSY，把「没跑」记成「全红」。
 *
 *   node scripts/check-revenue-split-status-single-source.test.mjs
 */
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { runAsync } from './lib/async-spawn.mjs';

const TAG = '[check-revenue-split-status-single-source.test]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');

const r = await runAsync(
  process.execPath,
  [join(ROOT, 'scripts/check-revenue-split-status-single-source.mjs'), '--self-test'],
  { cwd: ROOT }
);
const out = (r.stdout || '') + (r.stderr || '');

if (r.status !== 0) {
  console.error(`${TAG} 门禁 --self-test 失败（坏样本没被抓到或判据已失效）：`);
  console.error(out);
  process.exit(1);
}

if (!/self-test 通过/.test(out)) {
  console.error(`${TAG} 断言失败：--self-test 没输出「self-test 通过」`);
  console.error(out);
  process.exit(1);
}

const m = out.match(/坏样本命中 (\d+) 条/);
if (!m || Number(m[1]) < 4) {
  console.error(`${TAG} 断言失败：坏样本命中 ${m ? m[1] : '?'} 条 < 4（判据可能退化）`);
  process.exit(1);
}

console.log(
  `${TAG} OK：门禁自带反向用例通过（坏样本命中 ${m[1]} 条，覆盖 sum 无状态谓词 / ` +
    `EARNED 含冲正态 / workbench 直调下线入口）`
);
