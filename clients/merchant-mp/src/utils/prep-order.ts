/**
 * 备货单「已生成」的柜机排序：按本柜最近一张补货任务的创建时间（后端 lastTaskAt）正/倒序，
 * 时间相同（或后端没带时间）时按编码兜底，保证两次渲染顺序一致。
 */
export type PrepOrderDir = 'asc' | 'desc';

interface TimedDevice {
  deviceId?: string | null;
  lastTaskAt?: string | number | null;
}

export function taskTimeMs(group: TimedDevice): number {
  const raw = group.lastTaskAt;
  const ms = raw == null ? 0 : new Date(raw).getTime();
  return Number.isFinite(ms) ? ms : 0;
}

export function sortByGeneratedTime<T extends TimedDevice>(groups: T[], dir: PrepOrderDir): T[] {
  const sign = dir === 'asc' ? 1 : -1;
  return [...groups].sort(
    (a, b) =>
      (taskTimeMs(a) - taskTimeMs(b)) * sign ||
      String(a.deviceId ?? '').localeCompare(String(b.deviceId ?? ''))
  );
}

interface TimedPrepOrder {
  deviceId?: string | null;
  generatedAt?: string | number | null;
}

export function prepOrderGeneratedMs(order: TimedPrepOrder): number {
  const raw = order.generatedAt;
  const ms = raw == null ? 0 : new Date(raw).getTime();
  return Number.isFinite(ms) ? ms : 0;
}

/**
 * 备货单卡片排序：按单据自身的生成时间正/倒序，时间相同（或后端没带时间）按柜机编码兜底。
 * 与 {@link sortByGeneratedTime}（按柜聚合补货任务的 lastTaskAt）分开——「已生成」页签的
 * 主视图是备货单卡片，排序开关必须作用在它上面，否则点排序看起来毫无反应。
 */
export function sortByGeneratedAt<T extends TimedPrepOrder>(orders: T[], dir: PrepOrderDir): T[] {
  const sign = dir === 'asc' ? 1 : -1;
  return [...orders].sort(
    (a, b) =>
      (prepOrderGeneratedMs(a) - prepOrderGeneratedMs(b)) * sign ||
      String(a.deviceId ?? '').localeCompare(String(b.deviceId ?? ''))
  );
}

export interface PrepPickOrder {
  prepOrderId?: number | string | null;
  deviceId?: string | null;
  deviceName?: string | null;
  status?: string | null;
}

/** 按当前列表裁剪批量锁定勾选：已锁定/撤销/消失/切组织后的旧勾选一律剔除。 */
export function prunePickedPrepIds(picked: number[], orders: PrepPickOrder[]): number[] {
  const draftIds = new Set(
    orders
      .filter((o) => o.status === 'DRAFT' && Number(o.prepOrderId) > 0)
      .map((o) => Number(o.prepOrderId))
  );
  return [...new Set(picked.map(Number))].filter((id) => draftIds.has(id));
}

/** 提交前以最新列表校验勾选，返回仍可锁定的单与已失效的勾选 id。 */
export function batchLockTargets(
  picked: number[],
  orders: PrepPickOrder[]
): { targets: PrepPickOrder[]; staleIds: number[] } {
  const kept = prunePickedPrepIds(picked, orders);
  const keptSet = new Set(kept);
  const byId = new Map(orders.map((o) => [Number(o.prepOrderId), o]));
  return {
    targets: kept.map((id) => byId.get(id)).filter((o): o is PrepPickOrder => Boolean(o)),
    staleIds: [...new Set(picked.map(Number))].filter((id) => id > 0 && !keptSet.has(id))
  };
}

/** 未知状态明示待确认，不得默认「待锁定」诱导批量锁定。 */
export function prepOrderStatusLabel(status?: string | null): string {
  if (status === 'COMPLETED') return '已备货';
  if (status === 'LOCKED') return '已锁定';
  if (status === 'CANCELLED') return '已撤销';
  if (status === 'DRAFT') return '待锁定';
  return '状态待确认';
}

export function prepTaskStatusLabel(status?: string | null): string {
  if (status === 'COMPLETED') return '已完成';
  if (status === 'CANCELLED') return '已取消';
  if (status === 'IN_PROGRESS') return '进行中';
  if (status === 'PENDING' || status === 'ASSIGNED') return '待开始';
  return '状态待确认';
}
