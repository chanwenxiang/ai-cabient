<template>
  <div v-loading="loading" class="workbench">
    <el-card class="page-card" shadow="never">
      <template #header>
        <div class="page-card-head">
          <div class="page-card-head__meta">
            <div class="page-card-head__title">
              <span class="title"
                >运营工作台<HelpTip
                  content="今日快照；分区对齐资金 / 履约 / 设备 / 进件；补货开门请在「补货调度」操作。"
                  aria-label="运营工作台说明"
              /></span>
            </div>
          </div>
          <div class="page-card-head__actions">
            <el-button
              v-hasPermi="['ops:replenishment:list']"
              type="primary"
              plain
              @click="goPath('/replenishment')"
            >
              补货调度
            </el-button>
            <el-button v-hasPermi="['ops:dispute']" plain @click="goPath('/disputes')"
              >争议审核</el-button
            >
            <el-button v-hasPermi="['ops:device:list']" plain @click="goPath('/devices')"
              >柜机档案</el-button
            >
            <el-button v-hasPermi="['ops:device-kpi:view']" plain @click="goPath('/device-kpi')"
              >柜机可用率</el-button
            >
            <el-button :icon="Refresh" :loading="loading" @click="load">刷新</el-button>
          </div>
        </div>
      </template>

      <!-- 今日需处理优先级带（审查 §三.2）：全页唯一的待办总数出口，按处置优先级列全
           所有非零分类，chip 合计与总数同源（勿再截前四类，否则合计对不上总数）；
           下方 KPI/分区/明细不再重复报总数。零待办折叠为一行正常态。 -->
      <!-- 数据口径横幅：后端 /data-scope 为运行期真值标签，演示数据不得冒充生产口径；
           接口失败时明示未确认，禁止默认当生产数据展示 -->
      <InlineNotice
        v-if="dataScopeLabel"
        :title="dataScopeLabel"
        type="warning"
        :closable="false"
        show-icon
        class="data-scope-alert"
      />
      <InlineNotice
        v-if="staleData"
        title="刷新失败，以下为上次成功数据，可能已过期"
        type="warning"
        :closable="false"
        show-icon
        class="data-scope-alert"
      />

      <div v-if="listHydrated" class="today-band" role="status" aria-label="今日需处理">
        <span class="today-band__label">今日需处理</span>
        <!-- 紧急明细存在时即使分类总数为 0（计数与明细取数时点差）也不能报运行正常 -->
        <template v-if="totalIssues > 0 || urgentActionCount > 0">
          <strong class="today-band__total">{{ totalIssues }}</strong>
          <!-- 部分数据源失败时总数只是已统计部分，>0 也必须标注，勿当完整总数 -->
          <span v-if="todayBandUnknown" class="today-band__partial">部分未统计</span>
          <!-- 紧急数只是告警明细抽样中的紧急条数（非全量紧急总数，也不计入分类合计），
               文案须带「明细中」口径；点击切「仅紧急」筛选并滚动到下方告警明细 -->
          <el-button
            v-if="urgentActionCount > 0"
            size="small"
            class="today-band__chip today-band__chip--urgent"
            :aria-label="`查看明细中紧急 ${urgentActionCount} 条`"
            @click="goUrgentActions"
          >
            明细中紧急 <strong>{{ urgentActionCount }}</strong> 条
          </el-button>
          <el-button
            v-for="item in priorityLinks"
            :key="item.label"
            size="small"
            class="today-band__chip"
            @click="goQuick(item)"
          >
            {{ item.label }} <strong>{{ item.count }}</strong>
          </el-button>
        </template>
        <span v-else-if="todayBandUnknown" class="today-band__ok"
          >待办数据未统计（部分接口加载失败），不能确认运行正常</span
        >
        <span v-else class="today-band__ok">暂无待办，运行正常</span>
      </div>

      <el-row :gutter="12" class="stats-row">
        <el-col :xs="12" :sm="6">
          <div
            class="stat-tile"
            :class="{ 'is-clickable': canAccessPath('/devices') }"
            :role="canAccessPath('/devices') ? 'button' : undefined"
            :tabindex="canAccessPath('/devices') ? 0 : undefined"
            :aria-label="
              canAccessPath('/devices')
                ? `未停售投放柜（含离线） ${listHydrated ? (workbench?.devicesOnSale ?? '无') : kpiPendingShort}，投放柜在线 ${listHydrated ? deployedOnlineText : kpiPendingShort}`
                : undefined
            "
            @click="goPath('/devices', { salesLocked: 'false', lifecycleStatus: 'DEPLOYED' })"
            @keydown.enter="
              goPath('/devices', { salesLocked: 'false', lifecycleStatus: 'DEPLOYED' })
            "
            @keydown.space.prevent="
              goPath('/devices', { salesLocked: 'false', lifecycleStatus: 'DEPLOYED' })
            "
          >
            <!-- 口径同大屏：devicesOnSale 是投放且未锁机（含离线），旧标签「在售」会误读为
                 可购买；可购买需未停售∩在线∩有货，后端无此聚合数，不发明。并列的在线数是
                 全体投放柜在线（含停售在线），非未停售子集，故标「投放柜在线」防混读。 -->
            <div class="stat-label">未停售投放柜（含离线）</div>
            <div class="stat-value">
              {{ listHydrated ? (workbench?.devicesOnSale ?? '无') : '…' }}
            </div>
            <div class="stat-hint">
              <template v-if="!listHydrated">{{ kpiPendingLabel }}</template>
              <template v-else>
                投放柜在线 {{ deployedOnlineText }} · 停售
                {{ workbench ? (workbench.devicesSalesLocked ?? '未统计') : '未统计' }}
                <template v-if="canAccessPath('/devices')"> · 查看设备</template>
              </template>
            </div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div
            class="stat-tile"
            :class="{ 'is-clickable': canAccessPath('/devices') }"
            :role="canAccessPath('/devices') ? 'button' : undefined"
            :tabindex="canAccessPath('/devices') ? 0 : undefined"
            :aria-label="
              canAccessPath('/devices')
                ? `设备在线率 ${listHydrated ? (onlineRate == null ? '未统计' : onlineRate.toFixed(1) + '%') : kpiPendingShort}`
                : undefined
            "
            @click="goDevicesByOnlineRate"
            @keydown.enter="goDevicesByOnlineRate"
            @keydown.space.prevent="goDevicesByOnlineRate"
          >
            <div class="stat-label">投放柜在线率</div>
            <div class="stat-value">
              {{
                statsFailed
                  ? '—'
                  : listHydrated
                    ? onlineRate == null
                      ? '未统计'
                      : `${onlineRate.toFixed(1)}%`
                    : '…'
              }}
            </div>
            <div class="stat-hint">
              <template v-if="statsFailed">设备统计加载失败</template>
              <template v-else-if="statsNoPerm">当前账号无统计权限</template>
              <template v-else-if="!listHydrated">{{ kpiPendingLabel }}</template>
              <template v-else>
                {{ stats.deviceOnline ?? '未统计' }} /
                {{ stats.deviceTotal ?? '未统计' }} 台（投放柜）
                <template v-if="canAccessPath('/devices')">
                  · {{ (workbench?.offlineDevices || 0) > 0 ? '查看离线' : '查看设备' }}
                </template>
              </template>
            </div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div
            class="stat-tile"
            :class="{ 'is-clickable': canAccessPath('/finance') }"
            :role="canAccessPath('/finance') ? 'button' : undefined"
            :tabindex="canAccessPath('/finance') ? 0 : undefined"
            :aria-label="
              canAccessPath('/finance')
                ? `今日营业额 ${listHydrated ? yuanText(stats.revenueTodayCents) : kpiPendingShort}`
                : undefined
            "
            @click="goPath('/finance')"
            @keydown.enter="goPath('/finance')"
            @keydown.space.prevent="goPath('/finance')"
          >
            <!-- 后端 sumTotalAmount* 是毛额 GMV（不滤状态、不减退款），勿标「营收」与财务净额混淆 -->
            <div class="stat-label">今日营业额</div>
            <div class="stat-value">
              {{ statsFailed ? '—' : listHydrated ? yuanText(stats.revenueTodayCents) : '…' }}
            </div>
            <div class="stat-hint">
              <template v-if="statsFailed">营收统计加载失败</template>
              <template v-else-if="statsNoPerm">当前账号无统计权限</template>
              <template v-else-if="!listHydrated">{{ kpiPendingLabel }}</template>
              <template v-else>{{
                canAccessPath('/finance') ? '毛额口径 · 查看经营毛利分析' : '毛额口径 · 今日快照'
              }}</template>
            </div>
          </div>
        </el-col>
        <el-col :xs="12" :sm="6">
          <div
            class="stat-tile"
            :class="{
              'is-clickable': canAccessPath('/exceptions'),
              warn: openExceptionCount > 0
            }"
            :role="canAccessPath('/exceptions') ? 'button' : undefined"
            :tabindex="canAccessPath('/exceptions') ? 0 : undefined"
            :aria-label="
              canAccessPath('/exceptions')
                ? `待处理异常 ${listHydrated ? openExceptionCount : kpiPendingShort}`
                : undefined
            "
            @click="goExceptions"
            @keydown.enter="goExceptions"
            @keydown.space.prevent="goExceptions"
          >
            <div class="stat-label">待处理异常</div>
            <div class="stat-value">
              {{
                exceptionCountFailed || !canAccessPath('/exceptions')
                  ? '—'
                  : listHydrated
                    ? openExceptionCount
                    : '…'
              }}
            </div>
            <div class="stat-hint">
              <!-- 403 时 failed 与 noPerm 同真：提示以无权限为准，未知口径由 failed 驱动顶部带 -->
              <template v-if="exceptionNoPerm">当前账号无异常页权限</template>
              <template v-else-if="exceptionCountFailed">异常数加载失败</template>
              <template v-else-if="!listHydrated">{{ kpiPendingLabel }}</template>
              <!-- 待办总数只在顶部优先级带报一次，此处不再重复「其它待办 N」 -->
              <template v-else-if="canAccessPath('/exceptions')">
                {{ openExceptionCount ? '进入异常中心' : '异常中心暂无待处理' }}
              </template>
              <template v-else>{{ openExceptionCount ? '待处理' : '运行正常' }}</template>
            </div>
          </div>
        </el-col>
      </el-row>
    </el-card>

    <el-row :gutter="12" class="zone-row">
      <el-col v-for="zone in workZones" :key="zone.key" :xs="24" :sm="12" :lg="6">
        <el-card class="page-card zone-card" shadow="never">
          <template #header>
            <div class="zone-head">
              <div>
                <div class="zone-title">{{ zone.title }}</div>
                <div class="zone-hint">{{ zone.hint }}</div>
              </div>
              <!-- 分区内每项已报数、顶部带已报总数，分区头不再叠一个合计角标 -->
              <el-tag
                v-if="listHydrated && zone.total === 0 && !todayBandUnknown"
                type="success"
                size="small"
                effect="plain"
                >正常</el-tag
              >
            </div>
          </template>
          <div class="zone-links">
            <button
              v-for="item in zone.items"
              :key="item.label"
              type="button"
              class="zone-link"
              :class="{ warn: item.count > 0 && !item.unknown }"
              @click="goQuick(item)"
            >
              <span>{{ item.label }}</span>
              <!-- 数据源失败/未统计时 count 是占位 0，显「未统计」勿假 0 -->
              <strong>{{ !listHydrated ? '…' : item.unknown ? '未统计' : item.count }}</strong>
            </button>
            <p v-if="listHydrated && !zone.items.length" class="zone-empty">
              {{
                todayBandUnknown
                  ? '待办未统计（部分接口加载失败）'
                  : zone.extraPath && canAccessPath(zone.extraPath)
                    ? '暂无待办'
                    : '无权限或暂无入口'
              }}
            </p>
          </div>
          <el-button
            v-if="zone.extraPath && canAccessPath(zone.extraPath)"
            class="zone-extra"
            text
            type="primary"
            @click="goPath(zone.extraPath, zone.extraQuery)"
          >
            {{ zone.extraLabel }}
          </el-button>
        </el-card>
      </el-col>
    </el-row>

    <RankingsPanel />

    <el-card ref="alertQueueRef" class="page-card queue-card" shadow="never">
      <template #header>
        <div class="page-card-head">
          <div class="page-card-head__meta">
            <div class="page-card-head__title">
              <span class="title"
                >告警明细<HelpTip
                  content="按严重程度排序；上方分区对齐资金 / 履约 / 设备 / 进件待办。"
                  aria-label="告警明细说明"
              /></span>
            </div>
          </div>
          <div class="page-card-head__actions">
            <el-checkbox v-model="showZeroLinks">分区显示 0 待办</el-checkbox>
            <!-- 进件入口只保留上方「进件待办」区卡的「进件工作台」，避免告警头再放一颗同文案按钮 -->
          </div>
        </div>
      </template>

      <div class="table-toolbar">
        <!-- 表头计数须随筛选变：仅紧急时显筛选后条数并给出明细总量分母，
             勿仍报全量明细数与下方实际行数对不上 -->
        <span class="table-meta"
          >待处理明细 {{ listHydrated ? filteredActions.length : '…' }} 条<template
            v-if="listHydrated && severityFilter === 'urgent'"
            >（紧急 {{ urgentActionCount }} / 明细共 {{ sortedActions.length }}）</template
          >（按严重程度排序；明细为重点抽样，单类/总量有上限，分类总数以上方计数为准）</span
        >
        <el-input
          v-model="queueKeyword"
          clearable
          placeholder="标题 / 详情 / 设备 / 会话 / 工单 / 订单…"
          style="width: 260px"
          @keyup.enter="searchQueue"
          @clear="searchQueue"
        />
        <el-radio-group v-model="severityFilter" size="small">
          <el-radio-button value="all">全部</el-radio-button>
          <el-radio-button value="urgent">仅紧急</el-radio-button>
        </el-radio-group>
      </div>

      <div class="table-scroll">
        <div class="table-scroll-inner">
          <CrudTable
            :table="queueCrud"
            class="action-table"
            :actions="queueRowActions"
            :action-width="88"
            :show-refresh="false"
            :empty-text="queueEmptyText"
            @action="onQueueAction"
          >
            <el-table-column
              label="优先级"
              width="92"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">
                <el-tag :type="priority(row.severity).tag" effect="light" size="small">
                  {{ priority(row.severity).label }}
                </el-tag>
              </template>
            </el-table-column>
            <el-table-column
              label="类型"
              width="110"
              align="center"
              class-name="col-status"
              label-class-name="col-status"
            >
              <template #default="{ row }">{{ typeLabel(row.type) }}</template>
            </el-table-column>
            <el-table-column prop="title" label="标题" min-width="140" class-name="col-text" />
            <el-table-column label="关联" min-width="160" class-name="col-text">
              <template #default="{ row }">{{ contextLabel(row) }}</template>
            </el-table-column>
            <el-table-column prop="detail" label="详情" min-width="220" class-name="col-text" />
          </CrudTable>
        </div>
      </div>
    </el-card>
  </div>
</template>

<script setup lang="ts">
import { yuanText } from '@/utils/display';
import { computed, onMounted, ref, watch, type ComponentPublicInstance } from 'vue';
import { Refresh, Right } from '@element-plus/icons-vue';
import { ElMessage } from 'element-plus';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useNavAccess } from '@/composables/useNavAccess';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { displayLabel } from '@aicabinet/shared-dict';
import { displayBizNo } from '@aicabinet/shared-uni/format';
import type { OpsWorkbench, PageResult } from '@aicabinet/shared-types';
import { UI_COPY } from '@aicabinet/shared-uni/ui-copy';
import { buildTodayBandLinks, sumTodayBandLinks, type TodayBandLink } from './dashboardTodayBand';

import InlineNotice from '@/components/InlineNotice.vue';
import RankingsPanel from '@/components/dashboard/RankingsPanel.vue';
interface OpsStats {
  deviceTotal?: number;
  deviceOnline?: number;
  revenueTodayCents?: number;
  sessionActive?: number;
  lowStockSkuCount?: number;
  nearExpiryLotCount?: number;
  /** 待下架（临期下架）任务数，目标页 /replenishment?tab=expiry 现成可定位 */
  pullOffOpenCount?: number;
  /**
   * 已过期批次数：库存健康页维度只有 ALL/STOCKOUT/LOW/NEAR_EXPIRY，
   * 无过期维度可定位，暂不入顶部带（勿发明死链）；待目标页新增维度后再加 chip。
   */
  expiredLotCount?: number;
}

interface OpsActionItem {
  type: string;
  severity?: string;
  title: string;
  detail?: string;
  deviceId?: string;
  sessionId?: string;
  ticketId?: string;
  skuId?: string;
  /** 与 shared-types OpsWorkbench.actionItems 对齐（补货未上柜超时的 taskId 是出库单号，可能为 string） */
  taskId?: number | string;
  /** 分账异常关联订单号（后端 DTO 新增，可选；旧响应缺失时不透传 keyword） */
  orderId?: number | string;
  /** 对账差异日期 / 渠道（后端 DTO 新增，可选；旧响应缺失时不透传） */
  reconDate?: string;
  channel?: string;
  createdAt?: string;
  dueAt?: string;
}

type QuickLink = TodayBandLink;

const { router, canAccessPath, goPath } = useNavAccess();
const loading = ref(false);
/** 首屏未拉完前勿展示「0 / 运行正常」，避免与异常中心真实待办数闪错 */
const listHydrated = ref(false);
/**
 * 🔴 2026-11-10 审计 §7#7：首屏加载失败时 listHydrated 不得置真——原实现在 finally
 * 无条件置真，stats 初始 {} ⇒ KPI 渲染假 0（今日营收 ¥0.00 / 在线率 0.0%）。
 * 失败且从未成功加载时置 workbenchFailed，KPI 占位显「加载失败」而非假数据。
 */
const workbenchFailed = ref(false);
/**
 * R2-A11：聚合接口降级后「部分成功」曾渲染假 0 —— stats 失败但 workbench 成功时
 * stats={} ⇒ KPI 显示 0 台/0 元；异常数接口失败 ⇒ 待处理显示 0。分项标记，失败显「—」。
 */
const statsFailed = ref(false);
const exceptionCountFailed = ref(false);
const statsNoPerm = ref(false);
/** workbench/进件计数部分失败：待办总数不完整，禁止报「运行正常」 */
const workbenchMissing = ref(false);
const onboardFailed = ref(false);
const exceptionNoPerm = ref(false);
const kpiPendingLabel = computed(() =>
  workbenchFailed.value ? '加载失败，请点右上「刷新」重试' : UI_COPY.loading
);
const kpiPendingShort = computed(() => (workbenchFailed.value ? '加载失败' : '加载中'));
const loadSeq = createLoadSeq();
/** loading 在途数（清理不受过时守卫影响，防遮罩卡死） */
let dashboardLoadingInflight = 0;
const stats = ref<OpsStats>({});
const workbench = ref<OpsWorkbench | null>(null);
const openExceptionCount = ref(0);
const showZeroLinks = ref(false);
const severityFilter = ref<'all' | 'urgent'>('all');
const queueKeyword = ref('');
/** 告警明细卡（顶部「紧急明细」chip 点击后滚动定位到此处） */
const alertQueueRef = ref<ComponentPublicInstance | null>(null);
const onboardPending = ref(0);
/**
 * 工作台聚合接口未覆盖的待处理队列（审批/反馈/提现/余额退款/发票）：
 * 此前这些队列只在各自页面可见，不进工作台计数，运营不点进去就不知道有待办
 * （审批待办尤其如此：框架无角标，待审单可长期无人处理）。
 * 计数走各列表接口 size=1 取 total（与进件待办同模式），下钻带同状态筛选；
 * 无入口权限不请求、不计未知；请求失败/缺 total 记 unknown，禁止假 0 报正常。
 */
type QueueCount = { count: number; unknown: boolean };
const queueCounts = ref<Record<string, QueueCount>>({});
const queueCount = (key: string): QueueCount =>
  queueCounts.value[key] ?? { count: 0, unknown: true };
/** 数据口径标签（演示/生产）；null = 尚未确认，加载完成后失败也必须明示 */
const dataScopeLabel = ref<string | null>(null);
/** 已成功加载后刷新全失败：屏幕上是旧数据，必须挂过期标记而非冒充今日快照 */
const staleData = ref(false);

const quickLinks = computed<QuickLink[]>(() => [
  {
    label: '异常中心',
    count: openExceptionCount.value,
    unknown: exceptionCountFailed.value,
    path: '/exceptions',
    query: { status: 'UNRESOLVED' }
  },
  {
    label: '待审争议',
    count: workbench.value?.openDisputes || 0,
    unknown: workbenchMissing.value,
    path: '/disputes',
    query: { status: 'OPEN' }
  },
  {
    label: '超时待支付',
    count: workbench.value?.pendingUnpaidOrders || 0,
    unknown: workbenchMissing.value,
    path: '/orders',
    query: { status: 'PENDING', overdue: '1' }
  },
  {
    label: '停售货柜',
    // 与后端 deployedSalesCounts 同口径：只算投放柜锁机，下钻带同筛选
    count: workbench.value?.devicesSalesLocked || 0,
    unknown: workbenchMissing.value,
    path: '/devices',
    query: { salesLocked: 'true', lifecycleStatus: 'DEPLOYED' }
  },
  {
    // 工作台离线只算投放柜（后端 countOfflineDevices 限 lifecycle=DEPLOYED，
    // 在库/退役柜不计）；档案页默认全量，故标注口径且跳转带同筛选，避免 3 vs 4 对不上
    label: '投放柜离线',
    count: workbench.value?.offlineDevices || 0,
    unknown: workbenchMissing.value,
    path: '/devices',
    query: { online: 'OFFLINE', lifecycleStatus: 'DEPLOYED' }
  },
  {
    // 与后端 pendingMerchantRepairRequests 同口径（source=MERCHANT 且 OPEN、设备范围下推）；
    // 无维修工单查看权限回 null 未统计，下钻预置同筛选落到这批申请。
    label: '商户维修申请',
    count: workbench.value?.pendingMerchantRepairRequests || 0,
    unknown: workbenchMissing.value || workbench.value?.pendingMerchantRepairRequests == null,
    path: '/repair-tickets',
    query: { source: 'MERCHANT', status: 'OPEN' }
  },
  {
    label: '缺货柜/SKU',
    // 与 countLowStock（投放柜 · quantity <= low_threshold，含断货）对齐；勿用 LOW（会排除 qty=0）
    // lifecycleStatus=DEPLOYED 必须与库存健康默认筛选一致，避免「有数点进却空」
    count: stats.value.lowStockSkuCount || workbench.value?.lowStockItems || 0,
    // stats 与 workbench 任一成功即有数（同源 countLowStock）；两者都缺才未统计
    unknown: workbenchMissing.value && (statsFailed.value || statsNoPerm.value),
    path: '/stock-health',
    // dimension=ALL 会混入临期行，与缺货计数口径不符；SHORTAGE 为后端/目标页新增维度
    query: { dimension: 'SHORTAGE', lifecycleStatus: 'DEPLOYED' }
  },
  {
    label: '临期批次',
    count: stats.value.nearExpiryLotCount || 0,
    unknown: statsFailed.value || statsNoPerm.value,
    path: '/stock-health',
    query: { dimension: 'NEAR_EXPIRY', lifecycleStatus: 'DEPLOYED' }
  },
  {
    label: '待下架任务',
    count: stats.value.pullOffOpenCount || 0,
    unknown: statsFailed.value || statsNoPerm.value,
    path: '/replenishment',
    // 临期下架 tab 的行即待下架任务，与 pullOffOpenCount 同口径
    query: { tab: 'expiry' }
  },
  {
    label: '补货任务',
    count: workbench.value?.pendingReplenishments || 0,
    unknown: workbenchMissing.value,
    path: '/replenishment',
    // 勿跳 tab=routes（全部历史路线）；fulfillment + OPEN 为后端复合状态
    // （PENDING+IN_PROGRESS），目标页消费 status 筛选
    query: { tab: 'fulfillment', status: 'OPEN' }
  },
  {
    label: '异常会话',
    count: workbench.value?.staleSessions || 0,
    unknown: workbenchMissing.value,
    path: '/sessions',
    query: { stuck: '1' }
  },
  {
    label: '对账差异',
    // 后端域受限回 null（未统计）而非假 0；count 占位 0 不进顶部合计，分区显未统计
    count: workbench.value?.reconciliationMismatches || 0,
    unknown: workbenchMissing.value || workbench.value?.reconciliationMismatches == null,
    path: '/reconciliation',
    query: { status: 'MISMATCH' }
  },
  {
    label: '分账异常',
    count: workbench.value?.splitExceptions || 0,
    unknown: workbenchMissing.value,
    path: '/merchants',
    // 与后端 splitExceptions 同口径（FAILED/WECHAT_FAILED/LEDGER_ONLY）；
    // 只带 tab 会落到全部 20 条，计数 9 条无从定位。
    query: { tab: 'splits', status: 'EXCEPTION' }
  },
  {
    label: '未上柜超时',
    count: workbench.value?.inTransitOverdue || 0,
    unknown: workbenchMissing.value,
    // 卡片可见性走 canAccessPath() ⇒ 必须给拆分后的子页（transit 属「领货与调拨」子页）；
    // 旧入口 /warehouse 没有菜单登记项，会被 fail-closed 整卡隐藏。
    path: '/warehouse/fulfillment',
    query: { tab: 'transit', overdue: '1' }
  },
  {
    // 本人（超管为全部）待审审批任务，含采购/库存调整/盘点差异/入库等审批流事项；
    // 计数=收件箱 pendingTaskCount，下钻即待办列表本身
    label: '审批待办',
    count: queueCount('approval').count,
    unknown: queueCount('approval').unknown,
    path: '/approval-inbox'
  },
  {
    label: '待审提现',
    count: queueCount('merchantWithdraw').count,
    unknown: queueCount('merchantWithdraw').unknown,
    path: '/merchant-withdraw',
    query: { tab: 'withdraws', status: 'PENDING_REVIEW' }
  },
  {
    label: '线长待审提现',
    count: queueCount('lineWithdraw').count,
    unknown: queueCount('lineWithdraw').unknown,
    path: '/line-managers',
    query: { tab: 'withdraws', status: 'PENDING_REVIEW' }
  },
  {
    label: '待审余额退款',
    count: queueCount('balanceRefund').count,
    unknown: queueCount('balanceRefund').unknown,
    path: '/balance-refunds',
    query: { status: 'PENDING_REVIEW' }
  },
  {
    label: '待回复反馈',
    count: queueCount('feedback').count,
    unknown: queueCount('feedback').unknown,
    path: '/feedback',
    query: { status: 'PENDING' }
  },
  {
    label: '待开票',
    count: queueCount('invoicePending').count,
    unknown: queueCount('invoicePending').unknown,
    path: '/invoices',
    query: { status: 'PENDING' }
  },
  {
    // 待红冲与待开票是两个状态、两个动作，分开计数分开下钻，勿合并后只跳一个状态
    label: '待红冲发票',
    count: queueCount('invoiceRedFlush').count,
    unknown: queueCount('invoiceRedFlush').unknown,
    path: '/invoices',
    query: { status: 'RED_FLUSH_PENDING' }
  },
  {
    // SKU 诊断待评审：计数=sku-review status=PENDING total，下钻同筛选
    label: 'SKU诊断待评审',
    count: queueCount('skuReviewPending').count,
    unknown: queueCount('skuReviewPending').unknown,
    path: '/sku-review',
    query: { status: 'PENDING' }
  },
  {
    // 月结草稿：计数=close-sheets status=DRAFT total（仓范围下推），下钻同筛选
    label: '月结草稿',
    count: queueCount('closeSheetDraft').count,
    unknown: queueCount('closeSheetDraft').unknown,
    path: '/warehouse/monthly-close-sheets',
    query: { status: 'DRAFT' }
  },
  {
    // 设备租金逾期：后端 overdue=1 与欠租锁柜同判据（宽限配置），下钻同筛选
    label: '设备租金逾期',
    count: queueCount('rentalOverdue').count,
    unknown: queueCount('rentalOverdue').unknown,
    path: '/device-rental',
    query: { overdue: '1' }
  },
  {
    // 场地租金逾期：后端 overdue=1（UNPAID 且账期早于当前月），下钻同筛选
    label: '场地租金逾期',
    count: queueCount('siteRentOverdue').count,
    unknown: queueCount('siteRentOverdue').unknown,
    path: '/org-sites',
    query: { tab: 'bills', overdue: '1' }
  }
]);

const accessibleQuickLinks = computed(() =>
  quickLinks.value.filter((item) => canAccessPath(item.path))
);

function filterZone(labels: string[]) {
  const set = new Set(labels);
  const list = accessibleQuickLinks.value.filter((item) => set.has(item.label));
  if (showZeroLinks.value) return list;
  // 未统计行保留展示（显「未统计」），否则分区只剩其余 0 行会被读成正常
  return list.filter((item) => item.count > 0 || item.unknown);
}

const workZones = computed(() => {
  const fund = filterZone([
    '超时待支付',
    '对账差异',
    '分账异常',
    '待审提现',
    '线长待审提现',
    '待审余额退款',
    '待开票',
    '待红冲发票',
    '设备租金逾期',
    '场地租金逾期'
  ]);
  const fulfill = filterZone([
    '审批待办',
    '待审争议',
    '待回复反馈',
    '异常中心',
    '异常会话',
    '补货任务',
    '未上柜超时',
    'SKU诊断待评审',
    '月结草稿'
  ]);
  const device = filterZone([
    '停售货柜',
    '投放柜离线',
    '商户维修申请',
    '缺货柜/SKU',
    '临期批次',
    '待下架任务'
  ]);
  const onboard: QuickLink[] = canAccessPath('/merchant-onboarding')
    ? [
        {
          label: '进件待办',
          count: onboardPending.value,
          unknown: onboardFailed.value,
          path: '/merchant-onboarding',
          query: { status: 'SUBMITTED' }
        }
      ].filter((item) => showZeroLinks.value || item.count > 0 || item.unknown)
    : [];
  return [
    {
      key: 'fund',
      title: '资金异常',
      hint: '支付超时 · 对账 · 分账 · 提现退款 · 发票',
      items: fund,
      total: fund.reduce((s, i) => s + i.count, 0),
      extraPath: '/finance',
      extraLabel: '经营毛利分析',
      extraQuery: undefined as Record<string, string> | undefined
    },
    {
      key: 'fulfill',
      title: '履约异常',
      hint: '审批 · 争议 · 反馈 · 异常会话 · 补货 · 未上柜',
      items: fulfill,
      // 异常中心 count 已含 openExceptionCount，勿再加一次（否则角标双计）
      total: fulfill.reduce((s, i) => s + i.count, 0),
      extraPath: '/exceptions',
      extraLabel: '异常中心',
      extraQuery: { status: 'UNRESOLVED' }
    },
    {
      key: 'device',
      title: '设备运维',
      hint: '停售 · 离线 · 缺货临期',
      items: device,
      total: device.reduce((s, i) => s + i.count, 0),
      extraPath: '/devices',
      extraLabel: '柜机档案',
      extraQuery: undefined
    },
    {
      key: 'onboard',
      title: '进件待办',
      hint: '微信 / 支付宝 / 支付分',
      items: onboard,
      total: onboard.reduce((s, i) => s + i.count, 0),
      extraPath: '/merchant-onboarding',
      extraLabel: '进件工作台',
      extraQuery: undefined
    }
  ];
});

function actionTargetPath(row: OpsActionItem) {
  switch (row.type) {
    case 'DISPUTE':
      return '/disputes';
    case 'SESSION_STALE':
      return '/sessions';
    case 'LOW_STOCK':
      // MA-279：goAction 实际跳 /stock-health（ops:stock-health:list）；
      // 判据必须与跳转同源，否则有 ops:stock-health:list 的人看不到按钮、
      // 有 ops:replenishment:list 的人点进去却被路由拦下（铁律：深链路径与菜单登记同源）。
      return '/stock-health';
    case 'REPLENISHMENT':
      return '/replenishment';
    case 'IN_TRANSIT_OVERDUE':
      // canHandleAction() 用 canAccessPath() 判是否出「查看」按钮 ⇒ 旧入口 /warehouse
      // 会因无菜单登记被判无权，导致这类行静默丢掉操作按钮。
      return '/warehouse/fulfillment';
    case 'RECON_MISMATCH':
    case 'RECONCILIATION_MISMATCH':
      return '/reconciliation';
    case 'SPLIT_EXCEPTION':
      return '/merchants';
    case 'DEVICE_OFFLINE':
    default:
      return '/devices';
  }
}

function canHandleAction(row: OpsActionItem) {
  return canAccessPath(actionTargetPath(row));
}

/** 全体投放柜在线数（stats.deviceOnline，含停售在线）；stats 失败/无权限/字段缺失显未统计，勿假 0 */
const deployedOnlineText = computed(() =>
  statsFailed.value || statsNoPerm.value || stats.value.deviceOnline == null
    ? '未统计'
    : String(stats.value.deviceOnline)
);
const onlineRate = computed<number | null>(() => {
  const total = stats.value.deviceTotal;
  const online = stats.value.deviceOnline;
  // 分母为 0（无投放柜）/字段缺失 ⇒ 在线率不存在，显未统计而非假 0.0%
  if (total == null || online == null || total <= 0 || online > total) return null;
  return (online / total) * 100;
});
const todayBandUnknown = computed(
  () =>
    workbenchMissing.value ||
    onboardFailed.value ||
    exceptionCountFailed.value ||
    // stats 失败/403 ⇒ 缺货/临期/待下架计数缺失（chip 显 0 被滤掉），总数同样不完整
    statsFailed.value ||
    statsNoPerm.value ||
    // 对账域受限回 null：有对账入口却未统计，总数缺对账一类，勿报完整/运行正常
    (canAccessPath('/reconciliation') &&
      workbench.value != null &&
      workbench.value.reconciliationMismatches == null) ||
    // 商户维修申请无查看权限回 null：有维修入口却未统计，总数缺这一类，勿报完整
    (canAccessPath('/repair-tickets') &&
      workbench.value != null &&
      workbench.value.pendingMerchantRepairRequests == null) ||
    // 审批/反馈/提现/退款/发票任一队列计数失败（无入口的队列不请求、不记未知）：
    // 总数缺该类，勿报完整/运行正常
    Object.values(queueCounts.value).some((item) => item.unknown)
);

/**
 * 顶部带列全所有非零分类（按处置优先级排序），总数与 chip 同源求和，
 * 保证「今日需处理 N = 各分类 chip 合计」。进件待办无权限时不进 chip、
 * 也不计入总数（旧实现总数无条件加 onboardPending，与 chip 口径可不一致）。
 */
const priorityLinks = computed(() =>
  buildTodayBandLinks(
    accessibleQuickLinks.value,
    canAccessPath('/merchant-onboarding')
      ? {
          label: '进件待办',
          count: onboardPending.value,
          unknown: onboardFailed.value,
          path: '/merchant-onboarding',
          query: { status: 'SUBMITTED' }
        }
      : null
  )
);

const totalIssues = computed(() => sumTodayBandLinks(priorityLinks.value));

const sortedActions = computed(() => {
  // 与顶部 chip 同权限口径：无目标页入口的分类行不展示（旧实现只藏「查看」按钮，
  // 行内容照显，且紧急计数会含顶部总数已排除的分类，两处对不上）
  const items = [...(workbench.value?.actionItems || [])].filter((row) =>
    canHandleAction(row as OpsActionItem)
  ) as OpsActionItem[];
  return items.sort((a, b) => {
    const diff = priority(b.severity).score - priority(a.severity).score;
    if (diff !== 0) return diff;
    // 同级按到期/SLA 时间升序（后端已按 dueAt 排，前端勿用标题重排把最逾期的挤到后面）
    const dueTime = (v?: string) => {
      const t = v ? Date.parse(v) : Number.NaN;
      return Number.isFinite(t) ? t : Number.POSITIVE_INFINITY;
    };
    const dueA = dueTime(a.dueAt);
    const dueB = dueTime(b.dueAt);
    if (dueA !== dueB) return dueA - dueB;
    return (a.title || '').localeCompare(b.title || '');
  });
});

const urgentActionCount = computed(
  () => sortedActions.value.filter((row) => priority(row.severity).score >= 3).length
);

const filteredActions = computed(() => {
  let rows =
    severityFilter.value === 'urgent'
      ? sortedActions.value.filter((row) => priority(row.severity).score >= 3)
      : sortedActions.value;
  const kw = queueKeyword.value.trim().toLowerCase();
  if (kw) {
    rows = rows.filter((row) =>
      [
        row.title,
        row.detail,
        typeLabel(row.type),
        contextLabel(row),
        row.deviceId,
        row.sessionId,
        row.ticketId,
        row.skuId,
        row.taskId,
        row.orderId,
        row.reconDate,
        row.channel
      ]
        .join(' ')
        .toLowerCase()
        .includes(kw)
    );
  }
  return rows;
});

function searchQueue() {
  void queueCrud.search();
}

const queueEmptyText = computed(() => {
  if (workbenchMissing.value) return '待办明细未统计（工作台接口加载失败）';
  if (queueKeyword.value.trim() && sortedActions.value.length) {
    return `未找到与「${queueKeyword.value.trim()}」相关的告警明细，可清空关键词查看全部`;
  }
  // 仅紧急筛选下无行 ≠ 运行正常：明细里可能还有非紧急待办
  if (severityFilter.value === 'urgent' && sortedActions.value.length) {
    return `暂无紧急明细（明细共 ${sortedActions.value.length} 条）`;
  }
  if (todayBandUnknown.value) return '暂无告警明细（部分待办未统计，不能确认运行正常）';
  return '运行正常，暂无待处理异常';
});

/** 行主键：告警行无唯一 id，用业务字段拼装（本表无多选，仅保证行渲染稳定） */
function queueRowKey(row: OpsActionItem): string {
  // 对账/分账行无设备/工单 id 且标题相同，只拼业务字段会撞 key（行复用/渲染错位），
  // 详情（含日期/订单号）+ 时间一并入 key。
  return [
    row.type,
    row.deviceId,
    row.sessionId,
    row.ticketId,
    row.skuId,
    row.taskId,
    row.orderId,
    row.reconDate,
    row.channel,
    row.title,
    row.detail,
    row.createdAt,
    row.dueAt
  ]
    .map((part) => part ?? '')
    .join('|');
}

// 告警明细无独立分页接口（数据来自工作台聚合 workbench.actionItems），fetchPage 做前端切片；
// 首查依赖 load() 的聚合结果，故 autoLoad:false，待 load() 成功后显式 queueCrud.load()
const queueCrud = useCrudTable<OpsActionItem>({
  rowKey: queueRowKey,
  autoLoad: false,
  pageSize: 10,
  fetchPage: async ({ page, size }) => {
    const start = page * size;
    const items = filteredActions.value.slice(start, start + size);
    // 须回传全量 total；纯数组会被 normalizeListPage 当成「本页条数=total」，导致无法翻页
    return { items, total: filteredActions.value.length };
  }
});

const KNOWN_ACTION_TYPES = new Set([
  'DISPUTE',
  'SESSION_STALE',
  'LOW_STOCK',
  'REPLENISHMENT',
  'IN_TRANSIT_OVERDUE',
  'RECON_MISMATCH',
  'RECONCILIATION_MISMATCH',
  'SPLIT_EXCEPTION',
  'DEVICE_OFFLINE'
]);

function queueRowActions(row: OpsActionItem): CrudRowAction[] {
  if (!canHandleAction(row)) return [];
  // 未知类型且无设备号时 goAction 无处可跳，勿显点了没反应的「查看」
  if (!KNOWN_ACTION_TYPES.has(row.type) && !row.deviceId) return [];
  return [{ key: 'handle', label: '查看', icon: Right, type: 'primary' }];
}

function onQueueAction({ row }: { key: string; row: OpsActionItem }) {
  goAction(row);
}

watch(severityFilter, () => {
  // 紧急筛选切换后回到第一页并重切
  void queueCrud.search();
});
watch(queueKeyword, () => {
  // 本地聚合数据即时过滤：计数与行同源，避免输入中途计数先变、行未变
  void queueCrud.search();
});
watch(filteredActions, (list) => {
  // 聚合数据刷新后保持页码；页码越界回退到最后一页（对齐旧 clamp 行为）
  const maxPage = Math.max(1, Math.ceil(list.length / queueCrud.size) || 1);
  if (queueCrud.page > maxPage) {
    queueCrud.page = maxPage;
    void queueCrud.load();
  }
});

function priority(severity = '') {
  const s = severity.toUpperCase();
  if (s === 'CRITICAL' || s === 'HIGH') return { score: 3, label: '紧急', tag: 'danger' as const };
  if (s === 'MEDIUM') return { score: 2, label: '较高', tag: 'warning' as const };
  return { score: 1, label: '一般', tag: 'info' as const };
}

function typeLabel(type = '') {
  return displayLabel('ops_alert_type', type, '其他告警');
}

function contextLabel(row: OpsActionItem) {
  const parts: string[] = [];
  if (row.deviceId) parts.push(`设备 ${row.deviceId}`);
  if (row.sessionId) parts.push(`会话 ${shortId(row.sessionId)}`);
  if (row.ticketId) parts.push(`工单 ${shortId(row.ticketId)}`);
  // 补货未上柜超时已按出库单聚合：taskId = outboundId
  if (row.type === 'IN_TRANSIT_OVERDUE' && row.taskId != null) {
    parts.push(`出库单 ${row.taskId}`);
  } else if (row.type === 'REPLENISHMENT' && row.taskId != null) {
    parts.push(`补货任务 ${row.taskId}`);
  } else if (row.skuId) {
    parts.push(`SKU ${row.skuId}`);
  }
  if (row.orderId != null && row.orderId !== '') parts.push(`订单 ${row.orderId}`);
  if (row.reconDate) parts.push(`对账日 ${row.reconDate}`);
  return parts.length ? parts.join(' · ') : '无';
}

/**
 * 会话号 / 工单号是运营排查时的**查询凭据**，必须与详情页口径一致：
 * `DeviceDetailView.vue`（会话）与 `RepairTicketsView.vue`（工单详情）都展示**完整号**。
 * 旧实现 `shortBizNo(id, 10, id)` 截末尾 10 位，运营把列表里的号拿到详情页搜不到
 * （与 merchant-mp `orders.vue:475` 同类缺陷）；此处只做纯数字归一化，不再截断。
 */
function shortId(id: string) {
  return displayBizNo(id, id);
}

function goQuick(item: QuickLink) {
  const query = item.query
    ? Object.fromEntries(
        Object.entries(item.query).filter((entry): entry is [string, string] => !!entry[1])
      )
    : undefined;
  goPath(item.path, query);
}

/** 顶部「紧急明细」chip：切到仅紧急筛选（watch 负责回第一页重切）并滚动到告警明细 */
function goUrgentActions() {
  severityFilter.value = 'urgent';
  alertQueueRef.value?.$el?.scrollIntoView({ behavior: 'smooth', block: 'start' });
}

function goExceptions() {
  goPath('/exceptions', { status: 'UNRESOLVED' });
}

function goDevicesByOnlineRate() {
  const offline = workbench.value?.offlineDevices || 0;
  // 与 KPI 仅投放柜口径一致，避免点进含 INBOUND 孤儿柜
  goPath('/devices', {
    lifecycleStatus: 'DEPLOYED',
    ...(offline > 0 ? { online: 'OFFLINE' } : { online: 'ONLINE' })
  });
}

function queryOf(row: OpsActionItem): Record<string, string> {
  const q: Record<string, string> = {};
  if (row.deviceId) q.deviceId = row.deviceId;
  if (row.sessionId) q.sessionId = row.sessionId;
  if (row.ticketId) q.ticketId = row.ticketId;
  return q;
}

/** 可选定位字段透传：缺失/空串不带参数，勿把 undefined/空值写进 query 误筛 */
function optQuery(key: string, value: string | number | undefined): Record<string, string> {
  return value == null || value === '' ? {} : { [key]: String(value) };
}

function goAction(row: OpsActionItem) {
  if (!canHandleAction(row)) {
    ElMessage.warning('无访问权限');
    return;
  }
  const q = queryOf(row);
  switch (row.type) {
    case 'DISPUTE':
      router.push({ path: '/disputes', query: { status: 'OPEN', ...q } });
      return;
    case 'SESSION_STALE':
      // Do not force SHOPPING — stale scan covers WAITING_UPLOAD / RECOGNIZING / SETTLING.
      router.push({ path: '/sessions', query: { stuck: '1', ...q } });
      return;
    case 'LOW_STOCK':
      // 与缺货 chip 同口径（SHORTAGE + 投放柜），并透传 deviceId/skuId 定位到该行，
      // 勿只带 deviceId 落到全部维度混入临期行
      router.push({
        path: '/stock-health',
        query: {
          dimension: 'SHORTAGE',
          lifecycleStatus: 'DEPLOYED',
          ...optQuery('deviceId', row.deviceId),
          ...optQuery('skuId', row.skuId)
        }
      });
      return;
    case 'REPLENISHMENT':
      // 有 taskId 按 keyword 精确定位该任务；无 taskId 退化为待处理复合状态，
      // 勿跳 tab=routes 落全部历史路线
      router.push({
        path: '/replenishment',
        query:
          row.taskId == null || row.taskId === ''
            ? { tab: 'fulfillment', status: 'OPEN' }
            : { tab: 'fulfillment', keyword: String(row.taskId) }
      });
      return;
    case 'IN_TRANSIT_OVERDUE':
      // taskId 即出库单号，透传 outboundId 定位；deviceId 一并保留收窄到该柜
      router.push({
        path: '/warehouse/fulfillment',
        query: {
          tab: 'transit',
          overdue: '1',
          ...optQuery('outboundId', row.taskId),
          ...optQuery('deviceId', row.deviceId)
        }
      });
      return;
    case 'RECON_MISMATCH':
    case 'RECONCILIATION_MISMATCH':
      router.push({
        path: '/reconciliation',
        query: {
          status: 'MISMATCH',
          ...optQuery('date', row.reconDate),
          ...optQuery('channel', row.channel)
        }
      });
      return;
    case 'SPLIT_EXCEPTION':
      router.push({
        path: '/merchants',
        query: {
          tab: 'splits',
          status: 'EXCEPTION',
          ...optQuery('deviceId', row.deviceId),
          ...optQuery('keyword', row.orderId)
        }
      });
      return;
    case 'DEVICE_OFFLINE':
      if (row.deviceId) {
        router.push(`/devices/${encodeURIComponent(row.deviceId)}`);
        return;
      }
      // 无 deviceId 退化跳转须与投放柜离线计数同口径，勿混入在库/退役离线柜
      router.push({
        path: '/devices',
        query: { online: 'OFFLINE', lifecycleStatus: 'DEPLOYED' }
      });
      return;
    default:
      if (row.deviceId) router.push(`/devices/${encodeURIComponent(row.deviceId)}`);
  }
}

async function fetchWorkbenchBundle() {
  try {
    // 聚合接口：一次请求返回 stats + workbench + 待处理异常数
    const bundle = await api.request<{
      stats: OpsStats;
      workbench: OpsWorkbench;
      openExceptionCount: number;
    }>(AdminEndpoints.workbenchBundle, 'GET');
    return {
      s: bundle.stats || null,
      wb: bundle.workbench || null,
      // 字段缺失/非数字 ⇒ 异常数未统计（ex=null 走失败态），勿 || 0 假报无异常
      ex:
        typeof bundle.openExceptionCount === 'number' && Number.isFinite(bundle.openExceptionCount)
          ? ({ total: bundle.openExceptionCount } as PageResult<{ exceptionId: string }>)
          : null,
      statsStatus: null,
      exStatus: null
    };
  } catch {
    // 兼容降级：窄权限角色可能对 stats/workbench 403；勿互相拖垮
    let statsStatus: number | null = null;
    let exStatus: number | null = null;
    const [s, wb, ex] = await Promise.all([
      api.request<OpsStats>(AdminEndpoints.stats, 'GET').catch((e: { status?: number }) => {
        statsStatus = e?.status ?? null;
        return null;
      }),
      api.request<OpsWorkbench>(AdminEndpoints.workbench, 'GET').catch(() => null),
      canAccessPath('/exceptions')
        ? api
            .request<PageResult<{ exceptionId: string }>>(
              AdminEndpoints.exceptionsList(
                new URLSearchParams({ unresolved: '1', page: '0', size: '1' })
              ),
              'GET'
            )
            .catch((e: { status?: number }) => {
              exStatus = e?.status ?? null;
              return null;
            })
        : Promise.resolve(null)
    ]);
    // size=1 只为取 total：缺 total 时按未统计处理，禁止 ex.total||0 假报无异常
    const validEx = ex && typeof ex.total === 'number' && Number.isFinite(ex.total) ? ex : null;
    return { s, wb, ex: validEx, statsStatus, exStatus };
  }
}

async function loadOnboardPending(seq: number) {
  if (!canAccessPath('/merchant-onboarding')) {
    onboardPending.value = 0;
    onboardFailed.value = false;
    return;
  }
  try {
    const data = await api.request<
      { status?: string }[] | { items?: { status?: string }[]; total?: number }
    >(AdminEndpoints.merchantOnboardingSubmittedCount, 'GET');
    // 快速连点刷新时旧进件响应不得覆盖新一轮计数/失败态
    if (!loadSeq.isCurrent(seq)) return;
    // 请求 size=1 只为取 total：响应缺 total（或退化为数组）时 items 长度是截断值，
    // 当总数会把进件待办封顶成 1，必须按未统计处理而非假计数
    if (Array.isArray(data) || typeof data?.total !== 'number' || !Number.isFinite(data.total)) {
      onboardPending.value = 0;
      onboardFailed.value = true;
      return;
    }
    onboardPending.value = Math.max(0, data.total);
    onboardFailed.value = false;
  } catch {
    if (!loadSeq.isCurrent(seq)) return;
    onboardPending.value = 0;
    onboardFailed.value = true;
  }
}

async function loadQueueCounts(seq: number) {
  const listTotal = async (url: string): Promise<QueueCount> => {
    try {
      const data = await api.request<{ total?: number }>(url, 'GET');
      // size=1 只为取 total：缺 total 按未统计，禁止拿截断 items 长度冒充总数
      if (typeof data?.total !== 'number' || !Number.isFinite(data.total)) {
        return { count: 0, unknown: true };
      }
      return { count: Math.max(0, data.total), unknown: false };
    } catch {
      return { count: 0, unknown: true };
    }
  };
  const byStatus = (status: string) => new URLSearchParams({ page: '0', size: '1', status });
  const defs: { key: string; path: string; load: () => Promise<QueueCount> }[] = [
    {
      key: 'approval',
      path: '/approval-inbox',
      load: async () => {
        try {
          const data = await api.request<{ pendingTaskCount?: number }>(
            AdminEndpoints.approvalsInbox(1),
            'GET'
          );
          if (
            typeof data?.pendingTaskCount !== 'number' ||
            !Number.isFinite(data.pendingTaskCount)
          ) {
            return { count: 0, unknown: true };
          }
          return { count: Math.max(0, data.pendingTaskCount), unknown: false };
        } catch {
          return { count: 0, unknown: true };
        }
      }
    },
    {
      key: 'merchantWithdraw',
      path: '/merchant-withdraw',
      load: () => listTotal(AdminEndpoints.merchantWithdrawsList(byStatus('PENDING_REVIEW')))
    },
    {
      key: 'lineWithdraw',
      path: '/line-managers',
      load: () => listTotal(AdminEndpoints.lineWithdrawsList(byStatus('PENDING_REVIEW')))
    },
    {
      key: 'balanceRefund',
      path: '/balance-refunds',
      load: () => listTotal(AdminEndpoints.balanceRefundsList(byStatus('PENDING_REVIEW')))
    },
    {
      key: 'feedback',
      path: '/feedback',
      load: () => listTotal(AdminEndpoints.feedbackList(byStatus('PENDING')))
    },
    {
      key: 'invoicePending',
      path: '/invoices',
      load: () => listTotal(AdminEndpoints.invoicesList(byStatus('PENDING')))
    },
    {
      key: 'invoiceRedFlush',
      path: '/invoices',
      load: () => listTotal(AdminEndpoints.invoicesList(byStatus('RED_FLUSH_PENDING')))
    },
    {
      key: 'skuReviewPending',
      path: '/sku-review',
      load: () => listTotal(AdminEndpoints.growthSkuReviewList(byStatus('PENDING')))
    },
    {
      key: 'closeSheetDraft',
      path: '/warehouse/monthly-close-sheets',
      load: () => listTotal(AdminEndpoints.warehouseCloseSheets(byStatus('DRAFT')))
    },
    {
      // 设备租金账单分页 1-based 历史例外：page=1
      key: 'rentalOverdue',
      path: '/device-rental',
      load: () =>
        listTotal(
          AdminEndpoints.rentalBills(new URLSearchParams({ page: '1', size: '1', overdue: '1' }))
        )
    },
    {
      // 场地租金账单分页 1-based 历史例外：page=1
      key: 'siteRentOverdue',
      path: '/org-sites',
      load: () =>
        listTotal(
          AdminEndpoints.siteRentBillsList(
            new URLSearchParams({ page: '1', size: '1', overdue: '1' })
          )
        )
    }
  ];
  const entries = await Promise.all(
    defs.map(async (def) => {
      // 无入口权限：不请求、不计未知（与进件待办同口径），卡片本就被权限过滤隐藏
      if (!canAccessPath(def.path)) return [def.key, { count: 0, unknown: false }] as const;
      return [def.key, await def.load()] as const;
    })
  );
  // 快速连点刷新时旧响应不得覆盖新一轮计数
  if (!loadSeq.isCurrent(seq)) return;
  queueCounts.value = Object.fromEntries(entries);
}

async function loadDataScope(seq: number) {
  try {
    const scope = await api.request<{
      demoData?: boolean;
      mockEnabled?: boolean;
      label?: string;
    }>(AdminEndpoints.dataScope, 'GET');
    if (!loadSeq.isCurrent(seq)) return;
    // 仅后端明确「生产口径」且非演示/模拟才不展示横幅；演示、其它标签、未标注均警告
    // （此前任一非空 label 都隐藏，后端新增非生产标签会被吞掉）
    const demo = scope?.demoData === true || scope?.mockEnabled === true;
    dataScopeLabel.value = demo
      ? scope?.label || '演示数据'
      : scope?.label === '生产口径'
        ? null
        : scope?.label || '数据口径未标注';
  } catch {
    if (!loadSeq.isCurrent(seq)) return;
    dataScopeLabel.value = '数据口径未确认（口径接口加载失败）';
  }
}

async function load(opts?: { silent?: boolean }) {
  const seq = loadSeq.begin();
  void loadDataScope(seq);
  dashboardLoadingInflight += 1;
  loading.value = true;
  let landed = false;
  try {
    let { s, wb, ex, statsStatus, exStatus } = await fetchWorkbenchBundle();
    // 登录刚进页时偶发 token/网关未就绪，静默重试一次，避免误报「加载失败」
    if (!s && !wb) {
      await new Promise((r) => setTimeout(r, 450));
      if (!loadSeq.isCurrent(seq)) return;
      ({ s, wb, ex, statsStatus, exStatus } = await fetchWorkbenchBundle());
    }
    if (!loadSeq.isCurrent(seq)) return;
    if (!s && !wb) {
      // 首屏失败必须给信号（silent 只豁免「已成功后的静默刷新」）；从未成功则标失败态（§7#7）
      if (!opts?.silent || !listHydrated.value) {
        ElMessage.warning('工作台暂无数据，请稍后点刷新重试');
      }
      if (!listHydrated.value) workbenchFailed.value = true;
      // 保留上次成功数据，避免刷新失败把 KPI 闪成 0；但必须挂过期标记
      if (listHydrated.value) staleData.value = true;
      return;
    }
    stats.value = s || {};
    // R3-A-R3-4：403（无权限）≠ 加载失败 —— 分开呈现，不把权限缺失误报成故障
    statsFailed.value = !s && statsStatus !== 403;
    statsNoPerm.value = statsStatus === 403;
    // 异常计数 403 也算未知：有异常页入口却拿不到计数时，顶部总数缺了异常中心一类，
    // 勿以「无权限」豁免后报完整总数/运行正常（无入口时 canAccessPath 守卫仍不计未知）
    exceptionCountFailed.value = !ex && canAccessPath('/exceptions');
    exceptionNoPerm.value = exStatus === 403 || !canAccessPath('/exceptions');
    workbench.value = wb;
    workbenchMissing.value = !wb;
    openExceptionCount.value = ex?.total || 0;
    landed = true;
    workbenchFailed.value = false;
    staleData.value = false;
    // 聚合数据落位后重切告警明细（保持页码，越界由 filteredActions watch 兜底回退）
    void queueCrud.load();
    await Promise.all([loadOnboardPending(seq), loadQueueCounts(seq)]);
  } catch (e) {
    if (!loadSeq.isCurrent(seq)) return;
    if (!opts?.silent || !listHydrated.value) {
      ElMessage.error(e instanceof Error ? e.message : '加载失败，请重试');
    }
    if (!listHydrated.value) workbenchFailed.value = true;
    if (listHydrated.value) staleData.value = true;
  } finally {
    dashboardLoadingInflight = Math.max(0, dashboardLoadingInflight - 1);
    if (dashboardLoadingInflight === 0) loading.value = false;
    // 🔴 只有数据真落位才置真（§7#7）：原实现 finally 无条件置真，首屏失败时
    // stats={} ⇒ KPI 渲染假 0。失败保持占位 + workbenchFailed 文案。
    if (loadSeq.isCurrent(seq) && landed) listHydrated.value = true;
  }
}

onMounted(() => load({ silent: true }));
</script>

<style scoped>
.workbench {
  min-width: 0;
}
.data-scope-alert {
  margin-bottom: var(--space-3);
}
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
.page-card-head__actions {
  display: flex;
  gap: var(--space-2);
  align-items: center;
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
.today-band {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: var(--space-2);
  margin-bottom: var(--space-3);
  padding: var(--space-2) var(--space-3);
  border: 1px solid var(--layout-border);
  border-radius: 10px;
  background: var(--el-fill-color-light);
  font-size: var(--admin-font-size-table);
}
.today-band__label {
  font-weight: 600;
}
.today-band__total {
  font-size: var(--font-size-lg, 16px);
  color: var(--danger);
}
.today-band__partial {
  color: var(--el-color-warning);
  font-size: var(--admin-font-size-sm);
  font-weight: 600;
}
.today-band__chip--urgent {
  color: var(--danger);
  border-color: color-mix(in srgb, var(--danger) 45%, var(--layout-border));
}
.today-band__ok {
  color: var(--layout-muted);
}
.today-band__chip {
  border: 1px solid var(--layout-border);
  background: var(--el-fill-color-blank);
  border-radius: 999px;
  padding: var(--space-1) 10px;
  cursor: pointer;
  font-size: var(--admin-font-size-sm);
  color: var(--layout-text);
}
.today-band__chip:hover,
.today-band__chip:focus-visible {
  border-color: var(--el-color-primary);
  outline: none;
}
.today-band__chip strong {
  color: var(--danger);
}
.zone-row {
  margin-top: var(--space-3);
}
.zone-card {
  height: 100%;
  margin-bottom: var(--space-3);
}
.zone-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-2);
}
.zone-title {
  font-weight: 600;
  font-size: var(--admin-font-size-menu);
}
.zone-hint {
  margin-top: 2px;
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.zone-links {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-height: 96px;
}
.zone-link {
  display: flex;
  justify-content: space-between;
  align-items: center;
  width: 100%;
  border: 1px solid var(--layout-border);
  background: var(--el-fill-color-blank);
  border-radius: var(--radius-tag);
  padding: var(--space-2) 10px;
  cursor: pointer;
  font-size: var(--admin-font-size-table);
  color: var(--layout-text);
}
.zone-link:hover {
  border-color: color-mix(in srgb, var(--app-primary, var(--brand)) 40%, var(--layout-border));
}
.zone-link.warn strong {
  color: var(--danger);
}
.zone-link strong {
  font-size: var(--font-size-lg, 16px);
}
.zone-empty {
  margin: 0;
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
}
.zone-extra {
  margin-top: var(--space-2);
  padding: 0;
}
.queue-card {
  margin-top: var(--space-1);
  /* 紧急 chip 滚动定位时与吸顶头留间距 */
  scroll-margin-top: var(--space-3);
}
.stats-row {
  margin-bottom: var(--space-1);
}
.stat-tile {
  background: var(--el-fill-color-light);
  border: 1px solid var(--layout-border);
  border-radius: 10px;
  padding: var(--space-3) 14px;
  height: 100%;
  box-sizing: border-box;
  text-align: center;
}
.stat-tile.is-clickable {
  cursor: pointer;
  transition:
    border-color 0.15s ease,
    box-shadow 0.15s ease;
}
.stat-tile.is-clickable:hover,
.stat-tile.is-clickable:focus-visible {
  border-color: color-mix(in srgb, var(--app-primary, var(--brand)) 45%, var(--layout-border));
  box-shadow: 0 0 0 2px color-mix(in srgb, var(--app-primary, var(--brand)) 18%, transparent);
  outline: none;
}
.stat-tile.warn {
  border-color: color-mix(in srgb, var(--danger) 35%, var(--layout-border));
}
.stat-tile.warn .stat-value {
  color: var(--danger);
}
.stat-label {
  font-size: var(--admin-font-size-hint);
  color: var(--layout-muted);
}
.stat-value {
  font-size: var(--admin-font-size-display-lg);
  font-weight: 700;
  margin-top: 6px;
  line-height: 1.2;
  color: var(--layout-text);
}
.stat-hint {
  font-size: var(--admin-font-size-sm);
  color: var(--layout-muted);
  margin-top: var(--space-2);
}
.table-toolbar {
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--space-3);
  flex-wrap: wrap;
  margin: var(--space-2) 0 var(--space-3);
}
.table-meta {
  font-size: var(--admin-font-size-table);
  color: var(--layout-muted);
}
.action-table :deep(th.col-text > .cell),
.action-table :deep(td.col-text > .cell) {
  text-align: center;
}
</style>
