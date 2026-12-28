import { ref } from 'vue';
import { formatError } from '@aicabinet/shared-uni/format';
import { isMpAuthFailure } from '@aicabinet/shared-uni/request';
import {
  isNetworkishErrorMessage,
  pollDurationExceeded,
  pollErrorMessage
} from '@/utils/landing-session';

/**
 * C13 切四：会话轮询的「调度壳」（从 pages/index/index.vue 搬移；设计契约见下）。
 *
 * ## 设计契约（切四设计先行结论，2026-10-01）
 *
 * **composable 拥有**（与资金无关的调度语义）：
 * - 单会话单轮询窗口：start() 幂等（先 stop 重启）；同一会话到总时长上限后停表并标记
 *   `pollCappedSessionId`，同会话不再重燃（C2）；
 * - 防并发堆积（pollInFlight）；
 * - 失败连击与弱网文案升级（pollFailStreak/pollError，POLL_FAIL_WARN_AT 语义不变）；
 * - 手动刷新（refreshNow：guard + 成功 toast 回调）。
 * - 2026-10-20 接口层审计增补：失败指数退避（2s→4s→…上限 30s，成功复位）；
 *   鉴权失效（401 且刷新失败）直接停表，不再 2s 硬打 401 至时长上限。
 *
 * **页面保留**（onTick 回调，资金/结算语义不搬）：getSession、applySessionView、
 * 购物车联动、finishSession 结算、abort 清理——即 `classifyPollSessionState` 的
 * 分支处理全部留在页面；onTick 抛错 = 本次失败（由本壳记账），成功返回 = 清零。
 *
 * 🔴 行为保持约定：原页内实现 tickPoll/pollSessionOnce 的 try/catch 边界与
 * `立即拉一次` 启动语义逐行等价；stop 名称保持 startPoll/stopPoll/refreshSessionNow，
 * 页面调用点零改动。
 */
export interface SessionPollOptions {
  /** 当前会话 id（响应式取值）；空 = 不轮询。 */
  getSessionId: () => string | null;
  /** 单次轮询：拉会话→应用视图→处理 finish/abort（内部可调用返回的 stopPoll）。抛错=失败。 */
  onTick: () => Promise<void>;
  /** 轮询间隔 ms（原 SESSION_POLL_MS）。 */
  pollMs: number;
  /** 连续失败多少次后文案升级（原 POLL_FAIL_WARN_AT）。 */
  failWarnAt: number;
  /** 轮询总时长到期（C2）：停表后由页面提示并引导去订单页。 */
  onCapped: () => void;
  /** 手动刷新成功且无错误时的提示（原 showSuccess('状态已更新')）。 */
  onRefreshOk?: () => void;
}

/**
 * 单拍结果三态（2026-12-10 F2）：
 * - `ran`：本拍真正执行（成功或可恢复失败）——循环继续；
 * - `skipped`：被 in-flight 去重跳过（并发的手动刷新 / 上一拍未归）——**循环必须继续**，但调用方不得当成功；
 * - `stopped`：无会话 / 时长封顶 / 鉴权失效——循环退出。
 */
export type TickOutcome = 'ran' | 'skipped' | 'stopped';

export function useSessionPoll(options: SessionPollOptions) {
  const pollError = ref('');
  const pollRefreshing = ref(false);
  /** 10 分钟封顶后置真：页面据此渲染常驻恢复入口（继续刷新 / 查看订单）。 */
  const pollCapped = ref(false);

  let pollTimer: ReturnType<typeof setTimeout> | null = null;
  let wakeSleep: (() => void) | null = null;
  let pollInFlight = false;
  let pollStartedAt = 0;
  let pollCappedSessionId = '';
  let pollFailStreak = 0;
  /** 调度循环存活标记：stopPoll 置 false 后循环自然退出（2026-10-20 接口层审计改为退避调度）。 */
  let pollLoopActive = false;
  /**
   * 调度代数：每次 startPoll 自增。循环与「立即拉一次」的续循环判定都要比对**自己那一代**，
   * 否则「旧循环还在等一拍 in-flight tick、新 startPoll 又被判成可续循环」会叠出双循环。
   * 2026-12-10 F2：旧实现靠「被 in-flight 跳过就返回 false」来规避双循环，
   * 代价是并发刷新把循环整个打死（见 tickPoll 注释）。
   */
  let pollGeneration = 0;

  function stopPoll() {
    pollLoopActive = false;
    // 若正睡在退避间隔上：唤醒使其立刻退出，避免悬挂协程
    if (wakeSleep) {
      wakeSleep();
      wakeSleep = null;
    }
  }

  function sleepMs(ms: number): Promise<void> {
    return new Promise((resolve) => {
      pollTimer = setTimeout(resolve, ms);
      wakeSleep = () => {
        if (pollTimer != null) {
          clearTimeout(pollTimer);
          pollTimer = null;
        }
        resolve();
      };
    });
  }

  /**
   * 退避调度：连续失败时按 2^n 递增间隔（上限 30s），成功即回原频率。
   * 弱网/鉴权失效场景不再以固定频率硬打（接口层审计 高-4）。
   */
  async function scheduleLoop(generation: number) {
    while (pollLoopActive && generation === pollGeneration) {
      const delay =
        pollFailStreak > 0
          ? Math.min(options.pollMs * 2 ** Math.min(pollFailStreak, 4), 30_000)
          : options.pollMs;
      await sleepMs(delay);
      if (!pollLoopActive || generation !== pollGeneration) return;
      const outcome = await tickPoll();
      // 'stopped' = 无会话 / 封顶 / 鉴权失效：循环必须退出。
      // 'skipped' = 另一拍在途（如用户点了「刷新状态」）：**循环必须继续**——
      // 2026-12-10 F2：旧实现把 skipped 当成「不再续循环」，且没有任何人重启，
      // 于是手动刷新与在途 tick 并发一次，轮询就永久停摆（关门永不识别、不弹账单）。
      if (outcome === 'stopped' || !pollLoopActive || generation !== pollGeneration) return;
    }
  }

  function startPoll() {
    const sessionId = options.getSessionId();
    if (sessionId && pollCappedSessionId === sessionId) return;
    stopPoll();
    pollCapped.value = false;
    pollError.value = '';
    pollFailStreak = 0;
    pollStartedAt = Date.now();
    // 立即拉一次，避免弱网下再等一个 interval 才知道状态；
    // 续循环由代数（pollGeneration）而非「本拍是否执行」判定：双循环由代数互斥，
    // 被 in-flight 跳过时仍然要把循环拉起来（旧实现靠 false 规避双循环，代价是轮询打死）。
    pollLoopActive = true;
    const generation = ++pollGeneration;
    void tickPoll().then((outcome) => {
      if (outcome !== 'stopped' && pollLoopActive && generation === pollGeneration) {
        void scheduleLoop(generation);
      }
    });
  }

  /**
   * 单次会话轮询：防并发堆积；连续失败升级弱网文案；C2 总时长到期停表转订单页。
   *
   * 返回值三态（2026-12-10 F2）：
   * - `ran`：本拍真正执行（成功或可恢复失败）⇒ 循环继续；
   * - `skipped`：被 in-flight 去重跳过（并发的手动刷新/上一拍未归）⇒ **循环继续**，但调用方不得把它当成功；
   * - `stopped`：无会话 / 时长封顶 / 鉴权失效 ⇒ 循环退出。
   */
  async function tickPoll(): Promise<TickOutcome> {
    const sessionId = options.getSessionId();
    if (!sessionId) return 'stopped';
    if (pollInFlight) return 'skipped';
    if (pollStartedAt > 0 && pollDurationExceeded(pollStartedAt)) {
      pollCappedSessionId = sessionId;
      pollCapped.value = true;
      stopPoll();
      options.onCapped();
      return 'stopped';
    }
    pollInFlight = true;
    try {
      await options.onTick();
      pollFailStreak = 0;
      pollError.value = '';
      return 'ran';
    } catch (e) {
      pollFailStreak += 1;
      // 登录态已失效（401 且刷新失败）⇒ 停表：再打只会持续 401 空转
      // （接口层审计 高-2：原实现最长 10 分钟硬打 401）
      if (isMpAuthFailure(e)) {
        stopPoll();
        pollError.value = '登录已失效，请重新进入开门流程';
        return 'stopped';
      }
      pollError.value = pollErrorMessage(
        pollFailStreak,
        isNetworkishErrorMessage(formatError(e)),
        formatError(e),
        options.failWarnAt
      );
      return 'ran';
    } finally {
      pollInFlight = false;
    }
  }

  /**
   * 手动刷新。**只在真正跑了一拍且无错误时**才报「状态已更新」——
   * 被 in-flight 去重跳过时既没拉数据也没失败，旧实现照样弹成功 toast（假绿）。
   */
  async function refreshSessionNow() {
    if (!options.getSessionId() || pollRefreshing.value) return;
    pollRefreshing.value = true;
    try {
      // C-02：封顶后用户主动点「继续刷新」→ 重置 10 分钟窗口并重新拉起轮询循环
      // （封顶只约束自动轮询节奏，不应否决用户的显式恢复动作）。
      if (pollCapped.value) {
        pollCapped.value = false;
        pollCappedSessionId = '';
        pollStartedAt = Date.now();
        pollFailStreak = 0;
        pollError.value = '';
        stopPoll();
        pollLoopActive = true;
        const generation = ++pollGeneration;
        const outcome = await tickPoll();
        if (outcome !== 'stopped' && pollLoopActive && generation === pollGeneration) {
          if (outcome === 'ran' && !pollError.value) options.onRefreshOk?.();
          void scheduleLoop(generation);
        }
        return;
      }
      const outcome = await tickPoll();
      if (outcome === 'ran' && !pollError.value) {
        options.onRefreshOk?.();
      }
    } finally {
      pollRefreshing.value = false;
    }
  }

  return { pollError, pollCapped, pollRefreshing, startPoll, stopPoll, refreshSessionNow };
}
