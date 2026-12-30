<template>
  <view class="alerts-page">
    <view class="nav-place" :style="navPlaceStyle">
      <app-nav-bar title="待办" home-url="/pages/home/home" />
    </view>
    <OfflineBar />
    <!-- 第六轮收口：P0 离线/停售未确认告警置顶，可一键确认（停补报/短信兜底） -->
    <IncidentAlertAckSection ref="incidentSection" />
    <view v-if="deviceChips.length" class="device-tab-bar">
      <app-underline-tabs
        :items="deviceTabItems"
        :value="deviceFilter"
        layout="scroll"
        @change="setAlertDeviceFilter"
      />
    </view>
    <view class="kpi-grid">
      <view
        role="button"
        class="kpi-card dispute"
        :class="{ active: categoryFilter === 'dispute' }"
        hover-class="kpi-card-hover"
        aria-label="审核待办"
        @click="toggleKpi('dispute')"
      >
        <text class="n">{{ counts.disputes }}</text>
        <text class="l">审核</text>
      </view>
      <view
        role="button"
        class="kpi-card offline"
        :class="{ active: categoryFilter === 'offline' }"
        hover-class="kpi-card-hover"
        aria-label="故障待办"
        @click="toggleKpi('offline')"
      >
        <text class="n">{{ counts.offline }}</text>
        <text class="l">故障</text>
      </view>
      <view
        role="button"
        class="kpi-card stock"
        :class="{ active: categoryFilter === 'stock' }"
        hover-class="kpi-card-hover"
        aria-label="库存待办"
        @click="toggleKpi('stock')"
      >
        <text class="n">{{ counts.lowStock }}</text>
        <text class="l">库存</text>
      </view>
      <view
        role="button"
        class="kpi-card expiry"
        :class="{ active: categoryFilter === 'expiry' }"
        hover-class="kpi-card-hover"
        aria-label="临期待办"
        @click="toggleKpi('expiry')"
      >
        <text class="n">{{ counts.expiry }}</text>
        <text class="l">临期</text>
      </view>
    </view>

    <view v-if="dismissedCount > 0" class="dismissed-bar">
      <text class="dismissed-text"
        >已暂不显示 {{ dismissedCount }} 条待办（30 天内本设备不再展示）</text
      >
      <text
        role="button"
        class="dismissed-restore"
        aria-label="恢复已隐藏待办"
        @click="restoreDismissedTodos"
        >恢复显示</text
      >
    </view>

    <view
      v-if="locateDeviceId && !loading && !items.some((a) => a.deviceId === locateDeviceId)"
      class="partial-bar"
    >
      <text class="partial-text"
        >未在待办中找到通知对应的柜机 {{ locateDeviceId }}，可能已处理</text
      >
      <text
        role="button"
        class="partial-retry"
        @click="
          locateDeviceId = '';
          deviceFilter = '';
        "
        >查看全部</text
      >
    </view>
    <view v-if="partialFailureText" class="partial-bar">
      <text class="partial-text">{{ partialFailureText }}</text>
      <text role="button" class="partial-retry" aria-label="重试加载待办" @click="load">重试</text>
    </view>
    <view v-if="exceptionsTruncationText" class="partial-bar">
      <text class="partial-text">{{ exceptionsTruncationText }}</text>
      <text
        v-if="canLoadMoreExceptions"
        role="button"
        class="partial-retry"
        aria-label="加载更多异常待办"
        @click="loadMoreExceptions"
        >{{ loadingMoreExceptions ? '加载中…' : '加载更多' }}</text
      >
    </view>
    <view v-if="workbenchTruncationText" class="partial-bar">
      <text class="partial-text">{{ workbenchTruncationText }}</text>
    </view>

    <list-skeleton v-if="loading && !items.length" :rows="3" label="待办" />
    <error-state v-else-if="error && !items.length" :title="error" @retry="load" />
    <view v-else>
      <view v-for="a in visibleItems" :key="todoItemKey(a)" class="swipe-wrap">
        <view v-if="!isTodoProtected(a)" class="swipe-actions">
          <view
            role="button"
            class="swipe-delete"
            aria-label="暂不显示待办"
            @click.stop="confirmDeleteTodo(a)"
          >
            暂不显示
          </view>
        </view>
        <view
          class="card alert-card"
          :class="{ 'is-swiping': swipeKey === todoItemKey(a) }"
          :style="cardSwipeStyle(a)"
          hover-class="alert-card-hover"
          role="button"
          @touchstart="onTouchStart($event, a)"
          @touchmove="onTouchMove($event, a)"
          @touchend="onTouchEnd(a)"
          @touchcancel="onTouchEnd(a)"
          @click="handleCardClick(a)"
        >
          <view class="card-head">
            <text v-if="showTypeTag(a)" class="tag" :class="tagClass(a.type)">{{
              a.typeLabel
            }}</text>
            <text v-else class="card-head-spacer"></text>
            <text v-if="a.updatedAt" class="card-time"
              >更新 {{ formatDateTimeShort(a.updatedAt) }}</text
            >
          </view>
          <text class="title">{{ sanitizeNotifyTitle(a.title) }}</text>
          <text v-if="a.deviceId" class="meta">柜机 {{ deviceLabel(a.deviceId) }}</text>
          <text v-if="a.detail" class="meta">{{ sanitizeNotifyTitle(a.detail) }}</text>
          <text v-if="a.dueAt" class="meta due" :class="{ overdue: isOverdue(a.dueAt) }">{{
            dueText(a.dueAt)
          }}</text>
          <text v-if="a.severity" class="meta sev">优先级 {{ severityText(a.severity) }}</text>
          <text v-if="actionHint(a)" class="action app-link-chevron">{{ actionHint(a) }}</text>
          <!-- 2026-12-17 按钮收敛：resolve-btn 裸 button → app-button primary（block 默认通栏）。
               · 原 margin-top:14rpx 由宿主类 .resolve-row 保留（页面 CSS 只能命中 app-button 的宿主节点，
                 写不进组件内部的 .app-btn）。
               · 圆角由 --radius-card(24rpx) 归一到组件默认 panel(16rpx)——这正是本次要消掉的差异。
               · @click.stop 不变：组件 emit 的就是原生 click 事件对象，修饰符照常生效。 -->
          <app-button
            v-if="canResolveInventory && a.exceptionId && isInventoryException(a.type)"
            class="resolve-row"
            :label="resolvingInventory ? '处理中…' : '完成库存核对'"
            :loading="resolvingInventory"
            :disabled="resolvingInventory"
            @click.stop="resolveInventory(a)"
          />
        </view>
      </view>
      <empty-state
        v-if="!visibleItems.length"
        kind="alerts"
        icon="/static/menu/check-circle.png"
        :title="emptyTitle"
        :hint="emptyHint"
      >
        <!-- 柜机筛选的柜已无待办时 chip 不再渲染，必须给清除入口，否则列表被藏空无处恢复 -->
        <app-button v-if="deviceFilter" label="查看全部柜机待办" @click="deviceFilter = ''" />
        <app-button v-else-if="categoryFilter" label="查看全部" @click="categoryFilter = ''" />
        <app-button v-else label="查看柜机" @click="goDevices" />
      </empty-state>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onShow, onPullDownRefresh } from '@dcloudio/uni-app';
import { showError, showSuccess, showLongError } from '@/utils/notify';
import { computed, ref, watch } from 'vue';
import OfflineBar from '@/components/OfflineBar.vue';
import IncidentAlertAckSection from '@/components/IncidentAlertAckSection.vue';
import { readFilterMemory, writeFilterMemory } from '@/utils/filter-memory';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { getMerchantUserId, hasPerm, merchantApi, isMerchantLoggedIn } from '@/utils/merchant-api';
import {
  nextExceptionMaxPages,
  OPEN_EXCEPTIONS_DEFAULT_MAX_PAGES,
  OPEN_EXCEPTIONS_MAX_PAGES_CAP
} from '@/utils/exception-pages';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import { useAutoRefresh } from '@/composables/use-auto-refresh';
import { getPreferredDeviceId } from '@/utils/preferred-device';
import { getOrgFilter } from '@/utils/org-filter';
import { orgDeviceScope, keepRowsInOrg } from '@/utils/org-scope';
import { promptText } from '@/utils/text-prompt';
import { getLastAlertsTabBadge, setAlertsTabBadge } from '@/utils/todo-badge';
import { consumeAlertsKpiHandoff } from '@/utils/alerts-kpi-handoff';
import {
  countTodoCategories,
  matchTodoKpiCategory,
  mergeTodoItems,
  sortTodoItems,
  todoBadgeAfterLoad,
  todoBadgeCount,
  todoExceptionsTruncationText,
  todoPartialFailureText,
  todoWorkbenchTruncationText,
  type TodoKpiKey
} from '@/utils/todo-list';
import { formatDateTimeShort, sanitizeNotifyTitle } from '@aicabinet/shared-uni/format';
import { getCustomNavPlaceStyle } from '@aicabinet/shared-uni/status-bar';
import {
  clearDismissedTodos,
  countDismissedTodos,
  dismissTodoItem,
  filterDismissedTodos,
  todoItemKey
} from '@/utils/todo-dismiss';

const navPlaceStyle = getCustomNavPlaceStyle();
const incidentSection = ref<InstanceType<typeof IncidentAlertAckSection> | null>(null);
const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const canViewAlerts = computed(() => hasPerm(me.value, 'merchant:alerts:view'));
const canResolveInventory = computed(() => hasPerm(me.value, 'merchant:inventory:view'));

const loading = ref(true);
const error = ref('');
let lastPermUnknownToastAt = 0;
const preferredId = ref('');
type AlertRow = {
  type: string;
  typeLabel: string;
  title: string;
  detail: string;
  deviceId?: string;
  ticketId?: string;
  exceptionId?: string;
  dueAt?: string;
  severity?: string;
  updatedAt?: string;
};
const items = ref<AlertRow[]>([]);
let loadSeq = 0;
/** 部分数据源失败明示（逐源点名）；空串=四源全成功 */
const partialFailureText = ref('');
/** 异常待办超过分页预算（每状态 300 条起）的截断明示，含服务端总数 */
const exceptionsTruncationText = ref('');
/** 工作台/临期明细封顶明示（后端不回 truncated，前端按服务端计数比对） */
const workbenchTruncationText = ref('');
/** 异常分页预算：默认每状态 3 页，点「加载更多」升档，硬上限见 exception-pages */
const exceptionMaxPages = ref(OPEN_EXCEPTIONS_DEFAULT_MAX_PAGES);
const exceptionsTruncated = ref(false);
const loadingMoreExceptions = ref(false);
const canLoadMoreExceptions = computed(
  () => exceptionsTruncated.value && exceptionMaxPages.value < OPEN_EXCEPTIONS_MAX_PAGES_CAP
);
/** 上次成功加载的账号：换账号后旧列表/角标下限不得串到新账号 */
let loadedUserId: number | null = null;
/** 上次已对外发布的角标数：部分失败时角标不得因少报而下降 */
let lastBadgeCount = 0;
/** 已暂不显示（本地隐藏、未过期）的待办条数：>0 时页面顶部展示「恢复显示」。 */
const dismissedCount = ref(0);

/**
 * 不可隐藏的待办：高优先级（HIGH/CRITICAL）与设备/资金/争议类风险待办——这些必须处理完成后
 * 由服务端自动消单，不允许商户在本设备上「暂不显示」掉。
 */
const PROTECTED_SEVERITIES = new Set(['HIGH', 'CRITICAL']);
const PROTECTED_TODO_TYPES = new Set([
  'DISPUTE',
  'DEVICE_OFFLINE',
  'DEVICE_FAULT',
  'SALES_LOCKED',
  'UPLOAD_STUCK',
  'BALANCE_INSUFFICIENT',
  'SETTLEMENT_FAILED',
  'JIANGYI_AUTO_RESTOCK_SYNC_FAIL',
  'JIANGYI_MULTI_SHELF_FAIL'
]);

function isTodoProtected(a: AlertRow): boolean {
  if (PROTECTED_SEVERITIES.has(String(a.severity || '').toUpperCase())) return true;
  return PROTECTED_TODO_TYPES.has(String(a.type || '').toUpperCase());
}

/** 右滑暂不显示：一次只允许展开一张卡片；隐藏按稳定键落本设备 storage，刷新不复活。 */
const SWIPE_DELETE_WIDTH = 76; // px ≈ 152rpx，满足删除热区 ≥ 88rpx
const swipeKey = ref('');
const swipeOffset = ref(0);
let touchStartX = 0;
let touchStartY = 0;
let touchBaseOffset = 0;
let touchLocked: 'x' | 'y' | null = null;
let swipeMoved = false;

function touchPoint(e: unknown): { clientX: number; clientY: number } | null {
  const ev = e as {
    touches?: Array<{ clientX?: number; clientY?: number }>;
    changedTouches?: Array<{ clientX?: number; clientY?: number }>;
  };
  const t = ev?.touches?.[0] || ev?.changedTouches?.[0];
  if (!t || typeof t.clientX !== 'number' || typeof t.clientY !== 'number') return null;
  return { clientX: t.clientX, clientY: t.clientY };
}

function cardSwipeStyle(a: AlertRow) {
  const offset = swipeKey.value === todoItemKey(a) ? swipeOffset.value : 0;
  return { transform: `translateX(${offset}px)` };
}

function onTouchStart(e: unknown, a: AlertRow) {
  const t = touchPoint(e);
  if (!t) return;
  touchStartX = t.clientX;
  touchStartY = t.clientY;
  touchBaseOffset = swipeKey.value === todoItemKey(a) ? swipeOffset.value : 0;
  touchLocked = null;
  swipeMoved = false;
}

function onTouchMove(e: unknown, a: AlertRow) {
  // 受保护待办不允许滑出隐藏区（按钮已隐藏，滑动也直接忽略，避免空白位移）
  if (isTodoProtected(a)) return;
  const t = touchPoint(e);
  if (!t) return;
  const dx = t.clientX - touchStartX;
  const dy = t.clientY - touchStartY;
  if (!touchLocked) {
    if (Math.abs(dx) < 8 && Math.abs(dy) < 8) return;
    touchLocked = Math.abs(dx) > Math.abs(dy) ? 'x' : 'y';
  }
  if (touchLocked !== 'x') return;
  swipeMoved = true;
  swipeKey.value = todoItemKey(a);
  swipeOffset.value = Math.max(-SWIPE_DELETE_WIDTH, Math.min(0, touchBaseOffset + dx));
}

function onTouchEnd(a: AlertRow) {
  if (touchLocked === 'x') {
    const open = swipeOffset.value < -SWIPE_DELETE_WIDTH / 2;
    swipeKey.value = open ? todoItemKey(a) : '';
    swipeOffset.value = open ? -SWIPE_DELETE_WIDTH : 0;
  } else {
    swipeKey.value = '';
    swipeOffset.value = 0;
  }
  touchLocked = null;
}

function handleCardClick(a: AlertRow) {
  if (swipeMoved) {
    swipeMoved = false;
    return;
  }
  if (swipeKey.value === todoItemKey(a)) {
    swipeKey.value = '';
    swipeOffset.value = 0;
    return;
  }
  handleItem(a);
}

function confirmDeleteTodo(a: AlertRow) {
  if (isTodoProtected(a)) {
    uni.showModal({
      title: '该待办不可隐藏',
      content: '该待办涉及设备/资金/争议风险，需处理完成后自动消失。',
      showCancel: false,
      confirmText: '我知道了'
    });
    return;
  }
  const key = todoItemKey(a);
  uni.showModal({
    title: '暂不显示待办',
    content:
      '确认将这条待办暂不显示吗？30 天内本设备不再展示该条，不影响柜机实际状态与平台处理；可在页面顶部「恢复显示」找回。',
    confirmText: '暂不显示',
    success: (res) => {
      if (!res.confirm) return;
      dismissTodoItem(key);
      items.value = items.value.filter((i) => todoItemKey(i) !== key);
      dismissedCount.value = countDismissedTodos();
      lastBadgeCount = todoBadgeCount(items.value);
      setAlertsTabBadge(lastBadgeCount);
      swipeKey.value = '';
      swipeOffset.value = 0;
      showSuccess('已暂不显示');
    }
  });
}

function restoreDismissedTodos() {
  uni.showModal({
    title: '恢复已隐藏待办',
    content: `确认恢复显示已隐藏的 ${dismissedCount.value} 条待办吗？`,
    confirmText: '恢复显示',
    success: (res) => {
      if (!res.confirm) return;
      clearDismissedTodos();
      dismissedCount.value = 0;
      void load();
    }
  });
}

// 筛选记忆（2026-12-24 推广 filter-memory）：类别/柜机切走再回来不重置；
// 首页 KPI 交接（consumeAlertsKpiHandoff）优先级高于记忆，onShow 时覆盖。
const ALERTS_FILTER_KEY = 'merchant_alerts_filter';
const savedAlertsFilter = readFilterMemory<{ category: string; deviceId: string }>(
  ALERTS_FILTER_KEY
);
const deviceFilter = ref(savedAlertsFilter.deviceId || '');
/** 消息中心 DEVICE/ALERT 定位键（中危 52）：未命中明示，不冒充已定位 */
const locateDeviceId = ref('');
/** 点四卡筛下方列表；再点同一卡取消 */
const categoryFilter = ref<TodoKpiKey | ''>(
  (['dispute', 'offline', 'stock', 'expiry'] as const).includes(
    savedAlertsFilter.category as TodoKpiKey
  )
    ? (savedAlertsFilter.category as TodoKpiKey)
    : ''
);
watch([categoryFilter, deviceFilter], () => {
  writeFilterMemory(ALERTS_FILTER_KEY, {
    category: categoryFilter.value,
    deviceId: deviceFilter.value
  });
});
const deviceNames = ref<Record<string, string>>({});

const deviceChips = computed(() => {
  const ids = new Set<string>();
  for (const a of items.value) {
    if (a.deviceId) ids.add(a.deviceId);
  }
  return [...ids].map((id) => ({ deviceId: id, label: deviceNames.value[id] || id }));
});

const deviceTabItems = computed(() => [
  { key: '', label: '全部' },
  ...deviceChips.value.map((c) => ({ key: c.deviceId, label: c.label }))
]);

function setAlertDeviceFilter(key: string) {
  deviceFilter.value = key;
}

function deviceLabel(deviceId?: string) {
  if (!deviceId) return '';
  // 映射不到柜名时明示为编号，不把编码冒充柜名（模板前缀为「柜机 」）
  return deviceNames.value[deviceId] || `编号 ${deviceId}`;
}

function matchDeviceFilter(deviceId?: string) {
  // 全部：不过滤；选中某柜：只计该柜（无柜归属只出现在「全部」，避免切换 chip 数字不动）
  if (!deviceFilter.value) return true;
  return !!deviceId && deviceId === deviceFilter.value;
}

const deviceFilteredItems = computed(() =>
  items.value.filter((a) => matchDeviceFilter(a.deviceId))
);

const visibleItems = computed(() => {
  const rows = deviceFilteredItems.value;
  const filtered = !categoryFilter.value
    ? rows
    : rows.filter((a) => matchTodoKpiCategory(a.type, categoryFilter.value as TodoKpiKey));
  // 默认排序：逾期 > 截止 > 优先级（utils/todo-list.ts:sortTodoItems）
  return sortTodoItems(filtered);
});

/** 四卡数字只跟柜机 chip，不跟类别筛选（避免点卡后其它卡变 0） */
const counts = computed(() => countTodoCategories(deviceFilteredItems.value));

/**
 * 空态诚实口径（M-18）：筛选只在已加载范围内，截断时筛空不得报「该类暂无」，
 * 未加载的待办里可能就有该类/该柜的条目。
 */
const emptyTitle = computed(() => {
  if ((categoryFilter.value || deviceFilter.value) && exceptionsTruncated.value)
    return '已加载范围内暂无符合筛选的待办';
  return categoryFilter.value ? '该类暂无待办' : '暂无待办事项';
});
const emptyHint = computed(() => {
  if ((categoryFilter.value || deviceFilter.value) && exceptionsTruncated.value)
    return canLoadMoreExceptions.value
      ? '异常待办未全部加载，可点上方「加载更多」后再筛，或取消筛选查看已加载待办'
      : '异常待办已达单次加载上限，未加载部分可能含符合筛选的待办，请先处理后刷新';
  return categoryFilter.value
    ? '再点上方卡片可取消筛选'
    : '争议、离线、低库存与临期告警都会集中显示在这里';
});

function isOverdue(dueAt?: string) {
  if (!dueAt) return false;
  const t = new Date(dueAt).getTime();
  return Number.isFinite(t) && t < Date.now();
}

function dueText(dueAt?: string) {
  if (!dueAt) return '';
  const d = new Date(dueAt);
  if (Number.isNaN(d.getTime())) return `时限 ${dueAt}`;
  // MA-566：统一东八区口径（与其它页 formatDateTimeShort 一致），不用设备本地时区
  const label = formatDateTimeShort(dueAt);
  return isOverdue(dueAt) ? `已超时 · ${label}` : `截止 ${label}`;
}

function severityText(sev?: string) {
  const s = String(sev || '').toUpperCase();
  if (s === 'HIGH' || s === 'CRITICAL') return '高';
  if (s === 'MEDIUM') return '中';
  if (s === 'LOW') return '低';
  return sev || '';
}

/**
 * 2026-11-10：类型标签与标题常常同义（「开门超时」/「开门超时」、「柜机离线」/「柜机离线」），
 * 两个都渲染时同一句话在一条卡片里出现两遍。标题已表达含义时不再重复出标签。
 */
function showTypeTag(a: AlertRow) {
  const label = String(a.typeLabel || '').trim();
  if (!label) return false;
  return label !== sanitizeNotifyTitle(a.title || '').trim();
}

function tagClass(type: string) {
  const t = String(type || '').toUpperCase();
  if (t === 'DISPUTE' || t.startsWith('RECOGNITION')) return 'dispute';
  if (
    t === 'DEVICE_OFFLINE' ||
    t === 'DEVICE_FAULT' ||
    t === 'SALES_LOCKED' ||
    t === 'UPLOAD_STUCK'
  )
    return 'offline';
  if (t === 'DOOR_OPEN_TOO_LONG') return 'offline';
  if (t === 'LOW_STOCK' || t === 'REPLENISHMENT' || t === 'REPLENISHMENT_REQUIRED') return 'stock';
  if (t === 'EXPIRY') return 'expiry';
  return 'default';
}

function actionHint(item: { type: string; deviceId?: string; ticketId?: string }) {
  const type = String(item.type || '').toUpperCase();
  // 「无权限=看不见」：无争议查看权限时入口不出现争议字样（点击走柜机详情）
  if (type === 'DISPUTE') {
    if (!hasPerm(me.value, 'merchant:disputes:list')) return item.deviceId ? '查看柜机' : '';
    return item.ticketId ? '去处理争议' : '查看争议';
  }
  if (type.startsWith('RECOGNITION')) {
    if (!hasPerm(me.value, 'merchant:disputes:list')) return item.deviceId ? '查看柜机' : '';
    return item.deviceId ? '查看柜机' : '查看争议';
  }
  // 临期下架由运营发起（pull_off 任务），商户端只看柜机；无柜机时把状态写在入口上而不是骗他点
  if (type === 'EXPIRY') return item.deviceId ? '查看柜机' : '待运营安排下架';
  // 2026-12-09：随页面改名同步（原「发起补货」→「临时补货」）
  if (type === 'LOW_STOCK') return '去临时补货';
  if (type === 'REPLENISHMENT' || type === 'REPLENISHMENT_REQUIRED') return '去补货任务';
  if (type === 'DEVICE_OFFLINE' || type === 'DEVICE_FAULT' || type === 'SALES_LOCKED')
    return '查看柜机';
  if (item.deviceId) return '查看柜机';
  return '查看详情';
}

async function load() {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  const seq = ++loadSeq;
  // 换账号不串（M-18 核查）：页面组件跨登出存活时，旧账号列表/截断态/分页预算/
  // 角标下限必须先清，否则新账号首轮全源失败会保留旧列表冒充新账号待办。
  const currentUserId = getMerchantUserId();
  if (loadedUserId != null && currentUserId !== loadedUserId) {
    items.value = [];
    partialFailureText.value = '';
    exceptionsTruncationText.value = '';
    workbenchTruncationText.value = '';
    exceptionsTruncated.value = false;
    exceptionMaxPages.value = OPEN_EXCEPTIONS_DEFAULT_MAX_PAGES;
    lastBadgeCount = 0;
    deviceNames.value = {};
  }
  loadedUserId = currentUserId;
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return;
    seedMerchantMeDisplayCache(me);
  }
  if (seq !== loadSeq) return;
  if (!me.value) {
    seedMerchantMeDisplayCache(me);
  }
  // R3-B-R3-4/R4-B-新3：弱网不可知 ≠「无待办权限」（原分支会 switchTab 踢回首页）
  if (!meFromServer.value) {
    // R5-B5/R6-F1：写持久错误位（否则落「暂无待办」假空态）；自动刷新 10s 一轮 ⇒ toast 节流 60s。
    // 🔴 loading 必须在此复位：骨架分支渲染优先级高于 error 位，不复位则 error 卡永远出不来。
    loading.value = false;
    error.value = '网络异常，暂时无法确认待办权限，请重试';
    if (Date.now() - lastPermUnknownToastAt > 60_000) {
      lastPermUnknownToastAt = Date.now();
      showError(error.value);
    }
    return;
  }
  if (!canViewAlerts.value) {
    showError('无待办权限');
    uni.switchTab({ url: '/pages/home/home' });
    return;
  }
  preferredId.value = getPreferredDeviceId();
  // 已有列表时静默刷新，避免 Tab 切换时整页先缩成「加载中」再撑开（先小后大）
  if (!items.value.length) loading.value = true;
  error.value = '';
  // MA-554：轮询路径必须静默（auto-refresh 契约）——原 softFallback 未传 silent，弱网停在待办页
  // 每 10s 弹错误 toast；改为静默 src，并统计是否四源全失败（全失败不能落假空态抹角标）。
  let anyOk = false;
  const failedLabels: string[] = [];
  const src = async <T,>(label: string, p: Promise<T>, fb: T): Promise<T> => {
    try {
      const v = await p;
      anyOk = true;
      return v;
    } catch {
      failedLabels.push(label);
      return fb;
    }
  };
  try {
    const [wb, exceptionPage, expiryRows, deviceRows] = await Promise.all([
      src('工作台待办', merchantApi.workbench(), {
        offlineDevices: 0,
        openDisputes: 0,
        lowStockItems: 0,
        expiryAlerts: 0,
        actionItems: [] as {
          type: string;
          title: string;
          detail?: string;
          deviceId?: string;
          ticketId?: string;
          exceptionId?: string;
        }[]
      }),
      src('异常待办', merchantApi.openExceptions(100, { maxPages: exceptionMaxPages.value }), {
        items: [],
        total: 0,
        shown: 0,
        statusTotals: { OPEN: 0, PROCESSING: 0 },
        partialFailure: false,
        truncated: false
      }),
      src('临期提醒', merchantApi.expiryAlerts(), []),
      // F1-UX：柜名映射——待办卡与筛选 chips 显示柜机名称而非 12 位编码
      src('柜机信息', merchantApi.devices(), [])
    ]);
    const nameMap: Record<string, string> = {};
    for (const d of deviceRows || []) {
      if (d.deviceId && d.deviceName) nameMap[d.deviceId] = d.deviceName;
    }
    // R11-M-N4：赋值必须在 seq 判定之后——旧响应晚到会把柜名映射回写旧值
    if (seq !== loadSeq) return;
    // MA-554：四源全失败 ⇒ 保留旧 items、置 error、不调 setAlertsTabBadge（否则对外宣称「没有待办」）
    if (!anyOk) {
      error.value = '待办数据加载失败，请检查网络后重试';
      partialFailureText.value = todoPartialFailureText(failedLabels);
      return;
    }
    if ((exceptionPage as { partialFailure?: boolean }).partialFailure) {
      failedLabels.push('异常待办（部分）');
    }
    partialFailureText.value = todoPartialFailureText(failedLabels);
    // 截断与部分失败是两件事：异常源部分失败时 total 仍可能大于已取条数，两条提示都要明示
    exceptionsTruncated.value = !!exceptionPage.truncated;
    exceptionsTruncationText.value = todoExceptionsTruncationText(
      Number(exceptionPage.total ?? 0),
      Number(exceptionPage.shown ?? (exceptionPage.items || []).length),
      { canLoadMore: canLoadMoreExceptions.value }
    );
    // 工作台/临期明细封顶同样明示；对应源失败时计数不可信，不臆测截断（失败已逐源点名）
    workbenchTruncationText.value = failedLabels.includes('工作台待办')
      ? ''
      : todoWorkbenchTruncationText({
          openDisputes: wb.openDisputes,
          offlineDevices: wb.offlineDevices,
          lowStockItems: wb.lowStockItems,
          expiryAlerts: wb.expiryAlerts,
          actionItems: wb.actionItems || [],
          exceptionItems: (exceptionPage.items || []).map((a) => ({
            type: a.exceptionType,
            deviceId: a.deviceId
          })),
          expiryRowsShown: failedLabels.includes('临期提醒') ? null : (expiryRows || []).length
        });
    deviceNames.value = nameMap;
    const deduped = mergeTodoItems({
      exceptions: exceptionPage.items || [],
      actionItems: (wb.actionItems || []).map((a) => ({
        type: String(a.type || ''),
        title: String(a.title || ''),
        detail: a.detail,
        deviceId: a.deviceId,
        ticketId: a.ticketId,
        exceptionId: (a as { exceptionId?: string }).exceptionId,
        dueAt: (a as { dueAt?: string }).dueAt,
        severity: (a as { severity?: string }).severity,
        updatedAt: (a as { updatedAt?: string }).updatedAt
      })),
      expiryRows: expiryRows || []
    });
    // CB-079 档 A：待办明细按所选组织收窄；无 deviceId 的账号级条目保留（组织管不到）。
    // 设备表拉空时 fail-open 不收窄，避免接口抖动把待办整页清空。
    // 右滑删除的条目按稳定键持续过滤，10 秒自动刷新不会把已删待办拉回。
    const scope = orgDeviceScope(getOrgFilter(), deviceRows || []);
    // 切组织后旧柜机筛选不在当前组织内：筛选 chip 已不渲染该柜，继续过滤只会藏空列表
    if (deviceFilter.value && scope && !scope.has(deviceFilter.value)) {
      deviceFilter.value = '';
    }
    const dedupedInOrg = filterDismissedTodos(keepRowsInOrg(deduped, scope, (a) => a.deviceId));
    items.value = dedupedInOrg;
    dismissedCount.value = countDismissedTodos();
    // Tab 徽标走与首页同一函数（MA-030：此前两处各自算，出现同屏「60 vs 58」）；
    // 部分失败时计数是下限，角标不因少报下降。
    // previousBadge 取跨页共享的已发布角标：首页在待办页创建后更新过角标时，本地旧值会误判下限
    lastBadgeCount = todoBadgeAfterLoad({
      previousBadge: getLastAlertsTabBadge(),
      computedBadge: todoBadgeCount(dedupedInOrg),
      // 异常/工作台明细封顶截断时计数同样是下限（截断文案已明示），角标不得因此下降
      partialFailure:
        failedLabels.length > 0 || !!exceptionPage.truncated || !!workbenchTruncationText.value
    });
    setAlertsTabBadge(lastBadgeCount);
  } catch (e) {
    if (seq !== loadSeq) return;
    error.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    if (seq === loadSeq) loading.value = false;
  }
}

/** M-18：升一档分页预算重拉（硬上限 6 页/状态），不无上限拉全量。 */
async function loadMoreExceptions() {
  if (!canLoadMoreExceptions.value || loadingMoreExceptions.value || loading.value) return;
  loadingMoreExceptions.value = true;
  exceptionMaxPages.value = nextExceptionMaxPages(exceptionMaxPages.value);
  try {
    await load();
  } finally {
    loadingMoreExceptions.value = false;
  }
}

let navigating = false;
function navigateOnce(url: string) {
  if (navigating) return;
  navigating = true;
  uni.navigateTo({
    url,
    complete: () => {
      setTimeout(() => {
        navigating = false;
      }, 600);
    }
  });
}

function handleItem(item: {
  type?: string;
  deviceId?: string;
  ticketId?: string;
  exceptionId?: string;
}) {
  if (navigating) return;
  const type = String(item.type || '').toUpperCase();
  const canDisputes = hasPerm(me.value, 'merchant:disputes:list');
  if (type === 'DISPUTE') {
    // 「无权限=看不见」：无争议权限时改走柜机详情（补货员可处理柜端）
    if (!canDisputes) {
      if (item.deviceId) {
        navigateOnce(`/pages/device-detail/device-detail?id=${encodeURIComponent(item.deviceId)}`);
      }
      return;
    }
    // MA-570：透传 ticketId 深链到该工单（原丢参 → 落到默认列表，目标工单可能在第 2 页后）
    navigateOnce(
      item.ticketId
        ? `/pages/disputes/disputes?ticketId=${encodeURIComponent(item.ticketId)}`
        : '/pages/disputes/disputes'
    );
    return;
  }
  if (type.startsWith('RECOGNITION')) {
    // 识别存疑：有柜机则看柜机详情；无柜机且有争议权限才进争议列表
    if (item.deviceId) {
      navigateOnce(`/pages/device-detail/device-detail?id=${encodeURIComponent(item.deviceId)}`);
      return;
    }
    if (canDisputes) {
      navigateOnce('/pages/disputes/disputes');
    }
    return;
  }
  if (type === 'EXPIRY') {
    if (item.deviceId) {
      navigateOnce(`/pages/device-detail/device-detail?id=${encodeURIComponent(item.deviceId)}`);
      return;
    }
    showError('临期商品下架由运营安排，请联系运营');
    return;
  }
  if (type === 'REPLENISHMENT' || type === 'REPLENISHMENT_REQUIRED') {
    const q = item.deviceId ? `?deviceId=${encodeURIComponent(item.deviceId)}` : '';
    navigateOnce(`/pages/replenishment/replenishment${q}`);
    return;
  }
  if (type === 'LOW_STOCK') {
    const q = item.deviceId ? `?deviceId=${encodeURIComponent(item.deviceId)}` : '';
    navigateOnce(`/pages/self-replenish/self-replenish${q}`);
    return;
  }
  if (item.deviceId) {
    navigateOnce(`/pages/device-detail/device-detail?id=${encodeURIComponent(item.deviceId)}`);
    return;
  }
  showError('暂无跳转目标');
}

function goDevices() {
  uni.switchTab({ url: '/pages/devices/devices' });
}

/** 点四卡：筛本页列表；再点取消。具体跳转仍点下方待办行。 */
function toggleKpi(key: TodoKpiKey) {
  categoryFilter.value = categoryFilter.value === key ? '' : key;
}

function isInventoryException(type: string) {
  return ['INVENTORY_MISMATCH', 'LOW_STOCK', 'REPLENISHMENT_REQUIRED'].includes(
    String(type || '').toUpperCase()
  );
}

// 处理库存异常入口同步占门闩（覆盖填写弹窗+POST 全程）：
// 旧实现确认后才置位，弹窗期连点/多卡并发可重复提交同一条异常。
const resolvingInventory = ref(false);
async function resolveInventory(item: { exceptionId?: string; deviceId?: string }) {
  if (!item.exceptionId || resolvingInventory.value) return;
  if (!canResolveInventory.value) {
    showError('无库存处理权限');
    return;
  }
  resolvingInventory.value = true;
  try {
    const resolution = await promptText({
      title: '确认完成库存核对',
      hint: '请填写盘点结果或补货说明，便于后台留痕',
      placeholder: '填写盘点结果或补货说明',
      required: true,
      requiredMessage: '必须填写处理结果',
      maxLength: 200,
      testId: 'inventory-resolve-prompt'
    });
    if (resolution == null) return;
    await merchantApi.resolveInventoryException(item.exceptionId, resolution);
    showSuccess('库存异常已处理');
    await load();
  } catch (e) {
    showLongError(e, '处理失败');
  } finally {
    resolvingInventory.value = false;
  }
}

onShow(() => {
  navigating = false;
  // 2026-12-14：工作台「库存偏低 / 临期提醒」经 storage 交接预选类别（读后即删，不污染下次切 Tab）
  const handoff = consumeAlertsKpiHandoff();
  if (handoff) {
    categoryFilter.value = handoff.category;
    deviceFilter.value = handoff.deviceId;
    locateDeviceId.value = handoff.deviceId;
  }
  load();
  // P0 告警不走 10s 自动刷新（避免与待办四源叠加扇出），切 Tab 回来/下拉时刷新
  void incidentSection.value?.refresh();
});
onPullDownRefresh(() =>
  Promise.all([load(), incidentSection.value?.refresh()]).finally(() => uni.stopPullDownRefresh())
);

/**
 * 待办由系统持续派发（低库存 / 设备离线 / 盘点差异 / 争议），停在待办页时新任务
 * 不会自己出现 ⇒ 每 10 秒静默跟进一次。
 *
 * 与其它页不同，这里**没有「终态」可等**：空列表恰恰是「在等第一个待办」的状态，
 * 所以 shouldContinue 恒真，由 maxDurationMs 封顶（5 分钟）。切后台即停表，
 * 回前台重新计时 —— 避免用户挂机时无限烧接口。
 * load() 已有列表时不闪 loading。
 */
useAutoRefresh({
  intervalMs: 10_000,
  load,
  shouldContinue: () => true,
  maxDurationMs: 300_000,
  canRefresh: () => !loading.value && isMerchantLoggedIn()
});
</script>

<style scoped>
.alerts-page {
  min-height: 100%;
  padding: 0 0 calc(var(--gap-md) + env(safe-area-inset-bottom));
  box-sizing: border-box;
  background: var(--page-tint);
}
.nav-place {
  width: 100%;
}

.device-tab-bar {
  background: var(--card-bg);
}
.kpi-grid {
  /* 2026-12-13 CB-103 打磨：四卡从 2×2 改一行四列——原来占掉首屏约 1/3，
     第一条待办被挤到首屏外；标签本来就只有两个字（审核/故障/库存/临期），一行放得下。 */
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: var(--gap-xs);
  margin: 12rpx var(--page-gutter) var(--gap-md);
}
.kpi-card {
  border-radius: var(--radius-panel);
  padding: var(--gap-sm) var(--gap-xs);
  text-align: center;
  background: var(--card-bg);
  box-shadow: var(--shadow-card);
  /* 2026-12-14 热区可证：四卡 flex 均分，宽度不是字面量 ⇒ 补 min-width 让判据可算 */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.kpi-card-hover {
  opacity: 0.88;
  background: var(--page-bg) !important;
}
.kpi-card.active {
  border-color: var(--brand);
  box-shadow: 0 0 0 2rpx var(--brand-mist);
  background: var(--brand-soft);
}
.kpi-card .n {
  color: var(--brand-deep);
}
/* 四块统计色语义（2026-12-05 UI 审查统一）：待审核=品牌色（正常流程待办）、
   故障=红（异常才用红）、库存=橙（warning）、临期=中性灰（有提醒无异常） */
.kpi-card.dispute .n {
  color: var(--brand);
}
.kpi-card.offline .n {
  color: var(--color-neg);
}
.kpi-card.stock .n {
  color: var(--warning);
}
.kpi-card.expiry .n {
  color: var(--text-muted);
}
.n {
  font-size: var(--font-size-h2);
  font-weight: 700;
  display: block;
}
.l {
  font-size: var(--font-size-sm);
  color: var(--text-muted);
  margin-top: 4rpx;
  display: block;
}
/* 无 page-body：卡片水平 gutter 由 swipe 容器承担（对齐 M02） */
.partial-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12rpx;
  margin: 0 var(--page-gutter) 12rpx;
  padding: 12rpx 20rpx;
  border-radius: var(--radius-card);
  background: var(--warning-soft);
}
.partial-text {
  flex: 1;
  font-size: var(--font-size-xs);
  color: var(--text-muted);
}
.partial-retry {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 88rpx;
  font-size: var(--font-size-sm);
  font-weight: 600;
  color: var(--brand);
}
.dismissed-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12rpx;
  margin: 0 var(--page-gutter) 12rpx;
  padding: 12rpx 20rpx;
  border-radius: var(--radius-card);
  background: var(--brand-soft);
}
.dismissed-text {
  flex: 1;
  font-size: var(--font-size-xs);
  color: var(--text-muted);
}
.dismissed-restore {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 88rpx;
  padding: 0 4rpx;
  font-size: var(--font-size-sm);
  font-weight: 600;
  color: var(--brand);
}
.swipe-wrap {
  position: relative;
  overflow: hidden;
  margin-left: var(--page-gutter);
  margin-right: var(--page-gutter);
  margin-top: var(--gap-sm);
}
.swipe-wrap:first-child {
  margin-top: 0;
}
.swipe-actions {
  position: absolute;
  top: 0;
  right: 0;
  bottom: 0;
  display: flex;
  align-items: stretch;
}
.swipe-delete {
  width: 152rpx;
  min-width: 152rpx;
  min-height: 88rpx;
  display: flex;
  align-items: center;
  justify-content: center;
  background: var(--color-danger);
  color: var(--color-white);
  font-size: var(--font-size-sm);
  font-weight: 600;
}
.alerts-page .alert-card {
  position: relative;
  z-index: 1;
  margin: 0;
  width: 100%;
  max-width: none;
  box-sizing: border-box;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
  transition: transform 0.18s ease;
  /* 2026-12-14 热区可证（整卡可点，实际高度由内容撑开） */
  min-width: 88rpx;
  min-height: 88rpx;
}
.alert-card.is-swiping {
  transition: none;
}
.alert-card-hover {
  background: var(--page-bg) !important;
  opacity: 0.96;
}
.tag {
  font-size: var(--font-size-xs);
  padding: 4rpx 12rpx;
  border-radius: var(--radius-tag);
  margin-right: var(--gap-xs);
  pointer-events: none;
}
.tag.dispute {
  background: #f2d6d6;
  color: var(--color-danger);
}
.tag.offline {
  background: var(--color-border);
  color: var(--text-muted);
}
.tag.stock {
  background: var(--warning-soft);
  color: var(--warning);
}
.tag.expiry {
  background: var(--brand-mist);
  color: var(--brand);
}
.tag.default {
  background: var(--color-border);
  color: var(--text-muted);
}
.title {
  font-weight: 600;
  display: block;
  margin-top: var(--gap-xs);
  pointer-events: none;
}
.meta {
  display: block;
  margin-top: 6rpx;
  color: var(--text-muted);
  font-size: var(--font-size-caption);
  pointer-events: none;
}
.meta.due {
  color: var(--brand);
}
.meta.due.overdue {
  color: var(--color-danger);
  font-weight: 600;
}
.meta.sev {
  color: var(--warning);
}
.card-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12rpx;
}
.card-head-spacer {
  flex: 1;
}
.card-time {
  margin-left: auto;
  color: var(--text-subtle);
  font-size: var(--font-size-xs);
  white-space: nowrap;
  pointer-events: none;
}
.action {
  color: var(--brand);
  font-size: var(--font-size-caption);
  display: block;
  margin-top: 12rpx;
  pointer-events: none;
}
.err {
  color: var(--color-danger);
  display: block;
}
/* 2026-12-17：.resolve-btn / ::after 已随「完成库存核对」收敛到 app-button 删除（模板无引用）。
   保留的是**宿主**间距：app-button 宿主默认 inline，纵向 margin 不生效 ⇒ 显式 display:block
   再给 margin-top:14rpx（原按钮的间距），内部按钮仍按 100% 撑满宿主。 */
.resolve-row {
  display: block;
  margin-top: 14rpx;
  /* 门禁量宿主类：补显式热区（内部 lg 按钮 88rpx，宿主同高、满宽） */
  width: 100%;
  min-height: 88rpx;
}

/* KPI 字号层级：数字 40rpx/700、标签 22rpx 灰（四卡配色语义见上方 .kpi-card.dispute 等四条） */
.kpi-card .n {
  font-size: 40rpx;
  font-weight: 700;
  line-height: 1.1;
}
.kpi-card .l {
  font-size: 22rpx;
  color: var(--text-muted);
}
</style>
