import { describe, expect, it } from 'vitest';
import { canCancelPurchaseOrder } from './purchase-order-cancel';

describe('canCancelPurchaseOrder', () => {
  it('有编辑权限时待审批/已创建可取消（撤回不依赖审批待办归属）', () => {
    expect(canCancelPurchaseOrder('PENDING_APPROVAL', true)).toBe(true);
    expect(canCancelPurchaseOrder('CREATED', true)).toBe(true);
  });

  it('已收货/已取消等状态不可取消', () => {
    const statuses = ['PARTIAL_RECEIVED', 'RECEIVED', 'CANCELLED', 'REJECTED', '', null, undefined];
    for (const status of statuses) {
      expect(canCancelPurchaseOrder(status, true)).toBe(false);
    }
  });

  it('无编辑权限时任何状态都不展示取消入口', () => {
    expect(canCancelPurchaseOrder('PENDING_APPROVAL', false)).toBe(false);
    expect(canCancelPurchaseOrder('CREATED', false)).toBe(false);
  });
});
