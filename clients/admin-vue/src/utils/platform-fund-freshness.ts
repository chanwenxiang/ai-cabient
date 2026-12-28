/**
 * 平台资金池备付余额新鲜度。
 *
 * updatedAt 的口径是「余额上次变动或对账核对时间」（后端 adjustBalance 随余额推进、
 * 微信账单对账平推进核对时间）。支付宝/银行等无自动对账的账户只能靠人工登记推进，
 * 长期不动时余额可能已与渠道实盘脱节，必须显式标陈旧，不能与新鲜余额同等展示
 * （2026-12-28 验收：余额 ¥0.00、更新时间停在 2026-11-24，与当日对账成功并存）。
 *
 * 阈值：微信账单对账每日跑（10:30 主跑 / 14:30 重试），正常账户 2 天内必有推进；
 * 超 2 天标黄提醒核对，超 7 天标红。阈值是运营口径，调整只改这里。
 */
export const FUND_BALANCE_STALE_WARN_DAYS = 2;
export const FUND_BALANCE_STALE_DANGER_DAYS = 7;

export interface FundBalanceFreshness {
  /** 距上次余额变动/核对的整天数；updatedAt 缺失/非法为 null */
  ageDays: number | null;
  level: 'fresh' | 'warn' | 'danger' | 'unknown';
  /** 陈旧/未知时的标签文案；fresh 为空串（不打扰正常行） */
  label: string;
  /** el-tag 类型：unknown 用中性 info——时间不明不等于已确认陈旧，不能与超 7 天同等标红 */
  tagType: 'success' | 'warning' | 'danger' | 'info';
}

export function fundBalanceFreshness(
  updatedAt: string | null | undefined,
  now: Date = new Date()
): FundBalanceFreshness {
  const ts = updatedAt ? Date.parse(updatedAt) : NaN;
  if (!Number.isFinite(ts)) {
    return {
      ageDays: null,
      level: 'unknown',
      label: '更新时间未知，余额新鲜度不明',
      tagType: 'info'
    };
  }
  const ageDays = Math.floor((now.getTime() - ts) / 86_400_000);
  if (ageDays > FUND_BALANCE_STALE_DANGER_DAYS) {
    return {
      ageDays,
      level: 'danger',
      label: `已 ${ageDays} 天未更新/核对，请核对渠道实盘`,
      tagType: 'danger'
    };
  }
  if (ageDays > FUND_BALANCE_STALE_WARN_DAYS) {
    return { ageDays, level: 'warn', label: `已 ${ageDays} 天未更新/核对`, tagType: 'warning' };
  }
  return { ageDays, level: 'fresh', label: '', tagType: 'success' };
}
