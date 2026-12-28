/**
 * 第六轮路B 商户经营工具纯函数：定价毛利预览 / 库存覆盖 / 榜单与柜间排序 / 新手任务判定。
 * 金额一律整数分；元转换只走 shared-uni/format 的 fmtMoney / yuanToCents，本文件不做元换算。
 * 禁止依赖 uni / merchantApi（与 business-display 同纪律），页面负责取数与渲染。
 */

/** 低毛利警示线：毛利率 < 15% 标黄；售价 ≤ 成本为亏本标红（只警示不拦截，minPrice 口径见 SkuCatalog）。 */
export const LOW_MARGIN_RATE = 0.15;
/** 高毛利标签线：毛利率 ≥ 30%。 */
export const HIGH_MARGIN_RATE = 0.3;
/** 覆盖过高提示线（天）：无保质期数据时覆盖超过此值提示滞销风险。 */
export const HIGH_COVER_DAYS = 30;

function num(v?: number | null): number | null {
  if (v == null) return null;
  const n = Number(v);
  return Number.isFinite(n) ? n : null;
}

/** 单件毛利（分）= 售价 − 每支成本；成本未录/售价无效返回 null（不得按 0 成本算）。 */
export function unitMarginCents(
  priceCents?: number | null,
  unitCostCents?: number | null
): number | null {
  const price = num(priceCents);
  const cost = num(unitCostCents);
  if (price == null || cost == null) return null;
  return Math.round(price) - Math.round(cost);
}

/** 毛利率（0..1，可为负）；售价 ≤0 或成本未录返回 null。 */
export function marginRate(
  priceCents?: number | null,
  unitCostCents?: number | null
): number | null {
  const price = num(priceCents);
  const margin = unitMarginCents(priceCents, unitCostCents);
  if (price == null || price <= 0 || margin == null) return null;
  return margin / price;
}

export type MarginLevel = 'loss' | 'low' | 'ok' | 'high' | 'unknown';

export function marginLevel(
  priceCents?: number | null,
  unitCostCents?: number | null
): MarginLevel {
  const rate = marginRate(priceCents, unitCostCents);
  if (rate == null) return 'unknown';
  if (rate <= 0) return 'loss';
  if (rate < LOW_MARGIN_RATE) return 'low';
  if (rate >= HIGH_MARGIN_RATE) return 'high';
  return 'ok';
}

export function marginLevelLabel(level: MarginLevel): string {
  switch (level) {
    case 'loss':
      return '亏本';
    case 'low':
      return '低毛利';
    case 'high':
      return '高毛利';
    case 'ok':
      return '毛利正常';
    default:
      return '成本未录';
  }
}

/** 毛利率文案，如 25.0% / -5.0%；不可算返回「—」。 */
export function marginRateText(priceCents?: number | null, unitCostCents?: number | null): string {
  const rate = marginRate(priceCents, unitCostCents);
  return rate == null ? '—' : `${(rate * 100).toFixed(1)}%`;
}

/**
 * 库存覆盖天数 = 在架量 / 日均销量。
 * 日均口径来自 velocity.avgDailySales（活跃天分母，见 SalesVelocityService），
 * 故覆盖是「按有销量日速度」的估算，页面须标注口径。无销量/日均≤0 返回 null。
 */
export function coverDays(quantity?: number | null, avgDailySales?: number | null): number | null {
  const qty = num(quantity);
  const daily = num(avgDailySales);
  if (qty == null || daily == null || daily <= 0) return null;
  return qty / daily;
}

/**
 * 有销量日均文案：avgDailySales 的分母是窗口内有销量天数（活跃天），不是自然日，
 * 故不能标裸「日均」让商户拿 7日/14日总量除以 7/14 去核（必然对不上、稀疏销量时虚高）。
 * 字段缺失/非法 ⇒ 未统计，不得 Number(null)=0 假装日均 0.0、Number(undefined)=NaN 直出。
 */
export function avgDailySalesText(avgDailySales?: number | null): string {
  const daily = num(avgDailySales);
  if (daily == null || daily < 0) return '未统计';
  return `${daily.toFixed(1)} 件`;
}

export type CoverLevel = 'oos' | 'stagnant' | 'over-shelf' | 'high' | 'ok' | 'unknown';

/**
 * 覆盖判定：缺货 / 滞销（有货但近14天无销量，velocity 无此 SKU 即日均 0）/
 * 覆盖>保质期（标红，卖完前先过期）/ 覆盖>30天 / 正常。
 * shelfLifeDays 未录（null）时不做 over-shelf 判定，退到 high 线。
 */
export function coverLevel(input: {
  quantity?: number | null;
  avgDailySales?: number | null;
  shelfLifeDays?: number | null;
}): CoverLevel {
  const qty = num(input.quantity) ?? 0;
  if (qty <= 0) return 'oos';
  const daily = num(input.avgDailySales);
  // 日均缺失=未统计（未知），不得判滞销；只有确知日均 0（近14天无销量）才是滞销
  if (daily == null) return 'unknown';
  if (daily <= 0) return 'stagnant';
  const cover = qty / daily;
  const shelf = num(input.shelfLifeDays);
  if (shelf != null && shelf > 0 && cover > shelf) return 'over-shelf';
  if (cover > HIGH_COVER_DAYS) return 'high';
  return 'ok';
}

export function coverText(input: {
  quantity?: number | null;
  avgDailySales?: number | null;
  shelfLifeDays?: number | null;
}): string {
  const level = coverLevel(input);
  if (level === 'oos') return '缺货';
  if (level === 'unknown') return '覆盖 —（动销未统计）';
  if (level === 'stagnant') return '滞销 · 近14天无销量';
  const cover = coverDays(input.quantity, input.avgDailySales);
  if (cover == null) return '覆盖 —';
  const days = cover < 10 ? cover.toFixed(1) : String(Math.round(cover));
  // 覆盖分母是有销量日均（活跃天），非自然日均，页面须标注口径（见 coverDays 注释）
  if (level === 'over-shelf')
    return `覆盖 ${days} 天（按有销量日）· 超保质期 ${input.shelfLifeDays} 天`;
  if (level === 'high') return `覆盖 ${days} 天（按有销量日）· 偏高`;
  return `覆盖 ${days} 天（按有销量日）`;
}

// ── 榜单 / 柜间排序 ──────────────────────────────────────────────

export type RankSortKey = 'revenue' | 'margin' | 'marginRate' | 'qty';

export interface RankRow {
  skuId?: string;
  skuName?: string;
  qtySold?: number | null;
  revenueCents?: number | null;
  grossMarginCents?: number | null;
}

function rankValue(row: RankRow, key: RankSortKey): number {
  switch (key) {
    case 'margin':
      return num(row.grossMarginCents) ?? 0;
    case 'marginRate': {
      const rev = num(row.revenueCents) ?? 0;
      return rev > 0 ? (num(row.grossMarginCents) ?? 0) / rev : -Infinity;
    }
    case 'qty':
      return num(row.qtySold) ?? 0;
    default:
      return num(row.revenueCents) ?? 0;
  }
}

/** 畅销榜：按所选维度降序（毛利额/毛利率/销售额/销量），同值以销量、销售额兜底排序稳定。 */
export function sortRankRows<T extends RankRow>(
  rows: T[] | null | undefined,
  key: RankSortKey
): T[] {
  return [...(rows || [])].sort((a, b) => {
    const d = rankValue(b, key) - rankValue(a, key);
    if (d) return d;
    const q = (num(b.qtySold) ?? 0) - (num(a.qtySold) ?? 0);
    if (q) return q;
    return (num(b.revenueCents) ?? 0) - (num(a.revenueCents) ?? 0);
  });
}

/** 慢销榜：销量升序（0 销量在前），同销量库存/毛利信息由页面另行展示；此处同值按毛利额升序。 */
export function sortSlowRows<T extends RankRow>(rows: T[] | null | undefined): T[] {
  return [...(rows || [])].sort((a, b) => {
    const q = (num(a.qtySold) ?? 0) - (num(b.qtySold) ?? 0);
    if (q) return q;
    return (num(a.grossMarginCents) ?? 0) - (num(b.grossMarginCents) ?? 0);
  });
}

export type CabinetSortKey =
  'revenue' | 'margin' | 'marginRate' | 'orders' | 'sellThrough' | 'cover';

export interface CabinetCompareRow {
  dimKey?: string;
  dimLabel?: string;
  orderCount?: number | null;
  qty?: number | null;
  revenueCents?: number | null;
  cogsCents?: number | null;
  marginCents?: number | null;
  refundedCents?: number | null;
  /** 动销率 0..1（device-compare）；在架 0 / 降级口径无此指标时 null，不得按 0 排序冒充最差 */
  sellThroughRate?: number | null;
  /** 覆盖天数（device-compare）；窗口零销量 null=无法估算/压仓，排序置前提醒（与后端 cover 一致） */
  coverDays?: number | null;
}

export function cabinetMarginRate(row: CabinetCompareRow): number | null {
  const rev = num(row.revenueCents) ?? 0;
  if (rev <= 0) return null;
  return (num(row.marginCents) ?? 0) / rev;
}

export function sortCabinetRows<T extends CabinetCompareRow>(
  rows: T[] | null | undefined,
  key: CabinetSortKey
): T[] {
  const value = (r: T): number => {
    switch (key) {
      case 'margin':
        return num(r.marginCents) ?? 0;
      case 'marginRate':
        return cabinetMarginRate(r) ?? -Infinity;
      case 'orders':
        return num(r.orderCount) ?? 0;
      case 'sellThrough':
        // 与后端一致：动销率降序，null（无在架/降级无指标）置后，不假 0
        return num(r.sellThroughRate) ?? -Infinity;
      case 'cover':
        // 与后端一致：覆盖降序且 null（零销量压仓）置前提醒
        return num(r.coverDays) ?? Infinity;
      default:
        return num(r.revenueCents) ?? 0;
    }
  };
  return [...(rows || [])].sort((a, b) => {
    const d = value(b) - value(a);
    if (d) return d;
    return (num(b.revenueCents) ?? 0) - (num(a.revenueCents) ?? 0);
  });
}

/** 动销率文案：null（无在架/降级口径）显示「—」不假 0%；有在架数时附 sold/onShelf。 */
export function sellThroughText(row: {
  sellThroughRate?: number | null;
  soldSkuCount?: number | null;
  onShelfSkuCount?: number | null;
}): string {
  const rate = num(row.sellThroughRate);
  if (rate == null) return '动销 —';
  const pct = `${(rate * 100).toFixed(0)}%`;
  const sold = num(row.soldSkuCount);
  const onShelf = num(row.onShelfSkuCount);
  return sold != null && onShelf != null && onShelf > 0
    ? `动销 ${pct}（${sold}/${onShelf} SKU）`
    : `动销 ${pct}`;
}

/** 覆盖天数文案（柜级）：null=窗口零销量无法估算，明示压仓风险而非 0 天；降级口径由页面另注。 */
export function cabinetCoverText(row: {
  coverDays?: number | null;
  stockQty?: number | null;
}): string {
  const cover = num(row.coverDays);
  const stock = num(row.stockQty);
  const stockText = stock != null ? ` · 库存 ${stock} 件` : '';
  if (cover == null) return `覆盖 —（窗口零销量）${stockText}`;
  const days = cover < 10 ? cover.toFixed(1) : String(Math.round(cover));
  return `覆盖 ${days} 天${stockText}`;
}

// ── 新手任务 ─────────────────────────────────────────────────────

export type OnboardingTaskKey = 'notify' | 'cabinet' | 'pricing' | 'prep' | 'settlement';

export interface OnboardingSignals {
  /** 微信提醒已绑定（notifyPrefs.wxBound）或服务号日报已绑定 */
  notifyBound?: boolean | null;
  /** 名下柜机数 / 在线柜机数 */
  deviceCount?: number | null;
  onlineDeviceCount?: number | null;
  /** 调价历史条数（>0 = 设过定价） */
  pricingHistoryCount?: number | null;
  /** 备货单总数或补货任务数（>0 = 做过备货/补货） */
  prepCount?: number | null;
  /** 本地记录：点过「看对账」进结算页（服务端无查看信号，如实标注本地判定） */
  settlementVisited?: boolean | null;
}

export interface OnboardingTask {
  key: OnboardingTaskKey;
  title: string;
  desc: string;
  url: string;
  tab?: boolean;
  done: boolean;
  /** 完成判定口径，页面小字展示，避免假完成 */
  doneHint: string;
}

/**
 * 首次任务清单（按真实功能）：绑通知 / 确认柜机在线 / 设定价 / 备货 / 看对账。
 * signals 中 null/undefined = 未取到（接口失败或无权限），一律按未完成展示，
 * 页面同时给出「状态未知」提示，不把未知冒充完成。
 */
export function buildOnboardingTasks(signals: OnboardingSignals): OnboardingTask[] {
  const devices = num(signals.deviceCount) ?? 0;
  const online = num(signals.onlineDeviceCount) ?? 0;
  return [
    {
      key: 'notify',
      title: '绑定微信提醒',
      desc: '缺货、临期、离线第一时间收到提醒',
      url: '/pages/notify/notify',
      done: signals.notifyBound === true,
      doneHint: '以微信提醒/服务号绑定状态为准'
    },
    {
      key: 'cabinet',
      title: '确认柜机在线',
      desc: '柜机在线才能开门购物与上报库存',
      url: '/pages/devices/devices',
      tab: true,
      done: devices > 0 && online > 0,
      doneHint: devices > 0 ? `名下 ${devices} 台 · 在线 ${online} 台` : '暂未查到名下柜机'
    },
    {
      key: 'pricing',
      title: '检查并设定价',
      desc: '看成本与毛利率，改价实时预览毛利',
      url: '/pages/pricing/pricing',
      done: (num(signals.pricingHistoryCount) ?? 0) > 0,
      doneHint: '以调价历史为准；用基准价也可先跳过'
    },
    {
      key: 'prep',
      title: '生成一张备货单',
      desc: '出发前照单领货，到柜再补货上架',
      url: '/pages/prep-list/prep-list',
      done: (num(signals.prepCount) ?? 0) > 0,
      doneHint: '以备货单/补货任务记录为准'
    },
    {
      key: 'settlement',
      title: '看一次结算对账',
      desc: '确认待结算与已结金额口径',
      url: '/pages/settlements/settlements',
      done: signals.settlementVisited === true,
      doneHint: '本机记录已查看（服务端无查看信号）'
    }
  ];
}

/** 新手引导本地键（home 入口与 guide 页共用单源；进度缓存避免 home 每 show 扇出接口） */
export const ONBOARDING_PROGRESS_KEY = 'merchant-onboarding-progress-v1';
export const ONBOARDING_DISMISSED_KEY = 'merchant-onboarding-dismissed-v1';
export const ONBOARDING_SETTLEMENT_VISITED_KEY = 'merchant-onboard-settle-v1';

/** 引导本地状态按账号隔离（2026-12-27 P2）：无账号返回 ''，调用方不读不写 */
export function onboardingAccountKey(
  base: string,
  userId: number | string | null | undefined
): string {
  const uid = String(userId ?? '').trim();
  return uid ? `${base}:${uid}` : '';
}

export function onboardingProgress(tasks: OnboardingTask[]): { done: number; total: number } {
  return { done: tasks.filter((t) => t.done).length, total: tasks.length };
}
