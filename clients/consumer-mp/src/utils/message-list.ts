import type { OpenApiNotificationDto } from '@aicabinet/shared-types';

/**
 * 消息中心列表整理（纯函数，便于单测）。
 *
 * - 同一 id 重复出现（接口重试/上游重复投递的同一行）只保留第一条，
 *   否则列表重复、未读角标翻倍、v-for key 冲突；
 * - id 缺失时按「类型+业务编号+标题+正文+时间」完全一致判重，
 *   内容不同的无 id 消息全部保留。
 */
export function dedupeNotifications(
  list: readonly OpenApiNotificationDto[]
): OpenApiNotificationDto[] {
  const seenIds = new Set<number>();
  const seenAnonymous = new Set<string>();
  return list.filter((m) => {
    if (m.id != null) {
      if (seenIds.has(m.id)) return false;
      seenIds.add(m.id);
      return true;
    }
    const key = [
      m.recipientUserId,
      m.recipientMerchantId,
      m.bizType,
      m.bizId,
      m.title,
      m.body,
      m.createdAt
    ]
      .map((v) => String(v ?? ''))
      .join('|');
    if (seenAnonymous.has(key)) return false;
    seenAnonymous.add(key);
    return true;
  });
}

export type ConsumerMsgFilter =
  'all' | 'unread' | 'ORDER' | 'DISPUTE' | 'COUPON' | 'POINTS' | 'RECHARGE' | 'OTHER';

/**
 * 深链参数 → 筛选档位。
 * 原实现把参数转大写后与档位键比对，而 all/unread 是小写键，
 * `?filter=unread` 永远命中不了；活动/公告类 bizType 没有独立档位，
 * 不映射到 OTHER 时会停在上次记忆的档位上把目标消息藏成「空列表」。
 */
export function resolveConsumerMsgFilter(raw: string): ConsumerMsgFilter | null {
  const value = String(raw || '')
    .trim()
    .toUpperCase();
  if (!value) return null;
  if (value === 'ALL') return 'all';
  if (value === 'UNREAD') return 'unread';
  if (['ORDER', 'DISPUTE', 'COUPON', 'POINTS', 'RECHARGE', 'OTHER'].includes(value)) {
    return value as ConsumerMsgFilter;
  }
  if (['RECALL', 'CAMPAIGN', 'MARKETING', 'ANNOUNCEMENT', 'FEEDBACK'].includes(value))
    return 'OTHER';
  return null;
}

/**
 * 消息点击落点（纯函数，2026-12-30 从 messages.vue goByBiz 抽出供行为单测）。
 * 每种 bizType 必须落到当前记录（带定位参数），无 id 时回列表页，
 * 不冒充定位；未知类型 toast 明示，不点了没反应。
 */
export type ConsumerMessageTarget =
  | { kind: 'navigate'; url: string }
  | { kind: 'ordersTab'; pendingOnly: boolean }
  | { kind: 'toast'; title: string };

export function consumerMessageTarget(m: {
  bizType?: string | null;
  bizId?: string | number | null;
  templateCode?: string | null;
}): ConsumerMessageTarget {
  const rawId = String(m.bizId ?? '').trim();
  const id = rawId ? encodeURIComponent(rawId) : '';
  const type = String(m.bizType || '').toUpperCase();
  const tpl = String(m.templateCode || '').toLowerCase();
  switch (type) {
    case 'ORDER':
      if (id) return { kind: 'navigate', url: `/pages/order-detail/order-detail?orderId=${id}` };
      return { kind: 'ordersTab', pendingOnly: tpl.includes('unpaid') || tpl.includes('pending') };
    case 'DISPUTE':
      if (id) {
        // ticketId 数字走工单；否则按 sessionId 打开审核详情
        const looksTicket = /^\d+$/.test(rawId);
        return {
          kind: 'navigate',
          url: looksTicket
            ? `/pages/dispute/detail?ticketId=${id}`
            : `/pages/dispute/detail?sessionId=${id}`
        };
      }
      return { kind: 'ordersTab', pendingOnly: false };
    case 'RECHARGE':
      return {
        kind: 'navigate',
        url: id ? `/pages/recharge/recharge?orderId=${id}` : '/pages/recharge/recharge'
      };
    case 'COUPON':
      // bizId=已持有的 user_coupon.couponId，带 couponId 定位该券
      return {
        kind: 'navigate',
        url: /^\d+$/.test(rawId)
          ? `/pages/coupons/coupons?tab=UNUSED&couponId=${id}`
          : '/pages/coupons/coupons'
      };
    case 'POINTS':
      return {
        kind: 'navigate',
        url:
          tpl.includes('redeem') || tpl.includes('exchange')
            ? '/pages/points/redeem'
            : '/pages/points/points'
      };
    case 'REFUND':
      // 订单退款 bizType=REFUND、bizId=orderId；无 id 回订单列表
      if (id) return { kind: 'navigate', url: `/pages/order-detail/order-detail?orderId=${id}` };
      return { kind: 'ordersTab', pendingOnly: false };
    case 'BALANCE_REFUND':
      // 退余额 bizType=BALANCE_REFUND、bizId=requestNo，充值页消费 refundRequestNo 定位
      return {
        kind: 'navigate',
        url: id ? `/pages/recharge/recharge?refundRequestNo=${id}` : '/pages/recharge/recharge'
      };
    case 'FEEDBACK':
      return {
        kind: 'navigate',
        url: id
          ? `/pages/feedback/feedback?tab=mine&feedbackId=${id}`
          : '/pages/feedback/feedback?tab=mine'
      };
    case 'INVOICE':
      // 发票驳回 bizType=INVOICE、bizId=invoiceId；发票页消费 invoiceId 定位
      return {
        kind: 'navigate',
        url: id ? `/pages/invoices/invoices?invoiceId=${id}` : '/pages/invoices/invoices'
      };
    case 'FAULT_REPORT':
      // 报修结案 bizType=FAULT_REPORT、bizId=reportId；报修页消费 reportId 定位
      return {
        kind: 'navigate',
        url: id ? `/pages/report/report?reportId=${id}` : '/pages/report/report'
      };
    case 'RECALL':
    case 'CAMPAIGN':
    case 'MARKETING':
      return {
        kind: 'navigate',
        url: /^\d+$/.test(rawId)
          ? `/pages/marketing/index?campaignId=${id}`
          : '/pages/marketing/index'
      };
    case 'ANNOUNCEMENT':
      return {
        kind: 'navigate',
        url: id ? `/pages/announcements/detail?id=${id}` : '/pages/announcements/announcements'
      };
    default:
      return { kind: 'toast', title: '该消息暂无可打开的页面' };
  }
}

/** 消息 bizType 中文角标（纯函数，同上抽出）。未知类型返回空串不展示假标签。 */
export function consumerBizTypeLabel(type?: string | null): string {
  const t = String(type || '').toUpperCase();
  if (t === 'ORDER') return '订单';
  if (t === 'DISPUTE') return '售后';
  if (t === 'RECHARGE') return '充值';
  if (t === 'COUPON') return '优惠券';
  if (t === 'POINTS') return '积分';
  if (t === 'RECALL' || t === 'CAMPAIGN' || t === 'MARKETING') return '活动';
  if (t === 'ANNOUNCEMENT') return '公告';
  if (t === 'FEEDBACK') return '反馈';
  if (t === 'REFUND') return '退款';
  if (t === 'BALANCE_REFUND') return '退余额';
  if (t === 'INVOICE') return '发票';
  if (t === 'FAULT_REPORT') return '报修';
  if (t === 'OPS_MANUAL') return '通知';
  return '';
}
