/**
 * 商户异常列表分页预算（debt-tracker M4）。
 * 首页摘要只需首屏；待办页可拉更多页。
 */

export const OPEN_EXCEPTIONS_DEFAULT_MAX_PAGES = 3;
/**
 * M18（外部82条）：首页与待办页同预算 3 页。此前首页每状态只拉首屏 100 条，
 * 异常超 100 时首页角标/优先待办系统性少报、与待办页对不上（truncated 托底
 * 只能防角标下降，补不回没拉到的待办）。后续页并行拉取，成本可接受。
 */
export const OPEN_EXCEPTIONS_HOME_MAX_PAGES = 3;
/**
 * M-18 待办封顶诚实口径：待办页「加载更多」每点一次每状态多拉 3 页，
 * 硬上限 6 页/状态（600 条/状态、两状态合计 1200 条）。到上限仍截断时
 * 页面必须明示已达上限，不得无上限拉全量（10 秒自动刷新会放大扇出）。
 */
export const OPEN_EXCEPTIONS_LOAD_MORE_STEP_PAGES = 3;
export const OPEN_EXCEPTIONS_MAX_PAGES_CAP = 6;

/** 当前预算的下一档；已达硬上限时原样返回（调用方据此隐藏「加载更多」）。 */
export function nextExceptionMaxPages(current: number): number {
  const cur = Number.isFinite(current)
    ? Math.max(1, Math.floor(current))
    : OPEN_EXCEPTIONS_DEFAULT_MAX_PAGES;
  return Math.min(cur + OPEN_EXCEPTIONS_LOAD_MORE_STEP_PAGES, OPEN_EXCEPTIONS_MAX_PAGES_CAP);
}

export function exceptionPageCount(input: {
  total: number;
  pageSize: number;
  maxPages: number;
}): number {
  const size = Number.isFinite(input.pageSize) ? Math.max(1, Math.floor(input.pageSize)) : 100;
  const maxPages = Number.isFinite(input.maxPages) ? Math.max(1, Math.floor(input.maxPages)) : 1;
  if (!Number.isFinite(input.total) || input.total <= 0) return 1;
  return Math.min(Math.ceil(input.total / size), maxPages);
}

export function mergeExceptionRowsById<T extends { exceptionId?: string | null }>(
  ...lists: T[][]
): T[] {
  const byId = new Map<string, T>();
  const out: T[] = [];
  for (const list of lists) {
    for (const row of list) {
      const id = row?.exceptionId;
      // 无 exceptionId 的行无法判重，必须保留——此前整行丢弃，待办静默少报。
      if (!id) {
        out.push(row);
        continue;
      }
      if (!byId.has(id)) out.push(row);
      byId.set(id, row);
    }
  }
  // 同 id 后到行（PROCESSING）覆盖先到行（OPEN），位置保持首次出现序
  return out.map((row) => (row?.exceptionId ? byId.get(row.exceptionId)! : row));
}
