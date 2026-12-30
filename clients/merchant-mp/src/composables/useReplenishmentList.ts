import { computed, ref, type Ref } from 'vue';
import { showError } from '@/utils/notify';
import { displayLabel } from '@aicabinet/shared-dict';
import {
  getMerchantUserId,
  isMerchantLoggedIn,
  merchantApi,
  softFallback
} from '@/utils/merchant-api';
import { isMerchantMeFromServer } from '@/composables/useMerchantMe';
import { getOrgFilter } from '@/utils/org-filter';
import { resolveOrgScopeState, keepRowsInOrg } from '@/utils/org-scope';
import { sortTasksByUrgency } from '@/utils/replenishment-urgency';
import { formatReplenishmentCount } from '@/utils/replenishment-count';
import type {
  MerchantDeviceInfo,
  MerchantSkuPricing,
  OpenApiMerchantReplenishmentEfficiencyDto,
  OpenApiMerchantShortageSummaryDto
} from '@aicabinet/shared-types';

type Task = import('@aicabinet/shared-types').OpenApiReplenishmentTaskDto;

function filterTasksByDevice(rows: Task[], deviceKey: string) {
  return rows.filter(
    (t) =>
      String(t.deviceId || '')
        .trim()
        .toUpperCase() === deviceKey
  );
}

/**
 * 补货列表：任务/设备/SKU/效率/低库存 + 筛选与聚合徽标。
 * 深链打开详情由页面回调处理。
 */
export function useReplenishmentList(opts: { preferredId: Ref<string> }) {
  const loading = ref(false);
  const loadError = ref('');
  const loadingMoreTasks = ref(false);
  const hasMoreTasks = ref(false);
  const taskPage = ref(0);
  let loadSeq = 0;
  const TASK_PAGE_SIZE = 100;
  const allTasks = ref<Task[]>([]);
  const evidenceCountMap = ref<Record<number, number>>({});
  const lineSummaryMap = ref<Record<number, string>>({});
  const devices = ref<MerchantDeviceInfo[]>([]);
  /** SKU 目录（缩略图/条码）按需懒加载，禁止列表 onShow 全量拉 pricing。 */
  const skus = ref<MerchantSkuPricing[]>([]);
  let skuCatalogPromise: Promise<void> | null = null;
  let skuCatalogLoaded = false;
  const efficiency = ref<OpenApiMerchantReplenishmentEfficiencyDto | null>(null);
  const lowStockList = ref<OpenApiMerchantShortageSummaryDto[]>([]);
  const status = ref('');
  const filterDeviceId = ref('');
  /** CB-079 档 A：组织收窄只作用展示层；allTasks 保持全量供扫码/深链回查。 */
  const orgScope = ref<Set<string> | null>(null);

  const inOrgTasks = computed(() => {
    const inOrg = keepRowsInOrg(allTasks.value, orgScope.value, (t) => t.deviceId);
    if (!orgScope.value) return inOrg;
    // 指派给当前账号的待执行任务不被组织展示过滤吞掉（2026-12-29 验收：
    // 后台派发正确、小程序显示暂无派发）。后端已按商户范围 fail-closed，
    // 这里只豁免展示层组织收窄，含跨日未完成与临期类任务。
    const meId = getMerchantUserId();
    if (meId == null) return inOrg;
    const seen = new Set(inOrg.map((t) => t.taskId));
    const assigned = allTasks.value.filter(
      (t) =>
        !seen.has(t.taskId) &&
        Number((t as Task & { assigneeUserId?: number }).assigneeUserId) === meId &&
        (t.status === 'PENDING' || t.status === 'IN_PROGRESS')
    );
    return assigned.length ? [...assigned, ...inOrg] : inOrg;
  });

  const tasks = computed(() => {
    let rows = inOrgTasks.value.filter((t) => t.status !== 'CANCELLED');
    if (filterDeviceId.value) {
      rows = filterTasksByDevice(rows, filterDeviceId.value.trim().toUpperCase());
    }
    if (status.value) {
      rows = rows.filter((t) => t.status === status.value);
    }
    // 第六轮路C：紧急度排序（售空>临界>逾期>优先级），深链柜机仅同档优先；
    // 与后端 listReplenishmentTasks 同序，分页加载更多后本地重排不乱序。
    return sortTasksByUrgency(rows, { preferredDeviceId: opts.preferredId.value });
  });

  const pendingCount = computed(
    () =>
      inOrgTasks.value.filter((item) => item.status !== 'COMPLETED' && item.status !== 'CANCELLED')
        .length
  );
  const completedCount = computed(
    () => inOrgTasks.value.filter((item) => item.status === 'COMPLETED').length
  );
  // M-18：计数只覆盖已加载页（首屏 100 条）；还有更多页时是下限，页头以 N+ 呈现，
  // 不得把首屏子集冒充待办/已完成总数。数值版 pending/completedCount 仅供逻辑判断。
  const pendingCountText = computed(() =>
    formatReplenishmentCount(pendingCount.value, hasMoreTasks.value)
  );
  const completedCountText = computed(() =>
    formatReplenishmentCount(completedCount.value, hasMoreTasks.value)
  );

  function evidenceCountOf(taskId?: number) {
    if (!taskId) return 0;
    const fromMap = Number(evidenceCountMap.value[taskId] || 0);
    if (fromMap > 0) return fromMap;
    const hit = allTasks.value.find((t) => t.taskId === taskId) as Task & {
      evidenceCount?: number;
    };
    return Number(hit?.evidenceCount || 0);
  }

  function lineSummaryOf(taskId?: number) {
    if (!taskId) return '';
    const fromMap = String(lineSummaryMap.value[taskId] || '');
    if (fromMap) return fromMap;
    const hit = allTasks.value.find((t) => t.taskId === taskId) as Task & {
      lineSummary?: string;
    };
    return String(hit?.lineSummary || '');
  }

  /** 列表接口已聚合 evidenceCount/lineSummary，写入本地 map 供详情内增量更新复用。 */
  function seedListAggregates(taskRows: Task[]) {
    const evidenceNext: Record<number, number> = { ...evidenceCountMap.value };
    const lineNext: Record<number, string> = { ...lineSummaryMap.value };
    for (const row of taskRows || []) {
      const id = Number(row.taskId);
      if (!id) continue;
      const ext = row as Task & { evidenceCount?: number; lineSummary?: string };
      if (ext.evidenceCount != null) evidenceNext[id] = Number(ext.evidenceCount) || 0;
      if (ext.lineSummary != null && String(ext.lineSummary)) {
        lineNext[id] = String(ext.lineSummary);
      }
    }
    evidenceCountMap.value = evidenceNext;
    lineSummaryMap.value = lineNext;
  }

  function applyReplenishmentListData(
    taskRows: Task[],
    deviceRows: MerchantDeviceInfo[],
    eff: OpenApiMerchantReplenishmentEfficiencyDto | null,
    lowStockRows: OpenApiMerchantShortageSummaryDto[],
    devicesLoadFailed = false
  ) {
    allTasks.value = taskRows || [];
    devices.value = deviceRows;
    efficiency.value = eff;
    // 已选组织但柜机表拉取失败：fail-closed 暂停展示并明示，不再 fail-open 展示全量
    // （多商户会串行操作别家任务，2026-12-29 审查）。
    const orgState = resolveOrgScopeState(getOrgFilter(), deviceRows || [], devicesLoadFailed);
    orgScope.value = orgState.scope;
    if (orgState.blocked) {
      loadError.value = '柜机列表加载失败，无法按所选组织筛选，已暂停展示补货任务，请重试';
    } else if (devicesLoadFailed) {
      loadError.value = '柜机列表加载失败，柜机名称可能缺失，请重试';
    } else {
      loadError.value = '';
    }
    lowStockList.value = keepRowsInOrg(lowStockRows || [], orgScope.value, (s) => s.deviceId).slice(
      0,
      5
    );
    seedListAggregates(allTasks.value);
  }

  /**
   * M-P2-9：详情/扫码才需要 SKU 图与条码；列表页不预拉整表 pricing。
   */
  async function ensureSkuCatalog(force = false) {
    if (skuCatalogLoaded && !force) return;
    if (skuCatalogPromise) {
      await skuCatalogPromise;
      return;
    }
    skuCatalogPromise = (async () => {
      try {
        skus.value = (await merchantApi.pricing()) || [];
        skuCatalogLoaded = true;
      } catch {
        // 失败不许标记已加载：否则本次会话 SKU 名/条码永久缺失，扫商品恒未匹配且无重试机会
        skus.value = [];
      } finally {
        skuCatalogPromise = null;
      }
    })();
    await skuCatalogPromise;
  }

  function syncTaskInList(task: Task) {
    const idx = allTasks.value.findIndex((t) => t.taskId === task.taskId);
    if (idx >= 0) {
      allTasks.value[idx] = { ...allTasks.value[idx], ...task };
    }
  }

  function changeStatus(value: string) {
    status.value = value;
  }

  function clearDeviceFilter() {
    filterDeviceId.value = '';
  }

  function emptyHintForDeviceFilter(): string {
    return status.value
      ? `该柜机暂无「${displayLabel('replenishment_task_status', status.value, '该状态')}」任务`
      : '该柜机暂无补货任务';
  }

  function emptyHintForStatusFilter(): string {
    if (status.value === 'IN_PROGRESS' && pendingCount.value === 0 && completedCount.value > 0) {
      return '暂无进行中的任务，可查看已完成记录';
    }
    if (status.value) {
      return `暂无「${displayLabel('replenishment_task_status', status.value, '该状态')}」任务`;
    }
    return '当前没有补货任务';
  }

  /**
   * 拉取列表数据。返回 loadSeq；调用方应用深链逻辑。
   * canReplenish 用 getter 延迟求值：调用时 me 尚未 ensureMe（冷启动为 null → false），
   * 必须在 ensureMe 完成后再读取，否则权限快照永远取到旧值（C24）。
   * @returns null 表示被更新请求取代或未登录/无权限中断
   */
  async function fetchList(hooks: {
    ensureMe: (seq: number) => Promise<boolean>;
    canReplenish: () => boolean;
  }): Promise<{ seq: number; aborted: boolean } | null> {
    if (!isMerchantLoggedIn()) {
      uni.reLaunch({ url: '/pages/login/login' });
      return null;
    }
    const seq = ++loadSeq;
    loadingMoreTasks.value = false;
    if (!(await hooks.ensureMe(seq))) {
      if (seq === loadSeq) loading.value = false;
      return null;
    }
    if (!hooks.canReplenish()) {
      // R3-B-R3-4/R4-B-新3：弱网（me 不可知）≠ 无权限 —— 不踢回首页，报网络错误
      if (!isMerchantMeFromServer()) {
        // R5-B5：持久错误位（否则落「当前没有补货任务」假空态）
        loadError.value = '网络异常，暂时无法确认补货权限，请重试';
        showError(loadError.value);
      } else {
        showError('无补货权限');
        uni.switchTab({ url: '/pages/home/home' });
      }
      if (seq === loadSeq) loading.value = false;
      return null;
    }
    if (!allTasks.value.length) loading.value = true;
    loadError.value = '';
    try {
      // 主列表硬失败：禁止 soft 成 [] 伪装「暂无补货任务」（M1）
      const taskRows = await merchantApi.replenishmentTasks(undefined, 0, TASK_PAGE_SIZE);
      if (seq !== loadSeq) return { seq, aborted: true };
      taskPage.value = 0;
      hasMoreTasks.value = (taskRows?.length || 0) >= TASK_PAGE_SIZE;
      let devicesLoadFailed = false;
      const [deviceRows, eff, lowStockRows] = await Promise.all([
        merchantApi.devices().catch(() => {
          devicesLoadFailed = true;
          return [] as MerchantDeviceInfo[];
        }),
        softFallback(merchantApi.myReplenishmentEfficiency(), null, '补货效率'),
        softFallback(
          merchantApi.shortageSummary(),
          [] as OpenApiMerchantShortageSummaryDto[],
          '缺货柜机'
        )
      ]);
      if (seq !== loadSeq) return { seq, aborted: true };
      applyReplenishmentListData(taskRows, deviceRows || [], eff, lowStockRows, devicesLoadFailed);
      return { seq, aborted: false };
    } catch (error) {
      if (seq !== loadSeq) return { seq, aborted: true };
      loadError.value = error instanceof Error ? error.message : '加载失败';
      // 不再 showError：页面已用 error-state 横幅承载同一文案（接口层审计 2026-10-20 H4——
      // 本 load 同时是轮询路径，toast 会每 10s 弹一次互相覆盖；横幅可静默重入）
      return { seq, aborted: true };
    } finally {
      if (seq === loadSeq) {
        loading.value = false;
        uni.stopPullDownRefresh();
      }
    }
  }

  function isLatestLoad(seq: number) {
    return seq === loadSeq;
  }

  /** R-19：按服务端优先级分页加载更多历史任务（待办在前）。 */
  async function loadMoreTasks() {
    if (!hasMoreTasks.value || loadingMoreTasks.value || loading.value) return;
    const seq = loadSeq;
    loadingMoreTasks.value = true;
    try {
      const next = taskPage.value + 1;
      const rows = await merchantApi.replenishmentTasks(undefined, next, TASK_PAGE_SIZE);
      if (seq !== loadSeq) return;
      const seen = new Set(allTasks.value.map((t) => t.taskId));
      const more = (rows || []).filter((t) => t.taskId == null || !seen.has(t.taskId));
      allTasks.value = allTasks.value.concat(more);
      seedListAggregates(allTasks.value);
      taskPage.value = next;
      hasMoreTasks.value = (rows?.length || 0) >= TASK_PAGE_SIZE && more.length > 0;
    } catch {
      if (seq === loadSeq) showError('加载更多任务失败，请稍后重试');
    } finally {
      if (seq === loadSeq) loadingMoreTasks.value = false;
    }
  }

  return {
    loading,
    loadError,
    loadingMoreTasks,
    hasMoreTasks,
    loadMoreTasks,
    allTasks,
    evidenceCountMap,
    lineSummaryMap,
    devices,
    skus,
    efficiency,
    lowStockList,
    status,
    filterDeviceId,
    tasks,
    pendingCount,
    completedCount,
    pendingCountText,
    completedCountText,
    evidenceCountOf,
    lineSummaryOf,
    seedListAggregates,
    applyReplenishmentListData,
    ensureSkuCatalog,
    syncTaskInList,
    changeStatus,
    clearDeviceFilter,
    emptyHintForDeviceFilter,
    emptyHintForStatusFilter,
    fetchList,
    isLatestLoad,
    getLoadSeq: () => loadSeq
  };
}
