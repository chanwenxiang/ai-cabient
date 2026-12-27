<template>
  <div v-loading="loading" class="pricing-pane">
    <el-alert class="pricing-hint" type="info" :closable="false" show-icon>
      <template #title
        >单柜定价：启用按覆盖价结算，停用恢复基准价<HelpTip
          content="单柜定价只影响本柜：覆盖价启用后，顾客在本柜下单按覆盖价结算（时段/清仓折扣仍会在其上叠加）；停用则恢复跟随商品库基准价。可改区间与限价规则与商户端一致。"
          aria-label="单柜定价说明"
      /></template>
    </el-alert>
    <el-table :data="rows" size="small" :row-key="(r: DevicePricingRow) => r.skuId">
      <el-table-column label="商品" min-width="200">
        <template #default="{ row }">
          <div class="sku-cell">
            <el-image
              v-if="row.imageUrl"
              :src="row.imageUrl"
              fit="cover"
              class="sku-img"
              :preview-src-list="[row.imageUrl]"
              preview-teleported
            />
            <span class="sku-name">{{ row.skuName }}</span>
          </div>
        </template>
      </el-table-column>
      <el-table-column label="SKU" min-width="100" class-name="col-text">
        <template #default="{ row }">
          <span class="sku-id">{{ row.skuId }}</span>
        </template>
      </el-table-column>
      <el-table-column label="基准价" min-width="90" align="right" class-name="col-money">
        <template #default="{ row }">{{ yuan(row.basePriceCents) }}</template>
      </el-table-column>
      <el-table-column label="覆盖价（元）" min-width="150" class-name="col-money">
        <template #default="{ row }">
          <!-- 🔴 输入按元（运营语言）字符串草稿，写回走 yuanToCents 转分。
               禁止数值型 model：浮点元值曾把 1 分回填成 0.009999999776482582 露在框里；
               字符串回填走 centsToYuanInput 整数拆分（1 分恒为 0.01），限价在提交时按分校验。 -->
          <el-input
            v-if="canEdit"
            :model-value="priceDraft[row.skuId] ?? centsToYuanInput(row.overridePriceCents)"
            inputmode="decimal"
            size="small"
            class="price-input"
            :class="{ 'below-cost': isBelowCost(row) }"
            placeholder="跟随基准"
            :disabled="saving[row.skuId] === 'price'"
            @update:model-value="(v: string) => (priceDraft[row.skuId] = v)"
            @change="(v: string) => commitPrice(row, v)"
          />
          <span v-else>{{
            row.overridePriceCents != null ? yuan(row.overridePriceCents) : '—'
          }}</span>
        </template>
      </el-table-column>
      <el-table-column label="启用" min-width="80" align="center" class-name="col-text">
        <template #default="{ row }">
          <el-switch
            v-if="canEdit"
            :model-value="row.overrideEnabled && row.overridePriceCents != null"
            :disabled="row.overridePriceCents == null || saving[row.skuId] === 'toggle'"
            @change="() => toggleEnabled(row)"
          />
          <span v-else>{{
            row.overridePriceCents != null ? (row.overrideEnabled ? '启用' : '停用') : '—'
          }}</span>
        </template>
      </el-table-column>
      <el-table-column label="当前成交价" min-width="110" align="right" class-name="col-money">
        <template #default="{ row }">
          <span :class="{ 'price-active': row.overridePriceCents != null && row.overrideEnabled }">
            {{ yuan(row.effectivePriceCents) }}
          </span>
        </template>
      </el-table-column>
      <el-table-column label="可改区间" min-width="130" align="center" class-name="col-money">
        <template #default="{ row }"
          >{{ yuan(row.minPriceCents) }} ~ {{ yuan(row.maxPriceCents) }}</template
        >
      </el-table-column>
      <el-table-column
        label="库存"
        min-width="70"
        align="right"
        prop="sellableQty"
        class-name="col-text"
      />
      <el-table-column
        v-if="canEdit"
        label="操作"
        min-width="110"
        align="center"
        class-name="col-action"
      >
        <template #default="{ row }">
          <el-button
            v-if="row.overridePriceCents != null"
            link
            type="primary"
            size="small"
            :loading="saving[row.skuId] === 'reset'"
            @click="resetToBase(row)"
            >恢复基准</el-button
          >
          <span v-else class="muted">跟随基准</span>
        </template>
      </el-table-column>
    </el-table>
    <el-empty v-if="!loading && !rows.length" description="该柜暂无在售商品" :image-size="64" />
  </div>
</template>

<script setup lang="ts">
/**
 * 单柜定价卡（V350，CB-037）：行内编辑覆盖价/启停/恢复基准，不走弹窗。
 * 低于进货成本仅黄色提示不阻断（拍板：清仓/引流打折放行，知情即可）。
 */
import { ref, toRef } from 'vue';
import { ElMessage } from 'element-plus';
import HelpTip from '@/components/HelpTip.vue';
import { yuanText as yuan, yuanToCents, centsToYuanInput } from '@/utils/display'; // 价格缺失显未统计，不假 ¥0.00（免费价误读）
import { useDevicePricing, type DevicePricingRow } from '@/composables/device/useDevicePricing';

const props = defineProps<{
  deviceId: string;
  canEdit: boolean;
  /** 父组件在 tab 激活时置 true 触发懒加载 */
  active: boolean;
}>();

const {
  rows,
  loading,
  hydrated: _hydrated,
  saving,
  canEdit,
  load,
  ensureLoaded,
  savePrice,
  toggleEnabled,
  resetToBase
} = useDevicePricing({
  deviceId: props.deviceId,
  canEdit: toRef(props, 'canEdit')
});

if (props.active) ensureLoaded();

function onActive(active: boolean) {
  if (active) ensureLoaded();
}

defineExpose({ onActive, reload: load });

/** 覆盖价字符串草稿（skuId → 元文本）；无草稿时回填整数分拆分的元文本。 */
const priceDraft = ref<Record<string, string>>({});

/**
 * 提交覆盖价：十进制字符串 → 整数分，限价按分比较（后端 SkuPriceBounds 仍是权威校验）。
 * 清空/非法/越界不保存并清草稿回显服务端值——恢复基准走显式「恢复基准」按钮。
 */
async function commitPrice(row: DevicePricingRow, raw: string) {
  const text = raw.trim();
  const cents = text === '' ? null : yuanToCents(text);
  if (cents == null || cents < row.minPriceCents || cents > row.maxPriceCents) {
    if (text !== '') {
      ElMessage.warning(`覆盖价须在 ${yuan(row.minPriceCents)} ~ ${yuan(row.maxPriceCents)} 之间`);
    }
    delete priceDraft.value[row.skuId];
    return;
  }
  await savePrice(row, cents);
  delete priceDraft.value[row.skuId];
}

function isBelowCost(row: DevicePricingRow): boolean {
  return (
    row.purchaseCostCents != null &&
    row.purchaseCostCents > 0 &&
    row.overridePriceCents != null &&
    row.overridePriceCents < row.purchaseCostCents
  );
}
</script>

<style scoped>
.pricing-pane {
  min-height: 160px;
}
.pricing-hint {
  margin-bottom: var(--space-3);
}
.sku-cell {
  display: flex;
  align-items: center;
  gap: var(--space-2);
}
.sku-img {
  width: 36px;
  height: 36px;
  border-radius: 4px;
  flex: none;
}
.sku-name {
  font-size: 13px;
}
.sku-id {
  font-size: 12px;
  color: var(--el-text-color-secondary);
}
.price-input {
  width: 110px;
}
.price-input.below-cost :deep(.el-input__inner) {
  color: var(--el-color-warning);
}
.price-active {
  font-weight: 600;
  color: var(--el-color-primary);
}
.muted {
  color: var(--el-text-color-secondary);
  font-size: 12px;
}
</style>
