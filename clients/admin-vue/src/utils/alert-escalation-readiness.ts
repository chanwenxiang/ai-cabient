/**
 * P0 电话升级链就绪检查（电话通道 + 值班表/超管回落）。
 *
 * 🔴 无条件检查，不看升级链总开关（ops.alert.escalation_enabled）开没开：
 * 总开关关时也要报电话通道/值班缺失，否则运营把开关打开才发现无处可打，
 * 就绪检查少报一截。此前这段在 AlertRuleView 里是一个裸块 `{ ... }`
 * （形似 else 分支、实为无条件执行），可读性差且容易被误改成 else，
 * 故抽成具名函数并用单测钉住「总开关关也查」。
 */
export function collectEscalationReadinessIssues(
  val: (key: string) => string,
  isSet: (key: string) => boolean | undefined
): string[] {
  const issues: string[] = [];
  if (!val('ops.alert.escalation_types')) {
    issues.push(
      '触发升级的告警类型白名单为空（ops.alert.escalation_types）：留空=不升级任何类型，开启升级链前须显式列出'
    );
  }
  if (!isSet('ops.alert.escalation_phone_webhook')) {
    issues.push('电话升级通道未配置（ops.alert.escalation_phone_webhook）：升级链开启后也无处可打');
  }
  let rosterUsable = false;
  try {
    const parsed = JSON.parse(val('ops.alert.oncall_roster') || '[]') as unknown;
    rosterUsable =
      Array.isArray(parsed) &&
      parsed.some(
        (e) =>
          e &&
          typeof e === 'object' &&
          /1[3-9]\d{9}|\*{4}/.test(String((e as Record<string, unknown>).phone ?? ''))
      );
  } catch {
    rosterUsable = false;
  }
  if (!rosterUsable && !isSet('ops.alert.super_admin_phone')) {
    issues.push('值班表为空/无可用值班人且超管回落手机号未填：P0 升级无人可打');
  } else if (!rosterUsable) {
    issues.push('值班表为空/无可用值班人：P0 升级只能回落超管手机号');
  }
  return issues;
}
