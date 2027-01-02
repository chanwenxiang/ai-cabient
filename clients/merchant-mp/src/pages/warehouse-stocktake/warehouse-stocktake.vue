<template>
  <view class="page-root">
    <app-nav-bar title="仓库盘点" home-url="/pages/home/home" />
    <view class="page-body" :class="{ 'page-body-dock': showDock }">
      <!-- ── 列表 ── -->
      <template v-if="mode === 'list'">
        <!-- ① 分仓身份一条：与柜机盘点同语言（图标+名称+说明），不再「标签/仓名/提示」三行各占一处 -->
        <view v-if="warehouseGate.state === 'error'" class="card">
          <error-state :message="warehouseError" retry-label="重试" @retry="retryWarehouse" />
        </view>
        <view v-else class="card wh-card">
          <view class="wh-mark" aria-hidden="true"><text class="wh-mark-txt">仓</text></view>
          <view class="wh-id">
            <text class="wh-name">{{ warehouseGate.nameText }}</text>
            <text class="wh-hint">仅本人负责的分仓可盘点</text>
          </view>
        </view>

        <!-- ② 状态筛选：5 个页签超屏宽，右侧渐隐告诉用户「还能往左滑」 -->
        <view class="tabs-wrap">
          <app-underline-tabs
            layout="scroll"
            :items="statusTabs"
            :value="statusTab"
            @change="onStatusTab"
          />
        </view>

        <!-- ③ 盘点单列表 -->
        <!-- R5-B2：弱网 permUnknown 时 resolveWarehouse 未跑、gate 未启用，loadList 会被
             前置守卫静默吞掉 ⇒ 重试必须走完整 bootstrap（先刷 me/解析分仓再进列表）。 -->
        <view v-if="listError" class="card">
          <error-state :message="listError" retry-label="重试" @retry="() => bootstrap()" />
        </view>
        <view v-else-if="listLoading" class="card">
          <view class="empty-inline">加载中…</view>
        </view>
        <view v-else-if="!stocktakes.length" class="card">
          <empty-state
            compact
            :title="statusTab === 'ALL' ? '暂无盘点单' : `没有「${tabLabel}」的盘点单`"
          />
        </view>
        <template v-else>
          <view
            v-for="st in stocktakes"
            :key="st.stocktakeId"
            role="button"
            class="card st-card"
            @click="openDetail(Number(st.stocktakeId))"
          >
            <view class="st-top">
              <text class="st-no">{{ st.stocktakeNo }}</text>
              <text class="badge" :class="statusBadgeClass(st.status)">{{
                stocktakeStatusLabel(st.status)
              }}</text>
            </view>
            <!-- MA-032：明盘单创建时 counted 已预填账面（DB 实证全 PENDING、counted=book），
                 所以「草稿」态若照常报「实盘 502 · 差异 0」会被读成「已核平无差异」。
                 数字没撒谎，撒谎的是状态语义 ⇒ 未录入时不报差异。 -->
            <view class="st-facts">
              <text class="chip">{{ stocktakeModeLabel(st.mode) }}</text>
              <!-- MA-521：盲盘未终结（DRAFT/IN_PROGRESS 等）一律遮总量，与详情 isBlindActive 对齐，
                   防「保存行前后对比」反推账面 -->
              <text class="chip" :class="listBookMasked(st) ? 'chip-muted' : ''">
                账面 {{ listBookMasked(st) ? '隐' : st.bookQty }}
              </text>
              <text v-if="st.status === 'DRAFT'" class="chip chip-muted">实盘 未录入</text>
              <template v-else-if="st.mode === 'BLIND' && st.status === 'IN_PROGRESS'">
                <text class="chip chip-muted">实盘 盲盘中</text>
              </template>
              <template v-else>
                <text class="chip">实盘 {{ st.countedQty ?? '—' }}</text>
                <text class="chip" :class="(st.diffQty ?? 0) === 0 ? 'chip-ok' : 'chip-warn'">
                  差异 {{ st.diffQty ?? '—' }}
                </text>
              </template>
            </view>
            <view class="st-foot">
              <text class="st-time">{{ fmtTime(st.createdAt) }}</text>
              <text v-if="!listBookMasked(st) && (st.diffLineCount ?? 0) > 0" class="st-diff-lines"
                >{{ st.diffLineCount }} 行有差异</text
              >
            </view>
          </view>

          <!-- 2026-10-23 审计残留：原先只取 page0/size20，>20 条静默截断；补加载更多。 -->
          <text v-if="listHasMore" role="button" class="load-more" @click="loadMoreStocktakes">
            {{
              listLoadingMore ? '加载中…' : `加载更多（已显示 ${stocktakes.length}/${listTotal}）`
            }}
          </text>
        </template>
      </template>

      <!-- ── 建单 ── -->
      <template v-else-if="mode === 'create'">
        <app-button
          variant="text"
          size="sm"
          :block="false"
          label="返回列表"
          @click="mode = 'list'"
        />
        <!-- 一张卡承载全部建单输入：仓、方式、备注，用分隔线分段而不是三张等高卡 -->
        <view class="card create-card">
          <view class="create-head">
            <text class="create-title">新建盘点单</text>
            <text class="create-sub">{{ warehouseGate.nameText }}</text>
          </view>

          <view class="field">
            <text class="field-label">盘点方式</text>
            <view class="seg">
              <view
                role="button"
                class="seg-item"
                :class="{ on: createMode === 'OPEN' }"
                @click="createMode = 'OPEN'"
              >
                明盘
              </view>
              <view
                role="button"
                class="seg-item"
                :class="{ on: createMode === 'BLIND' }"
                @click="createMode = 'BLIND'"
              >
                盲盘
              </view>
            </view>
            <text class="field-hint">
              {{
                createMode === 'OPEN'
                  ? '明盘：录入时能看到账面数，边对边盘'
                  : '盲盘：不显示账面数，盘完再比对'
              }}
            </text>
          </view>

          <view class="field">
            <text class="field-label">备注（可选）</text>
            <input
              v-model="createNotes"
              class="input"
              placeholder="如：月末例行盘点"
              maxlength="80"
            />
          </view>

          <text class="field-hint"
            >按库存批次逐批盘点；空仓也可先建单，再在详情里点「添加盘盈行」录入账外实物（不再要求先采购入库）。</text
          >
        </view>
      </template>

      <!-- ── 详情 / 录入 ── -->
      <template v-else>
        <app-button variant="text" size="sm" :block="false" label="返回列表" @click="backToList" />
        <view v-if="detailError" class="card">
          <error-state :message="detailError" retry-label="重试" @retry="loadDetail" />
        </view>
        <template v-else-if="detail">
          <!-- ① 单据身份：单号+状态，账面/实盘/录入进度一行看完 -->
          <view class="card">
            <view class="st-top">
              <text class="st-no">{{ detail.stocktakeNo }}</text>
              <text class="badge" :class="statusBadgeClass(detail.status)">{{
                stocktakeStatusLabel(detail.status)
              }}</text>
            </view>
            <view class="st-facts">
              <text class="chip">{{ stocktakeModeLabel(detail.mode) }}</text>
              <!-- R9-B7：盲盘进行中不给账面/实盘总量（行内都遮「隐」，头部直出可反推账面） -->
              <text class="chip">账面 {{ isBlindActive ? '隐' : detail.bookQty }}</text>
              <text v-if="isBlindActive" class="chip"
                >实盘 已录入 {{ enteredCount }}/{{ editRows.length }}</text
              >
              <text v-else class="chip">实盘 {{ detail.countedQty ?? '—' }}</text>
              <text
                v-if="!isBlindActive"
                class="chip"
                :class="diffChipWarn ? 'chip-warn' : 'chip-ok'"
              >
                {{ diffChipLabel }}
              </text>
            </view>
            <view class="progress">
              <view class="progress-bar">
                <view class="progress-fill" :style="{ width: `${enteredPct}%` }" />
              </view>
              <text class="progress-txt">已录入 {{ enteredCount }}/{{ editRows.length }}</text>
            </view>
            <text
              v-if="detail.status === 'COMPLETED' && (detail.diffLineCount ?? 0) > 0"
              class="hint"
            >
              该单已提交待复核，商户端不能过账；差异落库存须由运营在后台「复盘调整」过账
            </text>
          </view>

          <!-- ② 明细：一行一 SKU，「账面 → 实盘 → 方向」摆在一起，原因只在真有差异时出现 -->
          <view class="card">
            <view class="list-head">
              <text class="section">盘点明细</text>
              <text class="list-stat"
                >{{ editRows.length }} 行<template v-if="unenteredCount">
                  · 未录入 {{ unenteredCount }} 行</template
                ></text
              >
            </view>
            <view
              v-if="canRequest && (detail.status === 'DRAFT' || detail.status === 'IN_PROGRESS')"
              class="st-tools"
              style="margin: 8rpx 0 12rpx"
            >
              <app-button
                variant="outline"
                size="sm"
                shape="pill"
                :block="false"
                label="添加盘盈行"
                @click="openSurplusForm"
              />
            </view>
            <!-- B9：一键一致/只看差异仅明盘；盲盘给「只看未录入」，绝不泄露账面方向 -->
            <view
              v-if="editRows.length && !isDone"
              class="st-tools"
              style="display: flex; gap: var(--gap-sm); flex-wrap: wrap; margin: 12rpx 0"
            >
              <app-button
                v-if="!isBlindActive"
                variant="outline"
                size="sm"
                shape="pill"
                :block="false"
                label="一键一致（未录入填账面）"
                @click="fillAllConsistent"
              />
              <app-button
                variant="outline"
                size="sm"
                shape="pill"
                :block="false"
                :label="diffOnly ? '显示全部' : isBlindActive ? '只看未录入' : '只看差异'"
                @click="diffOnly = !diffOnly"
              />
            </view>
            <empty-state
              v-if="!editRows.length"
              compact
              title="该仓暂无账面批次"
              hint="现场有账外实物请点「添加盘盈行」录入；无实物可取消本单"
            />
            <empty-state
              v-else-if="diffOnly && !visibleEditRows.length"
              compact
              :title="isBlindActive ? '全部已录入' : '无差异行'"
            />
            <view v-for="row in visibleEditRows" :key="row.lineId" class="line">
              <view class="line-top">
                <text class="line-name">{{ row.skuName }}</text>
                <text class="badge line-badge" :class="rowBadgeClass(row)">{{
                  rowBadgeText(row)
                }}</text>
              </view>
              <text class="line-meta">
                {{ row.skuId }} · 批次 {{ row.batchNo || '—' }} · 账面
                {{ detail.mode === 'BLIND' && !isDone ? '隐' : row.bookQty }}
              </text>
              <text v-if="row.binCode || row.expiryDate || row.productionDate" class="line-meta">
                <text v-if="row.binCode">库位 {{ row.binCode }}</text>
                <text v-if="row.productionDate">
                  {{ row.binCode ? ' · ' : '' }}生产 {{ row.productionDate }}
                </text>
                <text v-if="row.expiryDate">
                  {{ row.binCode || row.productionDate ? ' · ' : '' }}到期 {{ row.expiryDate }}
                </text>
              </text>
              <view class="line-entry">
                <input
                  v-model="row.countedInput"
                  class="line-input"
                  type="number"
                  :disabled="!rowEditable(row)"
                  placeholder="实盘数"
                />
                <!-- 原因只在真有差异时可填：一致的行走不到这一步，少一个控件少一分误填 -->
                <picker
                  v-if="showReasonRow(row)"
                  :range="reasonLabels(row)"
                  :value="reasonIndex(row)"
                  @change="onReasonPick(row, $event)"
                >
                  <view class="line-reason">{{ reasonLabel(row) }}</view>
                </picker>
                <view
                  v-if="rowEditable(row)"
                  role="button"
                  class="line-save"
                  :class="{ saving: row.saving }"
                  @click="saveLine(row)"
                  >保存</view
                >
                <text v-else class="line-locked">{{ stocktakeLineStatusLabel(row.status) }}</text>
              </view>
              <input
                v-if="showNotesEditor(row)"
                v-model="row.notesInput"
                class="line-notes"
                placeholder="备注（可选，如：破损 2 件）"
                maxlength="80"
              />
              <text v-else-if="row.notesInput" class="line-note-text"
                >备注：{{ row.notesInput }}</text
              >
            </view>
          </view>

          <!-- 盘盈加行（账外实物）：空仓建单后唯一入口，不再提示先采购入库 -->
          <view v-if="surplusOpen" class="card">
            <view class="list-head">
              <text class="section">添加盘盈行</text>
              <text class="list-stat">账外实物</text>
            </view>
            <view class="field">
              <text class="field-label">商品</text>
              <picker
                :range="surplusSkuOptions"
                range-key="label"
                :value="surplusSkuIndex"
                @change="onSurplusSkuPick"
              >
                <view class="line-reason">{{
                  surplusForm.skuLabel || '选择商品（仅可采购在售商品）'
                }}</view>
              </picker>
            </view>
            <view class="field">
              <text class="field-label">批次号</text>
              <input
                v-model="surplusForm.batchNo"
                class="input"
                placeholder="实物批次号（必填）"
                maxlength="64"
              />
            </view>
            <view class="field">
              <text class="field-label">货位</text>
              <picker
                :range="surplusBinOptions"
                range-key="label"
                :value="surplusBinIndex"
                @change="onSurplusBinPick"
              >
                <view class="line-reason">{{
                  surplusForm.binLabel ||
                  (surplusBins.length ? '选择货位（必填）' : '该仓暂无启用货位，请联系运营维护')
                }}</view>
              </picker>
            </view>
            <view class="field">
              <text class="field-label">实盘数量</text>
              <input
                v-model="surplusForm.countedQty"
                class="input"
                type="number"
                placeholder="账外实物数量（必填）"
              />
            </view>
            <view class="field">
              <text class="field-label">生产日期（选填）</text>
              <picker
                mode="date"
                :value="surplusForm.productionDate || todayText"
                @change="onSurplusDatePick('production', $event)"
              >
                <view class="line-reason">{{ surplusForm.productionDate || '选择生产日期' }}</view>
              </picker>
            </view>
            <view class="field">
              <text class="field-label">到期日期（必填）</text>
              <picker
                mode="date"
                :value="surplusForm.expiryDate || todayText"
                @change="onSurplusDatePick('expiry', $event)"
              >
                <view class="line-reason">{{ surplusForm.expiryDate || '选择到期日期' }}</view>
              </picker>
            </view>
            <view v-if="!isBlindActive" class="field">
              <text class="field-label">盘盈原因</text>
              <picker
                :range="surplusReasonOptions"
                range-key="label"
                :value="surplusReasonIndex"
                @change="onSurplusReasonPick"
              >
                <view class="line-reason">{{
                  surplusForm.reasonLabel || '选择盘盈类原因（必填）'
                }}</view>
              </picker>
            </view>
            <view class="field">
              <text class="field-label">备注（选填）</text>
              <input
                v-model="surplusForm.notes"
                class="input"
                maxlength="80"
                placeholder="如：货架后发现"
              />
            </view>
            <view style="display: flex; gap: var(--gap-sm); margin-top: 12rpx">
              <app-button
                variant="outline"
                size="sm"
                :block="false"
                label="取消"
                @click="surplusOpen = false"
              />
              <app-button
                size="sm"
                :block="false"
                :loading="surplusSubmitting"
                label="确认添加"
                @click="submitSurplusLine"
              />
            </view>
          </view>

          <!-- ③ 凭证：空格子提示还差几张，点图可放大核对 -->
          <view class="card">
            <view class="list-head">
              <text class="section">现场照片（可选）</text>
              <text class="list-stat">{{ photoTotal }}/5</text>
            </view>
            <view class="photo-grid">
              <image
                v-for="p in photos"
                :key="p.fileId"
                class="photo"
                :src="p.localPath"
                mode="aspectFill"
                role="button"
                aria-label="查看大图"
                @click="previewPhoto(p)"
              />
              <view
                v-if="!isDone && photoTotal < 5"
                role="button"
                class="photo-add"
                :class="{ 'is-busy': uploadingPhoto }"
                :aria-disabled="uploadingPhoto"
                :aria-label="uploadingPhoto ? '照片处理中' : '拍照或从相册选图'"
                @click="choosePhoto"
              >
                <text class="photo-add-txt">{{ uploadingPhoto ? '处理中…' : '＋' }}</text>
              </view>
            </view>
            <text v-if="!photos.length" class="empty-inline"
              >暂无照片（可选，不影响提交；有差异时建议拍照留证）</text
            >
          </view>

          <view class="tail">
            <app-button
              v-if="detail.status === 'DRAFT'"
              variant="text"
              label="取消盘点"
              @click="doCancel"
            />
          </view>
        </template>
      </template>
    </view>

    <!-- 吸底操作：列表=发起盘点，建单=创建，详情=提交待后台复盘过账 -->
    <view v-if="showDock" class="dock">
      <template v-if="mode === 'list'">
        <view class="dock-stat"
          ><text class="dock-label">{{ dockSummary }}</text></view
        >
        <view class="dock-main">
          <app-button
            :disabled="!canRequest || !warehouseGate.enabled"
            label="发起盘点"
            @click="mode = 'create'"
          />
        </view>
      </template>
      <template v-else-if="mode === 'create'">
        <view class="dock-stat"
          ><text class="dock-label"
            >{{ createMode === 'OPEN' ? '明盘' : '盲盘' }} · 按批次</text
          ></view
        >
        <view class="dock-main">
          <app-button :loading="creating" label="创建盘点单" @click="submitCreate" />
        </view>
      </template>
      <template v-else>
        <view class="dock-main">
          <!-- P1-29（2026-12-05）：商户端不再提供「完成并过账」。
               盘点差异直接改库存且不可逆，商户自己录、自己过等于自审自批；
               过账必须由另一位运营在后台「复盘调整」执行，故这里只保留「提交待复核」。 -->
          <app-button v-if="canRequest" :loading="acting" label="提交待复核" @click="doComplete" />
          <text v-else class="dock-label">当前账号无盘点操作权限</text>
        </view>
      </template>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { showError, showSuccess, showLongError } from '@/utils/notify';
import { onLoad, onPullDownRefresh } from '@dcloudio/uni-app';
import { hasPerm, merchantApi, isMerchantLoggedIn } from '@/utils/merchant-api';
import { useMerchantMe, seedMerchantMeDisplayCache } from '@/composables/useMerchantMe';
import { formatDateTimeMinute, shanghaiDateKey } from '@aicabinet/shared-uni/format';
import EmptyState from '@aicabinet/shared-uni/components/empty-state.vue';
import { assertLocalImageSize } from '@aicabinet/shared-uni/upload-limits';
import {
  safeChooseImageWithReason,
  chooseImageErrorMessage
} from '@aicabinet/shared-uni/safe-uni-call';
// 铁律 40 家族：mp 运行时无 URLSearchParams（shared-uni/query.ts 注释自证），
// 修复 2026-10-14 盘点列表在真机恒「加载失败」的 ReferenceError。
import { toQuery } from '@aicabinet/shared-uni/query';
import {
  blindReasonOptions,
  buildUpdateLineBody,
  changedStocktakeRows,
  isValidCountedInput,
  stocktakeRowDraftKey,
  stocktakeSubmitGateForRows,
  unenteredStocktakeCount,
  diffReasonLabel,
  diffReasonOptionsFor,
  isLineEditable,
  lineDiff,
  resolveWarehouseGate,
  stocktakeLineStatusLabel,
  stocktakeModeLabel,
  stocktakeStatusLabel,
  submitDiffReason,
  STOCKTAKE_STATUS_TABS
} from '@/utils/warehouse-stocktake';

type Stocktake = import('@aicabinet/shared-types').OpenApiStocktakeDto;
type StocktakeLine = import('@aicabinet/shared-types').OpenApiStocktakeLineDto;

interface EditRow {
  lineId: number;
  skuId: string;
  skuName: string;
  batchNo: string;
  /** 库位/效期：StocktakeLineDto 一直返回，此前映射时丢弃、盘点行看不到 */
  binCode: string;
  expiryDate: string;
  productionDate: string;
  bookQty: number;
  status: string;
  countedInput: string;
  notesInput: string;
  diffReason: string;
  saving: boolean;
}

interface PhotoView {
  fileId: number;
  localPath: string;
}

const { me, meFromServer, refresh: refreshMe } = useMerchantMe();
const canRequest = computed(() => hasPerm(me.value, 'merchant:replenishment:request'));
const canView = computed(() => hasPerm(me.value, 'merchant:replenishment:view'));

const mode = ref<'list' | 'create' | 'detail'>('list');
const warehouseName = ref('');
const warehouseError = ref('');
const warehouseGate = computed(() =>
  resolveWarehouseGate(warehouseName.value, warehouseError.value)
);

// ── 列表 ──
const statusTabs = STOCKTAKE_STATUS_TABS;
const statusTab = ref('ALL');
const stocktakes = ref<Stocktake[]>([]);
const listLoading = ref(false);
const listError = ref('');
// 2026-10-23 审计残留：列表翻页（原先只取第一页 20 条）
const listTotal = ref(0);
const listPage = ref(0);
const listHasMore = ref(false);
const listLoadingMore = ref(false);
/** 列表分页序号守卫（2026-10-24 缺陷类门禁 H）：切 tab/下拉刷新使迟到旧页 append 失效 */
let listSeq = 0;
/** 凭证上传在途门闩（2026-10-24 缺陷类门禁 F4）：连点拍照只发一次，对齐 device-stocktake 口径 */
const uploadingPhoto = ref(false);

// ── 建单 ──
const createMode = ref('OPEN');
const createNotes = ref('');
const creating = ref(false);

// ── 盘盈加行（账外实物） ──
type SurplusSkuOption = { skuId: string; skuName?: string; label: string };
type SurplusBinOption = { binId: number; binCode?: string; binName?: string; label: string };
const surplusOpen = ref(false);
const surplusSubmitting = ref(false);
const surplusSkuOptions = ref<SurplusSkuOption[]>([]);
const surplusBinOptions = ref<SurplusBinOption[]>([]);
const surplusBins = ref<Array<{ binId: number; binCode?: string; binName?: string }>>([]);
const surplusForm = ref({
  skuId: '',
  skuLabel: '',
  batchNo: '',
  binId: 0,
  binLabel: '',
  countedQty: '',
  productionDate: '',
  expiryDate: '',
  diffReason: '',
  reasonLabel: '',
  notes: ''
});
const surplusSkuIndex = computed(() =>
  Math.max(
    0,
    surplusSkuOptions.value.findIndex((x) => x.skuId === surplusForm.value.skuId)
  )
);
const surplusBinIndex = computed(() =>
  Math.max(
    0,
    surplusBinOptions.value.findIndex((x) => x.binId === surplusForm.value.binId)
  )
);
const surplusReasonOptions = computed(() => diffReasonOptionsFor(1).filter((o) => !!o.value));
const surplusReasonIndex = computed(() =>
  Math.max(
    0,
    surplusReasonOptions.value.findIndex((x) => x.value === surplusForm.value.diffReason)
  )
);
const todayText = shanghaiDateKey();

// ── 详情 ──
const detail = ref<Stocktake | null>(null);
const detailId = ref(0);
const detailError = ref('');
const editRows = ref<EditRow[]>([]);
const photos = ref<PhotoView[]>([]);
/** 服务端照片总数（含下载失败的）：计数与 5 张上限按它算，不能按成功下载数 */
const photoTotal = ref(0);
const acting = ref(false);
/** B9 只看差异（明盘）/只看未录入（盲盘） */
const diffOnly = ref(false);
const visibleEditRows = computed(() => {
  if (!diffOnly.value) return editRows.value;
  // 盲盘：只按「录没录」过滤，读 hasDiff 会泄露账面方向
  if (isBlindActive.value) return editRows.value.filter((r) => isRowBlank(r));
  return editRows.value.filter((r) => hasDiff(r) || isRowBlank(r));
});
/**
 * B9 一键一致（仅明盘）：未录入行填账面数；已录入的差异行不动（那是真盘结果，
 * 不能一键抹掉）。填完仍走逐行保存/提交落库口径（persistUnsavedLines）。
 */
function fillAllConsistent() {
  if (isBlindActive.value) return;
  let filled = 0;
  for (const row of editRows.value) {
    if (rowEditable(row) && isRowBlank(row)) {
      row.countedInput = String(row.bookQty);
      filled += 1;
    }
  }
  showSuccess(filled ? `已填 ${filled} 行为账面数` : '没有未录入行');
}
/** 详情请求序号守卫：快速切换盘点单时丢弃过期响应（修复 2026-10-14 竞态：A 单数据配 B 单照片）。 */
let detailSeq = 0;
// R3-B-R3-5/R4-A24：载入时留底稿 —— 过账前只回写「与底稿不同」的行；
// 全量回写会把他人（admin）并发保存的实盘盖回本端打开详情时的旧值。
let rowBaseline = new Map<number, string>();

function rowDraftKey(row: EditRow): string {
  return stocktakeRowDraftKey(row);
}

/** 终态：已完成/已调整/已取消。盲盘遮蔽口径以此为准（列表与详情共用，防口径漂移）。 */
function isTerminalStocktakeStatus(s: string | undefined) {
  return s === 'COMPLETED' || s === 'ADJUSTED' || s === 'CANCELLED';
}

const isDone = computed(() => isTerminalStocktakeStatus(detail.value?.status));

/** 盲盘录入中：不显示盘盈/盘亏方向、原因选项给全量（不泄露账面方向）。 */
const isBlindActive = computed(() => detail.value?.mode === 'BLIND' && !isDone.value);

/** MA-521：列表账面遮蔽与详情 isBlindActive 对齐——盲盘且未终结（DRAFT/IN_PROGRESS 等）一律遮总量，
 *  防「保存行前后对比」反推账面。旧实现只遮 IN_PROGRESS，盲盘 DRAFT 单泄露账面总量。 */
function listBookMasked(st: { mode?: string; status?: string }) {
  return st.mode === 'BLIND' && !isTerminalStocktakeStatus(st.status);
}

const tabLabel = computed(() => statusTabs.find((t) => t.key === statusTab.value)?.label || '全部');

/** 吸底条左侧：能盘就报当前筛选下的单据数，不能盘就说清为什么（按钮禁用不能没有理由）。 */
const dockSummary = computed(() => {
  if (!canRequest.value) return '当前账号无盘点权限';
  if (warehouseGate.value.state === 'error') return '未绑定分仓，暂时无法盘点';
  if (warehouseGate.value.state === 'loading') return '正在确认盘点仓…';
  return `${tabLabel.value} · ${listTotal.value} 单`;
});

/** 三种模式各有自己的主操作；详情在终态（已过账/已取消/已完成）不再给操作条。 */
const showDock = computed(() => {
  if (!canView.value) return false;
  if (mode.value === 'list' || mode.value === 'create') return true;
  return !!detail.value && !isDone.value;
});

// 已录入只认合法实盘（整数>=0）：小数/负数不算录完，进度与提交门闩同口径
const enteredCount = computed(
  () => editRows.value.filter((r) => isValidCountedInput(r.countedInput)).length
);
const unenteredCount = computed(() => unenteredStocktakeCount(editRows.value));
const diffRowCount = computed(() => editRows.value.filter((r) => hasDiff(r)).length);
// R3-B-R3-1：盲盘进行中的头部统计不得读 hasDiff（方向即答案）—— 改「已录入」口径
const diffChipLabel = computed(() =>
  isBlindActive.value
    ? `已录入 ${enteredCount.value}/${editRows.value.length} 行`
    : `差异 ${diffRowCount.value} 行`
);
const diffChipWarn = computed(() =>
  isBlindActive.value ? enteredCount.value < editRows.value.length : diffRowCount.value > 0
);
const enteredPct = computed(() => {
  const total = editRows.value.length;
  if (!total) return 0;
  return Math.round((enteredCount.value / total) * 100);
});

onLoad((opts) => {
  if (!isMerchantLoggedIn()) {
    uni.reLaunch({ url: '/pages/login/login' });
    return;
  }
  const id = typeof opts?.stocktakeId === 'string' ? Number(opts.stocktakeId) : 0;
  void bootstrap(id);
});

onPullDownRefresh(() => {
  // 分仓未解析成功时，下拉即重试解析（否则下拉成了无反馈的空动作）
  const reload =
    mode.value === 'detail'
      ? reloadDetailPreservingDrafts()
      : mode.value === 'list'
        ? warehouseGate.value.enabled
          ? loadList()
          : retryWarehouse()
        : Promise.resolve();
  void reload.finally(() => uni.stopPullDownRefresh());
});

async function bootstrap(preferDetailId = 0) {
  try {
    await refreshMe();
  } catch {
    if (!isMerchantLoggedIn()) return;
    seedMerchantMeDisplayCache(me);
  }
  // R3-B-R3-4/R4-B-新3：弱网（服务端 me 不可知）≠「无盘点权限」——报网络错误可重试
  if (!meFromServer.value) {
    listError.value = '网络异常，暂时无法确认权限，请重试';
    return;
  }
  if (!canView.value) {
    listError.value = '当前账号无盘点查看权限';
    return;
  }
  if (!(await resolveWarehouse())) return;
  if (preferDetailId > 0) {
    detailId.value = preferDetailId;
    mode.value = 'detail';
    await loadDetail();
    return;
  }
  await loadList();
}

/**
 * 解析本人负责的分仓。失败时把提示留在 warehouseError（页面上常驻错误态 + 重试），
 * 不再用一次性 toast 掩盖——2026-10-28 修复：此前 return 后页面永久停在「加载中…」。
 */
async function resolveWarehouse(): Promise<boolean> {
  try {
    const wh = await merchantApi.satelliteWarehouse();
    warehouseName.value = wh.warehouseName || wh.warehouseId || '';
    warehouseError.value = '';
    return Boolean(warehouseName.value);
  } catch (e) {
    warehouseName.value = '';
    warehouseError.value = e instanceof Error ? e.message : '未找到您负责的分仓，无法盘点';
    return false;
  }
}

async function retryWarehouse() {
  if (await resolveWarehouse()) await loadList();
}

function onStatusTab(v: string) {
  statusTab.value = v;
  void loadList();
}

async function loadList() {
  // 分仓未解析成功时不发列表请求：后端必然 400，还会把错误叠加到错误态上
  if (!warehouseGate.value.enabled) return;
  // A 类模式：入口无条件复位在途 loadMore + 递增序号作废迟到旧页（对齐 tally-records）
  // R2-B5：序号必须**捕获**并在赋值/finally 处判 —— 原实现只递增不判，快速切状态页签时
  // 慢返回的旧页签结果会覆盖新页签（loadMore 有守卫，首页反而没有）。
  const seq = ++listSeq;
  listLoadingMore.value = false;
  listLoading.value = true;
  listError.value = '';
  try {
    const q = toQuery({
      page: 0,
      size: 20,
      status: statusTab.value === 'ALL' ? null : statusTab.value
    });
    const page = await merchantApi.warehouseStocktakes(q);
    if (seq !== listSeq) return;
    stocktakes.value = page?.items || [];
    listTotal.value = page?.total ?? stocktakes.value.length;
    listPage.value = 0;
    listHasMore.value = stocktakes.value.length < listTotal.value;
  } catch (e) {
    if (seq !== listSeq) return;
    listError.value = e instanceof Error ? e.message : '盘点单加载失败';
  } finally {
    if (seq === listSeq) listLoading.value = false;
  }
}

async function loadMoreStocktakes() {
  if (!listHasMore.value || listLoadingMore.value || listLoading.value) return;
  const seq = ++listSeq;
  listLoadingMore.value = true;
  try {
    const q = toQuery({
      page: listPage.value + 1,
      size: 20,
      status: statusTab.value === 'ALL' ? null : statusTab.value
    });
    const page = await merchantApi.warehouseStocktakes(q);
    if (seq !== listSeq) return;
    const items = page?.items || [];
    const seen = new Set(stocktakes.value.map((x) => x.stocktakeId));
    stocktakes.value = stocktakes.value.concat(items.filter((x) => !seen.has(x.stocktakeId)));
    listTotal.value = page?.total ?? listTotal.value;
    listPage.value += 1;
    // hasMore 按原始页大小判：去重后长度可能永远 < total，空页也会一直给「加载更多」
    listHasMore.value = items.length >= 20 && stocktakes.value.length < listTotal.value;
  } catch (e) {
    if (seq !== listSeq) return;
    showLongError(e, '加载更多失败');
  } finally {
    if (seq === listSeq) listLoadingMore.value = false;
  }
}

async function submitCreate() {
  if (creating.value) return;
  if (!canRequest.value || !warehouseGate.value.enabled) {
    showError(!canRequest.value ? '当前账号无盘点权限' : '未绑定分仓，暂时无法盘点');
    return;
  }
  creating.value = true;
  try {
    const st = await merchantApi.warehouseStocktakeCreate({
      mode: createMode.value,
      notes: createNotes.value.trim() || undefined
    });
    showSuccess(`盘点单 ${st.stocktakeNo} 已创建`);
    createNotes.value = '';
    detailId.value = Number(st.stocktakeId);
    mode.value = 'detail';
    await loadDetail();
  } catch (e) {
    showLongError(e, '创建盘点单失败');
  } finally {
    creating.value = false;
  }
}

async function openDetail(stocktakeId: number) {
  detailId.value = stocktakeId;
  mode.value = 'detail';
  await loadDetail();
}

function backToList() {
  mode.value = 'list';
  surplusOpen.value = false;
  void loadList();
}

function resetSurplusForm() {
  surplusForm.value = {
    skuId: '',
    skuLabel: '',
    batchNo: '',
    binId: 0,
    binLabel: '',
    countedQty: '',
    productionDate: '',
    expiryDate: '',
    diffReason: '',
    reasonLabel: '',
    notes: ''
  };
}

async function openSurplusForm() {
  if (!detail.value || !canRequest.value) return;
  if (!['DRAFT', 'IN_PROGRESS'].includes(String(detail.value.status || ''))) {
    showError('当前盘点单状态不可添加盘盈行');
    return;
  }
  resetSurplusForm();
  surplusOpen.value = true;
  try {
    const [skus, bins] = await Promise.all([
      merchantApi.satellitePurchaseSkus(),
      merchantApi.warehouseStocktakeBins(detailId.value)
    ]);
    surplusSkuOptions.value = (skus || []).map((x) => ({
      skuId: String(x.skuId),
      skuName: x.skuName,
      label: `${x.skuName || x.skuId}（${x.skuId}）`
    }));
    surplusBins.value = bins || [];
    surplusBinOptions.value = (bins || []).map((b) => ({
      binId: Number(b.binId),
      binCode: b.binCode,
      binName: b.binName,
      label: `${b.binCode || b.binId}${b.binName ? ` · ${b.binName}` : ''}`
    }));
  } catch (e) {
    showLongError(e, '加载商品/货位选项失败');
  }
}

function onSurplusSkuPick(e: { detail: { value: number } }) {
  const opt = surplusSkuOptions.value[Number(e.detail.value) || 0];
  if (!opt) return;
  surplusForm.value.skuId = opt.skuId;
  surplusForm.value.skuLabel = opt.label;
}
function onSurplusBinPick(e: { detail: { value: number } }) {
  const opt = surplusBinOptions.value[Number(e.detail.value) || 0];
  if (!opt) return;
  surplusForm.value.binId = opt.binId;
  surplusForm.value.binLabel = opt.label;
}
function onSurplusReasonPick(e: { detail: { value: number } }) {
  const opt = surplusReasonOptions.value[Number(e.detail.value) || 0];
  if (!opt) return;
  surplusForm.value.diffReason = opt.value;
  surplusForm.value.reasonLabel = opt.label;
}
function onSurplusDatePick(kind: 'production' | 'expiry', e: { detail: { value: string } }) {
  const value = String(e?.detail?.value || '');
  if (kind === 'production') surplusForm.value.productionDate = value;
  else surplusForm.value.expiryDate = value;
}

async function submitSurplusLine() {
  if (surplusSubmitting.value) return;
  if (!canRequest.value) {
    showError('当前账号无盘点操作权限');
    return;
  }
  const f = surplusForm.value;
  if (!f.skuId || !f.batchNo.trim() || !f.binId || !f.expiryDate) {
    showError('请填写商品、批次号、货位与到期日期');
    return;
  }
  const counted = Number(String(f.countedQty || '').trim());
  if (!Number.isInteger(counted) || counted <= 0) {
    showError('实盘数量须为正整数');
    return;
  }
  if (f.productionDate && f.productionDate > todayText) {
    showError('生产日期不得晚于今天');
    return;
  }
  if (f.expiryDate < todayText) {
    showError('到期日期不得早于今天');
    return;
  }
  if (f.productionDate && f.expiryDate <= f.productionDate) {
    showError('到期日期须晚于生产日期');
    return;
  }
  if (!isBlindActive.value && !f.diffReason) {
    showError('盘盈行须选择盘盈类原因');
    return;
  }
  surplusSubmitting.value = true;
  try {
    await merchantApi.warehouseStocktakeSurplusLine(detailId.value, {
      skuId: f.skuId,
      batchNo: f.batchNo.trim(),
      binId: f.binId,
      countedQty: counted,
      productionDate: f.productionDate || null,
      expiryDate: f.expiryDate,
      diffReason: isBlindActive.value ? null : f.diffReason,
      notes: f.notes.trim() || null
    });
    showSuccess('盘盈行已添加');
    surplusOpen.value = false;
    await loadDetail();
  } catch (e) {
    showLongError(e, '添加盘盈行失败');
  } finally {
    surplusSubmitting.value = false;
  }
}

async function loadDetail() {
  const seq = ++detailSeq;
  detailError.value = '';
  // R4-B-新6：换单瞬间先清旧明细/照片 —— seq 只防「过期写入」，不防展示窗口，
  // 不清的话弱网下 B 单头部下先闪现 A 单的行与照片。
  detail.value = null;
  editRows.value = [];
  photos.value = [];
  photoTotal.value = 0;
  try {
    const st = await merchantApi.warehouseStocktake(detailId.value);
    if (seq !== detailSeq) return;
    detail.value = st;
    editRows.value = (st.lines || []).map((l: StocktakeLine) => ({
      lineId: Number(l.lineId),
      skuId: l.skuId || '',
      skuName: l.skuName || l.skuId || '',
      batchNo: l.batchNo || '',
      binCode: l.binCode || '',
      expiryDate: l.expiryDate || '',
      productionDate: l.productionDate || '',
      bookQty: Number(l.bookQty ?? 0),
      status: l.status || 'PENDING',
      countedInput: l.countedQty == null ? '' : String(l.countedQty),
      notesInput: l.notes || '',
      diffReason: l.diffReason || '',
      saving: false
    }));
    rowBaseline = new Map(editRows.value.map((r) => [r.lineId, rowDraftKey(r)]));
    await loadPhotos(seq);
  } catch (e) {
    if (seq !== detailSeq) return;
    detailError.value = e instanceof Error ? e.message : '盘点单加载失败';
  }
}

/**
 * MA-520：下拉刷新详情前先落未保存的实盘草稿——loadDetail 会重建 editRows/rowBaseline，
 * 直接刷新会把现场录入的实盘数/备注/原因冲掉（与 saveLine 2026-10-14 修复同源问题）。
 * 持久化失败则放弃本次刷新、保留草稿，用户修正后可重试。
 */
async function reloadDetailPreservingDrafts() {
  if (!(await persistUnsavedLines())) return;
  await loadDetail();
}

// ── 行编辑 ──
function rowEditable(row: EditRow): boolean {
  // acting（提交待复核/取消确认与落库全程）期间锁行编辑：persistUnsavedLines 已快照改动行，
  // 期间再改已落库行不会被 complete 带上，等于静默按旧实盘过账
  return canRequest.value && !acting.value && isLineEditable(detail.value?.status, row.status);
}

/** 复读共享判据：空输入 = 未录入（null），不是「实盘 0」 */
function rowDiff(row: EditRow): number | null {
  return lineDiff(row.countedInput, row.bookQty);
}

function isRowBlank(row: EditRow): boolean {
  return String(row.countedInput ?? '').trim() === '';
}

function hasDiff(row: EditRow): boolean {
  const d = rowDiff(row);
  return d != null && d !== 0;
}

/**
 * 行徽章：盲盘进行中只说「录没录」（方向即答案，不能泄露账面）；
 * 明盘给「盘亏/盘盈 + 数量」。未录入的单说「未录入」——旧实现把空输入算成 0，
 * 空行会显示成「盘亏 = 整批账面」。
 */
function rowBadgeText(row: EditRow): string {
  if (isBlindActive.value) return isRowBlank(row) ? '未录入' : '已录入';
  const d = rowDiff(row);
  if (d == null) return '未录入';
  if (d === 0) return '相符';
  return `${d < 0 ? '盘亏' : '盘盈'} ${Math.abs(d)}`;
}

function rowBadgeClass(row: EditRow): string {
  if (isBlindActive.value) return isRowBlank(row) ? 'is-pending' : 'is-ok';
  const d = rowDiff(row);
  if (d == null) return 'is-pending';
  if (d === 0) return 'is-ok';
  return 'is-warn';
}

/** 单据状态 → 徽章配色：草稿待办(橙)、盘点中(品牌)、已完成(绿)、已调整(蓝)、已取消(灰) */
function statusBadgeClass(status: string | null | undefined): string {
  switch (status) {
    case 'DRAFT':
      return 'is-warn';
    case 'IN_PROGRESS':
      return 'is-live';
    case 'COMPLETED':
      return 'is-ok';
    case 'ADJUSTED':
      return 'is-done';
    default:
      return 'is-pending';
  }
}

/**
 * R3-B-R3-1：原因/备注的显隐不得在盲盘进行中读 hasDiff（差异方向即账面答案）。
 * 盲盘口径 = 已录入的行给原因/备注（reasonOptions 盲盘时已是全量选项、不泄露方向）。
 */
function showReasonRow(row: EditRow): boolean {
  if (isBlindActive.value) return rowEditable(row) && !isRowBlank(row);
  return rowEditable(row) && hasDiff(row);
}

/** 备注只在真有差异时需要：一致的行走不到备注，行高省一半 */
function showNotesEditor(row: EditRow): boolean {
  return showReasonRow(row);
}

/**
 * R3-B-R3-5：过账前把「与底稿不同」的实盘先落库 —— 否则按上次保存值调库存（静默错账）。
 * 只 PUT 改动行（幂等），不回写他人并发保存的行。
 */
async function persistUnsavedLines(targetDetailId = detailId.value): Promise<boolean> {
  // 清空已保存实盘（counted=null）、只改备注/原因都算改动，必须显式落库；
  // 旧实现过滤空行 ⇒ 清空不落库，提交时按旧实盘过账（静默错账）。
  const changed = changedStocktakeRows(editRows.value, rowBaseline);
  for (const row of changed) {
    const sentKey = rowDraftKey(row); // R6-F2：await 前快照
    const countedInput = row.countedInput;
    const notesInput = row.notesInput;
    const diffReason = row.diffReason;
    const counted = String(countedInput ?? '').trim() === '' ? null : Number(countedInput);
    const built = buildUpdateLineBody(
      counted,
      notesInput,
      submitDiffReason(lineDiff(countedInput, row.bookQty), diffReason)
    );
    if (!built.ok) {
      showError(built.error);
      return false;
    }
    try {
      const updated = await merchantApi.warehouseStocktakeUpdateLine(
        targetDetailId,
        row.lineId,
        built.body
      );
      if (targetDetailId === detailId.value) {
        row.status = updated.status || 'PENDING';
        rowBaseline.set(row.lineId, sentKey);
      }
    } catch (e) {
      // R5-B6：点名到行，否则多行场景无从定位
      // MA-580：行名 + 服务端消息可能 50 字级（toast 只留 19 字），走 showLongError 全文展示
      showLongError(
        `${row.skuName || row.skuId}：${e instanceof Error ? e.message : '保存实盘失败，请先处理后再过账'}`,
        '保存实盘失败，请先处理后再过账'
      );
      return false;
    }
  }
  return true;
}

function reasonOptions(row: EditRow) {
  // 盲盘进行中给全量选项（不按账面方向泄露）；方向选反由服务端 400 兜底。
  if (isBlindActive.value) return blindReasonOptions();
  return diffReasonOptionsFor(rowDiff(row) ?? row.bookQty * -1);
}

function reasonLabels(row: EditRow): string[] {
  return reasonOptions(row).map((o) => o.label);
}

function reasonIndex(row: EditRow): number {
  const idx = reasonOptions(row).findIndex((o) => o.value === row.diffReason);
  return idx >= 0 ? idx : reasonOptions(row).length - 1;
}

function reasonLabel(row: EditRow): string {
  return diffReasonLabel(row.diffReason || null);
}

function onReasonPick(row: EditRow, e: { detail: { value: string } }) {
  const opt = reasonOptions(row)[Number(e.detail.value) || 0];
  if (opt) row.diffReason = opt.value;
}

async function saveLine(row: EditRow) {
  // 修复 2026-10-23：row.saving 此前只有赋值无读取（死变量）＝防重实际不存在，
  // 双击会并发两个 PUT 重复写台账。入口守卫 + 按钮 .saving 态。
  if (row.saving) return;
  const counted = isRowBlank(row) ? null : Number(row.countedInput); // R3-B-R3-6：' ' 也是未录入
  // 2026-12-15 审查 P1-5：必须走 submitDiffReason —— 明盘先选「正常损耗」再把实盘改回账面时，
  // 原因控件随 diff=0 隐藏但 row.diffReason 旧值还在；直接透传会被服务端 matchesDirection(0, 原因)
  // 判 400，该行存不了、persistUnsavedLines 连带卡死整单过账（盲盘下该文案还会泄露「差异为 0」）。
  // 与 persistUnsavedLines 同口径。
  const built = buildUpdateLineBody(
    counted,
    row.notesInput,
    submitDiffReason(rowDiff(row), row.diffReason)
  );
  if (!built.ok) {
    showError(built.error);
    return;
  }
  row.saving = true;
  const targetDetailId = detailId.value;
  const sentKey = rowDraftKey(row); // R6-F2：await 前快照（保存期间的在途编辑不得标「已存」）
  try {
    const updated = await merchantApi.warehouseStocktakeUpdateLine(
      targetDetailId,
      row.lineId,
      built.body
    );
    if (targetDetailId !== detailId.value) return;
    row.status = updated.status || 'PENDING';
    // 修复 2026-10-14：不再 loadDetail 重建整表——那会把其它行未保存的
    // 实盘数/备注/原因冲掉（现场盘点数据丢失）。就地只更新本行状态。
    rowBaseline.set(row.lineId, sentKey);
    showSuccess('已保存');
  } catch (e) {
    showLongError(e, '保存失败');
  } finally {
    row.saving = false;
  }
}

// ── 照片 ──
async function loadPhotos(seq = detailSeq) {
  try {
    const list = await merchantApi.warehouseStocktakeEvidenceList(detailId.value);
    if (seq !== detailSeq) return;
    photoTotal.value = (list || []).length;
    const views: PhotoView[] = [];
    let failed = 0;
    for (const att of list || []) {
      try {
        const localPath = await merchantApi.downloadStocktakeEvidence(
          detailId.value,
          Number(att.fileId)
        );
        if (seq !== detailSeq) return;
        if (localPath) views.push({ fileId: Number(att.fileId), localPath });
      } catch {
        // MA-522：单张失败只跳过这一张、保留已成功项——旧实现整循环一个 try/catch，
        // 任一张失败即 photos=[] 清空全部且无提示，计数显示 0/N 诱导重复上传撞后端 5 张上限。
        if (seq !== detailSeq) return;
        failed++;
      }
    }
    if (seq !== detailSeq) return;
    photos.value = views;
    if (failed > 0) showError(`部分照片加载失败（${failed} 张），可下拉刷新重试`);
  } catch {
    if (seq !== detailSeq) return;
    photos.value = [];
    photoTotal.value = 0;
  }
}

function previewPhoto(p: PhotoView) {
  if (!p.localPath) return;
  uni.previewImage({ urls: photos.value.map((x) => x.localPath), current: p.localPath });
}

async function choosePhoto() {
  if (uploadingPhoto.value) return;
  const targetDetailId = detailId.value;
  // 选图与上传是一个异步周期，busy 必须在系统弹窗打开前就置位。
  uploadingPhoto.value = true;
  try {
    const chosen = await safeChooseImageWithReason(1, { sourceType: ['camera', 'album'] });
    if (chosen.status === 'cancelled') return;
    const path = chosen.paths[0];
    if (chosen.status !== 'success' || !path) {
      showError(chooseImageErrorMessage(chosen, '拍照'));
      return;
    }
    await uploadPhoto(path, targetDetailId);
  } finally {
    uploadingPhoto.value = false;
  }
}

async function uploadPhoto(path: string, targetDetailId: number) {
  try {
    // R15-L4：与 device-stocktake / replenishment / dispute 同族对齐——上传前本地先卡
    // 尺寸上限（超限抛错走 showError），不给用户「传了半天被后端 5MB 门拒」的体验。
    await assertLocalImageSize(path);
    await merchantApi.uploadStocktakeEvidence(targetDetailId, path);
    showSuccess('照片已上传');
    if (targetDetailId === detailId.value) await loadPhotos();
  } catch (e) {
    showLongError(e, '照片上传失败');
  }
}

// ── 动作 ──
function confirmThen(
  action: () => Promise<void>,
  title: string,
  content: string,
  confirmText: string
) {
  if (acting.value) return;
  acting.value = true;
  uni.showModal({
    title,
    content,
    confirmText,
    cancelText: '取消',
    success: (res) => {
      if (res.confirm) void action();
      else acting.value = false;
    },
    fail: () => {
      acting.value = false;
    }
  });
}

function doComplete() {
  if (acting.value) return;
  if (!editRows.value.length) {
    showLongError(
      '该盘点单没有盘点明细；现场有账外实物请先点「添加盘盈行」，无实物请取消本单',
      '无法提交盘点'
    );
    return;
  }
  // 未录完/非法实盘禁止提交：分别计数，明盘也不得称「全部一致」（后端 complete 同拒 null 行）
  const gate = stocktakeSubmitGateForRows(editRows.value);
  if (!gate.ok) {
    showLongError(gate.message, '提交失败');
    return;
  }
  // B9 确认弹窗差值带商品名（明盘）；盲盘只报录入进度，不泄露差异方向
  const diffLines = isBlindActive.value ? [] : editRows.value.filter((r) => hasDiff(r));
  const progressText = `已录入 ${enteredCount.value}/${editRows.value.length} 行，未录入 ${gate.unentered} 行。`;
  const diffText = diffLines.length
    ? `${progressText}差异 ${diffLines.length} 行：${diffLines
        .slice(0, 5)
        .map((r) => `${r.skuName} ${rowDiff(r)! > 0 ? '+' : ''}${rowDiff(r)}`)
        .join('、')}${diffLines.length > 5 ? ` 等 ${diffLines.length} 行` : ''}。`
    : isBlindActive.value
      ? progressText
      : `${progressText}与账面全部一致。`;
  confirmThen(
    async () => {
      const targetDetailId = detailId.value;
      try {
        if (!(await persistUnsavedLines(targetDetailId))) return;
        const done = await merchantApi.warehouseStocktakeComplete(targetDetailId);
        showSuccess('已提交，待后台复盘过账');
        if (targetDetailId === detailId.value) {
          detail.value = done;
          await loadDetail();
        }
      } catch (e) {
        showLongError(e, '完成失败');
      } finally {
        acting.value = false;
      }
    },
    '提交待复核',
    `${diffText}${photos.value.length ? `已上传现场照片 ${photos.value.length} 张。` : '未上传现场照片（可选，不影响提交）。'}提交后本单不可再修改，将转运营后台复盘过账（差异由运营复盘调整落库存）。确认提交？`,
    '确认提交'
  );
}

function doCancel() {
  if (acting.value) return;
  confirmThen(
    async () => {
      const targetDetailId = detailId.value;
      try {
        const cancelled = await merchantApi.warehouseStocktakeCancel(targetDetailId);
        showSuccess('已取消');
        if (targetDetailId === detailId.value) {
          detail.value = cancelled;
          await loadDetail();
        }
      } catch (e) {
        showLongError(e, '取消失败');
      } finally {
        acting.value = false;
      }
    },
    '取消盘点',
    '确认执行该操作？',
    '确认取消'
  );
}

function fmtTime(v: string | undefined): string {
  return formatDateTimeMinute(v);
}
</script>

<style scoped src="./warehouse-stocktake.page.css"></style>
