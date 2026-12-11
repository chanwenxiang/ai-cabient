/**
 * 「未登录暂存、登录后补发」的通用发送队列（展示位打点 / 设备推广位打点共用）。
 *
 * <p>为什么需要（2026-11-11 实证）：消费者端首屏渲染**早于** `App.onLaunch` 的
 * `await ensureConsumerAuth()` —— 首页弹窗走 `popups` 公开白名单，游客也拿得到数据，
 * 拿到即打点；此时 `POST /marketing/placement-events` 必然无凭证
 * （网关日志 `401 60B` = 后端「请先登录」，成对出现是因为旧请求层在无会话时也重放一次）。
 * 打点接口要求登录是**有意设计**（主体从登录态取，防匿名刷量），
 * 所以正确解法不是放行游客，而是把这几秒内的事件攒起来、登录成功后补发。</p>
 *
 * <p>边界：纯内存、FIFO、按事件去重、有上限。运行期重载即清空 —— 这批事件只服务
 * 「同一次冷启动的头几秒」，不做跨会话持久化（否则会拿旧曝光污染新会话的 ROI）。</p>
 *
 * <p>⚠️ 只适用于**打点**这类「过去发生过的事实」。拉内容（如 `screen-content`）不能走这里：
 * 内容是投放清单，几秒前的快照没有补发价值，正确做法是未登录不拉、登录后重拉。</p>
 */

export interface SendQueueDeps<V> {
  /** 当前是否已有登录态（决定「直发」还是「暂存」）。 */
  isLoggedIn: () => boolean;
  /** 真正发一次请求；抛出即视为失败。 */
  send: (item: V) => Promise<unknown>;
  /** 去重键：同键事件在补发里只算一次。 */
  keyOf: (item: V) => string;
  /** 发送失败留痕（打点永不打扰用户，但必须能在日志里看到丢了多少）。 */
  onSendError?: (item: V, err: unknown) => void;
  /** 队列上限，超出丢最旧的。 */
  maxSize?: number;
}

export interface SendQueue<V> {
  /** 有登录态直接发；没有就入队等补发。永不抛错、永不阻塞调用方。 */
  report: (item: V) => void;
  /** 登录成功后调用（已登录的 report 有积压时也会触发）：按入队顺序补发，成功一条出队一条；失败即停并保留剩余。 */
  flush: () => Promise<number>;
  pendingCount: () => number;
  clear: () => void;
}

export const DEFAULT_MAX_PENDING = 20;

export function createSendQueue<V>(deps: SendQueueDeps<V>): SendQueue<V> {
  const pending: V[] = [];
  const max = deps.maxSize && deps.maxSize > 0 ? deps.maxSize : DEFAULT_MAX_PENDING;
  /** 进行中的补发（用于「等补发完再发当前事件」的排序保证）。 */
  let flushing: Promise<number> | null = null;

  function sendNow(item: V) {
    deps.send(item).catch((err) => deps.onSendError?.(item, err));
  }

  /**
   * 按入队顺序补发：成功一条出队一条；失败即停并保留剩余。
   *
   * 未登录：不发（返回 0）。已有 flush 在跑：直接返回**同一个 Promise** —— 调用方
   * （尤其 report 里「先补发再发当前事件」）必须能等到这次补发真正结束。
   */
  function flushQueue(): Promise<number> {
    if (flushing) return flushing;
    if (!deps.isLoggedIn()) return Promise.resolve(0);
    const task = (async () => {
      let sent = 0;
      while (pending.length) {
        const item = pending[0];
        try {
          await deps.send(item);
          pending.shift();
          sent += 1;
        } catch (err) {
          // 保留队首：弱网/限流导致的失败不该把事件丢掉 —— 下次登录/续期（applyTokenSession）
          // 触发的 flush，或下一次已登录的 report（见下）会再试。
          deps.onSendError?.(item, err);
          break;
        }
      }
      return sent;
    })();
    flushing = task;
    // 🔴 清空必须挂在赋值**之后**：空队列时 task 同步跑完，若把 `flushing = null` 写在
    // task 体内的 finally，会先于 `flushing = task` 执行 ⇒ flushing 永远停在已完成的
    // Promise 上，此后所有补发都被当成「进行中」直接返回旧 Promise（2026-12-11 回归）。
    const clear = () => {
      if (flushing === task) flushing = null;
    };
    task.then(clear, clear);
    return task;
  }

  /** 入队（游客态暂存 / 补发失败时把当前事件排到队尾保序）：同键去重 + 上限丢最旧。 */
  function enqueue(item: V) {
    const key = deps.keyOf(item);
    if (pending.some((p) => deps.keyOf(p) === key)) return;
    pending.push(item);
    while (pending.length > max) pending.shift();
  }

  return {
    report(item) {
      if (deps.isLoggedIn()) {
        // 🔴 2026-12-10 审查 §14 P3：原先注释写「下次 report 再试」，但已登录时 report 只直发当前
        // 事件、不重放 pending ⇒ 上一次补发失败的事件会一直滞留到下次登录/续期（可能数小时）。
        // 有积压时先触发一次补发（flushQueue 自带互斥与失败即停，不会重发）。
        //
        // 2026-12-11 审阅 P2：原写法 `void flushQueue(); sendNow(item);` 因为 flushQueue 在
        // 首个 await 处让出，**只有队首**保证先发，pending[1..] 会被当前事件抢跑（注释却写
        // 「按入队顺序补发」）。改为等补发真正结束后再发当前事件；
        // 若补发因队首失败提前结束，当前事件必须继续排队，不能插到未发事件前面。
        if (pending.length || flushing) {
          void flushQueue().then(() => {
            if (pending.length) {
              enqueue(item);
              return;
            }
            sendNow(item);
          });
          return;
        }
        sendNow(item);
        return;
      }
      enqueue(item);
    },

    flush: flushQueue,

    pendingCount: () => pending.length,

    clear: () => {
      pending.length = 0;
    }
  };
}

// ── 展示位打点（首页 banner / 开门前弹窗 / 关门后弹窗） ──────────────────────

export interface PlacementEventBody {
  position: string;
  activityId?: number;
  campaignId?: number;
  assetId?: number;
  eventType: 'IMPRESSION' | 'CLICK';
}

/** 去重键：同一事件在「补发」里只算一次（服务端另有 60s 去重窗口兜底）。 */
export function placementEventKey(body: PlacementEventBody): string {
  return [
    body.position,
    body.activityId ?? '',
    body.campaignId ?? '',
    body.assetId ?? '',
    body.eventType
  ].join('|');
}

export function createPlacementEventQueue(deps: {
  isLoggedIn: () => boolean;
  send: (body: PlacementEventBody) => Promise<unknown>;
  onSendError?: (body: PlacementEventBody, err: unknown) => void;
  maxSize?: number;
}): SendQueue<PlacementEventBody> {
  return createSendQueue<PlacementEventBody>({
    isLoggedIn: deps.isLoggedIn,
    send: deps.send,
    keyOf: placementEventKey,
    onSendError: deps.onSendError,
    maxSize: deps.maxSize
  });
}

// ── 设备推广位打点（开门页 /devices/{id}/ad-play） ──────────────────────────

export interface AdPlayEventBody {
  deviceId: string;
  campaignId: number;
  assetId: number;
  eventType: 'IMPRESSION' | 'COMPLETE' | 'CLICK';
}

export function adPlayEventKey(body: AdPlayEventBody): string {
  return [body.deviceId, body.campaignId, body.assetId, body.eventType].join('|');
}

export function createAdPlayEventQueue(deps: {
  isLoggedIn: () => boolean;
  send: (body: AdPlayEventBody) => Promise<unknown>;
  onSendError?: (body: AdPlayEventBody, err: unknown) => void;
  maxSize?: number;
}): SendQueue<AdPlayEventBody> {
  return createSendQueue<AdPlayEventBody>({
    isLoggedIn: deps.isLoggedIn,
    send: deps.send,
    keyOf: adPlayEventKey,
    onSendError: deps.onSendError,
    maxSize: deps.maxSize
  });
}
