import { describe, expect, it } from 'vitest';
import systemConfigSource from './SystemConfigView.vue?raw';
import alertRuleSource from './AlertRuleView.vue?raw';
import dictSource from './DictManageView.vue?raw';
import sessionSource from '../sessions/SessionListView.vue?raw';
import staffSource from '../growth/ReplenishmentStaffView.vue?raw';
import globalSearchSource from '@/components/GlobalSearch.vue?raw';
import alertReadinessSource from '@/utils/alert-escalation-readiness.ts?raw';

/**
 * 运营反馈五组的可发现性/假数据回归：
 * 1) 参数配置搜 ops.alert.super_admin_phone 为 0 条时必须指路告警规则页（键在 V637 已种子，
 *    告警族键按设计只在告警页维护），并带关键词跳转、告警页首查定位。
 * 2) 破窗入口超管常驻可见（无待复核单也展示步骤），按钮文案含「紧急」，搜破窗有指路。
 * 3) 开门记录识别时长无结束时刻显暂无，不假算。
 * 4) 补货员手机号脱敏、平均耗时无样本暂无/不足 1 分钟不假报 0。
 */
describe('config discoverability (super_admin_phone / break-glass)', () => {
  it('system config search hints alert-owned keys and jumps with keyword', () => {
    expect(systemConfigSource).toContain('alertKeySearchHint');
    expect(systemConfigSource).toContain('ops.alert.super_admin_phone');
    expect(systemConfigSource).toContain("name: 'alert-rules'");
    expect(alertRuleSource).toContain('route.query.keyword');
  });

  it('break-glass card is always visible to super admin with steps', () => {
    expect(systemConfigSource).toContain('pendingChangeRequests.length || auth.isSuperAdmin');
    expect(systemConfigSource).toContain('危险配置复核与破窗（紧急）');
    expect(systemConfigSource).toContain('破窗（紧急）');
    expect(systemConfigSource).toContain('breakGlassSearchHint');
    expect(systemConfigSource).toContain('onBreakGlassChangeRequest');
  });

  it('break-glass button stays super-admin + own request + no reviewer gated', () => {
    expect(systemConfigSource).toContain('String(row.requesterId) === auth.userId');
    expect(systemConfigSource).toContain('auth.isSuperAdmin &&');
    expect(systemConfigSource).toContain('reviewerWarning');
    // 普通账号搜破窗不被指到不可见的卡，明说仅超管可见
    expect(systemConfigSource).toContain('仅超级管理员可见');
    expect(systemConfigSource).toContain('scrollToBreakGlassCard');
  });

  it('alert jump carries target key, alert page alias-filters and guides empty results', () => {
    expect(systemConfigSource).toContain('alertSearchTarget.value || keyword.value.trim()');
    expect(alertRuleSource).toContain('matchesAlertKeySearch');
    expect(alertRuleSource).toContain('emptySearchHint');
    expect(alertRuleSource).toContain('openCreateForKey');
    expect(alertRuleSource).toContain('尚未配置');
    // 已在告警页时带词二次跳转也要重查
    expect(alertRuleSource).toContain('route.query.keyword');
  });

  it('global search carries keyword into config pages', () => {
    expect(globalSearchSource).toContain('searchKeywordQuery');
    expect(globalSearchSource).toContain('{ keyword: keyword.value.trim() }');
  });
});

describe('no fake durations / masked phone', () => {
  it('session recognition duration shows 暂无 without end time', () => {
    expect(sessionSource).toContain("durationMsText(row.recognitionDurationMs) || '暂无'");
  });

  it('replenishment staff masks phone and does not fake zero avg duration', () => {
    expect(staffSource).toContain('maskPhone(row.phone)');
    expect(staffSource).toContain('maskPhone(r.phone)');
    expect(staffSource).toContain('formatAvgDuration');
    expect(staffSource).not.toContain('row.phone ||');
  });
});

describe('alert readiness and no fake state (subset C)', () => {
  it('alert page summarizes escalation/channel readiness gaps', () => {
    expect(alertRuleSource).toContain('readinessIssues');
    // 2026-12-28 文案调整：「告警就绪检查：以下 N 项未就绪」改为更醒目的「告警未就绪（N 项）」
    expect(alertRuleSource).toContain('告警未就绪');
    expect(alertRuleSource).toContain('P0 告警升级链总开关未开启');
    expect(alertRuleSource).toContain('未配置（按默认）');
    // 电话通道/值班（含超管回落手机号）无条件检查，已抽到 util：告警页必须调用它，
    // 且两条文案位于 util（collectEscalationReadinessIssues）中。
    expect(alertRuleSource).toContain('collectEscalationReadinessIssues');
    expect(alertReadinessSource).toContain('超管回落手机号未填');
    expect(alertReadinessSource).toContain('电话升级通道未配置');
  });

  it('config page reset clears group and load failures are not fake-empty', () => {
    expect(systemConfigSource).toContain("groupFilter.value = ''");
    expect(systemConfigSource).toContain('pendingLoadFailed');
    expect(systemConfigSource).toContain('riskConfigLoadFailed');
    expect(systemConfigSource).toContain('本人申请，待他人复核');
  });

  it('dict page shows code/status and load failure is not fake-empty', () => {
    expect(dictSource).toContain('typesLoadFailed');
    expect(dictSource).toContain('searchNoMatch');
    expect(dictSource).toContain('已停用');
  });
});
