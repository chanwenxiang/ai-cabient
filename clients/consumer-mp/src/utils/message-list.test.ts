import { describe, expect, it } from 'vitest';
import type { OpenApiNotificationDto } from '@aicabinet/shared-types';
import { dedupeNotifications, resolveConsumerMsgFilter } from './message-list';

function msg(partial: Partial<OpenApiNotificationDto> = {}): OpenApiNotificationDto {
  return {
    id: 1,
    title: '订单已支付',
    body: '支付成功',
    bizType: 'ORDER',
    bizId: 'o1',
    read: false,
    createdAt: '2026-12-27T04:00:00.000Z',
    ...partial
  } as OpenApiNotificationDto;
}

describe('dedupeNotifications', () => {
  it('同一 id 只保留第一条', () => {
    expect(dedupeNotifications([msg(), msg(), msg({ id: 2 })]).map((m) => m.id)).toEqual([1, 2]);
  });

  it('无 id 时内容完全一致才判重，内容不同全部保留', () => {
    const anon = msg({ id: undefined });
    const rows = dedupeNotifications([anon, { ...anon }, msg({ id: undefined, body: '另一条' })]);
    expect(rows).toHaveLength(2);
  });

  it('空列表返回空列表', () => {
    expect(dedupeNotifications([])).toEqual([]);
  });
});

describe('resolveConsumerMsgFilter', () => {
  it('all/unread 大小写都能命中（原实现转大写后与小写键比对永远不命中）', () => {
    expect(resolveConsumerMsgFilter('unread')).toBe('unread');
    expect(resolveConsumerMsgFilter('UNREAD')).toBe('unread');
    expect(resolveConsumerMsgFilter('all')).toBe('all');
  });

  it('业务类型命中对应档位，活动/公告归入其他', () => {
    expect(resolveConsumerMsgFilter('ORDER')).toBe('ORDER');
    expect(resolveConsumerMsgFilter('coupon')).toBe('COUPON');
    expect(resolveConsumerMsgFilter('ANNOUNCEMENT')).toBe('OTHER');
    expect(resolveConsumerMsgFilter('CAMPAIGN')).toBe('OTHER');
    expect(resolveConsumerMsgFilter('FEEDBACK')).toBe('OTHER');
  });

  it('空值与未知值返回 null（由调用方回退记忆档位）', () => {
    expect(resolveConsumerMsgFilter('')).toBeNull();
    expect(resolveConsumerMsgFilter('whatever')).toBeNull();
  });
});
