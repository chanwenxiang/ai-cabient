<template>
  <!-- 遮罩关闭：同 AppSheet，uni-app H5 下 `@click.self` 不触发，用普通 `@click`
       （内层 `.confirm-card` 已 `@click.stop`，语义等价）。 -->
  <view
    v-if="visible"
    class="confirm-mask"
    role="dialog"
    aria-modal="true"
    :aria-label="title"
    data-testid="confirm-dialog"
    @click="onCancel"
    @touchmove.stop.prevent
  >
    <!-- 卡片只是点击吸收层，不能报 role=button（整卡会被读屏当成一个按钮，内嵌按钮语义全乱） -->
    <view role="presentation" class="confirm-card" @click.stop>
      <text class="confirm-title">{{ title }}</text>
      <text class="confirm-body">{{ content }}</text>
      <view
        v-if="rememberLabel"
        class="confirm-remember"
        role="checkbox"
        :aria-label="rememberLabel"
        :aria-checked="rememberChecked"
        data-testid="confirm-remember"
        @click.stop="emit('update:rememberChecked', !rememberChecked)"
      >
        <text class="remember-box">{{ rememberChecked ? '☑' : '☐' }}</text>
        <text>{{ rememberLabel }}</text>
      </view>
      <!--
        2026-12-17 按钮收敛：confirm-btn 裸 button → app-button（ghost 取消 / primary 确定）。
        · 默认 block=true：本区 flex 行，两按钮等分（原 flex:1）。
        · 原 .ok 的 linear-gradient(135deg, brand, brand) 是两端同色的退化渐变 = 纯 brand，primary 等价。
        · 2026-12-17 语义补全：新增 tone prop——破坏性确认（停售/重启/取消补货/删除）传 tone="danger"，
          确认键走红色 danger；普通确认仍 primary（青绿）。绿色确认用于危险动作是语义错误。
      -->
      <view class="confirm-actions">
        <app-button
          variant="ghost"
          :aria-label="cancelText"
          data-testid="confirm-cancel"
          :label="cancelText"
          :disabled="acted"
          @click.stop="onCancel"
        />
        <app-button
          :variant="tone === 'danger' ? 'danger' : 'primary'"
          :aria-label="confirmText"
          data-testid="confirm-ok"
          :label="confirmText"
          :disabled="acted"
          @click.stop="onConfirm"
        />
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { ref, watch } from 'vue';

const props = withDefaults(
  defineProps<{
    visible: boolean;
    title: string;
    content: string;
    confirmText?: string;
    cancelText?: string;
    tone?: 'default' | 'danger';
    rememberLabel?: string;
    rememberChecked?: boolean;
  }>(),
  {
    confirmText: '确定',
    cancelText: '取消',
    tone: 'default',
    rememberChecked: false
  }
);

const emit = defineEmits<{
  confirm: [];
  cancel: [];
  'update:rememberChecked': [boolean];
}>();

/**
 * 防连点：破坏性确认连点会重复 emit，父页可能重复提交。
 * 只锁短窗（800ms）而非整段展示——父页校验失败保持弹窗打开时，按钮要能恢复。
 */
const acted = ref(false);
let actedTimer: ReturnType<typeof setTimeout> | null = null;
watch(
  () => props.visible,
  (visible) => {
    if (visible) acted.value = false;
  }
);

function act(kind: 'confirm' | 'cancel') {
  if (acted.value) return;
  acted.value = true;
  if (actedTimer) clearTimeout(actedTimer);
  actedTimer = setTimeout(() => {
    acted.value = false;
  }, 800);
  // 分支调用而非 emit(kind)：defineEmits 重载签名不接受联合事件名（vue-tsc TS2769）
  if (kind === 'confirm') emit('confirm');
  else emit('cancel');
}

function onConfirm() {
  act('confirm');
}

function onCancel() {
  act('cancel');
}
</script>

<style scoped>
.confirm-mask {
  position: fixed;
  inset: 0;
  z-index: 10050;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 48rpx;
  background: rgba(15, 23, 42, 0.62);
  box-sizing: border-box;
  /* 2026-12-14 热区可证：满屏遮罩补显式两轴（height:% 判据不认，用 min-height） */
  width: 100%;
  min-height: 88rpx;
  pointer-events: auto;
}
.confirm-card {
  width: 100%;
  max-width: 620rpx;
  padding: 36rpx var(--gap-lg) 28rpx;
  border-radius: var(--radius-card);
  background: var(--card-bg);
  box-shadow: 0 24rpx 48rpx rgba(15, 23, 42, 0.18);
  /* 2026-12-14 热区可证（卡片整体可点，实际高度远超 88rpx） */
  min-height: 88rpx;
}
.confirm-title {
  display: block;
  color: var(--text-primary);
  font-size: var(--font-size-xl);
  font-weight: 700;
}
.confirm-body {
  display: block;
  margin-top: var(--gap-sm);
  color: var(--text-muted);
  font-size: var(--font-size-body);
  line-height: 1.55;
  white-space: pre-wrap;
}
.confirm-remember {
  display: flex;
  align-items: flex-start;
  gap: 12rpx;
  margin-top: 20rpx;
  padding: var(--gap-sm) 14rpx;
  border-radius: var(--radius-control);
  background: var(--page-bg);
  color: var(--text-muted);
  font-size: var(--font-size-caption);
  /* 2026-12-14 热区可证（整行可点） */
  min-width: 88rpx;
  min-height: 88rpx;
  line-height: 1.45;
}
.remember-box {
  flex-shrink: 0;
  color: var(--brand);
  font-size: var(--font-size-md);
}
.confirm-actions {
  display: flex;
  gap: var(--gap-sm);
  margin-top: var(--gap-lg);
}
/* 恢复原 .confirm-btn 的 flex:1 等分：app-button 宿主是 flex item，默认 flex:0 1 auto（内容宽），
   block=true 只让内部按钮填满宿主、宿主仍内容宽 ⇒ 文案长度不同就参差。用 tag 选择器不新增 class。 */
.confirm-actions app-button {
  flex: 1 1 0;
}
/* 2026-12-17：.confirm-btn / .cancel / .ok 已随按钮收敛到 app-button 删除（模板无引用）。 */
</style>
