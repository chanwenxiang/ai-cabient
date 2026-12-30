import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import {
  assessBatchPricing,
  commandBlockedWhileBusy,
  deviceBusyReason,
  draftVersionConflict,
  ordersExportDeviceGate,
  ordersExportScopeText,
  reconcileDeviceFilter,
  resolveDraftBaseline,
  shouldBlockDuplicateCommand
} from './merchant-p1-guards';

/** 2026-12-27 商户小程序 P1：定价批量/草稿、设备指令、订单筛选与导出。 */
const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const pricing = read('../pages/pricing/pricing.vue');
const deviceDetail = read('../pages/device-detail/device-detail.vue');
const orders = read('../pages/orders/orders.vue');
const endpoints = read('../api/endpoints.ts');
const merchantApi = read('./merchant-api.ts');

describe('P1 批量定价评估', () => {
  const rows = [
    { overridePriceCents: 500, unitCostCents: 300 },
    { overridePriceCents: null, unitCostCents: 800 },
    { overridePriceCents: 900, unitCostCents: null }
  ];

  it('空价=批量取消覆盖：强确认明示总条数与真正被取消条数', () => {
    const a = assessBatchPricing(null, rows);
    expect(a.needsConfirm).toBe(true);
    expect(a.clearOverrideCount).toBe(2);
    expect(a.confirmContent).toContain('已选 3 条');
    expect(a.confirmContent).toContain('2 条当前有覆盖价会被取消');
    expect(a.confirmContent).toContain('恢复基准价');
  });

  it('0 元价拦截，不走确认放行', () => {
    const a = assessBatchPricing(0, rows);
    expect(a.zeroBlocked).toBe(true);
    expect(a.needsConfirm).toBe(false);
  });

  it('低于成本强确认明示亏本/成本未录条数；等于成本不算低于', () => {
    const a = assessBatchPricing(500, rows);
    expect(a.belowCostCount).toBe(1);
    expect(a.unknownCostCount).toBe(1);
    expect(a.needsConfirm).toBe(true);
    expect(a.confirmContent).toContain('1 条统一价低于每支成本');
    expect(assessBatchPricing(800, rows).belowCostCount).toBe(0);
    expect(assessBatchPricing(900, rows).needsConfirm).toBe(false);
  });
});

describe('P1 定价草稿基线版本', () => {
  it('保留草稿沿用产生时基线，不被新版本覆盖', () => {
    expect(
      resolveDraftBaseline({
        preserved: true,
        previousBaseVersion: 3,
        previousVersion: 5,
        currentVersion: 7
      })
    ).toBe(3);
    expect(draftVersionConflict(3, 7)).toBe(true);
  });

  it('无基线记录时回落旧行版本；非保留草稿基线为当前版本且无冲突', () => {
    expect(resolveDraftBaseline({ preserved: true, previousVersion: 5, currentVersion: 7 })).toBe(
      5
    );
    expect(
      resolveDraftBaseline({ preserved: false, previousBaseVersion: 3, currentVersion: 7 })
    ).toBe(7);
    expect(draftVersionConflict(7, 7)).toBe(false);
    expect(draftVersionConflict(undefined, 7)).toBe(false);
  });
});

describe('P1 设备指令忙碌与防重复', () => {
  it('购物/开门/补货/未知会话态均忙碌，终态与空闲放行', () => {
    expect(deviceBusyReason('SHOPPING', false)).toContain('购物中');
    expect(deviceBusyReason('OPENING', false)).toContain('开门中');
    expect(deviceBusyReason('', true)).toBe('补货中');
    expect(deviceBusyReason('PAYING', false)).toBe('有进行中会话');
    expect(deviceBusyReason('', false)).toBe('');
    expect(deviceBusyReason('CLOSED', false)).toBe('');
    expect(deviceBusyReason(null, null)).toBe('');
  });

  it('忙碌时禁止停售/重启，恢复售卖放行', () => {
    expect(commandBlockedWhileBusy('LOCK', '补货中')).toBe(true);
    expect(commandBlockedWhileBusy('REBOOT', '消费者购物中（门已开）')).toBe(true);
    expect(commandBlockedWhileBusy('UNLOCK', '补货中')).toBe(false);
    expect(commandBlockedWhileBusy('REBOOT', '')).toBe(false);
  });

  it('同指令冷却窗内防重复，窗外/异指令放行', () => {
    const last = { command: 'REBOOT', at: 1_000 };
    expect(shouldBlockDuplicateCommand(last, 'REBOOT', 5_000)).toBe(true);
    expect(shouldBlockDuplicateCommand(last, 'REBOOT', 11_000)).toBe(false);
    expect(shouldBlockDuplicateCommand(last, 'LOCK', 5_000)).toBe(false);
    expect(shouldBlockDuplicateCommand(null, 'REBOOT', 5_000)).toBe(false);
  });
});

describe('P1 订单柜机筛选与导出口径', () => {
  it('失效柜机清筛选，有效/空筛选保留', () => {
    expect(reconcileDeviceFilter('dev-old', ['', 'dev-1'])).toEqual({
      value: '',
      cleared: true
    });
    expect(reconcileDeviceFilter('dev-1', ['', 'dev-1'])).toEqual({
      value: 'dev-1',
      cleared: false
    });
    expect(reconcileDeviceFilter('', [''])).toEqual({ value: '', cleared: false });
  });

  it('导出口径明示柜机/组织/全部且不受状态时间关键词影响', () => {
    expect(
      ordersExportScopeText({ deviceId: 'd1', deviceLabel: '1号柜', merchantId: 'm1' })
    ).toContain('所选柜机「1号柜」');
    expect(ordersExportScopeText({ merchantId: 'm1' })).toContain('当前所选组织的全部柜机');
    expect(ordersExportScopeText({})).toContain('全部柜机');
    expect(ordersExportScopeText({ merchantId: 'm1' })).toContain('不受状态、时间、关键词筛选影响');
    // 柜机+组织同时生效时口径必须同时说清，不得只报柜机
    expect(
      ordersExportScopeText({ deviceId: 'd1', deviceLabel: '1号柜', merchantId: 'm1' })
    ).toContain('限当前所选组织');
  });

  it('导出门闩：残留旧柜不在当前组织下拉时拦下，未加载下拉不误拦', () => {
    expect(ordersExportDeviceGate('dev-old', ['', 'dev-1']).ok).toBe(false);
    expect(ordersExportDeviceGate('dev-1', ['', 'dev-1']).ok).toBe(true);
    expect(ordersExportDeviceGate('', ['', 'dev-1']).ok).toBe(true);
    expect(ordersExportDeviceGate('dev-1', ['']).ok).toBe(true);
    expect(ordersExportDeviceGate('dev-1', []).ok).toBe(true);
  });
});

describe('P1 页面接线（源码契约）', () => {
  it('定价：savingKeys 按行门闩，无单槽 savingKey 残留', () => {
    expect(pricing).toContain('savingKeys');
    expect(pricing).not.toContain('savingKey.value');
    expect(pricing).not.toContain('savingKey ===');
    expect(pricing).toContain('savingKeys.value.has(key)');
  });

  it('定价：批量确认/0 元拦截/冲突放弃草稿/基线提交', () => {
    expect(pricing).toContain('assessBatchPricing(priceCents, targets)');
    expect(pricing).toContain('统一价不能为 0 元');
    expect(pricing).toContain('价格不能为 0 元');
    expect(pricing).toContain('askConfirm({');
    expect(pricing).toContain('function discardDraft');
    expect(pricing).toContain('expectedVersion: draftBaseVersion.value[key]');
    expect(pricing).toContain('草稿未提交');
  });

  it('柜详情：忙碌禁用停售/重启，门闩在确认前占住，下发前刷新复核', () => {
    expect(deviceDetail).toContain(':disabled="!!cmdBusyReason"');
    expect(deviceDetail).toContain('已禁止停售与重启');
    const sendCmd = deviceDetail.slice(deviceDetail.indexOf('async function sendCmd'));
    expect(sendCmd.indexOf('cmdBusy.value = true;')).toBeLessThan(
      sendCmd.indexOf('await askConfirm')
    );
    expect(sendCmd).toContain('commandBlockedWhileBusy(command, cmdBusyReason.value)');
    expect(sendCmd).toContain('shouldBlockDuplicateCommand(lastCmdDispatch, command');
    // 现契约无幂等键字段，不臆造
    expect(deviceDetail).not.toContain('idempotencyKey');
  });

  it('订单：options 校验清筛选明示，先校验再拉列表，导出传组织', () => {
    expect(orders).toContain('reconcileDeviceFilter(');
    expect(orders).toContain('已清除柜机筛选');
    expect(orders).toContain('await loadDevices();');
    expect(orders).toContain('exportOrgId.value || undefined');
    expect(orders).toContain('{{ exportScopeText }}');
    expect(endpoints).toContain('merchantId=${encodeURIComponent(merchantId)}');
    // 导出与列表同范围：订单列表按组织收窄 ⇒ 'org'（缺省跟随组织、显式值尊重，
    // 语义等价旧 merchantId ?? (getOrgFilter() || undefined)，显式空串=全部）；
    // 结算/分账列表恒全量 ⇒ 'all'，不得偷偷按组织收窄。
    expect(merchantApi).toContain("resolveExportMerchantId('org', merchantId, getOrgFilter())");
    expect(merchantApi).toContain("resolveExportMerchantId('all', merchantId, getOrgFilter())");
  });
});
