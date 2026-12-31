<template>
  <el-card class="page-card rankings-card" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >销售排行榜<HelpTip
                content="与销售报表同口径（净额对账口径）；商品/货柜/商户 Top N，时间范围可切换。空数据展示暂无数据，不以 0 冒充。"
                aria-label="销售排行榜口径"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-radio-group v-model="days" size="small" @change="load">
            <el-radio-button :value="7">近 7 天</el-radio-button>
            <el-radio-button :value="30">近 30 天</el-radio-button>
            <el-radio-button :value="90">近 90 天</el-radio-button>
          </el-radio-group>
          <el-button :loading="loading" @click="load">刷新</el-button>
          <el-button v-if="canAccessPath('/sales-reports')" link type="primary" @click="goReport">
            销售报表
          </el-button>
        </div>
      </div>
    </template>

    <InlineNotice
      v-if="!canView"
      type="info"
      :closable="false"
      show-icon
      title="当前账号无排行榜查看权限"
    />
    <template v-else>
      <el-tabs v-model="dimension" @tab-change="load">
        <el-tab-pane label="商品" name="products" />
        <el-tab-pane label="货柜" name="cabinets" />
        <el-tab-pane label="商户" name="merchants" />
      </el-tabs>

      <InlineNotice v-if="error" type="error" :closable="false" show-icon :title="error">
        <el-button link type="primary" @click="load">重试</el-button>
      </InlineNotice>
      <div v-loading="loading" class="rankings-table">
        <el-table :data="rows" size="small" empty-text="暂无数据">
          <el-table-column label="排名" width="80" align="center" class-name="col-status">
            <template #default="{ $index }">
              <span :class="{ 'rank-top': $index < 3 }">{{ $index + 1 }}</span>
            </template>
          </el-table-column>
          <el-table-column label="名称" min-width="220" class-name="col-text">
            <template #default="{ row }">
              <div>{{ row.dimLabel }}</div>
              <small class="muted">{{ row.dimKey }}</small>
            </template>
          </el-table-column>
          <el-table-column
            prop="qty"
            label="销量"
            width="110"
            align="center"
            class-name="col-status"
          />
          <el-table-column label="净营收" width="140" align="right" class-name="col-money">
            <template #default="{ row }">{{ yuanText(row.netRevenueCents) }}</template>
          </el-table-column>
          <el-table-column label="毛利" width="140" align="right" class-name="col-money">
            <template #default="{ row }">{{ yuanText(row.marginCents) }}</template>
          </el-table-column>
        </el-table>
      </div>
    </template>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import InlineNotice from '@/components/InlineNotice.vue';
import { createLoadSeq } from '@/composables/createLoadSeq';
import { useNavAccess } from '@/composables/useNavAccess';
import { useAuthStore } from '@/stores/auth';
import { yuanText } from '@/utils/display';
import { errorMessage } from '@/utils/error-message';

interface RankingRow {
  dimKey: string;
  dimLabel: string;
  qty: number;
  revenueCents: number;
  refundedCents: number;
  marginCents: number;
  netRevenueCents: number;
}

interface RankingsResponse {
  products: RankingRow[];
  cabinets: RankingRow[];
  merchants: RankingRow[];
}

const { goPath, canAccessPath } = useNavAccess();
const auth = useAuthStore();
const canView = computed(
  () =>
    auth.hasPerm('ops:dashboard:view') ||
    auth.hasPerm('ops:sales-report:list') ||
    auth.hasPerm('ops:analytics:view') ||
    auth.hasPerm('ops:finance:view')
);
const days = ref(7);
const dimension = ref('products');
const loading = ref(false);
const error = ref('');
const response = ref<RankingsResponse | null>(null);
const seq = createLoadSeq();

const rows = ref<RankingRow[]>([]);

async function load() {
  const current = seq.begin();
  loading.value = true;
  error.value = '';
  try {
    const data = await api.request<RankingsResponse>(
      AdminEndpoints.dashboardRankings(days.value, 5),
      'GET'
    );
    if (!seq.isCurrent(current)) return;
    response.value = data;
    rows.value =
      dimension.value === 'products'
        ? data.products || []
        : dimension.value === 'cabinets'
          ? data.cabinets || []
          : data.merchants || [];
  } catch (e) {
    if (!seq.isCurrent(current)) return;
    error.value = errorMessage(e, '排行榜加载失败');
    rows.value = [];
  } finally {
    if (seq.isCurrent(current)) loading.value = false;
  }
}

watch(dimension, () => {
  if (!response.value) {
    void load();
    return;
  }
  rows.value =
    dimension.value === 'products'
      ? response.value.products || []
      : dimension.value === 'cabinets'
        ? response.value.cabinets || []
        : response.value.merchants || [];
});

function goReport() {
  goPath('/sales-reports');
}

onMounted(() => {
  if (canView.value) void load();
});
</script>

<style scoped>
.rankings-table {
  min-height: 120px;
}
.rank-top {
  font-weight: 700;
  color: var(--color-warning);
}
</style>
