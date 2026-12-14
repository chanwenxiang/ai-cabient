<template>
  <view class="page">
    <app-nav-bar title="备货单" home-url="/pages/home/home" />
    <view class="page-body">
      <view class="tabs">
        <view
          role="button"
          aria-label="待确认"
          class="tab"
          :class="{ on: tab === 'pending' }"
          @click="tab = 'pending'"
          >待确认{{ pendingCabinetCount ? `（${pendingCabinetCount}）` : '' }}</view
        >
        <view
          role="button"
          aria-label="已生成"
          class="tab"
          :class="{ on: tab === 'generated' }"
          @click="tab = 'generated'"
          >已生成{{ generatedGroups.length ? `（${generatedGroups.length}）` : '' }}</view
        >
      </view>

      <input
        v-model="keyword"
        class="filter-input"
        type="text"
        placeholder="按柜机名称或编码筛选"
        aria-label="按柜机名称或编码筛选柜机"
      />

      <!-- ── 待确认：柜内在架商品全集 + 确认量可下调（补满口径） ─────────── -->
      <block v-if="tab === 'pending'">
        <view class="summary">
          <view class="summary-copy">
            <text class="summary-title">{{
              visiblePendingGroups.length
                ? `${visiblePendingGroups.length} 台柜机待备货`
                : '暂无待备货柜机'
            }}</text>
            <text class="summary-sub">{{
              pendingSkuCount ? `${pendingSkuCount} 种缺货商品` : '各柜已补满，无需备货'
            }}</text>
          </view>
          <!-- 手动生成：逐行看柜内全量 SKU 的库存明细与上限，单独一页（2026-10-30 用户要求保留） -->
          <view class="summary-tools">
            <text class="tool-link" role="button" aria-label="批量备货" @click="goPrepGenerate"
              >批量备货</text
            >
          </view>
        </view>

        <view v-if="previewLoading" class="empty-inline">{{ loadingLabel('备货单') }}</view>
        <block v-else-if="visiblePendingGroups.length">
          <view v-for="group in visiblePendingGroups" :key="group.deviceId" class="card">
            <view class="group-head" role="button" @click="toggleGroup(group)">
              <view class="check" :class="{ on: group.checked }">{{
                group.checked ? '✓' : ''
              }}</view>
              <view class="group-copy">
                <text class="group-name">{{ group.deviceName }}</text>
                <text class="group-meta"
                  >待补 {{ group.items.length }} 种 · 确认
                  {{
                    groupMultiUnit(group) ? '多单位' : groupUnits(group) + groupUnit(group)
                  }}</text
                >
              </view>
            </view>
            <!-- 库存按柜汇总（2026-10-30 用户拍板）：明细行不再逐行重复 -->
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
                  }}<text v-if="item.qty !== item.suggestQty"> · 已下调</text></text
                >
                <text class="sku-stock"
                  >当前库存 {{ item.currentQty }}{{ item.unit }} · 容量
                  {{ item.capacity > 0 ? `${item.capacity}${item.unit}` : '未设' }}</text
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
                <text class="qty-val">{{ item.qty }}{{ item.unit }}</text>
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
            :disabled="submitting || !submittableCount || !canRequest"
            :loading="submitting"
            :label="submitLabel"
            @click="submit"
          />
          <text v-if="!canRequest" class="err">{{
            permUnknown ? '网络异常，暂时无法确认权限，请重试' : '当前账号无补货发起权限，仅可查看'
          }}</text>
        </block>
        <view v-else class="card">
          <empty-state
            :title="pendingGroups.length ? '没有匹配的柜机' : '暂无待备货商品'"
            :hint="pendingGroups.length ? '换个名称或编码试试' : '各柜内商品已补满'"
          />
        </view>
      </block>

      <!-- ── 已生成：进行中补货任务的领货清单（事后反推） ──────────────── -->
      <block v-else>
        <view v-if="generatedLoading" class="empty-inline">{{ loadingLabel('备货单') }}</view>
        <block v-else>
          <view v-if="generatedGroups.length" class="sort-bar">
            <!-- 2026-12-14 用户拍板：两枚「最新在前 / 最早在前」合成一枚，点按切换 -->
            <view
              role="button"
              :aria-label="
                generatedSort === 'desc'
                  ? '当前最新在前，点按改为最早在前'
                  : '当前最早在前，点按改为最新在前'
              "
              class="sort-btn"
              @click="toggleGeneratedSort"
              >排序：{{ generatedSort === 'desc' ? '最新在前' : '最早在前' }} ⇅</view
            >
          </view>
          <view v-for="group in visibleGeneratedGroups" :key="group.deviceId" class="card">
            <view
              class="group-head"
              role="button"
              :aria-label="`${group.deviceName} ${group.taskCount} 个任务 去补货`"
              @click="goReplenishment(group.deviceId || '')"
            >
              <view class="group-copy">
                <text class="group-name">{{ group.deviceName }}</text>
                <text class="group-meta"
                  >{{ group.deviceId }} · {{ group.taskCount }} 个补货任务</text
                >
                <text v-if="taskTimeText(group)" class="group-time">
                  生成于 {{ taskTimeText(group) }}
                </text>
              </view>
              <text class="group-go app-link-chevron">去补货</text>
            </view>
            <view
              v-for="row in group.items"
              :key="row.skuId"
              class="line-row"
              role="button"
              :aria-label="`备货 ${row.skuName} ${prepPackText(row)}`"
              @click="goReplenishment(group.deviceId || '')"
            >
              <image
                v-if="imgOf(row.imageUrl, row.skuId)"
                class="sku-thumb"
                :src="thumbUrl(imgOf(row.imageUrl, row.skuId), 200)"
                mode="aspectFill"
                lazy-load
              />
              <view v-else class="sku-thumb sku-thumb--fallback">
                <text class="sku-thumb-text">{{
                  (row.skuName || row.skuId || '?').slice(0, 1)
                }}</text>
              </view>
              <view class="line-copy">
                <text class="sku-name">{{ row.skuName }}</text>
                <text class="sku-meta">
                  仓库库存 {{ row.stockUnits ?? 0 }}{{ row.unit
                  }}{{ row.stockShort ? ' · 库存不足' : '' }}
                </text>
              </view>
              <text class="qty-val">备 {{ prepPackText(row) }}</text>
            </view>
            <!-- 2026-12-14：分仓无可用库存时任务照建但无出库单/明细行，不能只剩一个空卡片 -->
            <text v-if="!(group.items || []).length" class="group-empty"
              >该任务未生成出库单（分仓无可用库存），点上方「去补货」查看任务</text
            >
          </view>
          <view v-if="!visibleGeneratedGroups.length" class="card">
            <empty-state
              :title="
                generatedGroups.length
                  ? '没有匹配的柜机'
                  : recentTasks.length
                    ? '暂无进行中的备货任务'
                    : '暂无备货记录'
              "
              :hint="
                generatedGroups.length
                  ? '换个名称或编码试试'
                  : recentTasks.length
                    ? '已完成的备货任务见下方「最近备货记录」'
                    : '切到「待确认」生成备货任务'
              "
            />
          </view>
          <!-- 2026-12-14 用户「生成了在哪看」：任务完成后就不再是「进行中」，
               只列进行中会让人以为没生成。这里补一段含已完成/已取消的最近记录。 -->
          <view v-if="recentTasks.length" class="card recent-block">
            <text class="recent-title">最近备货记录（含已完成）</text>
            <view
              v-for="t in recentTasks"
              :key="t.taskId"
              class="recent-row"
              role="button"
              :aria-label="`${t.deviceName || t.deviceId} ${taskStatusLabel(t.status)} 查看任务`"
              @click="goReplenishment(t.deviceId || '')"
            >
              <view class="recent-copy">
                <text class="recent-name">{{ t.deviceName || t.deviceId }}</text>
                <text class="recent-meta"
                  >{{ taskStatusLabel(t.status) }} ·
                  {{ formatDateTimeShort(t.createdAt || t.completedAt, '') }}</text
                >
              </view>
              <text class="group-go app-link-chevron">查看</text>
            </view>
          </view>
        </block>
      </block>
    </view>
  </view>
</template>

<script setup lang="ts">
/**
 * 备货单（CB-072 视图页）：
 * - 待确认：只列有缺口的行（建议量 = 上限 − 当前库存 − 已领未上柜 > 0）；
 *   确认量可下调、不能超过建议量；库存按柜汇总（当前 / 配送后）；
 *   底部「确认生成」逐柜调 self-initiate（幂等键/出库/明细复用既有链路）。
 *   柜内全量在架 SKU 属于「批量备货」页，两页分工（2026-10-30 用户拍板；
 *   2026-12-09 改名：生成备货单→批量备货，与单柜的「临时补货」区分）。
 * - 已生成：进行中补货任务的出库行 × 件装换算 × 分仓库存（事后反推）。
 */
import { computed, ref } from 'vue';
import { onShow, onPullDownRefresh } from '@dcloudio/uni-app';
import { loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import AppButton from '@aicabinet/shared-uni/components/app-button.vue';
import AppNavBar from '@aicabinet/shared-uni/components/app-nav-bar.vue';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { hasPerm, isMerchantLoggedIn, merchantApi } from '@/utils/merchant-api';
import { seedMerchantMeDisplayCache, useMerchantMe } from '@/composables/useMerchantMe';
import { isRetriableMpTransportError } from '@aicabinet/shared-uni/request';
import {
  decidePrepResubmitWithRefresh,
  nextPrepRequestNo,
  prepSubmitFingerprint,
  takePrepRequestNo,
  type PrepSubmitOutcome
} from '@/utils/self-replenish-submit';
import { matchDeviceKeyword } from '@/utils/prep-filter';
import { sortByGeneratedTime, taskTimeMs } from '@/utils/prep-order';
import { formatDateTimeShort } from '@aicabinet/shared-uni/format';
import { prepPackText } from '@/utils/prep-pack';
import { thumbUrl } from '@aicabinet/shared-uni/product-image';
import { showError, showSuccess, showLongError } from '@/utils/notify';
import type {
  OpenApiMerchantPrepGroupDto,
  OpenApiMerchantPrepPreviewGroupDto,
  OpenApiReplenishmentTaskDto
} from '@aicabinet/shared-types';

/** 待确认页内视图行：勾选态 + 确认量；合计按全柜在架商品算（已满行的库存也要计入） */
interface PrepGroupView {
  deviceId: string;
  deviceName: string;
  /** 本柜最近一张补货任务的状态（预览快照；无任务时 null），供改量重提判据 */
  lastTaskStatus?: string | null;
  checked: boolean;
  /** 全柜在架商品的账面合计（含已满、不在下方列表里的 SKU） */
  currentTotal: number;
  /** 全柜在架商品的已领未上柜合计 */
  inTransitTotal: number;
  /** 只含有缺口的行（建议量 > 0） */
  items: {
    skuId: string;
    skuName: string;
    /** 商品图（sku_catalog.image_url，可能为空 ⇒ 模板用名称首字兜底） */
    imageUrl: string;
    unit: string;
    /** 确认量：默认=建议量，可下调 */
    qty: number;
    /** 建议量 = 上限 − 当前库存 − 已领未上柜，同时也是上调上限 */
    suggestQty: number;
    currentQty: number;
    capacity: number;
    inTransitQty: number;
  }[];
}

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
// MA-548：refreshMe 失败是「权限不可知」——不能误报「无补货权限」
const permUnknown = ref(false);
const tab = ref<'pending' | 'generated'>('pending');
const keyword = ref('');
const generatedSort = ref<'desc' | 'asc'>('desc');

/** 2026-12-14：排序两枚小按钮合成一枚 ⇅ 切换（desc ⇄ asc） */
function toggleGeneratedSort() {
  generatedSort.value = generatedSort.value === 'desc' ? 'asc' : 'desc';
}

const previewLoading = ref(true);
const generatedLoading = ref(true);
const submitting = ref(false);
/**
 * 逐柜幂等键（V401）——必须活在页面级：本页部分失败后 `loadPreview()` 会把已成功的柜
 * 重新勾上（`checked: items.length > 0`），用户直接再点提交时若换了新键，
 * 后端 `clientRequestNo` 查重失效 ⇒ 重复建任务 + 重复扣分仓库存。
 * 存续语义见 `nextPrepRequestNo`（成功/传输未知保留，业务失败清）。
 */
const prepRequestNos = new Map<string, string>();
/**
 * 上次**成功**提交的明细指纹（P0-3 残留，2026-11-10）：后端按 key 回放不核对明细，
 * 改量后重提若复用旧键会把旧任务当结果返回、改量被静默吞掉；换新键又会重复建任务。
 * 故指纹不同 ⇒ 显式拦截并指引去「补货任务」页改量。仅成功时写入（传输未知不写）。
 * 本页部分失败后 loadPreview 会把已成功柜重新勾上，是该拦截的实际触发入口。
 */
const prepSuccessFingerprints = new Map<string, string>();
const pendingGroups = ref<PrepGroupView[]>([]);
const generatedGroups = ref<OpenApiMerchantPrepGroupDto[]>([]);
/** 最近备货任务（含已完成/已取消）：任务完成后不在「进行中」组里，靠它兜住「生成了在哪看」 */
const recentTasks = ref<OpenApiReplenishmentTaskDto[]>([]);

const canRequest = computed(() => hasPerm(me.value, 'merchant:replenishment:request'));
/** 筛选只作用于下方列表与提交范围；tab 上的柜数仍是全集 */
const visiblePendingGroups = computed(() =>
  pendingGroups.value.filter((g) => matchDeviceKeyword(keyword.value, g))
);
/** 已生成按本柜最近一张任务的创建时间排序（正/倒序可切），同时间按编码兜底 */
const sortedGeneratedGroups = computed(() =>
  sortByGeneratedTime(generatedGroups.value, generatedSort.value)
);
const visibleGeneratedGroups = computed(() =>
  sortedGeneratedGroups.value.filter((g) => matchDeviceKeyword(keyword.value, g))
);
const pendingSkuCount = computed(() =>
  visiblePendingGroups.value.reduce((sum, g) => sum + g.items.length, 0)
);
/** 有待补商品的柜数（全满的柜不计） */
const pendingCabinetCount = computed(
  () => pendingGroups.value.filter((g) => groupLineCount(g) > 0).length
);
const submittableCount = computed(
  () => visiblePendingGroups.value.filter((g) => g.checked && groupLineCount(g) > 0).length
);
const submitLabel = computed(() =>
  submitting.value ? '生成中…' : `确认生成（${submittableCount.value} 台柜）`
);

onShow(async () => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  // 2026-12-14「生成了在哪看」：批量备货成功返回时落在「已生成」，一次性交接读后即删
  try {
    if (uni.getStorageSync('prep_list_focus_tab') === 'generated') {
      tab.value = 'generated';
    }
    uni.removeStorageSync('prep_list_focus_tab');
  } catch {
    /* ignore */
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
  void loadAll();
});

onPullDownRefresh(() => loadAll().finally(() => uni.stopPullDownRefresh()));

async function loadAll() {
  await Promise.all([loadPreview(), loadGenerated(), loadSkuImages(), loadRecentTasks()]);
}

/** 最近备货记录：任务列表接口含已完成/已取消（最多取 6 条，按生成时间倒序） */
async function loadRecentTasks() {
  try {
    const rows = (await merchantApi.replenishmentTasks()) || [];
    const ts = (t: OpenApiReplenishmentTaskDto) => {
      const ms = new Date(t.createdAt || t.completedAt || 0).getTime();
      return Number.isFinite(ms) ? ms : 0;
    };
    recentTasks.value = rows
      .slice()
      .sort((a, b) => ts(b) - ts(a))
      .slice(0, 6);
  } catch {
    recentTasks.value = [];
  }
}

function taskStatusLabel(status?: string) {
  if (status === 'COMPLETED') return '已完成';
  if (status === 'CANCELLED') return '已取消';
  if (status === 'IN_PROGRESS') return '进行中';
  return '待开始';
}

/**
 * 2026-12-14 用户「要后台的商品图」：备货接口的 imageUrl 要等后端新版本部署，
 * 这里先用商户定价接口（本来就带 imageUrl）建 skuId→图 映射兜底，部署后接口直出优先。
 * 图只是增强：失败静默，行内回落到名称首字。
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

async function loadPreview() {
  try {
    // 取全量（includeZero=true）再在页内分流：列表只留缺口行，柜级合计要把已满 SKU 也算进去
    const rows = await merchantApi.replenishmentPrepPreview(true);
    pendingGroups.value = toView(rows || []);
  } catch (e) {
    pendingGroups.value = [];
    showLongError(e, '备货单加载失败');
  } finally {
    previewLoading.value = false;
  }
}

async function loadGenerated() {
  try {
    generatedGroups.value = (await merchantApi.replenishmentPrepList()) || [];
  } catch (e) {
    generatedGroups.value = [];
    showLongError(e, '备货单加载失败');
  } finally {
    generatedLoading.value = false;
  }
}

function toView(rows: OpenApiMerchantPrepPreviewGroupDto[]): PrepGroupView[] {
  // MA-549：保留上一轮用户调的确认量与勾选（否则 onShow/下拉/切回即回落建议量并重新全勾，
  // 用户没察觉直接确认 ⇒ 按建议量建任务 + 扣分仓库存）。
  const prevQty = new Map<string, number>();
  const prevChecked = new Map<string, boolean>();
  for (const g of pendingGroups.value) {
    prevChecked.set(g.deviceId, g.checked);
    for (const it of g.items) prevQty.set(`${g.deviceId}|${it.skuId}`, it.qty);
  }
  return (
    rows
      .map((group) => {
        const deviceId = String(group.deviceId);
        const all = (group.items ?? []).map((item) => {
          const suggestQty = Number(item.suggestQty) || 0;
          const skuId = String(item.skuId);
          const had = prevQty.get(`${deviceId}|${skuId}`);
          return {
            skuId,
            skuName: String(item.skuName || item.skuId),
            imageUrl: String(item.imageUrl || ''),
            unit: String(item.unit || '支'),
            qty: had == null ? suggestQty : Math.max(0, Math.min(had, suggestQty)),
            suggestQty,
            currentQty: Number(item.currentQty) || 0,
            capacity: Number(item.capacity) || 0,
            inTransitQty: Number(item.inTransitQty) || 0
          };
        });
        const items = all.filter((item) => item.suggestQty > 0);
        const hadChecked = prevChecked.get(deviceId);
        return {
          deviceId,
          deviceName: String(group.deviceName || group.deviceId),
          lastTaskStatus: group.lastTaskStatus ?? null,
          currentTotal: all.reduce((sum, item) => sum + item.currentQty, 0),
          inTransitTotal: all.reduce((sum, item) => sum + item.inTransitQty, 0),
          checked: hadChecked == null ? items.length > 0 : hadChecked,
          items
        };
      })
      // 全柜已满的柜在备货单里没有可备的行，不展示
      .filter((group) => group.items.length > 0)
  );
}

/** 确认量钳在 [0, 建议量]：建议量就是「补满」，再多放不进柜 */
function setQty(item: PrepGroupView['items'][number], next: number) {
  item.qty = Math.max(0, Math.min(Math.round(next) || 0, item.suggestQty));
}

/** 勾选的柜机里至少有一件确认量 > 0 才能提交 */
function groupLineCount(group: PrepGroupView): number {
  return group.items.filter((item) => item.qty > 0).length;
}

function groupUnits(group: PrepGroupView): number {
  return group.items.reduce((sum, item) => sum + item.qty, 0);
}

function groupCurrentTotal(group: PrepGroupView): number {
  return group.currentTotal;
}

/** 配送后库存合计 = 全柜账面 + 全柜已领未上柜 + 本次确认量 */
function groupAfterTotal(group: PrepGroupView): number {
  return group.currentTotal + group.inTransitTotal + groupUnits(group);
}

function groupUnit(group: PrepGroupView): string {
  return group.items[0]?.unit || '支';
}
/** MA-564：同柜多单位时不能直接相加（20 支 + 17 瓶会显示成 37 支）——模板据此显示「多单位」 */
function groupMultiUnit(group: PrepGroupView): boolean {
  return new Set(group.items.map((i) => i.unit)).size > 1;
}

function toggleGroup(group: PrepGroupView) {
  group.checked = !group.checked;
}

function taskTimeText(group: OpenApiMerchantPrepGroupDto): string {
  return taskTimeMs(group) ? formatDateTimeShort(group.lastTaskAt, '') : '';
}

function goReplenishment(deviceId: string) {
  uni.navigateTo({
    url: `/pages/replenishment/replenishment?deviceId=${encodeURIComponent(deviceId)}`
  });
}

/** 手动生成：柜内全量 SKU 逐行明细（当前库存/配送后/上限）+ 勾选确认 */
function goPrepGenerate() {
  uni.navigateTo({ url: '/pages/prep-generate/prep-generate' });
}

/**
 * 提交时实时复查本柜最近任务状态（现成预览接口已带 lastTaskStatus，无需新 API）。
 * 只在「快照判拦」分支被调用，纠正「预览后、提交前被取消」的竞态；失败由调用方 fail-closed。
 */
async function refreshLastTaskStatus(deviceId: string): Promise<string | null> {
  const rows = await merchantApi.replenishmentPrepPreview(true);
  const row = (rows || []).find((r) => String(r.deviceId) === deviceId);
  return row?.lastTaskStatus ?? null;
}

/**
 * 逐柜确认建任务（顺序提交；单柜失败不中断其余柜）。
 * 幂等：每柜一次一键（V401 契约）——键存页面级，成功/传输未知都保留，重试复用同键幂等返回原任务。
 */
async function submit() {
  if (submitting.value) return;
  const targets = visiblePendingGroups.value.filter((g) => g.checked && groupLineCount(g) > 0);
  if (!targets.length) {
    showError('请至少勾选一台柜机，且确认量不能全为 0');
    return;
  }
  submitting.value = true;
  const okTasks: string[] = [];
  const failures: string[] = [];
  for (const group of targets) {
    // 下调到 0 的行不建任务行（整柜全 0 的柜已在上面剔除）
    const lines = group.items
      .filter((item) => item.qty > 0)
      .map((item) => ({ skuId: item.skuId, qty: item.qty }));
    // P0-3 / R2-B1：该柜已成功建任务且本次改量 ⇒ 按「那张任务还活着没有」分流：
    //   进行中/状态未知 ⇒ 拦下，让用户去任务页改量（复用旧键会静默回放旧数量）；
    //   已取消/已完成   ⇒ 旧键作废、按新意图真提一次（否则提示去改量，而任务页里没有可改的任务）
    const fingerprint = prepSubmitFingerprint(lines);
    const verdict = await decidePrepResubmitWithRefresh(
      {
        prevFingerprint: prepSuccessFingerprints.get(group.deviceId),
        fingerprint,
        lastTaskStatus: group.lastTaskStatus
      },
      group.deviceId,
      refreshLastTaskStatus
    );
    if (verdict === 'block_changed_with_active_task') {
      failures.push(
        `${group.deviceName}：该柜任务状态暂时无法确认（可能仍在进行中），本次改量未提交；请稍后重试，或到「补货任务」页确认`
      );
      continue;
    }
    if (verdict === 'renew_after_ended_task') {
      // 旧键指向已结束的任务：继续用会被后端回放成「已生成」旧任务（COMPLETED），
      // 或直接 409（CANCELLED）——两种都是假结果。作废后 takePrepRequestNo 会生成新键。
      prepRequestNos.delete(group.deviceId);
      prepSuccessFingerprints.delete(group.deviceId);
    }
    // 每柜独立幂等键（存在页面级 store）：设备间互不重放；同柜重复提交=同一意图
    const clientRequestNo = takePrepRequestNo(prepRequestNos, group.deviceId);
    let outcome: PrepSubmitOutcome = 'business_error';
    try {
      const body = {
        deviceId: group.deviceId,
        lines,
        clientRequestNo
      };
      const task = await merchantApi.selfInitiateReplenishment(body);
      outcome = 'success';
      prepSuccessFingerprints.set(group.deviceId, fingerprint);
      okTasks.push(`${group.deviceName}（任务 ${task.taskId}）`);
    } catch (e) {
      if (isRetriableMpTransportError(e)) outcome = 'transport_error';
      failures.push(`${group.deviceName}：${e instanceof Error ? e.message : '提交失败'}`);
    } finally {
      // 成功也保留：本页部分失败会把已成功柜重新勾上，重提必须复用同键由后端回放
      if (!nextPrepRequestNo(clientRequestNo, outcome)) {
        prepRequestNos.delete(group.deviceId);
        prepSuccessFingerprints.delete(group.deviceId);
      }
    }
  }
  submitting.value = false;
  if (okTasks.length && !failures.length) {
    showSuccess(`已生成 ${okTasks.length} 台柜的备货任务`);
    tab.value = 'generated';
    await loadGenerated();
    return;
  }
  if (okTasks.length) {
    showLongError(
      `已生成：${okTasks.join('、')}。失败：${failures.join('；')}`,
      '部分柜机生成失败'
    );
    await loadPreview();
    await loadGenerated();
    return;
  }
  showLongError(failures.join('；') || '生成失败，请稍后重试', '生成失败');
}
</script>

<style scoped src="./prep-list.page.css"></style>
