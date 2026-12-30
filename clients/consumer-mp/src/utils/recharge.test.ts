import { beforeEach, describe, expect, it, vi } from 'vitest';

/**
 * 消费者端审查 F4（P1，2026-12-10）：支付宝小程序内充值的返回语义。
 *
 * 成因：`runAlipayMiniRecharge` 是 `my.tradePay` + `pollRechargePaid` **轮询到 PAID 之后**才返回，
 * 但三处调用方（开门抽屉 / 我的 / 充值页）按「H5 跳收银台、到账靠异步通知」的旧语义处理
 * `mode === 'live'`：提示“已跳转支付宝”并直接 return ⇒ 余额与记录不刷新，
 * 抽屉里 `payReady` 仍 false，用户会以为没充上而**重复充值**。
 *
 * 判据：MP live 路径返回 `settled: true`；mock 路径同样 `settled: true`；
 * 轮询到 CANCELLED/REFUNDED 仍按失败抛出（不得伪装成已到账）。
 */

const H = vi.hoisted(() => ({
  createRechargePrepay: vi.fn(),
  createMockRecharge: vi.fn(),
  getRechargeOrder: vi.fn(),
  confirmMockRecharge: vi.fn(),
  tradePay: vi.fn(),
  showSuccess: vi.fn(),
  showError: vi.fn(),
  getConsumerUserId: vi.fn(() => '')
}));

vi.mock('@/utils/consumer-api', () => ({
  getConsumerUserId: H.getConsumerUserId,
  consumerApi: {
    createRechargePrepay: H.createRechargePrepay,
    createMockRecharge: H.createMockRecharge,
    getRechargeOrder: H.getRechargeOrder,
    confirmMockRecharge: H.confirmMockRecharge
  }
}));

vi.mock('@/utils/notify', () => ({ showSuccess: H.showSuccess, showError: H.showError }));

vi.mock('@aicabinet/shared-uni/runtime-api', () => ({
  getRuntimeApi: (name: string) => (name === 'my' ? { tradePay: H.tradePay } : undefined)
}));

type StorageMap = Record<string, unknown>;

function installUniMock(storage: StorageMap) {
  (globalThis as Record<string, unknown>).uni = {
    getStorageSync: (key: string) => storage[key],
    setStorageSync: (key: string, value: unknown) => {
      storage[key] = value;
    },
    removeStorageSync: (key: string) => {
      delete storage[key];
    }
  };
  return storage;
}

async function importModule() {
  return await import('./recharge');
}

describe('runAlipayRecharge · MP 内已到账语义（F4）', () => {
  let storage: StorageMap;

  beforeEach(() => {
    vi.resetModules();
    storage = installUniMock({});
    H.createRechargePrepay.mockReset();
    H.getRechargeOrder.mockReset();
    H.confirmMockRecharge.mockReset();
    H.tradePay.mockReset();
  });

  it('live：tradePay 成功 + 轮询到 PAID ⇒ settled=true（调用方必须刷新余额）', async () => {
    const mod = await importModule();
    H.createRechargePrepay.mockResolvedValueOnce({
      orderId: 'R-1',
      debugInfo: { mode: 'live' },
      alipayPay: { tradeNo: 'T-1' }
    });
    H.tradePay.mockImplementationOnce(
      (options: { success?: (r: { resultCode?: string }) => void }) =>
        options.success?.({ resultCode: '9000' })
    );
    H.getRechargeOrder.mockResolvedValueOnce({ status: 'PAID' });

    const result = await mod.runAlipayRecharge(2000, 'key-1');

    expect(result).toEqual({ orderId: 'R-1', mode: 'live', settled: true });
    // 支付中 pending 已落、到账后必须清掉
    expect(storage['pending_recharge_order_id']).toBeUndefined();
  });

  it('mock：预下单后直接确认到账 ⇒ settled=true', async () => {
    const mod = await importModule();
    H.createRechargePrepay.mockResolvedValueOnce({
      orderId: 'R-2',
      debugInfo: { mode: 'mock' }
    });
    H.confirmMockRecharge.mockResolvedValueOnce({ orderId: 'R-2', status: 'PAID' });

    const result = await mod.runAlipayRecharge(2000, 'key-2');

    expect(result).toEqual({ orderId: 'R-2', mode: 'mock', settled: true });
    expect(H.tradePay).not.toHaveBeenCalled();
  });

  it('用户取消收银台 ⇒ 抛错且清 pending（不得当成已到账）', async () => {
    const mod = await importModule();
    H.createRechargePrepay.mockResolvedValueOnce({
      orderId: 'R-3',
      debugInfo: { mode: 'live' },
      alipayPay: { tradeNo: 'T-3' }
    });
    H.tradePay.mockImplementationOnce(
      (options: { success?: (r: { resultCode?: string }) => void }) =>
        options.success?.({ resultCode: '6001' })
    );

    await expect(mod.runAlipayRecharge(2000, 'key-3')).rejects.toThrow('已取消支付');
    expect(H.getRechargeOrder).not.toHaveBeenCalled();
    expect(storage['pending_recharge_order_id']).toBeUndefined();
  });

  /**
   * 2026-12-10 P2：8000（处理中）/ 6002（网络异常）不是失败——支付宝码表里两者都表示
   * 「订单可能已付款，结果待确认」。旧实现与 6001（用户取消）一起 reject 并清 pending，
   * 用户丢了「支付成功但到账慢」的自动恢复兜底。
   */
  it('8000（处理中）⇒ 轮询期间 pending 仍在，确认到账后 settled=true', async () => {
    const mod = await importModule();
    H.createRechargePrepay.mockResolvedValueOnce({
      orderId: 'R-5',
      debugInfo: { mode: 'live' },
      alipayPay: { tradeNo: 'T-5' }
    });
    H.tradePay.mockImplementationOnce(
      (options: { success?: (r: { resultCode?: string }) => void }) =>
        options.success?.({ resultCode: '8000' })
    );
    let pendingDuringPoll: unknown;
    H.getRechargeOrder.mockImplementationOnce(async () => {
      pendingDuringPoll = storage['pending_recharge_order_id'];
      return { status: 'PAID' };
    });

    const result = await mod.runAlipayRecharge(2000, 'key-5');

    expect(pendingDuringPoll).toBe('R-5');
    expect(result).toEqual({ orderId: 'R-5', mode: 'live', settled: true });
    expect(storage['pending_recharge_order_id']).toBeUndefined();
  });

  it('6002（网络异常）⇒ 同样保留 pending 走轮询，不得直接当失败', async () => {
    const mod = await importModule();
    H.createRechargePrepay.mockResolvedValueOnce({
      orderId: 'R-6',
      debugInfo: { mode: 'live' },
      alipayPay: { tradeNo: 'T-6' }
    });
    H.tradePay.mockImplementationOnce(
      (options: { success?: (r: { resultCode?: string }) => void }) =>
        options.success?.({ resultCode: '6002' })
    );
    H.getRechargeOrder.mockResolvedValueOnce({ status: 'PAID' });

    const result = await mod.runAlipayRecharge(2000, 'key-6');

    expect(H.getRechargeOrder).toHaveBeenCalledTimes(1);
    expect(result.settled).toBe(true);
  });

  it('6004（处理结果未知）⇒ 同样保留 pending 走轮询，不得当失败（2026-12-28）', async () => {
    const mod = await importModule();
    H.createRechargePrepay.mockResolvedValueOnce({
      orderId: 'R-9',
      debugInfo: { mode: 'live' },
      alipayPay: { tradeNo: 'T-9' }
    });
    H.tradePay.mockImplementationOnce(
      (options: { success?: (r: { resultCode?: string }) => void }) =>
        options.success?.({ resultCode: '6004' })
    );
    let pendingDuringPoll: unknown;
    H.getRechargeOrder.mockImplementationOnce(async () => {
      pendingDuringPoll = storage['pending_recharge_order_id'];
      return { status: 'PAID' };
    });

    const result = await mod.runAlipayRecharge(2000, 'key-9');

    expect(pendingDuringPoll).toBe('R-9');
    expect(result).toEqual({ orderId: 'R-9', mode: 'live', settled: true });
  });

  it('99（忘记密码退出收银台）⇒ 按取消处理，清 pending（2026-12-28）', async () => {
    const mod = await importModule();
    H.createRechargePrepay.mockResolvedValueOnce({
      orderId: 'R-10',
      debugInfo: { mode: 'live' },
      alipayPay: { tradeNo: 'T-10' }
    });
    H.tradePay.mockImplementationOnce(
      (options: { success?: (r: { resultCode?: string }) => void }) =>
        options.success?.({ resultCode: '99' })
    );

    await expect(mod.runAlipayRecharge(2000, 'key-10')).rejects.toThrow('已取消支付');
    expect(H.getRechargeOrder).not.toHaveBeenCalled();
    expect(storage['pending_recharge_order_id']).toBeUndefined();
  });

  it('tradePay fail 回调（结果未知）⇒ 先查订单；仍待支付则保留 pending 抛确认中文案', async () => {
    const mod = await importModule();
    H.createRechargePrepay.mockResolvedValueOnce({
      orderId: 'R-7',
      debugInfo: { mode: 'live' },
      alipayPay: { tradeNo: 'T-7' }
    });
    H.tradePay.mockImplementationOnce((options: { fail?: () => void }) => options.fail?.());
    H.getRechargeOrder.mockResolvedValueOnce({ status: 'PENDING' });

    await expect(mod.runAlipayRecharge(2000, 'key-7')).rejects.toThrow('支付结果确认中');
    expect(H.getRechargeOrder).toHaveBeenCalledTimes(1);
    // 结果未知必须保留 pending，交给进页恢复兜底（不能诱导用户重复支付）
    expect(storage['pending_recharge_order_id']).toBe('R-7');
  });

  it('tradePay fail 但订单已 PAID ⇒ 按已到账返回并清 pending', async () => {
    const mod = await importModule();
    H.createRechargePrepay.mockResolvedValueOnce({
      orderId: 'R-8',
      debugInfo: { mode: 'live' },
      alipayPay: { tradeNo: 'T-8' }
    });
    H.tradePay.mockImplementationOnce((options: { fail?: () => void }) => options.fail?.());
    H.getRechargeOrder.mockResolvedValueOnce({ status: 'PAID' });

    const result = await mod.runAlipayRecharge(2000, 'key-8');
    expect(result).toEqual({ orderId: 'R-8', mode: 'live', settled: true });
    expect(storage['pending_recharge_order_id']).toBeUndefined();
  });

  it('轮询到 CANCELLED ⇒ 抛错（不得伪装成已到账）', async () => {
    const mod = await importModule();
    H.createRechargePrepay.mockResolvedValueOnce({
      orderId: 'R-4',
      debugInfo: { mode: 'live' },
      alipayPay: { tradeNo: 'T-4' }
    });
    H.tradePay.mockImplementationOnce(
      (options: { success?: (r: { resultCode?: string }) => void }) =>
        options.success?.({ resultCode: '9000' })
    );
    H.getRechargeOrder.mockResolvedValueOnce({ status: 'CANCELLED' });

    await expect(mod.runAlipayRecharge(2000, 'key-4')).rejects.toThrow('充值订单已取消或关闭');
  });
});

/**
 * R18-B 弱网自愈：
 * - 到账轮询单次查单网络失败不得 abort 整个轮询（旧写法第一次抖动即报失败，
 *   钱可能已到账 ⇒ 诱导重复充值）；
 * - 收银台结果未知收口（微信非取消 fail 对齐支付宝 F-08）：先查单，
 *   PAID 按到账、仍待支付/查单失败保留 pending 抛确认中。
 */
describe('pollRechargePaid / settleUnknownRechargeOutcome · R18-B 弱网', () => {
  let storage: StorageMap;
  beforeEach(() => {
    vi.resetModules();
    storage = installUniMock({});
    H.getRechargeOrder.mockReset();
  });

  it('轮询中一次网络失败后下一拍 PAID ⇒ 正常到账，不 abort', async () => {
    const mod = await importModule();
    H.getRechargeOrder
      .mockRejectedValueOnce(new Error('网络不太稳定，请稍后再试'))
      .mockResolvedValueOnce({ status: 'PENDING' })
      .mockResolvedValueOnce({ status: 'PAID' });
    const order = await mod.pollRechargePaid('R-9', 5, 1);
    expect(order.status).toBe('PAID');
    expect(H.getRechargeOrder).toHaveBeenCalledTimes(3);
  });

  it('轮询全程网络失败 ⇒ 次数耗尽抛确认超时（不伪装失败终态）', async () => {
    const mod = await importModule();
    H.getRechargeOrder.mockRejectedValue(new Error('请求超时，请稍后重试'));
    await expect(mod.pollRechargePaid('R-10', 3, 1)).rejects.toThrow('充值结果确认超时');
    expect(H.getRechargeOrder).toHaveBeenCalledTimes(3);
  });

  it('轮询到 CANCELLED 仍立即抛错（终态不被瞬态容忍吞掉）', async () => {
    const mod = await importModule();
    H.getRechargeOrder.mockResolvedValueOnce({ status: 'CANCELLED' });
    await expect(mod.pollRechargePaid('R-11', 5, 1)).rejects.toThrow('充值订单已取消或关闭');
    expect(H.getRechargeOrder).toHaveBeenCalledTimes(1);
  });

  it('结果未知但查单已 PAID ⇒ 按到账返回并清 pending', async () => {
    const mod = await importModule();
    storage['pending_recharge_order_id'] = 'R-12';
    H.getRechargeOrder.mockResolvedValueOnce({ status: 'PAID' });
    await expect(mod.settleUnknownRechargeOutcome('R-12')).resolves.toBe('paid');
    expect(storage['pending_recharge_order_id']).toBeUndefined();
  });

  it('结果未知且仍待支付 ⇒ 保留 pending 抛确认中（不诱导重复付款）', async () => {
    const mod = await importModule();
    storage['pending_recharge_order_id'] = 'R-13';
    H.getRechargeOrder.mockResolvedValueOnce({ status: 'PENDING' });
    await expect(mod.settleUnknownRechargeOutcome('R-13')).rejects.toThrow('支付结果确认中');
    expect(storage['pending_recharge_order_id']).toBe('R-13');
  });

  it('结果未知且查单本身网络失败 ⇒ 同样保留 pending', async () => {
    const mod = await importModule();
    storage['pending_recharge_order_id'] = 'R-14';
    H.getRechargeOrder.mockRejectedValueOnce(new Error('网络不太稳定，请稍后再试'));
    await expect(mod.settleUnknownRechargeOutcome('R-14')).rejects.toThrow('支付结果确认中');
    expect(storage['pending_recharge_order_id']).toBe('R-14');
  });
});

/**
 * M-05：轮询只容忍瞬态错误。404/401/403 是终态——旧写法一并吞掉继续轮询，
 * 脏 pending 永不清、每次进「我的」白等 8×1.5s，且 404 清理分支不可达。
 */
describe('pollRechargePaid / settleUnknownRechargeOutcome · M-05 终态错误', () => {
  let storage: StorageMap;
  const apiError = (message: string, status: number, code?: string) =>
    Object.assign(new Error(message), { status, code });
  beforeEach(() => {
    vi.resetModules();
    storage = installUniMock({});
    H.getRechargeOrder.mockReset();
    H.showSuccess.mockReset();
    H.showError.mockReset();
  });

  it('轮询遇 404 ⇒ 立即原样抛，不再白轮询剩余拍数', async () => {
    const mod = await importModule();
    H.getRechargeOrder.mockRejectedValue(apiError('充值订单不存在', 404));
    await expect(mod.pollRechargePaid('R-404', 8, 1)).rejects.toThrow('充值订单不存在');
    expect(H.getRechargeOrder).toHaveBeenCalledTimes(1);
  });

  it('轮询遇 401 ⇒ 立即原样抛（登录失效轮询无意义）', async () => {
    const mod = await importModule();
    H.getRechargeOrder.mockRejectedValue(apiError('登录已失效', 401, 'UNAUTHORIZED'));
    await expect(mod.pollRechargePaid('R-401', 8, 1)).rejects.toThrow('登录已失效');
    expect(H.getRechargeOrder).toHaveBeenCalledTimes(1);
  });

  it('轮询遇 5xx ⇒ 瞬态容忍，下一拍 PAID 正常到账', async () => {
    const mod = await importModule();
    H.getRechargeOrder
      .mockRejectedValueOnce(apiError('服务异常', 502))
      .mockResolvedValueOnce({ status: 'PAID' });
    const order = await mod.pollRechargePaid('R-502', 5, 1);
    expect(order.status).toBe('PAID');
    expect(H.getRechargeOrder).toHaveBeenCalledTimes(2);
  });

  it('进页恢复遇 404 ⇒ 清脏 pending 且只查一次（不再白等 12s）', async () => {
    const mod = await importModule();
    storage['pending_recharge_order_id'] = 'R-DIRTY';
    H.getRechargeOrder.mockRejectedValue(apiError('充值订单不存在', 404));
    await expect(mod.resumePendingRechargeIfAny()).resolves.toBe(false);
    expect(H.getRechargeOrder).toHaveBeenCalledTimes(1);
    expect(storage['pending_recharge_order_id']).toBeUndefined();
  });

  it('进页恢复遇 401 ⇒ 保留 pending（重登后接着确认）且不弹 toast', async () => {
    const mod = await importModule();
    storage['pending_recharge_order_id'] = 'R-AUTH';
    H.getRechargeOrder.mockRejectedValue(apiError('登录已失效', 401, 'UNAUTHORIZED'));
    await expect(mod.resumePendingRechargeIfAny()).resolves.toBe(false);
    expect(H.getRechargeOrder).toHaveBeenCalledTimes(1);
    expect(storage['pending_recharge_order_id']).toBe('R-AUTH');
    expect(H.showError).not.toHaveBeenCalled();
  });

  it('结果未知且查单 404 ⇒ 清 pending 原样抛，不伪装「确认中」', async () => {
    const mod = await importModule();
    storage['pending_recharge_order_id'] = 'R-GONE';
    H.getRechargeOrder.mockRejectedValueOnce(apiError('充值订单不存在', 404));
    await expect(mod.settleUnknownRechargeOutcome('R-GONE')).rejects.toThrow('充值订单不存在');
    expect(storage['pending_recharge_order_id']).toBeUndefined();
  });
});

/**
 * L-09：微信非取消 fail 分两类——明确未发起（环境/参数）清 pending 抛原始原因，
 * 可能已扣款（system error/网络/未知）仍走结果未知收口保留 pending。
 */
describe('isWxPayDefinitelyNotInitiated · L-09', () => {
  it('环境不支持与参数/签名驳回 ⇒ 明确未发起', async () => {
    const mod = await importModule();
    expect(mod.isWxPayDefinitelyNotInitiated('真实微信支付仅支持微信小程序')).toBe(true);
    expect(mod.isWxPayDefinitelyNotInitiated('requestPayment:fail invalid total_fee')).toBe(true);
    expect(mod.isWxPayDefinitelyNotInitiated('requestPayment:fail parameter error')).toBe(true);
    expect(mod.isWxPayDefinitelyNotInitiated('requestPayment:fail access denied')).toBe(true);
  });

  it('system error/网络/未知文案 ⇒ 结果未知，不得判未发起', async () => {
    const mod = await importModule();
    expect(mod.isWxPayDefinitelyNotInitiated('requestPayment:fail system error')).toBe(false);
    expect(mod.isWxPayDefinitelyNotInitiated('requestPayment:fail network error')).toBe(false);
    expect(mod.isWxPayDefinitelyNotInitiated('requestPayment:fail')).toBe(false);
    expect(mod.isWxPayDefinitelyNotInitiated('微信支付失败')).toBe(false);
  });

  it('支付宝环境不支持（无 tradePay）⇒ 清 pending 抛原始原因', async () => {
    const storage = installUniMock({});
    const mod = await importModule();
    H.createRechargePrepay.mockReset();
    H.createRechargePrepay.mockResolvedValueOnce({
      orderId: 'R-ENV',
      debugInfo: { mode: 'live' },
      alipayPay: { tradeNo: 'T-ENV' }
    });
    const original = H.tradePay;
    (H as Record<string, unknown>).tradePay = undefined;
    try {
      await expect(mod.runAlipayRecharge(2000, 'key-env')).rejects.toThrow(
        '当前环境不支持支付宝支付'
      );
    } finally {
      (H as Record<string, unknown>).tradePay = original;
    }
    expect(storage['pending_recharge_order_id']).toBeUndefined();
  });
});

/**
 * 充值幂等 attempt：同意图重试复用同 key，成功/终态清 attempt，PAID 重放不拉收银台。
 * 旧实现每次点击新 key：预下单超时/确认中后重试 = 新单 + 再付一次。
 */
describe('recharge attempt 幂等键生命周期', () => {
  let storage: StorageMap;
  beforeEach(() => {
    vi.resetModules();
    storage = installUniMock({});
    H.createRechargePrepay.mockReset();
    H.createMockRecharge.mockReset();
    H.getRechargeOrder.mockReset();
    H.confirmMockRecharge.mockReset();
    H.tradePay.mockReset();
  });

  it('预下单网络失败后同意图重试复用同 key；成功后下一次换新 key', async () => {
    const mod = await importModule();
    H.createRechargePrepay
      .mockRejectedValueOnce(new Error('请求超时，请稍后重试'))
      .mockResolvedValueOnce({ orderId: 'R-A1', debugInfo: { mode: 'mock' } })
      .mockResolvedValueOnce({ orderId: 'R-A2', debugInfo: { mode: 'mock' } });
    H.confirmMockRecharge.mockResolvedValue({ status: 'PAID' });

    await expect(mod.runAlipayRecharge(2000, 'fresh-1')).rejects.toThrow('请求超时');
    await expect(mod.runAlipayRecharge(2000, 'fresh-2')).resolves.toMatchObject({
      orderId: 'R-A1'
    });
    // 第二次调用必须仍用 fresh-1（同意图），第三次（成功后新意图）才用 fresh-3
    expect(H.createRechargePrepay.mock.calls[1][2]).toBe('fresh-1');
    await mod.runAlipayRecharge(2000, 'fresh-3');
    expect(H.createRechargePrepay.mock.calls[2][2]).toBe('fresh-3');
  });

  it('改金额视为新意图，不复用旧 attempt', async () => {
    const mod = await importModule();
    H.createRechargePrepay.mockRejectedValue(new Error('请求超时，请稍后重试'));
    await expect(mod.runAlipayRecharge(2000, 'fresh-1')).rejects.toThrow('请求超时');
    await expect(mod.runAlipayRecharge(5000, 'fresh-2')).rejects.toThrow('请求超时');
    expect(H.createRechargePrepay.mock.calls[1][2]).toBe('fresh-2');
  });

  it('服务端 PAID 重放 ⇒ 按已到账返回，不拉收银台不调 mock 确认', async () => {
    const mod = await importModule();
    H.createRechargePrepay.mockResolvedValueOnce({
      orderId: 'R-PAID',
      debugInfo: { mode: 'live', status: 'PAID' }
    });
    const result = await mod.runAlipayRecharge(2000, 'fresh-paid');
    expect(result).toEqual({ orderId: 'R-PAID', mode: 'live', settled: true });
    expect(H.tradePay).not.toHaveBeenCalled();
    expect(H.confirmMockRecharge).not.toHaveBeenCalled();
    expect(storage['pending_recharge_attempt']).toBeUndefined();
  });

  it('同 key 单已取消（终态冲突）⇒ 清 attempt，下一次换新 key', async () => {
    const mod = await importModule();
    H.createRechargePrepay
      .mockRejectedValueOnce(new Error('请求超时，请稍后重试'))
      .mockRejectedValueOnce(new Error('充值订单已取消或关闭，请重新发起充值'))
      .mockResolvedValueOnce({ orderId: 'R-A3', debugInfo: { mode: 'mock' } });
    H.confirmMockRecharge.mockResolvedValue({ status: 'PAID' });
    await expect(mod.runAlipayRecharge(2000, 'fresh-1')).rejects.toThrow('请求超时');
    await expect(mod.runAlipayRecharge(2000, 'fresh-2')).rejects.toThrow('已取消或关闭');
    await mod.runAlipayRecharge(2000, 'fresh-3');
    expect(H.createRechargePrepay.mock.calls[2][2]).toBe('fresh-3');
  });

  it('mock 确认失败后重试复用同 key；PAID 重放跳过 confirm', async () => {
    const mod = await importModule();
    H.createMockRecharge
      .mockResolvedValueOnce({ orderId: 'R-M1', debugInfo: { mode: 'mock' } })
      .mockResolvedValueOnce({ orderId: 'R-M1', debugInfo: { mode: 'live', status: 'PAID' } });
    H.confirmMockRecharge.mockRejectedValueOnce(new Error('请求超时，请稍后重试'));
    await expect(mod.runMockRecharge(2000, 'mock-fresh-1', 'ALIPAY')).rejects.toThrow('请求超时');
    await expect(mod.runMockRecharge(2000, 'mock-fresh-2', 'ALIPAY')).resolves.toEqual({
      orderId: 'R-M1'
    });
    expect(H.createMockRecharge.mock.calls[1][1]).toBe('mock-fresh-1');
    // A5：渠道显式透传，不得默认落微信渠道腿
    expect(H.createMockRecharge.mock.calls[0][2]).toBe('ALIPAY');
    expect(H.createMockRecharge.mock.calls[1][2]).toBe('ALIPAY');
    expect(H.confirmMockRecharge).toHaveBeenCalledTimes(1);
  });
});

describe('resolveRechargeAttemptKey · attempt 绑定用户（切账号不复用旧 key）', () => {
  let storage: StorageMap;
  const now = 1_700_000_000_000;

  beforeEach(() => {
    vi.resetModules();
    storage = installUniMock({});
    H.getConsumerUserId.mockReset();
    H.getConsumerUserId.mockReturnValue('');
  });

  it('同用户同渠道同额 TTL 内复用；切账号同额换新 key 并改绑新用户', async () => {
    const mod = await importModule();
    expect(mod.resolveRechargeAttemptKey('WECHAT', 2000, 'key-a', now, 'user-1')).toBe('key-a');
    expect(mod.resolveRechargeAttemptKey('WECHAT', 2000, 'key-b', now + 1000, 'user-1')).toBe(
      'key-a'
    );
    // 切账号：旧 key 归 user-1，服务端会整单 409，必须换新 key
    expect(mod.resolveRechargeAttemptKey('WECHAT', 2000, 'key-c', now + 2000, 'user-2')).toBe(
      'key-c'
    );
    expect(JSON.parse(String(storage['pending_recharge_attempt'])).userId).toBe('user-2');
    expect(mod.resolveRechargeAttemptKey('WECHAT', 2000, 'key-d', now + 3000, 'user-2')).toBe(
      'key-c'
    );
  });

  it('存量无 userId 的 attempt：当前用户已知时不复用，两边未知时维持复用', async () => {
    const mod = await importModule();
    storage['pending_recharge_attempt'] = JSON.stringify({
      key: 'legacy-key',
      channel: 'ALIPAY',
      amountCents: 5000,
      createdAt: now
    });
    expect(mod.resolveRechargeAttemptKey('ALIPAY', 5000, 'fresh-1', now + 1000, 'user-1')).toBe(
      'fresh-1'
    );
    storage['pending_recharge_attempt'] = JSON.stringify({
      key: 'legacy-key',
      channel: 'ALIPAY',
      amountCents: 5000,
      createdAt: now
    });
    expect(mod.resolveRechargeAttemptKey('ALIPAY', 5000, 'fresh-2', now + 1000, '')).toBe(
      'legacy-key'
    );
  });

  it('默认取当前登录用户（getConsumerUserId）绑定 attempt', async () => {
    const mod = await importModule();
    H.getConsumerUserId.mockReturnValue('user-9');
    expect(mod.resolveRechargeAttemptKey('WECHAT', 1000, 'key-9', now)).toBe('key-9');
    expect(JSON.parse(String(storage['pending_recharge_attempt'])).userId).toBe('user-9');
    H.getConsumerUserId.mockReturnValue('user-10');
    expect(mod.resolveRechargeAttemptKey('WECHAT', 1000, 'key-10', now + 1000)).toBe('key-10');
  });

  it('状态判定大小写归一：paid/Cancelled 与 PAID/CANCELLED 同口径', async () => {
    const mod = await importModule();
    expect(mod.isRechargePaidStatus('paid')).toBe(true);
    expect(mod.isRechargePaidStatus(' Paid ')).toBe(true);
    expect(mod.isRechargePaidStatus('PENDING')).toBe(false);
    expect(mod.isRechargeTerminalStatus('cancelled')).toBe(true);
    expect(mod.isRechargeTerminalStatus('Refunded')).toBe(true);
    expect(mod.isRechargeTerminalStatus(undefined)).toBe(false);
  });
});

describe('isTerminalRechargeError 宽泛文案不得误清 attempt（中危）', () => {
  it('非终态文案保留 attempt', async () => {
    const mod = await importModule();
    for (const msg of [
      '取消失败，请重试',
      '活动已关闭',
      '金额 4040 分超过限额',
      '优惠券不存在',
      '关闭失败',
      '网络超时，请重试'
    ]) {
      expect(mod.isTerminalRechargeError(new Error(msg)), msg).toBe(false);
    }
  });
  it('锚定终态短语与结构化状态码清 attempt', async () => {
    const mod = await importModule();
    for (const msg of ['已取消支付', '订单已取消', '订单已关闭', '已退款', '订单不存在']) {
      expect(mod.isTerminalRechargeError(new Error(msg)), msg).toBe(true);
    }
    const e404 = Object.assign(new Error('请求失败'), { status: 404 });
    expect(mod.isTerminalRechargeError(e404)).toBe(true);
    const eCode = Object.assign(new Error('请求失败'), { code: 'CANCELLED' });
    expect(mod.isTerminalRechargeError(eCode)).toBe(true);
  });
});
