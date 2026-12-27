/**
 * 告警配置键归属单源（批次3 去重，2026-12-26）。
 *
 * 此前「告警规则」页与「参数配置」页都拉 system_config 全表、都能写同一批告警键
 * （双入口双写：标签/分组/校验不一致，改一处另一处看似没改）。合并口径：
 * 告警族键只在告警规则页维护（有分组、中文名、渠道试发），参数配置页排除该族
 * 并指路；后端仍是同一 system_config 写路径（审计/双人复核不变）。
 * 两页共用本判据，禁止各自维护前缀清单。
 */

/** 告警页内置分组键（与 AlertRuleView BUILTIN_GROUPS 同步，新增告警键先登记此处）。 */
export const ALERT_BUILTIN_KEYS: ReadonlySet<string> = new Set([
  'device.offline.threshold_minutes',
  'device.offline.auto_sales_lock_minutes',
  'device.offline.manual_unlock_grace_minutes',
  'device.offline.auto_unlock_enabled',
  'device.offline.auto_unlock_stable_minutes',
  'dispute.sla.hours',
  'dispute.sla.reminder_hours',
  'dispute.sla.webhook',
  'ops.alert.feishu_webhook',
  'ops.alert.feishu_sign_secret',
  'ops.alert.dingtalk_webhook',
  'ops.alert.wecom_webhook',
  'ops.alert.webhook',
  'ops.alert.email.enabled',
  'ops.alert.email.smtp_host',
  'ops.alert.email.smtp_port',
  'ops.alert.email.username',
  'ops.alert.email.password',
  'ops.alert.email.to',
  'ops.alert.escalation_enabled',
  'ops.alert.escalation_types',
  'ops.alert.oncall_roster',
  'ops.alert.super_admin_phone',
  'ops.alert.escalation_phone_webhook',
  'ops.alert.escalation_sms_webhook',
  'ops.alert.escalation_sms_aliyun_template',
  'ops.scan.door_open_minutes',
  'ops.scan.recognition_stuck_minutes',
  'ops.scan.settlement_stuck_minutes',
  'order.unpaid.auto_cancel_hours',
  // L-12：超时关单时是否自动拉黑，与 auto_cancel_hours 是同一自动处置的配套键；
  // 此前仅靠 order.unpaid. 前缀被吞进告警页、无分组无中文名。登记为内置键
  // 后在告警页「自动处置」组维护，不与配套键拆到参数页。
  'order.unpaid.auto_blacklist',
  'recharge.pending.auto_cancel_minutes'
]);

/** 告警分组元数据键（只由告警页读写，参数页不得展示/导入）。 */
export const ALERT_GROUP_META_KEY = 'ops.alert.rule_groups_json';

const ALERT_KEY_PREFIXES = [
  'ops.alert.',
  'ops.scan.',
  'device.offline.',
  'device.temp.',
  'dispute.sla.',
  'order.unpaid.',
  'recharge.pending.'
] as const;

/** 该键是否归告警规则页独占维护（参数配置页排除、CSV 导入拒绝）。 */
export function isAlertOwnedConfigKey(key: string | null | undefined): boolean {
  const k = String(key ?? '').trim();
  if (!k) return false;
  if (k === ALERT_GROUP_META_KEY) return true;
  if (ALERT_BUILTIN_KEYS.has(k)) return true;
  return ALERT_KEY_PREFIXES.some((p) => k.startsWith(p));
}
