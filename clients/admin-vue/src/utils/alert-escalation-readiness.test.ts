/**
 * 升级链就绪检查回归：总开关关时也必须查白名单/电话通道/值班
 * （原裸块的意图，防被误改成 else 分支后少报）。
 */
import { describe, expect, it } from 'vitest';
import { collectEscalationReadinessIssues } from './alert-escalation-readiness';

const TYPES = { 'ops.alert.escalation_types': 'DISPUTE_SLA_OVERDUE' };

function run(config: Record<string, string>) {
  return collectEscalationReadinessIssues(
    (k) => config[k] ?? '',
    (k) => Boolean(config[k])
  );
}

describe('collectEscalationReadinessIssues', () => {
  it('总开关关 + 白名单/通道/值班/超管号全缺：三条都报（不因开关关而跳过）', () => {
    const issues = run({ 'ops.alert.escalation_enabled': 'false' });
    expect(issues).toHaveLength(3);
    expect(issues[0]).toContain('白名单为空');
    expect(issues[1]).toContain('电话升级通道未配置');
    expect(issues[2]).toContain('无人可打');
  });

  it('通道已配 + 值班表有可用手机号 + 白名单非空：无问题', () => {
    const issues = run({
      ...TYPES,
      'ops.alert.escalation_phone_webhook': 'https://example.invalid/hook',
      'ops.alert.oncall_roster': JSON.stringify([{ name: '张三', phone: '13812341234' }])
    });
    expect(issues).toEqual([]);
  });

  it('值班表为空但超管号已填：只报回落提示', () => {
    const issues = run({
      ...TYPES,
      'ops.alert.escalation_phone_webhook': 'https://example.invalid/hook',
      'ops.alert.oncall_roster': '[]',
      'ops.alert.super_admin_phone': '138****1234'
    });
    expect(issues).toHaveLength(1);
    expect(issues[0]).toContain('只能回落超管手机号');
  });

  it('值班表 JSON 非法按不可用处理，不抛错', () => {
    const issues = run({
      ...TYPES,
      'ops.alert.escalation_phone_webhook': 'https://example.invalid/hook',
      'ops.alert.oncall_roster': 'not-json'
    });
    expect(issues).toHaveLength(1);
    expect(issues[0]).toContain('无人可打');
  });
});
