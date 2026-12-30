<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >开门记录<HelpTip
                :content="`按设备 / 会话状态筛选；活跃态超过 ${STALE_MINUTES} 分钟高亮滞留，便于日间跟进。导出两种口径：未勾选=服务端按当前筛选导出（表头为字段名），勾选行=前端导出（中文表头）。`"
                aria-label="开门记录与导出口径"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-hasPermi="['ops:session:export']" @click="onExport">{{
            crud.exportButtonLabel
          }}</el-button>
        </div>
      </div>
    </template>

    <el-tabs v-model="statusTab" class="status-tabs" @tab-change="onStatusTab">
      <el-tab-pane label="全部" name="ALL" />
      <el-tab-pane v-for="o in stateOptions" :key="o.value" :label="o.label" :name="o.value" />
    </el-tabs>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          data-testid="session-keyword"
          placeholder="会话 / 设备 / 订单 / 用户ID…"
          @keyup.enter="search"
        />
      </el-form-item>
      <el-form-item label="类型" class="filter-item-sm">
        <el-select v-model="kindFilter" clearable placeholder="全部" @change="search">
          <el-option label="消费" value="CONSUMER" />
          <el-option label="补货" value="RESTOCK" />
          <el-option label="运维" value="OPS" />
          <el-option label="盘点" value="STOCKTAKE" />
        </el-select>
      </el-form-item>
      <el-form-item label="时间" class="filter-item-range">
        <el-date-picker
          v-model="createdRange"
          type="datetimerange"
          value-format="x"
          :default-time="DEFAULT_DATETIME_RANGE_TIME"
          start-placeholder="起"
          end-placeholder="止"
          @change="search"
        />
      </el-form-item>
      <el-form-item>
        <el-checkbox v-model="stuckOnly" @change="onStuckToggle">仅滞留</el-checkbox>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <el-alert
      v-if="crud.hydrated && (stuckOnly ? crud.total > 0 : pageStuckCount > 0)"
      type="warning"
      :closable="false"
      show-icon
      class="sla-banner"
      :title="
        stuckOnly
          ? `当前筛选共 ${crud.total} 条滞留会话（活跃态超过 ${STALE_MINUTES} 分钟）`
          : `本页 ${pageStuckCount} 条可能滞留，可勾选「仅滞留」或从工作台「异常会话」进入`
      "
    />

    <el-alert
      v-if="focusSessionId"
      type="info"
      :closable="false"
      show-icon
      class="sla-banner"
      :title="`定位会话 ${displayBizNo(focusSessionId)}：只显示该条记录`"
    >
      <el-button link type="primary" @click="clearFocusSession">恢复全部</el-button>
    </el-alert>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          auto-refresh
          row-key="sessionId"
          selectable
          manage-table="shopping_session"
          :actions="rowActions"
          :action-width="220"
          actions-testid="session"
          :empty-text="stuckOnly ? `当前无超过 ${STALE_MINUTES} 分钟的滞留会话` : '暂无开门记录'"
          :row-class-name="rowClassName"
          @action="onAction"
        >
          <el-table-column prop="sessionId" label="会话编号" min-width="160" class-name="col-text">
            <template #default="{ row }">
              <button type="button" class="link-cell mono" @click="openTimeline(row)">
                <span class="cell-id">{{ displayBizNo(row.sessionId) }}</span>
              </button>
            </template>
          </el-table-column>
          <el-table-column
            label="类型"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" :type="sessionKindType(row.sessionKind)" effect="plain">
                {{ sessionKindLabel(row.sessionKind) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            label="入口渠道"
            width="96"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag v-if="row.entryChannel" size="small" effect="plain">
                {{ displayLabel('pay_channel', row.entryChannel, '未知渠道') }}
              </el-tag>
              <span v-else class="muted">无</span>
            </template>
          </el-table-column>
          <el-table-column
            label="预授权"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span v-if="row.preauthCents != null">{{ yuanText(row.preauthCents) }}</span>
              <div v-if="preauthStatusLabel(row.preauthStatus)" class="muted tiny">
                {{ preauthStatusLabel(row.preauthStatus) }}
              </div>
              <span
                v-if="row.preauthCents == null && !preauthStatusLabel(row.preauthStatus)"
                class="muted"
                >无</span
              >
            </template>
          </el-table-column>
          <el-table-column
            label="购物/识别"
            width="120"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              <div>{{ durationMsText(row.shoppingDurationMs) || '暂无' }}</div>
              <!-- 识别时长=关门→识别结果落库（后端 recognitionDurationMs）；无结果显暂无，不拿当前时间/updatedAt 假算。
                   将邑模式一关门时刻为识别上报到达时合成，本值实为平台处理耗时，厂商识别等待含在购物时长内。
                   补货/运维/盘点不走识别，显 — 与消费单「暂无（未识别完）」区分。 -->
              <div
                class="muted tiny"
                title="识别时长：关门→识别结果落库；无识别结果显暂无。将邑柜关门时刻为识别上报到达时合成，此值为平台处理耗时"
              >
                识
                {{
                  row.sessionKind && row.sessionKind !== 'CONSUMER'
                    ? '—'
                    : durationMsText(row.recognitionDurationMs) || '暂无'
                }}
              </div>
            </template>
          </el-table-column>
          <el-table-column label="用户" min-width="130" class-name="col-text">
            <template #default="{ row }">
              <div>{{ enrichedUserDisplay(row).primary }}</div>
              <div v-if="enrichedUserDisplay(row).secondary" class="muted">
                {{ enrichedUserDisplay(row).secondary }}
              </div>
            </template>
          </el-table-column>
          <el-table-column label="设备" min-width="110" class-name="col-text">
            <template #default="{ row }">
              <button
                v-if="row.deviceId && canAccessPath('/devices')"
                type="button"
                class="link-cell"
                @click="goPath(`/devices/${encodeURIComponent(row.deviceId)}`)"
              >
                {{
                  enrichedNameDisplay(row.deviceDisplayName, row.deviceName, row.deviceId).primary
                }}
              </button>
              <span v-else-if="row.deviceId">
                {{
                  enrichedNameDisplay(row.deviceDisplayName, row.deviceName, row.deviceId).primary
                }}
              </span>
              <div
                v-if="
                  enrichedNameDisplay(row.deviceDisplayName, row.deviceName, row.deviceId).secondary
                "
                class="muted"
              >
                {{
                  enrichedNameDisplay(row.deviceDisplayName, row.deviceName, row.deviceId).secondary
                }}
              </div>
              <span v-if="!row.deviceId" class="muted">无</span>
            </template>
          </el-table-column>
          <el-table-column label="订单" min-width="130" class-name="col-text">
            <template #default="{ row }">
              <button
                v-if="row.orderId && canAccessPath('/orders')"
                type="button"
                class="link-cell mono"
                @click="goOrders(row.deviceId, row.orderId)"
              >
                {{ displayBizNo(row.orderId) }}
              </button>
              <span v-else-if="row.orderId" class="mono">{{ displayBizNo(row.orderId) }}</span>
              <span v-else class="muted">无</span>
            </template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" :type="sessionStateType(row.state)">
                {{ displayLabel('session_state', row.state, '未知状态') }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="等待原因" min-width="160" class-name="col-text">
            <template #default="{ row }">
              <span>{{ waitReason(row) }}</span>
            </template>
          </el-table-column>
          <el-table-column
            align="center"
            label="滞留 / 时限"
            width="160"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <div v-if="isActiveState(row.state)" class="sla-cell">
                <template v-if="isStuck(row)">
                  <el-tag type="danger" size="small">已滞留</el-tag>
                  <small class="sla-meta danger">超 {{ formatAge(overdueMs(row)) }}</small>
                </template>
                <template v-else-if="isDueSoon(row)">
                  <el-tag type="warning" size="small">临近时限</el-tag>
                  <small class="sla-meta">已等 {{ formatAge(ageMs(row)) }}</small>
                </template>
                <template v-else>
                  <span class="cell-datetime">已等 {{ formatAge(ageMs(row)) }}</span>
                  <small class="sla-meta">时限 {{ STALE_MINUTES }} 分</small>
                </template>
              </div>
              <div v-else-if="sessionDurationMs(row) != null" class="sla-cell">
                <span class="cell-datetime">时长 {{ formatAge(sessionDurationMs(row) ?? 0) }}</span>
                <small class="sla-meta">已结束</small>
              </div>
              <span v-else class="muted">无</span>
            </template>
          </el-table-column>
          <el-table-column label="失败原因" min-width="140" class-name="col-text">
            <template #default="{ row }">{{ failReasonText(row) }}</template>
          </el-table-column>
          <el-table-column
            align="center"
            label="更新时间"
            width="160"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-datetime">{{ formatDateTime(row.updatedAt) }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="时长"
            width="110"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ formatDuration(row) }}</template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <ResizableDrawer
      v-model="timelineOpen"
      title="会话时间线"
      storage-key="admin.drawer.sessions.timeline"
      :default-width="420"
      :min-width="380"
      destroy-on-close
    >
      <template v-if="timelineRow">
        <el-descriptions :column="1" border size="small" class="mb12">
          <el-descriptions-item label="会话">
            <span class="cell-id">{{ displayBizNo(timelineRow.sessionId) }}</span>
          </el-descriptions-item>
          <el-descriptions-item label="用户">
            {{ enrichedUserDisplay(timelineRow).primary }}
            <span v-if="enrichedUserDisplay(timelineRow).secondary" class="muted">
              （{{ enrichedUserDisplay(timelineRow).secondary }}）
            </span>
          </el-descriptions-item>
          <el-descriptions-item label="设备">
            <button
              v-if="timelineRow.deviceId && canAccessPath('/devices')"
              type="button"
              class="link-cell"
              @click="goPath(`/devices/${encodeURIComponent(timelineRow.deviceId)}`)"
            >
              {{
                enrichedNameDisplay(
                  timelineRow.deviceDisplayName,
                  timelineRow.deviceName,
                  timelineRow.deviceId
                ).primary
              }}
            </button>
            <span v-else-if="timelineRow.deviceId">
              {{
                enrichedNameDisplay(
                  timelineRow.deviceDisplayName,
                  timelineRow.deviceName,
                  timelineRow.deviceId
                ).primary
              }}
            </span>
            <span v-else class="muted">暂无</span>
          </el-descriptions-item>
          <el-descriptions-item label="订单">
            <button
              v-if="timelineRow.orderId && canAccessPath('/orders')"
              type="button"
              class="link-cell mono"
              @click="goOrders(timelineRow.deviceId, timelineRow.orderId)"
            >
              {{ displayBizNo(timelineRow.orderId) }}
            </button>
            <span v-else-if="timelineRow.orderId" class="mono">{{
              displayBizNo(timelineRow.orderId)
            }}</span>
            <span v-else class="muted">暂无</span>
          </el-descriptions-item>
          <el-descriptions-item label="状态">
            {{ displayLabel('session_state', timelineRow.state, '未知状态') }}
          </el-descriptions-item>
          <el-descriptions-item label="入口渠道">
            {{ displayLabel('pay_channel', timelineRow.entryChannel, '暂无') }}
          </el-descriptions-item>
          <el-descriptions-item label="预授权">
            <template
              v-if="
                timelineRow.preauthCents != null || preauthStatusLabel(timelineRow.preauthStatus)
              "
            >
              <span v-if="timelineRow.preauthCents != null">
                {{ yuanText(timelineRow.preauthCents) }}
              </span>
              <span v-if="preauthStatusLabel(timelineRow.preauthStatus)" class="muted">
                （{{ preauthStatusLabel(timelineRow.preauthStatus) }}）
              </span>
            </template>
            <span v-else class="muted">无</span>
          </el-descriptions-item>
          <el-descriptions-item v-if="failReasonText(timelineRow) !== '无'" label="失败原因">
            {{ failReasonText(timelineRow) }}
          </el-descriptions-item>
          <el-descriptions-item label="开门">
            {{ timelineRow.openTime ? formatDateTime(timelineRow.openTime) : '暂无' }}
          </el-descriptions-item>
          <el-descriptions-item label="关门">
            {{ timelineRow.closeTime ? formatDateTime(timelineRow.closeTime) : '暂无' }}
          </el-descriptions-item>
        </el-descriptions>
        <el-timeline>
          <el-timeline-item
            v-for="step in sessionTimeline(timelineRow)"
            :key="step.label"
            :timestamp="step.time"
            :type="step.type"
          >
            {{ step.label }}
            <div v-if="step.detail" class="tl-detail">{{ step.detail }}</div>
          </el-timeline-item>
        </el-timeline>
        <!-- 会话级「播放录像」已下线：旧边缘链路的会话录像（shopping_session.video_uri）
             对将邑柜机永不写入，按钮恒为死入口。柜机取货录像改由「柜机录像」直查将邑台账
             jiangyi_order_video（CB-029，按 sessionId，左右两路 + 拉取柜内视频），
             授权用 ops:device:video，与订单侧「柜机取货视频」同一弹窗。 -->
        <div class="tl-actions">
          <el-button
            v-if="auth.hasPerm('ops:device:video')"
            type="warning"
            @click="cabinetVideoDialog?.open({ sessionId: timelineRow.sessionId })"
            >柜机录像</el-button
          >
          <el-button
            v-if="timelineRow.orderId && canAccessPath('/orders')"
            type="primary"
            @click="goOrders(timelineRow.deviceId, timelineRow.orderId)"
            >查看订单</el-button
          >
        </div>
      </template>
    </ResizableDrawer>
    <OrderJiangyiVideoDialog ref="cabinetVideoDialog" />
  </el-card>
</template>

<script setup lang="ts">
import { durationMsText, yuanText } from '@/utils/display';
import { computed, nextTick, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute } from 'vue-router';
import { CircleClose, Clock, CopyDocument, VideoCamera, View } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { dictLabel, displayLabel } from '@aicabinet/shared-dict';
import { api, downloadAuthFile } from '@/api/client';
import { notifyExportResult } from '@/utils/export-result';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import ResizableDrawer from '@/components/ResizableDrawer.vue';
import OrderJiangyiVideoDialog from '@/components/order/OrderJiangyiVideoDialog.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useDictOptions } from '@/composables/useDictOptions';
import { useListCsv } from '@/composables/useListCsv';
import { useNavAccess } from '@/composables/useNavAccess';
import type { PageResult } from '@aicabinet/shared-types';
import { displayBizNo, formatDateTime } from '@aicabinet/shared-uni/format';
import { csvFileName } from '@/utils/csv';
import { DEFAULT_DATETIME_RANGE_TIME } from '@/utils/date-time-presets';
import { errorMessage, isUserDismiss } from '@/utils/error-message';
import { enrichedNameDisplay, enrichedUserDisplay } from '@/utils/display-enrichment';

interface SessionRow {
  sessionId: string;
  userId?: string;
  /** 后端 SessionEnriched 展示字段 */
  userName?: string;
  userPhone?: string;
  deviceId?: string;
  deviceName?: string;
  deviceDisplayName?: string;
  state?: string;
  orderId?: string;
  failureReason?: string;
  failReason?: string;
  openTime?: string;
  closeTime?: string;
  entryChannel?: string;
  payChannel?: string;
  preauthCents?: number;
  preauthStatus?: string;
  shoppingDurationMs?: number;
  recognitionDurationMs?: number;
  createdAt?: string;
  updatedAt?: string;
  /** CONSUMER / RESTOCK / OPS */
  sessionKind?: string;
  replenishmentTaskId?: number | null;
}

/** Align with AdminDashboardService STALE_SESSION_MINUTES. */
const STALE_MINUTES = 30;
const STALE_MS = STALE_MINUTES * 60 * 1000;
const DUE_SOON_MS = 10 * 60 * 1000;
const ACTIVE_STATES = new Set([
  'CREATED',
  'OPENING',
  'OPEN',
  'DOOR_OPEN',
  'SHOPPING',
  'WAITING_UPLOAD',
  'RECOGNIZING',
  'SETTLING'
]);

const route = useRoute();
const { router, auth, canAccessPath, goPath } = useNavAccess();
const cabinetVideoDialog = ref<InstanceType<typeof OrderJiangyiVideoDialog> | null>(null);
const keyword = ref('');
const createdRange = ref<[string, string] | null>(null);
const kindFilter = ref('');
const statusTab = ref('ALL');
/** API 状态筛选项：与 statusTab 同源，ALL 时为空字符串 */
const stateFilter = computed(() => (statusTab.value === 'ALL' ? '' : statusTab.value));
const stuckOnly = ref(false);
const focusSessionId = ref('');
const timelineOpen = ref(false);
const timelineRow = ref<SessionRow | null>(null);
const stateOptions = useDictOptions('session_state');

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建。
// 类型筛选（kindFilter）与「焦点会话兜底补查」原在 displayItems / load 内完成，
// 现前移到取数处（类型切换与路由变更本就会触发重查，语义不变）。
const crud = useCrudTable<SessionRow>({
  rowKey: (r) => r.sessionId,
  // 首查前需先应用路由查询参数（applyRouteQuery），故关闭 autoLoad 由 onMounted 显式首查
  autoLoad: false,
  fetchPage: async (params) => {
    const sid = focusSessionId.value.trim();
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    if (sid) {
      // 焦点定位 = 只查该条（total 与行数一致）：此前把焦点行硬塞进当前页并截掉末行，
      // 同一行在自然页重复出现、total 撒谎、被截行消失（中危）。横幅可恢复全部。
      q.set('sessionId', sid);
    } else {
      appendSessionFilters(q);
    }
    const data = await api.request<PageResult<SessionRow>>(AdminEndpoints.sessionsList(q), 'GET');
    const fetched: SessionRow[] = data.items || [];
    // 本页滞留置顶（横幅已明示「本页 N 条」）：服务端分页且后端未提供 sortDir，
    // 不再给升/降序切换（此前 local 排序只排当前页是假顺序）；后端默认 updated_at DESC。
    const stuck = fetched.filter((r) => isStuck(r));
    const rows =
      stuck.length && stuck.length < fetched.length
        ? [...stuck, ...fetched.filter((r) => !isStuck(r))]
        : fetched;
    await maybeOpenFocusedSession(rows);
    return { items: rows, total: data.total ?? rows.length };
  }
});

const pageStuckCount = computed(() => crud.displayItems.filter((r) => isStuck(r)).length);

const { onExport: exportSelectedCsv } = useListCsv({
  filePrefix: '开门记录',
  scope: () => ({ total: crud.total, selected: crud.hasSelection }),
  headers: [
    '会话编号',
    '类型',
    '用户',
    '用户手机',
    '用户ID',
    '设备',
    '设备ID',
    '订单',
    '状态',
    '等待原因',
    '滞留分钟',
    '是否滞留',
    '预授权金额(分)',
    '预授权状态',
    '购物时长(ms)',
    '识别时长(ms)',
    '失败原因',
    '更新时间'
  ],
  toRows: () =>
    crud.pickSelected(crud.displayItems).map((row) => [
      row.sessionId,
      sessionKindLabel(row.sessionKind),
      enrichedUserDisplay(row).primary,
      row.userPhone || '',
      row.userId,
      enrichedNameDisplay(row.deviceDisplayName, row.deviceName, row.deviceId).primary,
      row.deviceId,
      row.orderId,
      dictLabel('session_state', row.state),
      waitReason(row),
      // 滞留分钟只对活跃态有意义：已结束会话拿 updatedAt 年龄充数会导出数天「滞留」
      isActiveState(row.state) && Number.isFinite(ageMs(row))
        ? String(Math.floor(ageMs(row) / 60000))
        : '',
      isStuck(row) ? '是' : '否',
      row.preauthCents ?? '',
      preauthStatusLabel(row.preauthStatus),
      row.shoppingDurationMs ?? '',
      row.recognitionDurationMs ?? '',
      failReasonText(row),
      formatDateTime(row.updatedAt)
    ])
});

function appendSessionFilters(q: URLSearchParams) {
  if (keyword.value.trim()) q.set('q', keyword.value.trim());
  if (stateFilter.value) q.set('state', stateFilter.value);
  if (createdRange.value?.length === 2) {
    const fromMs = Number(createdRange.value[0]);
    const toMs = Number(createdRange.value[1]);
    if (Number.isFinite(fromMs)) q.set('from', new Date(fromMs).toISOString());
    if (Number.isFinite(toMs)) q.set('to', new Date(toMs).toISOString());
  }
  if (stuckOnly.value) {
    q.set('stuckOnly', 'true');
    q.set('stuckMinutes', String(STALE_MINUTES));
  }
  // MA-007：类型必须进 query 由后端筛（原先在 fetchPage 里对当前页 filter，跨页漏数据）
  if (kindFilter.value) q.set('kind', kindFilter.value);
}

async function onExport() {
  // 有勾选时导出勾选项；否则走服务端导出（当前筛选条件）
  // 🔴 判据必须是 hasSelection：pickSelected 空选返回整页，拿它判「有勾选」
  // 会让无勾选也只导当前页、服务端全量永远走不到（截断导出）
  if (crud.hasSelection) {
    exportSelectedCsv();
    return;
  }
  try {
    const q = new URLSearchParams();
    // 导出与屏幕同口径：焦点模式只导该条，不导当前筛选全量
    if (focusSessionId.value.trim()) q.set('sessionId', focusSessionId.value.trim());
    else appendSessionFilters(q);
    const qs = q.toString();
    notifyExportResult(
      await downloadAuthFile(AdminEndpoints.sessionsExport(qs), csvFileName('开门记录'))
    );
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '导出失败');
  }
}

function isActiveState(s?: string) {
  return !!s && ACTIVE_STATES.has(s);
}

function parseTs(value?: string) {
  if (!value) return Number.NaN;
  const t = Date.parse(value);
  return Number.isNaN(t) ? Number.NaN : t;
}

function ageMs(row: SessionRow) {
  const t = parseTs(row.updatedAt);
  // updatedAt 缺失/非法 ⇒ NaN（未知），不回 0 伪装「刚更新、未滞留」
  return Number.isNaN(t) ? Number.NaN : Math.max(0, Date.now() - t);
}

function overdueMs(row: SessionRow) {
  return Math.max(0, ageMs(row) - STALE_MS);
}

function remainMs(row: SessionRow) {
  return Math.max(0, STALE_MS - ageMs(row));
}

function isStuck(row: SessionRow) {
  return isActiveState(row.state) && ageMs(row) >= STALE_MS;
}

function isDueSoon(row: SessionRow) {
  if (!isActiveState(row.state) || isStuck(row)) return false;
  const left = remainMs(row);
  return left > 0 && left <= DUE_SOON_MS;
}

function formatAge(ms: number) {
  if (!Number.isFinite(ms)) return '暂无';
  const abs = Math.max(0, Math.floor(ms / 1000));
  const h = Math.floor(abs / 3600);
  const m = Math.floor((abs % 3600) / 60);
  if (h >= 48) return `${Math.floor(h / 24)} 天`;
  if (h > 0) return `${h} 小时 ${m} 分`;
  if (m > 0) return `${m} 分钟`;
  return '不到 1 分钟';
}

function formatDuration(row: SessionRow) {
  const start = row.openTime || row.createdAt;
  // 已结束会话只认 close_time：updated_at 会被后续运维动作刷新，拿它兜底会虚增时长；
  // 历史单（2026-10-20 前演示关门）没落 close_time，显示 — 不猜。
  const end = row.closeTime || (isActiveState(row.state) ? new Date().toISOString() : '');
  if (!start) return '暂无';
  if (!end) return '暂无';
  const startMs = parseTs(start);
  const endMs = parseTs(end);
  // 时间非法或关门早于开门 ⇒ 暂无，不钳 0s / 不显 NaNmNaNs 伪装正常时长
  if (Number.isNaN(startMs) || Number.isNaN(endMs) || endMs < startMs) return '暂无';
  const sec = Math.floor((endMs - startMs) / 1000);
  if (sec < 60) return `${sec}s`;
  return `${Math.floor(sec / 60)}m${sec % 60}s`;
}

function failReasonText(row: SessionRow) {
  const text = String(row.failureReason || row.failReason || '').trim();
  return text || '无';
}

function preauthStatusLabel(status?: string) {
  const s = String(status || '').toUpperCase();
  if (!s || s === 'NONE') return '';
  return (
    (
      {
        // 后端 ShoppingSession.preauthStatus 实际取值 NONE/FROZEN/CAPTURED/RELEASED；
        // 原映射缺 FROZEN，冻结中会话整列直显英文 FROZEN
        FROZEN: '已冻结',
        PENDING: '待确认',
        AUTHORIZED: '已授权',
        CAPTURED: '已扣款',
        RELEASED: '已释放',
        FAILED: '失败'
      } as Record<string, string>
    )[s] || `未知状态（${s}）`
  );
}

function sessionDurationMs(row: SessionRow): number | null {
  const start = parseTs(row.openTime || row.createdAt);
  // 🔴 与「时长」列（formatDuration）同口径：已结束会话只认 close_time。
  // 原先用 updated_at 兜底会被后续运维动作刷新而虚增时长，同一行两个「时长」对不上。
  // 无关门/时间异常 ⇒ null（未知），与真零时长区分，不再回 0 被模板吞成「无」。
  const end = parseTs(row.closeTime || (isActiveState(row.state) ? new Date().toISOString() : ''));
  if (Number.isNaN(start) || Number.isNaN(end) || end < start) return null;
  return end - start;
}

const ACTIVE_SESSION_HINTS: Record<string, (stuck: boolean) => string> = {
  RECOGNIZING: (stuck) => (stuck ? '识别滞留，需人工跟进' : '识别商品中'),
  SETTLING: (stuck) => (stuck ? '结算滞留，需核对扣款' : '订单结算中'),
  OPENING: (stuck) => (stuck ? '开门指令超时' : '开门指令下发中'),
  DISPUTED: () => '待人工审核'
};

function waitReasonForActiveState(s: string, stuck: boolean, fail: string) {
  const hint = ACTIVE_SESSION_HINTS[s];
  if (hint) return hint(stuck);
  if (s === 'SHOPPING' || s === 'OPEN' || s === 'DOOR_OPEN') {
    return stuck ? '长时间未关门' : '购物中 / 柜门开启';
  }
  if (s === 'FAILED') return fail === '无' ? '会话失败' : fail;
  if (s === 'CANCELLED') return fail === '无' ? '会话已取消' : fail;
  return '';
}

function waitReason(row: SessionRow) {
  const s = String(row.state || '').toUpperCase();
  const stuck = isStuck(row);
  const fail = failReasonText(row);
  // WAITING_UPLOAD 属旧边缘链路（关门后等待柜机上传购物视频）。将邑柜机关门直接进
  // RECOGNIZING，该态不可达 —— 这里只给存量/边缘柜机会话留一句可读说明。
  if (s === 'WAITING_UPLOAD') return stuck ? '关门后长期未进入识别' : '等待柜机上传购物录像';
  const activeReason = waitReasonForActiveState(s, stuck, fail);
  if (activeReason) return activeReason;
  if (fail !== '无') return fail;
  return isActiveState(row.state) ? '会话处理中' : '无';
}

function rowClassName({ row }: { row: SessionRow }) {
  const classes: string[] = [];
  if (isStuck(row)) classes.push('is-overdue');
  else if (isDueSoon(row)) classes.push('is-due-soon');
  if (focusSessionId.value && row.sessionId === focusSessionId.value) classes.push('is-focus');
  return classes.join(' ');
}

function canCancel(s?: string) {
  // 识别/结算中禁止直接取消，应走异常中心人工处理，避免库存与录像链路被截断。
  // 与后端 SessionState 对齐：无 OPEN/DOOR_OPEN 两态；SHOPPING 后端实际转争议。
  return !!s && ['CREATED', 'OPENING', 'SHOPPING'].includes(s);
}

function sessionKindLabel(kind?: string) {
  // 类型缺失/未知不假装消费单
  return displayLabel('session_kind', kind, '未知类型');
}

function sessionKindType(kind?: string) {
  if (kind === 'RESTOCK') return 'warning';
  if (kind === 'OPS') return 'info';
  if (kind === 'STOCKTAKE') return 'warning';
  return 'success';
}

function sessionStateType(s?: string) {
  if (s === 'COMPLETED') return 'success';
  if (s === 'CANCELLED') return 'info';
  if (s === 'FAILED') return 'danger';
  if (s === 'SHOPPING' || s === 'OPEN' || s === 'DOOR_OPEN' || s === 'WAITING_UPLOAD')
    return 'warning';
  return '';
}

function rowActions(row: SessionRow): CrudRowAction[] {
  const acts: CrudRowAction[] = [
    { key: 'timeline', label: '时间线', icon: Clock, type: 'primary' }
  ];
  if (row.deviceId && canAccessPath('/devices')) {
    acts.push({ key: 'device', label: '看设备', icon: View, type: 'info' });
  }
  // 将邑柜的取货录像按会话号直查柜机台账（未成交会话没有订单，订单侧入口到不了）
  acts.push({
    key: 'cabinetVideo',
    label: '柜机录像',
    icon: VideoCamera,
    type: 'warning',
    overflow: true,
    perm: 'ops:device:video'
  });
  acts.push({ key: 'copy', label: '复制会话ID', icon: CopyDocument, type: 'info', overflow: true });
  if (canCancel(row.state)) {
    acts.push({
      key: 'cancel',
      // 购物中后端不真取消：释放预授权后转 DISPUTED 建争议单，文案须如实
      label: row.state === 'SHOPPING' ? '取消并转争议' : '取消会话',
      icon: CircleClose,
      type: 'danger',
      overflow: true,
      perm: 'ops:session:cancel'
    });
  }
  return acts;
}

function sessionTimeline(row: SessionRow) {
  const steps: {
    label: string;
    time: string;
    type?: 'primary' | 'success' | 'warning' | 'danger' | 'info';
    detail?: string;
  }[] = [];
  steps.push({ label: '创建会话', time: formatDateTime(row.createdAt), type: 'primary' });
  if (row.openTime)
    steps.push({ label: '开门', time: formatDateTime(row.openTime), type: 'success' });
  if (row.closeTime)
    steps.push({ label: '关门', time: formatDateTime(row.closeTime), type: 'success' });
  if (row.orderId) {
    steps.push({
      label: '生成订单',
      // 后端未回订单生成时刻：不拿 updatedAt 冒充（后续运维动作会刷新它）
      time: '',
      type: 'success',
      detail: displayBizNo(row.orderId)
    });
  }
  const fail = row.failureReason || row.failReason;
  if (fail) {
    steps.push({
      label: '失败',
      time: '',
      type: 'danger',
      detail: fail
    });
  }
  steps.push({
    label: `当前：${dictLabel('session_state', row.state)}`,
    time: formatDateTime(row.updatedAt),
    type: 'info'
  });
  return steps;
}

function openTimeline(row: SessionRow) {
  timelineRow.value = row;
  timelineOpen.value = true;
}

function goOrders(device?: string, orderId?: string) {
  const query: Record<string, string> = {};
  if (device) query.deviceId = device;
  // 🔴 只带 deviceId 时订单页按关键词 LIKE 整台设备，运营得自己在列表里翻那一单
  if (orderId) query.orderId = orderId;
  goPath('/orders', query);
}

async function onAction({ key, row }: { key: string; row: SessionRow }) {
  if (key === 'timeline') {
    openTimeline(row);
    return;
  }
  if (key === 'device' && row.deviceId) {
    goPath(`/devices/${encodeURIComponent(row.deviceId)}`);
    return;
  }
  if (key === 'cabinetVideo') {
    cabinetVideoDialog.value?.open({ sessionId: row.sessionId });
    return;
  }
  if (key === 'copy') {
    try {
      await navigator.clipboard.writeText(row.sessionId);
      ElMessage.success('已复制会话 ID');
    } catch {
      ElMessage.error('复制失败');
    }
    return;
  }
  if (key === 'cancel') {
    await cancelSession(row);
  }
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (keyword.value.trim()) query.keyword = keyword.value.trim();
  if (stateFilter.value) query.state = stateFilter.value;
  if (kindFilter.value) query.kind = kindFilter.value;
  if (stuckOnly.value) query.stuck = '1';
  if (focusSessionId.value) query.sessionId = focusSessionId.value;
  router.replace({ query });
}

/** 焦点会话只自动弹一次时间线的闸：刷新 / 自动刷新 / 同焦点重查都不再重复弹抽屉 */
let lastAutoOpenedFocusSid = '';

/**
 * 焦点会话打开：fetchPage 注入兜底行后调用（rows 已包含该行）。
 * 修复（2026-10-29）：原先无条件 openTimeline，导致从柜机详情带 sessionId 进来后
 * 每点一次「刷新」就重弹一次会话时间线抽屉。现按焦点 sid 记账——同一焦点只弹一次；
 * 焦点清空（离开 / 重置）时清账，再次从柜机详情点「查看」仍会正常弹出。
 */
async function maybeOpenFocusedSession(rows: SessionRow[]) {
  const sid = focusSessionId.value.trim();
  if (!sid) {
    lastAutoOpenedFocusSid = '';
    return;
  }
  if (lastAutoOpenedFocusSid === sid) return;
  const hit = rows.find((r) => r.sessionId === sid);
  if (hit) {
    lastAutoOpenedFocusSid = sid;
    await nextTick();
    openTimeline(hit);
  }
}

function clearFocusSession() {
  focusSessionId.value = '';
  syncRouteQuery();
  void crud.load({ resetPage: true });
}

function search() {
  // 手动查询 = 退出焦点定位，否则筛选条件被焦点模式吞掉、查了没反应
  focusSessionId.value = '';
  syncRouteQuery();
  void crud.load({ resetPage: true });
}

function onStatusTab(name: string | number) {
  statusTab.value = String(name);
  focusSessionId.value = '';
  syncRouteQuery();
  void crud.load({ resetPage: true });
}

function onStuckToggle() {
  search();
}

function reset() {
  keyword.value = '';
  createdRange.value = null;
  kindFilter.value = '';
  statusTab.value = 'ALL';
  stuckOnly.value = false;
  focusSessionId.value = '';
  syncRouteQuery();
  void crud.load({ resetPage: true });
}

async function cancelSession(row: SessionRow) {
  const shopping = row.state === 'SHOPPING';
  try {
    await ElMessageBox.confirm(
      shopping
        ? `会话 ${displayBizNo(row.sessionId)} 正在购物中：取消将释放预授权并转争议人工核验是否已取货，不会直接免单。确认继续？`
        : `确认取消会话 ${displayBizNo(row.sessionId)}？`,
      shopping ? '取消并转争议' : '取消会话'
    );
    const updated = await api.request<SessionRow>(
      AdminEndpoints.sessionCancel(row.sessionId),
      'POST'
    );
    // 按后端实际落态报结果：购物中是 DISPUTED，不是「已取消」
    ElMessage.success(updated?.state === 'DISPUTED' ? '已转争议，待人工核验' : '已取消');
    void crud.load();
  } catch (e: unknown) {
    if (!isUserDismiss(e)) ElMessage.error(errorMessage(e, '操作失败'));
  }
}

const SESSION_ROUTE_KEYWORD_KEYS = ['keyword', 'q', 'deviceId', 'qSessionId', 'userId'] as const;

function resolveSessionRouteKeyword(): string {
  for (const key of SESSION_ROUTE_KEYWORD_KEYS) {
    const value = route.query[key];
    if (typeof value === 'string') return value;
  }
  return '';
}

function syncSessionKeywordFromRoute(changed: boolean): boolean {
  const routeKeyword = resolveSessionRouteKeyword();
  if (routeKeyword === keyword.value) return changed;
  keyword.value = routeKeyword;
  return true;
}

const KNOWN_SESSION_STATES = new Set([
  'CREATED',
  'OPENING',
  'SHOPPING',
  'RECOGNIZING',
  'WAITING_UPLOAD',
  'SETTLING',
  'COMPLETED',
  'DISPUTED',
  'FAILED',
  'CANCELLED'
]);
const KNOWN_SESSION_KINDS = new Set(['CONSUMER', 'RESTOCK', 'OPS', 'STOCKTAKE']);

function syncSessionStatusFromRoute(changed: boolean): boolean {
  if (typeof route.query.state === 'string' && route.query.state !== stateFilter.value) {
    // 路由里手改/旧链接的未知状态不直传后端（枚举绑定失败整表 400），回落全部
    statusTab.value = KNOWN_SESSION_STATES.has(route.query.state) ? route.query.state : 'ALL';
    return true;
  }
  if (!route.query.state && stateFilter.value && route.query.stuck) {
    return changed;
  }
  if (!route.query.state && stateFilter.value && !route.query.stuck) {
    statusTab.value = 'ALL';
    return true;
  }
  if (!route.query.state && !stateFilter.value && statusTab.value !== 'ALL') {
    statusTab.value = 'ALL';
  }
  return changed;
}

function syncSessionStuckFromRoute(changed: boolean): boolean {
  const qStuck = route.query.stuck === '1' || route.query.stuck === 'true';
  if (qStuck === stuckOnly.value) return changed;
  stuckOnly.value = qStuck;
  return true;
}

function syncSessionFocusFromRoute(changed: boolean): boolean {
  if (typeof route.query.sessionId === 'string') {
    if (route.query.sessionId === focusSessionId.value) return changed;
    focusSessionId.value = route.query.sessionId;
    return true;
  }
  if (!focusSessionId.value) return changed;
  focusSessionId.value = '';
  return true;
}

function syncSessionKindFromRoute(changed: boolean): boolean {
  const routeKind =
    typeof route.query.kind === 'string' && KNOWN_SESSION_KINDS.has(route.query.kind)
      ? route.query.kind
      : '';
  if (routeKind === kindFilter.value) return changed;
  kindFilter.value = routeKind;
  return true;
}

function applyRouteQuery() {
  let changed = false;
  changed = syncSessionKeywordFromRoute(changed);
  changed = syncSessionStatusFromRoute(changed);
  changed = syncSessionKindFromRoute(changed);
  changed = syncSessionStuckFromRoute(changed);
  changed = syncSessionFocusFromRoute(changed);
  return changed;
}

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  await crud.load({ resetPage: true });
}

watch(
  () =>
    [
      route.query.keyword,
      route.query.q,
      route.query.deviceId,
      route.query.qSessionId,
      route.query.userId,
      route.query.state,
      route.query.kind,
      route.query.stuck,
      route.query.sessionId
    ] as const,
  () => {
    void reloadFromRouteQuery();
  }
);

// 首查前需先应用路由查询参数（applyRouteQuery），故关闭 autoLoad 由这里显式首查
onMounted(() => {
  applyRouteQuery();
  void crud.load();
});
onActivated(() => {
  void reloadFromRouteQuery();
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
.page-card-head__meta {
  min-width: 0;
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
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
}
.page-card-head__actions {
  display: flex;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.status-tabs {
  margin: 0 0 10px;
}
.sla-banner {
  margin-bottom: 10px;
}
.sla-cell {
  display: grid;
  gap: 2px;
  line-height: 1.35;
  text-align: center;
  justify-items: center;
}
.sla-meta {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-xs);
}
.sla-meta.danger {
  color: var(--el-color-danger);
}
.link-cell {
  appearance: none;
  border: 0;
  padding: 0;
  margin: 0;
  background: transparent;
  color: var(--el-color-primary);
  cursor: pointer;
  text-align: center;
  font: inherit;
}
.link-cell:hover {
  text-decoration: underline;
}
.link-cell.mono {
  font-family: inherit;
  font-size: inherit;
}
.muted {
  color: var(--el-text-color-secondary);
}
.muted.tiny {
  font-size: var(--admin-font-size-sm);
  line-height: 1.2;
  margin-top: 2px;
}
.mb12 {
  margin-bottom: var(--space-3);
}
.tl-detail {
  margin-top: var(--space-1);
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.tl-actions {
  margin-top: var(--space-4);
  display: flex;
  gap: var(--space-2);
  flex-wrap: wrap;
}
:deep(.el-table .is-overdue > td.el-table__cell) {
  background: color-mix(
    in srgb,
    var(--el-color-danger) 6%,
    var(--el-table-bg-color, #fff)
  ) !important;
}
:deep(.el-table .is-due-soon > td.el-table__cell) {
  background: color-mix(
    in srgb,
    var(--el-color-warning) 7%,
    var(--el-table-bg-color, #fff)
  ) !important;
}
/* 固定操作列保持实心底，避免滞留/临近/焦点高亮行透视 */
:deep(.el-table .is-overdue > td.el-table-fixed-column--right),
:deep(.el-table .is-due-soon > td.el-table-fixed-column--right),
:deep(.el-table .is-focus > td.el-table-fixed-column--right) {
  background: var(--el-table-bg-color, #fff) !important;
}
:deep(.el-table--striped .is-overdue.el-table__row--striped > td.el-table-fixed-column--right),
:deep(.el-table--striped .is-due-soon.el-table__row--striped > td.el-table-fixed-column--right),
:deep(.el-table--striped .is-focus.el-table__row--striped > td.el-table-fixed-column--right) {
  background: var(--el-fill-color-lighter, #fafafa) !important;
}
/* 焦点会话行：整行浅主题色底（2026-10-29 由逐格描边改形态——描边逐单元格绘制
   会在行内出现竖向青线，视觉上像样式错乱；底色形态与滞留/临近行同一语言） */
:deep(.el-table .is-focus > td.el-table__cell) {
  background: color-mix(
    in srgb,
    var(--el-color-primary) 7%,
    var(--el-table-bg-color, #fff)
  ) !important;
}
</style>
