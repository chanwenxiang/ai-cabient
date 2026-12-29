/**
 * 大屏「品类销售构成」占比口径。
 *
 * 🔴 旧实现先 `slice(0, 6)` 再以前 6 名之和为分母：品类超过 6 个时每项占比
 * 被系统性抬高（6 项合计恒为 100%），且未排序时 slice 到的还未必是 Top6。
 * 现在：按营收降序取 Top6，其余正营收品类合并为「其余品类」一档，
 * 分母为**全部**正营收品类之和，占比与环形图扇区同源、合计 100%。
 *
 * 负营收/零营收品类不参与构成（环形图无法表达负扇区，与旧实现过滤口径一致），
 * 也不进分母，避免退款冲销把分母压小、占比虚高。
 */
export interface CategoryRevenueRow {
  dimLabel: string;
  revenueCents: number;
}

export interface CategoryPart {
  label: string;
  /** 营收（分） */
  value: number;
  /** 占全部正营收品类的百分比文本，如 `23.4%` */
  pct: string;
  /** 是否为 TopN 之外合并的「其余品类」档（视图据此用中性色） */
  isOther: boolean;
}

export const CATEGORY_TOP_N = 6;
export const CATEGORY_OTHER_LABEL = '其余品类';

export function buildCategoryParts(
  rows: CategoryRevenueRow[],
  topN: number = CATEGORY_TOP_N
): CategoryPart[] {
  const positive = rows
    .filter((r) => Number(r.revenueCents) > 0)
    .map((r) => ({ label: r.dimLabel, value: Number(r.revenueCents) }))
    .sort((a, b) => b.value - a.value);
  const total = positive.reduce((s, r) => s + r.value, 0);
  if (total <= 0) return [];

  const head = positive.slice(0, topN);
  const rest = positive.slice(topN);
  const parts = head.map((r) => ({ ...r, isOther: false }));
  if (rest.length) {
    parts.push({
      label: CATEGORY_OTHER_LABEL,
      value: rest.reduce((s, r) => s + r.value, 0),
      isOther: true
    });
  }
  return parts.map((p) => ({ ...p, pct: `${((p.value / total) * 100).toFixed(1)}%` }));
}

/**
 * 标题明示口径：超过 TopN 个正营收品类时标注「TopN + 其余」，否则不误导。
 * 金额为后端 revenueCents＝销售额（未扣退款，净额是 netRevenueCents），标题须明示，
 * 不能与净营收口径混读。
 */
export function categoryTitle(rows: CategoryRevenueRow[], topN: number = CATEGORY_TOP_N): string {
  const positiveCount = rows.filter((r) => Number(r.revenueCents) > 0).length;
  return positiveCount > topN
    ? `品类销售构成（近 30 天 · Top${topN} + 其余 · 销售额未扣退款）`
    : '品类销售构成（近 30 天 · 销售额未扣退款）';
}
