import { describe, expect, it } from 'vitest';
import {
  canRateDispute,
  canRateFeedback,
  extractRejectReason,
  extractSatisfactionRating,
  extractSupportMessages,
  feedbackUnreadState,
  supportContactFromConfig,
  wechatKfSessionFrom
} from './support-service';

describe('微信客服 session-from 上下文', () => {
  it('只带订单/争议标识，清洗异常字符', () => {
    expect(wechatKfSessionFrom('order', 'ORD-1')).toBe('mp_order:ORD-1');
    expect(wechatKfSessionFrom('dispute', 'T 1/2')).toBe('mp_dispute:T12');
    expect(wechatKfSessionFrom('order', '')).toBe('mp_order');
    expect(wechatKfSessionFrom('dispute-session', 'S_1')).toBe('mp_dispute_session:S_1');
  });
});

describe('support-service 消息串归一化', () => {
  it('区分平台/商户/我的消息并保留追加顺序', () => {
    const list = extractSupportMessages({
      messages: [
        { id: 1, sender: 'CONSUMER', content: '少了一瓶水', createdAt: '2026-12-24T10:00:00' },
        { id: 2, sender: 'MERCHANT', content: '正在核对库存', createdAt: '2026-12-24T11:00:00' },
        {
          id: 3,
          sender: 'PLATFORM',
          content: '已退款',
          createdAt: '2026-12-24T12:00:00',
          unread: true
        }
      ]
    });
    expect(list.map((m) => m.kind)).toEqual(['mine', 'merchant', 'platform']);
    expect(list.map((m) => m.senderLabel)).toEqual(['我', '商户', '平台客服']);
    expect(list[2].unread).toBe(true);
  });

  it('旧反馈单条 reply 合成平台消息；replies 追加列表优先', () => {
    expect(
      extractSupportMessages({ reply: '已处理', handledAt: '2026-12-24T12:00:00' })
    ).toHaveLength(1);
    const list = extractSupportMessages({
      reply: '旧回复',
      replies: [
        { sender: 'PLATFORM', content: '第一条' },
        { sender: 'PLATFORM', content: '第二条' }
      ]
    });
    expect(list.map((m) => m.content)).toEqual(['第一条', '第二条']);
  });

  it('驳回理由多字段名可取', () => {
    expect(extractRejectReason({ rejectReason: '录像显示已取走' })).toBe('录像显示已取走');
    expect(extractRejectReason({})).toBe('');
  });
});

describe('support-service 评价门槛', () => {
  it('争议仅结案可评价', () => {
    expect(canRateDispute('RESOLVED')).toBe(true);
    expect(canRateDispute('CLOSED')).toBe(true);
    expect(canRateDispute('OPEN')).toBe(false);
  });

  it('反馈已回复/已处理可评价，未回复不可', () => {
    expect(canRateFeedback({ status: 'REPLIED' })).toBe(true);
    expect(canRateFeedback({ status: 'HANDLED' })).toBe(true);
    expect(canRateFeedback({ status: 'PENDING' })).toBe(false);
    expect(canRateFeedback({ status: 'PENDING', reply: '已跟进' })).toBe(true);
  });

  it('已评价只读数据可提取，非法星级视为未评价', () => {
    expect(extractSatisfactionRating({ rating: 5, ratingComment: '很快' })).toEqual({
      rating: 5,
      comment: '很快'
    });
    expect(extractSatisfactionRating({ satisfaction: { rating: 4, comment: '还行' } })).toEqual({
      rating: 4,
      comment: '还行'
    });
    expect(extractSatisfactionRating({ rating: 9 })).toBeNull();
    expect(extractSatisfactionRating({})).toBeNull();
    // 反馈双口径：提交评分 rating 不得冒充满意度，未评价（null）必须可评价
    expect(extractSatisfactionRating({ rating: 5, satisfactionRating: null })).toBeNull();
    expect(
      extractSatisfactionRating({ rating: 1, satisfactionRating: 4, satisfactionComment: '已解决' })
    ).toEqual({ rating: 4, comment: '已解决' });
  });
});

describe('support-service 未读与客服配置', () => {
  it('新回复未读，本地已读覆盖后不再亮', () => {
    const item = {
      replies: [{ sender: 'PLATFORM', content: '回复', createdAt: '2026-12-24T12:00:00' }]
    };
    expect(feedbackUnreadState(item, '').unread).toBe(true);
    expect(feedbackUnreadState(item, '2026-12-24T12:00:00').unread).toBe(false);
    expect(feedbackUnreadState({ status: 'PENDING' }, '').unread).toBe(false);
  });

  it('电话/工作时间只认配置，无配置不编造', () => {
    expect(supportContactFromConfig({})).toEqual({ phone: '', dial: '', hours: '' });
    expect(
      supportContactFromConfig({ servicePhone: '123-456', serviceHours: '每天 9:00-21:00' })
    ).toEqual({ phone: '123-456', dial: '123456', hours: '每天 9:00-21:00' });
  });
});
