/**
 * 组织切换上下文（CB-050 扩展，2026-10-16 用户拍板）。
 * 后端商户数据本就按 allowedMerchantIds（绑定商户+下级树）放行，
 * 切换组织 = 前端选定 merchantId 后在设备/柜机列表做上下文过滤，不做鉴权切换。
 *
 * 2026-12-27 P2：按账号隔离——storage 键带 merchant_user_id，换账号（哪怕没走登出、
 * 直接登录覆盖会话）也读不到上一账号的组织；旧版无账号键一律作废删除。
 * 未登录时不读不写（无账号可绑，写了就是下个账号的残留）。
 */
const LEGACY_KEY = 'merchant_org_filter';
const USER_KEY = 'merchant_user_id';

function currentUserId(): string {
  try {
    return String(uni.getStorageSync(USER_KEY) || '').trim();
  } catch {
    return '';
  }
}

function storageKey(): string {
  const uid = currentUserId();
  return uid ? `${LEGACY_KEY}:${uid}` : '';
}

function dropLegacy(): void {
  try {
    uni.removeStorageSync(LEGACY_KEY);
  } catch {
    /* ignore */
  }
}

export function getOrgFilter(): string {
  dropLegacy();
  const key = storageKey();
  if (!key) return '';
  try {
    return String(uni.getStorageSync(key) || '');
  } catch {
    return '';
  }
}

export function setOrgFilter(merchantId: string): void {
  dropLegacy();
  const key = storageKey();
  if (!key) return;
  try {
    if (merchantId) {
      uni.setStorageSync(key, merchantId);
    } else {
      uni.removeStorageSync(key);
    }
  } catch {
    /* 存储失败静默：过滤仅影响展示范围 */
  }
}

/**
 * 不可见组织自动清：visibleIds 为服务端权威可见组织集（me.merchants）。
 * 空集 = 不可知（接口失败/未绑定），不清——弱网不能把用户选的组织洗掉。
 * 返回生效的组织 id（'' = 全部组织）。
 */
export function reconcileOrgFilter(visibleIds: readonly string[]): string {
  const current = getOrgFilter();
  if (!current || !visibleIds.length) return current;
  if (visibleIds.includes(current)) return current;
  setOrgFilter('');
  return '';
}
