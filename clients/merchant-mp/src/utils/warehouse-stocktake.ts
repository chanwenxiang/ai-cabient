/**
 * 仓库盘点页纯函数（V349）：差异原因方向集、行状态文案、录入体构造。
 * 与后端 StocktakeDiffReason（common-core）逐字对齐——方向填反服务端 400，这里先在 UI 限制可选项。
 */

import { displayLabel } from '@aicabinet/shared-dict';

export interface DiffReasonOption {
  value: string;
  label: string;
}

/** 盘亏类（账面 > 实盘，货少了）。 */
export const LOSS_REASONS: DiffReasonOption[] = [
  { value: 'NORMAL_SHRINKAGE', label: '正常损耗' },
  { value: 'MISENTRY', label: '错记' },
  { value: 'HANDLING_DAMAGE', label: '搬运破损' },
  { value: 'SUSPECTED_THEFT', label: '疑似丢失' }
];

/** 盘盈类（账面 < 实盘，货多了）。 */
export const GAIN_REASONS: DiffReasonOption[] = [
  { value: 'MISENTRY_GAIN', label: '错记（账面少记）' },
  { value: 'UNRECORDED_RETURN', label: '退货未登记' },
  { value: 'SKU_MIXUP', label: '串货' }
];

const OTHER_REASON: DiffReasonOption = { value: 'OTHER', label: '其他' };
// MA-517：显式「未分类」选项，让已选中的原因可以被清空（旧选项集无此项 ⇒ 选中后无法取消）。
const CLEAR_REASON: DiffReasonOption = { value: '', label: '未分类' };

const ALL_REASON_LABELS: Record<string, string> = Object.fromEntries(
  [...LOSS_REASONS, ...GAIN_REASONS, OTHER_REASON].map((o) => [o.value, o.label])
);

/**
 * 按差异方向给出可填的原因集：盘亏行只出现盘亏类，盘盈行只出现盘盈类，均附「其他」。
 * 不选 = 未分类（与后端语义一致：null 是要治理的问题，不强制）。
 */
export function diffReasonOptionsFor(diffQty: number): DiffReasonOption[] {
  return diffQty < 0
    ? [CLEAR_REASON, ...LOSS_REASONS, OTHER_REASON]
    : [CLEAR_REASON, ...GAIN_REASONS, OTHER_REASON];
}

/**
 * 盲盘进行中的原因选项：全量（盘亏类+盘盈类+其他）。
 * 修复 2026-10-14：此前盲盘复用 diffReasonOptionsFor(rowDiff(row))，选项集
 * 按账面方向出 ⇒ 把「多了还是少了」泄露给盘点员，违背盲盘语义。方向选反
 * 时由服务端 400 拦截（方向锁定兜底仍在）。
 */
export function blindReasonOptions(): DiffReasonOption[] {
  return [CLEAR_REASON, ...LOSS_REASONS, ...GAIN_REASONS, OTHER_REASON];
}

export function diffReasonLabel(reason: string | null | undefined): string {
  if (!reason) return '未分类';
  return ALL_REASON_LABELS[reason] ?? reason;
}

export function diffDirectionLabel(diffQty: number | null | undefined): string {
  if (diffQty == null || diffQty === 0) return '一致';
  return diffQty < 0 ? '盘亏' : '盘盈';
}

/**
 * MA-517：提交行时决定是否携带差异原因。
 * 差异归零（实盘==账面）时不传原因——原因控件在 diff=0 时已隐藏，但用户此前选中的
 * 旧值可能残留在 row.diffReason；若仍发出，服务端 matchesDirection(0, reason) 判 false
 * 抛 400，使该行存不了、persistUnsavedLines 连带卡死整单过账，盲盘下该 400 文案还会
 * 泄露「差异为 0」。差异非 0 时原样透传（空串仍归 undefined，由 buildUpdateLineBody 归一）。
 */
export function submitDiffReason(
  diffQty: number | null,
  reason: string | null | undefined
): string | undefined {
  if (diffQty == null || diffQty === 0) return undefined;
  const trimmed = (reason ?? '').trim();
  return trimmed || undefined;
}

/**
 * 实盘输入框 → 与账面的差值。**未录入一律 null，绝不是 0**。
 *
 * 🔴 2026-11-10：旧实现是页面内的 `Number(row.countedInput)`，而 `Number('') === 0` ⇒
 * 盲盘/未预填的行（countedQty 为 null、输入框空）被算成「实盘 0」，
 * 徽章直接显示「盘亏 N」（N = 整批账面数），等于告诉商户「货全没了」。
 * 与 device-stocktake「空值被按 0 提交、库存清零」是同一族缺陷：**未填写 ≠ 填 0**。
 * 非整数/负数同样归 null（输入在途的临时态，不产生方向结论）。
 */
export function lineDiff(
  countedInput: string | number | null | undefined,
  bookQty: number
): number | null {
  const raw = String(countedInput ?? '').trim();
  if (raw === '') return null;
  const n = Number(raw);
  if (!Number.isInteger(n) || n < 0) return null;
  return n - Number(bookQty ?? 0);
}

// MA-136：这些是自造文案（待录入/录入中/已过账），与 admin 走的字典
// （草稿/盘点中/已调整）是同一批值的两套词 ⇒ 同一条盘点单两端各说各话。
// 改走 shared-dict 单源；未知值兜底「未知」而不是裸码。
export const STOCKTAKE_STATUS_LABELS: Record<string, string> = {
  DRAFT: displayLabel('stocktake_status', 'DRAFT', '未知'),
  IN_PROGRESS: displayLabel('stocktake_status', 'IN_PROGRESS', '未知'),
  COMPLETED: displayLabel('stocktake_status', 'COMPLETED', '未知'),
  ADJUSTED: displayLabel('stocktake_status', 'ADJUSTED', '未知'),
  CANCELLED: displayLabel('stocktake_status', 'CANCELLED', '未知')
};

export function stocktakeStatusLabel(status: string | null | undefined): string {
  if (!status) {
    return '未知';
  }
  return displayLabel('stocktake_status', status, '未知');
}

export function stocktakeModeLabel(mode: string | null | undefined): string {
  return mode === 'BLIND' ? '盲盘' : '明盘';
}

/**
 * 行状态文案（shared-dict 单源，与 admin 同词：未盘/相符/有差异/已调整）。
 * 此前行上只显示「盘亏/盘盈」方向、不显示状态，已过账的行看不出「已调整」。
 */
export function stocktakeLineStatusLabel(status: string | null | undefined): string {
  return displayLabel('stocktake_line_status', status || 'PENDING', '未盘');
}

/** 行状态 → 展示色（mp 上用 class 后缀，不裸写业务色值）。 */
export function stocktakeLineStateClass(
  status: string | null | undefined
): 'matched' | 'diff' | 'adjusted' | 'pending' {
  switch (status) {
    case 'MATCHED':
      return 'matched';
    case 'DIFF':
      return 'diff';
    case 'ADJUSTED':
      return 'adjusted';
    default:
      return 'pending';
  }
}

export interface UpdateLineBody {
  /** null = 显式清空已保存实盘（回到未录入），与「没传」严格区分。 */
  countedQty: number | null;
  /** 显式空串 = 清空备注；只改备注/原因时也必须随行保存。 */
  notes: string;
  /** null = 显式清空差异原因。 */
  diffReason: string | null;
}

/**
 * 构造行录入体。非法输入（负数/非整数/超长备注）返回错误文案，页面据此提示。
 * countedQty=null 是合法的「清空实盘」意图（须显式落库），undefined 是调用方漏传、拒绝；
 * 未录入行没有差异方向，原因一律归 null，避免残留原因与空实盘一起落库。
 */
export function buildUpdateLineBody(
  countedQty: number | null | undefined,
  notes: string | undefined,
  diffReason: string | null | undefined
): { ok: true; body: UpdateLineBody } | { ok: false; error: string } {
  if (
    countedQty === undefined ||
    (countedQty !== null && (!Number.isInteger(countedQty) || countedQty < 0))
  ) {
    return { ok: false, error: '实盘数必须是不小于 0 的整数' };
  }
  const trimmedNotes = (notes ?? '').trim();
  if (trimmedNotes.length > 80) {
    return { ok: false, error: '备注最多 80 字' };
  }
  const reason = (diffReason ?? '').trim();
  return {
    ok: true,
    body: {
      countedQty,
      notes: trimmedNotes,
      diffReason: countedQty === null ? null : reason || null
    }
  };
}

export interface StocktakeDraftRow {
  lineId: number;
  countedInput: string;
  notesInput: string;
  diffReason: string;
}

/** 行草稿指纹：实盘（含清空）/备注/原因任一变化都算改动，只改备注或原因也要保存。 */
export function stocktakeRowDraftKey(row: Omit<StocktakeDraftRow, 'lineId'>): string {
  return JSON.stringify([
    String(row.countedInput ?? '').trim(),
    String(row.notesInput ?? ''),
    String(row.diffReason ?? '')
  ]);
}

/** 与已保存基线不同的行（含已保存实盘被清空、仅备注/原因变化），供提交/刷新前逐行落库。 */
export function changedStocktakeRows<T extends StocktakeDraftRow>(
  rows: T[],
  baseline: ReadonlyMap<number, string>
): T[] {
  return rows.filter((r) => baseline.get(r.lineId) !== stocktakeRowDraftKey(r));
}

export function unenteredStocktakeCount(rows: Pick<StocktakeDraftRow, 'countedInput'>[]): number {
  return rows.filter((r) => String(r.countedInput ?? '').trim() === '').length;
}

/**
 * 提交待复核门闩：未录完禁止提交（后端 complete 同样拒绝 null 行）。
 * 明盘也不得在有未录入行时宣称「全部一致」。
 */
export function stocktakeSubmitGate(
  total: number,
  entered: number
): {
  ok: boolean;
  unentered: number;
  message: string;
} {
  const unentered = Math.max(0, total - entered);
  return {
    ok: unentered === 0,
    unentered,
    message: unentered ? `还有 ${unentered} 行未录入实盘，录完后再提交待复核` : ''
  };
}

/** 实盘输入是否合法已录入：非空、整数、>=0。小数/负数/非数字不算已录入。 */
export function isValidCountedInput(countedInput: string | number | null | undefined): boolean {
  const raw = String(countedInput ?? '').trim();
  if (raw === '') return false;
  const n = Number(raw);
  return Number.isInteger(n) && n >= 0;
}

/**
 * 按行提交门闩：未录入与非法输入分别计数。
 * 非法行（小数/负数）此前被 enteredCount 按「非空」算已录入、lineDiff 又归 null，
 * 明盘确认文案会误称「与账面全部一致」，点确认后才在落库时报错。
 */
export function stocktakeSubmitGateForRows(rows: Pick<StocktakeDraftRow, 'countedInput'>[]): {
  ok: boolean;
  unentered: number;
  invalid: number;
  message: string;
} {
  const unentered = unenteredStocktakeCount(rows);
  const invalid = rows.filter(
    (r) => String(r.countedInput ?? '').trim() !== '' && !isValidCountedInput(r.countedInput)
  ).length;
  if (!rows.length) {
    return {
      ok: false,
      unentered: 0,
      invalid: 0,
      message:
        '该盘点单没有盘点明细（该仓暂无有货批次），不能提交；请取消本单，采购收货入库后再新建盘点单'
    };
  }
  const parts: string[] = [];
  if (unentered) parts.push(`还有 ${unentered} 行未录入实盘`);
  if (invalid) parts.push(`有 ${invalid} 行实盘数不合法（须为不小于 0 的整数）`);
  return {
    ok: unentered === 0 && invalid === 0,
    unentered,
    invalid,
    message: parts.length ? `${parts.join('，')}，修正后再提交待复核` : ''
  };
}

/**
 * 列表状态筛选 tab（与后端 status 参数对齐；ALL 不传）。
 *
 * 2026-11-10：标签改走字典单源 —— MA-136 只把「状态徽章」改成了字典词，
 * 页签仍是自造的「待录入/录入中/已过账」，于是同一张单徽章写「草稿」、
 * 页签写「待录入」，两个词指一个状态。已过账在字典里是「已调整」。
 */
/**
 * 盘点状态页签。🔴 2026-12-07：字段名必须是 {@code key} —— {@code app-underline-tabs} 读的是
 * {@code item.key}（同批采购页把 key 写成 value，导致「单据」页签点不动、两个页签都不高亮）。
 */
export const STOCKTAKE_STATUS_TABS: { key: string; label: string }[] = [
  { key: 'ALL', label: '全部' },
  { key: 'DRAFT', label: stocktakeStatusLabel('DRAFT') },
  { key: 'IN_PROGRESS', label: stocktakeStatusLabel('IN_PROGRESS') },
  { key: 'COMPLETED', label: stocktakeStatusLabel('COMPLETED') },
  { key: 'ADJUSTED', label: stocktakeStatusLabel('ADJUSTED') }
];

/** 行是否可编辑（仅 DRAFT/IN_PROGRESS 可录；COMPLETED 后只能走复盘调整）。 */
export function isLineEditable(
  stocktakeStatus: string | null | undefined,
  lineStatus: string | null | undefined
): boolean {
  if (stocktakeStatus !== 'DRAFT' && stocktakeStatus !== 'IN_PROGRESS') return false;
  return lineStatus !== 'ADJUSTED';
}

/** 盘点仓解析态：loading（在途/未回）、ready（拿到本人分仓）、error（解析失败）。 */
export interface WarehouseGate {
  state: 'loading' | 'ready' | 'error';
  /** 盘点仓卡片的显示文案。 */
  nameText: string;
  /** 是否允许发起盘点 / 录入（只有 ready 才允许）。 */
  enabled: boolean;
}

/**
 * 盘点仓展示态（2026-10-28 修复）：
 * 此前「分仓解析失败」只弹一次性 toast 就 `return`，页面永久停在「加载中…」+
 * 「暂无盘点单」——用户无法分辨「没绑定分仓」与「确实没有盘点单」，被误判为页面坏了。
 * 判据：解析失败（error 非空）时**不得**再产出「加载中…」文案，且必须禁用发起盘点。
 */
export function resolveWarehouseGate(
  warehouseName: string | null | undefined,
  errorMessage: string | null | undefined
): WarehouseGate {
  const name = (warehouseName ?? '').trim();
  const err = (errorMessage ?? '').trim();
  if (name) return { state: 'ready', nameText: name, enabled: true };
  if (err) return { state: 'error', nameText: '未绑定盘点仓', enabled: false };
  return { state: 'loading', nameText: '加载中…', enabled: false };
}
