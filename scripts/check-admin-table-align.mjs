/**
 * A07′：admin 表格列语义 class 门禁。
 * - 硬错误：金额语义 label 未挂 col-money —— **默认开启**（STRICT_MONEY=0 才临时放宽）
 * - 统计：裸 align="center" 且未挂 col-status/col-action/col-money（建议补语义 class）
 * - 产品对齐：表头+单元格一律居中（main.css）；col-text + align=center 不再视为冲突
 *
 * 用法：node scripts/check-admin-table-align.mjs
 * 默认 STRICT / STRICT_MONEY 双开；STRICT=0 放宽裸 align=center，STRICT_MONEY=0 放宽金额未配对。
 *
 * 2026-12-09：金额未配对从「需显式 STRICT_MONEY=1 才红」改为**默认红**。
 * 原因：开关只写在脚本里、CI 命令没有前缀 ⇒ 上线以来一直是 WARN，金额列等宽数字形同未约束；
 * 而 `STRICT_MONEY=1 pnpm ...` 这种环境变量前缀在 Windows 本地（cmd/pnpm）不生效，
 * 靠前缀把本地与 CI 对齐不可行。改判据为「默认严格、显式 0 才放宽」后两端口径一致。
 * 16 处存量已于同日补齐，当前 moneyUnpaired=0。
 */
import fs from 'node:fs';
import path from 'node:path';

const root = path.resolve('clients/admin-vue/src');
const STRICT = process.env.STRICT !== '0';
const STRICT_MONEY = process.env.STRICT_MONEY !== '0';
const MONEY_LABEL =
  /label\s*=\s*["'][^"']*(?:元|金额|余额|毛利|营收|成本|单价|小计|抽成|手续费)[^"']*["']/;
const bareCenter = [];
const moneyUnpaired = [];

function walk(dir) {
  for (const entry of fs.readdirSync(dir, { withFileTypes: true })) {
    const full = path.join(dir, entry.name);
    if (entry.isDirectory()) {
      walk(full);
      continue;
    }
    if (!entry.name.endsWith('.vue')) continue;
    const text = fs.readFileSync(full, 'utf8');
    const rel = path.relative(process.cwd(), full).replace(/\\/g, '/');
    const re = /<el-table-column\b[\s\S]*?>/g;
    let m;
    while ((m = re.exec(text))) {
      const tag = m[0];
      const line = text.slice(0, m.index).split(/\n/).length;
      const className = /\bclass-name\s*=\s*["']([^"']+)["']/.exec(tag)?.[1] || '';
      if (MONEY_LABEL.test(tag) && !className.includes('col-money')) {
        moneyUnpaired.push(`${rel}:${line}`);
      }
      const hasAlignCenter = /(^|\s)align\s*=\s*["']center["']/.test(tag);
      if (!hasAlignCenter) continue;
      // 全表居中后，col-text/money/status/action 均允许 align=center
      if (
        className.includes('col-text') ||
        className.includes('col-action') ||
        className.includes('col-money') ||
        className.includes('col-status')
      ) {
        continue;
      }
      bareCenter.push(`${rel}:${line}`);
    }
  }
}

walk(root);

console.log(`[admin-table-align] col-text+align=center conflicts: 0 (relaxed: all-center)`);
console.log(`[admin-table-align] bare align=center (debt): ${bareCenter.length}`);
if (STRICT) {
  for (const c of bareCenter.slice(0, 40)) console.log(`  STRICT ${c}`);
  if (bareCenter.length > 40) console.log(`  … +${bareCenter.length - 40} more`);
}

console.log(`[admin-table-align] money-label without col-money: ${moneyUnpaired.length}`);
if (moneyUnpaired.length > 0) {
  const tag = STRICT_MONEY ? 'FAIL' : 'WARN';
  for (const c of moneyUnpaired.slice(0, 40)) console.log(`  ${tag} ${c}`);
  if (moneyUnpaired.length > 40) console.log(`  … +${moneyUnpaired.length - 40} more`);
}

if ((STRICT && bareCenter.length > 0) || (STRICT_MONEY && moneyUnpaired.length > 0)) {
  process.exit(1);
}
console.log('[admin-table-align] ok');
