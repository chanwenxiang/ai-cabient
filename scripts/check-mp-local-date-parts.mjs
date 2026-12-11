#!/usr/bin/env node
/**
 * 门禁：小程序端不得用设备本地时区取日历分量（`getFullYear/getMonth/getDate/getDay/getHours/getMinutes`）。
 *
 * 背景（MA-579，2026-12-11 商户端补审）：消息中心按日分组用 `getDate()` 取日键，而展示层
 * `formatDateTimeMinute` 强制东八区 ⇒ 设备时区非 +8 时，北京 00:30 的消息显示「次日 00:30」、
 * 却被分到前一天的分组。同族 8 文件 43 处（导出文件名、结算批次标题/星期、报表区间、
 * 要货批次号、活动弹窗「今天已看过」）已统一改走共享 `shanghaiDateKey` / `shanghaiParts`。
 *
 * 判据：两棵小程序源码树里出现 `.getXxx()`（日历分量）即红——这些值全部有东八区等价物：
 *   - 日键/月键/文件名 → `shanghaiDateKey(d)`；
 *   - 自定义格式（月日、时分、星期）→ `shanghaiParts(d)`（含 weekday）；
 *   - 时间展示 → `formatDateTime*`。
 *
 * 刻意不判红（边界）：
 *   - `.getTime()` / `getUTCDay()` / `getTimezoneOffset()`：与本地日历分量无关；
 *   - `packages/shared-uni/src/format.ts` 自身：+8 墙钟的**唯一实现处**，本来就要用 UTC 分量；
 *   - 测试文件（`.test.ts`）：夹具需要构造本地时间串。
 *
 * 用法：
 *   node scripts/check-mp-local-date-parts.mjs              # 扫真实仓库
 *   node scripts/check-mp-local-date-parts.mjs --self-test  # 真实文件注入，证明能红
 */
import { readFileSync, readdirSync, statSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-mp-local-date-parts]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const TREES = ['clients/merchant-mp/src', 'clients/consumer-mp/src'];

const LOCAL_PART =
  /\.(getFullYear|getMonth|getDate|getDay|getHours|getMinutes|getSeconds)\s*\(\s*\)/g;

/**
 * 找出源码里的本地日历分量调用。
 * @param {string} src 源码
 * @returns {string[]} 命中的调用（去重）
 */
export function findLocalDateParts(src) {
  return [...new Set([...src.matchAll(LOCAL_PART)].map((m) => m[0]))];
}

function walk(d, out = []) {
  for (const e of readdirSync(d)) {
    const p = join(d, e);
    const s = statSync(p);
    if (s.isDirectory()) walk(p, out);
    else if (/\.(vue|ts)$/.test(p) && !/\.test\.ts$/.test(p)) out.push(p);
  }
  return out;
}

function selfTest() {
  const cases = [];
  const read = (rel) => readFileSync(join(ROOT, rel), 'utf8');

  // 正例：批改后的真实文件必须绿
  cases.push(['已修：bills.vue（月键）', read('clients/merchant-mp/src/pages/bills/bills.vue'), 0]);
  cases.push([
    '已修：settlements.vue（日键/星期）',
    read('clients/merchant-mp/src/pages/settlements/settlements.vue'),
    0
  ]);
  cases.push([
    '已修：popup-seen.ts（今天键）',
    read('clients/consumer-mp/src/utils/popup-seen.ts'),
    0
  ]);

  // 反例：真实文件注入
  const bills = read('clients/merchant-mp/src/pages/bills/bills.vue');
  cases.push([
    '注入：bills 改回本地取年月',
    bills.replace(
      /return shanghaiDateKey\(d\)\.slice\(0, 7\);/,
      'return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, "0")}`;'
    ),
    2
  ]);
  cases.push([
    '合成：getDate/getHours 都要抓到',
    'const a = d.getDate(); const b = d.getHours(); const ok = d.getTime();',
    2
  ]);
  cases.push(['合成：注释外的 getTime 不判红', 'const t = d.getTime();', 0]);

  let failed = 0;
  for (const [name, src, expect] of cases) {
    const hits = findLocalDateParts(src);
    const ok = hits.length === expect;
    if (!ok) failed++;
    console.log(
      `${ok ? '✓' : '✗'} ${name} —— 期望 ${expect} 处，实得 ${hits.length} 处` +
        (hits.length ? `\n    ${hits.join(', ')}` : '')
    );
  }
  if (failed) {
    console.error(`${TAG} self-test 失败：${failed} 例不符（门禁判据与实现漂移）`);
    process.exit(1);
  }
  console.log(`${TAG} self-test 通过（${cases.length} 例，含真实文件注入）`);
}

if (process.argv.includes('--self-test')) {
  selfTest();
  process.exit(0);
}

const problems = [];
let scanned = 0;
for (const tree of TREES) {
  const dir = join(ROOT, tree);
  if (!statSync(dir, { throwIfNoEntry: false })) {
    console.error(`${TAG} 范围失效：${tree} 不存在`);
    process.exit(1);
  }
  const files = walk(dir);
  if (files.length === 0) {
    console.error(`${TAG} 范围失效：${tree} 下没有任何 .ts/.vue，门禁已失效`);
    process.exit(1);
  }
  scanned += files.length;
  for (const f of files) {
    const hits = findLocalDateParts(readFileSync(f, 'utf8'));
    const rel = f.slice(ROOT.length + 1).replace(/\\/g, '/');
    for (const h of hits) {
      problems.push(
        `${rel}: ${h} 取的是设备本地时区，与展示层东八区口径不同源 —— 改走 shanghaiDateKey / shanghaiParts / formatDateTime*`
      );
    }
  }
}
if (problems.length) {
  console.error(`${TAG} 发现 ${problems.length} 处本地时区取日历分量：`);
  for (const p of problems) console.error(`  - ${p}`);
  process.exit(1);
}
console.log(`${TAG} OK：${scanned} 个文件，无本地时区取日历分量（边界见文件头）`);
