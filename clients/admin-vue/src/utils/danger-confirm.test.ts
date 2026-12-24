import { describe, expect, it } from 'vitest';
import { buildDangerConfirmText } from '@/utils/danger-confirm';

describe('buildDangerConfirmText', () => {
  it('includes action, target, amount and consequence', () => {
    const text = buildDangerConfirmText({
      action: '全额退款',
      target: '订单 ORD-1',
      amountText: '¥12.30',
      consequence: '将原路退回，库存不回库。'
    });
    expect(text).toContain('订单 ORD-1');
    expect(text).toContain('「全额退款」');
    expect(text).toContain('金额 ¥12.30');
    expect(text).toContain('库存不回库');
    expect(text).toContain('不可撤销');
  });

  it('omits amount segment when not provided and marks recoverable', () => {
    const text = buildDangerConfirmText({
      action: '关闭争议',
      target: '争议工单 T-1',
      consequence: '关闭后仍可重开。',
      recoverable: true
    });
    expect(text).not.toContain('金额');
    expect(text).toContain('仍可恢复');
  });
});
