#!/usr/bin/env node
/**
 * 门禁：读全平台日毛利快照（`marginLockMapper.findById`）的方法必须先判操作者范围。
 *
 * 背景（P1-25，报告 §03）：`FundBillService.marginForDay(operatorId, day)` 方法体只做
 * `findById(day)`，**`operatorId` 完全没用** —— 而日毛利锁是全平台一份的全局键
 * （主键就是 `biz_date`）。于是同一张 7/30 天折线里「今天」按设备范围实时算、
 * 「历史日」读全平台快照：受限范围的运营账号能**越权读到其他商户的营收/成本/毛利**，
 * 且趋势线在「今天」处断崖、报表本身不可用。
 *
 * 判据：`marginLockMapper.findById(` 的每个调用点，**所在方法体**必须出现
 * `isGlobalScope`（与写入侧 `solidifyMargin` 的判据同源）。
 *
 * 为什么 `doSolidifyMargin` 豁免：它是**写入**路径，public 入口 `solidifyMargin` 已经
 * `requirePermission(ops:fund:manage)` + `!isGlobalScope → 403`（它自己的 javadoc 写明
 * 「受限运营一按就把全平台 revenue/cogs 覆盖成自己那几台柜」）。豁免名单写死在本脚本里
 * 并逐条给理由，不走外部白名单文件（铁律 84②）。
 *
 * 用法：
 *   node scripts/check-margin-lock-read-scope.mjs
 *   node scripts/check-margin-lock-read-scope.mjs --self-test
 */
import { readFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-margin-lock-read-scope]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const TARGET = join(
  ROOT,
  'services/trade-service/src/main/java/com/aicabinet/trade/service/FundBillService.java'
);

/** 写入路径：范围守卫在其 public 入口，不在方法体内。 */
const WRITE_PATH_METHODS = new Map([
  ['doSolidifyMargin', 'public 入口 solidifyMargin 已 requirePermission + !isGlobalScope → 403']
]);

/** 掩掉 Java 注释（保留字符串字面量），避免注释里的 findById / isGlobalScope 骗过判据。 */
function maskComments(src) {
  let out = src.replace(/\/\*[\s\S]*?\*\//g, (m) => m.replace(/[^\n]/g, ' '));
  out = out
    .split('\n')
    .map((line) => {
      const i = line.indexOf('//');
      return i < 0 ? line : line.slice(0, i) + ' '.repeat(line.length - i);
    })
    .join('\n');
  return out;
}

/**
 * 按行扫描，取出每个 `marginLockMapper.findById(` 调用点**所在方法**的方法名与方法体。
 *
 * <p>方法体用「方法声明行的缩进 + 配平大括号」定界，比按固定缩进字符串截断稳。
 */
export function findCallSites(src) {
  const masked = maskComments(src);
  const lines = masked.split('\n');
  const sites = [];

  // 先建立「行 -> 所属方法」索引：从上往下走，遇到方法声明就记下它的起始行。
  // 🔴 声明必须**以访问修饰符开头** —— 否则 `    if (!merchantScopeService.isGlobalScope(...)) {`
  // 会被当成方法声明 `if`，导致调用点归属错方法、判据假绿（实测踩过）。
  const methodAt = new Map(); // 行号 -> { name, startLine }
  let current = null;
  for (let i = 0; i < lines.length; i++) {
    const decl =
      /^\s{4}(?:public|private|protected)\s+(?:static\s+)?(?:final\s+)?[\w<>[\],\s.?]+\s+(\w+)\s*\(/.exec(
        lines[i]
      );
    if (decl) {
      current = { name: decl[1], startLine: i };
    }
    if (current) methodAt.set(i, current);
  }

  for (let i = 0; i < lines.length; i++) {
    if (!lines[i].includes('marginLockMapper.findById(')) continue;
    const m = methodAt.get(i);
    if (!m) {
      sites.push({ line: i + 1, method: '(无法归属方法)', body: '', unresolved: true });
      continue;
    }
    // 取方法体：从声明行到下一个同缩进的 `}`（方法结束）
    const end = lines.findIndex((l, idx) => idx > m.startLine && /^\s{4}\}\s*$/.test(l));
    const body = lines.slice(m.startLine, end < 0 ? lines.length : end + 1).join('\n');
    sites.push({ line: i + 1, method: m.name, body, unresolved: false });
  }
  return sites;
}

export function check(src) {
  const problems = [];
  for (const site of findCallSites(src)) {
    if (site.unresolved) {
      problems.push(
        `${TARGET}:${site.line} marginLockMapper.findById 无法归属到方法 —— 本门禁的解析已失效，请同步本脚本`
      );
      continue;
    }
    if (WRITE_PATH_METHODS.has(site.method)) continue;
    if (/isGlobalScope\s*\(/.test(site.body)) continue;
    problems.push(
      `${site.method}（${TARGET}:${site.line}）读全平台日毛利快照但未判操作者范围 —— ` +
        `非全局范围账号会越权读到其他商户的营收/成本/毛利（P1-25）。` +
        `判据要与 solidifyMargin 同源：if (!merchantScopeService.isGlobalScope(operatorId)) return null;`
    );
  }
  return problems;
}

function selfTest() {
  const src = readFileSync(TARGET, 'utf8');
  const cases = [];
  const add = (name, mutated, expect) => cases.push([name, mutated, expect]);

  // 正例：当前实现必须绿
  add('当前实现（marginForDay 已判范围）', src, 0);

  // 反例 1：把 marginForDay 的范围守卫去掉 ⇒ 必须判红
  add(
    '注入：marginForDay 去掉 isGlobalScope 守卫',
    src.replace(
      /if \(!merchantScopeService\.isGlobalScope\(operatorId\)\) \{\s*\n\s*return null;\s*\n\s*\}/,
      ''
    ),
    1
  );
  // 反例 2：把 marginForDay 里的 isGlobalScope 换成永远为真的别的东西 ——
  // 证明判据认的是「方法体里真的调 isGlobalScope」，不是「方法体里出现过这个字样」。
  // 🔴 替换必须限定在 marginForDay 方法体内：`solidifyMargin` 也有同名守卫且文件顺序在前，
  //    无锚定的 replace 会先命中它，反例就假绿了（实测踩过）。
  add(
    '注入：marginForDay 的守卫改成永不成立',
    src.replace(/(public FinanceMarginLockDto marginForDay[\s\S]*?\n {4}\})/, (m) =>
      m.replace(/isGlobalScope/g, 'alwaysTrue')
    ),
    1
  );
  // 正例 2：写入路径 doSolidifyMargin 豁免（它本来就不带 isGlobalScope）
  const writeBody = src.slice(
    src.indexOf('private FinanceMarginLockDto doSolidifyMargin'),
    src.indexOf('private FinanceMarginLockDto doSolidifyMargin') + 200
  );
  add(
    '正例：doSolidifyMargin 无 isGlobalScope 但属写入路径（入口已守卫）',
    writeBody.includes('marginLockMapper.findById') ? src : src,
    0
  );

  let failed = 0;
  for (const [name, s, expect] of cases) {
    const problems = check(s);
    const ok = problems.length === expect;
    if (!ok) failed++;
    console.log(
      `${ok ? '✓' : '✗'} ${name} —— 期望 ${expect} 条，实得 ${problems.length} 条` +
        (problems.length ? `\n    ${problems[0].slice(0, 150)}` : '')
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

const src = readFileSync(TARGET, 'utf8');
const sites = findCallSites(src);
if (sites.length === 0) {
  console.error(`${TAG} 范围失效：${TARGET} 里找不到任何 marginLockMapper.findById 调用`);
  process.exit(1);
}
const problems = check(src);
if (problems.length) {
  console.error(`${TAG} 发现 ${problems.length} 处「读全局快照未判范围」：`);
  for (const p of problems) console.error(`  - ${p}`);
  process.exit(1);
}
console.log(
  `${TAG} OK：${sites.length} 处 marginLockMapper.findById 调用（${sites
    .map((s) => s.method)
    .join(' / ')}）均已判范围或属写入路径`
);
