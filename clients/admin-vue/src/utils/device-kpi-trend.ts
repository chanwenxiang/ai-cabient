/**
 * 设备可用性趋势图的纯数据投影（无 Vue / 无网络依赖，供 vitest 直测）。
 *
 * 🔴 口径：断线用 null，不能用 0 补。
 *    0 = 那天确实 0 事件；null = 那天没取到数据。二者混淆会把「没数据」伪装成「很安全」（假绿）。
 */

export type TrendRange = 'current' | '7d' | '30d';

const RANGE_DAYS: Record<TrendRange, number> = {
  current: 1,
  '7d': 7,
  '30d': 30
};

/** 生成包含当日的日期轴（YYYY-MM-DD）。用 UTC 字符串运算，避开本地时区/DST 漂移。 */
export function trendDates(range: TrendRange, today: string): string[] {
  // 未知档位回落 current：undefined-1=NaN 会让循环零次、返回空轴（假空图），必须显式兜住。
  const n = RANGE_DAYS[range] ?? RANGE_DAYS.current;
  const [y, m, d] = today.split('-').map(Number);
  if (!y || !m || !d) return [];
  const base = Date.UTC(y, m - 1, d);
  const out: string[] = [];
  for (let i = n - 1; i >= 0; i--) {
    const t = new Date(base - i * 86400000);
    const mm = String(t.getUTCMonth() + 1).padStart(2, '0');
    const dd = String(t.getUTCDate()).padStart(2, '0');
    out.push(`${t.getUTCFullYear()}-${mm}-${dd}`);
  }
  return out;
}

export type TrendField = 'offlineDevices' | 'offlineEvents' | 'autoLockCount';

/**
 * 把「日期 → KPI 行」投影成图表 series 数值。
 * 🔴 缺日 / 请求失败 / 字段缺失一律 null（ECharts 断线），绝不补 0：
 *    补 0 会把「没取到数据」显示成「当天 0 事件」。负数同样视为异常 → null。
 */
export function trendSeriesValues(
  dates: readonly string[],
  rowsByDate: ReadonlyMap<string, unknown>,
  field: TrendField
): (number | null)[] {
  return dates.map((date) => {
    const row = rowsByDate.get(date);
    if (!row || typeof row !== 'object') return null;
    const v = (row as Record<string, unknown>)[field];
    if (v == null || v === '') return null;
    const n = Number(v);
    if (!Number.isFinite(n) || n < 0) return null;
    return n;
  });
}
