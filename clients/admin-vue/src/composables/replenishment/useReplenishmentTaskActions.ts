import { computed, ref, type ComputedRef, type Ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import type {
  OpenApiReplenishmentRouteDto,
  OpenApiReplenishmentTaskDto
} from '@aicabinet/shared-types';

/** 补货柜机参照（列表/开门在线态） */
export type ReplenishmentDeviceRef = {
  deviceId?: string;
  deviceName?: string;
  onlineStatus?: string;
  salesLocked?: boolean;
};

export type ReplenishmentTaskRow = OpenApiReplenishmentTaskDto;
export type ReplenishmentRouteRow = OpenApiReplenishmentRouteDto;
/** @deprecated 用 Task/Route/DeviceRef；保留别名兼容旧 import */
export type ReplenishmentRow =
  ReplenishmentTaskRow | ReplenishmentRouteRow | ReplenishmentDeviceRef;

export type UseReplenishmentTaskActionsDeps = {
  devices: Ref<ReplenishmentDeviceRef[]>;
  routes: Ref<ReplenishmentRouteRow[]>;
  canEdit: ComputedRef<boolean> | Ref<boolean>;
  deviceName: (deviceId?: string, snapshot?: string | null) => string;
  /** 动作成功后刷新当前 Tab（含 summary） */
  reloadCurrentTab: () => Promise<void>;
};

/**
 * 补货履约写动作：补货开门 / 取消空路线 / 取消单张空任务。
 * （2026-10-14，b96a74d4 后端下线 admin 代签到/完成上架/任务明细执行链——补货执行统一走
 * 商户端小程序 /merchant/replenishment/tasks/*；admin 仅保留补货开门（活端点）与路线收口。）
 * 🔴 「取消任务」属**编排收口**（把没人执行的任务关掉、领出未上柜的货回仓），不是执行面：
 * 它不代签到、不代上架、不碰明细，故不受上面那条「admin 执行链不恢复」的约束。
 * 从 ReplenishmentView 抽出，降低上帝页 script 体积与误改柜门逻辑风险（debt-tracker D4 / lessons #117）。
 */
export function useReplenishmentTaskActions(deps: UseReplenishmentTaskActionsDeps) {
  const openDoorLoading = ref<number | null>(null);
  const cancelRouteLoading = ref<number | null>(null);
  const cancelTaskLoading = ref<number | null>(null);
  const cancellingNoOutbound = ref(false);
  /** 确认框阶段也算在途：双击开两个确认框、先后确认会重复下发开门/取消 */
  const confirming = ref(false);

  function deviceOnline(deviceId?: string) {
    if (!deviceId) return false;
    const d = deps.devices.value.find((item) => item.deviceId === deviceId);
    return String(d?.onlineStatus || '').toUpperCase() === 'ONLINE';
  }

  function deviceSalesLocked(deviceId?: string) {
    if (!deviceId) return false;
    const d = deps.devices.value.find((item) => item.deviceId === deviceId);
    return !!(d as { salesLocked?: boolean } | undefined)?.salesLocked;
  }

  function canOpenRestock(task: ReplenishmentTaskRow) {
    if (!task?.taskId || !task?.deviceId) return false;
    if (['COMPLETED', 'CANCELLED'].includes(String(task.status || ''))) return false;
    return !!task.checkInAt && deviceOnline(task.deviceId);
  }

  function openDoorHint(task: ReplenishmentTaskRow) {
    if (['COMPLETED', 'CANCELLED'].includes(String(task.status || ''))) return '无';
    if (!task.checkInAt) return '需先签到';
    if (!deviceOnline(task.deviceId)) return '设备离线';
    if (deviceSalesLocked(task.deviceId)) return '停售中可补货';
    return '无';
  }

  function canCancelEmptyRoute(row: ReplenishmentRouteRow) {
    if (!row?.routeId) return false;
    if (String(row.status || '') === 'COMPLETED') return false;
    // CANCELLED：仍可幂等收口历史脏出库/未结领货
    if (String(row.status || '') === 'CANCELLED') return true;
    const tasks: ReplenishmentTaskRow[] = row.tasks || [];
    if (!tasks.length) return true;
    return tasks.every((t) => {
      if (['COMPLETED', 'CANCELLED'].includes(String(t.status || ''))) return true;
      return !t.checkInAt;
    });
  }

  const showRouteCancelColumn = computed(
    () => deps.canEdit.value && deps.routes.value.some((row) => canCancelEmptyRoute(row))
  );

  async function cancelEmptyRoute(row: ReplenishmentRouteRow) {
    if (!row?.routeId || confirming.value || cancelRouteLoading.value != null) return;
    confirming.value = true;
    try {
      await cancelEmptyRouteInner(row);
    } finally {
      confirming.value = false;
    }
  }

  async function cancelEmptyRouteInner(row: ReplenishmentRouteRow) {
    if (!row?.routeId) return;
    const orphanCleanup = String(row.status || '') === 'CANCELLED';
    try {
      await ElMessageBox.confirm(
        orphanCleanup
          ? `确认收口路线 ${row.routeId} 的脏出库/未结领货？\n已领出但没全部上柜的单据会回仓并结清。`
          : `确认取消空路线 ${row.routeId}（${row.routeName || ''}）？\n仅未签到且未交接的任务可取消；已领出未上柜的会回仓。`,
        orphanCleanup ? '收口脏出库' : '取消空路线',
        { type: 'warning', confirmButtonText: orphanCleanup ? '确认收口' : '确认取消' }
      );
    } catch {
      return;
    }
    cancelRouteLoading.value = row.routeId ?? null;
    try {
      await api.request(AdminEndpoints.replenishmentRouteCancelEmpty(row.routeId), 'POST');
      ElMessage.success(
        orphanCleanup ? `路线 ${row.routeId} 脏出库已收口` : `路线 ${row.routeId} 已取消`
      );
      await deps.reloadCurrentTab();
    } catch (error) {
      ElMessage.error(error instanceof Error ? error.message : '取消失败');
    } finally {
      cancelRouteLoading.value = null;
    }
  }

  function canCancelEmptyTask(task: ReplenishmentTaskRow) {
    if (!task?.taskId) return false;
    // 已上架明细由后端判（409），CANCELLED 的脏出库走路线级「收口脏出库」
    return ['PENDING', 'IN_PROGRESS'].includes(String(task.status || ''));
  }

  /** S-03：当前页加载到的路线里，「开放且无出库单」的遗留任务（批量清理候选）。 */
  const noOutboundTaskIds = computed<number[]>(() => {
    const ids: number[] = [];
    for (const route of deps.routes.value || []) {
      for (const t of route.tasks || []) {
        if (!t?.taskId) continue;
        if (t.outboundId != null) continue;
        if (!['PENDING', 'IN_PROGRESS'].includes(String(t.status || ''))) continue;
        ids.push(Number(t.taskId));
      }
    }
    return ids;
  });

  async function cancelNoOutboundTasks() {
    if (confirming.value || cancellingNoOutbound.value) return;
    confirming.value = true;
    try {
      await cancelNoOutboundTasksInner();
    } finally {
      confirming.value = false;
    }
  }

  async function cancelNoOutboundTasksInner() {
    const ids = noOutboundTaskIds.value;
    if (!ids.length) return;
    try {
      await ElMessageBox.confirm(
        `将批量取消 ${ids.length} 个「无出库单且未上架」的遗留补货任务（任务 ${ids.join('、')}）。\n` +
          '仅还没有上架记录的任务可取消；已上架或已有出库单的任务会被跳过并提示原因。是否继续？',
        '批量清理无出库单任务',
        { type: 'warning', confirmButtonText: '确认批量取消' }
      );
    } catch {
      return;
    }
    cancellingNoOutbound.value = true;
    try {
      const res = await api.request<{
        cancelled?: number;
        failed?: number;
        failures?: { taskId?: number; message?: string }[];
      }>(AdminEndpoints.replenishmentTasksCancelNoOutbound, 'POST', { taskIds: ids });
      const cancelled = Number(res?.cancelled) || 0;
      const failed = Number(res?.failed) || 0;
      if (failed > 0) {
        const detail = (res?.failures || [])
          .slice(0, 3)
          .map((f) => `#${f.taskId} ${f.message || '取消失败'}`)
          .join('；');
        ElMessage.warning(`已取消 ${cancelled} 个，${failed} 个未取消：${detail}`);
      } else {
        ElMessage.success(`已批量取消 ${cancelled} 个无出库单任务`);
      }
      await deps.reloadCurrentTab();
    } catch (error) {
      ElMessage.error(error instanceof Error ? error.message : '批量取消失败');
    } finally {
      cancellingNoOutbound.value = false;
    }
  }

  async function cancelEmptyTask(task: ReplenishmentTaskRow) {
    if (!task?.taskId || confirming.value || cancelTaskLoading.value != null) return;
    confirming.value = true;
    try {
      await cancelEmptyTaskInner(task);
    } finally {
      confirming.value = false;
    }
  }

  async function cancelEmptyTaskInner(task: ReplenishmentTaskRow) {
    if (!task?.taskId) return;
    try {
      await ElMessageBox.confirm(
        `确认取消任务 ${task.taskId}（${deps.deviceName(task.deviceId, task.deviceName)}）？\n` +
          '仅「还没有上架记录」的任务可取消；本次领出但没上柜的货会退回仓库，' +
          '已领出的出库单随之结清。',
        '取消补货任务',
        { type: 'warning', confirmButtonText: '确认取消' }
      );
    } catch {
      return;
    }
    cancelTaskLoading.value = task.taskId ?? null;
    try {
      await api.request(AdminEndpoints.replenishmentTaskCancelEmpty(task.taskId), 'POST');
      ElMessage.success(`任务 ${task.taskId} 已取消`);
      await deps.reloadCurrentTab();
    } catch (error) {
      ElMessage.error(error instanceof Error ? error.message : '取消失败');
    } finally {
      cancelTaskLoading.value = null;
    }
  }

  async function openRestockDoor(task: ReplenishmentTaskRow) {
    if (confirming.value || openDoorLoading.value != null) return;
    confirming.value = true;
    try {
      await openRestockDoorInner(task);
    } finally {
      confirming.value = false;
    }
  }

  async function openRestockDoorInner(task: ReplenishmentTaskRow) {
    if (!task?.checkInAt) {
      ElMessage.warning('请先到店签到后再补货开门');
      return;
    }
    if (!deviceOnline(task.deviceId)) {
      ElMessage.warning(
        `${deps.deviceName(task.deviceId, task.deviceName)} 当前离线，无法下发补货开门`
      );
      return;
    }
    const locked = deviceSalesLocked(task.deviceId);
    try {
      await ElMessageBox.confirm(
        `确认对 ${deps.deviceName(task.deviceId, task.deviceName)}（${task.deviceId}）下发补货开门？\n将绑定任务 ${task.taskId}，不产生消费者账单。\n（与设备详情「远程开门」不同）` +
          (locked
            ? '\n\n注意：该柜当前锁机停售，消费者无法开门；补货开门仅供上架，完成后请视情况解锁恢复售卖。'
            : ''),
        locked ? '补货开门（停售中）' : '补货开门',
        { type: 'warning', confirmButtonText: '开门' }
      );
    } catch {
      return;
    }
    openDoorLoading.value = task.taskId ?? null;
    try {
      await api.request<{ sessionId?: string }>(AdminEndpoints.restockOpenDoor, 'POST', {
        deviceId: task.deviceId,
        taskId: task.taskId
      });
      ElMessage.success({
        message: '开门指令已下发',
        duration: 4000
      });
      await deps.reloadCurrentTab();
    } catch (error) {
      ElMessage.error({
        message: error instanceof Error ? error.message : '开门失败',
        duration: 5000
      });
    } finally {
      openDoorLoading.value = null;
    }
  }

  return {
    openDoorLoading,
    cancelRouteLoading,
    cancelTaskLoading,
    cancellingNoOutbound,
    noOutboundTaskIds,
    cancelNoOutboundTasks,
    deviceOnline,
    deviceSalesLocked,
    canOpenRestock,
    openDoorHint,
    canCancelEmptyRoute,
    canCancelEmptyTask,
    cancelEmptyRoute,
    cancelEmptyTask,
    showRouteCancelColumn,
    openRestockDoor
  };
}
