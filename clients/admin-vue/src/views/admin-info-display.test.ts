import { describe, expect, it } from 'vitest';
import orderSource from './orders/OrderListView.vue?raw';
import feedbackSource from './feedback/FeedbackView.vue?raw';
import invoiceSource from './finance/InvoiceListView.vue?raw';
import disputeSource from './disputes/DisputeListView.vue?raw';
import couponsSource from './promotions/CouponsView.vue?raw';
import userSource from './users/UserListView.vue?raw';
import writeOffSource from './warehouse/WriteOffClaimLedgerView.vue?raw';
import expirySource from './warehouse/WarehouseExpiryAlertsView.vue?raw';

/**
 * 运营后台关键信息缺失回归钉（2026-12-25 审查）：接口已下发字段不得只显 ID/空白/假 0。
 */
describe('admin 关键信息展示', () => {
  it('订单商品列展示后端 coverImageUrl 封面图，无图有占位', () => {
    expect(orderSource).toContain('row.coverImageUrl');
    expect(orderSource).toContain('goods-thumb--empty');
  });

  it('反馈列表展示联系方式与回复/处理，回复框回填已有回复', () => {
    expect(feedbackSource).toContain('row.contactInfo');
    expect(feedbackSource).toContain('row.reply');
    expect(feedbackSource).toContain('row.handlerId');
    expect(feedbackSource).toContain('replyText.value = row.reply');
  });

  it('发票展示承诺交付/交付时间/抬头类型/红冲，空值有说明', () => {
    expect(invoiceSource).toContain('row.promisedDeliverAt');
    expect(invoiceSource).toContain('row.deliveredAt');
    expect(invoiceSource).toContain('titleTypeLabel(row.titleType)');
    expect(invoiceSource).toContain('row.redFlushRefundCents');
    expect(invoiceSource).toContain("row.taxNo || '未填'");
    expect(invoiceSource).not.toContain("{{ row.taxNo || '' }}");
  });

  it('争议设备列优先显 deviceName 而非只有 deviceId', () => {
    expect(disputeSource).toContain('row.deviceName || row.deviceId');
    expect(disputeSource).toContain('selected.deviceName || selected.deviceId');
  });

  it('优惠券绑定活动显活动名，并展示使用范围/承担方', () => {
    expect(couponsSource).toContain('activityNameOf(row.activityId)');
    expect(couponsSource).toContain('scopeLabelOf(row.scopeType)');
    expect(couponsSource).toContain('costBearerLabel(row)');
  });

  it('用户积分缺失显未统计，不假装 0', () => {
    expect(userSource).toContain("row.availablePoints ?? '未统计'");
    expect(userSource).not.toContain('row.availablePoints ?? 0');
  });

  it('报损台账展示报损原因原文，近效期空批次/到期日有说明', () => {
    expect(writeOffSource).toContain('row.reason');
    expect(writeOffSource).toContain('未填报损原因');
    expect(expirySource).toContain('无批次号');
    expect(expirySource).toContain('未登记到期日');
  });
});
