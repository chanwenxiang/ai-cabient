/**
 * 报表口径展示纯函数（lane A：假 0 治理）。
 *
 * 铁律：字段缺失 / 非有限 / 分母为 0 ⇒ 未知（null / 「—」/「未统计」），
 * 绝不回落 0、¥0.00、0.0%。真实为 0 时照常显示 0。
 * 净额不钳 0：退款跨期大于当期营收时净营收为负，钳 0 会把亏损藏成持平。
 */

export function finiteOrNull(v?: number | null): number | null {
  if (v == null) return null;
  const n = Number(v);
  return Number.isFinite(n) ? n : null;
}

/** 计数文案：未知 ⇒ 「未统计」，真实 0 ⇒ 「0」。 */
export function reportCountText(v?: number | null): string {
  const n = finiteOrNull(v);
  return n == null ? '未统计' : String(n);
}

/** 比率文案（分子/分母）：任一未知或分母 ≤0 ⇒ 「—」（分母为 0 时比率不存在，不是 0%）。 */
export function reportRateText(
  numerator?: number | null,
  denominator?: number | null,
  digits = 1
): string {
  const num = finiteOrNull(numerator);
  const den = finiteOrNull(denominator);
  if (num == null || den == null || den <= 0) return '—';
  return `${((num / den) * 100).toFixed(digits)}%`;
}

/** 占比文案：分母为全部正值之和（负值不进分母，避免退款冲销抬高占比）。 */
export function shareText(value?: number | null, positiveTotal?: number | null): string {
  const v = finiteOrNull(value);
  const total = finiteOrNull(positiveTotal);
  if (v == null || total == null || total <= 0) return '—';
  if (v <= 0) return '0.0%';
  return `${((v / total) * 100).toFixed(1)}%`;
}

export function positiveTotal(values: Array<number | null | undefined>): number {
  return values.reduce<number>((s, v) => {
    const n = finiteOrNull(v);
    return n != null && n > 0 ? s + n : s;
  }, 0);
}

/**
 * 净营收（分）：优先后端 netRevenueCents；缺失时营收−退款推导（不钳 0）；
 * 推导所需任一字段缺失 ⇒ null（未知），不假 0。
 */
export function netRevenueCents(row: {
  netRevenueCents?: number | null;
  revenueCents?: number | null;
  refundedCents?: number | null;
}): number | null {
  const net = finiteOrNull(row.netRevenueCents);
  if (net != null) return net;
  const revenue = finiteOrNull(row.revenueCents);
  const refunded = finiteOrNull(row.refundedCents);
  if (revenue == null || refunded == null) return null;
  return revenue - refunded;
}

/** 均值（分）：总额未知或分母 ≤0/未知 ⇒ null。 */
export function avgCents(totalCents?: number | null, count?: number | null): number | null {
  const total = finiteOrNull(totalCents);
  const n = finiteOrNull(count);
  if (total == null || n == null || n <= 0) return null;
  return total / n;
}

/** 求和：任一分量未知 ⇒ null（宁可未统计，不报低估的合计）。空数组 ⇒ null。 */
export function sumKnown(values: Array<number | null | undefined>): number | null {
  if (!values.length) return null;
  let sum = 0;
  for (const v of values) {
    const n = finiteOrNull(v);
    if (n == null) return null;
    sum += n;
  }
  return sum;
}

/**
 * 趋势覆盖标注：请求近 N 天但后端只回 M 天（新店/截断/缺日）时明示实际覆盖，
 * 避免把 2 个点读成「近 90 天趋势」。dates 为 YYYY-MM-DD（可含时分，取前 10 位）。
 */
export function trendCoverageText(
  dates: Array<string | null | undefined>,
  requestedDays: number
): string {
  const days = [...new Set(dates.map((d) => String(d || '').slice(0, 10)).filter(Boolean))].sort();
  if (!days.length) return '暂无趋势数据';
  const span = `${days[0]} ~ ${days[days.length - 1]}`;
  if (days.length >= requestedDays) return `覆盖 ${span} · ${days.length} 天`;
  return `实际覆盖 ${span} · ${days.length}/${requestedDays} 天（缺日未补 0）`;
}

/**
 * 成功/尝试计数对文案：任一未知 ⇒ 「未统计」（无快照时后端旧版回 0/0，
 * 与「当日确实 0 次尝试」不可区分时宁可未统计）；真实 0/0 仅当调用方
 * 明确有快照语境时才应直显，不要用本函数掩盖。
 */
export function countPairText(
  success?: number | null,
  attempts?: number | null
): string {
  const s = finiteOrNull(success);
  const a = finiteOrNull(attempts);
  if (s == null || a == null) return '未统计';
  return `${s}/${a}`;
}

/**
 * 已下发比率（0~1）的样本守卫文案：分母为 0/未知 ⇒ 「—」
 * （后端旧版无样本回 0.0 时前端按分母拦截，不显假 0.0%）；
 * 分母 >0 且比率真实为 0 ⇒ 「0.0%」。
 */
export function sampleRateText(
  rate?: number | null,
  denominator?: number | null,
  digits = 1
): string {
  const r = finiteOrNull(rate);
  const den = finiteOrNull(denominator);
  if (r == null || den == null || den <= 0) return '—';
  if (r < 0 || r > 1) return '数据异常';
  return `${(r * 100).toFixed(digits)}%`; 
}

/**
 * 口径标注：后端 basis 已下发则以它为准（未知枚举原样透出，不硬编码冒充）；
 * 未下发时用页面已知口径并明示「后端未标注」，不假装已对账确认。
 */
export function basisLabel(basis: string | null | undefined, fallback: string): string {
  const b = String(basis || '').trim();
  if (!b) return `${fallback}（后端未标注 basis）`;
  const upper = b.toUpperCase();
  if (upper.includes('NET')) return '净额对账口径';
  if (upper.includes('GROSS')) return '毛额趋势口径';
  if (upper.includes('DEPLOYED') && upper.includes('POINT_IN_TIME'))
    return '投放柜时点在线率口径';
  if (upper.includes('POINT_IN_TIME')) return '时点口径（非时长加权）';
  return `口径：${b}`;
}
