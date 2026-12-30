<template>
  <view class="page">
    <app-nav-bar title="维修申请" home-url="/pages/home/home" />
    <view class="page-body">
      <template v-if="authorized">
        <!-- 提交表单：无 merchant:repair:request 时整区不渲染，只说明原因，不让用户填完才报错 -->
        <view v-if="canRequest" class="card">
          <picker :range="deviceLabels" :value="deviceIndex" @change="onDevicePick">
            <view class="pick-row">
              <text class="label label--inline">目标柜机</text>
              <view class="pick-val">
                <text class="pick-name">{{ deviceLabels[deviceIndex] || '暂无可选柜机' }}</text>
                <view class="app-icon app-icon--chevron is-down" aria-hidden="true" />
              </view>
            </view>
          </picker>
          <text v-if="preferredId && selectedDeviceId === preferredId" class="hint"
            >当前为常驻柜</text
          >
          <text v-if="!visibleDevices.length" class="hint hint--warn"
            >当前组织下暂无可选柜机，请切换组织后再提交</text
          >
          <picker :range="faultLabels" :value="faultIndex" @change="onFaultPick">
            <view class="pick-row pick-row--gap">
              <text class="label label--inline">故障类型</text>
              <view class="pick-val">
                <text class="pick-name">{{ faultLabels[faultIndex] || '请选择' }}</text>
                <view class="app-icon app-icon--chevron is-down" aria-hidden="true" />
              </view>
            </view>
          </picker>
          <picker :range="priorityLabels" :value="priorityIndex" @change="onPriorityPick">
            <view class="pick-row pick-row--gap">
              <text class="label label--inline">优先级</text>
              <view class="pick-val">
                <text class="pick-name">{{ priorityLabels[priorityIndex] || '请选择' }}</text>
                <view class="app-icon app-icon--chevron is-down" aria-hidden="true" />
              </view>
            </view>
          </picker>
          <text class="label label--gap">故障标题</text>
          <input
            v-model="title"
            class="input"
            placeholder="如：门锁打不开，扫码无反应"
            :maxlength="REPAIR_TITLE_MAX_LENGTH"
          />
          <text class="label label--gap">备注（可选）</text>
          <input
            v-model="remark"
            class="input"
            placeholder="如：已重启仍无效，柜内有临期商品"
            :maxlength="REPAIR_REMARK_MAX_LENGTH"
          />
          <app-button
            class="submit-btn"
            :disabled="submitting || !canSubmit"
            :loading="submitting"
            :label="submitting ? '提交中…' : '提交维修申请'"
            @click="submit"
          />
          <text class="submit-hint">提交后平台派单处理，进度在下方列表查看</text>
        </view>
        <view v-else class="card">
          <text class="no-perm">当前账号无维修申请提交权限，可在下方查看维修工单进度</text>
        </view>

        <text class="section-title">维修工单</text>
        <view class="tabs-pill">
          <text
            v-for="tab in statusTabs"
            :key="tab.key || 'ALL'"
            role="button"
            class="filter-chip status-chip"
            :class="{ active: activeStatus === tab.key }"
            @click="switchStatus(tab.key)"
            >{{ tab.label }}</text
          >
        </view>
      </template>

      <list-skeleton v-if="loading && !list.length" :rows="3" label="维修工单" />
      <error-state v-else-if="error && !list.length" :title="error" @retry="load" />
      <empty-state
        v-else-if="!list.length"
        icon="/static/menu/cabinet.png"
        :title="`暂无${activeStatusLabel}维修工单`"
        hint="维修工单的处理进度会显示在这里"
      />
      <view v-else class="wx-cells">
        <!-- 有旧数据时刷新失败不静默：error-state 被 !list.length 挡掉，给非阻塞提示 -->
        <view v-if="error" class="refresh-warn">刷新失败，当前显示的是上次数据</view>
        <view v-for="item in list" :key="item.ticketId" class="wx-cell">
          <view class="card-head">
            <text class="card-title">{{ item.title || '维修申请' }}</text>
            <text class="status-chip-label">{{ statusText(item.status) }}</text>
          </view>
          <text class="meta-line">
            {{ item.deviceName || item.deviceId || '无柜机' }} ·
            {{ displayLabel('repair_fault_type', item.faultType, '未知故障') }} · 优先级
            {{ displayLabel('dispute_priority', item.priority, '未知') }}
          </text>
          <text class="meta-line">
            处理人 {{ item.assignee || '待平台派单' }} · {{ formatTime(item.createdAt) }}
          </text>
          <text v-if="item.remark" class="remark-line">备注：{{ item.remark }}</text>
          <!-- 取消限创建人/商户管理员：无权时明示，不显示按钮让队友点完吃 403 -->
          <text v-if="showRepairCancelHint(item, canRequest)" class="meta-line">
            仅创建人或商户管理员可取消该申请
          </text>
          <view v-if="canCancelRepair(item, canRequest)" class="card-foot">
            <app-button
              size="sm"
              shape="pill"
              variant="outline"
              :block="false"
              :loading="cancellingId === item.ticketId"
              :disabled="Boolean(cancellingId)"
              :label="cancellingId === item.ticketId ? '取消中…' : '取消申请'"
              @click="cancelRepair(item)"
            />
          </view>
        </view>
        <view v-if="hasMore" class="load-more" role="button" @click="loadMore">
          {{ loadingMore ? UI_COPY.loading : `加载更多（已显示 ${list.length}/${listTotal}）` }}
        </view>
        <text v-else-if="listTruncated" class="trunc-hint"
          >共 {{ listTotal }} 条，已加载 {{ list.length }} 条</text
        >
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { showError, showSuccess, showConfirm, showLongError } from '@/utils/notify';
import { onLoad, onPullDownRefresh } from '@dcloudio/uni-app';
import { displayLabel, dictOptions } from '@aicabinet/shared-dict';
import { formatDateTimeShort } from '@aicabinet/shared-uni/format';
import { isRetriableMpTransportError } from '@aicabinet/shared-uni/request';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import {
  hasPerm,
  merchantApi,
  isMerchantLoggedIn,
  type MerchantRepairTicket
} from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import { getPreferredDeviceId } from '@/utils/preferred-device';
import { getOrgFilter, reconcileOrgFilter } from '@/utils/org-filter';
import type { MerchantDeviceInfo } from '@aicabinet/shared-types';
import {
  REPAIR_PAGE_SIZE,
  REPAIR_REMARK_MAX_LENGTH,
  REPAIR_TITLE_MAX_LENGTH,
  REPAIR_TITLE_MIN_LENGTH,
  appendRepairPageItems,
  applyRepairFirstPage,
  buildRepairCreateBody,
  canCancelRepair,
  classifyRepairDeepLinkDevice,
  filterRepairDevicesByOrg,
  pickRepairDeviceIndex,
  showRepairCancelHint
} from '@/utils/repair-requests';
import { clearPendingSubmitAttempt, resolvePendingSubmitKey } from '@/utils/pending-idempotency';

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const canView = computed(() => hasPerm(me.value, 'merchant:repair:view'));
const canRequest = computed(() => hasPerm(me.value, 'merchant:repair:request'));
/** 服务端 me 确认且有查看权限后才渲染表单/筛选，避免弱网或无权限时先闪表单。 */
const authorized = ref(false);

// ---- 柜机与组织范围 ----
const orgId = ref(getOrgFilter());
const devicesAll = ref<MerchantDeviceInfo[]>([]);
const visibleDevices = computed(() => filterRepairDevicesByOrg(devicesAll.value, orgId.value));
const deviceIndex = ref(0);
const preferredId = ref(getPreferredDeviceId());
const selectedDeviceId = computed(() => visibleDevices.value[deviceIndex.value]?.deviceId || '');
const deviceLabels = computed(() =>
  visibleDevices.value.map((d) => {
    const name = d.deviceName || d.deviceId || '未命名柜机';
    return preferredId.value && d.deviceId === preferredId.value ? `${name}（常驻）` : name;
  })
);
const deepLinkDeviceId = ref('');
const manualDeviceId = ref('');
let deepLinkWarned = false;

// ---- 表单 ----
const faultOptions = computed(() => dictOptions('repair_fault_type'));
const priorityOptions = computed(() => dictOptions('dispute_priority'));
const faultLabels = computed(() => faultOptions.value.map((o) => o.label));
const priorityLabels = computed(() => priorityOptions.value.map((o) => o.label));
// 低危：默认值从字典派生（优先 OTHER/NORMAL，字典改版后回落首项），
// 不得 picker 显示首项、提交却带字典外旧默认值
const faultType = ref(
  faultOptions.value.find((o) => o.value === 'OTHER')?.value || faultOptions.value[0]?.value || ''
);
const priority = ref(
  priorityOptions.value.find((o) => o.value === 'NORMAL')?.value ||
    priorityOptions.value[0]?.value ||
    ''
);
const faultIndex = computed(() =>
  Math.max(
    0,
    faultOptions.value.findIndex((o) => o.value === faultType.value)
  )
);
const priorityIndex = computed(() =>
  Math.max(
    0,
    priorityOptions.value.findIndex((o) => o.value === priority.value)
  )
);
const title = ref('');
const remark = ref('');
const submitting = ref(false);
/** 提交全程门闩：submitting 只在真正发请求时置位，防双击双提。 */
let submitInFlight = false;
const canSubmit = computed(
  () =>
    canRequest.value &&
    Boolean(selectedDeviceId.value) &&
    title.value.trim().length >= REPAIR_TITLE_MIN_LENGTH
);

// ---- 工单列表 ----
const statusTabs = computed(() => [
  { key: '', label: '全部' },
  ...dictOptions('repair_ticket_status').map((o) => ({ key: o.value, label: o.label }))
]);
const activeStatus = ref('');
const activeStatusLabel = computed(
  () => statusTabs.value.find((t) => t.key === activeStatus.value && t.key)?.label || ''
);
const loading = ref(true);
const loadingMore = ref(false);
const error = ref('');
const list = ref<MerchantRepairTicket[]>([]);
const listTotal = ref(0);
const pageIndex = ref(0);
const hasMore = ref(false);
let loadSeq = 0;
const cancellingId = ref<string | number>('');
const listTruncated = computed(
  () => listTotal.value > 0 && list.value.length > 0 && listTotal.value > list.value.length
);

onLoad((opts) => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  if (typeof opts?.deviceId === 'string') {
    try {
      deepLinkDeviceId.value = decodeURIComponent(opts.deviceId);
    } catch {
      deepLinkDeviceId.value = opts.deviceId;
    }
  }
  void load();
});

// 下拉刷新只重拉权限/柜机/列表，不清空已填表单（title/remark/faultType/priority 不动）
onPullDownRefresh(() => {
  void load().finally(() => uni.stopPullDownRefresh());
});

async function load() {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  const seq = ++loadSeq;
  // 复位 loadingMore：loadMore 在途时刷新/切筛选触发 load，迟到响应不得把分页锁死
  loadingMore.value = false;
  if (!list.value.length) loading.value = true;
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return;
    seedMerchantMeDisplayCache(me);
  }
  if (seq !== loadSeq) return;
  // 弱网不可知 ≠ 无权限：提示重试并停留，绝不报无权限/踢回首页；已有数据与表单保留
  if (!meFromServer.value) {
    loading.value = false;
    error.value = '网络异常，暂时无法确认权限，请重试';
    return;
  }
  orgId.value = reconcileOrgFilter((me.value?.merchants || []).map((m) => m.merchantId));
  if (!canView.value) {
    loading.value = false;
    showError('无维修申请查看权限');
    uni.navigateBack({ fail: () => uni.switchTab({ url: '/pages/home/home' }) });
    return;
  }
  authorized.value = true;
  preferredId.value = getPreferredDeviceId();
  try {
    devicesAll.value = (await merchantApi.devices()) || [];
  } catch (e) {
    // 加载失败保留旧柜机列表，不清空选择
    showLongError(e, '柜机加载失败');
  }
  if (seq !== loadSeq) return;
  const visible = visibleDevices.value;
  const deepClass = classifyRepairDeepLinkDevice(devicesAll.value, visible, deepLinkDeviceId.value);
  // 深链柜不在可选范围必须明示再回落默认柜，不能静默对错柜填单；两种原因文案分开
  if (!deepLinkWarned && devicesAll.value.length && deepClass !== 'none' && deepClass !== 'ok') {
    deepLinkWarned = true;
    showError(
      deepClass === 'outside-org'
        ? '指定柜机不在当前组织，已切换到当前组织的其他柜机，请确认后再提交'
        : '指定柜机不在当前柜机列表，已切换到其他柜机，请确认后再提交'
    );
  }
  deviceIndex.value = pickRepairDeviceIndex(visible, {
    deepLinkDeviceId: deepClass === 'ok' ? deepLinkDeviceId.value : '',
    manualDeviceId: manualDeviceId.value,
    preferredDeviceId: preferredId.value
  });
  const picked = visible[deviceIndex.value]?.deviceId;
  if (picked) manualDeviceId.value = picked;
  await fetchList(seq);
}

async function fetchList(seq: number) {
  try {
    // 组织范围传后端收窄（merchantId），分页 total 才与列表同口径，不前端过滤分页结果
    const res = await merchantApi.repairRequests(
      activeStatus.value || undefined,
      orgId.value || undefined,
      0,
      REPAIR_PAGE_SIZE
    );
    if (seq !== loadSeq) return;
    const next = applyRepairFirstPage(res);
    list.value = next.list;
    listTotal.value = next.total;
    pageIndex.value = next.pageIndex;
    hasMore.value = next.hasMore;
    error.value = '';
  } catch (e) {
    if (seq !== loadSeq) return;
    // 保留旧列表（有旧数据走非阻塞警告条，无旧数据走 error-state 重试）
    error.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

function switchStatus(key: string) {
  if (key === activeStatus.value) return;
  activeStatus.value = key;
  // 切筛选先作废旧列表，避免旧状态的行顶着新筛选标题显示
  list.value = [];
  listTotal.value = 0;
  pageIndex.value = 0;
  hasMore.value = false;
  const seq = ++loadSeq;
  loadingMore.value = false;
  loading.value = true;
  error.value = '';
  void fetchList(seq);
}

async function loadMore() {
  if (!hasMore.value || loadingMore.value || loading.value) return;
  const seq = ++loadSeq;
  loadingMore.value = true;
  try {
    const nextPage = pageIndex.value + 1;
    const res = await merchantApi.repairRequests(
      activeStatus.value || undefined,
      orgId.value || undefined,
      nextPage,
      REPAIR_PAGE_SIZE
    );
    if (seq !== loadSeq) return;
    const page = appendRepairPageItems({
      list: list.value,
      pageIndex: nextPage,
      res,
      pageSize: REPAIR_PAGE_SIZE,
      previousTotal: listTotal.value
    });
    list.value = page.list;
    listTotal.value = page.total;
    pageIndex.value = page.pageIndex;
    hasMore.value = page.hasMore;
  } catch (e) {
    if (seq !== loadSeq) return;
    showLongError(e, '加载失败');
  } finally {
    if (seq === loadSeq) loadingMore.value = false;
  }
}

function onDevicePick(e: { detail: { value: string } }) {
  deviceIndex.value = Number(e.detail.value) || 0;
  manualDeviceId.value = selectedDeviceId.value;
}

function onFaultPick(e: { detail: { value: string } }) {
  const option = faultOptions.value[Number(e.detail.value) || 0];
  if (option) faultType.value = option.value;
}

function onPriorityPick(e: { detail: { value: string } }) {
  const option = priorityOptions.value[Number(e.detail.value) || 0];
  if (option) priority.value = option.value;
}

async function submit() {
  if (submitInFlight) return;
  submitInFlight = true;
  try {
    await submitOnce();
  } finally {
    submitInFlight = false;
  }
}

async function submitOnce() {
  if (submitting.value) return;
  if (!canRequest.value) {
    showError('当前账号无维修申请提交权限');
    return;
  }
  // 捕获表单快照：提交期间改柜/改字不影响本次请求，成功后也只清未被改动的字段
  const snapshot = {
    deviceId: selectedDeviceId.value,
    title: title.value,
    faultType: faultType.value,
    priority: priority.value,
    remark: remark.value
  };
  const body = buildRepairCreateBody(snapshot);
  if (!body) {
    showError(snapshot.deviceId ? '故障标题至少填写 2 个字' : '请选择目标柜机');
    return;
  }
  if (
    !faultOptions.value.some((o) => o.value === body.faultType) ||
    !priorityOptions.value.some((o) => o.value === body.priority)
  ) {
    showError('故障类型或优先级选项已更新，请重新选择');
    return;
  }
  // V672 后端幂等键：键+指纹落盘，传输未知/杀进程后同指纹重试复用同键
  // 走后端回放原单；成功/业务拒绝清键。落盘失败 fail-closed 不提交。
  const fingerprint = JSON.stringify(body);
  const pendingKey =
    'merchant_pending_repair:' + String(uni.getStorageSync('merchant_user_id') || '');
  const idempotencyKey = resolvePendingSubmitKey(pendingKey, fingerprint, 'repair');
  if (!idempotencyKey) {
    showError('本地保存失败，无法安全提交维修申请，请清理存储空间后重试');
    return;
  }
  body.idempotencyKey = idempotencyKey;
  submitting.value = true;
  try {
    await merchantApi.createRepairRequest(body);
    clearPendingSubmitAttempt(pendingKey, idempotencyKey);
    showSuccess('已提交维修申请');
    if (title.value === snapshot.title) title.value = '';
    if (remark.value === snapshot.remark) remark.value = '';
    await refreshListShowingNewTicket();
  } catch (e) {
    const status = (e as { status?: number })?.status;
    if (status === 409) {
      // 后端同柜同标题去重：刷新列表，命中同柜同标题在途单即识别为已建单
      await refreshListShowingNewTicket();
      const existing = list.value.find(
        (t) =>
          String(t.deviceId || '') === body.deviceId &&
          String(t.title || '').trim() === body.title &&
          ['OPEN', 'IN_PROGRESS'].includes(String(t.status || '').toUpperCase())
      );
      clearPendingSubmitAttempt(pendingKey, idempotencyKey);
      if (existing) {
        showSuccess('该维修申请已存在，已在下方列表定位');
        if (title.value === snapshot.title) title.value = '';
        if (remark.value === snapshot.remark) remark.value = '';
      } else {
        showLongError(e, '提交失败');
      }
    } else if (isRetriableMpTransportError(e)) {
      // 传输类错误结果未知（服务端可能已建单）：保留键，同内容重试走后端回放
      showLongError('提交结果未知，请勿改内容直接重试，系统会核对原单', '提交失败');
      await refreshListShowingNewTicket();
    } else {
      clearPendingSubmitAttempt(pendingKey, idempotencyKey);
      showLongError(e, '提交失败');
    }
  } finally {
    submitting.value = false;
  }
}

/** 新工单是 OPEN：当前筛选看不到它时先切回「全部」，再刷新列表核对。 */
async function refreshListShowingNewTicket() {
  if (activeStatus.value && activeStatus.value !== 'OPEN') {
    activeStatus.value = '';
    list.value = [];
    listTotal.value = 0;
    hasMore.value = false;
    loading.value = true;
  }
  const seq = ++loadSeq;
  loadingMore.value = false;
  await fetchList(seq);
}

async function cancelRepair(item: MerchantRepairTicket) {
  if (cancellingId.value || !canCancelRepair(item, canRequest.value)) return;
  // 先捕获并锁定工单再弹确认，确认期间不得串到另一单
  const ticketId = item.ticketId;
  cancellingId.value = ticketId;
  try {
    const ok = await showConfirm({
      title: '取消维修申请',
      content: `确认取消「${item.title || '维修申请'}」？取消后平台将不再处理该工单。`
    });
    if (!ok) return;
    await merchantApi.cancelRepairRequest(String(ticketId), '商户取消维修申请');
    showSuccess('已取消维修申请');
    const seq = ++loadSeq;
    loadingMore.value = false;
    await fetchList(seq);
  } catch (e) {
    showLongError(e, '取消失败');
  } finally {
    if (cancellingId.value === ticketId) cancellingId.value = '';
  }
}

function statusText(status?: string | null) {
  return displayLabel('repair_ticket_status', status, '未知状态');
}

function formatTime(t?: string | null) {
  return formatDateTimeShort(t || undefined, '暂无');
}
</script>

<style scoped src="./repair-requests.page.css"></style>
