/**
 * 第六轮【售后客服】争议/反馈前端契约容错层（可单测）。
 *
 * 后端并行新增字段（priority P0-P3 / slaDueAt / overdue、evidence / related / reply、
 * 动钱超额度 409 approvalRequired+requestId）与旧字段（HIGH/URGENT、slaOverdue、
 * slaHoursRemaining）会在部署窗口内并存，本模块统一归一，View 只渲染归一结果。
 * 金额一律整数分，本模块不做金额换算（展示走 utils/display 的 yuanText*）。
 */

export type TagType = 'danger' | 'warning' | 'success' | 'info' | 'primary' | '';

function asRecord(v: unknown): Record<string, unknown> {
  return v && typeof v === 'object' && !Array.isArray(v) ? (v as Record<string, unknown>) : {};
}

function asArray(v: unknown): unknown[] {
  return Array.isArray(v) ? v : [];
}

function asText(v: unknown): string {
  if (typeof v === 'string') return v.trim();
  if (typeof v === 'number' || typeof v === 'bigint') return String(v);
  return '';
}

/** 优先级徽标：新契约 P0-P3，旧值 URGENT/HIGH/NORMAL/LOW 同屏兼容。 */
export function priorityMeta(priority: unknown): { label: string; type: TagType } | null {
  const p = asText(priority).toUpperCase();
  if (!p) return null;
  switch (p) {
    case 'P0':
    case 'URGENT':
      return { label: p === 'P0' ? 'P0 紧急' : '紧急', type: 'danger' };
    case 'P1':
    case 'HIGH':
      return { label: p === 'P1' ? 'P1 高' : '高', type: 'warning' };
    case 'P2':
    case 'NORMAL':
      return { label: p === 'P2' ? 'P2 普通' : '普通', type: 'info' };
    case 'P3':
    case 'LOW':
      return { label: p === 'P3' ? 'P3 低' : '低', type: 'info' };
    default:
      // 未知码不裸露英文枚举，给可读兜底但保留原码便于排查
      return { label: `优先级 ${p}`, type: 'info' };
  }
}

export interface SlaState {
  overdue: boolean;
  /** 剩余/超时时长文案，如「剩 3.5 小时」「超时 2 小时」；无 SLA 数据为空串 */
  label: string;
  /** 临近到期（剩余 < 2 小时）需黄标提醒 */
  urgent: boolean;
  dueAt: string;
}

function durationLabel(ms: number): string {
  const abs = Math.abs(ms);
  const minutes = Math.floor(abs / 60_000);
  if (minutes < 60) return `${Math.max(1, minutes)} 分钟`;
  const hours = abs / 3_600_000;
  if (hours < 48) return `${hours.toFixed(hours < 10 ? 1 : 0)} 小时`;
  return `${(hours / 24).toFixed(1)} 天`;
}

/**
 * SLA 归一：overdue（新）/ slaOverdue（旧）任一为真即超时；
 * 否则用 slaDueAt 与当前时间算剩余；再退到 slaHoursRemaining（旧）。
 */
export function slaState(
  row:
    | {
        status?: unknown;
        overdue?: unknown;
        slaOverdue?: unknown;
        slaDueAt?: unknown;
        slaHoursRemaining?: unknown;
      }
    | null
    | undefined,
  now: number = Date.now()
): SlaState {
  // 已结案/已关闭不再计 SLA：后端 slaOverdue 只对 OPEN 为真，但 slaDueAt 仍在过去，
  // 前端按 dueAt 直算会把历史单全标「已超时」（假状态）。
  const status = asText(row?.status).toUpperCase();
  if (status === 'RESOLVED' || status === 'CLOSED') {
    return { overdue: false, label: '', urgent: false, dueAt: asText(row?.slaDueAt) };
  }
  const dueAt = asText(row?.slaDueAt);
  const dueMs = dueAt ? Date.parse(dueAt) : Number.NaN;
  const flaggedOverdue = row?.overdue === true || row?.slaOverdue === true;
  if (Number.isFinite(dueMs)) {
    const diff = dueMs - now;
    if (flaggedOverdue || diff <= 0) {
      return {
        overdue: true,
        label: diff < 0 ? `已超时 ${durationLabel(diff)}` : '已超时',
        urgent: true,
        dueAt
      };
    }
    return {
      overdue: false,
      label: `剩 ${durationLabel(diff)}`,
      urgent: diff < 2 * 3_600_000,
      dueAt
    };
  }
  if (flaggedOverdue) return { overdue: true, label: '已超时', urgent: true, dueAt };
  const hours = Number(row?.slaHoursRemaining);
  if (row?.slaHoursRemaining != null && Number.isFinite(hours)) {
    if (hours <= 0) return { overdue: true, label: '已超时', urgent: true, dueAt };
    return {
      overdue: false,
      label: `剩 ${durationLabel(hours * 3_600_000)}`,
      urgent: hours < 2,
      dueAt
    };
  }
  return { overdue: false, label: '', urgent: false, dueAt };
}

/** 反馈分类文案：新 category 字段优先，退到 feedbackType；未知英文码不裸露。 */
const FEEDBACK_CATEGORY_LABELS: Record<string, string> = {
  COMPLAINT: '投诉',
  SUGGESTION: '建议',
  BUG: '缺陷',
  PRAISE: '表扬',
  PAYMENT: '支付相关',
  BILL: '账单争议',
  RECOGNITION: '识别争议',
  DEVICE: '设备问题',
  DOOR: '开门问题',
  PRODUCT: '商品问题',
  REFUND: '退款问题',
  SERVICE: '服务问题',
  OTHER: '其他'
};

export function feedbackCategoryLabel(row: {
  category?: unknown;
  feedbackCategory?: unknown;
  feedbackType?: unknown;
}): string {
  const raw = asText(row.category) || asText(row.feedbackCategory) || asText(row.feedbackType);
  if (!raw) return '未分类';
  const hit = FEEDBACK_CATEGORY_LABELS[raw.toUpperCase()];
  if (hit) return hit;
  // 中文原值直显；英文枚举码给「其他」避免把 SCREAMING_SNAKE 露给运营
  return /^[A-Z][A-Z0-9_]*$/i.test(raw) && !/[一-鿿]/.test(raw) ? '其他' : raw;
}

/**
 * 动钱超额度 409：从错误对象各层（data / response.data / 本体）提取审批信息。
 * 后端 CsMoneyGuardService 的 409 只把单号写进消息（「已提交审批单 actionId=123」），
 * 字段名是 actionId 不是 requestId——两者都认，requestId 保持兼容旧调用方。
 */
export function extractApproval(error: unknown): {
  approvalRequired: boolean;
  requestId: string;
  actionId: string;
} {
  const seen = new Set<unknown>();
  const queue: unknown[] = [error];
  let approvalRequired = false;
  let requestId = '';
  while (queue.length) {
    const cur = queue.shift();
    if (!cur || typeof cur !== 'object' || seen.has(cur)) continue;
    seen.add(cur);
    const rec = cur as Record<string, unknown>;
    if (rec.approvalRequired === true) approvalRequired = true;
    if (!requestId) {
      requestId =
        asText(rec.actionId) ||
        asText(rec.requestId) ||
        asText(rec.approvalRequestId) ||
        asText(rec.approvalId);
    }
    // 错误体 message 字段（非 Error 本体）同样可能带 actionId=单号
    if (!requestId && typeof rec.message === 'string') {
      const m = /actionId\s*=\s*(\d+)/.exec(rec.message);
      if (m) {
        requestId = m[1];
        approvalRequired = true;
      }
    }
    for (const key of ['data', 'response', 'body', 'payload', 'error']) {
      if (rec[key] && typeof rec[key] === 'object') queue.push(rec[key]);
    }
  }
  // 兜底：后端只把单号写进 message 时也能提示（不猜单号格式之外的数字）
  if (!requestId && error instanceof Error) {
    const m =
      /actionId\s*=\s*(\d+)/.exec(error.message) ||
      /(?:审批单号|requestId|approvalId)\s*[:：]?\s*([A-Za-z0-9_-]{4,})/.exec(error.message);
    if (m) {
      requestId = m[1];
      approvalRequired = true;
    }
  }
  const status = asRecord(error).status;
  if (status === 409 && requestId) approvalRequired = true;
  return { approvalRequired, requestId, actionId: requestId };
}

export interface EvidenceImage {
  url: string;
  kind: string;
  label: string;
}
export interface EvidenceTimelineItem {
  at: string;
  label: string;
}
export interface EvidencePayment {
  at: string;
  type: string;
  amountCents: number | null;
  status: string;
}
export interface DisputeEvidence {
  images: EvidenceImage[];
  recognitionImages: EvidenceImage[];
  videoUrl: string;
  timeline: EvidenceTimelineItem[];
  payments: EvidencePayment[];
  messages: DisputeMessage[];
}

export interface DisputeMessage {
  role: string;
  roleLabel: string;
  content: string;
  at: string;
}

const MESSAGE_ROLE_LABELS: Record<string, string> = {
  MERCHANT: '商户',
  CONSUMER: '消费者',
  USER: '消费者',
  CUSTOMER: '消费者',
  ADMIN: '平台客服',
  PLATFORM: '平台客服',
  OPERATOR: '平台客服',
  SYSTEM: '系统'
};

/**
 * 商户/消费者消息归一。历史不渲染根因之一是字段形态多变（字符串、对象数组、
 * merchantMessage 单字段），此处多源合并并去空，View 只管渲染。
 */
export function normalizeMessages(...sources: unknown[]): DisputeMessage[] {
  const out: DisputeMessage[] = [];
  const push = (role: string, content: string, at: string) => {
    const text = content.trim();
    if (!text) return;
    const key = role.toUpperCase();
    out.push({
      role: key || 'MERCHANT',
      roleLabel: MESSAGE_ROLE_LABELS[key] || (key ? '留言' : '商户'),
      content: text,
      at
    });
  };
  for (const src of sources) {
    if (typeof src === 'string') {
      push('MERCHANT', src, '');
      continue;
    }
    for (const item of asArray(src)) {
      if (typeof item === 'string') {
        push('MERCHANT', item, '');
        continue;
      }
      const rec = asRecord(item);
      push(
        asText(rec.role) || asText(rec.senderType) || asText(rec.from) || asText(rec.authorType),
        asText(rec.content) || asText(rec.message) || asText(rec.text) || asText(rec.body),
        asText(rec.at) || asText(rec.createdAt) || asText(rec.time)
      );
    }
    const rec = asRecord(src);
    if (Object.keys(rec).length && !Array.isArray(src)) {
      // 单对象形态 {merchantMessage: '...'} / {content: '...'}
      const single =
        asText(rec.merchantMessage) || asText(rec.merchantReply) || asText(rec.content);
      if (single) {
        push(asText(rec.role) || 'MERCHANT', single, asText(rec.at) || asText(rec.createdAt));
      }
    }
  }
  // 同内容同角色去重（详情与 evidence 两路可能重复下发同一条）
  const seen = new Set<string>();
  return out.filter((m) => {
    const k = `${m.role}|${m.content}|${m.at}`;
    if (seen.has(k)) return false;
    seen.add(k);
    return true;
  });
}

function normalizeImages(raw: unknown, defaultKind: string): EvidenceImage[] {
  return asArray(raw)
    .map((item) => {
      if (typeof item === 'string') return { url: item.trim(), kind: defaultKind, label: '' };
      const rec = asRecord(item);
      return {
        url: asText(rec.url) || asText(rec.src) || asText(rec.fileUrl),
        kind: asText(rec.kind) || asText(rec.type) || defaultKind,
        label: asText(rec.label) || asText(rec.fileName) || asText(rec.name)
      };
    })
    .filter((i) => i.url);
}

const TIMELINE_EVENT_LABELS: Record<string, string> = {
  SESSION_CREATED: '会话创建',
  DOOR_OPENED: '开门',
  DOOR_CLOSED: '关门',
  ORDER_CREATED: '订单创建',
  DISPUTE_CREATED: '争议创建',
  DISPUTE_RESOLVED: '争议结案',
  DISPUTE_CLOSED: '争议关闭',
  DISPUTE_REOPENED: '争议重开'
};

/** GET .../evidence 归一：字段缺失/形态漂移一律退空集，不抛错拖垮详情。
 * 后端 EvidenceView 真实字段：evidenceImages / videoPreviewUrls[] /
 * timeline[{event,at}] / paymentOperations[{operationType,amountCents,channel,status,createdAt}]。
 * 此前只认 videoUrl/payments ⇒ 证据录像与支付流水恒空（假空态）。 */
export function normalizeEvidence(raw: unknown): DisputeEvidence {
  const rec = asRecord(asRecord(raw).data ?? raw);
  const videoUrls = asArray(rec.videoPreviewUrls).map(asText).filter(Boolean);
  return {
    images: normalizeImages(rec.images ?? rec.evidenceImages ?? rec.photos, 'EVIDENCE'),
    recognitionImages: normalizeImages(
      rec.recognitionImages ?? rec.recognition ?? rec.aiImages,
      'RECOGNITION'
    ),
    videoUrl:
      asText(rec.videoUrl) ||
      asText(rec.videoUri) ||
      asText(rec.videoPreviewUrl) ||
      videoUrls[0] ||
      '',
    timeline: asArray(rec.timeline ?? rec.events)
      .map((item) => {
        const r = asRecord(item);
        const event = asText(r.event).toUpperCase();
        return {
          at: asText(r.at) || asText(r.time) || asText(r.createdAt),
          label:
            asText(r.label) ||
            asText(r.title) ||
            TIMELINE_EVENT_LABELS[event] ||
            asText(r.description) ||
            (event ? '事件' : '')
        };
      })
      .filter((t) => t.label || t.at),
    payments: asArray(rec.payments ?? rec.paymentOperations ?? rec.paymentFlows ?? rec.flows)
      .map((item) => {
        const r = asRecord(item);
        const cents = Number(r.amountCents ?? r.cents);
        return {
          at: asText(r.at) || asText(r.time) || asText(r.createdAt),
          type: asText(r.type) || asText(r.operationType) || asText(r.channel) || asText(r.kind),
          amountCents: Number.isFinite(cents) ? Math.trunc(cents) : null,
          status: asText(r.status)
        };
      })
      .filter((p) => p.at || p.type || p.amountCents != null),
    messages: normalizeMessages(
      rec.messages,
      rec.merchantMessages,
      rec.merchantMessage,
      rec.merchantReply
    )
  };
}

export interface RelatedItem {
  id: string;
  title: string;
  status: string;
  createdAt: string;
  amountCents: number | null;
}
export interface DisputeRelated {
  sameUser: RelatedItem[];
  sameDevice: RelatedItem[];
  sameSku: RelatedItem[];
  counts: { sameUser: number; sameDevice: number; sameSku: number };
  badCabinetSuspect: boolean;
}

function normalizeRelatedItems(raw: unknown): RelatedItem[] {
  return asArray(raw).map((item) => {
    const r = asRecord(item);
    const cents = Number(r.amountCents ?? r.billedAmountCents ?? r.claimedAmountCents);
    return {
      id:
        asText(r.ticketId) ||
        asText(r.ticket_id) ||
        asText(r.id) ||
        asText(r.disputeId) ||
        asText(r.orderId),
      title:
        asText(r.title) ||
        asText(r.reason) ||
        asText(r.summary) ||
        asText(r.category) ||
        '历史工单',
      status: asText(r.status),
      createdAt: asText(r.createdAt) || asText(r.created_at) || asText(r.at),
      amountCents: Number.isFinite(cents) ? Math.trunc(cents) : null
    };
  });
}

/** GET .../related 归一：counts 缺失时以列表长度兜底。
 * 后端 RelatedView 真实字段：disputesByUser/Device/Sku + same*DisputeCount30d，
 * 行内 snake_case（ticket_id/created_at）。此前只认 sameUser/counts ⇒ 历史聚合恒 0（假状态）。 */
export function normalizeRelated(raw: unknown): DisputeRelated {
  const rec = asRecord(asRecord(raw).data ?? raw);
  const sameUser = normalizeRelatedItems(rec.sameUser ?? rec.disputesByUser);
  const sameDevice = normalizeRelatedItems(
    rec.sameDevice ?? rec.sameCabinet ?? rec.disputesByDevice
  );
  const sameSku = normalizeRelatedItems(rec.sameSku ?? rec.disputesBySku);
  const counts = asRecord(rec.counts);
  const countOf = (v: unknown, fallback: number) => {
    const n = Number(v);
    return v != null && Number.isFinite(n) && n >= 0 ? Math.trunc(n) : fallback;
  };
  return {
    sameUser,
    sameDevice,
    sameSku,
    counts: {
      sameUser: countOf(
        counts.sameUser ?? counts.user ?? rec.sameUserDisputeCount30d,
        sameUser.length
      ),
      sameDevice: countOf(
        counts.sameDevice ?? counts.device ?? counts.cabinet ?? rec.sameDeviceDisputeCount30d,
        sameDevice.length
      ),
      sameSku: countOf(counts.sameSku ?? counts.sku ?? rec.sameSkuDisputeCount30d, sameSku.length)
    },
    badCabinetSuspect: rec.badCabinetSuspect === true || rec.badCabinet === true
  };
}

/** 回复消费者话术模板：点击只预填输入框（可编辑），不直接发送。 */
export const DISPUTE_REPLY_TEMPLATES: ReadonlyArray<{ label: string; content: string }> = [
  {
    label: '已核实退款',
    content:
      '您好，经核对开门记录与识别结果，本次扣款确有误识别，差额将原路退回您的支付账户，预计 1-3 个工作日到账，请留意查收。给您带来不便十分抱歉。'
  },
  {
    label: '维持原账单说明',
    content:
      '您好，经核对开门录像与商品识别记录，本次取货与扣款一致，账单维持不变。如您仍有疑问，可补充照片或说明，我们会再次复核。'
  },
  {
    label: '处理中请稍候',
    content:
      '您好，您的反馈已收到，我们正在核对开门记录与扣款明细，处理结果会第一时间同步给您，请耐心等待。'
  },
  {
    label: '需补充凭证',
    content: '您好，为便于核实，麻烦您补充一下扣款截图或取货商品照片，我们收到后会尽快处理。'
  },
  {
    label: '设备故障致歉',
    content:
      '您好，本次异常与柜机设备状态有关，我们已安排检修；涉及的扣款差额将退回您的账户。给您带来不便十分抱歉。'
  },
  {
    label: '已转人工跟进',
    content:
      '您好，您的问题已转交专人跟进，我们会在工作时间内与您联系确认处理结果，请保持电话畅通。'
  }
];

/** 回复消费者字数上限：与后端 CustomerServiceOpsService.replyToConsumer 同源（1024）。 */
export const DISPUTE_REPLY_MAX_LENGTH = 1024;

/**
 * 回复消费者请求体：后端 AdminCustomerServiceController.ReplyRequest 字段是 `body`。
 * 此前前端发 `{ content }`，后端 body 恒 null ⇒ 话术预填后点发送必报「回复内容不能为空」。
 * 统一经此构建，禁止在视图里手拼字段名。
 */
export function buildDisputeReplyPayload(text: string): { body: string } {
  return { body: text.trim() };
}

/** 驳回/拒绝裁决（维持原账单）理由必填校验：前端先拦空，不发请求。 */
export function validateRejectReason(
  resolutionType: string,
  reason: string
): { ok: boolean; message: string } {
  // 与后端 CustomerServicePolicy.isValidRejectReason 同口径：至少 4 字（此前前端只拦空，1-3 字必被后端 400）
  if (resolutionType === 'KEEP' && reason.trim().length < 4) {
    return { ok: false, message: '驳回/拒绝裁决必须填写具体理由（至少 4 字），请填写后再提交' };
  }
  return { ok: true, message: '' };
}
