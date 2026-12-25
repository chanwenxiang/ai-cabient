/**
 * 审批处理人展示 / 超管判定 / 自审（自己提交自己审批）判定。
 *
 * 后端约定（inbox pendingTasks）：assigneeNames[]、submitterId、assignedToMe、selfSubmitted，
 * 超管可见全部待办。采购单行已有 approvalPendingAssigneeNames / approvalPendingForMe，
 * submitter 侧字段名以 approval* 前缀为惯例，故自审判定兼容多种字段名，
 * 任一命中即视为自审——宁可多弹一次确认，也不漏掉自审留痕。
 */

/** 处理人姓名文案：待张三处理 / 待张三、李四处理 / 待张三、李四等3人处理。 */
export function approvalAssigneeText(names: unknown, assignedToMe?: boolean | null): string {
  const list = Array.isArray(names)
    ? names.filter((n): n is string => typeof n === 'string' && !!n.trim()).map((n) => n.trim())
    : [];
  if (list.length === 1) return `待${list[0]}处理`;
  if (list.length === 2) return `待${list.join('、')}处理`;
  if (list.length > 2) return `待${list.slice(0, 2).join('、')}等${list.length}人处理`;
  if (assignedToMe === true) return '待我处理';
  if (assignedToMe === false) return '待他人处理';
  return '';
}

/** 超管判定与 OperatorManageView.canAssignAdminRole 同口径：角色名含「超级管理员」。 */
export function isSuperAdminRoleNames(roleNames: unknown): boolean {
  return Array.isArray(roleNames) && roleNames.some((n) => /超级管理员/i.test(String(n || '')));
}

const SELF_SUBMITTED_FLAGS = ['selfSubmitted', 'approvalSelfSubmitted'] as const;
const SUBMITTER_ID_FIELDS = [
  'submitterId',
  'approvalSubmitterId',
  'submittedById',
  'submittedBy',
  'createdById',
  'createdBy'
] as const;

/**
 * 是否「自己提交、自己审批」：后端 selfSubmitted 标志优先；
 * 无标志时用 submitter 类字段与当前用户 id 比对（数字/字符串统一按字符串比）。
 */
export function isSelfSubmitted(
  row: Record<string, unknown> | null | undefined,
  currentUserId?: string | number | null
): boolean {
  if (!row) return false;
  for (const flag of SELF_SUBMITTED_FLAGS) {
    if (row[flag] === true) return true;
  }
  const me = currentUserId == null ? '' : String(currentUserId).trim();
  if (!me) return false;
  for (const field of SUBMITTER_ID_FIELDS) {
    const value = row[field];
    if (value != null && String(value).trim() === me) return true;
  }
  return false;
}

/** 自审二次确认文案：明确这是自审、会留痕，确认后请求才带 selfReviewConfirmed=true。 */
export function selfReviewConfirmText(subjects: string[], approve: boolean): string {
  const list = subjects.filter(Boolean);
  const head =
    list.length <= 1
      ? `「${list[0] || '该单据'}」由你本人提交`
      : `其中 ${list.length} 单由你本人提交（${list.slice(0, 3).join('、')}${list.length > 3 ? '等' : ''}）`;
  return `${head}，现在由你本人${approve ? '审批通过' : '驳回'}属于自审。确认后将以自审方式提交并在审批记录中留痕（selfReviewConfirmed），事后可审计追溯。是否继续？`;
}
