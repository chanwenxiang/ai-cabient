import { reactive, ref, type ComputedRef, type Ref } from 'vue';
import { ElMessage } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import type { createLoadSeq } from '@/composables/createLoadSeq';
import type { ReplenishmentDeviceRef } from '@/composables/replenishment/useReplenishmentTaskActions';
import type { AdminDynamicRow } from '@/types/admin-dynamic-row';
import type { PageResult } from '@aicabinet/shared-types';
import { maskPhoneDisplay } from '@/utils/phone-mask';

export type ReplenishmentAssigneeOption = {
  userId: number;
  name?: string;
  phoneNumber?: string;
  status?: string;
};

export type UseReplenishmentRoutePlanningDeps = {
  loadSeq: ReturnType<typeof createLoadSeq>;
  canEdit: ComputedRef<boolean> | Ref<boolean>;
  focusDeviceId: Ref<string>;
  devices: Ref<ReplenishmentDeviceRef[]>;
  /** P2：拿不到登录用户时返回 null（调用侧必须让用户显式选择负责人，禁止兜底 userId=1） */
  currentUserId: () => number | null;
  currentUserName: () => string;
  loadDeviceRefs: () => Promise<void>;
  deviceName: (deviceId?: string, snapshot?: string | null) => string;
  /** 创建成功后：切 routes tab、同步 query、刷新列表 */
  onRouteCreated: () => Promise<void>;
  /** 读深链 ?plan=1&deviceIds= */
  readPlanQuery: () => { plan: string; deviceIds: string };
  /** 打开/放弃规划后清掉 plan 相关 query */
  clearPlanQuery: () => void;
};

/**
 * 补货「规划路线」：负责人下拉 / 对话框开闭 / POST 创建路线。
 * 从 ReplenishmentView 抽出（debt-tracker D24）。
 */
export function useReplenishmentRoutePlanning(deps: UseReplenishmentRoutePlanningDeps) {
  const planDialog = ref(false);
  const planSaving = ref(false);
  const assigneeOptions = ref<ReplenishmentAssigneeOption[]>([]);
  const assigneeLoading = ref(false);
  const planForm = reactive({
    routeName: '',
    plannedDate: '',
    assigneeUserId: undefined as number | undefined,
    deviceIds: [] as string[]
  });

  function localDate() {
    // 计划日期按业务时区 Asia/Shanghai，不随运营电脑时区漂移（与路线名同口径）
    return new Intl.DateTimeFormat('en-CA', {
      timeZone: 'Asia/Shanghai',
      year: 'numeric',
      month: '2-digit',
      day: '2-digit'
    }).format(new Date());
  }

  function assigneeOptionLabel(op: ReplenishmentAssigneeOption) {
    const name = (op.name || '').trim() || '未命名';
    const phone = maskPhoneDisplay(op.phoneNumber);
    return phone ? `${name}（${phone}）` : `${name}（${op.userId}）`;
  }

  function assigneeLabel(userId?: number | string | null, empty = '未分配') {
    if (userId == null || userId === '') return empty;
    const id = Number(userId);
    if (!Number.isFinite(id) || id <= 0) return empty;
    const op = assigneeOptions.value.find((item) => item.userId === id);
    if (op) return assigneeOptionLabel(op);
    return String(id);
  }

  function ensureAssigneeOption(userId: number | null, name?: string) {
    if (!userId || assigneeOptions.value.some((item) => item.userId === userId)) return;
    assigneeOptions.value = [{ userId, name: name || '当前账号' }, ...assigneeOptions.value];
  }

  async function loadAssignees() {
    // 🔴 2026-11-10 审计 P1-2：in-flight 判断必须在 begin() **之前**。
    // 原顺序是 begin() 先递增 seq，再判 loading 直接 return ⇒ 第二次调用顶掉 seq 却不发请求，
    // 第一次的 finally 判「非最新」跳过复位 ⇒ assigneeLoading 永真，
    // 此后每次调用都从 return 掉出、负责人选项永久为空（openPlan 与 ?plan=1 深链都会触发）。
    if (assigneeLoading.value) return;
    const seq = deps.loadSeq.begin('loadAssignees');
    assigneeLoading.value = true;
    try {
      const data = await api.request<PageResult<ReplenishmentAssigneeOption>>(
        AdminEndpoints.rbacOperatorsPage(0, 100),
        'GET'
      );
      const items = (data.items || []).filter((item) => !item.status || item.status === 'ACTIVE');
      // R11-A-N2 同族：成功路径也须判代际（守卫只挂 catch 会放旧响应回写选项）
      if (!deps.loadSeq.isCurrent(seq, 'loadAssignees')) return;
      assigneeOptions.value = items;
      ensureAssigneeOption(deps.currentUserId(), deps.currentUserName());
      if (Number(data.total) > (data.items || []).length) {
        ElMessage.warning('负责人名单超过100人，下拉仅显示前100人，未显示者请联系管理员');
      }
    } catch {
      if (!deps.loadSeq.isCurrent(seq, 'loadAssignees')) return;
      ensureAssigneeOption(deps.currentUserId(), deps.currentUserName());
      if (!assigneeOptions.value.length) {
        const cur = deps.currentUserId();
        if (cur != null) {
          assigneeOptions.value = [{ userId: cur, name: deps.currentUserName() || '当前账号' }];
        }
      }
    } finally {
      // 无条件复位：loading 的生命周期属于「这次调用」，不能交给 seq 判新旧
      assigneeLoading.value = false;
    }
  }

  function planDeviceLabel(device: ReplenishmentDeviceRef | AdminDynamicRow) {
    return `${deps.deviceName(String(device.deviceId || ''), device.deviceName as string | undefined)}（${device.deviceId}）`;
  }

  function fillPlanForm(partial: { routeName: string; deviceIds: string[] }) {
    Object.assign(planForm, {
      routeName: partial.routeName,
      plannedDate: localDate(),
      // 0 = 未知当前用户：后端校验会拒绝，强制用户显式选择负责人
      assigneeUserId: deps.currentUserId() ?? 0,
      deviceIds: partial.deviceIds
    });
  }

  function openPlan() {
    void deps.loadDeviceRefs();
    const focus = deps.focusDeviceId.value.trim();
    fillPlanForm({
      routeName: `${new Date().toLocaleDateString('zh-CN', { timeZone: 'Asia/Shanghai' })} 补货路线`,
      deviceIds: focus ? [focus] : []
    });
    void loadAssignees();
    planDialog.value = true;
  }

  function closePlan() {
    planDialog.value = false;
  }

  async function maybeAutoPlanFromQuery() {
    const q = deps.readPlanQuery();
    if (q.plan !== '1') return;
    if (!deps.canEdit.value) return;
    const ids = q.deviceIds
      .split(',')
      .map((s) => s.trim())
      .filter(Boolean);
    const focus = deps.focusDeviceId.value.trim();
    const target = ids.length ? ids : focus ? [focus] : [];
    if (!target.length) {
      ElMessage.warning('未指定设备，无法自动规划补货路线');
      deps.clearPlanQuery();
      return;
    }
    fillPlanForm({
      routeName: `${new Date().toLocaleDateString('zh-CN', { timeZone: 'Asia/Shanghai' })} 缺货补货`,
      deviceIds: target
    });
    void loadAssignees();
    planDialog.value = true;
    deps.clearPlanQuery();
  }

  async function createPlan() {
    if (planSaving.value) return;
    if (!planForm.routeName.trim()) return ElMessage.warning('请填写路线名称');
    if (!planForm.assigneeUserId) return ElMessage.warning('请选择负责人');
    if (!planForm.deviceIds.length) return ElMessage.warning('请至少选择一台设备');
    planSaving.value = true;
    try {
      const created = await api.request<AdminDynamicRow>(AdminEndpoints.replenishmentPlan, 'POST', {
        ...planForm,
        startLatitude: null,
        startLongitude: null
      });
      planDialog.value = false;
      await deps.onRouteCreated();
      let outbounds: AdminDynamicRow[] | null = null;
      try {
        outbounds =
          (
            await api.request<{ items: AdminDynamicRow[] }>(
              AdminEndpoints.warehouseOutboundsAll,
              'GET'
            )
          ).items || [];
      } catch {
        outbounds = null;
      }
      if (outbounds == null) {
        ElMessage.warning({
          message: '路线已创建，但出库单状态查询失败，请到仓库页核对是否已生成出库单',
          duration: 5000
        });
        return;
      }
      const linked = outbounds.filter((o) => String(o.routeId) === String(created?.routeId));
      if (linked.length) {
        ElMessage.success({
          message: `路线已创建，出库单 ${linked[0].outboundId} 待拣货、领货（仓库页）`,
          duration: 5000
        });
      } else {
        ElMessage.warning({
          message: '路线已创建，但未生成出库明细（仓库可用库存不足），可现场补录上架',
          duration: 5000
        });
      }
    } catch (error) {
      ElMessage.error({
        message: error instanceof Error ? error.message : '路线创建失败',
        duration: 5000
      });
    } finally {
      planSaving.value = false;
    }
  }

  return {
    planDialog,
    planSaving,
    planForm,
    assigneeOptions,
    assigneeLoading,
    assigneeLabel,
    assigneeOptionLabel,
    planDeviceLabel,
    loadAssignees,
    openPlan,
    closePlan,
    maybeAutoPlanFromQuery,
    createPlan
  };
}
