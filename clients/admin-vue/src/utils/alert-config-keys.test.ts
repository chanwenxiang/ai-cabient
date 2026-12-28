import { describe, expect, it } from 'vitest';
import {
  ALERT_BUILTIN_KEYS,
  ALERT_GROUP_META_KEY,
  alertSearchTargetKey,
  isAlertKeySearchQuery,
  isAlertOwnedConfigKey,
  isBreakGlassSearchQuery,
  matchesAlertKeySearch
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

/** 2026-12-27 破窗搜索：参数页排除告警族键后，搜键名/口语词必须指路而非 0 条空白。 */
describe('告警键搜索别名与破窗词', () => {
  it('超管电话类口语词与键名片段定位到 super_admin_phone', () => {
    for (const q of [
      'super_admin_phone',
      'ops.alert.super_admin_phone',
      'super admin phone',
      '超管电话',
      '超管手机号',
      '值班电话'
    ]) {
      expect(alertSearchTargetKey(q), q).toBe('ops.alert.super_admin_phone');
      expect(isAlertKeySearchQuery(q), q).toBe(true);
    }
  });

  it('未种子/同类告警键也指路：oncall_roster、值班表、告警族未知键', () => {
    expect(alertSearchTargetKey('oncall_roster')).toBe('ops.alert.oncall_roster');
    expect(alertSearchTargetKey('值班表')).toBe('ops.alert.oncall_roster');
    expect(alertSearchTargetKey('ops.alert.not_seeded_yet')).toBe('ops.alert.not_seeded_yet');
    expect(isAlertKeySearchQuery('feishu_webhook')).toBe(true);
  });

  it('泛词不冒充单键：值班/超管带原词看整组，单字与普通词不指路', () => {
    expect(alertSearchTargetKey('值班')).toBeNull();
    expect(alertSearchTargetKey('超管')).toBeNull();
    expect(isAlertKeySearchQuery('值班')).toBe(true);
    expect(isAlertKeySearchQuery('超管')).toBe(true);
    expect(isAlertKeySearchQuery('o')).toBe(false);
    expect(isAlertKeySearchQuery('品牌')).toBe(false);
    expect(alertSearchTargetKey('品牌')).toBeNull();
  });

  it('告警页过滤别名命中：超管电话/值班命中回落号，值班命中值班名单', () => {
    expect(matchesAlertKeySearch('ops.alert.super_admin_phone', '超管电话', '超管回落手机号')).toBe(
      true
    );
    expect(matchesAlertKeySearch('ops.alert.super_admin_phone', '值班', '超管回落手机号')).toBe(
      true
    );
    expect(matchesAlertKeySearch('ops.alert.oncall_roster', '值班', '值班人员名单')).toBe(true);
    expect(matchesAlertKeySearch('ops.alert.oncall_roster', '超管电话', '值班人员名单')).toBe(
      false
    );
  });

  it('破窗词全覆盖：破窗/危险配置/双人复核/break-glass/break glass', () => {
    for (const q of [
      '破窗',
      '危险配置',
      '双人复核',
      '复核',
      'break-glass',
      'break glass',
      'break'
    ]) {
      expect(isBreakGlassSearchQuery(q), q).toBe(true);
    }
    expect(isBreakGlassSearchQuery('品牌')).toBe(false);
    expect(isBreakGlassSearchQuery('')).toBe(false);
  });

  it('异常卡告警键归告警页且可搜', () => {
    for (const key of [
      'ops.exception.alert.enabled',
      'ops.exception.alert.low_severity_mode',
      'ops.exception.sla.reminder_minutes',
      'ops.exception.sla.remind_interval_hours',
      'ops.exception.backlog.threshold'
    ]) {
      expect(isAlertOwnedConfigKey(key), key).toBe(true);
      expect(ALERT_BUILTIN_KEYS.has(key), key).toBe(true);
    }
    expect(alertSearchTargetKey('异常积压阈值')).toBe('ops.exception.backlog.threshold');
    expect(isAlertKeySearchQuery('超时催办')).toBe(true);
  });

  it('单个汉字可按中文名搜，单个拉丁字母仍不整族命中', () => {
    expect(matchesAlertKeySearch('ops.alert.feishu_webhook', '飞', '飞书告警地址')).toBe(true);
    expect(matchesAlertKeySearch('ops.alert.feishu_webhook', '钉', '飞书告警地址')).toBe(false);
    expect(matchesAlertKeySearch('ops.alert.feishu_webhook', 'o', '飞书告警地址')).toBe(false);
  });
});
