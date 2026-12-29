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
          >已生成{{ generatedCabinetCount ? `（${generatedCabinetCount}）` : '' }}</view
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
              pendingCabinetCount ? `${pendingCabinetCount} 台柜机待备货` : '暂无待备货柜机'
            }}</text>
            <text class="summary-sub">{{
              pendingCabinetCount
                ? `${pendingSkuCount} 种缺货商品${keyword.trim() ? ` · 筛选后 ${pendingToGenerateCount} 台` : ''}`
                : pendingGroups.length
                  ? '已生成备货单的柜机在「已生成」页签'
                  : '各柜已补满，无需备货'
            }}</text>
          </view>
          <!-- 手动生成：逐行看柜内全量 SKU 的库存明细与上限，单独一页（2026-10-30 用户要求保留） -->
          <view class="summary-tools">
            <!-- 2026-12-17 按钮收敛：.tool-link 描边小按钮 → app-button outline / sm / pill。
                 :block="false"：原 inline-flex 自适应宽（.summary-tools 右对齐）。 -->
            <app-button
              variant="outline"
              size="sm"
              shape="pill"
              :block="false"
              label="批量备货"
              aria-label="批量备货"
              @click="goPrepGenerate"
            />
          </view>
        </view>

        <text v-if="orgScopeUnknown" class="err"
          >组织范围未能确认（柜机列表拉取失败），已禁止生成备货单以免串组织，请下拉刷新重试</text
        >
        <view v-if="previewLoading" class="empty-inline">{{ loadingLabel('备货单') }}</view>
        <block v-else-if="pendingToGenerateCount">
          <view v-for="group in pendingToGenerateGroups" :key="group.deviceId" class="card">
            <view
              class="group-head"
              role="button"
              :aria-label="`${group.deviceName} 勾选`"
              @click="toggleGroup(group)"
            >
              <view class="check" :class="{ on: group.checked }">{{
                group.checked ? '✓' : ''
              }}</view>
              <view class="group-copy">
                <text class="group-name">{{ group.deviceName }}</text>
                <text v-if="group.routeCode || group.urgencyLabel" class="group-meta"
                  >{{ group.routeCode ? `线路 ${group.routeCode}` : ''
                  }}{{ group.routeCode && group.urgencyLabel ? ' · ' : ''
                  }}{{ group.urgencyLabel || '' }}</text
                >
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
                  >建议 {{ prepQtyText(item.suggestQty, item.packQty, item.unit) }}</text
                >
                <text class="sku-stock"
                  >当前库存 {{ item.currentQty }}{{ item.unit }} · 容量
                  {{ item.capacity > 0 ? `${item.capacity}${item.unit}` : '未设' }}
                  <text v-if="item.urgencyLabel"> · {{ item.urgencyLabel }}</text>
                  <text v-if="coverageText(item)"> · {{ coverageText(item) }}</text></text
                >
                <text v-if="allocationShortfallText(item)" class="sku-shortfall">{{
                  allocationShortfallText(item)
                }}</text>
              </view>
              <!--
                2026-12-15 审查修复：生成只落待锁定单据，确认量在备货单详情页改。
                原先这里的步进器与「已下调」提示不参与提交（生成接口只收柜机号），商户下调的值
                被静默丢弃 ⇒ 去掉无效控件，改量统一到详情页（已生成页签点「编辑数量」）。
              -->
            </view>
          </view>

          <app-button
            :disabled="submitting || !submittableCount || !canRequest || orgScopeUnknown"
            :loading="submitting"
            :label="submitLabel"
            @click="submit"
          />
          <text v-if="!canRequest" class="err">{{
            permUnknown ? '网络异常，暂时无法确认权限，请重试' : '当前账号无补货发起权限，仅可查看'
          }}</text>
        </block>
        <view v-else class="card">
          <!-- 三态空文案：筛选无命中 / 筛选内柜机都已生成单（去已生成改量） / 真的没有缺货 -->
          <empty-state :title="pendingEmptyTitle" :hint="pendingEmptyHint" />
        </view>
      </block>

      <!-- ── 已生成：备货单（CB-104，可改量/核对，锁定才生成补货任务）+ 最近补货任务 ── -->
      <block v-else>
        <!-- 跨单按商品汇总 + 清单图片（CB-104「汇总 / 打印」）：只汇总未撤销的单 -->
        <view v-if="hasActivePrepOrders" class="summary-tip-row">
          <text class="summary-tip">按商品合并全部未撤销备货单</text>
        </view>
        <!-- 2026-12-16 用户「这俩个一行平分显示」：汇总/清单图片 与 排序 两枚按钮同行等宽；
             排序同时作用于备货单卡片与补货任务组，放列表最上避免误以为只管任务。
             2026-12-17 按钮收敛：.tool-link / .sort-btn → app-button outline / sm / pill；
             等分由宿主类 .split-btn（flex:1 1 0）承担，内部按钮默认 block 撑满宿主。 -->
        <view v-if="hasActivePrepOrders || sortableCount > 1" class="prep-toolbar">
          <app-button
            v-if="hasActivePrepOrders"
            class="split-btn"
            variant="outline"
            size="sm"
            shape="pill"
            label="汇总 / 清单图片"
            aria-label="备货汇总与清单图片"
            @click="goPrepSummary"
          />
          <app-button
            v-if="sortableCount > 1"
            class="split-btn"
            variant="outline"
            size="sm"
            shape="pill"
            :aria-label="
              generatedSort === 'desc'
                ? '当前最新在前，点按改为最早在前'
                : '当前最早在前，点按改为最新在前'
            "
            :label="`排序：${generatedSort === 'desc' ? '最新在前' : '最早在前'} ⇅`"
            @click="toggleGeneratedSort"
          />
        </view>
        <!-- 🔴 2026-12-15 审查 P2-1：接口单次窗口 200 张，超出部分不返回——必须显式告知，不能静默少单 -->
        <text v-if="prepOrdersTruncated" class="window-tip"
          >备货单超过单页 200 张，此处只显示最近的部分（更早的单请在后台查询）</text
        >
        <!-- B5 批量锁定：勾选待锁定单一次锁定，不必逐柜进详情 -->
        <view v-if="draftPrepOrders.length && canRequest" class="prep-toolbar">
          <app-button
            class="split-btn"
            variant="outline"
            size="sm"
            shape="pill"
            :label="allDraftPicked ? '取消全选待锁定' : `全选待锁定（${draftPrepOrders.length}）`"
            @click="togglePickAllDrafts"
          />
          <app-button
            class="split-btn"
            size="sm"
            shape="pill"
            :disabled="!pickedPrepIds.length"
            :loading="batchLocking"
            :label="`批量锁定（${pickedPrepIds.length}）`"
            @click="batchLockPicked"
          />
        </view>
        <!-- 备货单列表：DRAFT 待锁定可编辑，LOCKED 已锁定可去补货/撤销 -->
        <view v-for="o in visiblePrepOrders" :key="o.prepOrderId" class="card prep-order-card">
          <view
            class="po-head"
            role="button"
            :aria-label="`${o.deviceName} 备货单 查看`"
            @click="goPrepOrderDetail(o)"
          >
            <view class="po-copy">
              <text class="group-name">{{ o.deviceName }}</text>
              <text class="group-meta"
                >{{ o.deviceId }} · {{ o.itemCount }} 种 · 确认 {{ o.confirmUnits }}</text
              >
              <text class="group-time"
                >生成于 {{ formatDateTimeShort(o.generatedAt || '', '') }}</text
              >
            </view>
            <view
              v-if="o.status === 'DRAFT' && canRequest"
              class="check"
              :class="{ on: isPrepPicked(o) }"
              role="button"
              :aria-label="`选择 ${o.deviceName} 备货单批量锁定`"
              @click.stop="togglePickPrep(o)"
              >{{ isPrepPicked(o) ? '✓' : '' }}</view
            >
            <text
              class="po-status"
              :class="
                o.status === 'LOCKED' ? 'locked' : o.status === 'CANCELLED' ? 'cancelled' : 'draft'
              "
              >{{ prepOrderStatusLabel(o.status) }}</text
            >
          </view>
          <!-- 2026-12-17 按钮收敛：.po-btn → app-button（outline / danger-outline，sm + pill）。
               等宽平分由宿主类 .split-btn 承担（页面 CSS 只能命中 app-button 的宿主节点）。 -->
          <view class="po-actions">
            <app-button
              class="split-btn"
              variant="outline"
              size="sm"
              shape="pill"
              :label="o.status === 'DRAFT' ? '编辑数量' : '查看明细'"
              @click="goPrepOrderDetail(o)"
            />
            <app-button
              v-if="o.status === 'DRAFT' && canRequest"
              class="split-btn"
              variant="danger-outline"
              size="sm"
              shape="pill"
              label="撤销"
              :loading="cancellingId === Number(o.prepOrderId)"
              :disabled="!!cancellingId"
              @click="cancelPrepOrder(o)"
            />
            <app-button
              v-else-if="o.status === 'LOCKED' && o.taskId"
              class="split-btn"
              variant="outline"
              size="sm"
              shape="pill"
              label="去补货"
              @click="goReplenishment(o.deviceId || '', o.taskId)"
            />
          </view>
        </view>

        <view v-if="generatedLoading" class="empty-inline">{{ loadingLabel('备货单') }}</view>
        <block v-else>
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
                  仓库库存 {{ row.stockUnits ?? '—' }}{{ row.stockUnits == null ? '' : row.unit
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
          <view v-if="generatedEmptyTitle" class="card">
            <empty-state :title="generatedEmptyTitle" :hint="generatedEmptyHint" />
          </view>
          <!-- 已备货单默认收起（V568 终态）：它们已退出汇总/拣货清单，只在需要回看时展开 -->
          <view v-if="completedPrepOrders.length" class="card cancelled-block">
            <view
              role="button"
              class="cancelled-head"
              :aria-label="showCompleted ? '收起已备货备货单' : '展开已备货备货单'"
              @click="showCompleted = !showCompleted"
            >
              <text class="cancelled-title">已备货（{{ completedPrepOrders.length }}）</text>
              <text class="cancelled-toggle">{{ showCompleted ? '收起' : '展开' }}</text>
            </view>
            <view
              v-for="o in showCompleted ? completedPrepOrders : []"
              :key="o.prepOrderId"
              class="recent-row"
              role="button"
              :aria-label="`${o.deviceName} 已备货备货单 查看明细`"
              @click="goPrepOrderDetail(o)"
            >
              <view class="recent-copy">
                <text class="recent-name">{{ o.deviceName }}</text>
                <text class="recent-meta"
                  >{{ o.deviceId }} · {{ o.itemCount }} 种 · 确认 {{ o.confirmUnits }} ·
                  {{ formatDateTimeShort(o.generatedAt || '', '') }}</text
                >
              </view>
              <text class="group-go app-link-chevron">查看</text>
            </view>
          </view>
          <!-- 已撤销单默认收起：主视图只留待锁定/已锁定；撤销后想回看明细仍能展开 -->
          <view v-if="cancelledPrepOrders.length" class="card cancelled-block">
            <view
              role="button"
              class="cancelled-head"
              :aria-label="showCancelled ? '收起已撤销备货单' : '展开已撤销备货单'"
              @click="showCancelled = !showCancelled"
            >
              <text class="cancelled-title">已撤销（{{ cancelledPrepOrders.length }}）</text>
              <text class="cancelled-toggle">{{ showCancelled ? '收起' : '展开' }}</text>
            </view>
            <view
              v-for="o in showCancelled ? cancelledPrepOrders : []"
              :key="o.prepOrderId"
              class="recent-row"
              role="button"
              :aria-label="`${o.deviceName} 已撤销备货单 查看明细`"
              @click="goPrepOrderDetail(o)"
            >
              <view class="recent-copy">
                <text class="recent-name">{{ o.deviceName }}</text>
                <text class="recent-meta"
                  >{{ o.deviceId }} · {{ o.itemCount }} 种 · 确认 {{ o.confirmUnits }} ·
                  {{ formatDateTimeShort(o.generatedAt || '', '') }}</text
                >
              </view>
              <text class="group-go app-link-chevron">查看</text>
            </view>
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
              @click="goReplenishment(t.deviceId || '', t.taskId)"
            >
              <view class="recent-copy">
                <text class="recent-name">{{ t.deviceName || t.deviceId }}</text>
                <text class="recent-meta"
                  >{{ taskStatusLabel(t.status) }} ·
                  {{ formatDateTimeShort(t.createdAt || t.completedAt, '') }}</text
                >
                <text v-if="t.lineSummary" class="recent-meta">{{ t.lineSummary }}</text>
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
 * 备货单（CB-104 两段式，现行模型；M19 页头注释与实现对齐）：
 * - 待备货：只列有缺口的柜（建议量 = 上限 − 当前库存 − 已领未上柜 > 0）；
 *   已有待锁定（DRAFT）备货单的柜不再算待备货，改量去备货单详情页。
 *   「生成」只落 DRAFT 备货单（不建任务、不出库），确认量在详情页编辑。
 * - 已生成：备货单为主视图——DRAFT 待锁定可编辑/可批量锁定，LOCKED 已锁定
 *   可去补货/撤销，已撤销默认收起；锁定才经 self-initiate 生成补货任务
 *   （幂等键/出库/明细复用既有链路）。下方另列最近补货任务供回看。
 * - 柜内全量在架 SKU 属于「批量备货」页，两页分工（2026-10-30 用户拍板；
 *   2026-12-09 改名：生成备货单→批量备货，与单柜的「临时补货」区分）。
 */
import { computed, ref } from 'vue';
import { onShow, onPullDownRefresh } from '@dcloudio/uni-app';
import { loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import AppButton from '@aicabinet/shared-uni/components/app-button.vue';
import AppNavBar from '@aicabinet/shared-uni/components/app-nav-bar.vue';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { hasPerm, isMerchantLoggedIn, merchantApi } from '@/utils/merchant-api';
import { seedMerchantMeDisplayCache, useMerchantMe } from '@/composables/useMerchantMe';
import { getOrgFilter } from '@/utils/org-filter';
import { keepRowsInOrg, orgDeviceScope } from '@/utils/org-scope';
import { matchDeviceKeyword } from '@/utils/prep-filter';
import {
  batchLockTargets,
  prepOrderStatusLabel,
  prepTaskStatusLabel,
  prunePickedPrepIds,
  sortByGeneratedAt,
  sortByGeneratedTime,
  taskTimeMs
} from '@/utils/prep-order';
import { formatDateTimeShort } from '@aicabinet/shared-uni/format';
import { prepPackText, prepQtyText } from '@/utils/prep-pack';
import {
  allocationShortfallText,
  coverageText,
  sortPrepItems
} from '@/utils/replenishment-urgency';
import { thumbUrl } from '@aicabinet/shared-uni/product-image';
import { showError, showSuccess, showLongError } from '@/utils/notify';
import type {
  OpenApiMerchantPrepGroupDto,
  OpenApiMerchantPrepOrderDto,
  OpenApiMerchantPrepPreviewGroupDto,
  OpenApiReplenishmentTaskDto
} from '@aicabinet/shared-types';

/** 待确认页内视图行：勾选态 + 确认量；合计按全柜在架商品算（已满行的库存也要计入） */
interface PrepGroupView {
  deviceId: string;
  deviceName: string;
  /** 本柜最近一张补货任务的状态（预览快照；无任务时 null），供改量重提判据 */
  lastTaskStatus?: string | null;
  /** 线路编码（出车单分组）；空=未归线 */
  routeCode?: string | null;
  urgencyRank?: number | null;
  urgencyLabel?: string | null;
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
    /** 件装数（CB-061）：1 件 = packQty 个单位，用于换算展示 */
    packQty: number;
    /** 确认量：默认=建议量，可下调 */
    qty: number;
    /** 建议量 = 上限 − 当前库存 − 已领未上柜，同时也是上调上限 */
    suggestQty: number;
    currentQty: number;
    capacity: number;
    inTransitQty: number;
    coverageDays?: number | null;
    urgencyRank?: number | null;
    urgencyLabel?: string | null;
    allocationShortfallQty?: number | null;
    warehouseAvailableQty?: number | null;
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
/** 备货单（CB-104）：DRAFT 待锁定 / LOCKED 已锁定（任务未完成）；「已生成」以它为主视图 */
const prepOrders = ref<OpenApiMerchantPrepOrderDto[]>([]);
/** 历史单分状态单取：混在一次「不带 status」的查询里会被其它状态挤出 200 条窗口 */
const cancelledOrders = ref<OpenApiMerchantPrepOrderDto[]>([]);
const completedOrders = ref<OpenApiMerchantPrepOrderDto[]>([]);
/** 任一状态查询被 200 张窗口截断（接口 total/truncated）：页面要显式提示，不能当作「就这么多」 */
const prepOrdersTruncated = ref(false);
const pendingGroups = ref<PrepGroupView[]>([]);
const generatedGroups = ref<OpenApiMerchantPrepGroupDto[]>([]);
/** 最近备货任务（含已完成/已取消）：任务完成后不在「进行中」组里，靠它兜住「生成了在哪看」 */
const recentTasks = ref<OpenApiReplenishmentTaskDto[]>([]);

const canRequest = computed(() => hasPerm(me.value, 'merchant:replenishment:request'));
/**
 * 「待确认」与「已生成」的互斥（用户 2026-12-15「生成了还显示待确认1」）：
 * 某柜已有待锁定（DRAFT）备货单时，它不该再算「待备货」——改量在详情页做，
 * 这里只留一个「编辑数量」入口，避免重复生成。
 */
const draftOrderByDevice = computed(() => {
  const map: Record<string, OpenApiMerchantPrepOrderDto> = {};
  for (const o of prepOrders.value) {
    if (o.status === 'DRAFT' && o.deviceId) map[o.deviceId] = o;
  }
  return map;
});
function draftOrderOf(deviceId?: string | null) {
  return deviceId ? draftOrderByDevice.value[deviceId] : undefined;
}
/** 筛选只作用于下方列表与提交范围；tab 上的柜数仍是全集 */
const visiblePendingGroups = computed(() =>
  pendingGroups.value.filter((g) => matchDeviceKeyword(keyword.value, g))
);
/** 真正还需要生成备货单的柜（排除已有待锁定单的柜） */
const pendingToGenerateGroups = computed(() =>
  visiblePendingGroups.value.filter((g) => !draftOrderOf(g.deviceId))
);
const pendingToGenerateCount = computed(() => pendingToGenerateGroups.value.length);
/** 已生成按本柜最近一张任务的创建时间排序（正/倒序可切），同时间按编码兜底 */
const sortedGeneratedGroups = computed(() =>
  sortByGeneratedTime(generatedGroups.value, generatedSort.value)
);
const visibleGeneratedGroups = computed(() =>
  sortedGeneratedGroups.value.filter((g) => matchDeviceKeyword(keyword.value, g))
);
/**
 * 备货单卡片（「已生成」主视图）同样受搜索与排序约束：
 * 改前它们既不进关键字过滤、也不进排序开关，点「排序」在只有备货单时毫无反应。
 *
 * 🔴 「已生成」只列待锁定/已锁定：已撤销的单不再属于「已生成」，
 * 混在主列表里会让人以为还有效（用户 2026-12-15「已生成还显示已撤销的吗？」）。
 * 撤销记录仍可在底部「已撤销（N）」折叠区回看明细。
 *
 * 🔴 2026-12-15 审查 P1（V568）：补货任务完成后单据收口为 COMPLETED（已备货），
 * 它既不在主列表也不能再撤销——否则汇总/拣货清单会把历史备完的量永久累加。
 * 已备货单在底部「已备货（N）」折叠区回看，与「已撤销」同款。
 */
const activePrepOrders = computed(() =>
  prepOrders.value.filter((o) => o.status === 'DRAFT' || o.status === 'LOCKED')
);
const completedPrepOrders = computed(() =>
  completedOrders.value
    .filter((o) => matchDeviceKeyword(keyword.value, o))
    .sort((a, b) => (b.prepOrderId || 0) - (a.prepOrderId || 0))
);
const cancelledPrepOrders = computed(() =>
  cancelledOrders.value
    .filter((o) => matchDeviceKeyword(keyword.value, o))
    .sort((a, b) => (b.prepOrderId || 0) - (a.prepOrderId || 0))
);
const visiblePrepOrders = computed(() =>
  sortByGeneratedAt(
    activePrepOrders.value.filter((o) => matchDeviceKeyword(keyword.value, o)),
    generatedSort.value
  )
);
/** 排序条：只要页签里有两个以上可排的卡片就出现（备货单与任务组共用同一个开关） */
const sortableCount = computed(
  () => visiblePrepOrders.value.length + visibleGeneratedGroups.value.length
);
const generatedEmptyTitle = computed(() => {
  if (sortableCount.value) return '';
  if (keyword.value.trim() && (activePrepOrders.value.length || generatedGroups.value.length)) {
    return '没有匹配的柜机';
  }
  if (generatedGroups.value.length || recentTasks.value.length) return '暂无进行中的备货任务';
  return '暂无备货记录';
});
const generatedEmptyHint = computed(() =>
  generatedEmptyTitle.value === '没有匹配的柜机'
    ? '换个名称或编码试试'
    : recentTasks.value.length
      ? '已完成的备货任务见下方「最近备货记录」'
      : '切到「待确认」生成备货单'
);
const pendingSkuCount = computed(() =>
  pendingGroups.value
    .filter((g) => !draftOrderOf(g.deviceId))
    .reduce((sum, g) => sum + g.items.length, 0)
);
/** 已生成页签计数：待锁定/已锁定单与任务组按柜去重，不能只数任务组漏掉待锁定单 */
const generatedCabinetCount = computed(() => {
  const ids = new Set<string>();
  for (const o of activePrepOrders.value) if (o.deviceId) ids.add(String(o.deviceId));
  for (const g of generatedGroups.value) if (g.deviceId) ids.add(String(g.deviceId));
  return ids.size;
});
const orgScopeUnknown = ref(false);
const cancellingId = ref<number | null>(null);
/**
 * 待确认空态三态（2026-12-15 用户「生成后柜机还列在待确认里」）：
 * 已有待锁定单的柜不再出现在本列表，只在「已生成」页签改数量/锁定。
 */
const pendingEmptyTitle = computed(() => {
  if (visiblePendingGroups.value.length) return '待备货柜机都已生成备货单';
  if (keyword.value.trim() && pendingGroups.value.length) return '没有匹配的柜机';
  return '暂无待备货商品';
});
const pendingEmptyHint = computed(() => {
  if (visiblePendingGroups.value.length) return '去「已生成」页签改数量或锁定';
  if (keyword.value.trim() && pendingGroups.value.length) return '换个名称或编码试试';
  return '各柜内商品已补满';
});
/** 有待补商品的柜数（全满的柜不计；已有待锁定单的柜也不算） */
const pendingCabinetCount = computed(
  () => pendingGroups.value.filter((g) => groupLineCount(g) > 0 && !draftOrderOf(g.deviceId)).length
);
const submittableCount = computed(
  () => pendingToGenerateGroups.value.filter((g) => g.checked && groupLineCount(g) > 0).length
);
const submitLabel = computed(() =>
  submitting.value ? '生成中…' : `生成备货单（${submittableCount.value} 台柜）`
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

/** 多路加载上下文：序号 + 组织快照。迟到响应不得覆盖新一轮，组织切换不串 scope。 */
interface PrepLoadCtx {
  seq: number;
  scope: Set<string> | null;
}
let prepLoadSeq = 0;
function isCurrentLoad(ctx: PrepLoadCtx) {
  return ctx.seq === prepLoadSeq;
}

async function loadAll() {
  const seq = ++prepLoadSeq;
  // 2026-12-15 审查 P2：本页原先不受「切换组织」约束，与柜机/订单/待办口径分叉
  // （切到某组织后那些页只剩该组织的柜，这里却仍列全树）。先取设备表算 scope，再并行取数。
  // 组织过滤在入口快照：加载中途切组织不改变本轮口径，下一轮 onShow 再按新组织拉。
  const orgFilter = getOrgFilter();
  const scope = await loadOrgScope(seq, orgFilter);
  if (seq !== prepLoadSeq) return;
  const ctx: PrepLoadCtx = { seq, scope };
  await Promise.all([
    loadPreview(ctx),
    loadGenerated(ctx),
    loadSkuImages(ctx),
    loadRecentTasks(ctx),
    loadPrepOrders(ctx)
  ]);
}

/** 非 loadAll 的局部刷新（锁定/撤销/生成后）：同一序号+当前组织快照，五路不互相作废。 */
async function refreshPrepData(
  parts: Array<'orders' | 'preview' | 'generated' | 'recent' | 'images'>
) {
  const ctx: PrepLoadCtx = { seq: ++prepLoadSeq, scope: orgScope.value };
  // 局部刷新递增序号会作废 loadAll 在途的其它路：未包含的路其 loading 必须复位，
  // 否则迟到响应被丢弃且 finally 不清，页签永久卡「加载中」
  if (!parts.includes('preview')) previewLoading.value = false;
  if (!parts.includes('generated')) generatedLoading.value = false;
  const jobs: Promise<void>[] = [];
  if (parts.includes('orders')) jobs.push(loadPrepOrders(ctx));
  if (parts.includes('preview')) jobs.push(loadPreview(ctx));
  if (parts.includes('generated')) jobs.push(loadGenerated(ctx));
  if (parts.includes('recent')) jobs.push(loadRecentTasks(ctx));
  if (parts.includes('images')) jobs.push(loadSkuImages(ctx));
  await Promise.all(jobs);
}

/** 所选组织下的柜机集合；null=不收窄（仅未选组织；设备表失败 fail-closed 空集）。 */
const orgScope = ref<Set<string> | null>(null);
async function loadOrgScope(
  seq: number,
  orgFilter: ReturnType<typeof getOrgFilter>
): Promise<Set<string> | null> {
  try {
    const deviceRows = (await merchantApi.devices()) || [];
    const scope = orgDeviceScope(orgFilter, deviceRows);
    if (seq === prepLoadSeq) {
      orgScope.value = scope;
      // 已选组织但设备表为空/拉不到 = 范围不可知：可展示但禁止生成（与批量备货页同口径，
      // 原 fail-open 会把全树柜机当本组织生成，串组织建单）
      orgScopeUnknown.value = !!orgFilter && !deviceRows.length;
    }
    return scope;
  } catch {
    // fail-closed：已选组织但设备表拉不到时空集暂停展示，不展示全树（orgScopeUnknown 另禁生成）
    const scope = orgFilter ? new Set<string>() : null;
    if (seq === prepLoadSeq) {
      orgScope.value = scope;
      orgScopeUnknown.value = !!orgFilter;
    }
    return scope;
  }
}

/**
 * 备货单列表（CB-104）：按状态分别取，新的在上。
 *
 * <p>2026-12-15：原先一次不带 status 的查询把四种状态混进同一个 200 条窗口，
 * 撤销/已备货的历史单堆积会把较早的 DRAFT/LOCKED 挤出窗口（页面上看起来单据丢了）。
 * 四次并行小查询各自封顶 200，互不挤占。</p>
 */
async function loadPrepOrders(ctx: PrepLoadCtx) {
  try {
    const [draft, locked, cancelled, completed] = await Promise.all([
      merchantApi.prepOrders('DRAFT'),
      merchantApi.prepOrders('LOCKED'),
      merchantApi.prepOrders('CANCELLED'),
      merchantApi.prepOrders('COMPLETED')
    ]);
    if (!isCurrentLoad(ctx)) return;
    prepOrders.value = keepRowsInOrg(
      [...(draft?.items || []), ...(locked?.items || [])],
      ctx.scope,
      (o) => o.deviceId
    );
    cancelledOrders.value = keepRowsInOrg(cancelled?.items || [], ctx.scope, (o) => o.deviceId);
    completedOrders.value = keepRowsInOrg(completed?.items || [], ctx.scope, (o) => o.deviceId);
    prepOrdersTruncated.value = Boolean(
      draft?.truncated || locked?.truncated || cancelled?.truncated || completed?.truncated
    );
    // 加载后按当前 DRAFT 裁剪勾选：已锁定/撤销/切组织消失的旧勾选不得带进批量锁定
    pickedPrepIds.value = prunePickedPrepIds(pickedPrepIds.value, prepOrders.value);
  } catch (e) {
    if (!isCurrentLoad(ctx)) return;
    // 🔴 2026-12-15 审查修复：失败不能静默置空——否则「加载失败」与「没有备货单」在
    // 「已生成」页签上长得一模一样（备货单锁定后会产生出库，商户会以为单据丢了）。
    prepOrders.value = [];
    cancelledOrders.value = [];
    completedOrders.value = [];
    prepOrdersTruncated.value = false;
    pickedPrepIds.value = [];
    showLongError(e, '备货单列表加载失败');
  }
}

/** 汇总入口：有未撤销的备货单才出现（撤销干净了就没有可汇总的） */
const hasActivePrepOrders = computed(() => activePrepOrders.value.length > 0);
/** 已撤销折叠区默认收起 */
const showCancelled = ref(false);
/** 已备货折叠区默认收起（与已撤销同款） */
const showCompleted = ref(false);
function goPrepSummary() {
  uni.navigateTo({ url: '/pages/prep-summary/prep-summary' });
}

/** B5 批量锁定勾选态（只勾 DRAFT；列表刷新后剔除已非 DRAFT 的 id） */
const pickedPrepIds = ref<number[]>([]);
const batchLocking = ref(false);
const draftPrepOrders = computed(() =>
  visiblePrepOrders.value.filter((o) => o.status === 'DRAFT' && o.prepOrderId)
);
const allDraftPicked = computed(
  () =>
    draftPrepOrders.value.length > 0 &&
    draftPrepOrders.value.every((o) => pickedPrepIds.value.includes(Number(o.prepOrderId)))
);
function isPrepPicked(order: OpenApiMerchantPrepOrderDto) {
  return pickedPrepIds.value.includes(Number(order.prepOrderId));
}
function togglePickPrep(order: OpenApiMerchantPrepOrderDto) {
  const id = Number(order.prepOrderId);
  if (!id || order.status !== 'DRAFT' || batchLocking.value) return;
  pickedPrepIds.value = isPrepPicked(order)
    ? pickedPrepIds.value.filter((x) => x !== id)
    : [...pickedPrepIds.value, id];
}
function togglePickAllDrafts() {
  if (batchLocking.value) return;
  pickedPrepIds.value = allDraftPicked.value
    ? []
    : draftPrepOrders.value.map((o) => Number(o.prepOrderId));
}
function batchLockPicked() {
  if (batchLocking.value) return;
  // 入口先以最新列表校验并裁剪旧勾选，确认框列柜机名让商户核对锁的是哪几台
  const { targets, staleIds } = batchLockTargets(pickedPrepIds.value, prepOrders.value);
  pickedPrepIds.value = targets.map((o) => Number(o.prepOrderId));
  if (staleIds.length) showError(`${staleIds.length} 张已选备货单已失效，已取消勾选`);
  if (!targets.length) return;
  const ids = targets.map((o) => Number(o.prepOrderId));
  const names = targets.map((o) => o.deviceName || o.deviceId || String(o.prepOrderId));
  const nameText =
    names.length > 10
      ? `${names.slice(0, 10).join('、')} 等 ${names.length} 台柜`
      : names.join('、');
  batchLocking.value = true; // 同步占门闩覆盖确认框，防连点开多个弹窗
  uni.showModal({
    title: '批量锁定备货单',
    content: `锁定 ${ids.length} 张备货单（${nameText}）并生成补货任务？锁定后数量不能再改。`,
    success: async (res) => {
      if (!res.confirm) {
        batchLocking.value = false;
        return;
      }
      // 提交前再以最新列表复验：确认期间被他人锁定/撤销的单不得再提交，须重新确认
      const recheck = batchLockTargets(ids, prepOrders.value);
      if (recheck.staleIds.length || recheck.targets.length !== ids.length) {
        pickedPrepIds.value = recheck.targets.map((o) => Number(o.prepOrderId));
        batchLocking.value = false;
        showError('部分备货单状态已变化，已取消失效勾选，请重新确认后再锁定');
        return;
      }
      try {
        const results = await merchantApi.batchLockPrepOrders(ids);
        const ok = results.filter((r) => r.ok).length;
        const failed = results.filter((r) => !r.ok);
        if (!failed.length) showSuccess(`已锁定 ${ok} 张备货单`);
        else
          showLongError(
            `成功 ${ok} 张，失败 ${failed.length} 张：${failed
              .slice(0, 3)
              .map((r) => r.message)
              .join('；')}`,
            '批量锁定部分失败'
          );
        pickedPrepIds.value = failed.map((r) => r.id);
        await refreshPrepData(['orders', 'preview', 'generated']);
      } catch (e) {
        showLongError(e, '批量锁定失败');
      } finally {
        batchLocking.value = false;
      }
    },
    fail: () => {
      batchLocking.value = false;
    }
  });
}

function goPrepOrderDetail(order: OpenApiMerchantPrepOrderDto) {
  if (!order.prepOrderId) {
    showError('备货单号缺失，无法打开详情');
    return;
  }
  uni.navigateTo({ url: `/pages/prep-order-detail/prep-order-detail?id=${order.prepOrderId}` });
}

function cancelPrepOrder(order: OpenApiMerchantPrepOrderDto) {
  if (cancellingId.value || !canRequest.value || !order.prepOrderId) return;
  cancellingId.value = Number(order.prepOrderId);
  uni.showModal({
    title: '撤销备货单',
    content: `确定撤销「${order.deviceName || order.deviceId}」这张备货单？`,
    success: async (res) => {
      if (!res.confirm) {
        cancellingId.value = null;
        return;
      }
      try {
        await merchantApi.cancelPrepOrder(order.prepOrderId || '');
        showSuccess('已撤销');
        await refreshPrepData(['orders', 'preview']);
      } catch (e) {
        showLongError(e, '撤销失败');
      } finally {
        cancellingId.value = null;
      }
    },
    fail: () => {
      cancellingId.value = null;
    }
  });
}

/** 最近备货记录：任务列表接口含已完成/已取消（最多取 6 条，按生成时间倒序） */
async function loadRecentTasks(ctx: PrepLoadCtx) {
  try {
    const rows = (await merchantApi.replenishmentTasks()) || [];
    if (!isCurrentLoad(ctx)) return;
    const ts = (t: OpenApiReplenishmentTaskDto) => {
      const ms = new Date(t.createdAt || t.completedAt || 0).getTime();
      return Number.isFinite(ms) ? ms : 0;
    };
    recentTasks.value = keepRowsInOrg(rows, ctx.scope, (t) => t.deviceId)
      .sort((a, b) => ts(b) - ts(a))
      .slice(0, 6);
  } catch (e) {
    if (!isCurrentLoad(ctx)) return;
    // 🔴 2026-12-15 审查修复：同上，失败必须可见，不能与「暂无备货记录」空态同形。
    recentTasks.value = [];
    showLongError(e, '最近补货记录加载失败');
  }
}

function taskStatusLabel(status?: string) {
  return prepTaskStatusLabel(status);
}

/**
 * 2026-12-14 用户「要后台的商品图」：备货接口的 imageUrl 要等后端新版本部署，
 * 这里先用商户定价接口（本来就带 imageUrl）建 skuId→图 映射兜底，部署后接口直出优先。
 * 图只是增强：失败静默，行内回落到名称首字。
 */
const skuImageMap = ref<Record<string, string>>({});
async function loadSkuImages(ctx: PrepLoadCtx) {
  try {
    const rows = (await merchantApi.pricing()) || [];
    if (!isCurrentLoad(ctx)) return;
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

async function loadPreview(ctx: PrepLoadCtx) {
  try {
    // 取全量（includeZero=true）再在页内分流：列表只留缺口行，柜级合计要把已满 SKU 也算进去
    const rows = await merchantApi.replenishmentPrepPreview(true);
    if (!isCurrentLoad(ctx)) return;
    pendingGroups.value = toView(
      keepRowsInOrg(rows || [], ctx.scope, (g) => (g.deviceId ? String(g.deviceId) : undefined))
    );
  } catch (e) {
    if (!isCurrentLoad(ctx)) return;
    pendingGroups.value = [];
    showLongError(e, '备货单加载失败');
  } finally {
    if (isCurrentLoad(ctx)) previewLoading.value = false;
  }
}

async function loadGenerated(ctx: PrepLoadCtx) {
  try {
    const rows = (await merchantApi.replenishmentPrepList()) || [];
    if (!isCurrentLoad(ctx)) return;
    generatedGroups.value = keepRowsInOrg(rows, ctx.scope, (g) => g.deviceId);
  } catch (e) {
    if (!isCurrentLoad(ctx)) return;
    generatedGroups.value = [];
    showLongError(e, '备货单加载失败');
  } finally {
    if (isCurrentLoad(ctx)) generatedLoading.value = false;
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
            packQty: Math.trunc(Number(item.packQty)) > 0 ? Math.trunc(Number(item.packQty)) : 1,
            qty: had == null ? suggestQty : Math.max(0, Math.min(had, suggestQty)),
            suggestQty,
            currentQty: Number(item.currentQty) || 0,
            capacity: Number(item.capacity) || 0,
            inTransitQty: Number(item.inTransitQty) || 0,
            // 第六轮路C 新字段（生成类型未更新时兜底读）
            coverageDays: (item as { coverageDays?: number | null }).coverageDays ?? null,
            urgencyRank: (item as { urgencyRank?: number | null }).urgencyRank ?? null,
            urgencyLabel: (item as { urgencyLabel?: string | null }).urgencyLabel ?? null,
            allocationShortfallQty:
              (item as { allocationShortfallQty?: number | null }).allocationShortfallQty ?? 0,
            warehouseAvailableQty:
              (item as { warehouseAvailableQty?: number | null }).warehouseAvailableQty ?? null
          };
        });
        const items = sortPrepItems(all.filter((item) => item.suggestQty > 0));
        const hadChecked = prevChecked.get(deviceId);
        return {
          deviceId,
          deviceName: String(group.deviceName || group.deviceId),
          lastTaskStatus: group.lastTaskStatus ?? null,
          routeCode: (group as { routeCode?: string | null }).routeCode ?? null,
          urgencyRank: (group as { urgencyRank?: number | null }).urgencyRank ?? null,
          urgencyLabel: (group as { urgencyLabel?: string | null }).urgencyLabel ?? null,
          currentTotal: all.reduce((sum, item) => sum + item.currentQty, 0),
          inTransitTotal: all.reduce((sum, item) => sum + item.inTransitQty, 0),
          checked: hadChecked == null ? items.length > 0 : hadChecked,
          items
        };
      })
      // 全柜已满的柜在备货单里没有可备的行，不展示
      .filter((group) => group.items.length > 0)
      // 出车单序：线路编码（未归线最后）→ 组紧急度 → 柜机
      .sort((a, b) => {
        const ra = a.routeCode?.trim() ? a.routeCode.trim() : '\uffff';
        const rb = b.routeCode?.trim() ? b.routeCode.trim() : '\uffff';
        if (ra !== rb) return ra.localeCompare(rb);
        const ua = a.urgencyRank == null ? 4 : Number(a.urgencyRank);
        const ub = b.urgencyRank == null ? 4 : Number(b.urgencyRank);
        if (ua !== ub) return ua - ub;
        return a.deviceId.localeCompare(b.deviceId);
      })
  );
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
  return group.currentTotal + group.inTransitTotal + (group.checked ? groupUnits(group) : 0);
}

function groupUnit(group: PrepGroupView): string {
  return group.items[0]?.unit || '支';
}
/** MA-564：同柜多单位时不能直接相加（20 支 + 17 瓶会显示成 37 支）——模板据此显示「多单位」 */
function groupMultiUnit(group: PrepGroupView): boolean {
  return new Set(group.items.map((i) => i.unit)).size > 1;
}

function toggleGroup(group: PrepGroupView) {
  if (submitting.value) return;
  group.checked = !group.checked;
}

function taskTimeText(group: OpenApiMerchantPrepGroupDto): string {
  return taskTimeMs(group) ? formatDateTimeShort(group.lastTaskAt, '') : '';
}

function goReplenishment(deviceId: string, taskId?: number | null) {
  // 带 taskId 时补货任务页会直接展开该任务详情（useReplenishmentDetail 的深链）；
  // 不带时按柜过滤列表（任务组入口是多任务，没有单一目标）。
  const id = typeof taskId === 'number' && taskId > 0 ? `&taskId=${taskId}` : '';
  uni.navigateTo({
    url: `/pages/replenishment/replenishment?deviceId=${encodeURIComponent(deviceId)}${id}`
  });
}

/** 手动生成：柜内全量 SKU 逐行明细（当前库存/配送后/上限）+ 勾选确认 */
function goPrepGenerate() {
  uni.navigateTo({ url: '/pages/prep-generate/prep-generate' });
}

/**
 * 一键生成备货单（CB-104，2026-12-14 用户拍板）：只落 DRAFT 备货单，**不建任务**；
 * 商户进详情改量/核对后「锁定备货单」才生成补货任务与出库（同竞品）。
 * 同柜已有 DRAFT 时后端幂等返回原单，重复点「一键生成」不会覆盖已改的确认值。
 */
async function submit() {
  if (submitting.value) return;
  if (orgScopeUnknown.value) {
    showError('组织范围未能确认，已禁止生成，请下拉刷新重试');
    return;
  }
  if (!canRequest.value) {
    showError(permUnknown.value ? '网络异常，暂时无法确认权限，请重试' : '当前账号无补货发起权限');
    return;
  }
  const targets = pendingToGenerateGroups.value.filter((g) => g.checked && groupLineCount(g) > 0);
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
    tab.value = 'generated';
    await refreshPrepData(['orders', 'preview']);
    return;
  }
  if (okDevices.length) {
    showLongError(
      `已生成：${okDevices.join('、')}。失败：${failures.join('；')}`,
      '部分柜机生成失败'
    );
    await refreshPrepData(['orders', 'preview']);
    return;
  }
  showLongError(failures.join('；') || '生成失败，请稍后重试', '生成失败');
}
</script>

<style scoped src="./prep-list.page.css"></style>
