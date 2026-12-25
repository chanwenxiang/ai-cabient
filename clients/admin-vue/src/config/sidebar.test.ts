import { describe, expect, it } from 'vitest';
import { buildSidebarTree, sidebarOpenKeysForPath } from '@/config/sidebar';

describe('warehouse sidebar navigation', () => {
  it('keeps the warehouse group and all page links in the left sidebar', () => {
    const tree = buildSidebarTree(() => true);
    const warehouse = tree.find((group) => group.key === 'warehouse');

    // 2026-12-25 导航对齐：仓储履约改名「补货与仓储」；固件/SLA 迁柜机与商品组
    expect(warehouse?.label).toBe('补货与仓储');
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
        '/replenishment',
        '/replenishment-staff',
        '/line-routes'
      ])
    );
    expect(warehouse?.children?.map((leaf) => leaf.path)).not.toContain('/ota');
    expect(warehouse?.children?.map((leaf) => leaf.path)).not.toContain('/sla');
  });

  it('opens the warehouse group for warehouse routes', () => {
    expect(sidebarOpenKeysForPath('/warehouse/master')).toEqual(['warehouse']);
    expect(sidebarOpenKeysForPath('/warehouse/procurement')).toEqual(['warehouse']);
    // 运营工作台已从概览组迁入交易与客服组
    expect(sidebarOpenKeysForPath('/dashboard')).toEqual(['trade']);
  });
});

describe('disabled menu grey-visible for super admin', () => {
  it('marks disabled leaves and suffixes label, keeps them in tree', () => {
    const tree = buildSidebarTree(
      () => true,
      (item) => item.path === '/menus'
    );
    const sys = tree.find((g) => g.key === 'sys');
    const menus = sys?.children?.find((leaf) => leaf.path === '/menus');
    const roles = sys?.children?.find((leaf) => leaf.path === '/roles');
    expect(menus?.disabled).toBe(true);
    expect(menus?.label).toContain('已停用');
    expect(roles?.disabled).toBe(false);
  });
});

describe('CB-085 finance sidebar split', () => {
  it('splits finance into settlement and merchant groups', () => {
    const tree = buildSidebarTree(() => true);
    const finance = tree.find((g) => g.key === 'finance');
    const merchant = tree.find((g) => g.key === 'merchant');
    expect(finance?.label).toBe('财务结算');
    // 2026-12-25 导航对齐：商户管理改名「商户与场地」
    expect(merchant?.label).toBe('商户与场地');
    expect(finance?.children?.map((leaf) => leaf.path)).toEqual(
      expect.arrayContaining([
        '/fund-bills',
        '/reconciliation',
        '/recharges',
        // 商户提现/开票已从商户组迁入财务结算组
        '/merchant-withdraw',
        '/invoices'
      ])
    );
    expect(merchant?.children?.map((leaf) => leaf.path)).toEqual(
      expect.arrayContaining([
        '/merchants',
        '/merchant-onboarding',
        '/org-sites',
        '/line-managers',
        '/device-rental',
        '/machine-payee-bills'
      ])
    );
    expect(merchant?.children?.map((leaf) => leaf.path)).not.toContain('/merchant-withdraw');
    expect(merchant?.children?.map((leaf) => leaf.path)).not.toContain('/invoices');
    expect(merchant?.children?.map((leaf) => leaf.path)).not.toContain('/users');
    // 旧分组名不应再有独立组
    expect(tree.find((g) => g.label === '财务商户')).toBeUndefined();
    expect(tree.find((g) => g.label === '商户管理')).toBeUndefined();
  });
});

describe('current sidebar groups', () => {
  it('keeps the eight groups in order with their labels', () => {
    const tree = buildSidebarTree(() => true);
    // 全可见时不应落入「其他」兜底组：有菜单掉进 other 说明分组登记漏了
    expect(tree.map((g) => g.key)).toEqual([
      'trade',
      'device',
      'warehouse',
      'merchant',
      'finance',
      'marketing',
      'data',
      'sys'
    ]);
    expect(tree.map((g) => g.label)).toEqual([
      '交易与客服',
      '柜机与商品',
      '补货与仓储',
      '商户与场地',
      '财务结算',
      '营销与用户',
      '数据报表',
      '系统管理'
    ]);
  });

  it('places workbench and exception center in the trade group', () => {
    const tree = buildSidebarTree(() => true);
    const trade = tree.find((g) => g.key === 'trade');
    // 顶栏固定入口（工作台/异常中心）不替代侧栏归属：侧栏仍须能找到这两页；
    // 概览组已取消，工作台与客服处置面（争议/反馈/异常）同组
    expect(trade?.children?.map((leaf) => leaf.path)).toEqual(
      expect.arrayContaining([
        '/dashboard',
        '/orders',
        '/sessions',
        '/disputes',
        '/feedback',
        '/exceptions'
      ])
    );
    expect(sidebarOpenKeysForPath('/dashboard')).toEqual(['trade']);
    expect(sidebarOpenKeysForPath('/exceptions')).toEqual(['trade']);
  });

  it('keeps representative pages in device/marketing/data/sys groups', () => {
    const tree = buildSidebarTree(() => true);
    const pathsOf = (key: string) =>
      tree.find((g) => g.key === key)?.children?.map((leaf) => leaf.path);
    // 固件/SLA/柜机库存预警已迁入柜机与商品组
    expect(pathsOf('device')).toEqual(
      expect.arrayContaining(['/devices', '/skus', '/ota', '/sla', '/stock-health'])
    );
    // 用户余额/消息记录在营销与用户组
    expect(pathsOf('marketing')).toEqual(
      expect.arrayContaining(['/risk', '/promotions', '/users', '/notifications'])
    );
    // 原概览组报表类 + 活动效果分析归数据报表组
    expect(pathsOf('data')).toEqual(
      expect.arrayContaining([
        '/big-screen',
        '/analytics',
        '/reports',
        '/sales-reports',
        '/finance',
        '/marketing-roi'
      ])
    );
    expect(pathsOf('sys')).toEqual(expect.arrayContaining(['/approval-inbox', '/menus', '/roles']));
    // 个人中心不进侧栏（顶栏用户菜单进入）
    expect(tree.flatMap((g) => g.children?.map((leaf) => leaf.path) ?? [])).not.toContain(
      '/profile'
    );
  });
});
