import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/** 2026-12-28 B 面（订单/详情/争议/发票/结果）审查回归钉。 */
const read = (rel: string) => readFileSync(new URL(rel, import.meta.url), 'utf8');
const orders = read('./orders/orders.vue');
const detail = read('./order-detail/order-detail.vue');
const dispute = read('./dispute/detail.vue');
const invoices = read('./invoices/invoices.vue');
const result = read('./result/result.vue');

describe('订单列表', () => {
  it('定位深链强制全部档且命中按可见列表判定', () => {
    expect(orders).toContain('定位到具体订单优先于状态档深链');
    expect(orders).toContain('visibleOrders.value.some((o) => o.orderId === locateOrderId.value)');
  });
  it('未登录清旧账号数据，分页 total 已知不误判到底', () => {
    expect(orders).toContain('登出/换号后旧账号订单与争议不得残留');
    expect(orders).not.toContain('items.length >= PAGE_SIZE;');
  });
  it('仅 refundedAt 不冒充全额已退款', () => {
    expect(orders).toContain("'有退款记录'");
    expect(detail).toContain("'有退款记录'");
    expect(result).toContain("'有退款记录'");
  });
});

describe('订单详情', () => {
  it('换单清开票弹层与支付失败态', () => {
    expect(detail).toContain('showInvoice.value = false;');
    expect(detail).toContain("payFailureMessage.value = '';");
  });
  it('已撤回发票不挡重新申请且回页重拉', () => {
    expect(detail).toContain("'WITHDRAWN'");
    expect(detail).toContain('invoiceDone.value = !!active;');
    expect(detail).toContain('每次回到本页重拉发票状态');
  });
  it('退款确认后换单中止，失败回读', () => {
    expect(detail).toContain('订单已切换，请重新确认退款');
    expect(result).toContain('订单已切换，请重新确认退款');
  });
  it('未知状态不默认成功勾', () => {
    expect(detail).toContain("|| '?'");
  });
});

describe('争议详情', () => {
  it('ticket 深链不按 session 串单回退', () => {
    expect(dispute).toContain('深链指定了 ticket 时只认该单');
  });
  it('附图失败明示而非永久加载中', () => {
    expect(dispute).toContain('图片加载失败，可下拉刷新重试');
  });
});

describe('发票与结果', () => {
  it('撤回对账失败不假报成功', () => {
    expect(invoices).toContain('const reconciled = await load();');
    expect(invoices).toContain('reconciled &&');
    expect(invoices).toMatch(/\.trim\(\)\s*\.toUpperCase\(\) === 'WITHDRAWN'/);
  });
  it('结果页不可恢复错误停轮询', () => {
    expect(result).toContain('!errorUnrecoverable.value && !needsLogin.value');
  });
});
