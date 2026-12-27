import { describe, expect, it } from 'vitest';
import {
  feedbackDraftKey,
  feedbackFingerprint,
  parseFeedbackDraft,
  resolveFeedbackIdempotencyKey
} from './feedback-draft';

describe('feedback-draft', () => {
  it('草稿键按账号，未登录为空', () => {
    expect(feedbackDraftKey('7')).toBe('consumer_feedback_draft_v1:7');
    expect(feedbackDraftKey('')).toBe('');
  });
  it('解析草稿，坏数据/缺幂等键返回 null', () => {
    expect(parseFeedbackDraft('not-json')).toBeNull();
    expect(parseFeedbackDraft(JSON.stringify({ content: 'x' }))).toBeNull();
    const d = parseFeedbackDraft(
      JSON.stringify({ content: 'hi', idempotencyKey: 'fb-1', feedbackType: 'BUG' })
    );
    expect(d?.idempotencyKey).toBe('fb-1');
    expect(d?.content).toBe('hi');
  });
  it('同草稿同内容复用幂等键，改内容轮换', () => {
    const draft = {
      feedbackType: 'BUG',
      content: 'a',
      contactInfo: '',
      deviceId: '',
      idempotencyKey: 'fb-1',
      attemptedFingerprint: feedbackFingerprint({
        feedbackType: 'BUG',
        content: 'a',
        contactInfo: '',
        deviceId: ''
      }),
      updatedAt: 1
    };
    expect(resolveFeedbackIdempotencyKey(draft, draft.attemptedFingerprint, () => 'fb-2')).toBe(
      'fb-1'
    );
    expect(resolveFeedbackIdempotencyKey(draft, 'changed', () => 'fb-2')).toBe('fb-2');
  });
});
