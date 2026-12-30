import { displayLabel } from '@aicabinet/shared-dict';
import type { DisputeTicketDto } from '@aicabinet/shared-types';
import { fmtMoney, localizeDisputeReason } from '@aicabinet/shared-uni/format';

export interface ConsumerDisputeReviewCopy {
  icon: string;
  title: string;
  detail: string;
  tone: 'wait' | 'warn' | 'success';
}

function isServiceUnavailable(reason: string) {
  return /识别服务暂时不可用|识别服务暂不可用|vision|service.?unavailable/i.test(reason);
}

function isInternalStagingReason(reason: string) {
  return /非生产|重力信号|仅有重力|重力回填|模拟\/兜底|模拟识别|gravity-fill|gravity-mismatch|mock-v/i.test(
    reason
  );
}

function isRecognitionSucceeded(reason: string) {
  return /置信度|识别结果需人工|未识别到商品|识别到：|confidence|manual review/i.test(reason);
}

const GENERIC_MANUAL_REVIEW = '商品识别结果需要人工确认，本次暂未扣款。审核完成后会生成账单。';

function isTerminalStatus(status?: string | null) {
  const s = (status || '').toUpperCase();
  return s === 'RESOLVED' || s === 'CLOSED';
}

/** 已结案：按金额生成结论，避免仍展示 OPEN 态「暂未扣款」 */
function resolvedConsumerDetail(
  ticket: Pick<DisputeTicketDto, 'reason' | 'billedAmountCents' | 'refundedAmountCents'>
): string {
  const billed = Number(ticket.billedAmountCents ?? 0);
  const refunded = Number(ticket.refundedAmountCents ?? 0);
  if (refunded > 0 && billed <= 0) {
    return `已结案：已免单退款 ${fmtMoney(refunded)}`;
  }
  if (refunded > 0 && billed > 0) {
    return `已结案：扣款 ${fmtMoney(billed)}，已退 ${fmtMoney(refunded)}`;
  }
  if (billed > 0) {
    return `已结案：最终扣款 ${fmtMoney(billed)}`;
  }
  // 2026-12-10 §17 观察：原先这里还有一支 `if (refunded > 0)`，已被上面两支
  // （refunded>0 && billed<=0 / refunded>0 && billed>0）全覆盖 ⇒ 不可达死代码，已删。
  const reason = stripVendorTail(localizeDisputeReason(ticket.reason));
  if (reason && !/暂未扣款|审核完成后会生成账单/i.test(reason)) {
    return sanitizeConsumerReason(reason);
  }
  return '已结案：未产生扣款，可在订单中查看账单。';
}

/** 将后端/测试 reason 转成消费者可读中文，避免露出内部/英文话术 */
export function localizeConsumerDisputeReason(reason?: string | null): string {
  return sanitizeConsumerReason(stripVendorTail(localizeDisputeReason(reason)));
}

/**
 * 消费者端：争议/人工审核卡片文案。
 * 优先使用后端派生字段（consumerReview*），旧响应回退本地拼装。
 */
/**
 * C 端降噪（UI 统一 Phase 2.1，2026-11-03；2026-11-20 扩到派生字段）：
 * 后端 reason 会拼「｜设备原文：<vendor>」供运营排查（cam=1、classesVersion 等），
 * 该尾巴会随 consumerReviewDetail 一起下发；对消费者是无意义的技术噪音。
 * 本函数剥掉该段——完整 reason 仍在争议详情/运营后台可见。
 */
function stripVendorTail(s: string): string {
  const i = s.indexOf('｜设备原文：');
  return i >= 0 ? s.slice(0, i) : s;
}

/** C 端统一降噪：后端排障 reason 里的内部术语不得展示给消费者（完整原因仍留在运营后台）。 */
function sanitizeConsumerReason(s: string): string {
  return s
    .replace(
      /识别上报的\s*classId\s*无法解析到我方\s*SKU（(\d+)\s*条）/gi,
      '有 $1 件商品暂未匹配到商品信息，工作人员正在核对，本次暂未扣款'
    )
    .replace(/我方\s*(SKU|商品信息)/gi, '平台商品信息')
    .replace(/\b(classId|thirdPid|classes|SKU)\b/gi, '商品信息')
    .trim();
}

export function consumerDisputeReviewCopy(
  ticket?: Pick<
    DisputeTicketDto,
    | 'reason'
    | 'status'
    | 'billedAmountCents'
    | 'refundedAmountCents'
    | 'consumerReviewTitle'
    | 'consumerReviewDetail'
  > | null
): ConsumerDisputeReviewCopy {
  if (ticket?.consumerReviewTitle && ticket?.consumerReviewDetail) {
    // 后端派生字段仍可能带「｜设备原文：」尾巴（2026-11-20 真机实证），这里再剥一道；
    // 完整 reason 保留在 DTO.reason 供争议详情/运营后台查，不在这里抹掉源数据。
    const derivedTitle = sanitizeConsumerReason(stripVendorTail(ticket.consumerReviewTitle));
    const derivedDetail = sanitizeConsumerReason(stripVendorTail(ticket.consumerReviewDetail));
    const s = (ticket.status || '').toUpperCase();
    const tone: ConsumerDisputeReviewCopy['tone'] =
      s === 'RESOLVED' || s === 'CLOSED'
        ? 'success'
        : /识别服务暂不可用|vision/i.test(derivedTitle + derivedDetail)
          ? 'warn'
          : 'wait';
    return {
      icon: tone === 'success' ? '✓' : '!',
      title: derivedTitle,
      detail: derivedDetail,
      tone
    };
  }

  const raw = (ticket?.reason || '').trim();
  const reason = sanitizeConsumerReason(stripVendorTail(localizeDisputeReason(raw)));

  if (isTerminalStatus(ticket?.status)) {
    return {
      icon: '✓',
      title: '人工审核已完成',
      detail: resolvedConsumerDetail(ticket || {}),
      tone: 'success'
    };
  }
  if (isServiceUnavailable(raw)) {
    return {
      icon: '!',
      title: '识别服务暂不可用',
      detail: reason || '识别服务暂时不可用，本次暂未扣款。审核完成后会生成账单。',
      tone: 'warn'
    };
  }
  // OPEN 态统一「待确认」叙事，避免「识别完成 ✓」与「审核中」打架
  if (isRecognitionSucceeded(raw) || isInternalStagingReason(raw)) {
    return {
      icon: '!',
      title: '账单待人工确认',
      detail: reason || '识别结果需人工确认，本次暂未扣款。审核完成后会生成账单。',
      tone: 'wait'
    };
  }
  return {
    icon: '!',
    title: '账单审核中',
    detail: reason || GENERIC_MANUAL_REVIEW,
    tone: 'wait'
  };
}

/** 仅退款结案时展示退款渠道；纯扣款结案不展示 */
export function shouldShowConsumerRefundChannel(
  ticket?: Pick<DisputeTicketDto, 'status' | 'refundedAmountCents'> | null
): boolean {
  if (!ticket) return false;
  if (!isTerminalStatus(ticket.status)) return false;
  return Number(ticket.refundedAmountCents ?? 0) > 0;
}

function sumLineAmountCents(lines?: Array<{ lineAmountCents?: number | null }> | null): number {
  if (!lines?.length) return 0;
  return lines.reduce((sum, line) => {
    const cents = Number(line.lineAmountCents ?? 0);
    // 2026-12-10 §17 观察：非数字值得 NaN，而 Math.max(0, NaN) 仍是 NaN 并污染整条求和 ⇒
    // 文案退化成「识别参考 —，实扣 ¥x（差额 —）」。非有限值按 0 计（DTO 类型是 number，现网不触发）。
    return sum + (Number.isFinite(cents) ? Math.max(0, cents) : 0);
  }, 0);
}

/**
 * 建议价与实扣不一致时的说明（会员/优惠差额）。
 * 优先后端 amountDiffNote；无则本地回退。
 */
export function disputeAmountDiffNote(
  ticket?: Pick<
    DisputeTicketDto,
    'claimedAmountCents' | 'billedAmountCents' | 'suggestedItems' | 'amountDiffNote'
  > | null,
  extras?: { memberDiscountCents?: number | null; couponDiscountCents?: number | null }
): string {
  if (ticket?.amountDiffNote) return ticket.amountDiffNote;
  if (!ticket) return '';
  const claimed =
    Number(ticket.claimedAmountCents ?? 0) || sumLineAmountCents(ticket.suggestedItems);
  const billed = Number(ticket.billedAmountCents ?? 0);
  if (claimed <= 0 || billed < 0 || claimed === billed) return '';
  const diff = claimed - billed;
  const member = Number(extras?.memberDiscountCents ?? 0);
  const coupon = Number(extras?.couponDiscountCents ?? 0);
  const knownDiscount = member + coupon;
  if (diff > 0) {
    if (knownDiscount > 0 && Math.abs(knownDiscount - diff) <= 1) {
      const parts: string[] = [];
      if (member > 0) parts.push(`会员优惠 ${fmtMoney(member)}`);
      if (coupon > 0) parts.push(`优惠券 ${fmtMoney(coupon)}`);
      return `识别参考 ${fmtMoney(claimed)}，实扣 ${fmtMoney(billed)}（${parts.join(' + ')}）`;
    }
    return `识别参考 ${fmtMoney(claimed)}，实扣 ${fmtMoney(billed)}（优惠/折扣 ${fmtMoney(diff)}）`;
  }
  return `识别参考 ${fmtMoney(claimed)}，实扣 ${fmtMoney(billed)}（差额 ${fmtMoney(Math.abs(diff))}）`;
}

/**
 * 状态行：优先后端 consumerStatusLabel；缺省走 shared-dict，不再本地拼金额结论。
 */
export function consumerDisputeStatusLabel(
  ticket?: Pick<DisputeTicketDto, 'status' | 'consumerStatusLabel'> | null
): string {
  if (ticket?.consumerStatusLabel) return ticket.consumerStatusLabel;
  return displayLabel('dispute_status', ticket?.status);
}

export interface DisputeWithdrawCopy {
  canWithdraw: boolean;
  paid: boolean;
  chargeAmountCents: number;
  /** 不可撤回时的说明（canWithdraw=false 时展示）；可撤回时为空 */
  hint: string;
  title: string;
  content: string;
  confirmText: string;
}

/**
 * 消费者撤回争议入口/二次确认文案（口径与后端 billPaid 同源，前端不自行判已付）：
 * 已付撤回不动钱；未付撤回即确认账单扣款，确认框必须明示金额与后果。
 * billPaid 缺失/null（旧后端或无确认清单）一律不给入口，避免误导零扣款撤回。
 * 非 OPEN 返回 null（不展示撤回区）。
 */
export function disputeWithdrawCopy(
  ticket?: Pick<DisputeTicketDto, 'status' | 'billPaid' | 'withdrawChargeAmountCents'> | null
): DisputeWithdrawCopy | null {
  if (!ticket || (ticket.status || '').toUpperCase() !== 'OPEN') return null;
  const charge = Number(ticket.withdrawChargeAmountCents ?? 0);
  const chargeAmountCents = Number.isFinite(charge) ? Math.max(0, Math.trunc(charge)) : 0;
  if (ticket.billPaid === true) {
    return {
      canWithdraw: true,
      paid: true,
      chargeAmountCents: 0,
      hint: '',
      title: '撤回争议',
      content: '撤回后争议将结案，维持原账单，不会再扣款或退款。确定撤回吗？',
      confirmText: '确认撤回'
    };
  }
  if (ticket.billPaid === false && chargeAmountCents > 0) {
    return {
      canWithdraw: true,
      paid: false,
      chargeAmountCents,
      hint: '',
      title: '撤回争议并确认账单',
      content:
        `本单尚未付款。撤回即确认账单，将扣款 ${fmtMoney(chargeAmountCents)}` +
        '（如有会员/优惠抵扣，实扣以账单为准），争议随即结案。确定撤回并扣款吗？',
      confirmText: '确认撤回并扣款'
    };
  }
  return {
    canWithdraw: false,
    paid: false,
    chargeAmountCents: 0,
    hint: '本单暂不能自助撤回，请等待客服核实处理；如需帮助可联系客服。',
    title: '撤回争议',
    content: '',
    confirmText: '确认撤回'
  };
}

/** 消费者提交申诉/退款失败时的友好文案（覆盖后端 409 等冲突提示） */
export function consumerAppealErrorMessage(error: unknown, fallback = '提交失败'): string {
  let raw = '';
  if (error instanceof Error) {
    raw = error.message;
  } else if (typeof error === 'string') {
    raw = error;
  }
  const msg = (raw || '').trim();
  if (!msg) return fallback;
  if (/本单已结案|不可再申诉|申诉通道已关闭|通道已关闭|关联争议已结案|无法再次退款/i.test(msg)) {
    return '本单已结案，不可再申诉';
  }
  if (/该会话已有申诉|已有申诉工单|已有进行中的申诉/i.test(msg)) {
    return '本单已有申诉，请等待审核结果';
  }
  if (/未开启自助退款|仅可申诉/i.test(msg)) {
    return msg;
  }
  if (/[\u4e00-\u9fff]/.test(msg)) return msg;
  return fallback;
}

/** 争议补充证据入口：仅本人 OPEN 工单可补充，结案后关闭。 */
export function canSupplementDispute(status?: string | null): boolean {
  return String(status || '').toUpperCase() === 'OPEN';
}

/** 补充证据剩余可加张数：总量（含已有附图）上限 5，不为负。 */
export function supplementEvidenceRemain(existingCount: number, pendingCount: number): number {
  return Math.max(0, 5 - (existingCount || 0) - (pendingCount || 0));
}
