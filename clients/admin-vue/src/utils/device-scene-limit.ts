import type { SkuCatalog } from '@aicabinet/shared-types';

/** 取商品在指定投放场景下的上架限额；场景/商品未配置返回 null（=不限制） */
export function sceneLimitOf(
  sku: Pick<SkuCatalog, 'sceneLimits'> | null | undefined,
  sceneType: string | null | undefined
): number | null {
  const scene = String(sceneType || '').trim();
  if (!scene || !sku?.sceneLimits?.length) return null;
  const hit = sku.sceneLimits.find((l) => String(l.sceneType || '').trim() === scene);
  const max = Number(hit?.maxQty);
  return Number.isFinite(max) && max > 0 ? Math.trunc(max) : null;
}

/**
 * 上架/编辑库存时「商品容量」的场景限额校验（与后端
 * SkuSceneLimitService.assertCapacityWithinSceneLimit 同口径）：
 * capacity<=0 或未配置场景限额时不限制；超限返回错误文案，供弹窗即时提示与提交拦截共用。
 */
export function capacitySceneLimitError(params: {
  capacity: number | null | undefined;
  sceneType: string | null | undefined;
  sceneLabel?: string;
  sku?: Pick<SkuCatalog, 'unit' | 'sceneLimits'> | null;
}): string {
  const capacity = Math.trunc(Number(params.capacity) || 0);
  if (capacity <= 0) return '';
  const limit = sceneLimitOf(params.sku, params.sceneType);
  if (limit == null || capacity <= limit) return '';
  const sceneText = String(params.sceneLabel || params.sceneType || '').trim();
  const unit = String(params.sku?.unit || '').trim();
  return `容量 ${capacity}${unit} 超过本柜场景「${sceneText}」的上架限额 ${limit}${unit}`;
}

/** 弹窗内展示的限额提示（无限制返回空串） */
export function sceneLimitHint(
  sku: Pick<SkuCatalog, 'unit' | 'sceneLimits'> | null | undefined,
  sceneType: string | null | undefined,
  sceneLabel?: string
): string {
  const limit = sceneLimitOf(sku, sceneType);
  if (limit == null) return '';
  const sceneText = String(sceneLabel || sceneType || '').trim();
  const unit = String(sku?.unit || '').trim();
  return `本柜场景「${sceneText}」上架限额：最多 ${limit}${unit}`;
}
