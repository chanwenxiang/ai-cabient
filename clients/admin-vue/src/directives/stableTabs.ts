import type { App, Directive, DirectiveBinding } from 'vue';

/**
 * `v-stable-tabs`：把 Element Plus tabs 的内容区高度**锁到各 pane 的最大高度**，消除切换抖动。
 *
 * 背景（2026-12-09 用户实测）：main.css 给 `.el-tabs__content` 设的 `min-height: 480px` 只是
 * 下限 —— 短 pane 被撑到 480、长 pane（700+）继续向下伸展，回切时又缩回 480，
 * 落差 = 长 − 480（注释自述「从 ~400px 压到 ~150px 内」）。且 LineRoutesView /
 * DeviceDetailView 两页的 el-tabs 不在 `.page-card > .el-card__body` 直层，
 * 连这条下限都命中不到，抖得更明显。
 *
 * 做法：
 *   1. 挂载时**一次性**测量全部 pane 的自然高度（隐藏 pane 临时 block 化测完即恢复），
 *      取最大值以内联 `min-height` 写回 `.el-tabs__content` ⇒ 首次进入就不抖；
 *   2. 之后进入「只增不减」：切 tab、内容尺寸变化时只读当前可见 pane 的高度，
 *      记录历史最大值并写回 ⇒ 切换固定内容的 pane 时高度恒定。
 *
 * 为什么「只读当前可见 pane」：隐藏 pane 的 `scrollHeight` 恒为 0，要测就得临时改样式；
 * 若在观察器生效期间反复改，会触发 ResizeObserver / MutationObserver 反向回调形成循环。
 * 一次性测量放在观察器建立之前，之后只读不写 DOM，结构性避免环。
 *
 * 内联样式优先级高于 main.css 的类选择器（规则未用 !important），故写回值必须**不低于**
 * 样式表给的 min-height —— 挂载时页面数据还没到（各页 onMounted 才 load），首测常只有
 * 工具栏+空态的 ~300px，直接写回就把 480 下限改小，2026-12-01 的防抖修复被回退。
 * 上限默认 {@link STABLE_TABS_MAX_HEIGHT} px，可用 `v-stable-tabs="{ max: 720 }"` 覆盖，
 * 防止极端长表把短 pane 撑出整屏空白（上限低于样式表下限时以下限为准）。
 *
 * 用法：
 *   <el-tabs v-model="tab" v-stable-tabs>...</el-tabs>
 *   <el-tabs v-model="tab" v-stable-tabs="{ max: 720 }">...</el-tabs>
 *
 * 只在「pane 内容异构」的多 tab 页面接入；按状态筛选同一张表的 `status-tabs` 页面
 * pane 是空 pane（内容在 tabs 之外），无需接入。
 */
export const STABLE_TABS_MAX_HEIGHT = 900;

/** 取有效高度里的最大值并夹到上限；无有效值返回 0（表示不写 min-height）。 */
export function stableTabsHeight(heights: number[], max = STABLE_TABS_MAX_HEIGHT): number {
  let best = 0;
  for (const h of heights) {
    if (Number.isFinite(h) && h > best) best = h;
  }
  return best > 0 ? Math.min(best, Math.max(0, max)) : 0;
}

interface StableTabsState {
  content: HTMLElement;
  panes: HTMLElement[];
  max: number;
  locked: number;
  floor: number;
  frame: number;
  resizeObserver?: ResizeObserver;
  mutationObserver?: MutationObserver;
  onWindowResize: () => void;
}

const states = new WeakMap<HTMLElement, StableTabsState>();

/** 隐藏 pane 的自然高度：临时 block 化并绝对定位，量完原样恢复（不触发 Vue 更新）。 */
function paneHeight(pane: HTMLElement, width: number): number {
  const isHidden =
    pane.style.display === 'none' ||
    (typeof getComputedStyle === 'function' && getComputedStyle(pane).display === 'none');
  if (!isHidden) return pane.scrollHeight;
  const prev = pane.getAttribute('style') || '';
  pane.style.cssText = `${prev};display:block;position:absolute;visibility:hidden;pointer-events:none;left:-9999px;top:0;width:${width}px`;
  const height = pane.scrollHeight;
  if (prev) pane.setAttribute('style', prev);
  else pane.removeAttribute('style');
  return height;
}

/** 样式表给内容区的 min-height（px）；内联写回值不得低于它。 */
function cssMinHeight(el: HTMLElement): number {
  if (typeof getComputedStyle !== 'function') return 0;
  const px = Number.parseFloat(getComputedStyle(el).minHeight);
  return Number.isFinite(px) && px > 0 ? px : 0;
}

function visibleHeight(state: StableTabsState): number {
  let best = 0;
  for (const pane of state.panes) {
    const hidden =
      pane.style.display === 'none' ||
      (typeof getComputedStyle === 'function' && getComputedStyle(pane).display === 'none');
    if (!hidden && pane.scrollHeight > best) best = pane.scrollHeight;
  }
  return best;
}

/** 一次性测全部 pane（含隐藏），只在观察器建立之前调用。 */
function measureAll(state: StableTabsState): number {
  const width = state.content.clientWidth;
  if (!width) return 0;
  return stableTabsHeight(
    state.panes.map((pane) => paneHeight(pane, width)),
    state.max
  );
}

function commit(state: StableTabsState, height: number) {
  if (!height) return;
  state.locked = Math.max(state.locked, Math.min(height, state.max));
  const next = `${Math.max(state.locked, state.floor)}px`;
  if (state.content.style.minHeight !== next) state.content.style.minHeight = next;
}

function scheduleVisibleMeasure(state: StableTabsState) {
  if (state.frame) return;
  state.frame = requestAnimationFrame(() => {
    state.frame = 0;
    commit(state, visibleHeight(state));
  });
}

function refreshPanes(state: StableTabsState) {
  state.panes = Array.from(state.content.querySelectorAll<HTMLElement>(':scope > .el-tab-pane'));
}

function teardown(el: HTMLElement) {
  const state = states.get(el);
  if (!state) return;
  if (state.frame) cancelAnimationFrame(state.frame);
  state.resizeObserver?.disconnect();
  state.mutationObserver?.disconnect();
  if (typeof window !== 'undefined') window.removeEventListener('resize', state.onWindowResize);
  states.delete(el);
}

function setup(el: HTMLElement, binding: DirectiveBinding<{ max?: number } | undefined>) {
  teardown(el);
  const content = el.querySelector<HTMLElement>('.el-tabs__content');
  if (!content) return;
  const panes = Array.from(content.querySelectorAll<HTMLElement>(':scope > .el-tab-pane'));
  if (panes.length < 2) return;

  const max = Number(binding.value?.max);
  const state: StableTabsState = {
    content,
    panes,
    max: Number.isFinite(max) && max > 0 ? max : STABLE_TABS_MAX_HEIGHT,
    locked: 0,
    floor: cssMinHeight(content),
    frame: 0,
    onWindowResize: () => scheduleVisibleMeasure(state)
  };
  states.set(el, state);

  // 先测后观察：一次性测量会临时改 pane 样式，此时尚无观察器，不会反噬
  commit(state, measureAll(state));

  if (typeof ResizeObserver !== 'undefined') {
    state.resizeObserver = new ResizeObserver(() => scheduleVisibleMeasure(state));
    state.resizeObserver.observe(content);
    for (const pane of panes) state.resizeObserver.observe(pane);
  }
  if (typeof MutationObserver !== 'undefined') {
    state.mutationObserver = new MutationObserver((records) => {
      const panesChanged = records.some(
        (record) => record.type === 'childList' && record.target === content
      );
      if (panesChanged) {
        refreshPanes(state);
        commit(state, measureAll(state));
      }
      scheduleVisibleMeasure(state);
    });
    state.mutationObserver.observe(content, {
      subtree: true,
      childList: true,
      attributes: true,
      attributeFilter: ['style', 'class']
    });
  }
  if (typeof window !== 'undefined') {
    window.addEventListener('resize', state.onWindowResize, { passive: true });
  }
  scheduleVisibleMeasure(state);
}

const stableTabs: Directive<HTMLElement, { max?: number } | undefined> = {
  mounted: (el, binding) => setup(el, binding),
  updated: (el, binding) => {
    const state = states.get(el);
    if (!state) return;
    const max = Number(binding.value?.max);
    state.max = Number.isFinite(max) && max > 0 ? max : STABLE_TABS_MAX_HEIGHT;
    scheduleVisibleMeasure(state);
  },
  unmounted: (el) => teardown(el)
};

export function setupStableTabs(app: App) {
  app.directive('stable-tabs', stableTabs);
}

export default stableTabs;
