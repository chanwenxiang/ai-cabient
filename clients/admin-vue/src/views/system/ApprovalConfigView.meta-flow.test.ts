import { describe, expect, it } from 'vitest';
import source from './ApprovalConfigView.vue?raw';

/**
 * M-11：元数据弹窗点「编辑流程图」不得丢弃未保存的元数据修改。
 * 旧写法 openFlowEdit(editingRow.value) 用打开弹窗时的旧快照初始化流程图表单，
 * 改过的名称/启用/禁自审/备注被静默丢弃，保存流程图时还把旧 noSelfApproval 写回。
 */
describe('ApprovalConfigView meta → flow handoff (M-11)', () => {
  it('merges current metaForm values into the flow form', () => {
    expect(source).toContain('defName: metaForm.defName');
    expect(source).toContain('enabled: metaForm.enabled');
    expect(source).toContain('noSelfApproval: metaForm.noSelfApproval');
    expect(source).toContain('remark: metaForm.remark');
  });

  it('does not initialise the flow form from the stale editingRow snapshot alone', () => {
    expect(source).not.toContain('openFlowEdit(editingRow.value)');
  });
});

describe('ApprovalConfigView assignee hit preview and in-flight guard', () => {
  it('previews assignee hits and blocks zero-hit save', () => {
    expect(source).toContain('approvalsPreviewAssignees');
    expect(source).toContain('命中 0 人');
  });

  it('warns about in-flight instances before saving', () => {
    expect(source).toContain('pendingInstanceCount');
    expect(source).toContain('confirmInFlight');
  });

  it('hides manual start for disabled definitions and surfaces preview failure', () => {
    expect(source).toContain('row.enabled && !MANUAL_START_FORBIDDEN_BIZ_TYPES.has(row.bizType)');
    expect(source).toContain('命中预览失败');
  });

  it('round-trips amount thresholds instead of dropping them', () => {
    expect(source).toContain('minAmountCents: n.minAmountCents');
    expect(source).toContain('maxAmountCents: n.maxAmountCents');
    expect(source).toContain('confirmRemoveThresholdNode');
  });
});
