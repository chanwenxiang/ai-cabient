import { computed, ref, type ComputedRef, type Ref } from 'vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { softFallback } from '@/utils/soft-fallback';
import { displayLabel } from '@aicabinet/shared-dict';
import type { OpenApiAdminDeviceDto } from '@aicabinet/shared-types';

export type DeviceRemoteOpsPolicy = {
  deviceId: string;
  salesLocked: boolean;
  priceLocked: boolean;
  skuEditForbidden: boolean;
  saleForbidden: boolean;
};

export type DeviceRemoteOpsDevice = {
  deviceId: string;
  refundPolicy?: string | null;
  effectiveRefundPolicy?: string | null;
};

export type DeviceRepairTicketRow = {
  ticketId: number;
  title: string;
  status: string;
  priority?: string;
  createdAt?: string;
  updatedAt?: string;
};

export type UseDeviceRemoteOpsDeps = {
  deviceId: string;
  device: Ref<DeviceRemoteOpsDevice | null>;
  canEditDevice: ComputedRef<boolean> | Ref<boolean>;
  /** 与温控 SET_TEMP 共用 loading key */
  cmdLoading: Ref<string>;
  loadDetail: () => Promise<void>;
};

/**
 * 设备详情远程运维：指令下发 / 退款规则 / 策略锁 / 维修工单。
 * 从 DeviceDetailView 抽出（debt-tracker D23）。
 */
export function useDeviceRemoteOps(deps: UseDeviceRemoteOpsDeps) {
  const policy = ref<DeviceRemoteOpsPolicy | null>(null);
  /**
   * 策略拉取失败标记。
   * 🔴 2026-11-10 审计 P1-1：原先失败时把四个开关伪造成 `false` 兜底，表单照常可编辑；
   * 运营拨任一开关 → `savePolicy()` 整份 PUT 回写 ⇒ 真实开启的「禁售/营业锁机」
   * 被静默关掉，柜机恢复售卖。现在失败即 `policy = null`（表单不渲染）+ 可重试，
   * 且 `savePolicy()` 在失败态直接拒绝。
   */
  const policyLoadFailed = ref(false);
  const policyLoading = ref(false);
  /** 策略保存在途锁（R2-A9：防并发 PUT 后到覆盖先到） */
  const policySaving = ref(false);
  /**
   * 策略拉取过期守卫：刷新/重试的 GET 与保存、锁机指令并发时，慢的旧 GET
   * 不得覆盖已保存的新策略——策略是整份 PUT，旧基线落回本地后拨任一开关
   * 都会把已解除的营业锁机/禁售静默写回服务端。保存与 LOCK/UNLOCK 都会
   * begin() 使在途 GET 失效。
   */
  const policyLoadSeq = createLoadSeq();
  const refundPolicyDraft = ref('INHERIT');
  const refundPolicySaving = ref(false);
  const globalRefundPolicy = ref('AUTO_REFUND');
  const repairTickets = ref<DeviceRepairTicketRow[]>([]);
  const repairHydrated = ref(false);

  const effectiveRefundPolicy = computed(
    () =>
      deps.device.value?.effectiveRefundPolicy ||
      deps.device.value?.refundPolicy ||
      globalRefundPolicy.value ||
      'AUTO_REFUND'
  );

  function policyLabel(policyCode?: string | null) {
    if (policyCode === 'DISPUTE_ONLY') return '仅申诉审核';
    return '自助退款';
  }

  const refundDraftHint = computed(() => {
    switch (refundPolicyDraft.value) {
      case 'AUTO_REFUND':
        return '本柜覆盖全局：消费者可在订单页一键退款，资金即时原路退回。';
      case 'DISPUTE_ONLY':
        return '本柜覆盖全局：消费者只能提交申诉，需运营核对录像后再退款。';
      default:
        // 用户可见文案不暴露配置键（refund.default_policy）——键名留在 SystemConfigView 即可
        return `不单独设置本柜，沿用系统默认：${policyLabel(globalRefundPolicy.value)}。`;
    }
  });

  const refundPriorityHint = computed(
    () =>
      `全局默认「${policyLabel(globalRefundPolicy.value)}」。本柜单独设置后以本柜为准；选「跟随全局」则用系统默认。`
  );

  function syncRefundDraftFromDevice(refundPolicy?: string | null) {
    refundPolicyDraft.value = refundPolicy || 'INHERIT';
  }

  async function loadGlobalRefundPolicy() {
    try {
      const rows = await api.request<Array<{ configKey: string; configValue?: string }>>(
        AdminEndpoints.systemConfigs,
        'GET'
      );
      const hit = rows.find((r) => r.configKey === 'refund.default_policy');
      const v = String(hit?.configValue || '')
        .trim()
        .toUpperCase();
      if (v === 'DISPUTE_ONLY' || v === 'AUTO_REFUND') {
        globalRefundPolicy.value = v;
      }
    } catch {
      /* 无权限或失败时沿用默认 AUTO_REFUND */
    }
  }

  /**
   * 拉取柜机策略锁。
   * `_fallbackSalesLocked` 保留形参只为不改调用方签名——**不再**用它伪造本地状态：
   * 它来自 metrics 的另一条请求，本身也可能失败，拿它当策略值属于二次猜测。
   */
  async function loadPolicy(_fallbackSalesLocked: boolean) {
    const seq = policyLoadSeq.begin();
    policyLoading.value = true;
    policyLoadFailed.value = false;
    try {
      const loaded = await api.request<DeviceRemoteOpsPolicy>(
        AdminEndpoints.devicePolicy(deps.deviceId),
        'GET'
      );
      if (!policyLoadSeq.isCurrent(seq)) return; // 已被更新的拉取/保存/锁机指令取代
      policy.value = loaded;
    } catch (e) {
      if (!policyLoadSeq.isCurrent(seq)) return;
      // 不兜底、不伪造：宁可不显示开关，也不能让运营在错误基线上改真实锁状态
      policy.value = null;
      policyLoadFailed.value = true;
      ElMessage.error(errorMessage(e, '柜机策略加载失败，请重试后再修改'));
    } finally {
      if (policyLoadSeq.isCurrent(seq)) {
        policyLoading.value = false;
      }
    }
  }

  async function loadRepairTickets() {
    try {
      repairTickets.value = await softFallback(
        api.request<DeviceRepairTicketRow[]>(
          AdminEndpoints.repairTicketsByDevice(deps.deviceId),
          'GET'
        ),
        [],
        '维修工单'
      );
    } finally {
      repairHydrated.value = true;
    }
  }

  function markRepairHydrated() {
    repairHydrated.value = true;
  }

  function repairStatusLabel(status?: string) {
    return displayLabel('repair_ticket_status', status, '未知状态');
  }

  function priorityLabel(priority?: string) {
    return displayLabel('dispute_priority', priority, '暂无');
  }

  async function createRepair() {
    try {
      const { value: title } = await ElMessageBox.prompt('请输入工单标题', '新建维修工单', {
        inputValidator: (v) => !!String(v || '').trim() || '标题必填',
        confirmButtonText: '创建'
      });
      await api.request(AdminEndpoints.repairTickets, 'POST', {
        deviceId: deps.deviceId,
        title: String(title).trim(),
        priority: 'NORMAL'
      });
      ElMessage.success('工单已创建');
      await loadRepairTickets();
    } catch (e: unknown) {
      if (!isUserDismiss(e)) {
        ElMessage.error(errorMessage(e, '创建失败'));
      }
    }
  }

  async function saveRefundPolicy() {
    if (!deps.canEditDevice.value) return;
    refundPolicySaving.value = true;
    try {
      const updated = await api.request<OpenApiAdminDeviceDto>(
        AdminEndpoints.device(deps.deviceId),
        'PATCH',
        { refundPolicy: refundPolicyDraft.value }
      );
      deps.device.value = {
        ...(deps.device.value || { deviceId: deps.deviceId }),
        refundPolicy: updated.refundPolicy ?? null,
        effectiveRefundPolicy: updated.effectiveRefundPolicy
      };
      refundPolicyDraft.value = updated.refundPolicy || 'INHERIT';
      ElMessage.success(
        `已保存：${policyLabel(updated.effectiveRefundPolicy || updated.refundPolicy)}${
          updated.refundPolicy ? '（本柜覆盖）' : '（跟随全局）'
        }`
      );
    } catch (e) {
      ElMessage.error(errorMessage(e, '退款规则保存失败'));
    } finally {
      refundPolicySaving.value = false;
    }
  }

  async function savePolicy() {
    if (!policy.value || !deps.canEditDevice.value) return;
    // 策略从未成功加载过时拒绝保存：此时的 policy 只可能是空值或过期基线
    if (policyLoadFailed.value) {
      ElMessage.warning('柜机策略尚未加载成功，请先重试加载');
      return;
    }
    if (policySaving.value) return; // R2-A9：无在途锁时可并发 PUT，后到覆盖先到
    // 锁机/解锁指令在途时整份 PUT 会把指令刚改的锁态写回去（反之亦然），二者互斥
    if (deps.cmdLoading.value === 'LOCK' || deps.cmdLoading.value === 'UNLOCK') {
      ElMessage.warning('锁机指令处理中，请稍后再修改策略');
      return;
    }
    policySaving.value = true;
    policyLoadSeq.begin(); // 使保存前发出的策略 GET 失效，旧基线不得盖回
    try {
      const saved = await api.request<DeviceRemoteOpsPolicy>(
        AdminEndpoints.devicePolicy(deps.deviceId),
        'PUT',
        policy.value
      );
      policyLoadSeq.begin(); // 保存期间发出的 GET 可能读到保存前状态，同样失效
      policy.value = saved;
      ElMessage.success('策略已更新');
      try {
        await deps.loadDetail();
      } catch {
        // PUT 已成功：刷新失败不能误报「保存失败」，否则运营会重复拨开关
        policyLoading.value = false;
        ElMessage.warning('策略已保存，但页面刷新失败，请手动刷新确认');
      }
    } catch (e) {
      ElMessage.error(errorMessage(e, '策略保存失败'));
      // R2-A9：保存失败必须回滚服务端基线 —— 否则开关停在「看上去已拨」的位置，
      // 之后拨任意一个开关会把这份失败值随整份 PUT 一起写进服务端。
      reloadPolicy();
    } finally {
      policySaving.value = false;
    }
  }

  async function sendCommand(command: string) {
    const labels: Record<string, string> = {
      OPEN_DOOR: '运维远程开门',
      LOCK: '锁机停售',
      UNLOCK: '解锁营业',
      REBOOT: '重启设备'
    };
    // 策略整份 PUT 在途时下发 LOCK/UNLOCK，PUT 后到会把锁态写回指令前状态
    if ((command === 'LOCK' || command === 'UNLOCK') && policySaving.value) {
      ElMessage.warning('策略保存中，请稍后再下发锁机指令');
      return;
    }
    try {
      const hint =
        command === 'OPEN_DOOR'
          ? '确认执行「运维远程开门」？将创建运维会话并占柜（关门后不结算）。补货请用补货调度页的「补货开门」。请填写原因。'
          : `确认执行「${labels[command]}」？请填写原因。`;
      const { value: reason } = await ElMessageBox.prompt(hint, '运维指令', {
        inputValidator: (v) => !!String(v || '').trim() || '必须填写原因',
        confirmButtonText: '确认下发',
        type:
          command === 'REBOOT' || command === 'LOCK' || command === 'OPEN_DOOR'
            ? 'warning'
            : undefined
      });
      deps.cmdLoading.value = command;
      const result = await api.request<{ message?: string; salesLocked?: boolean }>(
        AdminEndpoints.deviceCommands(deps.deviceId),
        'POST',
        { command, reason: reason }
      );
      ElMessage.success(result.message || '指令已下发');
      if (command === 'LOCK' || command === 'UNLOCK') {
        // 与营业锁机开关同一字段（sales_locked）：先失效在途策略 GET 并本地同步，
        // 刷新失败时开关/按钮也不停留在指令前状态。UNLOCK 后端同时清禁售标记。
        policyLoadSeq.begin();
        if (policy.value) {
          policy.value.salesLocked = result.salesLocked ?? command === 'LOCK';
          if (command === 'UNLOCK') {
            policy.value.saleForbidden = false;
          }
        }
      }
      try {
        await deps.loadDetail();
      } catch {
        // 指令已成功：刷新失败不能误报「指令失败」，否则运营会重复下发
        policyLoading.value = false;
        ElMessage.warning('指令已下发，但页面刷新失败，请手动刷新确认');
      }
    } catch (e: unknown) {
      if (!isUserDismiss(e)) {
        ElMessage.error(errorMessage(e, '指令失败'));
      }
    } finally {
      deps.cmdLoading.value = '';
    }
  }

  /** 失败态重试入口（模板按钮用，不带 metrics 兜底值）。 */
  function reloadPolicy() {
    return loadPolicy(false);
  }

  return {
    policy,
    policyLoadFailed,
    policyLoading,
    policySaving,
    reloadPolicy,
    refundPolicyDraft,
    refundPolicySaving,
    globalRefundPolicy,
    effectiveRefundPolicy,
    refundDraftHint,
    refundPriorityHint,
    policyLabel,
    repairTickets,
    repairHydrated,
    syncRefundDraftFromDevice,
    loadGlobalRefundPolicy,
    loadPolicy,
    loadRepairTickets,
    markRepairHydrated,
    repairStatusLabel,
    priorityLabel,
    createRepair,
    saveRefundPolicy,
    savePolicy,
    sendCommand
  };
}
