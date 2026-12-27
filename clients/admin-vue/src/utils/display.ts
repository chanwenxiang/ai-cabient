/** 管理后台空值展示：不用「- / —」，给出可读中文。 */
import { adminDevWarn } from '@/utils/admin-dev-log';
import { centsToYuanDigits } from '@aicabinet/shared-uni/format';

/**
 * 金额契约是整数分；出现小数分说明上游口径已漂移（元误传/浮点除法残留）。
 * 展示仍按旧行为截断（不改生产行为），但 dev 下 warn 点名函数与原值，
 * 避免静默截断把错账藏进 UI。
 */
function warnFractionalCents(fn: string, n: number, action = '截断展示') {
  if (!Number.isInteger(n)) {
    adminDevWarn(`[${fn}] 收到非整数分 ${n}，已${action}；金额契约应为整数分，请查上游口径`);
  }
}

export const EMPTY_TEXT = '暂无';
export const EMPTY_STAT = '未统计';
export const EMPTY_LOADING = '…';

/** 可选文案：空则「暂无」 */
export function textOrNone(v: unknown, fallback = EMPTY_TEXT): string {
  if (v == null) return fallback;
  let s = '';
  if (typeof v === 'string') s = v;
  else if (typeof v === 'number' || typeof v === 'boolean' || typeof v === 'bigint') s = String(v);
  else if (typeof v === 'object') {
    try {
      s = JSON.stringify(v);
    } catch {
      return fallback;
    }
  } else {
    return fallback;
  }
  s = s.trim();
  return s || fallback;
}

/** 计数类：null/undefined → 0 */
export function numOrZero(v: unknown): number {
  const n = Number(v);
  return Number.isFinite(n) ? n : 0;
}

/** 展示计数（含 0） */
export function countText(v: unknown): string {
  return String(numOrZero(v));
}

/**
 * 比率展示为百分数。
 * - 默认 `unit:'ratio'`：按 0~1 比例 ×100（后端 KPI 等）
 * - `unit:'percent'`：入参已是百分数，不再乘
 * 勿依赖「n<=1 猜比率」；调用方必须显式约定单位。
 */
export function rateText(
  v: unknown,
  opts?: {
    unit?: 'ratio' | 'percent';
    /** @deprecated 请用 unit:'percent'；false 表示入参已是百分数 */
    asPercent?: boolean;
    digits?: number;
    empty?: string;
    zeroLabel?: string;
  }
): string {
  if (v == null || v === '') return opts?.empty ?? EMPTY_STAT;
  const n = Number(v);
  if (!Number.isFinite(n)) return opts?.empty ?? EMPTY_STAT;
  if (n === 0 && opts?.zeroLabel) return opts.zeroLabel;
  const unit = opts?.unit ?? (opts?.asPercent === false ? 'percent' : 'ratio');
  const pct = unit === 'percent' ? n : n * 100;
  const d = opts?.digits ?? 1;
  return `${pct.toFixed(d)}%`;
}

/** 时长（小时） */
export function hoursText(v: unknown, empty = EMPTY_STAT): string {
  if (v == null || v === '') return empty;
  const n = Number(v);
  if (!Number.isFinite(n)) return empty;
  return `${n.toFixed(2)} 小时`;
}

/** 毫秒 */
export function msText(v: unknown, empty = EMPTY_STAT): string {
  if (v == null || v === '') return empty;
  const n = Number(v);
  if (!Number.isFinite(n)) return empty;
  if (n < 1000) return `${Math.round(n)} ms`;
  return `${(n / 1000).toFixed(2)} s`;
}

/** 金额分 → 元（整数拆分，避免 cents/100 浮点除法展示漂移） */
export function yuanText(cents: unknown, empty = EMPTY_STAT): string {
  if (cents == null || cents === '') return empty;
  const n = Number(cents);
  if (!Number.isFinite(n)) return empty;
  warnFractionalCents('yuanText', n);
  const sign = n < 0 ? '-' : '';
  const abs = Math.trunc(Math.abs(n));
  const whole = Math.floor(abs / 100);
  const frac = String(abs % 100).padStart(2, '0');
  return `${sign}¥${whole}.${frac}`;
}

/**
 * 金额分 → 元，空/非法值显示 ¥0.00。
 * 列表列空数据语义=「明确为 0 元」而非「未统计」；A6 整改：收敛 14 处自建 yuan()（审计批次 6）。
 */
export function yuanTextZero(cents: unknown): string {
  return yuanText(cents, '¥0.00');
}

/** 金额分 → 元，空/非法值显示「暂无」（大屏/报表类空态文案）。 */
/**
 * R4-A27：admin 侧「纯数字元」入口（CSV 导出等不带 ¥ 的场景）——
 * 单源在 shared-uni/format，此处 re-export 免得各页直跨包导入。
 */
export { centsToYuanDigits };

export function yuanTextNone(cents: unknown): string {
  return yuanText(cents, '暂无');
}

/**
 * 万分比 bps → 百分比文本（60 ⇒ `0.60%`）。
 * 存在理由：bps 是后端契约单位，运营语言只有 %；此前 5 个页面各写
 * `(x / 100).toFixed(1|2)`，小数位不一致，读起来像两个口径。
 */
export function bpsText(v: unknown, digits = 2, empty = EMPTY_STAT): string {
  if (v == null || v === '') return empty;
  const n = Number(v);
  if (!Number.isFinite(n)) return empty;
  return `${(n / 100).toFixed(digits)}%`;
}

/**
 * 金额分 → 元（数值，表单回填用；空/非法按 0）。
 * 这是覆盖价等可编辑金额的**回填边界**：先四舍五入到整数分、再经单源
 * {@link centsToYuanDigits} 整数拆分转数值，禁止 `cents / 100` 浮点除法——
 * 旧实现截断 + 除法会把上游浮点残留 `299.999999` 分回填成 2.99 元（少 1 分，
 * 失焦保存即把错价落库），且与写回的 `yuanToCents` 不互逆。
 * 纯展示函数（yuanText 等）仍保持截断 + warn 的既有契约，不在此改口径。
 */
export function centsToYuanNumber(cents: unknown): number {
  const n = Number(cents);
  if (!Number.isFinite(n)) return 0;
  warnFractionalCents('centsToYuanNumber', n, '四舍五入到分回填');
  return Number(centsToYuanDigits(Math.round(n)));
}

/** 金额分 → 元（无货币符号的两位小数，CSV 导出用）。 */
export function centsToYuanFixed(cents: unknown): string {
  warnFractionalCents('centsToYuanFixed', Number(cents) || 0);
  const n = Math.trunc(Number(cents) || 0);
  const sign = n < 0 ? '-' : '';
  const abs = Math.abs(n);
  return `${sign}${Math.floor(abs / 100)}.${String(abs % 100).padStart(2, '0')}`;
}

/**
 * 活动折扣：后端 discountBps → 前端「折」。
 *
 * 🔴 N1（2026-12-18 审查）：后端 `PromotionPricingService.priceOf` 用
 * `price = base * (10000 - discountBps) / 10000`，即 **discountBps 是「减掉的万分比」**
 * （8.5 折 = 付 85% = 减 15% ⇒ discountBps=1500，见 PromotionPricingServiceTest 钉死）。
 * 旧实现按「实付万分比」换算（8500⇒8.5），与后端相反，导致 8.5 折实际按 1.5 折收款。
 * 修正为减掉口径：discountBps 1500 ⇒ 8.5 折。
 */
export function discountBpsToZhe(bps: unknown): number {
  const n = Number(bps);
  return Number.isFinite(n) ? 10 - n / 1000 : 0;
}

/** 活动折扣：前端「折」→ 后端 discountBps（减掉万分比）。8.5 折 ⇒ 1500。 */
export function zheToDiscountBps(zhe: unknown): number {
  const n = Number(zhe);
  return Number.isFinite(n) ? Math.round((10 - n) * 1000) : 0;
}

/** 活动折扣展示：万分比 →「8.5 折」。 */
export function discountZheText(bps: unknown): string {
  return `${discountBpsToZhe(bps).toFixed(1)} 折`;
}

/**
 * 元（表单输入）→ 分。经 toFixed(2) 再拆整/小位，避免 `0.29*100` 浮点误差。
 * @returns 非法输入返回 null
 *
 * 🔴 §05 P3#39：此前这里是 admin 自建的第二份实现，与 `shared-uni/format.ts` 双口径——
 * 语义差别只在「超大输入」：本地版对 `1e15` 这类超出安全整数范围的元值，会先 toFixed(2)
 * 丢掉低位、再乘 100 得到**一个看起来很正常的错值**（静默错账，而不是报错）；
 * shared 版对 `Math.abs(n) > MAX_SAFE_INTEGER/100` 与 `!Number.isSafeInteger(cents)` 返回 null。
 * 资金页所有 `?? 0` 兜底都假定 null = 非法，故统一 re-export 单源实现，
 * 不要再把本地实现写回来（两份实现对同一输入必须给同一答案）。
 */
export { yuanToCents } from '@aicabinet/shared-uni/format';

/**
 * 锁机原因展示（MA-528）：商户端停售新锁因已是「商户停售」，历史行仍是内部标识
 * `merchant-portal` —— 报表/导出统一归一，避免内部标识外泄到报表锁因列。
 * 判据单源（与后端 DeviceSalesLockService.displayLockReason 对齐）。
 */
export function salesLockReasonText(reason: unknown): string {
  const s = typeof reason === 'string' ? reason.trim() : '';
  if (!s) return '';
  return s === 'merchant-portal' ? '商户停售' : s;
}
