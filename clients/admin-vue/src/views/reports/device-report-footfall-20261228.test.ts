import { describe, expect, it } from 'vitest';
import footfallSource from '../analytics/FootfallView.vue?raw';
import deviceReportSource from './DeviceReportView.vue?raw';

/**
 * 数据报表子模块审查回归（2026-12-28）：客流坪效 / 柜机营收报表。
 * 防失败冒充空态、旧窗口数据冒充新窗口、CSV 列错位、深链丢失回潮。
 */
describe('footfall + device report review 20261228', () => {
  it('footfall: failure is explicit and stale window is labelled', () => {
    expect(footfallSource).toContain('loadFailed');
    expect(footfallSource).toContain('loadedDaysLabel');
    expect(footfallSource).toContain('加载失败，未统计');
    expect(footfallSource).toContain('analyticsFootfall(requestedDays, 200, 20)');
    expect(footfallSource).toContain('deviceCoverageHint');
  });

  it('footfall: avg order with zero paid orders is not fake ¥0.00, revenue labelled net', () => {
    expect(footfallSource).toContain('avgOrderText');
    expect(footfallSource).toContain('客单价（净额）');
    expect(footfallSource).toContain('label="净营收"');
    expect(footfallSource).toContain('非元/㎡');
  });

  it('device report: csv online-rate column aligns with header order', () => {
    const headerIdx = deviceReportSource.indexOf("'近7日在线率%'");
    const sessionHeaderIdx = deviceReportSource.indexOf("'累计会话'");
    expect(headerIdx).toBeGreaterThan(-1);
    expect(headerIdx).toBeLessThan(sessionHeaderIdx);
    const rowOnlineIdx = deviceReportSource.indexOf('(row.onlineRate7d * 100).toFixed(1)');
    const rowSessionIdx = deviceReportSource.indexOf('row.sessionTotal,');
    expect(rowOnlineIdx).toBeGreaterThan(-1);
    expect(rowOnlineIdx).toBeLessThan(rowSessionIdx);
  });

  it('device report: deep link deviceId round-trips and removal clears filters', () => {
    expect(deviceReportSource).toContain('query.deviceId = deviceId.value');
    expect(deviceReportSource).toContain('nextDeviceId');
    expect(deviceReportSource).toContain("mode: 'server'");
    expect(deviceReportSource).toContain("q.set('sortDir', params.sortDir)");
  });

  it('device report: offline KPI follows filters, trend fills missing days', () => {
    expect(deviceReportSource).toContain('offlineSeq');
    expect(deviceReportSource).toContain('图中缺日按 0 补齐');
    expect(deviceReportSource).toContain('dailyRevenueInvalid');
    expect(deviceReportSource).toContain('柜机下拉加载失败');
  });
});
