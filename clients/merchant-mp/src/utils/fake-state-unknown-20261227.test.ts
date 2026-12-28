import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-27 假状态/假 0 簇（商户端）回归钉：金额缺失不假 ¥0.00、
 * 设备选中按 deviceId 不串柜、结算失败整组清空不假空、停用确认+手机号脱敏。
 */
const bills = readFileSync(new URL('../pages/bills/bills.vue', import.meta.url), 'utf8');
const settlements = readFileSync(
  new URL('../pages/settlements/settlements.vue', import.meta.url),
  'utf8'
);
const team = readFileSync(new URL('../pages/team/team.vue', import.meta.url), 'utf8');

describe('账单页', () => {
  it('money() 走 fmtMoney 口径，null 不回落 ¥0.00', () => {
    expect(bills).toContain('return fmtMoney(cents);');
    expect(bills).not.toContain('fmtMoney(Number.isFinite(n) ? n : 0)');
  });
  it('设备选中存 deviceId 并在刷新后校验，不按下标串柜', () => {
    expect(bills).toContain('const selectedDeviceId = ref');
    expect(bills).toContain('findIndex((d) => d.deviceId === selectedDeviceId.value)');
    expect(bills).toContain('const deviceId = selectedDeviceId.value || undefined;');
    expect(bills).not.toContain('const deviceIndex = ref(0);');
    expect(bills).not.toContain('devices.value[deviceIndex.value - 1]');
  });
});

describe('结算对账页', () => {
  it('日汇总失败/区间变化整组清空，旧 batches/bills 不顶新区间', () => {
    expect(settlements).toContain('function clearSettlementData()');
    expect(settlements).toContain('clearSettlementData();');
    // applySettlementResponses 的 days rejected 分支走整组清空
    const rejectedBranch = settlements.slice(settlements.indexOf("daysRes.status === 'rejected'"));
    expect(rejectedBranch.slice(0, 400)).toContain('clearSettlementData()');
  });
  it('批次/月结/日汇总失败不叠加假空态', () => {
    expect(settlements).toContain('!visibleBatches.length && !batchWarn');
    expect(settlements).toContain('!bills.length && !billsWarn');
    expect(settlements).toContain('!visibleDaily.length && !loadError');
    expect(settlements).toContain('结算批次加载失败');
  });
});

describe('团队成员页', () => {
  it('停用前二次确认且确认后校验未串人', () => {
    expect(team).toContain("title: '停用该成员？'");
    expect(team).toContain("confirmText: '确认停用'");
    expect(team).toContain('manageUser.value?.userId !== userId');
  });
  it('手机号脱敏展示，不铺明文', () => {
    expect(team).toContain('maskTeamPhone(u.phoneNumber)');
    expect(team).toContain('maskTeamPhone(manageUser?.phoneNumber)');
    expect(team).not.toContain("{{ u.phoneNumber || '无手机号' }}");
    expect(team).not.toContain("{{ manageUser?.phoneNumber || '无手机号' }}");
  });
});
