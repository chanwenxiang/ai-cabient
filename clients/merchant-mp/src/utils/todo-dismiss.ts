/**
 * 商户端「右滑删除待办」的本地持久化（2026-12-23）。
 *
 * <p>待办由后端 OPEN 异常持续派发，且待办页每 10 秒静默刷新；只在内存里移除会被下一轮拉回。
 * 这里按稳定业务键记在本设备 storage，刷新/重进不复现，同时**不改动后端异常状态**
 * ——运营后台仍可追查，避免商户单方删除掩盖设备故障或资金风险。
 *
 * <p>保留 30 天、最多 200 条，过期/超限自动回收，避免 storage 无限增长。
 */
const STORAGE_KEY = 'merchant_todo_dismissed_v1';
const MAX_DISMISSED = 200;
const TTL_MS = 30 * 24 * 60 * 60 * 1000;

export type DismissableTodo = {
  type?: string;
  deviceId?: string;
  ticketId?: string;
  exceptionId?: string;
  title?: string;
};

/** 与 mergeTodoItems 去重键同源，保证刷新后同一条待办键稳定。 */
export function todoItemKey(item: DismissableTodo): string {
  if (item.exceptionId) return `E:${item.exceptionId}`;
  if (item.ticketId) return `T:${item.ticketId}`;
  return `K:${String(item.type || '').toUpperCase()}|${String(item.deviceId || '')
    .trim()
    .toUpperCase()}|${String(item.title || '').trim()}`;
}

function readDismissed(): Record<string, number> {
  if (typeof uni === 'undefined' || typeof uni.getStorageSync !== 'function') return {};
  try {
    const raw = uni.getStorageSync(STORAGE_KEY);
    const parsed = raw ? JSON.parse(String(raw)) : null;
    if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) return {};
    const now = Date.now();
    const out: Record<string, number> = {};
    for (const [key, at] of Object.entries(parsed)) {
      if (typeof at === 'number' && Number.isFinite(at) && now - at < TTL_MS) out[key] = at;
    }
    return out;
  } catch {
    return {};
  }
}

function writeDismissed(map: Record<string, number>): void {
  if (typeof uni === 'undefined' || typeof uni.setStorageSync !== 'function') return;
  try {
    const kept = Object.entries(map)
      .sort((a, b) => b[1] - a[1])
      .slice(0, MAX_DISMISSED);
    uni.setStorageSync(STORAGE_KEY, JSON.stringify(Object.fromEntries(kept)));
  } catch {
    // storage 满或不可用时静默降级：本轮仍从当前列表移除，不阻断用户操作
  }
}

export function dismissTodoItem(key: string): void {
  const trimmed = String(key || '').trim();
  if (!trimmed) return;
  const map = readDismissed();
  map[trimmed] = Date.now();
  writeDismissed(map);
}

/** 已隐藏（未过期）的待办条数，供页面展示「恢复已隐藏」入口。 */
export function countDismissedTodos(): number {
  return Object.keys(readDismissed()).length;
}

/** 恢复所有已隐藏待办（清空本地隐藏记录）；返回清除的条数。 */
export function clearDismissedTodos(): number {
  const cleared = countDismissedTodos();
  if (typeof uni === 'undefined') return 0;
  try {
    if (typeof uni.removeStorageSync === 'function') {
      uni.removeStorageSync(STORAGE_KEY);
    } else if (typeof uni.setStorageSync === 'function') {
      uni.setStorageSync(STORAGE_KEY, '{}');
    }
  } catch {
    // storage 不可用时静默：本轮内存刷新仍按未隐藏展示
  }
  return cleared;
}

export function filterDismissedTodos<T extends DismissableTodo>(items: T[]): T[] {
  const dismissed = readDismissed();
  const keys = Object.keys(dismissed);
  if (!keys.length) return items;
  const set = new Set(keys);
  return items.filter((item) => !set.has(todoItemKey(item)));
}
