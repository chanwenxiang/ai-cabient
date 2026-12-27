import { describe, expect, it } from 'vitest';
import {
  ALERT_BUILTIN_KEYS,
  ALERT_GROUP_META_KEY,
  isAlertOwnedConfigKey
} from '@/utils/alert-config-keys';

/** 批次3：告警/参数双写合并——告警族键只归告警页，参数页排除判据钉死。 */
describe('告警配置键归属', () => {
  it('内置告警键与前缀族归告警页', () => {
    expect(isAlertOwnedConfigKey('ops.alert.feishu_webhook')).toBe(true);
    expect(isAlertOwnedConfigKey('ops.scan.door_open_minutes')).toBe(true);
    expect(isAlertOwnedConfigKey('device.offline.threshold_minutes')).toBe(true);
    expect(isAlertOwnedConfigKey('dispute.sla.hours')).toBe(true);
    expect(isAlertOwnedConfigKey(ALERT_GROUP_META_KEY)).toBe(true);
  });

  it('L-12：auto_blacklist/threshold 是登记的内置键，不只靠前缀被吞', () => {
    // 与 auto_cancel_hours 同属自动处置配套键，须在告警页有分组+中文名维护
    expect(ALERT_BUILTIN_KEYS.has('order.unpaid.auto_blacklist')).toBe(true);
    expect(ALERT_BUILTIN_KEYS.has('device.offline.threshold_minutes')).toBe(true);
    expect(isAlertOwnedConfigKey('order.unpaid.auto_blacklist')).toBe(true);
  });

  it('普通参数键不归告警页（参数页照常维护）', () => {
    expect(isAlertOwnedConfigKey('replenishment.check_in.max_distance_m')).toBe(false);
    expect(isAlertOwnedConfigKey('merchant.withdraw.fee_bps')).toBe(false);
    expect(isAlertOwnedConfigKey('')).toBe(false);
    expect(isAlertOwnedConfigKey(null)).toBe(false);
    expect(isAlertOwnedConfigKey(undefined)).toBe(false);
  });
});
