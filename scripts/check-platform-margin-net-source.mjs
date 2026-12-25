#!/usr/bin/env node
/**
 * 门禁：平台毛利/固化面（FinanceReportService、FundBillService）禁止回退到旧营收口径。
 *
 * 背景（P1-24，报告 §03）：「营收」在四个模块各写一份 SUM——财务看板/日毛利固化用
 * `SUM(cabinet_order.total_amount_cents)`（无状态过滤、不减退款），机具分成基数用
 * CommissionBaseCalc 的 `paid−refunded` + 可计状态，同库实测两口径差 500（两张全额退款单）。
 * 2026-12-05 修复：看板与固化切到净额口径新 SQL（sumNetRevenue / sumCogsCountable /
 * countCountable，状态集合必须传 CommissionBaseCalc.COUNTABLE_STATUSES 同源），固化版本
 * 升 v2-net-countable（P1-39 的 formula_version 保护历史 v1 行）。
 *
 * 判据：两个平台毛利面文件里（注释掩掉后）不得出现旧口径方法名
 *   `sumTotalAmount`（order 表无状态全额聚合）与 `sumCogs`（line 表无状态成本聚合）。
 *   旧方法本身仍被工作台「营业额」展示使用（语义不同，见 fix-batch 登记），故只钉调用面
 *   白名单，不删方法。资金/毛利/分成链路新增取数一律走净额口径。
 *
 * 负向自检（--self-test）：向真实文件注入旧口径调用 ⇒ 必须红；还原 ⇒ 绿。
 *
 * 用法：
 *   node scripts/check-platform-margin-net-source.mjs
 *   node scripts/check-platform-margin-net-source.mjs --self-test
 */
import { readFileSync, writeFileSync } from 'node:fs';
import { join, dirname } from 'node:path';
import { fileURLToPath } from 'node:url';

const TAG = '[check-platform-margin-net-source]';
const ROOT = join(dirname(fileURLToPath(import.meta.url)), '..');

// 🔴 平台毛利/固化调用面白名单（写死 + 理由，铁律 84③）：只有这两个文件产「平台毛利」。
//    工作台/商户分析（OpsWorkbenchQueryService、MerchantWorkbenchQueryService、
//    MerchantAnalyticsService）展示的是「营业额」，不进资金/固化/分成链路，不在本判据内。
const TARGETS = [
  {
    rel: 'services/trade-service/src/main/java/com/aicabinet/trade/service/FinanceReportService.java',
    // 注入锚点：类内最后一个私有方法声明（self-test 用，业务判据不依赖它）
    anchor: /\n(\s*private static FinanceStatsDto emptyStats)/
  },
  {
    rel: 'services/trade-service/src/main/java/com/aicabinet/trade/service/FundBillService.java',
    anchor: /\n(\s*private static FinanceMarginLockDto toLockDto)/
  }
];

// 旧口径方法名前缀：命中即红。新净额口径为 sumNetRevenue / sumCogsCountable / countCountable。
const LEGACY_RE = /\bsumTotalAmount|\bsumCogs(?!Countable)/;

// P3-68（2026-12-05）：毛额侧必须有「不对账」口径声明——否则待决口径会被当契约复制
// （AdminDeviceDailyRevenueDto 的旧注释已实际复制 4 份）。声明文件写死：声明消失即红。
const DECLARATION_TARGETS = [
  {
    rel: 'services/common/common-core/src/main/java/com/aicabinet/common/dto/AdminDeviceDailyRevenueDto.java',
    mustContain: '不对账',
    why: '毛额序列必须声明「ROI/趋势展示用，不对账」'
  },
  {
    rel: 'services/trade-service/src/main/java/com/aicabinet/trade/service/MerchantAnalyticsService.java',
    mustContain: '营收净额',
    why: '商户分析销售额必须声明「营收净额」口径（V620 指标字典统一，已切净额同源）'
  },
  {
    rel: 'services/trade-service/src/main/java/com/aicabinet/trade/service/FinanceReportService.java',
    mustContain: '净额对账口径',
    why: '财务看板必须声明「净额对账口径」（对账唯一事实源）'
  }
];

/** 口径声明判据（声明写在 javadoc 里，掩注释前先查原文）。 */
export function checkDeclarations(targets = DECLARATION_TARGETS, root = ROOT) {
  const problems = [];
  for (const { rel, mustContain, why } of targets) {
    const src = readFileSync(join(root, rel), 'utf8');
    if (!src.includes(mustContain)) {
      problems.push(
        `${rel}: 缺少口径声明「${mustContain}」（${why}）——P3-68 判据：待决口径不得写成无声明契约`
      );
    }
  }
  return problems;
}

/** 掩掉 Java 注释（等长空格保行号），避免 javadoc 里的方法名骗过判据（铁律 84①）。 */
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

export function check(src) {
  const masked = maskComments(src);
  const problems = [];
  const lines = masked.split('\n');
  for (let i = 0; i < lines.length; i++) {
    if (LEGACY_RE.test(lines[i])) {
      problems.push(`${i + 1}: 平台毛利面出现旧营收口径调用「${lines[i].trim().slice(0, 80)}」`);
    }
  }
  return problems;
}

function selfTest() {
  let failed = 0;
  // P3-68 声明判据双向：现状必须绿；删声明必须红（读内存判定，不动磁盘）
  const declBase = checkDeclarations();
  if (declBase.length !== 0) {
    failed++;
    console.log(`✗ 口径声明现状应绿，实红 ${declBase.length} 条: ${declBase[0]}`);
  } else {
    console.log(`✓ 口径声明现状绿（${DECLARATION_TARGETS.length} 文件）`);
  }
  const withoutDecl = DECLARATION_TARGETS.map((t) => ({ ...t, mustContain: '__never_present__' }));
  const declRed = checkDeclarations(withoutDecl);
  if (declRed.length !== DECLARATION_TARGETS.length) {
    failed++;
    console.log(`✗ 删声明负向验证应红 ${DECLARATION_TARGETS.length} 条，实得 ${declRed.length}`);
  } else {
    console.log(`✓ 删口径声明 → 红并点名（判据可失败）`);
  }
  for (const { rel, anchor } of TARGETS) {
    const abs = join(ROOT, rel);
    const original = readFileSync(abs, 'utf8');

    // 正例：当前实现必须绿
    const base = check(original);
    if (base.length !== 0) {
      failed++;
      console.log(`✗ ${rel} 当前实现应绿，实红 ${base.length} 条: ${base[0]}`);
      continue;
    }
    console.log(`✓ ${rel} 当前实现绿（净额口径）`);

    // 反例：注入旧口径调用（写入临时内容跑判据，随后原样还原）
    const injected = original.replace(
      anchor,
      '\n    private long __legacy_probe__() {\n' +
        '        return orderMapper.sumTotalAmountBetween(Instant.now(), Instant.now());\n' +
        '    }\n$1'
    );
    if (injected === original) {
      failed++;
      console.log(`✗ ${rel} 注入锚点失效（找不到 toLockDto），自检不可信`);
      continue;
    }
    writeFileSync(abs, injected, 'utf8');
    let injectedProblems = [];
    try {
      injectedProblems = check(readFileSync(abs, 'utf8'));
    } finally {
      // 🔴 先还原再判定，任何路径都不能把污染内容留在磁盘上
      writeFileSync(abs, original, 'utf8');
    }
    if (injectedProblems.length !== 1) {
      failed++;
      console.log(`✗ ${rel} 注入旧口径后应红 1 条，实得 ${injectedProblems.length} 条`);
    } else {
      console.log(`✓ ${rel} 注入旧口径调用 → 红并点名（判据可失败）`);
    }
    // 还原确认
    if (readFileSync(abs, 'utf8') !== original) {
      failed++;
      console.log(`✗ ${rel} 自检后未能还原原始内容 —— 立即人工检查该文件`);
    }
  }
  if (failed) {
    console.error(`${TAG} self-test 失败：${failed} 例不符`);
    process.exit(1);
  }
  console.log(`${TAG} self-test 通过（${TARGETS.length} 文件 × 注入/还原双向）`);
}

if (process.argv.includes('--self-test')) {
  selfTest();
  process.exit(0);
}

let total = 0;
let problems = checkDeclarations();
if (problems.length) {
  console.error(`${TAG} 口径声明缺失：`);
  for (const p of problems) console.error(`  - ${p}`);
  process.exit(1);
}
for (const { rel } of TARGETS) {
  const src = readFileSync(join(ROOT, rel), 'utf8');
  const p = check(src);
  problems = problems.concat(p.map((x) => `${rel}:${x}`));
  total++;
}
if (problems.length) {
  console.error(`${TAG} 发现 ${problems.length} 处平台毛利面旧口径调用：`);
  for (const p of problems) console.error(`  - ${p}`);
  process.exit(1);
}
console.log(
  `${TAG} OK：${total} 个平台毛利面（FinanceReportService / FundBillService）均为净额口径，` +
    `${DECLARATION_TARGETS.length} 个毛额面口径声明在位 ` +
    `(sumNetRevenue + sumCogsCountable + CommissionBaseCalc.COUNTABLE_STATUSES 同源)`
);
