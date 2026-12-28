import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { mergeExceptionRowsById, exceptionPageCount } from './exception-pages';
import { readFilterMemory, writeFilterMemory } from './filter-memory';
import {
  consumeAlertsKpiHandoff,
  writeAlertsKpiHandoff,
  ALERTS_KPI_HANDOFF_KEY
} from './alerts-kpi-handoff';
import { dismissTodoItem, filterDismissedTodos, todoItemKey } from './todo-dismiss';
import { mergeTodoItems, sortTodoItems } from './todo-list';

function storageMock() {
  const store = new Map<string, unknown>();
  return {
    store,
    getStorageSync: vi.fn((key: string) => store.get(key) ?? ''),
    setStorageSync: vi.fn((key: string, value: unknown) => {
      store.set(key, value);
    }),
    removeStorageSync: vi.fn((key: string) => {
      store.delete(key);
    })
  };
}

describe('商户登录/消息/待办/共享层 2026-12-28 回归', () => {
  let storage: ReturnType<typeof storageMock>;
  beforeEach(() => {
    storage = storageMock();
    vi.stubGlobal('uni', storage);
  });
  afterEach(() => {
    vi.unstubAllGlobals();
    vi.useRealTimers();
  });

  it('异常合并保留无 exceptionId 的行，同 id 后到覆盖', () => {
    const rows = mergeExceptionRowsById(
      [{ exceptionId: 'E1', title: 'open' }, { title: 'no-id' }],
      [{ exceptionId: 'E1', title: 'processing' }]
    );
    expect(rows).toHaveLength(2);
    expect(rows[0].title).toBe('processing');
    expect(rows[1].title).toBe('no-id');
    expect(exceptionPageCount({ total: 10, pageSize: Number.NaN, maxPages: Number.NaN })).toBe(1);
  });

  it('筛选记忆按账号隔离，换账号读不到上一账号筛选', () => {
    storage.store.set('merchant_user_id', 'u1');
    writeFilterMemory('merchant_messages_filter', { filter: 'unread' });
    expect(readFilterMemory('merchant_messages_filter')).toEqual({ filter: 'unread' });
    storage.store.set('merchant_user_id', 'u2');
    expect(readFilterMemory('merchant_messages_filter')).toEqual({});
  });

  it('待办隐藏按账号隔离', () => {
    const rows = [{ exceptionId: 'EX-1', type: 'LOW_STOCK', title: 'A' }];
    storage.store.set('merchant_user_id', 'u1');
    dismissTodoItem(todoItemKey(rows[0]));
    expect(filterDismissedTodos(rows)).toHaveLength(0);
    storage.store.set('merchant_user_id', 'u2');
    expect(filterDismissedTodos(rows)).toHaveLength(1);
  });

  it('待办交接过期/换账号不生效', () => {
    storage.store.set('merchant_user_id', 'u1');
    writeAlertsKpiHandoff('stock', 'D1');
    expect(consumeAlertsKpiHandoff()).toEqual({ category: 'stock', deviceId: 'D1' });
    writeAlertsKpiHandoff('stock', 'D1');
    storage.store.set('merchant_user_id', 'u2');
    expect(consumeAlertsKpiHandoff()).toBeNull();
    storage.store.set(
      ALERTS_KPI_HANDOFF_KEY,
      JSON.stringify({ category: 'stock', deviceId: 'D1', uid: 'u2', at: Date.now() - 6 * 60_000 })
    );
    expect(consumeAlertsKpiHandoff()).toBeNull();
  });

  it('临期同柜同 SKU 同数量不同批次不被去重吞掉，数量缺失不显示假 0', () => {
    const items = mergeTodoItems({
      expiryRows: [
        {
          deviceId: 'D1',
          skuId: 'S1',
          batchNo: 'B1',
          quantity: 3,
          reason: 'EXPIRED',
          status: 'OPEN'
        },
        {
          deviceId: 'D1',
          skuId: 'S1',
          batchNo: 'B2',
          quantity: 3,
          reason: 'EXPIRED',
          status: 'OPEN'
        },
        { deviceId: 'D1', skuId: 'S2', batchNo: 'B3', reason: 'EXPIRED', status: 'OPEN' }
      ]
    });
    expect(items).toHaveLength(3);
    expect(items[2].title).toContain('数量未知');
  });

  it('待办排序非法 updatedAt 不产生 NaN 比较', () => {
    const sorted = sortTodoItems([
      { type: 'A', typeLabel: '', title: 'b', detail: '', updatedAt: 'not-a-date' },
      { type: 'A', typeLabel: '', title: 'a', detail: '', updatedAt: '2026-12-28T00:00:00Z' }
    ]);
    expect(sorted.map((i) => i.title)).toEqual(['a', 'b']);
  });
});
