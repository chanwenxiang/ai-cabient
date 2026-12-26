import { describe, expect, it } from 'vitest';
import { canReassignReplenishmentTask } from './replenishment-reassign';

describe('canReassignReplenishmentTask', () => {
  it('仅开放状态可转派（与后端 isFulfillableStatus 同口径）', () => {
    for (const s of ['PENDING', 'IN_PROGRESS', 'PLANNED']) {
      expect(canReassignReplenishmentTask(s)).toBe(true);
    }
  });

  it('终态与未知状态不显示转派入口', () => {
    for (const s of ['COMPLETED', 'CANCELLED', '', null, undefined]) {
      expect(canReassignReplenishmentTask(s)).toBe(false);
    }
  });
});
