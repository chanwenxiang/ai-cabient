/**
 * 组织过滤的公共判定（CB-079）。
 *
 * 「切换组织」只是前端展示上下文，不改后端授权范围（后端始终按 allowedMerchantIds 全树放行），
 * 因此这里只负责「按所选组织收窄展示」，不承担任何鉴权语义。
 *
 * 2026-10-31：柜机页曾出现「chip 计数按全树、列表按组织」两个口径同屏，故把判定抽成一处，
 * 页面必须让列表与计数走同一个 scope，避免再各自写一遍过滤条件。
 */
export type OrgDeviceRow = { deviceId?: string; merchantId?: string };

/**
 * 该组织下的 deviceId 集合；返回 null 表示**不按组织收窄**（仅未选组织时）。
 *
 * 已选组织但设备表为空（真无柜或拉取失败后 softFallback 空表）返回空集
 * fail-closed：原 fail-open 会把全树任务当本组织展示，多商户串行操作
 * （2026-12-29 审查）。调用方拿到空集须明示（见 resolveOrgScopeState）。
 */
export function orgDeviceScope(
  org: string | undefined | null,
  devices: readonly OrgDeviceRow[]
): Set<string> | null {
  const key = (org || '').trim();
  if (!key) return null;
  const ids = new Set<string>();
  for (const d of devices) {
    if (d.deviceId && d.merchantId === key) ids.add(d.deviceId);
  }
  return ids;
}

/**
 * 组织范围三态：未选组织不收窄；已选且设备表拉取失败 blocked（fail-closed
 * 且须明示重试）；已选且拉取成功按设备表收窄（空集=该组织确无柜机）。
 */
export function resolveOrgScopeState(
  org: string | undefined | null,
  devices: readonly OrgDeviceRow[],
  devicesLoadFailed: boolean
): { scope: Set<string> | null; blocked: boolean } {
  const key = (org || '').trim();
  if (!key) return { scope: null, blocked: false };
  if (devicesLoadFailed) return { scope: new Set<string>(), blocked: true };
  return { scope: orgDeviceScope(key, devices), blocked: false };
}

/**
 * 按组织设备集收窄行；scope 为 null 时原样返回。
 *
 * 没有 deviceId 的行（不归属任何柜机，如账号级提醒）保留 —— 组织管不到它。
 */
export function keepRowsInOrg<T>(
  rows: readonly T[],
  scope: Set<string> | null,
  deviceIdOf: (row: T) => string | undefined
): T[] {
  if (!scope) return [...rows];
  return rows.filter((row) => {
    const id = deviceIdOf(row);
    return !id || scope.has(id);
  });
}
