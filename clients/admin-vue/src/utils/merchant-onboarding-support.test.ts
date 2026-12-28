import { describe, expect, it } from 'vitest';
import { onboardingEmptyHint, onboardingEmptyText } from '@/utils/merchant-onboarding-support';

describe('onboarding empty state', () => {
  it('true-empty states create entry, merchant-first and registry-only', () => {
    const input = { highlight: false, hasFilters: false, canEdit: true };
    expect(onboardingEmptyText(input)).toBe('暂无进件记录');
    const hint = onboardingEmptyHint(input);
    expect(hint).toContain('新建进件');
    expect(hint).toContain('商户须先在「商户与分账」创建');
    expect(hint).toContain('仅登记');
    expect(hint).toContain('不代表渠道已开通');
  });

  it('no edit permission does not promise a create entry', () => {
    const hint = onboardingEmptyHint({ highlight: false, hasFilters: false, canEdit: false });
    expect(hint).toContain('需进件编辑权限');
    expect(hint).not.toContain('点「新建进件」');
  });

  it('filtered and highlight empties name scope filtering', () => {
    expect(onboardingEmptyText({ highlight: false, hasFilters: true, canEdit: true })).toContain(
      '当前筛选'
    );
    expect(onboardingEmptyHint({ highlight: false, hasFilters: true, canEdit: true })).toContain(
      '数据范围'
    );
    expect(onboardingEmptyText({ highlight: true, hasFilters: false, canEdit: true })).toContain(
      '未找到'
    );
    expect(onboardingEmptyHint({ highlight: true, hasFilters: false, canEdit: true })).toContain(
      '不在您的数据范围内'
    );
  });
});
