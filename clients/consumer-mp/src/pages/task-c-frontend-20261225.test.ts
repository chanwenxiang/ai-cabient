import { readFileSync } from 'node:fs';
import { describe, expect, it } from 'vitest';

/**
 * 2026-12-25 任务C前端跟进回归钉：只展示后端/类型已下发字段，
 * 字段不存在（反馈 deviceName、发票申请时间）不臆造，空值给中文说明/—。
 */
const read = (p: string) => readFileSync(new URL(p, import.meta.url), 'utf8');
const dispute = read('./dispute/detail.vue');
const orders = read('./orders/orders.vue');
const mine = read('./mine/mine.vue');
const invoices = read('./invoices/invoices.vue');
const feedback = read('./feedback/feedback.vue');
const pagesJson = read('../pages.json');

describe('任务C 消费者端', () => {
  it('争议识别/结果明细行带商品图，无图首字占位', () => {
    expect(dispute).toContain('absoluteImageUrl(line.imageUrl)');
    expect(dispute.match(/line\.imageUrl/g)?.length).toBeGreaterThanOrEqual(2);
    expect(dispute).toContain("(line.skuName || '商').slice(0, 1)");
  });
  it('订单卡带商户名且可按商户名搜索，无名不露 merchantId', () => {
    expect(orders).toContain('商户 {{ o.merchantName }}');
    expect(orders).toContain('order.merchantName');
    expect(orders).not.toContain('o.merchantId');
  });
  it('已结案争议有入口，展开后在有疑问档呈现且按结案时间/徽标', () => {
    expect(orders).toContain('已结案争议（{{ closedDisputes.length }}）');
    expect(orders).toContain('openClosedDisputes');
    expect(orders).toContain("s === 'RESOLVED' || s === 'CLOSED'");
    expect(orders).toContain('结案于');
  });
  it('发票列表页注册且我的页有入口，金额缺失不假 0', () => {
    expect(pagesJson).toContain('"root": "pages/invoices"');
    expect(mine).toContain('goInvoices');
    expect(mine).toContain('/pages/invoices/invoices');
    expect(invoices).toContain('consumerApi.listMyInvoices()');
    expect(invoices).toContain("inv.amountCents != null ? fmtMoney(inv.amountCents) : '—'");
    expect(invoices).toContain('暂无发票申请');
    expect(invoices).not.toContain('inv.createdAt');
  });
  it('反馈柜机无 deviceName 时本地柜名配对或明示编号', () => {
    expect(feedback).toContain('feedbackDeviceLabel(item)');
    expect(feedback).toContain('柜机编号 ${id}');
    expect(feedback).not.toContain('item.deviceName');
  });
});
