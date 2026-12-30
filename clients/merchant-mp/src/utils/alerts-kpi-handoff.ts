/**
 * 「待办」是 tabBar 页：`uni.switchTab` 不能带 query，参数只能走一次性 storage 交接。
 * 写：工作台「待关注」四格 / 优先待办行 / 消息中心告警入口；读后即删：alerts.vue onShow，
 * 避免下次直接切「待办」Tab 又被上次的类别/柜机筛住。
 * 交接必须同时声明柜机口径：带 deviceId 只看该柜，不带则清掉旧柜机筛选——
 * 否则目标类别的待办会被上次的柜机筛选藏空（定位失效）。
 * 交接带账号与时间戳：switchTab 失败/用户改道后残留的旧交接，
 * 不得在下次手动切 Tab（或换账号后）突然生效把列表筛空。
 */
import type { TodoKpiKey } from '@/utils/todo-list';

export const ALERTS_KPI_HANDOFF_KEY = 'merchant_alerts_kpi';
const KPI_KEYS: TodoKpiKey[] = ['dispute', 'offline', 'stock', 'expiry'];
const HANDOFF_TTL_MS = 5 * 60_000;

export type AlertsHandoff = { category: TodoKpiKey | ''; deviceId: string };

function currentUserId(): string {
  try {
    return String(uni.getStorageSync('merchant_user_id') || '').trim();
  } catch {
    return '';
  }
}

function writeHandoff(category: TodoKpiKey | '', deviceId: string) {
  try {
    uni.setStorageSync(
      ALERTS_KPI_HANDOFF_KEY,
      JSON.stringify({ category, deviceId, uid: currentUserId(), at: Date.now() })
    );
  } catch {
    /* 交接失败只是落到待办页默认筛选，不阻断跳转 */
  }
}

export function writeAlertsKpiHandoff(kpi: TodoKpiKey, deviceId = '') {
  writeHandoff(kpi, String(deviceId || '').trim());
}

/** 无具体定位的告警入口：清掉旧类别+柜机筛选再进待办。 */
export function writeAlertsClearHandoff() {
  writeHandoff('', '');
}

/**
 * 按柜筛选待办交接：bizId/柜机号作为定位键，待办页按该柜筛选；
 * 未命中时待办页明示未找到，不冒充已定位。
 * 注：消息中心 DEVICE/ALERT 通知已改直达柜机详情（utils/notification-nav），
 * 不再走本交接；本函数供工作台等「看该柜待办」入口使用。
 */
export function writeAlertsDeviceHandoff(deviceId: string) {
  writeHandoff('', String(deviceId || '').trim());
}

export function consumeAlertsKpiHandoff(): AlertsHandoff | null {
  let raw = '';
  try {
    raw = String(uni.getStorageSync(ALERTS_KPI_HANDOFF_KEY) || '');
    if (raw) uni.removeStorageSync(ALERTS_KPI_HANDOFF_KEY);
  } catch {
    return null;
  }
  if (!raw) return null;
  // 旧版只存类别字符串，兼容一版
  if (KPI_KEYS.includes(raw as TodoKpiKey)) return { category: raw as TodoKpiKey, deviceId: '' };
  try {
    const parsed = JSON.parse(raw) as Partial<AlertsHandoff> & { uid?: string; at?: number };
    // 无时间戳的旧格式交接无法判新鲜度，按残留丢弃（升级窗口内至多丢一次定位）
    if (typeof parsed.at !== 'number' || !Number.isFinite(parsed.at)) return null;
    if (Date.now() - parsed.at > HANDOFF_TTL_MS || parsed.at > Date.now()) return null;
    if (String(parsed.uid || '') !== currentUserId()) return null;
    const category = KPI_KEYS.includes(parsed.category as TodoKpiKey)
      ? (parsed.category as TodoKpiKey)
      : '';
    return { category, deviceId: String(parsed.deviceId || '').trim() };
  } catch {
    return null;
  }
}
