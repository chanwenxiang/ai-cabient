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
  'recharge.pending.auto_cancel_minutes',
  // 异常卡告警族：此前不在告警页、散在参数页，运营调 SLA 催办/摘要找不到入口
  'ops.exception.alert.enabled',
  'ops.exception.alert.low_severity_mode',
  'ops.exception.sla.reminder_minutes',
  'ops.exception.sla.remind_interval_hours',
  'ops.exception.backlog.threshold'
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

/**
 * 配置搜索别名（2026-12-27 破窗搜索修复）。
 *
 * 背景：参数页排除告警族键后只靠「键已在库 + 说明含词」指路，键未种子/说明为空时
 * 搜 oncall_roster、超管电话等仍是 0 条空白；且参数页把「超管电话」原样带到告警页，
 * 告警页按连续子串过滤（中文名是「超管回落手机号」）同样 0 条。别名在此单源维护，
 * 参数页指路、告警页过滤、全局菜单关键词共用同一套口径，禁止各页再抄一份。
 */
export const ALERT_KEY_SEARCH_ALIASES: Readonly<Record<string, readonly string[]>> = {
  'ops.alert.super_admin_phone': [
    '超管电话',
    '超管手机号',
    '超管手机',
    '超级管理员电话',
    '超级管理员手机号',
    '值班电话',
    '值班手机号',
    '回落手机号',
    'super admin phone'
  ],
  'ops.alert.oncall_roster': ['值班表', '值班名单', '值班人员', 'oncall', 'on-call'],
  'ops.alert.escalation_enabled': ['告警升级开关'],
  'ops.alert.escalation_types': ['告警升级', '升级链', '升级类型'],
  'ops.alert.escalation_phone_webhook': ['电话升级', '电话通道', '外呼'],
  'ops.alert.escalation_sms_webhook': ['短信升级', '短信网关'],
  'ops.alert.feishu_webhook': ['飞书告警', '飞书通知'],
  'ops.alert.dingtalk_webhook': ['钉钉告警', '钉钉通知'],
  'ops.alert.wecom_webhook': ['企业微信告警', '企微告警'],
  'ops.alert.email.to': ['邮件告警收件人', '告警邮箱'],
  'device.offline.threshold_minutes': ['离线阈值', '离线判定'],
  'dispute.sla.hours': ['争议时限', '争议SLA'],
  'ops.exception.alert.enabled': ['异常卡告警开关', '异常告警'],
  'ops.exception.alert.low_severity_mode': ['低级异常摘要', '异常摘要模式'],
  'ops.exception.sla.reminder_minutes': ['异常临期提醒', '异常SLA提醒'],
  'ops.exception.sla.remind_interval_hours': ['异常催办间隔', '超时催办'],
  'ops.exception.backlog.threshold': ['异常积压阈值', '积压告警']
};

/** 搜索归一：大小写不敏感，且空格/连字符/下划线不敏感（break glass = break-glass = break_glass）。 */
export function normalizeConfigSearchQuery(query: string | null | undefined): string {
  return String(query ?? '')
    .trim()
    .toLowerCase()
    .replace(/[\s\-_]+/g, '');
}

/**
 * 某告警键是否命中搜索词：键名、中文别名或附加文本（分组/说明/中文名）任一含词。
 * 单字查询不做键名子串匹配，避免搜「o」就把整族键都指路出来。
 */
export function matchesAlertKeySearch(
  key: string,
  query: string | null | undefined,
  extraText = ''
): boolean {
  const q = normalizeConfigSearchQuery(query);
  const aliases = ALERT_KEY_SEARCH_ALIASES[key] ?? [];
  if (q.length < 2) {
    // 单个汉字（如「飞」）按别名/中文名匹配；单个拉丁字母仍不做键名子串，避免整族命中
    if (!/^[\u4e00-\u9fff]$/.test(q)) return false;
    return (
      aliases.some((a) => normalizeConfigSearchQuery(a).includes(q)) ||
      normalizeConfigSearchQuery(extraText).includes(q)
    );
  }
  if (aliases.some((a) => normalizeConfigSearchQuery(a).includes(q))) return true;
  if (normalizeConfigSearchQuery(key).includes(q)) return true;
  return normalizeConfigSearchQuery(extraText).includes(q);
}

/**
 * 搜索词指向的单个告警键（参数页指路 + 跳转带参用）：
 * - 精确别名/键名片段（如超管电话、super_admin_phone、oncall_roster）返回该键，
 *   跳转时带键名定位，不再把中文口语词原样带过去过滤成 0 条；
 * - 泛词（值班、超管、告警升级）返回 null，调用方带原词，告警页按别名展示整组相关键；
 * - 词本身就是告警族键/前缀（如 ops.alert.xxx、device.temp.）时返回原词，
 *   即使该键尚未种子入库也要指路，而不是 0 条空白。
 */
export function alertSearchTargetKey(query: string | null | undefined): string | null {
  const raw = String(query ?? '')
    .trim()
    .toLowerCase();
  const q = normalizeConfigSearchQuery(query);
  if (!q) return null;
  // 泛片段（alert/webhook/escalation…）命中整族键，不能冒充某一个键定位
  const genericFragment = [
    'alert',
    'webhook',
    'escalation',
    'phone',
    'enabled',
    'offline'
  ].includes(q);
  for (const key of ALERT_BUILTIN_KEYS) {
    const aliases = ALERT_KEY_SEARCH_ALIASES[key] ?? [];
    if (aliases.some((a) => normalizeConfigSearchQuery(a) === q)) return key;
    if (!genericFragment && q.length >= 8 && normalizeConfigSearchQuery(key).includes(q))
      return key;
  }
  if (isAlertOwnedConfigKey(raw)) return raw;
  return null;
}

/** 搜索词是否在找告警族键（参数页是否要指路告警规则页）。 */
export function isAlertKeySearchQuery(query: string | null | undefined): boolean {
  if (alertSearchTargetKey(query)) return true;
  const q = normalizeConfigSearchQuery(query);
  if (!q) return false;
  const genericWords = ['超管', '值班', '告警升级', '升级链', 'oncall'];
  if (genericWords.some((w) => q.includes(normalizeConfigSearchQuery(w)))) {
    return true;
  }
  for (const key of ALERT_BUILTIN_KEYS) {
    if (matchesAlertKeySearch(key, query)) return true;
  }
  return false;
}

/** 搜索词是否在找危险配置复核/破窗入口（入口在参数页复核卡，不在配置列表里）。 */
export function isBreakGlassSearchQuery(query: string | null | undefined): boolean {
  const q = normalizeConfigSearchQuery(query);
  if (!q) return false;
  return ['破窗', '危险配置', '双人复核', '复核', '紧急', 'breakglass', 'break'].some((w) =>
    q.includes(normalizeConfigSearchQuery(w))
  );
}
