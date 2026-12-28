<template>
  <!-- 第六轮收口：P0 离线/停售告警确认入口（待办页顶部）。无未确认告警时不占位；
       加载失败/无权限明示，不把失败落成「无告警」假空态。确认后停补报与短信兜底。 -->
  <view v-if="error && !unacked.length" class="incident-card incident-error" role="alert">
    <text class="incident-title">离线/停售告警状态未知</text>
    <text class="incident-meta">{{ error }}</text>
    <text class="incident-retry" role="button" aria-label="重试加载告警" @click="refresh"
      >重试</text
    >
  </view>
  <view v-else-if="unacked.length" class="incident-card" role="alert">
    <text class="incident-title">待确认告警 {{ unacked.length }} 条</text>
    <text v-if="error" class="incident-meta">刷新失败，当前显示上次告警</text>
    <text class="incident-meta">确认后停止补报与短信兜底；柜机恢复前告警仍保留在台账。</text>
    <view v-for="a in unacked" :key="incidentKey(a)" class="incident-row">
      <view class="incident-main">
        <text class="incident-name">{{ a.title || incidentAlertTypeLabel(a.alertType) }}</text>
        <text class="incident-meta">
          {{ incidentAlertTypeLabel(a.alertType) }} · {{ deviceLabel(a.deviceId) }} ·
          {{ incidentStatusLabel(a.status) }}
        </text>
        <text v-if="a.detail" class="incident-meta">{{ merchantSafeTodoText(a.detail) }}</text>
        <text v-if="a.firstSeenAt" class="incident-meta"
          >首次发现 {{ formatDateTimeShort(a.firstSeenAt) }}</text
        >
      </view>
      <app-button
        class="incident-ack"
        size="sm"
        :block="false"
        :label="ackingKey === incidentKey(a) ? '确认中…' : '确认已知晓'"
        :disabled="!!ackingKey"
        @click.stop="ack(a)"
      />
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { formatDateTimeShort } from '@aicabinet/shared-uni/format';
import {
  hasPerm,
  isMerchantLoggedIn,
  merchantApi,
  type MerchantIncidentAlert
} from '@/utils/merchant-api';
import { useMerchantMe } from '@/composables/useMerchantMe';
import {
  incidentAlertTypeLabel,
  incidentKey,
  incidentStatusLabel,
  unackedIncidents
} from '@/utils/incident-alerts';
import { showError, showLongError, showSuccess } from '@/utils/notify';
import { merchantSafeTodoText } from '@/utils/todo-list';

const { me, meFromServer } = useMerchantMe();
const rows = ref<MerchantIncidentAlert[]>([]);
/** 柜名映射：告警行只有 deviceId，柜名经设备列表配对（与待办页同口径）；映射不到明示编号 */
const deviceNames = ref<Record<string, string>>({});
function deviceLabel(deviceId?: string) {
  if (!deviceId) return '柜机未知';
  const name = deviceNames.value[deviceId];
  return name ? `柜机 ${name}` : `柜机编号 ${deviceId}`;
}
const error = ref('');
const ackingKey = ref('');
let loadSeq = 0;
const unacked = computed(() => unackedIncidents(rows.value));

async function refresh() {
  if (!isMerchantLoggedIn()) return;
  const seq = ++loadSeq;
  // 权限已由服务端确认且明确无 merchant:alerts:view：明示，不发注定 403 的请求冒充无告警
  if (meFromServer.value && me.value && !hasPerm(me.value, 'merchant:alerts:view')) {
    rows.value = [];
    error.value = '无告警查看权限（merchant:alerts:view），无法确认离线/停售告警，请联系管理员开通';
    return;
  }
  try {
    const [list, deviceRows] = await Promise.all([
      merchantApi.incidentAlerts(),
      // 柜名映射失败不拖垮告警列表：回退为「柜机编号」展示
      merchantApi.devices().catch(() => [])
    ]);
    if (seq !== loadSeq) return;
    const nameMap: Record<string, string> = {};
    for (const d of deviceRows || []) {
      if (d.deviceId && d.deviceName) nameMap[d.deviceId] = d.deviceName;
    }
    deviceNames.value = nameMap;
    rows.value = list || [];
    error.value = '';
  } catch (e) {
    if (seq !== loadSeq) return;
    // 失败保留旧列表并明示；无旧数据时错误卡占位，不假装无告警
    error.value = `告警列表加载失败：${e instanceof Error ? e.message : '网络异常'}，请重试`;
  }
}

async function ack(a: MerchantIncidentAlert) {
  const key = incidentKey(a);
  if (ackingKey.value) return;
  ackingKey.value = key;
  try {
    const res = await merchantApi.ackIncidentAlert(a.deviceId, a.alertType);
    if (res?.acked) {
      showSuccess('已确认，停止补报与短信提醒');
    } else {
      // acked=false：可能已恢复结案或已被他人确认，明示并以刷新结果为准
      showError('该告警可能已恢复或已被确认，正在刷新');
    }
    await refresh();
  } catch (e) {
    showLongError(e, '确认失败，请重试');
  } finally {
    ackingKey.value = '';
  }
}

onMounted(() => void refresh());
defineExpose({ refresh });
</script>

<style scoped>
.incident-card {
  margin: var(--gap-sm) var(--page-gutter) 0;
  padding: var(--gap-sm) var(--gap-lg);
  box-sizing: border-box;
  border-radius: var(--radius-card);
  background: var(--warning-soft);
  border: 1rpx solid var(--warning);
}
.incident-error {
  background: var(--card-bg);
  border-color: var(--color-danger);
}
.incident-title {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 700;
  color: var(--color-danger);
}
.incident-meta {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  line-height: 1.5;
  color: var(--text-muted);
  word-break: break-word;
}
.incident-retry {
  display: inline-block;
  min-width: 88rpx;
  min-height: 88rpx;
  text-align: center;
  line-height: 88rpx;
  margin-top: var(--gap-xs);
  padding: var(--gap-xs) 20rpx;
  font-size: var(--font-size-sm);
  font-weight: 600;
  color: var(--brand);
}
.incident-row {
  display: flex;
  align-items: flex-start;
  gap: var(--gap-sm);
  padding: var(--gap-sm) 0;
  border-top: 1rpx solid var(--color-border-subtle);
}
.incident-row:first-of-type {
  border-top: none;
}
.incident-main {
  flex: 1;
  min-width: 0;
}
.incident-name {
  display: block;
  font-size: var(--font-size-body);
  font-weight: 600;
  word-break: break-word;
}
.incident-ack {
  min-width: 88rpx;
  min-height: 88rpx;
  flex-shrink: 0;
}
</style>
