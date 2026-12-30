import { describe, expect, it } from 'vitest';
import { deviceNotificationTarget } from './notification-nav';

describe('deviceNotificationTarget · DEVICE/ALERT 通知落柜机详情当前记录', () => {
  it('DEVICE + bizId：直达该柜详情（id 入参，bizId 即 deviceId）', () => {
    expect(deviceNotificationTarget('DEVICE', 'CAB-001')).toEqual({
      kind: 'device-detail',
      deviceId: 'CAB-001',
      url: '/pages/device-detail/device-detail?id=CAB-001'
    });
  });

  it('ALERT 同口径；类型大小写与 bizId 空白归一', () => {
    expect(deviceNotificationTarget('alert', ' CAB-002 ')).toEqual({
      kind: 'device-detail',
      deviceId: 'CAB-002',
      url: '/pages/device-detail/device-detail?id=CAB-002'
    });
  });

  it('bizId 含特殊字符时编码，不拼坏 query', () => {
    expect(deviceNotificationTarget('DEVICE', 'CAB 1&x=2').kind).toBe('device-detail');
    const target = deviceNotificationTarget('DEVICE', 'CAB 1&x=2');
    if (target.kind === 'device-detail') {
      expect(target.url).toBe('/pages/device-detail/device-detail?id=CAB%201%26x%3D2');
    }
  });

  it('无 bizId（存量通知）：进待办清筛选，不拿空键冒充定位', () => {
    expect(deviceNotificationTarget('DEVICE', '')).toEqual({ kind: 'alerts' });
    expect(deviceNotificationTarget('DEVICE', null)).toEqual({ kind: 'alerts' });
    expect(deviceNotificationTarget('ALERT', '   ')).toEqual({ kind: 'alerts' });
    expect(deviceNotificationTarget('DEVICE', undefined)).toEqual({ kind: 'alerts' });
  });

  it('非 DEVICE/ALERT 类型不走柜机详情（各自 navigator 处理）', () => {
    expect(deviceNotificationTarget('FEEDBACK', '123')).toEqual({ kind: 'alerts' });
    expect(deviceNotificationTarget('WALLET', 'W1')).toEqual({ kind: 'alerts' });
    expect(deviceNotificationTarget('', 'CAB-001')).toEqual({ kind: 'alerts' });
    expect(deviceNotificationTarget(null, 'CAB-001')).toEqual({ kind: 'alerts' });
  });
});
