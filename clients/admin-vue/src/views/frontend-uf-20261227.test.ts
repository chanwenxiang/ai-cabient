import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** U-F1/F2/F3/F7/F9/F10 回归钉（2026-12-27 前端审查批）。 */
const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const skuList = read('./skus/SkuListView.vue');
const approval = read('./system/ApprovalInboxView.vue');
const purchase = read('../composables/warehouse/useWarehousePurchaseOrders.ts');
const claimLedger = read('./warehouse/WriteOffClaimLedgerView.vue');
const globalSearch = read('../components/GlobalSearch.vue');

describe('U-F admin 前端批', () => {
  it('U-F1 另一行保存中保留本行调价草稿并提示，不先删草稿', () => {
    const fn = skuList.slice(skuList.indexOf('async function commitInlinePrice'));
    expect(fn.indexOf('inlinePriceSavingId.value !== row.skuId')).toBeGreaterThan(-1);
    expect(fn.indexOf('inlinePriceSavingId.value !== row.skuId')).toBeLessThan(
      fn.indexOf('delete inlinePriceDraft.value[row.skuId]')
    );
    expect(skuList).toContain('本行调价已保留草稿');
  });

  it('U-F2 批量审批按后端上限 50 分批提交', () => {
    expect(approval).toContain('const BATCH_REVIEW_MAX = 50;');
    expect(approval).toContain('reviewItems.value.slice(0, BATCH_REVIEW_MAX)');
    expect(approval).toContain('将自动分批提交');
  });

  it('U-F9 待办截断明示且分页 total 只报已加载', () => {
    expect(approval).toContain('const INBOX_FETCH_LIMIT = 100;');
    expect(approval).toContain('inboxTruncated');
    expect(approval).toContain('return { items, total: all.length };');
    expect(approval).not.toContain('total: Number(data?.pendingTaskCount');
  });

  it('U-F3 换 SKU 旧采购单价失效并带入新 SKU 上次价', () => {
    expect(purchase).toContain('unitCostSkuId');
    expect(purchase).toContain("String(line.unitCostSkuId || '') === skuId");
    expect(purchase).not.toContain('if (!line || line.unitCostYuan != null) return;');
  });

  it('U-F7 筛选重置页码且汇总与筛选同口径', () => {
    expect(claimLedger).toContain('void crud.search();');
    expect(claimLedger).toContain('displayedSummary');
    expect(claimLedger).toContain('v-for="row in displayedSummary"');
  });

  it('U-F10 全局搜索 finally 按 seq 收口 loading', () => {
    expect(globalSearch).toContain('if (seq === searchSeq) recordSearching.value = false;');
    expect(globalSearch).toContain('async function searchRecords(q: string, seq: number)');
  });
});
