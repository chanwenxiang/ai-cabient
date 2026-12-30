import { describe, expect, it } from 'vitest';
import {
  REPAIR_PAGE_SIZE,
  REPAIR_REMARK_MAX_LENGTH,
  REPAIR_TITLE_MAX_LENGTH,
  appendRepairPageItems,
  applyRepairFirstPage,
  buildRepairCreateBody,
  canCancelRepair,
  classifyRepairDeepLinkDevice,
  filterRepairDevicesByOrg,
  pickRepairDeviceIndex,
  showRepairCancelHint
} from './repair-requests';

describe('repair-requests', () => {
  it('PAGE_SIZE 为 50', () => {
    expect(REPAIR_PAGE_SIZE).toBe(50);
    expect(REPAIR_PAGE_SIZE).toBeLessThan(100);
  });

  it('首屏与追加分页：去重、hasMore、空页不改 total', () => {
    const first = applyRepairFirstPage({
      items: [{ ticketId: 'R1' }, { ticketId: 'R2' }],
      total: 3
    });
    expect(first.list).toHaveLength(2);
    expect(first.pageIndex).toBe(0);
    expect(first.hasMore).toBe(true);
    const next = appendRepairPageItems({
      list: first.list,
      pageIndex: 1,
      pageSize: 50,
      previousTotal: first.total,
      res: { items: [{ ticketId: 'R2' }, { ticketId: 'R3' }], total: 3 }
    });
    expect(next.list.map((t) => t.ticketId)).toEqual(['R1', 'R2', 'R3']);
    expect(next.hasMore).toBe(false);
    expect(next.appended).toBe(1);
    const empty = appendRepairPageItems({
      list: next.list,
      pageIndex: 2,
      pageSize: 50,
      previousTotal: next.total,
      res: { items: [], total: 99 }
    });
    expect(empty.total).toBe(3);
    expect(empty.hasMore).toBe(false);
    expect(empty.appended).toBe(0);
  });

  it('分页容错：数组响应与缺 total', () => {
    const first = applyRepairFirstPage([{ ticketId: 1 }, { ticketId: 2 }]);
    expect(first.total).toBe(2);
    expect(first.hasMore).toBe(false);
  });

  it('canCancelRepair：商户自报 OPEN + 提交权限 + 后端 canCancel（取消限创建人/管理员）', () => {
    const own = { ticketId: 'R1', status: 'OPEN', source: 'MERCHANT', canCancel: true };
    expect(canCancelRepair(own, true)).toBe(true);
    // 队友非管理员：后端 canCancel=false，不显示入口
    expect(canCancelRepair({ ...own, canCancel: false }, true)).toBe(false);
    // canCancel 缺失（旧后端）：fail-closed 不显示
    expect(canCancelRepair({ ticketId: 'R1', status: 'OPEN', source: 'MERCHANT' }, true)).toBe(
      false
    );
    expect(canCancelRepair({ ...own, source: 'OPS' }, true)).toBe(false);
    expect(canCancelRepair({ ticketId: 'R1', status: 'OPEN', canCancel: true }, true)).toBe(false);
    expect(canCancelRepair(own, false)).toBe(false);
    expect(canCancelRepair({ ...own, status: 'IN_PROGRESS' }, true)).toBe(false);
    expect(canCancelRepair({ ...own, status: 'DONE' }, true)).toBe(false);
    expect(canCancelRepair({ ...own, status: 'CANCELLED' }, true)).toBe(false);
    expect(canCancelRepair({ status: 'OPEN', source: 'MERCHANT', canCancel: true }, true)).toBe(
      false
    );
    expect(canCancelRepair(null, true)).toBe(false);
  });

  it('showRepairCancelHint：OPEN 自报单无权取消时明示，有权/无权限/非 OPEN 不提示', () => {
    const base = { ticketId: 'R1', status: 'OPEN', source: 'MERCHANT' };
    expect(showRepairCancelHint({ ...base, canCancel: false }, true)).toBe(true);
    expect(showRepairCancelHint(base, true)).toBe(true);
    expect(showRepairCancelHint({ ...base, canCancel: true }, true)).toBe(false);
    expect(showRepairCancelHint({ ...base, canCancel: false }, false)).toBe(false);
    expect(showRepairCancelHint({ ...base, status: 'DONE', canCancel: false }, true)).toBe(false);
    expect(showRepairCancelHint({ ...base, source: 'OPS', canCancel: false }, true)).toBe(false);
    expect(showRepairCancelHint(null, true)).toBe(false);
  });

  it('buildRepairCreateBody：trim、空备注省略、有备注保留', () => {
    expect(
      buildRepairCreateBody({
        deviceId: ' D1 ',
        title: ' 门锁打不开 ',
        faultType: 'DOOR',
        priority: 'HIGH',
        remark: '   '
      })
    ).toEqual({ deviceId: 'D1', title: '门锁打不开', faultType: 'DOOR', priority: 'HIGH' });
    expect(
      buildRepairCreateBody({
        deviceId: 'D1',
        title: '不制冷',
        faultType: 'COOLING',
        priority: 'NORMAL',
        remark: ' 温度 18 度 '
      })?.remark
    ).toBe('温度 18 度');
  });

  it('buildRepairCreateBody：必填缺失或超长返回 null', () => {
    const base = { deviceId: 'D1', title: '故障', faultType: 'OTHER', priority: 'LOW' };
    expect(buildRepairCreateBody({ ...base, deviceId: '' })).toBeNull();
    expect(buildRepairCreateBody({ ...base, title: '  ' })).toBeNull();
    // 标题下限与后端 2..100 一致：1 字前端先拦，不发请求吃 400
    expect(buildRepairCreateBody({ ...base, title: '门' })).toBeNull();
    expect(buildRepairCreateBody({ ...base, faultType: '' })).toBeNull();
    expect(buildRepairCreateBody({ ...base, priority: '' })).toBeNull();
    expect(
      buildRepairCreateBody({ ...base, title: 'x'.repeat(REPAIR_TITLE_MAX_LENGTH + 1) })
    ).toBeNull();
    expect(
      buildRepairCreateBody({ ...base, remark: 'x'.repeat(REPAIR_REMARK_MAX_LENGTH + 1) })
    ).toBeNull();
  });

  it('组织收窄与深链分类：区分不在当前组织 / 不在可见列表', () => {
    const all = [
      { deviceId: 'D1', merchantId: 'M1' },
      { deviceId: 'D2', merchantId: 'M2' },
      { deviceId: 'D3' }
    ];
    expect(filterRepairDevicesByOrg(all, '').map((d) => d.deviceId)).toEqual(['D1', 'D2', 'D3']);
    expect(filterRepairDevicesByOrg(all, 'M1').map((d) => d.deviceId)).toEqual(['D1']);
    const visible = filterRepairDevicesByOrg(all, 'M1');
    expect(classifyRepairDeepLinkDevice(all, visible, '')).toBe('none');
    expect(classifyRepairDeepLinkDevice(all, visible, 'd1')).toBe('ok');
    expect(classifyRepairDeepLinkDevice(all, visible, 'D2')).toBe('outside-org');
    expect(classifyRepairDeepLinkDevice(all, visible, 'D9')).toBe('not-visible');
  });

  it('默认柜优先级：深链 > 手选 > 常驻 > 第一台，缺失逐级回落', () => {
    const devices = [{ deviceId: 'D1' }, { deviceId: 'D2' }, { deviceId: 'D3' }];
    expect(
      pickRepairDeviceIndex(devices, {
        deepLinkDeviceId: 'D3',
        manualDeviceId: 'D2',
        preferredDeviceId: 'D1'
      })
    ).toBe(2);
    expect(pickRepairDeviceIndex(devices, { deepLinkDeviceId: 'DX', manualDeviceId: 'd2' })).toBe(
      1
    );
    expect(pickRepairDeviceIndex(devices, { preferredDeviceId: 'D3' })).toBe(2);
    expect(pickRepairDeviceIndex(devices, {})).toBe(0);
    expect(pickRepairDeviceIndex([], { deepLinkDeviceId: 'D1' })).toBe(0);
  });
});
