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
