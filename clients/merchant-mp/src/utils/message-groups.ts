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
  return `${String(m.bizType || '').toUpperCase()}|${String(m.title || '')}|${String(m.bizId ?? '')}`;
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

  for (const m of list) {
    const dayKey = messageDayKey(m.createdAt);
    let group = groupByDay.get(dayKey);
    if (!group) {
      group = { dayKey, dayLabel: messageDayLabel(dayKey, now), rows: [] };
      groupByDay.set(dayKey, group);
      // 输入是时间倒序：分组与行都按「首次出现」的先后顺次追加；日期无法确定的分组自然落在最后
      groups.push(group);
    }
    const key = `${dayKey}::${mergeKey(m)}`;
    let row = rowByMerge.get(key);
    if (!row) {
      row = { key, items: [], lead: m, unread: false, bodies: [], hiddenBodies: 0 };
      rowByMerge.set(key, row);
      group.rows.push(row);
    }
    const raw = String(m.body ?? '');
    // 先判重再入列：入列后它会匹配到自己，正文永远进不了展示列表
    const isNewBody = !row.items.some((x) => String(x.body ?? '') === raw);
    row.items.push(m);
    row.unread = row.unread || !m.read;
    if (isNewBody) {
      if (row.bodies.length < MAX_MESSAGE_BODIES) row.bodies.push(bodyOf(m));
      else row.hiddenBodies += 1;
    }
  }
  return groups;
}
