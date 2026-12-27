<template>
  <view
    v-if="visible"
    role="button"
    aria-label="关闭"
    class="order-appeal-mask"
    :class="surfaceClass"
    @click="onClose"
  >
    <view role="button" class="order-appeal-panel" :class="surfaceClass" @click.stop>
      <text class="order-appeal-title" :class="surfaceClass">{{ title }}</text>
      <text class="order-appeal-sub" :class="surfaceClass">{{ subtitle }}</text>
      <!-- 第六轮售后：争议提交前明示处理时限与客服出路。电话/工作时间只认配置下发，
           无配置不编造号码、改给意见反馈（支付宝端无在线客服入口时同此口径，严禁跨端引导）。 -->
      <view v-if="!refundMode" class="appeal-promise">
        <text class="appeal-promise-text">{{ slaCopy }}</text>
        <view
          v-if="servicePhone"
          class="appeal-promise-link"
          role="button"
          aria-label="拨打客服电话"
          @click="callSupport"
        >
          <text class="app-link-chevron">
            客服电话 {{ servicePhone }}<text v-if="serviceHours">（{{ serviceHours }}）</text>
          </text>
        </view>
        <view
          v-else
          class="appeal-promise-link"
          role="button"
          aria-label="意见反馈"
          @click="goFeedback"
        >
          <text class="app-link-chevron">急需帮助可先提交意见反馈</text>
        </view>
      </view>
      <view class="chip-row">
        <!-- 2026-12-14：胶囊必须用 view 而非 text —— 实测小程序里 flex-basis 对 text 不生效，
             6 个胶囊会各占整行（text 保持 inline 语义，不参与 flex 尺寸计算）。 -->
        <view
          v-for="chip in reasonChips"
          role="button"
          :key="chip.label"
          class="reason-chip"
          :class="{ on: selectedLabel === chip.label }"
          @click="onPickChip(chip)"
          >{{ chip.label }}</view
        >
      </view>
      <!-- 清空按钮：申诉态与「立即退款」态共用本组件，两形态都可见；仅清说明+选中，不动证据图 -->
      <view v-if="reason.trim() || selectedLabel" class="field-label-row">
        <text class="field-label">申诉说明</text>
        <text
          role="button"
          class="reason-clear"
          :class="surfaceClass"
          aria-label="清空申诉说明"
          @click="onClear"
          >清空</text
        >
      </view>
      <text v-else class="field-label">申诉说明</text>
      <textarea
        :value="reason"
        class="order-appeal-input"
        :class="surfaceClass"
        maxlength="200"
        aria-label="申诉说明"
        placeholder="例如：我没有拿这个商品 / 数量不对…"
        :disabled="busy"
        @input="onReasonInput"
      />
      <slot name="partial" />
      <view class="evidence-block">
        <text class="evidence-label">{{ evidenceLabel }}</text>
        <view class="evidence-row">
          <view
            v-for="(img, idx) in evidence"
            :key="img.localPath + idx"
            class="evidence-item"
            :class="surfaceClass"
          >
            <image
              class="evidence-img"
              :class="surfaceClass"
              :src="previewSrc(img)"
              mode="aspectFill"
              :aria-label="`证据图 ${idx + 1}`"
            />
            <text
              class="evidence-del"
              :class="surfaceClass"
              role="button"
              aria-label="删除证据图"
              @click="onRemoveEvidence(idx)"
              >×</text
            >
            <text v-if="img.uploading" class="evidence-uploading" :class="surfaceClass"
              >上传中…</text
            >
          </view>
          <view
            v-if="evidence.length < 5"
            class="evidence-add"
            :class="surfaceClass"
            role="button"
            aria-label="添加证据图"
            @click="onAddEvidence"
            >+</view
          >
        </view>
      </view>
      <app-button
        :loading="busy"
        :disabled="busy"
        :label="submitLabel"
        @click="onSubmit"
      />
      <!--
        2026-12-17 按钮收敛：order-appeal-cancel 手写 <text>（text-subtle 2.6:1）→ app-button text。
        · text 变体用 brand 色，对比度优于原 text-subtle。
        · 原 :class="surfaceClass" 的两态 margin 移到 wrapper（app-button margin:0 且隔离）。
      -->
      <view class="order-appeal-cancel-wrap" :class="surfaceClass">
        <app-button
          variant="text"
          aria-label="取消申诉"
          label="取消"
          :disabled="busy"
          @click="onClose"
        />
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue';
import { loadConsumerFlags } from '@/utils/feature-flags';
import { showError } from '@/utils/notify';
import { DISPUTE_SLA_COPY, supportContactFromConfig } from '@/utils/support-service';
import { safeMakePhoneCall } from '@aicabinet/shared-uni/safe-uni-call';
import { DISPUTE_REASON_CHIPS, type DisputeReasonChip } from '@/utils/dispute-form';
import {
  appealEvidenceLabel,
  appealPanelSubtitle,
  appealPanelTitle,
  appealSubmitLabel,
  type AppealSurface
} from '@/utils/order-appeal';
import { previewEvidenceSrc, type LocalEvidence } from '@/utils/dispute-evidence';

const props = defineProps<{
  visible: boolean;
  surface: AppealSurface;
  refundMode: boolean;
  reason: string;
  /** 当前选中的快捷选项 label（单选；空串=全不亮）。🔴 不按 category 判亮：3 类 × 每类 2 条，按类会两条同亮，用户实测否决。 */
  selectedLabel: string;
  evidence: LocalEvidence[];
  disputeLoading: boolean;
  refundLoading: boolean;
}>();

const emit = defineEmits<{
  close: [];
  submit: [];
  'update:reason': [value: string];
  'pick-chip': [chip: DisputeReasonChip];
  clear: [];
  'add-evidence': [];
  'remove-evidence': [idx: number];
}>();

const reasonChips = DISPUTE_REASON_CHIPS;
/**
 * 提交同步门闩：父页 refundLoading/disputeLoading 是 prop、异步回流，
 * 连点两下会在 prop 更新前 emit 两次。本地先占位；父页在入口同步置 loading，
 * 本地门闩下一 tick 释放后由 busy(prop) 继续挡。校验失败父页不置 loading，
 * 释放后可改完再提交。处理中同时锁关闭/改原因/改证据，防意图中途被改。
 */
const submitLatch = ref(false);
const busy = computed(() => submitLatch.value || props.disputeLoading || props.refundLoading);
function onSubmit() {
  if (busy.value) return;
  submitLatch.value = true;
  emit('submit');
  setTimeout(() => {
    submitLatch.value = false;
  }, 0);
}
function onClose() {
  if (busy.value) return;
  emit('close');
}
function onPickChip(chip: DisputeReasonChip) {
  if (!busy.value) emit('pick-chip', chip);
}
function onClear() {
  if (!busy.value) emit('clear');
}
function onAddEvidence() {
  if (!busy.value) emit('add-evidence');
}
function onRemoveEvidence(idx: number) {
  if (!busy.value) emit('remove-evidence', idx);
}
const surfaceClass = computed(() => `surface-${props.surface}`);
const title = computed(() => appealPanelTitle(props.refundMode, props.surface));
const subtitle = computed(() => appealPanelSubtitle(props.refundMode, props.surface));
const evidenceLabel = computed(() => appealEvidenceLabel(props.surface));
const submitLabel = computed(() =>
  appealSubmitLabel({
    refundMode: props.refundMode,
    refundLoading: props.refundLoading,
    disputeLoading: props.disputeLoading
  })
);

function previewSrc(img: LocalEvidence): string {
  return previewEvidenceSrc(img);
}

const slaCopy = DISPUTE_SLA_COPY;
const servicePhone = ref('');
const servicePhoneDial = ref('');
const serviceHours = ref('');

onMounted(async () => {
  try {
    const contact = supportContactFromConfig(await loadConsumerFlags());
    servicePhone.value = contact.phone;
    servicePhoneDial.value = contact.dial;
    serviceHours.value = contact.hours;
  } catch {
    /* 无配置不渲染号码，保留意见反馈出路 */
  }
});

function callSupport() {
  if (!servicePhone.value) return;
  if (!safeMakePhoneCall(servicePhoneDial.value || servicePhone.value)) {
    showError(`请拨打 ${servicePhone.value}`);
  }
}

function goFeedback() {
  if (busy.value) return;
  emit('close');
  uni.navigateTo({ url: '/pages/feedback/feedback' });
}

function onReasonInput(e: unknown) {
  if (busy.value) return;
  const detail = (e as { detail?: { value?: string } } | null)?.detail;
  emit('update:reason', detail?.value ?? '');
}
</script>

<style scoped>
/* surface 修饰保留 order-detail / result 既有视觉差（z-index、对齐、证据缩略图尺寸）。 */
.order-appeal-mask {
  position: fixed;
  inset: 0;
  background: rgba(0, 0, 0, 0.45);
  display: flex;
  align-items: flex-end;
  /* 2026-12-14 热区可证：满屏遮罩补显式两轴 */
  width: 100%;
  min-height: 88rpx;
}
.order-appeal-mask.surface-order-detail {
  z-index: 100;
}
.order-appeal-mask.surface-result {
  z-index: 300;
}
.order-appeal-panel {
  width: 100%;
  /* 2026-12-14 热区可证（宽度已有，补最小高度） */
  min-height: 88rpx;
  max-height: 90vh;
  overflow-y: auto;
  overscroll-behavior: contain;
  background: var(--card-bg);
  box-sizing: border-box;
}
.order-appeal-panel.surface-order-detail {
  border-radius: var(--radius-card) 24rpx 0 0;
  padding: var(--gap-lg) 28rpx calc(var(--gap-lg) + env(safe-area-inset-bottom));
}
.order-appeal-panel.surface-result {
  max-width: 520px;
  margin: 0 auto;
  border-radius: var(--radius-card) 30rpx 0 0;
  padding: var(--gap-lg) var(--gap-lg) calc(var(--gap-lg) + env(safe-area-inset-bottom));
}
.order-appeal-title {
  font-size: var(--font-size-h3);
  font-weight: 700;
  display: block;
}
.order-appeal-title.surface-result {
  text-align: center;
}
.order-appeal-sub {
  display: block;
  color: var(--text-subtle);
  line-height: 1.5;
}
.order-appeal-sub.surface-order-detail {
  font-size: var(--font-size-caption);
  margin: 12rpx 0 20rpx;
}
.order-appeal-sub.surface-result {
  font-size: var(--font-size-body);
  text-align: center;
  margin: 12rpx 0 var(--gap-md);
}
.chip-row {
  display: flex;
  flex-wrap: wrap;
  /* 2026-12-14 用户「筛选胶囊也等分」：与订单详情同口径，快捷原因两列等分 */
  gap: var(--gap-xs);
  margin-bottom: var(--gap-sm);
}
.reason-chip {
  flex: 1 1 calc(50% - 4rpx);
  min-width: 88rpx;
  /*
   * 热区/视觉分离（2026-12-15 回归修正）：胶囊视觉高度回到批次前（~52rpx），
   * 触控区由 ::after 向下外扩到 ≥88rpx——上一版直接 min-height:88rpx，6 枚三行把面板撑高约 114rpx。
   * 🔴 只向下扩：下排胶囊在 DOM 之后、绘制在上，向上扩会盖住上一排的可见区造成误触；
   * 向下扩时重叠区正好落在下排自己的可见区里，由后绘制的下排接管，点不到上排。
   */
  min-height: 52rpx;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  /* 🔴 必须 border-box：默认 content-box 时 basis 不含 1rpx 边框，两格实测 179×2+8 > 362
     ⇒ 每行只放得下一个，再被 flex-grow 拉成整行（2026-12-14 实测 6 个胶囊各 362 宽） */
  box-sizing: border-box;
  position: relative;
  text-align: center;
  padding: 10rpx 0;
  border-radius: var(--radius-pill);
  background: var(--color-border-subtle);
  color: var(--text-primary);
  font-size: var(--font-size-caption);
  border: 1rpx solid transparent;
}
.reason-chip::after {
  content: '';
  position: absolute;
  inset: 0 0 -36rpx 0;
}
.reason-chip:last-child:nth-child(2n + 1) {
  flex-grow: 0;
}
.reason-chip.on {
  background: #f9eded;
  color: var(--color-danger);
  border-color: #f2d6d6;
}
.field-label {
  display: block;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  margin-bottom: var(--gap-xs);
}
.field-label-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  margin-bottom: var(--gap-xs);
}
.field-label-row .field-label {
  margin-bottom: 0;
}
.reason-clear {
  color: var(--text-subtle);
  font-size: var(--font-size-caption);
  padding: 4rpx 12rpx;
  /* 2026-12-14 热区可证（清除按钮） */
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
  /*
   * 🔴 2026-12-15：必须定位。本按钮紧贴最后一行胶囊，它正上方约 20rpx 落在胶囊 ::after
   * （绝对定位）的热区里；静态定位的盒子绘制在所有定位元素之下，顶部会被吞掉点不中。
   */
  position: relative;
}
.order-appeal-input {
  width: 100%;
  box-sizing: border-box;
  font-size: var(--font-size-md);
  border-radius: var(--radius-control);
  padding: 20rpx;
}
.order-appeal-input.surface-order-detail {
  min-height: 140rpx;
  background: var(--page-bg);
  margin-bottom: var(--gap-sm);
}
.order-appeal-input.surface-result {
  min-height: 180rpx;
  background: var(--page-bg);
  border: 1rpx solid var(--color-border-subtle);
  margin-bottom: 20rpx;
}
.evidence-block {
  margin-bottom: 20rpx;
}
.evidence-label {
  display: block;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  margin-bottom: 12rpx;
}
.surface-result .evidence-label {
  color: var(--text-subtle);
  margin-bottom: 10rpx;
}
.evidence-row {
  display: flex;
  flex-wrap: wrap;
  gap: var(--gap-sm);
}
.surface-result .evidence-row {
  gap: 14rpx;
}
.evidence-item {
  position: relative;
}
.evidence-item.surface-order-detail {
  width: 140rpx;
  height: 140rpx;
}
.evidence-item.surface-result {
  width: 120rpx;
  height: 120rpx;
}
.evidence-img {
  border-radius: var(--radius-control);
  background: var(--color-border-subtle);
}
.evidence-img.surface-order-detail {
  width: 140rpx;
  height: 140rpx;
}
.evidence-img.surface-result {
  width: 120rpx;
  height: 120rpx;
  border-radius: var(--radius-tag);
}
.evidence-del {
  position: absolute;
  top: -8rpx;
  right: -8rpx;
  border-radius: 50%;
  background: var(--text-primary);
  color: var(--white);
  text-align: center;
}
/* 热区/视觉分离：本体 32/36rpx，可点范围扩到 88/92rpx（门禁口径 88rpx） */
.evidence-del::after {
  content: '';
  position: absolute;
  inset: -28rpx;
}
.evidence-del.surface-order-detail {
  width: 36rpx;
  height: 36rpx;
  line-height: 36rpx;
  font-size: var(--font-size-caption);
}
.evidence-del.surface-result {
  width: 32rpx;
  height: 32rpx;
  line-height: 32rpx;
  font-size: var(--font-size-sm);
}
.evidence-uploading {
  position: absolute;
  inset: 0;
  display: flex;
  align-items: center;
  justify-content: center;
  background: rgba(0, 0, 0, 0.45);
  color: var(--white);
}
.evidence-uploading.surface-order-detail {
  font-size: var(--font-size-sm);
  border-radius: var(--radius-control);
}
.evidence-uploading.surface-result {
  font-size: var(--font-size-xs);
  border-radius: var(--radius-tag);
}
.evidence-add {
  border: 2rpx dashed var(--card-border);
  color: var(--text-subtle);
  display: flex;
  align-items: center;
  justify-content: center;
}
.evidence-add.surface-order-detail {
  width: 140rpx;
  height: 140rpx;
  border-radius: var(--radius-control);
  font-size: var(--font-size-display);
}
.evidence-add.surface-result {
  width: 120rpx;
  height: 120rpx;
  border-radius: var(--radius-tag);
  font-size: var(--font-size-h2);
}
/*
 * 2026-12-17：order-appeal-cancel 手写 <text> 已收敛到 app-button text；本容器只承接原两态 margin。
 * （app-button 是 margin:0 且样式隔离，间距只能由外部容器给。）
 */
.order-appeal-cancel-wrap.surface-order-detail {
  margin-top: 20rpx;
}
.order-appeal-cancel-wrap.surface-result {
  margin-top: var(--gap-sm);
}
.appeal-promise {
  margin-bottom: var(--gap-sm);
  padding: 20rpx;
  border-radius: var(--radius-panel);
  background: var(--brand-soft);
  box-sizing: border-box;
}
.appeal-promise-text {
  display: block;
  font-size: var(--font-size-caption);
  color: var(--text-muted);
  line-height: 1.55;
}
.appeal-promise-link {
  display: flex;
  align-items: center;
  min-height: 88rpx;
  min-width: 88rpx;
  font-size: var(--font-size-body);
  color: var(--color-link);
}
</style>
