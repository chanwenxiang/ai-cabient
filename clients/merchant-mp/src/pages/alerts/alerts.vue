<template>
  <view class="alerts-page">
    <view class="nav-place" :style="navPlaceStyle">
      <app-nav-bar title="待办" home-url="/pages/home/home" />
    </view>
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

    <list-skeleton v-if="loading && !items.length" :rows="3" label="待办" />
    <error-state v-else-if="error && !items.length" :title="error" @retry="load" />
    <view v-else>
      <view
        v-for="(a, i) in visibleItems"
        :key="a.exceptionId || a.ticketId || `${a.type}-${a.deviceId}-${i}`"
        class="card alert-card"
        hover-class="alert-card-hover"
        role="button"
        @click="handleItem(a)"
      >
        <text v-if="showTypeTag(a)" class="tag" :class="tagClass(a.type)">{{ a.typeLabel }}</text>
        <text class="title">{{ sanitizeNotifyTitle(a.title) }}</text>
        <text v-if="a.deviceId" class="meta">柜机 {{ deviceLabel(a.deviceId) }}</text>
        <text v-if="a.detail" class="meta">{{ sanitizeNotifyTitle(a.detail) }}</text>
        <text v-if="a.dueAt" class="meta due" :class="{ overdue: isOverdue(a.dueAt) }">{{
          dueText(a.dueAt)
        }}</text>
        <text v-if="a.severity" class="meta sev">优先级 {{ severityText(a.severity) }}</text>
        <text v-if="actionHint(a)" class="action app-link-chevron">{{ actionHint(a) }}</text>
        <button
          v-if="canResolveInventory && a.exceptionId && isInventoryException(a.type)"
          class="resolve-btn"
          @click.stop="resolveInventory(a)"
        >
          完成库存核对
        </button>
      </view>
      <empty-state
        v-if="!visibleItems.length"
        kind="alerts"
        icon="/static/menu/check-circle.png"
        :title="categoryFilter ? '该类暂无待办' : '暂无待办事项'"
        :hint="
          categoryFilter
            ? '再点上方卡片可取消筛选'
            : '争议、离线、低库存与临期告警都会集中显示在这里'
        "
      >
        <app-button v-if="categoryFilter" label="查看全部" @click="categoryFilter = ''" />
        <app-button v-else label="查看柜机" @click="goDevices" />
      </empty-state>
    </view>
  </view>
</template>

<script setup lang="ts">
import { onShow, onPullDownRefresh } from '@dcloudio/uni-app';
import { showError, showSuccess, showLongError } from '@/utils/notify';
import { computed, ref } from 'vue';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { hasPerm, merchantApi, isMerchantLoggedIn } from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import { useAutoRefresh } from '@/composables/use-auto-refresh';
import { getPreferredDeviceId } from '@/utils/preferred-device';
import { getOrgFilter } from '@/utils/org-filter';
import { orgDeviceScope, keepRowsInOrg } from '@/utils/org-scope';
import { promptText } from '@/utils/text-prompt';
import { setAlertsTabBadge } from '@/utils/todo-badge';
import { consumeAlertsKpiHandoff } from '@/utils/alerts-kpi-handoff';
import {
  countTodoCategories,
  matchTodoKpiCategory,
  mergeTodoItems,
  todoBadgeCount,
  type TodoKpiKey
} from '@/utils/todo-list';
import { formatDateTimeShort, sanitizeNotifyTitle } from '@aicabinet/shared-uni/format';
import { getCustomNavPlaceStyle } from '@aicabinet/shared-uni/status-bar';

const navPlaceStyle = getCustomNavPlaceStyle();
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
};
const items = ref<AlertRow[]>([]);
let loadSeq = 0;

const deviceFilter = ref('');
/** 点四卡筛下方列表；再点同一卡取消 */
const categoryFilter = ref<TodoKpiKey | ''>('');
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
  return deviceNames.value[deviceId] || deviceId;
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
  if (!categoryFilter.value) return rows;
  return rows.filter((a) => matchTodoKpiCategory(a.type, categoryFilter.value as TodoKpiKey));
});

/** 四卡数字只跟柜机 chip，不跟类别筛选（避免点卡后其它卡变 0） */
const counts = computed(() => countTodoCategories(deviceFilteredItems.value));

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
  const src = async <T,>(p: Promise<T>, fb: T): Promise<T> => {
    try {
      const v = await p;
      anyOk = true;
      return v;
    } catch {
      return fb;
    }
  };
  try {
    const [wb, exceptionPage, expiryRows, deviceRows] = await Promise.all([
      src(merchantApi.workbench(), {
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
      src(merchantApi.openExceptions(100), { items: [], total: 0 }),
      src(merchantApi.expiryAlerts(), []),
      // F1-UX：柜名映射——待办卡与筛选 chips 显示柜机名称而非 12 位编码
      src(merchantApi.devices(), [])
    ]);
    const nameMap: Record<string, string> = {};
    for (const d of deviceRows || []) {
      if (d.deviceId) nameMap[d.deviceId] = d.deviceName || d.deviceId;
    }
    // R11-M-N4：赋值必须在 seq 判定之后——旧响应晚到会把柜名映射回写旧值
    if (seq !== loadSeq) return;
    // MA-554：四源全失败 ⇒ 保留旧 items、置 error、不调 setAlertsTabBadge（否则对外宣称「没有待办」）
    if (!anyOk) {
      error.value = '待办数据加载失败，请检查网络后重试';
      return;
    }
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
        severity: (a as { severity?: string }).severity
      })),
      expiryRows: expiryRows || []
    });
    // CB-079 档 A：待办明细按所选组织收窄；无 deviceId 的账号级条目保留（组织管不到）。
    // 设备表拉空时 fail-open 不收窄，避免接口抖动把待办整页清空。
    const scope = orgDeviceScope(getOrgFilter(), deviceRows || []);
    const dedupedInOrg = keepRowsInOrg(deduped, scope, (a) => a.deviceId);
    items.value = dedupedInOrg;
    // Tab 徽标走与首页同一函数（MA-030：此前两处各自算，出现同屏「60 vs 58」）
    setAlertsTabBadge(todoBadgeCount(dedupedInOrg));
  } catch (e) {
    if (seq !== loadSeq) return;
    error.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    loading.value = false;
  }
}

function handleItem(item: {
  type?: string;
  deviceId?: string;
  ticketId?: string;
  exceptionId?: string;
}) {
  const type = String(item.type || '').toUpperCase();
  const canDisputes = hasPerm(me.value, 'merchant:disputes:list');
  if (type === 'DISPUTE') {
    // 「无权限=看不见」：无争议权限时改走柜机详情（补货员可处理柜端）
    if (!canDisputes) {
      if (item.deviceId) {
        uni.navigateTo({
          url: `/pages/device-detail/device-detail?id=${encodeURIComponent(item.deviceId)}`
        });
      }
      return;
    }
    // MA-570：透传 ticketId 深链到该工单（原丢参 → 落到默认列表，目标工单可能在第 2 页后）
    uni.navigateTo({
      url: item.ticketId
        ? `/pages/disputes/disputes?ticketId=${encodeURIComponent(item.ticketId)}`
        : '/pages/disputes/disputes'
    });
    return;
  }
  if (type.startsWith('RECOGNITION')) {
    // 识别存疑：有柜机则看柜机详情；无柜机且有争议权限才进争议列表
    if (item.deviceId) {
      uni.navigateTo({
        url: `/pages/device-detail/device-detail?id=${encodeURIComponent(item.deviceId)}`
      });
      return;
    }
    if (canDisputes) {
      uni.navigateTo({ url: '/pages/disputes/disputes' });
    }
    return;
  }
  if (type === 'EXPIRY') {
    if (item.deviceId) {
      uni.navigateTo({
        url: `/pages/device-detail/device-detail?id=${encodeURIComponent(item.deviceId)}`
      });
      return;
    }
    showError('临期商品下架由运营安排，请联系运营');
    return;
  }
  if (type === 'REPLENISHMENT' || type === 'REPLENISHMENT_REQUIRED') {
    const q = item.deviceId ? `?deviceId=${encodeURIComponent(item.deviceId)}` : '';
    uni.navigateTo({ url: `/pages/replenishment/replenishment${q}` });
    return;
  }
  if (type === 'LOW_STOCK') {
    const q = item.deviceId ? `?deviceId=${encodeURIComponent(item.deviceId)}` : '';
    uni.navigateTo({ url: `/pages/self-replenish/self-replenish${q}` });
    return;
  }
  if (item.deviceId) {
    uni.navigateTo({
      url: `/pages/device-detail/device-detail?id=${encodeURIComponent(item.deviceId)}`
    });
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

// 修复 2026-10-23：处理库存异常 POST 在途守卫（promptText 只挡弹窗期，
// 确认后在途再点会重开弹窗二次提交同一条异常）。
let resolvingInventory = false;
async function resolveInventory(item: { exceptionId?: string; deviceId?: string }) {
  if (!item.exceptionId) return;
  if (resolvingInventory) return;
  if (!canResolveInventory.value) {
    showError('无库存处理权限');
    return;
  }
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
  resolvingInventory = true;
  try {
    await merchantApi.resolveInventoryException(item.exceptionId!, resolution);
    showSuccess('库存异常已处理');
    await load();
  } catch (e) {
    showLongError(e, '处理失败');
  } finally {
    resolvingInventory = false;
  }
}

onShow(() => {
  // 2026-12-14：工作台「库存偏低 / 临期提醒」经 storage 交接预选类别（读后即删，不污染下次切 Tab）
  const kpi = consumeAlertsKpiHandoff();
  if (kpi) categoryFilter.value = kpi;
  load();
});
onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));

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
  background: var(--page-tint, #f0fdfa);
}
.nav-place {
  width: 100%;
}

.device-tab-bar {
  background: var(--card-bg, #ffffff);
}
.kpi-grid {
  /* 2026-12-13 CB-103 打磨：四卡从 2×2 改一行四列——原来占掉首屏约 1/3，
     第一条待办被挤到首屏外；标签本来就只有两个字（审核/故障/库存/临期），一行放得下。 */
  display: grid;
  grid-template-columns: repeat(4, 1fr);
  gap: var(--gap-xs);
  margin: 12rpx var(--page-gutter, var(--gap-md)) var(--gap-md);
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
  background: var(--page-bg, #ededed) !important;
}
.kpi-card.active {
  border-color: var(--brand, #0d9488);
  box-shadow: 0 0 0 2rpx var(--brand-mist, #99f6e4);
  background: var(--brand-soft, #f0fdfa);
}
.kpi-card .n {
  color: var(--brand-deep, #115e59);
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
  color: var(--warning, #d97706);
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
/* 无 page-body：卡片水平 gutter 由页面承担（对齐 M02） */
.alerts-page > .card,
.alerts-page .alert-card {
  margin-left: var(--page-gutter, var(--gap-md));
  margin-right: var(--page-gutter, var(--gap-md));
  width: auto;
  max-width: none;
  box-sizing: border-box;
}
.alert-card {
  margin-top: var(--gap-sm);
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
  /* 2026-12-14 热区可证（整卡可点，实际高度由内容撑开） */
  min-width: 88rpx;
  min-height: 88rpx;
}
.alert-card:first-child {
  margin-top: 0;
}
.alert-card-hover {
  background: var(--page-bg, #ededed) !important;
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
  color: var(--text-muted, #475569);
}
.tag.stock {
  background: var(--warning-soft);
  color: var(--warning, #d97706);
}
.tag.expiry {
  background: var(--brand-mist, #a7f3d0);
  color: var(--brand, #0d9488);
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
  color: var(--warning, #b45309);
}
.action {
  color: var(--brand, #0d9488);
  font-size: var(--font-size-caption);
  display: block;
  margin-top: 12rpx;
  pointer-events: none;
}
.err {
  color: var(--color-danger);
  display: block;
}
.resolve-btn {
  margin-top: 14rpx;
  width: 100% !important;
  max-width: none !important;
  min-width: 0 !important;
  margin-left: 0 !important;
  margin-right: 0 !important;
  height: 88rpx;
  min-height: 88rpx;
  line-height: 1.2;
  border-radius: var(--radius-card);
  background: var(--brand, #0d9488);
  color: var(--white);
  border: 0;
  font-size: var(--font-size-body);
  font-weight: 600;
  display: flex;
  align-items: center;
  justify-content: center;
  box-sizing: border-box;
}
.resolve-btn::after {
  border: none;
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
