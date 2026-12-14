/**
 * 「待办」是 tabBar 页：`uni.switchTab` 不能带 query，参数只能走一次性 storage 交接。
 * 写：工作台「待关注」四格（库存偏低 / 临期提醒）；读后即删：alerts.vue onShow，
 * 避免下次直接切「待办」Tab 又被上次的类别筛住。
 */
import type { TodoKpiKey } from '@/utils/todo-list';

export const ALERTS_KPI_HANDOFF_KEY = 'merchant_alerts_kpi';
const KPI_KEYS: TodoKpiKey[] = ['dispute', 'offline', 'stock', 'expiry'];

export function writeAlertsKpiHandoff(kpi: TodoKpiKey) {
  uni.setStorageSync(ALERTS_KPI_HANDOFF_KEY, kpi);
}

export function consumeAlertsKpiHandoff(): TodoKpiKey | '' {
  const raw = String(uni.getStorageSync(ALERTS_KPI_HANDOFF_KEY) || '');
  if (!raw) return '';
  uni.removeStorageSync(ALERTS_KPI_HANDOFF_KEY);
  return KPI_KEYS.includes(raw as TodoKpiKey) ? (raw as TodoKpiKey) : '';
}
