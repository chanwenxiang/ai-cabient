/**
 * 补货紧急度与出车单分组（第六轮路C）。
 * 排序口径与后端 ReplenishmentUrgency 单源：售空(0) > 临界/覆盖低(1) > 逾期(2)
 * > 高优先级(3) > 常规(4) > 已结束(9)。后端下发 urgencyRank/Label 时直接用，
 * 旧后端未下发时按 priority(HIGH=售空触发)/dueAt 本地兜底判读，不另造档位。
 */

export interface UrgencyTaskLike {
  taskId?: number | null;
  deviceId?: string | null;
  status?: string | null;
  priority?: string | null;
  dueAt?: string | null;
  createdAt?: string | null;
  urgencyRank?: number | null;
  urgencyLabel?: string | null;
  overdue?: boolean | null;
  routeCode?: string | null;
  routeName?: string | null;
}

const DONE = new Set(['COMPLETED', 'CANCELLED']);

export function taskUrgencyRank(task: UrgencyTaskLike, now: number = Date.now()): number {
  if (task.urgencyRank != null && Number.isFinite(Number(task.urgencyRank))) {
    return Number(task.urgencyRank);
  }
  if (DONE.has(String(task.status || ''))) return 9;
  if (String(task.priority || '').toUpperCase() === 'HIGH') return 0;
  if (taskOverdue(task, now)) return 2;
  return 4;
}

export function taskOverdue(task: UrgencyTaskLike, now: number = Date.now()): boolean {
  if (task.overdue != null) return Boolean(task.overdue);
  if (!task.dueAt || DONE.has(String(task.status || ''))) return false;
  const due = new Date(task.dueAt).getTime();
  return Number.isFinite(due) && due < now;
}

export function taskUrgencyLabel(task: UrgencyTaskLike, now: number = Date.now()): string {
  if (task.urgencyLabel) return String(task.urgencyLabel);
  const rank = taskUrgencyRank(task, now);
  const overdue = taskOverdue(task, now);
  if (rank === 0) return overdue ? '售空·已逾期' : '售空';
  if (rank === 1) return overdue ? '临界·已逾期' : '临界库存';
  if (rank === 2) return '已逾期';
  if (rank === 3) return '高优先级';
  if (rank === 9) return '已结束';
  return '常规';
}

function timeMs(v?: string | null): number {
  if (!v) return Number.MAX_SAFE_INTEGER;
  const t = new Date(v).getTime();
  return Number.isFinite(t) ? t : Number.MAX_SAFE_INTEGER;
}

/** 紧急度排序：档 → 截止早 → 先建先补。preferredDeviceId 仅同档同截止时优先（深链柜机）。 */
export function sortTasksByUrgency<T extends UrgencyTaskLike>(
  rows: T[] | null | undefined,
  opts: { preferredDeviceId?: string; now?: number } = {}
): T[] {
  const now = opts.now ?? Date.now();
  const preferred = String(opts.preferredDeviceId || '');
  return [...(rows || [])].sort((a, b) => {
    const rank = taskUrgencyRank(a, now) - taskUrgencyRank(b, now);
    if (rank) return rank;
    const due = timeMs(a.dueAt) - timeMs(b.dueAt);
    if (due) return due;
    if (preferred) {
      const pa = a.deviceId === preferred ? 0 : 1;
      const pb = b.deviceId === preferred ? 0 : 1;
      if (pa !== pb) return pa - pb;
    }
    const created = timeMs(a.createdAt) - timeMs(b.createdAt);
    if (created) return created;
    return Number(a.taskId || 0) - Number(b.taskId || 0);
  });
}

export interface RouteSection<T> {
  routeKey: string;
  routeLabel: string;
  tasks: T[];
}

/**
 * 分组标题展示脱敏：线路名/编码里常混入完整柜机号（如「建议-EG858564255060-2026-11-24」），
 * 整串做标题太长、贴边溢出。仅把「字母前缀+10 位以上数字」或「12 位以上纯数字」的长编码
 * 截为前 4…后 4（如 EG85…5060），日期与短线路码（A线、R20261224）原样保留。
 * 只改展示文案：routeKey 分组键仍用原文，卡片内仍展示完整柜机号找柜。
 */
export function maskLongDeviceCodeInLabel(label: string): string {
  return String(label || '').replace(
    /[A-Za-z]{2,}\d{10,}|\d{12,}/g,
    (token) => `${token.slice(0, 4)}…${token.slice(-4)}`
  );
}

/**
 * 出车单分组：按线路编码（routeCode，缺失回落 routeName，再缺失「未归线」）分组，
 * 组内保持紧急度序并带顺序号（模板用 index+1 展示第几站）；组序=组内最紧急档 → 线路编码。
 */
export function groupTasksByRoute<T extends UrgencyTaskLike>(
  rows: T[] | null | undefined,
  now: number = Date.now()
): Array<RouteSection<T>> {
  const sorted = sortTasksByUrgency(rows, { now });
  const byKey = new Map<string, RouteSection<T>>();
  for (const task of sorted) {
    const code = String(task.routeCode || '').trim();
    const name = String(task.routeName || '').trim();
    const key = code || name || '__unassigned__';
    const label = code
      ? `线路 ${maskLongDeviceCodeInLabel(code)}`
      : name
        ? maskLongDeviceCodeInLabel(name)
        : '未归线';
    if (!byKey.has(key)) byKey.set(key, { routeKey: key, routeLabel: label, tasks: [] });
    byKey.get(key)!.tasks.push(task);
  }
  return [...byKey.values()].sort((a, b) => {
    const ra = Math.min(...a.tasks.map((t) => taskUrgencyRank(t, now)));
    const rb = Math.min(...b.tasks.map((t) => taskUrgencyRank(t, now)));
    if (ra !== rb) return ra - rb;
    if (a.routeKey === '__unassigned__') return 1;
    if (b.routeKey === '__unassigned__') return -1;
    return a.routeKey.localeCompare(b.routeKey);
  });
}

export interface PrepItemLike {
  skuId?: string | null;
  suggestQty?: number | null;
  currentQty?: number | null;
  coverageDays?: number | null;
  urgencyRank?: number | null;
  urgencyLabel?: string | null;
  allocationShortfallQty?: number | null;
  warehouseAvailableQty?: number | null;
  unit?: string | null;
}

/** 覆盖天数文案：无动销（null）不展示，避免误读成「能卖很久」。 */
export function coverageText(item: PrepItemLike): string {
  if (item.coverageDays == null || !Number.isFinite(Number(item.coverageDays))) return '';
  const days = Number(item.coverageDays);
  if (days <= 0) return '已售空';
  return `约可卖 ${days.toFixed(1)} 天`;
}

/** 仓储分配不足提示；无短缺返回空串。 */
export function allocationShortfallText(item: PrepItemLike): string {
  const shortfall = Number(item.allocationShortfallQty) || 0;
  if (shortfall <= 0) return '';
  const unit = String(item.unit || '件');
  const available =
    item.warehouseAvailableQty == null
      ? ''
      : `（分仓可领 ${Number(item.warehouseAvailableQty) || 0}${unit}）`;
  return `仓储分配不足：还缺 ${shortfall}${unit}${available}`;
}

/** 拣货行排序：紧急度档 → 覆盖天数低 → 建议量大。 */
export function sortPrepItems<T extends PrepItemLike>(rows: T[] | null | undefined): T[] {
  return [...(rows || [])].sort((a, b) => {
    // urgencyRank=0 是售空，不能用 || 兜底吞掉
    const ra = a.urgencyRank == null ? 4 : Number(a.urgencyRank);
    const rb = b.urgencyRank == null ? 4 : Number(b.urgencyRank);
    if (ra !== rb) return ra - rb;
    const ca = a.coverageDays == null ? Number.MAX_SAFE_INTEGER : Number(a.coverageDays);
    const cb = b.coverageDays == null ? Number.MAX_SAFE_INTEGER : Number(b.coverageDays);
    if (ca !== cb) return ca - cb;
    return (Number(b.suggestQty) || 0) - (Number(a.suggestQty) || 0);
  });
}
