<template>
  <!-- 🔴 标准页壳 page-card：统一外层。本页此前用自带样式的 div.page（非全站规范壳，
       标题/表格样式都接不上 `.page-card` 体系），与其余 50+ 页拉齐。 -->
  <el-card class="page-card report-page" shadow="never" data-testid="monthly-close-sheets-page">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >月结单台账（审批锁账 + 差异处置）<HelpTip
                content="两步法：生成未审批（差异金额化）→ 审批锁单 → 逐行处置（进索赔台账 / 标记正常损耗）。金额 = 差异件数 × 目录采购成本。上方「仓库」既筛本列表也是生成目标，清空＝看全部仓库。"
                aria-label="月结单台账说明"
            /></span>
            <span class="hint">盘亏不生成应付；未配置成本的 SKU 行金额留空</span>
          </div>
        </div>
      </div>
    </template>

    <!-- 筛选 + 生成：并入全站标准 filter-bar（原为页中嵌套 el-card.block，与其余页面壳不一致）。
         🔴 「仓库」既是列表筛选也是生成目标：后端 /close-sheets 支持 warehouseId 过滤，
         状态走后端 status 真筛选（工作台月结草稿下钻同口径）；月份仍只作生成入参。 -->
    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="仓库" class="filter-item-grow">
        <el-select
          v-model="warehouseId"
          placeholder="全部仓库"
          clearable
          filterable
          :loading="warehousesLoading"
          data-testid="mcs-warehouse-select"
          @change="search"
        >
          <el-option
            v-for="w in warehouses"
            :key="w.warehouseId"
            :label="w.warehouseName"
            :value="w.warehouseId"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          placeholder="单号 / 仓库编号 / 月份 / 审批人"
          clearable
          data-testid="mcs-keyword-filter"
          @keyup.enter="search"
          @clear="onKeywordClear"
        />
      </el-form-item>
      <el-form-item label="状态" class="filter-item-sm">
        <el-select
          v-model="statusFilter"
          clearable
          placeholder="全部"
          data-testid="mcs-status-filter"
          @change="search"
        >
          <el-option label="未审批（草稿）" value="DRAFT" />
          <el-option label="已审批" value="APPROVED" />
          <el-option label="已作废" value="VOIDED" />
        </el-select>
      </el-form-item>
      <el-form-item label="生成月份" class="filter-item-sm">
        <el-date-picker
          v-model="genMonthDate"
          type="month"
          placeholder="月结月份"
          value-format="YYYY-MM"
          data-testid="mcs-month-picker"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" data-testid="mcs-search-btn" @click="search">查询</el-button>
        <el-button data-testid="mcs-reset-btn" @click="resetFilter">重置</el-button>
        <el-button
          v-hasPermi="['ops:warehouse:edit']"
          type="success"
          :loading="generating"
          data-testid="mcs-generate-btn"
          @click="generate"
        >
          生成 / 重新生成未审批
        </el-button>
      </el-form-item>
    </el-form>

    <!-- 台账列表：CrudTable 统一分页 / 空态 / 操作列（原为裸 el-table + 写死 page=0&size=50） -->
    <CrudTable
      :table="crud"
      row-key="closeId"
      :actions="rowActions"
      :action-width="110"
      actions-test-id="mcs"
      :empty-text="
        keyword.trim()
          ? `没有匹配「${keyword.trim()}」的月结单`
          : '还没有月结单：先在上方选仓库与生成月份，点「生成 / 重新生成未审批」'
      "
      data-testid="mcs-sheet-table"
      @action="onRowAction"
    >
      <el-table-column
        prop="closeId"
        label="单号"
        width="80"
        class-name="col-text"
        label-class-name="col-text"
      />
      <el-table-column
        prop="warehouseName"
        label="仓库"
        min-width="120"
        class-name="col-text"
        label-class-name="col-text"
      />
      <el-table-column
        prop="yearMonth"
        label="月份"
        width="90"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      />
      <el-table-column
        prop="status"
        label="状态"
        width="90"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">
          <el-tag
            :type="
              row.status === 'APPROVED' ? 'success' : row.status === 'VOIDED' ? 'danger' : 'info'
            "
            size="small"
          >
            {{ displayLabel('close_sheet_status', row.status) }}
          </el-tag>
        </template>
      </el-table-column>
      <el-table-column
        class-name="col-money"
        label-class-name="col-money"
        label="盘亏（件 / 元）"
        width="150"
      >
        <template #default="{ row }">
          {{ row.lossQty ?? '未统计' }} /
          {{
            row.lossQty > 0 && !(row.lossAmountCents > 0)
              ? '未配成本'
              : yuanText(row.lossAmountCents)
          }}
        </template>
      </el-table-column>
      <el-table-column
        class-name="col-money"
        label-class-name="col-money"
        label="盘盈（件 / 元）"
        width="150"
      >
        <template #default="{ row }">
          {{ row.surplusQty ?? '未统计' }} /
          {{
            row.surplusQty > 0 && !(row.surplusAmountCents > 0)
              ? '未配成本'
              : yuanText(row.surplusAmountCents)
          }}
        </template>
      </el-table-column>
      <el-table-column
        prop="approvedByName"
        label="审批人"
        width="100"
        class-name="col-text"
        label-class-name="col-text"
      >
        <template #default="{ row }">{{ textOrNone(row.approvedByName) }}</template>
      </el-table-column>
    </CrudTable>

    <!-- 详情 -->
    <el-drawer v-model="detailOpen" size="72%" :title="detailTitle">
      <template #default>
        <el-descriptions
          v-if="detail"
          :column="3"
          border
          size="small"
          data-testid="mcs-detail-head"
        >
          <el-descriptions-item label="仓库">{{ detail.warehouseName }}</el-descriptions-item>
          <el-descriptions-item label="月份">{{ detail.yearMonth }}</el-descriptions-item>
          <el-descriptions-item label="状态">
            {{ closeStatusText(detail.status) }}
          </el-descriptions-item>
          <el-descriptions-item label="期初来源">
            <el-tag
              :type="detail.openingSource === 'PERIOD_CLOSE' ? 'success' : 'warning'"
              size="small"
            >
              {{ displayLabel('close_sheet_opening_source', detail.openingSource) }}
            </el-tag>
          </el-descriptions-item>
          <el-descriptions-item label="审批人">{{
            textOrNone(detail.approvedByName)
          }}</el-descriptions-item>
          <el-descriptions-item label="行数">{{ detail.lineCount }}</el-descriptions-item>
          <el-descriptions-item label="生成时间">{{
            formatDateTime(detail.createdAt)
          }}</el-descriptions-item>
          <el-descriptions-item label="审批时间">{{
            formatDateTime(detail.approvedAt)
          }}</el-descriptions-item>
        </el-descriptions>

        <div v-if="detail && detail.openingSource !== 'PERIOD_CLOSE'" class="rule-help">
          <span>期初口径</span>
          <HelpTip
            content="期初为账面值：上一账期无实盘可结转，期初列按账面流水结转（请核对）"
            aria-label="期初口径"
          />
        </div>

        <el-alert
          v-if="driftInfo && !driftInfo.consistent"
          type="error"
          :closable="false"
          class="block"
          data-testid="mcs-drift-alert"
          :title="`重算漂移：${driftInfo.driftedSkuCount} 个 SKU 的账面/实盘与审批版不一致（生成后底层又发生了业务）`"
        />
        <el-alert
          v-if="detail && detail.status === 'DRAFT'"
          type="warning"
          :closable="false"
          class="block"
          title="草稿状态：可重新生成覆盖或作废重建；差异处置须先审批锁单"
        />
        <InlineNotice
          v-if="detail && detail.status === 'VOIDED'"
          type="error"
          :closable="false"
          class="block"
          title="本单已作废：不可审批、不可处置、不可导出；需要时在上方重新生成"
        />
        <InlineNotice
          v-if="detail && (uncountedCount > 0 || unpricedGapCount > 0)"
          type="warning"
          :closable="false"
          class="block"
          :title="`完整性提示：${uncountedCount} 行未盘（差异未知）、${unpricedGapCount} 行有差异但未配成本（金额未知，合计不含）`"
        />

        <div class="block drawer-actions">
          <el-button
            size="small"
            :loading="driftLoading"
            data-testid="mcs-drift-btn"
            @click="checkDrift"
          >
            重算漂移核对
          </el-button>
          <!-- 后端双码 AND：ops:warehouse:list + ops:warehouse:export
               （OpsWarehouseController close-sheets export）；本页页码只有 list，
               无 export 码者此前能看到按钮、点击必 403，故 .all 双码齐全才显示 -->
          <el-button
            v-if="detail?.status !== 'VOIDED'"
            v-hasPermi.all="['ops:warehouse:list', 'ops:warehouse:export']"
            size="small"
            data-testid="mcs-export-csv"
            @click="exportCsv"
            >导出 XLSX（财务 19 列）</el-button
          >
        </div>

        <el-table
          :data="detail?.lines || []"
          size="small"
          max-height="520"
          data-testid="mcs-line-table"
        >
          <el-table-column
            prop="skuId"
            label="SKU"
            min-width="110"
            class-name="col-text"
            label-class-name="col-text"
          />
          <el-table-column
            label="名称"
            min-width="110"
            class-name="col-text"
            label-class-name="col-text"
          >
            <template #default="{ row }">
              <div>{{ row.skuName || row.skuId }}</div>
              <div v-if="row.lineRemark" class="muted">
                {{ maskFreeTextDisplay(row.lineRemark) }}
              </div>
            </template>
          </el-table-column>
          <el-table-column
            class-name="col-text"
            label-class-name="col-text"
            prop="openingQty"
            label="上期"
            width="60"
            align="center"
          />
          <el-table-column
            class-name="col-text"
            label-class-name="col-text"
            prop="purchaseInQty"
            label="采购入"
            width="70"
            align="center"
          />
          <el-table-column
            class-name="col-text"
            label-class-name="col-text"
            prop="transferInQty"
            label="调入"
            width="60"
            align="center"
          />
          <el-table-column
            class-name="col-text"
            label-class-name="col-text"
            prop="transferOutQty"
            label="调出"
            width="60"
            align="center"
          />
          <el-table-column
            class-name="col-text"
            label-class-name="col-text"
            prop="restockQty"
            label="领货"
            width="60"
            align="center"
          />
          <el-table-column
            class-name="col-text"
            label-class-name="col-text"
            prop="returnQty"
            label="退货"
            width="60"
            align="center"
          />
          <el-table-column
            class-name="col-text"
            label-class-name="col-text"
            prop="rockLossQty"
            label="摇机"
            width="56"
            align="center"
          />
          <el-table-column
            class-name="col-text"
            label-class-name="col-text"
            prop="expiredLossQty"
            label="过期"
            width="56"
            align="center"
          />
          <el-table-column
            class-name="col-text"
            label-class-name="col-text"
            prop="guestWaterQty"
            label="客情"
            width="56"
            align="center"
          />
          <el-table-column
            class-name="col-text"
            label-class-name="col-text"
            prop="feeDeductQty"
            label="费用"
            width="56"
            align="center"
          />
          <el-table-column
            class-name="col-text"
            label-class-name="col-text"
            prop="expectedQty"
            label="应有"
            width="60"
            align="center"
          />
          <el-table-column
            class-name="col-text"
            label-class-name="col-text"
            label="实盘"
            width="60"
            align="center"
          >
            <template #default="{ row }">
              <span :class="{ 'edited-flag': row.editedFlag }">{{ row.countedQty ?? '—' }}</span>
            </template>
          </el-table-column>
          <el-table-column
            class-name="col-text"
            label-class-name="col-text"
            label="差异"
            width="70"
            align="center"
          >
            <template #default="{ row }">
              <span v-if="row.gapQty == null">—</span>
              <span v-else-if="row.gapQty < 0" class="gap-loss" data-testid="mcs-gap-loss">{{
                row.gapQty
              }}</span>
              <span v-else-if="row.gapQty > 0" class="gap-surplus">+{{ row.gapQty }}</span>
              <span v-else>0</span>
            </template>
          </el-table-column>
          <el-table-column
            class-name="col-money"
            label-class-name="col-money"
            label="差异金额"
            width="90"
            align="right"
          >
            <template #default="{ row }">
              <span v-if="row.gapQty == null" class="muted">未盘</span>
              <span v-else-if="row.gapQty === 0">¥0.00</span>
              <span v-else-if="row.gapAmountCents == null" class="muted">未配成本</span>
              <span v-else>{{ yuanText(row.gapAmountCents) }}</span>
            </template>
          </el-table-column>
          <el-table-column
            label="处置"
            width="100"
            align="center"
            class-name="col-status"
            label-class-name="col-status"
          >
            <template #default="{ row }">
              <el-tag size="small" :type="dispositionTag(row.gapDisposition)">
                {{
                  row.gapQty == null
                    ? '未盘'
                    : row.gapQty === 0
                      ? '无差异'
                      : dispositionLabel(row.gapDisposition)
                }}
              </el-tag>
              <div v-if="row.claimWriteOffId">
                <el-button
                  link
                  type="primary"
                  size="small"
                  data-testid="mcs-claim-link"
                  @click="goClaim(row.claimWriteOffId)"
                >
                  索赔 #{{ row.claimWriteOffId }}
                </el-button>
              </div>
            </template>
          </el-table-column>
          <el-table-column
            label="操作"
            width="130"
            align="center"
            class-name="col-action"
            label-class-name="col-action"
            fixed="right"
          >
            <template #default="{ row }">
              <el-button
                v-if="
                  detail?.status === 'APPROVED' &&
                  row.gapDisposition === 'PENDING' &&
                  (row.gapQty ?? 0) !== 0
                "
                v-hasPermi="['ops:warehouse:edit']"
                size="small"
                data-testid="mcs-dispose-btn"
                @click="openDispose(row)"
              >
                处置
              </el-button>
              <el-button
                v-if="detail?.status === 'DRAFT'"
                v-hasPermi="['ops:warehouse:edit']"
                size="small"
                data-testid="mcs-edit-line-btn"
                @click="openEditLine(row)"
              >
                编辑
              </el-button>
            </template>
          </el-table-column>
        </el-table>
      </template>
    </el-drawer>

    <!-- 草稿行编辑弹窗（V348）：实盘修正 + 摇机损耗/费用抵扣手工补录 + 备注 -->
    <el-dialog
      v-model="editLineOpen"
      title="草稿行编辑（审批后不可改）"
      width="460px"
      data-testid="mcs-edit-line-dialog"
    >
      <el-form label-width="90px">
        <el-form-item label="SKU">
          <span>{{ editLine?.skuId }} {{ editLine?.skuName }}</span>
        </el-form-item>
        <el-form-item label="实盘数">
          <el-input-number
            v-model="editCounted"
            :min="0"
            :step="1"
            step-strictly
            data-testid="mcs-edit-counted"
          />
        </el-form-item>
        <el-form-item label="摇机损耗">
          <el-input-number
            v-model="editRock"
            :min="0"
            :step="1"
            step-strictly
            data-testid="mcs-edit-rock"
          />
        </el-form-item>
        <el-form-item label="费用抵扣">
          <el-input-number
            v-model="editFee"
            :min="0"
            :step="1"
            step-strictly
            data-testid="mcs-edit-fee"
          />
        </el-form-item>
        <el-form-item label="备注">
          <el-input
            v-model="editRemark"
            maxlength="255"
            show-word-limit
            placeholder="补录说明（如：X日摇机测试耗 2 件）"
            data-testid="mcs-edit-remark"
          />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="editLineOpen = false">取消</el-button>
        <el-button
          type="primary"
          :loading="editLineSaving"
          data-testid="mcs-edit-line-confirm"
          @click="confirmEditLine"
        >
          保存
        </el-button>
      </template>
    </el-dialog>

    <!-- 处置弹窗 -->
    <el-dialog
      v-model="disposeOpen"
      title="差异处置（不可逆）"
      width="420px"
      data-testid="mcs-dispose-dialog"
    >
      <el-form label-width="90px">
        <el-form-item label="处置方式">
          <el-radio-group v-model="disposeMode" data-testid="mcs-dispose-mode">
            <!-- 后端只对盘亏（gap<0）且金额已定开放 CLAIM -->
            <el-radio
              value="CLAIM"
              :disabled="
                (disposeLine?.gapQty ?? 0) > 0 ||
                !(disposeLine?.gapAmountCents != null && disposeLine.gapAmountCents > 0)
              "
              >进索赔台账</el-radio
            >
            <el-radio value="NORMAL_LOSS" :disabled="(disposeLine?.gapQty ?? 0) > 0"
              >正常损耗</el-radio
            >
            <el-radio value="SURPLUS" :disabled="(disposeLine?.gapQty ?? 0) < 0">盘盈待查</el-radio>
          </el-radio-group>
        </el-form-item>
        <el-form-item v-if="disposeMode === 'CLAIM'" label="责任方">
          <el-input
            v-model="disposeParty"
            maxlength="16"
            show-word-limit
            placeholder="如：供应商 / 搬运工姓名（≤16字）"
            data-testid="mcs-dispose-party"
          />
        </el-form-item>
        <el-form-item v-if="disposeMode === 'CLAIM'" label="索赔单号">
          <el-input
            v-model="disposeClaimNo"
            maxlength="64"
            show-word-limit
            placeholder="选填"
            data-testid="mcs-dispose-claimno"
          />
        </el-form-item>
        <el-form-item v-if="disposeLine" label="差异">
          <span>
            {{ disposeLine.skuId }}：{{ disposeLine.gapQty }} 件，
            {{
              disposeLine.gapAmountCents != null
                ? yuanText(disposeLine.gapAmountCents)
                : '金额未配（成本未配置）'
            }}
          </span>
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="disposeOpen = false">取消</el-button>
        <el-button
          type="primary"
          :loading="disposing"
          data-testid="mcs-dispose-confirm"
          @click="confirmDispose"
        >
          确认处置
        </el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { computed, ref, watch } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { ElMessage, ElMessageBox } from 'element-plus';
import { formatDateTime } from '@aicabinet/shared-uni/format';
import { maskFreeTextDisplay } from '@/utils/phone-mask';
import { CircleCheck, CircleClose, View } from '@element-plus/icons-vue';
import { displayLabel } from '@aicabinet/shared-dict';
import { api, downloadAuthFile } from '@/api/client';
import { notifyExportResult } from '@/utils/export-result';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import HelpTip from '@/components/HelpTip.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { textOrNone, yuanText } from '@/utils/display'; // 损益/差异金额缺失（成本未配）显未统计，不假 ¥0.00
import { canVoidWarehouseCloseSheet } from '@/utils/void-entries';

import InlineNotice from '@/components/InlineNotice.vue';
interface CloseSheetLine {
  lineId: number;
  skuId: string;
  skuName: string | null;
  openingQty: number;
  purchaseInQty: number;
  transferInQty: number;
  transferOutQty: number;
  restockQty: number;
  returnQty: number;
  /** V348 损耗四列：摇机 / 过期 / 客情 / 费用抵扣（原 lossQty 单列拆分）。 */
  rockLossQty: number;
  expiredLossQty: number;
  guestWaterQty: number;
  feeDeductQty: number;
  lossQty: number;
  expectedQty: number;
  countedQty: number | null;
  gapQty: number | null;
  gapAmountCents: number | null;
  /** 单价快照（分）：行编辑重算金额时优先用它。 */
  unitPriceCents: number | null;
  lineRemark: string | null;
  /** 人工编辑过（漂移核对跳过该行）。 */
  editedFlag: boolean;
  gapDisposition: string;
  claimWriteOffId: number | null;
}

interface CloseSheet {
  closeId: number;
  warehouseId: string;
  warehouseName: string;
  yearMonth: string;
  status: string;
  /** 期初来源：PERIOD_CLOSE=上期实盘结转（可信）/ BOOK=账面结转（亮黄提示）。 */
  openingSource: string;
  lossQty: number;
  surplusQty: number;
  lossAmountCents: number;
  surplusAmountCents: number;
  lineCount: number;
  approvedByName: string | null;
  approvedAt: string | null;
  remark: string | null;
  createdAt: string | null;
  lines?: CloseSheetLine[];
}

interface WarehouseOption {
  warehouseId: string;
  warehouseName: string;
}

// ── 仓库下拉 ──
const warehouses = ref<WarehouseOption[]>([]);
const warehousesLoading = ref(false);
async function loadWarehouses() {
  warehousesLoading.value = true;
  try {
    const data = await api.request<{ items: WarehouseOption[] }>(
      AdminEndpoints.warehouseListAll,
      'GET'
    );
    warehouses.value = data.items || [];
  } catch (e) {
    ElMessage.error(e instanceof Error ? `仓库列表加载失败：${e.message}` : '仓库列表加载失败');
  } finally {
    warehousesLoading.value = false;
  }
}
void loadWarehouses();

// ── 仓库（既是列表筛选，也是生成目标）+ 生成月份 ──
const warehouseId = ref('');
/** 关键词：单号 / 仓库编号 / 月份 / 状态 / 审批人（后端 q，与仓库筛选取交集）。 */
const keyword = ref('');
// 工作台下钻 ?status=DRAFT：服务端 status 真筛选，计数与列表同口径
const route = useRoute();
const statusFilter = ref(
  ['DRAFT', 'APPROVED', 'VOIDED'].includes(
    typeof route.query.status === 'string' ? route.query.status.trim().toUpperCase() : ''
  )
    ? (route.query.status as string).trim().toUpperCase()
    : ''
);
const genMonthDate = ref<string>(defaultLastMonth());
const generating = ref(false);
const genMonth = computed(() => genMonthDate.value || '');

/** 默认上月（月结是回顾动作）。 */
function defaultLastMonth(): string {
  const now = new Date();
  const d = new Date(now.getFullYear(), now.getMonth() - 1, 1);
  return `${d.getFullYear()}-${String(d.getMonth() + 1).padStart(2, '0')}`;
}

async function generate() {
  if (!warehouseId.value || !genMonth.value) {
    ElMessage.warning('请先选择仓库和月结月份');
    return;
  }
  try {
    await ElMessageBox.confirm(
      `生成 ${genMonth.value} 月结单？若该仓该月已有未审批草稿，将删除重建，草稿上的手工补录（实盘修正/摇机/费用/备注）会丢失。已审批单不会被覆盖。`,
      '生成 / 重新生成确认',
      { type: 'warning', confirmButtonText: '确认生成', cancelButtonText: '取消' }
    );
  } catch {
    return;
  }
  generating.value = true;
  try {
    const sheet = await api.request<CloseSheet>(
      AdminEndpoints.warehouseCloseSheetsGenerate,
      'POST',
      {
        warehouseId: warehouseId.value,
        yearMonth: genMonth.value
      }
    );
    ElMessage.success(
      `已生成未审批 #${sheet.closeId}（盘亏 ${sheet.lossQty} 件 / 盘盈 ${sheet.surplusQty} 件）`
    );
    await crud.load();
    detail.value = sheet;
    detailOpen.value = true;
    driftInfo.value = null;
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '生成月结单失败');
  } finally {
    generating.value = false;
  }
}

// ── 台账列表（分页交给后端：原实现写死 page=0&size=50，第 51 单往后看不到）──
const crud = useCrudTable<CloseSheet>({
  rowKey: (r) => r.closeId,
  fetchPage: async (params) => {
    const q = new URLSearchParams({
      page: String(params.page), // 0 起（useCrudTable 已换算）
      size: String(params.size)
    });
    if (warehouseId.value) q.set('warehouseId', warehouseId.value);
    if (keyword.value.trim()) q.set('q', keyword.value.trim());
    if (statusFilter.value) q.set('status', statusFilter.value);
    return api.request<{ items: CloseSheet[]; total: number }>(
      AdminEndpoints.warehouseCloseSheets(q),
      'GET'
    );
  }
});

function search() {
  void crud.search();
}

function resetFilter() {
  warehouseId.value = '';
  keyword.value = '';
  statusFilter.value = '';
  search();
}

watch(
  () => route.query.status,
  (st) => {
    const next = ['DRAFT', 'APPROVED', 'VOIDED'].includes(
      typeof st === 'string' ? st.trim().toUpperCase() : ''
    )
      ? (st as string).trim().toUpperCase()
      : '';
    if (next !== statusFilter.value) {
      statusFilter.value = next;
      search();
    }
  }
);

function onKeywordClear() {
  keyword.value = '';
  search();
}

const rowActions = (row: CloseSheet): CrudRowAction[] => {
  const list: CrudRowAction[] = [{ key: 'detail', label: '查看', icon: View, type: 'primary' }];
  if (row.status === 'DRAFT') {
    list.push({
      key: 'approve',
      label: '审批锁单',
      icon: CircleCheck,
      type: 'success',
      perm: 'ops:warehouse:edit'
    });
  }
  // 批次2 月结作废：仅草稿可作废（已审批差异处置不可逆），作废后可重新生成
  if (canVoidWarehouseCloseSheet(row.status)) {
    list.push({
      key: 'void',
      label: '作废月结单',
      icon: CircleClose,
      type: 'danger',
      perm: 'ops:warehouse:edit'
    });
  }
  return list;
};

function onRowAction({ key, row }: { key: string; row: CloseSheet }) {
  if (key === 'detail') void openDetail(row);
  else if (key === 'approve') void approve(row);
  else if (key === 'void') void voidSheet(row);
}

const router = useRouter();
function goClaim(writeOffId: number) {
  void router.push({ name: 'warehouse-claims', query: { writeOffId: String(writeOffId) } });
}

// ── 详情 ──
const detail = ref<CloseSheet | null>(null);
const uncountedCount = computed(
  () => detail.value?.lines?.filter((l) => l.countedQty == null).length ?? 0
);
const unpricedGapCount = computed(
  () =>
    detail.value?.lines?.filter(
      (l) => l.gapQty != null && l.gapQty !== 0 && l.gapAmountCents == null
    ).length ?? 0
);
const detailOpen = ref(false);
const detailTitle = computed(() =>
  detail.value
    ? `月结单 #${detail.value.closeId}（${detail.value.warehouseName} ${detail.value.yearMonth}）`
    : ''
);
const driftInfo = ref<{
  consistent: boolean;
  driftedSkuCount: number;
  editedSkuCount?: number;
} | null>(null);
const driftLoading = ref(false);
let detailSeq = 0;

async function openDetail(row: CloseSheet) {
  const seq = ++detailSeq;
  try {
    const data = await api.request<CloseSheet>(
      AdminEndpoints.warehouseCloseSheet(row.closeId),
      'GET'
    );
    if (seq !== detailSeq) return;
    detail.value = data;
    detailOpen.value = true;
    driftInfo.value = null;
  } catch (e) {
    if (seq !== detailSeq) return;
    ElMessage.error(e instanceof Error ? e.message : '加载月结单失败');
  }
}

async function checkDrift() {
  if (!detail.value) return;
  const closeId = detail.value.closeId;
  driftLoading.value = true;
  try {
    const data = await api.request<{
      consistent: boolean;
      driftedSkuCount: number;
      editedSkuCount?: number;
    }>(AdminEndpoints.warehouseCloseSheetDrift(closeId), 'GET');
    if (detail.value?.closeId !== closeId) return;
    driftInfo.value = data;
    if (data.consistent) {
      ElMessage.success(
        `重算一致：账面/实盘与落库版相同${data.editedSkuCount ? `（${data.editedSkuCount} 行人工编辑未参与比对）` : ''}`
      );
    }
  } catch (e) {
    if (detail.value?.closeId !== closeId) return;
    ElMessage.error(e instanceof Error ? e.message : '漂移核对失败');
  } finally {
    driftLoading.value = false;
  }
}

// ── 审批 ──
async function approve(row: CloseSheet) {
  // 审批前先拉明细：未盘/未配成本行锁单后差异与金额就定案了，确认框必须把分母说清。
  let completeness = '';
  try {
    const full = await api.request<CloseSheet>(
      AdminEndpoints.warehouseCloseSheet(row.closeId),
      'GET'
    );
    const lines = full.lines || [];
    const uncounted = lines.filter((l) => l.countedQty == null).length;
    const unpriced = lines.filter(
      (l) => l.gapQty != null && l.gapQty !== 0 && l.gapAmountCents == null
    ).length;
    if (uncounted || unpriced) {
      completeness = `\n注意：${uncounted} 行未盘、${unpriced} 行有差异但未配成本，锁单后这些行差异/金额仍为未知。`;
    }
  } catch (e) {
    ElMessage.error(e instanceof Error ? `审批前明细加载失败：${e.message}` : '审批前明细加载失败');
    return;
  }
  try {
    await ElMessageBox.confirm(
      `审批后月结单锁单（不可改删、不可重新生成），差异处置在审批后进行；审批须第二人（生成人不可自批）。确认审批？${completeness}`,
      '审批确认',
      { confirmButtonText: '确认审批', cancelButtonText: '取消', type: 'warning' }
    );
  } catch {
    return;
  }
  try {
    const updated = await api.request<CloseSheet>(
      AdminEndpoints.warehouseCloseSheetApprove(row.closeId),
      'POST'
    );
    ElMessage.success('已审批锁单');
    if (detail.value?.closeId === row.closeId) detail.value = updated;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '审批失败');
  }
}

async function voidSheet(row: CloseSheet) {
  let reason = '';
  try {
    const input = await ElMessageBox.prompt(
      `作废月结单 #${row.closeId}（${row.warehouseName} ${row.yearMonth}）？仅草稿可作废，作废后可重新生成；已审批单不可作废。理由必填并留审计。`,
      '作废月结单',
      {
        type: 'warning',
        inputType: 'textarea',
        inputPlaceholder: '作废理由（必填，如生成错误/账期选错）',
        inputValidator: (v: string) => (v && v.trim() ? true : '作废理由必填'),
        confirmButtonText: '确认作废',
        cancelButtonText: '取消'
      }
    );
    reason = (input.value || '').trim();
  } catch {
    return;
  }
  if (!reason) return;
  try {
    await api.request(AdminEndpoints.warehouseCloseSheetVoid(row.closeId), 'POST', { reason });
    ElMessage.success('月结单已作废，可重新生成');
    if (detail.value?.closeId === row.closeId) detailOpen.value = false;
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '作废失败');
  }
}

// ── 草稿行编辑（V348）：实盘修正 + 摇机/费用补录 + 备注（审批后不可改） ──
const editLineOpen = ref(false);
const editLine = ref<CloseSheetLine | null>(null);
const editCounted = ref(0);
const editRock = ref(0);
const editFee = ref(0);
const editRemark = ref('');
const editLineSaving = ref(false);

function openEditLine(row: CloseSheetLine) {
  editLine.value = row;
  editCounted.value = row.countedQty ?? row.expectedQty;
  editRock.value = row.rockLossQty ?? 0;
  editFee.value = row.feeDeductQty ?? 0;
  editRemark.value = row.lineRemark ?? '';
  editLineOpen.value = true;
}

async function confirmEditLine() {
  if (!detail.value || !editLine.value) return;
  if (editCounted.value == null || editRock.value == null || editFee.value == null) {
    ElMessage.warning('实盘数、摇机损耗、费用抵扣都不能为空');
    return;
  }
  editLineSaving.value = true;
  try {
    const updated = await api.request<CloseSheet>(
      AdminEndpoints.warehouseCloseSheetLineUpdate(detail.value.closeId, editLine.value.lineId),
      'PATCH',
      {
        countedQty: editCounted.value,
        rockLossQty: editRock.value,
        feeDeductQty: editFee.value,
        lineRemark: editRemark.value.trim() ?? null
      }
    );
    detail.value = updated;
    editLineOpen.value = false;
    ElMessage.success('行已更新（已标记人工编辑，漂移核对跳过该行）');
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '行更新失败');
  } finally {
    editLineSaving.value = false;
  }
}

// ── 逐行处置 ──
const disposeOpen = ref(false);
const disposeLine = ref<CloseSheetLine | null>(null);
const disposeMode = ref<'CLAIM' | 'NORMAL_LOSS' | 'SURPLUS'>('CLAIM');
const disposeParty = ref('');
const disposeClaimNo = ref('');
const disposing = ref(false);

function openDispose(row: CloseSheetLine) {
  disposeLine.value = row;
  // 盘盈默认「盘盈待查」；盘亏但金额未定（未配成本）不能 CLAIM，默认「正常损耗」
  disposeMode.value =
    row.gapQty != null && row.gapQty > 0
      ? 'SURPLUS'
      : row.gapAmountCents != null && row.gapAmountCents > 0
        ? 'CLAIM'
        : 'NORMAL_LOSS';
  disposeParty.value = '';
  disposeClaimNo.value = '';
  disposeOpen.value = true;
}

async function confirmDispose() {
  if (!detail.value || !disposeLine.value) return;
  if (disposeMode.value === 'CLAIM' && !disposeParty.value.trim()) {
    ElMessage.warning('进索赔台账必须填责任方');
    return;
  }
  // P3-75（2026-12-04）：差异处置**不可逆**（弹窗标题已写），但原实现点「确认」即提交，
  // 弹窗里只有 SKU/件数/金额，没有复述「本次将写入索赔台账 / 计入损耗」的后果 ——
  // 对照 ScheduledTaskView 的四处 confirm 都复述了任务名，这里补齐。
  const line = disposeLine.value;
  const amount =
    line.gapAmountCents != null ? yuanText(line.gapAmountCents) : '金额未配（成本未配置）';
  const effect =
    disposeMode.value === 'CLAIM'
      ? `写入索赔台账（责任方：${disposeParty.value.trim()}）`
      : disposeMode.value === 'SURPLUS'
        ? '记为盘盈待查（不进索赔、不计损耗）'
        : '计入正常损耗（不进索赔）';
  try {
    await ElMessageBox.confirm(
      `SKU ${line.skuId}｜差异 ${line.gapQty} 件｜金额 ${amount}\n` +
        `本次将${effect}，提交后不可撤销。`,
      '确认处置（不可逆）',
      { type: 'warning', confirmButtonText: '确认处置', cancelButtonText: '再想想' }
    );
  } catch {
    return; // 用户取消
  }
  disposing.value = true;
  try {
    const updated = await api.request<CloseSheet>(
      AdminEndpoints.warehouseCloseSheetDispose(detail.value.closeId, disposeLine.value.lineId),
      'POST',
      {
        disposition: disposeMode.value,
        responsibleParty: disposeMode.value === 'CLAIM' ? disposeParty.value.trim() : null,
        claimNo: disposeClaimNo.value.trim() || null
      }
    );
    detail.value = updated;
    disposeOpen.value = false;
    ElMessage.success('已处置');
    await crud.load();
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '处置失败');
  } finally {
    disposing.value = false;
  }
}

// ── 展示 helpers ──
/** 本页的核心动作是「锁账」，字典只给「已审批」，这里补上锁单后果。 */
function closeStatusText(status: string): string {
  const label = displayLabel('close_sheet_status', status);
  return status === 'APPROVED' ? `${label}（锁单）` : label;
}

function dispositionLabel(d: string): string {
  return displayLabel('close_sheet_disposition', d);
}

function dispositionTag(d: string): 'warning' | 'danger' | 'info' | 'success' {
  switch (d) {
    case 'PENDING':
      return 'warning';
    case 'CLAIM':
      return 'danger';
    case 'NORMAL_LOSS':
      return 'info';
    case 'SURPLUS':
      return 'warning';
    default:
      return 'success';
  }
}

/** 财务 18 列导出（V348）：xlsx 由后端生成（含损耗四列/单价/金额），走鉴权下载。 */
async function exportCsv() {
  if (!detail.value) return;
  try {
    notifyExportResult(
      await downloadAuthFile(
        AdminEndpoints.warehouseCloseSheetExport(detail.value.closeId),
        `monthly-close-${detail.value.warehouseId}-${detail.value.yearMonth}.xlsx`
      ),
      '已导出月结单'
    );
  } catch (e) {
    ElMessage.error(e instanceof Error ? e.message : '导出失败');
  }
}
</script>

<style scoped>
.block {
  margin-bottom: var(--space-3);
}
.rule-help {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 10px;
  font-size: 13px;
  color: var(--el-text-color-secondary);
}
.drawer-actions {
  display: flex;
  gap: var(--space-2);
}
.gap-loss {
  color: var(--el-color-danger);
  font-weight: 600;
}
.gap-surplus {
  color: var(--el-color-success);
  font-weight: 600;
}
.muted {
  color: var(--el-text-color-placeholder);
  font-size: 12px;
}
.edited-flag {
  color: var(--el-color-warning);
  font-weight: 600;
}
</style>
