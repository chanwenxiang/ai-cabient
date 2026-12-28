/**
 * 用户反馈运营页纯逻辑（可单测）。
 *
 * 回复可见性真相（2026-12-27 核后端 + 消费者端）：
 * `UserFeedbackService.reply` 把回复写入 user_feedback.reply 并追加
 * user_feedback_message（PLATFORM），随后 notifyConsumerDirectInApp 以回复全文
 * 发站内通知；消费者「我的反馈」直接渲染 reply。系统只有一个回复字段、
 * 没有内部备注字段 ⇒ 回复是用户可见的对外回复，绝不是运营内部备注。
 * 本模块文案常量与 FeedbackView 共用同一口径，避免再次自相矛盾。
 */
import { maskPhoneDisplay } from '@/utils/phone-mask';

/** 页头说明：回复用户可见 + 站内通知，内部备注无处可写、勿写进回复。 */
export const FEEDBACK_REPLY_VISIBILITY_TIP =
  '回复会发送给用户：用户可在「我的反馈」查看，并收到站内通知。系统暂无内部备注字段，内部处理意见请勿写进回复。';

/** 回复弹窗内警示（提交前确认同口径）。 */
export const FEEDBACK_REPLY_DIALOG_WARNING =
  '以下内容提交后用户即可在「我的反馈」看到，并会收到站内通知；请勿填写内部备注、处理结论以外的内部信息。';

/** 提交前二次确认文案：追加回复与首次回复区分（追加不会撤回已发出的上一条）。 */
export function feedbackReplyConfirmText(isAppend: boolean): string {
  return isAppend
    ? '确认追加回复？新回复提交后用户即可在「我的反馈」看到并收到站内通知，上一条已发出的回复不会被撤回或修改。'
    : '确认回复用户？回复提交后用户即可在「我的反馈」看到，并会收到站内通知。';
}

/**
 * 联系方式展示/导出脱敏（幂等）：后端运营列表已下发脱敏值，旧后端/异常回原文时
 * 展示层再兜一层，原文不得上屏、不得进导出文件。幂等只认确切掩码形态
 * （138****8000 / z****@域名 / w****3 / ****）：原先「含 `*` 即原样」会让用户
 * 自填的 `13800138000*` 整串上屏，非确切掩码先剥 `*` 再脱敏（与后端同口径）。
 * 手机号前 3 后 4（maskPhoneDisplay）；邮箱保留域名便于识别渠道；
 * 微信/支付宝等账号只留首尾各 1 字，短值整抹。空值返回空串。
 */
export function maskFeedbackContact(value?: string | null): string {
  const trimmed = String(value ?? '').trim();
  if (!trimmed) return '';
  if (
    /^1\d{2}\*{4}\d{4}$/.test(trimmed) ||
    /^.\*{4}@[^@]+$/.test(trimmed) ||
    /^.\*{4}.$/.test(trimmed) ||
    trimmed === '****'
  ) {
    return trimmed;
  }
  const raw = trimmed.replace(/\*/g, '');
  if (!raw) return '****';
  const at = raw.indexOf('@');
  if (at > 0 && at < raw.length - 1 && !raw.includes(' ')) {
    const local = raw.slice(0, at);
    const domain = raw.slice(at + 1);
    return `${local.slice(0, 1)}****@${domain}`;
  }
  return maskPhoneDisplay(raw);
}

/**
 * 类型标签：字典命中用字典文案；未知码显「未知类型」而不是统一洗成「反馈」
 * （洗掉后运营分不清是真反馈还是新类型未登记字典）；空值显「未分类」。
 */
export function feedbackTypeLabel(
  dictText: string | null | undefined,
  raw?: string | null
): string {
  const label = String(dictText ?? '').trim();
  if (label) return label;
  return String(raw ?? '').trim() ? '未知类型' : '未分类';
}

/** 状态标签：字典未登记的新状态不得空白，显「未知状态」（原码走 title 供排查）。 */
export function feedbackStatusLabel(
  dictText: string | null | undefined,
  raw?: string | null
): string {
  const label = String(dictText ?? '').trim();
  if (label) return label;
  return String(raw ?? '').trim() ? '未知状态' : '—';
}

/** 可回复状态：待处理首次回复、已处理追加回复（REPLIED 为历史别名，与后端守卫同口径）。 */
export function canReplyFeedback(status?: string | null): boolean {
  return status === 'PENDING' || status === 'HANDLED' || status === 'REPLIED';
}

/** 追加回复（已有对外回复发出，再发一条新的，不改旧条）。 */
export function isAppendReply(status?: string | null): boolean {
  return status === 'HANDLED' || status === 'REPLIED';
}

/**
 * 超期筛选适用状态：后端超期口径恒为 PENDING 且 SLA 已过，与已处理/已撤回/已关闭
 * 状态筛选叠加必然空列表——前端须禁用并清掉该勾选，不能让运营对着空表猜。
 */
export function isFeedbackOverdueApplicable(status?: string | null): boolean {
  return !status || status === 'PENDING';
}

/**
 * 空态口径：加载失败由 CrudTable 显示「加载失败」+重试（不走本函数）；
 * 真空分筛选无结果与全量无反馈——后者须明示来源与下一步，
 * 否则运营对着「暂无反馈 / 共 0 条」分不清是没人提交还是链路没通。
 */
export function feedbackEmptyText(hasFilters: boolean): string {
  return hasFilters ? '当前筛选下暂无反馈' : '暂无用户反馈';
}

export function feedbackEmptyHint(hasFilters: boolean): string {
  return hasFilters
    ? '可调整关键词、状态、类型或日期后重新查询，或重置筛选查看全部反馈。'
    : '消费者在小程序「意见反馈」提交后会出现在这里，可在此回复（用户可见）；暂无记录表示当前还没有用户提交，并非加载失败。';
}

/**
 * 评分双口径展示：rating 为提交时评分，satisfactionRating 为回复后处理满意度，
 * 两者不可混显（此前屏上只显 rating，满意度仅在导出里，运营看不到评价结果）。
 * 未评价明示「未评价」，不拿提交评分冒充满意度；非法值同样不直出。
 */
export function feedbackRatingDisplay(row: {
  rating?: number | null;
  satisfactionRating?: number | null;
}): { submitText: string; satisfactionText: string } {
  const valid = (v?: number | null) =>
    typeof v === 'number' && Number.isInteger(v) && v >= 1 && v <= 5 ? String(v) : null;
  const submit = valid(row.rating);
  const satisfaction = valid(row.satisfactionRating);
  return {
    submitText: submit ? `提交评分 ${submit}` : '提交评分 无',
    satisfactionText: satisfaction ? `满意度 ${satisfaction}` : '满意度 未评价'
  };
}

/**
 * 可物理删除状态：仅待处理（垃圾/误报）与已撤回。
 * 已处理反馈已有用户可见回复与处理记录，物理删会抹掉原文+回复+审计链，
 * 前端不给入口、后端同口径拒绝；未知状态同样不给删除入口。
 */
export function canDeleteFeedback(status?: string | null): boolean {
  return status === 'PENDING' || status === 'WITHDRAWN';
}
