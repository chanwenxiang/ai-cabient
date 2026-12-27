/**
 * 常驻柜偏好（merchant day-ops）。
 * 2026-12-27 P2：按账号隔离——storage 键带 merchant_user_id，换账号读不到
 * 上一账号的常驻柜；旧版无账号键一律作废删除。未登录不读不写。
 */
const LEGACY_KEY = 'merchant_preferred_device_id';
const USER_KEY = 'merchant_user_id';

function storageKey(): string {
  try {
    const uid = String(uni.getStorageSync(USER_KEY) || '').trim();
    return uid ? `${LEGACY_KEY}:${uid}` : '';
  } catch {
    return '';
  }
}

function dropLegacy(): void {
  try {
    uni.removeStorageSync(LEGACY_KEY);
  } catch {
    /* ignore */
  }
}

export function getPreferredDeviceId(): string {
  dropLegacy();
  const key = storageKey();
  if (!key) return '';
  try {
    return String(uni.getStorageSync(key) || '').trim();
  } catch {
    return '';
  }
}

export function setPreferredDeviceId(deviceId?: string | null) {
  dropLegacy();
  const key = storageKey();
  if (!key) return;
  const id = String(deviceId || '').trim();
  if (!id) {
    uni.removeStorageSync(key);
    return;
  }
  uni.setStorageSync(key, id);
}

export function clearPreferredDeviceId() {
  dropLegacy();
  const key = storageKey();
  if (key) uni.removeStorageSync(key);
}
