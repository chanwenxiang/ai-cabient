/**
 * 场地租金分账生效期分段校验（4-1），与后端
 * SiteRentSplitService.validateEffectiveSegments 同口径：
 * 按生效边界切段，任一段上生效的 ACTIVE 规则份额合计须为 100%；
 * 无规则覆盖的空档段放行（出账时后端显式报错）。
 * 此前前端把全部 ACTIVE 份额硬求和须 100%——两期各 100%（合计 200%）
 * 被前端拦死存不进去，一期 60% + 另一期 40%（合计 100%）又被前端放行、
 * 后端拒存。
 */
export interface RentSplitSegmentRule {
  /** 展示用百分比 0–100 */
  sharePct: number;
  /** YYYY-MM-DD，空 = 不限 */
  effectiveFrom?: string;
  effectiveTo?: string;
  status?: string;
}

export interface RentSplitSegment {
  /** 样本日（该段任一日）；无边界时为 null */
  day: string | null;
  sumPct: number;
  covering: number;
}

const DAY_MS = 24 * 60 * 60 * 1000;

function shiftDay(ymd: string, deltaDays: number): string {
  const t = Date.parse(`${ymd}T00:00:00Z`);
  return new Date(t + deltaDays * DAY_MS).toISOString().slice(0, 10);
}

/** 各生效段的份额合计（只含 ACTIVE；空档段 covering=0）。 */
export function rentSplitSegments(rules: RentSplitSegmentRule[]): RentSplitSegment[] {
  const active = rules.filter((r) => (r.status || 'ACTIVE') === 'ACTIVE');
  const boundaries = new Set<string>();
  for (const r of active) {
    if (r.effectiveFrom) boundaries.add(r.effectiveFrom);
    if (r.effectiveTo) boundaries.add(shiftDay(r.effectiveTo, 1));
  }
  const samples: (string | null)[] = boundaries.size
    ? [shiftDay([...boundaries].sort()[0], -1), ...[...boundaries].sort()]
    : [null];
  return samples.map((day) => {
    let sumPct = 0;
    let covering = 0;
    for (const r of active) {
      const fromOk = day === null || !r.effectiveFrom || day >= r.effectiveFrom;
      const toOk = day === null || !r.effectiveTo || day <= r.effectiveTo;
      if (fromOk && toOk) {
        covering += 1;
        sumPct += Number(r.sharePct) || 0;
      }
    }
    return { day, sumPct, covering };
  });
}

/** 首个份额合计 ≠100% 的生效段；全部合规（或只有空档）时为 null。无 ACTIVE 规则视为不合规。 */
export function firstBadRentSplitSegment(rules: RentSplitSegmentRule[]): RentSplitSegment | null {
  const segments = rentSplitSegments(rules);
  if (!segments.some((s) => s.covering > 0)) {
    return { day: null, sumPct: 0, covering: 0 };
  }
  return segments.find((s) => s.covering > 0 && Math.abs(s.sumPct - 100) >= 0.005) ?? null;
}
