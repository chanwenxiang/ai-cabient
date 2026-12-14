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

      <view v-if="loading" class="empty-inline">{{ loadingLabel('预览') }}</view>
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
              >建议 {{ item.suggestQty }}{{ item.unit
              }}<text v-if="item.suggestQty === 0"> · 已满</text
              ><text v-else-if="item.qty !== item.suggestQty"> · 已下调</text></text
            >
            <text class="sku-stock"
              >当前库存 {{ item.currentQty }}{{ item.unit }} · 容量
              {{ item.capacity > 0 ? `${item.capacity}${item.unit}` : '未设'
              }}<text v-if="item.inTransitQty > 0">
                · 已领未上柜 {{ item.inTransitQty }}{{ item.unit }}</text
              ></text
            >
          </view>
          <!-- 确认量可下调不可上调：上限就是「补满」，再多放不进柜 -->
          <view class="stepper">
            <view
              role="button"
              class="step-btn"
              :class="{ 'is-off': item.qty <= 0 }"
              aria-label="减少确认量"
              @click="setQty(item, item.qty - 1)"
              >−</view
            >
            <text class="qty-val">{{ item.qtyText }}</text>
            <view
              role="button"
              class="step-btn"
              :class="{ 'is-off': item.qty >= item.suggestQty }"
              aria-label="增加确认量"
              @click="setQty(item, item.qty + 1)"
              >+</view
            >
          </view>
        </view>
      </view>

      <app-button
        v-if="visibleGroups.length"
        :disabled="submitting || !submittableCount || !canRequest"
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
 * 按柜分组，建议量 0 的已满商品也列出）；确认 = 逐柜 POST /merchant/replenishment/self-initiate
 * （复用自主补货链路：出库扣账 + 补货任务 + clientRequestNo 幂等），不加备货单实体。
 * 与「备货单」页分工（2026-10-30 用户拍板）：那页只列缺口行，这页看整柜并按名称/编码筛选。
 */
import { computed, ref } from 'vue';
import { onLoad, onPullDownRefresh } from '@dcloudio/uni-app';
import { showError, showSuccess, showLongError } from '@/utils/notify';
import { loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import AppButton from '@aicabinet/shared-uni/components/app-button.vue';
import AppNavBar from '@aicabinet/shared-uni/components/app-nav-bar.vue';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { hasPerm, isMerchantLoggedIn, merchantApi } from '@/utils/merchant-api';
import { thumbUrl } from '@aicabinet/shared-uni/product-image';
import { seedMerchantMeDisplayCache, useMerchantMe } from '@/composables/useMerchantMe';
import { matchDeviceKeyword } from '@/utils/prep-filter';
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
    /** 建议量（支）= 上限 − 实际 − 已领未上柜，同时也是上调上限 */
    suggestQty: number;
    /** 件装数：把「支」换算成「X 件 + Y 支」展示（CB-061） */
    packQty: number;
    qtyText: string;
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
const groups = ref<PrepGroupView[]>([]);
const keyword = ref('');
const canRequest = computed(() => hasPerm(me.value, 'merchant:replenishment:request'));
/** 柜名或编码模糊匹配（大小写不敏感）；无关键字时就是全部柜机 */
const visibleGroups = computed(() =>
  groups.value.filter((g) => matchDeviceKeyword(keyword.value, g))
);
/** 勾选且确认量不全为 0 的柜——只有这些会真正建任务（筛选出来的才算数） */
const submittableCount = computed(
  () => visibleGroups.value.filter((g) => g.checked && groupLineCount(g) > 0).length
);
const submitLabel = computed(() =>
  submitting.value ? '生成中…' : `确认生成（${submittableCount.value} 台柜）`
);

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
  void loadPreview();
  void loadSkuImages();
});

onPullDownRefresh(() => loadPreview().finally(() => uni.stopPullDownRefresh()));

/** 件装换算：「X 件 + Y 支」，整件或拆零为 0 时省略对应段（与首页 prepPackText 同规则） */
function packText(qty: number, packQty: number, unit: string): string {
  const pack = Math.max(1, packQty || 1);
  const cases = Math.floor(qty / pack);
  const remain = qty % pack;
  const parts: string[] = [];
  if (cases > 0) parts.push(`${cases} 件`);
  if (remain > 0) parts.push(`${remain} ${unit}`);
  return parts.length ? parts.join(' + ') : `0 ${unit}`;
}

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
        qtyText: packText(suggestQty, packQty, unit),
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

/** 确认量钳在 [0, 建议量]：建议量就是「补满」，再多放不进柜 */
function setQty(item: PrepGroupView['items'][number], next: number) {
  const clamped = Math.max(0, Math.min(Math.round(next) || 0, item.suggestQty));
  item.qty = clamped;
  item.qtyText = packText(clamped, item.packQty, item.unit);
}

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
  return group.items.reduce((sum, item) => sum + item.currentQty + item.inTransitQty + item.qty, 0);
}

/** 勾选的柜机里至少有一件确认量 > 0 才能提交 */
function groupLineCount(group: PrepGroupView): number {
  return group.items.filter((item) => item.qty > 0).length;
}

async function loadPreview() {
  loading.value = true;
  try {
    // 手动生成要看柜内全量在架商品（建议量 0 也列），备货单页才只列缺货行
    const rows = await merchantApi.replenishmentPrepPreview(true);
    groups.value = toView(rows || []);
  } catch (e) {
    groups.value = [];
    showLongError(e, '预览加载失败');
  } finally {
    loading.value = false;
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
  const targets = visibleGroups.value.filter((g) => g.checked && groupLineCount(g) > 0);
  if (!targets.length) {
    showError('请至少勾选一台柜机，且确认量不能全为 0');
    return;
  }
  submitting.value = true;
  const okDevices: string[] = [];
  const failures: string[] = [];
  for (const group of targets) {
    try {
      await merchantApi.generatePrepOrder(group.deviceId);
      okDevices.push(group.deviceName);
    } catch (e) {
      failures.push(`${group.deviceName}：${e instanceof Error ? e.message : '生成失败'}`);
    }
  }
  submitting.value = false;
  if (okDevices.length && !failures.length) {
    showSuccess(`已生成 ${okDevices.length} 台柜的备货单`);
    // 2026-12-14 用户「生成了在哪看」：回到备货单页时直接落在「已生成」页签，
    // 否则停留「待确认」（该柜已消失）会让人以为没生成。一次性交接，读后即删。
    try {
      uni.setStorageSync('prep_list_focus_tab', 'generated');
    } catch {
      /* 存储失败不影响跳转 */
    }
    setTimeout(
      () => uni.navigateBack({ fail: () => uni.switchTab({ url: '/pages/home/home' }) }),
      900
    );
    return;
  }
  if (okDevices.length) {
    showLongError(
      `已生成：${okDevices.join('、')}。失败：${failures.join('；')}`,
      '部分柜机生成失败'
    );
    return;
  }
  showLongError(failures.join('；') || '生成失败，请稍后重试', '生成失败');
}
</script>

<style scoped src="./prep-generate.page.css"></style>
