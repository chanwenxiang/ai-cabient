import type { ComputedRef, Ref } from 'vue';
import { showError, showSuccess, showLongError } from '@/utils/notify';
import { merchantApi } from '@/utils/merchant-api';
import { describeDoorHeadroom, doorHeadroomForSku } from '@/utils/replenishment-headroom';

type Task = import('@aicabinet/shared-types').OpenApiReplenishmentTaskDto;
type Line = import('@aicabinet/shared-types').OpenApiReplenishmentTaskLineDto;
type OpenApiReplenishmentHeadroomDto =
  import('@aicabinet/shared-types').OpenApiReplenishmentHeadroomDto;

type AskConfirm = (opts: {
  title: string;
  content: string;
  confirmText?: string;
  cancelText?: string;
  tone?: 'default' | 'danger';
  rememberLabel?: string;
  rememberDefault?: boolean;
}) => Promise<boolean>;

/** H5 浏览器常挂起权限弹窗；小程序偶发超时 — 超时后走无定位签到 */
export function getLocationWithTimeout(timeoutMs = 5000): Promise<UniApp.GetLocationSuccess> {
  return new Promise((resolve, reject) => {
    let settled = false;
    const timer = setTimeout(() => {
      if (settled) return;
      settled = true;
      reject(new Error('定位超时'));
    }, timeoutMs);
    uni.getLocation({
      type: 'gcj02',
      success(res) {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        resolve(res);
      },
      fail(err) {
        if (settled) return;
        settled = true;
        clearTimeout(timer);
        reject(
          err instanceof Error
            ? err
            : new Error(String((err as { errMsg?: string })?.errMsg || '定位失败'))
        );
      }
    });
  });
}

export function isDistanceCheckError(msg: string): boolean {
  return msg.includes('签到位置') || msg.includes('超出') || msg.includes('米');
}

/**
 * 柜机未录点位坐标时的签到阻断提示。
 *
 * 为什么要**前置**说、而不是等服务端 400：服务端是 fail-closed 的
 * （`REPLENISHMENT_CHECK_IN_DEVICE_LOCATION_MISSING`），现场人员在柜前点下签到只会拿到一个
 * 自己**无权修复**的错误 —— 补录坐标是运营后台的动作。只告诉他「无法校验」等于死路，
 * 所以这里必须一并给出下一步找谁。
 *
 * 文案单一出处：页面与履约 composable 都引用本常量，避免两处各写一份后漂移。
 */
export const DEVICE_COORDS_MISSING_HINT =
  '本柜尚未录入点位坐标，无法校验签到位置。请联系运营在后台补录该柜经纬度后再签到。';

/**
 * 柜机是否**明确**没有坐标。
 *
 * 只有 `=== false` 才拦：字段缺失 / null（旧服务端、历史响应）一律不拦，
 * 交给服务端判 —— 客户端不能因为「不知道」就把人挡在门外。
 */
export function isDeviceCoordsMissing(
  task: { deviceHasCoords?: boolean | null } | null | undefined
): boolean {
  return task?.deviceHasCoords === false;
}

/**
 * 补货详情履约：签到 → 开门 → 核对清单 → 完成。
 * 列表/深链/证据上传仍由页面编排。
 */
export function useReplenishmentFulfillment(opts: {
  selected: Ref<Task | null>;
  lines: Ref<Line[]>;
  linesConfirmed: Ref<boolean>;
  evidenceItems: Ref<{ localPath: string; fileId?: number }[]>;
  submitting: Ref<boolean>;
  doorOpened: Ref<boolean>;
  openSessionId: Ref<string>;
  skipLocationCheck: Ref<boolean>;
  lineSummaryMap: Ref<Record<number, string>>;
  allTasks: Ref<Task[]>;
  canRequest: ComputedRef<boolean>;
  canSkipLocation: boolean;
  requireReplenishmentEvidence: ComputedRef<boolean>;
  requireReplenishmentDoor: ComputedRef<boolean>;
  requireReplenishmentCheckInLocation: ComputedRef<boolean>;
  checkInMaxDistanceM: ComputedRef<number>;
  detailIsPullOff: ComputedRef<boolean>;
  askConfirm: AskConfirm;
  getSkipCheckInLocation: () => boolean;
  persistDoorState: (taskId: number, sessionId: string) => void;
  clearDoorState: (taskId?: number) => void;
  syncTaskInList: (task: Task) => void;
  reloadList: () => Promise<void>;
  addEvidence: () => void | Promise<void>;
  isPullOffType: (type?: string) => boolean;
  /** 开门柜（判据=将邑绑定，与后端同口径）：无货道概念 ⇒ 不做货道容量/待分配拦截 */
  isDoorCabinet: () => boolean;
  /**
   * 设备台账（device_sku_inventory，键=skuId）：开门柜补货上限数据源。
   * 上限口径 = capacity − quantity（在架），与后端提交校验 assertDoorCabinetHeadroom 同式；
   * 台账缺行 / capacity≤0（未配置）= 不拦，判官在后端。
   */
  inventoryCaps: Ref<Record<string, { quantity: number; capacity: number }>>;
  /**
   * 后端下发的开门柜可补量（D28-A5）：录入封顶优先取这里的 `room`，
   * 与提交校验同一个数；空对象=后端未下发 ⇒ 回退 `inventoryCaps` 台账口径。
   */
  headroomBySku: Ref<Record<string, OpenApiReplenishmentHeadroomDto>>;
  formatLineSummary: (rows: Line[]) => string;
}) {
  async function obtainCheckInLocation(): Promise<{
    body: Record<string, number>;
    locationOk: boolean;
  } | null> {
    if (!opts.requireReplenishmentCheckInLocation.value) {
      return { body: {}, locationOk: false };
    }
    // dev-only（页面由 showDevTools() 把关）。⚠️ 这里**不是**「绕过服务端」——
    // 服务端 requireLocation 为真时无坐标必拒（DEVICE_LOCATION_MISSING / LOCATION_REQUIRED），
    // 本分支只是**故意不发坐标**，用来在真机上验证服务端 fail-closed 的拒签与提示文案。
    // 页面文案已据此写成「跳过定位采集」而非「跳过定位验证」，避免读成「开了就能签」。
    if (opts.canSkipLocation && (opts.skipLocationCheck.value || opts.getSkipCheckInLocation())) {
      opts.skipLocationCheck.value = true;
      return { body: {}, locationOk: false };
    }
    try {
      const location = await getLocationWithTimeout(5000);
      return {
        body: {
          latitude: location.latitude,
          longitude: location.longitude,
          ...(Number.isFinite(Number(location.accuracy))
            ? { accuracyMeters: Number(location.accuracy) }
            : {})
        },
        locationOk: true
      };
    } catch {
      const cont = await opts.askConfirm({
        title: '定位失败',
        content:
          opts.checkInMaxDistanceM.value > 0
            ? `无法获取当前位置。请开启定位权限后重试；柜机已配置坐标时须在约 ${opts.checkInMaxDistanceM.value} 米内签到。`
            : '无法获取当前位置。请开启定位权限后重试；本柜签到需带定位。',
        confirmText: '重试',
        cancelText: '取消'
      });
      if (!cont) return null;
      try {
        const location = await getLocationWithTimeout(8000);
        return {
          body: {
            latitude: location.latitude,
            longitude: location.longitude,
            ...(Number.isFinite(Number(location.accuracy))
              ? { accuracyMeters: Number(location.accuracy) }
              : {})
          },
          locationOk: true
        };
      } catch {
        showError('仍无法定位，请到柜前开启 GPS 后重试');
        return null;
      }
    }
  }

  function requireSelectedTaskId(): number | null {
    const taskId = opts.selected.value?.taskId;
    return typeof taskId === 'number' && Number.isFinite(taskId) ? taskId : null;
  }

  async function submitCheckIn(taskId: number, body: Record<string, number>, locationOk: boolean) {
    // 定位/确认期间任务可能已被切换：签到只许落到发起时的任务
    if (requireSelectedTaskId() !== taskId) return;
    const checkedIn = (await merchantApi.checkInReplenishmentTask(taskId, body)) as Task;
    opts.syncTaskInList(checkedIn);
    // 请求在途切单：签到结果只回写列表，不得把当前 sheet 顶回旧任务
    if (requireSelectedTaskId() !== taskId) return;
    opts.selected.value = checkedIn;
    const skipTitle = !opts.requireReplenishmentCheckInLocation.value
      ? '已签到（未校验定位）'
      : '签到成功';
    if (locationOk) showSuccess('签到成功');
    else showError(skipTitle);
  }

  async function handleCheckInDistanceFailure(msg: string) {
    // 审计 2026-10-23 M3：距离校验拒绝理由含具体数字说明（50 字级），toast 截 19 字
    // 商户看不到「差多少米」；showLongError 长文走 modal 全文。
    showLongError(msg, '距离过远，请到柜前再签到', 3600);
  }

  async function checkIn() {
    if (!opts.selected.value || opts.submitting.value) return;
    if (!opts.canRequest.value) {
      showError('无补货操作权限');
      return;
    }
    // 纵深防御：页面上按钮已据此禁用，但深链/旧缓存仍可能带着过期任务进来。
    // 与服务端同判据（deviceHasCoords === false ⇒ 必拒），所以这里提前给出**可执行**的提示。
    if (isDeviceCoordsMissing(opts.selected.value)) {
      showError(DEVICE_COORDS_MISSING_HINT, 3600);
      return;
    }
    const taskId = requireSelectedTaskId();
    if (taskId == null) return;
    opts.submitting.value = true;
    const location = await obtainCheckInLocation();
    if (!location) {
      opts.submitting.value = false;
      return;
    }
    try {
      await submitCheckIn(taskId, location.body, location.locationOk);
    } catch (error) {
      const msg = error instanceof Error ? error.message : '签到失败';
      if (location.locationOk && isDistanceCheckError(msg)) {
        await handleCheckInDistanceFailure(msg);
      } else {
        showLongError(msg, '签到失败', 3600);
      }
    } finally {
      opts.submitting.value = false;
    }
  }

  async function applyOpenDoorSession(taskId: number, session: { sessionId?: string }) {
    if (!opts.selected.value) return;
    const stillSelected = requireSelectedTaskId() === taskId;
    // M26：sessionId 缺失说明开门会话未真正建立，绝不能标 doorOpened
    //（否则现场人员可跳过开门直接核料/完成补货），提示重试并保持待开门状态。
    if (!session.sessionId) {
      // 已切单时不得清掉新任务的门态
      if (stillSelected) {
        opts.openSessionId.value = '';
        opts.doorOpened.value = false;
      }
      showError('开门会话未建立，请重试');
      return;
    }
    // 会话缓存按任务落盘（切回该任务可恢复）；当前 sheet 的门态/选中只许写回发起任务
    opts.persistDoorState(taskId, session.sessionId);
    showSuccess('开门指令已下发');
    if (!stillSelected) return;
    opts.doorOpened.value = true;
    opts.openSessionId.value = session.sessionId;
    opts.selected.value = {
      ...opts.selected.value,
      status: opts.selected.value.status === 'PENDING' ? 'IN_PROGRESS' : opts.selected.value.status
    };
    await opts.reloadList();
    if (requireSelectedTaskId() !== taskId) return;
    const fresh = opts.allTasks.value.find((t) => t.taskId === taskId);
    if (fresh) opts.selected.value = { ...fresh };
  }

  async function openDoor() {
    const taskId = requireSelectedTaskId();
    if (taskId == null || opts.submitting.value) return;
    if (!opts.canRequest.value) {
      showError('无补货操作权限');
      return;
    }
    if (!opts.selected.value?.checkInAt) {
      showError('请先现场签到');
      return;
    }
    // 第四轮 B3：开门按钮本身即显式动作（扫码已自动签到、人在柜前），不再叠确认弹窗；
    // 服务端设备锁/任务校验不变。按钮文案区分补货/下架开门，误触仍可关门后取消任务。
    opts.submitting.value = true;
    try {
      const session = await merchantApi.openReplenishmentDoor(taskId);
      await applyOpenDoorSession(taskId, session);
    } catch (error) {
      const msg = error instanceof Error ? error.message : '开门失败';
      showLongError(msg, '开门失败', 3200);
    } finally {
      opts.submitting.value = false;
    }
  }

  function canAdjustLineQty(line: Line): boolean {
    if (!opts.canRequest.value) return false;
    if (opts.linesConfirmed.value || line.applied || opts.selected.value?.status === 'COMPLETED') {
      return false;
    }
    // 步骤门闩：未签到前不能改数量或扫码；系统要求开门时，开门前也不能核对（replenishment.complete.require_door=false 可跳过）
    if (!opts.selected.value?.checkInAt) return false;
    if (opts.requireReplenishmentDoor.value && !opts.doorOpened.value) return false;
    return true;
  }

  function increaseLineQty(line: Line, delta: number) {
    const cur = Number(line.quantity) || 0;
    if (opts.isPullOffType(line.lineType)) {
      // 下架以实取数为准，不受任何容量口径约束
      line.quantity = Math.max(0, cur + delta);
      return;
    }
    if (opts.isDoorCabinet()) {
      // 开门柜按台账封顶（2026-10-28 用户实测「台账可补 2 却能加到 9」）：
      // 上限一律取后端下发的 room（= 上限 − 在架 − 他单已领未上柜），与提交校验同一个数（D28-A5）。
      // 后端没下发时退回台账 capacity − 在架（偏松一档，不阻断补货）；两处都不给 = 不设限。
      const headroom = doorHeadroomForSku(
        line.skuId,
        opts.headroomBySku.value,
        opts.inventoryCaps.value
      );
      if (headroom) {
        // 同 SKU 多批次行共享同一 room：逐行各按 room 封顶会让总量超可补量、提交才被后端拒。
        // 本行上限 = room − 其他未上架同 SKU 行已填量（已上架行已计入在架，不重复扣）。
        const otherLinesQty = opts.lines.value
          .filter(
            (l) =>
              l !== line &&
              !l.applied &&
              !opts.isPullOffType(l.lineType) &&
              String(l.skuId).toUpperCase() === String(line.skuId).toUpperCase()
          )
          .reduce((sum, l) => sum + (Number(l.quantity) || 0), 0);
        const lineCap = Math.max(0, headroom.room - otherLinesQty);
        if (cur >= lineCap) {
          showError(
            headroom.room <= 0
              ? `台账已满，无法再加（${describeDoorHeadroom(headroom)}）`
              : describeDoorHeadroom(headroom)
          );
          return;
        }
        line.quantity = Math.min(lineCap, cur + delta);
        return;
      }
      line.quantity = Math.max(0, cur + delta);
      return;
    }
    line.quantity = Math.max(0, cur + delta);
  }

  function decreaseLineQty(line: Line, delta: number) {
    const cur = Number(line.quantity) || 0;
    line.quantity = Math.max(0, cur + delta);
  }

  function adjustQty(line: Line, delta: number): boolean {
    if (!canAdjustLineQty(line)) return false;
    const before = Number(line.quantity) || 0;
    if (delta > 0) increaseLineQty(line, delta);
    else decreaseLineQty(line, delta);
    return (Number(line.quantity) || 0) !== before;
  }

  /**
   * 直接输入的目标数量（用户 2026-12-15：步进器一个个加太麻烦）。
   * 复用 increaseLineQty 的封顶逻辑：超 room 时它自己会提示「台账已满/最多 N」并钳住，
   * 这里只负责把「目标值 − 当前值」换算成增量，避免另写一套上限口径。
   */
  function setLineQty(line: Line, value: number) {
    if (!canAdjustLineQty(line)) return;
    const raw = Number(value);
    // 非法输入（空串/非数字）不落值：否则会被 `|| 0` 静默改成 0，等于替用户清空该行
    if (!Number.isFinite(raw)) return;
    const cur = Number(line.quantity) || 0;
    const target = Math.max(0, Math.round(raw));
    if (target === cur) return;
    adjustQty(line, target - cur);
  }

  function buildConfirmLinePayload(line: Line) {
    return {
      skuId: line.skuId,
      quantity: line.quantity,
      lineType: line.lineType || 'RESTOCK',
      batchNo: line.batchNo,
      productionDate: line.productionDate,
      expiryDate: line.expiryDate
    };
  }

  function validatePositiveLines(): Line[] | null {
    const positive = opts.lines.value.filter((l) => (Number(l.quantity) || 0) > 0);
    if (!positive.length) {
      showError('调低后无有效数量，请取消该行');
      return null;
    }
    return positive;
  }

  async function handleConfirmLinesFailure(msg: string) {
    // 审计 2026-10-23 M3：后端逐行容量不足说明（含 SKU 明细）是长文案
    showLongError(msg, '确认失败', 3600);
  }

  async function confirmLines() {
    const taskId = requireSelectedTaskId();
    if (taskId == null || opts.submitting.value) return;
    if (!opts.canRequest.value) {
      showError('无补货操作权限');
      return;
    }
    // 步骤门闩（审计 M-4）：签到后未开门也能确认清单会跳步，必须按 签到→开门→核对 顺序推进
    if (!opts.selected.value?.checkInAt) {
      showError('请先现场签到');
      return;
    }
    if (opts.requireReplenishmentDoor.value && !opts.doorOpened.value) {
      showError('请先开门再核对商品');
      return;
    }
    const positive = validatePositiveLines();
    if (!positive) return;
    opts.submitting.value = true;
    try {
      const confirmedLines = (await merchantApi.confirmReplenishmentLines(
        taskId,
        positive.map(buildConfirmLinePayload)
      )) as Line[];
      opts.lineSummaryMap.value = {
        ...opts.lineSummaryMap.value,
        [taskId]: opts.formatLineSummary(confirmedLines)
      };
      showSuccess('清单已确认');
      // 请求在途切单：确认结果只进摘要缓存，不得覆盖新任务的明细/确认态
      if (requireSelectedTaskId() !== taskId) return;
      opts.lines.value = confirmedLines;
      opts.linesConfirmed.value = true;
    } catch (error) {
      const msg = error instanceof Error ? error.message : '确认失败';
      await handleConfirmLinesFailure(msg);
    } finally {
      opts.submitting.value = false;
    }
  }

  function pullOffCopy(restockText: string, pullOffText: string): string {
    return opts.detailIsPullOff.value ? pullOffText : restockText;
  }

  /**
   * 第四轮 B3 确认面合并：原「尚未开门弹窗 → 缺凭证弹窗 → 确认完成弹窗」三叠，
   * 现只出一个确认面。服务端闸门不变：未开门仍硬拦（只改提示形态，不放行）；
   * 缺凭证时同一确认面引导拍照，拍完直接完成，不再二次确认。
   */
  async function confirmCompleteMerged(): Promise<boolean> {
    if (
      opts.requireReplenishmentDoor.value &&
      !opts.doorOpened.value &&
      !opts.openSessionId.value
    ) {
      showError(
        pullOffCopy(
          '请先下发补货开门，到柜完成后再确认任务',
          '请先下发下架开门，到柜完成后再确认任务'
        )
      );
      return false;
    }
    const needEvidence =
      opts.requireReplenishmentEvidence.value && opts.evidenceItems.value.length === 0;
    if (!needEvidence) return confirmCompleteAction();
    const goPhoto = await opts.askConfirm({
      title: pullOffCopy('确认全部上架', '确认全部下架'),
      content: pullOffCopy(
        '还差 1 张补货现场照片（便于后台抽检）。拍照上传后将直接完成：更新柜机库存、结清本次领出的货，请确认商品、批次无误。',
        '还差 1 张下架现场照片（便于后台抽检）。拍照上传后将直接完成：扣减柜机库存，请确认下架商品、批次和数量无误。'
      ),
      confirmText: '去拍照并完成',
      cancelText: '取消'
    });
    if (!goPhoto) return false;
    if (!opts.selected.value?.checkInAt) {
      showError('请先签到再拍照');
      return false;
    }
    // M-P2-12：必须 await 拍照上传；上传成功后继续完成，避免用户再点一次
    await opts.addEvidence();
    if (opts.evidenceItems.value.length > 0) return true;
    showError('请至少上传 1 张现场照片');
    return false;
  }

  async function confirmCompleteAction(): Promise<boolean> {
    return opts.askConfirm({
      title: pullOffCopy('确认全部上架', '确认全部下架'),
      content: pullOffCopy(
        '完成后将更新柜机库存、结清本次领出的货（没上的记为「领而未上」），请确认商品、批次无误。',
        '完成后将扣减柜机库存，请确认下架商品、批次和数量无误。'
      ),
      confirmText: '确认完成',
      cancelText: '取消'
    });
  }

  async function finalizeCompletedTask(taskId: number) {
    // CB-050 收尾：完成时尽力附带定位（证明到场，与盘点凭证定位同语义）；
    // 超时/用户拒绝授权时静默降级为无定位完成，不阻断补货主流程。
    let location: { latitude?: number; longitude?: number } | undefined;
    try {
      const loc = await getLocationWithTimeout();
      location = { latitude: loc.latitude, longitude: loc.longitude };
    } catch {
      /* 定位不可用即不带 */
    }
    const completed = (await merchantApi.completeReplenishmentTask(taskId, location)) as Task;
    opts.clearDoorState(taskId);
    showSuccess(opts.detailIsPullOff.value ? '下架完成' : '补货完成');
    // 定位/请求在途切单：完成的是旧任务，不得把新任务明细标 applied 或顶掉选中
    if (requireSelectedTaskId() === taskId) {
      opts.selected.value = completed;
      opts.lines.value = opts.lines.value.map((line) => ({ ...line, applied: true }));
    }
    await opts.reloadList();
    if (requireSelectedTaskId() !== taskId) return;
    const fresh = opts.allTasks.value.find((t) => t.taskId === taskId);
    if (fresh) opts.selected.value = { ...fresh };
  }

  async function completeTask() {
    const taskId = requireSelectedTaskId();
    if (taskId == null || opts.submitting.value) return;
    if (!opts.canRequest.value) {
      showError('无补货操作权限');
      return;
    }
    if (!opts.linesConfirmed.value) {
      showError('请先确认商品与数量');
      return;
    }
    if (!(await confirmCompleteMerged())) return;
    // 确认/拍照期间切单：确认面说的是旧任务，不得拿旧 taskId 继续完成流程
    if (requireSelectedTaskId() !== taskId) {
      showError('已切换任务，请重新确认后再完成');
      return;
    }
    opts.submitting.value = true;
    try {
      await finalizeCompletedTask(taskId);
    } catch (error) {
      showLongError(error, '完成失败');
    } finally {
      opts.submitting.value = false;
    }
  }

  /**
   * 取消本任务（CB-038 任务级）。判官在服务端：有已上架明细必 409，
   * 这里不复制 `applied` 判据，避免客户端拿着旧明细把人误导成「不能取消」。
   */
  async function cancelTask() {
    const taskId = requireSelectedTaskId();
    if (taskId == null || opts.submitting.value) return;
    if (!opts.canRequest.value) {
      showError('无补货操作权限');
      return;
    }
    const ok = await opts.askConfirm({
      title: pullOffCopy('取消补货任务', '取消下架任务'),
      content: pullOffCopy(
        '还没有上架记录的任务能取消（含已签收但没上柜）：本次领出的货会退回仓库，任务随即从备货清单消失。已上架的不能取消，请继续点完成；已上架商品如需处理请走报损或柜机盘点。',
        '仅「还没有下架记录」的任务能取消：取消后商品继续留在柜内，临期/过期商品仍需后续处理。已下架的请继续点完成。'
      ),
      confirmText: '确认取消',
      cancelText: '返回',
      tone: 'danger'
    });
    if (!ok) return;
    // 确认期间切单：不得取消用户已离开的旧任务
    if (requireSelectedTaskId() !== taskId) {
      showError('已切换任务，请重新确认后再取消');
      return;
    }
    opts.submitting.value = true;
    try {
      const cancelled = (await merchantApi.cancelReplenishmentTask(taskId)) as Task;
      opts.clearDoorState(taskId);
      showSuccess('任务已取消');
      if (requireSelectedTaskId() === taskId) opts.selected.value = cancelled;
      await opts.reloadList();
      if (requireSelectedTaskId() !== taskId) return;
      const fresh = opts.allTasks.value.find((t) => t.taskId === taskId);
      if (fresh) opts.selected.value = { ...fresh };
    } catch (error) {
      const msg = error instanceof Error ? error.message : '取消失败';
      showLongError(msg, '取消失败', 3600);
    } finally {
      opts.submitting.value = false;
    }
  }

  /**
   * 第四轮 B3：确认清单 + 完成合并为一个动作（原两按钮两确认）。
   * 服务端顺序不变：先 confirmReplenishmentLines 落清单，成功才 complete；
   * 清单确认失败即停，不会跳过清单直接完成。
   */
  async function confirmLinesAndComplete() {
    if (!opts.linesConfirmed.value) {
      await confirmLines();
      if (!opts.linesConfirmed.value) return;
    }
    await completeTask();
  }

  return {
    checkIn,
    openDoor,
    canAdjustLineQty,
    adjustQty,
    setLineQty,
    confirmLines,
    confirmLinesAndComplete,
    completeTask,
    cancelTask
  };
}
