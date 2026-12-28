import { nextTick, type ComputedRef, type Ref } from 'vue';
import {
  safeChooseImageWithReason,
  chooseImageErrorMessage
} from '@aicabinet/shared-uni/safe-uni-call';
import { showError, showLongError } from '@/utils/notify';
import { merchantApi, softFallback } from '@/utils/merchant-api';
import { assertLocalImageSize } from '@aicabinet/shared-uni/upload-limits';
import {
  mapReplenishmentEvidenceItems,
  mergeEvidenceCountMap
} from '@/utils/replenishment-evidence';

type Task = import('@aicabinet/shared-types').OpenApiReplenishmentTaskDto;
type Line = import('@aicabinet/shared-types').OpenApiReplenishmentTaskLineDto;
type Headroom = import('@aicabinet/shared-types').OpenApiReplenishmentHeadroomDto;

/**
 * 补货详情 sheet：深链打开、拉明细/货道/凭证、上传预览、关闭。
 */
export function useReplenishmentDetail(opts: {
  allTasks: Ref<Task[]>;
  evidenceCountMap: Ref<Record<number, number>>;
  selected: Ref<Task | null>;
  lines: Ref<Line[]>;
  linesConfirmed: Ref<boolean>;
  evidenceItems: Ref<{ localPath: string; fileId?: number; loadFailed?: boolean }[]>;
  detailVisible: Ref<boolean>;
  sheetCloseArmed: Ref<boolean>;
  detailLoading: Ref<boolean>;
  submitting: Ref<boolean>;
  /**
   * 设备台账（键=skuId）：开门柜补货上限数据源（capacity − 在架）。
   * 打开详情时随货道一起并行拉取（deviceDetail.skuInventory）；拉失败置空=不设限，
   * 兜底判官在后端提交校验（assertDoorCabinetHeadroom），不能因台账加载失败挡住补货。
   */
  inventoryCaps: Ref<Record<string, { quantity: number; capacity: number }>>;
  /** 台账是否已成功加载（P1 口径）：AFTER_QTY 下区分「无行=在架0」与「没取到=未知暂停改量」 */
  inventoryCapsLoaded?: Ref<boolean>;
  /**
   * 后端下发的开门柜可补量（键=skuId，值含 room=上限−在架−他单已领未上柜）。
   * D28-A5：录入封顶与提交校验共用同一个数，前端不再自己算一层。
   * 空对象=后端没给（货道柜恒空 / 请求失败降级），此时回退台账口径，判官仍在提交侧。
   */
  headroomBySku: Ref<Record<string, Headroom>>;
  focusTaskId: Ref<number | null>;
  filterDeviceId: Ref<string>;
  status: Ref<string>;
  canRequest: ComputedRef<boolean>;
  restoreDoorState: (taskId: number) => void;
  syncDoorStateFromServer: (taskId: number) => Promise<void>;
  /** 打开详情时再拉 SKU 图/条码目录（勿在列表 onShow 全量 pricing）。 */
  ensureSkuCatalog?: () => Promise<void>;
}) {
  /** Deep-link query applied once; cleared so onShow/load won't reopen the same task. */
  let pendingDeepLink = false;
  // R11-M-N2：openTask 代际守卫——弱网下 A 卡详情 4 个请求在途时点 B 卡，A 的迟到
  // 响应会把补货行/台账上限/可补量/凭证写进 B 的 sheet（误导录数量）。
  let openTaskSeq = 0;

  function readHashQuery(key: string): string | undefined {
    if (typeof location === 'undefined') return undefined;
    const m = location.hash.match(new RegExp(`[?&]${key}=([^&]+)`));
    return m ? decodeURIComponent(m[1]) : undefined;
  }

  function applyRouteQuery(routeOpts?: Record<string, string | undefined>) {
    const deviceId = routeOpts?.deviceId || readHashQuery('deviceId');
    const taskIdRaw = routeOpts?.taskId || readHashQuery('taskId');
    let changed = false;
    if (deviceId) {
      opts.filterDeviceId.value = String(deviceId).trim().toUpperCase();
      changed = true;
    }
    if (taskIdRaw) {
      const id = Number(taskIdRaw);
      if (Number.isFinite(id) && id > 0) {
        opts.focusTaskId.value = id;
        changed = true;
      }
    }
    if (deviceId || taskIdRaw) {
      opts.status.value = '';
    }
    if (changed) pendingDeepLink = true;
  }

  /** Strip deviceId/taskId from H5 hash so back/onShow won't re-apply the deep link. */
  function clearDeepLinkQuery() {
    pendingDeepLink = false;
    opts.focusTaskId.value = null;
    if (typeof location === 'undefined' || typeof history === 'undefined') return;
    const hash = location.hash || '';
    const qIndex = hash.indexOf('?');
    if (qIndex < 0) return;
    const path = hash.slice(0, qIndex);
    history.replaceState(null, '', `${location.pathname}${location.search}${path}`);
  }

  function findDeepLinkTaskById(): Task | undefined {
    if (!opts.focusTaskId.value) return undefined;
    const open = opts.allTasks.value.find(
      (t) => t.taskId === opts.focusTaskId.value && t.status !== 'CANCELLED'
    );
    opts.focusTaskId.value = null;
    return open;
  }

  function findDeepLinkTaskByDevice(): Task | undefined {
    if (opts.detailVisible.value || !opts.filterDeviceId.value) return undefined;
    const key = opts.filterDeviceId.value.trim().toUpperCase();
    return opts.allTasks.value.find(
      (t) =>
        String(t.deviceId || '')
          .trim()
          .toUpperCase() === key &&
        t.status !== 'COMPLETED' &&
        t.status !== 'CANCELLED'
    );
  }

  function resolveDeepLinkOpenTask(): Task | undefined {
    if (!pendingDeepLink) return undefined;
    // 深链同时带 taskId+deviceId 时只认 taskId：任务在后续页时不能先打开同柜另一张任务顶替，
    // handleDeepLinkAfterLoad 会翻页定位指定任务。
    if (opts.focusTaskId.value) return findDeepLinkTaskById();
    return findDeepLinkTaskByDevice();
  }

  function prepareTaskDetailSheet(task: Task) {
    const fromList = opts.allTasks.value.find((t) => t.taskId === task.taskId);
    opts.selected.value = { ...(fromList || task) };
    opts.sheetCloseArmed.value = false;
    opts.detailVisible.value = true;
    // R-12：用服务端持久化的 linesConfirmedAt 恢复「清单已确认」，不再只靠页面内存。
    const confirmedAt = (opts.selected.value as Task & { linesConfirmedAt?: string | null })
      .linesConfirmedAt;
    opts.linesConfirmed.value = opts.selected.value.status === 'COMPLETED' || !!confirmedAt;
    // 明细行必须先清：不清则加载中/加载失败时 sheet 里留着上一张任务的行，可被误确认到本任务
    opts.lines.value = [];
    opts.evidenceItems.value = [];
    const taskId = opts.selected.value.taskId;
    if (typeof taskId === 'number') opts.restoreDoorState(taskId);
    opts.detailLoading.value = true;
    opts.inventoryCaps.value = {};
    if (opts.inventoryCapsLoaded) opts.inventoryCapsLoaded.value = false;
    opts.headroomBySku.value = {};
  }

  async function refreshSelectedTask(task: Task, seq: number) {
    try {
      const latest = (await merchantApi.replenishmentTasks()) as Task[];
      if (seq !== openTaskSeq) return;
      opts.allTasks.value = latest;
      const fresh = latest.find((t) => t.taskId === task.taskId);
      if (fresh) {
        opts.selected.value = { ...fresh };
        const confirmedAt = (fresh as Task & { linesConfirmedAt?: string | null }).linesConfirmedAt;
        if (fresh.status === 'COMPLETED' || confirmedAt) opts.linesConfirmed.value = true;
      }
    } catch {
      /* keep selected */
    }
  }

  async function mapEvidenceFiles(task: Task, evidence: { fileId?: number; url?: string }[]) {
    const taskId = task.taskId;
    if (typeof taskId !== 'number') {
      return mapReplenishmentEvidenceItems(evidence, async () => {
        throw new Error('missing taskId');
      });
    }
    return mapReplenishmentEvidenceItems(evidence, (fileId) =>
      merchantApi.downloadReplenishmentEvidence(taskId, fileId)
    );
  }

  async function loadTaskDetailResources(task: Task, seq: number) {
    const taskId = task.taskId;
    if (typeof taskId !== 'number') return;
    const [taskLines, evidence, deviceDetail, headroomRows] = await Promise.all([
      merchantApi.replenishmentTaskLines(taskId) as Promise<Line[]>,
      softFallback(merchantApi.listReplenishmentEvidence(taskId), [], '补货凭证'),
      // 台账只喂「开门柜数量上限」的降级档（后端没下发时才算 capacity − 在架），失败置空=不设限
      softFallback(
        merchantApi.deviceDetail(task.deviceId!) as Promise<{
          skuInventory?: { skuId?: string; quantity?: number; capacity?: number }[];
        } | null>,
        null,
        '台账'
      ),
      // D28-A5：后端把提交封顶同一个数直接下发（货道柜恒空数组 ⇒ 天然不分摊到货道）
      softFallback(
        merchantApi.replenishmentTaskHeadroom(taskId) as Promise<Headroom[]>,
        [] as Headroom[],
        '可补量'
      )
    ]);
    if (seq !== openTaskSeq) return;
    opts.lines.value = taskLines;
    const invMap: Record<string, { quantity: number; capacity: number }> = {};
    for (const inv of deviceDetail?.skuInventory || []) {
      const skuId = String(inv?.skuId || '').trim();
      if (!skuId) continue;
      invMap[skuId] = {
        quantity: Number(inv.quantity) || 0,
        capacity: Number(inv.capacity) || 0
      };
    }
    opts.inventoryCaps.value = invMap;
    // deviceDetail 拉到（非 null）才算台账已知；失败 softFallback 给 null ⇒ 在架未知
    if (opts.inventoryCapsLoaded) opts.inventoryCapsLoaded.value = deviceDetail != null;
    const headroomMap: Record<string, Headroom> = {};
    for (const row of headroomRows || []) {
      const skuId = String(row?.skuId || '').trim();
      if (!skuId) continue;
      headroomMap[skuId] = row;
    }
    opts.headroomBySku.value = headroomMap;
    const mapped = await mapEvidenceFiles(task, evidence || []);
    if (seq !== openTaskSeq) return;
    opts.evidenceItems.value = mapped;
    opts.evidenceCountMap.value = mergeEvidenceCountMap(
      opts.evidenceCountMap.value,
      taskId,
      mapped.length
    );
    if (seq !== openTaskSeq) return;
    await opts.syncDoorStateFromServer(taskId);
  }

  async function openTask(task: Task) {
    const seq = ++openTaskSeq;
    prepareTaskDetailSheet(task);
    await nextTick();
    setTimeout(() => {
      if (seq !== openTaskSeq) return;
      opts.sheetCloseArmed.value = true;
    }, 280);
    try {
      await Promise.all([
        opts.ensureSkuCatalog?.() ?? Promise.resolve(),
        (async () => {
          await refreshSelectedTask(task, seq);
          await loadTaskDetailResources(task, seq);
        })()
      ]);
    } catch (error) {
      if (seq === openTaskSeq) showLongError(error, '明细加载失败');
    } finally {
      if (seq === openTaskSeq) opts.detailLoading.value = false;
    }
  }

  async function handleDeepLinkAfterLoad(open: Task | undefined, wantedTaskId: number | null) {
    if (pendingDeepLink) {
      clearDeepLinkQuery();
    }
    if (open) {
      await openTask(open);
      return;
    }
    if (!wantedTaskId) return;
    // 首屏只拉第 0 页（100 条）：深链任务在后续页时不能宣称「不可用或已取消」，继续翻页扫描
    let truncated = false;
    try {
      for (let p = 1; p <= 10; p++) {
        const rows = (await merchantApi.replenishmentTasks(undefined, p, 100)) as Task[];
        const hit = (rows || []).find((t) => t.taskId === wantedTaskId && t.status !== 'CANCELLED');
        if (hit) {
          await openTask(hit);
          return;
        }
        if (!rows || rows.length < 100) break;
        if (p === 10) truncated = true;
      }
    } catch {
      showError('任务定位失败，请下拉刷新后重试');
      return;
    }
    showError(
      truncated
        ? '未定位到该补货任务（更早任务未扫完），请在列表中翻页查找'
        : `任务 ${wantedTaskId} 不可用或已取消`
    );
  }

  /** 拍照上传在途标志（2026-10-23 审计 M5）：选图+上传是长异步链，无门闩时连点两次
   *  「拍照」都会通过入口的 <5 检查，最终超出「最多 5 张」承诺 */
  let addingEvidence = false;

  async function addEvidence() {
    if (addingEvidence) return;
    const task = opts.selected.value;
    const taskId = task?.taskId;
    if (!task || typeof taskId !== 'number' || !opts.canRequest.value) return;
    if (!task.checkInAt) {
      showError('请先签到再拍照');
      return;
    }
    if (opts.evidenceItems.value.length >= 5) {
      showError('最多 5 张');
      return;
    }
    addingEvidence = true;
    try {
      const chosen = await safeChooseImageWithReason(5 - opts.evidenceItems.value.length);
      if (chosen.status === 'cancelled') return;
      if (chosen.status !== 'success' || !chosen.paths.length) {
        showError(chooseImageErrorMessage(chosen, '拍照'));
        return;
      }
      for (const path of chosen.paths) {
        try {
          await assertLocalImageSize(path);
          const uploaded = await merchantApi.uploadReplenishmentEvidence(taskId, path);
          // 上传期间已切到别的任务：凭证已落原任务，不得塞进当前 sheet 冒充本任务凭证
          if (opts.selected.value?.taskId !== taskId) break;
          opts.evidenceItems.value.push({ localPath: path, fileId: uploaded.fileId });
          opts.evidenceCountMap.value = mergeEvidenceCountMap(
            opts.evidenceCountMap.value,
            taskId,
            opts.evidenceItems.value.length
          );
        } catch (e) {
          showLongError(e, '上传失败');
          break;
        }
      }
    } finally {
      addingEvidence = false;
    }
  }

  /** R-11：鉴权下载失败后重试（重新拉取凭证并下载，不回退鉴权相对路径）。 */
  async function retryEvidence() {
    const task = opts.selected.value;
    const taskId = task?.taskId;
    if (!task || typeof taskId !== 'number') return;
    try {
      const evidence = await merchantApi.listReplenishmentEvidence(taskId);
      const mapped = await mapEvidenceFiles(task, evidence || []);
      if (opts.selected.value?.taskId !== taskId) return;
      opts.evidenceItems.value = mapped;
      opts.evidenceCountMap.value = mergeEvidenceCountMap(
        opts.evidenceCountMap.value,
        taskId,
        mapped.length
      );
    } catch (e) {
      showLongError(e, '凭证加载失败');
    }
  }

  function previewEvidence(index: number) {
    const current = opts.evidenceItems.value[index]?.localPath;
    const urls = opts.evidenceItems.value.map((i) => i.localPath).filter(Boolean);
    if (!urls.length || !current) return;
    uni.previewImage({ urls, current });
  }

  function closeDetail() {
    if (!opts.sheetCloseArmed.value) return;
    if (!opts.submitting.value) {
      opts.detailVisible.value = false;
      opts.sheetCloseArmed.value = false;
      clearDeepLinkQuery();
    }
  }

  return {
    applyRouteQuery,
    clearDeepLinkQuery,
    resolveDeepLinkOpenTask,
    handleDeepLinkAfterLoad,
    openTask,
    addEvidence,
    retryEvidence,
    previewEvidence,
    closeDetail
  };
}
