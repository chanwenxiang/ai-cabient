import { beforeEach, describe, expect, it, vi } from 'vitest';

/**
 * 待支付单「去支付」共享实现（2026-12-10 P2）的判据。
 *
 * 要守住两件事（错了都是**静默**的）：
 * ① 开关关闭 / 可用渠道 < 2 ⇒ 必须直接补缴（不得白加一步，也不得因为拿不到账号就不付）；
 * ② 开关开且 ≥2 个渠道 ⇒ 必须先让用户选（不得替用户决定用哪个渠道扣钱）。
 * 渠道就绪判据本身在 `utils/pay-channel` 里另有单测，这里只钉「什么时候问、怎么提交」。
 */

const H = vi.hoisted(() => ({
  payOrder: vi.fn(),
  account: vi.fn(),
  getOrder: vi.fn(),
  loadConsumerFlags: vi.fn(),
  payChannelSelectEnabled: vi.fn(),
  showSuccess: vi.fn(),
  showError: vi.fn(),
  showLongError: vi.fn()
}));

vi.mock('@/utils/consumer-api', () => ({
  consumerApi: { payOrder: H.payOrder, account: H.account, getOrder: H.getOrder }
}));

vi.mock('@/utils/feature-flags', () => ({
  loadConsumerFlags: H.loadConsumerFlags,
  payChannelSelectEnabled: H.payChannelSelectEnabled
}));

vi.mock('@/utils/notify', () => ({
  showSuccess: H.showSuccess,
  showError: H.showError,
  showLongError: H.showLongError
}));

function accountDto(patch: Record<string, unknown> = {}) {
  return {
    userId: 10001,
    balanceCents: 5000,
    frozenCents: 0,
    availableCents: 5000,
    payscoreEnabled: false,
    alipayAgreementEnabled: false,
    ...patch
  } as never;
}

async function importModule() {
  return await import('./use-order-pay');
}

describe('useOrderPay · 待支付单补缴', () => {
  beforeEach(() => {
    vi.resetModules();
    H.payOrder.mockReset();
    H.account.mockReset();
    H.getOrder.mockReset();
    H.loadConsumerFlags.mockReset().mockResolvedValue({});
    H.payChannelSelectEnabled.mockReset().mockReturnValue(false);
    H.showSuccess.mockReset();
    H.showError.mockReset();
    H.showLongError.mockReset();
  });

  it('开关关闭 ⇒ 直接补缴（不传渠道，由服务端自动决策），成功后回调 onPaid', async () => {
    const { useOrderPay } = await importModule();
    const onPaid = vi.fn();
    H.payOrder.mockResolvedValueOnce({ orderId: 'O-1' });

    const { payNow, paying } = useOrderPay();
    await payNow('O-1', { onPaid });

    expect(H.payOrder).toHaveBeenCalledWith('O-1');
    expect(H.account).not.toHaveBeenCalled();
    expect(onPaid).toHaveBeenCalledTimes(1);
    expect(paying.value).toBe(false);
  });

  it('开关开 + 余额与微信免密两个渠道 ⇒ 不发扣款，交给 onNeedChannel（不得替用户选渠道）', async () => {
    const { useOrderPay } = await importModule();
    H.payChannelSelectEnabled.mockReturnValue(true);
    H.account.mockResolvedValueOnce(accountDto({ payscoreEnabled: true }));
    const onNeedChannel = vi.fn();

    const { payNow } = useOrderPay();
    await payNow('O-2', { onNeedChannel });

    expect(H.payOrder).not.toHaveBeenCalled();
    expect(onNeedChannel).toHaveBeenCalledWith('O-2');
  });

  it('开关开但只有余额一个渠道 ⇒ 不弹选择，直接补缴', async () => {
    const { useOrderPay } = await importModule();
    H.payChannelSelectEnabled.mockReturnValue(true);
    H.account.mockResolvedValueOnce(accountDto());
    H.payOrder.mockResolvedValueOnce({ orderId: 'O-3' });

    const { payNow } = useOrderPay();
    await payNow('O-3');

    expect(H.payOrder).toHaveBeenCalledWith('O-3');
  });

  it('开关开但账号取不到 ⇒ 选项为空 ⇒ 退回直接补缴（不得卡住不付）', async () => {
    const { useOrderPay } = await importModule();
    H.payChannelSelectEnabled.mockReturnValue(true);
    H.account.mockRejectedValueOnce(new Error('network'));
    H.payOrder.mockResolvedValueOnce({ orderId: 'O-4' });

    const { payNow } = useOrderPay();
    await payNow('O-4');

    expect(H.payOrder).toHaveBeenCalledWith('O-4');
  });

  it('补缴失败 ⇒ 提示错误且不回调 onPaid（不得伪装成功）', async () => {
    const { useOrderPay } = await importModule();
    const onPaid = vi.fn();
    H.payOrder.mockRejectedValueOnce(new Error('余额不足'));

    const { payNow, paying } = useOrderPay();
    await payNow('O-5', { onPaid });

    // MA-580：服务端驳回文案长度不可控 ⇒ showLongError（≤20 字仍 toast）
    expect(H.showLongError).toHaveBeenCalledWith(expect.any(Error), '支付失败');
    expect(onPaid).not.toHaveBeenCalled();
    expect(paying.value).toBe(false);
  });

  it('补缴 409 非待支付且查单为已取消 ⇒ 不得伪装「本单已支付」', async () => {
    const { useOrderPay } = await importModule();
    const onPaid = vi.fn();
    const conflict = Object.assign(new Error('订单状态不是待支付'), { status: 409 });
    H.payOrder.mockRejectedValueOnce(conflict);
    H.getOrder.mockResolvedValueOnce({ orderId: 'O-7', status: 'CANCELLED' });

    const { payNow } = useOrderPay();
    await payNow('O-7', { onPaid });

    expect(H.getOrder).toHaveBeenCalledWith('O-7');
    expect(H.showSuccess).not.toHaveBeenCalledWith('本单已支付');
    expect(H.showLongError).toHaveBeenCalledWith(conflict, '支付失败');
    expect(onPaid).not.toHaveBeenCalled();
  });

  it('补缴 409 但查单确认已支付 ⇒ 按已支付收口并回调 onPaid', async () => {
    const { useOrderPay } = await importModule();
    const onPaid = vi.fn();
    const conflict = Object.assign(new Error('订单状态不是待支付'), { status: 409 });
    H.payOrder.mockRejectedValueOnce(conflict);
    H.getOrder.mockResolvedValueOnce({ orderId: 'O-8', status: 'PAID' });

    const { payNow } = useOrderPay();
    await payNow('O-8', { onPaid });

    expect(H.showSuccess).toHaveBeenCalledWith('本单已支付');
    expect(H.showLongError).not.toHaveBeenCalled();
    expect(onPaid).toHaveBeenCalledTimes(1);
  });

  it('补缴 409 且查单为争议中（DISPUTED，已扣款后状态）⇒ 仍按已支付收口，不提示支付失败', async () => {
    const { useOrderPay } = await importModule();
    const onPaid = vi.fn();
    const conflict = Object.assign(new Error('订单状态不是待支付'), { status: 409 });
    H.payOrder.mockRejectedValueOnce(conflict);
    H.getOrder.mockResolvedValueOnce({ orderId: 'O-9', status: 'DISPUTED' });

    const { payNow } = useOrderPay();
    await payNow('O-9', { onPaid });

    expect(H.showSuccess).toHaveBeenCalledWith('本单已支付');
    expect(H.showLongError).not.toHaveBeenCalled();
    expect(onPaid).toHaveBeenCalledTimes(1);
  });

  it('补缴 409 且查单为已退款 ⇒ 明确提示已退款，不显示支付失败', async () => {
    const { showError } = await import('@/utils/notify');
    const { useOrderPay } = await importModule();
    const onPaid = vi.fn();
    const conflict = Object.assign(new Error('订单状态不是待支付'), { status: 409 });
    H.payOrder.mockRejectedValueOnce(conflict);
    H.getOrder.mockResolvedValueOnce({ orderId: 'O-10', status: 'REFUNDED' });

    const { payNow } = useOrderPay();
    await payNow('O-10', { onPaid });

    expect(showError).toHaveBeenCalledWith('订单已退款，无需再次支付');
    expect(H.showLongError).not.toHaveBeenCalled();
    expect(onPaid).not.toHaveBeenCalled();
  });

  it('在途重复点击 ⇒ 只发一次扣款（幂等闩）', async () => {
    const { useOrderPay } = await importModule();
    let release: (v: unknown) => void = () => {};
    H.payOrder.mockImplementationOnce(() => new Promise((r) => (release = r)));

    const { payNow } = useOrderPay();
    const first = payNow('O-6');
    await payNow('O-6');
    release({ orderId: 'O-6' });
    await first;

    expect(H.payOrder).toHaveBeenCalledTimes(1);
  });
});
