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

/** 待办未办结数 → 「待办」Tab（index 2）角标。 */
export function setAlertsTabBadge(count: number) {
  setTabBadge(2, count);
}

/**
 * 消息未读数 → 「我的」Tab（index 3）角标（2026-12-24 体验审查）。
 * 消息中心不是 Tab 页，入口在「我的」；未读与待办未办结分开计数、互不混数
 * （待办挂 index 2、本函数挂 index 3）。
 */
export function setMessagesTabBadge(count: number) {
  setTabBadge(3, count);
}
