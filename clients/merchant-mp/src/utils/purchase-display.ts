import { fmtMoney, shanghaiDateKey } from '@aicabinet/shared-uni/format';

export function satellitePurchaseStatusLabel(status: string): string {
  const key = String(status || '')
    .trim()
    .toUpperCase();
  if (key === 'PENDING_APPROVAL') return '待审核';
  if (key === 'CREATED') return '待收货';
  if (key === 'PARTIAL_RECEIVED') return '部分收货';
  if (key === 'RECEIVED') return '已收货';
  if (key === 'REJECTED') return '已驳回';
  if (key === 'CANCELLED') return '已取消';
  // 未知状态不冒充「处理中」：原样露出便于现场报障时对后端状态。
  return key ? `未知状态（${key}）` : '状态未知';
}

/**
 * 收货接口 2xx 不等于收货成功（2026-12-30 中危）：必须校验回包单号与状态。
 * 只有 RECEIVED / PARTIAL_RECEIVED 算本次入库落库；CREATED/PENDING_APPROVAL
 * 说明服务端未受理收货，REJECTED/CANCELLED/未知状态更不得报「已收货」并推进
 * 本地已提交快照（否则库存未入、页面却以为已入，差异被掩盖）。
 */
export function isSatellitePurchaseReceiveSuccess(
  result: { purchaseOrderId?: number | string | null; status?: string | null } | null | undefined,
  expectedOrderId: number | string,
  expectQtyDelta = true
): boolean {
  if (!result || String(result.purchaseOrderId ?? '') !== String(expectedOrderId)) return false;
  const key = String(result.status || '')
    .trim()
    .toUpperCase();
  if (key === 'RECEIVED' || key === 'PARTIAL_RECEIVED') return true;
  // 仅批次/效期修正（无数量增量）后端落库后状态仍是 CREATED，不得误报未确认
  return !expectQtyDelta && key === 'CREATED';
}

/**
 * 建单接口 2xx 同理：幂等回放可能回一张已驳回/已取消的旧单，
 * 不得报「已提交」并清幂等键。只有待审核/待收货/部分收货/已收货算受理。
 */
export function isSatellitePurchaseCreateAccepted(
  result: { purchaseOrderId?: number | string | null; status?: string | null } | null | undefined
): boolean {
  if (!result || result.purchaseOrderId == null || result.purchaseOrderId === '') return false;
  const key = String(result.status || '')
    .trim()
    .toUpperCase();
  return (
    key === 'PENDING_APPROVAL' ||
    key === 'CREATED' ||
    key === 'PARTIAL_RECEIVED' ||
    key === 'RECEIVED'
  );
}

/** 审批进度文案：待审核单须说清卡在哪个节点、待谁处理（后台同口径，姓名截断）。 */
export function satellitePurchaseApprovalText(order: {
  status?: string;
  approvalCurrentNodeName?: string | null;
  approvalPendingForMe?: boolean | null;
  approvalPendingAssigneeNames?: string[] | null;
  approvalSelfSubmitted?: boolean | null;
}): string {
  if (
    String(order?.status || '')
      .trim()
      .toUpperCase() !== 'PENDING_APPROVAL'
  )
    return '';
  const parts = ['待审核'];
  const node = String(order.approvalCurrentNodeName || '').trim();
  if (node) parts.push(node);
  const names = (order.approvalPendingAssigneeNames || [])
    .map((n) => String(n || '').trim())
    .filter(Boolean);
  if (names.length) {
    const shown = names.slice(0, 2).join('、');
    parts.push(`待${shown}${names.length > 2 ? `等${names.length}人` : ''}处理`);
  } else if (order.approvalPendingForMe === true) {
    parts.push('待您处理');
  } else {
    // 后端未回填待办人时明说未同步，不让提交人误以为没人审/已通过。
    parts.push('待处理人未同步，下拉刷新');
  }
  if (order.approvalSelfSubmitted === true) parts.push('您提交的单据');
  return parts.join(' · ');
}

/** 驳回原因文案：已驳回必须给原因（后端必填驳回原因并回填）；缺失时明说未同步。 */
export function satellitePurchaseRejectText(order: {
  status?: string;
  approvalRejectReason?: string | null;
}): string {
  if (
    String(order?.status || '')
      .trim()
      .toUpperCase() !== 'REJECTED'
  )
    return '';
  const reason = String(order.approvalRejectReason || '').trim();
  return reason ? `驳回原因：${reason}` : '驳回原因未同步，请联系审批人确认后再重新提交';
}

export type SatellitePurchaseStatusFilter =
  'ALL' | 'PENDING_APPROVAL' | 'RECEIVABLE' | 'RECEIVED' | 'REJECTED' | 'CANCELLED';

/** 单据列表本地筛选（后端只回最近 50 单）：状态分组 + 单号/供应商/仓库/参考号/商品关键词。 */
export function matchesSatellitePurchaseFilter(
  order: {
    purchaseOrderId?: number;
    supplierId?: string;
    supplierName?: string;
    warehouseId?: string;
    warehouseName?: string;
    status?: string;
    refNo?: string;
    notes?: string;
    approvalCurrentNodeName?: string | null;
    approvalPendingAssigneeNames?: string[] | null;
    lines?: { skuId?: string; skuName?: string }[];
  },
  filter: SatellitePurchaseStatusFilter,
  keyword: string
): boolean {
  const status = String(order?.status || '')
    .trim()
    .toUpperCase();
  if (filter === 'RECEIVABLE' && status !== 'CREATED' && status !== 'PARTIAL_RECEIVED') {
    return false;
  }
  if (filter !== 'ALL' && filter !== 'RECEIVABLE' && status !== filter) return false;
  const kw = String(keyword || '')
    .trim()
    .toLowerCase();
  if (!kw) return true;
  const haystack = [
    order.purchaseOrderId,
    order.supplierName,
    order.supplierId,
    order.warehouseName,
    order.warehouseId,
    order.refNo,
    order.notes,
    order.approvalCurrentNodeName,
    ...(order.approvalPendingAssigneeNames || []),
    ...(order.lines || []).flatMap((l) => [l.skuName, l.skuId])
  ]
    .filter((v) => v != null && String(v).trim())
    .join(' ')
    .toLowerCase();
  return haystack.includes(kw);
}

/** 申请页商品本地搜索：名称/编码（目录上限 80 种，靠搜索定位）。 */
export function matchesPurchaseSkuKeyword(
  line: { skuId?: string; skuName?: string },
  keyword: string
): boolean {
  const kw = String(keyword || '')
    .trim()
    .toLowerCase();
  if (!kw) return true;
  return `${line?.skuName || ''} ${line?.skuId || ''}`.toLowerCase().includes(kw);
}

export function canSubmitSatellitePurchase(input: {
  warehouseId: string;
  supplierId: string;
  lines: { selected: boolean; qty: number }[];
}): boolean {
  if (!input.warehouseId || !input.supplierId) return false;
  return input.lines.some((line) => line.selected && line.qty > 0);
}

/**
 * 提交按钮禁用原因（2026-12-24 体验审查：禁用须给缺项原因，不能只置灰）。
 * 与 canSubmitSatellitePurchase 同口径；可提交时返回 ''。
 */
export function satellitePurchaseSubmitHint(input: {
  warehouseId: string;
  supplierId: string;
  lines: { selected: boolean; qty: number }[];
}): string {
  const missing: string[] = [];
  if (!input.warehouseId) missing.push('选择仓库');
  if (!input.supplierId) missing.push('选择供应商');
  if (!input.lines.some((line) => line.selected && line.qty > 0)) {
    missing.push('至少选一种商品并填写件数');
  }
  return missing.length ? `还需：${missing.join('、')}` : '';
}

/** 收货行入参：receivedQty 是累计目标，alreadyReceived 是服务端已收（缺省按 0）。 */
export interface SatelliteReceiveLineInput {
  batchNo?: string;
  expiryDate?: string;
  receivedQty?: number;
  alreadyReceived?: number;
  /** 批次/效期被人工修正（无数量增量时也须提交修正，后端 P1-1）。 */
  batchEdited?: boolean;
}

/**
 * 本次真正提交的行：有数量增量，或批次/效期修正。
 * 整行未到时把实收数保持在已收数（未收过即 0）即可排除该行——
 * 此前下限钳到 1，整行缺货只能误收 1 件或靠改低别行触发部分模式绕过。
 */
export function satelliteReceiveSubmittedLines<T extends SatelliteReceiveLineInput>(
  lines: T[]
): T[] {
  return (lines || []).filter((line) => {
    const target = Number(line.receivedQty) || 0;
    const already = Number(line.alreadyReceived) || 0;
    return target > already || (line.batchEdited === true && target > 0);
  });
}

function addDaysToDateKey(dateKey: string, days: number): string {
  const [y, m, d] = dateKey.split('-').map(Number);
  const dt = new Date(Date.UTC(y, m - 1, d + days));
  return dt.toISOString().slice(0, 10);
}

/** 收货到期日下限：后端质检拒收临期 7 天内（expiry < 今天+7），前端先拦并说清。 */
export function satelliteReceiveMinExpiryDate(now = new Date()): string {
  return addDaysToDateKey(shanghaiDateKey(now), 7);
}

/** 确认收货按钮禁用原因：只查本次提交的行；可确认时返回 ''。 */
export function satelliteReceiveHint(
  lines: SatelliteReceiveLineInput[],
  todayKey: string = shanghaiDateKey(new Date())
): string {
  if (!lines.length) return '暂无可收货明细';
  const submitted = satelliteReceiveSubmittedLines(lines);
  if (!submitted.length) {
    return '还需：至少一行把实收数调到已收数以上（整行未到的保持已收数，本次不入库）';
  }
  const missing: string[] = [];
  if (submitted.some((l) => !String(l.batchNo || '').trim())) missing.push('补齐批次');
  if (submitted.some((l) => !String(l.expiryDate || '').trim())) missing.push('选择到期日');
  const minExpiry = addDaysToDateKey(todayKey, 7);
  if (
    submitted.some(
      (l) =>
        (Number(l.receivedQty) || 0) > (Number(l.alreadyReceived) || 0) &&
        String(l.expiryDate || '').trim() &&
        String(l.expiryDate).trim() < minExpiry
    )
  ) {
    missing.push(`到期日改到 ${minExpiry} 及以后（临期 7 天内会拒收）`);
  }
  return missing.length ? `还需：${missing.join('、')}` : '';
}

/**
 * 批次2 采购撤回可见性：仅待审核/待收货，且全行未收货未退货（与后端守卫同口径）。
 * 本人提交由后端校验（列表本就是本仓单据，他人单点了会 403 提示）。
 */
export function canWithdrawSatellitePurchase(order: {
  status?: string;
  lines?: { alreadyReceived?: number; returnedQty?: number }[];
}): boolean {
  const key = String(order?.status || '')
    .trim()
    .toUpperCase();
  if (key !== 'PENDING_APPROVAL' && key !== 'CREATED') return false;
  return (order.lines || []).every(
    (line) => !(Number(line.alreadyReceived) > 0) && !(Number(line.returnedQty) > 0)
  );
}

export function canReceiveSatellitePurchase(status: string): boolean {
  const key = String(status || '')
    .trim()
    .toUpperCase();
  return key === 'CREATED' || key === 'PARTIAL_RECEIVED';
}

export function defaultSatelliteReceiveBatch(now = new Date()): string {
  // MA-579：批次号日期取东八区（设备非 +8 时区时本地日会差一天）
  return shanghaiDateKey(now).replace(/-/g, '');
}

export function defaultSatelliteReceiveExpiry(now = new Date()): string {
  // 中国无夏令时：+90 天等价于 +90×24h
  return shanghaiDateKey(new Date(now.getTime() + 90 * 86400000));
}

/**
 * 采购数量直输解析（第四轮 B8）：只认非负整数，钳到 [min, max]。
 * 空/非法回 null（调用方恢复原值），避免手输把数量写成 NaN/小数污染提交。
 */
export function parsePurchaseQtyInput(
  raw: string,
  opts: { min?: number; max?: number } = {}
): number | null {
  const text = String(raw ?? '').trim();
  if (!/^\d+$/.test(text)) return null;
  const value = Number(text);
  if (!Number.isSafeInteger(value)) return null;
  const min = opts.min ?? 0;
  const max = opts.max ?? 9999;
  return Math.min(max, Math.max(min, value));
}

/** 申请页目录采购价行（金额一律整数分；展示时才转元）。 */
export interface PurchaseCatalogLine {
  /** 目录每件采购价（分），提交价与合计唯一口径，不再带入上次采购价。 */
  catalogUnitCostCents: number;
  /** 单个计量单位售价（分/罐等）；缺失或 <=0 时不展示售价、不做疑似判定。 */
  basePriceCents?: number;
  unit?: string;
  packQty?: number;
}

function purchaseUnitLabel(line: PurchaseCatalogLine): string {
  const unit = String(line.unit || '').trim();
  // 件装商品的计量单位应为罐/瓶等；目录 unit 缺失或误填「件」时，
  // 有件装回落「罐」，无件装就是按件计（此前一律回落罐，单件商品售价标成 ¥X/罐）。
  if (!unit || unit === '件') return normalizedPackQty(line.packQty) > 1 ? '罐' : '件';
  return unit;
}

/** 单据行计量单位文案（与申请页同口径，不再页面里写死「罐」）。 */
export function purchaseOrderLineUnitLabel(line: { unit?: string; packQty?: number }): string {
  return purchaseUnitLabel({ catalogUnitCostCents: 0, unit: line?.unit, packQty: line?.packQty });
}

function normalizedPackQty(packQty?: number): number {
  const n = Math.trunc(Number(packQty));
  return Number.isSafeInteger(n) && n > 0 ? n : 1;
}

/**
 * 申请页价格标签：每件采购价¥X（折合¥Y/罐）· 售价¥Z/罐。
 * 折合单价 = 每件采购价 ÷ 件装数，仅展示，四舍五入到分后转元；不参与提交与合计。
 * packQty<=1 时折合价与每件价相同，省略折合段；无售价时省略售价段。
 */
export function purchaseCatalogPriceLabel(line: PurchaseCatalogLine): string {
  const unit = purchaseUnitLabel(line);
  const packQty = normalizedPackQty(line.packQty);
  const catalogCents = Math.trunc(Number(line.catalogUnitCostCents) || 0);
  let label = `每件采购价${fmtMoney(catalogCents)}`;
  if (packQty > 1) {
    label += `（折合${fmtMoney(Math.round(catalogCents / packQty))}/${unit}）`;
  }
  const baseCents = Math.trunc(Number(line.basePriceCents) || 0);
  if (baseCents > 0) label += ` · 售价${fmtMoney(baseCents)}/${unit}`;
  return label;
}

/**
 * 疑似把单罐价录成每件采购价：件装数 >1 且每件采购价 <= 单罐售价。
 * 无售价（<=0）时无从判断，不误报。
 */
export function isSuspectSingleUnitPurchaseCost(line: PurchaseCatalogLine): boolean {
  const baseCents = Math.trunc(Number(line.basePriceCents) || 0);
  if (normalizedPackQty(line.packQty) <= 1 || baseCents <= 0) return false;
  return Math.trunc(Number(line.catalogUnitCostCents) || 0) <= baseCents;
}

/** 疑似录入提示文案（单位随目录 unit，缺失回落罐）。 */
export function suspectSingleUnitPurchaseCostHint(line: PurchaseCatalogLine): string {
  const unit = purchaseUnitLabel(line);
  return `每件采购价不高于单${unit}售价，疑似按单${unit}录入，请在后台核对目录采购价`;
}

/** 申请页合计（分）：只按目录每件采购价 × 件数，不带入上次价。 */
export function purchaseSelectedTotalCents(
  lines: (PurchaseCatalogLine & { selected: boolean; qty: number })[]
): number {
  return (lines || []).reduce((sum, line) => {
    if (!line.selected || !(line.qty > 0)) return sum;
    return sum + Math.trunc(Number(line.catalogUnitCostCents) || 0) * Math.trunc(line.qty);
  }, 0);
}

/** 单据行（金额整数分）。 */
export interface PurchaseOrderLineAmount {
  orderedQty: number;
  unitCostCents?: number;
  packQty?: number;
  returnedQty?: number;
}

/** 单据行金额（分）= 采购件数 × 每件单价；退货数只展示，不冲减单据总额。 */
export function purchaseLineAmountCents(line: PurchaseOrderLineAmount): number {
  const qty = Math.trunc(Number(line.orderedQty) || 0);
  const unitCostCents = Math.trunc(Number(line.unitCostCents) || 0);
  return qty > 0 && unitCostCents > 0 ? qty * unitCostCents : 0;
}

/** 单据总额（分）= 各行金额之和。 */
export function purchaseOrderTotalCents(lines?: PurchaseOrderLineAmount[] | null): number {
  return (lines || []).reduce((sum, line) => sum + purchaseLineAmountCents(line), 0);
}

/** 行金额文案：单价缺失/非正显示「暂无」，不冒充 ¥0.00（与后台 purchase-cost-display 同口径）。 */
export function purchaseLineAmountText(line: PurchaseOrderLineAmount): string {
  if (!(Number(line.unitCostCents) > 0)) return '暂无';
  return fmtMoney(purchaseLineAmountCents(line));
}

/** 整单合计文案：有行单价未填全时标注，不把不完整合计冒充整单金额；无行「暂无」。 */
export function purchaseOrderTotalText(lines?: PurchaseOrderLineAmount[] | null): string {
  if (!lines?.length) return '暂无';
  const incomplete = lines.some((line) => !(Number(line.unitCostCents) > 0));
  const total = fmtMoney(purchaseOrderTotalCents(lines));
  return incomplete ? `${total}（单价未填全）` : total;
}

/** 单据行总瓶数（总计量单位数）= 采购件数 × 件装数。 */
export function purchaseLineTotalUnits(line: PurchaseOrderLineAmount): number {
  const qty = Math.trunc(Number(line.orderedQty) || 0);
  return qty > 0 ? qty * normalizedPackQty(line.packQty) : 0;
}

/** 单据行待收件数 = 采购 - 服务端已收（alreadyReceived 优先，原始接口行用 receivedQty）。 */
export function purchaseLineRemainingQty(line: {
  orderedQty: number;
  receivedQty?: number;
  alreadyReceived?: number;
}): number {
  const ordered = Math.trunc(Number(line?.orderedQty) || 0);
  const received = Math.trunc(Number(line?.alreadyReceived ?? line?.receivedQty) || 0);
  return Math.max(0, ordered - Math.max(0, received));
}

/** 单据数量汇总（件）：种数/采购/已收/待收/已退，列表卡头一眼看清进度。 */
export function purchaseOrderQtySummary(
  lines?:
    | {
        orderedQty: number;
        receivedQty?: number;
        alreadyReceived?: number;
        returnedQty?: number;
      }[]
    | null
): {
  lineCount: number;
  orderedCases: number;
  receivedCases: number;
  remainingCases: number;
  returnedCases: number;
} {
  const rows = lines || [];
  return {
    lineCount: rows.length,
    orderedCases: rows.reduce(
      (sum, l) => sum + Math.max(0, Math.trunc(Number(l.orderedQty) || 0)),
      0
    ),
    receivedCases: rows.reduce(
      (sum, l) => sum + Math.max(0, Math.trunc(Number(l.alreadyReceived ?? l.receivedQty) || 0)),
      0
    ),
    remainingCases: rows.reduce((sum, l) => sum + purchaseLineRemainingQty(l), 0),
    returnedCases: rows.reduce(
      (sum, l) => sum + Math.max(0, Math.trunc(Number(l.returnedQty) || 0)),
      0
    )
  };
}

export function canConfirmSatelliteReceive(
  lines: SatelliteReceiveLineInput[],
  todayKey: string = shanghaiDateKey(new Date())
): boolean {
  // 只校验本次提交的行（有增量或批次修正）：整行未到/已收满的行不提交，
  // 不应因其批次被清空或效期临期而拦下整单（与 satelliteReceiveHint 同口径）。
  // 临期下限只查有增量的行：纯批次修正不触发后端质检拒收。
  const submitted = satelliteReceiveSubmittedLines(lines || []);
  if (!submitted.length) return false;
  const minExpiry = addDaysToDateKey(todayKey, 7);
  return submitted.every((line) => {
    if (!String(line.batchNo || '').trim() || !String(line.expiryDate || '').trim()) return false;
    const hasDelta = (Number(line.receivedQty) || 0) > (Number(line.alreadyReceived) || 0);
    return !hasDelta || String(line.expiryDate).trim() >= minExpiry;
  });
}
