import { describe, expect, it } from 'vitest';
import {
  approvalAssigneeText,
  isSelfSubmitted,
  isSuperAdminRoleNames,
  selfReviewConfirmText
} from '@/utils/approval-assignee';

describe('approvalAssigneeText', () => {
  it('shows concrete handler names, truncating beyond two', () => {
    expect(approvalAssigneeText(['张三'])).toBe('待张三处理');
    expect(approvalAssigneeText(['张三', '李四'])).toBe('待张三、李四处理');
    expect(approvalAssigneeText(['张三', '李四', '王五'])).toBe('待张三、李四等3人处理');
  });

  it('falls back by assignedToMe when names are missing or blank', () => {
    expect(approvalAssigneeText([], true)).toBe('待我处理');
    expect(approvalAssigneeText(undefined, false)).toBe('待他人处理');
    expect(approvalAssigneeText(['  ', null], undefined)).toBe('');
    expect(approvalAssigneeText('张三', undefined)).toBe('');
  });
});

describe('isSuperAdminRoleNames', () => {
  it('matches the 超级管理员 role name only', () => {
    expect(isSuperAdminRoleNames(['超级管理员'])).toBe(true);
    expect(isSuperAdminRoleNames(['运营', '超级管理员'])).toBe(true);
    expect(isSuperAdminRoleNames(['运营管理员'])).toBe(false);
    expect(isSuperAdminRoleNames(undefined)).toBe(false);
  });
});

describe('isSelfSubmitted', () => {
  it('trusts the backend selfSubmitted flag', () => {
    expect(isSelfSubmitted({ selfSubmitted: true }, '7')).toBe(true);
    expect(isSelfSubmitted({ approvalSelfSubmitted: true }, undefined)).toBe(true);
    expect(isSelfSubmitted({ selfSubmitted: false }, '7')).toBe(false);
  });

  it('compares submitter id fields against the current user', () => {
    expect(isSelfSubmitted({ submitterId: 7 }, '7')).toBe(true);
    expect(isSelfSubmitted({ approvalSubmitterId: '7' }, 7)).toBe(true);
    expect(isSelfSubmitted({ createdBy: 8 }, '7')).toBe(false);
    expect(isSelfSubmitted({ submitterId: 7 }, '')).toBe(false);
    expect(isSelfSubmitted(null, '7')).toBe(false);
  });
});

describe('selfReviewConfirmText', () => {
  it('states self-review and audit trail explicitly', () => {
    const text = selfReviewConfirmText(['采购单 PO-1'], true);
    expect(text).toContain('由你本人提交');
    expect(text).toContain('自审');
    expect(text).toContain('留痕');
    expect(selfReviewConfirmText(['A', 'B', 'C', 'D'], false)).toContain('其中 4 单');
  });
});
