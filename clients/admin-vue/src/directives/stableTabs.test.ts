import { describe, expect, it } from 'vitest';
import { STABLE_TABS_MAX_HEIGHT, stableTabsHeight } from './stableTabs';

/**
 * `v-stable-tabs` 的高度判定。
 *
 * 回归重点：
 * - 取「最大 pane 高度」，不是最小/平均——取小了照样抖，取平均会让长 pane 溢出。
 * - 无效值（0 / NaN / 负数）必须被忽略，否则隐藏 pane 量出 0 会把下限压没。
 * - 必须夹上限，避免极端长表把短 pane 撑出整屏空白。
 */
describe('stableTabsHeight', () => {
  it('取各 pane 的最大高度', () => {
    expect(stableTabsHeight([200, 712, 480])).toBe(712);
  });

  it('忽略 0 / 负数 / NaN', () => {
    expect(stableTabsHeight([0, -40, Number.NaN, 360])).toBe(360);
  });

  it('全部无效时返回 0（不写 min-height）', () => {
    expect(stableTabsHeight([])).toBe(0);
    expect(stableTabsHeight([0, Number.NaN])).toBe(0);
  });

  it('超过上限时夹到上限', () => {
    expect(stableTabsHeight([1200], 900)).toBe(900);
    expect(stableTabsHeight([1200])).toBe(STABLE_TABS_MAX_HEIGHT);
  });

  it('自定义上限生效（含 0 上限的兜底）', () => {
    expect(stableTabsHeight([800], 720)).toBe(720);
    expect(stableTabsHeight([800], 0)).toBe(0);
  });
});
