import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import {
  clearDismissedTodos,
  countDismissedTodos,
  dismissTodoItem,
  filterDismissedTodos,
  todoItemKey
} from './todo-dismiss';

function createStorageMock() {
  const store = new Map<string, string>();
  return {
    store,
    getStorageSync: vi.fn((key: string) => store.get(key) || ''),
    setStorageSync: vi.fn((key: string, value: string) => {
      store.set(key, value);
    }),
    removeStorageSync: vi.fn((key: string) => {
      store.delete(key);
    })
  };
}

describe('todo-dismiss · 右滑删除本地持久化', () => {
  let storage: ReturnType<typeof createStorageMock>;

  beforeEach(() => {
    storage = createStorageMock();
    vi.stubGlobal('uni', storage);
  });

  afterEach(() => {
    vi.unstubAllGlobals();
  });

  it('按异常 ID / 工单 ID 生成稳定键，与列表顺序无关', () => {
    expect(todoItemKey({ exceptionId: 'EX-1', type: 'DEVICE_FAULT', title: 'A' })).toBe('E:EX-1');
    expect(todoItemKey({ ticketId: 'TK-9', type: 'DISPUTE', title: 'B' })).toBe('T:TK-9');
    expect(todoItemKey({ type: 'EXPIRY', deviceId: ' d1 ', title: '临期 3 件' })).toBe(
      'K:EXPIRY|D1|临期 3 件|'
    );
    // 同柜同标题不同批次（detail 不同）键必须分开，隐藏一条不藏另一条
    expect(
      todoItemKey({ type: 'EXPIRY', deviceId: 'd1', title: '临期 3 件', detail: 'd1 · B1' })
    ).not.toBe(
      todoItemKey({ type: 'EXPIRY', deviceId: 'd1', title: '临期 3 件', detail: 'd1 · B2' })
    );
  });

  it('删除后重新 load 仍被过滤（10 秒自动刷新不会复活）', () => {
    const rows = [
      { exceptionId: 'EX-1', type: 'DEVICE_FAULT', title: 'A' },
      { exceptionId: 'EX-2', type: 'DISPUTE', title: 'B' }
    ];
    expect(filterDismissedTodos(rows)).toHaveLength(2);
    dismissTodoItem(todoItemKey(rows[0]));
    expect(filterDismissedTodos(rows).map((r) => r.exceptionId)).toEqual(['EX-2']);
    // 模拟页面重新拉取
    expect(filterDismissedTodos([...rows]).map((r) => r.exceptionId)).toEqual(['EX-2']);
  });

  it('storage 内容损坏时降级为不过滤，不抛错', () => {
    storage.store.set('merchant_todo_dismissed_v1', '{broken');
    expect(filterDismissedTodos([{ exceptionId: 'EX-1' }])).toHaveLength(1);
    expect(() => dismissTodoItem('E:EX-1')).not.toThrow();
  });

  it('恢复已隐藏：count 与 clear 清空本地隐藏记录，行重新可见', () => {
    const rows = [
      { exceptionId: 'EX-1', type: 'LOW_STOCK', title: 'A' },
      { exceptionId: 'EX-2', type: 'EXPIRY', title: 'B' }
    ];
    dismissTodoItem(todoItemKey(rows[0]));
    expect(countDismissedTodos()).toBe(1);
    expect(filterDismissedTodos(rows)).toHaveLength(1);

    expect(clearDismissedTodos()).toBe(1);
    expect(countDismissedTodos()).toBe(0);
    expect(filterDismissedTodos(rows)).toHaveLength(2);
  });
});
