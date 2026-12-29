/**
 * tabBar 未读角标（2026-10-14 审计补齐）：merchant 端早有 todo-badge，
 * consumer 端此前没有——消息中心入口在「我的」，未读时 tabBar 无任何提示。
 *
 * 策略：登录态下拉 /member/notifications/unread-count，**「我的」tab 只亮纯红点**
 * （2026-12-09 用户拍板：未读数字归属「消息中心」入口，tabBar 上挂 26 这种数字
 * 没有语义位置——数字移到「我的」页消息中心菜单行的 badge）；本函数返回 count
 * 供页面消费。未登录清除；请求失败保留上次红点/计数（W-14）。onShow 触发。
 */
import { consumerApi, getConsumerUserId, isConsumerLoggedIn } from '@/utils/consumer-api';

/** pages.json tabBar 顺序：0=首页(购物) 1=订单 2=我的 */
const MINE_TAB_INDEX = 2;
let inflight: Promise<number> | null = null;
/** 在途请求归属账号：换号后不得把旧账号 Promise/计数返给新账号（2026-12-29）。 */
let inflightUserId = '';
let lastKnownUnread = 0;
/** 上次计数归属用户：换号后失败保留不得把上一账号未读串给新账号（W-14）。 */
let lastKnownUserId = '';

/**
 * @returns 未读数（未登录返回 0；请求失败保留同账号上次计数，W-14）
 *
 * 🔴 2026-12-10 审查 §14 P3：原先并发调用直接 `return 0`（`refreshing` 闩），
 * 而 `mine.vue` 用返回值渲染消息中心未读数 ⇒ 首页 onShow 刚发起刷新、用户立刻切到「我的」时，
 * 第二次调用命中闩直接拿到 0，页面未读数显示 0 / 角标消失，而 tabBar 红点由在途那次点亮
 * ⇒ 两处口径不一致。现改为**复用在途 Promise**：并发调用方拿到同一个结果。
 */
export function refreshMineTabBadge(): Promise<number> {
  const userId = getConsumerUserId();
  if (inflight && inflightUserId === userId) return inflight;
  if (inflight) {
    // 旧账号请求在途时换号：等它落定后为新账号重新拉，不复用旧结果。
    return inflight.catch(() => 0).then(() => refreshMineTabBadge());
  }
  inflightUserId = userId;
  inflight = runRefresh().finally(() => {
    inflight = null;
    inflightUserId = '';
  });
  return inflight;
}

async function runRefresh(): Promise<number> {
  const userId = getConsumerUserId();
  if (userId !== lastKnownUserId) {
    lastKnownUnread = 0;
    lastKnownUserId = userId;
  }
  try {
    if (!isConsumerLoggedIn()) {
      lastKnownUnread = 0;
      lastKnownUserId = '';
      uni.hideTabBarRedDot({ index: MINE_TAB_INDEX });
      return 0;
    }
    const { count } = await consumerApi.notificationUnreadCount();
    const n = Number(count) || 0;
    // 请求期间换号：结果属旧账号，不落计数、不点红点、也不返给新账号调用方
    if (getConsumerUserId() !== userId) {
      if (lastKnownUserId === userId) {
        lastKnownUnread = 0;
        lastKnownUserId = '';
      }
      return 0;
    }
    lastKnownUnread = n;
    if (n > 0) {
      uni.showTabBarRedDot({ index: MINE_TAB_INDEX });
    } else {
      uni.hideTabBarRedDot({ index: MINE_TAB_INDEX });
    }
    return n;
  } catch {
    // 请求期间换号：旧账号失败保留不得串给新账号。
    if (getConsumerUserId() !== userId) {
      if (lastKnownUserId === userId) {
        lastKnownUnread = 0;
        lastKnownUserId = '';
      }
      return 0;
    }
    // W-14：请求失败不等于未读为 0——保留上次红点与计数，不静默清掉。
    return lastKnownUnread;
  }
}
