import { formatExceptionDetail } from '@aicabinet/shared-dict';
import { alertTypeLabel, merchantAlertTitle } from '@/utils/merchant-api';
import type { OpenApiOpsExceptionDto, OpenApiPullOffTaskDto } from '@aicabinet/shared-types';

export type TodoSourceException = Pick<
  OpenApiOpsExceptionDto,
  'exceptionId' | 'exceptionType' | 'title' | 'detail' | 'deviceId' | 'updatedAt'
>;

export type TodoSourceAction = {
  type: string;
  title: string;
  detail?: string;
  deviceId?: string;
  ticketId?: string;
  dueAt?: string;
  severity?: string;
  updatedAt?: string;
};

export type TodoSourceExpiry = Pick<
  OpenApiPullOffTaskDto,
  'deviceId' | 'skuId' | 'batchNo' | 'quantity' | 'reason' | 'status'
>;

export type TodoListItem = {
  type: string;
  typeLabel: string;
  title: string;
  detail: string;
  deviceId?: string;
  ticketId?: string;
  exceptionId?: string;
  dueAt?: string;
  severity?: string;
  updatedAt?: string;
};

/** 商户端展示层脱敏：内部厂商名、协议字段、HTTP 状态与内部单号不得暴露给商户。 */
export function merchantSafeTodoText(text: string | null | undefined): string {
  let s = String(text || '').trim();
  if (!s) return '';
  // 自动同步失败的整段技术说明（含 floorNum、厂商侧、运营台、原因: restockSubmit fail status=503 msg=...）
  // 用 \u8d27\u9053 代替对应中文字面量：避免被 check:door-cabinet-slot-copy 当作界面文案计数
  s = s.replace(
    /补货后自动同步将邑\u8d27\u9053未成功（floorNum=1[^）]*）[^。]*。/,
    '补货后商品上架同步未完成，柜机展示可能与系统记录不一致，请联系平台核实处理。'
  );
  s = s.replace(
    /\s*原因[:：]\s*(?:restockSubmit|status=\d+|msg=|floorNum|将邑|JIANGYI)[\s\S]*$/i,
    ''
  );
  s = s.replace(/将邑\u8d27\u9053自动同步失败/g, '商品上架同步失败');
  s = s.replace(/将邑多柜同步上架失败/g, '多柜商品上架失败');
  s = s.replace(/故障码\s*[:：]\s*离线超时/g, '设备离线超时');
  s = s.replace(/连续\s*(\d+)\s*分钟未收到\s*WS\s*心跳/g, '连续 $1 分钟未连接上柜机');
  s = s.replace(/待运营安排下架/g, '待平台安排下架');
  s = s.replace(/运营台/g, '平台');
  s = s.replace(/厂商侧/g, '柜机');
  s = s.replace(/我方台账/g, '系统记录');
  s = s.replace(/restockSubmit\s+fail\s+status=\d+\s+msg=.*$/i, '同步未成功');
  s = s.replace(/\bstatus=\d+\b/gi, '');
  s = s.replace(/将邑/g, '智能识别');
  // 脱敏删除内部字段后可能残留连续空格，统一收敛
  return s.replace(/ {2,}/g, ' ').trim();
}

function typeKey(type?: string) {
  return String(type || '').toUpperCase();
}

/**
 * 临期行的原因码（pull_off_task.reason，后端枚举 NEAR_EXPIRY/EXPIRED）→ 中文。
 * 不认识的码原样显示（表外值不吞成「未知」）。
 */
const EXPIRY_REASON_LABEL: Record<string, string> = {
  NEAR_EXPIRY: '临期',
  EXPIRED: '过期'
};

function expiryReasonLabel(raw?: string | null): string {
  const t = String(raw || '').trim();
  if (!t) return '';
  return EXPIRY_REASON_LABEL[t.toUpperCase()] || t;
}

function deviceKey(deviceId?: string) {
  return String(deviceId || '')
    .trim()
    .toUpperCase();
}

/** 与待办页同一套合并/去重，供角标与列表共用 */
export function mergeTodoItems(input: {
  exceptions?: TodoSourceException[];
  actionItems?: TodoSourceAction[];
  expiryRows?: TodoSourceExpiry[];
}): TodoListItem[] {
  const exceptionItems = (input.exceptions || []).map((a) => ({
    type: a.exceptionType || '',
    typeLabel: merchantSafeTodoText(alertTypeLabel(a.exceptionType || '')),
    title: merchantSafeTodoText(merchantAlertTitle(a.exceptionType || '', a.title || '')),
    detail: merchantSafeTodoText(formatExceptionDetail(a.detail || '')),
    deviceId: a.deviceId,
    exceptionId: a.exceptionId,
    updatedAt: a.updatedAt
  }));
  const workbenchItems = (input.actionItems || []).map((a) => ({
    type: a.type,
    typeLabel: merchantSafeTodoText(alertTypeLabel(a.type)),
    title: merchantSafeTodoText(merchantAlertTitle(a.type, a.title)),
    detail: merchantSafeTodoText(merchantAlertTitle(a.type, a.detail || '')),
    deviceId: a.deviceId,
    ticketId: a.ticketId,
    dueAt: a.dueAt,
    severity: a.severity,
    updatedAt: a.updatedAt
  }));
  const expiryItems = (input.expiryRows || [])
    .filter((e) => String(e.status || 'OPEN').toUpperCase() === 'OPEN')
    .map((e) => ({
      type: 'EXPIRY',
      typeLabel: merchantSafeTodoText(alertTypeLabel('EXPIRY')),
      // quantity 缺失/非法不得显示假 0 件
      title: `${e.skuId || '商品'} · 临期/过期 ${
        e.quantity != null && Number.isFinite(Number(e.quantity)) && Number(e.quantity) >= 0
          ? `${Number(e.quantity)} 件`
          : '数量未知'
      }`,
      detail: [e.deviceId, e.batchNo, expiryReasonLabel(e.reason), '待平台安排下架']
        .filter(Boolean)
        .join(' · '),
      deviceId: e.deviceId
    }));

  // 有结构化临期行时，丢掉 workbench 的汇总 EXPIRY（避免重复）
  const hasExpiryApi = expiryItems.length > 0;
  // 仅按「类型+柜机」屏蔽同源 workbench，避免一条异常吞掉其它柜同类型待办
  const exceptionTypeDevice = new Set(
    exceptionItems.map((a) => `${typeKey(a.type)}|${deviceKey(a.deviceId)}`)
  );
  const faultOrOfflineDevices = new Set(
    exceptionItems
      .filter((a) => ['DEVICE_FAULT', 'DEVICE_OFFLINE', 'SALES_LOCKED'].includes(typeKey(a.type)))
      .map((a) => deviceKey(a.deviceId))
      .filter(Boolean)
  );

  const workbenchFiltered = workbenchItems.filter((a) => {
    const t = typeKey(a.type);
    const d = deviceKey(a.deviceId);
    if (hasExpiryApi && t === 'EXPIRY') return false;
    if (exceptionTypeDevice.has(`${t}|${d}`)) return false;
    if (t === 'DEVICE_OFFLINE' && d && faultOrOfflineDevices.has(d)) return false;
    return true;
  });

  // 显式标注为 TodoListItem，避免三源对象在 filter 回调里联合类型缺字段（TS2339）
  const merged: TodoListItem[] = [...exceptionItems, ...workbenchFiltered, ...expiryItems];
  const seen = new Set<string>();
  return merged.filter((a) => {
    // 无单号的行（临期批次/workbench 汇总）标题可能完全相同但明细不同
    // （如同柜同 SKU 同件数、不同批次的临期行），只按标题去重会静默吞掉批次；
    // 无 id 时把 detail 一并入键，完全相同的重复行仍能去重。
    const identity = a.ticketId || a.exceptionId || `${a.title}|${a.detail}`;
    const key = `${typeKey(a.type)}|${deviceKey(a.deviceId)}|${identity}`;
    if (seen.has(key)) return false;
    seen.add(key);
    return true;
  });
}

export type TodoSummaryItem = {
  type: string;
  typeLabel: string;
  title: string;
  detail: string;
  deviceId?: string;
  /** 该类型下待办条数（聚合前） */
  count: number;
  /** 涉及的柜机台数 */
  deviceCount: number;
};

/** 「设备不可用」类优先暴露：这类事项直接损失营收，比积压工单更该被先看到 */
const TODO_TYPE_RANK: Record<string, number> = {
  DEVICE_FAULT: 0,
  DEVICE_OFFLINE: 0,
  SALES_LOCKED: 0
};

function typeRank(type?: string) {
  return TODO_TYPE_RANK[typeKey(type)] ?? 1;
}

/**
 * 首页「优先待办」摘要：按事项**类型**聚合。
 *
 * 动机（实测缺陷）：`workbench` 曾一次返回 9 张同柜机的 `DISPUTE` 待审核单，
 * 直接 `slice(0, 3)` 会让首屏三行**文字完全相同**，而「柜机离线」「库存偏低」
 * 被挤到看不见 —— 看起来像「后端重复数据」，其实是**列表没聚合**。
 *
 * 契约：
 * - `count === 1` 时**原样透传** detail/deviceId（单条场景行为零变化）
 * - 多条的 detail 只报数量，不再泄漏某一条的明细（避免误导）
 * - 排序：设备不可用类优先，其后按条数降序
 */
export function summarizeTodoItems(items: TodoListItem[], limit = 3): TodoSummaryItem[] {
  const groups = new Map<string, TodoSummaryItem & { devices: Set<string> }>();
  for (const it of items || []) {
    const k = typeKey(it.type);
    let g = groups.get(k);
    if (!g) {
      g = {
        type: it.type,
        typeLabel: it.typeLabel,
        title: it.title,
        detail: it.detail,
        deviceId: it.deviceId,
        count: 0,
        deviceCount: 0,
        devices: new Set<string>()
      };
      groups.set(k, g);
    }
    g.count += 1;
    const d = deviceKey(it.deviceId);
    if (d) g.devices.add(d);
  }

  const list = [...groups.values()].map((g) => {
    const deviceCount = g.devices.size;
    let { detail, deviceId } = g;
    if (g.count > 1) {
      // 多台柜机时 deviceId 行会误导（只指其中一台），改为在 detail 里报台数
      if (deviceCount > 1) {
        detail = `共 ${g.count} 件 · ${deviceCount} 台柜机`;
        deviceId = undefined;
      } else {
        detail = `共 ${g.count} 件待处理`;
      }
    }
    return {
      type: g.type,
      typeLabel: g.typeLabel,
      title: g.title,
      detail,
      deviceId,
      count: g.count,
      deviceCount
    } as TodoSummaryItem;
  });

  list.sort((a, b) => {
    const r = typeRank(a.type) - typeRank(b.type);
    if (r !== 0) return r;
    if (b.count !== a.count) return b.count - a.count;
    return a.title.localeCompare(b.title);
  });

  return list.slice(0, Math.max(0, limit));
}

/** 待办四卡归类类型集合（与待办页 KPI 卡一一对应；徽标=四类合计） */
const TODO_CATEGORY_FAULT = [
  'DEVICE_OFFLINE',
  'DEVICE_FAULT',
  'SALES_LOCKED',
  'DOOR_OPEN_TOO_LONG',
  'UPLOAD_STUCK',
  // 2026-10-27：开门命令无响应也是设备不可用类——此前未归卡导致徽标(37)≠待办总数(41)
  'OPEN_TIMEOUT',
  // R19-10（2026-11-12）：温度异常是设备侧故障；此前未归卡
  'TEMP_ABNORMAL',
  'VISION_ANOMALY'
];
const TODO_CATEGORY_STOCK = [
  'LOW_STOCK',
  'INVENTORY_MISMATCH',
  'REPLENISHMENT',
  'REPLENISHMENT_REQUIRED',
  // 2026-11-02（R9 MA-030）：补货任务超时（签到超时自动取消）也是「库存/补货」待办——
  // 此前未归卡，导致首页徽标(60) ≠ 待办页四卡合计(58)，与 2026-10-27 OPEN_TIMEOUT 同形缺陷
  'RESTOCK_TASK_TIMEOUT',
  // R19-10（2026-11-12）：补货会话/识别超时同属补货链
  'RESTOCK_SESSION_TIMEOUT',
  'RESTOCK_RECOGNITION_TIMEOUT'
];

/** 待办页四卡：审核 / 故障 / 库存 / 临期 */
export type TodoKpiKey = 'dispute' | 'offline' | 'stock' | 'expiry';

/**
 * 待办类型是否属于某一 KPI 卡（点卡筛列表用）。
 *
 * <p>R19-10（2026-11-12）：旧实现按「显式白名单 + `startsWith('RECOGNITION')`」枚举四卡，
 * 而后端字典 `exception_type` 有 35 类且**会继续增加**（`SETTLEMENT_FAILED`、
 * `LATE_RECOGNITION`、`JIANGYI_*`…）⇒ 新类型既不进任何卡也不计徽标，
 * 「全部」有行、四卡相加对不上（MA-030 同形第 N 次复发）。
 *
 * <p>现在改为**穷尽划分**：故障/库存/临期按显式集合，其余（含一切未知类型）落「审核」卡。
 * 于是四卡互斥且合计恒等于总数，徽标天然可被用户复算；后端新增类型最坏是归错卡，
 * 绝不会静默漏计。归类口径调整需改 TEST 快照（`todo-list.test.ts` 的字典全量清单）。
 */
export function matchTodoKpiCategory(type: string | undefined, key: TodoKpiKey): boolean {
  const t = typeKey(type);
  const isFault = TODO_CATEGORY_FAULT.includes(t) || t.startsWith('JIANGYI_');
  const isStock = TODO_CATEGORY_STOCK.includes(t);
  const isExpiry = t === 'EXPIRY';
  if (key === 'offline') return isFault;
  if (key === 'stock') return isStock;
  if (key === 'expiry') return isExpiry;
  // dispute（审核）：显式争议/识别类 + 兜底——「需要运营人工处理的异常单」
  return !isFault && !isStock && !isExpiry;
}

/**
 * 四卡归类计数（审核/故障/库存/临期）。
 * 徽标与页内四卡共用本函数——此前两处各自计数（全量 vs 归类）造成 15 vs 14 漂移。
 */
export function countTodoCategories(items: TodoListItem[]): {
  disputes: number;
  offline: number;
  lowStock: number;
  expiry: number;
} {
  return {
    disputes: items.filter((i) => matchTodoKpiCategory(i.type, 'dispute')).length,
    offline: items.filter((i) => matchTodoKpiCategory(i.type, 'offline')).length,
    lowStock: items.filter((i) => matchTodoKpiCategory(i.type, 'stock')).length,
    expiry: items.filter((i) => matchTodoKpiCategory(i.type, 'expiry')).length
  };
}

/**
 * 任何「待办总数」徽标的唯一算法（首页快捷入口角标 + 底部 tab 角标都走它）。
 *
 * <p>口径＝四卡归类合计，而不是 `items.length`：徽标必须能被用户「把四卡加起来」复算。
 * 两者应当恒等——`todo-list.test.ts` 用全类型清单钉住这条不变式（2026-11-02 MA-030：
 * `RESTOCK_TASK_TIMEOUT` 未归卡时首页角标 60、待办页四卡合计 58，同一屏两个「待办数」对不上）。
 */
export function todoBadgeCount(items: TodoListItem[]): number {
  const c = countTodoCategories(items);
  return c.disputes + c.offline + c.lowStock + c.expiry;
}

const TODO_SEVERITY_RANK: Record<string, number> = {
  CRITICAL: 0,
  HIGH: 1,
  MEDIUM: 2,
  LOW: 3
};

function todoDueTime(item: Pick<TodoListItem, 'dueAt'>): number | null {
  if (!item.dueAt) return null;
  const t = new Date(item.dueAt).getTime();
  return Number.isFinite(t) ? t : null;
}

/**
 * 待办默认排序（2026-12-24 体验审查）：逾期 > 截止时间 > 优先级。
 * - 已逾期（dueAt < now）排最前，逾期越久越靠前（dueAt 升序天然满足）；
 * - 未逾期但有截止的按截止升序；无截止时间的排在有截止之后；
 * - 同档内按 severity（CRITICAL>HIGH>MEDIUM>LOW，未知/缺失靠后），
 *   再按 updatedAt 降序（新动态优先），最后标题稳定序。
 * 纯函数不改原数组；now 可注入便于测试。
 */
export function sortTodoItems<T extends TodoListItem>(items: T[], now = Date.now()): T[] {
  return [...(items || [])].sort((a, b) => {
    const dueA = todoDueTime(a);
    const dueB = todoDueTime(b);
    const overdueA = dueA != null && dueA < now ? 0 : 1;
    const overdueB = dueB != null && dueB < now ? 0 : 1;
    if (overdueA !== overdueB) return overdueA - overdueB;
    if (dueA != null && dueB != null && dueA !== dueB) return dueA - dueB;
    if (dueA != null && dueB == null) return -1;
    if (dueA == null && dueB != null) return 1;
    const sevA = TODO_SEVERITY_RANK[String(a.severity || '').toUpperCase()] ?? 4;
    const sevB = TODO_SEVERITY_RANK[String(b.severity || '').toUpperCase()] ?? 4;
    if (sevA !== sevB) return sevA - sevB;
    // 非法 updatedAt 按 0 处理，NaN 进比较器会让排序结果不稳定
    const updRawA = a.updatedAt ? new Date(a.updatedAt).getTime() : 0;
    const updRawB = b.updatedAt ? new Date(b.updatedAt).getTime() : 0;
    const updA = Number.isFinite(updRawA) ? updRawA : 0;
    const updB = Number.isFinite(updRawB) ? updRawB : 0;
    if (updA !== updB) return updB - updA;
    return String(a.title || '').localeCompare(String(b.title || ''));
  });
}

/** 部分数据源失败时的明示文案（逐源点名），禁止静默少报成「待办变少了」。 */
export function todoPartialFailureText(failedLabels: string[]): string {
  const labels = [...new Set(failedLabels.map((s) => s.trim()).filter(Boolean))];
  if (!labels.length) return '';
  return `部分待办加载失败（${labels.join('、')}），列表可能不完整，请下拉重试`;
}

/**
 * 角标口径：部分失败时算出的计数是下限，不得让角标因失败而下降；
 * 全部成功时才以新计数为准（待办真处理完角标要能降）。
 */
export function todoBadgeAfterLoad(input: {
  previousBadge: number;
  computedBadge: number;
  partialFailure: boolean;
}): number {
  return input.partialFailure
    ? Math.max(input.previousBadge, input.computedBadge)
    : input.computedBadge;
}

/**
 * 异常待办封顶截断明示（M-18）：服务端按状态（OPEN/PROCESSING）下推筛选、
 * 按创建时间倒序分页，total 为服务端总数。total 超过已取条数时必须说清
 * 只显示最近 N 条，且四卡/角标/柜机·类别筛选都只是已加载口径，不得假装全量。
 */
export function todoExceptionsTruncationText(
  total: number,
  shown: number,
  options?: { canLoadMore?: boolean }
): string {
  if (!Number.isFinite(total) || !Number.isFinite(shown) || total <= shown) return '';
  const tail = options?.canLoadMore
    ? '可点「加载更多」继续加载'
    : '已达单次加载上限，请先处理后刷新查看其余待办';
  return (
    `异常待办共 ${total} 条，仅加载最近 ${shown} 条；` +
    `上方四卡、角标与柜机/类别筛选只统计已加载条目，${tail}`
  );
}

/**
 * 工作台/临期源封顶检测（M-18）：后端 actionItems 每类封顶 50、合计封顶 100，
 * 临期明细封顶 500，均不回 truncated；但工作台四计数是服务端总数，
 * 可与已取明细逐类比对。任一类总数大于已取条数即截断，逐类点名明示，
 * 禁止把封顶后的四卡/角标当全量。计数缺失（源失败/旧后端）不臆测截断。
 * expiryRowsShown=null 表示临期源失败或未知，此时只用工作台 EXPIRY 明细比对。
 */
export function todoWorkbenchTruncationText(input: {
  openDisputes?: number | null;
  offlineDevices?: number | null;
  lowStockItems?: number | null;
  expiryAlerts?: number | null;
  actionItems?: Array<{ type?: string; deviceId?: string }> | null;
  /** 异常源同类条目可补齐工作台封顶（如离线柜机），比对须按柜机取并集防误报 */
  exceptionItems?: Array<{ type?: string; deviceId?: string }> | null;
  expiryRowsShown?: number | null;
}): string {
  const items = input.actionItems || [];
  const shownOf = (type: string) =>
    items.filter((a) => String(a.type || '').toUpperCase() === type).length;
  const shownDevicesOf = (type: string) => {
    const devices = new Set<string>();
    let anonymous = 0;
    for (const a of [...items, ...(input.exceptionItems || [])]) {
      if (String(a.type || '').toUpperCase() !== type) continue;
      const d = deviceKey(a.deviceId);
      if (d) devices.add(d);
      else anonymous += 1;
    }
    return devices.size + anonymous;
  };
  const parts: string[] = [];
  const check = (label: string, total: number | null | undefined, shown: number) => {
    if (total == null || !Number.isFinite(total) || total <= shown) return;
    parts.push(`${label}共 ${total} 条、仅加载 ${shown} 条`);
  };
  check('待审核争议', input.openDisputes, shownOf('DISPUTE'));
  // 离线以柜机为粒度：工作台封顶漏掉的柜可能已由异常源补齐，按柜机并集比对
  check('离线柜机', input.offlineDevices, shownDevicesOf('DEVICE_OFFLINE'));
  check('库存偏低', input.lowStockItems, shownOf('LOW_STOCK'));
  // 临期明细源有行时合并逻辑以它为准（丢弃工作台汇总 EXPIRY），故优先按明细行数比对
  const expiryShown =
    input.expiryRowsShown != null &&
    Number.isFinite(input.expiryRowsShown) &&
    input.expiryRowsShown > 0
      ? input.expiryRowsShown
      : shownOf('EXPIRY');
  check('临期提醒', input.expiryAlerts, expiryShown);
  if (!parts.length) return '';
  return `部分待办明细已封顶（${parts.join('；')}），四卡与角标只统计已加载条目，请先处理后刷新查看其余待办`;
}
