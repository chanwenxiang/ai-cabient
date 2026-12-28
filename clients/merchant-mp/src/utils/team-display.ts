/**
 * 团队成员展示：角色/状态一律中文，禁止把 roleKey 铺到界面。
 */
const ROLE_LABELS: Record<string, string> = {
  merchant: '商户管理员',
  merchant_admin: '商户管理员',
  merchant_store_manager: '店长',
  merchant_finance: '财务',
  merchant_replenisher: '补货员',
  merchant_staff: '店员',
  merchant_service: '客服'
};

/** 像 merchant_store_manager 这种内部码，不能当中文名展示。 */
export function isInternalRoleKey(value?: string | null): boolean {
  const s = (value || '').trim();
  return /^[a-z][a-z0-9_]{2,}$/.test(s);
}

export function teamRoleLabel(roleKey?: string | null, roleName?: string | null): string {
  const name = (roleName || '').trim();
  if (name && !isInternalRoleKey(name)) return name;
  const key = (roleKey || '').trim();
  if (key && ROLE_LABELS[key]) return ROLE_LABELS[key];
  return '成员';
}

/**
 * 当前账号角色展示名（2026-12-24 体验审查：界面从不显示自己角色）。
 * /merchant/me 暂无 roleKey/roleName 字段，只能按权限面推导最贴近的角色名；
 * 后端下发角色字段后应优先用 teamRoleLabel(roleKey, roleName) 替换本推导。
 * 推导顺序与团队角色权限面对应：管团队=管理员，只看财务=财务，
 * 能定价/经营=店长，只有现场补货=补货员，其余=店员。无权限信息返回 ''（不瞎标）。
 */
export function merchantRoleLabelFromPerms(
  has: (perm: string) => boolean,
  hasAnyPermInfo: boolean
): string {
  if (!hasAnyPermInfo) return '';
  if (has('merchant:users:list')) return '商户管理员';
  const finance = has('merchant:wallet:view') || has('merchant:settlements:view');
  const operate = has('merchant:pricing:view') || has('merchant:analytics:view');
  const field = has('merchant:replenishment:view');
  if (finance && !operate && !field) return '财务';
  if (operate) return '店长';
  if (field && !finance) return '补货员';
  if (finance) return '财务';
  return '店员';
}

export function teamStatusLabel(status?: string | null): string {
  if (status === 'INACTIVE') return '已停用';
  if (status === 'ACTIVE') return '启用中';
  return '状态未知';
}

/**
 * 手机号脱敏展示：11 位手机号显 138****8001；其它长号码只留首尾，短号整段打码。
 * 团队列表/管理弹层不铺明文手机号（旁人瞥屏/截图即泄露）。空值返回 ''。
 * 后端对他人已下发脱敏号（138****8001）：确切掩码形态原样保留（与后端
 * PhoneMask 幂等口径一致），否则二次脱敏成 13****01、邀请对账也永不命中。
 */
export function maskTeamPhone(phoneNumber?: string | null): string {
  const phone = (phoneNumber || '').trim();
  if (!phone) return '';
  if (/^\d{3}\*{4}\d{4}$/.test(phone)) return phone;
  if (/^1\d{10}$/.test(phone)) return `${phone.slice(0, 3)}****${phone.slice(7)}`;
  if (phone.length > 6) return `${phone.slice(0, 2)}****${phone.slice(-2)}`;
  return '***';
}

export type TeamInviteMemberSnapshot = {
  phoneNumber?: string | null;
  displayName?: string | null;
  roleKey?: string | null;
  status?: string | null;
};

/**
 * 邀请请求抛错后能否对账为「已建号、临时密码已生效」。
 *
 * 两个前提缺一不可，缺了都会把未设置的临时密码误报为已邀请：
 * 1) outcomeUnknown：只有传输超时/网络失败/5xx 这类「服务端是否已落库未知」才对账；
 *    409 已注册、400/403 等明确驳回一律按失败报——哪怕列表里已有该成员（重复邀请、
 *    或快照后他人刚建号），那也不是本次邀请建的。
 * 2) 邀请前后同判据成员数增加：后端团队列表对他人手机号只下发脱敏号
 *    （138****8001），拿明文手机号与列表比对永远不命中——原 existedBefore
 *    明文快照因此恒假、对账恒假，超时后真建号也误报失败。故按脱敏号 +
 *    本次所选角色 + 显示名（空白时后端默认「商户成员」）+ 启用状态计数，
 *    邀请后比邀请前多一个才算本次建号；同脱敏号的存量成员不会冒充。
 */
export function isTeamInviteReconciledSuccess(input: {
  outcomeUnknown: boolean;
  phoneNumber: string;
  displayName?: string;
  roleKey: string;
  before: readonly TeamInviteMemberSnapshot[];
  after: readonly TeamInviteMemberSnapshot[];
}): boolean {
  if (!input.outcomeUnknown) return false;
  const masked = maskTeamPhone(input.phoneNumber);
  if (!masked) return false;
  const expectedName = (input.displayName || '').trim() || '商户成员';
  const matches = (u: TeamInviteMemberSnapshot) =>
    maskTeamPhone(u.phoneNumber) === masked &&
    (u.roleKey || '') === input.roleKey &&
    (u.displayName || '').trim() === expectedName &&
    u.status === 'ACTIVE';
  return input.after.filter(matches).length > input.before.filter(matches).length;
}

export function teamMemberTitle(
  displayName?: string | null,
  phoneNumber?: string | null,
  userId?: number | null
): string {
  const name = (displayName || '').trim();
  if (name) return name;
  const phone = maskTeamPhone(phoneNumber);
  if (phone) return phone;
  return userId != null ? `用户 ${userId}` : '成员';
}
