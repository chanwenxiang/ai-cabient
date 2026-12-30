import type { OpenApiNotificationDto } from '@aicabinet/shared-types';
import { shanghaiDateKey } from '@aicabinet/shared-uni/format';

/**
 * 消息中心「按日聚合」（MA-511 ③）。
 *
 * 消息接口只给一个按时间倒序的平铺列表。实际数据里同一天会出现多条指向同一业务对象的同名通知
 * （如两条「经营日报」的业务编号都是同一个日期：一条销售额口径、一条净入账口径），平铺时列表被同名消息刷屏。
 *
 * 这里只做展示层重排，不改任何一条消息的已读 / 跳转语义：
 * - 先按创建时间的**本地日期**分组（「今天 / 昨天 / M月D日」）；
 * - 同一天内「同类型 + 同标题 + 同业务编号」的消息并成一行：正文去重后逐条保留，
 *   任一条未读整行即算未读，点开按最新一条跳转。
 * 业务编号不同的同名通知（如同一日的多笔提现）是彼此独立的事件，不合并。
 */
export interface MessageRow {
  key: string;
  /** 同一行里的全部消息，按传入顺序（接口为时间倒序） */
  items: OpenApiNotificationDto[];
  /** 最新一条：决定标题、时间与跳转 */
  lead: OpenApiNotificationDto;
  unread: boolean;
  /** 去重后的正文，最多 MAX_MESSAGE_BODIES 条 */
  bodies: string[];
  /** 与 bodies 平行：每条展示正文对应的消息 id 集（同正文多条全含） */
  bodyItemIds: (number | null)[][];
  /** 因超出上限而没展示出来的、内容互不相同的正文条数 */
  hiddenBodies: number;
}

export interface MessageDayGroup {
  dayKey: string;
  /** 日期标签；无法确定日期的消息归入末尾分组，标签为空（页面不渲染分组标题） */
  dayLabel: string;
  rows: MessageRow[];
}

export interface BuildMessageDayGroupsOptions {
  /** 注入「当前时间」，便于测试；缺省取系统时间 */
  now?: Date;
  /** 正文如何转成展示文案（页面用它做业务编号改写）；缺省原样 */
  bodyOf?: (m: OpenApiNotificationDto) => string;
}

export const MAX_MESSAGE_BODIES = 3;

const UNKNOWN_DAY_KEY = '';
const DAY_MS = 24 * 60 * 60 * 1000;

/**
 * 日键必须与展示层同源东八区（formatDateTimeMinute 用的就是东八区墙钟）。
 * 曾按设备本地时区取 `getFullYear/getDate`：设备在 UTC 时，北京 00:30 的消息
 * 展示为「次日 00:30」，却分在前一天的分组里（MA-579）。
 */
function dayKeyOfDate(d: Date): string {
  return shanghaiDateKey(d);
}

/** ISO 时间串 → 本地日期键；缺失或无法解析返回空串 */
export function messageDayKey(t?: string | null): string {
  if (!t) return UNKNOWN_DAY_KEY;
  const d = new Date(t);
  return Number.isNaN(d.getTime()) ? UNKNOWN_DAY_KEY : dayKeyOfDate(d);
}

export function messageDayLabel(dayKey: string, now: Date): string {
  if (!dayKey) return '';
  const [y, m, d] = dayKey.split('-').map(Number);
  if (!y || !m || !d) return '';
  const nowKey = dayKeyOfDate(now);
  if (dayKey === nowKey) return '今天';
  // 中国无夏令时：减 24h 即东八区「昨天」；不能用本地 Date 构造（会带回设备时区口径）
  if (dayKey === dayKeyOfDate(new Date(now.getTime() - DAY_MS))) return '昨天';
  return y === Number(nowKey.slice(0, 4)) ? `${m}月${d}日` : `${y}年${m}月${d}日`;
}

function mergeKey(m: OpenApiNotificationDto): string {
  // 商户维度必须进键：多商户聚合视图下同 bizId（如日结日期键）会跨商户串行，
  // 正文/未读/跳转只剩一行，另一商户的消息被吞（2026-12-29 审查）。
  // recipientMerchantId 由后端 merchantNotifications 回填（n.getMerchantId()）。
  return `${String(m.recipientMerchantId || '')}|${String(m.bizType || '').toUpperCase()}|${String(m.title || '')}|${String(m.bizId ?? '')}`;
}

/**
 * 同一 id 重复出现（接口重试/分页重叠/上游重复投递的同一行）只保留第一条：
 * 否则列表重复、未读数翻倍、点开还会对同一 id 重复标已读。
 * id 缺失的行无法判定同一性，全部保留（靠行级唯一键区分展示）。
 */
export function dedupeNotifications(
  list: readonly OpenApiNotificationDto[]
): OpenApiNotificationDto[] {
  const seen = new Set<number>();
  return list.filter((m) => {
    if (m.id == null) return true;
    if (seen.has(m.id)) return false;
    seen.add(m.id);
    return true;
  });
}

export function buildMessageDayGroups(
  list: readonly OpenApiNotificationDto[],
  options: BuildMessageDayGroupsOptions = {}
): MessageDayGroup[] {
  const now = options.now ?? new Date();
  const bodyOf = options.bodyOf ?? ((m) => String(m.body ?? ''));
  const groups: MessageDayGroup[] = [];
  const groupByDay = new Map<string, MessageDayGroup>();
  const rowByMerge = new Map<string, MessageRow>();
  const seenBodiesByRow = new Map<MessageRow, Set<string>>();

  let rowSeq = 0;
  for (const m of dedupeNotifications(list)) {
    const dayKey = messageDayKey(m.createdAt);
    let group = groupByDay.get(dayKey);
    if (!group) {
      group = { dayKey, dayLabel: messageDayLabel(dayKey, now), rows: [] };
      groupByDay.set(dayKey, group);
      groups.push(group);
    }
    // 无 bizId 的同名通知无法证明是同一业务对象（如多条系统通知/公告），
    // 按 mergeKey 合并会把独立事件吞成一行、未读与跳转只剩最新一条 ⇒ 每条独立成行。
    // 中危（2026-12-30）：recipientMerchantId 缺失同理——多商户聚合视图下
    // 同 bizId（如日结日期键）无法证明同属一个商户，合并后点开一行会把
    // 另一商户的消息一并标已读（串号误标）。缺商户维度一律独立成行。
    const hasBizId = String(m.bizId ?? '').trim() !== '';
    const hasMerchant = String(m.recipientMerchantId ?? '').trim() !== '';
    const key =
      hasBizId && hasMerchant
        ? `${dayKey}::${mergeKey(m)}`
        : `${dayKey}::solo:${rowSeq++}:${m.id ?? ''}`;
    let row = rowByMerge.get(key);
    if (!row) {
      row = {
        key,
        items: [],
        lead: m,
        unread: false,
        bodies: [],
        bodyItemIds: [],
        hiddenBodies: 0
      };
      rowByMerge.set(key, row);
      group.rows.push(row);
    }
    // 按**展示文案**判重：原文不同但改写后相同（如单号被统一改写）时，
    // 原文判重会把同一句话在聚合行里重复铺两遍。
    const displayBody = bodyOf(m);
    let seenBodies = seenBodiesByRow.get(row);
    if (!seenBodies) {
      seenBodies = new Set();
      seenBodiesByRow.set(row, seenBodies);
    }
    const isNewBody = !seenBodies.has(displayBody);
    seenBodies.add(displayBody);
    row.items.push(m);
    row.unread = row.unread || !m.read;
    if (isNewBody) {
      if (row.bodies.length < MAX_MESSAGE_BODIES) {
        row.bodies.push(displayBody);
        row.bodyItemIds.push([m.id ?? null]);
      } else row.hiddenBodies += 1;
    } else {
      const bodyIdx = row.bodies.indexOf(displayBody);
      if (bodyIdx >= 0) row.bodyItemIds[bodyIdx].push(m.id ?? null);
    }
  }
  // 日期倒序、未知日期恒在最后：不能只靠「首次出现」——未知日期行若排在接口前面，
  // 它会顶到列表最上方且没有日期标签，看起来像最新消息。
  return groups.sort((a, b) => {
    if (!a.dayKey) return 1;
    if (!b.dayKey) return -1;
    return b.dayKey.localeCompare(a.dayKey);
  });
}

/**
 * 点开聚合行可标已读的条目：只标正文真正展示出来的（前 visibleBodyCount 条
 * 去重正文对应的消息）。被折叠的「另有 N 条」用户没看过，一并标已读是误标；
 * 它们保持未读，行未读点继续挂着提示还有未看内容。
 */
export function markableMessageItems(
  row: MessageRow,
  visibleBodyCount: number
): OpenApiNotificationDto[] {
  const ids = new Set(row.bodyItemIds.slice(0, visibleBodyCount).flat());
  return row.items.filter((m) => ids.has(m.id ?? null));
}
