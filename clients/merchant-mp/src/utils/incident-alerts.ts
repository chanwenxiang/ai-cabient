/**
 * P0 离线/停售告警确认纯函数（第六轮收口）。
 * 后端 GET /merchant/incident-alerts 返回活跃行（含 ACKED）；
 * 待确认 = PENDING/SENT 且未 ackedAt。禁止依赖 uni / merchantApi。
 */

export interface IncidentAlertRow {
  id?: number;
  deviceId?: string;
  alertType?: string;
  status?: string;
  title?: string;
  detail?: string;
  firstSeenAt?: string;
  ackedAt?: string | null;
  smsCount?: number;
}

export function isUnackedIncident(row: IncidentAlertRow | null | undefined): boolean {
  if (!row || !row.deviceId || !row.alertType) return false;
  if (row.ackedAt) return false;
  const status = String(row.status || '').toUpperCase();
  return status === 'PENDING' || status === 'SENT';
}

export function unackedIncidents<T extends IncidentAlertRow>(
  rows: T[] | null | undefined
): T[] {
  return (rows || []).filter(isUnackedIncident);
}

export function incidentAlertTypeLabel(alertType?: string | null): string {
  switch (String(alertType || '').toUpperCase()) {
    case 'DEVICE_OFFLINE':
      return '柜机离线';
    case 'SALES_LOCKED':
      return '柜机停售';
    default:
      return '柜机告警';
  }
}

export function incidentStatusLabel(status?: string | null): string {
  switch (String(status || '').toUpperCase()) {
    case 'PENDING':
      return '待确认 · 补报中';
    case 'SENT':
      return '待确认 · 已推送';
    case 'ACKED':
      return '已确认';
    default:
      return '待确认';
  }
}

/** 列表 key / acking 态 key：deviceId+alertType 是后端活跃行唯一键。 */
export function incidentKey(row: IncidentAlertRow): string {
  return `${row.deviceId || ''}:${row.alertType || ''}`;
}
