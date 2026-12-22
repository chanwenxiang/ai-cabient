<template>
  <view class="app-nav-holder" :style="holderStyle">
    <view class="app-nav" :style="wrapStyle">
      <view class="app-nav-row" :style="rowStyle">
        <view
          v-if="!hideBack && !nativeBack"
          class="app-nav-back"
          hover-class="app-nav-back-hover"
          role="button"
          aria-label="返回"
          @click="onBack"
        >
          <view class="app-nav-arrow app-icon app-icon--back" aria-hidden="true" />
        </view>
        <view
          v-else-if="showHomeFallback"
          class="app-nav-back"
          hover-class="app-nav-back-hover"
          role="button"
          aria-label="回到首页"
          @click="onBack"
        >
          <text class="app-nav-home-text">首页</text>
        </view>
        <view v-else class="app-nav-back" aria-hidden="true" />
        <text
          class="app-nav-title"
          :style="{
            color: color,
            lineHeight: rowStyle.height,
            paddingLeft: titlePad,
            paddingRight: titlePad
          }"
          >{{ title }}</text
        >
        <view
          class="app-nav-side"
          :style="{ minWidth: sidePad, height: rowStyle.height, paddingRight: sidePad }"
        >
          <slot name="right" />
        </view>
      </view>
    </view>
  </view>
</template>

<script setup lang="ts">
import { computed } from 'vue';
import { readNavMetrics } from '@aicabinet/shared-uni/status-bar';
import { navigateBackOrHome } from '@aicabinet/shared-uni/navigate-back';

const props = withDefaults(
  defineProps<{
    title?: string;
    bg?: string;
    color?: string;
    /** 无历史栈时回落的首页路径（各端默认不同，由本地副本覆写） */
    homeUrl?: string;
    /** Tab 页「我的」等：不要返回键，标题仍按胶囊等宽留白居中 */
    hideBack?: boolean;
  }>(),
  {
    title: '',
    bg: 'var(--nav-bar-bg, #ffffff)',
    // 小程序内联 style 对 CSS 变量偶发解析失败，标题会掉成正文色；默认用实色深字（白导航）
    // 顶栏改品牌绿后标题必须是白字（内联 style 对 CSS 变量偶发解析失败，故用实色）
    color: '#ffffff',
    homeUrl: '/pages/index/index',
    hideBack: false
  }
);

/**
 * 支付宝原生标题栏的「返回」按钮**始终展示且不支持隐藏**（官方《导航栏使用须知》：
 * 返回 = 展示规则「始终展示」/ 去除或隐藏「不支持」；仅「返回首页」可用 my.hideBackHome 去掉）。
 * 页面再自绘一个就会出现「白色原生键 + 深色自绘键」斜向叠加（2026-12-05 用户实测多页复现），
 * 故支付宝端只保留原生键；仍渲染空的 .app-nav-back 占位，维持标题居中所需的左侧留白。
 */
let nativeBack = false;
// #ifdef MP-ALIPAY
nativeBack = true;
// #endif

/**
 * F-15：支付宝端栈底/直达页原生返回可能不可用，此时补一个自绘「首页」入口兜底。
 */
const stackDepth = typeof getCurrentPages === 'function' ? getCurrentPages().length : 0;
const showHomeFallback = computed(() => nativeBack && !props.hideBack && stackDepth <= 1);

const nav = readNavMetrics();

/**
 * 文档流里的占位：顶栏在小程序端固定定位后，由它顶出等高的空间，页面内容不下坠也不上窜。
 * 底色与顶栏同源（props.bg）：平时被顶栏完全盖住；下拉刷新时正文整体下移而 fixed 顶栏钉在原地
 * （开发者工具实测：占位下移 50px、顶栏 top 恒为 0），透明占位会在顶栏与正文之间露出一条页面底色，
 * 同色占位则看起来是顶栏被下拉「拉长」。
 */
const holderStyle = computed(() => ({ height: `${nav.total}px`, background: props.bg }));

const wrapStyle = computed(() => ({
  background: props.bg,
  color: props.color,
  paddingTop: `${nav.paddingTop}px`,
  boxSizing: 'border-box' as const,
  width: '100%'
}));

const rowStyle = computed(() => ({
  height: `${nav.rowHeight}px`
}));

const sidePad = `${nav.sideMin}px`;

/**
 * 标题两侧留白**必须等宽**：标题是 absolute left:0/right:0 + text-align:center，
 * 左右 padding 不等 ⇒ 文字中心离屏幕中线偏移 (右-左)/2。历史上左固定 52px、右为
 * sidePad（胶囊避让≈90~102px），标题被整体推左 ≈25px，各页面标题表现为「不居中」。
 * 取两侧较大者做等宽留白，既不压胶囊也不偏左。
 */
const titlePad = computed(() => `${Math.max(52, nav.sideMin)}px`);

function onBack() {
  navigateBackOrHome(props.homeUrl);
}
</script>

<script lang="ts">
export default {
  name: 'AppNavBar',
  options: { virtualHost: true, styleIsolation: 'apply-shared' }
};
</script>

<style scoped>
.app-nav-holder {
  width: 100%;
  flex-shrink: 0;
}
.app-nav {
  position: relative;
  z-index: 20;
  width: 100%;
  margin: 0;
  /* 胶囊几何失败时也不能塌成 0 高，否则搜索会顶进微信胶囊 */
  min-height: 76px;
  /* 品牌绿顶栏（2026-11-02 用户要求：两端统一绿色，避免白底观感寡淡） */
  background: var(--brand, #0d9488);
  color: #ffffff;
  border-bottom: 1rpx solid rgba(255, 255, 255, 0.12);
}
/*
 * 小程序端顶栏固定在视口顶部（自定义导航栏的通行做法：fixed + 等高占位 .app-nav-holder）。
 * 原先的 position: relative 让顶栏随页面一起滚走：长页滚动后正文穿进状态栏与胶囊区，
 * 标题被裁、返回键被顶出屏幕（2026-12-05 UI 审查 P0，两端 55 页共用本组件）。
 * H5 保持文档流：桌面端「手机框」模式下 fixed 会相对浏览器窗口而不是手机框定位。
 */
/* #ifndef H5 */
.app-nav {
  position: fixed;
  top: 0;
  left: 0;
  right: 0;
}
/* #endif */
/* #ifdef H5 */
.app-nav-holder {
  /* H5 顶栏留在文档流里（见上），自身已占位，外层不再占高 */
  display: contents;
}
/* #endif */
.app-nav-row {
  position: relative;
  padding: 0 8px;
  display: flex;
  align-items: center;
  justify-content: space-between;
  box-sizing: border-box;
}
.app-nav-back,
.app-nav-side {
  min-width: 44px;
  display: flex;
  align-items: center;
  flex-shrink: 0;
  z-index: 1;
}
.app-nav-back {
  justify-content: center;
  height: 100%;
  /* 2026-12-14 热区可证：min-width 原写 44px 判据不认（只认 rpx），补显式两轴 */
  min-width: 88rpx;
  min-height: 88rpx;
  box-sizing: border-box;
}
.app-nav-side {
  justify-content: flex-end;
  /*
   * 插槽内容必须避让微信胶囊按钮。
   * 胶囊占据右上角 menu.left→winW（实测 390 宽机：296→382），而 sidePad = winW-menu.left+8。
   * 若只给 min-width: sidePad 并把内容 flex-end 对齐，内容会贴到导航栏右缘(382) —— 整段压在胶囊下面
   * （nearby 的「刷新」实测 left=356，完全落在 296→382 内）。
   * 故：flex:1 撑满返回键右侧的全部空间，再用 padding-right: sidePad 把内容推到胶囊左缘之前。
   */
  flex: 1;
}
/* 与共享 .app-icon--back 对齐，保留尺寸以贴近系统返回键 */
.app-nav-arrow {
  width: 11px;
  height: 11px;
  margin-left: 4px;
  border-left-width: 2.5px;
  border-bottom-width: 2.5px;
  color: #0f172a;
}
.app-nav-back-hover {
  opacity: 0.6;
}
.app-nav-home-text {
  display: flex;
  align-items: center;
  justify-content: center;
  height: 100%;
  font-size: 15px;
  font-weight: 600;
  color: inherit;
  padding: 0 6px;
}
.app-nav-title {
  position: absolute;
  left: 0;
  right: 0;
  text-align: center;
  font-size: 17px;
  font-weight: 600;
  color: #0f172a;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  pointer-events: none;
  /* 左右留白由内联 titlePad 等宽设置（避让返回键 + 微信胶囊），此处不得单边硬编码 */
  box-sizing: border-box;
}
</style>
