/**
 * 第六轮【售后客服-消费者端】共享口径：争议/反馈消息串、满意度评价、客服联系方式。
 *
 * 后端并行新增（字段命名以联调为准）：
 * - 争议消息含 sender=PLATFORM 的平台回复，另有商户 / 我的消息；
 * - 反馈回复改追加式消息列表（旧单条 reply 仍兼容）；
 * - 结案 / 已回复后可提交 rating(1-5)+comment，一次提交后只读。
 * 这里对多套字段名做归一化，页面只渲染归一化结果，避免两页各猜一套。
 */

export type SupportSenderKind = 'mine' | 'platform' | 'merchant' | 'other';

export interface SupportMessage {
  key: string;
  kind: SupportSenderKind;
  senderLabel: string;
  content: string;
  createdAt: string;
  unread: boolean;
}

export interface SatisfactionRating {
  rating: number;
  comment: string;
}

export interface SupportContact {
  phone: string;
  dial: string;
  hours: string;
}

/**
 * 争议处理时限通俗版（与后端 SLA 分档口径对齐的消费者表述；
 * 帮助中心既有「72 小时内完成审核」为最迟口径，这里补一般情形的 48 小时进展承诺）。
 */
export const DISPUTE_SLA_COPY =
  '提交后我们会尽快审核：一般 48 小时内给出处理进展，情况复杂时最迟 72 小时内完成审核。结果可在订单详情与售后详情中查看。';

type Rec = Record<string, unknown>;

function asRecord(v: unknown): Rec | null {
  return v && typeof v === 'object' && !Array.isArray(v) ? (v as Rec) : null;
}

function pickStr(obj: Rec | null, keys: string[]): string {
  if (!obj) return '';
  for (const k of keys) {
    const v = obj[k];
    if (typeof v === 'string' && v.trim()) return v.trim();
    if (typeof v === 'number' && Number.isFinite(v)) return String(v);
  }
  return '';
}

function senderKind(raw: string): SupportSenderKind {
  const s = raw.trim().toUpperCase();
  if (['CONSUMER', 'USER', 'CUSTOMER', 'ME', 'SELF', 'BUYER', 'MEMBER'].includes(s)) return 'mine';
  if (['MERCHANT', 'SELLER', 'STORE', 'SHOP', 'VENDOR'].includes(s)) return 'merchant';
  if (
    ['PLATFORM', 'SYSTEM', 'ADMIN', 'SUPPORT', 'SERVICE', 'CUSTOMER_SERVICE', 'OPERATOR'].includes(
      s
    )
  )
    return 'platform';
  return 'other';
}

function senderLabel(kind: SupportSenderKind, name: string): string {
  if (kind === 'mine') return '我';
  if (kind === 'platform') return name || '平台客服';
  if (kind === 'merchant') return name || '商户';
  return name || '服务方';
}

function messageUnread(obj: Rec): boolean {
  if (obj.unread === true || obj.hasUnread === true) return true;
  if (obj.read === false || obj.isRead === false) return true;
  const count = Number(obj.unreadCount);
  return Number.isFinite(count) && count > 0;
}

/** 把后端消息数组归一化；无内容条目丢弃，顺序保持后端追加顺序（旧→新）。 */
export function normalizeSupportMessages(raw: unknown): SupportMessage[] {
  if (!Array.isArray(raw)) return [];
  const out: SupportMessage[] = [];
  raw.forEach((item, idx) => {
    const obj = asRecord(item);
    if (!obj) return;
    const content = pickStr(obj, [
      'content',
      'body',
      'message',
      'text',
      'replyContent',
      'reply',
      'remark',
      'note'
    ]);
    if (!content) return;
    const kind = senderKind(
      pickStr(obj, ['sender', 'senderType', 'senderRole', 'role', 'from', 'authorType', 'source'])
    );
    const name = pickStr(obj, ['senderName', 'authorName', 'operatorName', 'merchantName', 'name']);
    out.push({
      key: pickStr(obj, ['id', 'messageId', 'replyId']) || `msg-${idx}`,
      kind,
      senderLabel: senderLabel(kind, name),
      content,
      createdAt: pickStr(obj, [
        'createdAt',
        'createTime',
        'sentAt',
        'repliedAt',
        'replyAt',
        'time',
        'updatedAt'
      ]),
      unread: kind !== 'mine' && messageUnread(obj)
    });
  });
  return out;
}

const MESSAGE_LIST_KEYS = [
  'messages',
  'messageList',
  'replies',
  'replyList',
  'communications',
  'communicationList'
];

/**
 * 从争议单 / 反馈单上取消息串。
 * 旧反馈只有单条 reply 字符串时合成一条平台消息，保证追加式上线前后都能看。
 */
export function extractSupportMessages(source: unknown): SupportMessage[] {
  const obj = asRecord(source);
  if (!obj) return [];
  for (const k of MESSAGE_LIST_KEYS) {
    const list = normalizeSupportMessages(obj[k]);
    if (list.length) return list;
  }
  const replyObj = asRecord(obj.reply);
  if (replyObj) {
    const list = normalizeSupportMessages([{ sender: 'PLATFORM', ...replyObj }]);
    if (list.length) return list;
  }
  const replyText = typeof obj.reply === 'string' ? obj.reply.trim() : '';
  if (replyText) {
    return [
      {
        key: 'legacy-reply',
        kind: 'platform',
        senderLabel: '平台客服',
        content: replyText,
        createdAt: pickStr(obj, ['handledAt', 'repliedAt', 'replyAt', 'updatedAt']),
        unread: messageUnread(obj)
      }
    ];
  }
  return [];
}

/** 驳回 / 不予支持理由：多字段名兼容，取到即必须可见（不能只藏在时间线副文案里）。 */
export function extractRejectReason(source: unknown): string {
  const obj = asRecord(source);
  return pickStr(obj, [
    'rejectReason',
    'rejectionReason',
    'refusedReason',
    'declineReason',
    'deniedReason',
    'rejectNote'
  ]);
}

function toRatingValue(v: unknown): number {
  const n = Number(v);
  if (!Number.isFinite(n)) return 0;
  const r = Math.round(n);
  return r >= 1 && r <= 5 ? r : 0;
}

/** 已提交的满意度评价（嵌套 rating/satisfaction 对象或平铺字段都认）；未评价返回 null。 */
export function extractSatisfactionRating(source: unknown): SatisfactionRating | null {
  const obj = asRecord(source);
  if (!obj) return null;
  for (const nestKey of ['satisfaction', 'ratingDetail', 'myRating']) {
    const nest = asRecord(obj[nestKey]);
    if (nest) {
      const rating = toRatingValue(nest.rating ?? nest.score ?? nest.value);
      if (rating) return { rating, comment: pickStr(nest, ['comment', 'content', 'remark']) };
    }
  }
  // 反馈 DTO 双口径：rating 是提交时评分、satisfactionRating 才是处理满意度。
  // 字段存在（含 null=未评价）时只认 satisfaction*，否则带提交评分的反馈会被
  // 误判已评价、评价入口被 existingRating 挡死；无此字段的争议旧响应才回退 rating。
  if ('satisfactionRating' in obj) {
    const satisfaction = toRatingValue(obj.satisfactionRating);
    if (!satisfaction) return null;
    return { rating: satisfaction, comment: pickStr(obj, ['satisfactionComment']) };
  }
  const rating = toRatingValue(obj.ratingScore ?? obj.rating ?? obj.score);
  if (!rating) return null;
  return {
    rating,
    comment: pickStr(obj, ['ratingComment', 'satisfactionComment', 'comment'])
  };
}

/** 争议结案（RESOLVED/CLOSED）后才可评价。 */
export function canRateDispute(status?: string | null): boolean {
  const s = String(status || '').toUpperCase();
  return s === 'RESOLVED' || s === 'CLOSED';
}

/** 反馈已回复 / 已处理 / 已关闭后可评价（有回复消息也算已回复）。 */
export function canRateFeedback(source: unknown): boolean {
  const obj = asRecord(source);
  if (!obj) return false;
  const s = String(obj.status || '').toUpperCase();
  if (['REPLIED', 'HANDLED', 'CLOSED', 'RESOLVED'].includes(s)) return true;
  return extractSupportMessages(obj).some((m) => m.kind !== 'mine');
}

/**
 * 反馈未读判定：后端 unread 标记或「最新回复晚于本地已读时间」都算未读；
 * 本地已读时间覆盖最新回复后不再亮（后端暂无已读上报口时靠本地收口）。
 */
export function feedbackUnreadState(
  source: unknown,
  seenAt: string
): { unread: boolean; latestReplyAt: string } {
  const obj = asRecord(source);
  const replies = extractSupportMessages(obj).filter((m) => m.kind !== 'mine');
  const latestReplyAt = replies.reduce((acc, m) => (m.createdAt > acc ? m.createdAt : acc), '');
  if (!replies.length) return { unread: false, latestReplyAt };
  if (seenAt && latestReplyAt && seenAt >= latestReplyAt) return { unread: false, latestReplyAt };
  const backendUnread = (obj ? messageUnread(obj) : false) || replies.some((m) => m.unread);
  return { unread: backendUnread || !seenAt || latestReplyAt > seenAt, latestReplyAt };
}

/**
 * 客服电话 / 工作时间只认配置下发（consumer.service_phone 等），无配置返回空串，
 * 页面据此不渲染号码、改给意见反馈出路——严禁写死或编造号码。
 */
export function supportContactFromConfig(
  cfg: Record<string, string> | null | undefined
): SupportContact {
  const rec = (cfg || {}) as Rec;
  const phone = pickStr(rec, [
    'servicePhone',
    'supportPhone',
    'consumer.service_phone',
    'consumer.support_phone'
  ]);
  const hours = pickStr(rec, [
    'serviceHours',
    'serviceWorkHours',
    'supportHours',
    'workHours',
    'consumer.service_hours',
    'consumer.support_hours',
    'consumer.work_hours'
  ]);
  return { phone, dial: phone.replaceAll(/[^\d+]/g, ''), hours };
}

/**
 * 微信原生客服（open-type=contact，CB-039）session-from 上下文。
 *
 * 🔴 只带非敏感业务标识（订单号 / 争议单号 / 购物会话号），供客服在微信会话里
 * 定位场景、后端回调按 SessionFrom 落库关联；严禁拼手机号、金额明细、身份信息。
 * 标识先清洗到 [A-Za-z0-9_-] 并截断，避免把异常字符带进微信侧字段。
 */
export function wechatKfSessionFrom(
  kind: 'order' | 'dispute' | 'dispute-session',
  id?: string | null
): string {
  const clean = String(id || '')
    .replaceAll(/[^A-Za-z0-9_-]/g, '')
    .slice(0, 64);
  return clean ? `mp_${kind.replaceAll('-', '_')}:${clean}` : `mp_${kind.replaceAll('-', '_')}`;
}
