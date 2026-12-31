import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 欠款名单 CSV 导出：按钮与后端双码 AND 对齐；截断提示走 notifyExportResult
 * （X-Export-Truncated=true 时 warning 明示已达上限，不报全量成功）。
 */
describe('MerchantWithdrawView 欠款名单导出', () => {
  const src = readFileSync(new URL('./MerchantWithdrawView.vue', import.meta.url), 'utf8');

  it('导出按钮按双码 AND 显隐（ops:finance:export + ops:merchant-withdraw:list）', () => {
    expect(src).toContain(
      "v-hasPermi.all=\"['ops:finance:export', 'ops:merchant-withdraw:list']\""
    );
  });

  it('导出结果经 notifyExportResult 处理截断提示', () => {
    const start = src.indexOf('async function exportArrearsCsv(');
    const end = src.indexOf('async function probeArrearsCount(', start);
    expect(start).toBeGreaterThanOrEqual(0);
    expect(end).toBeGreaterThan(start);
    const fn = src.slice(start, end);
    expect(fn).toContain('downloadAuthFile(');
    expect(fn).toContain('merchantWalletsArrearsCsv');
    expect(fn).toContain('notifyExportResult(');
    expect(fn).toContain('已导出欠款商户');
  });
});
