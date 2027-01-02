<template>
  <view class="page">
    <!-- 2026-12-14 用户要求「加上工作台吧在顶部」：顶部补回标题。
         2026-12-13 曾按「底栏已有工作台，不重复标题」去掉，问候语删除后顶部整块空白，
         只剩胶囊和状态栏，用户看不出这是哪个页面。与「我的」同款（hide-back + 品牌绿顶栏）。 -->
    <app-nav-bar title="工作台" hide-back home-url="/pages/home/home" />
    <OfflineBar />
    <view v-if="loading && !meName" class="card"
      ><text>{{ UI_COPY.loading }}</text></view
    >
    <!-- 错误态：顶栏已由 app-nav-bar 占位，正文直接跟在下面，不再自己补状态栏 padding -->
    <view v-else-if="error && !meName">
      <error-state :title="error" @retry="load" />
    </view>
    <view v-else>
      <view v-if="error" class="banner-err"
        ><text>{{ error }}</text
        ><text role="button" aria-label="重试" class="banner-retry" @click="load()"
          >重试</text
        ></view
      >

      <!--
        首页信息架构（2026-12-13 CB-103 重排）：主数字 → 主行动 → 次级指标 → 快捷入口 → 列表 → 公告。
        改前是 8 张同权重白卡平铺（概览 4 格 / 今日概况 / 扫码 / 6 宫格 / 备货单 / 今日补货 / 待办 / 公告），
        商户打开第一眼找不到「今天卖了多少钱」。现在：
          ① hero 卡只放一个主数字（今日营收，56rpx），其余三项降为次级指标；
          ② 扫码到柜（主行动）紧跟其后，不再被概览四格压到第三屏；
          ③ 待审核争议/退款单/库存偏低/临期提醒降级为「待关注」条，数字回到 20px。
        无财务权限时 hero 回落为「柜机概况」（离线/停售），不出现空白区块。
      -->
      <view v-if="canFinanceKpi || canDevices" class="card">
        <template v-if="canFinanceKpi">
          <text class="hero-kicker">今日营收 · {{ todayLabel }}（自然日）</text>
          <text v-if="orgNote" class="hero-org-note">{{ orgNote }}</text>
          <text class="hero-amount">{{ revenueToday }}</text>
          <view class="hero-stats">
            <view class="hero-stat">
              <text class="hero-stat-v">{{ stats?.ordersToday ?? '—' }}</text>
              <text class="hero-stat-l">今日订单</text>
            </view>
            <view class="hero-stat">
              <text class="hero-stat-v">{{ onlineText }}</text>
              <text class="hero-stat-l">在线柜机</text>
            </view>
            <view v-if="canBusiness" class="hero-stat">
              <text class="hero-stat-v">{{ salesQty7d }}</text>
              <text class="hero-stat-l">近{{ analyticsDays }}天销量</text>
            </view>
          </view>
        </template>
        <template v-else>
          <!-- F1-UX：补货员无 finance 权限时概况卡补离线/停售，避免大卡空旷 -->
          <text class="hero-kicker">柜机概况</text>
          <view class="hero-stats">
            <view class="hero-stat">
              <text class="hero-stat-v">{{ offlineCount }}</text>
              <text class="hero-stat-l">离线柜机</text>
            </view>
            <view class="hero-stat">
              <text class="hero-stat-v">{{ lockedCount }}</text>
              <text class="hero-stat-l">停售柜机</text>
            </view>
          </view>
        </template>
      </view>

      <!-- 第六轮路B新手引导入口：进度读 guide 页缓存（home 不扇出接口）；全部完成或手动关闭后不再占首屏 -->
      <view
        v-if="showGuideEntry"
        class="card guide-entry"
        role="button"
        aria-label="新手任务"
        @click="goGuide"
      >
        <view class="guide-copy">
          <text class="guide-title">新手任务 {{ guideProgressText }}</text>
          <text class="guide-desc">绑提醒、设定价、备货、看对账，照清单完成开店准备</text>
        </view>
        <text class="guide-go app-link-chevron">去完成</text>
        <text
          class="guide-close"
          role="button"
          aria-label="关闭新手任务入口"
          @click.stop="dismissGuide"
          >×</text
        >
      </view>

      <!-- 竞品式主路径：扫码到柜 → 补货/查看（无补货权限时不展示，避免财务误操作） -->
      <!-- 2026-12-24 体验审查：扫码整卡可点（单手/抱货时不必精准点小按钮）；内层按钮 @click.stop 防双触发 -->
      <view
        v-if="canReplenishment"
        class="scan-card"
        role="button"
        aria-label="扫码到柜"
        hover-class="btn-hover"
        @click="onScan"
      >
        <view class="scan-copy">
          <text class="scan-title">扫码到柜</text>
          <text class="scan-desc">扫描柜门二维码，查看库存或开始补货</text>
        </view>
        <!--
          2026-12-17 按钮收敛：scan-btn 裸 button → app-button ghost。
          · 原注释「浅底深字，避免实心主按钮抢视觉」是刻意设计——ghost（brand-soft 底+brand 字）正好等价，
            故不改成实心 primary（审计建议实心，但与既有设计决策冲突，保留原意图）。
          · :block="false"：原 flex-shrink:0 自适应宽（padding 0 28rpx），非通栏。
        -->
        <app-button
          variant="ghost"
          :block="false"
          aria-label="扫码"
          :loading="scanning"
          label="扫码"
          @click="onScan"
        />
      </view>

      <!-- 次级指标：待关注（争议可点，按权限分流；其余三项只读） -->
      <!-- 2026-12-14：四格都做可点（原先只有「待审核争议」挂了 role/@click，另外三格点了没反应，
           而它们各自都有对应列表）。退款单带状态深链；库存偏低/临期提醒落到「待办」并预选类别。 -->
      <view v-if="canPortalOverview" class="card ops-overview">
        <view
          class="ov-item"
          role="button"
          aria-label="待审核争议"
          hover-class="ov-item-hover"
          @click="onDisputeTap"
        >
          <text class="ov-num warn">{{ openDisputeCount }}</text>
          <text class="ov-label">待审核争议</text>
        </view>
        <view
          class="ov-item"
          role="button"
          aria-label="退款单"
          hover-class="ov-item-hover"
          @click="goRefundOrders"
        >
          <text class="ov-num">{{ refundOrders }}</text>
          <text class="ov-label">退款单</text>
        </view>
        <view
          class="ov-item"
          role="button"
          aria-label="库存偏低"
          hover-class="ov-item-hover"
          @click="goAlertsKpi('stock')"
        >
          <text class="ov-num">{{ lowStockCount }}</text>
          <text class="ov-label">库存偏低</text>
        </view>
        <view
          class="ov-item"
          role="button"
          aria-label="临期提醒"
          hover-class="ov-item-hover"
          @click="goAlertsKpi('expiry')"
        >
          <text class="ov-num">{{ expiryCount }}</text>
          <text class="ov-label">临期提醒</text>
        </view>
      </view>

      <!-- 重复入口收敛（2026-12-27）：柜机/待办已在底部 Tab 常驻，快捷格不再重复；
           本格只留非 Tab 的高频入口，权限仍与 merchant-nav 配置同源。 -->
      <view
        v-if="
          canReplenishment ||
          canBusiness ||
          canStocktake ||
          canWarehouseStocktake ||
          canOrders ||
          canWallet ||
          canPricing
        "
        class="quick-row"
      >
        <view
          v-if="canReplenishment"
          class="quick-item"
          role="button"
          aria-label="补货任务"
          @click="goReplenishment()"
        >
          <image
            class="quick-icon"
            :src="menuIcon('replenish')"
            mode="aspectFit"
            aria-hidden="true"
          />
          <text class="quick-label">补货任务</text>
          <text v-if="pendingTaskCount" class="quick-badge">{{ badgeText(pendingTaskCount) }}</text>
        </view>
        <view
          v-if="showPrepList"
          class="quick-item"
          role="button"
          aria-label="备货单"
          @click="goPrepList"
        >
          <image class="quick-icon" :src="menuIcon('prep')" mode="aspectFit" aria-hidden="true" />
          <text class="quick-label">备货单</text>
          <text v-if="prepGroupCount" class="quick-badge">{{ badgeText(prepGroupCount) }}</text>
        </view>
        <view
          v-if="canStocktake"
          class="quick-item"
          role="button"
          aria-label="柜机盘点"
          @click="goDeviceStocktake"
        >
          <image
            class="quick-icon"
            :src="menuIcon('check-circle')"
            mode="aspectFit"
            aria-hidden="true"
          />
          <text class="quick-label">柜机盘点</text>
        </view>
        <view
          v-if="canWarehouseStocktake"
          class="quick-item"
          role="button"
          aria-label="仓库盘点"
          @click="goWarehouseStocktake"
        >
          <image
            class="quick-icon"
            :src="menuIcon('check-circle')"
            mode="aspectFit"
            aria-hidden="true"
          />
          <text class="quick-label">仓库盘点</text>
        </view>
        <!-- 竞品惯例：经营/营收入口应在首屏可及，而非只藏在页尾「经营工具」网格里 -->
        <view
          v-if="canBusiness"
          class="quick-item"
          role="button"
          aria-label="经营分析"
          @click="goBusiness"
        >
          <image
            class="quick-icon"
            :src="menuIcon('business')"
            mode="aspectFit"
            aria-hidden="true"
          />
          <text class="quick-label">经营分析</text>
        </view>
        <!-- 第四轮 B15 首页首屏入口；2026-12-27 起为唯一入口（「我的」不再重复，权限同导航配置） -->
        <view
          v-if="canOrders"
          class="quick-item"
          role="button"
          aria-label="柜机订单"
          @click="goOrders"
        >
          <image class="quick-icon" :src="menuIcon('orders')" mode="aspectFit" aria-hidden="true" />
          <text class="quick-label">柜机订单</text>
        </view>
        <view
          v-if="canWallet"
          class="quick-item"
          role="button"
          aria-label="商户钱包"
          @click="goWallet"
        >
          <image class="quick-icon" :src="menuIcon('wallet')" mode="aspectFit" aria-hidden="true" />
          <text class="quick-label">商户钱包</text>
        </view>
        <view
          v-if="canPricing"
          class="quick-item"
          role="button"
          aria-label="点位定价"
          @click="goPricing"
        >
          <image
            class="quick-icon"
            :src="menuIcon('pricing')"
            mode="aspectFit"
            aria-hidden="true"
          />
          <text class="quick-label">点位定价</text>
        </view>
      </view>

      <!-- 第四轮 B15：备货单此前快捷入口 + 独立卡重复出现，删卡只留快捷入口（带台数角标）。 -->
      <view v-if="canReplenishment" class="card section-card">
        <view class="section-head">
          <text class="section">今日补货</text>
          <view
            role="button"
            aria-label="查看更多"
            class="section-more app-link-chevron"
            @click="goReplenishment()"
            >全部</view
          >
        </view>
        <text v-if="preferredId" class="pref-tip"
          >常驻柜 {{ deviceLabel(preferredId) }} 优先置顶</text
        >
        <!-- 仅首次进入显示加载；之后切回工作台保留上次列表/空态，避免「任务加载中」闪一下 -->
        <view v-if="taskPreviewLoading && !taskPreviewBooted" class="empty-inline">{{
          loadingLabel('任务')
        }}</view>
        <empty-state
          v-else-if="!taskPreview.length"
          compact
          kind="alerts"
          :title="homeEmptyTitle"
          :hint="homeEmptyHint"
        >
          <!-- 同屏 scan-card 已有扫码主入口，空态不再重复放大按钮（样式收敛：三入口→一入口）。
               2026-12-17 按钮收敛：裸文字 .empty-scan-tip → app-button text（透明底 + 品牌色）。
               · 保持「小入口、不抢主按钮」的既有决策 ⇒ 用 text 变体而不是实心 primary。
               · :block="false" 保持内容宽（empty-state 居中），热区由组件 text 档自带的 ::after 保证。 -->
          <app-button variant="text" :block="false" label="点此扫码到柜" @click="onScan" />
        </empty-state>
        <block v-else>
          <!-- 同一台柜可能有多个进行中任务（运营按建议建一张 + 商户自主发起一张），
               逐条铺开会像「重复行」；按柜机聚合成一行并标任务数，与备货单页口径一致。 -->
          <view
            v-for="group in taskGroups"
            :key="group.deviceId"
            class="task-row"
            hover-class="task-row-hover"
            role="button"
            :aria-label="`补货任务 ${deviceLabel(group.deviceId)} ${group.taskCount} 个`"
            @click="goReplenishment(group.deviceId)"
          >
            <view class="task-copy">
              <text class="task-name">
                {{ deviceLabel(group.deviceId) }}
                <text v-if="preferredId && group.deviceId === preferredId" class="pref-mark"
                  >常驻</text
                >
              </text>
              <text class="task-meta">{{ group.deviceId }} · {{ group.metaText }}</text>
            </view>
            <text class="task-go app-link-chevron">去补货</text>
          </view>
        </block>
      </view>

      <view
        v-if="canAlerts && actionItems.length"
        role="button"
        class="card section-card"
        @click="goTab('/pages/alerts/alerts')"
      >
        <view class="section-head">
          <text class="section">优先待办</text>
          <view class="section-more app-link-chevron">查看全部</view>
        </view>
        <view
          v-for="item in actionItems"
          role="button"
          :key="item.type"
          class="todo-row"
          hover-class="todo-row-hover"
          @click.stop="goTodoItem(item)"
        >
          <text class="todo-dot" />
          <view class="todo-copy">
            <text class="todo-title">{{ sanitizeNotifyTitle(item.title) }}</text>
            <text v-if="item.deviceId" class="todo-detail"
              >柜机 {{ deviceLabel(item.deviceId) }}</text
            >
            <text v-if="item.detail" class="todo-detail">{{
              sanitizeNotifyTitle(item.detail)
            }}</text>
          </view>
          <text class="todo-go app-link-chevron">去处理</text>
        </view>
      </view>

      <view
        class="home-notice"
        role="button"
        :aria-label="latestAnnouncement ? `公告：${latestAnnouncement.title}` : '暂无通知'"
        @click="goAnnouncementDetail"
      >
        <image class="home-notice-icon" :src="menuIcon('notice')" mode="aspectFit" />
        <text v-if="latestAnnouncement" class="home-notice-title">{{
          latestAnnouncement.title
        }}</text>
        <text v-else class="home-notice-title home-notice-title--empty">暂无通知</text>
        <view class="home-notice-more app-icon app-icon--chevron" aria-hidden="true" />
      </view>
    </view>
  </view>
  <PrivacyConsentModal
    :visible="showPrivacy"
    policy-url="/pages/policy/privacy"
    @accepted="onPrivacyAccepted"
    @declined="onPrivacyDeclined"
  />
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { onShow, onPullDownRefresh } from '@dcloudio/uni-app';
import PrivacyConsentModal from '@aicabinet/shared-uni/components/privacy-consent-modal.vue';
import { usePrivacyConsentModal } from '@aicabinet/shared-uni/use-privacy-consent';
import { UI_COPY, loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import { sanitizeNotifyTitle } from '@aicabinet/shared-uni/format';
import { menuIcon } from '@/utils/menu-icon';
import { writeAlertsKpiHandoff } from '@/utils/alerts-kpi-handoff';
import { matchTodoKpiCategory, type TodoKpiKey } from '@/utils/todo-list';
import { getMerchantUserId, hasPerm, merchantApi } from '@/utils/merchant-api';
import { useHomeWorkbench } from '@/composables/useHomeWorkbench';
import { useAutoRefresh } from '@/composables/use-auto-refresh';
import OfflineBar from '@/components/OfflineBar.vue';
import { shanghaiParts } from '@aicabinet/shared-uni/format';
import {
  ONBOARDING_DISMISSED_KEY,
  ONBOARDING_PROGRESS_KEY,
  onboardingAccountKey
} from '@/utils/pricing-insight';

/** 营收日期口径：东八区自然日，与后端 revenueToday 同口径标注 */
const todayLabel = computed(() => {
  const p = shanghaiParts(new Date().toISOString());
  return p ? `${Number(p.month)}月${Number(p.day)}日` : '今日';
});

const { showPrivacy, refreshPrivacyGate, onPrivacyAccepted, onPrivacyDeclined } =
  usePrivacyConsentModal();

const {
  preferredId,
  loading,
  taskPreviewLoading,
  taskPreviewBooted,
  scanning,
  error,
  meName,
  orgNote,
  me,
  revenueToday,
  salesQty7d,
  stats,
  analyticsDays,
  pendingCount,
  refundOrders,
  openDisputeCount,
  lowStockCount,
  expiryCount,
  offlineCount,
  pendingTaskCount,
  actionItems,
  taskPreview,
  prepList,
  latestAnnouncement,
  onlineText,
  canPortalOverview,
  homeEmptyTitle,
  homeEmptyHint,
  canReplenishment,
  canDevices,
  canAlerts,
  canDisputes,
  lockedCount,
  canBusiness,
  canPricing,
  canOrders,
  canWallet,
  canFinanceKpi,
  deviceLabel,
  statusLabel,
  goTab,
  goReplenishment,
  goDisputes,
  goBusiness,
  goPricing,
  goOrders,
  goWallet,
  goAnnouncementDetail,
  onScan,
  load,
  loadSilent
} = useHomeWorkbench();

/** 备货单概览（CB-073）：台数 / 商品种数，明细在备货单页 */
const useStockingList = ref(true);
const showPrepList = computed(() => canReplenishment.value && useStockingList.value);
const prepGroupCount = computed(() => prepList.value.length);

async function syncUseStockingList() {
  if (!canReplenishment.value) return;
  try {
    const cfg = await merchantApi.opsConfig();
    useStockingList.value = cfg?.useStockingList !== false;
  } catch {
    useStockingList.value = true;
  }
}
/** 角标 99+ 封顶（与 todo-badge.ts 同口径；完整计数仍用于逻辑判断） */
function badgeText(count?: number | null) {
  const n = Number(count ?? 0);
  return n > 99 ? '99+' : String(n);
}
/** 盘点门（与盘点页、柜机详情同一条：merchant:slots:edit） */
const canStocktake = computed(() => hasPerm(me.value, 'merchant:slots:edit'));
/** 仓库盘点入口：与 merchant-nav warehouse-stocktake 条目同权限码 */
const canWarehouseStocktake = computed(() =>
  hasPerm(me.value, 'merchant:replenishment:view')
);

/**
 * 今日补货按柜机聚合：同一台柜可能有多个进行中任务（运营按建议建一张 + 商户自主发起一张），
 * 逐条铺开在首页看起来就是「同一台柜出现两行」。聚合行数仍截断 5 组（原 taskPreview 的上限）。
 */
const taskGroups = computed(() => {
  const map = new Map<string, { deviceId: string; taskCount: number; statuses: string[] }>();
  for (const task of taskPreview.value) {
    const key = String(task.deviceId || '');
    const hit = map.get(key);
    if (hit) {
      hit.taskCount += 1;
      hit.statuses.push(task.status);
    } else {
      map.set(key, { deviceId: key, taskCount: 1, statuses: [task.status] });
    }
  }
  return [...map.values()].slice(0, 5).map((g) => ({
    deviceId: g.deviceId,
    taskCount: g.taskCount,
    // 单任务直接显示状态；多任务显示「N 个任务进行中」，避免两条状态挤在一行
    metaText: g.taskCount > 1 ? `${g.taskCount} 个任务进行中` : statusLabel(g.statuses[0])
  }));
});

/** F1-UX：「无权限=看不见」——争议 KPI 点击按权限分流（补货员走柜机列表处理柜端） */
function onDisputeTap() {
  if (canDisputes.value) {
    goDisputes();
    return;
  }
  if (!canDevices.value) {
    uni.showToast({ title: '当前账号无争议/柜机查看权限', icon: 'none' });
    return;
  }
  uni.switchTab({ url: '/pages/devices/devices' });
}

/** 退款单：带状态深链到订单列表（后端 refundOrders 口径就是 status=REFUNDED） */
function goRefundOrders() {
  // 四卡可见性只要求 alerts 权限，无订单权限时点进去会被订单页守卫弹回——先明示不跳转。
  if (!canOrders.value) {
    uni.showToast({ title: '当前账号无订单查看权限', icon: 'none' });
    return;
  }
  uni.navigateTo({ url: '/pages/orders/orders?status=REFUNDED' });
}

/** 库存偏低 / 临期提醒：切「待办」Tab 并预选类别（switchTab 不能带参 ⇒ storage 一次性交接） */
function goAlertsKpi(kpi: 'stock' | 'expiry') {
  writeAlertsKpiHandoff(kpi);
  goTab('/pages/alerts/alerts');
}

/** 优先待办行：按该行类型预选类别、单柜时预选柜机，避免被待办页旧筛选藏空 */
function goTodoItem(item: { type: string; deviceId?: string }) {
  const kpi = (['dispute', 'offline', 'stock', 'expiry'] as TodoKpiKey[]).find((k) =>
    matchTodoKpiCategory(item.type, k)
  );
  if (kpi) writeAlertsKpiHandoff(kpi, item.deviceId || '');
  goTab('/pages/alerts/alerts');
}

/**
 * 「备货单」≠「补货任务」：备货是出发前照单领货，补货任务是到柜后的开门/上架操作。
 * 2026-10-30 起备货清单明细独立成页（/pages/prep-list），首页只留入口 —— 见
 * .workbuddy/memory/MEMORY.md 铁律 80（补货＝自提自送：先照单领货、再到柜上架）。
 */
function goPrepList() {
  uni.navigateTo({ url: '/pages/prep-list/prep-list' });
}

/** 不带 deviceId：盘点页到柜边扫码选柜（开错门风险由扫码兜住） */
function goDeviceStocktake() {
  uni.navigateTo({ url: '/pages/device-stocktake/device-stocktake' });
}

function goWarehouseStocktake() {
  uni.navigateTo({ url: '/pages/warehouse-stocktake/warehouse-stocktake' });
}

/** 新手入口显隐：未关闭且未全部完成才显示；无缓存（首次）默认显示。 */
const guideDismissed = ref(false);
const guideDone = ref(0);
const guideTotal = ref(5);
const showGuideEntry = computed(() => !guideDismissed.value && guideDone.value < guideTotal.value);
const guideProgressText = computed(() => `${guideDone.value}/${guideTotal.value}`);
function refreshGuideEntry() {
  // 先复位再读本账号缓存：工作台是 Tab 常驻页，换号后无缓存时旧账号进度会残留，
  // 新账号首屏直接显示别人的「4/5」甚至因已完成而看不到新手入口。
  guideDismissed.value = false;
  guideDone.value = 0;
  guideTotal.value = 5;
  try {
    const dismissedKey = onboardingAccountKey(ONBOARDING_DISMISSED_KEY, getMerchantUserId());
    const progressKey = onboardingAccountKey(ONBOARDING_PROGRESS_KEY, getMerchantUserId());
    guideDismissed.value = !!dismissedKey && uni.getStorageSync(dismissedKey) === '1';
    const raw = progressKey ? uni.getStorageSync(progressKey) : '';
    if (raw) {
      const parsed = JSON.parse(String(raw)) as { done?: number; total?: number };
      const total = Number(parsed.total ?? 5);
      guideTotal.value = Number.isFinite(total) && total > 0 ? Math.floor(total) : 5;
      const done = Number(parsed.done ?? 0);
      guideDone.value = Number.isFinite(done)
        ? Math.min(guideTotal.value, Math.max(0, Math.floor(done)))
        : 0;
    }
  } catch {
    /* 缓存损坏按首次处理，入口照常显示 */
  }
}
function goGuide() {
  uni.navigateTo({ url: '/pages/guide/guide' });
}
function dismissGuide() {
  guideDismissed.value = true;
  try {
    const key = onboardingAccountKey(ONBOARDING_DISMISSED_KEY, getMerchantUserId());
    if (key) uni.setStorageSync(key, '1');
    uni.removeStorageSync(ONBOARDING_DISMISSED_KEY);
  } catch {
    /* 本次隐藏即可 */
  }
}

onShow(async () => {
  refreshGuideEntry();
  refreshPrivacyGate();
  await load();
  // MA-573：等 load() 拿到真实权限后再同步开关——冷启动 me 未就绪时直接调会被 canReplenishment 门掉
  void syncUseStockingList();
});
onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));

/**
 * 工作台是 tabBar 常驻页，用户会长时间停在这里等「待办 / 柜机离线」计数变化。
 * 只有确实存在待跟进项时才轮询（计数归零即停表），避免无人看时也一直打接口。
 * 15 秒：工作台聚合了多个接口，比订单详情放宽。
 */
useAutoRefresh({
  intervalMs: 15_000,
  // 轮询走静默版：弱网下失败不再每 15s 弹 toast（接口层审计 H4，auto-refresh 契约）
  load: loadSilent,
  shouldContinue: () =>
    pendingCount.value > 0 || pendingTaskCount.value > 0 || Number(offlineCount.value) > 0,
  maxDurationMs: 300_000,
  canRefresh: () => !loading.value && !scanning.value
});
</script>

<style scoped>
.page {
  min-height: 100%;
  padding-bottom: calc(var(--gap-md) + env(safe-area-inset-bottom));
  background: var(--page-bg);
}
/* 2026-12-14：顶部改由 app-nav-bar 承担（固定 + 等高占位 + 品牌绿底 + 居中标题），
   原先自绘的 .dash-top-guard 遮罩 / .dash-spacer 占位块随问候语一起删除。 */

/* 第六轮路B新手任务入口 */
.guide-entry {
  display: flex;
  align-items: center;
  gap: 12rpx;
  padding: var(--gap-sm) 18rpx;
  background: var(--brand-soft);
}
.guide-copy {
  flex: 1;
  min-width: 0;
}
.guide-title {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 700;
  color: var(--brand-deep);
}
.guide-desc {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
  line-height: 1.35;
}
.guide-go {
  flex-shrink: 0;
  color: var(--brand);
  font-size: var(--font-size-sm);
  font-weight: 600;
}
.guide-close {
  flex-shrink: 0;
  min-width: 88rpx;
  min-height: 88rpx;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  color: var(--text-muted);
  font-size: var(--font-size-h2);
}
.scan-card {
  min-width: 88rpx;
  min-height: 88rpx;

  margin: 12rpx var(--page-gutter) 0;
  position: relative;
  z-index: 2;
  background: var(--card-bg);
  border-radius: var(--radius-control);
  padding: var(--gap-sm) 18rpx;
  display: flex;
  align-items: center;
  gap: 12rpx;
  box-shadow: 0 6rpx 16rpx rgba(13, 148, 136, 0.08);
  border: 1rpx solid var(--brand-tint, #ccfbf1);
}
.scan-copy {
  flex: 1;
  min-width: 0;
}
.scan-title {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 700;
  color: var(--brand-deep);
}
.scan-desc {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
  line-height: 1.35;
}
/* 2026-12-17：.scan-btn / ::after 已随「扫码」收敛到 app-button ghost 删除（模板无引用）。 */
.btn-hover {
  opacity: 0.88;
}

.quick-row {
  /* 2026-12-24 体验审查：固定 3 列不撑宽，权限多少入口位置都不漂移（肌肉记忆） */
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 12rpx;
  margin: 14rpx var(--page-gutter) 0;
}
.quick-item {
  position: relative;
  /* 2026-12-14 热区可证：快捷入口整格可点，显式给足 88rpx（视觉由内容撑开，实际远大于此） */
  min-width: 88rpx;
  min-height: 88rpx;
  background: var(--card-bg);
  border-radius: var(--radius-panel);
  padding: 18rpx 10rpx;
  text-align: center;
  border: none;
  box-shadow: none;
  box-sizing: border-box;
}
.quick-icon {
  display: block;
  width: 76rpx;
  height: 76rpx;
  margin: 0 auto;
  border-radius: var(--radius-card);
  background: var(--brand-soft);
  color: var(--brand);
  font-size: var(--font-size-h3);
  font-weight: 700;
  line-height: 76rpx;
}
.quick-label {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  font-weight: 600;
}
.quick-badge {
  position: absolute;
  top: 10rpx;
  right: 10rpx;
  min-width: 32rpx;
  height: 32rpx;
  padding: 0 var(--gap-xs);
  border-radius: var(--radius-panel);
  background: var(--color-danger);
  color: var(--white);
  font-size: var(--font-size-xs);
  line-height: 32rpx;
  text-align: center;
}

.card {
  margin: var(--gap-sm) var(--page-gutter) 0;
  width: auto;
  max-width: none;
  box-sizing: border-box;
  /* 2026-12-14：可点卡片（备货单入口 / 今日补货 / 优先待办）显式给足热区，视觉由内容撑开 */
  min-width: 88rpx;
  min-height: 88rpx;
}
.home-notice {
  /* MA-162：真机 366×38，只差高度；整条横向可点 ⇒ 纵向热区分离。 */
  position: relative;
  min-width: 88rpx;
  min-height: 72rpx;
  margin: var(--gap-sm) var(--page-gutter) 12rpx;
  padding: 18rpx 20rpx;
  display: flex;
  align-items: center;
  gap: 14rpx;
  background: var(--card-bg);
  border-radius: var(--radius-card);
  border: none;
  box-shadow: none;
}
.home-notice::after {
  content: '';
  position: absolute;
  inset: -12rpx 0;
}
.home-notice-icon {
  width: 40rpx;
  height: 40rpx;
  flex-shrink: 0;
}
.home-notice-title {
  flex: 1;
  min-width: 0;
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.home-notice-title--empty {
  font-weight: 500;
  color: var(--text-muted);
}
.home-notice-more {
  flex-shrink: 0;
  color: var(--text-subtle);
  width: 0.55em;
  height: 0.55em;
  font-size: var(--font-size-md);
}
.section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--gap-xs);
}
.section-head-tools {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
}
.section {
  font-weight: 700;
  font-size: var(--font-size-lg);
  color: var(--text-primary);
}
.section-more {
  /* 必须用 view 而不是 text：mp-weixin 的 text 不吃 inline-flex，::after 会被卡片圆角裁成另一种箭头 */
  /* MA-162：真机 62×16。横向不扩（右侧无同排可点），纵向补热区。 */
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 96rpx;
  min-height: 48rpx;
  flex-shrink: 0;
  color: var(--brand);
  font-size: var(--font-size-body);
  font-weight: 600;
  white-space: nowrap;
  line-height: 1.2;
  /* 与「去处理」同一右缘：todo-go 实测箭头约在内容区右侧内 16px+，仅 32rpx 在真机上仍显贴边 */
  box-sizing: border-box;
  padding-right: 48rpx;
}
.pref-tip {
  display: block;
  margin: 0 0 12rpx;
  font-size: var(--font-size-sm);
  color: var(--brand);
}
.empty-inline {
  padding: var(--gap-sm) 0 4rpx;
  text-align: center;
  color: var(--text-subtle);
  font-size: var(--font-size-body);
}
.empty-actions {
  padding-bottom: var(--gap-sm);
}
.empty-title {
  display: block;
  color: var(--text-muted);
  font-size: var(--font-size-md);
  font-weight: 600;
}
.empty-hint {
  display: block;
  margin-top: var(--gap-xs);
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
/* 备货单入口（2026-10-30）：明细搬进 pages/prep-list，首页只留一行概览 */
.prep-entry {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
}
.prep-entry-copy {
  flex: 1;
  min-width: 0;
}
.prep-entry-title {
  display: block;
  font-size: var(--font-size-lg);
  font-weight: 700;
  color: var(--text-primary);
}
.prep-entry-sub {
  display: block;
  margin-top: 6rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.task-row {
  display: flex;
  align-items: center;
  padding: 20rpx 0;
  border-top: 1rpx solid var(--color-border-subtle);
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
  /* 2026-12-14 热区可证：整行可点，显式两轴（实际高度由 padding+文案撑开，远大于 88rpx） */
  min-width: 88rpx;
  min-height: 88rpx;
}
.task-row-hover {
  opacity: 0.72;
}
.task-row:first-of-type {
  border-top: 0;
}
.task-copy,
.task-name,
.task-meta,
.task-go,
.pref-mark {
  pointer-events: none;
}
.task-copy {
  flex: 1;
  min-width: 0;
}
.task-name {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 600;
  color: var(--text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.pref-mark {
  margin-left: 10rpx;
  padding: 2rpx 10rpx;
  border-radius: var(--radius-tag);
  background: var(--brand-tint, #ccfbf1);
  color: var(--brand);
  font-size: var(--font-size-xs);
  font-weight: 700;
}
.task-meta {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
}
.task-go {
  flex: 0 0 120rpx;
  width: 120rpx;
  color: var(--brand);
  font-size: var(--font-size-body);
  font-weight: 600;
  text-align: right;
  white-space: nowrap;
}

.todo-row {
  display: flex;
  align-items: flex-start;
  padding: 14rpx 0;
  border-top: 1rpx solid var(--color-border-subtle);
  gap: 12rpx;
  /* 2026-12-14 热区可证（整行可点；两行文案实际高度 > 88rpx） */
  min-width: 88rpx;
  min-height: 88rpx;
}
.todo-row-hover {
  opacity: 0.72;
}
.todo-dot {
  width: 12rpx;
  height: 12rpx;
  flex: 0 0 auto;
  margin: 13rpx 2rpx 0 0;
  border-radius: 50%;
  background: var(--color-warning);
}
.todo-copy {
  min-width: 0;
  flex: 1;
}
.todo-go {
  flex: 0 0 120rpx;
  width: 120rpx;
  margin-top: 4rpx;
  color: var(--brand);
  font-size: var(--font-size-body);
  font-weight: 600;
  text-align: right;
  white-space: nowrap;
}
.todo-title {
  display: block;
  font-size: var(--font-size-body);
  color: var(--text-primary);
}
.todo-detail {
  display: block;
  margin-top: 4rpx;
  color: var(--text-muted);
  font-size: var(--font-size-sm);
  white-space: nowrap;
  overflow: hidden;
  text-overflow: ellipsis;
}

.ops-overview {
  display: flex;
  margin: var(--gap-sm) var(--page-gutter) 0;
  padding: 28rpx var(--gap-sm) var(--gap-md);
  background: var(--card-bg);
  border-radius: var(--radius-panel);
  width: auto;
  box-sizing: border-box;
}
/* MA-162 热区扩量。🔴 扩量必须挂在 before 伪元素上：G08 箭头的 class
   app-link-chevron 把图形画在 after 伪元素上，同一元素只有一个 after，
   两条规则合并后箭头会变成「绝对定位大盒子 + 旋转 2px 边框」⇒ 飘到文字上方。
   （注释里不要写双冒号原文，热区门禁按选择器里的第一个双冒号切分，会被顶掉。） */
.section-more::before {
  content: '';
  position: absolute;
  inset: -22rpx 0;
}
.ov-item {
  /* MA-162：真机 88×40，只差高度；同排 4 个可点项 ⇒ 不横向扩。 */
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 4rpx;
  min-width: 88rpx;
  min-height: 80rpx;
  position: relative;
}
.ov-item::after {
  content: '';
  position: absolute;
  inset: -8rpx 0;
}
.ov-num {
  font-size: 20px;
  font-weight: 800;
  color: var(--text-primary);
  font-variant-numeric: tabular-nums;
}
.ov-num.warn {
  color: var(--color-warning);
}
.ov-label {
  font-size: 22rpx;
  color: var(--text-subtle);
  text-align: center;
  line-height: 1.3;
}
/* 2026-12-14：四格都可点后补按下反馈（原先只有争议格可点，没有 hover 态） */
.ov-item-hover {
  opacity: 0.6;
}

/* —— hero 主数字（CB-103 首页重排）：一页只留一个 56rpx 主数字，其余三项降为次级指标 —— */
/* 2026-12-13 用户要求：主数字与下面三格指标一律「数字居中压在标签上方」，不再左对齐。 */
.hero-kicker {
  display: block;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
  text-align: center;
}
.hero-org-note {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-subtle);
  text-align: center;
}
.hero-amount {
  display: block;
  margin: var(--gap-xs) 0 var(--gap-md);
  /* 与经营分析/结算对账页主数字同字号同字重（跨页一致，MA-509 中性深色口径） */
  font-size: 56rpx;
  font-weight: 700;
  line-height: 1.2;
  color: var(--text-primary);
  font-variant-numeric: tabular-nums;
  text-align: center;
}
.hero-stats {
  display: flex;
  gap: var(--gap-sm);
  padding-top: var(--gap-sm);
  border-top: 1rpx solid var(--color-border-subtle);
}
.hero-stat {
  flex: 1;
  min-width: 0;
  text-align: center;
}
.hero-stat-v {
  display: block;
  font-size: 20px;
  font-weight: 800;
  color: var(--text-primary);
  font-variant-numeric: tabular-nums;
}
.hero-stat-l {
  display: block;
  margin-top: 4rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.err {
  color: var(--color-danger);
}
.banner-err {
  margin: var(--gap-sm) var(--page-gutter) 0;
  padding: 18rpx 22rpx;
  border-radius: var(--radius-panel);
  background: var(--danger-soft);
  color: var(--color-danger);
  font-size: var(--font-size-caption);
  display: flex;
  justify-content: space-between;
  align-items: center;
  gap: var(--gap-sm);
}
.banner-retry {
  /* 2026-12-14 热区可证：视觉仍是小字，纵向用伪元素扩到 88rpx（32+28×2） */
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 32rpx;
  box-sizing: border-box;
  color: var(--brand);
  font-weight: 600;
  flex-shrink: 0;
}
.banner-retry::after {
  content: '';
  position: absolute;
  inset: -28rpx 0;
}
/* 2026-12-17：.empty-scan-tip / ::after 已随空态「点此扫码到柜」收敛到 app-button text 删除（模板无引用）。 */
</style>
