import { describe, expect, it } from 'vitest';
import {
  buildDisputeReplyPayload,
  DISPUTE_REPLY_MAX_LENGTH,
  DISPUTE_REPLY_TEMPLATES,
  extractApproval,
  feedbackCategoryLabel,
  normalizeEvidence,
  normalizeMessages,
  normalizeRelated,
  priorityMeta,
  slaState,
  validateRejectReason
} from '@/utils/dispute-support';

describe('priorityMeta', () => {
  it('maps P0-P3 and legacy values', () => {
    expect(priorityMeta('P0')?.type).toBe('danger');
    expect(priorityMeta('P1')?.label).toContain('P1');
    expect(priorityMeta('HIGH')?.type).toBe('warning');
    expect(priorityMeta('')).toBeNull();
    expect(priorityMeta(undefined)).toBeNull();
  });
});

describe('slaState', () => {
  const now = Date.parse('2026-12-24T12:00:00+08:00');
  it('overdue flag + slaDueAt in the past shows overtime duration', () => {
    const s = slaState({ overdue: true, slaDueAt: '2026-12-24T10:00:00+08:00' }, now);
    expect(s.overdue).toBe(true);
    expect(s.label).toContain('已超时');
  });
  it('future slaDueAt shows remaining and urgent under 2h', () => {
    const s = slaState({ slaDueAt: '2026-12-24T13:30:00+08:00' }, now);
    expect(s.overdue).toBe(false);
    expect(s.urgent).toBe(true);
    expect(s.label).toContain('剩');
  });
  it('falls back to legacy slaOverdue / slaHoursRemaining', () => {
    expect(slaState({ slaOverdue: true }, now).overdue).toBe(true);
    expect(slaState({ slaHoursRemaining: 5 }, now).label).toContain('剩');
    expect(slaState({}, now).label).toBe('');
  });
});

describe('feedbackCategoryLabel', () => {
  it('prefers category, falls back to feedbackType, hides enum codes', () => {
    expect(feedbackCategoryLabel({ category: 'PAYMENT', feedbackType: 'BUG' })).toBe('支付相关');
    expect(feedbackCategoryLabel({ feedbackType: 'COMPLAINT' })).toBe('投诉');
    expect(feedbackCategoryLabel({ category: 'SOME_NEW_CODE' })).toBe('其他');
    expect(feedbackCategoryLabel({})).toBe('未分类');
  });
});

describe('extractApproval', () => {
  it('reads approvalRequired/requestId from nested error data', () => {
    const err = Object.assign(new Error('超额度'), {
      status: 409,
      data: { approvalRequired: true, requestId: 'APR-123' }
    });
    expect(extractApproval(err)).toEqual({
      approvalRequired: true,
      requestId: 'APR-123',
      actionId: 'APR-123'
    });
  });
  it('falls back to message-embedded request id', () => {
    const err = Object.assign(new Error('已转审批，审批单号：APR-9'), { status: 409 });
    expect(extractApproval(err).requestId).toBe('APR-9');
  });
  it('reads backend CsMoneyGuard 409 actionId from message', () => {
    // 后端真实文案：字段名 actionId、只写进消息（此前前端认 requestId 永不触发待批提示）
    const err = Object.assign(
      new Error('该动钱操作需审批（单笔超额度），已提交审批单 actionId=42，批准后请以相同参数重试'),
      { status: 409 }
    );
    expect(extractApproval(err)).toEqual({
      approvalRequired: true,
      requestId: '42',
      actionId: '42'
    });
  });
  it('reads actionId field from nested error data', () => {
    const err = Object.assign(new Error('需审批'), { status: 409, data: { actionId: 7 } });
    expect(extractApproval(err).actionId).toBe('7');
    expect(extractApproval(err).approvalRequired).toBe(true);
  });
  it('plain errors are not approval', () => {
    expect(extractApproval(new Error('boom')).approvalRequired).toBe(false);
  });
});

describe('normalizeEvidence / normalizeRelated / normalizeMessages', () => {
  it('normalizes evidence contract and drops empty urls', () => {
    const ev = normalizeEvidence({
      images: [{ url: 'a.jpg', kind: 'USER' }, { url: '' }],
      videoUrl: 'v.mp4',
      recognitionImages: ['r.jpg'],
      timeline: [{ at: '2026-12-24T10:00:00+08:00', label: '开门' }],
      payments: [{ at: 't', type: 'WECHAT', amountCents: 350, status: 'PAID' }]
    });
    expect(ev.images).toHaveLength(1);
    expect(ev.recognitionImages[0].url).toBe('r.jpg');
    expect(ev.payments[0].amountCents).toBe(350);
    expect(normalizeEvidence(null).images).toEqual([]);
  });
  it('related counts fall back to list lengths', () => {
    const rel = normalizeRelated({
      sameUser: [{ ticketId: '1', reason: 'x' }],
      sameDevice: [],
      sameSku: [],
      counts: {},
      badCabinetSuspect: true
    });
    expect(rel.counts.sameUser).toBe(1);
    expect(rel.badCabinetSuspect).toBe(true);
  });
  it('merchant messages render from string, array and single-field shapes', () => {
    expect(normalizeMessages('商户留言')[0].roleLabel).toBe('商户');
    expect(normalizeMessages([{ role: 'MERCHANT', content: 'hi' }])[0].content).toBe('hi');
    expect(normalizeMessages({ merchantMessage: '单字段' })[0].content).toBe('单字段');
    expect(normalizeMessages(undefined, [])).toEqual([]);
  });
});

describe('reply templates & reject reason', () => {
  it('has 4-6 prefill templates', () => {
    expect(DISPUTE_REPLY_TEMPLATES.length).toBeGreaterThanOrEqual(4);
    expect(DISPUTE_REPLY_TEMPLATES.length).toBeLessThanOrEqual(6);
  });
  it('话术预填发送 payload 字段是 body 不是 content（后端 ReplyRequest.body）', () => {
    for (const tpl of DISPUTE_REPLY_TEMPLATES) {
      const payload = buildDisputeReplyPayload(tpl.content);
      expect(payload.body).toBe(tpl.content.trim());
      expect(payload.body.length).toBeGreaterThan(0);
      expect(payload).not.toHaveProperty('content');
      expect(tpl.content.length).toBeLessThanOrEqual(DISPUTE_REPLY_MAX_LENGTH);
    }
    expect(buildDisputeReplyPayload('  您好  ')).toEqual({ body: '您好' });
    expect(DISPUTE_REPLY_MAX_LENGTH).toBe(1024);
  });
  it('KEEP requires a reason, other resolutions do not', () => {
    expect(validateRejectReason('KEEP', '  ').ok).toBe(false);
    expect(validateRejectReason('KEEP', '无误').ok).toBe(false);
    expect(validateRejectReason('KEEP', '录像核实无误').ok).toBe(true);
    expect(validateRejectReason('WAIVE', '').ok).toBe(true);
  });
  it('resolved/closed tickets do not show SLA overtime', () => {
    const now = Date.parse('2026-12-24T12:00:00+08:00');
    expect(slaState({ status: 'RESOLVED', slaDueAt: '2026-12-24T10:00:00+08:00' }, now).label).toBe(
      ''
    );
    expect(slaState({ status: 'OPEN', slaDueAt: '2026-12-24T10:00:00+08:00' }, now).overdue).toBe(
      true
    );
  });
  it('normalizes backend EvidenceView/RelatedView real field names', () => {
    const ev = normalizeEvidence({
      evidenceImages: [{ url: 'a.jpg' }],
      videoPreviewUrls: ['v.mp4'],
      timeline: [{ event: 'DOOR_OPENED', at: 't1' }],
      paymentOperations: [
        { operationType: 'CHARGE', amountCents: 350, status: 'PAID', createdAt: 't2' }
      ]
    });
    expect(ev.videoUrl).toBe('v.mp4');
    expect(ev.timeline[0].label).toBe('开门');
    expect(ev.payments[0]).toMatchObject({ type: 'CHARGE', amountCents: 350, at: 't2' });
    const rel = normalizeRelated({
      disputesByUser: [
        { ticket_id: '9', category: 'RECOGNITION', status: 'OPEN', created_at: 't' }
      ],
      disputesByDevice: [],
      disputesBySku: [],
      sameUserDisputeCount30d: 3,
      sameDeviceDisputeCount30d: 0,
      sameSkuDisputeCount30d: 0
    });
    expect(rel.sameUser[0].id).toBe('9');
    expect(rel.counts.sameUser).toBe(3);
    expect(normalizeMessages([{ authorType: 'PLATFORM', body: 'hi' }])[0].roleLabel).toBe(
      '平台客服'
    );
  });
});
