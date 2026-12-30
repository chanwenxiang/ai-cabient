<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >活动效果分析<HelpTip
                content="同行窗口混排已在列名标注：预算/发券/核销/核销率为累计，订单优惠/带动订单/带动营收为所选窗口内。核销率=累计核销/累计发券，发券0显—。「预算已用」为活动占用预算，「订单优惠」为订单实扣优惠；部分退款期间预算仍按核销时全额占用（仅整单全退才释放），按「预算已用/核销数」评估成本会高于订单净优惠；窗口营收为已支付类订单毛额（部分退款不减、整单全退券解绑后退出，未支付/取消不计），发券含已撤销，与财务净营收不可直接对账。"
                aria-label="活动效果分析说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-radio-group v-model="days" @change="search">
            <el-radio-button :value="1">今天</el-radio-button>
            <el-radio-button :value="7">近 7 天</el-radio-button>
            <el-radio-button :value="30">近 30 天</el-radio-button>
          </el-radio-group>
        </div>
      </div>
    </template>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="活动名称 / 编号 / 类型"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <CrudTable
      :table="crud"
      pref-key="activities"
      row-key="activityId"
      selectable
      :csv="csvOptions"
      empty-text="暂无活动数据"
    >
      <el-table-column
        prop="activityName"
        label="活动"
        min-width="170"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      />
      <el-table-column
        label="类型"
        width="90"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">{{ typeLabel(row.activityType) }}</template>
      </el-table-column>
      <el-table-column
        label="状态"
        width="80"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">
          <el-tag :type="row.status === 'ACTIVE' ? 'success' : 'info'">{{
            statusLabel(row.status)
          }}</el-tag>
        </template>
      </el-table-column>
      <el-table-column
        label="预算(元)"
        width="100"
        align="center"
        class-name="col-money"
        label-class-name="col-money"
      >
        <!-- R20-13：折扣类活动不吃预算（预算只服务券），显示 — 而不是让运营误以为有封顶 -->
        <template #default="{ row }">{{
          isPricedType(row) ? '—' : row.budgetCents === 0 ? '不限' : yuan(row.budgetCents)
        }}</template>
      </el-table-column>
      <el-table-column
        label="预算已用·累计(元)"
        width="110"
        align="center"
        class-name="col-money"
        label-class-name="col-money"
      >
        <template #default="{ row }">{{ isPricedType(row) ? '—' : yuan(row.usedCents) }}</template>
      </el-table-column>
      <el-table-column
        prop="claimedCount"
        label="发券数·累计"
        width="90"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      />
      <el-table-column
        prop="usedCount"
        label="核销数·累计"
        width="90"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      />
      <el-table-column
        label="核销率·累计"
        width="90"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">{{ redeemRateText(row) }}</template>
      </el-table-column>
      <el-table-column
        label="订单优惠·窗口(元)"
        width="110"
        align="center"
        class-name="col-money"
        label-class-name="col-money"
      >
        <template #default="{ row }">{{ yuan(row.discountCents) }}</template>
      </el-table-column>
      <el-table-column
        prop="orderCount"
        label="带动订单·窗口"
        width="90"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      />
      <el-table-column
        label="带动毛营收·窗口(元)"
        width="120"
        align="center"
        class-name="col-money"
        label-class-name="col-money"
      >
        <template #default="{ row }">
          <span class="cell-revenue">{{ yuan(row.orderRevenueCents) }}</span>
        </template>
      </el-table-column>
    </CrudTable>

    <el-divider content-position="left">
      <span class="title"
        >活动位效果（按展示位，窗口同上）<HelpTip
          content="曝光次数含未归因，人均曝光=已归因曝光/已归因人数，峰值只按已归因行算；未归因行=无用户ID的曝光+点击行数。无已归因人数时人均/峰值显—，不是0。"
          aria-label="活动位效果说明"
      /></span>
    </el-divider>
    <CrudTable
      :table="placementsCrud"
      pref-key="placements"
      selectable
      :csv="placementsCsvOptions"
      empty-text="暂无打点数据（弹窗位打点随新版小程序生效）"
    >
      <el-table-column
        label="位置"
        min-width="140"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">{{ positionLabel(row.position) }}</template>
      </el-table-column>
      <el-table-column
        label="主体"
        min-width="180"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">{{ subjectText(row) }}</template>
      </el-table-column>
      <el-table-column
        prop="exposureCount"
        label="曝光次数(含未归因)"
        width="100"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      />
      <el-table-column
        prop="exposureUsers"
        label="曝光人数(已归因)"
        width="100"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      />
      <el-table-column
        label="人均曝光"
        width="100"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">{{ perUserText(row) }}</template>
      </el-table-column>
      <el-table-column
        label="单用户峰值(已归因)"
        width="130"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">{{ row.maxExposurePerUser ?? '—' }}</template>
      </el-table-column>
      <el-table-column
        prop="clickCount"
        label="点击次数"
        width="100"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      />
      <el-table-column
        label="点击率(点击/曝光)"
        width="110"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      >
        <template #default="{ row }">{{ clickRateText(row) }}</template>
      </el-table-column>
      <el-table-column
        prop="unattributedCount"
        label="未归因行(曝光+点击)"
        width="100"
        align="center"
        class-name="col-status"
        label-class-name="col-status"
      />
    </CrudTable>
  </el-card>
</template>

<script setup lang="ts">
import { centsToYuanFixed, yuanTextNone as yuan } from '@/utils/display';
import { ref } from 'vue';
import { useRoute, useRouter } from 'vue-router';
import { displayLabel } from '@aicabinet/shared-dict';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import HelpTip from '@/components/HelpTip.vue';
import CrudTable, { type CrudCsvOptions } from '@/components/CrudTable.vue';
import { useCrudTable } from '@/composables/useCrudTable';

/** 定价引擎可执行类型：预算对它无效（同 PromotionsView / PromotionService.normalizeBudgetForType） */
const PRICED_ACTIVITY_TYPES = new Set(['SKU_REDUCE', 'SKU_DISCOUNT', 'SKU_FIXED_PRICE']);

function isPricedType(row: { activityType?: string }) {
  return PRICED_ACTIVITY_TYPES.has(String(row.activityType || ''));
}

type RoiRow = {
  activityId: number;
  activityName: string;
  activityType: string;
  status: string;
  budgetCents: number;
  usedCents: number;
  claimedCount: number;
  usedCount: number;
  orderCount: number;
  orderRevenueCents: number;
  discountCents: number;
  redeemRate: number | null;
};

type PlacementRow = {
  position: string;
  subjectKind: 'ACTIVITY' | 'AD_CAMPAIGN' | string;
  subjectId: number | null;
  subjectName: string | null;
  exposureCount: number;
  exposureUsers: number;
  clickCount: number;
  exposurePerUser: number | null;
  maxExposurePerUser: number | null;
  unattributedCount: number;
};

const route = useRoute();
const router = useRouter();
// 深链：?days=1/7/30&keyword= 可直达对应筛选，非法天数回落 30
const queryDays = Number(route.query.days);
const days = ref([1, 7, 30].includes(queryDays) ? queryDays : 30);
const keyword = ref(typeof route.query.keyword === 'string' ? route.query.keyword : '');
/**
 * 已生效筛选快照：翻页/导出只认它。原 fetchPage 直读输入框，改了关键词没点查询
 * 就翻页会静默套用新词、导出备注按新窗口写旧数据；search/reset 才更新快照。
 */
const appliedDays = ref(days.value);
const appliedKeyword = ref(keyword.value);

/**
 * 活动位效果与主表同一个窗口，状态机同样交给 CrudTable（直接写裸表格标签会被
 * admin-table-gate 拦，见 scripts/admin-table-gate-baseline.json：只减不增）。
 * 取数失败只在本表位置提示，不连带主表——所以 errorMessage 说清范围。
 */
const placementsCrud = useCrudTable<PlacementRow>({
  rowKey: (r) => `${r.position}|${r.subjectKind}|${r.subjectId ?? 'no-subject'}`,
  fetchPage: async (params) => {
    const list = await api.request<PlacementRow[]>(
      AdminEndpoints.growthMarketingRoiPlacements(appliedDays.value)
    );
    const start = params.page * params.size;
    return { items: list.slice(start, start + params.size), total: list.length };
  },
  errorMessage: '活动位效果加载失败（不影响上方 ROI 主表）'
});

function positionLabel(p: string) {
  // 未知位置码不裸显英文：UNKNOWN 为柜机屏侧无位置行，其余未知统一标注
  if (!p || p === 'UNKNOWN') return '未知位置（柜机屏侧）';
  return displayLabel('promotion_placement_position', p, '未知位置');
}

function subjectText(row: PlacementRow) {
  if (row.subjectName) return row.subjectName;
  return row.subjectId == null ? '未知主体' : `#${row.subjectId}`;
}

/** 点击率分母=曝光次数（含未归因，与点击同总体）；曝光 0 显 — 不假 0%。 */
function clickRateText(row: PlacementRow) {
  if (!row.exposureCount || row.exposureCount <= 0) return '—';
  return `${((row.clickCount / row.exposureCount) * 100).toFixed(1)}%`;
}

function perUserText(row: PlacementRow) {
  if (row.exposureUsers <= 0 || row.exposurePerUser == null) return '—';
  return row.exposurePerUser.toFixed(1);
}

/** 核销率样本守卫：累计发券 0 时显 —，拦截旧后端假 0.0%。 */
function redeemRateText(row: RoiRow) {
  if (row.claimedCount <= 0 || row.redeemRate == null || !Number.isFinite(row.redeemRate)) {
    return '—';
  }
  return `${(row.redeemRate * 100).toFixed(1)}%`;
}

// 活动位打点明细导出：列序对齐界面；主体缺名退回 #subjectId，人均曝光沿用展示口径。
const placementsCsvOptions: CrudCsvOptions = {
  filePrefix: '活动位打点明细',
  exportPerm: 'ops:report:export',
  headers: [
    '位置',
    '主体',
    '曝光次数',
    '曝光人数',
    '人均曝光',
    '单用户峰值',
    '点击次数',
    '点击率',
    '未归因行',
    '口径说明'
  ],
  toRows: (rows) =>
    rows.map((r) => [
      positionLabel(r.position),
      subjectText(r),
      r.exposureCount,
      r.exposureUsers,
      perUserText(r),
      r.maxExposurePerUser ?? '',
      r.clickCount,
      clickRateText(r),
      r.unattributedCount,
      `窗口近${appliedDays.value}天；曝光含未归因，人均=已归因曝光/已归因人数，点击率=点击/曝光，未归因行=曝光+点击`
    ])
};

/** 关键词为纯前端过滤（接口无该参数）：原 displayList 计算属性前移到取数处，切片前先过滤保证分页计数一致 */
function filterByKeyword(rows: RoiRow[]): RoiRow[] {
  const kw = appliedKeyword.value.trim().toLowerCase();
  if (!kw) return rows;
  return rows.filter((row) =>
    [row.activityId, row.activityName, row.activityType, typeLabel(row.activityType || '')].some(
      (x) =>
        String(x || '')
          .toLowerCase()
          .includes(kw)
    )
  );
}

// 列表状态机统一交给 CrudTable：分页（接口无分页，前端切片）/ 多选 / 竞态 / 空态 全部内建
const crud = useCrudTable<RoiRow>({
  rowKey: (r) => r.activityId,
  fetchPage: async (params) => {
    const list = filterByKeyword(
      await api.request<RoiRow[]>(AdminEndpoints.growthMarketingRoi(appliedDays.value))
    );
    const start = params.page * params.size;
    return { items: list.slice(start, start + params.size), total: list.length };
  }
});

const csvOptions: CrudCsvOptions = {
  filePrefix: '活动效果分析',
  exportPerm: 'ops:report:export',
  headers: [
    '活动',
    '类型',
    '状态',
    '预算(元)',
    '预算已用(元)',
    '发券数',
    '核销数',
    '核销率',
    '订单优惠(元)',
    '带动订单',
    '带动营收(元)',
    '口径说明'
  ],
  toRows: (rows) =>
    rows.map((r) => [
      r.activityName,
      typeLabel(r.activityType),
      statusLabel(r.status),
      // 与界面一致：定价类活动预算不适用，导出留空不报假预算
      isPricedType(r) ? '' : r.budgetCents === 0 ? '不限' : centsToYuanFixed(r.budgetCents),
      isPricedType(r) ? '' : centsToYuanFixed(r.usedCents),
      r.claimedCount,
      r.usedCount,
      redeemRateText(r),
      centsToYuanFixed(r.discountCents),
      r.orderCount,
      centsToYuanFixed(r.orderRevenueCents),
      `预算/发券(含撤销)/核销/核销率为累计；订单优惠/带动订单/带动营收为近${appliedDays.value}天已支付类订单毛额(部分退款不减、整单全退退出)`
    ])
};

function search() {
  appliedDays.value = days.value;
  appliedKeyword.value = keyword.value;
  void router.replace({
    query: {
      ...route.query,
      days: String(appliedDays.value),
      ...(appliedKeyword.value.trim()
        ? { keyword: appliedKeyword.value.trim() }
        : { keyword: undefined })
    }
  });
  void crud.search();
  void placementsCrud.search();
}
function reset() {
  days.value = 30;
  keyword.value = '';
  search();
}

function statusLabel(status?: string) {
  if (status === 'DRAFT') return displayLabel('enable_status', 'DRAFT');
  if (status === 'STOPPED') return '已停用';
  if (status === 'ENDED') return '已结束';
  return displayLabel('enable_status', status, '未知');
}

function typeLabel(t: string) {
  // 未知类型不冒充普通「活动」
  return displayLabel('promotion_type', t, '未知类型');
}
</script>

<style scoped>
.cell-revenue {
  font-weight: 700;
  color: #065f46;
}
</style>
