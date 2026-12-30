/**
 * 意见反馈草稿（2026-12-27 P2）：按账号落盘 + 幂等键同草稿复用。
 * 换账号读不到上一账号草稿；未登录（无 userId）不落盘，避免草稿串号。
 * 提交失败重试复用同一 idempotencyKey；内容改动后指纹变化则轮换新键，
 * 防止后端按旧键返回旧反馈、吞掉新内容。
 */
export interface FeedbackDraft {
  feedbackType: string;
  content: string;
  contactInfo: string;
  deviceId: string;
  idempotencyKey: string;
  /** 上次实际提交的载荷指纹；与当前不一致说明改过内容，须轮换幂等键 */
  attemptedFingerprint?: string;
  updatedAt: number;
}

export function feedbackDraftKey(userId: string): string {
  const uid = String(userId || '').trim();
  return uid ? `consumer_feedback_draft_v1:${uid}` : '';
}

export function feedbackFingerprint(d: {
  feedbackType: string;
  content: string;
  contactInfo: string;
  deviceId: string;
}): string {
  return [
    d.feedbackType,
    d.content.trim(),
    d.contactInfo.trim(),
    d.deviceId.trim().toUpperCase()
  ].join('|');
}

export function parseFeedbackDraft(raw: unknown): FeedbackDraft | null {
  let obj: unknown = raw;
  if (typeof raw === 'string') {
    if (!raw) return null;
    try {
      obj = JSON.parse(raw);
    } catch {
      return null;
    }
  }
  if (!obj || typeof obj !== 'object') return null;
  const o = obj as Record<string, unknown>;
  const idempotencyKey = String(o.idempotencyKey || '').trim();
  if (!idempotencyKey) return null;
  return {
    feedbackType: String(o.feedbackType || 'SUGGESTION'),
    content: String(o.content || ''),
    contactInfo: String(o.contactInfo || ''),
    deviceId: String(o.deviceId || ''),
    idempotencyKey,
    attemptedFingerprint:
      typeof o.attemptedFingerprint === 'string' ? o.attemptedFingerprint : undefined,
    updatedAt: Number(o.updatedAt) || 0
  };
}

/** 同草稿同内容复用键；改过内容（指纹变）轮换。newKey 由调用方注入便于单测。 */
export function resolveFeedbackIdempotencyKey(
  draft: FeedbackDraft,
  fingerprint: string,
  newKey: () => string
): string {
  if (draft.attemptedFingerprint && draft.attemptedFingerprint !== fingerprint) return newKey();
  return draft.idempotencyKey;
}

/** 反馈追问入口：仅已回复/已处理可追问，提交后回待处理重新排队。 */
export function canFollowUpFeedback(status?: string | null): boolean {
  const s = String(status || '').toUpperCase();
  return s === 'HANDLED' || s === 'REPLIED';
}
