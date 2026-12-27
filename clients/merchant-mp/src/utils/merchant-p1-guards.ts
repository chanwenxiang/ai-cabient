/**
 * 2026-12-27 商户小程序 P1 守卫纯函数：批量定价确认 / 草稿版本冲突 /
 * 设备指令忙碌与防重复 / 订单柜机筛选失效与导出口径。
 * 金额一律整数分；禁止依赖 uni / merchantApi，页面负责取数、弹框与渲染。
 */

// ── 定价：批量清空 / 0 元 / 低于成本 ─────────────────────────────

export interface BatchPricingRow {
  overridePriceCents?: number | null;
  unitCostCents?: number | null;
  basePriceCents?: number | null;
}

export interface BatchPricingAssessment {
  total: number;
  /** 空价时真正会被取消覆盖、恢复基准价的条数（无覆盖价的行本就是基准价） */
  clearOverrideCount: number;
  /** 统一价严格低于每支成本的条数（等于成本不算低于，毛利为 0 由预览警示） */
  belowCostCount: number;
  unknownCostCount: number;
  /** 0 元价前端直接拦截，不走确认放行 */
  zeroBlocked: boolean;
  needsConfirm: boolean;
  confirmTitle: string;
  confirmContent: string;
}

export function assessBatchPricing(
  priceCents: number | null,
  rows: BatchPricingRow[]
): BatchPricingAssessment {
  const total = rows.length;
  const clearOverrideCount = rows.filter((r) => r.overridePriceCents != null).length;
  let belowCostCount = 0;
  let unknownCostCount = 0;
  if (priceCents != null && priceCents > 0) {
    for (const r of rows) {
      if (r.unitCostCents == null) unknownCostCount += 1;
      else if (priceCents < r.unitCostCents) belowCostCount += 1;
    }
  }
  const zeroBlocked = priceCents === 0;
  const parts: string[] = [];
  let confirmTitle = '确认批量调价';
  if (priceCents == null && total > 0) {
    confirmTitle = '确认批量恢复基准价';
    parts.push(
      `已选 ${total} 条，统一价为空将取消覆盖价、恢复基准价：其中 ${clearOverrideCount} 条当前有覆盖价会被取消` +
        (total > clearOverrideCount
          ? `，其余 ${total - clearOverrideCount} 条本就是基准价`
          : '') +
        '。恢复后消费者将按基准价购买，确认执行？'
    );
  }
  if (belowCostCount > 0) {
    confirmTitle = '统一价低于成本';
    parts.push(
      `已选 ${total} 条中 ${belowCostCount} 条统一价低于每支成本，卖出将亏本` +
        (unknownCostCount > 0 ? `；另有 ${unknownCostCount} 条成本未录、无法判断是否亏本` : '') +
        '。确认仍要批量保存？'
    );
  }
  return {
    total,
    clearOverrideCount,
    belowCostCount,
    unknownCostCount,
    zeroBlocked,
    needsConfirm: parts.length > 0,
    confirmTitle,
    confirmContent: parts.join('\n')
  };
}

// ── 定价草稿：基线版本与冲突 ─────────────────────────────────────

/**
 * 草稿基线版本：刷新后保留的未保存草稿必须沿用它产生时的版本，
 * 不得被新行 priceVersion 覆盖（否则旧草稿借新版本提交、绕过乐观锁）。
 * 非保留草稿（与服务端一致或新行）基线即当前版本。
 */
export function resolveDraftBaseline(input: {
  preserved: boolean;
  previousBaseVersion?: number | null;
  previousVersion?: number | null;
  currentVersion?: number | null;
}): number {
  if (input.preserved) {
    if (input.previousBaseVersion != null) return Number(input.previousBaseVersion);
    if (input.previousVersion != null) return Number(input.previousVersion);
  }
  return Number(input.currentVersion ?? 0);
}

export function draftVersionConflict(
  baseVersion: number | null | undefined,
  currentVersion: number | null | undefined
): boolean {
  if (baseVersion == null) return false;
  return Number(baseVersion) !== Number(currentVersion ?? 0);
}

// ── 设备指令：购物/补货中禁止停售与重启，防重复下发 ───────────────

const TERMINAL_SESSION_STATES = new Set([
  '',
  'NONE',
  'IDLE',
  'CLOSED',
  'COMPLETED',
  'COMPLETE',
  'CANCELLED',
  'CANCELED',
  'FINISHED',
  'ENDED'
]);

/** 未知非空会话态按进行中处理（fail-closed）：宁可禁止停售/重启，不可购物中误发。 */
export function deviceBusyReason(
  activeSessionState: string | null | undefined,
  replenishmentInProgress: boolean | null | undefined
): string {
  if (replenishmentInProgress) return '补货中';
  const st = String(activeSessionState || '')
    .trim()
    .toUpperCase();
  if (TERMINAL_SESSION_STATES.has(st)) return '';
  if (st === 'SHOPPING') return '消费者购物中（门已开）';
  if (st === 'OPENING' || st === 'CREATED') return '消费者开门中';
  return '有进行中会话';
}

/** 恢复售卖不打断会话，可放行；停售/重启在购物或补货中禁止。 */
export function commandBlockedWhileBusy(command: string, busyReason: string): boolean {
  return !!busyReason && (command === 'LOCK' || command === 'REBOOT');
}

export const DEVICE_COMMAND_COOLDOWN_MS = 10_000;

/**
 * 现有 deviceCommand 契约只有 {command, reason}，无幂等键字段，前端不臆造。
 * 同一指令在冷却窗内禁止重复下发（含结果未知的失败重试，避免服务端已收到又发一遍）。
 */
export function shouldBlockDuplicateCommand(
  last: { command: string; at: number } | null | undefined,
  command: string,
  now: number,
  windowMs: number = DEVICE_COMMAND_COOLDOWN_MS
): boolean {
  if (!last || last.command !== command) return false;
  const elapsed = now - last.at;
  return elapsed >= 0 && elapsed < windowMs;
}

// ── 订单：柜机筛选失效回收与导出口径 ─────────────────────────────

/** options 成功加载后校验记忆/深链柜机仍在当前组织柜机内，否则清筛选。 */
export function reconcileDeviceFilter(
  filterDeviceId: string,
  optionValues: string[]
): { value: string; cleared: boolean } {
  if (!filterDeviceId) return { value: '', cleared: false };
  if (optionValues.includes(filterDeviceId)) return { value: filterDeviceId, cleared: false };
  return { value: '', cleared: true };
}

/** 导出口径明示：与列表同柜机/组织请求，但不受状态、时间、关键词影响。 */
export function ordersExportScopeText(input: {
  deviceId?: string;
  deviceLabel?: string;
  merchantId?: string;
}): string {
  const scope = input.deviceId
    ? `所选柜机「${input.deviceLabel || input.deviceId}」${input.merchantId ? '（限当前所选组织）' : ''}`
    : input.merchantId
      ? '当前所选组织的全部柜机'
      : '全部柜机';
  return `导出范围为${scope}的全部订单（按此范围请求），不受状态、时间、关键词筛选影响`;
}

/**
 * 导出前柜机归属门闩：柜机下拉已成功加载（有真实柜机选项）却不含当前筛选柜机时，
 * 说明筛选是切组织/解绑前的残留，导出参数（旧柜+新组织）与页面所见口径不一致，
 * 必须拦下让用户刷新确认，不得按交集悄悄导出空表或旧柜数据。
 * 下拉未加载/加载失败（只有「全部柜机」）时不拦：导出参数与列表同为柜机+组织。
 */
export function ordersExportDeviceGate(
  filterDeviceId: string,
  optionValues: string[]
): { ok: boolean; message: string } {
  if (!filterDeviceId) return { ok: true, message: '' };
  const realOptions = optionValues.filter(Boolean);
  if (!realOptions.length || realOptions.includes(filterDeviceId)) {
    return { ok: true, message: '' };
  }
  return {
    ok: false,
    message: '原筛选柜机已不在当前组织柜机列表，请下拉刷新确认筛选后再导出'
  };
}
