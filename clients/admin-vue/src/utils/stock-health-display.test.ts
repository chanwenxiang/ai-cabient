import { describe, expect, it } from 'vitest';
import replenishmentView from '../views/replenishment/ReplenishmentView.vue?raw';
import stockHealthView from '../views/reports/StockHealthView.vue?raw';
import { expiryKpiText, stockHealthMerchantDisplay } from './stock-health-display';

/**
 * 2026-12-28 PR#29 验收回归：
 * 1) 库存健康商户列只显编号（后端未下发 merchantName）；
 * 2) 补货调度临期 KPI 默认页签永久「…」（总数只在进临期页签时拉）。
 */
describe('库存健康商户列', () => {
  it('名称为主、编号小字', () => {
    expect(stockHealthMerchantDisplay({ merchantId: 'M001', merchantName: '示例商户' })).toEqual({
      name: '示例商户',
      id: 'M001'
    });
  });

  it('名称缺失回退编号且不重复小字，两者皆无显无', () => {
    expect(stockHealthMerchantDisplay({ merchantId: 'M001', merchantName: null })).toEqual({
      name: 'M001',
      id: ''
    });
    expect(stockHealthMerchantDisplay({ merchantId: ' ', merchantName: ' ' })).toEqual({
      name: '无',
      id: ''
    });
  });

  it('页面绑定 merchantName 且导出商户列原位为编号、名称追加末列', () => {
    expect(stockHealthView).toContain('merchantName?: string | null');
    expect(stockHealthView).toContain('stockHealthMerchantDisplay(row).name');
    expect(stockHealthView).not.toContain("{{ row.merchantId || '无' }}");
    // 列序兼容：下游按下标解析，「商户」（下标 3）保持 merchantId 语义、其后不移位，
    // 商户名称只能追加末列，不得再插入「商户编号」列。
    expect(stockHealthView).not.toContain("'商户编号'");
    const exportBlock = stockHealthView.slice(stockHealthView.indexOf('exportSelectedCsv'));
    const headersBlock = exportBlock.slice(
      exportBlock.indexOf('headers: ['),
      exportBlock.indexOf('toRows:')
    );
    const headers = [...headersBlock.matchAll(/'([^']+)'/g)].map((m) => m[1]);
    expect(headers).toEqual([
      '维度',
      '设备',
      '设备ID',
      '商户',
      '路线',
      'SKU',
      'SKU ID',
      '库存',
      '容量',
      '阈值',
      '缺货率%（分母=容量）',
      '断货天',
      '到期日',
      '商户名称'
    ]);
    const rowsBlock = exportBlock.slice(
      exportBlock.indexOf('toRows:'),
      exportBlock.indexOf('function rowActions')
    );
    expect(rowsBlock.indexOf('r.merchantId')).toBeGreaterThan(-1);
    expect(rowsBlock.indexOf('r.merchantId')).toBeLessThan(rowsBlock.indexOf('r.routeCode'));
    expect(rowsBlock.indexOf('r.expiryDate')).toBeLessThan(rowsBlock.indexOf('r.merchantName'));
  });
});

describe('补货调度临期 KPI', () => {
  it('成功显服务端总数（含真实 0），失败显—，仅未加载显…', () => {
    expect(expiryKpiText(3, false)).toBe('3');
    expect(expiryKpiText(0, false)).toBe('0');
    expect(expiryKpiText(null, true)).toBe('—');
    expect(expiryKpiText(3, true)).toBe('—');
    expect(expiryKpiText(null, false)).toBe('…');
    expect(expiryKpiText(undefined, false)).toBe('…');
  });

  it('非临期页签预拉总数且 KPI 可点重试，不再只靠进页签落 total', () => {
    expect(replenishmentView).toContain("if (name !== 'expiry') void loadExpiryKpi();");
    expect(replenishmentView).toContain('replenishmentPageQuery({ page: 0, size: 1 }, extra)');
    expect(replenishmentView).toContain('@click="goExpiryTab"');
    expect(replenishmentView).toContain('expiryKpiFailed.value = true;');
    expect(replenishmentView).not.toContain(
      "tabTotals.value.expiry == null ? '…' : String(tabTotals.value.expiry)"
    );
  });
});
