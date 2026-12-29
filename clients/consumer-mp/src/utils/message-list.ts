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
