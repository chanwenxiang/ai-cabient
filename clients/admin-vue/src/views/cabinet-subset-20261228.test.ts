import { describe, expect, it } from 'vitest';
import repairSource from './devices/RepairTicketsView.vue?raw';
import otaSource from './ota/OtaView.vue?raw';
import slaSource from './sla/SlaView.vue?raw';
import stockSource from './reports/StockHealthView.vue?raw';

/**
 * 柜机与商品子集审查回归（2026-12-28）：维修工单 / 固件版本 /
 * 服务时限监控 / 库存健康。防假空态、假计数与后端不支持的选项回潮。
 */
describe('cabinet subset review 20261228', () => {
  it('repair: transition events labelled and IN_PROGRESS can go back to OPEN', () => {
    expect(repairSource).toContain("TRANSITION: '状态流转'");
    expect(repairSource).toContain("key: 'back'");
    expect(repairSource).toContain('已完成/已取消将自动跳过');
  });

  it('ota: channel options limited to backend whitelist, progress failure is not empty', () => {
    expect(otaSource).not.toContain('value="canary"');
    expect(otaSource).not.toContain('value="internal"');
    expect(otaSource).toContain('progressLoadFailed');
    expect(otaSource).toContain('升级进度加载失败，请刷新重试');
    expect(otaSource).toContain("'按灰度'");
  });

  it('sla: load failure and stale snapshot are explicit, asOf uses local timezone', () => {
    expect(slaSource).toContain('服务时限数据加载失败，请刷新重试');
    expect(slaSource).toContain('快照已过期');
    expect(slaSource).toContain('formatDateTime(d.asOf)');
  });

  it('stock health: KPI tiles drill into dimension, pull-off confirms, expired marked', () => {
    expect(stockSource).toMatch(/dimension = 'STOCKOUT';\s*search\(\)/);
    expect(stockSource).toContain('pullOffInFlight');
    expect(stockSource).toContain('已过期');
    expect(stockSource).toContain("auth.hasPerm('ops:replenishment:edit')");
  });
});
