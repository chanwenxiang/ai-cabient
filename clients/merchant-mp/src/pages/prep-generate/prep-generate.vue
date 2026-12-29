<template>
  <view class="page">
    <app-nav-bar title="批量备货" home-url="/pages/home/home" />
    <view class="page-body">
      <input
        v-model="keyword"
        class="filter-input"
        type="text"
        placeholder="按柜机名称或编码筛选"
        aria-label="按柜机名称或编码筛选柜机"
      />

      <text class="basis-hint"
        >建议补充量口径：有动销按近7日有销量日日均×7天目标覆盖（扣库存与已领未上柜、受容量钳制），无动销按容量缺口；建议为0不等于已补满</text
      >
      <text v-if="orgScopeUnknown" class="err"
        >组织范围未能确认（柜机列表拉取失败），已禁止生成备货单以免串组织，请下拉刷新重试</text
      >
      <text v-if="loadError && groups.length" class="err">{{ loadError }}，当前显示上次数据</text>
      <view v-if="loading" class="empty-inline">{{ loadingLabel('预览') }}</view>
      <view v-else-if="loadError && !groups.length" class="card">
        <error-state title="备货预览加载失败" hint="点下方按钮重试" @retry="loadPreview" />
      </view>
      <view v-else-if="!groups.length" class="card">
        <empty-state title="暂无可备货柜机" hint="名下柜机里没有已上架商品" />
      </view>
      <view v-else-if="!visibleGroups.length" class="card">
        <empty-state title="没有匹配的柜机" hint="换个名称或编码试试" />
      </view>

      <view v-for="group in visibleGroups" :key="group.deviceId" class="card">
        <view class="group-head" role="button" @click="toggleGroup(group)">
          <view class="check" :class="{ on: group.checked }">{{ group.checked ? '✓' : '' }}</view>
          <view class="group-copy">
            <text class="group-name">{{ group.deviceName }}</text>
            <text class="group-meta"
              >{{ group.deviceId }} · 待补 {{ groupLineCount(group) }}/{{ group.items.length }} 种 ·
              合计
              {{ groupMultiUnit(group) ? '多单位' : groupUnits(group) + groupUnit(group) }}</text
            >
          </view>
        </view>
        <view class="group-totals">
          <view class="total-cell">
            <text class="total-label">当前库存合计</text>
            <text class="total-val">{{
              groupMultiUnit(group) ? '多单位' : groupCurrentTotal(group) + groupUnit(group)
            }}</text>
          </view>
          <view class="total-cell">
            <text class="total-label">配送后库存合计</text>
            <text class="total-val is-after">{{
              groupMultiUnit(group) ? '多单位' : groupAfterTotal(group) + groupUnit(group)
            }}</text>
          </view>
        </view>
        <view v-for="item in group.items" :key="item.skuId" class="line-row">
          <!-- 2026-12-14 用户「有商品的地方都要有商品图」：备货行补商品图，无图用名称首字兜底 -->
          <image
            v-if="imgOf(item.imageUrl, item.skuId)"
            class="sku-thumb"
            :src="thumbUrl(imgOf(item.imageUrl, item.skuId), 200)"
            mode="aspectFill"
            lazy-load
          />
          <view v-else class="sku-thumb sku-thumb--fallback">
            <text class="sku-thumb-text">{{
              (item.skuName || item.skuId || '?').slice(0, 1)
            }}</text>
          </view>
          <view class="line-copy">
            <text class="sku-name">{{ item.skuName }}</text>
            <text class="sku-suggest"
              >建议补充 {{ prepQtyText(item.suggestQty, item.packQty, item.unit)
              }}<text v-if="item.suggestQty === 0"> · 暂无需补</text></text
            >
            <text class="sku-stock"
              >当前库存 {{ item.currentQty }}{{ item.unit }} · 容量
              {{ item.capacity > 0 ? `${item.capacity}${item.unit}` : '未设'
              }}<text v-if="item.inTransitQty > 0">
                · 已领未上柜 {{ item.inTransitQty }}{{ item.unit }}</text
              ></text
            >
          </view>
          <!--
            2026-12-15 审查修复：生成只落待锁定单据，确认量在备货单详情页改。
            原先这里的步进器与「已下调」提示不参与提交（生成接口只收柜机号），商户下调的值被
            静默丢弃 ⇒ 去掉无效控件，改量统一到详情页。
          -->
        </view>
      </view>

      <app-button
        v-if="visibleGroups.length"
        :disabled="submitting || !submittableCount || !canRequest || orgScopeUnknown"
        :loading="submitting"
        :label="submitLabel"
        @click="submit"
      />
      <text v-if="visibleGroups.length && !canRequest" class="err">{{
        permUnknown ? '网络异常，暂时无法确认权限，请重试' : '当前账号无补货发起权限，仅可查看预览'
      }}</text>
    </view>
  </view>
</template>

<script setup lang="ts">
/**
 * 手动生成备货单（A 方案，2026-10-29）：不依赖阈值、可提前生成。
 * 预览 = GET /merchant/replenishment/prep-preview?includeZero=true（柜内全量在架 SKU，
 * 按柜分组，建议量 0 的已满商品也列出）；确认 = 逐柜 POST /merchant/replenishment/prep-orders/generate
 * 只落 DRAFT 备货单（不出库、不建任务）；锁定备货单时才建补货任务与出库。
 * 与「备货单」页分工（2026-10-30 用户拍板）：那页只列缺口行，这页看整柜并按名称/编码筛选。
 */
import { computed, ref } from 'vue';
import { onLoad, onPullDownRefresh, onShow, onUnload } from '@dcloudio/uni-app';
import { showError, showSuccess, showLongError } from '@/utils/notify';
import { loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import AppButton from '@aicabinet/shared-uni/components/app-button.vue';
import AppNavBar from '@aicabinet/shared-uni/components/app-nav-bar.vue';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import ErrorState from '@aicabinet/shared-uni/components/error-state.vue';
import { hasPerm, isMerchantLoggedIn, merchantApi } from '@/utils/merchant-api';
import { thumbUrl } from '@aicabinet/shared-uni/product-image';
import { seedMerchantMeDisplayCache, useMerchantMe } from '@/composables/useMerchantMe';
import { matchDeviceKeyword } from '@/utils/prep-filter';
import { prepQtyText } from '@/utils/prep-pack';
import { getOrgFilter } from '@/utils/org-filter';
import { keepRowsInOrg, orgDeviceScope } from '@/utils/org-scope';
import type { OpenApiMerchantPrepPreviewGroupDto } from '@aicabinet/shared-types';

/** 页内视图行：勾选态 + 数值量 + 件装换算文案（口径同 CB-061「X 件 + Y 支」） */
interface PrepGroupView {
  deviceId: string;
  deviceName: string;
  /**
   * 本柜最近一张补货任务的状态（取预览那一刻的快照；无任务时 null/undefined）。
   * 只用于「改量重提」判据：任务已结束时改量是新意图，不该继续拦。
   */
  lastTaskStatus?: string | null;
  checked: boolean;
  items: {
    skuId: string;
    skuName: string;
    /** 商品图（sku_catalog.image_url，可能为空 ⇒ 模板用名称首字兜底） */
    imageUrl: string;
    unit: string;
    /** 确认量（支）——提交 body 的 qty 取它；默认=建议量，可下调 */
    qty: number;
    /** 建议补充量（最小单位）：动销覆盖口径见页头提示，受容量缺口钳制 */
    suggestQty: number;
    /** 件装数：把「支」换算成「X 件 + Y 支」展示（CB-061） */
    packQty: number;
    currentQty: number;
    capacity: number;
    inTransitQty: number;
  }[];
}

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
// MA-548：refreshMe 失败是「权限不可知」——不能误报「无补货权限」
const permUnknown = ref(false);
const loading = ref(false);
const submitting = ref(false);
/** 成功后延迟返回的定时器：用户 900ms 内手动返回时必须取消，否则多退一页 */
let returnTimer: ReturnType<typeof setTimeout> | null = null;
onUnload(() => {
  if (returnTimer !== null) clearTimeout(returnTimer);
});
/** 已选组织但设备表拉取失败/为空：范围不可知 ⇒ fail-closed 禁生成（原 fail-open 展示全部组织柜机） */
const orgScopeUnknown = ref(false);
const loadError = ref('');
const groups = ref<PrepGroupView[]>([]);
const keyword = ref('');
const canRequest = computed(() => hasPerm(me.value, 'merchant:replenishment:request'));
/** 柜名或编码模糊匹配（大小写不敏感）；无关键字时就是全部柜机 */
const visibleGroups = computed(() =>
  groups.value.filter((g) => matchDeviceKeyword(keyword.value, g))
);
/** 勾选且建议量不全为 0 的柜——只有这些会生成备货单（筛选出来的才算数） */
const submittableCount = computed(
  () => visibleGroups.value.filter((g) => g.checked && groupLineCount(g) > 0).length
);
const submitLabel = computed(() =>
  submitting.value ? '生成中…' : `生成备货单（${submittableCount.value} 台柜）`
);

let booted = false;
onLoad(async () => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  // MA-548：先 refreshMe 再判权限——冷启动 me 为 null 时 hasPerm 恒 false，会误报「无补货权限」
  try {
    await refreshMe();
    permUnknown.value = false;
  } catch {
    if (!isMerchantLoggedIn()) return;
    seedMerchantMeDisplayCache(me);
    permUnknown.value = !meFromServer.value;
  }
  booted = true;
  void loadPreview();
  void loadSkuImages();
});

// 切组织/从详情返回后预览与组织范围必须重拉，只 onLoad 会拿旧组织柜机生成
onShow(() => {
  if (!booted || !isMerchantLoggedIn()) return;
  void loadPreview();
  if (!Object.keys(skuImageMap.value).length) void loadSkuImages();
});

onPullDownRefresh(() => loadPreview().finally(() => uni.stopPullDownRefresh()));

function toView(rows: OpenApiMerchantPrepPreviewGroupDto[]): PrepGroupView[] {
  return rows.map((group) => {
    const items = (group.items ?? []).map((item) => {
      const unit = String(item.unit || '支');
      const packQty = Number(item.packQty) || 1;
      const suggestQty = Number(item.suggestQty) || 0;
      return {
        skuId: String(item.skuId),
        skuName: String(item.skuName || item.skuId),
        imageUrl: String(item.imageUrl || ''),
        unit,
        qty: suggestQty,
        suggestQty,
        packQty,
        currentQty: Number(item.currentQty) || 0,
        capacity: Number(item.capacity) || 0,
        inTransitQty: Number(item.inTransitQty) || 0
      };
    });
    return {
      deviceId: String(group.deviceId),
      deviceName: String(group.deviceName || group.deviceId),
      lastTaskStatus: group.lastTaskStatus ?? null,
      // 全柜已满的柜默认不勾（勾了也提交不出任务行）
      checked: items.some((item) => item.qty > 0),
      items
    };
  });
}

/** 确认量钳在 [0, 建议量]：建议量就是「补满」，再多放不进柜 —— 生成页不再提供下调，改量在详情页 */
function groupUnit(group: PrepGroupView): string {
  return group.items[0]?.unit || '支';
}
/** MA-564：同柜多单位时不能直接相加（20 支 + 17 瓶会显示成 37 支）——模板据此显示「多单位」 */
function groupMultiUnit(group: PrepGroupView): boolean {
  return new Set(group.items.map((i) => i.unit)).size > 1;
}

function groupUnits(group: PrepGroupView): number {
  return group.items.reduce((sum, item) => sum + item.qty, 0);
}

function groupCurrentTotal(group: PrepGroupView): number {
  return group.items.reduce((sum, item) => sum + item.currentQty, 0);
}

/** 配送后库存合计 = 全柜账面 + 全柜已领未上柜 + 本次确认量 */
function groupAfterTotal(group: PrepGroupView): number {
  // 未勾选的柜不会生成，配送后合计不得把它的建议量算进去
  const add = group.checked ? groupUnits(group) : 0;
  return group.items.reduce((sum, item) => sum + item.currentQty + item.inTransitQty, 0) + add;
}

/** 勾选的柜机里至少有一件确认量 > 0 才能提交 */
function groupLineCount(group: PrepGroupView): number {
  return group.items.filter((item) => item.qty > 0).length;
}

let previewSeq = 0;

async function loadPreview() {
  const seq = ++previewSeq;
  loading.value = true;
  loadError.value = '';
  try {
    // 手动生成要看柜内全量在架商品（建议量 0 也列），备货单页才只列缺货行
    const rows = await merchantApi.replenishmentPrepPreview(true);
    if (seq !== previewSeq) return;
    // 2026-12-15 审查 P2：与备货单页同口径按所选组织收窄（原先本页看全树、柜机/订单只看该组织）
    // 已选组织时设备表失败/为空 = 范围不可知：fail-closed（明示+禁生成），
    // 原 fail-open 会展示并可生成全部组织柜机，串组织建单。
    const org = getOrgFilter();
    let scope: Set<string> | null = null;
    let scopeUnknown = false;
    if (org) {
      try {
        const devices = (await merchantApi.devices()) || [];
        if (seq !== previewSeq) return;
        if (!devices.length) scopeUnknown = true;
        else scope = orgDeviceScope(org, devices);
      } catch {
        if (seq !== previewSeq) return;
        scopeUnknown = true;
      }
    }
    orgScopeUnknown.value = scopeUnknown;
    // 刷新保留勾选：代际守卫丢弃迟到响应，勾选按 deviceId 回填（原刷新全量重置勾选）
    const prevChecked = new Map(groups.value.map((g) => [g.deviceId, g.checked]));
    const next = toView(
      keepRowsInOrg(rows || [], scope, (g) => (g.deviceId ? String(g.deviceId) : undefined))
    );
    for (const g of next) {
      if (prevChecked.has(g.deviceId)) g.checked = prevChecked.get(g.deviceId) as boolean;
    }
    groups.value = next;
  } catch (e) {
    if (seq !== previewSeq) return;
    // 失败保留上次预览并明示，不落「暂无可备货柜机」假空态；组织范围未知时禁生成
    loadError.value = '预览加载失败';
    orgScopeUnknown.value = !!getOrgFilter();
    showLongError(e, '预览加载失败');
  } finally {
    if (seq === previewSeq) loading.value = false;
  }
}

/**
 * 2026-12-14 用户「要后台的商品图」：备货接口的 imageUrl 要等后端新版本部署，
 * 这里先用商户定价接口（本来就带 imageUrl）建 skuId→图 映射兜底，部署后接口直出优先。
 */
const skuImageMap = ref<Record<string, string>>({});
async function loadSkuImages() {
  try {
    const rows = (await merchantApi.pricing()) || [];
    const map: Record<string, string> = {};
    for (const s of rows) {
      const id = String(s?.skuId || '');
      if (id && s.imageUrl) map[id] = String(s.imageUrl);
    }
    skuImageMap.value = map;
  } catch {
    /* 无定价权限/网络失败：保持首字兜底 */
  }
}
function imgOf(dtoImage: string | undefined, skuId?: string) {
  return dtoImage || (skuId ? skuImageMap.value[skuId] : '') || '';
}

function toggleGroup(group: PrepGroupView) {
  group.checked = !group.checked;
}

/**
 * 一键生成备货单（CB-104 迁移）：批量备货页与备货单页同一模型——只落 DRAFT 备货单，
 * **不直接建补货任务**；商户进详情改量/核对后「锁定备货单」才生成任务与出库。
 * 同柜已有 DRAFT 时后端幂等返回原单，重复点不会覆盖已改确认值。
 */
async function submit() {
  if (submitting.value) return;
  if (!canRequest.value) {
    showError(permUnknown.value ? '网络异常，暂时无法确认权限，请重试' : '当前账号无补货发起权限');
    return;
  }
  if (orgScopeUnknown.value) {
    showError('组织范围未能确认，已禁止生成，请下拉刷新重试');
    return;
  }
  const targets = visibleGroups.value.filter((g) => g.checked && groupLineCount(g) > 0);
  if (!targets.length) {
    showError('请至少勾选一台柜机，且确认量不能全为 0');
    return;
  }
  submitting.value = true;
  const okDevices: string[] = [];
  const okDeviceIds = new Set<string>();
  const failures: string[] = [];
  for (const group of targets) {
    try {
      await merchantApi.generatePrepOrder(group.deviceId);
      okDevices.push(group.deviceName);
      okDeviceIds.add(group.deviceId);
    } catch (e) {
      failures.push(`${group.deviceName}：${e instanceof Error ? e.message : '生成失败'}`);
    }
  }
  if (okDevices.length && !failures.length) {
    // 保持 submitting 直到跳转，防 900ms 窗口内重复生成
    showSuccess(`已生成 ${okDevices.length} 台柜的备货单`);
    // 2026-12-14 用户「生成了在哪看」：回到备货单页时直接落在「已生成」页签，
    // 否则停留「待确认」（该柜已消失）会让人以为没生成。一次性交接，读后即删。
    try {
      uni.setStorageSync('prep_list_focus_tab', 'generated');
    } catch {
      /* 存储失败不影响跳转 */
    }
    returnTimer = setTimeout(
      () =>
        uni.navigateBack({
          fail: () =>
            uni.switchTab({
              url: '/pages/home/home',
              // M20：双跳转都失败时必须复位 submitting——此前页面永久卡在「生成中…」
              // 且按钮禁用，只能杀进程。复位后可重试/手动返回（生成本身已成功，
              // 同柜 DRAFT 幂等，重复生成不会覆盖已改确认值）。
              fail: () => {
                submitting.value = false;
                showError('备货单已生成，但自动返回失败，请手动返回查看');
              }
            })
        }),
      900
    );
    return;
  }
  submitting.value = false;
  if (okDevices.length) {
    showLongError(
      `已生成：${okDevices.join('、')}。失败：${failures.join('；')}`,
      '部分柜机生成失败'
    );
    // 已生成的柜取消勾选并刷新预览，重试只补失败柜
    for (const g of groups.value) if (okDeviceIds.has(g.deviceId)) g.checked = false;
    void loadPreview();
    return;
  }
  showLongError(failures.join('；') || '生成失败，请稍后重试', '生成失败');
}
</script>

<style scoped src="./prep-generate.page.css"></style>
