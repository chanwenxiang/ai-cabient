/**
 * 商户工作台数据与导航（M-P2-13）。
 * 从 home.vue 抽出 KPI/待办/补货预览/扫码与跳转，页面只保留模板与样式。
 */
import { computed, ref, type Ref } from 'vue';
import { showLongError } from '@/utils/notify';
import { hasPerm, isMerchantLoggedIn, merchantApi, softFallback } from '@/utils/merchant-api';
import { OPEN_EXCEPTIONS_HOME_MAX_PAGES } from '@/utils/exception-pages';
import {
  canAccessNav,
  hasPack,
  isMerchantMeFromServer,
  useMerchantMe,
  seedMerchantMeDisplayCache,
  peekMerchantMeCacheForDisplay
} from '@/composables/useMerchantMe';
import { MERCHANT_BIZ_NAV, MERCHANT_FIELD_NAV } from '@/config/merchant-nav';
import { scanCabinetDeviceId } from '@/utils/scan-cabinet';
import { getPreferredDeviceId } from '@/utils/preferred-device';
import { getOrgFilter } from '@/utils/org-filter';
import { orgDeviceScope, keepRowsInOrg } from '@/utils/org-scope';
import { displayLabel } from '@aicabinet/shared-dict';
import { fmtMoney } from '@aicabinet/shared-uni/format';
import { formatMerchantNames, merchantBindingState } from '@/utils/merchant-display';
import { getLastAlertsTabBadge, setAlertsTabBadge, setMessagesTabBadge } from '@/utils/todo-badge';
import { filterDismissedTodos } from '@/utils/todo-dismiss';
import {
  mergeTodoItems,
  todoBadgeAfterLoad,
  todoBadgeCount,
  todoWorkbenchTruncationText,
  summarizeTodoItems,
  type TodoSourceException,
  type TodoSourceExpiry,
  type TodoSummaryItem
} from '@/utils/todo-list';
import type {
  AnnouncementDto,
  MerchantMe,
  MerchantWorkbench,
  OpenApiMerchantDashboardStatsDto
} from '@aicabinet/shared-types';

type TaskRow = { taskId: number; deviceId: string; status: string };

const EMPTY_WORKBENCH: MerchantWorkbench = {
  offlineDevices: 0,
  openDisputes: 0,
  lowStockItems: 0,
  expiryAlerts: 0,
  actionItems: []
};

function softErr<T>(
  promise: Promise<T>,
  fallback: T,
  label: string,
  opts?: { silent?: boolean; onError?: () => void }
): Promise<T> {
  return promise.catch((e) => {
    // 2026-12-24 体验审查：聚合失败不能与真 0 同貌，调用方靠 onError 置失败标记显示「—」
    opts?.onError?.();
    // 接口层审计（2026-10-20）H4：轮询路径必须静默（auto-refresh 契约），否则弱网下
    // 每 15s 弹一次 toast 互相覆盖。silent 时仅回退值，错误交由页面 error 态承载。
    // MA-580：原写法 `.slice(0, 40)` 先截 40 字再交给 toast，而 toast 又只留 19 字；
    // 服务端业务驳回理由属长文案，统一走 showLongError（≤20 字仍 toast、更长用 modal 全文）。
    if (!opts?.silent) showLongError(e, label);
    return fallback;
  });
}

export function useHomeWorkbench() {
  const { me, refresh: refreshMe } = useMerchantMe();
  const preferredId = ref(getPreferredDeviceId());

  function fieldOk(key: string) {
    const item = MERCHANT_FIELD_NAV.find((i) => i.key === key);
    return !!item && canAccessNav(me.value, item);
  }
  function bizOk(key: string) {
    const item = MERCHANT_BIZ_NAV.find((i) => i.key === key);
    return !!item && canAccessNav(me.value, item);
  }

  const canReplenishment = computed(() => fieldOk('replenishment'));
  const canDevices = computed(() => fieldOk('devices'));
  const canAlerts = computed(() => fieldOk('alerts'));
  const canPricing = computed(() => bizOk('pricing'));
  const canSettlements = computed(() => bizOk('settlements'));
  const canDisputes = computed(() => bizOk('disputes'));
  const canBusiness = computed(() => bizOk('business'));
  // 第四轮 B15：首页补订单/钱包入口（定价 canPricing 已有），权限与导航配置同源
  const canOrders = computed(() => bizOk('orders'));
  const canWallet = computed(() => bizOk('wallet'));
  const canTrend = computed(
    () => hasPack(me.value, 'biz') && hasPerm(me.value, 'merchant:trend:view')
  );
  const canFinanceKpi = computed(() => canBusiness.value || canSettlements.value || canTrend.value);
  /**
   * 首页待办统计卡（待审核争议/退款单/库存偏低/临期提醒/货道差异）数据来自
   * GET /merchant/stats，后端该端点要求 merchant:portal:access（MerchantPortalController.stats）。
   * 无权限时接口 403 → softErr 回 {} → 五卡渲染全 0，点「待审核争议」又被争议页守卫弹回 ——
   * 「看得见点不进」（2026-10-09 真机验收发现）。卡片可见性必须与数据源权限对齐。
   */
  // MA-556：卡片四个数（待审核争议/退款单/库存偏低/临期提醒）实际来自 /merchant/workbench
  // （要求 merchant:alerts:view），可见性必须同时要求 alerts:view——否则有 portal:access
  // 无 alerts:view 的角色（如客服）卡片可见却恒为 0，点进去又能看到真实待审争议（同屏矛盾）。
  const canPortalOverview = computed(
    () => hasPerm(me.value, 'merchant:portal:access') && canAlerts.value
  );

  const loading = ref(true);
  const taskPreviewLoading = ref(false);
  /** 今日补货是否已完成过至少一次拉取（之后切 Tab 不再显示「任务加载中」） */
  const taskPreviewBooted = ref(false);
  const scanning = ref(false);
  const error = ref('');
  const meName = ref('');
  /** CB-079 档 A：选了组织时页头标注概览口径为全树合计（KPI 数据面不收窄）。 */
  const orgNote = ref('');
  const merchantNames = ref('');
  const revenueToday = ref('—');
  /** 近 N 日销量件数（analytics.itemQtySold），首页「近7天销量」；拉不到显示「—」不显示假 0 */
  const salesQty7d = ref('—');
  const analyticsDays = ref(7);
  const pendingCount = ref(0);
  /** 展示计数：未加载/聚合失败为「—」，与真 0 区分（2026-12-24 体验审查） */
  const offlineCount = ref<number | string>('—');
  const lockedCount = ref<number | string>('—');
  const pendingTaskCount = ref(0);
  const actionItems = ref<TodoSummaryItem[]>([]);
  const refundOrders = ref<number | string>('—');
  const openDisputeCount = ref<number | string>('—');
  const lowStockCount = ref<number | string>('—');
  const expiryCount = ref<number | string>('—');
  /** 本轮聚合各源是否失败（softErr 回退值与真 0 不可分，靠标记分流展示） */
  const aggFailed = {
    stats: false,
    workbench: false,
    analytics: false,
    exceptions: false,
    expiry: false
  };
  /** 角标下限保护只在同一账号内成立；换号后旧账号角标不得托底新账号。 */
  let badgeAccountKey = '';
  let aggRound = 0;
  function markAggFailed(key: keyof typeof aggFailed, round: number) {
    if (round === aggRound) aggFailed[key] = true;
  }
  const taskPreview = ref<TaskRow[]>([]);
  /** 首页备货清单（CB-072/073）：按柜机分模块，组内 SKU 聚合 + 件装数换算 */
  const prepList = ref<import('@aicabinet/shared-types').OpenApiMerchantPrepGroupDto[]>([]);
  const deviceMap = ref<Record<string, string>>({});
  const stats = ref<Record<string, unknown>>({});
  const latestAnnouncement = ref<AnnouncementDto | null>(null);

  const onlineText = computed(() => {
    const on = stats.value.deviceOnline;
    const total = stats.value.deviceTotal;
    if (on == null || total == null) return '—';
    return `${on} / ${total}`;
  });

  const bindingState = computed(() => merchantBindingState(me.value));
  const isMerchantUnbound = computed(() => bindingState.value === 'unbound');
  const headerSubLine = computed(() => {
    if (bindingState.value === 'unknown') return '账号资料未加载，请下拉重试';
    return bindingState.value === 'unbound'
      ? '尚未绑定商户，请联系运营开通后使用完整功能'
      : merchantNames.value;
  });
  const homeEmptyTitle = computed(() =>
    isMerchantUnbound.value ? '暂无补货任务' : '暂无待处理补货任务'
  );
  const homeEmptyHint = computed(() => {
    if (bindingState.value === 'unknown') return '账号资料未加载，下拉重试后再看';
    return isMerchantUnbound.value
      ? '绑定商户并分配柜机后，待补货任务会显示在这里'
      : '可扫码巡柜看缺货，或从柜机列表进详情';
  });

  function deviceLabel(id?: string) {
    if (!id) return '无柜机';
    return deviceMap.value[id] || id;
  }

  function statusLabel(status?: string) {
    return displayLabel('replenishment_task_status', status, '未知状态');
  }

  function goTab(url: string) {
    uni.switchTab({ url });
  }

  function goReplenishment(deviceId?: string, taskId?: number) {
    const params: string[] = [];
    if (deviceId) params.push(`deviceId=${encodeURIComponent(deviceId)}`);
    if (taskId) params.push(`taskId=${taskId}`);
    const q = params.length ? `?${params.join('&')}` : '';
    uni.navigateTo({ url: `/pages/replenishment/replenishment${q}` });
  }

  function goRequest() {
    uni.navigateTo({ url: '/pages/self-replenish/self-replenish' });
  }

  function goPricing() {
    uni.navigateTo({ url: '/pages/pricing/pricing' });
  }

  function goOrders() {
    uni.navigateTo({ url: '/pages/orders/orders' });
  }

  function goWallet() {
    uni.navigateTo({ url: '/pages/wallet/wallet' });
  }

  function goSettlements() {
    uni.navigateTo({ url: '/pages/settlements/settlements' });
  }

  function goDisputes() {
    uni.navigateTo({ url: '/pages/disputes/disputes' });
  }

  function goBusiness() {
    uni.navigateTo({ url: '/pages/business/business' });
  }

  function goAnnouncementDetail() {
    const id = latestAnnouncement.value?.announceId;
    if (!id) {
      uni.navigateTo({ url: '/pages/announcements/announcements' });
      return;
    }
    uni.navigateTo({ url: `/pages/announcements/detail?id=${encodeURIComponent(String(id))}` });
  }

  async function onScan() {
    if (scanning.value) return;
    scanning.value = true;
    try {
      const deviceId = await scanCabinetDeviceId();
      if (!deviceId) return;
      try {
        await merchantApi.assertReplenishmentDeviceAccess(deviceId);
      } catch (e) {
        showLongError(e, '柜机不在您的管辖范围');
        return;
      }
      uni.navigateTo({
        url: `/pages/device-detail/device-detail?id=${encodeURIComponent(deviceId)}`
      });
    } finally {
      scanning.value = false;
    }
  }

  function hydrateFromCache() {
    const cached = peekMerchantMeCacheForDisplay();
    // 缓存不再落手机号（2026-10-24 数据最小化），显示名兜底收敛为 displayName →「同事」
    if (cached && (cached.displayName || cached.merchants?.length)) {
      seedMerchantMeDisplayCache(me);
      meName.value = cached.displayName || '同事';
      merchantNames.value = formatMerchantNames(cached.merchants);
    }
  }

  let loadSeq = 0;

  /**
   * 静默轮询里 profile 按 5 分钟节流：权限/套餐是运营的人工动作，15 秒拉一次整份资料
   * （含 merchants/enabledPacks，实测响应 2.2KB）纯属浪费。手动下拉与 onShow 仍走真实请求，
   * 所以「刚改了权限想立刻看到」这条路没被堵。
   */
  const ME_POLL_MIN_INTERVAL_MS = 5 * 60_000;
  let lastMePollAt = 0;

  async function fetchHomeProfile(seq: number, silent = false): Promise<MerchantMe | null> {
    hydrateFromCache();
    // 节流只适用于「已有服务端权威资料」：首拉失败时 me 里只有去权展示缓存
    // （permissions=[]），若仍按节流回缓存，轮询会拿空权限把整屏卡片刷没，
    // 且 5 分钟内再也不会重试 profile——必须绕过节流真拉一次。
    if (
      silent &&
      lastMePollAt &&
      Date.now() - lastMePollAt < ME_POLL_MIN_INTERVAL_MS &&
      me.value &&
      isMerchantMeFromServer()
    ) {
      return me.value;
    }
    lastMePollAt = Date.now();
    try {
      const profile = await refreshMe();
      if (seq !== loadSeq) return null;
      return profile;
    } catch (e) {
      if (!isMerchantLoggedIn()) return null;
      seedMerchantMeDisplayCache(me);
      if (seq !== loadSeq) return null;
      // 已有服务端权威资料时 profile 单点失败不许堵住整屏刷新：此前非静默路径直接
      // throw，load() 在拉 dashboard 之前就退出，下拉/onShow 看起来「刷了但数字不变」。
      // 回退旧资料继续拉 bundle，并把失败落到 error 横幅（可重试），下次 onShow 再补拉。
      if (me.value && isMerchantMeFromServer()) {
        if (!silent) error.value = '资料刷新失败，已显示上次资料';
        return me.value;
      }
      // MA-557：非静默首屏拉取失败必须让 load() 置 error——返回去权缓存会让所有 canXxx=false、
      // 卡片全消失，页面只剩页头且无错误态（用户分不清「没权限」和「网断了」）。
      if (!silent) throw e instanceof Error ? e : new Error('加载失败');
      return me.value;
    }
  }

  async function fetchHomeWorkbench(silent?: boolean) {
    if (!canAlerts.value) return EMPTY_WORKBENCH;
    const round = aggRound;
    return softErr(merchantApi.workbench(), EMPTY_WORKBENCH, '待办加载失败', {
      silent,
      onError: () => markAggFailed('workbench', round)
    });
  }

  async function fetchHomeExceptions(silent?: boolean) {
    if (!canAlerts.value) return { items: [], total: 0 };
    const round = aggRound;
    // M18：首页与待办页同分页预算（每状态最多 3 页），角标/优先待办不再首屏少报
    return softErr(
      merchantApi.openExceptions(100, { maxPages: OPEN_EXCEPTIONS_HOME_MAX_PAGES }),
      {
        items: [],
        shown: 0,
        statusTotals: { OPEN: 0, PROCESSING: 0 },
        total: 0,
        partialFailure: false,
        truncated: false
      },
      '异常加载失败',
      { silent, onError: () => markAggFailed('exceptions', round) }
    );
  }

  async function fetchHomeExpiryRows(silent?: boolean) {
    if (!canAlerts.value) return [];
    const round = aggRound;
    return softErr(merchantApi.expiryAlerts(), [], '效期告警加载失败', {
      silent,
      onError: () => markAggFailed('expiry', round)
    });
  }

  // 失败回 null 与真空列表区分：apply 侧保留上次数据，不得把任务/柜机/备货假报成 0
  async function fetchHomeDevices(silent?: boolean) {
    if (!canDevices.value && !canReplenishment.value) return [];
    return softErr(merchantApi.devices(), null, '柜机加载失败', { silent });
  }

  async function fetchHomeReplenishmentTasks(silent?: boolean) {
    if (!canReplenishment.value) return [];
    return softErr(merchantApi.replenishmentTasks(), null, '补货任务加载失败', { silent });
  }

  async function fetchHomePrepList(silent?: boolean) {
    if (!canReplenishment.value) return [];
    return softErr(merchantApi.replenishmentPrepList(), null, '备货清单加载失败', { silent });
  }

  async function fetchHomeAnalytics(silent?: boolean) {
    if (!canBusiness.value) return null;
    const round = aggRound;
    return softErr(merchantApi.analytics(7), null, '经营数据加载失败', {
      silent,
      onError: () => markAggFailed('analytics', round)
    });
  }

  async function fetchHomeTrend(silent?: boolean) {
    if (!canTrend.value) return { last7Days: [] as { date?: string; revenueCents?: number }[] };
    return softErr(merchantApi.trend(7), { last7Days: [] }, '趋势加载失败', { silent });
  }

  async function fetchHomeDashboardBundle(silent?: boolean) {
    aggRound += 1;
    const round = aggRound;
    aggFailed.stats = false;
    aggFailed.workbench = false;
    aggFailed.analytics = false;
    aggFailed.exceptions = false;
    aggFailed.expiry = false;
    // 消息未读角标（挂「我的」Tab）：首页落地即同步，不必先进消息中心；失败不改角标。
    // 走专用未读计数接口——原先拉最近 100 条数未读，未读超过 100 时角标恒少报。
    void softErr(merchantApi.notificationUnreadCount(), null, '消息加载失败', {
      silent: true
    }).then((res) => {
      const count = Number(res?.count);
      if (res && Number.isFinite(count) && count >= 0) setMessagesTabBadge(count);
    });
    return Promise.all([
      softErr(merchantApi.stats(), {} as OpenApiMerchantDashboardStatsDto, '统计加载失败', {
        silent,
        onError: () => markAggFailed('stats', round)
      }),
      fetchHomeTrend(silent),
      fetchHomeWorkbench(silent),
      fetchHomeExceptions(silent),
      fetchHomeExpiryRows(silent),
      fetchHomeDevices(silent),
      fetchHomeReplenishmentTasks(silent),
      fetchHomePrepList(silent),
      softFallback(merchantApi.listAnnouncements(), null, '公告', { silent }),
      fetchHomeAnalytics(silent)
    ]);
  }

  function applyHomeFinanceKpis(
    s: OpenApiMerchantDashboardStatsDto,
    analytics: { days?: number; itemQtySold?: number | null } | null,
    _days: { date?: string; revenueCents?: number }[] | null | undefined
  ) {
    // 聚合失败/字段缺失显示「—」，永不显示假 ¥0.00（2026-12-24 体验审查）
    revenueToday.value =
      canFinanceKpi.value && !aggFailed.stats && s.revenueTodayCents != null
        ? fmtMoney(s.revenueTodayCents)
        : '—';
    analyticsDays.value = Number(analytics?.days || 7);
    // 与昨晚删柱图后一致：销量走 overview.itemQtySold，不再展示商户收入/客单/趋势柱
    salesQty7d.value =
      canBusiness.value &&
      !aggFailed.analytics &&
      analytics?.itemQtySold != null &&
      Number.isFinite(Number(analytics.itemQtySold))
        ? String(Number(analytics.itemQtySold))
        : '—';
    if (aggFailed.stats) stats.value = {};
  }

  function applyHomeAlerts(
    s: OpenApiMerchantDashboardStatsDto,
    workbench: MerchantWorkbench,
    exceptionPage: { items?: TodoSourceException[]; partialFailure?: boolean; truncated?: boolean },
    expiryRows: TodoSourceExpiry[],
    devices: { deviceId?: string; merchantId?: string }[]
  ) {
    // workbench 聚合失败时四卡/离线显示「—」而非假 0；无 alerts 权限走 stats 口径，stats 失败同样「—」
    const wbOk = canAlerts.value && !aggFailed.workbench;
    offlineCount.value = canAlerts.value
      ? wbOk
        ? workbench.offlineDevices || 0
        : '—'
      : aggFailed.stats || s.deviceOffline == null
        ? '—'
        : Number(s.deviceOffline);
    refundOrders.value = wbOk ? workbench.refundOrders || 0 : '—';
    openDisputeCount.value = wbOk ? workbench.openDisputes || 0 : '—';
    lowStockCount.value = wbOk ? workbench.lowStockItems || 0 : '—';
    expiryCount.value = wbOk ? workbench.expiryAlerts || 0 : '—';
    // 与待办页同口径：按所选组织收窄 + 过滤本设备已隐藏，否则首页角标/优先待办
    // 与待办页四卡对不上，两页来回切角标还会上下跳。
    const mergedTodos = canAlerts.value
      ? filterDismissedTodos(
          keepRowsInOrg(
            mergeTodoItems({
              exceptions: exceptionPage.items || [],
              actionItems: workbench.actionItems || [],
              expiryRows: expiryRows || []
            }),
            orgDeviceScope(getOrgFilter(), devices || []),
            (a) => a.deviceId
          )
        )
      : [];
    // 🔴 MA-030（2026-11-02）：首页角标与底部 tab 角标必须同一个数——此前这里是
    // `mergedTodos.length`（全量）而 tab 角标是四卡合计（归类），出现同屏「60 vs 58」。
    // 统一走 todoBadgeCount；「全量 == 归类」由 todo-list.test.ts 的全类型清单钉住。
    // 部分源失败时合并结果只是下限：角标不得因失败下降（与待办页 todoBadgeAfterLoad 同口径，
    // 此前首页直接用合并计数，异常/临期源一失败角标就假装「待办变少了」）。
    const badge = todoBadgeAfterLoad({
      previousBadge: Math.max(pendingCount.value, getLastAlertsTabBadge()),
      computedBadge: todoBadgeCount(mergedTodos),
      partialFailure:
        aggFailed.workbench ||
        aggFailed.exceptions ||
        aggFailed.expiry ||
        !!exceptionPage.partialFailure ||
        // 异常超分页预算（每状态 300 条）时计数是下限，角标不得低于已发布值
        !!exceptionPage.truncated ||
        // M-18：工作台/临期明细封顶（每类 50/合计 100/临期 500）同样是下限，
        // 与待办页同口径托底，避免首页角标低于待办页已加载口径
        (!aggFailed.workbench &&
          !!todoWorkbenchTruncationText({
            openDisputes: workbench.openDisputes,
            offlineDevices: workbench.offlineDevices,
            lowStockItems: workbench.lowStockItems,
            expiryAlerts: workbench.expiryAlerts,
            actionItems: workbench.actionItems || [],
            exceptionItems: (exceptionPage.items || []).map((a) => ({
              type: a.exceptionType,
              deviceId: a.deviceId
            })),
            expiryRowsShown: aggFailed.expiry ? null : (expiryRows || []).length
          }))
    });
    pendingCount.value = badge;
    setAlertsTabBadge(badge);
    // F1-UX：概况卡补货员分支需要「停售柜机」数
    lockedCount.value =
      canAlerts.value && !aggFailed.workbench
        ? mergedTodos.filter((a) => String(a.type).toUpperCase() === 'SALES_LOCKED').length
        : '—';
    // 按类型聚合再截断：直接 slice 会让同柜机同类工单（如 9 张待审核单）占满首屏，
    // 把柜机离线/库存偏低挤到看不见（详见 utils/todo-list.ts:summarizeTodoItems）
    actionItems.value = canAlerts.value ? summarizeTodoItems(mergedTodos, 3) : [];
  }

  function applyTaskPreview(tasks: TaskRow[]) {
    const taskRows = tasks || [];
    const openTasks = taskRows.filter((t) => t.status !== 'COMPLETED' && t.status !== 'CANCELLED');
    preferredId.value = getPreferredDeviceId();
    const preferredKey = String(preferredId.value || '')
      .trim()
      .toUpperCase();
    const sorted = preferredKey
      ? [
          ...openTasks.filter(
            (t) =>
              String(t.deviceId || '')
                .trim()
                .toUpperCase() === preferredKey
          ),
          ...openTasks.filter(
            (t) =>
              String(t.deviceId || '')
                .trim()
                .toUpperCase() !== preferredKey
          )
        ]
      : openTasks;
    pendingTaskCount.value = canReplenishment.value ? sorted.length : 0;
    // 不做截断（2026-10-30）：首页按柜机聚合，同一台柜的任务数要算全；截断几行由页面决定
    taskPreview.value = canReplenishment.value ? sorted : [];
  }

  function applyHomeDashboardData(
    profile: MerchantMe,
    bundle: Awaited<ReturnType<typeof fetchHomeDashboardBundle>>
  ) {
    const [
      s,
      trend,
      workbench,
      exceptionPage,
      expiryRows,
      devices,
      tasks,
      prep,
      announcements,
      analytics
    ] = bundle;
    // 页头不展示完整手机号（与缓存去手机号同口径），无显示名时用「同事」
    meName.value = profile.displayName || '同事';
    merchantNames.value = formatMerchantNames(profile.merchants);
    const accountKey = `${profile.phoneNumber || ''}|${(profile.merchants || [])
      .map((m) => m.merchantId)
      .join(',')}`;
    if (badgeAccountKey && badgeAccountKey !== accountKey) pendingCount.value = 0;
    badgeAccountKey = accountKey;
    const org = getOrgFilter();
    if (org) {
      const orgName = profile.merchants?.find((m) => m.merchantId === org)?.merchantName || org;
      orgNote.value = `当前组织：${orgName} · 首页概览为全部组织合计`;
    } else {
      orgNote.value = '';
    }
    // 公告/柜机/任务/备货拉取失败（null）保留上次数据，不假报「暂无」
    if (announcements) latestAnnouncement.value = announcements[0] || null;
    stats.value = s as Record<string, unknown>;
    const days = trend?.last7Days || [];
    applyHomeFinanceKpis(s, analytics, days);
    applyHomeAlerts(s, workbench, exceptionPage, expiryRows, devices || []);

    if (devices) {
      const map: Record<string, string> = {};
      for (const d of devices as { deviceId: string; deviceName?: string }[]) {
        map[d.deviceId] = d.deviceName || d.deviceId;
      }
      deviceMap.value = map;
    }
    if (tasks) applyTaskPreview(tasks as TaskRow[]);
    // CB-079 档 A 补口：备货单是操作入口，按「操作入口跟组织」判据与待办/补货任务同规则收窄
    const prepScope = orgDeviceScope(
      getOrgFilter(),
      (devices as { deviceId?: string; merchantId?: string }[]) || []
    );
    if (prep) {
      prepList.value = canReplenishment.value
        ? keepRowsInOrg(
            prep as import('@aicabinet/shared-types').OpenApiMerchantPrepGroupDto[],
            prepScope,
            (g) => g.deviceId
          )
        : [];
    } else if (!canReplenishment.value) {
      prepList.value = [];
    }
  }

  /**
   * 首页全量加载。silent=true 供轮询 tick 使用（auto-refresh 契约：失败不弹 toast，
   * 错误仅落 error ref；接口层审计 2026-10-20 H4）；用户主动入口（onShow/下拉）不传。
   */
  async function load(opts?: { silent?: boolean }) {
    const silent = opts?.silent === true;
    if (!isMerchantLoggedIn()) {
      uni.reLaunch({ url: '/pages/login/login' });
      return;
    }
    const seq = ++loadSeq;
    loading.value = !meName.value;
    taskPreviewLoading.value = !taskPreviewBooted.value && canReplenishment.value;
    error.value = '';
    try {
      const profile = await fetchHomeProfile(seq, silent);
      if (!profile || seq !== loadSeq) return;
      const bundle = await fetchHomeDashboardBundle(silent);
      if (seq !== loadSeq) return;
      applyHomeDashboardData(profile, bundle);
    } catch (e) {
      if (seq !== loadSeq) return;
      error.value = e instanceof Error ? e.message : '加载失败';
    } finally {
      if (seq === loadSeq) {
        loading.value = false;
        taskPreviewLoading.value = false;
        taskPreviewBooted.value = true;
      }
    }
  }

  return {
    me: me as Ref<MerchantMe | null>,
    preferredId,
    loading,
    taskPreviewLoading,
    taskPreviewBooted,
    scanning,
    error,
    meName,
    orgNote,
    merchantNames,
    revenueToday,
    salesQty7d,
    analyticsDays,
    pendingCount,
    refundOrders,
    openDisputeCount,
    lowStockCount,
    expiryCount,
    offlineCount,
    lockedCount,
    pendingTaskCount,
    actionItems,
    taskPreview,
    prepList,
    deviceMap,
    stats,
    latestAnnouncement,
    onlineText,
    isMerchantUnbound,
    canPortalOverview,
    headerSubLine,
    homeEmptyTitle,
    homeEmptyHint,
    canReplenishment,
    canDevices,
    canAlerts,
    canPricing,
    canSettlements,
    canDisputes,
    canBusiness,
    canOrders,
    canWallet,
    canTrend,
    canFinanceKpi,
    deviceLabel,
    statusLabel,
    goTab,
    goReplenishment,
    goRequest,
    goPricing,
    goOrders,
    goWallet,
    goSettlements,
    goDisputes,
    goBusiness,
    goAnnouncementDetail,
    onScan,
    load,
    /** 轮询专用：静默版 load（接口层审计 H4，auto-refresh 契约） */
    loadSilent: () => load({ silent: true })
  };
}
