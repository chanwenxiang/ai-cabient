import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';
import { useSessionPoll } from './use-session-poll';

/**
 * 会话轮询调度壳判据（C13 切四）。
 * 全部用假定时器验，不碰网络；onTick 由测试注入模拟成功/失败。
 * 文案断言钉 pollErrorMessage/localizeApiMessage 的现状（经 formatError 本地化）。
 */
describe('useSessionPoll', () => {
  beforeEach(() => {
    vi.useFakeTimers();
  });
  afterEach(() => {
    vi.useRealTimers();
  });

  function setup(onTick: () => Promise<void>, failWarnAt = 3) {
    const onCapped = vi.fn();
    const onRefreshOk = vi.fn();
    const poll = useSessionPoll({
      getSessionId: () => 'S-1',
      onTick,
      pollMs: 1000,
      failWarnAt,
      onCapped,
      onRefreshOk
    });
    return { poll, onCapped, onRefreshOk };
  }

  it('start 立即拉一次；成功清空错误', async () => {
    const onTick = vi.fn().mockResolvedValue(undefined);
    const { poll } = setup(onTick);
    poll.startPoll();
    await vi.runOnlyPendingTimersAsync();
    // 立即拉一次 + pending 的首个 interval 触发（sinon 语义：pending 即触发一次）
    expect(onTick).toHaveBeenCalledTimes(2);
    expect(poll.pollError.value).toBe('');
    poll.stopPoll();
  });

  it('start 幂等：重复调用只保留一个定时器（每次 start 立即重拉一次）', async () => {
    const onTick = vi.fn().mockResolvedValue(undefined);
    const { poll } = setup(onTick);
    poll.startPoll();
    poll.startPoll();
    await vi.runOnlyPendingTimersAsync();
    expect(onTick).toHaveBeenCalledTimes(2);
    await vi.advanceTimersByTimeAsync(2000);
    // 两个周期各 1 次（无叠雪球）
    expect(onTick).toHaveBeenCalledTimes(4);
    poll.stopPoll();
  });

  it('onTick 抛错：失败有可见文案；连续网络错误升级 warnAt 文案；失败后指数退避', async () => {
    const onTick = vi
      .fn()
      .mockRejectedValueOnce(new Error('boom')) // 非网络：本地化兜底文案
      .mockRejectedValue(new Error('timeout of 8000ms exceeded')); // 网络
    const { poll } = setup(onTick, 3);
    poll.startPoll();
    await vi.runOnlyPendingTimersAsync();
    expect(poll.pollError.value).not.toBe('');

    // 2026-10-20 退避语义：第 1 次失败后间隔翻倍（pollMs*2），pending sleep 触发第 2 次
    // 失败 → streak=2（< warnAt）：网络波动短文案
    expect(poll.pollError.value).toBe('网络波动，正在重试…');
    // 第 3 次失败需再等 pollMs*4（2^2 倍退避）：streak=3（≥ warnAt）升级长文案
    await vi.advanceTimersByTimeAsync(4000);
    expect(poll.pollError.value).toBe(
      '网络不稳定，正在自动重试。可点「刷新会话状态」或检查网络后再试。'
    );
    poll.stopPoll();
  });

  it('总时长到期：停表 + onCapped + 同会话不再重燃', async () => {
    const onTick = vi.fn().mockResolvedValue(undefined);
    const { poll, onCapped } = setup(onTick);
    poll.startPoll();
    // 10 分钟（SESSION_POLL_MAX_DURATION_MS）后触发封顶
    await vi.advanceTimersByTimeAsync(10 * 60 * 1000 + 1000);
    expect(onCapped).toHaveBeenCalledTimes(1);
    const callsAtCap = onTick.mock.calls.length;

    // 同会话再 start 不重燃
    poll.startPoll();
    await vi.advanceTimersByTimeAsync(3000);
    expect(onTick.mock.calls.length).toBe(callsAtCap);
  });

  it('C-02 封顶后提供继续刷新：重置窗口并恢复轮询，不再永久停在旧状态', async () => {
    const onTick = vi.fn().mockResolvedValue(undefined);
    const { poll, onCapped } = setup(onTick);
    poll.startPoll();
    await vi.advanceTimersByTimeAsync(10 * 60 * 1000 + 1000);
    expect(onCapped).toHaveBeenCalledTimes(1);
    expect(poll.pollCapped.value).toBe(true);
    const callsAtCap = onTick.mock.calls.length;

    await poll.refreshSessionNow();
    expect(poll.pollCapped.value).toBe(false);
    expect(onTick.mock.calls.length).toBe(callsAtCap + 1);
    // 循环已重新拉起：继续走时间会再有轮询
    await vi.advanceTimersByTimeAsync(1500);
    expect(onTick.mock.calls.length).toBeGreaterThan(callsAtCap + 1);
    poll.stopPoll();
  });

  it('鉴权失效：立即停表不再 401 空转（接口层审计 2026-10-20 高-2）', async () => {
    const onTick = vi
      .fn()
      .mockRejectedValue(
        Object.assign(new Error('登录已失效'), { status: 401, code: 'UNAUTHORIZED' })
      );
    const { poll, onCapped } = setup(onTick);
    poll.startPoll();
    await vi.runOnlyPendingTimersAsync();
    // 仅首发 1 次：鉴权失败即刻停表，退避循环不再续
    expect(onTick).toHaveBeenCalledTimes(1);
    expect(poll.pollError.value).toBe('登录已失效，请重新进入开门流程');
    // 推进远超任何退避间隔：不应再有请求
    await vi.advanceTimersByTimeAsync(60_000);
    expect(onTick).toHaveBeenCalledTimes(1);
    // 非 C2 封顶路径：不触发 onCapped
    expect(onCapped).not.toHaveBeenCalled();
  });

  it('refreshNow：成功回调一次；进行中防重入', async () => {
    let release!: () => void;
    const gate = new Promise<void>((r) => (release = r));
    const onTick = vi.fn().mockImplementation(() => gate);
    const { poll, onRefreshOk } = setup(onTick);
    const first = poll.refreshSessionNow();
    const second = poll.refreshSessionNow(); // 进行中 ⇒ 直接返回
    release();
    await Promise.all([first, second]);
    expect(onTick).toHaveBeenCalledTimes(1);
    expect(onRefreshOk).toHaveBeenCalledTimes(1);
  });

  // ── 2026-12-10 消费者端审查 F2（P1）：并发刷新不得打死轮询循环 ──────────────

  it('F2：循环那一拍被并发刷新占用时，循环继续（不再永久停摆）', async () => {
    let releaseRefresh!: () => void;
    const refreshGate = new Promise<void>((r) => (releaseRefresh = r));
    const onTick = vi
      .fn()
      .mockResolvedValue(undefined)
      .mockImplementationOnce(() => Promise.resolve()) // 首发 tick：立即成功 → 循环启动
      .mockImplementationOnce(() => refreshGate); // 手动刷新那一拍：挂在途
    const { poll } = setup(onTick);
    poll.startPoll();
    await vi.advanceTimersByTimeAsync(0); // 首发 tick 落定，循环进入 sleep(pollMs)
    const refreshing = poll.refreshSessionNow(); // 用户点「刷新状态」→ 该拍在途
    await vi.advanceTimersByTimeAsync(1000); // 循环定时器到点：这一拍被 in-flight 跳过
    const callsAfterSkip = onTick.mock.calls.length;
    releaseRefresh();
    await refreshing;
    await vi.advanceTimersByTimeAsync(3000);
    // 旧实现：循环在「被跳过」那一拍直接 return 且无人重启 ⇒ 之后一拍都没有（关门永不识别）
    expect(onTick.mock.calls.length).toBeGreaterThan(callsAfterSkip + 1);
    poll.stopPoll();
  });

  it('F2：被 in-flight 去重跳过时不弹「状态已更新」（旧实现假绿）', async () => {
    let release!: () => void;
    const gate = new Promise<void>((r) => (release = r));
    const onTick = vi.fn().mockImplementation(() => gate);
    const { poll, onRefreshOk } = setup(onTick);
    poll.startPoll(); // tick 在途
    const refreshing = poll.refreshSessionNow(); // 跳过：既没拉数据也没失败
    release();
    await refreshing;
    expect(onRefreshOk).not.toHaveBeenCalled();
    poll.stopPoll();
  });

  it('F2：连续 startPoll 只保留一个循环（代数互斥，不叠发）', async () => {
    const onTick = vi.fn().mockResolvedValue(undefined);
    const { poll } = setup(onTick);
    poll.startPoll();
    poll.startPoll(); // 首发 tick 仍在途时再 start
    await vi.runOnlyPendingTimersAsync();
    const afterStart = onTick.mock.calls.length;
    await vi.advanceTimersByTimeAsync(3000);
    // 单循环 3s 约 3 拍；双循环会到 6 拍左右
    expect(onTick.mock.calls.length - afterStart).toBeGreaterThanOrEqual(2);
    expect(onTick.mock.calls.length - afterStart).toBeLessThanOrEqual(4);
    poll.stopPoll();
  });
});
