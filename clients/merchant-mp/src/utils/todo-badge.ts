function setTabBadge(index: number, count: number) {
  try {
    if (count > 0) {
      uni.setTabBarBadge({
        index,
        text: count > 99 ? '99+' : String(count)
      });
    } else {
      uni.removeTabBarBadge({ index });
    }
  } catch {
    /* H5 / non-tab context */
  }
}

/**
 * 本次运行已对外发布的待办角标（模块级，跨 Tab 页共享）。
 * 待办页首次加载若部分数据源失败，页面内 previousBadge 从 0 起算会把
 * 首页已发布的角标因少报下调；以此为下限才不静默少报。
 */
let lastAlertsBadgeCount = 0;

export function getLastAlertsTabBadge(): number {
  return lastAlertsBadgeCount;
}

/** 待办未办结数 → 「待办」Tab（index 2）角标。 */
export function setAlertsTabBadge(count: number) {
  lastAlertsBadgeCount = Number.isFinite(count) ? Math.max(0, Math.floor(count)) : 0;
  setTabBadge(2, lastAlertsBadgeCount);
}

/**
 * 消息未读数 → 「我的」Tab（index 3）角标（2026-12-24 体验审查）。
 * 消息中心不是 Tab 页，入口在「我的」；未读与待办未办结分开计数、互不混数
 * （待办挂 index 2、本函数挂 index 3）。
 */
export function setMessagesTabBadge(count: number) {
  setTabBadge(3, Number.isFinite(count) ? Math.max(0, Math.floor(count)) : 0);
}
