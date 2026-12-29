/**
 * M-18：补货列表分页加载（首屏 100 条）时，待处理/已完成计数只是已加载子集的
 * 下限，不是总数。还有未加载页时以 `N+` 呈现，禁止把首屏计数冒充总待办数；
 * 全部页加载完（hasMore=false）才显示精确值。
 */
export function formatReplenishmentCount(count: number, hasMore: boolean): string {
  const n = Number.isFinite(count) && count > 0 ? Math.floor(count) : 0;
  return hasMore ? `${n}+` : String(n);
}
