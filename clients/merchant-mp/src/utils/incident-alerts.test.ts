import { describe, expect, it } from 'vitest';
import {
  incidentAlertTypeLabel,
  incidentKey,
  isUnackedIncident,
  unackedIncidents
} from './incident-alerts';

describe('incident-alerts · 第六轮收口', () => {
  it('只展示未确认：ACKED / 已 ackedAt / 缺键不进待确认', () => {
    const rows = [
      { deviceId: 'd1', alertType: 'DEVICE_OFFLINE', status: 'PENDING' },
      { deviceId: 'd2', alertType: 'SALES_LOCKED', status: 'SENT' },
      {
        deviceId: 'd3',
        alertType: 'DEVICE_OFFLINE',
        status: 'ACKED',
        ackedAt: '2026-12-24T00:00:00Z'
      },
      {
        deviceId: 'd4',
        alertType: 'DEVICE_OFFLINE',
        status: 'SENT',
        ackedAt: '2026-12-24T00:00:00Z'
      },
      { deviceId: '', alertType: 'DEVICE_OFFLINE', status: 'PENDING' }
    ];
    expect(unackedIncidents(rows).map((r) => r.deviceId)).toEqual(['d1', 'd2']);
    expect(isUnackedIncident(null)).toBe(false);
  });

  it('类型标签与 key', () => {
    expect(incidentAlertTypeLabel('DEVICE_OFFLINE')).toBe('柜机离线');
    expect(incidentAlertTypeLabel('SALES_LOCKED')).toBe('柜机停售');
    expect(incidentAlertTypeLabel('OTHER')).toBe('柜机告警');
    expect(incidentKey({ deviceId: 'd1', alertType: 'DEVICE_OFFLINE' })).toBe('d1:DEVICE_OFFLINE');
  });
});
