/**
 * 「跳转定位当前记录」共用小工具（2026-12-28 同类扫）。
 *
 * 消息中心/深链带过来的记录 id（couponId / orderId / campaignId / feedbackId）
 * 目标页必须真正消费：高亮该行并滚动到它。锚点 id 由页面在命中行上渲染
 * （如 `id="locate-coupon"`），这里只负责解析参数与滚动，不发明后端契约。
 */

/** 解析正整数定位 id；非法/缺失返回 0（调用方按「无定位」处理，不藏列表）。 */
export function parseLocateId(raw: unknown): number {
  const n = Number(String(raw ?? '').trim());
  return Number.isSafeInteger(n) && n > 0 ? n : 0;
}

/** 滚动到定位锚点；锚点不存在（记录不在当前列表）时静默，页面另行给未命中说明。 */
export function scrollToLocateAnchor(anchorId: string): void {
  if (!anchorId) return;
  setTimeout(() => {
    try {
      uni.pageScrollTo({ selector: `#${anchorId}`, duration: 300, fail: () => {} });
    } catch {
      /* ignore */
    }
  }, 60);
}
