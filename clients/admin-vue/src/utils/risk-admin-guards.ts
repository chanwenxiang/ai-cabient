import type { OpenApiRiskEventDto, OpenApiUserBlacklistDto } from '@aicabinet/shared-types';
import { maskFreeTextDisplay } from './phone-mask';

export function canDisposeRiskEvent(
  row: Pick<OpenApiRiskEventDto, 'dispositionStatus' | 'severity'>
) {
  return (
    (row.dispositionStatus ?? 'OPEN') === 'OPEN' &&
    ['INFO', 'WARN', 'BLOCK'].includes(row.severity ?? '')
  );
}

export function normalizeDispositionNote(value: string | null | undefined) {
  return (value ?? '').trim();
}

export function validDispositionNote(value: string | null | undefined) {
  const note = normalizeDispositionNote(value);
  return note.length > 0 && note.length <= 256;
}

/** 处置状态中文标签：未知码不裸显英文，缺失按后端 DTO 默认 OPEN（待处置）。 */
export function dispositionLabel(s?: string | null) {
  const m: Record<string, string> = {
    OPEN: '待处置',
    AUTO_CLEARED: '自动结清',
    ACKED: '已确认'
  };
  return (s && m[s]) || (s ? '未知' : '待处置');
}

/** 黑名单来源中文标签（后端写入 MANUAL/AUTO）：未知码不裸显英文。 */
export function blacklistSourceLabel(s?: string | null) {
  const m: Record<string, string> = { MANUAL: '人工', AUTO: '自动' };
  return (s && m[s]) || (s ? '未知' : '暂无');
}

/**
 * 导出范围判据：只要有勾选就只导勾选行（含勾满当前页）。
 * 此前「勾满当前页」会悄悄改走后端全量（上限 5000 条），按钮却写着
 * 「导出选中 (N)」——范围撒谎且超量导出。无勾选才走后端全量。
 */
export function riskExportUsesSelection(selectedCount: number) {
  return selectedCount > 0;
}

/** 导出按钮文案与真实范围一致：全量明示上限，勾选明示条数。 */
export function riskExportButtonLabel(selectedCount: number) {
  return selectedCount > 0 ? `导出选中 (${selectedCount})` : '全量导出（上限5000条）';
}

/**
 * 选中导出与后端全量导出共用同一列集（后端 OpsCsvExportService 同序），
 * 避免同一页面两种导出口径列不一致（此前选中导出缺设备/详情/处置，
 * 黑名单缺来源/到期）。
 */
export const RISK_EVENT_EXPORT_HEADERS = [
  '事件ID',
  '用户ID',
  '设备ID',
  '类型',
  '级别',
  '详情',
  '处置状态',
  '处置备注',
  '处置时间',
  '处置操作人',
  '创建时间'
];

export const RISK_BLACKLIST_EXPORT_HEADERS = ['用户ID', '原因', '来源', '到期时间', '加入时间'];

export interface RiskEventExportFormatters {
  eventTypeLabel: (code?: string | null) => string;
  severityLabel: (code?: string | null) => string;
  detailText: (detail?: string | null) => string;
  formatDateTime: (value?: string | null) => string;
}

export function riskEventExportRow(
  row: OpenApiRiskEventDto,
  fmt: RiskEventExportFormatters
): Array<unknown> {
  return [
    row.eventId ?? '',
    row.userId ?? '',
    row.deviceId ?? '',
    fmt.eventTypeLabel(row.eventType),
    fmt.severityLabel(row.severity),
    fmt.detailText(row.detail),
    dispositionLabel(row.dispositionStatus),
    maskFreeTextDisplay(row.dispositionNote),
    row.dispositionAt ? fmt.formatDateTime(row.dispositionAt) : '',
    row.dispositionOperatorId ?? (row.dispositionStatus === 'ACKED' ? '系统' : ''),
    fmt.formatDateTime(row.createdAt)
  ];
}

export function riskBlacklistExportRow(
  row: OpenApiUserBlacklistDto,
  formatDateTime: (value?: string | null) => string
): Array<unknown> {
  return [
    row.userId ?? '',
    maskFreeTextDisplay(row.reason),
    blacklistSourceLabel(row.source),
    // 到期为空 = 永久（与列表口径一致）；已到期明示，不与生效中混淆
    row.expiresAt
      ? Date.parse(row.expiresAt) <= Date.now()
        ? `已到期 ${formatDateTime(row.expiresAt)}`
        : formatDateTime(row.expiresAt)
      : '永久',
    formatDateTime(row.createdAt)
  ];
}

export function parseMaxDisputes(value: string | number | null | undefined) {
  if (typeof value === 'number') return Number.isInteger(value) && value >= 1 ? value : null;
  const text = (value ?? '').trim();
  if (!/^[1-9]\d*$/.test(text)) return null;
  const parsed = Number(text);
  return Number.isSafeInteger(parsed) ? parsed : null;
}
