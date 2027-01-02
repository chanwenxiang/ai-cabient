/**
 * V677 商户端商品下架/上架：纯函数文案与结果汇总（与 pricing.vue 解耦，便于 vitest 直测边界）。
 */
import type { MerchantSkuPricing, MerchantSkuShelfResult } from '@aicabinet/shared-types';

/** 定价页筛选记忆键（登出清理共用同一常量，防串值） */
export const PRICING_FILTER_KEY = 'merchant-pricing-filter-v1';

export type ShelfScope = 'CABINET' | 'STORE';

export interface ShelfDeviceItem {
  deviceId: string;
  merchantId?: string | null;
}

/**
 * 该行柜机所属商户在当前可见柜机列表中的范围；取不到 merchantId 返回 null（调用方不得报台数）。
 */
export function findMerchantScope(
  devices: readonly ShelfDeviceItem[],
  deviceId: string
): { merchantId: string; count: number } | null {
  const merchantId = String(devices.find((d) => d.deviceId === deviceId)?.merchantId || '').trim();
  if (!merchantId) return null;
  const count = devices.filter((d) => String(d.merchantId || '').trim() === merchantId).length;
  return { merchantId, count: count > 0 ? count : 1 };
}

export function storeOffShelfOptionLabel(
  devices: readonly ShelfDeviceItem[],
  deviceId: string
): string {
  const info = findMerchantScope(devices, deviceId);
  return info ? `全店（可见 ${info.count} 台）` : '全店（本店柜机）';
}

export function storeOnShelfOptionLabel(
  devices: readonly ShelfDeviceItem[],
  deviceId: string
): string {
  const info = findMerchantScope(devices, deviceId);
  return info ? `全店上架（可见 ${info.count} 台内）` : '全店上架（恢复全店下架的柜机）';
}

export function offShelfConfirmContent(
  p: Pick<MerchantSkuPricing, 'deviceId' | 'skuName'>,
  deviceLabel: string,
  scope: ShelfScope,
  devices: readonly ShelfDeviceItem[]
): string {
  if (scope === 'STORE') {
    const info = findMerchantScope(devices, p.deviceId);
    if (!info) {
      // merchantId 缺失：不报具体台数，也不拿「全部可见柜机数」冒充本商户台数
      return `从你所属商户的本店柜机下架「${p.skuName}」，纳入柜机停止售卖；库存账面保留，重新上架可恢复；进行中的订单不受影响。`;
    }
    return `从你可见范围内最多 ${info.count} 台柜机下架「${p.skuName}」，这些柜机停止售卖；若账号有柜机权限收窄，仅处理你可见的柜机；库存账面保留，重新上架可恢复；进行中的订单不受影响。`;
  }
  return `仅从「${deviceLabel}」下架「${p.skuName}」，其他柜机继续售卖；该柜库存账面保留，重新上架可恢复；进行中的订单不受影响。`;
}

export function onShelfConfirmContent(
  p: Pick<MerchantSkuPricing, 'deviceId' | 'skuName'>,
  deviceLabel: string,
  scope: ShelfScope,
  devices: readonly ShelfDeviceItem[]
): string {
  if (scope === 'STORE') {
    const info = findMerchantScope(devices, p.deviceId);
    if (!info) {
      return `恢复本店被全店下架的柜机上的「${p.skuName}」；此前单柜下架的柜机不会被一并恢复；库存账面与原售价按台账恢复；进行中的订单不受影响。`;
    }
    return `恢复本店可见柜机范围内被全店下架的「${p.skuName}」（最多 ${info.count} 台）；此前单柜下架的柜机不会被一并恢复；库存账面与原售价按台账恢复；进行中的订单不受影响。`;
  }
  return `在「${deviceLabel}」恢复上架「${p.skuName}」，库存账面与原售价恢复至下架前；其他柜机不受影响。`;
}

/**
 * 上下架 toast：必带 affectedCount（若后端文案未写明 N 台则补上），scopeLimited 时明示仅覆盖可见范围。
 */
export function shelfResultToast(
  result: Pick<MerchantSkuShelfResult, 'message' | 'changed' | 'affectedCount' | 'scopeLimited'>,
  targetState: 'OFF_SHELF' | 'ON_SHELF'
): string {
  const fallback = result.changed
    ? targetState === 'OFF_SHELF'
      ? '已下架'
      : '已上架'
    : targetState === 'OFF_SHELF'
      ? '该商品已下架'
      : '该商品已在售';
  const base = (result.message || '').trim() || fallback;
  const count = Number.isFinite(result.affectedCount) ? Number(result.affectedCount) : 0;
  const countRe = new RegExp(`${count}\\s*台`);
  let text = countRe.test(base) ? base : `${base}（本次生效 ${count} 台）`;
  if (result.scopeLimited && !text.includes('可见范围') && !text.includes('可见的柜机')) {
    text = `${text}（仅覆盖你可见柜机）`;
  }
  return text;
}

export interface BatchPriceItemLike {
  success?: boolean;
  skipped?: boolean;
  pricing?: unknown;
  message?: string | null;
}

export interface BatchPricingOutcome {
  successCount: number;
  failureCount: number;
  skippedCount: number;
  returned: number;
  firstFailure: string;
}

/**
 * 批量调价结果汇总（V677）：
 * 已下架 skipped 行不计失败、不进 firstFailure（防 skipped 原因「商品已下架」串话真实失败原因）。
 */
export function computeBatchPricingOutcome(
  result: { results?: BatchPriceItemLike[] | null; failureCount?: number | null },
  targetCount: number
): BatchPricingOutcome {
  const list = result.results || [];
  const successCount = list.filter((i) => i.success && i.pricing).length;
  const skippedCount = list.filter((i) => i.skipped).length;
  const failureCount = Math.max(
    Number(result.failureCount) || 0,
    targetCount - successCount - skippedCount
  );
  const failedItem = list.find((i) => !i.success && !i.skipped);
  const firstFailure = failedItem ? failedItem.message || '部分保存失败' : '';
  return { successCount, failureCount, skippedCount, returned: list.length, firstFailure };
}

export function formatBatchFailureText(outcome: BatchPricingOutcome, targetCount: number): string {
  const skipPart = outcome.skippedCount > 0 ? `，已下架跳过 ${outcome.skippedCount} 条` : '';
  const reason =
    outcome.firstFailure ||
    (outcome.returned < targetCount ? '部分行未返回结果，请刷新核对' : '部分保存失败');
  return `成功 ${outcome.successCount} 条，失败 ${outcome.failureCount} 条${skipPart}：${reason}（失败行已保留勾选）`;
}
