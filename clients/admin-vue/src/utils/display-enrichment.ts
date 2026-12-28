/**
 * 后端 DisplayEnrichmentService 展示字段（userName/userPhone/deviceDisplayName/
 * merchantDisplayName/handlerName/assigneeName/deviceName/warehouseName/skuName…）
 * 的统一消费口径。
 *
 * 契约（与后端 DisplayEnrichedDtos 对齐）：
 * - FK 非空 ⇒ 展示名非空（主数据缺失时后端回落「用户{id}」/原 id）；
 * - userPhone 恒为脱敏值，前端不得再拼完整手机号；
 * - 部署窗口内旧响应可能缺展示字段 ⇒ 回落快照名、再回落 id，
 *   全缺时显「暂无」（仓库空值规范 EMPTY_TEXT，不用「—」、不假 0）。
 *
 * 展示形态：名称为主文案，脱敏手机 / 原 id 为次要小字（secondary），
 * 运营既能认人认柜，也保留可复制核对的 id。
 */
import { EMPTY_TEXT } from '@/utils/display';
import { maskPhoneDisplay } from '@/utils/phone-mask';

export interface EnrichedDisplay {
  primary: string;
  secondary: string;
}

function clean(v: unknown): string {
  if (v == null) return '';
  if (typeof v === 'string') return v.trim();
  if (typeof v === 'number' || typeof v === 'bigint') return String(v);
  return '';
}

/** 第一个非空候选；全空显「暂无」。 */
export function enrichedNameText(...candidates: unknown[]): string {
  for (const c of candidates) {
    const s = clean(c);
    if (s) return s;
  }
  return EMPTY_TEXT;
}

/**
 * 名称 + id 次要小字：设备/商户/仓库/处理人等通用形态。
 * primary 依次取展示名、快照名、id；secondary 仅在 primary 不是 id 本身时带 id。
 */
export function enrichedNameDisplay(
  displayName: unknown,
  snapshotName: unknown,
  id: unknown
): EnrichedDisplay {
  const primary = enrichedNameText(displayName, snapshotName, id);
  const idText = clean(id);
  return { primary, secondary: idText && primary !== idText ? idText : '' };
}

/**
 * 用户：userName 为主，脱敏 userPhone 为次；无手机时次行退回「ID {userId}」。
 * 旧响应缺 userName 但有 userId 时主文案回落「用户{id}」（与后端占位同口径），
 * userId 也缺时显「暂无」，不编造姓名。
 */
export function enrichedUserDisplay(row: {
  userName?: unknown;
  userPhone?: unknown;
  userId?: unknown;
}): EnrichedDisplay {
  const name = clean(row?.userName);
  // 契约说后端已脱敏，但展示层不押注每个接口：原文也只上屏掩码（已脱敏幂等）。
  const phone = maskPhoneDisplay(clean(row?.userPhone));
  const idText = clean(row?.userId);
  if (!name && !idText) return { primary: EMPTY_TEXT, secondary: phone };
  const primary = name || `用户${idText}`;
  const secondary = phone || (name && idText ? `ID ${idText}` : '');
  return { primary, secondary };
}

/**
 * 处理人/负责人（handlerName/assigneeName/operatorName + 对应 id）：
 * 无 id 显调用方给的空态文案（如「未领取」），不显「暂无」掩盖未指派语义。
 */
export function enrichedActorDisplay(
  actorName: unknown,
  actorId: unknown,
  emptyText = EMPTY_TEXT
): EnrichedDisplay {
  const name = clean(actorName);
  const idText = clean(actorId);
  if (!name && !idText) return { primary: emptyText, secondary: '' };
  const primary = name || `用户${idText}`;
  return { primary, secondary: name && idText ? `ID ${idText}` : '' };
}

/**
 * 商品：skuName（后端已含规格，如「东鹏特饮250ml」）为主，skuId 为次；
 * 旧响应缺 skuName 时回落前端目录查得名（catalogName），再回落 skuId。
 * unit 只在次行附带，避免与 skuName 内含规格重复拼规格。
 */
export function enrichedSkuDisplay(
  row: {
    skuName?: unknown;
    skuId?: unknown;
    unit?: unknown;
  },
  catalogName?: unknown
): EnrichedDisplay {
  const primary = enrichedNameText(row?.skuName, catalogName, row?.skuId);
  const idText = clean(row?.skuId);
  const unit = clean(row?.unit);
  const parts = [idText && primary !== idText ? idText : '', unit ? `单位 ${unit}` : ''].filter(
    Boolean
  );
  return { primary, secondary: parts.join(' · ') };
}
