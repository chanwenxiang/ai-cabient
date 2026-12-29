import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';
import { formatReplenishmentCount } from './replenishment-count';

/** M-18：首屏 100 条计数不得冒充待办/已完成总数。 */
describe('补货计数下限口径', () => {
  it('还有未加载页时显示 N+，加载完显示精确值', () => {
    expect(formatReplenishmentCount(100, true)).toBe('100+');
    expect(formatReplenishmentCount(0, true)).toBe('0+');
    expect(formatReplenishmentCount(37, false)).toBe('37');
    expect(formatReplenishmentCount(0, false)).toBe('0');
  });

  it('列表页头用下限文本且空态受 hasMore 守卫', () => {
    const list = readFileSync(
      new URL('../composables/useReplenishmentList.ts', import.meta.url),
      'utf8'
    );
    expect(list).toContain('pendingCountText');
    expect(list).toContain('formatReplenishmentCount(pendingCount.value, hasMoreTasks.value)');
    const page = readFileSync(
      new URL('../pages/replenishment/replenishment.vue', import.meta.url),
      'utf8'
    );
    expect(page).toContain('{{ pendingCountText }}');
    expect(page).toContain('{{ completedCountText }}');
    expect(page).toContain('pendingCount === 0 && !hasMoreTasks');
  });
});
