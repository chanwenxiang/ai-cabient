<template>
  <view class="page-root devices-page">
    <view class="nav-place" :style="navPlaceStyle">
      <app-nav-bar title="柜机" home-url="/pages/home/home" />
    </view>
    <OfflineBar />
    <!-- 2026-12-14：首屏原先是「操作条 + 页签 + 搜索」三层（约 180px），一屏只剩一张卡。
         现把「扫码到柜 / 补货任务」并进搜索行：搜索框 flex:1，两个 88rpx 热区按钮贴右，
         少一整条白条，且滑动时（.filters 吸顶）两个主操作仍然常驻。 -->
    <app-underline-tabs
      layout="auto"
      :items="deviceStatusTabs"
      :value="filter"
      @change="setDeviceFilter"
    />
    <view class="filters" :style="filtersStyle">
      <view class="filter-row">
        <input
          v-model="keyword"
          class="search"
          confirm-type="search"
          aria-label="搜索柜机名称或编号"
          placeholder="搜索柜机名称或编号…"
        />
        <!-- 2026-12-17 按钮收敛：quick-act 手写 view → app-button。
             · 扫码 = 本页主行动 ⇒ primary；补货任务 = 次级 ⇒ soft（原 brand-soft 底 + brand-deep 字，等价）。
             · :block="false"：原 flex:0 0 auto 自适应宽（与搜索框同排，不能通栏）。
             · shape="pill"：原注释「胶囊形与输入框区分」是刻意设计 ⇒ 保留全圆角，不跟首页的 panel 走。
             · 扫码中：原 is-busy（opacity + pointer-events）换成组件自带的 loading（转圈 + 自动禁用）。 -->
        <app-button
          :block="false"
          shape="pill"
          :loading="scanning"
          :label="scanning ? '扫码中' : '扫码'"
          aria-label="扫码到柜"
          @click="onScan"
        />
        <app-button
          v-if="canReplenishment"
          variant="soft"
          :block="false"
          shape="pill"
          label="补货任务"
          aria-label="补货任务"
          @click="goReplenishment"
        />
      </view>
      <view v-if="preferredId" class="pref-hint">
        <text>常驻：{{ preferredLabel }}</text>
        <text role="button" aria-label="清除常驻柜" class="pref-clear" @click="clearPreferred"
          >清除</text
        >
      </view>
    </view>
    <list-skeleton v-if="loading && !devices.length" :rows="3" label="柜机" />
    <error-state
      v-else-if="error && !devices.length"
      :title="error"
      hint="请检查网络后重试"
      @retry="load"
    />
    <view v-else>
      <!-- MA-575：有旧数据时刷新失败不再静默——error-state 被 !devices.length 挡掉，给非阻塞提示 -->
      <view
        v-if="error"
        style="
          margin: var(--gap-xs) 0;
          padding: 12rpx var(--gap-sm);
          border-radius: var(--radius-tag);
          background: var(--warning-soft, #fff7ed);
          color: var(--color-warning, var(--warning, #b45309));
          font-size: 24rpx;
        "
      >
        刷新失败，当前显示的是上次数据
      </view>
      <view
        v-for="d in visibleDevices"
        :key="d.deviceId"
        class="card device-card"
        hover-class="device-card-hover"
        role="button"
        @click="goDetail(d.deviceId)"
      >
        <view class="device-main">
          <view class="device-left">
            <view class="thumb-wrap">
              <image
                class="device-thumb"
                src="/static/device-default.png"
                mode="aspectFill"
                aria-hidden="true"
              />
              <view class="online-dot" :class="d.online ? 'on' : 'off'" />
            </view>
            <view class="device-info">
              <view class="name-row">
                <text class="name">{{ d.deviceName || d.deviceId }}</text>
                <view
                  class="star"
                  role="button"
                  :aria-label="preferredId === d.deviceId ? '取消常驻柜' : '设为常驻柜'"
                  @click.stop="togglePreferred(d.deviceId)"
                >
                  <image
                    class="star-icon"
                    :src="menuIcon(preferredId === d.deviceId ? 'star-on' : 'star')"
                    mode="aspectFit"
                    aria-hidden="true"
                  />
                </view>
                <!-- 2026-11-10 重排：状态标签从右侧独立竖列并进名称行。原来那条竖列白占 96rpx，
                     正文和「导航」都被挤在卡片中间；并进来后正文可用整卡宽度，导航才能真贴右边。 -->
                <view class="device-tags">
                  <text v-if="d.salesLocked" class="tag tag-lock">{{ UI_COPY.salesLocked }}</text>
                  <text v-else-if="d.replenishmentInProgress" class="tag tag-warn">{{
                    UI_COPY.replenishing
                  }}</text>
                  <!-- 在线/离线常驻：2026-10-05 改卡片时把它做成三选一的末档，补货中/停售会把运行状态整个吞掉 -->
                  <text class="tag" :class="d.online ? 'tag-on' : 'tag-off'">{{
                    onlineLabel(!!d.online)
                  }}</text>
                </view>
              </view>
              <!-- 2026-11-10：编号（deviceId）不在卡片展示——点进详情即可见，列表卡片不重复。
                   2026-10-28：今日收入上移到名称下方醒目处（原在 chips 行之后的最底行）
                   2026-12-14：标签与金额拆两档（label 弱化、金额加大），先看到钱再看单位；
                   地址降为 --text-muted，与时间戳弱化行拉开层次。 -->
              <view v-if="canSeeRevenue" class="rev-row">
                <text class="rev-label">今日收入</text>
                <!-- 2026-12-27 P2：报表失败/未回/缺字段显示 —，不伪装 ¥0 -->
                <text class="rev-num">{{ revenueText(d.deviceId) }}</text>
                <text v-if="revenueState === 'failed'" class="rev-label">收入暂不可用</text>
              </view>
              <text v-if="d.address" class="meta addr">{{ d.address }}</text>
              <!-- 状态/经营指标合并为可换行 chips 行：此前三条竖排 meta 让卡片又高又散（2026-10-25 排版优化）。
                   2026-11-10：停售原因长句与固件版本不再展示——右上已有「停售」标签，原因属详情页信息，
                   卡片只留商户决策要看的内容。
                   2026-12-14：导航从 chips 行挪到最底「时间 + 导航」行——chips 不再被 96rpx 的导航
                   抢宽度（四枚 chip 会被挤成两行），底行也不再只剩一个孤零零的「导航」。 -->
              <view
                v-if="
                  d.routeCode ||
                  lifecycleText(d.lifecycleStatus) ||
                  d.currentTempC != null ||
                  stockSummary(d) ||
                  cardMetricList(d).length
                "
                class="stat-row"
              >
                <text v-if="d.routeCode" class="stat-chip">线路 {{ d.routeCode }}</text>
                <text v-if="lifecycleText(d.lifecycleStatus)" class="stat-chip">{{
                  lifecycleText(d.lifecycleStatus)
                }}</text>
                <text v-if="d.currentTempC != null" class="stat-chip">{{ d.currentTempC }}°C</text>
                <text v-if="stockSummary(d)" class="stat-chip stat-chip-warn">{{
                  stockSummary(d)
                }}</text>
                <!-- CB-050 扩展：柜机卡片指标（填充率），逐条一个 chip；时间类见下方 meta-time -->
                <text v-for="m in cardMetricList(d)" :key="m" class="stat-chip">{{ m }}</text>
              </view>
              <view v-if="cardTimeMeta(d) || hasGeo(d)" class="card-foot">
                <text v-if="cardTimeMeta(d)" class="meta meta-time">{{ cardTimeMeta(d) }}</text>
                <view
                  v-if="hasGeo(d)"
                  class="nav-link app-link-chevron"
                  role="button"
                  aria-label="导航"
                  hover-class="nav-link-hover"
                  @click.stop="openNav(d)"
                  >导航</view
                >
              </view>
            </view>
          </view>
        </view>
      </view>
      <empty-state
        v-if="!visibleDevices.length"
        kind="devices"
        icon="/static/menu/cabinet.png"
        :title="emptyHint"
        hint="可切换筛选或扫码绑定常驻柜"
      />
    </view>
  </view>
</template>

<script setup lang="ts">
import { onShow, onPullDownRefresh } from '@dcloudio/uni-app';
import { showError, showSuccess } from '@/utils/notify';
import { computed, ref, watch } from 'vue';
import OfflineBar from '@/components/OfflineBar.vue';
import { readFilterMemory, writeFilterMemory } from '@/utils/filter-memory';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { hasPerm, merchantApi, isMerchantLoggedIn } from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import { scanCabinetDeviceId } from '@/utils/scan-cabinet';
import { getOrgFilter, reconcileOrgFilter } from '@/utils/org-filter';
import {
  clearPreferredDeviceId,
  getPreferredDeviceId,
  setPreferredDeviceId
} from '@/utils/preferred-device';
import { fmtMoney, formatDateTimeShort } from '@aicabinet/shared-uni/format';
import { dictLabel } from '@aicabinet/shared-dict';
import { confirmOpenDeviceNavigation } from '@/utils/open-device-navigation';
import type { MerchantDeviceInfo } from '@aicabinet/shared-types';
import { UI_COPY, onlineLabel } from '@aicabinet/shared-uni/ui-copy';
import { getCustomNavPlaceStyle, readNavMetrics } from '@aicabinet/shared-uni/status-bar';
import { menuIcon } from '@/utils/menu-icon';

const navPlaceStyle = getCustomNavPlaceStyle();
/** 筛选栏吸顶时贴在固定顶栏下方：偏移量取顶栏实际高度（与顶栏组件同源，见 readNavMetrics）。
 * 条件编译对 vue-tsc 不可见 ⇒ 只能声明一次，在小程序分支里赋值（H5 无固定顶栏，不偏移）。 */
let filtersStyle: Record<string, string> = {};
// #ifndef H5
filtersStyle = { top: `${readNavMetrics().total}px` };
// #endif
const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
/** 今日营业额仅报表可见角色展示（店长/财务；店员/补货员不展示，权限口径 2026-09-30 与运营确认） */
// MA-574：统一走 hasPerm（支持 merchant:reports:* 通配），原 includes 精确匹配会让通配授权角色不显示
const canSeeRevenue = computed(() => hasPerm(me.value, 'merchant:reports:view'));
const revenueCentsByDevice = ref<Record<string, number | null>>({});
/** 今日收入报表状态：unknown=未回，ok=已回，failed=拉取失败（显示 — + 提示，不伪装 ¥0） */
const revenueState = ref<'unknown' | 'ok' | 'failed'>('unknown');
function revenueText(deviceId?: string): string {
  if (revenueState.value !== 'ok') return '—';
  const cents = revenueCentsByDevice.value[deviceId ?? ''];
  return cents == null ? '—' : fmtMoney(cents);
}
const canListDevices = computed(() => hasPerm(me.value, 'merchant:devices:list'));
const canReplenishment = computed(() => hasPerm(me.value, 'merchant:replenishment:view'));

const loading = ref(true);
const scanning = ref(false);
const error = ref('');
let loadSeq = 0;
// /api/v2/merchant/devices 实际返回 MerchantDeviceDto（含 oosSkuCount/lifecycleStatus 等），
// 此前错标为 DeviceInfo(=AdminDeviceDto)，导致 stockSummary() 等读取被 vue-tsc 判为「无公共属性」
const devices = ref<(MerchantDeviceInfo & { online?: boolean })[]>([]);
// 筛选记忆（2026-12-24 推广 filter-memory）：巡柜切走再回来不重置状态/关键词
const DEVICES_FILTER_KEY = 'merchant_devices_filter';
const savedDeviceFilter = readFilterMemory<{ filter: string; keyword: string }>(DEVICES_FILTER_KEY);
const keyword = ref(savedDeviceFilter.keyword || '');
const filter = ref<'all' | 'online' | 'offline' | 'locked'>(
  (['all', 'online', 'offline', 'locked'] as const).includes(
    savedDeviceFilter.filter as 'all' | 'online' | 'offline' | 'locked'
  )
    ? (savedDeviceFilter.filter as 'all' | 'online' | 'offline' | 'locked')
    : 'all'
);
watch([filter, keyword], () => {
  writeFilterMemory(DEVICES_FILTER_KEY, { filter: filter.value, keyword: keyword.value });
});
const preferredId = ref('');
const filters = [
  { label: '全部', value: 'all' as const },
  { label: '在线', value: 'online' as const },
  { label: '离线', value: 'offline' as const },
  { label: '停售', value: 'locked' as const }
];

const preferredLabel = computed(() => {
  const hit = devices.value.find((d) => d.deviceId === preferredId.value);
  return hit?.deviceName || preferredId.value || '未设置';
});

// CB-050 扩展：组织切换上下文——选定组织后只看该组织的柜机（后端本就全树放行）
// 列表、chip 计数、空态必须都基于这一层，否则同屏出现「全部 4」与 1 张卡
const scopedDevices = computed(() => {
  const org = getOrgFilter();
  return org ? devices.value.filter((d) => d.merchantId === org) : devices.value;
});

const visibleDevices = computed(() => {
  const q = keyword.value.trim().toLowerCase();
  const list = scopedDevices.value.filter((d) => {
    let statusMatch = true;
    if (filter.value === 'online') statusMatch = !!d.online;
    else if (filter.value === 'offline') statusMatch = !d.online;
    else if (filter.value === 'locked') statusMatch = !!d.salesLocked;
    const keywordMatch = !q || `${d.deviceName || ''} ${d.deviceId}`.toLowerCase().includes(q);
    return statusMatch && keywordMatch;
  });
  if (!preferredId.value) return list;
  return [...list].sort((a, b) => {
    if (a.deviceId === preferredId.value) return -1;
    if (b.deviceId === preferredId.value) return 1;
    return 0;
  });
});

const emptyHint = computed(() => (scopedDevices.value.length ? '没有符合条件的柜机' : '暂无柜机'));

function countFor(value: 'all' | 'online' | 'offline' | 'locked') {
  if (value === 'all') return scopedDevices.value.length;
  if (value === 'locked') return scopedDevices.value.filter((d) => !!d.salesLocked).length;
  return scopedDevices.value.filter((d) => (value === 'online' ? d.online : !d.online)).length;
}

const deviceStatusTabs = computed(() =>
  filters.map((f) => ({
    key: f.value,
    label: f.label,
    badge: countFor(f.value) || undefined
  }))
);

function setDeviceFilter(key: string) {
  filter.value = key as typeof filter.value;
}

function togglePreferred(id?: string) {
  if (!id) return;
  if (preferredId.value === id) {
    clearPreferredDeviceId();
    preferredId.value = '';
    showSuccess('已取消常驻');
    return;
  }
  setPreferredDeviceId(id);
  preferredId.value = id;
  showSuccess('已设为常驻柜');
}

function clearPreferred() {
  clearPreferredDeviceId();
  preferredId.value = '';
}

async function load() {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  const seq = ++loadSeq;
  preferredId.value = getPreferredDeviceId();
  // R2-B9：refreshMe 失败会走去权缓存（permissions 清空）——那是「权限不知道」，
  // 不是「没有权限」。原来直接落到 !canListDevices 分支，把弱网报成「无柜机权限」
  // 并切回首页。只有压根没有内存态（me 为 null）时才算不可知。
  let permUnknown = false;
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return;
    permUnknown = !meFromServer.value;
    seedMerchantMeDisplayCache(me);
  }
  if (seq !== loadSeq) return;
  // 不可见组织自动清（me 为服务端权威时才判；空集不可知不清）
  if (meFromServer.value) {
    reconcileOrgFilter((me.value?.merchants || []).map((m) => m.merchantId));
  }
  if (!me.value) {
    seedMerchantMeDisplayCache(me);
  }
  if (permUnknown) {
    loading.value = false;
    error.value = '网络异常，暂时无法确认柜机权限，请重试';
    return;
  }
  if (!canListDevices.value) {
    // 无权限分支此前 loading 永不复位：直连/深链进入时页面卡在「加载中」白屏（G2-12 ④ run2 实测）
    loading.value = false;
    showError('无柜机权限');
    uni.switchTab({ url: '/pages/home/home' });
    return;
  }
  // 已有柜机列表时静默刷新，避免 Tab 切换时列表先消失再撑开
  if (!devices.value.length) loading.value = true;
  error.value = '';
  try {
    const list = await merchantApi.devices();
    if (seq !== loadSeq) return;
    devices.value = list.map((d) => ({
      ...d,
      online: (d.onlineStatus || '').toUpperCase() === 'ONLINE'
    }));
    // 常驻柜已不在可见柜机里（换号/解绑）自动清，不留幽灵常驻
    if (preferredId.value && !devices.value.some((d) => d.deviceId === preferredId.value)) {
      clearPreferredDeviceId();
      preferredId.value = '';
    }
    if (canSeeRevenue.value) {
      revenueState.value = 'unknown';
      merchantApi
        .deviceReports()
        .then((rows) => {
          if (seq !== loadSeq) return;
          const map: Record<string, number | null> = {};
          for (const r of rows as { deviceId?: string; revenueTodayCents?: number | null }[]) {
            if (r.deviceId) {
              map[r.deviceId] =
                r.revenueTodayCents == null || !Number.isFinite(Number(r.revenueTodayCents))
                  ? null
                  : Number(r.revenueTodayCents);
            }
          }
          revenueCentsByDevice.value = map;
          revenueState.value = 'ok';
        })
        .catch(() => {
          if (seq !== loadSeq) return;
          revenueCentsByDevice.value = {};
          revenueState.value = 'failed';
        });
    }
  } catch (e) {
    if (seq !== loadSeq) return;
    error.value = e instanceof Error ? e.message : '加载失败';
  } finally {
    // 旧一轮先结束不许关掉新一轮的 loading（否则空态/旧列表闪现）
    if (seq === loadSeq) loading.value = false;
  }
}

function goDetail(id?: string) {
  // 生成类型里 deviceId 可选；缺 id 时原先会跳到 ?id=undefined
  if (!id) return;
  uni.navigateTo({ url: `/pages/device-detail/device-detail?id=${encodeURIComponent(id)}` });
}

/** 有经纬度才给「导航」入口：缺坐标时底行整块不渲染，避免右侧留白 */
function hasGeo(d: { latitude?: number | null; longitude?: number | null }): boolean {
  const lat = Number(d.latitude);
  const lng = Number(d.longitude);
  // 0,0 与越界坐标是未录入/脏数据，给导航入口会把人导到海里或报错
  return (
    d.latitude != null &&
    d.longitude != null &&
    Number.isFinite(lat) &&
    Number.isFinite(lng) &&
    Math.abs(lat) <= 90 &&
    Math.abs(lng) <= 180 &&
    !(lat === 0 && lng === 0)
  );
}

function openNav(d: MerchantDeviceInfo) {
  void confirmOpenDeviceNavigation({
    latitude: d.latitude,
    longitude: d.longitude,
    name: d.deviceName,
    address: d.address,
    deviceId: d.deviceId
  });
}

function goReplenishment() {
  if (!canReplenishment.value) {
    showError('无补货权限');
    return;
  }
  uni.navigateTo({ url: '/pages/replenishment/replenishment' });
}

async function onScan() {
  if (scanning.value) return;
  scanning.value = true;
  try {
    const id = await scanCabinetDeviceId();
    if (!id) return;
    const key = id.trim().toUpperCase();
    const hit = devices.value.find(
      (d) =>
        String(d.deviceId || '')
          .trim()
          .toUpperCase() === key
    );
    if (!hit?.deviceId) {
      showError('未找到该柜机或无权限');
      return;
    }
    setPreferredDeviceId(hit.deviceId);
    preferredId.value = hit.deviceId;
    goDetail(hit.deviceId);
  } finally {
    scanning.value = false;
  }
}

onShow(load);
onPullDownRefresh(() => load().finally(() => uni.stopPullDownRefresh()));

function lifecycleText(status?: string) {
  if (!status) return '';
  return dictLabel('device_lifecycle', status) || '';
}

/**
 * 柜机卡片指标（2026-12-14 二次整理）：
 *   · 填充率属「当前经营状态」⇒ 仍用 chip，与线路/盘点/温度/库存同排；
 *   · 最近核对 / 最近补货是**时间戳**，当 chip 会和状态标签混为一谈，且把 chips 行挤成两行
 *     ⇒ 收到地址下面一行弱化文字（cardTimeMeta），卡片信息层级更清楚。
 */
function cardMetricList(d: { fillRatePct?: number | null }): string[] {
  const parts: string[] = [];
  const pct = Number(d.fillRatePct);
  if (d.fillRatePct != null && Number.isFinite(pct)) {
    parts.push(`填充率 ${Math.min(100, Math.max(0, Math.round(pct)))}%`);
  }
  return parts;
}

/** 时间类指标：最近核对 · 最近补货（弱化小字，与状态 chips 区分） */
function cardTimeMeta(d: { lastCheckAt?: string | null; lastRestockAt?: string | null }): string {
  const parts: string[] = [];
  if (d.lastCheckAt) parts.push(`最近核对 ${formatDateTimeShort(d.lastCheckAt)}`);
  if (d.lastRestockAt) parts.push(`最近补货 ${formatDateTimeShort(d.lastRestockAt)}`);
  return parts.join(' · ');
}

function stockSummary(d: { oosSkuCount?: number | null; lowStockSkuCount?: number | null }) {
  // 两项都缺失=库存状态未知，不许与「无缺货」同貌（不显示 chip 会被读成健康）
  if (d.oosSkuCount == null && d.lowStockSkuCount == null) return '库存未知';
  const oos = Number(d.oosSkuCount || 0);
  const low = Number(d.lowStockSkuCount || 0);
  if (oos > 0 && low > 0) return `缺货 ${oos} · 低库存 ${low}`;
  if (oos > 0) return `缺货 ${oos}`;
  if (low > 0) return `低库存 ${low}`;
  return '';
}
</script>

<style scoped>
.meta.addr {
  /* 2026-11-10：编号行删掉后正文恢复整卡宽度，原先 380rpx 的窄上限已无理由，
     实测会把「深圳市罗湖区演示点位 B（CAB-OTHER）」截成「…（CAB-O…」。 */
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  /* 2026-12-14：地址是次要信息，降到小字；颜色用 muted 而时间戳用 subtle，
     两者上下相邻时才有前后层次（原先同色同档，看着像一坨灰字）。 */
  margin-top: 2rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
/* 时间类指标（最近核对/最近补货）：最弱一层，单行省略；与「导航」同处卡片底行 */
.meta.meta-time {
  flex: 1;
  min-width: 0;
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: var(--font-size-xs);
  color: var(--text-subtle);
}

.devices-page {
  padding: 0;
  padding-bottom: calc(var(--gap-md) + env(safe-area-inset-bottom));
  min-height: 100%;
  background: var(--page-tint);
  box-sizing: border-box;
}
.nav-place {
  width: 100%;
}
/* 搜索行（2026-12-14）：搜索框 + 扫码/补货两个 88rpx 热区按钮同排，替代原独立操作条 */
.filter-row {
  display: flex;
  align-items: center;
  gap: 12rpx;
}
/* 2026-12-17：.quick-act / .is-primary / .is-busy / .quick-act-hover 已随「扫码 / 补货任务」
   收敛到 app-button 删除（模板无引用）。 */
/* 无 page-body：卡片水平 gutter 由页面承担（对齐 M02） */
.devices-page > .card,
.devices-page .device-card {
  margin-left: var(--page-gutter);
  margin-right: var(--page-gutter);
  width: auto;
  max-width: none;
  box-sizing: border-box;
}
.device-card {
  display: flex;
  flex-direction: column;
  align-items: stretch;
  gap: 0;
  cursor: pointer;
  -webkit-tap-highlight-color: transparent;
  /* 2026-12-14 热区可证：整卡可点，显式两轴（实际高度由内容撑开） */
  min-width: 88rpx;
  min-height: 88rpx;
}
.device-card-hover {
  background: var(--page-bg) !important;
  opacity: 0.96;
}
.device-main {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--gap-sm);
}
/* 2026-11-10：状态标签并进名称行后不再独占右侧竖列，横向并排、整体靠右 */
.device-tags {
  display: flex;
  align-items: center;
  gap: var(--gap-xs);
  flex: 0 0 auto;
}
.tag {
  /* 2026-11-10 重排：标签从「右侧竖列、一列一个」改成名称行内并排，
     原 96rpx 最小宽 + 26rpx 字号会把名称挤没，收成内容宽度的小徽章。 */
  display: inline-block;
  min-width: 0;
  padding: 4rpx 14rpx;
  border-radius: var(--radius-tag);
  font-size: 22rpx;
  font-weight: 700;
  line-height: 1.4;
  text-align: center;
  white-space: nowrap;
  box-sizing: border-box;
}
.tag-lock {
  /* 只改配色，尺寸跟基础 .tag：同排的 在线/离线/补货中 都是基础档，
     单独把停售放大到 112/30rpx 没有任何依据（4c231022 顺带带进来的） */
  color: var(--warning);
  background: var(--warning-soft);
}
.tag-warn {
  color: var(--warning);
  background: var(--warning-soft);
}
.tag-on {
  color: var(--brand);
  background: var(--brand-soft);
}
.tag-off {
  color: var(--text-muted);
  background: var(--page-tint);
}
.star {
  /* MA-162：真机 13×16。给星星一个真实占位的 96rpx 槽位（字形靠左 ⇒ 视觉不位移），
     纵向再用 ::after 补到 96rpx。它在整卡可点的 device-card 内，上下约 15px 环形带归开关——
     嵌套小控件的固有取舍，按「开关优先」处理。 */
  display: inline-flex;
  align-items: center;
  justify-content: flex-start;
  min-width: 96rpx;
  min-height: 40rpx;
  padding: 0;
  position: relative;
  z-index: 1;
  flex-shrink: 0;
}
/* 2026-12-13（CB-103）：星标从字符「★」换成统一线性套图（未选=中性灰、选中=琥珀实心） */
.star-icon {
  width: 36rpx;
  height: 36rpx;
}
.star::after {
  content: '';
  position: absolute;
  inset: -28rpx 0;
}
.nav-link {
  /* MA-162：真机 38×16。同 aux-link 配方：min-width/min-height 让判据可证 + 纵向 inset。 */
  /* 2026-12-14：导航改为卡片底行（.card-foot）的右项，与「最近核对/补货」同行，不绝对定位。
     relative 是给热区伪元素当定位基准，别删（删了 ::before 会相对外层容器扩，吞掉相邻点击）。 */
  position: relative;
  align-self: center;
  margin-left: auto;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 96rpx;
  min-height: 48rpx;
  flex-shrink: 0;
  padding: 0;
  font-size: 26rpx;
  font-weight: 600;
  color: var(--brand);
  line-height: 1.2;
}
/* 🔴 热区扩量挂在 before 伪元素，不能挂 after：G08 箭头的 class app-link-chevron
   把 chevron 画在 after 上，同一元素只有一个 after，两条规则合并会把箭头甩到文字上方。
   （MA-162 热区；注释里不要写双冒号原文，热区门禁按选择器首个双冒号切分会被顶掉。） */
.nav-link::before {
  content: '';
  position: absolute;
  inset: -22rpx 0;
}
.nav-link-hover {
  opacity: 0.65;
}
.name,
.meta,
.online-dot {
  pointer-events: none;
}
.filters {
  position: sticky;
  top: 0;
  z-index: 5;
  isolation: isolate;
  background: var(--page-bg);
  padding: var(--gap-sm) var(--page-gutter) 12rpx;
}
.search {
  /* 对齐 ui-search：高 88rpx、20rpx 圆角、浅灰底（原来 72rpx/8rpx/白底，显得单薄） */
  flex: 1;
  min-width: 0;
  height: 88rpx;
  box-sizing: border-box;
  background: #f1f5f9;
  border: none;
  border-radius: var(--radius-control);
  padding: 0 28rpx;
  font-size: var(--font-size-body);
}
.chips {
  display: none;
}
.pref-hint {
  margin-top: 12rpx;
  display: flex;
  justify-content: space-between;
  font-size: var(--font-size-sm);
  color: var(--brand);
}
.pref-clear {
  /* 2026-12-14 热区可证：小字「清除」，纵向用伪元素扩到 88rpx */
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 32rpx;
  box-sizing: border-box;
  color: var(--text-muted);
}
.pref-clear::after {
  content: '';
  position: absolute;
  inset: -28rpx 0;
}
.empty {
  text-align: center;
  color: var(--text-muted);
}
.device-left {
  display: flex;
  /* 2026-12-14：缩略图垂直居中（用户「这个柜机图片居中」）——两侧高度差由 align-items
     居中吸收，不再顶到名称行。 */
  align-items: center;
  gap: var(--gap-sm);
  flex: 1;
  min-width: 0;
}
.device-info {
  flex: 1;
  min-width: 0;
}
.device-thumb {
  width: 96rpx;
  height: 96rpx;
  border-radius: var(--radius-control);
  background: var(--brand-soft);
  flex-shrink: 0;
}
.thumb-wrap {
  position: relative;
  width: 96rpx;
  height: 96rpx;
  flex-shrink: 0;
}
.online-dot {
  position: absolute;
  right: 0;
  bottom: 0;
  width: 16rpx;
  height: 16rpx;
  border-radius: 50%;
  border: 2rpx solid var(--card-bg);
}
.online-dot.on {
  background: var(--success);
  box-shadow: 0 0 8rpx rgba(22, 163, 74, 0.5);
}
.online-dot.off {
  background: var(--text-subtle);
}
/* 每个 meta 独占一行：小程序 <text> 默认 inline，缺 display 会与相邻 text 连排
   （真机实测「…入库 · 8°C固件 1.0.0」连成一句；.meta.addr 的 max-width 对 inline 亦无效） */
.meta {
  display: block;
}
.name {
  font-weight: 600;
  display: -webkit-box;
  -webkit-line-clamp: 2;
  -webkit-box-orient: vertical;
  overflow: hidden;
  font-size: var(--font-size-md);
  max-width: 100%;
  white-space: normal;
  word-break: break-all;
}
/* 2026-10-28：星星移到柜机名称旁并垂直居中（原在卡片右上角独立列，未居中） */
.name-row {
  display: flex;
  align-items: center;
  gap: var(--gap-xs);
  max-width: 100%;
}
.name-row .name {
  /* 2026-11-10：名称不再吃满整行（flex:1 会把星标顶到最右、和状态标签挤在一起），
     改成按内容宽度、超长才收缩省略，星标紧跟名称，状态标签靠 margin-left:auto 贴右。 */
  flex: 0 1 auto;
  min-width: 0;
}
.name-row .device-tags {
  margin-left: auto;
}
/* 2026-12-14：营收拆成「弱化标签 + 加大金额」两档，金额是卡片里唯一的大数字 */
.rev-row {
  display: flex;
  align-items: baseline;
  gap: var(--gap-xs);
  margin-top: 6rpx;
}
.rev-label {
  font-size: var(--font-size-xs);
  color: var(--text-muted);
}
.rev-num {
  font-size: 32rpx;
  font-weight: 700;
  line-height: 1.2;
  color: var(--brand);
}
.meta.stock-warn {
  color: var(--warning);
}
/* 卡片状态/经营指标 chips 行（2026-10-25 排版优化）：flex wrap 逐项成胶囊，
   规避历史「inline 拼接连句」的换行坑（lessons：.meta.addr 注释） */
.stat-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: var(--gap-xs) 12rpx;
  margin-top: var(--gap-sm);
  max-width: 100%;
}
/* 底行：时间戳（左弱化）+ 导航（右）。2026-12-14 起导航不再与 chips 同行——
   它有 96rpx 最小宽，四枚 chip 时会把 chips 挤成两行。 */
.card-foot {
  display: flex;
  align-items: center;
  gap: var(--gap-xs);
  margin-top: var(--gap-xs);
}
/* 停售原因长句 2026-11-10 起不在卡片展示（理由见模板注释），样式随之删除 */
.stat-chip {
  display: inline-block;
  padding: 4rpx 14rpx;
  border-radius: var(--radius-pill);
  font-size: var(--font-size-xs);
  line-height: 1.5;
  color: var(--text-muted);
  background: var(--page-tint);
  max-width: 100%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  box-sizing: border-box;
}
.stat-chip-warn {
  color: var(--warning);
  background: var(--warning-soft);
}
</style>
