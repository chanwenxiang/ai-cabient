import { describe, expect, it } from 'vitest';
import type { OpenApiNotificationDto } from '@aicabinet/shared-types';
import {
  MAX_MESSAGE_BODIES,
  buildMessageDayGroups,
  dedupeNotifications,
  markableMessageItems,
  messageDayKey,
  messageDayLabel
} from './message-groups';

/**
 * MA-511 ③（2026-12-06 UI 审查）：消息中心按日聚合。
 *
 * <p>只重排展示：已读、跳转仍落在每一条消息上。时间串取「正午」附近，
 * 让用例在 UTC（CI）与 UTC+8（本机）下落在同一个日历日。
 */
let seq = 0;
function msg(partial: Partial<OpenApiNotificationDto> = {}): OpenApiNotificationDto {
  seq += 1;
  return {
    id: seq,
    title: '经营日报',
    body: '销售额 0.00 元',
    bizType: 'DAILY_INCOME',
    bizId: '2026-12-05',
    recipientMerchantId: 'M1',
    read: false,
    createdAt: '2026-12-05T04:00:00.000Z',
    ...partial
  } as OpenApiNotificationDto;
}

const NOW = new Date('2026-12-07T04:00:00.000Z');

describe('messageDayLabel · 日期标签', () => {
  it('今天 / 昨天 / 当年只写月日 / 跨年带年份', () => {
    expect(messageDayLabel('2026-12-07', NOW)).toBe('今天');
    expect(messageDayLabel('2026-12-06', NOW)).toBe('昨天');
    expect(messageDayLabel('2026-12-05', NOW)).toBe('12月5日');
    expect(messageDayLabel('2025-12-31', NOW)).toBe('2025年12月31日');
  });

  it('空日期键没有标签（页面不渲染分组标题）', () => {
    expect(messageDayLabel('', NOW)).toBe('');
  });

  it('「今天/昨天」按东八区判定：UTC 设备下北京 00:30 已算新的一天', () => {
    const shanghaiMidnight = new Date('2026-12-10T16:30:00.000Z'); // 北京 12-11 00:30
    expect(messageDayLabel('2026-12-11', shanghaiMidnight)).toBe('今天');
    expect(messageDayLabel('2026-12-10', shanghaiMidnight)).toBe('昨天');
    expect(messageDayLabel('2026-11-30', shanghaiMidnight)).toBe('11月30日');
  });
});

describe('messageDayKey · 东八区日期键', () => {
  it('按东八区取日历日，不随设备时区漂移', () => {
    // 04:00Z = 北京 12:00，两种口径同日
    expect(messageDayKey('2026-12-05T04:00:00.000Z')).toBe('2026-12-05');
    // 16:30Z = 北京次日 00:30：设备在 UTC 时区时本地日仍是 12-10，
    // 而展示层 formatDateTimeMinute 已显示 12-11 —— 分组必须与展示同口径（MA-579）
    expect(messageDayKey('2026-12-10T16:30:00.000Z')).toBe('2026-12-11');
    expect(messageDayKey('2026-12-10T15:59:59.000Z')).toBe('2026-12-10');
  });

  it('缺失或无法解析的时间归入未知分组', () => {
    expect(messageDayKey(undefined)).toBe('');
    expect(messageDayKey('')).toBe('');
    expect(messageDayKey('不是时间')).toBe('');
  });
});

describe('buildMessageDayGroups · 按日聚合', () => {
  it('空列表得到空结果', () => {
    expect(buildMessageDayGroups([], { now: NOW })).toEqual([]);
  });

  it('按天分组并带日期标签，组内保持传入顺序', () => {
    const groups = buildMessageDayGroups(
      [
        msg({ id: 1, bizId: 'a', createdAt: '2026-12-07T04:00:00.000Z' }),
        msg({ id: 2, bizId: 'b', createdAt: '2026-12-06T04:00:00.000Z' }),
        msg({ id: 3, bizId: 'c', createdAt: '2026-12-05T04:00:00.000Z' })
      ],
      { now: NOW }
    );
    expect(groups.map((g) => g.dayLabel)).toEqual(['今天', '昨天', '12月5日']);
    expect(groups.map((g) => g.rows.map((r) => r.lead.id))).toEqual([[1], [2], [3]]);
  });

  it('同一天、同类型、同标题、同业务编号并成一行，两条正文都保留', () => {
    // 接口顺序为时间倒序：最新一条在前
    const [group] = buildMessageDayGroups(
      [
        msg({ id: 9, body: '无关消息', bizId: 'x', createdAt: '2026-12-06T04:40:00.000Z' }),
        msg({
          id: 10,
          body: '2026年12月5日 销售额 0.00 元；费用 0.00 元',
          createdAt: '2026-12-06T04:30:00.000Z'
        }),
        msg({ id: 11, body: '2026年12月5日 销售额 0.00 元', createdAt: '2026-12-06T04:00:00.000Z' })
      ],
      { now: NOW }
    );
    // 同一天两条日报合成一行，且停在最新一条所在的位置；无关消息不参与
    expect(group.rows.map((r) => r.lead.id)).toEqual([9, 10]);
    expect(group.rows[1].items.map((m) => m.id)).toEqual([10, 11]);
    expect(group.rows[1].bodies).toEqual([
      '2026年12月5日 销售额 0.00 元；费用 0.00 元',
      '2026年12月5日 销售额 0.00 元'
    ]);
  });

  it('正文完全相同的重复通知只展示一次', () => {
    const [group] = buildMessageDayGroups(
      [
        msg({ id: 21, body: '已到账', bizId: 'w', createdAt: '2026-12-06T04:00:00.000Z' }),
        msg({ id: 20, body: '已到账', bizId: 'w', createdAt: '2026-12-06T04:00:01.000Z' })
      ],
      { now: NOW }
    );
    expect(group.rows).toHaveLength(1);
    expect(group.rows[0].items).toHaveLength(2);
    expect(group.rows[0].bodies).toEqual(['已到账']);
    expect(group.rows[0].hiddenBodies).toBe(0);
  });

  it('同标题但业务编号不同（同一日的多笔提现）不合并', () => {
    const [group] = buildMessageDayGroups(
      [
        msg({ id: 31, bizId: 'w1', createdAt: '2026-12-06T04:00:00.000Z' }),
        msg({ id: 30, bizId: 'w2', createdAt: '2026-12-06T04:00:01.000Z' })
      ],
      { now: NOW }
    );
    expect(group.rows.map((r) => r.lead.id)).toEqual([31, 30]);
  });

  it('同一个业务对象跨天出现不合并', () => {
    const groups = buildMessageDayGroups(
      [
        msg({ id: 41, createdAt: '2026-12-07T04:00:00.000Z' }),
        msg({ id: 40, createdAt: '2026-12-06T04:00:00.000Z' })
      ],
      { now: NOW }
    );
    expect(groups.map((g) => g.rows.length)).toEqual([1, 1]);
  });

  it('任一条未读整行即算未读；全部已读才是已读', () => {
    const mixed = buildMessageDayGroups(
      [
        msg({ id: 51, read: true, createdAt: '2026-12-06T04:00:00.000Z' }),
        msg({ id: 50, read: false, createdAt: '2026-12-06T04:00:01.000Z' })
      ],
      { now: NOW }
    );
    const allRead = buildMessageDayGroups(
      [
        msg({ id: 61, read: true, createdAt: '2026-12-06T04:00:00.000Z' }),
        msg({ id: 60, read: true, createdAt: '2026-12-06T04:00:01.000Z' })
      ],
      { now: NOW }
    );
    expect(mixed[0].rows[0].unread).toBe(true);
    expect(allRead[0].rows[0].unread).toBe(false);
  });

  it(`正文互不相同时最多展示 ${MAX_MESSAGE_BODIES} 条，其余计入 hiddenBodies`, () => {
    const [group] = buildMessageDayGroups(
      Array.from({ length: 5 }, (_, i) =>
        msg({ id: 70 + i, body: `第 ${i} 条`, createdAt: '2026-12-06T04:00:00.000Z' })
      ),
      { now: NOW }
    );
    expect(group.rows[0].items).toHaveLength(5);
    expect(group.rows[0].bodies).toEqual(['第 0 条', '第 1 条', '第 2 条']);
    expect(group.rows[0].hiddenBodies).toBe(2);
  });

  it('正文转写函数只作用于展示文案', () => {
    const [group] = buildMessageDayGroups([msg({ id: 80, body: 'BL-abc123' })], {
      now: NOW,
      bodyOf: (m) => `【${String(m.body)}】`
    });
    expect(group.rows[0].bodies).toEqual(['【BL-abc123】']);
  });

  it('同一 id 重复出现只保留一条（列表不重复、未读不翻倍）', () => {
    const dup = msg({ id: 95, createdAt: '2026-12-06T04:00:00.000Z' });
    expect(dedupeNotifications([dup, { ...dup }, msg({ id: 96 })]).map((m) => m.id)).toEqual([
      95, 96
    ]);
    const groups = buildMessageDayGroups([dup, { ...dup }], { now: NOW });
    expect(groups[0].rows[0].items).toHaveLength(1);
  });

  it('无 bizId 的同名通知不合并（无法证明是同一业务对象）', () => {
    const groups = buildMessageDayGroups(
      [
        msg({
          id: 97,
          bizId: '',
          title: '系统通知',
          body: '甲',
          createdAt: '2026-12-06T04:00:00.000Z'
        }),
        msg({
          id: 98,
          bizId: undefined,
          title: '系统通知',
          body: '乙',
          createdAt: '2026-12-06T04:00:01.000Z'
        })
      ],
      { now: NOW }
    );
    expect(groups[0].rows.map((r) => r.lead.id)).toEqual([97, 98]);
  });

  it('未知日期即使排在接口前面也落到最后', () => {
    const groups = buildMessageDayGroups(
      [
        msg({ id: 99, createdAt: undefined }),
        msg({ id: 100, createdAt: '2026-12-06T04:00:00.000Z' })
      ],
      { now: NOW }
    );
    expect(groups.map((g) => g.dayLabel)).toEqual(['昨天', '']);
  });

  it('无法确定日期的消息排在最后，分组没有标签', () => {
    const groups = buildMessageDayGroups(
      [
        msg({ id: 91, createdAt: '2026-12-06T04:00:00.000Z' }),
        msg({ id: 90, createdAt: undefined })
      ],
      { now: NOW }
    );
    expect(groups.map((g) => g.dayLabel)).toEqual(['昨天', '']);
    expect(groups[1].rows[0].lead.id).toBe(90);
  });

  it('多商户同 bizId 不串行：聚合键含商户维度', () => {
    const groups = buildMessageDayGroups(
      [
        msg({ id: 201, recipientMerchantId: 'M1', body: '甲店日报' }),
        msg({ id: 202, recipientMerchantId: 'M2', body: '乙店日报' }),
        msg({ id: 203, recipientMerchantId: 'M1', body: '甲店净入账' })
      ],
      { now: NOW }
    );
    expect(groups).toHaveLength(1);
    expect(groups[0].rows).toHaveLength(2);
    expect(groups[0].rows[0].items.map((m) => m.id)).toEqual([201, 203]);
    expect(groups[0].rows[1].items.map((m) => m.id)).toEqual([202]);
  });
});

describe('buildMessageDayGroups · 缺商户维度不聚合（中危串号误标已读）', () => {
  it('recipientMerchantId 缺失时同 bizId 也独立成行', () => {
    const groups = buildMessageDayGroups(
      [
        msg({ id: 301, recipientMerchantId: undefined, body: '甲店日报' }),
        msg({ id: 302, recipientMerchantId: undefined, body: '乙店日报' }),
        msg({ id: 303, recipientMerchantId: '', body: '丙店日报' })
      ],
      { now: NOW }
    );
    const rows = groups.flatMap((g) => g.rows);
    expect(rows).toHaveLength(3);
    expect(rows.every((r) => r.items.length === 1)).toBe(true);
  });

  it('聚合行只标展示正文对应的条目，折叠正文不误标已读', () => {
    const groups = buildMessageDayGroups(
      [
        msg({ id: 401, body: '正文一' }),
        msg({ id: 402, body: '正文二' }),
        msg({ id: 403, body: '正文三' }),
        msg({ id: 404, body: '正文一' })
      ],
      { now: NOW }
    );
    const row = groups[0].rows[0];
    expect(row.items).toHaveLength(4);
    // 页面展示前 2 条正文：401/404（正文一）+402 可标，403（折叠）不可标
    expect(markableMessageItems(row, 2).map((m) => m.id)).toEqual([401, 402, 404]);
  });
});
