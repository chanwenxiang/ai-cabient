#!/usr/bin/env node
/**
 * 门禁：累加 {@code member.total_spent}（元）的地方必须**同时**累加
 * {@code user_info.total_spent_cents}（分）。
 *
 * 背景（P1-7，报告 §03）：这两个列是同一个事实（累计消费）在两个单位上的两份存储。
 * 报告实测 `user_info.total_spent_cents`「Java 侧零引用」—— 业务代码从未写过它，
 * 两列必然不等，而 DataConsistencyService 里 `total_spent` 出现 0 次、没有任何巡检会发现。
 *
 * 2026-12-04 已做三件事：V546 回填 / `onOrderPaid` 双写 / `MEMBER_TOTAL_SPENT` 巡检。
 * 本门禁钉的是**第四件**：不许再出现「只累加元列、不累加分列」的新入口 ——
 * 巡检能发现漂移，但发现时数据已经错了；门禁让它在提交前就红。
 *
 * 判据：`applyMemberStatsDelta(` 的每个调用点，**所在方法体**必须出现
 * `addTotalSpentCents(`（唯一的分列写入点，见 UserInfoMapper）。
 *
 * 为什么删掉了 `updateMemberStats`：它是 `onOrderPaid` 之前的旧入口，生产零调用，
 * 且**没有 onOrderPaid 的幂等闸**（points_log 的 ORDER 行）—— 保留它等于留一个
 * 「无幂等的累计消费入口」。删掉后本判据的候选只剩 `onOrderPaid` 一处。
 *
 * 用法：
 *   node scripts/check-member-total-spent-dual-write.mjs
 *   node scripts/check-member-total-spent-dual-write.mjs --self-test
 */
import { readFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-member-total-spent-dual-write]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');
const TARGET = join(
  ROOT,
  'services/trade-service/src/main/java/com/aicabinet/trade/service/MemberService.java'
);

/** 掩掉 Java 注释（保留字符串字面量），避免注释里的示例骗过判据。 */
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
 * 取每个 `applyMemberStatsDelta(` 调用点所在方法的方法名与方法体。
 *
 * <p>🔴 方法声明必须以**访问修饰符开头** —— 否则 `if (...)` 会被误判成方法声明，
 * 调用点归属错方法、判据假绿（在 check-margin-lock-read-scope 里踩过）。
 */
export function findCallSites(src) {
  const masked = maskComments(src);
  const lines = masked.split('\n');
  const sites = [];

  const methodAt = new Map();
  let current = null;
  for (let i = 0; i < lines.length; i++) {
    const decl =
      /^\s{4}(?:public|private|protected)\s+(?:static\s+)?(?:final\s+)?[\w<>[\],\s.?]+\s+(\w+)\s*\(/.exec(
        lines[i]
      );
    if (decl) current = { name: decl[1], startLine: i };
    if (current) methodAt.set(i, current);
  }

  for (let i = 0; i < lines.length; i++) {
    if (!lines[i].includes('applyMemberStatsDelta(')) continue;
    // 跳过定义行本身（`private void applyMemberStatsDelta(Member member, ...)`）
    if (/^\s{4}(?:public|private|protected)\s/.test(lines[i])) continue;
    const m = methodAt.get(i);
    if (!m) {
      sites.push({ line: i + 1, method: '(无法归属方法)', body: '', unresolved: true });
      continue;
    }
    const end = lines.findIndex((l, idx) => idx > m.startLine && /^\s{4}\}\s*$/.test(l));
    const body = lines.slice(m.startLine, end < 0 ? lines.length : end + 1).join('\n');
    sites.push({ line: i + 1, method: m.name, body, unresolved: false });
  }
  return sites;
}

export function check(src) {
  const problems = [];
  const sites = findCallSites(src);
  if (sites.length === 0) {
    problems.push(
      `${TARGET}: 找不到任何 applyMemberStatsDelta 调用点 —— 判据已失效（方法被删或改名），请同步本脚本`
    );
    return problems;
  }
  for (const site of sites) {
    if (site.unresolved) {
      problems.push(`${TARGET}:${site.line} 无法归属到方法 —— 本门禁解析失效`);
      continue;
    }
    if (/addTotalSpentCents\s*\(/.test(site.body)) continue;
    problems.push(
      `${site.method}（${TARGET}:${site.line}）累加 member.total_spent（元）但没累加 ` +
        `user_info.total_spent_cents（分）—— 两套真相会立刻漂移（P1-7）。` +
        `判据：同一方法里调 userInfoMapper.addTotalSpentCents(userId, paidCents)`
    );
  }
  return problems;
}

function selfTest() {
  const src = readFileSync(TARGET, 'utf8');
  const cases = [];
  const add = (name, s, expect) => cases.push([name, s, expect]);

  add('当前实现（onOrderPaid 已双写）', src, 0);

  // 反例：去掉 onOrderPaid 里的双写
  add(
    '注入：去掉 onOrderPaid 的双写',
    src.replace(/\n\s*userInfoMapper\.addTotalSpentCents\([^;]*\);/, '\n'),
    1
  );

  // 反例：新增一个只累加元列、不累加分列的方法
  const injected = src.replace(
    /(private void applyMemberStatsDelta\(Member member, BigDecimal orderAmount\) \{)/,
    '$1\n    }\n\n    private void injectedSingleWrite(Member member, BigDecimal amt) {\n' +
      '        applyMemberStatsDelta(member, amt);\n' +
      '    }\n\n    private void applyMemberStatsDeltaReal(Member member, BigDecimal orderAmount) {'
  );
  add('注入：新增只写元列的方法', injected, 1);

  let failed = 0;
  for (const [name, s, expect] of cases) {
    const problems = check(s);
    const ok = problems.length === expect;
    if (!ok) failed++;
    console.log(
      `${ok ? '✓' : '✗'} ${name} —— 期望 ${expect} 条，实得 ${problems.length} 条` +
        (problems.length ? `\n    ${problems[0].slice(0, 140)}` : '')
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
  console.error(`${TAG} 发现 ${problems.length} 处「只写元列不写分列」：`);
  for (const p of problems) console.error(`  - ${p}`);
  process.exit(1);
}
console.log(
  `${TAG} OK：${findCallSites(readFileSync(TARGET, 'utf8')).length} 处 applyMemberStatsDelta 调用均已双写分列`
);
