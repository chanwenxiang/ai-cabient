<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >设备运维<HelpTip
                content="与交易异常分流：离线 / 禁售 / 锁机等设备侧事件；事件 ID 默认升序，可在列表上方切换升降序。默认只查近 14 天事件（可用「时间」拉宽；不选时「共 N 条」不是全量）。"
                aria-label="设备运维查询口径"
            /></span>
          </div>
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive">
      <el-form-item label="类型" class="filter-item-sm">
        <el-select v-model="eventType" clearable filterable placeholder="全部" @change="search">
          <el-option
            v-for="item in eventTypeOptions"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="级别" class="filter-item-sm">
        <el-select v-model="severity" clearable placeholder="全部" @change="search">
          <el-option
            v-for="item in severityOptions"
            :key="item.value"
            :label="item.label"
            :value="item.value"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="设备" class="filter-item-grow">
        <el-select
          v-model="deviceFilter"
          clearable
          filterable
          placeholder="筛选设备"
          @change="search"
        >
          <el-option
            v-for="d in deviceOptions"
            :key="d.deviceId"
            :label="`${d.deviceName || d.deviceId}（${d.deviceId}）`"
            :value="d.deviceId"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="时间" class="filter-item-range">
        <el-date-picker
          v-model="dateRange"
          type="daterange"
          value-format="x"
          unlink-panels
          range-separator="至"
          start-placeholder="起"
          end-placeholder="止"
          @change="search"
        />
      </el-form-item>
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="事件 ID / 设备编号或名称 / 标题 / 详情…"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="eventId"
          selectable
          :empty-text="
            keyword.trim()
              ? `未找到与「${keyword.trim()}」相关的运维事件，可清空关键词查看全部`
              : '暂无运维事件'
          "
          sort-field-label="事件ID"
          :csv="csvOptions"
        >
          <el-table-column
            prop="eventId"
            label="事件ID"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-id">{{ row.eventId }}</span>
            </template>
          </el-table-column>
          <el-table-column
            prop="eventType"
            label="类型"
            width="120"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ eventTypeLabel(row.eventType) }}</template>
          </el-table-column>
          <el-table-column
            label="级别"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag
                :type="
                  row.severity === 'CRITICAL' || row.severity === 'HIGH'
                    ? 'danger'
                    : row.severity === 'WARN'
                      ? 'warning'
                      : 'info'
                "
                size="small"
              >
                {{ severityLabel(row.severity) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="设备名称"
            min-width="140"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              <el-button
                v-if="row.deviceId"
                link
                type="primary"
                @click="goPath(`/devices/${encodeURIComponent(row.deviceId)}`)"
              >
                {{ row.deviceName || row.deviceId }}
              </el-button>
              <span v-else>{{ row.deviceName || '无' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            prop="deviceId"
            label="设备编号"
            min-width="120"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          />
          <el-table-column
            label="标题"
            min-width="140"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">{{ row.title || '暂无' }}</template>
          </el-table-column>
          <el-table-column
            prop="detail"
            label="详情"
            min-width="200"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">{{ formatEventDetail(row.detail) }}</template>
          </el-table-column>
          <el-table-column
            label="账龄"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ eventAge(row.createdAt) }}</template>
          </el-table-column>
          <el-table-column
            label="时间"
            width="170"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ formatDateTime(row.createdAt) }}</template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudCsvOptions } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useDeviceOptions } from '@/composables/useDeviceOptions';
import { useNavAccess } from '@/composables/useNavAccess';
import { useDictOptions } from '@/composables/useDictOptions';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import { displayLabel } from '@aicabinet/shared-dict';

const { deviceOptions, loadDeviceOptions } = useDeviceOptions();
const { goPath } = useNavAccess();

interface OpsEvent {
  eventId: number;
  deviceId: string;
  deviceName?: string;
  eventType: string;
  severity?: string;
  title?: string;
  detail?: string;
  createdAt?: string;
}

const route = useRoute();
const eventType = ref('');
const severity = ref('');
// 深链定位：deviceId 落设备筛选、keyword 落关键词（跳当前记录，不打开全部）
const deviceFilter = ref(typeof route.query.deviceId === 'string' ? route.query.deviceId : '');
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
/** MA-010：可选时间范围；留空＝后端默认近 14 天 */
const dateRange = ref<[number, number] | null>(null);

const eventTypeOptions = useDictOptions('device_ops_event');
const riskSeverityDict = useDictOptions('risk_severity');
const severityOptions = computed(() =>
  riskSeverityDict.value.filter((o) => ['INFO', 'WARN', 'CRITICAL', 'HIGH'].includes(o.value))
);

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建。
// 首查依赖 loadDeviceOptions（设备筛选项）先就绪，故 autoLoad:false，onMounted 显式首查。
const crud = useCrudTable<OpsEvent>({
  rowKey: (r) => r.eventId,
  pageSize: 50,
  autoLoad: false,
  errorMessage: '加载失败，请重试',
  fetchPage: async (params) => {
    const q = new URLSearchParams({
      page: String(params.page), // 0 起（useCrudTable 已换算）
      size: String(params.size),
      sortDir: params.sortDir ?? 'asc'
    });
    if (eventType.value) q.set('eventType', eventType.value);
    if (severity.value) q.set('severity', severity.value);
    if (deviceFilter.value) q.set('deviceId', deviceFilter.value);
    if (keyword.value.trim()) q.set('q', keyword.value.trim());
    if (dateRange.value?.length === 2) {
      const [fromMs, toMs] = dateRange.value;
      if (Number.isFinite(fromMs)) q.set('from', new Date(fromMs).toISOString());
      if (Number.isFinite(toMs)) {
        // 右端取当天 23:59:59.999，避免选同一天时把当天事件漏掉
        const end = new Date(toMs);
        end.setHours(23, 59, 59, 999);
        q.set('to', end.toISOString());
      }
    }
    const data = await api.request<{ items: OpsEvent[]; total?: number }>(
      AdminEndpoints.deviceOpsEventsList(q),
      'GET'
    );
    const items = data.items || [];
    // MA-011：关键词已进 SQL（后端 <q>），不再对当前页过滤，total 直接用服务端值。
    // total 缺失/非有限时不得拿本页条数冒充总数（分页器会撒谎），按加载失败呈现。
    if (data.total == null || !Number.isFinite(Number(data.total))) {
      throw new Error('运维事件总数缺失，请重试');
    }
    return { items, total: Number(data.total) };
  },
  // 后端固定按 eventId 排序、仅接收方向（默认升序）；方向由壳内「升/降序」按钮驱动重查
  sort: { prop: 'eventId', mode: 'server', defaultDir: 'asc' }
});

// 导出移入 CrudTable 内建工具条；勾选行时仅导出选中（原 pickSelected 语义）
const csvOptions: CrudCsvOptions = {
  filePrefix: '设备运维事件',
  exportPerm: 'ops:device-ops:export',
  headers: ['事件ID', '类型', '级别', '设备名称', '设备编号', '标题', '详情', '时间'],
  toRows: (rows) =>
    rows.map((row) => [
      row.eventId,
      eventTypeLabel(row.eventType),
      severityLabel(row.severity),
      row.deviceName || '无',
      row.deviceId || '',
      row.title || '',
      formatEventDetail(row.detail),
      formatDateTime(row.createdAt)
    ])
};

function eventTypeLabel(t?: string) {
  return displayLabel('device_ops_event', t, '未知');
}
function severityLabel(s?: string) {
  return displayLabel('risk_severity', s, '未知');
}

/** OBS-023：详情里的 onlineStatus=OFFLINE / lifecycle=DEPLOYED 等键值中文化 */
function formatEventDetail(detail?: string) {
  if (!detail) return '暂无';
  if (!detail.includes('=')) return detail;
  const keyLabels: Record<string, string> = {
    onlineStatus: '在线状态',
    lifecycle: '生命周期',
    lifecycleStatus: '生命周期',
    salesLocked: '锁机'
  };
  return detail
    .split(/[,;]+/)
    .map((part) => part.trim())
    .filter(Boolean)
    .map((part) => {
      const i = part.indexOf('=');
      if (i <= 0) return part;
      const key = part.slice(0, i).trim();
      const val = part.slice(i + 1).trim();
      const keyLabel = keyLabels[key] || key;
      let valLabel = val;
      if (key === 'onlineStatus') valLabel = displayLabel('online_status', val, '未知');
      else if (key === 'lifecycle' || key === 'lifecycleStatus')
        valLabel = displayLabel('device_lifecycle', val, '未知');
      else if (key === 'salesLocked') {
        if (val === 'true' || val === 't' || val === '1') valLabel = '是';
        else if (val === 'false' || val === 'f' || val === '0') valLabel = '否';
        else valLabel = val;
      }
      return `${keyLabel}：${valLabel}`;
    })
    .join('；');
}

function eventAge(createdAt?: string) {
  if (!createdAt) return '暂无';
  const ms = Date.now() - new Date(createdAt).getTime();
  if (!Number.isFinite(ms) || ms < 0) return '暂无';
  const m = Math.floor(ms / 60000);
  if (m < 60) return `${Math.max(0, m)} 分前`;
  const h = Math.floor(m / 60);
  if (h < 48) return `${h} 小时前`;
  return `${Math.floor(h / 24)} 天前`;
}

function search() {
  void crud.search();
}

function reset() {
  eventType.value = '';
  severity.value = '';
  deviceFilter.value = '';
  keyword.value = '';
  dateRange.value = null;
  void crud.search();
}

watch(
  () => [route.query.deviceId, route.query.keyword] as const,
  ([deviceId, kw]) => {
    deviceFilter.value = typeof deviceId === 'string' ? deviceId : '';
    keyword.value = typeof kw === 'string' ? kw : '';
    void crud.search();
  }
);

onMounted(async () => {
  await loadDeviceOptions();
  await crud.load();
});
</script>

<style scoped>
.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.page-card-head__title {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}
.title {
  font-weight: 600;
  font-size: var(--admin-font-size-title);
}
.hint {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.cell-id {
  font-variant-numeric: tabular-nums;
}
.link-cell {
  appearance: none;
  border: 0;
  padding: 0;
  background: transparent;
  color: var(--el-color-primary);
  cursor: pointer;
  font: inherit;
  text-align: left;
}
.link-cell:hover {
  text-decoration: underline;
}
</style>
