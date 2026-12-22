<template>
  <view>
    <app-nav-bar title="商品采集" home-url="/pages/home/home" />
    <view class="page-body">
      <view class="card">
        <text class="label">商品条码</text>
        <view class="row">
          <!-- R2-B6：去掉 @blur 自动查 —— 该接口「首次查询会为未采集商品建采集任务」，
               文案明写「只限用户显式点击」，失焦触发等于替用户建了采集任务。 -->
          <input
            v-model="barCode"
            class="input"
            placeholder="扫描或输入条码"
            :disabled="submitting"
          />
          <!-- 2026-12-17 按钮收敛：.mini / .mini-ghost / .submit 裸 button → app-button。
               · 扫码/拍照原是 color-primary-soft 底 + brand-deep 字 ⇒ soft（浅底深青绿字，等价）；
                 查状态原是白底 + 描边 ⇒ outline。
               · 三枚都与输入框/文字同排 ⇒ :block="false"（原自适应宽）。
               · 原 :disabled 的忙碌态统一换成组件 loading（转圈 + 自动禁用，不再双写 disabled）。 -->
          <app-button
            variant="soft"
            :block="false"
            :loading="scanning || submitting"
            label="扫码"
            @click="scan"
          />
          <!-- 查状态与扫码同排（改前独占一行、贴左孤零零一个按钮） -->
          <app-button
            variant="outline"
            :block="false"
            :disabled="!barCode"
            label="查状态"
            @click="loadState"
          />
        </view>
        <text class="tip"
          >提示：点「查状态」会向将邑查询该条码状态（未采集商品会同时建立采集任务）；请确认状态后再拍摄。</text
        >
        <view v-if="state" class="meta">
          <text>当前状态：{{ stateLabel }}</text>
          <text v-if="state.nextAction">下一步：{{ jiangyiNextActionText(state.nextAction) }}</text>
          <text v-if="state.rejectCause" class="err">驳回原因：{{ state.rejectCause }}</text>
        </view>
        <text v-if="error" class="err">{{ error }}</text>
      </view>

      <view v-if="policy && showCaptureForm" class="card">
        <text class="label">拍摄须知（厂商审核按此判）</text>
        <view class="rules">
          <text class="rule">· 按下方角度提示逐张拍，共 {{ policy.shotCount }} 张</text>
          <text class="rule">· 商品直立居中、尽量占满画面（正放/倒置都要竖直摆）</text>
          <text class="rule">· 镜头与商品同高、正面平视，不要俯拍或仰拍</text>
          <text class="rule">· 背景统一干净（同一张白纸/纯色墙面，不要桌面杂物、键盘、包装）</text>
          <!-- 改前「光线均匀、避免阴影与强反光」与「避免强反光、遮挡和模糊」两条重复提强反光，合并成一条 -->
          <text class="rule">· 光线均匀，避免阴影、强反光、遮挡和模糊；一张图只拍一个商品</text>
          <text class="rule">· 必须实物现场拍摄，不能用网图或商品宣传图</text>
        </view>
        <text class="label">按顺序拍摄 {{ policy.shotCount }} 张</text>
        <view v-for="(hint, index) in policy.shotHints" :key="index" class="shot">
          <text class="shot-hint">{{ index + 1 }}. {{ hint }}</text>
          <image v-if="photos[index]" :src="photos[index]" class="thumb" mode="aspectFill" />
          <text v-else class="shot-empty">未拍摄</text>
          <app-button
            variant="soft"
            :block="false"
            :loading="picking"
            :label="photos[index] ? '重拍' : '拍照'"
            @click="take(index)"
          />
        </view>
        <!-- 提交审核 = 本页主行动 ⇒ primary（block 通栏）。
             :disabled（照片未拍齐）与 :loading（提交中）是**两个不同条件**，都保留。 -->
        <app-button
          class="submit-row"
          :disabled="!canSubmit"
          :loading="submitting"
          label="提交审核"
          @click="submit"
        />
        <text class="tip">照片必须是实物现场拍摄，不能用网图或宣传图</text>
      </view>

      <view v-else-if="stateQueried || policy" class="card">
        <text class="label">下一步指引</text>
        <text class="guide">{{ stateGuide }}</text>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, ref } from 'vue';
import { jiangyiStateText, jiangyiNextActionText } from '@aicabinet/shared-uni/format';
import { onLoad } from '@dcloudio/uni-app';
import { showError } from '@/utils/notify';
import {
  safeScanCodeWithReason,
  safeChooseImageWithReason,
  scanCodeErrorMessage,
  chooseImageErrorMessage
} from '@aicabinet/shared-uni/safe-uni-call';
import { assertLocalImageSize } from '@aicabinet/shared-uni/upload-limits';
import {
  fetchJiangyiCapturePolicy,
  fetchJiangyiCaptureState,
  submitJiangyiPhoneCapture,
  uploadJiangyiCapturePhoto,
  type JiangyiCapturePolicy,
  type JiangyiCaptureState
} from '@/utils/merchant-api';

const barCode = ref('');
const state = ref<JiangyiCaptureState | null>(null);
const policy = ref<JiangyiCapturePolicy | null>(null);
const photos = ref<string[]>([]);
const error = ref('');
const submitting = ref(false);
const picking = ref(false);
const scanning = ref(false);
/** 是否已对该条码完成过一次查状态（区分「未查」与「查无记录」）。 */
const stateQueried = ref(false);

/**
 * R12-MA-173：loadState 竞态守卫。
 * onLoad 与 scan() 可先后触发 loadState，若旧请求后返回，其 state 会覆盖新请求的结果。
 * 用递增序号 + 条码快照，只有最新请求才允许写入 state。
 */
let stateLoadSeq = 0;

const stateLabel = computed(() => jiangyiStateText(state.value?.jiangyiState));

/** 仅 NEED_PHONE / REJECTED 需要商户拍照；其余状态（READY 免采集/审核中/已通过等）只展示指引。 */
const showCaptureForm = computed(() => {
  const s = state.value?.jiangyiState;
  return s === 'NEED_PHONE' || s === 'REJECTED';
});

/** 按商品状态给出下一步指引，避免在不该拍的阶段误提交。 */
const stateGuide = computed(() => {
  if (!stateQueried.value) {
    return '请先输入或扫描条码并点击「查状态」，确认待手机采集后再拍摄。';
  }
  if (!state.value) {
    return '未查到该条码的将邑商品记录：请先在运营后台「将邑商品」页建档，并到「商品管理」挂接我方 SKU。';
  }
  switch (state.value.jiangyiState) {
    case 'READY':
      return '该商品已有识别资料（免采集），无需拍照。请由运营在设备详情「补货上架」提交该层库存，识别参数会自动下发就绪。';
    case 'NEW':
      return '该条码尚未在将邑建档：请先在运营后台「将邑商品」页建档，并到「商品管理」挂接我方 SKU 后再采集。';
    case 'REVIEWING':
      return '手机图审核中，请等待将邑审核结果；通过后由运营同步上架，无需重复提交。';
    case 'CABINET_PENDING':
      return '手机图已审核通过（可补货）：请由运营到设备详情「补货上架」提交该层库存；柜内采集为可选增强，由运营在后台操作。';
    case 'CABINET_REVIEWING':
      return '柜内图审核中，通过后识别参数会自动更新。';
    default:
      return '当前状态暂不需要手机采集，请等待运营处理或核对商品挂接。';
  }
});

/**
 * R2-B6：photos 属于**哪个条码**。换条码后必须重拍 —— 原实现只在 onLoad 初始化一次，
 * 换商品后上一件的实拍图仍留在槽里，会被提交成新条码的采集图（厂商按图学习 ⇒ 识别学错/审核驳回）。
 */
let photosForBarCode = '';

function resetPhotos(): void {
  photos.value = new Array(policy.value?.shotCount ?? 0).fill('');
  photosForBarCode = barCode.value.trim();
}

const canSubmit = computed(
  () =>
    !!policy.value &&
    photos.value.length === policy.value.shotCount &&
    photos.value.every((path) => !!path)
);

onLoad(async (query) => {
  const fromQuery = (query as Record<string, string> | undefined)?.barCode;
  if (fromQuery) {
    barCode.value = fromQuery;
  }
  try {
    policy.value = await fetchJiangyiCapturePolicy();
    resetPhotos();
    if (barCode.value) {
      await loadState();
    }
  } catch (e) {
    error.value = e instanceof Error ? e.message : '读取拍摄要求失败';
  }
});

async function loadState() {
  if (!barCode.value) {
    return;
  }
  const code = barCode.value.trim();
  // 条码变了 ⇒ 已拍的照片与状态不再属于这件商品，先清空再查状态
  if (photosForBarCode !== code) {
    resetPhotos();
    state.value = null;
    stateQueried.value = false;
  }
  const seq = ++stateLoadSeq;
  const requestedCode = code;
  error.value = '';
  try {
    const result = await fetchJiangyiCaptureState(code);
    // R12-MA-173：只有最新请求才写入 —— 防止 onLoad 与 scan 并发时旧响应覆盖新状态
    if (seq !== stateLoadSeq || requestedCode !== code) {
      return;
    }
    state.value = result;
    stateQueried.value = true;
  } catch (e) {
    if (seq !== stateLoadSeq || requestedCode !== code) {
      return;
    }
    state.value = null;
    error.value = e instanceof Error ? e.message : '查询商品状态失败';
  }
}

async function scan() {
  if (scanning.value) return;
  scanning.value = true;
  try {
    const scanned = await safeScanCodeWithReason();
    if (scanned.status === 'cancelled') return;
    if (scanned.status !== 'success' || !scanned.result) {
      error.value = scanCodeErrorMessage(scanned);
      showError(error.value);
      return;
    }
    barCode.value = scanned.result;
    await loadState();
  } finally {
    scanning.value = false;
  }
}

async function take(index: number) {
  if (picking.value) return;
  // R3-B-R3-2：手改条码不点「查状态」直接拍/提交的旁路 —— 槽里的照片还属于上一个条码。
  if (photosForBarCode !== barCode.value.trim()) resetPhotos();
  picking.value = true;
  try {
    const chosen = await safeChooseImageWithReason(1, {
      sizeType: ['compressed'],
      sourceType: ['camera', 'album']
    });
    if (chosen.status === 'cancelled') return;
    const path = chosen.paths[0];
    if (chosen.status !== 'success' || !path) {
      error.value = chooseImageErrorMessage(chosen, '拍照');
      showError(error.value);
      return;
    }
    photos.value[index] = path;
  } finally {
    picking.value = false;
  }
}

async function submit() {
  if (!barCode.value || !canSubmit.value) {
    return;
  }
  // R3-B-R3-2：条码与照片所属不一致（手改条码未重新拍摄）禁止提交 ——
  // 否则 A 商品实拍图会提交到 B 条码的厂商采集任务（识别学错/审核驳回）。
  if (photosForBarCode !== barCode.value.trim()) {
    resetPhotos();
    error.value = '条码已变更，请按新条码重新拍摄';
    return;
  }
  // MA-R3-3：进入提交即快照条码——上传在途期间输入框若被改动，后续照片与最终提交会落到
  // 新条码（A 商品实拍图被当成 B 商品的采集图）。全程只用快照值，并禁用输入框/扫码。
  const code = barCode.value.trim();
  submitting.value = true;
  error.value = '';
  try {
    // R-18：上传前先做本地大小预检，避免超大图传到一半才被后端拒绝。
    for (const path of photos.value) {
      await assertLocalImageSize(path);
    }
    const imageUrls: string[] = [];
    for (const path of photos.value) {
      imageUrls.push(await uploadJiangyiCapturePhoto(code, path));
    }
    state.value = await submitJiangyiPhoneCapture(code, imageUrls);
    stateQueried.value = true;
    uni.showToast({ title: '已提交，等待将邑审核', icon: 'none' });
    // 提交成功后清空：下一件商品从零开始拍，不会误把上一件的图带进去
    resetPhotos();
  } catch (e) {
    error.value = e instanceof Error ? e.message : '提交失败';
  } finally {
    submitting.value = false;
  }
}
</script>

<style scoped>
.page-body {
  padding: var(--gap-md);
}
.card {
  margin-bottom: var(--gap-md);
}
.label {
  display: block;
  font-size: 28rpx;
  color: var(--text-primary);
  margin-bottom: var(--gap-sm);
}
.rules {
  margin-bottom: var(--gap-md);
  padding: var(--gap-sm) var(--gap-md);
  background: var(--color-primary-soft);
  border-radius: var(--radius-control);
}
.rule {
  display: block;
  font-size: 24rpx;
  line-height: 34rpx;
  color: var(--color-text-secondary);
}
.row {
  display: flex;
  align-items: center;
  gap: var(--gap-xs);
  margin-bottom: var(--gap-sm);
}
.input {
  flex: 1;
  min-width: 0;
  border: 1rpx solid var(--color-border);
  border-radius: var(--radius-control);
  padding: 12rpx var(--gap-sm);
  font-size: 28rpx;
  /* 2026-12-08 支付宝原生 input 怪癖统一显式化（index 搜索框白带同因）：
     原生层默认白底 + 默认高度会溢出容器，无显式声明的 input 一律补齐。 */
  background: var(--card-bg);
  min-height: 88rpx;
  box-sizing: border-box;
}
/* 2026-12-17：.mini / .mini-ghost / .submit 已随四枚按钮收敛到 app-button 删除（模板无引用）。
   主按钮的上边距改挂在宿主上（宿主默认 inline，纵向 margin 不生效 ⇒ 显式 display:block）。 */
.submit-row {
  display: block;
  margin-top: var(--gap-md);
  /* 门禁量宿主类：补显式热区（内部 lg 按钮 88rpx，宿主同高、满宽） */
  width: 100%;
  min-height: 88rpx;
}
.meta {
  display: flex;
  flex-direction: column;
  gap: var(--gap-xs);
  font-size: 26rpx;
  color: var(--text-muted);
}
.shot {
  display: flex;
  align-items: center;
  gap: var(--gap-sm);
  padding: var(--gap-sm) 0;
  border-bottom: 1rpx solid var(--color-border-subtle);
}
.shot-hint {
  flex: 1;
  font-size: 26rpx;
  color: var(--text-primary);
}
.shot-empty {
  font-size: 24rpx;
  color: var(--text-subtle);
}
.thumb {
  width: 96rpx;
  height: 96rpx;
  border-radius: var(--radius-tag);
  background: var(--surface-muted);
}
/* 2026-12-17：.submit 已随「提交审核」收敛到 app-button primary 删除（见上方 .submit-row）。 */
.tip {
  display: block;
  margin-top: var(--gap-sm);
  font-size: 24rpx;
  color: var(--text-subtle);
}
.err {
  color: var(--danger);
  font-size: 26rpx;
}
.guide {
  display: block;
  font-size: 26rpx;
  line-height: 38rpx;
  color: var(--text-primary);
}
</style>
