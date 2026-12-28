import { describe, expect, it } from 'vitest';
import {
  FEEDBACK_REPLY_DIALOG_WARNING,
  FEEDBACK_REPLY_VISIBILITY_TIP,
  canDeleteFeedback,
  canReplyFeedback,
  feedbackEmptyHint,
  feedbackEmptyText,
  feedbackRatingDisplay,
  feedbackReplyConfirmText,
  feedbackStatusLabel,
  feedbackTypeLabel,
  isAppendReply,
  isFeedbackOverdueApplicable,
  maskFeedbackContact
} from '@/utils/feedback-support';

/**
 * 回复可见性口径钉测：后端 reply 落用户可见字段 + 站内通知全文，
 * 消费者「我的反馈」直接渲染 ⇒ 文案不得再称「运营备注 / 不推送用户」。
 */
describe('feedback reply visibility copy', () => {
  it('tip and dialog warning state user-visible + in-app notice, no internal-note claim', () => {
    for (const text of [FEEDBACK_REPLY_VISIBILITY_TIP, FEEDBACK_REPLY_DIALOG_WARNING]) {
      expect(text).toContain('我的反馈');
      expect(text).toContain('站内通知');
      expect(text).not.toContain('不推送');
      expect(text).not.toContain('仅运营备注');
    }
    expect(FEEDBACK_REPLY_VISIBILITY_TIP).toContain('请勿写进回复');
  });

  it('confirm text distinguishes first reply from append (old reply not retracted)', () => {
    expect(feedbackReplyConfirmText(false)).toContain('确认回复用户');
    const append = feedbackReplyConfirmText(true);
    expect(append).toContain('追加回复');
    expect(append).toContain('不会被撤回');
  });
});

describe('maskFeedbackContact', () => {
  it('masks phone / email / account ids, keeps already-masked values idempotent', () => {
    expect(maskFeedbackContact('13800138000')).toBe('138****8000');
    expect(maskFeedbackContact('138****8000')).toBe('138****8000');
    expect(maskFeedbackContact('zhangsan@example.com')).toBe('z****@example.com');
    expect(maskFeedbackContact('wx_user_123')).toBe('w****3');
    expect(maskFeedbackContact('abc')).toBe('****');
  });

  it('star in raw value does not bypass masking', () => {
    expect(maskFeedbackContact('13800138000*')).toBe('138****8000');
    expect(maskFeedbackContact('zhangsan*@example.com')).toBe('z****@example.com');
    expect(maskFeedbackContact('wx_user_123*')).toBe('w****3');
  });

  it('empty stays empty so caller can render 未留', () => {
    expect(maskFeedbackContact('')).toBe('');
    expect(maskFeedbackContact(null)).toBe('');
    expect(maskFeedbackContact(undefined)).toBe('');
  });
});

describe('feedback labels', () => {
  it('unknown type is not washed into 反馈, empty is 未分类', () => {
    expect(feedbackTypeLabel('投诉', 'COMPLAINT')).toBe('投诉');
    expect(feedbackTypeLabel('', 'SOME_NEW_TYPE')).toBe('未知类型');
    expect(feedbackTypeLabel('', '')).toBe('未分类');
    expect(feedbackTypeLabel(undefined, null)).toBe('未分类');
  });

  it('unknown status never renders blank', () => {
    expect(feedbackStatusLabel('待处理', 'PENDING')).toBe('待处理');
    expect(feedbackStatusLabel('', 'SOME_NEW_STATUS')).toBe('未知状态');
    expect(feedbackStatusLabel('', '')).toBe('—');
  });
});

describe('feedback empty state and rating display', () => {
  it('true-empty guides to consumer submission, filtered-empty guides to reset', () => {
    expect(feedbackEmptyText(false)).toBe('暂无用户反馈');
    expect(feedbackEmptyHint(false)).toContain('意见反馈');
    expect(feedbackEmptyHint(false)).toContain('并非加载失败');
    expect(feedbackEmptyText(true)).toContain('当前筛选');
    expect(feedbackEmptyHint(true)).toContain('重置筛选');
  });

  it('submit rating never masquerades as satisfaction', () => {
    expect(feedbackRatingDisplay({ rating: 5, satisfactionRating: null })).toEqual({
      submitText: '提交评分 5',
      satisfactionText: '满意度 未评价'
    });
    expect(feedbackRatingDisplay({ rating: 1, satisfactionRating: 4 })).toEqual({
      submitText: '提交评分 1',
      satisfactionText: '满意度 4'
    });
    expect(feedbackRatingDisplay({ rating: 9, satisfactionRating: 0 })).toEqual({
      submitText: '提交评分 无',
      satisfactionText: '满意度 未评价'
    });
  });
});

describe('feedback actions by status', () => {
  it('PENDING first reply, HANDLED append reply, WITHDRAWN/unknown no reply', () => {
    expect(canReplyFeedback('PENDING')).toBe(true);
    expect(canReplyFeedback('HANDLED')).toBe(true);
    expect(canReplyFeedback('REPLIED')).toBe(true);
    expect(canReplyFeedback('WITHDRAWN')).toBe(false);
    expect(canReplyFeedback('CLOSED')).toBe(false);
    expect(canReplyFeedback('SOME_NEW_STATUS')).toBe(false);
    expect(isAppendReply('HANDLED')).toBe(true);
    expect(isAppendReply('REPLIED')).toBe(true);
    expect(isAppendReply('PENDING')).toBe(false);
    expect(isFeedbackOverdueApplicable('')).toBe(true);
    expect(isFeedbackOverdueApplicable('PENDING')).toBe(true);
    expect(isFeedbackOverdueApplicable('HANDLED')).toBe(false);
    expect(isFeedbackOverdueApplicable('WITHDRAWN')).toBe(false);
  });

  it('physical delete only for PENDING/WITHDRAWN, not HANDLED/unknown', () => {
    expect(canDeleteFeedback('PENDING')).toBe(true);
    expect(canDeleteFeedback('WITHDRAWN')).toBe(true);
    expect(canDeleteFeedback('HANDLED')).toBe(false);
    expect(canDeleteFeedback('SOME_NEW_STATUS')).toBe(false);
    expect(canDeleteFeedback('')).toBe(false);
  });
});
