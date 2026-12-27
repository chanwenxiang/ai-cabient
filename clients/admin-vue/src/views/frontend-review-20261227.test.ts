import { describe, expect, it } from 'vitest';
import menu from '../config/menu?raw';
import router from '../router/index?raw';
import opsInbox from '../components/OpsApprovalInbox.vue?raw';
import announcements from './announcements/AnnouncementsView.vue?raw';
import reassign from '../components/ApprovalReassignDialog.vue?raw';
import transfers from '../components/warehouse/WarehouseTransfersTab.vue?raw';
import outbounds from '../components/warehouse/WarehouseOutboundsTab.vue?raw';
import transit from '../components/warehouse/WarehouseTransitTab.vue?raw';

/**
 * 2026-12-27 前端逐文件审查回归钉（PR #22-#24 + 未提交面）：
 * 菜单/路由分组一致、撤回权限门、公告假 ID、enrichment 名称消费、转派截断兜底。
 * 源码走 Vite `?raw` 导入（与 admin-info-display.test.ts 同口径），不走 node:fs
 * （admin-vue tsconfig 无 node 类型，vue-tsc 会 TS2307）。
 */

/** 逐条切分 path 块再取块内首个 group，避免跨条目误配。 */
function pathGroups(source: string, slashPrefixed: boolean): Map<string, string> {
  const result = new Map<string, string>();
  const pathRe = /path:\s*'([^']+)'/g;
  const hits: { path: string; index: number }[] = [];
  for (const m of source.matchAll(pathRe)) hits.push({ path: m[1], index: m.index });
  hits.forEach((hit, i) => {
    const end = i + 1 < hits.length ? hits[i + 1].index : source.length;
    const block = source.slice(hit.index, end);
    const group = block.match(/group:\s*'([^']+)'/)?.[1];
    if (!group) return;
    const path = slashPrefixed ? hit.path : `/${hit.path}`;
    if (!result.has(path)) result.set(path, group);
  });
  return result;
}

describe('菜单与路由分组一致', () => {
  it('menu.ts 与 router meta.group 对同一 path 不得漂移', () => {
    const menuGroups = pathGroups(menu, true);
    const routerGroups = pathGroups(router, false);
    const mismatches: string[] = [];
    for (const [path, group] of menuGroups) {
      const routerGroup = routerGroups.get(path);
      if (routerGroup && routerGroup !== group) {
        mismatches.push(`${path}: menu=${group} router=${routerGroup}`);
      }
    }
    expect(mismatches).toEqual([]);
    // 防解析失效假绿：两边都应解析出绝大多数条目
    expect(menuGroups.size).toBeGreaterThan(60);
    expect(routerGroups.size).toBeGreaterThan(60);
  });
});

describe('撤回/作废守卫', () => {
  it('铃铛撤回调整单带与审批页同款权限门且确认期占闩', () => {
    expect(opsInbox).toContain("v-hasPermi=\"['ops:replenishment:edit', 'ops:approval:list']\"");
    expect(opsInbox).toContain(':disabled="withdrawingTaskId != null"');
  });
  it('公告发布/删除/恢复/归档不拼假 ID 0', () => {
    expect(announcements).not.toContain('announceId ?? 0');
    expect(announcements).toContain('requireAnnounceId(row)');
  });
  it('转派运营列表截断时提示并给手输兜底', () => {
    expect(reassign).toContain('operatorsTruncated');
    expect(reassign).toContain('下拉仅显示前 200 人');
    expect(reassign).toContain('manualUserId.value.trim() || toUserId.value');
  });
});

describe('enrichment 名称消费', () => {
  it('调拨/出库/在途优先后端仓名/商品名/设备展示名', () => {
    expect(transfers).toContain('row.fromWarehouseName');
    expect(transfers).toContain('row.toWarehouseName');
    expect(transfers).toContain('l.skuName || skuName(l.skuId)');
    expect(outbounds).toContain('row.warehouseName || warehouseName');
    expect(outbounds).toContain('scope.row.skuName || skuName(scope.row.skuId)');
    expect(outbounds).toContain('deviceDisplayName');
    expect(transit).toContain('row.skuName || skuName(row.skuId)');
    expect(transit).toContain('deviceDisplayName');
  });
});
