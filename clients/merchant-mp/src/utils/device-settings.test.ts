import { describe, expect, it } from 'vitest';
import { buildDeviceSettingsUpdate, resolveMerchantIdForDevice } from './device-settings';

describe('device-settings · M8', () => {
  it('优先柜机列表 merchantId', () => {
    expect(
      resolveMerchantIdForDevice({
        deviceId: 'D1',
        devices: [{ deviceId: 'D1', merchantId: 'M9' }],
        me: { merchants: [{ merchantId: 'M1' }] } as never
      })
    ).toBe('M9');
  });

  it('列表未命中回落 me 首商户', () => {
    expect(
      resolveMerchantIdForDevice({
        deviceId: 'D1',
        devices: [],
        me: { merchants: [{ merchantId: 'M1' }] } as never
      })
    ).toBe('M1');
  });

  it('皆无则空串', () => {
    expect(resolveMerchantIdForDevice({ deviceId: 'D1', devices: [], me: null })).toBe('');
  });
});

describe('device-settings · buildDeviceSettingsUpdate', () => {
  it('四字段 trim 后提交，含告警联系人/联系电话', () => {
    expect(
      buildDeviceSettingsUpdate({
        deviceName: ' 1号柜 ',
        opsRemark: ' 靠墙 ',
        alertContactName: ' 张三 ',
        alertContactPhone: ' 13800000000 '
      })
    ).toEqual({
      deviceName: '1号柜',
      opsRemark: '靠墙',
      alertContactName: '张三',
      alertContactPhone: '13800000000'
    });
  });

  it('清空告警联系人/联系电话恒发空串，不吞成 undefined（=不修改）', () => {
    const body = buildDeviceSettingsUpdate({
      deviceName: '1号柜',
      opsRemark: '',
      alertContactName: '  ',
      alertContactPhone: ''
    });
    expect('alertContactName' in body).toBe(true);
    expect('alertContactPhone' in body).toBe(true);
    expect(body.alertContactName).toBe('');
    expect(body.alertContactPhone).toBe('');
    expect(body.opsRemark).toBe('');
  });

  it('显示名称清空仍为 undefined（不改名）', () => {
    const body = buildDeviceSettingsUpdate({
      deviceName: '  ',
      opsRemark: 'x',
      alertContactName: '张三',
      alertContactPhone: '13800000000'
    });
    expect(body.deviceName).toBeUndefined();
  });
});
