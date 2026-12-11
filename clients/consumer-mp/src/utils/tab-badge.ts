/**
 * tabBar 未读角标（2026-10-14 审计补齐）：merchant 端早有 todo-badge，
 * consumer 端此前没有——消息中心入口在「我的」，未读时 tabBar 无任何提示。
 *
 * 策略：登录态下拉 /member/notifications/unread-count，**「我的」tab 只亮纯红点**
 * （2026-12-09 用户拍板：未读数字归属「消息中心」入口，tabBar 上挂 26 这种数字
 * 没有语义位置——数字移到「我的」页消息中心菜单行的 badge）；本函数返回 count
 * 供页面消费。未登录/请求失败静默清除。onShow 触发，switchTab 切页即刷新。
 */
import { consumerApi, isConsumerLoggedIn } from '@/utils/consumer-api';

/** pages.json tabBar 顺序：0=首页(购物) 1=订单 2=我的 */
const MINE_TAB_INDEX = 2;
let inflight: Promise<number> | null = null;

/**
 * @returns 未读数（未登录/请求失败返回 0）
 *
 * 🔴 2026-12-10 审查 §14 P3：原先并发调用直接 `return 0`（`refreshing` 闩），
 * 而 `mine.vue` 用返回值渲染消息中心未读数 ⇒ 首页 onShow 刚发起刷新、用户立刻切到「我的」时，
 * 第二次调用命中闩直接拿到 0，页面未读数显示 0 / 角标消失，而 tabBar 红点由在途那次点亮
 * ⇒ 两处口径不一致。现改为**复用在途 Promise**：并发调用方拿到同一个结果。
 */
export function refreshMineTabBadge(): Promise<number> {
  if (inflight) return inflight;
  inflight = runRefresh().finally(() => {
    inflight = null;
  });
  return inflight;
}

async function runRefresh(): Promise<number> {
  try {
    if (!isConsumerLoggedIn()) {
      uni.hideTabBarRedDot({ index: MINE_TAB_INDEX });
      return 0;
    }
    const { count } = await consumerApi.notificationUnreadCount();
    const n = Number(count) || 0;
    if (n > 0) {
      uni.showTabBarRedDot({ index: MINE_TAB_INDEX });
    } else {
      uni.hideTabBarRedDot({ index: MINE_TAB_INDEX });
    }
    return n;
  } catch {
    /* 角标是提示性 UI，任何失败静默清除即可，不影响功能 */
    try {
      uni.hideTabBarRedDot({ index: MINE_TAB_INDEX });
    } catch {
      /* ignore */
    }
    return 0;
  }
}
