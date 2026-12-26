<template>
  <view v-if="scrollable" class="wx-tabs-shell">
    <scroll-view
      class="wx-tabs wx-tabs--scroll"
      scroll-x
      :show-scrollbar="false"
      :scroll-into-view="scrollInto"
      scroll-with-animation
      @scroll="onScroll"
    >
      <view
        v-for="item in items"
        :id="tabDomId(item.key)"
        :key="item.key"
        class="wx-tab"
        :class="{ active: isActive(item.key) }"
        role="button"
        :aria-label="tabAriaLabel(item)"
        @click="onPick(item.key)"
      >
        <text class="wx-tab-label">{{ item.label }}</text>
        <text
          v-if="item.badge"
          class="wx-tab-badge"
          :class="{ 'is-alert': item.badgeTone === 'alert' }"
          >{{ item.badge }}</text
        >
        <view class="wx-tab-ink" />
      </view>
    </scroll-view>
    <!-- 右缘渐隐：只在本行确有标签被右边缘裁住时出现，提示「右边还能滑」。
         滚到底 / 本来就放得下就不画，避免对着空白处渐隐。 -->
    <view v-if="edgeFade" class="wx-tabs-edge" aria-hidden="true" />
  </view>
  <view v-else class="wx-tabs wx-tabs--equal">
    <view
      v-for="item in items"
      :key="item.key"
      class="wx-tab"
      :class="{ active: isActive(item.key) }"
      role="button"
      :aria-label="tabAriaLabel(item)"
      @click="onPick(item.key)"
    >
      <text class="wx-tab-label">{{ item.label }}</text>
      <text
        v-if="item.badge"
        class="wx-tab-badge"
        :class="{ 'is-alert': item.badgeTone === 'alert' }"
        >{{ item.badge }}</text
      >
      <view class="wx-tab-ink" />
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed, getCurrentInstance, nextTick, onMounted, ref, watch } from 'vue';

export type UnderlineTabItem = {
  key: string;
  label: string;
  badge?: string | number;
  /**
   * 计数语义（2026-12-14）：默认中性——数量是「有几条」，不是告警。
   * 原先统一红底白字，柜机页「全部 1 / 离线 1 / 停售 1」看着像三条告警。
   * 只有「未读 / 待处理」这类真告警才传 alert。
   */
  badgeTone?: 'normal' | 'alert';
  /** 屏幕阅读器用的全称。页签为了排进等分格会收短 label，无障碍名不该跟着丢字。 */
  ariaLabel?: string;
};

const props = withDefaults(
  defineProps<{
    items: UnderlineTabItem[];
    value?: string | number;
    /** auto：≤5 项均分，更多横滑 */
    layout?: 'auto' | 'equal' | 'scroll';
  }>(),
  {
    items: () => [],
    value: '',
    layout: 'auto'
  }
);

const emit = defineEmits<{
  change: [key: string];
}>();

const scrollable = computed(() => {
  if (props.layout === 'scroll') return true;
  if (props.layout === 'equal') return false;
  return props.items.length > 5;
});

const scrollInto = computed(() => tabDomId(String(props.value ?? '')));

function tabDomId(key: string) {
  const safe = String(key || 'all').replace(/[^a-zA-Z0-9_-]/g, '_');
  return `wx-tab-${safe}`;
}

function isActive(key: string) {
  return String(key) === String(props.value ?? '');
}

/** 读屏名带上徽标数与选中态：此前只报 label，「待处理 3」与当前页签都听不出来。 */
function tabAriaLabel(item: UnderlineTabItem) {
  const base = item.ariaLabel || item.label;
  const badge = item.badge ? `，${item.badge} 条` : '';
  const active = isActive(item.key) ? '，已选中' : '';
  return `${base}${badge}${active}`;
}

function onPick(key: string) {
  if (isActive(key)) return;
  emit('change', key);
}

/**
 * 右缘渐隐开关（2026-12-05 UI 审查：订单页第 5 个标签只露半个字、看不出右边还能滑）。
 * 判据是实测：最后一个标签的右缘超出本行可视右缘 ⇒ 画；否则不画。
 * 挂载后与标签项数变化时量一次；滚动中节流重量（120ms），滚到底自然消失。
 * 量不到节点（极端时序 / 平台差异）时按「有被裁风险」处理——照画，宁多勿漏。
 */
const edgeFade = ref(false);
const instance = getCurrentInstance();
let measureTimer: ReturnType<typeof setTimeout> | null = null;

function measureEdge() {
  measureTimer = null;
  const query = instance?.proxy
    ? uni.createSelectorQuery().in(instance.proxy)
    : uni.createSelectorQuery();
  query.select('.wx-tabs--scroll').boundingClientRect();
  query.selectAll('.wx-tab').boundingClientRect();
  query.exec((res) => {
    const box = res?.[0];
    const tabs = Array.isArray(res?.[1]) ? res[1] : [];
    if (!box || !tabs.length) {
      edgeFade.value = scrollable.value;
      return;
    }
    const last = tabs[tabs.length - 1];
    edgeFade.value = Number(last.right) > Number(box.right) + 1;
  });
}

function scheduleMeasure() {
  if (measureTimer) return;
  measureTimer = setTimeout(measureEdge, 120);
}

function onScroll() {
  scheduleMeasure();
}

onMounted(() => {
  void nextTick(measureEdge);
});
watch(
  () => [props.items.length, scrollable.value],
  () => {
    void nextTick(measureEdge);
  }
);
</script>

<style scoped>
.wx-tabs-shell {
  position: relative;
  width: 100%;
}
.wx-tabs-edge {
  position: absolute;
  top: 0;
  right: 0;
  width: 88rpx;
  height: 88rpx;
  background: linear-gradient(to right, transparent, var(--card-bg));
  pointer-events: none;
}
.wx-tabs {
  width: 100%;
  background: var(--card-bg, #fff);
  border-bottom: 1rpx solid var(--card-border, #e8eeea);
  /* 2026-10-28：tabs 与下方列表/内容贴在一起（此前无下边距），补下边距全局修复 */
  margin-bottom: var(--gap-sm);
  box-sizing: border-box;
}
.wx-tabs--scroll {
  height: 88rpx;
  white-space: nowrap;
}
.wx-tabs--scroll::-webkit-scrollbar {
  display: none;
  width: 0;
  height: 0;
}
.wx-tabs--equal {
  display: flex;
  flex-direction: row;
  align-items: stretch;
  min-height: 88rpx;
}
.wx-tab {
  position: relative;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  height: 88rpx;
  /* 2026-12-14 热区可证：页签宽度由内容撑开，补 min-width */
  min-width: 88rpx;
  box-sizing: border-box;
  padding: 0 28rpx;
  vertical-align: top;
  box-sizing: border-box;
}
.wx-tabs--equal .wx-tab {
  flex: 1;
  min-width: 0;
  display: flex;
  padding: 0 12rpx;
}
.wx-tab-label {
  /* 2026-11-02 全局观感：标签从「纯文字」改胶囊，选中态给淡色底，比下划线更清晰 */
  padding: 10rpx var(--gap-md);
  border-radius: 999rpx;
  font-size: var(--font-size-lg, 30rpx);
  line-height: 1.2;
  color: var(--text-muted, #64748b);
  font-weight: 400;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.wx-tab.active .wx-tab-label {
  color: var(--brand, #0d9488);
  font-weight: 600;
  background: var(--brand-soft, #f0fdfa);
  color: var(--brand, #0d9488);
}
.wx-tab-badge {
  margin-left: var(--gap-xs);
  min-width: 28rpx;
  height: 28rpx;
  padding: 0 var(--gap-xs);
  border-radius: 28rpx;
  /* 2026-12-14：默认中性灰底（数量），不再一律用告警红 */
  background: var(--page-bg, #f5f6f8);
  color: var(--text-muted, #64748b);
  font-size: 20rpx;
  line-height: 28rpx;
  text-align: center;
  flex-shrink: 0;
}
/* 真告警（未读 / 待处理）才用红底白字 */
.wx-tab-badge.is-alert {
  background: var(--danger, #b91c1c);
  color: #fff;
}
.wx-tab-ink {
  position: absolute;
  left: 50%;
  bottom: 0;
  width: 40rpx;
  height: 6rpx;
  margin-left: -20rpx;
  border-radius: 6rpx;
  background: transparent;
}
.wx-tab.active .wx-tab-ink {
  display: none;
}
</style>
