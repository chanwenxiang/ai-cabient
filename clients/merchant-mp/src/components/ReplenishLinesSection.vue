<template>
  <view>
    <view class="section-heading">
      <view class="section-heading-main">
        <text class="section-title">{{ pullOff ? '本次下架商品' : '本次补货商品' }}</text>
        <text class="section-subtitle">{{ subtitle }}</text>
      </view>
      <text class="line-count">{{ lines.length }} 项</text>
    </view>
    <view v-if="detailLoading" class="empty small">{{ loadingText }}</view>
    <view v-else-if="!lines.length" class="empty small lines-empty">
      <view class="lines-empty-title">{{ pullOff ? '暂无下架明细' : '暂无补货明细' }}</view>
      <view class="lines-empty-tip">{{
        pullOff
          ? '可先开门执行下架；有任务明细时会显示在此核对'
          : '可先开门上架；有领货明细时会显示在此核对'
      }}</view>
    </view>
    <view
      v-for="(line, idx) in lines"
      :key="`${line.lineId || 'draft'}-${line.skuId}-${line.batchNo || idx}`"
      class="line-card"
    >
      <!-- 单行居中：名称 + 数量/扫码 + 批次/效期标签，不再拆成多行堆叠 -->
      <view class="line-row">
        <image
          v-if="resolveSkuThumb(skuKey(line))"
          class="product-thumb-img"
          :src="resolveSkuThumb(skuKey(line))"
          mode="aspectFill"
        />
        <view class="product-copy">
          <text class="sku-name">{{ displayName(line) }}</text>
          <text v-if="line.skuId" class="device-code">{{ line.skuId }}</text>
        </view>
        <view v-if="isLineEditable(line)" class="qty-actions">
          <!-- 直接输入（用户 2026-12-15：步进器一个个加太麻烦）；上限仍由 adjustQty 的 room 封顶 -->
          <view class="qty-stepper">
            <input
              :key="`${skuKey(line)}-${qtyInputValue(line)}-${inputNonces[skuKey(line)] || 0}`"
              class="qty-input"
              type="number"
              :value="qtyInputValue(line)"
              :aria-label="`${displayName(line)} ${qtyInputUnitLabel(line)}`"
              @blur="emitQtyInput(line, $event)"
              @confirm="emitQtyInput(line, $event)"
            />
          </view>
          <text v-if="afterQtyText(line)" class="qty-after">{{ afterQtyText(line) }}</text>
          <!-- 2026-12-17 按钮收敛：.scan-line 手写原生 button（52rpx）→ app-button ghost / sm / pill。
               · ghost（brand-soft 底 + brand 字）与原配色等价。
               · :block="false"：行内与数量输入框并排，按内容宽。
               · :disabled="scanning" 保留（扫描中不可点；此处没有 loading 态，原实现也只是降透明度）。 -->
          <app-button
            variant="ghost"
            size="sm"
            shape="pill"
            :block="false"
            :disabled="scanning"
            data-testid="scan-product-line"
            label="扫码"
            @click="$emit('scan-product', line)"
          />
        </view>
        <text v-else class="qty">× {{ line.quantity }}</text>
        <template v-if="!completed">
          <text v-if="line.batchNo" class="fact">批次 {{ line.batchNo }}</text>
          <text v-if="line.productionDate" class="fact">生产 {{ line.productionDate }}</text>
          <text v-if="line.expiryDate" class="fact">到期 {{ line.expiryDate }}</text>
        </template>
      </view>
      <view v-if="completed" class="line-recap">
        <text class="recap-line">{{ recapPrimary(line) }}</text>
        <text v-if="recapSecondary(line)" class="recap-line muted">{{ recapSecondary(line) }}</text>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, reactive } from 'vue';
import { loadingLabel } from '@aicabinet/shared-uni/ui-copy';
import { isPullOffType as lineIsPullOff } from '@/composables/useReplenishmentDisplay';
import { showError } from '@/utils/notify'; 

type Line = import('@aicabinet/shared-types').OpenApiReplenishmentTaskLineDto;
type Fn<A extends unknown[], R> = ((...args: A) => R) | undefined;

const props = defineProps<{
  lines: Line[];
  detailLoading?: boolean;
  completed?: boolean;
  pullOff?: boolean;
  scanning?: boolean;
  /** 父页布尔：有补货权限且明细未确认。小程序不能把函数当 prop 可靠传入。 */
  canEdit?: boolean;
  skuName?: (id: string) => string;
  skuThumb?: (id: string) => string;
  productGlyph?: (id: string) => string;
  lineTypeLabel?: (t?: string | null) => string;
  lineStatusLabel?: (line: Line) => string;
  isPullOffType?: (t?: string | null) => boolean;
  /** 补货输入方式：ADD_QTY（补充数量，默认） / AFTER_QTY（补后数量） */
  inputMode?: string;
  inventoryCaps?: Record<string, { quantity: number; capacity: number }>;
}>();

/** R-13：AFTER_QTY 模式下输入框语义=补后总数（提交前换算为本次补充量）。 */
function afterModeCap(line: Line): { quantity: number; capacity: number } | null {
  if (props.inputMode !== 'AFTER_QTY' || props.pullOff) return null;
  if (callFn(props.isPullOffType, false, line.lineType)) return null;
  const cap = props.inventoryCaps?.[String(line.skuId || '')];
  return cap || null;
}

function qtyInputValue(line: Line): string {
  const cap = afterModeCap(line);
  return cap ? String(cap.quantity + (Number(line.quantity) || 0)) : String(line.quantity);
}

function qtyInputUnitLabel(line: Line): string {
  return afterModeCap(line) ? '补后数量' : '数量';
}

/**
 * 补后数量模式下额外提示本次实际补充量（输入框里已是补后总数）。
 */
function afterQtyText(line: Line): string {
  const cap = afterModeCap(line);
  if (!cap) return '';
  return `本次补充 ${Number(line.quantity) || 0}`;
}

const emit = defineEmits<{
  /** 直接输入的目标数量：由页面按 room/台账封顶后再落值 */
  'set-qty': [line: Line, value: number];
  'scan-product': [line: Line];
}>();

/**
 * 输入框失焦/回车：只接受正整数（I1 + R-01）。
 * 空串/负数/非数字整拍丢弃并重置输入框显示，绝不让 Number('')=0 把该行改成 0
 * （0 行会在提交时被过滤、后端删后重建 ⇒ 实物已上柜而账面丢行）。
 */
function emitQtyInput(line: Line, e: any) {
  const text = String(e?.detail?.value ?? '').trim();
  if (!/^\d+$/.test(text)) {
    // 空串/负数/非数字：不落值并强制恢复原数量；显式输入 0 仍按既有「取消该行」语义放行。
    // 回滚必须告知（2026-12-24 体验审查）：静默恢复会让现场以为改成功、账实不符。
    resetQtyInput(line);
    showError(`数量无效，已恢复为 ${qtyInputValue(line)}`);
    return;
  }
  let value = Number(text);
  if (!Number.isSafeInteger(value)) {
    resetQtyInput(line);
    showError(`数量无效，已恢复为 ${qtyInputValue(line)}`);
    return;
  } 
  // R-13：AFTER_QTY 输入的是补后总数，换算成本次补充量再交给页面封顶。
  const cap = afterModeCap(line);
  if (cap) {
    const onShelf = Number(cap.quantity) || 0;
    if (value < onShelf) {
      resetQtyInput(line);
      showError(`补后数量不能少于在架 ${onShelf}，已恢复为 ${qtyInputValue(line)}`);
      return;
    } 
    value -= onShelf;
  }
  emit('set-qty', line, value);
}

/** 输入框被清空/填了非法值时强制按当前合法数量重渲染（key 含 nonce）。 */
const inputNonces = reactive<Record<string, number>>({});
function resetQtyInput(line: Line) {
  const key = skuKey(line);
  inputNonces[key] = (inputNonces[key] || 0) + 1;
}

const loadingText = computed(() => loadingLabel('明细'));

const subtitle = computed(() => (props.pullOff ? '请逐项核对下架商品' : '请逐项核对商品、批次'));

function callFn<A extends unknown[], R>(fn: Fn<A, R>, fallback: R, ...args: A): R {
  return typeof fn === 'function' ? fn(...args) : fallback;
}

function skuKey(line: Line) {
  return line.skuId || '';
}

function resolveSkuThumb(id: string) {
  return callFn(props.skuThumb, '', id);
}

function displayName(line: Line) {
  return line.skuName || callFn(props.skuName, '', skuKey(line)) || line.skuId || '商品';
}

function resolveIsPullOff(type?: string | null) {
  return callFn(props.isPullOffType, lineIsPullOff(type), type);
}

function resolveLineTypeLabel(type?: string | null) {
  return callFn(props.lineTypeLabel, resolveIsPullOff(type) ? '下架' : '上架', type);
}

function resolveLineStatusLabel(line: Line) {
  const fallback = line.applied
    ? resolveIsPullOff(line.lineType)
      ? '已下架'
      : '已入柜'
    : resolveIsPullOff(line.lineType)
      ? '待下架'
      : '待上架';
  return callFn(props.lineStatusLabel, fallback, line);
}

/** 可改数量：父页允许编辑，且任务未完成、该行未入柜 */
function isLineEditable(line: Line) {
  return !!props.canEdit && !props.completed && !line.applied;
}

function recapPrimary(line: Line) {
  const parts = [resolveLineTypeLabel(line.lineType), `×${line.quantity ?? 0}`];
  return parts.join(' · ');
}

function recapSecondary(line: Line) {
  return [
    resolveLineStatusLabel(line),
    line.batchNo ? `批次 ${line.batchNo}` : '',
    line.productionDate ? `生产 ${line.productionDate}` : '',
    line.expiryDate ? `到期 ${line.expiryDate}` : ''
  ]
    .filter(Boolean)
    .join(' · ');
}
</script>

<style scoped>
.section-heading {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  gap: var(--gap-sm);
  margin: 28rpx 0 14rpx;
}
.section-heading-main {
  flex: 1;
  min-width: 0;
}
.section-title {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 700;
}
.section-subtitle {
  display: block;
  margin-top: 4rpx;
  color: var(--text-subtle);
  font-size: var(--font-size-sm);
}
.line-count {
  flex-shrink: 0;
  padding: 6rpx 12rpx;
  border-radius: var(--radius-pill);
  color: var(--brand);
  background: var(--brand-mist);
  font-size: var(--font-size-sm);
  font-weight: 700;
}
.lines-empty {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.lines-empty-title {
  font-size: 13px;
  color: var(--text-muted);
}
.lines-empty-tip {
  font-size: 12px;
  color: var(--text-subtle);
  line-height: 1.4;
}
.line-card {
  margin-bottom: 14rpx;
  padding: 20rpx;
  border: 1rpx solid var(--color-border);
  border-radius: var(--radius-panel);
}
.line-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: center;
  gap: 12rpx var(--gap-sm);
}
.product-thumb-img {
  width: 56rpx;
  height: 56rpx;
  border-radius: var(--radius-panel);
  background: var(--brand-soft);
  flex-shrink: 0;
}
.product-copy {
  min-width: 0;
  max-width: 280rpx;
  text-align: left;
}
.sku-name {
  display: block;
  font-size: var(--font-size-md);
  font-weight: 700;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.device-code {
  display: block;
  margin-top: 2rpx;
  font-size: var(--font-size-sm);
  color: var(--text-muted);
}
.qty {
  color: var(--brand);
  font-size: var(--font-size-lg);
  font-weight: 800;
  min-width: 40rpx;
  text-align: center;
}
.qty-stepper {
  display: flex;
  align-items: center;
  gap: 12rpx;
  padding: 4rpx var(--gap-xs);
  border-radius: var(--radius-pill);
  background: var(--brand-soft);
  /* 热区可证：输入框本体 88rpx，容器给显式宽度 */
  min-width: 120rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.qty-input {
  width: 104rpx;
  height: 60rpx;
  min-height: 60rpx;
  box-sizing: border-box;
  text-align: center;
  color: var(--brand);
  font-size: var(--font-size-lg);
  font-weight: 800;
  background: transparent;
}
.qty-actions {
  display: flex;
  align-items: center;
  gap: 12rpx;
  flex-shrink: 0;
}
/* AFTER_QTY 核对提示：只报补后合计，不参与提交 */
.qty-after {
  font-size: var(--font-size-xs);
  color: var(--text-subtle);
}
/* 2026-12-17：.scan-line / 两条 ::after / [disabled] 已随行内「扫码」收敛到 app-button 删除（模板无引用）。
   顺带清掉 .qty-btn / ::after——步进器 ± 早已换成直接输入（模板无引用，属死 CSS）。 */
.fact {
  padding: 6rpx 12rpx;
  border-radius: var(--radius-tag);
  background: var(--page-tint);
  color: var(--text-muted);
  font-size: var(--font-size-xs);
  font-weight: 600;
  line-height: 1.3;
}
.fact.accent {
  color: var(--brand);
  background: var(--brand-soft);
}
.line-recap {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 6rpx;
  margin-top: 12rpx;
  padding-top: 12rpx;
  border-top: 1rpx solid var(--color-border-subtle);
}
.recap-line {
  color: var(--text-muted);
  font-size: var(--font-size-sm);
  line-height: 1.45;
  text-align: center;
}
.recap-line.muted {
  color: var(--text-subtle);
  font-size: var(--font-size-xs);
}
.empty.small {
  padding: var(--gap-md) 0;
  text-align: center;
  color: var(--text-muted);
  font-size: var(--font-size-sm);
}
</style>
