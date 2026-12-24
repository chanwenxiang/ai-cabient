import { describe, expect, it } from 'vitest';
import { disputeQueueProgress, nextDisputeInQueue } from './dispute-queue';

const terminal = (s?: string) => s === 'RESOLVED' || s === 'CLOSED';
const list = [
  { ticketId: 'A', status: 'OPEN' },
  { ticketId: 'B', status: 'RESOLVED' },
  { ticketId: 'C', status: 'OPEN' },
  { ticketId: 'D', status: 'OPEN' }
];

describe('nextDisputeInQueue（B12 队列模式）', () => {
  it('跳过终态取下一条', () => {
    expect(nextDisputeInQueue(list, 'A', terminal)?.ticketId).toBe('C');
    expect(nextDisputeInQueue(list, 'C', terminal)?.ticketId).toBe('D');
  });

  it('队列处理完返回 null；当前不在列表取第一条未终态', () => {
    expect(nextDisputeInQueue(list, 'D', terminal)).toBeNull();
    expect(nextDisputeInQueue(list, 'X', terminal)?.ticketId).toBe('A');
  });

  it('进度只数未终态', () => {
    expect(disputeQueueProgress(list, 'C', terminal)).toBe('队列第 2 / 3 条待处理');
    expect(disputeQueueProgress([], 'A', terminal)).toBe('');
  });
});
