<template>
  <el-card class="page-card report-page" shadow="never">
    <template #header>
      <div class="page-card-head">
        <div class="page-card-head__meta">
          <div class="page-card-head__title">
            <span class="title"
              >滞销与风险货柜<HelpTip
                content="滞销按柜×SKU 判定，阈值可配置；风险货柜组合离线/异常/临期/滞销信号，可下钻到单柜。空数据不按 0 展示。"
                aria-label="滞销与风险货柜说明"
            /></span>
          </div>
        </div>
        <div class="page-card-head__actions">
          <el-button v-if="canConfig" :disabled="!slowConfig" @click="openConfig">
            配置滞销阈值
          </el-button>
        </div>
      </div>
    </template>

    <el-tabs v-model="tab" class="status-tabs" @tab-change="onTabChange">
      <el-tab-pane label="滞销商品" name="slow" />
      <el-tab-pane label="风险货柜" name="risk" />
    </el-tabs>

    <InlineNotice
      v-if="tab === 'slow' && slowConfig"
      type="info"
      :closable="false"
      show-icon
      :title="`当前口径：观察 ${slowConfig.windowDays} 天（含今日）· 覆盖天数阈值 ${slowConfig.coverDaysThreshold} 天（0=关闭）· 窗口内销量阈值 ${slowConfig.maxSoldQty}（-1=关闭）。默认 ${slowConfig.defaultWindowDays} 天 / ${slowConfig.defaultCoverDaysThreshold} 天 / ${slowConfig.defaultMaxSoldQty}。`"
    />
    <InlineNotice
      v-else-if="tab === 'slow' && configFailed"
      type="error"
      :closable="false"
      show-icon
      title="滞销阈值配置加载失败，以下结果口径未确认，请重试"
    >
      <el-button link type="primary" @click="loadSlowConfig">重试</el-button>
    </InlineNotice>

    <el-form inline class="filter-bar filter-bar--responsive" @submit.prevent="search">
      <el-form-item v-if="tab === 'risk'" label="风险类型">
        <el-select v-model="flag" clearable placeholder="全部风险" @change="search">
          <el-option label="全部风险" value="ALL" />
          <el-option label="离线" value="OFFLINE" />
          <el-option label="异常（停售/禁售）" value="ABNORMAL" />
          <el-option label="临期" value="NEAR_EXPIRY" />
          <el-option label="滞销" value="SLOW" />
        </el-select>
      </el-form-item>
      <el-form-item label="关键词" class="filter-item-grow">
        <el-input
          v-model="keyword"
          clearable
          placeholder="柜机 / 商户 / 商品编码或名称"
          @keyup.enter="search"
          @clear="search"
        />
      </el-form-item>
      <el-form-item label="柜机" class="filter-item-grow">
        <el-select v-model="deviceId" clearable filterable placeholder="全部柜机" @change="search">
          <el-option
            v-for="d in deviceOptions"
            :key="d.deviceId"
            :label="`${d.deviceName || d.deviceId}（${d.deviceId}）`"
            :value="d.deviceId"
          />
        </el-select>
      </el-form-item>
      <el-form-item label="商户" class="filter-item-sm">
        <el-input v-model="merchantId" clearable placeholder="商户编号" @keyup.enter="search" />
      </el-form-item>
      <el-form-item class="filter-item-actions">
        <el-button type="primary" @click="search">查询</el-button>
        <el-button @click="reset">重置</el-button>
      </el-form-item>
    </el-form>

    <div v-if="tab === 'slow'" class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="slowCrud"
          row-key="slowRowKey"
          :empty-text="keyword.trim() || deviceId ? '无匹配滞销商品，请调整筛选' : '暂无滞销商品'"
        >
          <el-table-column label="柜机" min-width="180" class-name="col-text">
            <template #default="{ row }">
              <div>{{ row.deviceName || row.deviceId }}</div>
              <small class="muted">{{ row.deviceId }}</small>
            </template>
          </el-table-column>
          <el-table-column label="商户" min-width="140" class-name="col-text">
            <template #default="{ row }">{{
              row.merchantName || row.merchantId || '未关联'
            }}</template>
          </el-table-column>
          <el-table-column label="商品" min-width="160" class-name="col-text">
            <template #default="{ row }">
              <div>{{ row.skuName }}</div>
              <small class="muted">{{ row.skuId }}</small>
            </template>
          </el-table-column>
          <el-table-column
            prop="stockQty"
            label="库存"
            width="90"
            align="center"
            class-name="col-status"
          />
          <el-table-column
            prop="soldQtyWindow"
            label="窗口销量"
            width="100"
            align="center"
            class-name="col-status"
          />
          <el-table-column label="覆盖天数" width="110" align="center" class-name="col-status">
            <template #default="{ row }">{{
              row.coverDays == null ? '零销量' : `${Math.round(row.coverDays)} 天`
            }}</template>
          </el-table-column>
          <el-table-column label="剩余保质期" width="120" align="center" class-name="col-status">
            <template #default="{ row }">{{
              row.remainingShelfDays == null ? '未统计' : `${row.remainingShelfDays} 天`
            }}</template>
          </el-table-column>
          <el-table-column label="级别" width="110" align="center" class-name="col-status">
            <template #default="{ row }">
              <el-tag :type="row.level === 'EXPIRY_RISK' ? 'danger' : 'warning'" size="small">
                {{ row.level === 'EXPIRY_RISK' ? '临期风险' : '滞销' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column prop="detail" label="判定说明" min-width="280" class-name="col-text" />
        </CrudTable>
      </div>
    </div>

    <div v-else class="table-scroll">
      <div class="table-scroll-inner">
        <CrudTable
          :table="riskCrud"
          row-key="deviceId"
          :actions="riskActions"
          :action-width="150"
          actions-testid="risk-cabinet"
          :empty-text="
            keyword.trim() || deviceId || flag !== 'ALL'
              ? '无匹配风险货柜，请调整筛选'
              : '暂无风险货柜'
          "
          @action="onRiskAction"
        >
          <el-table-column label="柜机" min-width="180" class-name="col-text">
            <template #default="{ row }">
              <div>{{ row.deviceName || row.deviceId }}</div>
              <small class="muted">{{ row.deviceId }}</small>
            </template>
          </el-table-column>
          <el-table-column label="商户" min-width="140" class-name="col-text">
            <template #default="{ row }">{{
              row.merchantName || row.merchantId || '未关联'
            }}</template>
          </el-table-column>
          <el-table-column label="在线状态" width="110" align="center" class-name="col-status">
            <template #default="{ row }">
              <el-tag :type="row.onlineStatus === 'ONLINE' ? 'success' : 'info'" size="small">
                {{ row.onlineStatus || '未知' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="风险信号" min-width="220" class-name="col-status">
            <template #default="{ row }">
              <el-tag
                v-for="f in row.flags"
                :key="f"
                :type="riskFlagType(f)"
                size="small"
                class="risk-tag"
              >
                {{ riskFlagLabel(f) }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column
            prop="slowSkuCount"
            label="滞销 SKU"
            width="100"
            align="center"
            class-name="col-status"
          />
          <el-table-column
            prop="nearExpirySkuCount"
            label="临期 SKU"
            width="100"
            align="center"
            class-name="col-status"
          />
          <el-table-column label="风险等级" width="100" align="center" class-name="col-status">
            <template #default="{ row }">
              <el-tag :type="row.riskLevel === 'HIGH' ? 'danger' : 'warning'" size="small">
                {{ row.riskLevel === 'HIGH' ? '高' : '中' }}
              </el-tag>
            </template>
          </el-table-column>
          <el-table-column label="最近心跳" width="170" align="center" class-name="col-status">
            <template #default="{ row }">{{
              formatDateTimeMinute(row.lastHeartbeatAt) || '未统计'
            }}</template>
          </el-table-column>
        </CrudTable>
      </div>
    </div>

    <el-dialog v-model="configVisible" title="滞销判定阈值" destroy-on-close width="520px">
      <el-form label-position="top">
        <el-form-item label="观察窗口天数（1~90，含今日）">
          <el-input-number v-model="configWindow" :min="1" :max="90" />
        </el-form-item>
        <el-form-item label="覆盖天数阈值（0=关闭覆盖天数腿）">
          <el-input-number v-model="configCover" :min="0" :max="3650" />
        </el-form-item>
        <el-form-item label="窗口内销量阈值（-1=关闭销量腿）">
          <el-input-number v-model="configSold" :min="-1" :max="10000" />
        </el-form-item>
      </el-form>
      <template #footer>
        <el-button @click="configVisible = false">取消</el-button>
        <el-button
          type="primary"
          :loading="configSaving"
          :disabled="!slowConfig"
          @click="saveConfig"
        >
          保存
        </el-button>
      </template>
    </el-dialog>
  </el-card>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { Box, View } from '@element-plus/icons-vue';
import { ElMessage } from 'element-plus';
import { formatDateTimeMinute } from '@aicabinet/shared-uni/format';
import { api } from '@/api/client';
import { AdminEndpoints } from '@/api/endpoints';
import CrudTable, { type CrudRowAction } from '@/components/CrudTable.vue';
import InlineNotice from '@/components/InlineNotice.vue';
import { useCrudTable } from '@/composables/useCrudTable';
import { useDeviceOptions } from '@/composables/useDeviceOptions';
import { useNavAccess } from '@/composables/useNavAccess';
import { useAuthStore } from '@/stores/auth';

interface SlowMoverConfig {
  windowDays: number;
  coverDaysThreshold: number;
  maxSoldQty: number;
  defaultWindowDays: number;
  defaultCoverDaysThreshold: number;
  defaultMaxSoldQty: number;
}

interface SlowMoverRow {
  deviceId: string;
  deviceName?: string;
  merchantId?: string;
  merchantName?: string;
  skuId: string;
  skuName: string;
  stockQty: number;
  soldQtyWindow: number;
  coverDays: number | null;
  remainingShelfDays: number | null;
  level: string;
  detail: string;
}

interface RiskCabinetRow {
  deviceId: string;
  deviceName?: string;
  merchantId?: string;
  merchantName?: string;
  onlineStatus?: string;
  flags: string[];
  slowSkuCount: number;
  nearExpirySkuCount: number;
  riskLevel: string;
  lastHeartbeatAt?: string;
}

const auth = useAuthStore();
const { goPath, canAccessPath } = useNavAccess();
const { deviceOptions, loadDeviceOptions } = useDeviceOptions();
const tab = ref('slow');
const keyword = ref('');
const deviceId = ref('');
const merchantId = ref('');
const flag = ref('ALL');
const slowConfig = ref<SlowMoverConfig | null>(null);
const configFailed = ref(false);

const RISK_FLAG_LABELS: Record<string, string> = {
  OFFLINE: '离线',
  ABNORMAL: '异常',
  NEAR_EXPIRY: '临期',
  SLOW: '滞销'
};

function riskFlagLabel(value: string) {
  return RISK_FLAG_LABELS[value] || value;
}

function riskFlagType(value: string): 'danger' | 'warning' | 'info' {
  if (value === 'OFFLINE' || value === 'ABNORMAL') return 'danger';
  if (value === 'NEAR_EXPIRY') return 'warning';
  return 'info';
}

function commonQuery(page?: number, size?: number) {
  const q = new URLSearchParams();
  if (keyword.value.trim()) q.set('keyword', keyword.value.trim());
  if (deviceId.value) q.set('deviceId', deviceId.value);
  if (merchantId.value.trim()) q.set('merchantId', merchantId.value.trim());
  if (page != null) q.set('page', String(page));
  if (size != null) q.set('size', String(size));
  return q;
}

function slowRowKey(row: SlowMoverRow) {
  return `${row.deviceId}|${row.skuId}`;
}

const slowCrud = useCrudTable<SlowMoverRow>({
  rowKey: slowRowKey,
  autoLoad: false,
  errorMessage: '滞销商品加载失败',
  fetchPage: async (params) => {
    const data = await api.request<{
      items: SlowMoverRow[];
      total: number;
      config: SlowMoverConfig;
    }>(AdminEndpoints.slowMoversList(commonQuery(params.page, params.size)), 'GET');
    slowConfig.value = data.config || null;
    return { items: data.items || [], total: data.total };
  }
});

const riskCrud = useCrudTable<RiskCabinetRow>({
  rowKey: (row) => row.deviceId,
  autoLoad: false,
  errorMessage: '风险货柜加载失败',
  fetchPage: async (params) => {
    const q = commonQuery(params.page, params.size);
    q.set('flag', flag.value || 'ALL');
    const data = await api.request<{ items: RiskCabinetRow[]; total: number }>(
      AdminEndpoints.cabinetRiskList(q),
      'GET'
    );
    return { items: data.items || [], total: data.total };
  }
});

function search() {
  if (tab.value === 'slow') void slowCrud.load({ resetPage: true });
  else void riskCrud.load({ resetPage: true });
}

function reset() {
  keyword.value = '';
  deviceId.value = '';
  merchantId.value = '';
  flag.value = 'ALL';
  search();
}

function onTabChange() {
  search();
}

function riskActions(): CrudRowAction[] {
  const actions: CrudRowAction[] = [];
  if (canAccessPath('/devices')) {
    actions.push({ key: 'device', label: '设备详情', icon: View, type: 'primary' });
  }
  if (canAccessPath('/stock-health')) {
    actions.push({ key: 'stock', label: '库存健康', icon: Box });
  }
  return actions;
}

function onRiskAction({ key, row }: { key: string; row: RiskCabinetRow }) {
  if (key === 'device') goPath(`/devices/${encodeURIComponent(row.deviceId)}`);
  if (key === 'stock') goPath(`/stock-health?deviceId=${encodeURIComponent(row.deviceId)}`);
}

const configVisible = ref(false);
const configSaving = ref(false);
const configWindow = ref(14);
const configCover = ref(30);
const configSold = ref(0);
const canConfig = computed(() => auth.hasPerm('ops:config:edit'));

async function loadSlowConfig() {
  configFailed.value = false;
  try {
    slowConfig.value = await api.request<SlowMoverConfig>(AdminEndpoints.slowMoverConfig, 'GET');
  } catch {
    configFailed.value = true;
  }
}

function openConfig() {
  // 配置加载失败/未加载时不得拿默认值开表单：默认值不是当前生效值，保存会把默认值盲写回去
  if (!slowConfig.value) {
    ElMessage.warning('滞销阈值配置尚未加载成功，请先点重试加载后再修改');
    return;
  }
  configWindow.value = slowConfig.value.windowDays;
  configCover.value = slowConfig.value.coverDaysThreshold;
  configSold.value = slowConfig.value.maxSoldQty;
  configVisible.value = true;
}

async function saveConfig() {
  if (!slowConfig.value) {
    ElMessage.warning('滞销阈值配置尚未加载成功，已阻止保存，请先重试加载');
    return;
  }
  configSaving.value = true;
  try {
    slowConfig.value = await api.request<SlowMoverConfig>(AdminEndpoints.slowMoverConfig, 'PUT', {
      windowDays: configWindow.value,
      coverDaysThreshold: configCover.value,
      maxSoldQty: configSold.value
    });
    ElMessage.success('滞销阈值已保存并生效');
    configVisible.value = false;
    search();
  } finally {
    configSaving.value = false;
  }
}

onMounted(async () => {
  // 辅助接口（设备下拉 / 阈值配置）失败不得拖死主列表：allSettled 后一定发主查询
  await Promise.allSettled([loadDeviceOptions(), loadSlowConfig()]);
  search();
});
</script>

<style scoped>
.risk-tag {
  margin-right: var(--space-1);
  margin-bottom: var(--space-1);
}
</style>
