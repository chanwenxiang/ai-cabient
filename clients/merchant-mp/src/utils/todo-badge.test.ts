import { describe, expect, it, vi } from 'vitest';

const setTabBarBadge = vi.fn();
const removeTabBarBadge = vi.fn();
vi.stubGlobal('uni', { setTabBarBadge, removeTabBarBadge });

import { getLastAlertsTabBadge, setAlertsTabBadge } from './todo-badge';

describe('todo-badge 已发布角标共享', () => {
  it('首页发布的角标可被待办页读作部分失败下限', () => {
    setAlertsTabBadge(12);
    expect(getLastAlertsTabBadge()).toBe(12);
    expect(setTabBarBadge).toHaveBeenCalledWith({ index: 2, text: '12' });
  });

  it('全成功新计数覆盖旧值，异常值归零', () => {
    setAlertsTabBadge(5);
    expect(getLastAlertsTabBadge()).toBe(5);
    setAlertsTabBadge(Number.NaN);
    expect(getLastAlertsTabBadge()).toBe(0);
    expect(removeTabBarBadge).toHaveBeenCalledWith({ index: 2 });
  });
});
