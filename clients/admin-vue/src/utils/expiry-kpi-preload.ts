/**
 * 补货页临期 KPI 预拉节流判据。
 *
 * 背景：loadTab 在每个非临期页签加载时都预拉临期总数（size=1），
 * 切页签/翻页/筛选连点就连发同一请求。KPI 只是顶栏计数，
 * 30 秒内同 deviceId 焦点口径的成功结果可复用；焦点变了必须重拉
 * （口径变了）；失败后 5 秒可重试（点 KPI/切页签即重试的既有语义不丢，
 * 但不随翻页连发）；同焦点预拉在途时不重复发。
 * 临期页签列表本身拉成功也算一次成功（调用方同步打戳），
 * 临期动作（生成下架/补货任务）后列表重拉会刷新戳，不会被 TTL 挡住。
 */
export const EXPIRY_KPI_PRELOAD_TTL_MS = 30_000;
export const EXPIRY_KPI_PRELOAD_RETRY_MS = 5_000;

export interface ExpiryKpiPreloadState {
  /** 当前 deviceId 焦点（trim 后，空串=全量口径） */
  focus: string;
  /** 上次预拉/临期列表成功的时间戳（ms）；从未成功为 null */
  lastLoadedAt: number | null;
  /** 上次成功对应的焦点口径 */
  lastLoadedFocus: string | null;
  /** 上次预拉尝试时间戳（ms）；从未尝试为 null */
  lastAttemptAt: number | null;
  /** 上次尝试对应的焦点口径 */
  lastAttemptFocus: string | null;
  /** 最近一次临期 KPI/列表是否失败 */
  failed: boolean;
  /** 在途预拉的焦点口径；无在途为 null */
  inflightFocus: string | null;
}

export function shouldPreloadExpiryKpi(state: ExpiryKpiPreloadState, now: number): boolean {
  if (state.inflightFocus !== null && state.inflightFocus === state.focus) return false;
  if (state.failed) {
    // 失败可重试，但同焦点 5 秒内不连发（翻页/连点不刷请求）
    if (
      state.lastAttemptAt !== null &&
      state.lastAttemptFocus === state.focus &&
      now - state.lastAttemptAt < EXPIRY_KPI_PRELOAD_RETRY_MS
    ) {
      return false;
    }
    return true;
  }
  if (state.lastLoadedAt === null || state.lastLoadedFocus !== state.focus) return true;
  return now - state.lastLoadedAt >= EXPIRY_KPI_PRELOAD_TTL_MS;
}
