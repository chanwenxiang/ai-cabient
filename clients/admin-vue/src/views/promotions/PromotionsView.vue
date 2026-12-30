<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >营销活动<HelpTip
                content="v1 支持「商品立减 / 商品折扣 / 一口价」：指定参与商品、投放范围与时间窗；命中活动价的订单不再叠加优惠券；启用前必须配置轮播横幅。"
                aria-label="营销活动说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button
            v-if="crud.selectedKeys.length"
            v-hasPermi="['ops:promotion:stop']"
            type="warning"
            @click="batchDisable"
          >
            批量停用 ({{ crud.selectedKeys.length }})
          </el-button>
          <el-button v-hasPermi="['ops:promotion:create']" type="primary" @click="openCreate"
            >新建活动</el-button
          >
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="名称 / ID"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="状态" class="filter-item-sm">
        <el-select v-model="statusFilter" clearable placeholder="全部" @change="search">
          <el-option label="草稿" value="DRAFT" />
          <el-option :label="displayLabel('enable_status', 'ACTIVE')" value="ACTIVE" />
          <el-option label="已停用" value="STOPPED" />
        </el-select>
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="resetFilters">重置</el-button>
      </el-form-item>
    </el-form>

    <div class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="crud"
          row-key="activityId"
          selectable
          :actions="rowActions"
          :action-width="150"
          actions-testid="promotion"
          empty-text="暂无活动"
          sort-field-label="活动编号"
          :csv="csvOptions"
          @action="onAction"
        >
          <el-table-column prop="activityId" label="活动编号" width="80" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-id">{{ row.activityId }}</span>
            </template>
          </el-table-column>
          <el-table-column label="活动" min-width="160" class-name="col-text">
            <template #default="{ row }">{{ row.activityName || '无' }}</template>
          </el-table-column>
          <el-table-column
            label="类型"
            width="120"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" effect="plain">{{
                displayLabel('promotion_type', row.activityType, '未知类型')
              }}</el-tag>
            </template>
          </el-table-column>
          <el-table-column label="活动价" min-width="130" class-name="col-text">
            <template #default="{ row }">{{ priceLabel(row) }}</template>
          </el-table-column>
          <el-table-column
            label="参与商品"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ skuCountLabel(row) }}</template>
          </el-table-column>
          <el-table-column
            align="center"
            label="时间"
            min-width="200"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <span class="cell-datetime"
                >{{ formatTime(row.startTime) }} ~ {{ formatTime(row.endTime) }}</span
              >
            </template>
          </el-table-column>
          <!-- R20-13：折扣类活动不吃预算（预算只服务券面额预留/释放），一律显示 —，
               避免运营看到「剩余预算」误以为折扣有封顶。控量改用「每人限次/活动总单数」。 -->
          <el-table-column label="预算" width="110" align="center" class-name="col-money">
            <template #default="{ row }">{{
              isPricedType(row) ? '—' : row.budgetCents === 0 ? '不限' : yuan(row.budgetCents)
            }}</template>
          </el-table-column>
          <el-table-column label="已使用" width="110" align="center" class-name="col-money">
            <template #default="{ row }">{{
              isPricedType(row) ? '—' : yuan(row.usedCents)
            }}</template>
          </el-table-column>
          <el-table-column label="剩余预算" width="120" align="center" class-name="col-money">
            <template #default="{ row }">
              <div v-if="isPricedType(row)" class="budget-remain">
                <span>—</span>
              </div>
              <div v-else class="budget-remain">
                <span>{{
                  row.budgetCents == null || row.usedCents == null
                    ? '未统计'
                    : row.budgetCents === 0
                      ? '不限'
                      : yuan(Math.max(0, Number(row.budgetCents) - Number(row.usedCents)))
                }}</span>
                <el-tag
                  v-if="isBudgetExhausted(row)"
                  type="warning"
                  size="small"
                  effect="plain"
                  class="budget-full-tag"
                  >预算已满</el-tag
                >
              </div>
            </template>
          </el-table-column>
          <el-table-column
            label="每人限次"
            width="90"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">{{ row.userLimit || '不限' }}</template>
          </el-table-column>
          <el-table-column label="投放范围" min-width="120" class-name="col-text">
            <template #default="{ row }">
              <span class="cell-ellipsis" :title="deviceScopeLabel(row) || ''">{{
                deviceScopeLabel(row)
              }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="状态"
            width="88"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag :type="isEnabled(row.status) ? 'success' : 'info'" size="small">
                {{ statusLabel(row.status) }}
              </el-tag>
            </template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog
      v-model="showDialog"
      :title="editingId ? '编辑活动' : '新建活动'"
      destroy-on-close
      append-to-body
      align-center
      :close-on-click-modal="false"
      class="dialog-wide promo-dialog"
    >
      <el-form :model="form" label-width="auto">
        <!-- CB-028 弹窗规范：dialog-wide + 字段两列（长文本/长下拉独占整行） -->
        <el-row :gutter="16">
          <el-col :span="24">
            <el-form-item label="活动名称" required
              ><el-input v-model="form.activityName" maxlength="80"
            /></el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="活动类型" required>
              <el-select v-model="form.activityType" style="width: 100%" teleported>
                <el-option
                  v-for="item in activityTypeOptions"
                  :key="item.value"
                  :label="item.label"
                  :value="item.value"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item required>
              <template #label>
                参与商品
                <HelpTip
                  content="只对选中 SKU 生效；活动价优于当前单价时才计价。"
                  aria-label="参与商品说明"
                />
              </template>
              <el-select
                v-model="form.skuIds"
                multiple
                filterable
                collapse-tags
                collapse-tags-tooltip
                placeholder="选择参与活动的商品"
                style="width: 100%"
              >
                <el-option
                  v-for="s in skuOptions"
                  :key="s.skuId"
                  :label="skuLabel(s)"
                  :value="s.skuId"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item required>
              <template #label>
                {{ priceFieldLabel }}
                <HelpTip :content="priceFieldHint" aria-label="活动价格说明" />
              </template>
              <el-input-number
                v-if="form.activityType === 'SKU_REDUCE'"
                v-model="form.reduceYuan"
                :min="0.01"
                :step="0.5"
                :precision="2"
                controls-position="right"
                style="width: 100%"
              />
              <el-input-number
                v-else-if="form.activityType === 'SKU_DISCOUNT'"
                v-model="form.discountZhe"
                :min="0.1"
                :max="9.9"
                :step="0.5"
                :precision="1"
                controls-position="right"
                style="width: 100%"
              />
              <el-input-number
                v-else
                v-model="form.fixedPriceYuan"
                :min="0.01"
                :step="0.5"
                :precision="2"
                controls-position="right"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="每人限购(单)">
              <el-input-number
                v-model="form.userLimit"
                :min="0"
                :max="100"
                controls-position="right"
                style="width: 100%"
              />
              <div class="field-hint">0 = 不限</div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="活动总单数">
              <el-input-number
                v-model="form.totalOrderLimit"
                :min="0"
                :max="100000"
                controls-position="right"
                style="width: 100%"
              />
              <div class="field-hint">0 = 不限</div>
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item v-if="!SKU_TYPES.has(form.activityType)" label="预算(元)">
              <el-input-number
                v-model="form.budgetYuan"
                :min="0"
                :step="1"
                :precision="2"
                controls-position="right"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="开始时间" required
              ><el-date-picker
                v-model="form.startTime"
                type="datetime"
                teleported
                placement="bottom-start"
                :z-index="5000"
                :popper-options="{ strategy: 'fixed' }"
                style="width: 100%"
            /></el-form-item>
          </el-col>
          <el-col :span="12">
            <el-form-item label="结束时间" required
              ><el-date-picker
                v-model="form.endTime"
                type="datetime"
                teleported
                placement="bottom-start"
                :z-index="5000"
                :popper-options="{ strategy: 'fixed' }"
                style="width: 100%"
            /></el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item>
              <template #label>
                投放范围
                <HelpTip
                  content="指定商户 = 该商户名下所有柜机可参与活动；指定线长 = 所选线长当前绑定的柜机可参与活动（仅三种 SKU 活动支持）。"
                  aria-label="投放范围说明"
                />
              </template>
              <div class="scope-field">
                <el-radio-group v-model="form.deviceScope">
                  <el-radio value="ALL">全部柜机</el-radio>
                  <el-radio value="SPECIFIC">指定柜机</el-radio>
                  <el-radio value="MERCHANT">指定商户</el-radio>
                  <el-radio v-if="SKU_TYPES.has(form.activityType)" value="LINE_MANAGER"
                    >指定线长</el-radio
                  >
                </el-radio-group>
              </div>
            </el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item label="成本承担方">
              <el-radio-group v-model="form.costBearer">
                <el-radio value="MERCHANT">商户承担</el-radio>
                <el-radio value="PLATFORM">平台承担（仅自营柜机）</el-radio>
              </el-radio-group>
              <div v-if="form.costBearer === 'PLATFORM'" class="hint">
                平台承担只能投自营柜机，投放范围含非自营柜时后端将拒绝保存/启用。
              </div>
            </el-form-item>
          </el-col>
          <el-col v-if="form.deviceScope === 'SPECIFIC'" :span="24">
            <el-form-item label="选择柜机">
              <el-select
                v-model="form.deviceIds"
                multiple
                filterable
                collapse-tags
                collapse-tags-tooltip
                placeholder="选择柜机"
                style="width: 100%"
              >
                <el-option
                  v-for="d in deviceOptions"
                  :key="d.deviceId"
                  :label="d.deviceName || d.deviceId"
                  :value="d.deviceId"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col v-if="form.deviceScope === 'MERCHANT'" :span="24">
            <el-form-item label="选择商户">
              <el-select
                v-model="form.merchantIds"
                multiple
                filterable
                collapse-tags
                collapse-tags-tooltip
                placeholder="选择商户"
                style="width: 100%"
              >
                <el-option
                  v-for="m in merchantOptions"
                  :key="m.merchantId"
                  :label="m.merchantName || m.merchantId"
                  :value="m.merchantId"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col v-if="form.deviceScope === 'LINE_MANAGER'" :span="24">
            <el-form-item label="选择线长" required>
              <el-select
                v-model="form.lineManagerIds"
                multiple
                filterable
                collapse-tags
                collapse-tags-tooltip
                placeholder="选择线长（按当前绑定的柜机实时生效）"
                style="width: 100%"
              >
                <el-option
                  v-for="m in lineManagerOptions"
                  :key="m.managerId"
                  :label="lineManagerLabel(m)"
                  :value="m.managerId"
                  :disabled="m.status !== 'ACTIVE'"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col :span="24">
            <el-form-item label="描述"
              ><el-input v-model="form.description" type="textarea" maxlength="200"
            /></el-form-item>
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="showDialog = false">取消</el-button>
        <el-button type="primary" :loading="saving" @click="onSubmit">保存</el-button>
      </template>
    </el-dialog>

    <el-dialog
      v-model="placementVisible"
      :title="`展示位配置 · ${placementActivityName}`"
      destroy-on-close
      append-to-body
      align-center
      :close-on-click-modal="false"
      class="dialog-wide"
    >
      <el-form label-width="auto">
        <div class="form-group-title">轮播横幅（必选）</div>
        <el-row :gutter="16">
          <el-col :span="16">
            <el-form-item label="横幅图片" required>
              <el-select
                v-model="placementForm.bannerAssetId"
                filterable
                placeholder="选择图片素材"
                style="width: 100%"
              >
                <el-option
                  v-for="a in imageAssets"
                  :key="a.assetId"
                  :label="assetLabel(a)"
                  :value="a.assetId"
                />
              </el-select>
              <div class="field-hint">{{ PLACEMENT_RULES.BANNER.hint }}</div>
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item>
              <template #label>
                轮播顺序
                <HelpTip content="数值小在前；相同值按活动编号。" aria-label="轮播顺序说明" />
              </template>
              <el-input-number
                v-model="placementForm.bannerSortOrder"
                :min="0"
                :max="9999"
                :step="10"
                controls-position="right"
                style="width: 100%"
              />
            </el-form-item>
          </el-col>
          <el-col :span="8">
            <el-form-item label="上传">
              <el-button :loading="uploading === 'BANNER'" @click="pickFile('BANNER')"
                >上传新图</el-button
              >
              <input
                ref="bannerFileInput"
                type="file"
                accept="image/jpeg,image/png,image/webp,image/gif"
                hidden
                @change="onFilePicked"
              />
            </el-form-item>
          </el-col>
          <el-col v-if="bannerPreview" :span="24">
            <el-image
              :src="bannerPreview"
              fit="contain"
              class="placement-preview"
              :preview-src-list="[bannerPreview]"
            />
          </el-col>
        </el-row>

        <div class="form-group-title">弹窗（开门前 / 关门后 二选一，可不配）</div>
        <el-row :gutter="16">
          <el-col :span="8">
            <el-form-item label="弹窗位置">
              <el-radio-group v-model="placementForm.popupPosition">
                <el-radio value="NONE">不弹窗</el-radio>
                <el-radio value="POPUP_BEFORE_OPEN">开门前</el-radio>
                <el-radio value="POPUP_AFTER_CLOSE">关门后</el-radio>
              </el-radio-group>
            </el-form-item>
          </el-col>
          <el-col v-if="placementForm.popupPosition !== 'NONE'" :span="10">
            <el-form-item label="弹窗图片" required>
              <el-select
                v-model="placementForm.popupAssetId"
                filterable
                placeholder="选择图片素材"
                style="width: 100%"
              >
                <el-option
                  v-for="a in imageAssets"
                  :key="a.assetId"
                  :label="assetLabel(a)"
                  :value="a.assetId"
                />
              </el-select>
            </el-form-item>
          </el-col>
          <el-col v-if="placementForm.popupPosition !== 'NONE'" :span="6">
            <el-form-item label="上传">
              <el-button :loading="uploading === 'POPUP'" @click="pickFile('POPUP')"
                >上传新图</el-button
              >
              <input
                ref="popupFileInput"
                type="file"
                accept="image/jpeg,image/png,image/webp,image/gif"
                hidden
                @change="onFilePicked"
              />
            </el-form-item>
          </el-col>
          <el-col v-if="placementForm.popupPosition !== 'NONE'" :span="24">
            <div class="field-hint placement-hint">{{ PLACEMENT_RULES.POPUP.hint }}</div>
          </el-col>
          <el-col v-if="popupPreview" :span="24">
            <el-image
              :src="popupPreview"
              fit="contain"
              class="placement-preview"
              :preview-src-list="[popupPreview]"
            />
          </el-col>
        </el-row>
      </el-form>
      <template #footer>
        <el-button @click="placementVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="placementSaving"
          :disabled="placementLoading"
          @click="savePlacements"
          >保存展示位</el-button
        >
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onActivated, onMounted, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { EditPen, Picture, SwitchButton } from '@element-plus/icons-vue';
import { ElMessage, ElMessageBox } from 'element-plus';
import { dictOptions, displayLabel } from '@aicabinet/shared-dict';
import { api, authFetch } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import {
  centsToYuanFixed,
  centsToYuanNumber,
  discountBpsToZhe,
  discountZheText,
  yuanText as yuan, // 预算/已用缺失显未统计，不假 ¥0.00
  yuanToCents,
  zheToDiscountBps
} from '@/utils/display';
import CrudTable, { type CrudCsvOptions, type CrudRowAction } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { errorMessage } from '@/utils/error-message';
import { runFundReviewBatch } from '@/utils/money-ui-contracts';
import type { OpenApiPromotionActivityDto } from '@aicabinet/shared-types';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import { validateAdAssetFile } from '@/utils/upload-validate';
import {
  PLACEMENT_RULES,
  checkImageSize,
  type PlacementPosition
} from '@/utils/promotion-placement';

type PromotionRow = OpenApiPromotionActivityDto & {
  /** CB-106：后端按字符串返回线长 ID，避免 19 位雪花 ID 在 JSON.parse 丢精度 */
  lineManagerIds?: string[];
  reduceCents?: number | null;
  discountBps?: number | null;
  fixedPriceCents?: number | null;
};

interface SkuOption {
  skuId: string;
  skuName?: string;
  priceCents?: number;
  status?: string;
}

interface MerchantOption {
  merchantId: string;
  merchantName?: string;
}

interface LineManagerOption {
  managerId: string;
  managerName?: string;
  orgName?: string;
  status?: string;
}

interface ImageAsset {
  assetId: number;
  title: string;
  assetType?: string;
  status?: string;
  previewUrl?: string;
  imageWidth?: number | null;
  imageHeight?: number | null;
}

interface PlacementDto {
  placementId: number;
  sortOrder?: number;
  activityId: number;
  position: string;
  assetId: number;
  imageWidth?: number | null;
  imageHeight?: number | null;
  previewUrl?: string;
}

const SKU_TYPES = new Set(['SKU_REDUCE', 'SKU_DISCOUNT', 'SKU_FIXED_PRICE']);

const route = useRoute();
const router = useRouter();
const saving = ref(false);
const keyword = ref('');
const statusFilter = ref('');
const showDialog = ref(false);
const editingId = ref<number | null>(null);
const deviceOptions = ref<{ deviceId: string; deviceName?: string }[]>([]);
const merchantOptions = ref<MerchantOption[]>([]);
const lineManagerOptions = ref<LineManagerOption[]>([]);
const skuOptions = ref<SkuOption[]>([]);

// 列表状态机统一交给 CrudTable：分页 / 排序 / 多选 / 竞态 / 空态 全部内建
const crud = useCrudTable<PromotionRow>({
  rowKey: (r) => r.activityId ?? 0,
  // 首查前需先应用路由查询参数（applyRouteQuery），故关闭 autoLoad 由 onMounted 显式首查
  autoLoad: false,
  fetchPage: (params) => {
    const q = new URLSearchParams({ page: String(params.page), size: String(params.size) });
    if (keyword.value.trim()) q.set('q', keyword.value.trim());
    if (statusFilter.value) q.set('status', statusFilter.value);
    return api.request<{ items: PromotionRow[]; total: number }>(
      AdminEndpoints.promotionsList(q),
      'GET'
    );
  }
  // 服务端分页且后端未提供 sortDir：禁用本地排序（只排当前页是假顺序），按服务端默认顺序展示
});

const activityTypeOptions = computed(() => {
  const options = dictOptions('promotion_type').filter((o) => SKU_TYPES.has(o.value));
  // 编辑历史券类活动时保留原类型，避免下拉显示裸码（v1 不新建这些类型）
  const current = form.value.activityType;
  if (current && !SKU_TYPES.has(current) && !options.some((o) => o.value === current)) {
    options.push({ value: current, label: displayLabel('promotion_type', current, current) });
  }
  return options;
});

const priceFieldLabel = computed(() =>
  form.value.activityType === 'SKU_REDUCE'
    ? '立减金额(元)'
    : form.value.activityType === 'SKU_DISCOUNT'
      ? '折扣(折)'
      : '一口价(元)'
);

const priceFieldHint = computed(() => {
  switch (form.value.activityType) {
    case 'SKU_REDUCE':
      return '在原价基础上直接减，减后最低 1 分';
    case 'SKU_DISCOUNT':
      return '如 8.5 表示 8.5 折（原价 15% 优惠）';
    case 'SKU_FIXED_PRICE':
      return '固定活动价，不低于 0.01 元；高于原价时不生效';
    default:
      return 'v1 仅对商品立减 / 商品折扣 / 一口价生效';
  }
});

const emptyForm = () => ({
  activityName: '',
  activityType: 'SKU_REDUCE',
  startTime: '' as string | Date,
  endTime: '' as string | Date,
  budgetYuan: 0,
  userLimit: 1,
  totalOrderLimit: 0,
  deviceScope: 'ALL',
  costBearer: 'MERCHANT',
  deviceIds: [] as string[],
  merchantIds: [] as string[],
  lineManagerIds: [] as string[],
  skuIds: [] as string[],
  reduceYuan: 1,
  discountZhe: 8.5,
  fixedPriceYuan: 0.01,
  description: ''
});
const form = ref(emptyForm());

const CSV_HEADERS = [
  '活动名称',
  '类型',
  '开始时间',
  '结束时间',
  '立减(元)',
  '折扣(折)',
  '一口价(元)',
  '参与商品ID(逗号分隔)',
  '预算(元)',
  '每人限购',
  '描述',
  '状态',
  // 范围/承担方/总单数必须随 CSV 往返：此前导入一律 ALL+商户承担+不限总单数，
  // 受限活动导出再导入被静默放宽到全平台
  '投放范围',
  '指定柜机ID',
  '指定商户ID',
  '指定线长ID',
  '成本承担方',
  '活动总单数'
];

const SCOPE_LABELS: Record<string, string> = {
  ALL: '全部柜机',
  SPECIFIC: '指定柜机',
  MERCHANT: '指定商户',
  LINE_MANAGER: '指定线长'
};

interface RuleConfigShape {
  deviceIds: string[];
  merchantIds: string[];
  lineManagerIds: string[];
  skuIds: string[];
  totalOrderLimit: number;
}

function parseRuleConfig(ruleConfig?: string | Record<string, unknown> | null): RuleConfigShape {
  const empty: RuleConfigShape = {
    deviceIds: [],
    merchantIds: [],
    lineManagerIds: [],
    skuIds: [],
    totalOrderLimit: 0
  };
  if (!ruleConfig) return empty;
  try {
    const obj =
      typeof ruleConfig === 'string'
        ? (JSON.parse(ruleConfig) as Record<string, unknown>)
        : ruleConfig;
    const list = (v: unknown): string[] =>
      Array.isArray(v) ? v.map(String).filter((x) => x.trim() !== '') : [];
    const idList = (v: unknown): string[] =>
      Array.isArray(v) ? v.map((x) => String(x).trim()).filter((id) => /^[1-9]\d*$/.test(id)) : [];
    const total = Number(obj.totalOrderLimit);
    return {
      deviceIds: list(obj.deviceIds),
      merchantIds: list(obj.merchantIds),
      lineManagerIds: idList(obj.lineManagerIds),
      skuIds: list(obj.skuIds),
      totalOrderLimit: Number.isFinite(total) && total > 0 ? total : 0
    };
  } catch {
    return empty;
  }
}

function formatTime(t: string) {
  // Instant(UTC) → 北京时间（此前截断慢 8 小时，且与编辑框 new Date() 回显不一致）
  return formatDateTimeMinute(t);
}

function isEnabled(status?: string) {
  return status === 'ACTIVE';
}

/** 定价引擎可执行类型：不吃预算（后端 PromotionService.normalizeBudgetForType 同口径） */
function isPricedType(row: { activityType?: string }) {
  return SKU_TYPES.has(String(row.activityType || ''));
}

/** 配置仍启用，但预算已占满：派生态（对齐投放侧「启用≠还能花」） */
function isBudgetExhausted(row: {
  status?: string;
  activityType?: string;
  budgetCents?: number;
  usedCents?: number;
}) {
  // 折扣类活动不吃预算 ⇒ 永远没有「预算已满」态（否则会展示「已满」却照常打折）
  if (isPricedType(row)) return false;
  if (!isEnabled(row.status)) return false;
  const budget = Number(row.budgetCents || 0);
  if (budget <= 0) return false;
  return Number(row.usedCents || 0) >= budget;
}
function statusLabel(status?: string) {
  if (status === 'DRAFT') return displayLabel('enable_status', 'DRAFT');
  if (status === 'STOPPED') return '已停用';
  if (status === 'ENDED') return '已结束';
  return displayLabel('enable_status', status, '暂无');
}

function deviceScopeLabel(row: { deviceScope?: string; ruleConfig?: string }) {
  if (!row.deviceScope || row.deviceScope === 'ALL') return '全部柜机';
  const rule = parseRuleConfig(row.ruleConfig);
  if (row.deviceScope === 'SPECIFIC') {
    return rule.deviceIds.length ? `${rule.deviceIds.length} 台定向` : '指定柜机';
  }
  if (row.deviceScope === 'MERCHANT') {
    return rule.merchantIds.length ? `${rule.merchantIds.length} 个商户` : '指定商户';
  }
  if (row.deviceScope === 'LINE_MANAGER') {
    return rule.lineManagerIds.length ? `${rule.lineManagerIds.length} 位线长` : '指定线长';
  }
  return row.deviceScope;
}

function skuCountLabel(row: PromotionRow) {
  if (!SKU_TYPES.has(String(row.activityType || ''))) return '—';
  const n = parseRuleConfig(row.ruleConfig).skuIds.length;
  return n ? `${n} 个` : '未选';
}

function priceLabel(row: PromotionRow) {
  switch (row.activityType) {
    case 'SKU_REDUCE':
      return row.reduceCents ? `立减 ${yuan(row.reduceCents)}` : '未配置';
    case 'SKU_DISCOUNT':
      return row.discountBps ? discountZheText(row.discountBps) : '未配置';
    case 'SKU_FIXED_PRICE':
      return row.fixedPriceCents ? `一口价 ${yuan(row.fixedPriceCents)}` : '未配置';
    default:
      return '—';
  }
}

function skuLabel(s: SkuOption) {
  const price = typeof s.priceCents === 'number' ? `（${yuan(s.priceCents)}）` : '';
  return `${s.skuName || s.skuId}${price}`;
}

async function loadDevices() {
  try {
    deviceOptions.value =
      (await api.request<{ deviceId: string; deviceName?: string }[]>(
        AdminEndpoints.devicesRef,
        'GET'
      )) || [];
  } catch (e) {
    deviceOptions.value = [];
    ElMessage.warning(errorMessage(e, '柜机选项加载失败'));
  }
}

async function loadMerchants() {
  try {
    const data = await api.request<{ items?: MerchantOption[] }>(
      AdminEndpoints.merchantsCatalog,
      'GET'
    );
    merchantOptions.value = data.items || [];
  } catch (e) {
    merchantOptions.value = [];
    ElMessage.warning(errorMessage(e, '商户选项加载失败'));
  }
}

function lineManagerLabel(m: LineManagerOption) {
  const org = m.orgName ? ` · ${m.orgName}` : '';
  const disabled = m.status && m.status !== 'ACTIVE' ? '（已停用）' : '';
  return `${m.managerName || `线长 ${m.managerId}`}${org}${disabled}`;
}

async function loadLineManagers() {
  try {
    lineManagerOptions.value =
      (await api.request<LineManagerOption[]>(
        AdminEndpoints.promotionLineManagerOptions(),
        'GET'
      )) || [];
  } catch (e) {
    lineManagerOptions.value = [];
    ElMessage.warning(errorMessage(e, '线长选项加载失败'));
  }
}

async function loadSkus() {
  try {
    // 2026-12-15 审查 P1-2：改走营销域专用只读端点（权限 ops:promotion:list）。
    // 原先取商品管理端点 skusCatalogPage（要 ops:sku:list）⇒ 只有营销权限的角色选不了品、
    // 建不了活动；改指争议/异常专用的 /api/v2/ops/skus 也不通（它要 ops:dispute|
    // ops:exception:handle）。该端点返回裸数组，且只回 skuId/skuName/priceCents/status。
    const data = await api.request<SkuOption[] | { items?: SkuOption[] }>(
      AdminEndpoints.promotionSkuOptions,
      'GET'
    );
    const list = Array.isArray(data) ? data : data.items || [];
    skuOptions.value = list.filter((s) => !s.status || s.status === 'ACTIVE');
  } catch (e) {
    skuOptions.value = [];
    ElMessage.warning(errorMessage(e, '商品选项加载失败'));
  }
}

function rowActions(row: PromotionRow): CrudRowAction[] {
  const acts: CrudRowAction[] = [];
  if (!isEnabled(row.status) && row.status !== 'ENDED') {
    acts.push({
      key: 'edit',
      label: '编辑',
      icon: EditPen,
      type: 'primary',
      perm: 'ops:promotion:edit'
    });
    acts.push({
      key: 'placements',
      label: '展示位',
      icon: Picture,
      type: 'primary',
      perm: 'ops:promotion:edit'
    });
  }
  if (row.status !== 'ENDED') {
    if (isEnabled(row.status)) {
      acts.push({
        key: 'toggle',
        label: displayLabel('enable_status', 'INACTIVE'),
        icon: SwitchButton,
        type: 'warning',
        perm: 'ops:promotion:stop'
      });
    } else {
      acts.push({
        key: 'toggle',
        label: displayLabel('enable_status', 'ACTIVE'),
        icon: SwitchButton,
        type: 'success',
        perm: 'ops:promotion:launch'
      });
    }
  }
  return acts;
}

function onAction({ key, row }: { key: string; row: PromotionRow }) {
  if (key === 'edit') openEdit(row);
  else if (key === 'placements') void openPlacements(row);
  else if (key === 'toggle') void onToggleStatus(row);
}

function openCreate() {
  editingId.value = null;
  form.value = emptyForm();
  void loadLineManagers();
  showDialog.value = true;
}

function openEdit(row: PromotionRow) {
  editingId.value = row.activityId ?? null;
  const rule = parseRuleConfig(row.ruleConfig);
  form.value = {
    activityName: row.activityName || '',
    activityType: row.activityType || 'SKU_REDUCE',
    startTime: row.startTime ? new Date(row.startTime) : '',
    endTime: row.endTime ? new Date(row.endTime) : '',
    budgetYuan: centsToYuanNumber(row.budgetCents),
    userLimit: row.userLimit ?? 1,
    totalOrderLimit: rule.totalOrderLimit,
    deviceScope:
      row.deviceScope === 'SPECIFIC' ||
      row.deviceScope === 'MERCHANT' ||
      row.deviceScope === 'LINE_MANAGER'
        ? row.deviceScope
        : 'ALL',
    costBearer:
      (row as { costBearer?: string }).costBearer === 'PLATFORM' ? 'PLATFORM' : 'MERCHANT',
    deviceIds: rule.deviceIds,
    merchantIds: rule.merchantIds,
    lineManagerIds: (row.lineManagerIds ?? rule.lineManagerIds).map(String),
    skuIds: rule.skuIds,
    reduceYuan: row.reduceCents ? centsToYuanNumber(row.reduceCents) : 0,
    discountZhe: row.discountBps ? discountBpsToZhe(row.discountBps) : 0,
    fixedPriceYuan: row.fixedPriceCents ? centsToYuanNumber(row.fixedPriceCents) : 0,
    description: row.description || ''
  };
  void loadLineManagers();
  showDialog.value = true;
}

async function onSubmit() {
  const f = form.value;
  if (!f.activityName?.trim()) return ElMessage.warning('请填写活动名称');
  if (!f.startTime || !f.endTime) return ElMessage.warning('请选择活动时间');
  const start = new Date(f.startTime);
  const end = new Date(f.endTime);
  if (Number.isNaN(start.getTime()) || Number.isNaN(end.getTime()))
    return ElMessage.warning('活动时间无效');
  if (end <= start) return ElMessage.warning('结束时间需晚于开始时间');
  if (!f.skuIds.length) return ElMessage.warning('请选择参与活动的商品');
  if (f.deviceScope === 'SPECIFIC' && !f.deviceIds.length) {
    return ElMessage.warning('指定柜机时请至少选择一台柜机');
  }
  if (f.deviceScope === 'MERCHANT' && !f.merchantIds.length) {
    return ElMessage.warning('指定商户时请至少选择一个商户');
  }
  if (f.deviceScope === 'LINE_MANAGER') {
    if (!SKU_TYPES.has(f.activityType)) {
      return ElMessage.warning('按线长投放仅支持商品立减/商品折扣/一口价活动');
    }
    if (!f.lineManagerIds.length) {
      return ElMessage.warning('指定线长时请至少选择一位线长');
    }
  }
  let reduceCents: number | null = null;
  let discountBps: number | null = null;
  let fixedPriceCents: number | null = null;
  if (f.activityType === 'SKU_REDUCE') {
    // 2026-12-15 审查 P3：删掉本地 toCents（与单源 yuanToCents 双口径，
    // 对超大输入会静默给出一个「看起来正常」的错值）。非法输入落 0 ⇒ 走下面的告警。
    reduceCents = yuanToCents(f.reduceYuan) ?? 0;
    if (reduceCents < 1) return ElMessage.warning('立减金额需大于 0');
  } else if (f.activityType === 'SKU_DISCOUNT') {
    discountBps = zheToDiscountBps(f.discountZhe);
    if (discountBps <= 0 || discountBps >= 10000) return ElMessage.warning('折扣需在 0-10 折之间');
  } else if (f.activityType === 'SKU_FIXED_PRICE') {
    fixedPriceCents = yuanToCents(f.fixedPriceYuan) ?? 0;
    if (fixedPriceCents < 1) return ElMessage.warning('一口价需大于 0（不允许 0 元购）');
  }
  const body = {
    activityName: f.activityName.trim(),
    activityType: f.activityType,
    startTime: start.toISOString(),
    endTime: end.toISOString(),
    // 折扣类活动不吃预算（后端按 0 收敛，前端同口径，避免编辑老活动把脏值带回）
    budgetCents: SKU_TYPES.has(f.activityType) ? 0 : (yuanToCents(f.budgetYuan) ?? 0),
    userLimit: f.userLimit,
    deviceScope: f.deviceScope,
    costBearer: f.costBearer,
    ruleConfig: JSON.stringify({
      deviceIds: f.deviceScope === 'SPECIFIC' ? f.deviceIds : [],
      merchantIds: f.deviceScope === 'MERCHANT' ? f.merchantIds : [],
      lineManagerIds: f.deviceScope === 'LINE_MANAGER' ? f.lineManagerIds : [],
      skuIds: f.skuIds,
      totalOrderLimit: f.totalOrderLimit || 0
    }),
    description: f.description,
    reduceCents,
    discountBps,
    fixedPriceCents
  };
  saving.value = true;
  try {
    if (editingId.value) {
      await api.request(AdminEndpoints.promotion(editingId.value), 'PUT', body);
      ElMessage.success('已更新');
      showDialog.value = false;
    } else {
      const created = await api.request<PromotionRow>(AdminEndpoints.promotions, 'POST', body);
      showDialog.value = false;
      if (created?.activityId) {
        try {
          await openPlacements(created);
          ElMessage.success('创建成功，请继续配置展示位');
        } catch (e) {
          // 活动已创建：不得报「保存失败」诱导重试重复建活动
          ElMessage.warning(
            `活动已创建（编号 ${created.activityId}），但打开展示位失败：${errorMessage(e, '请从列表重新打开展示位')}`
          );
        }
      } else {
        ElMessage.warning('创建响应缺少活动编号，请到列表核对');
      }
    }
    await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '保存失败'));
  } finally {
    saving.value = false;
  }
}

async function onToggleStatus(row: PromotionRow) {
  const enable = !isEnabled(row.status);
  const action = displayLabel('enable_status', enable ? 'ACTIVE' : 'INACTIVE');
  try {
    await ElMessageBox.confirm(`确认${action}活动「${row.activityName}」？`, '活动状态', {
      type: 'warning'
    });
    if (enable) {
      await api.request(AdminEndpoints.promotionLaunch(row.activityId ?? 0), 'POST');
    } else {
      await api.request(AdminEndpoints.promotionStop(row.activityId ?? 0), 'POST');
    }
    ElMessage.success(`已${action}`);
    await crud.load();
  } catch (e: unknown) {
    if (e !== 'cancel' && e !== 'close') {
      ElMessage.error(e instanceof Error ? e.message : `${action}失败`);
    }
  }
}

async function batchDisable() {
  const targets = crud.items.filter(
    (r) => r.activityId != null && crud.selectedKeys.includes(r.activityId) && isEnabled(r.status)
  );
  if (!targets.length) return ElMessage.warning('请勾选已启用的活动');
  try {
    await ElMessageBox.confirm(`确认停用选中的 ${targets.length} 个活动？`, '批量停用');
  } catch {
    return;
  }
  // 审查一致性：串行逐条隔离，单条失败不中断整批，并汇总成功/失败数。
  const { ok, failures } = await runFundReviewBatch(
    targets,
    (r) => String(r.activityName ?? r.activityId),
    (r) => api.request(AdminEndpoints.promotionStop(r.activityId ?? 0), 'POST')
  );
  if (failures.length) {
    ElMessage.warning(
      `已停用 ${ok} 个；${failures.length} 个失败（${failures.slice(0, 3).join('；')}${
        failures.length > 3 ? ' 等' : ''
      }）`
    );
  } else {
    ElMessage.success(`已停用 ${targets.length} 个活动`);
  }
  await crud.load();
}

// ── 展示位（CB-082）─────────────────────────────────────────────
const placementVisible = ref(false);
const placementActivityId = ref<number | null>(null);
const placementActivityName = ref('');
const placementSaving = ref(false);
const placementLoading = ref(false);
const imageAssets = ref<ImageAsset[]>([]);
const placementForm = ref<{
  bannerAssetId: number | null;
  bannerSortOrder: number;
  popupPosition: 'NONE' | 'POPUP_BEFORE_OPEN' | 'POPUP_AFTER_CLOSE';
  popupAssetId: number | null;
}>({ bannerAssetId: null, bannerSortOrder: 0, popupPosition: 'NONE', popupAssetId: null });
const uploading = ref<'BANNER' | 'POPUP' | ''>('');
const uploadTarget = ref<'BANNER' | 'POPUP'>('BANNER');
const bannerFileInput = ref<HTMLInputElement | null>(null);
const popupFileInput = ref<HTMLInputElement | null>(null);

function assetById(id: number | null | undefined): ImageAsset | undefined {
  return id ? imageAssets.value.find((a) => a.assetId === id) : undefined;
}

const bannerPreview = computed(() => assetById(placementForm.value.bannerAssetId)?.previewUrl);
const popupPreview = computed(() => assetById(placementForm.value.popupAssetId)?.previewUrl);

function assetLabel(a: ImageAsset) {
  const size = a.imageWidth && a.imageHeight ? ` · ${a.imageWidth}×${a.imageHeight}` : '';
  return `${a.title}${size}`;
}

async function loadImageAssets() {
  try {
    const q = new URLSearchParams({ page: '0', size: '500' });
    const data = await api.request<{ items?: ImageAsset[] }>(AdminEndpoints.adAssetsList(q), 'GET');
    imageAssets.value = (data.items || []).filter(
      (a) => a.assetType === 'IMAGE' && a.status === 'ACTIVE'
    );
  } catch (e) {
    imageAssets.value = [];
    ElMessage.warning(errorMessage(e, '图片素材加载失败'));
  }
}

async function openPlacements(row: PromotionRow) {
  if (!row.activityId) return;
  const inlineRow = { activityId: row.activityId, activityName: row.activityName || '' };
  placementActivityId.value = inlineRow.activityId;
  placementActivityName.value = inlineRow.activityName || `活动 ${row.activityId}`;
  placementForm.value = {
    bannerAssetId: null,
    bannerSortOrder: 0,
    popupPosition: 'NONE',
    popupAssetId: null
  };
  placementVisible.value = true;
  placementLoading.value = true;
  await loadImageAssets();
  try {
    const items = await api.request<PlacementDto[]>(
      AdminEndpoints.promotionPlacements(inlineRow.activityId),
      'GET'
    );
    for (const p of items || []) {
      if (p.position === 'BANNER') {
        placementForm.value.bannerAssetId = p.assetId;
        placementForm.value.bannerSortOrder = p.sortOrder ?? 0;
      } else if (p.position === 'POPUP_BEFORE_OPEN' || p.position === 'POPUP_AFTER_CLOSE') {
        placementForm.value.popupPosition = p.position;
        placementForm.value.popupAssetId = p.assetId;
      }
    }
  } catch (e) {
    ElMessage.error(errorMessage(e, '加载展示位失败'));
  } finally {
    placementLoading.value = false;
  }
}

function pickFile(target: 'BANNER' | 'POPUP') {
  uploadTarget.value = target;
  (target === 'BANNER' ? bannerFileInput : popupFileInput).value?.click();
}

async function onFilePicked(event: Event) {
  const input = event.target as HTMLInputElement;
  const file = input.files?.[0];
  if (!file) return;
  const check = validateAdAssetFile(file, 'IMAGE');
  if (!check.ok) {
    ElMessage.warning(check.message);
    input.value = '';
    return;
  }
  uploading.value = uploadTarget.value;
  try {
    const base =
      (import.meta.env.VITE_API_BASE || '').replace(/\/$/, '') || globalThis.location.origin;
    const fd = new FormData();
    fd.append('file', file);
    fd.append('title', file.name.replace(/\.[^.]+$/, ''));
    fd.append('assetType', 'IMAGE');
    const res = await authFetch(`${base}${AdminEndpoints.adAssets}`, { method: 'POST', body: fd });
    const json = await res.json().catch(() => ({}));
    if (!res.ok || json.code !== 0) {
      throw new Error(json.message || `上传失败 (${res.status})`);
    }
    const asset = json.data as ImageAsset;
    await loadImageAssets();
    if (uploadTarget.value === 'BANNER') placementForm.value.bannerAssetId = asset.assetId;
    else placementForm.value.popupAssetId = asset.assetId;
    ElMessage.success('上传成功');
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '上传失败');
  } finally {
    uploading.value = '';
    input.value = '';
  }
}

function assertSize(position: PlacementPosition, assetId: number | null) {
  const asset = assetById(assetId);
  if (!asset) return '请选择图片';
  return checkImageSize(position, asset.imageWidth, asset.imageHeight);
}

async function savePlacements() {
  if (!placementActivityId.value || placementLoading.value) return;
  const f = placementForm.value;
  if (!f.bannerAssetId) return ElMessage.warning('请选择轮播横幅图片');
  const bannerErr = assertSize('BANNER', f.bannerAssetId);
  if (bannerErr) return ElMessage.warning(`轮播横幅：${bannerErr}`);
  const items: { position: string; assetId: number; sortOrder: number }[] = [
    { position: 'BANNER', assetId: f.bannerAssetId, sortOrder: f.bannerSortOrder ?? 0 }
  ];
  if (f.popupPosition !== 'NONE') {
    if (!f.popupAssetId) return ElMessage.warning('请选择弹窗图片');
    const popupErr = assertSize(f.popupPosition, f.popupAssetId);
    if (popupErr) return ElMessage.warning(`弹窗：${popupErr}`);
    items.push({ position: f.popupPosition, assetId: f.popupAssetId, sortOrder: 0 });
  }
  placementSaving.value = true;
  try {
    await api.request(AdminEndpoints.promotionPlacements(placementActivityId.value), 'PUT', items);
    ElMessage.success('展示位已保存');
    placementVisible.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(errorMessage(e, '保存展示位失败'));
  } finally {
    placementSaving.value = false;
  }
}

// ── CSV ────────────────────────────────────────────────────────
const csvOptions: CrudCsvOptions = {
  filePrefix: '营销活动',
  exportPerm: 'ops:promotion:export',
  importPerm: 'ops:promotion:import',
  headers: CSV_HEADERS,
  toRows: (rows) =>
    rows.map((row: PromotionRow) => {
      const rule = parseRuleConfig(row.ruleConfig);
      const scope = row.deviceScope || 'ALL';
      return [
        row.activityName || '',
        displayLabel('promotion_type', row.activityType, '未知类型'),
        formatTime(row.startTime || ''),
        formatTime(row.endTime || ''),
        row.reduceCents ? centsToYuanFixed(row.reduceCents) : '',
        row.discountBps ? discountBpsToZhe(row.discountBps).toFixed(1) : '',
        row.fixedPriceCents ? centsToYuanFixed(row.fixedPriceCents) : '',
        rule.skuIds.join(','),
        // 定价类活动不吃预算，导出空串；非定价 0=不限同样导空串，导入空=不限
        isPricedType(row) || !row.budgetCents ? '' : centsToYuanFixed(row.budgetCents),
        row.userLimit ?? '',
        row.description || '',
        statusLabel(row.status),
        SCOPE_LABELS[scope] ?? scope,
        rule.deviceIds.join(';'),
        rule.merchantIds.join(';'),
        (row.lineManagerIds ?? rule.lineManagerIds).join(';'),
        (row as { costBearer?: string }).costBearer === 'PLATFORM'
          ? '平台承担'
          : (row as { costBearer?: string }).costBearer === 'MERCHANT'
            ? '商户承担'
            : (row as { costBearer?: string }).costBearer || '',
        rule.totalOrderLimit || 0
      ];
    }),
  templateSample: [
    '示例商品立减',
    displayLabel('promotion_type', 'SKU_REDUCE'),
    '2026-07-16 00:00',
    '2026-08-16 23:59',
    '1.00',
    '',
    '',
    'SKU-0001,SKU-0002',
    '',
    '1',
    '示例描述',
    displayLabel('enable_status', 'DRAFT'),
    '全部柜机',
    '',
    '',
    '',
    '商户承担',
    '0'
  ],
  onImportRows: async (rows) => {
    // 先全量严格校验再提交：任一行非法整批不导入，避免半批成功后整表重导重复建活动；
    // 空类型/非法限购/未知状态/无关价格列一律拒绝，不再静默套默认值。
    type Payload = { lineNo: number; name: string; body: Record<string, unknown> };
    const payloads: Payload[] = [];
    const rejected: string[] = [];
    const cell = (row: Record<string, string>, ...keys: string[]) => {
      for (const k of keys) if (row[k] != null) return String(row[k]).trim();
      return '';
    };
    const hasCol = (row: Record<string, string>, ...keys: string[]) => keys.some((k) => k in row);
    const splitIds = (raw: string) => [
      ...new Set(
        raw
          .split(/[,，;；\s]+/)
          .map((x) => x.trim())
          .filter(Boolean)
      )
    ];
    const parseIntStrict = (raw: string, min: number, max: number): number | null => {
      if (!/^\d+$/.test(raw)) return null;
      const n = Number(raw);
      return Number.isSafeInteger(n) && n >= min && n <= max ? n : null;
    };

    rows.forEach((row, idx) => {
      const lineNo = idx + 2;
      const name = cell(row, '活动名称', 'activityName');
      const fail = (reason: string) =>
        rejected.push(`第${lineNo}行${name ? `「${name}」` : ''}：${reason}`);
      if (!name) {
        if (Object.values(row).some((v) => String(v ?? '').trim())) fail('活动名称不能为空');
        return;
      }
      if (name.length > 80) return fail('活动名称不能超过 80 字');
      const description = cell(row, '描述', 'description');
      if (description.length > 500) return fail('描述不能超过 500 字');
      const typeRaw = cell(row, '类型', 'activityType');
      const type = normalizeImportType(typeRaw);
      if (!typeRaw || !SKU_TYPES.has(type)) {
        return fail(`类型无效「${typeRaw || '空'}」：仅支持商品立减 / 商品折扣 / 一口价`);
      }
      const start = parseImportTime(cell(row, '开始时间', 'startTime'));
      const end = parseImportTime(cell(row, '结束时间', 'endTime'));
      if (!start || !end || end <= start)
        return fail('时间无效（须为 yyyy-MM-dd HH:mm 且结束晚于开始）');
      const skuIds = splitIds(cell(row, '参与商品ID(逗号分隔)', 'skuIds'));
      if (!skuIds.length) return fail('缺少参与商品ID');
      if (skuIds.length > 1000) return fail('参与商品最多 1000 个');

      const reduceRaw = cell(row, '立减(元)');
      const zheRaw = cell(row, '折扣(折)');
      const fixedRaw = cell(row, '一口价(元)');
      let reduceCents: number | null = null;
      let discountBps: number | null = null;
      let fixedPriceCents: number | null = null;
      if (type === 'SKU_REDUCE') {
        if (zheRaw || fixedRaw) return fail('立减活动折扣/一口价列须为空');
        reduceCents = yuanToCents(reduceRaw) ?? null;
        if (!reduceCents || reduceCents < 1) return fail(`立减(元)非法「${reduceRaw || '空'}」`);
      } else if (type === 'SKU_DISCOUNT') {
        if (reduceRaw || fixedRaw) return fail('折扣活动立减/一口价列须为空');
        if (!/^\d+(\.\d)?$/.test(zheRaw))
          return fail(`折扣(折)非法「${zheRaw || '空'}」（须为一位小数）`);
        discountBps = zheToDiscountBps(Number(zheRaw));
        if (!discountBps || discountBps <= 0 || discountBps >= 10000) {
          return fail('折扣无效，需在 0-10 折之间');
        }
      } else {
        if (reduceRaw || zheRaw) return fail('一口价活动立减/折扣列须为空');
        fixedPriceCents = yuanToCents(fixedRaw) ?? null;
        if (!fixedPriceCents || fixedPriceCents < 1)
          return fail(`一口价(元)非法「${fixedRaw || '空'}」`);
      }

      const budgetRaw = cell(row, '预算(元)', 'budgetYuan');
      if (budgetRaw && budgetRaw !== '0' && budgetRaw !== '0.00') {
        return fail('商品定价活动不吃预算，预算列须为空或 0');
      }
      const userLimit = parseIntStrict(cell(row, '每人限购', 'userLimit'), 0, 100000);
      if (userLimit == null) return fail('每人限购须为 0~100000 整数（0=不限）');
      const totalRaw = cell(row, '活动总单数', 'totalOrderLimit');
      const totalOrderLimit = hasCol(row, '活动总单数', 'totalOrderLimit')
        ? parseIntStrict(totalRaw, 0, 10000000)
        : 0;
      if (totalOrderLimit == null) return fail('活动总单数须为非负整数（0=不限）');

      const statusRaw = cell(row, '状态', 'status');
      if (
        ['ACTIVE', displayLabel('enable_status', 'ACTIVE')].includes(statusRaw.toUpperCase()) ||
        statusRaw === displayLabel('enable_status', 'ACTIVE')
      ) {
        return fail('导入不支持直接启用（启用需先配置轮播横幅）：请以草稿导入，配好展示位后再启用');
      }
      if (
        ![
          '',
          'DRAFT',
          displayLabel('enable_status', 'DRAFT'),
          'INACTIVE',
          displayLabel('enable_status', 'INACTIVE'),
          'STOPPED',
          '已停用'
        ].includes(statusRaw.toUpperCase()) &&
        statusRaw !== displayLabel('enable_status', 'INACTIVE')
      ) {
        return fail(`状态无法识别「${statusRaw}」`);
      }

      const scopeRaw = cell(row, '投放范围', 'deviceScope');
      const scopeByLabel: Record<string, string> = {
        全部柜机: 'ALL',
        全平台通用: 'ALL',
        ALL: 'ALL',
        指定柜机: 'SPECIFIC',
        SPECIFIC: 'SPECIFIC',
        指定商户: 'MERCHANT',
        MERCHANT: 'MERCHANT',
        指定线长: 'LINE_MANAGER',
        LINE_MANAGER: 'LINE_MANAGER'
      };
      const deviceScope = hasCol(row, '投放范围', 'deviceScope')
        ? (scopeByLabel[scopeRaw] ?? scopeByLabel[scopeRaw.toUpperCase()])
        : 'ALL';
      if (!deviceScope) return fail(`投放范围无法识别「${scopeRaw || '空'}」`);
      const deviceIds = splitIds(cell(row, '指定柜机ID', 'deviceIds'));
      const merchantIds = splitIds(cell(row, '指定商户ID', 'merchantIds'));
      const lineManagerIds = splitIds(cell(row, '指定线长ID', 'lineManagerIds'));
      if (deviceScope === 'SPECIFIC' && !deviceIds.length) return fail('指定柜机须填指定柜机ID');
      if (deviceScope === 'MERCHANT' && !merchantIds.length) return fail('指定商户须填指定商户ID');
      if (
        deviceScope === 'LINE_MANAGER' &&
        (!lineManagerIds.length || lineManagerIds.some((id) => !/^[1-9]\d*$/.test(id)))
      ) {
        return fail('指定线长须填有效的指定线长ID');
      }
      if (
        deviceScope === 'ALL' &&
        (deviceIds.length || merchantIds.length || lineManagerIds.length)
      ) {
        return fail('全部柜机范围不应填指定柜机/商户/线长ID');
      }
      if (deviceScope === 'SPECIFIC' && (merchantIds.length || lineManagerIds.length)) {
        return fail('指定柜机范围不应填商户/线长ID');
      }
      if (deviceScope === 'MERCHANT' && (deviceIds.length || lineManagerIds.length)) {
        return fail('指定商户范围不应填柜机/线长ID');
      }
      if (deviceScope === 'LINE_MANAGER' && (deviceIds.length || merchantIds.length)) {
        return fail('指定线长范围不应填柜机/商户ID');
      }

      const bearerRaw = cell(row, '成本承担方', 'costBearer');
      let costBearer: string;
      if (!hasCol(row, '成本承担方', 'costBearer')) costBearer = 'MERCHANT';
      else if (bearerRaw === '平台承担' || bearerRaw.toUpperCase() === 'PLATFORM')
        costBearer = 'PLATFORM';
      else if (bearerRaw === '商户承担' || bearerRaw.toUpperCase() === 'MERCHANT')
        costBearer = 'MERCHANT';
      else return fail(`成本承担方无法识别「${bearerRaw || '空'}」`);

      payloads.push({
        lineNo,
        name,
        body: {
          activityName: name,
          activityType: type,
          startTime: start.toISOString(),
          endTime: end.toISOString(),
          budgetCents: 0,
          userLimit,
          deviceScope,
          costBearer,
          ruleConfig: JSON.stringify({
            deviceIds: deviceScope === 'SPECIFIC' ? deviceIds : [],
            merchantIds: deviceScope === 'MERCHANT' ? merchantIds : [],
            lineManagerIds: deviceScope === 'LINE_MANAGER' ? lineManagerIds : [],
            skuIds,
            totalOrderLimit
          }),
          description,
          reduceCents,
          discountBps,
          fixedPriceCents
        }
      });
    });

    if (rejected.length) {
      throw new Error(
        `导入已取消（未导入任何行），共 ${rejected.length} 行校验失败：` +
          `${rejected.slice(0, 10).join('；')}${rejected.length > 10 ? ' 等' : ''}。修正后重新导入整表即可。`
      );
    }
    if (!payloads.length) return 0;

    let ok = 0;
    const failures: string[] = [];
    for (const item of payloads) {
      try {
        const created = await api.request<PromotionRow>(
          AdminEndpoints.promotions,
          'POST',
          item.body
        );
        if (!created?.activityId) {
          failures.push(`第${item.lineNo}行「${item.name}」创建响应缺少活动编号，请到列表核对`);
          continue;
        }
        ok++;
      } catch (e) {
        failures.push(`第${item.lineNo}行「${item.name}」：${errorMessage(e, '导入失败')}`);
      }
    }
    await crud.load();
    if (failures.length) {
      throw new Error(
        `已导入 ${ok}/${payloads.length} 条（均为草稿）；失败 ${failures.length} 条：` +
          `${failures.slice(0, 10).join('；')}${failures.length > 10 ? ' 等' : ''}。` +
          '请只修正并导入失败行，切勿整表重导（已导入行会重复建活动）。'
      );
    }
    return ok;
  }
};

function normalizeImportType(raw: string | undefined) {
  const value = (raw || '').trim();
  if (!value) return '';
  if (SKU_TYPES.has(value)) return value;
  const byLabel = dictOptions('promotion_type').find((o) => o.label === value || o.value === value);
  return byLabel?.value || value;
}

/** 严格解析 yyyy-MM-dd HH:mm[:ss]（本地时区），拒绝 2026-02-30 这类被 Date 静默进位的日期。 */
function parseImportTime(raw: string): Date | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})[ T](\d{2}):(\d{2})(?::(\d{2}))?$/.exec((raw || '').trim());
  if (!m) return null;
  const [, y, mo, d, h, mi, sec] = m;
  const date = new Date(
    Number(y),
    Number(mo) - 1,
    Number(d),
    Number(h),
    Number(mi),
    Number(sec || 0)
  );
  if (
    date.getFullYear() !== Number(y) ||
    date.getMonth() !== Number(mo) - 1 ||
    date.getDate() !== Number(d) ||
    date.getHours() !== Number(h) ||
    date.getMinutes() !== Number(mi)
  ) {
    return null;
  }
  return date;
}

function syncRouteQuery() {
  const query: Record<string, string> = {};
  if (keyword.value.trim()) query.keyword = keyword.value.trim();
  if (statusFilter.value) query.status = statusFilter.value;
  router.replace({ query });
}

function search() {
  syncRouteQuery();
  void crud.search();
}

function resetFilters() {
  keyword.value = '';
  statusFilter.value = '';
  syncRouteQuery();
  void crud.search();
}

function applyRouteQuery() {
  let changed = false;
  const qKeyword = typeof route.query.keyword === 'string' ? route.query.keyword : '';
  if (qKeyword !== keyword.value) {
    keyword.value = qKeyword;
    changed = true;
  }
  const rawStatus = typeof route.query.status === 'string' ? route.query.status : '';
  const qStatus = ['DRAFT', 'ACTIVE', 'STOPPED', 'ENDED', 'INACTIVE'].includes(
    rawStatus.toUpperCase()
  )
    ? rawStatus.toUpperCase()
    : '';
  if (qStatus !== statusFilter.value) {
    statusFilter.value = qStatus;
    changed = true;
  }
  return changed;
}

async function reloadFromRouteQuery() {
  if (!applyRouteQuery()) return;
  await crud.search();
}

watch(
  () => [route.query.keyword, route.query.status] as const,
  () => {
    void reloadFromRouteQuery();
  }
);

// 首查前需先应用路由查询参数，故保留显式首查（crud 已配 autoLoad: false）
onMounted(() => {
  applyRouteQuery();
  void loadDevices();
  void loadMerchants();
  void loadSkus();
  void crud.load();
});
// 首次 activated 紧随 onMounted（选项已拉过），跳过防双请求
let activatedOnce = false;
onActivated(() => {
  if (!activatedOnce) {
    activatedOnce = true;
    return;
  }
  void reloadFromRouteQuery();
  // keep-alive 缓存页恢复时重拉选项：别处新建的柜机/商户/商品切回本页可立即选到
  void loadDevices();
  void loadMerchants();
  void loadSkus();
});
</script>

<style scoped>
.page-card-head {
  display: flex;
  justify-content: space-between;
  align-items: flex-start;
  gap: var(--space-3);
  flex-wrap: wrap;
}
.page-card-head__meta {
  min-width: 0;
}
.page-card-head__title {
  display: flex;
  flex-direction: column;
  gap: var(--space-1);
}
.title {
  font-weight: 600;
  font-size: var(--admin-font-size-title);
}
.hint {
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
  line-height: 1.4;
}
.page-card-head__actions {
  display: flex;
  gap: var(--space-2);
  flex-wrap: wrap;
}
.muted {
  color: var(--layout-muted);
  font-size: var(--admin-font-size-table);
}
.budget-remain {
  display: inline-flex;
  flex-direction: column;
  align-items: center;
  gap: var(--space-1);
  line-height: 1.2;
}
.budget-full-tag {
  margin: 0;
}
.field-hint {
  font-size: var(--admin-font-size-sm);
  color: var(--el-text-color-secondary);
  line-height: 1.5;
  margin-top: var(--space-1);
}
.form-group-title {
  margin: var(--space-2) 0 var(--space-3);
  padding-top: var(--space-2);
  border-top: 1px solid var(--el-border-color-lighter);
  font-weight: 600;
  color: var(--el-text-color-secondary);
  font-size: var(--admin-font-size-sm);
}
.form-group-title:first-child {
  margin-top: 0;
  padding-top: 0;
  border-top: none;
}
.placement-preview {
  width: 240px;
  height: 150px;
  margin-bottom: var(--space-3);
  border: 1px solid var(--el-border-color-lighter);
  border-radius: 4px;
}
.placement-preview :deep(img) {
  width: 100%;
  height: 100%;
  object-fit: contain;
}
.scope-field {
  width: 100%;
}
.placement-hint {
  margin: -var(--space-1) 0 var(--space-2);
}
:global(.promo-dialog .el-dialog__body) {
  overflow: visible;
}
</style>
