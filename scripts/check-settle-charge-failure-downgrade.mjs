#!/usr/bin/env node
/**
 * 门禁：结算扣款**硬失败**时必须把订单从 PAID 回退，不能留「已付但无流水」。
 *
 * 背景（P1-22，报告 §03）：`SettlementOrderFinalizeService.prepareSettlement` 在**扣款之前**
 * 就把 `status` 置为 `PAID` 并 save（REQUIRES_NEW 已提交 —— 并发幂等需要先落单）。而
 * `chargeOrder` 抛**非余额不足**异常时，原实现直接 `throw` ⇒ 订单停在 PAID 且
 * `payment_operation` 一条流水都没有；重试时 `prepareSettlement` 的 existing 分支直接返回
 * 这个 PAID 单的 DTO ⇒ 「钱没扣、单已付」被永久固化，再也走不到扣款。
 *
 * 修法：`catch (ResponseStatusException e) { if (!isInsufficientBalance(e)) { <回退> ; throw e; } ... }`
 * —— 回退 = `self.downgradePaidAfterChargeFailure(order, e)`。
 *
 * 判据（为什么必须静态钉）：单测只能验证 `downgradePaidAfterChargeFailure` **方法本身**的行为，
 * 抓不到「调用点被删」—— 实测把调用点注释掉，单测依旧全绿。所以这里扫源码断言调用点存在。
 *
 * 用法：
 *   node scripts/check-settle-charge-failure-downgrade.mjs
 *   node scripts/check-settle-charge-failure-downgrade.mjs --self-test
 */
import { readFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-settle-charge-failure-downgrade]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const TARGET = join(
  ROOT,
  'services/trade-service/src/main/java/com/aicabinet/trade/service/SettlementOrderFinalizeService.java'
);

function maskComments(src) {
  const out = src.replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' '));
  return out
    .split('\n')
    .map((line) => {
      const i = line.indexOf('//');
      return i < 0 ? line : line.slice(0, i) + ' '.repeat(line.length - i);
    })
    .join('\n');
}

/**
 * 判据：`finalizeOrder` 方法体里，`!isInsufficientBalance(...)` 分支必须调
 * `downgradePaidAfterChargeFailure`。
 *
 * <p>实现上按「该分支到下一个 `throw`/`}`」截一小段，要求其中出现回退调用 ——
 * 比整文件 grep 精确（整文件 grep 会被方法定义里的同名字符串骗过）。
 */
export function check(src) {
  const masked = maskComments(src);
  const problems = [];

  // 🔴 不做大括号配平：分支体里可能嵌条件/多行注释，非贪婪 `\{...\}` 容易切早或切晚。
  // 改为「`!isInsufficientBalance(` 出现处之后 2400 字符内必须有回退调用」——
  // 窗口足够覆盖该分支（实测分支体约 6 行），且不会被文件别处的同名字符串骗过。
  const anchor = /!\s*isInsufficientBalance\s*\(/.exec(masked);
  if (!anchor) {
    problems.push(
      `${TARGET}: 找不到 \`!isInsufficientBalance(...)\` —— 判据失效（分支被删/改写），` +
        `请同步本脚本。P1-22 的回退必须挂在这个分支里。`
    );
    return problems;
  }
  const window = masked.slice(anchor.index, anchor.index + 2400);
  if (!/downgradePaidAfterChargeFailure\s*\(/.test(window)) {
    problems.push(
      `SettlementOrderFinalizeService: \`!isInsufficientBalance\` 分支里没有 ` +
        `downgradePaidAfterChargeFailure(...) —— 渠道硬失败会让订单停在「PAID 但无流水」，` +
        `且重试会被 sessionId 幂等早退永久固化（P1-22）`
    );
  }
  return problems;
}

function selfTest() {
  const src = readFileSync(TARGET, 'utf8');
  const cases = [];
  const add = (name, s, expect) => cases.push([name, s, expect]);

  add('当前实现', src, 0);
  add(
    '注入：去掉回退调用',
    src.replace(/\n\s*self\.downgradePaidAfterChargeFailure\([^;]*\);/, '\n'),
    1
  );
  add(
    '注入：分支整个被删（判据失效须报红）',
    src.replace(/if\s*\(\s*!\s*isInsufficientBalance\s*\([^)]*\)\s*\)\s*\{[^}]*\}/, ''),
    1
  );

  let failed = 0;
  for (const [name, s, expect] of cases) {
    const p = check(s);
    const ok = p.length === expect;
    if (!ok) failed++;
    console.log(
      `${ok ? '✓' : '✗'} ${name} —— 期望 ${expect} 条，实得 ${p.length} 条` +
        (p.length ? `\n    ${p[0].slice(0, 140)}` : '')
    );
  }
  if (failed) {
    console.error(`${TAG} self-test 失败：${failed} 例不符（判据与实现漂移）`);
    process.exit(1);
  }
  console.log(`${TAG} self-test 通过（${cases.length} 例）`);
}

if (process.argv.includes('--self-test')) {
  selfTest();
  process.exit(0);
}

const problems = check(readFileSync(TARGET, 'utf8'));
if (problems.length) {
  console.error(`${TAG} 发现 ${problems.length} 处：`);
  for (const p of problems) console.error(`  - ${p}`);
  process.exit(1);
}
console.log(`${TAG} OK：扣款硬失败分支已挂 downgradePaidAfterChargeFailure 回退`);
