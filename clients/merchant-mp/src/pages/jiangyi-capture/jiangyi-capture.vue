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
          <button size="mini" class="mini" :disabled="scanning || submitting" @click="scan">
            {{ scanning ? '扫码中…' : '扫码' }}
          </button>
          <!-- 查状态与扫码同排（改前独占一行、贴左孤零零一个按钮） -->
          <button
            size="mini"
            class="mini mini-ghost"
            :disabled="!barCode"
            @click="loadState"
          >
            查状态
          </button>
        </view>
        <view v-if="state" class="meta">
          <text>当前状态：{{ stateLabel }}</text>
          <text v-if="state.nextAction">下一步：{{ jiangyiNextActionText(state.nextAction) }}</text>
          <text v-if="state.rejectCause" class="err">驳回原因：{{ state.rejectCause }}</text>
        </view>
        <text v-if="error" class="err">{{ error }}</text>
      </view>

      <view v-if="policy" class="card">
        <text class="label">拍摄须知（厂商审核按此判）</text>
        <view class="rules">
          <text class="rule"
            >· 按下方角度提示逐张拍，共 {{ policy.shotCount }} 张（正放 4 面 + 倒置 4 面）</text
          >
          <text class="rule">· 商品直立居中、尽量占满画面（正放/倒置都要竖直摆）</text>
          <text class="rule">· 镜头与商品同高、正面平视，不要俯拍或仰拍</text>
          <text class="rule">· 背景统一干净（同一张白纸/纯色墙面，不要桌面杂物、键盘、包装）</text>
          <!-- 改前「光线均匀、避免阴影与强反光」与「避免强反光、遮挡和模糊」两条重复提强反光，合并成一条 -->
          <text class="rule"
            >· 光线均匀，避免阴影、强反光、遮挡和模糊；一张图只拍一个商品</text
          >
          <text class="rule">· 必须实物现场拍摄，不能用网图或商品宣传图</text>
        </view>
        <text class="label">按顺序拍摄 {{ policy.shotCount }} 张</text>
        <view v-for="(hint, index) in policy.shotHints" :key="index" class="shot">
          <text class="shot-hint">{{ index + 1 }}. {{ hint }}</text>
          <image v-if="photos[index]" :src="photos[index]" class="thumb" mode="aspectFill" />
          <text v-else class="shot-empty">未拍摄</text>
          <button size="mini" class="mini" :disabled="picking" @click="take(index)">
            {{ picking ? '选图中…' : photos[index] ? '重拍' : '拍照' }}
          </button>
        </view>
        <button class="submit" :disabled="!canSubmit || submitting" @click="submit">
          {{ submitting ? '提交中…' : '提交审核' }}
        </button>
        <text class="tip">照片必须是实物现场拍摄，不能用网图或宣传图</text>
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

/**
 * R12-MA-173：loadState 竞态守卫。
 * onLoad 与 scan() 可先后触发 loadState，若旧请求后返回，其 state 会覆盖新请求的结果。
 * 用递增序号 + 条码快照，只有最新请求才允许写入 state。
 */
let stateLoadSeq = 0;

const stateLabel = computed(() => jiangyiStateText(state.value?.jiangyiState));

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
  // 条码变了 ⇒ 已拍的照片不再属于这件商品，先清空再查状态
  if (photosForBarCode !== code) resetPhotos();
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
    const imageUrls: string[] = [];
    for (const path of photos.value) {
      imageUrls.push(await uploadJiangyiCapturePhoto(code, path));
    }
    state.value = await submitJiangyiPhoneCapture(code, imageUrls);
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
/* 热区按三端统一判据钉死（check:mp-touch-target-ratchet：短边 88rpx，两边都要能算出来） */
.mini {
  margin: 0;
  min-width: 136rpx;
  height: 88rpx;
  min-height: 88rpx;
  line-height: 88rpx;
  box-sizing: border-box;
  padding: 0 20rpx;
  font-size: 26rpx;
  border-radius: var(--radius-btn);
  background: var(--color-primary-soft);
  color: var(--brand-deep);
}
.mini-ghost {
  min-width: 136rpx;
  height: 88rpx;
  min-height: 88rpx;
  background: var(--card-bg);
  color: var(--text-muted);
  border: 1rpx solid var(--color-border);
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
.submit {
  margin-top: var(--gap-md);
  width: 100%;
  height: 88rpx;
  min-height: 88rpx;
  line-height: 88rpx;
  box-sizing: border-box;
  /* 主行动点用品牌青（改前是微信绿 --brand-wx，与全端主色不一致） */
  background: var(--brand);
  color: var(--white);
  font-size: 30rpx;
  border-radius: var(--radius-btn);
}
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
</style>
