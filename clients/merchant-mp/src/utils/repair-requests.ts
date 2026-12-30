/**
 * 商户维修申请：分页 / 取消判定 / 提交 body / 默认柜选择。
 * 纯函数：禁止依赖 uni / merchantApi。
 */

/** 维修工单列表首屏/翻页大小（与 disputes/orders 同口径 50）。 */
export const REPAIR_PAGE_SIZE = 50;

/** 标题长度下限/上限与备注上限（下限与后端 2..100 口径一致，上限与表单 maxlength 同源）。 */
export const REPAIR_TITLE_MIN_LENGTH = 2;
export const REPAIR_TITLE_MAX_LENGTH = 100;
export const REPAIR_REMARK_MAX_LENGTH = 200;

export type RepairTicketLike = {
  ticketId?: string | number | null;
  status?: string | null;
  source?: string | null;
  /** 后端按查看人下发：创建人本人或商户管理员且商户自报 OPEN 时为 true */
  canCancel?: boolean | null;
};

export type RepairPageResponse<T extends RepairTicketLike> = T[] | { items?: T[]; total?: number };

function normalizeItems<T extends RepairTicketLike>(res: RepairPageResponse<T>): T[] {
  return Array.isArray(res) ? res : res?.items || [];
}

function normalizeTotal<T extends RepairTicketLike>(
  res: RepairPageResponse<T>,
  itemCount: number
): number {
  if (Array.isArray(res)) return itemCount;
  const total = Number(res?.total ?? itemCount);
  return Number.isFinite(total) && total >= 0 ? total : itemCount;
}

/** 首屏重置列表（pageIndex=0）。 */
export function applyRepairFirstPage<T extends RepairTicketLike>(
  res: RepairPageResponse<T>
): { list: T[]; total: number; pageIndex: number; hasMore: boolean } {
  const list = normalizeItems(res);
  const total = normalizeTotal(res, list.length);
  return { list, total, pageIndex: 0, hasMore: list.length < total };
}

/** 追加一页：按 ticketId 去重，更新 hasMore。空页不改写 total。 */
export function appendRepairPageItems<T extends RepairTicketLike>(input: {
  list: T[];
  pageIndex: number;
  res: RepairPageResponse<T>;
  pageSize: number;
  previousTotal: number;
}): { list: T[]; total: number; pageIndex: number; hasMore: boolean; appended: number } {
  const items = normalizeItems(input.res);
  if (!items.length) {
    return {
      list: input.list,
      total: input.previousTotal,
      pageIndex: input.pageIndex,
      hasMore: false,
      appended: 0
    };
  }
  const seen = new Set(input.list.map((t) => String(t.ticketId ?? '')).filter(Boolean));
  const appendedRows = items.filter((t) => {
    const id = String(t.ticketId ?? '');
    return Boolean(id) && !seen.has(id);
  });
  const list = input.list.concat(appendedRows);
  const total = normalizeTotal(input.res, list.length);
  return {
    list,
    total,
    pageIndex: input.pageIndex,
    hasMore: list.length < total && items.length >= input.pageSize,
    appended: appendedRows.length
  };
}

/**
 * 仅商户自报（source=MERCHANT）、待处理（OPEN）、有提交权限且后端下发
 * canCancel=true 的工单可取消。取消限创建人、商户管理员可代取消，后端
 * service 层判定为准并按查看人下发 canCancel（商户 DTO 不下发 createdBy，
 * 前端无从自行判定创建人）；canCancel 缺失（旧后端）按不可取消 fail-closed，
 * 不显示入口让队友点完吃 403。平台派单（OPS）与来源缺失同样不显示。
 */
export function canCancelRepair(
  item: RepairTicketLike | null | undefined,
  hasRequestPerm: boolean
): boolean {
  return Boolean(
    hasRequestPerm &&
    item?.ticketId != null &&
    item.status === 'OPEN' &&
    String(item.source || '').toUpperCase() === 'MERCHANT' &&
    item.canCancel === true
  );
}

/**
 * OPEN 商户自报单但当前账号无权取消（非创建人且非商户管理员，或 canCancel
 * 未下发）：页面明示原因，不让用户以为入口丢了。无提交权限时不提示
 * （整区已按权限收口，再提示取消资格是噪音）。
 */
export function showRepairCancelHint(
  item: RepairTicketLike | null | undefined,
  hasRequestPerm: boolean
): boolean {
  return Boolean(
    hasRequestPerm &&
    item?.ticketId != null &&
    item.status === 'OPEN' &&
    String(item.source || '').toUpperCase() === 'MERCHANT' &&
    item.canCancel !== true
  );
}

export interface RepairCreateBody {
  deviceId: string;
  title: string;
  faultType: string;
  priority: string;
  remark?: string;
  /** V672 幂等键：同键同载荷回放原单 */
  idempotencyKey?: string;
}

/**
 * 组装提交 body：各字段 trim，空备注省略（不发空串）。
 * 柜机/标题/故障类型/优先级缺失或标题、备注超长时返回 null（页面据此拦截，不发请求）。
 */
export function buildRepairCreateBody(input: {
  deviceId?: string | null;
  title?: string | null;
  faultType?: string | null;
  priority?: string | null;
  remark?: string | null;
  idempotencyKey?: string | null;
}): RepairCreateBody | null {
  const deviceId = String(input.deviceId || '').trim();
  const title = String(input.title || '').trim();
  const faultType = String(input.faultType || '').trim();
  const priority = String(input.priority || '').trim();
  const remark = String(input.remark || '').trim();
  if (!deviceId || !title || !faultType || !priority) return null;
  if (title.length < REPAIR_TITLE_MIN_LENGTH) return null;
  if (title.length > REPAIR_TITLE_MAX_LENGTH) return null;
  if (remark.length > REPAIR_REMARK_MAX_LENGTH) return null;
  const body: RepairCreateBody = { deviceId, title, faultType, priority };
  if (remark) body.remark = remark;
  const idempotencyKey = String(input.idempotencyKey || '').trim();
  if (idempotencyKey) body.idempotencyKey = idempotencyKey;
  return body;
}

export type RepairDeviceLike = {
  deviceId?: string | null;
  merchantId?: string | null;
};

function sameId(a?: string | null, b?: string | null): boolean {
  const left = String(a || '')
    .trim()
    .toUpperCase();
  const right = String(b || '')
    .trim()
    .toUpperCase();
  return Boolean(left) && left === right;
}

/** picker 柜机按当前组织收窄（org 为空 = 全部可见柜机）。 */
export function filterRepairDevicesByOrg<T extends RepairDeviceLike>(
  devices: readonly T[],
  orgMerchantId?: string | null
): T[] {
  const org = String(orgMerchantId || '').trim();
  if (!org) return [...devices];
  return devices.filter((d) => String(d.merchantId || '').trim() === org);
}

/**
 * 深链柜机落点判定：
 * - 'none'：无深链；'ok'：在当前组织可见列表内；
 * - 'outside-org'：柜机可见但不在当前组织（警告文案须与不可见区分）；
 * - 'not-visible'：不在可见列表（解绑/无权限等）。
 */
export function classifyRepairDeepLinkDevice<T extends RepairDeviceLike>(
  allDevices: readonly T[],
  visibleDevices: readonly T[],
  deepLinkDeviceId?: string | null
): 'none' | 'ok' | 'outside-org' | 'not-visible' {
  const deep = String(deepLinkDeviceId || '').trim();
  if (!deep) return 'none';
  if (visibleDevices.some((d) => sameId(d.deviceId, deep))) return 'ok';
  if (allDevices.some((d) => sameId(d.deviceId, deep))) return 'outside-org';
  return 'not-visible';
}

/**
 * 默认柜下标：深链 > 手选 > 常驻柜 > 第一台。
 * 候选不在可见列表时逐级回落；列表为空返回 0（页面据空列表禁用提交）。
 */
export function pickRepairDeviceIndex<T extends RepairDeviceLike>(
  devices: readonly T[],
  candidates: {
    deepLinkDeviceId?: string | null;
    manualDeviceId?: string | null;
    preferredDeviceId?: string | null;
  }
): number {
  for (const candidate of [
    candidates.deepLinkDeviceId,
    candidates.manualDeviceId,
    candidates.preferredDeviceId
  ]) {
    const idx = devices.findIndex((d) => sameId(d.deviceId, candidate));
    if (idx >= 0) return idx;
  }
  return 0;
}
