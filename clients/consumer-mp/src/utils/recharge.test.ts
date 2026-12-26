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
  getRechargeOrder: vi.fn(),
  confirmMockRecharge: vi.fn(),
  tradePay: vi.fn(),
  showSuccess: vi.fn(),
  showError: vi.fn()
}));

vi.mock('@/utils/consumer-api', () => ({
  consumerApi: {
    createRechargePrepay: H.createRechargePrepay,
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
