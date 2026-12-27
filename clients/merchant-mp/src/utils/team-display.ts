/**
 * 团队成员展示：角色/状态一律中文，禁止把 roleKey 铺到界面。
 */
const ROLE_LABELS: Record<string, string> = {
  merchant: '商户管理员',
  merchant_admin: '商户管理员',
  merchant_store_manager: '店长',
  merchant_finance: '财务',
  merchant_replenisher: '补货员',
  merchant_staff: '店员'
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
 */
export function maskTeamPhone(phoneNumber?: string | null): string {
  const phone = (phoneNumber || '').trim();
  if (!phone) return '';
  if (/^1\d{10}$/.test(phone)) return `${phone.slice(0, 3)}****${phone.slice(7)}`;
  if (phone.length > 6) return `${phone.slice(0, 2)}****${phone.slice(-2)}`;
  return '***';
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
