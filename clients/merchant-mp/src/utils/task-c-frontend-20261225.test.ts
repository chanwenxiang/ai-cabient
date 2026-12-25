import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-25 任务C前端跟进（商户端 P1）回归钉：
 * 经营构成图不提供无字段支撑的恒 0「订单」指标；告警柜名靠设备列表配对，映射不到明示编号。
 */
const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const business = read('../pages/business/business.vue');
const alerts = read('../pages/alerts/alerts.vue');
const incident = read('../components/IncidentAlertAckSection.vue');

describe('任务C 商户端 P1', () => {
  it('经营分析构成图过滤无 orderCount 字段的订单指标', () => {
    expect(business).toContain("SALES_CHART_METRICS.filter((m) => m.value !== 'orders')");
  });
  it('待办告警柜名映射不到时明示编号', () => {
    expect(alerts).toContain('`编号 ${deviceId}`');
    expect(alerts).not.toContain('nameMap[d.deviceId] = d.deviceName || d.deviceId');
  });
  it('离线/停售告警确认区带柜名映射', () => {
    expect(incident).toContain('deviceLabel(a.deviceId)');
    expect(incident).toContain('merchantApi.devices()');
    expect(incident).toContain('柜机编号 ${deviceId}');
    expect(incident).not.toContain('柜机 {{ a.deviceId }}');
  });
});
