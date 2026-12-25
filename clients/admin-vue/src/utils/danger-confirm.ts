import { ElMessageBox } from 'element-plus';

/**
 * 危险确认统一口径（2026-12-24 四端体验审查 §三.13）：
 * 确认面必须同时说清「动作 + 对象 + 金额 + 后果 + 是否可恢复」，
 * 确认按钮写动作本身（禁止「确定」），取消按钮写「取消，不执行」，
 * 禁止把「取消」当业务分支（业务二选一必须各自写明，如「仅退款不回库」）。
 */
export interface DangerConfirmSpec {
  /** 动作，如「全额退款」「批量删除」；同时用作确认按钮文案 */
  action: string;
  /** 对象，如「订单 ORD-123」「选中的 5 行」 */
  target: string;
  /** 金额文案（已格式化，如「¥12.30」）；无金额动作可省略 */
  amountText?: string;
  /** 后果，如「将原路退回用户支付账户，库存不回库」 */
  consequence: string;
  /** 是否可恢复；缺省按不可恢复表述（危险动作默认从严） */
  recoverable?: boolean;
}

export function buildDangerConfirmText(spec: DangerConfirmSpec): string {
  const amount = spec.amountText ? `，金额 ${spec.amountText}` : '';
  const recover = spec.recoverable ? '操作后仍可恢复。' : '操作后不可撤销。';
  return `确认对${spec.target}执行「${spec.action}」${amount}？\n${spec.consequence}\n${recover}该操作会写入审计记录。`;
}

/** 弹出统一危险确认；用户确认返回 true，取消/关闭返回 false（不抛错）。 */
export async function confirmDanger(spec: DangerConfirmSpec): Promise<boolean> {
  try {
    await ElMessageBox.confirm(buildDangerConfirmText(spec), spec.action, {
      type: 'warning',
      confirmButtonText: spec.action,
      cancelButtonText: '取消，不执行',
      distinguishCancelAndClose: true
    });
    return true;
  } catch {
    return false;
  }
}
