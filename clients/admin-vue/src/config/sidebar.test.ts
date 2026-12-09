import { describe, expect, it } from 'vitest';
import { buildSidebarTree, sidebarOpenKeysForPath } from '@/config/sidebar';

describe('warehouse sidebar navigation', () => {
  it('keeps the warehouse group and all page links in the left sidebar', () => {
    const tree = buildSidebarTree(() => true);
    const warehouse = tree.find((group) => group.key === 'warehouse');

    // 2026-12-09 CB-085：仓储 + 履约仓储合并为「仓储履约」
    expect(warehouse?.label).toBe('仓储履约');
    expect(warehouse?.children?.map((leaf) => leaf.path)).toEqual(
      expect.arrayContaining([
        '/warehouse/master',
        '/warehouse/procurement',
        '/warehouse/claims',
        '/warehouse/expiry-alerts',
        '/warehouse/monthly-close-sheets',
        '/warehouse/stock',
        '/warehouse/reconciliation',
        '/warehouse/fulfillment',
        // 合并进来的履约仓储组入口
        '/replenishment',
        '/ota',
        '/sla',
        '/replenishment-staff'
      ])
    );
  });

  it('opens the warehouse group for warehouse routes', () => {
    expect(sidebarOpenKeysForPath('/warehouse/master')).toEqual(['warehouse']);
    expect(sidebarOpenKeysForPath('/warehouse/procurement')).toEqual(['warehouse']);
    expect(sidebarOpenKeysForPath('/dashboard')).toEqual(['overview']);
  });
});

describe('CB-085 finance sidebar split', () => {
  it('splits finance into settlement and merchant groups', () => {
    const tree = buildSidebarTree(() => true);
    const finance = tree.find((g) => g.key === 'finance');
    const merchant = tree.find((g) => g.key === 'merchant');
    expect(finance?.label).toBe('财务结算');
    expect(merchant?.label).toBe('商户管理');
    expect(finance?.children?.map((leaf) => leaf.path)).toEqual(
      expect.arrayContaining(['/fund-bills', '/reconciliation', '/recharges'])
    );
    expect(merchant?.children?.map((leaf) => leaf.path)).toEqual(
      expect.arrayContaining(['/merchants', '/merchant-withdraw', '/invoices'])
    );
    // 旧分组名不应再有独立组
    expect(tree.find((g) => g.label === '财务商户')).toBeUndefined();
  });
});
