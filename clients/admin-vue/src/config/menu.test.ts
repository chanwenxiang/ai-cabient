import { describe, expect, it } from 'vitest';
import { searchNavItems } from '@/config/menu';

/**
 * 2026-12-27 破窗搜索：全局搜索此前搜破窗/break/super_admin_phone/超管电话/值班
 * 全部无结果（菜单关键词没登记）。入口词必须命中对应页，且无权限账号不误露。
 */
describe('global search config entry keywords', () => {
  const paths = (q: string) => searchNavItems(q).map((i) => i.path);

  it('破窗类词命中参数配置（复核卡所在页）并带词跳转', () => {
    for (const q of ['破窗', 'break', 'break-glass', 'break glass', '危险配置', '双人复核']) {
      expect(paths(q), q).toContain('/system-configs');
    }
    const hit = searchNavItems('破窗').find((i) => i.path === '/system-configs');
    expect(hit?.searchKeywordQuery).toBe(true);
    expect(hit?.perm).toBe('ops:config:list');
  });

  it('超管电话类词命中告警规则并带词跳转', () => {
    const queries = [
      'super_admin_phone',
      'super admin phone',
      '超管电话',
      '超管手机号',
      '值班',
      '值班表',
      'oncall'
    ];
    for (const q of queries) {
      expect(paths(q), q).toContain('/alert-rules');
    }
    const hit = searchNavItems('super_admin_phone').find((i) => i.path === '/alert-rules');
    expect(hit?.searchKeywordQuery).toBe(true);
    expect(hit?.perm).toBe('ops:config:list');
  });

  it('无 ops:config:list 权限时破窗/超管电话入口不误露', () => {
    const canAccess = (item: { perm?: string }) => item.perm !== 'ops:config:list';
    expect(searchNavItems('破窗', canAccess).map((i) => i.path)).not.toContain('/system-configs');
    expect(searchNavItems('超管电话', canAccess).map((i) => i.path)).not.toContain('/alert-rules');
    expect(searchNavItems('super_admin_phone', canAccess)).toEqual([]);
  });
});
