<template>
  <view class="page">
    <view v-if="loading && !meName" class="card"
      ><text>{{ UI_COPY.loading }}</text></view
    >
    <!-- 错误态也要避开状态栏与胶囊：成功分支由 .dash-header 的 padding-top 顶开，
         错误分支走的是这个包裹层（2026-12-14 用户反馈「错误页贴着状态栏、样式不对」）。 -->
    <view v-else-if="error && !meName" :style="headerPadStyle">
      <error-state :title="error" @retry="load" />
    </view>
    <view v-else>
      <!-- 顶部固定遮罩：头图随页面滚走后，状态栏与胶囊区仍由头图的渐变盖住，正文不再穿进刘海/胶囊 -->
      <view class="dash-top-guard" :style="topGuardStyle" aria-hidden="true" />
      <view v-if="error" class="banner-err"
        ><text>{{ error }}</text
        ><text role="button" aria-label="重试" class="banner-retry" @click="load()"
          >重试</text
        ></view
      >
      <!-- 🔴 2026-12-14 二次修正：渐变带必须从「胶囊下沿」开始画。
           原先靠 .dash-header 的 padding-top 顶开状态栏，而渐变是从盒子顶（y=0，藏在固定遮罩下）
           算起的 ⇒ 前 60% 全被 .dash-top-guard 盖住，屏幕上只剩最后一段浅色，看着「没改」。
           改成：用与遮罩等高的占位块占住胶囊区，渐变元素本身从占位块下方开始。 -->
      <view class="dash-spacer" :style="topGuardStyle" aria-hidden="true" />
      <view class="dash-header">
        <text class="hello">你好，{{ meName }}</text>
        <text class="sub" :class="{ 'sub--unbound': isMerchantUnbound }">{{ headerSubLine }}</text>
        <text v-if="orgNote" class="sub sub--org">{{ orgNote }}</text>
      </view>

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
          <text class="hero-kicker">今日营收</text>
          <text class="hero-amount">{{ revenueToday }}</text>
          <view class="hero-stats">
            <view v-if="stats?.ordersToday != null" class="hero-stat">
              <text class="hero-stat-v">{{ stats.ordersToday }}</text>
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

      <!-- 竞品式主路径：扫码到柜 → 补货/查看（无补货权限时不展示，避免财务误操作） -->
      <view v-if="canReplenishment" class="scan-card">
        <view class="scan-copy">
          <text class="scan-title">扫码到柜</text>
          <text class="scan-desc">扫描柜门二维码，查看库存或开始补货</text>
        </view>
        <button
          class="scan-btn"
          :loading="scanning"
          :disabled="scanning"
          aria-label="扫码"
          hover-class="btn-hover"
          @click="onScan"
        >
          扫码
        </button>
      </view>

      <!-- 次级指标：待关注（争议可点，按权限分流；其余三项只读） -->
      <view v-if="canPortalOverview" class="card ops-overview">
        <view class="ov-item" role="button" @click="onDisputeTap">
          <text class="ov-num warn">{{ openDisputeCount }}</text>
          <text class="ov-label">待审核争议</text>
        </view>
        <view class="ov-item">
          <text class="ov-num">{{ refundOrders }}</text>
          <text class="ov-label">退款单</text>
        </view>
        <view class="ov-item">
          <text class="ov-num">{{ lowStockCount }}</text>
          <text class="ov-label">库存偏低</text>
        </view>
        <view class="ov-item">
          <text class="ov-num">{{ expiryCount }}</text>
          <text class="ov-label">临期提醒</text>
        </view>
      </view>

      <view
        v-if="canReplenishment || canDevices || canAlerts || canBusiness || canStocktake"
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
          v-if="canDevices"
          class="quick-item"
          role="button"
          aria-label="柜机列表"
          @click="goTab('/pages/devices/devices')"
        >
          <image
            class="quick-icon"
            :src="menuIcon('cabinet')"
            mode="aspectFit"
            aria-hidden="true"
          />
          <text class="quick-label">柜机列表</text>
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
          v-if="canAlerts"
          class="quick-item"
          role="button"
          aria-label="待办事项"
          @click="goTab('/pages/alerts/alerts')"
        >
          <image
            class="quick-icon"
            :src="menuIcon('pending')"
            mode="aspectFit"
            aria-hidden="true"
          />
          <text class="quick-label">待办事项</text>
          <text v-if="pendingCount" class="quick-badge">{{ badgeText(pendingCount) }}</text>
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
      </view>

      <!-- 备货单入口（CB-072/073）：明细搬进独立页面，首页只留一行概览 + 跳转。
           备货在去柜之前，故排在「今日补货」上方。 -->
      <view
        v-if="showPrepList"
        class="card prep-entry"
        role="button"
        aria-label="备货单"
        hover-class="task-row-hover"
        @click="goPrepList"
      >
        <view class="prep-entry-copy">
          <text class="prep-entry-title">备货单</text>
          <text class="prep-entry-sub">{{ prepSummaryText }}</text>
        </view>
        <text class="task-go app-link-chevron">查看</text>
      </view>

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
        <text v-if="preferredId" class="pref-tip">常驻柜 {{ preferredId }} 优先置顶</text>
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
          <!-- 同屏 scan-card 已有扫码主入口，空态不再重复放大按钮（样式收敛：三入口→一入口） -->
          <text class="empty-scan-tip" role="button" @click="onScan">点此扫码到柜</text>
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
          @click.stop="goTab('/pages/alerts/alerts')"
        >
          <text class="todo-dot" />
          <view class="todo-copy">
            <text class="todo-title">{{ sanitizeNotifyTitle(item.title) }}</text>
            <text v-if="item.deviceId" class="todo-detail">柜机 {{ item.deviceId }}</text>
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
import { getBelowCapsulePadPx } from '@aicabinet/shared-uni/status-bar';
import { menuIcon } from '@/utils/menu-icon';
import { hasPerm, merchantApi } from '@/utils/merchant-api';
import { useHomeWorkbench } from '@/composables/useHomeWorkbench';
import { useAutoRefresh } from '@/composables/use-auto-refresh';

const { showPrivacy, refreshPrivacyGate, onPrivacyAccepted, onPrivacyDeclined } =
  usePrivacyConsentModal();

/** Tab 页底栏已有「工作台」：去掉重复标题，只留状态栏占位 */
const headerPadStyle = {
  paddingTop: getBelowCapsulePadPx(8) + 'px'
};

/** 顶部遮罩高度 = 胶囊下沿。头图留白 = 胶囊下沿 + 8，问候语在遮罩之下，首屏不会被盖住 */
const topGuardStyle = {
  height: getBelowCapsulePadPx(0) + 'px'
};

const {
  preferredId,
  loading,
  taskPreviewLoading,
  taskPreviewBooted,
  scanning,
  error,
  meName,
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
  isMerchantUnbound,
  canPortalOverview,
  headerSubLine,
  orgNote,
  homeEmptyTitle,
  homeEmptyHint,
  canReplenishment,
  canDevices,
  canAlerts,
  canDisputes,
  lockedCount,
  canBusiness,
  canFinanceKpi,
  deviceLabel,
  statusLabel,
  goTab,
  goReplenishment,
  goDisputes,
  goBusiness,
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
const prepSkuCount = computed(() =>
  prepList.value.reduce((sum, g) => sum + (g.items?.length || 0), 0)
);
const prepSummaryText = computed(() =>
  prepGroupCount.value
    ? `${prepGroupCount.value} 台柜机 · ${prepSkuCount.value} 种商品待备`
    : '暂无待备货，可按「补满」手动生成'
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
  uni.switchTab({ url: '/pages/devices/devices' });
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

onShow(async () => {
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
    pendingCount.value > 0 || pendingTaskCount.value > 0 || offlineCount.value > 0,
  maxDurationMs: 300_000,
  canRefresh: () => !loading.value && !scanning.value
});
</script>

<style scoped>
.page {
  /* 顶栏遮罩的渐变绘制高度（2026-12-13 起只有遮罩用，问候语不再画渐变） */
  --dash-grad-h: 180px;
  min-height: 100%;
  padding-bottom: calc(var(--gap-md) + env(safe-area-inset-bottom));
  background: var(--page-bg);
}
/*
 * 顶栏遮罩（2026-12-13 起只剩它画绿色区）：滚动后正文会穿进状态栏与胶囊区，
 * 由它固定盖住顶部。层级低于弹层、高于正文；胶囊在原生层，永远最上。
 */
.dash-top-guard {
  position: fixed;
  top: 0;
  left: 0;
  right: 0;
  z-index: 20;
  background: linear-gradient(165deg, var(--brand-deep) 0%, var(--brand) 55%, var(--brand) 100%);
  background-size: 100% var(--dash-grad-h);
  background-repeat: no-repeat;
  background-color: var(--brand);
}
/* #ifdef H5 */
.dash-top-guard {
  /* H5 桌面端「手机框」模式下 fixed 会相对浏览器窗口定位，与顶栏组件口径一致：H5 不启用 */
  display: none;
}
/* #endif */
/*
 * 问候语（2026-12-13 用户反馈）：改前与顶栏遮罩共用同一段品牌渐变，绿色区从状态栏
 * 一路拉到第一张卡片上方，顶部显得很长。现在问候语落在页面灰底上、深色字，
 * 绿色只留给顶栏。
 *
 * 2026-12-14 用户追加反馈：顶栏是深绿/深灰，直接从「深色顶栏」跳到「浅灰页面」有硬边，
 * 中间像断了一截白底。⇒ 给问候语区加一条**同色系渐隐带**（brand-mist → brand-soft → page-bg）：
 *   · 顶部那半步与顶栏同属品牌色系，边界不再是深浅硬切；
 *   · 只占问候语自身高度（约 100rpx），不把绿色顶栏拉长，仍是用户要的「顶部别太长」；
 *   · 文字仍是深色字——浅青底（#ccfbf1）与深色字对比充足，不用白字，避免重演 12-13 的观感问题。
 */
.dash-spacer {
  width: 100%;
}
.dash-header {
  padding: var(--gap-md) var(--page-gutter) 18rpx;
  color: var(--text-primary);
  /* 起点用顶栏同色（--brand）⇒ 与上方绿色遮罩无缝衔接；随后快速过渡到品牌浅青、再到页面灰底。
     文字落在 20% 之后的浅色段，深色字对比充足。 */
  background: linear-gradient(
    180deg,
    var(--brand) 0%,
    var(--brand-mist) 20%,
    var(--brand-soft) 60%,
    var(--page-bg) 100%
  );
  box-sizing: border-box;
}
/* 微信 <text> 不继承父级 color，问候/统计必须显式上色 */
.hello {
  font-size: var(--font-size-xl);
  font-weight: 700;
  display: block;
  color: var(--text-primary);
}
.sub {
  font-size: var(--font-size-sm);
  display: block;
  margin-top: 4rpx;
  color: var(--text-muted);
}
.sub--unbound {
  color: var(--warning);
}
.sub--org {
  font-size: var(--font-size-xs);
  color: var(--text-subtle);
}

.scan-card {
  margin: 12rpx var(--page-gutter, var(--gap-md)) 0;
  position: relative;
  z-index: 2;
  background: var(--card-bg);
  border-radius: var(--radius-control);
  padding: var(--gap-sm) 18rpx;
  display: flex;
  align-items: center;
  gap: 12rpx;
  box-shadow: 0 6rpx 16rpx rgba(13, 148, 136, 0.08);
  border: 1rpx solid var(--brand-tint, var(--brand-mist));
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
.scan-btn {
  /* 与「我的 → 开启提醒」同款：浅底深字，避免实心主按钮抢视觉 */
  /* MA-162：88rpx 真机取整成 45.0px（差 0.76）⇒ 抬到 96rpx；补 min-width 让横向可证。 */
  margin: 0;
  flex-shrink: 0;
  min-width: 88rpx;
  min-height: 96rpx;
  height: 96rpx;
  line-height: 96rpx;
  padding: 0 28rpx;
  border: none;
  border-radius: var(--radius-card);
  background: var(--brand-soft);
  color: var(--brand);
  font-size: var(--font-size-caption);
  font-weight: 600;
  box-shadow: none;
}
.scan-btn::after {
  border: none;
}
.btn-hover {
  opacity: 0.88;
}

.quick-row {
  display: flex;
  flex-wrap: wrap;
  gap: 12rpx;
  margin: 14rpx var(--page-gutter, var(--gap-md)) 0;
}
.quick-item {
  position: relative;
  /* 一排三个：6 个入口正好两行；权限少的账号剩余项自动撑宽 */
  flex: 1 1 calc((100% - 24rpx) / 3);
  min-width: 0;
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
  margin: var(--gap-sm) var(--page-gutter, var(--gap-md)) 0;
  width: auto;
  max-width: none;
  box-sizing: border-box;
}
.home-notice {
  /* MA-162：真机 366×38，只差高度；整条横向可点 ⇒ 纵向热区分离。 */
  position: relative;
  min-width: 88rpx;
  min-height: 72rpx;
  margin: var(--gap-sm) var(--page-gutter, var(--gap-md)) 12rpx;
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
  background: var(--brand-tint, var(--brand-mist));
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
  margin: var(--gap-sm) var(--page-gutter, var(--gap-md)) 0;
  padding: 28rpx var(--gap-sm) var(--gap-md);
  background: var(--card-bg);
  border-radius: var(--radius-panel, 24rpx);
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
  font-size: 20rpx;
  color: var(--text-subtle);
  text-align: center;
  line-height: 1.3;
}

/* —— hero 主数字（CB-103 首页重排）：一页只留一个 56rpx 主数字，其余三项降为次级指标 —— */
/* 2026-12-13 用户要求：主数字与下面三格指标一律「数字居中压在标签上方」，不再左对齐。 */
.hero-kicker {
  display: block;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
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
  margin: var(--gap-sm) var(--page-gutter, var(--gap-md)) 0;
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
  color: var(--brand);
  font-weight: 600;
  flex-shrink: 0;
}
</style>
